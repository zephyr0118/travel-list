"""Validate attachments before acknowledgment. All fetched material is untrusted."""
import base64
import hashlib
import io
import re
import unicodedata
from datetime import date
from urllib.parse import urlsplit, urlunsplit

from .gateway import MODELS
from .store import LIMIT, Problem, encode, require

PRIVATE = re.compile(r"(?i)(?:authorization|cookie|x-client-token|api[_-]?key|"
                     r"xsec[_-]?token|access[_-]?token|session[_-]?id|refresh[_-]?token)\s*(?:%3d|[:：=])|(?:sk-|along_|ghp_)[a-z0-9_-]{16,}")
NAME = re.compile(r"[\w-]{1,96}", re.ASCII)
# Keep only public provenance. A separate, authorized reader may later handle a supported path.
NOTE_HOSTS = {"xhslink.com", "www.xhslink.com", "xiaohongshu.com", "www.xiaohongshu.com",
              "www.rednote.com", "m.xiaohongshu.com"}
INJECTION = re.compile(r"(?i)(?:ignore.{0,25}(?:instructions|system|developer)|忽略.{0,20}(?:规则|指令|系统)|"
                       r"显示.{0,12}(?:密钥|密码|令牌)|发送.{0,10}(?:口令|验证码)|system\s*:|<\|)")


def note_url(raw):
    require(isinstance(raw, str) and len(raw) <= 2048 and not re.search(r"[\s\\\x00-\x1f]", raw))
    u = urlsplit(raw)
    require(u.scheme in {"http", "https"} and u.netloc.lower() in NOTE_HOSTS, 400, "note_origin")
    require(re.fullmatch(r"/[a-zA-Z0-9_/-]{3,320}", u.path), 400, "note_path")
    return urlunsplit(("https", u.hostname, u.path, "", ""))


def selected_notes(notes):
    require(isinstance(notes, list) and len(notes) <= 32, 413, "notes_limit")
    result, seen, total = [], set(), 0
    for n in notes:
        require(isinstance(n, dict))
        url = note_url(n["url"]) if n.get("url") else ""
        text, title = n.get("text", ""), n.get("title") or ""
        require(type(text) is str and type(title) is str and len(title) <= 240)
        require((text.strip() or url) and not PRIVATE.search(text+title))
        total += len(text)
        require(total <= 360000, 413, "notes_limit")
        text = re.sub(r"(?i)(?:https?|file|javascript|content|intent|data)://\S+", "", text)
        lines, flagged = [], False
        for line in re.split(r"[\n\r]+", text.strip()):
            if INJECTION.search(line):
                flagged = True
                continue
            lines.append(line.strip())
        text = "\n".join(lines)
        sig = re.sub(r"\s+", "", unicodedata.normalize("NFKC", text)).lower() or url
        if sig in seen:
            continue
        seen.add(sig)
        result.append(dict(title=title if not INJECTION.search(title) else "",
                           text=text, url=url, filtered=flagged))
    return result


def decode_images(images):
    from PIL import Image, ImageOps, UnidentifiedImageError
    require(type(images) is list and len(images) <= 48, 413, "image_count")
    cleaned, seen, pixels = [], set(), 0
    for value in images:
        require(isinstance(value, str) and value.startswith("data:image/jpeg;base64,"))
        try:
            raw = base64.b64decode(value.split(",", 1)[1], validate=True)
            require(100 <= len(raw) <= 8 * 1024**2, 413, "image_size")
            key = hashlib.sha256(raw).digest()
            if key in seen:
                continue
            seen.add(key)
            with Image.open(io.BytesIO(raw), formats=["JPEG"]) as im:
                pixels += im.width * im.height
                require(16 <= min(im.size) and max(im.size) <= 8192 and im.width*im.height <= 12_000_000
                        and pixels <= 75_000_000, 413, "image_dimensions")
                im.load()
                img = ImageOps.exif_transpose(im).convert("RGB")
                img.thumbnail((2048, 2600), Image.Resampling.LANCZOS)
                buffer = io.BytesIO()
                img.save(buffer, "JPEG", quality=86, optimize=True)
                cleaned.append("data:image/jpeg;base64," + base64.b64encode(buffer.getvalue()).decode())
        except (ValueError, OSError, UnidentifiedImageError, Image.DecompressionBombError):
            raise Problem(400, "invalid_attachment") from None
    return cleaned


def validate_request(obj):
    require(isinstance(obj, dict))
    fields = {"sessionId", "question", "date", "intent", "model", "search", "routes", "refresh",
              "tripId", "baseVersion", "notes", "base", "images", "media"}
    require(not set(obj) - fields)
    q = obj.get("question")
    require(isinstance(q, str) and 1 <= len(q.strip()) <= 125000 and not PRIVATE.search(q))
    require(isinstance(obj.get("sessionId"), str) and NAME.fullmatch(obj["sessionId"]))
    require(isinstance(obj.get("date"), str) and date.fromisoformat(obj["date"]).isoformat()==obj["date"])
    for key in ("tripId", "baseVersion"):
        if key in obj:
            require(isinstance(obj[key], str) and NAME.fullmatch(obj[key]))
    require(obj.get("intent", "plan") in ("plan", "revise", "preview"))
    require(obj.get("model", "auto") in ("auto", *MODELS))
    for key in ("search", "routes", "refresh"):
        require(type(obj.get(key, False)) is bool)
    body = dict(obj)
    body["routes"] = bool(body.get("routes") and body.get("search"))
    if "media" in body:
        require(body["routes"] and body["media"] in ("real", "illustrated", "complete"))
        # Editing an existing trip never implicitly authorises a new artwork.
        if (body.get("intent", "plan") != "plan" or
                any(key in body for key in ("tripId", "baseVersion", "base", "images", "notes"))):
            body["media"] = "real"
    if "base" in body:
        base = body["base"]
        require(isinstance(base, dict) and isinstance(base.get("days"), list) and 0 < len(base["days"]) <= 366)
        ids, days = set(), set()
        for day in base["days"]:
            require(isinstance(day, dict) and isinstance(day.get("items"), list) and len(day["items"]) <= 256)
            require(type(day.get("dayIndex")) is int and 1 <= day["dayIndex"] <= 366
                    and day["dayIndex"] not in days)
            days.add(day["dayIndex"])
            for item in day["items"]:
                require(isinstance(item, dict) and isinstance(item.get("title"), str) and item["title"].strip())
                require(isinstance(item.get("id"), str) and NAME.fullmatch(item["id"]) and item["id"] not in ids,
                        400, "invalid_stop_id")
                require(type(item.get("locked", False)) is bool)
                ids.add(item["id"])
        require(len(encode(base)) < 1100000 and not PRIVATE.search(encode(base).decode()))
    body["notes"] = selected_notes(body.get("notes", []))
    require(isinstance(body.get("images", []), list))
    body["images"] = decode_images(body["images"]) if body.get("images") else []
    require(len(encode(body)) <= LIMIT - 128 * 1024, 413, "attachment_size")
    return body

