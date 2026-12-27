"""Rebuild the named, walkable portions of streets in the offline gazetteer.

Geofabrik mainland extract © OpenStreetMap contributors, ODbL 1.0
https://www.openstreetmap.org/copyright
Run after national_atlas.py nodes, national_walks.py points, and the POI build:
    python tools/street_walks.py --work WORK --out WORK/streets
No itinerary or user-supplied names enter the extraction. In addition to the
public gazetteer, include explicitly mapped pedestrian streets, paths designated
as public footways, living streets and stairs with their own names.
"""
from __future__ import annotations

import argparse
from collections import Counter
import gzip
import hashlib
import json
import unicodedata
from pathlib import Path
import sqlite3
import struct
from time import perf_counter

from national_atlas import DIGEST, SOURCE, VERSION, file_hash, osm, text_json
from city_privacy import excluded
from map_labels import public_map_label
from walk_atlas import direction, sint, uint

KINDS = {"pedestrian", "living_street", "street", "tertiary", "secondary", "primary"}
PAGE = 160
INDEX = struct.Struct(">qii")


def street_refs(root: Path, legacy: bool):
    refs = set()
    with (root / "poi61.bin").open("rb") as data, (root / "poi61.tsv").open(encoding="utf8") as index:
        for row in index:
            meta = row.rstrip("\n").split("\t")
            if data.tell() != int(meta[2]):
                raise ValueError("POI byte range mismatch")
            for line in gzip.decompress(data.read(int(meta[3]))).decode("utf8").splitlines():
                fields = line.split("\t")
                if fields[4] in KINDS and fields[3].startswith("w"):
                    refs.add(int(fields[3][1:]))
    primary = len(refs)
    if legacy:
        for file in sorted(root.glob("*.tsv.pack")):
            with gzip.open(file, "rt", encoding="utf8") as stream:
                for row in stream:
                    fields = row.rstrip("\n").split("\t")
                    if fields[5] in KINDS and fields[3].startswith("w"):
                        refs.add(int(fields[3][1:]))
    return refs, primary


def pedestrian_names(source: Path):
    """A street mapped as a tourist attraction may be missing from street
    indexes built from the primary POI type. Match exact normalized names
    without shipping free-form name tags or inferring a destination."""
    classes = ("pedestrian", "footway", "living_street", "steps")
    proc = osm.FileProcessor(str(source), osm.osm.WAY)
    proc = proc.with_filter(osm.filter.TagFilter(*[("highway", k) for k in classes]))
    keys = ("name:zh-Hans", "name:zh", "name")
    names, hashes = {}, {}
    for way in proc.with_filter(osm.filter.KeyFilter(*keys)):
        tags = way.tags
        if not direction(tags) or excluded(tags) or tags.get("motorroad") == "yes":
            continue
        marks = set()
        for key in keys:
            text = public_map_label(tags.get(key) or "")
            if not text or not 2 <= len(text) <= 55 or not any(c.isalpha() for c in text):
                continue
            name = unicodedata.normalize("NFKC", text).lower()
            mark = hashlib.sha256(name.encode("utf8")).digest()[:12]
            if hashes.setdefault(mark, name) != name:
                raise ValueError("Ambiguous name digest")
            marks.add(mark)
        if marks:
            names[way.id] = marks
    return names


def parts(way, denied):
    # Never jump across a missing or blocked node, even when both adjacent
    # segments have the same name. Short isolated vertices are not routes.
    part = []
    for point in way.nodes:
        if point.ref in denied or not point.location.valid():
            if len(part) >= 2:
                yield part
            part = []
        elif not part or part[-1][0] != point.ref:
            part.append((point.ref, round(point.location.y / 10), round(point.location.x / 10)))
    if len(part) >= 2:
        yield part


def page_bytes(rows):
    data = bytearray(b"SW61")
    uint(data, len(rows))
    last_way = 0
    for way, flags, ways in rows:
        if way <= last_way:
            raise ValueError("OSM IDs not strictly increasing")
        uint(data, way - last_way)
        last_way = way
        uint(data, len(ways) << 4 | flags)
        for part in ways:
            uint(data, len(part))
            ref = lat = lon = 0
            for node, y, x in part:
                sint(data, node - ref)
                sint(data, y - lat)
                sint(data, x - lon)
                ref, lat, lon = node, y, x
    return gzip.compress(data, compresslevel=8, mtime=0)


def decode(payload):
    stream = memoryview(gzip.decompress(payload))
    if stream[:4] != b"SW61":
        raise ValueError("Invalid street page")
    cursor = 4

    def read():
        nonlocal cursor
        n = 0
        for shift in range(0, 57, 7):
            v = stream[cursor]
            cursor += 1
            n |= (v & 127) << shift
            if v < 128:
                return n
        raise ValueError("Invalid street data")

    def signed():
        n = read()
        return (n >> 1) ^ -(n & 1)

    rows = []
    way = 0
    for _ in range(read()):
        way += read()
        bits = read()
        ways = []
        for _ in range(bits >> 4):
            ref = lat = lon = 0
            points = []
            for _ in range(read()):
                ref += signed()
                lat += signed()
                lon += signed()
                if not (ref > 0 and abs(lat) <= 85_000_000 and abs(lon) <= 180_000_000):
                    raise ValueError("Invalid street position")
                points.append((ref, lat, lon))
            if len(points) < 2:
                raise ValueError("Unroutable street")
            ways.append(points)
        rows.append((way, bits & 15, ways))
    if cursor != len(stream) or not 1 <= len(rows) <= PAGE:
        raise ValueError("Incomplete street page")
    return rows


def verify(file, denied):
    count = links = previous = 0
    with file.open("rb") as data:
        if data.read(4) != b"SI61":
            raise ValueError("Invalid street index")
        total, = struct.unpack(">I", data.read(4))
        pages = [INDEX.unpack(data.read(INDEX.size)) for _ in range(total)]
        for first, offset, size in pages:
            if data.tell() != offset or not 0 < size <= 2_000_000:
                raise ValueError("Bad street page offset")
            rows = decode(data.read(size))
            if rows[0][0] != first:
                raise ValueError("Street page lookup mismatch")
            for way, flags, ways in rows:
                if not (previous < way and flags & 3 and ways):
                    raise ValueError("Invalid street metadata")
                count += 1
                previous = way
                for part in ways:
                    if any(point[0] in denied for point in part):
                        raise ValueError("Blocked node on route")
                    links += len(part) - 1
        if data.read(1):
            raise ValueError("Trailing street bytes")
    return count, links


def build(work: Path, cities: Path, out: Path, legacy: bool):
    source = work / "china.pbf"
    nodes = work / "china.nodes"
    record = json.loads((work / "source.json").read_text("utf8"))
    if record["sha256"] != DIGEST or record["version"] != VERSION or file_hash(source) != DIGEST:
        raise ValueError("Use the pinned mainland PBF")
    if nodes.stat().st_size != record["nodes"] * 16:
        raise ValueError("Incomplete node index")
    db = sqlite3.connect((work / "walks.sqlite").resolve().as_uri() + "?mode=ro", uri=True)
    denied = {ref for ref, in db.execute("select id from denied")}
    db.close()
    references, primary = street_refs(cities, legacy)
    official_count = len(references)
    names = pedestrian_names(source)
    references.update(names.keys())
    verified_marks = []
    print("street ways", len(references), "poi61", primary, "pedestrian", len(names), flush=True)
    index = osm.index.create_map("sparse_file_array," + nodes.resolve().as_posix())
    handler = osm.NodeLocationsForWays(index)
    handler.ignore_errors()
    scan = osm.FileProcessor(str(source), osm.osm.WAY).with_filter(osm.filter.IdFilter(list(references)))
    pending, compressed = [], []
    totals = Counter()
    by_kind = Counter()
    started = perf_counter()

    def flush():
        if not pending:
            return
        payload = page_bytes(pending)
        if decode(payload) != pending:
            raise ValueError("Street round trip mismatch")
        compressed.append((pending[0][0], payload))
        pending.clear()

    for way in scan.with_filter(handler):
        tags = way.tags
        flags = direction(tags)
        if (not flags or tags.get("motorroad") == "yes" or tags.get("military")
                or tags.get("oneway:foot", "no") not in {"no", "false", "0", "-1", "1", "yes", "true"}):
            continue
        ways = list(parts(way, denied))
        if not ways:
            continue
        for mark in names.get(way.id, ()):
            verified_marks.append((mark, way.id))
        pending.append((way.id, flags, ways))
        by_kind[tags.get("highway")] += 1
        totals.update(ways=1, parts=len(ways), links=sum(len(p) - 1 for p in ways))
        if flags & 3 != 3:
            totals["directed"] += 1
        if len(pending) >= PAGE:
            flush()
        if totals["ways"] % 25000 == 0:
            print("kept", totals["ways"], round(perf_counter() - started), "s", flush=True)
    flush()
    out.mkdir(parents=True, exist_ok=True)
    package = out / "streets.bin"
    with package.open("wb") as stream:
        stream.write(struct.pack(">4sI", b"SI61", len(compressed)))
        offset = 8 + len(compressed) * INDEX.size
        for ref, payload in compressed:
            stream.write(INDEX.pack(ref, offset, len(payload)))
            offset += len(payload)
        for _, payload in compressed:
            stream.write(payload)
    if verify(package, denied) != (totals["ways"], totals["links"]):
        raise ValueError("Incomplete street database")
    keys = out / "streetkeys.bin"
    with keys.open("wb") as stream:
        stream.write(struct.pack(">4sI", b"SK61", len(verified_marks)))
        for mark, way in sorted(verified_marks):
            stream.write(struct.pack(">12sI", mark, way))
    if keys.stat().st_size != 8 + 16 * len(verified_marks):
        raise ValueError("Incomplete street key index")
    result = dict(source=SOURCE, version=VERSION, sha256=DIGEST,
                  license="© OpenStreetMap contributors, ODbL 1.0",
                  licenseUrl="https://opendatacommons.org/licenses/odbl/1-0/",
                  files={file.name: file_hash(file) for file in (package, keys)}, originalCityPacks=legacy,
                  gazetteerWays=official_count, nameKeys=len(verified_marks), keyBytes=keys.stat().st_size,
                  referencedWays=len(references), poiWays=primary, byHighway=dict(by_kind),
                  pages=len(compressed), bytes=package.stat().st_size, **totals)
    text_json(out / "streets.json", result)
    print("verified street walks", result, flush=True)


if __name__ == "__main__":
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument("--work", type=Path, required=True)
    args.add_argument("--out", type=Path, required=True)
    args.add_argument("--cities", type=Path, default=Path("app/src/main/assets/cities"))
    args.add_argument("--poi-only", action="store_true", help="Omit extra IDs from city sheets.")
    options = args.parse_args()
    build(options.work, options.cities, options.out, not options.poi_only)
