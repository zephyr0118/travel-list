"""Optional, offline add-on of licensed photos for an immutable Atlas release.

The operator builds this from a trusted Android checkout and/or Atlas's *public*
prewarm cache, never a user's gallery. Install the verified photo-pack directory
beside this module, owned like the other read-only release files. Removing it
restores the old path. No connectivity, account, or base catalogue edits.

python -m atlas.media_pack build CATALOGUE OUTPUT --app-main ../app/src/main --public-cache CACHE
python -m atlas.media_pack verify CATALOGUE OUTPUT --sha256 MANIFEST_SHA256
"""
from __future__ import annotations

import argparse
from collections import Counter, defaultdict
from contextlib import closing
from functools import lru_cache
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import sqlite3
import tempfile
import time
from urllib.parse import unquote, urlsplit

from . import commons, media
from .common import CODE, coords, key, locality, metres, readonly
from .curated import binding, matches, approved_aspect
from .places import DOORS, OPERATORS, by_id, canonical, point


PACK = Path(__file__).with_name("photo-pack")
_PUBLIC = {"SUBJECT", "AREA"}
_LOCAL = "App handbook"
_REMOTE = {"Commons P180", "Wikidata P18"}
_CLAIMS = _REMOTE | {"Commons reviewed", _LOCAL}
_CREDIT = re.compile(
    r'HandbookImage\(\s*"([^"]+)",\s*"(M[1-9]\d+)",\s*"([^"]+)",\s*"([^"]+)",\s*"([^"]+)",'
    r'\s*"([^"]+)",\s*"([^"]+)",\s*"([^"]+)",\s*(\d+),\s*(\d+),\s*"([0-9a-f]{64})"\s*\)')
_COPY = ("title", "author", "license", "licenseUrl", "sourceUrl", "source", "width", "height",
         "sourceId", "evidence", "sha256", "modifications", "remote", "year", "originalSha1", "checkedAt",
         "subjectReviewed")
_ERRORS = (OSError, ValueError, TypeError, IndexError, KeyError, AttributeError, ImportError, OverflowError,
           sqlite3.Error, RecursionError)
_MAX_FILE = 2_000_000
_MAX_INDEX = 4_000_000


def _read(path, maximum):
    if path.is_symlink() or not path.is_file() or not 0 < path.stat().st_size <= maximum:
        raise ValueError("Invalid local media file")
    with path.open("rb") as stream:
        data = stream.read(maximum + 1)
    if not 0 < len(data) <= maximum:
        raise ValueError("Invalid local media size")
    return data


def _binding(p):
    # These are public catalogue fields. No caller labels or vendor IDs.
    return {k: p.get(k) for k in ("id", "entity", "name", "city", "role", "kind", "parentId",
                                  "lat", "lon", "crs")}


def _source(db, ident):
    row = by_id(db, ident)
    if row:
        return canonical(db, point(row))


def _sibling(a, b):
    """Allow a parallel language listing of a named public site only.

    A shared brand, similar label, nearby location, or inferred Wikidata
    entity is never sufficient. A Wikidata record and an OSM feature must
    both carry the same explicit QID. No station, entrance or branch aliases.
    """
    entity = a.get("entity")
    return bool(entity and commons._QID.fullmatch(entity) and b.get("entity") == entity
                and a.get("id") != b.get("id") and entity in (a.get("id"), b.get("id"))
                and not any(p.get("parentId") or p.get("entityEvidence") for p in (a, b))
                and a["role"] == b["role"] and a["role"] in _PUBLIC
                and locality(a["city"]) and locality(a["city"]) == locality(b["city"])
                and metres(coords(a), coords(b)) <= 30)


def _acceptable(p, record):
    ev = record.get("evidence")
    if ev not in _CLAIMS:
        return False
    if ev == _LOCAL:
        if (p["role"] not in _PUBLIC or p.get("parentId") or not p.get("entity")
                or p.get("entityEvidence") or record.get("remote")):
            return False
    else:
        if (not media.valid_thumbnail(record.get("remote")) or
                not re.fullmatch(r"[0-9a-f]{40}", record.get("originalSha1", "")) or
                type(record.get("checkedAt")) is not int or not 0 < record["checkedAt"] <= time.time()):
            return False
        if ev == "Commons reviewed":
            reviewed = binding(p)
            if not reviewed or not matches(reviewed, record) or record.get("subjectReviewed") != reviewed.date:
                return False
        elif (not commons._QID.fullmatch(p.get("entity") or "") or p["role"] in commons._NO_REMOTE or
              (p.get("parentId") and p["id"] not in commons.KNOWN_IDS) or binding(p) or not commons.suitable(p, record)):
            return False
    width, height = record["width"], record["height"]
    if (type(width) is not int or type(height) is not int or not (400 <= width <= 1400 and 250 <= height <= 1400)
            or not approved_aspect(width,height,record["title"],record["sourceId"],record.get("originalSha1"))
            or not media._DIGEST.fullmatch(record["sha256"])
            or not re.fullmatch(r"M[1-9]\d{0,15}", record["sourceId"])):
        return False
    for k in ("author", "title", "license", "sourceUrl", "licenseUrl", "modifications"):
        value = record.get(k)
        if not isinstance(value, str) or not value.strip() or len(value) > 1024 or re.search(r"[\x00-\x1f<>]", value):
            return False
    if not commons._IMAGE.fullmatch(record["title"]) or commons._NONPHOTO.search(record["title"]):
        return False
    license_type = commons._LEGAL.fullmatch(record["license"])
    if not license_type or record["source"] != "Wikimedia Commons":
        return False
    code, version = license_type.groups()
    if record["licenseUrl"].rstrip("/") != f"https://creativecommons.org/licenses/{code.lower()}/{version}":
        return False
    page = record["sourceUrl"]
    if not media.https(page, {"commons.wikimedia.org"}) or not page.startswith("https://commons.wikimedia.org/wiki/File:"):
        return False
    title = unquote(urlsplit(page).path.removeprefix("/wiki/File:")).replace("_", " ")
    if title != record["title"].replace("_", " "):
        return False
    if ev != _LOCAL:
        target = unquote(urlsplit(record["remote"]).path.split("/")[-2]).replace("_", " ")
        if title != target:
            return False
    if "year" in record and (type(record["year"]) is not int or not 1995 <= record["year"] <= time.gmtime().tm_year):
        return False
    return True


def _checked(root, cache, p, item, file):
    if (not _acceptable(p, item) or media.blocked(cache, item["sha256"]) or
            any(media.rejected(root, name, item) for name in (p["id"], p.get("entity") or ""))):
        raise ValueError("Unverified or withdrawn photograph")
    data = _read(file, _MAX_FILE)
    if sha256(data).hexdigest() != item["sha256"]:
        raise ValueError("Invalid thumbnail digest")
    from PIL import Image
    try:
        if not commons.quality(data, item):
            raise ValueError("Unusable thumbnail")
    except Image.DecompressionBombError:
        raise ValueError("Invalid image dimensions") from None
    return data


def _encode(obj):
    return json.dumps(obj, sort_keys=True, ensure_ascii=False, separators=(",", ":"), allow_nan=False).encode("utf-8")


@lru_cache(maxsize=3)
def _index(path, stamp, size, inode):
    raw = _read(path, _MAX_INDEX)
    obj = json.loads(raw)
    entries = obj["entries"]
    if (obj.get("version") != 1 or not isinstance(entries, list) or len(entries) > 2000
            or sha256(_encode(entries)).hexdigest() != obj["checksum"]):
        raise ValueError("Invalid photo pack manifest")
    indexed = defaultdict(list)
    for p, item in entries:
        indexed[p["id"]].append((p, item))
        if p.get("entity") and p["entity"] != p["id"] and item.get("evidence") in _REMOTE:
            indexed[p["entity"]].append((p, item))
    return entries, indexed, sha256(raw).hexdigest()


def _load(folder):
    path = folder / "index.json"
    if folder.is_symlink() or (folder/"images").is_symlink() or path.is_symlink():
        raise ValueError("Photo pack cannot be linked")
    stat = path.stat()
    return _index(path, stat.st_mtime_ns, stat.st_size, stat.st_ino)


def _asset(folder, item):
    finger = item["sha256"]
    if not media._DIGEST.fullmatch(finger):
        raise ValueError("Invalid photo digest")
    return folder / "images" / (finger + ".jpg")


def _entries(db, target, indexed):
    keys = dict.fromkeys((target["id"], target.get("entity")))
    for k in keys:
        for p, item in indexed.get(k, ()):
            src = _source(db, p["id"])
            if not src or _binding(src) != p:
                continue
            if p != _binding(target) and not (item["evidence"] in _REMOTE and _sibling(src, target)):
                continue
            yield src, dict(item), _asset(PACK, item)


def _alternate(db, cache, target):
    """A fresh public Q.Q cache entry may already exist for the OSM feature."""
    q = target.get("entity")
    if (not q or q == target["id"] or target["role"] not in _PUBLIC or
            target.get("parentId") or target.get("entityEvidence") or not commons._QID.fullmatch(q)):
        return
    file = cache / "commons.sqlite"
    if not file.is_file() or file.is_symlink():
        return
    src = _source(db, q)
    if not src or not _sibling(src, target):
        return
    with closing(sqlite3.connect(file.resolve().as_uri()+"?mode=ro", uri=True, timeout=.15)) as public:
        public.execute("pragma query_only=on")
        row = public.execute("""select data from result where q=? and code='live'
            and expires>? and length(data)<=64000""", (q+"."+q, time.time())).fetchone()
    if row:
        for item in json.loads(row[0])[:5]:
            if item.get("evidence") in _REMOTE:
                yield src, {k: item[k] for k in _COPY if k in item}, cache / "media" / (item["sha256"]+".jpg")


def _gate(db, supplied):
    """Resolve a *physical* city gate for a photo only, never for navigation.

    A parent attraction or an unreviewed nearby sign does not qualify. The
    supplier's opaque parent identifier and an OSM id cannot be compared.
    Require independent public direction/parent evidence and reject any
    conflicting parent name, local id, direction or same-district alternative.
    """
    if (not isinstance(supplied, dict) or not coords(supplied) or supplied.get("precision")
            or supplied.get("confidence") != "high" or supplied.get("market") != "CN"
            or supplied.get("role") not in {"ENTRANCE", "EXIT"}
            or supplied.get("kind") != supplied["role"].lower()
            or supplied.get("provider") not in {"amap", "baidu_map", "tencent_map"}
            or not re.fullmatch(r"ext_[0-9a-f]{24}", supplied.get("parentId", ""))
            or supplied.get("parentId") == supplied.get("id")):
        return
    name, city, district = (supplied.get(k) for k in ("name", "city", "district"))
    if (not all(isinstance(v, str) and 2 <= len(v) <= 40 for v in (name, city, district))
            or not re.fullmatch(r"[\u3400-\u9fff]{1,19}[门門]", name)):
        return
    # Reuse the supplier adapter's identity and datum checks. Standalone
    # Atlas builds without the travel package simply skip this optional path.
    from travel.localities import CRS, LINKS, TITLES, Failure, point_id, projected
    who, uid = supplied["provider"], supplied.get("providerId")
    if (not isinstance(uid, str) or not re.fullmatch(r"[A-Za-z0-9_.:-]{2,100}", uid)
            or supplied["id"] != point_id(who, uid) or supplied.get("sourceCrs") != CRS[who]
            or supplied.get("source") != TITLES[who] or supplied.get("url") != LINKS[who]):
        return
    try:
        xy = projected((supplied["sourceLat"], supplied["sourceLon"]), CRS[who], "CN")
    except Failure:
        return
    if tuple(xy) != coords(supplied):
        return
    stem = key(name)
    options = db.execute("""select distinct poi.* from term join poi on poi.n=term.row_num
                      where term.name>=? and term.name<? limit 65""", (stem, stem+"\uffff")).fetchall()
    if len(options) > 64:
        return
    nearby = [r for r in options if locality(r["city"]) == locality(city) and r["district"] in (district, "", None)]
    if len(nearby) != 1:
        return
    public = point(nearby[0])
    if (public["kind"] != "city_gate" or public["name"] != name or public["city"] != city
            or public["district"] != district or not binding(public)
            or metres(coords(public), coords(supplied)) > 60):
        return
    evidence = [(pid, role) for pid, gates in DOORS.items() for ident, role in gates if ident == public["id"]]
    parents = {pid for pid, _ in evidence}
    if (not parents or {role for _, role in evidence} != {supplied["role"]}
            or len({OPERATORS[pid] for pid in parents}) != 1
            or any(p and p not in parents for p in (public.get("parentId"), supplied.get("siteId")))):
        return
    sites = [_source(db, pid) for pid in parents]
    if not all(s and s["city"] == city and s["district"] == district for s in sites):
        return
    if supplied.get("parentName") and supplied["parentName"] not in {s["name"] for s in sites}:
        return
    return public


def gate_photos(db, root, cache, base, supplied, limit):
    try:
        if not cache or not media.valid_base(base) or not PACK.is_dir():
            return []
        target = _gate(db, supplied)
        if target:
            return supplement(db, root, cache, base, target, limit, reviewed_only=True)
    except _ERRORS:
        pass
    return []


def supplement(db, root, cache, base, target, limit, *, reviewed_only=False):
    """Return local evidence only. The caller still owns the original fallback."""
    if not cache or not media.valid_base(base) or not PACK.is_dir():
        return []
    visible, seen = [], set()
    tried_exact = False
    try:
        _, indexed, _ = _load(PACK)
        streams = [_entries(db, target, indexed)]
        if not reviewed_only:
            streams.append(_alternate(db, cache, target))
        for stream in streams:
            for src, item, path in stream:
                try:
                    if reviewed_only and (src["id"] != target["id"] or item["evidence"] != "Commons reviewed"):
                        continue
                    identifiers = {item["sourceId"], item["sha256"], item.get("originalSha1")} - {None}
                    if seen & identifiers or media.rejected(root, target["id"], item):
                        continue
                    if binding(target) and not matches(binding(target), item):
                        continue
                    if not reviewed_only and not tried_exact and (cache / "commons.sqlite").is_file():
                        tried_exact = True
                        old, _ = commons.fetch(root, cache, base, target, online=False, limit=limit)
                        if old:
                            return old
                    data = _checked(root, cache, src, item, path)
                    picture = media.display(item, data, cache, base, local_only=item["evidence"] == _LOCAL)
                    if picture["sha256"] in seen:
                        continue
                    visible.append(picture)
                    seen.update(identifiers | {picture["sha256"]})
                    if len(visible) >= limit:
                        return visible
                except _ERRORS:
                    continue
    except _ERRORS:
        pass
    return visible


def _handbook(db, main):
    # The place scope is an explicit, existing restriction in the licensed
    # gallery itself. Reject changed source shapes or ambiguous entities.
    file = main / "java/com/example/tripexecutor/ui/JourneyPhotos.kt"
    text = _read(file, 256000).decode("utf-8")
    towns = re.findall(r'if\s*\(town\s*!=\s*"([^"]+)"\)\s*return null', text)
    if len(towns) != 1 or not locality(towns[0]):
        raise ValueError("Unrecognised handbook scope")
    rows = _CREDIT.findall(text)
    if not rows:
        raise ValueError("No licensed gallery entries")
    for subject, source, caption, title, author, license_name, terms, page, width, height, fingerprint in rows:
        candidates = {}
        sites = db.execute("""select poi.* from term join poi on poi.n=term.row_num
                where term.name=? and poi.q!='' order by poi.n limit 129""", (key(subject),)).fetchall()
        if len(sites) > 128:
            continue
        for record in sites:
            p = point(record)
            if (p["role"] not in _PUBLIC or not p.get("entity") or p.get("parentId")
                    or p["name"] != subject or locality(p["city"]) != locality(towns[0])):
                continue
            candidates.setdefault(p["id"], p)
        if len({p["entity"] for p in candidates.values()}) != 1:
            continue
        item = dict(title=title, author=author, license=license_name, licenseUrl=terms, sourceUrl=page,
                    source="Wikimedia Commons", sourceId=source, sha256=fingerprint,
                    width=int(width), height=int(height), evidence=_LOCAL,
                    modifications="应用已署名的原始缩略图，显示时按比例缩放或裁切")
        for ident, p in candidates.items():
            src = _source(db, ident)
            if src and _binding(src) == _binding(p):
                yield src, dict(item), main / "assets" / "journey70" / (source+".jpg")


def _prewarm(db, public_cache):
    # The only accepted input is the operator's dedicated public Atlas cache.
    # Use an immutable snapshot, never a live account or an application DB.
    with readonly(public_cache/"commons.sqlite") as warm:
        for public_key, raw in warm.execute("""select q,data from result where code='live'
                 and expires>? and length(data)<=64000 order by q""", (time.time(),)):
            try:
                ident = public_key.partition(".")[0]
                if not CODE.fullmatch(ident):
                    continue
                src = _source(db, ident)
                if not src:
                    continue
                review = binding(src)
                anchor = ident + (".reviewed." + review.sha1 if review else "."+(src.get("entity") or ""))
                if public_key != anchor:
                    continue
                for item in json.loads(raw)[:5]:
                    if item.get("evidence") not in _REMOTE | {"Commons reviewed"}:
                        continue
                    if not media._DIGEST.fullmatch(item["sha256"]):
                        continue
                    yield src, {k: item[k] for k in _COPY if k in item}, public_cache/"media"/(item["sha256"]+".jpg")
            except _ERRORS:
                continue


def _write(path, data):
    if path.is_symlink():
        raise ValueError("Destination cannot be linked")
    if path.is_file() and path.stat().st_size == len(data) and path.read_bytes() == data:
        return False
    with tempfile.NamedTemporaryFile(dir=path.parent, prefix=".photo-", delete=False) as f:
        tmp = Path(f.name)
        f.write(data)
    try:
        tmp.chmod(0o644)
        os.replace(tmp, path)
    finally:
        tmp.unlink(missing_ok=True)
    return True


def build(root, dest, *, main=None, public_cache=None):
    if not main and not public_cache:
        raise ValueError("No trusted sources selected")
    if (dest.is_symlink() or (dest/"images").is_symlink() or dest.resolve().is_relative_to(root.resolve())
            or any(dest.resolve().is_relative_to(p.resolve()) for p in (main, public_cache) if p)):
        raise ValueError("Build into a separate release directory")
    dest.mkdir(parents=True, exist_ok=True)
    (dest/"images").mkdir(exist_ok=True)
    entries, seen = [], set()
    errors = changed = 0
    sources = Counter()
    with readonly(root/"catalogue.sqlite") as db:
        providers = []
        if main:
            providers.append(_handbook(db, main))
        if public_cache:
            providers.append(_prewarm(db, public_cache))
        for provider in providers:
            for p, item, file in provider:
                try:
                    data = _checked(root, public_cache, p, item, file)
                except _ERRORS:
                    errors += 1
                    continue
                if (p["id"], item["sourceId"]) in seen or (p["id"], item["sha256"]) in seen:
                    continue
                seen.update((p["id"], v) for v in (item["sourceId"], item["sha256"]))
                changed += _write(_asset(dest, item), data)
                entries.append([_binding(p), {k: item[k] for k in _COPY if k in item}])
                sources[item["evidence"]] += 1
    if not entries or len(entries) > 2000:
        raise ValueError("No usable entries or oversized photo pack")
    data = _encode(dict(version=1, entries=entries, checksum=sha256(_encode(entries)).hexdigest()))
    if len(data) > _MAX_INDEX:
        raise ValueError("Photo pack index too large")
    _write(dest/"index.json", data)
    _index.cache_clear()
    return dict(version=1, bindings=len(entries), images=len({i["sha256"] for _, i in entries}),
                rejected=errors, newFiles=changed, evidence=dict(sources), manifestSha256=sha256(data).hexdigest())


def verify(root, dest, expected=None):
    entries, _, key = _load(dest)
    if not entries or expected and key != expected:
        raise ValueError("Photo pack verification failed")
    unique = set()
    with readonly(root/"catalogue.sqlite") as db:
        for p, item in entries:
            src = _source(db, p["id"])
            if not src or _binding(src) != p:
                raise ValueError("Photo anchor disagrees with public catalogue")
            _checked(root, None, src, dict(item), _asset(dest, item))
            unique.add(item["sha256"])
    return dict(verified=True, bindings=len(entries), images=len(unique), manifestSha256=key)


def main(argv=None):
    parser = argparse.ArgumentParser(description="Build or verify a read-only public Atlas photo pack")
    parser.add_argument("action", choices=("build", "verify"))
    parser.add_argument("catalogue", type=Path)
    parser.add_argument("folder", type=Path)
    parser.add_argument("--app-main", type=Path)
    parser.add_argument("--public-cache", type=Path)
    parser.add_argument("--sha256")
    args = parser.parse_args(argv)
    try:
        if args.action == "build":
            result = build(args.catalogue, args.folder, main=args.app_main, public_cache=args.public_cache)
        else:
            result = verify(args.catalogue, args.folder, args.sha256)
    except _ERRORS:
        parser.exit(2, "Unable to verify the local photo pack or its public sources.\n")
    print(json.dumps(result, sort_keys=True))


if __name__ == "__main__":
    main()
