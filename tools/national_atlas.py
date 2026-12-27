"""A regional OSM map for trips outside the detailed city extracts.

© OpenStreetMap contributors, https://www.openstreetmap.org/copyright
Derivative database shared under https://opendatacommons.org/licenses/odbl/1-0/

Run from the repository root with Python 3.11+, osmium, shapely 2 and numpy.
    python tools/national_atlas.py nodes <china.pbf> --work <empty directory>
    python tools/national_atlas.py extract <china.pbf> --work <same directory>
    python tools/national_atlas.py pack <china.pbf> --work <same directory>
The intermediate files never go in the APK. Run stages independently to resume.
All paths are geographic context only. Do not use these lines for navigation.
"""
from __future__ import annotations

import argparse
from collections import Counter, defaultdict
import gc
import gzip
import hashlib
from itertools import groupby
import json
from math import floor, ceil
import os
from pathlib import Path
import sqlite3
import struct
from time import perf_counter

# The rest of the toolchain can continue working while this extractor runs.
for variable in ("OSMIUM_POOL_THREADS", "OPENBLAS_NUM_THREADS", "OMP_NUM_THREADS", "MKL_NUM_THREADS"):
    os.environ.setdefault(variable, "1")

import numpy as np
import osmium as osm
import shapely as shp
from map_labels import public_map_label

BASE = Path("app/src/main/assets/national61")
SOURCE = "https://download.geofabrik.de/asia/china/china-261225.osm.pbf"
PUBLISHED = "ce1816f3ac813e4eba271d86c9825edd"
DIGEST = "4e8717ff78b8676f526e86797587ec25397da69e45c45bfabce41e1c3d878da6"
VERSION = "2026-12-25T21:21:35Z"
NODE_FORMAT = np.dtype([("ref", "<i8"), ("lon", "<i4"), ("lat", "<i4")])
TOWN_RANK = {"city": 0, "county": 1, "town": 2, "suburb": 3, "quarter": 4,
             "village": 5, "station": 6, "aerodrome": 6, "district": 1}
# These type codes are the on-device layer order, not route classifications.
MOTOR, TRUNK, PRIMARY, SECONDARY, TERTIARY, LOCAL, METRO, RAIL, RIVER, COAST, LAKE, PARK = range(12)
CATEGORIES = {
    "highway": {"motorway": MOTOR, "trunk": TRUNK, "primary": PRIMARY,
                "secondary": SECONDARY, "tertiary": TERTIARY, "pedestrian": LOCAL,
                "living_street": LOCAL, "residential": LOCAL, "unclassified": LOCAL},
    "railway": {"rail": RAIL, "light_rail": METRO, "subway": METRO},
    "natural": {"water": LAKE, "coastline": COAST},
    "waterway": {"river": RIVER, "canal": RIVER, "riverbank": LAKE},
    "leisure": {"park": PARK, "garden": PARK, "nature_reserve": PARK},
}
CLOSED = {LAKE, PARK}
REGIONAL = {MOTOR, TRUNK, PRIMARY, RAIL, RIVER, COAST}
SCALE = 100_000
LEVEL = 1 << 24
STRIDE = 4096
COVER = 40
BATCH = 4096


def key(z, y, x):
    return z * LEVEL + y * STRIDE + x


def grid(key):
    return key // LEVEL, key % LEVEL // STRIDE, key % STRIDE


def clean(value):
    return " ".join((value or "").split())


def title(tags):
    return clean(tags.get("name:zh-Hans") or tags.get("name:zh") or tags.get("name"))


def file_hash(path):
    with path.open("rb") as src:
        return hashlib.file_digest(src, "sha256").hexdigest()


def text_json(file, obj):
    file.write_text(json.dumps(obj, ensure_ascii=False, sort_keys=True, indent=2) + "\n",
                    encoding="utf8", newline="\n")


def verify_index(path):
    previous = 0
    count = 0
    with path.open("rb") as stream:
        while len(rows := np.fromfile(stream, dtype=NODE_FORMAT, count=256_000)):
            ids = rows["ref"]
            if ids[0] <= previous or np.any(ids[1:] <= ids[:-1]):
                raise ValueError("The source must contain unique, ascending node IDs.")
            if np.any(np.abs(rows["lat"].astype("i8")) > 900_000_000) or np.any(
                    np.abs(rows["lon"].astype("i8")) > 1_800_000_000):
                raise ValueError("Invalid coordinate in location array.")
            previous = ids[-1]
            count += len(ids)
    if path.stat().st_size != count * NODE_FORMAT.itemsize or not count:
        raise ValueError("Invalid index length")
    return count


def nodes(source, work):
    output = work / "china.nodes"
    if output.exists():
        raise ValueError("Use an empty work directory for an index build.")
    t = perf_counter()
    reader = osm.io.Reader(str(source))
    version = reader.header().get("osmosis_replication_timestamp")
    reader.close()
    meta = {"bytes": source.stat().st_size, "sha256": file_hash(source), "version": version}
    with source.open("rb") as src:
        meta["md5"] = hashlib.file_digest(src, lambda: hashlib.md5(usedforsecurity=False)).hexdigest()
    print("source", meta, flush=True)
    storage = "sparse_file_array," + output.resolve().as_posix()
    fp = osm.FileProcessor(str(source), osm.osm.NODE).with_locations(storage)
    fp = fp.with_filter(osm.filter.KeyFilter("place", "railway", "aeroway"))
    records = 0
    with (work / "china.towns.tsv").open("w", encoding="utf8", newline="\n") as towns:
        for obj in fp:
            tags = obj.tags
            place = tags.get("place")
            if not place and tags.get("railway") == "station":
                place = "station"
            if not place and tags.get("aeroway") == "aerodrome":
                place = "aerodrome"
            if not place or not obj.location.valid() or not title(tags):
                continue
            fields = [str(obj.id), str(obj.location.y), str(obj.location.x), place,
                      tags.get("name:zh-Hans") or tags.get("name:zh"), tags.get("name"),
                      tags.get("name:en"), tags.get("population"), tags.get("admin_level"),
                      tags.get("wikidata"), tags.get("is_in")]
            towns.write("\t".join(map(clean, fields)) + "\n")
            records += 1
            if records % 100_000 == 0:
                print("towns", records, "memory-mapped bytes", fp.node_location_storage.used_memory(), flush=True)
    length = fp.node_location_storage.used_memory()
    del fp
    gc.collect()
    # libosmium grows the disk array in blocks. Do not let the reserved tail
    # appear as empty OSM objects when reopening the index for the way pass.
    with output.open("r+b") as file:
        file.truncate(length)
    meta["nodes"] = verify_index(output)
    meta["town_rows"] = records
    text_json(work / "source.json", meta)
    print(meta, "verified in", round(perf_counter() - t, 1), "s", flush=True)


def place_rows(work):
    with (work / "china.towns.tsv").open(encoding="utf8") as source:
        for line in source:
            f = line.rstrip("\r\n").split("\t")
            rank = TOWN_RANK.get(f[3])
            name = f[4] or f[5] or f[6]
            if rank is None or len(name) < 2 or len(name) > 24:
                continue
            try:
                population = int(f[7].replace(",", ""))
            except ValueError:
                population = 0
            yield int(f[1]) * 1e-7, int(f[2]) * 1e-7, rank, name, population, int(f[0])


def focus_grid(work):
    # Class and population determine density, never a list of test cities.
    focus = {}
    for lat, lon, rank, _, pop, _ in place_rows(work):
        if rank in (4, 5):
            continue
        radius = (6 if pop >= 2_000_000 else 4) if rank == 0 else 2 if rank == 1 else 1
        for i in range(-radius, radius + 1):
            for j in range(-radius, radius + 1):
                if i * i + j * j > radius * radius + 1:
                    continue
                cell = (floor(lat * COVER) + i) * 8192 + floor(lon * COVER) + j
                focus[cell] = min(focus.get(cell, 99), rank)
    return focus


def category(tags):
    for tag, values in CATEGORIES.items():
        kind = values.get(tags.get(tag))
        if kind is not None:
            return kind
    return None


def connect(work):
    con = sqlite3.connect(work / "base.sqlite")
    con.execute("pragma journal_mode=off")
    con.execute("pragma synchronous=off")
    con.execute("pragma cache_size=-16000")
    con.execute("pragma temp_store=file")
    return con


def encoded(points):
    return np.rint(points * SCALE).astype("<i4").tobytes()


def fragments(line, bounds, kind, tier):
    # Quarter-degree street tiles and one-degree regional tiles. Split precisely
    # at tile boundaries, so tile order cannot introduce synthetic segments.
    stride = 1 if tier == 0 else 4
    a, b, c, d = (floor(float(v) * stride) for v in bounds)
    if a == c and b == d:
        yield key(tier, b, a), encoded(shp.get_coordinates(line))
        return
    if (c - a + 1) * (d - b + 1) > 1024:
        return
    if kind in CLOSED:
        points = shp.get_coordinates(line)
        if len(points) < 4:
            return
        line = shp.Polygon(points)
        if not line.is_valid:
            return
    for y in range(b, d + 1):
        for x in range(a, c + 1):
            shape = shp.clip_by_rect(line, x / stride, y / stride, (x + 1) / stride, (y + 1) / stride)
            for part in shp.get_parts(shape):
                if part.geom_type == "Polygon" and kind in CLOSED:
                    yield key(tier, y, x), encoded(shp.get_coordinates(part.exterior))
                elif part.geom_type == "LineString" and kind not in CLOSED:
                    yield key(tier, y, x), encoded(shp.get_coordinates(part))


def batch_rows(batch, focus, stats):
    data, kinds, names = zip(*batch)
    geometries = shp.from_wkb(data)
    bounds = shp.bounds(geometries)
    simple = shp.simplify(geometries, .00004, preserve_topology=False)
    for i, line in enumerate(simple):
        k = kinds[i]
        box = bounds[i]
        name = names[i]
        centre = floor((box[1] + box[3]) * COVER * .5) * 8192 + floor((box[0] + box[2]) * COVER * .5)
        rank = focus.get(centre, 99)
        size = max(box[2] - box[0], box[3] - box[1])
        if k in CLOSED and (size < .001 or rank == 99 and size < .008 or not line.is_closed):
            continue
        if k == LOCAL and (rank > 2 or not name and rank > 1):
            continue
        if k == TERTIARY and rank > 3 and not name:
            continue
        if k == RIVER and rank == 99 and not name and size < .025:
            continue
        if k == SECONDARY and rank == 99 and not name:
            continue
        if k in REGIONAL:
            for cell, blob in fragments(line, box, k, 0):
                stats[0, k] += len(blob) // 8
                yield cell, k, blob, "", rank
        for cell, blob in fragments(line, box, k, 1):
            stats[1, k] += len(blob) // 8
            yield cell, k, blob, name, rank


def extract(source, work):
    meta = json.loads((work / "source.json").read_text(encoding="utf8"))
    if source.stat().st_size != meta["bytes"] or file_hash(source) != meta["sha256"]:
        raise ValueError("The way pass needs the same file as the node pass.")
    idx = work / "china.nodes"
    if idx.stat().st_size != meta["nodes"] * 16:
        raise ValueError("Missing or incomplete location index.")
    if (work / "base.sqlite").exists():
        raise ValueError("Use a new work directory for the way pass.")
    t = perf_counter()
    con = connect(work)
    con.execute("create table paths(cell integer, kind integer, line blob, name text, rank integer)")
    focus = focus_grid(work)
    print("focus cells", len(focus), flush=True)
    locations = osm.index.create_map("sparse_file_array," + idx.resolve().as_posix())
    handler = osm.NodeLocationsForWays(locations)
    handler.ignore_errors()
    tags = [(tag, value) for tag, values in CATEGORIES.items() for value in values]
    ways = osm.FileProcessor(str(source), osm.osm.WAY).with_filter(osm.filter.TagFilter(*tags))
    # The C++ tag filter precedes node lookups, avoiding work on unneeded ways.
    ways = ways.with_filter(handler)
    wkb = osm.geom.WKBFactory()
    stats = Counter()
    batch = []
    done = 0

    def flush():
        con.executemany("insert into paths values (?,?,?,?,?)", batch_rows(batch, focus, stats))
        con.commit()
        batch.clear()

    for way in ways:
        if len(way.nodes) < 2:
            continue
        tags = way.tags
        k = category(tags)
        if k is None:
            continue
        if k == RAIL and (tags.get("service") or tags.get("usage") in ("industrial", "military")):
            continue
        if k in CLOSED and way.nodes[0].ref != way.nodes[-1].ref:
            continue
        name = title(tags)
        if len(name) > 22:
            name = ""
        try:
            blob = bytes.fromhex(wkb.create_linestring(way))
        except (osm.InvalidLocationError, RuntimeError, ValueError):
            continue
        batch.append((blob, k, name))
        done += 1
        if len(batch) == BATCH:
            flush()
            if done % (BATCH * 64) == 0:
                print("features", done, "s", round(perf_counter() - t), flush=True)
    if batch:
        flush()
    print("indexing", done, "features", dict(sorted(stats.items())), flush=True)
    con.execute("create index by_cell on paths(cell)")
    con.commit()
    con.close()
    print("extracted in", round(perf_counter() - t, 1), "s", flush=True)



def UINT(buf, value):
    if value < 0:
        raise ValueError("Unsigned value required")
    while value > 127:
        buf.append((value & 127) | 128)
        value >>= 7
    buf.append(value)


def delta(buf, value):
    UINT(buf, 2 * value if value >= 0 else -2 * value - 1)


def named_places(work):
    labels = defaultdict(list)
    for lat, lon, rank, name, pop, _ in place_rows(work):
        if rank == 5 and pop < 1000:
            continue
        if rank <= 1:
            labels[key(0, floor(lat), floor(lon))].append((rank, -pop, lon, lat, name))
        labels[key(1, floor(lat * 4), floor(lon * 4))].append((rank, -pop, lon, lat, name))
    return labels


def combine(lines, tolerance, polygon, factor, origin):
    # Merge only connected pieces in the same visual layer before simplification.
    # No result of this operation enters the routing engine.
    if not lines:
        return []
    points = np.concatenate(lines)
    indices = np.repeat(np.arange(len(lines)), [len(v) for v in lines])
    parts = shp.linestrings(points, indices=indices)
    if not polygon:
        parts = shp.get_parts(shp.line_merge(shp.multilinestrings(parts)))
    reduced = shp.simplify(parts, tolerance, preserve_topology=False)
    xy, rows = shp.get_coordinates(reduced, return_index=True)
    if not len(xy):
        return []
    xy = np.rint((xy - origin) * factor).astype("i4")
    keep = np.r_[True, np.any(xy[1:] != xy[:-1], axis=1) | (rows[1:] != rows[:-1])]
    xy, rows = xy[keep], rows[keep]
    result = []
    edges = np.r_[0, np.flatnonzero(rows[1:] != rows[:-1]) + 1, len(rows)]
    for a, b in zip(edges, edges[1:]):
        if b - a < (4 if polygon else 2):
            continue
        seq = xy[a:b].tolist()
        if not polygon and tuple(seq[-1]) < tuple(seq[0]):
            seq.reverse()
        result.append(seq)
    result.sort(key=lambda seq: (seq[0][1] // 120, seq[0][0], seq[0][1]))
    return result


def encode_tile(cell, rows, names, preset):
    tier, y, x = grid(cell)
    units = 1 if tier == 0 else 4
    origin = np.array([x, y]) * (SCALE // units)
    quant = (2500 if tier == 0 else 6250)
    factor = quant * units / SCALE
    batches = defaultdict(list)
    closest = [99] * 12
    for _, kind, raw, name, rank in rows:
        line = np.frombuffer(raw, dtype="<i4").reshape((-1, 2))
        if len(line) < 2:
            continue
        extent = int(np.ptp(line, axis=0).max())
        if tier:
            if kind == LOCAL and not name and (rank > 0 or preset == "compact"):
                continue
            if kind == TERTIARY and rank >= 3 and (not name or preset == "compact"):
                continue
            if kind == LAKE and (extent < 175 or extent < 700 and not name and rank > 2):
                continue
            if kind == SECONDARY and preset == "compact" and rank > 3:
                continue
            if name and 2 <= len(name) <= 12 and kind not in (MOTOR, TRUNK, RAIL):
                middle = line[len(line) // 2]
                order = 7 if kind in (PARK, LAKE, RIVER) else 8 if kind in (PRIMARY, SECONDARY, METRO) else 9
                names.append((order, -extent, middle[0] / SCALE, middle[1] / SCALE, name))
        elif kind == RIVER and extent < 800:
            continue
        batches[kind].append(line)
        closest[kind] = min(closest[kind], rank)
    buf = bytearray(b"RA61")
    UINT(buf, quant)
    stats = Counter()
    prev_x = prev_y = 0
    for kind in range(12):
        if tier:
            tolerance = 10 if kind not in (RAIL, COAST, RIVER, LAKE, PARK) else 16
            if preset == "compact":
                tolerance *= 1.5
            if kind in REGIONAL and closest[kind] > 2:
                tolerance = max(tolerance, 32 if preset == "balanced" else 47)
        else:
            tolerance = 100 if kind in (COAST, RIVER, RAIL) else 85
        paths = combine(batches[kind], tolerance, kind in CLOSED, factor, origin)
        UINT(buf, len(paths))
        for path in paths:
            UINT(buf, len(path))
            for a, b in path:
                if not (0 <= a <= quant and 0 <= b <= quant):
                    raise ValueError("Vertex outside tile")
                delta(buf, a - prev_x)
                delta(buf, b - prev_y)
                prev_x, prev_y = a, b
            stats[kind] += len(path)
    seen = set()
    cells = set()
    text = []
    for priority, _, lon, lat, name in sorted(names):
        name = public_map_label(name)
        if not name or name in seen:
            continue
        x0 = round((lon * units - x) * quant)
        y0 = round((lat * units - y) * quant)
        if x0 < 0 or x0 > quant or y0 < 0 or y0 > quant:
            continue
        granularity = 380 if priority >= 8 else 150
        anchor = (priority // 4, x0 // granularity, y0 // granularity)
        if priority >= 3 and anchor in cells:
            continue
        seen.add(name)
        cells.add(anchor)
        text.append((priority, x0, y0, name))
    if not stats and not text:
        return None, stats
    UINT(buf, len(text))
    for p, x0, y0, name in text:
        buf.append(p)
        UINT(buf, x0)
        UINT(buf, y0)
        name = name.encode("utf8")
        UINT(buf, len(name))
        buf.extend(name)
    stats[12] = len(text)
    return gzip.compress(buf, compresslevel=6, mtime=0), stats


def legacy_bounds(root):
    """Inventory the original regional packs without inferring files from a city name."""
    result = {}
    for file in sorted(root.glob("*.bin")):
        if not (root / "cities" / (file.stem + ".json")).is_file():
            continue
        left = top = 1.
        right = bottom = 0.
        with file.open("rb") as source:
            while header := source.read(5):
                feature, count = struct.unpack(">BI", header)
                if feature > 2 or not 2 <= count <= 2_000_000:
                    raise ValueError("Unexpected legacy regional geometry")
                data = source.read(count * 8)
                if len(data) != count * 8:
                    raise ValueError("Truncated regional pack")
                for x, y in struct.iter_unpack(">ff", data):
                    if not (0. <= x <= 1. and 0. <= y <= 1.):
                        raise ValueError("Legacy geometry outside normalized Web Mercator")
                    left, top = min(x, left), min(y, top)
                    right, bottom = max(x, right), max(y, bottom)
        if left < right and top < bottom:
            result[file.name] = [left, top, right, bottom]
    return result


def pack(work, target, preset):
    meta = json.loads((work / "source.json").read_text(encoding="utf8"))
    pinned = meta["md5"] == PUBLISHED and meta["sha256"] == DIGEST and meta["version"] == VERSION
    if target.resolve() == BASE.resolve() and not pinned:
        raise ValueError("Only the pinned national source may populate the APK.")
    t = perf_counter()
    con = connect(work)
    labels = named_places(work)
    target.mkdir(parents=True, exist_ok=True)
    index = []
    stats = [Counter(), Counter()]
    data = target / "tiles.atlas"
    overview = target / "overview.atlas"
    with data.open("wb") as streets, overview.open("wb") as regional:
        def emit(cell, rows, words):
            blob, tally = encode_tile(cell, rows, words, preset)
            if not blob:
                return
            tier = cell // LEVEL
            output = streets if tier else regional
            stats[tier].update(tally)
            stats[tier]["bytes"] += len(blob)
            stats[tier]["tiles"] += 1
            index.append((cell, output.tell(), len(blob)))
            output.write(blob)
            if len(index) % 5000 == 0:
                print(len(index), "tiles", streets.tell() + regional.tell(), "bytes", round(perf_counter() - t), "s", flush=True)
        q = con.execute("select * from paths order by cell")
        for cell, rows in groupby(q, key=lambda row: row[0]):
            emit(cell, rows, labels.pop(cell, []))
        for cell, words in sorted(labels.items()):
            emit(cell, [], words)
    con.close()
    table = target / "tiles.idx"
    with table.open("wb") as output:
        output.write(struct.pack(">4sI", b"RI61", len(index)))
        for row in sorted(index):
            output.write(struct.pack(">III", *row))
    manifest = {
        "source": SOURCE if pinned else "sample",
        "license": "© OpenStreetMap contributors, ODbL 1.0",
        "licenseUrl": "https://opendatacommons.org/licenses/odbl/1-0/",
        "version": meta.get("version", VERSION),
        "md5": meta["md5"],
        "sourceLastModifiedUtc": "2026-12-25T23:35:17Z" if pinned else None,
        "sha256": meta["sha256"],
        "bytes": meta["bytes"],
        "preset": preset,
        "legacyBounds": legacy_bounds(BASE.parent),
        "tiles": len(index),
        "files": {file.name: file_hash(file) for file in (table, data, overview)},
    }
    text_json(target / "source.json", manifest)
    print("package", data.stat().st_size + table.stat().st_size + overview.stat().st_size, "bytes", stats,
          "in", round(perf_counter() - t, 1), "s", flush=True)


if __name__ == "__main__":
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument("stage", choices=["nodes", "extract", "pack"])
    args.add_argument("source", type=Path)
    args.add_argument("--work", type=Path, required=True)
    args.add_argument("--out", type=Path, default=BASE)
    args.add_argument("--preset", choices=["balanced", "compact"], default="balanced")
    opt = args.parse_args()
    opt.work.mkdir(parents=True, exist_ok=True)
    if opt.stage == "nodes":
        nodes(opt.source, opt.work)
    elif opt.stage == "extract":
        extract(opt.source, opt.work)
    else:
        pack(opt.work, opt.out, opt.preset)
