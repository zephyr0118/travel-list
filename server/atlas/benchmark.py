"""Cross-city public regression and coverage run, never reads user plans.

From the server directory run
    python -m atlas.benchmark DATA_DIR CACHE_DIR PRIVATE_OUTPUT_DIR
Optional --online allows vetted Wikidata/Commons lookups on cache misses.
"""
from __future__ import annotations

import argparse
from collections import Counter, defaultdict
from contextlib import closing
from hashlib import sha256
from http.client import HTTPException
import json
import math
from pathlib import Path
import re
import sqlite3
import time
from urllib.error import URLError
from urllib.request import Request, build_opener

from . import Atlas
from .commons import _NoRedirect, Unavailable, USER_AGENT
from .common import coords, metres
from .samples import (DESTINATIONS, EXPECTED, GATES, NEGATIVE, REGIONAL, REGIONAL_IDS,
                      REGIONAL_NEGATIVE, REGIONAL_ROUTES, ROUTES, SCENIC, identity_ok)

_TEST_BASE = "https://media.example.invalid/along-travel/media"


def probe(url, expected_sha=None):
    """Check an operator's own media URL. An optional GET must match the decoded local file."""
    request = Request(url, method="GET" if expected_sha else "HEAD", headers={"User-Agent": USER_AGENT})
    try:
        with build_opener(_NoRedirect).open(request, timeout=3) as result:
            size = int(result.headers.get("Content-Length", 0))
            if (result.status != 200 or result.geturl() != url or
                    result.headers.get_content_type() != "image/jpeg" or not 0 < size <= 3_000_000):
                return False
            if not expected_sha:
                return True
            body = result.read(size + 1)
            return len(body) == size and sha256(body).hexdigest() == expected_sha
    except (OSError, HTTPException, URLError, Unavailable, ValueError):
        return False


def readable(cache, picture):
    from PIL import Image

    fingerprint = picture["sha256"]
    if not re.fullmatch(r"[0-9a-f]{64}", fingerprint):
        return False
    file = cache / "media" / (fingerprint+".jpg")
    try:
        if (not file.is_file() or sha256(file.read_bytes()).hexdigest() != fingerprint or
                not all(picture.get(s) for s in ("author", "license", "licenseUrl", "sourceUrl", "title"))):
            return False
        with Image.open(file) as im:
            im.load()
            return im.format == "JPEG" and im.size == (picture["width"], picture["height"])
    except (OSError, ValueError):
        return False


def check_path(route):
    if route["status"] != "routed":
        return (route["distanceM"] is None and route["durationMinutes"] is None and len(route["geometry"]) <= 2)
    geometry = route["geometry"]
    if len(geometry) < 2 or not route.get("durationEstimated"):
        return False
    measured = sum(metres(p,q) for p,q in zip(geometry, geometry[1:]))
    return (abs(measured-route["distanceM"]) < max(2, measured*.002) and
            route["durationMinutes"] >= 1 and route["crs"] == "WGS84")


def _photo(atlas, p):
    result = atlas.photos(p, limit=1)
    if atlas.online:
        for _ in range(3):
            if result["code"] != "cooldown":
                break
            # The benchmark can wait between incremental public-media stages.
            # Never shorten a server's Retry-After or delay a production plan.
            with closing(sqlite3.connect(atlas.cache / "commons.sqlite", timeout=.1)) as db:
                at = db.execute("select next from throttle where service='wikimedia'").fetchone()[0]
            wait = max(0, at-time.time())
            if wait > 5.2:
                break
            time.sleep(wait+.05)
            result = atlas.photos(p, limit=1)
    return result


def _ms(start):
    return round(1000*(time.monotonic()-start), 1)


def public_queries(original_only=False):
    """Only the versioned regression set. This must never read user data."""
    corpus = {c: [(n, "") for n in labels.split()] for c, labels in DESTINATIONS.items()}
    if not original_only:
        for city, label, hint in REGIONAL:
            corpus.setdefault(city, []).append((label, hint))
    return corpus


def benchmark(atlas, output, *, do_probe=False, also_routes=True, original_only=False, probe_body=False):
    do_probe = do_probe or probe_body
    output.mkdir(parents=True, exist_ok=False)
    if atlas.health().get("status") != "ready":
        raise ValueError("Catalogue is unavailable")
    if do_probe and atlas.media_url == _TEST_BASE:
        raise ValueError("Pass a dedicated HTTPS --media-url when using --probe")
    results, cities, sites = Counter(), defaultdict(Counter), {}
    scenarios = defaultdict(Counter)
    corpus = public_queries(original_only)
    exact = dict(EXPECTED)
    negative, scenic, routes = NEGATIVE, SCENIC, ROUTES
    if not original_only:
        exact.update(REGIONAL_IDS)
        negative += REGIONAL_NEGATIVE
        scenic += (("奈良", "东大寺"),)
        routes += REGIONAL_ROUTES
    public, decoded = {}, {}
    started = time.monotonic()
    with (output / "records.jsonl").open("w", encoding="utf8") as rows:
        def emit(kind, **details):
            rows.write(json.dumps({"case": kind, **details}, ensure_ascii=False)+"\n")
            rows.flush()
        def count(city, tag, value=1):
            cities[city][tag] += int(value)
            results[tag] += int(value)
        def pin(city, name, hint=""):
            if (city, name) not in sites:
                sites[(city,name)] = atlas.place(name,city,kind=hint)
            return sites[(city,name)]["point"]

        for city, labels in corpus.items():
            for name, hint in labels:
                start = time.monotonic()
                p = pin(city,name,hint)
                loc_ms = _ms(start)
                where = sites[(city,name)]
                scenario = ("branch" if hint in {"HOTEL","FOOD"} else "transport" if
                            hint in {"TRANSIT","RAIL","AIR"} or re.search(r"站$|码头$|机场(?:T\d+)?$", name)
                            else "sight")
                scene = scenarios[scenario]
                scene["queries"] += 1
                scene["matched"] += int(p is not None)
                count(city,"queries")
                count(city,"matched",p is not None)
                if not p:
                    count(city,"missing:"+where["code"])
                expected = exact.get((city,name))
                if expected:
                    ok_id = identity_ok(p, expected)
                    count(city,"expectedIds")
                    count(city,"wrongId",p is not None and not ok_id)
                    count(city,"correctId",ok_id)
                    scene["expectedIds"] += 1
                    scene["wrongId"] += int(p is not None and not ok_id)
                    scene["correctId"] += int(ok_id)
                start = time.monotonic()
                photos = _photo(atlas, p) if p else {"photos": [], "code": "no_point"}
                valid = False
                for photo in photos["photos"]:
                    ok = readable(atlas.cache, photo)
                    count(city,"images")
                    count(city,"unreadable", not ok)
                    valid |= ok
                    if ok:
                        short, long = sorted((photo["width"], photo["height"]))
                        decoded[photo["sha256"]] = (short, long)
                        count(city, "longEdge960", long >= 960)
                        count(city, "pixels1280x720", long >= 1280 and short >= 720)
                    if do_probe:
                        if photo["sha256"] not in public:
                            public[photo["sha256"]] = (probe(photo["url"], photo["sha256"]) if probe_body
                                                     else probe(photo["url"]))
                        count(city,"httpChecked")
                        count(city,"httpFailure", not public[photo["sha256"]])
                count(city,"withPhotos", valid)
                scene["withPhotos"] += int(valid)
                if not valid:
                    count(city,"imageMissing:"+photos["code"])
                emit("place", city=city, query=name, hint=hint, scenario=scenario, expectedId=expected, point=p,
                     status=where["status"], code=where["code"], locationMs=loc_ms,
                     imageMs=_ms(start), photoStatus=photos["code"], pictures=photos["photos"])
            print(city, dict(cities[city]), flush=True)
        for city, name, hints in negative:
            where = atlas.place(name, city, **hints)
            count(city,"negative")
            count(city,"falsePositive", where["point"] is not None)
            emit("negative", city=city, query=name, hints=hints, result=where)
        for city, name, ident, role in GATES:
            pin(city,name)
            where = sites[(city,name)]
            found = any(g["id"] == ident and g["role"] == role and g.get("parentId") == where["point"]["id"]
                        for g in where["access"])
            count(city,"gateCases")
            count(city,"correctGates",found)
            emit("gate", city=city, query=name, expectedId=ident, role=role, ok=found)
        for city, name in scenic:
            start = time.monotonic()
            result = atlas.inside(pin(city,name),90)
            count(city,"scenic")
            count(city,"scenicWalk",result["status"]=="routed")
            count(city,"scenicNodes",len(result["nodes"]) >= 2)
            count(city,"facilityCoverage", bool(result["facilities"]))
            count(city,"invalidScenic",bool(result["legs"]) and (
                  len(result["legs"])+1 != len(result["nodes"]) or
                  any(not check_path(leg) for leg in result["legs"])))
            emit("inside", city=city, query=name, durationMs=_ms(start), result=result)
        if also_routes:
            for mode in ("walk","bike","drive"):
                for city, first, last in routes:
                    a,b = pin(city, first),pin(city, last)
                    start = time.monotonic()
                    route = atlas.route(a,b,mode)
                    elapsed = _ms(start)
                    count(city,mode+"Cases")
                    count(city,mode+"Routed",route["status"]=="routed")
                    count(city,"invalidRoutes",not check_path(route))
                    if route["status"] != "routed":
                        count(city,mode+"Missing:"+route["code"])
                    emit("route",city=city,origin=first,destination=last,durationMs=elapsed,result=route)
                print(mode, results[mode+"Routed"], "/", results[mode+"Cases"], flush=True)
    report = dict(catalogue=atlas.health(), online=atlas.online, httpProbed=do_probe, totals=dict(results),
                  httpMethod=("GET+SHA256" if probe_body else "HEAD") if do_probe else None,
                  uniqueDecodedFiles=len(decoded),
                  uniqueLongEdge960=sum(long >= 960 for short, long in decoded.values()),
                  uniquePixels1280x720=sum(long >= 1280 and short >= 720 for short, long in decoded.values()),
                  corpus="original" if original_only else "expanded", scenarios=dict(scenarios),
                  uniqueUrlChecks=len(public), uniqueUrlFailure=sum(not ok for ok in public.values()),
                  cities={city: dict(counts) for city,counts in cities.items()},
                  elapsedSeconds=round(time.monotonic()-started,1), finishedAt=int(time.time()))
    (output / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf8")
    print(dict(results))
    return report


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("data", type=Path)
    p.add_argument("cache", type=Path)
    p.add_argument("output", type=Path)
    p.add_argument("--online", action="store_true")
    p.add_argument("--media-url", default=_TEST_BASE)
    p.add_argument("--probe", action="store_true")
    p.add_argument("--probe-body", action="store_true", help="GET and hash each distinct deployed JPEG once")
    p.add_argument("--skip-routes", action="store_true")
    p.add_argument("--original-only", action="store_true")
    args = p.parse_args()
    app = Atlas(args.data, args.cache, online=args.online, media_url=args.media_url)
    data = benchmark(app, args.output, do_probe=args.probe, also_routes=not args.skip_routes,
                     original_only=args.original_only, probe_body=args.probe_body)
    if any(data["totals"].get(k) for k in (
            "wrongId","falsePositive","invalidScenic","invalidRoutes","unreadable","httpFailure")):
        raise SystemExit(1)

