"""Opt-in high-resolution prewarm for reviewed public files and fixed map samples.

Only a pre-existing, licensed and readable image is eligible. Resolve a new
thumbnail through the official file API, never by rewriting a thumbnail URL.
An absent or invalid detail variant always leaves the original card usable.
"""
from __future__ import annotations

import argparse
from collections import Counter
from contextlib import closing
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import tempfile
import time

from . import Atlas
from .benchmark import readable
from .common import readonly
from .commons import (_IMAGE, _NONPHOTO, Unavailable, _image_pages, _open_cache, credit, fetch, get,
                      quality)
from .media import blocked, photos, publish
from .prewarm import _pause, _targets


def _eligible(photo):
    return (photo.get("sourceUrl", "").startswith("https://commons.wikimedia.org/wiki/File:") and
            re.fullmatch(r"M[0-9]+", photo.get("sourceId", "")) and
            re.fullmatch(r"[0-9a-f]{40}", photo.get("originalSha1", "")) and
            re.fullmatch(r"[0-9a-f]{64}", photo.get("sha256", "")) and
            _IMAGE.fullmatch(photo.get("title", "")) and not _NONPHOTO.search(photo["title"]))


def _same_work(photo, page):
    row = credit(page, [photo["title"]])
    if (not row or not all(row.get(k) and row[k] == photo.get(k) for k in
                           ("sourceId", "originalSha1", "license", "licenseUrl", "author"))
            or min(row["width"], page["imageinfo"][0]["width"]) < 1280
            or min(row["height"], page["imageinfo"][0]["height"]) < 720
            or row["width"] <= photo["width"] or row["height"] <= photo["height"]):
        return None
    return row


def _remember(path, row):
    path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile("w", encoding="utf8", dir=path.parent, delete=False) as f:
        stage = Path(f.name)
        json.dump(row, f, ensure_ascii=False)
    try:
        os.replace(stage, path)
    finally:
        stage.unlink(missing_ok=True)


def _upgrade(db, cache, photo):
    parent = photo["sha256"]
    if blocked(cache, parent):
        return "withdrawn", 0
    pages = _image_pages(db, time.monotonic()+12, width=1280, titles="File:"+photo["title"])
    row = _same_work(photo, pages[0]) if len(pages) == 1 else None
    if not row:
        return "no_matching_size_or_credit", 0
    data = get(db, row["remote"], time.monotonic()+12, True)
    record = dict(parent=parent, sha256=sha256(data).hexdigest(), checkedAt=int(time.time()),
                  width=row["width"], height=row["height"])
    for k in ("originalSha1", "sourceId", "title", "license", "author", "sourceUrl"):
        record[k] = photo[k]
    if blocked(cache, parent) or blocked(cache, record["sha256"]):
        return "withdrawn", 0
    if not quality(data, record):
        return "quality", 0
    publish(cache, data, record["sha256"])
    _remember(cache/"details"/(parent+".json"), record)
    return "published", len(data)


def _targets_for_cache(atlas, samples, counts):
    with readonly(atlas.db_file) as db:
        for expanded in ([False, True] if samples else [False]):
            for point in _targets(db, atlas, expanded, counts):
                if expanded:
                    records = photos(db, atlas.root, atlas.cache, atlas.media_url, False, point, 1)["photos"]
                else:
                    records, _ = fetch(atlas.root, atlas.cache, atlas.media_url, point, online=False)
                if not records:
                    counts["no_base"] += 1
                for photo in records:
                    yield point["id"], photo


def warm(atlas, *, samples=False, pause=5, limit=180):
    if not atlas.cache or not atlas.media_url or atlas.health().get("status") != "ready":
        raise ValueError("A ready catalogue and independent public cache with an HTTPS base are required")
    if not 3 <= pause <= 120 or not 1 <= limit <= 500:
        raise ValueError("Use a 3-120s interval and an attempt limit between 1 and 500")
    counts = Counter(attempts=0, downloadedBytes=0, uniqueBase=0)
    seen, next_start = set(), 0.0
    with closing(_open_cache(atlas.cache)) as db:
        for ident, photo in _targets_for_cache(atlas, samples, counts):
            parent = photo.get("thumbnailSha256", photo["sha256"])
            if parent in seen:
                continue
            seen.add(parent)
            counts["uniqueBase"] += 1
            if not readable(atlas.cache, photo):
                counts["damaged"] += 1
                continue
            if photo.get("detailCheckedAt") or (photo["width"] >= 1280 and photo["height"] >= 720):
                counts["ready"] += 1
                continue
            if not _eligible(photo):
                counts["ineligible"] += 1
                continue
            unavailable = atlas.cache/"details"/(parent+".unavailable")
            if unavailable.is_file() and 0 <= time.time()-unavailable.stat().st_mtime < 86400:
                counts["cached_negative"] += 1
                continue
            if not atlas.online or counts["attempts"] >= limit or counts["yieldSeconds"]:
                counts["pending"] += 1
                continue
            wait = _pause(atlas.cache)
            if wait > 5.5:
                counts["yieldSeconds"] = int(wait)+1
                counts["pending"] += 1
                continue
            delay = max(next_start-time.monotonic(), wait+.05 if wait else 0)
            if delay > 0:
                time.sleep(delay)
            counts["attempts"] += 1
            try:
                status, size = _upgrade(db, atlas.cache, photo)
                if status in ("quality", "no_matching_size_or_credit"):
                    _remember(unavailable, {"code":status, "checkedAt":int(time.time())})
                counts["downloadedBytes"] += size
            except Unavailable as e:
                status = e.code
                counts["yieldSeconds"] = max(1, int(_pause(atlas.cache))+1, e.retry)
            counts[status] += 1
            print(ident, photo["sourceId"], status, flush=True)
            next_start = time.monotonic()+pause
    return dict(counts)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("data", type=Path)
    p.add_argument("cache", type=Path)
    p.add_argument("--media-url", required=True)
    p.add_argument("--samples", action="store_true", help="Also process the fixed map benchmark")
    p.add_argument("--online", action="store_true")
    p.add_argument("--pause", type=float, default=5)
    p.add_argument("--limit", type=int, default=180)
    args = p.parse_args()
    atlas = Atlas(args.data, args.cache, online=args.online, media_url=args.media_url)
    print(json.dumps(warm(atlas, samples=args.samples, pause=args.pause, limit=args.limit)))


if __name__ == "__main__":
    main()

