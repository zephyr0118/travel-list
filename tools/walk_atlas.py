"""Build the offline pedestrian tiles. Input is an unmodified Geofabrik PBF.

Data © OpenStreetMap contributors, ODbL 1.0.
https://www.openstreetmap.org/copyright
https://opendatacommons.org/licenses/odbl/1-0/

Usage (from the source root):
    python tools/walk_atlas.py --work <workdir> <province>.pbf ...
    python tools/walk_atlas.py --work <workdir> --compact 2 --assemble
The second invocation combines all previously built provinces. No requests are made.
"""
from __future__ import annotations
from collections import defaultdict
from pathlib import Path
import argparse
import gc
import gzip
import hashlib
import json
import struct
import sys
from typing import NamedTuple

import osmium as osm
import shapely as geo
from map_labels import label_issue, public_map_label


ROOT = Path("app/src/main/assets/cities")
TARGET = Path("app/src/main/assets/walk61")
MICRO = 1_000_000
TILE = 10_000
CELL = 2_500
# Retain the 7 x 7 microcell envelope at the centre of each mapped attraction.
# Keep partially mapped sites as candidates, never infer access across gaps.
HALF_CELLS = 3

DENY = {"no", "private", "customers", "permit", "delivery", "destination",
        "agricultural", "forestry", "military", "conditional", "restricted"}
WALK = {"footway", "pedestrian", "residential", "living_street", "path",
        "steps", "service", "unclassified", "tertiary"}
FOOT_EXPLICIT = {"yes", "designated", "permissive", "official"}
BARRIERS = {"wall", "fence", "hedge", "block", "jersey_barrier", "retaining_wall",
            "debris", "guard_rail", "city_wall", "ditch", "construction", "stile"}
SITES = {"attraction", "theme_park", "museum", "zoo", "viewpoint",
         "aquarium", "gallery", "artwork"}
FEATURES = {"peak", "cave_entrance", "beach", "waterfall", "spring", "cape"}
# These ordinals form part of the file format (WalkTiles.kt).
SITE, GATE, WC, REST, WHARF, LIFT, STATION, LOOKOUT, HELP, WATER = range(10)
FLAGS_FORWARD, FLAGS_REVERSE, FLAGS_STAIRS, FLAGS_SLOPE = 1, 2, 4, 8
EDGE = struct.Struct(">qiiqiiB")


class Place(NamedTuple):
    ref: int
    lat: int
    lon: int
    kind: int
    name: str


def blocked(t) -> bool:
    return (t.get("access") in DENY or t.get("foot") in DENY or
            t.get("barrier") in BARRIERS or t.get("locked") == "yes" or
            t.get("construction") or t.get("opening_hours") == "closed" or
            t.get("access:conditional") or t.get("foot:conditional") or
            t.get("disused") == "yes" or t.get("seasonal") == "yes")


def direction(t) -> int:
    if blocked(t) or t.get("area") == "yes" or t.get("indoor") == "yes":
        return 0
    if t.get("highway") not in WALK and not (
        t.get("highway") in ("cycleway", "secondary", "primary", "track")
        and t.get("foot") in FOOT_EXPLICIT
    ):
        return 0
    if (t.get("service") in {"driveway", "parking_aisle", "emergency_access"}
            or t.get("sac_scale", "hiking") != "hiking"
            or t.get("trail_visibility") in {"no", "bad", "horrible"}
            or t.get("sidewalk") == "no" and t.get("highway") == "tertiary"
            or t.get("ford") or t.get("conveying") in ("forward", "backward", "reversible")):
        return 0
    one = t.get("oneway:foot", "no")
    flags = 0
    if one != "-1" and t.get("foot:forward") not in DENY:
        flags |= FLAGS_FORWARD
    if one not in {"1", "yes", "true"} and t.get("foot:backward") not in DENY:
        flags |= FLAGS_REVERSE
    if not flags:
        return 0
    if t.get("highway") == "steps" or t.get("step_count"):
        flags |= FLAGS_STAIRS
    if t.get("incline") not in (None, "0", "0%", "no", "flat"):
        flags |= FLAGS_SLOPE
    return flags


def kind(t, name):
    if t.get("amenity") == "toilets":
        return WC
    if t.get("amenity") in ("shelter", "bench") or t.get("tourism") == "picnic_site":
        return REST
    if t.get("amenity") == "drinking_water":
        return WATER
    if t.get("tourism") == "information" and t.get("information") in ("office", "visitor_centre"):
        return HELP
    if t.get("aerialway") == "station":
        return LIFT
    if t.get("amenity") == "ferry_terminal" or t.get("man_made") == "pier" and name:
        return WHARF
    if t.get("barrier") in ("gate", "turnstile", "swing_gate") or (
        t.get("entrance") in ("main", "exit", "yes") and name
    ):
        return GATE
    if t.get("railway") in ("station", "subway_entrance") and name or (
        t.get("public_transport") == "station" and name
    ):
        return STATION
    if name and t.get("tourism") == "viewpoint":
        return LOOKOUT
    if name and (t.get("tourism") in SITES or t.get("leisure") in ("park", "garden", "nature_reserve")
                 or t.get("historic") in ("castle", "ruins", "fort", "monument",
                                          "archaeological_site", "memorial")
                 or t.get("natural") in FEATURES or t.get("amenity") == "place_of_worship"):
        return SITE
    return None


def xy(lat, lon):
    return round(lat * MICRO), round(lon * MICRO)


def collect(path: Path):
    sites = []
    denied = set()
    coverage = set()
    areas = []
    # Nodes precede ways in the extracts. Only named closed polygons establish
    # containment. A nearby item never inherits the attraction's identity.
    fp = osm.FileProcessor(str(path), osm.osm.NODE | osm.osm.WAY).with_locations()
    fp = fp.with_filter(osm.filter.KeyFilter(
        "entrance", "barrier", "amenity", "railway", "tourism", "natural",
        "public_transport", "historic", "access", "foot", "aerialway", "leisure",
        "man_made", "access:conditional", "foot:conditional", "locked"))
    for obj in fp:
        t = obj.tags
        if blocked(t):
            if obj.is_node():
                denied.add(obj.id)
            continue
        name = " ".join((t.get("name:zh") or t.get("name") or "").split())
        if len(name) > 70:
            continue
        k = kind(t, name)
        if k is None:
            continue
        shape = None
        if obj.is_node():
            if not obj.location.valid():
                continue
            ref = obj.id
            lat, lon = xy(obj.location.lat, obj.location.lon)
        else:
            pts = [(n.lon, n.lat) for n in obj.nodes if n.location.valid()]
            if len(pts) < 2:
                continue
            ref = -obj.id
            if pts[0] == pts[-1] and len(pts) >= 4:
                shape = geo.Polygon(pts)
                if shape.is_empty or not shape.is_valid:
                    continue
                p = shape.representative_point()
                if k == SITE:
                    areas.append((ref, shape))
            elif k == WHARF:
                p = geo.LineString(pts).interpolate(.5, normalized=True)
            else:
                continue
            lat, lon = xy(p.y, p.x)
        sites.append(Place(ref, lat, lon, k, name))
        if k in (SITE, LOOKOUT, LIFT, WHARF):
            x, y = lat // CELL, lon // CELL
            for i in range(x - HALF_CELLS, x + HALF_CELLS + 1):
                for j in range(y - HALF_CELLS, y + HALF_CELLS + 1):
                    coverage.add((i, j))
    del fp
    gc.collect()
    tree = geo.STRtree([a[1] for a in areas])
    tiles = defaultdict(list)
    for s in sites:
        if (s.lat // CELL, s.lon // CELL) not in coverage:
            continue
        candidates = tree.query(geo.Point(s.lon / MICRO, s.lat / MICRO), predicate="covered_by")
        # For a park inside a larger park, ensure that its own polygon is covered.
        own = next((areas[i][1] for i in candidates if areas[i][0] == s.ref), None)
        parents = [(areas[i][1].area, areas[i][0]) for i in candidates if areas[i][0] != s.ref
                   and (own is None or areas[i][1].area > own.area and areas[i][1].covers(own))]
        parent = min(parents)[1] if parents else 0
        tiles[s.lat // TILE, s.lon // TILE].append((s, parent))
    return coverage, denied, tiles


def collect_paths(path, coverage, denied):
    fp = osm.FileProcessor(str(path), osm.osm.NODE | osm.osm.WAY).with_locations()
    fp = fp.with_filter(osm.filter.EntityFilter(osm.osm.WAY))
    fp = fp.with_filter(osm.filter.KeyFilter("highway"))
    raw = defaultdict(bytearray)
    for obj in fp:
        flags = direction(obj.tags)
        if not flags:
            continue
        previous = None
        for node in obj.nodes:
            if node.ref in denied or not node.location.valid():
                previous = None
                continue
            current = (node.ref, *xy(node.lat, node.lon))
            if previous is not None and previous[0] != current[0]:
                lat = (previous[1] + current[1]) // 2
                lon = (previous[2] + current[2]) // 2
                # Never create a long shortcut across uncharted terrain.
                if ((lat // CELL, lon // CELL) in coverage and
                    abs(previous[1] - current[1]) < TILE and abs(previous[2] - current[2]) < TILE):
                    raw[lat // TILE, lon // TILE] += EDGE.pack(*previous, *current, flags)
            previous = current
    return raw


def uint(dst, v):
    assert v >= 0
    while v > 127:
        dst.append((v & 127) | 128)
        v >>= 7
    dst.append(v)


def sint(dst, v):
    uint(dst, -v * 2 - 1 if v < 0 else v * 2)


def encode(raw, sites):
    # Always identify intersections by OSM node id, not by position. Distinct
    # levels of a bridge can occupy the same coordinate without being connected.
    nodes = {}
    links = set()
    for a, y, x, b, v, u, flags in EDGE.iter_unpack(raw):
        nodes[a] = y, x
        nodes[b] = v, u
        links.add((a, b, flags))
    out = bytearray(b"WA61")
    uint(out, len(nodes))
    ids = {}
    prev = py = px = 0
    for i, a in enumerate(sorted(nodes)):
        ids[a] = i
        y, x = nodes[a]
        uint(out, a - prev)
        sint(out, y - py)
        sint(out, x - px)
        prev, py, px = a, y, x
    uint(out, len(links))
    prev = 0
    for a, b, flags in sorted(links):
        uint(out, ((ids[a] - prev) << 4) | flags)
        sint(out, ids[b] - ids[a])
        prev = ids[a]
    uint(out, len(sites))
    for s, parent in sorted(sites):
        sint(out, s.ref)
        sint(out, parent)
        sint(out, s.lat)
        sint(out, s.lon)
        uint(out, s.kind)
        data = s.name.encode("utf-8")
        uint(out, len(data))
        out.extend(data)
    return gzip.compress(out, compresslevel=8, mtime=0)


def build(path, work):
    expected = json.loads((ROOT / (path.stem + ".json")).read_text("utf8"))
    with path.open("rb") as src:
        if hashlib.file_digest(src, "sha256").hexdigest() != expected["sha256"]:
            raise ValueError("Input does not match the recorded source for " + path.stem)
    coverage, denied, sites = collect(path)
    print(path.stem, "sites", sum(map(len, sites.values())), "cells", len(coverage), flush=True)
    paths = collect_paths(path, coverage, denied)
    path_count = sum(map(len, paths.values())) // EDGE.size
    with (work / (path.stem + ".tiles")).open("wb") as dst:
        # Facility-only tiles stay available even when no path can be established.
        for y, x in sorted(sites.keys() | paths.keys()):
            chunk = encode(paths.get((y, x), b""), sites.get((y, x), []))
            dst.write(struct.pack(">iiI", y, x, len(chunk)))
            dst.write(chunk)
    print(path.stem, "edges", path_count, "bytes", (work / (path.stem + ".tiles")).stat().st_size,
          flush=True)


def decode(chunk):
    data = gzip.decompress(chunk)
    if not data.startswith(b"WA61"):
        raise ValueError("Unexpected tile")
    i = 4

    def unsigned():
        nonlocal i
        value = shift = 0
        while True:
            v = data[i]
            i += 1
            value |= (v & 127) << shift
            if v <= 127:
                return value
            shift += 7

    def signed():
        v = unsigned()
        return -(v // 2) - 1 if v & 1 else v // 2

    nodes = []
    ref = y = x = 0
    for _ in range(unsigned()):
        ref += unsigned()
        y += signed()
        x += signed()
        nodes.append((ref, y, x))
    a = 0
    edges = []
    for _ in range(unsigned()):
        n = unsigned()
        a += n >> 4
        b = a + signed()
        edges.append((nodes[a], nodes[b], n & 15))
    sites = []
    for _ in range(unsigned()):
        ref, parent, y, x, kind, length = signed(), signed(), signed(), signed(), unsigned(), unsigned()
        name = data[i:i + length].decode("utf-8")
        i += length
        sites.append((Place(ref, y, x, kind, name), parent))
    assert i == len(data)
    return edges, sites


def load_tiles(tiles):
    with tiles.open("rb") as src:
        while header := src.read(12):
            y, x, length = struct.unpack(">iiI", header)
            chunk = src.read(length)
            if len(chunk) != length:
                raise ValueError("Incomplete tile")
            yield y, x, chunk


def public_sites(sites, rejected):
    """Never export a private label, its coordinates or a link to its identity."""
    for point, parent in sites:
        name = public_map_label(point.name)
        if point.ref not in rejected and name is not None:
            yield point._replace(name=name), (0 if parent in rejected else parent)


def compact(tiles, radius, output):
    # Retain the small walkable neighbourhood, including its one-way links and
    # facilities. The broad intermediate allows building larger offline packs.
    coverage = set()
    cell = 1_000
    r = int(radius)
    offsets = [(a, b) for a in range(-r, r + 1) for b in range(-r, r + 1)
               if a * a + b * b <= radius * radius]
    # Extend the dataset around viewpoint and transfer access, and along
    # explicitly mapped features within named attraction boundaries.
    outer = [(a, b) for a in range(-3, 4) for b in range(-3, 4) if a*a + b*b <= 9]
    inner = [(a, b) for a in range(-1, 2) for b in range(-1, 2)]
    rejected = set()
    for y, x, chunk in load_tiles(tiles):
        for s, parent in decode(chunk)[1]:
            if public_map_label(s.name) is None:
                rejected.add(s.ref)
            extent = (outer if s.kind in (LIFT, WHARF, LOOKOUT) else
                      offsets if s.kind == SITE else inner if parent else ())
            coverage.update((s.lat // cell + a, s.lon // cell + b) for a, b in extent)
    edges = 0
    places = 0
    output.mkdir(parents=True, exist_ok=True)
    with (output / tiles.name).open("wb") as dst:
        for y, x, chunk in load_tiles(tiles):
            raw = bytearray()
            links, sites = decode(chunk)
            for a, b, flag in links:
                if ((a[1] + b[1]) // (2 * cell), (a[2] + b[2]) // (2 * cell)) in coverage:
                    raw += EDGE.pack(*a, *b, flag)
                    edges += 1
            sites = [(s, parent) for s, parent in public_sites(sites, rejected) if parent or
                     (s.lat // cell, s.lon // cell) in coverage]
            places += len(sites)
            if raw or sites:
                blob = encode(raw, sites)
                dst.write(struct.pack(">iiI", y, x, len(blob)))
                dst.write(blob)
    print(tiles.stem, "edges", edges, "sites", places, "bytes", (output / tiles.name).stat().st_size,
          flush=True)


def assemble(work):
    files = sorted(work.glob("*.tiles"))
    if not files:
        sys.exit("No tiles in work directory.")
    TARGET.mkdir(exist_ok=True)
    with (TARGET / "index.tsv").open("w", encoding="utf8", newline="\n") as index:
        for tiles in files:
            with tiles.open("rb") as src, (TARGET / (tiles.stem + ".bin")).open("wb") as dst:
                while header := src.read(12):
                    y, x, length = struct.unpack(">iiI", header)
                    chunk = src.read(length)
                    if length != len(chunk) or not gzip.decompress(chunk).startswith(b"WA61"):
                        raise ValueError("Incomplete tile")
                    if any(label_issue(site.name) for site, _ in decode(chunk)[1]):
                        raise ValueError("Unfiltered walk label, run the --compact stage first.")
                    index.write(f"{y}\t{x}\t{tiles.stem}\t{dst.tell()}\t{length}\n")
                    dst.write(chunk)
    print("Pack bytes", sum(p.stat().st_size for p in TARGET.iterdir()))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--assemble", action="store_true")
    parser.add_argument("--compact", type=float, help="Radius in 0.001 degree cells")
    parser.add_argument("paths", nargs="*", type=Path)
    args = parser.parse_args()
    args.work.mkdir(exist_ok=True, parents=True)
    for source in args.paths:
        build(source, args.work)
        gc.collect()
    folder = args.work
    if args.compact:
        folder = args.work / ("compact-" + str(args.compact))
        for f in sorted(args.work.glob("*.tiles")):
            compact(f, args.compact, folder)
    if args.assemble:
        assemble(folder)
