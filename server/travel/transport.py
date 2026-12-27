"""Bounded HTTPS with pinned public destination and default certificate validation."""
import gzip
import http.client
import io
import ipaddress
import re
import socket
import ssl
from threading import BoundedSemaphore, Event, Thread
import time
import zlib
from email.utils import parsedate_to_datetime
from urllib.parse import urlencode, urljoin, urlsplit

from .mcp import bounded
from .quota import Failure
from .store import encode


HOST = re.compile(r"(?=.{3,240}$)(?:[a-z\d](?:[a-z\d-]{0,61}[a-z\d])?\.)+[a-z]{2,32}")
AGENT = "AlongTravel/8.0 (+https://github.com/zephyr0118/travel-list)"
CONTEXT = ssl.create_default_context()
RESOLVERS = BoundedSemaphore(8)


def retry_after(raw):
    try:
        if raw and raw.strip().isdecimal():
            return min(2678400, int(raw.strip()))
        return max(0, int(parsedate_to_datetime(raw).timestamp()-time.time()+1))
    except (AttributeError, TypeError, ValueError, OverflowError):
        return 0


def checked(url, hosts=None):
    try:
        u = urlsplit(url)
        if (not isinstance(url, str) or len(url) > 8192 or re.search(r"[\x00-\x20\\\x7f]", url)
                or u.scheme != "https" or not HOST.fullmatch(u.hostname or "")
                or u.netloc.lower() not in {u.hostname, u.hostname+":443"} or u.fragment
                or hosts is not None and u.hostname not in hosts):
            raise ValueError()
        return u
    except (ValueError, TypeError, UnicodeError):
        raise Failure("untrusted", sent=False) from None


def public(value):
    try:
        ip = ipaddress.ip_address(value)
        return (ip.is_global and not ip.is_multicast and not ip.is_unspecified and
                not ip.is_link_local and not ip.is_reserved and not getattr(ip, "ipv4_mapped", None) and
                not getattr(ip, "sixtofour", None) and not getattr(ip, "teredo", None) and
                not str(ip).startswith("64:ff9b:"))
    except ValueError:
        return False


def resolve(host, timeout):
    """Bound OS lookup time independently of socket timeouts.

    getaddrinfo does not honor the HTTPS socket's timeout. A late resolver
    never opens a connection and occupies one of a fixed number of slots.
    """
    if not RESOLVERS.acquire(blocking=False):
        raise Failure("busy",sent=False)
    done, result = Event(), []
    def lookup():
        try:
            result.append(socket.getaddrinfo(host,443,type=socket.SOCK_STREAM))
        except OSError:
            pass
        finally:
            RESOLVERS.release()
            done.set()
    try:
        Thread(target=lookup,daemon=True).start()
    except RuntimeError:
        RESOLVERS.release()
        raise Failure("busy",sent=False) from None
    if not done.wait(timeout):
        raise Failure("timeout",sent=False)
    if not result:
        raise Failure("offline", sent=False) from None
    return result[0]


def pin(host,timeout=4.):
    addresses = resolve(host,timeout)
    if not addresses or any(not public(row[4][0]) for row in addresses):
        raise Failure("untrusted", sent=False)
    return min(addresses, key=lambda a: a[0] != socket.AF_INET)


class Direct(http.client.HTTPSConnection):
    def connect(self):
        stop = time.monotonic()+self.timeout
        def remaining():
            left = stop-time.monotonic()
            if left<=0:
                raise Failure("timeout",sent=False)
            return left
        family, kind, proto, _, address = pin(self.host,remaining())
        sock = socket.socket(family, kind, proto)
        try:
            sock.settimeout(remaining())
            sock.connect(address)
            sock.settimeout(remaining())
            self.sock = self._context.wrap_socket(sock, server_hostname=self.host)
        except BaseException:
            sock.close()
            raise


def http_error(status, retry, data=None):
    if status == 429:
        raise Failure("limited", after=max(retry, 2), shared=True)
    if status in (401, 403):
        raise Failure("credentials" if status == 401 else "denied", shared=status == 401)
    if status in (402, 432):
        raise Failure("exhausted", after=retry, shared=True)
    if status in (408, 504):
        raise Failure("timeout", after=retry)
    if status in (404, 405, 410, 501):
        raise Failure("unsupported")
    if status >= 500:
        raise Failure("unavailable", after=retry)
    if status != 200:
        raise Failure("invalid" if 400 <= status < 500 else "untrusted")


def response_data(response, wire, stop, limit):
    declared = response.length
    if declared is not None and declared > limit:
        raise Failure("untrusted")
    chunks, length = [], 0
    while length <= limit:
        left = stop-time.monotonic()
        if left <= 0:
            raise Failure("timeout")
        if wire.fileno() >= 0:
            wire.settimeout(left)
        chunk = response.read1(min(65536, limit+1-length))
        if not chunk:
            break
        chunks.append(chunk)
        length += len(chunk)
    if length > limit:
        raise Failure("untrusted")
    # HTTPResponse.read1() can report EOF without raising IncompleteRead.
    if declared is not None and length!=declared:
        raise Failure("protocol")
    data = b"".join(chunks)
    coding = (response.getheader("Content-Encoding") or "identity").lower()
    if coding == "gzip":
        try:
            with gzip.GzipFile(fileobj=io.BytesIO(data)) as compressed:
                data = compressed.read(limit+1)
        except (EOFError,gzip.BadGzipFile,zlib.error):
            raise Failure("protocol") from None
    elif coding != "identity":
        raise Failure("protocol")
    if len(data) > limit:
        raise Failure("untrusted")
    return data


def fetch(url, timeout, *, hosts, headers=None, body=None, limit=1966080, raw=False, classify=None,
          media_type=None):
    """A single attempt. Even a same-host redirect needs a new authorized dispatch."""
    u = checked(url, hosts)
    if media_type is not None and (not raw or media_type not in ("application/json", "image/jpeg")):
        raise Failure("invalid", sent=False)
    stop = time.monotonic() + timeout
    conn = Direct(u.hostname, 443, timeout=timeout, context=CONTEXT)
    h = {"Accept-Encoding":"gzip", "User-Agent":AGENT, "Accept":"text/html" if raw else "application/json",
         **(headers or {})}
    if media_type:
        h["Accept"] = media_type
        if media_type == "image/jpeg":
            h["Accept-Encoding"] = "identity"
    payload = None
    if body is not None:
        payload = encode(body)
        h["Content-Type"] = "application/json"
    try:
        try:
            conn.connect()
        except ssl.SSLError:
            raise Failure("untrusted", sent=False) from None
        except TimeoutError:
            raise Failure("timeout", sent=False) from None
        except OSError:
            raise Failure("offline", sent=False) from None
        if time.monotonic() >= stop:
            raise Failure("timeout", sent=False)
        wire = conn.sock
        wire.settimeout(max(.05, stop-time.monotonic()))
        conn.request("GET" if payload is None else "POST", u.path + ("?" + u.query if u.query else ""), payload, h)
        response = conn.getresponse()
        retry = retry_after(response.getheader("Retry-After"))
        if 300 <= response.status < 400:
            try:
                target = urljoin(url, response.getheader("Location", ""))
                checked(target, hosts)
            except (ValueError,Failure):
                raise Failure("untrusted") from None
            raise Failure("unsupported")
        if response.status != 200 and (not classify or raw):
            http_error(response.status, retry)
        if media_type:
            content = (response.getheader("Content-Type") or "").partition(";")[0].strip().lower()
            coding = (response.getheader("Content-Encoding") or "identity").lower()
            if content != media_type or media_type == "image/jpeg" and coding != "identity":
                raise Failure("untrusted")
        try:
            data = response_data(response,wire,stop,limit)
            if raw:
                return data
            result = bounded(data, limit, depth=28)
            if not isinstance(result, dict):
                raise Failure("protocol")
        except (Failure, TimeoutError, OSError, http.client.HTTPException):
            # A provider may rate-limit with HTML, an array, or no body.
            # Malformed bodies never erase the HTTP signal or Retry-After.
            http_error(response.status, retry)
            raise
        if classify:
            classify(result, response.status, retry)
        http_error(response.status, retry)
        return result
    except (TimeoutError, Failure):
        raise
    except Exception:
        raise Failure("unavailable") from None
    finally:
        conn.close()


def endpoint(base, path, params):
    if not re.fullmatch(r"/[A-Za-z0-9.,_~-]+(?:/[A-Za-z0-9.,_~-]+)*/?", path) or ".." in path:
        raise Failure("invalid", sent=False)
    return base.rstrip("/") + path + ("?"+urlencode(params) if params else "")
