"""Loopback-only JSON surface. The API process never starts or cancels a workflow on disconnect."""
import http.client
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import logging
import re
import secrets
import sqlite3
import threading
import time
from urllib.parse import urlsplit

from . import places, segment
from .input import PRIVATE, validate_request
from .store import ACTIONS, KEY, LIMIT, SUMMARY, Obsolete, Problem, encode, fingerprint, require

PATH = re.compile(r"/v1/plans(?:/(pln_[0-9a-f]{32})(?:/([a-z]+))?)?")
TOKEN = re.compile(r"[a-f0-9]{64}")
LOG = logging.getLogger("travel.api")


def fields(items):
    obj = dict(items)
    require(len(obj) == len(items), 400, "duplicate_field")
    return obj


def cursor(query, key):
    if not query:
        return 0
    match = re.fullmatch(key+r"=([0-9]{1,19})", query)
    require(match and int(match[1]) < 1 << 63)
    return int(match[1])


class Limit:
    def __init__(self):
        self.lock = threading.Lock()
        self.buckets = {}

    def check(self, actor, cost):
        with self.lock:
            now = time.monotonic()
            if len(self.buckets) >= 4096:
                self.buckets = {k: v for k, v in self.buckets.items() if now-v[1] < 60}
            value, previous = self.buckets.get(actor, (160, now))
            current = min(160, value+(now-previous)*4)
            require(current >= cost, 429, "retry_later")
            self.buckets[actor] = (current-cost, now)


class Service:
    def __init__(self, store, gateway, atlas=None, check_live=True):
        self.store = store
        self.gateway = gateway
        self.atlas = atlas
        self.live = check_live
        self.limit = Limit()
        self.decoders = threading.BoundedSemaphore(2)
        self.comparisons = segment.Queue()
        self.place_slots = threading.BoundedSemaphore(4)

    def ready(self):
        return not self.live or self.store.healthy()

    def dispatch(self, http):
        store = self.store
        method = http.command
        u = urlsplit(http.path)
        require(not u.netloc and not u.scheme and not u.fragment)
        if method == "GET" and u.path == "/v1/health" and not u.query:
            ok = self.ready()
            return 200 if ok else 503, {"ok": ok, "api": 1}
        require(method in ("GET", "POST", "DELETE"), 405, "method")
        auth = http.one("Authorization")
        client = http.one("X-Client-Token")
        require(TOKEN.fullmatch(client), 401, "unauthorized")
        self.gateway.authorize(auth)
        if method == "POST" and u.path == "/v1/enroll" and not u.query:
            self.limit.check(store.scope("enroll", auth), 3)
            require(not http.json(1024))
            return 200, store.enroll(auth, client)
        token = http.one("X-Travel-Authorization")
        require(TOKEN.fullmatch(token), 401, "unauthorized")
        owner = store.identify(auth, client, token)
        self.limit.check(owner, 1 if method == "GET" else 4)
        if method == "POST" and u.path == "/v1/revoke" and not u.query:
            require(not http.json(1024))
            return 200, store.revoke(owner)
        if method == "POST" and u.path == "/v1/places" and not u.query:
            body = http.json(1024)
            require(self.place_slots.acquire(blocking=False), 429, "lookup_busy")
            try:
                return 200, places.lookup(store, self.atlas, owner, body)
            except Obsolete:
                raise Problem(403, "revoked") from None
            finally:
                self.place_slots.release()
        path = PATH.fullmatch(u.path)
        require(path, 404, "not_found")
        pid, action = path.groups()
        if action == "preflight" and pid:
            from .preflight import command
            require(not u.query)
            if method == "GET":
                return 200, command(store, owner, pid)
            require(method == "POST", 405, "method")
            idem = http.one("Idempotency-Key")
            require(KEY.fullmatch(idem), 400, "idempotency_required")
            return 200, command(store, owner, pid, idem, http.json(1024))
        if action == "album" and pid:
            from .album import album, artwork, control
            if u.query:
                match = re.fullmatch(r"image=([a-f0-9]{64})&digest=([a-f0-9]{64})", u.query)
                require(method == "GET" and match)
                return 200, artwork(store, owner, pid, *match.groups())
            if method == "GET":
                return 200, album(store, owner, pid)
            require(method == "POST", 405, "method")
            idem = http.one("Idempotency-Key")
            require(KEY.fullmatch(idem), 400, "idempotency_required")
            return 200, control(store, owner, pid, idem, http.json(1024), auth)
        if method == "GET":
            require(action in (None, "events", "result"), 404, "not_found")
            if pid and action != "events":
                require(not u.query)
            return 200, store.read(owner, pid, action, cursor(u.query, "after" if pid else "before"))
        require(not u.query)
        if method == "DELETE":
            require(pid and not action, 404, "not_found")
            return 200, store.delete(owner, pid)
        idem = http.one("Idempotency-Key")
        require(KEY.fullmatch(idem), 400, "idempotency_required")
        if not pid:
            require(self.decoders.acquire(blocking=False), 429, "upload_busy")
            try:
                body = http.json(LIMIT)
                require(body.get("sessionId") == http.one("session-id"), 400, "session_mismatch")
                sig = fingerprint(body)
                with store.db() as db:
                    r = db.execute("SELECT "+SUMMARY+" FROM plans WHERE owner=? AND idem=?",
                                   (owner, store.scope("idem", owner, idem))).fetchone()
                    if r:
                        require(r["sig"] == sig, 409, "idempotency_conflict")
                        return 200, store.view(db, r)
                valid = validate_request(body)
                require(self.ready(), 503, "worker_unavailable")
                if valid["routes"] and self.atlas is not None:
                    try:
                        usable = self.atlas.health().get("status") == "ready"
                    except Exception:
                        usable = False
                    if not usable:
                        # Keep the wire signature and original model permission.
                        # A later index recovery cannot opt this job back into
                        # paid imagery or silently start another request.
                        valid.update(routes=False, indexUnavailable=True)
                        valid.pop("media", None)
                        valid.pop("artLimit", None)
                return store.new(owner, auth, idem, valid, sig)
            finally:
                self.decoders.release()
        if action == "segment":
            body = http.json(1024)
            try:
                with self.comparisons.slot(owner, pid, body) as waiting:
                    return 200, segment.lookup(store, self.atlas, owner, pid, idem, body, replay_only=waiting)
            except Obsolete:
                raise Problem(409, "segment_changed") from None
        require(action in ACTIONS, 404, "not_found")
        body = http.json(24576)
        if action == "supplement":
            require(set(body) <= {"text", "answerTo"} and isinstance(body.get("text"), str)
                    and not PRIVATE.search(body["text"]) and type(body.get("answerTo", 0)) is int)
        elif action == "pause":
            require(set(body) <= {"interrupt"} and type(body.get("interrupt", False)) is bool)
        else:
            require(not body)
        return 200, store.command(owner, auth, pid, action, idem, body)


class Handler(BaseHTTPRequestHandler):
    server_version = "Travel"
    sys_version = ""
    protocol_version = "HTTP/1.0"

    def setup(self):
        self.request.settimeout(35)
        super().setup()

    def log_message(self, *args):
        pass

    def one(self, name):
        values = self.headers.get_all(name, [])
        require(len(values) <= 1)
        return values[0] if values else ""

    def json(self, limit):
        require(not self.one("Transfer-Encoding") and not self.one("Content-Encoding"))
        require(self.one("Content-Type").split(";", 1)[0].lower().strip() == "application/json",
                415, "content_type")
        length = self.one("Content-Length")
        require(re.fullmatch("[0-9]{1,10}", length))
        require(0 < int(length) <= limit, 413, "body_size")
        raw = self.rfile.read(int(length))
        require(len(raw) == int(length), 400, "truncated")
        obj = json.loads(raw.decode("utf-8"), object_pairs_hook=fields)
        require(isinstance(obj, dict))
        return obj

    def handle_json(self):
        try:
            status, data = self.server.service.dispatch(self)
        except Problem as exc:
            status, data = exc.status, {"error": exc.code}
        except (TypeError, ValueError, UnicodeError, RecursionError, OverflowError):
            status, data = 400, {"error": "invalid_request"}
        except (OSError, sqlite3.Error, http.client.HTTPException):
            status, data = 503, {"error": "unavailable"}
        except Exception as exc:
            LOG.error("api_error type=%s", type(exc).__name__)
            status, data = 500, {"error": "internal"}
        try:
            raw = encode(data)
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Cache-Control", "no-store")
            self.send_header("Content-Length", str(len(raw)))
            self.send_header("X-Content-Type-Options", "nosniff")
            if status in (429, 503):
                self.send_header("Retry-After", "8")
            self.end_headers()
            self.wfile.write(raw)
        except OSError:
            pass

    do_GET = do_POST = do_DELETE = handle_json


class Server(ThreadingHTTPServer):
    request_queue_size = 48

    def __init__(self, service, port=18783):
        self.service = service
        super().__init__(("127.0.0.1", port), Handler)

    def handle_error(self, request, client_address):
        LOG.warning("transport_error")

