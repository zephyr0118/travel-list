"""Attributed public photographs. Never look up an arbitrary URL or a trip label."""
from __future__ import annotations

import csv
from datetime import datetime
from functools import lru_cache
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import tempfile
import threading
import time
from urllib.parse import urlsplit, parse_qsl

from .common import coords, key, locality, metres, SOURCE_COMMIT
from .places import by_id, canonical, point

_ATTRS = {"title", "author", "license", "licenseUrl", "sourceUrl", "modifications", "source",
          "width", "height", "sha256", "year", "sourceId", "originalSha1", "focus", "evidence", "subjectReviewed"}
_DIGEST = re.compile(r"[0-9a-f]{64}")


def valid_base(url):
    if (not isinstance(url, str) or len(url) > 2048 or
            re.search(r"[\s\\\x00-\x1f\x7f]|(?:^|/)\.\.(?:/|$)", url)):
        return False
    try:
        parsed = urlsplit(url)
        return bool(parsed.scheme == "https" and parsed.hostname and parsed.port != 0 and
                    "@" not in parsed.netloc and not parsed.query and not parsed.fragment)
    except ValueError:
        return False


def https(url, domains):
    if not isinstance(url, str) or len(url) > 2048:
        return False
    return valid_base(url) and urlsplit(url).netloc in domains


def valid_thumbnail(url):
    if not isinstance(url, str) or len(url) > 2048:
        return False
    try:
        parts = urlsplit(url)
        fields = parse_qsl(parts.query, keep_blank_values=True, strict_parsing=True, max_num_fields=3)
    except ValueError:
        return False
    if (parts.netloc not in {"upload.wikimedia.org", "thumb.wikimedia.org"} or parts.scheme != "https" or
            parts.fragment or not parts.path.startswith("/wikipedia/commons/thumb/") or
            not parts.path.lower().endswith((".jpg", ".jpeg")) or re.search(r"\s|\.\.|\\|[\x00-\x1f]", url)):
        return False
    allowed = {"utm_source": "commons.wikimedia.org", "utm_campaign": "imageinfo", "utm_content": "thumbnail"}
    return not parts.query or dict(fields) == allowed


def blocked(cache: Path | None, fingerprint: str):
    """Deployment-local revocation marker independent of immutable source updates."""
    return not _DIGEST.fullmatch(fingerprint) or bool(cache and (cache / "blocked" / fingerprint).exists())


_writers = [threading.Lock() for _ in range(32)]


def publish(cache: Path, data: bytes, fingerprint: str):
    # A parallel repair of a corrupt file may keep a Windows read handle
    # open across replace(). Bound the lock set independently of cache size.
    with _writers[hash(fingerprint) % len(_writers)]:
        _publish(cache, data, fingerprint)


def _publish(cache: Path, data: bytes, fingerprint: str):
    if blocked(cache, fingerprint) or sha256(data).hexdigest() != fingerprint:
        raise ValueError("Invalid picture fingerprint")
    directory = cache / "media"
    directory.mkdir(parents=True, exist_ok=True, mode=0o755)
    file = directory / (fingerprint + ".jpg")
    if file.exists() and file.stat().st_size == len(data) and sha256(file.read_bytes()).hexdigest() == fingerprint:
        return
    # Several workers may request the same picture. A reader sees an intact
    # old image or the new bytes, never a partly written JPEG or a user path.
    with tempfile.NamedTemporaryFile(dir=directory, prefix=".partial-", delete=False) as f:
        f.write(data)
        temporary = Path(f.name)
    try:
        temporary.chmod(0o644)
        try:
            # Atomic create-if-absent. Avoid replacing a healthy file while
            # another request has it open (especially on Windows).
            os.link(temporary, file)
        except FileExistsError:
            if file.stat().st_size != len(data) or sha256(file.read_bytes()).hexdigest() != fingerprint:
                os.replace(temporary, file)
        except OSError:
            # Some shared filesystems do not support hard links. Another
            # process may already have published the same immutable bytes.
            if not file.is_file() or sha256(file.read_bytes()).hexdigest() != fingerprint:
                os.replace(temporary, file)
        if blocked(cache, fingerprint):
            file.unlink(missing_ok=True)
            raise ValueError("Picture was withdrawn during publication")
    finally:
        temporary.unlink(missing_ok=True)


@lru_cache(maxsize=4)
def exclusions(file):
    blocked = set()
    with file.open(encoding="utf8") as fh:
        for row in csv.DictReader(fh, delimiter="\t"):
            for k in ("source_id", "original_sha1", "thumbnail_sha256"):
                if row[k]:
                    blocked.add((row["subject"], row[k]))
    return blocked


def rejected(root, entity, item):
    blocked = exclusions(root / "photo61.tsv")
    return any((scope, item.get(field)) in blocked for scope in ("*", entity)
               for field in ("sourceId", "originalSha1", "sha256"))


def linked(db, known, ident, entity):
    if ident == known["id"]:
        return True
    if not entity or known.get("entity") != entity or known.get("parentId"):
        return False
    if known["role"] in {"ENTRANCE", "EXIT", "VISITOR", "PARKING", "PICKUP", "TICKET", "BRANCH", "GATE"}:
        return False
    row = by_id(db, ident)
    if not row:
        return False
    target = point(row)
    if locality(target["city"]) != locality(known["city"]):
        return False
    if known["role"] == "STATION" and key(known["name"]) != key(target["name"]):
        return False
    return metres(coords(target), coords(known)) < (300 if known["role"] == "STATION" else 1500)


def detail_record(cache, item):
    """Accept only a pre-verified second size of the same immutable photograph."""
    if not cache:
        return None
    parent = item["sha256"]
    if blocked(cache, parent):
        return None
    try:
        file = cache/"details"/(parent+".json")
        if not file.is_file() or file.stat().st_size > 16_384:
            return None
        row = json.loads(file.read_text(encoding="utf8"))
        fingerprint = row["sha256"]
        if (row["parent"] != parent or fingerprint == parent or blocked(cache, fingerprint)
                or not 0 <= time.time()-row["checkedAt"] < 30*86400
                or not all(item.get(k) and row[k] == item[k] for k in
                           ("originalSha1", "sourceId", "title", "license", "author", "sourceUrl"))
                or not (1280 <= row["width"] <= 1400 and 720 <= row["height"] <= 1400)
                or row["width"] <= item["width"] or row["height"] <= item["height"]):
            return None
        asset = cache/"media"/(fingerprint+".jpg")
        if not 0 < asset.stat().st_size <= 2_000_000 or sha256(asset.read_bytes()).hexdigest() != fingerprint:
            return None
        return row
    except (OSError, KeyError, TypeError, ValueError):
        return None


def display(item, data, cache, base, *, local_only=False):
    finger = item["sha256"]
    if (blocked(cache, finger) or not data or len(data) > 3_000_000 or not data.startswith(b"\xff\xd8") or
            sha256(data).hexdigest() != finger):
        raise ValueError("Invalid local photograph")
    url = item.get("remote", "")
    if local_only and (url or not cache or not valid_base(base)):
        raise ValueError("Local pack requires a configured publication base")
    if (not (local_only or valid_thumbnail(url) or https(url, {"raw.githubusercontent.com"})) or
            not https(item["sourceUrl"], {"commons.wikimedia.org"}) or
            not item["sourceUrl"].startswith("https://commons.wikimedia.org/wiki/File:")):
        raise ValueError("Unexpected public photo host")
    if item.get("license") != "Public domain" and not https(item.get("licenseUrl"), {"creativecommons.org"}):
        raise ValueError("Missing image licence")
    if url.startswith("https://raw.githubusercontent.com/") and not url.startswith(
            f"https://raw.githubusercontent.com/zephyr0118/travel-list/{SOURCE_COMMIT}/app/src/main/assets/landmarks/"):
        raise ValueError("Unexpected public photo path")
    if base and cache:
        publish(cache, data, finger)
        url = base.rstrip("/") + "/" + finger + ".jpg"
    out = {k: v for k, v in item.items() if k in _ATTRS}
    if not out.get("licenseUrl") and out.get("license") == "Public domain":
        out["licenseUrl"] = out["sourceUrl"]
    out.update(url=url, thumbnail=url, checkedAt=int(time.time()))
    if base and cache and (detail := detail_record(cache, item)):
        out.update(thumbnailSha256=finger, thumbnailWidth=item["width"], thumbnailHeight=item["height"],
                   url=base.rstrip("/") + "/" + detail["sha256"] + ".jpg",
                   sha256=detail["sha256"], width=detail["width"], height=detail["height"],
                   detailCheckedAt=detail["checkedAt"])
        if detail.get("focus"):
            out["focus"] = detail["focus"]
    original = item.get("checkedAt")
    if original:
        out["sourceCheckedAt"] = (int(datetime.fromisoformat(original.replace("Z", "+00:00")).timestamp())
                                  if isinstance(original, str) else int(original))
    return out


def missing(reason="缺少可核实的同一地点实景，保留无图版式", code="no_evidence"):
    return dict(status="missing", photos=[], reason=reason, code=code, source="Wikimedia Commons",
                checkedAt=int(time.time()))


def nearby_subject(db, supplied):
    """Resolve externally matched landmarks against our *own* index for pictures.
    Keep the original approach/entrance untouched. Proximity alone, a shared
    brand, or a catalogue record in a different district is not a match.
    """
    from .places import lookup, reviewed_walkway
    street = reviewed_walkway(db, supplied)
    if street:
        return street
    if (not isinstance(supplied, dict) or supplied.get("confidence") != "high" or
            not str(supplied.get("id", "")).startswith("ext_") or
            supplied.get("role") not in {"SUBJECT", "AREA"} or
            supplied.get("precision") or not coords(supplied) or not supplied.get("city")):
        return None
    name = supplied.get("name", "")
    # https://zschina.nanjing.gov.cn/fjms/jqjd/mlg/ identifies the villa's
    # two names. The other exact local name is a bus stop. Bind images only
    # to the reviewed building; never substitute either POI for navigation.
    if name == "美龄宫":
        if (locality(supplied["city"]) != locality("南京市") or supplied.get("role") != "SUBJECT" or
                supplied.get("kind") != "attraction" or supplied.get("crs") != "WGS84" or
                supplied.get("district") not in (None, "", "玄武区", "玄武") or
                supplied.get("parentId") == supplied["id"]):
            return None
        source = by_id(db, "Q11609487")
        target = point(source) if source else {}
        if (target.get("name") == "国民政府主席官邸旧址" and target.get("city") == "南京市" and
                target.get("role") == "SUBJECT" and target.get("kind") == "heritage" and
                coords(target) and metres(coords(target), coords(supplied)) <= 35):
            return canonical(db, target)
        return None
    if supplied.get("parentId"):
        return None
    if len(name) < 3 or re.search(r"入口|出口|售票|停车|分店|酒店|车站|站台|航站|[门門口站駅]$", name):
        return None
    match = lookup(db, name, supplied["city"], district=supplied.get("district") or "")
    target = match.get("point") or {}
    if (match.get("status") != "matched" or target.get("confidence") != "high" or
            target.get("role") not in {"SUBJECT", "AREA"} or target.get("parentId") or
            locality(supplied["city"]) != locality(target.get("city", "")) or
            (supplied.get("district") and target.get("district") and
             locality(supplied["district"]) != locality(target["district"])) or
            key(name) != key(target.get("name", "")) or not coords(target) or
            metres(coords(target), coords(supplied)) > 120):
        return None
    return canonical(db, target)


def photos(db, root, cache, base, online, supplied, limit):
    known = canonical(db, supplied)
    if type(limit) is not int or limit < 1:
        return missing("需要已核对的公共地点和数量", "unverified")
    limit = min(5, limit)
    if not known:
        known = nearby_subject(db, supplied)
    if not known:
        from .media_pack import gate_photos
        images = gate_photos(db, root, cache, base, supplied, limit)
        if images:
            return dict(status="matched", photos=images, code="cached", source="Wikimedia Commons",
                        reason="同城同区、名称及方向核实的城门实景，仅供识别，导航以原定位为准",
                        checkedAt=int(time.time()))
        return missing("需要已核对的公共地点和数量", "unverified")
    matched = []
    entity = known.get("entity") or ""
    rows = db.execute("select * from photo where place_id=? or (q=? and q!='') limit 12", (known["id"], entity))
    for ident, q, raw in rows:
        if not linked(db, known, ident, q):
            continue
        item = json.loads(raw)
        finger = item["sha256"]
        if blocked(cache, finger) or rejected(root, q, item):
            continue
        try:
            record = display(item, (root / "pictures" / (finger + ".jpg")).read_bytes(), cache, base)
        except (ValueError, OSError):
            continue
        if not any(record["sha256"] == p["sha256"] for p in matched):
            matched.append(record)
        if len(matched) >= 5:
            break
    code = "commons"
    if not matched and cache and base:
        # A release-local pack is optional. Never replace an already verified
        # static catalogue hit or enable a remote request from a supplied label.
        from .media_pack import supplement
        matched = supplement(db, root, cache, base, known, 5)
        if matched:
            code = "cached"
    if not matched and cache and base:
        from .commons import fetch
        matched, code = fetch(root, cache, base, known, online=online, limit=limit)
    if matched:
        from .selection import rank
        from .curated import binding
        review = binding(known)
        matched = rank(matched, cache if base else None, feature=limit>=5,
                       primary=review.sha1 if review else None)[:limit]
        if not matched:
            return missing("候选照片清晰度或曝光不足", "quality")
        return dict(status="matched", photos=matched, code=code, source="Wikimedia Commons",
                    reason="同一公共地点的署名实景，拍摄年份和当前情况可能不同", checkedAt=int(time.time()))
    if code in {"network", "unavailable", "timeout", "upstream", "api_error", "busy", "cooldown", "throttled"}:
        return missing("图片来源暂不可用，保留其他资料，稍后可单独重试实景", code)
    if code in {"budget", "disabled", "circuit", "uncertain", "limited", "offline"}:
        return missing("本次未能继续核实实景，保留已有资料", code)
    return missing()

