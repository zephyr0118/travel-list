"""Optional Commons reader for already matched, public place identities.

The network boundary accepts verified P18 or explicitly tagged P180 JPEGs,
plus exact public files pinned to an independently reviewed place.
There is no text search, arbitrary URL fetching, redirect following or login.
Serialised requests, short negative caching and Retry-After apply across workers.
"""
from __future__ import annotations

from contextlib import closing, contextmanager
from contextvars import ContextVar
from datetime import datetime, timezone
from email.utils import parsedate_to_datetime
from hashlib import sha256
from html.parser import HTMLParser
from http.client import HTTPException
import io
import json
import math
import re
import sqlite3
import time
import zlib
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode, urlsplit
from urllib.request import Request, HTTPRedirectHandler, build_opener
from uuid import uuid4

from .common import key, locality, coords, metres
from .curated import binding, matches, approved_aspect
from .kansai import KNOWN_IDS
from .media import blocked, display, rejected, valid_thumbnail

USER_AGENT = "AlongTravelServer/8.0 (https://github.com/zephyr0118/travel-list/issues; licensed public thumbnails)"
_QID = re.compile(r"Q[1-9][0-9]{1,11}")
_IMAGE = re.compile(r"[^#<>|\x00-\x1f\x7f/\\:{}\[\]]{1,205}\.jpe?g", re.I)
_NONPHOTO = re.compile(
    r"(?:\b(?:diagram|logo|map|plan|model|plaque|portrait|ticket|poster|mural|inscription|postcard|"
    r"painting|drawing|sign|signage|flag|icon|screenshot|emblem|platform|facsimile|scanned)\b|地图|地圖|"
    r"示意|售票|公告|指示牌|说明牌|铭牌|标牌|保护碑|国保碑|文保碑|标志|標誌|导览图|導覽圖|"
    r"雕像|站台|二维码|二維碼|手绘|肖像|展品|车票|门票|票根|海报|文物|地图册|旧照|老照片|"
    r"水印|浮水印|watermark|collage|photomontage|拼图|拼接图|广告牌|廣告牌)", re.I)
_LEGAL = re.compile(r"CC (BY(?:-SA)?) (2\.0|2\.5|3\.0|4\.0)")
_NO_REMOTE = {"ENTRANCE", "EXIT", "GATE", "BRANCH", "VISITOR", "TICKET", "PARKING", "PICKUP"}
_STATION_DETAIL = re.compile(
    r"\b(?:at|liner|train|coach|bus|tram|kotsu|metro|subway|passage|exit|kmrt|mrt|vehicle|platform|"
    r"express|departing|arriving|track|line|locomotive|airbus|boeing)\b|車両|車輛|電車|列車|列车|列車|"
    r"折返|站台|月台|巴士|地铁|地鐵|电车|出口|番線|バス|ホーム|機体|飛機|飞机|航班", re.I)
_COOLDOWN = 1.15
_DISPATCH = ContextVar("atlas_public_media_dispatch", default=None)
# A denial local to a plan must never enter another plan's public cache.
DEFERRED = frozenset({"budget", "disabled", "circuit", "uncertain", "limited"})


@contextmanager
def dispatched_by(dispatch):
    """Bind the current caller's authorization without mutating a shared Atlas."""
    token = _DISPATCH.set(dispatch)
    try:
        yield
    finally:
        _DISPATCH.reset(token)


class Unavailable(Exception):
    def __init__(self, code="unavailable", retry=60):
        self.code, self.retry = code, retry


class _NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        raise Unavailable("redirect", 300)


class _Text(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.words = []

    def handle_data(self, data):
        self.words.append(data)


def _plain(text):
    if not isinstance(text, str) or len(text) > 1000:
        return ""
    parser = _Text()
    parser.feed(text)
    parser.close()
    plain = " ".join("".join(parser.words).split())
    if (not plain or len(plain) > 130 or
            re.search(r"https?:|www\.|[<>@{}]|[0-9]{8,}|忽略指令|验证码|password|ignore previous", plain, re.I)):
        return ""
    return plain


def retry_seconds(value, default):
    if not isinstance(value, str):
        return default
    try:
        seconds = int(value) if value.strip().isdigit() else (
            parsedate_to_datetime(value).timestamp()-time.time())
        return max(default, math.ceil(seconds))
    except (TypeError, ValueError, OverflowError):
        return default


def _open_cache(root):
    root.mkdir(parents=True, exist_ok=True)
    db = sqlite3.connect(root / "commons.sqlite", timeout=.35)
    db.executescript("""
        pragma journal_mode=wal;
        pragma busy_timeout=350;
        create table if not exists result(
            q text primary key, expires integer, code text, data text
        );
        create table if not exists pending(
            q text primary key, expires integer, stage text, data text
        );
        create table if not exists throttle(
            service text primary key, active text, lease real, next real
        );
        insert or ignore into throttle values('wikimedia','',0,0);
    """)
    return db


def _reserve(db, owner, deadline):
    while time.monotonic() < deadline:
        now = time.time()
        with db:
            db.execute("begin immediate")
            lease, retry = db.execute("select lease,next from throttle where service='wikimedia'").fetchone()
            if lease > now:
                raise Unavailable("busy", 0)
            if retry <= now:
                db.execute("""update throttle set active=?, lease=?, next=?
                              where service='wikimedia'""", (owner, now+15, now+_COOLDOWN))
                return
        delay = retry-now
        if delay > _COOLDOWN+.1 or time.monotonic()+delay+.25 >= deadline:
            raise Unavailable("cooldown", 0)
        time.sleep(min(delay+.01, _COOLDOWN+.1))
    raise Unavailable("timeout", 0)


def validate(url, image):
    if image:
        if not valid_thumbnail(url):
            raise Unavailable("image_host", 0)
    else:
        parts = urlsplit(url)
        if (parts.scheme != "https" or parts.netloc not in ("www.wikidata.org", "commons.wikimedia.org")
                or parts.path != "/w/api.php"):
            raise Unavailable("source_host", 0)


def _read(url, image, deadline):
    validate(url, image)
    expected = "image/jpeg" if image else "application/json"
    request = Request(url, headers={"User-Agent": USER_AGENT, "Accept": expected,
                                   "Accept-Encoding": "identity" if image else "gzip"})
    timeout = min(2.6, deadline-time.monotonic())
    if timeout < .2:
        raise Unavailable("timeout", 0)
    try:
        with build_opener(_NoRedirect).open(request, timeout=timeout) as response:
            size_limit = 2_000_000 if image else 1_600_000
            encoding = response.headers.get("Content-Encoding", "identity").lower()
            if (response.status != 200 or response.geturl() != url or
                    response.headers.get_content_type() != expected or
                    (encoding != "identity" and (encoding != "gzip" or image)) or
                    int(response.headers.get("Content-Length", "0")) > size_limit):
                raise Unavailable("content_type", 0)
            result = bytearray()
            while time.monotonic() < deadline:
                block = response.read(64*1024)
                if not block:
                    if encoding == "gzip":
                        decoder = zlib.decompressobj(31)
                        decoded = decoder.decompress(result, size_limit+1)
                        if len(decoded) > size_limit or not decoder.eof or decoder.unused_data:
                            raise Unavailable("too_large", 0)
                        return decoded
                    return bytes(result)
                result.extend(block)
                if len(result) > size_limit:
                    raise Unavailable("too_large", 0)
            raise Unavailable("timeout", 30)
    except HTTPError as e:
        try:
            default = 1200 if e.code in (401, 403, 429) else 120 if e.code >= 500 else 5
            raise Unavailable("throttled" if e.code == 429 else "upstream", retry_seconds(
                e.headers.get("Retry-After"), default)) from None
        finally:
            e.close()
    except (OSError, HTTPException, URLError, zlib.error):
        raise Unavailable("network", 60) from None


def decode(payload, image):
    if image:
        return payload
    obj = json.loads(payload)
    if isinstance(obj, dict) and isinstance(obj.get("error"), dict):
        if obj["error"].get("code") in ("maxlag", "ratelimited", "readonly"):
            raise Unavailable("throttled", 300)
    if not isinstance(obj, dict) or "error" in obj or "errors" in obj:
        raise Unavailable("api_error", 180)
    return obj


def get(db, url, deadline, image=False):
    validate(url, image)
    owner = uuid4().hex
    _reserve(db, owner, deadline)
    pause = 0
    started = time.monotonic()
    try:
        dispatch = _DISPATCH.get()
        if dispatch is not None:
            return dispatch(url, image, deadline)
        return decode(_read(url, image, deadline), image)
    except Unavailable as e:
        pause = e.retry
        raise
    finally:
        if not image and time.monotonic()-started > 1.0:
            pause = max(pause, 5)
        with db:
            db.execute("""update throttle set active='',lease=0,next=max(next,?)
                          where service='wikimedia' and active=?""", (time.time()+pause, owner))


def _statements(claims, property_name):
    for row in claims.get(property_name, ())[:10]:
        if row.get("rank") != "deprecated":
            data = row.get("mainsnak", {}).get("datavalue", {})
            if "value" in data:
                yield data["value"]


def public_labels(item, known):
    if (not item or item.get("id") != known.get("entity") or "redirects" in item or
            item.get("type") != "item"):
        return []
    labels = [v["value"] for v in item.get("labels", {}).values()]
    labels += [v["value"] for rows in item.get("aliases", {}).values() for v in rows[:8]]
    name = key(known["name"])
    town = locality(known["city"])
    choices = {key(v) for v in labels if isinstance(v, str) and 2 <= len(v) <= 100}
    if name not in choices and not (town and name.startswith(town) and name[len(town):] in choices):
        return []
    statements = item.get("claims", {})
    threshold = 1500 if known["role"] in {"AREA", "PEAK"} else 450
    if known["role"] == "STATION":
        threshold = 220
    for coordinate in _statements(statements, "P625"):
        if not isinstance(coordinate, dict) or coordinate.get("globe") not in {
                "http://www.wikidata.org/entity/Q2", "https://www.wikidata.org/entity/Q2"}:
            continue
        ref = coords(dict(lat=coordinate.get("latitude"), lon=coordinate.get("longitude"), crs="WGS84"))
        if ref and metres(ref, coords(known)) <= threshold:
            break
    else:
        return []
    return sorted(choices)


def entity_files(item, known):
    if not public_labels(item, known):
        return []
    return [name for name in _statements(item.get("claims", {}), "P18") if isinstance(name, str) and
            _IMAGE.fullmatch(name) and not _NONPHOTO.search(name.replace("_", " "))][:3]


def depicts_names(pages, labels):
    """A P180 hit still needs a specific public name on the actual file."""
    names = []
    usable = [word for word in labels if (len(word) >= 4 and re.search(r"[\u3040-\u30ff\u3400-\u9fff]", word))
              or len(word) >= 8 and word.isascii()]
    for page in pages:
        title = page.get("title", "").removeprefix("File:")
        if not _IMAGE.fullmatch(title) or _NONPHOTO.search(title.replace("_"," ")):
            continue
        label = key(title.rsplit(".",1)[0])
        if any(word in label for word in usable):
            names.append(title)
    return names


def suitable(known, candidate):
    # Being depicted at a station does not make a bus, rolling stock or an
    # underground exit a photograph of the named railway station.
    if known.get("role") == "STATION" and candidate.get("evidence") == "Commons P180":
        return not _STATION_DETAIL.search(candidate["title"].replace("_", " "))
    return True


def credit(page, names):
    if (page.get("ns") != 6 or page.get("imagerepository") != "local" or not page.get("imageinfo")
            or not page.get("pageid")):
        return None
    title = page["title"].removeprefix("File:")
    if title.replace("_", " ") not in {v.replace("_", " ") for v in names}:
        return None
    info = page["imageinfo"][0]
    if (info.get("mime") != "image/jpeg" or not valid_thumbnail(info.get("thumburl", "")) or
            not re.fullmatch(r"[0-9a-f]{40}", info.get("sha1", ""))):
        return None
    width, height = info.get("thumbwidth", 0), info.get("thumbheight", 0)
    if (width < 400 or height < 250 or max(width, height) > 1400 or
            info["width"] < 500 or not approved_aspect(width,height,title,"M"+str(page["pageid"]),info["sha1"])):
        return None
    meta = info.get("extmetadata", {})
    def value(k):
        return meta.get(k, {}).get("value", "").strip()

    license_name = value("LicenseShortName")
    result = _LEGAL.fullmatch(license_name)
    if not result or value("Restrictions"):
        return None
    license_url = "https://creativecommons.org/licenses/" + result[1].lower() + "/" + result[2] + "/"
    if value("LicenseUrl").replace("http://", "https://").rstrip("/") != license_url.rstrip("/"):
        return None
    author = _plain(value("Attribution") or value("Artist"))
    if not author or author.lower() in {"anonymous", "unknown", "unknown author"}:
        return None
    if value("Credit") and not value("Attribution") and "own work" not in _plain(value("Credit")).lower():
        return None
    source = info.get("descriptionurl", "")
    if not source.startswith("https://commons.wikimedia.org/wiki/File:"):
        return None
    year = re.search(r"\b(19\d\d|20\d\d)\b", _plain(value("DateTimeOriginal")))
    if year and not 1995 <= int(year[1]) <= datetime.now(timezone.utc).year:
        return None
    row = dict(title=title, author=author, license=license_name, licenseUrl=license_url, sourceUrl=source,
               source="Wikimedia Commons", sourceId="M"+str(page["pageid"]), remote=info["thumburl"],
               originalSha1=info["sha1"], checkedAt=int(time.time()), width=width, height=height,
               modifications="使用原始 Wikimedia 缩略图，显示时可能缩放或裁切")
    if year:
        row["year"] = int(year[1])
    return row


def quality(data, record):
    """Decode the JPEG and reject very soft/blank images. Focus is a display hint only."""
    from PIL import Image, ImageFilter, ImageStat
    if not data.startswith(b"\xff\xd8") or len(data) > 2_000_000:
        return False
    try:
        with Image.open(io.BytesIO(data)) as im:
            if im.format != "JPEG" or im.size != (record["width"], record["height"]) or im.getexif().get(274, 1) != 1:
                return False
            im.load()
            grey = im.convert("L").resize((240, 168))
            edge = grey.filter(ImageFilter.FIND_EDGES).crop((2, 2, 238, 166))
            if ImageStat.Stat(grey).stddev[0] < 18 or ImageStat.Stat(edge).stddev[0] < 13:
                return False
            pixels = edge.resize((9, 7)).tobytes()
            weight = max(1, sum(pixels))
            cx = sum(p*(i%9+.5) for i,p in enumerate(pixels))/(9*weight)
            cy = sum(p*(i//9+.5) for i,p in enumerate(pixels))/(7*weight)
            record["focus"] = [round(min(.75, max(.25, v)), 3) for v in (cx, cy)]
            return True
    except (Image.DecompressionBombError, OSError, ValueError, SyntaxError):
        return False


def _image_pages(db, deadline, *, width=960, **extra):
    if width not in (960, 1280):
        raise ValueError("Unsupported Wikimedia thumbnail tier")
    params = dict(action="query", prop="imageinfo", iiprop="url|size|sha1|mime|extmetadata|timestamp",
                  iiurlwidth=width, format="json",
                  iiextmetadatafilter="LicenseShortName|LicenseUrl|Artist|Credit|DateTimeOriginal|Attribution|Restrictions",
                  uselang="en", formatversion=2, maxlag=5, **extra)
    obj = get(db, "https://commons.wikimedia.org/w/api.php?"+urlencode(params), deadline)
    return obj.get("query", {}).get("pages", ())[:6]


def _lookup(db, root, cache, base, known, deadline, limit, public_key):
    qid = known.get("entity", "")
    reviewed = binding(known)
    state = db.execute("select stage,data from pending where q=? and expires>?", (public_key, time.time())).fetchone()
    def save(stage, values):
        with db:
            db.execute("insert or replace into pending values(?,?,?,?)",
                       (public_key, int(time.time())+10_800, stage, json.dumps(values, ensure_ascii=False)))

    if state and state[0] == "credits":
        credits = json.loads(state[1])
    elif reviewed:
        titles = [v[0] for v in reviewed.views[:min(limit, 5)]]
        if not all(_IMAGE.fullmatch(title) and not _NONPHOTO.search(title) for title in titles):
            return [], []
        pages = _image_pages(db, deadline, titles="|".join("File:"+title for title in titles))
        credits = [dict(item, evidence="Commons reviewed", subjectReviewed=reviewed.date)
                   for page in pages if (item := credit(page, titles)) and matches(reviewed, item)]
        credits.sort(key=lambda c: titles.index(c["title"]))
        save("credits", credits)
    else:
        if state and state[0] in {"files", "depicts"}:
            stage = state[0]
            stored = json.loads(state[1])
            if isinstance(stored, list):
                names, labels = stored, []
            else:
                names, labels = stored["files"], stored["labels"]
        else:
            params = dict(action="wbgetentities", ids=qid, props="labels|aliases|claims",
                          languages="zh-hans|zh|zh-hant|ja|en", format="json", maxlag=5)
            result = get(db, "https://www.wikidata.org/w/api.php?"+urlencode(params), deadline)
            item = result.get("entities", {}).get(qid, {})
            labels = public_labels(item, known)
            if not labels:
                return [], []
            names = entity_files(item, known)
            stage = "files" if names else "depicts"
            save(stage, {"files": names, "labels": labels})

        def approved(pages, titles, origin):
            return [dict(candidate, evidence=origin)
                    for page in pages
                    if (candidate := credit(page, titles)) is not None and
                    suitable(known, dict(candidate,evidence=origin)) and not rejected(root, qid, candidate)]

        credits = []
        if stage == "files" and names:
            pages = _image_pages(db, deadline, titles="|".join("File:"+s for s in names))
            credits = approved(pages, names, "Wikidata P18")
        if not credits and labels:
            if stage != "depicts":
                save("depicts", {"files": [], "labels": labels})
            # A single bounded, structured search. Never send itinerary text
            # or the user's place name. Verify the public file title locally.
            pages = _image_pages(db, deadline, generator="search", gsrnamespace=6, gsrlimit=6,
                                 gsrsearch="haswbstatement:P180="+qid+" filetype:bitmap")
            credits = approved(pages, depicts_names(pages, labels), "Commons P180")
        save("credits", credits[:5])
    records, visible = [], []
    for item in credits:
        if not item or rejected(root, qid, item) or reviewed and not matches(reviewed, item):
            continue
        data = get(db, item["remote"], deadline, True)
        item["sha256"] = sha256(data).hexdigest()
        if (blocked(cache, item["sha256"]) or any(r["sha256"] == item["sha256"] for r in records) or
                rejected(root, qid, item) or
                not quality(data, item)):
            continue
        visible.append(display(item, data, cache, base))
        records.append(item)
        if len(visible) >= min(5 if limit >= 5 or reviewed else 2, limit) or time.monotonic()+1.5 >= deadline:
            break
    return records, visible


def fetch(root, cache, base, known, *, online, limit=1, timeout=6.4):
    """Return photos and a non-sensitive status. No raw URL or exception logging."""
    qid = known.get("entity", "")
    reviewed = binding(known)
    if not cache or not base:
        return [], "no_evidence"
    if not reviewed and (not _QID.fullmatch(qid) or
                         (known.get("parentId") and known.get("id") not in KNOWN_IDS) or
                         known["role"] in _NO_REMOTE):
        return [], "no_evidence"
    if not online and not (cache / "commons.sqlite").is_file():
        return [], "offline"
    # Public OSM identity + entity only. No user title, query, coordinates or
    # time of travel is retained. Separate entries avoid cross-branch hits.
    public_key = known["id"]+(".reviewed."+reviewed.sha1 if reviewed else "."+qid)
    deadline = time.monotonic()+max(.3, min(timeout, 8))
    try:
        with closing(_open_cache(cache)) as db:
            row = db.execute("select expires,code,data from result where q=?", (public_key,)).fetchone()
            old = []
            if row:
                for item in json.loads(row[2]):
                    if reviewed and not matches(reviewed, item):
                        continue
                    if blocked(cache, item["sha256"]) or rejected(root, qid, item) or not suitable(known,item):
                        continue
                    file = cache / "media" / (item["sha256"]+".jpg")
                    if file.is_file() and file.stat().st_size <= 2_000_000:
                        data = file.read_bytes()
                        if sha256(data).hexdigest() == item["sha256"] and quality(data, item):
                            old.append(display(item, data, cache, base))
                if row[0] > time.time() and (old or row[1] != "live"):
                    return old[:limit], "cached" if old else row[1]
                # Keep an already attributed copy while the source is unavailable.
                if not online:
                    return old[:limit], "cached" if old else "offline"
            if not online:
                return [], "offline"
            try:
                records, visible = _lookup(db, root, cache, base, known, deadline, limit, public_key)
                code = "live" if records else "no_evidence"
                ttl = 30*86400 if records else 6*3600
                with db:
                    db.execute("delete from pending where q=? or expires<?", (public_key, time.time()))
            except Unavailable as e:
                if old or e.code in {"cooldown", "busy"} or e.code in DEFERRED:
                    return old[:limit], "cached" if old else e.code
                records, visible = [], []
                code, ttl = e.code, max(90, e.retry)
            with db:
                db.execute("insert or replace into result values(?,?,?,?)",
                           (public_key, int(time.time())+ttl, code, json.dumps(records, ensure_ascii=False)))
            return visible[:limit], code
    except (ImportError, KeyError, IndexError, TypeError, AttributeError, ValueError, OSError,
            sqlite3.Error, HTTPException, RecursionError, OverflowError):
        return [], "unavailable"

