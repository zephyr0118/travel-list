"""Build the optional compressed OSM graph, after python -m atlas.survey.

Only the compiler needs pyosmium. The graph is made from a pinned source and
contains public numeric node identifiers, coordinates and direction flags.
For a smaller installation --bbox SOUTH WEST NORTH EAST may be repeated.
"""
from __future__ import annotations

import argparse
from collections import defaultdict
import gc
import json
from pathlib import Path
import sqlite3
import time
import zlib

from .common import OSM_DATE, digest, readonly
from .roads import EDGE, STRIDE, TILE, MAGIC
from .regions import REGIONS
from .survey import _DENY, allowed, verify

_NODE_SHA = "db7fb3213597eb588090cf7419bd396be3158bb9acf3a64791cb34ba9480e563"
_FOOT = {"footway", "pedestrian", "residential", "living_street", "path", "steps", "service",
         "unclassified", "tertiary"}
_COMMON = {"residential", "living_street", "unclassified", "tertiary", "tertiary_link", "secondary",
           "secondary_link", "service"}
_DRIVE = _COMMON | {"primary", "primary_link", "trunk", "trunk_link", "motorway", "motorway_link"}
_BIKE = _COMMON | {"cycleway"}
_HIGHWAY = _FOOT | _DRIVE | _BIKE | {"track"}
_EXPLICIT = {"yes", "designated", "permissive", "official"}
_NO_SERVICE = {"driveway", "parking_aisle", "emergency_access", "drive-through", "alley_private"}


def direction(tags, token, default="no"):
    one = tags.get("oneway:"+token, default)
    if one in {"reversible", "alternating", "conditional"}:
        return 0
    mask = 0
    if one not in ("-1", "reverse") and tags.get(token+":forward") not in _DENY:
        mask |= 1
    if one not in ("1", "true", "yes") and tags.get(token+":backward") not in _DENY:
        mask |= 2
    return mask


def flags(tags):
    road = tags.get("highway")
    if (road not in _HIGHWAY or tags.get("area") == "yes" or tags.get("indoor") == "yes" or
            tags.get("service") in _NO_SERVICE or tags.get("access") == "conditional" or
            tags.get("sac_scale", "hiking") != "hiking" or
            tags.get("trail_visibility") in {"no", "bad", "horrible"} or
            tags.get("conveying") in {"forward", "backward", "reversible"}):
        return 0
    available = allowed(tags)
    if not available:
        return 0
    result = 0
    if ((road in _FOOT and not (tags.get("sidewalk") == "no" and road == "tertiary")) or
            road in {"cycleway", "secondary", "primary", "track"} and tags.get("foot") in _EXPLICIT):
        result |= direction(tags, "foot")
        if road == "steps" or tags.get("step_count"):
            result |= 4
        if tags.get("incline") not in (None, "0", "0%", "no", "flat"):
            result |= 8
    one = tags.get("oneway", "yes" if road in ("motorway", "motorway_link") or
                   tags.get("junction") == "roundabout" else "no")
    if not tags.get("oneway:conditional"):
        motor = direction(tags, "vehicle", one)
        if road in _DRIVE and not any(k in tags for k in ("maxheight", "maxwidth", "maxweight")):
            result |= (motor & direction(tags, "motorcar", one) & direction(tags, "motor_vehicle", one)) << 6
        if road in _BIKE or road in {"footway", "pedestrian", "path", "track"} and tags.get("bicycle") in _EXPLICIT:
            result |= direction(tags, "bicycle", one) << 4
    result &= available
    return result if result & 243 else 0


def node_index(source, work, region="china"):
    import osmium as osm
    path = (work / (region+".nodes")).resolve()
    manifest = work / (region+".nodes.json")
    if not path.exists():
        fp = osm.FileProcessor(str(source), osm.osm.NODE).with_locations("sparse_file_array," + path.as_posix())
        # Filtering after the C++ location handler avoids constructing every
        # node as a Python object. The index is staging-only and memory-mapped.
        fp = fp.with_filter(osm.filter.KeyFilter("along:index-no-output"))
        for _ in fp:
            pass
        length = fp.node_location_storage.used_memory()
        del fp
        gc.collect()
        with path.open("r+b") as out:
            out.truncate(length)
        manifest.write_text(json.dumps({"source": REGIONS[region][1], "sha256": digest(path)}), encoding="utf8")
    if region == "china":
        expected = _NODE_SHA
    else:
        meta = json.loads(manifest.read_text(encoding="utf8"))
        expected = meta["sha256"] if meta["source"] == REGIONS[region][1] else None
    if digest(path) != expected:
        raise ValueError("Unexpected location index. Rebuild with the supplied little-endian source and pyosmium")
    return path


def extract(source, work, boxes, region="china"):
    import osmium as osm
    verify(source, region)
    start = time.monotonic()
    path = node_index(source, work, region)
    print("location index verified", flush=True)
    marker = work / "barriers.json"
    if region != "china" or marker.exists():
        checked = json.loads(marker.read_text(encoding="utf8"))
        if checked["region"] != region or checked["sha256"] != digest(work / "barriers.sqlite"):
            raise ValueError("Wrong staged barrier snapshot")
    with readonly(work / "barriers.sqlite") as db:
        nodes = {row[0]: row[1] for row in db.execute("select id,flags from blocked")}
        ways = {row[0]: row[1] for row in db.execute("select id,flags from restricted")}
    stage = work / "edges.sqlite"
    if stage.exists():
        raise ValueError("Use a fresh location for edge extraction")
    spool = sqlite3.connect(stage)
    spool.executescript("""
        pragma journal_mode=off;
        pragma synchronous=off;
        pragma temp_store=file;
        pragma cache_size=-12000;
        create table blocks(cell integer, bytes blob);
    """)
    storage = osm.index.create_map("sparse_file_array," + path.as_posix())
    resolver = osm.NodeLocationsForWays(storage)
    resolver.ignore_errors()
    inputs = osm.FileProcessor(str(source), osm.osm.WAY)
    inputs = inputs.with_filter(osm.filter.TagFilter(*[("highway", k) for k in sorted(_HIGHWAY)]))
    inputs = inputs.with_filter(resolver)
    buffer = defaultdict(bytearray)
    total = pending = processed = 0
    subsets = [(round(a*1e7), round(b*1e7), round(c*1e7), round(d*1e7)) for a,b,c,d in boxes]

    def flush():
        spool.executemany("insert into blocks values(?,?)", buffer.items())
        spool.commit()
        buffer.clear()

    for way in inputs:
        if len(way.nodes) < 2:
            continue
        mask = flags(dict(way.tags)) & ways.get(way.id, 255)
        if not mask & 243:
            continue
        if subsets and way.nodes[0].location.valid():
            first = way.nodes[0].location
            if not any(bottom <= first.y <= top and left <= first.x <= right
                       for bottom, left, top, right in subsets):
                continue
        previous = None
        for v in way.nodes:
            loc = v.location
            ref = v.ref
            use = mask & nodes.get(ref, 255)
            if not loc.valid() or not use & 243:
                previous = None
                continue
            # Preserve the 1e-6° coordinates used by the core walking tiles.
            y, x = round(loc.y/10), round(loc.x/10)
            if previous:
                u, lat, lon, old = previous
                if (use & old & 243 and ref != u and (lat != y or lon != x)
                        and abs(lat-y) <= TILE and abs(lon-x) <= TILE):
                    cell = ((lat+y) // (TILE*2)) * STRIDE + (lon+x) // (TILE*2)
                    buffer[cell].extend(EDGE.pack(u, lat, lon, ref, y, x, use & old))
                    pending += 1
            previous = ref, y, x, use
        if pending >= 450_000 or len(buffer) >= 90_000:
            flush()
            total += pending
            pending = 0
        processed += 1
        if processed % 250_000 == 0:
            print("ways", processed, "edges", total+pending, "seconds", round(time.monotonic()-start, 1), flush=True)
    flush()
    total += pending
    print("sorting", total, "edges", flush=True)
    spool.execute("create index by_cell on blocks(cell)")
    spool.execute("pragma user_version=1")
    spool.commit()
    spool.close()
    (work / "edges.json").write_text(json.dumps({"edges": total, "ways": processed, "boxes": boxes,
                                                "region": region}), encoding="utf8")


def pack(root, work, region="china"):
    metadata = json.loads((work / "edges.json").read_text(encoding="utf8"))
    if metadata.get("region", "china") != region:
        raise ValueError("Wrong staged road region")
    if region != "china":
        root = root / region
    dest = root / "roads.sqlite"
    partial = work / "roads.tmp"
    if partial.exists() or dest.exists():
        raise ValueError("Output already exists")
    database = sqlite3.connect(partial)
    database.executescript("""
        pragma journal_mode=off;
        pragma synchronous=off;
        pragma page_size=1024;
        pragma temp_store=file;
        pragma cache_size=-16000;
        create table road(cell integer primary key, data blob);
    """)
    count = edges = 0
    def emit(key, data):
        nonlocal count, edges
        if len(data) > 3_999_990 or len(data) % EDGE.size:
            raise ValueError("Invalid road cell")
        zipped = zlib.compress(MAGIC + data, level=3, wbits=31)
        database.execute("insert into road values(?,?)", (key, zipped))
        count += 1
        edges += len(data) // EDGE.size
        if count % 100_000 == 0:
            database.commit()
            print("cells", count, "edges", edges, "MB", partial.stat().st_size//1_000_000, flush=True)

    with readonly(work / "edges.sqlite") as db:
        prev, block = None, bytearray()
        db.execute("pragma cache_size=-48000")
        for key, data in db.execute("select cell, bytes from blocks order by cell,rowid"):
            if prev is not None and key != prev:
                emit(prev, block)
                block.clear()
            block.extend(data)
            prev = key
        if prev is not None:
            emit(prev, block)
    if not count or edges != metadata["edges"]:
        raise ValueError("Source/output edge count disagrees")
    database.execute("pragma user_version=1")
    database.commit()
    if database.execute("pragma quick_check").fetchone()[0] != "ok":
        raise ValueError("Corrupt packed graph")
    database.close()
    metadata.update(snapshotAt=OSM_DATE, source=REGIONS[region][0], tiles=count,
                    bytes=partial.stat().st_size, sha256=digest(partial))
    partial.replace(dest)
    (root / "roads.json").write_text(json.dumps(metadata, ensure_ascii=False, indent=2), encoding="utf8")
    print(metadata, flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("data", type=Path)
    parser.add_argument("work", type=Path)
    parser.add_argument("pbf", type=Path)
    parser.add_argument("--bbox", type=float, nargs=4, action="append")
    parser.add_argument("--region", choices=tuple(REGIONS), default="china")
    parser.add_argument("--stage", choices=("extract", "pack", "both"), default="both")
    args = parser.parse_args()
    if args.stage in ("extract", "both"):
        extract(args.pbf, args.work, args.bbox or [], args.region)
    if args.stage in ("pack", "both"):
        pack(args.data, args.work, args.region)

