"""Prewarm reviewed photos or the fixed public benchmark without any user trip."""

from __future__ import annotations

import argparse
from collections import Counter
import json
from pathlib import Path
import sqlite3
import time
from contextlib import closing

from . import Atlas
from .benchmark import _photo, public_queries, readable
from .common import readonly
from .commons import fetch
from .curated import PHOTOS, binding
from .media import photos
from .places import by_id, point

# Establish a few key examples first, so a short initial run is useful.
_PRIORITY = ("w166164157", "r9964491", "n2402054329", "w641097234", "w638156366", "n3884441391",
             "Q1136851", "Q122927393", "n3923323853", "w1128191043", "n7919700008", "Q837935")


def _pause(cache: Path):
    file = cache/"commons.sqlite"
    if not file.exists():
        return 0
    try:
        with closing(sqlite3.connect(file.as_uri()+"?mode=ro", uri=True, timeout=.2)) as db:
            lease, until = db.execute("select lease,next from throttle where service='wikimedia'").fetchone()
            return max(0, max(lease, until)-time.time())
    except (sqlite3.Error, TypeError):
        return 10


def _targets(db, atlas, samples, counts):
    if samples:
        for city, labels in public_queries().items():
            for title, kind in labels:
                counts["requested"] += 1
                p = atlas.place(title, city, kind=kind)["point"]
                if not p or p.get("precision") in {"building", "street_corner"}:
                    counts["unresolved"] += 1
                    continue
                yield p
    else:
        order = [i for i in _PRIORITY if i in PHOTOS]
        order.extend(i for i in PHOTOS if i not in _PRIORITY)
        for ident in order:
            counts["requested"] += 1
            row = by_id(db, ident)
            if not row or not binding(p := point(row)):
                counts["not_in_region"] += 1
                continue
            yield p


def prewarm(atlas: Atlas, *, limit=None, pause=2.2, samples=False) -> dict:
    if not atlas.cache or not atlas.media_url:
        raise ValueError("An HTTPS media base and separate public cache directory are required")
    if atlas.health().get("status") != "ready":
        raise ValueError("Public geography catalogue is unavailable")
    counts = Counter(requested=0, readable=0, attempts=0)
    tried = set()
    down = False
    next_start = 0
    with readonly(atlas.db_file) as db:
        for p in _targets(db, atlas, samples, counts):
            ident = p["id"]
            # Keep "not looked up yet" distinct from a cached negative. The
            # presentation layer combines both under a single no-photo state.
            result = photos(db, atlas.root, atlas.cache, atlas.media_url, False, p, 1) if samples else None
            if not result or not result["photos"]:
                pictures, code = fetch(atlas.root, atlas.cache, atlas.media_url, p, online=False)
                result = {"photos": pictures, "code": code}
            old = result["photos"] and result["code"] == "cached" and any(
                time.time()-img.get("sourceCheckedAt", 0) >= 30*86400 for img in result["photos"])
            if (atlas.online and (old or result["code"] == "offline") and not down and ident not in tried
                    and (limit is None or counts["attempts"] < limit)):
                wait = _pause(atlas.cache)
                if wait > 5.2:
                    down = True
                else:
                    delay = max(next_start-time.monotonic(), wait+.05 if wait else 0)
                    if delay > 0:
                        time.sleep(delay)
                    counts["attempts"] += 1
                    tried.add(ident)
                    result = _photo(atlas, p)
                    next_start = time.monotonic()+pause
                    if result["code"] in {"throttled", "busy", "cooldown"} or _pause(atlas.cache) > 5.2:
                        down = True
            counts[result["code"]] += 1
            ok = bool(result["photos"]) and all(readable(atlas.cache, img) for img in result["photos"])
            if ok:
                counts["readable"] += 1
            elif result["photos"]:
                counts["damaged"] += 1
            print(ident, result["code"], "readable" if ok else "missing", flush=True)
    if down:
        counts["yieldSeconds"] = max(1, int(_pause(atlas.cache))+1)
    return dict(counts)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("data", type=Path)
    parser.add_argument("cache", type=Path)
    parser.add_argument("--media-url", required=True)
    parser.add_argument("--online", action="store_true")
    parser.add_argument("--samples", action="store_true",
                        help="Use the fixed public benchmark instead of the reviewed gallery")
    parser.add_argument("--limit", type=int, help="Maximum new subjects, preserving any existing cache")
    parser.add_argument("--pause", type=float, default=2.2, help="Additional rest between uncached subjects, in seconds")
    args = parser.parse_args()
    if not 1.2 <= args.pause <= 120 or args.limit is not None and args.limit < 1:
        parser.error("Choose --pause between 1.2 and 120 and a positive --limit")
    result = prewarm(Atlas(args.data, args.cache, online=args.online, media_url=args.media_url),
                     limit=args.limit, pause=args.pause, samples=args.samples)
    print(json.dumps(result, ensure_ascii=False))
    if result.get("damaged"):
        raise SystemExit(1)


if __name__ == "__main__":
    main()

