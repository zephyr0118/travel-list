"""Conservative interior proofs for large, already published OSM POIs.

This data can confirm that two sources refer to points inside the same large
feature. A missing bit proves nothing. A cell or grid centre is never a new POI,
entrance, navigation endpoint, map outline or walkable path.
"""
import gzip
import math
import re
import struct
import zlib

import numpy as np
import shapely as geo


SIZE = 64
SCALE = 10_000_000
HEADER = struct.Struct(">4sHH")
ROW = struct.Struct(">qqiiii")
KINDS = {"park", "national_park", "protected_area", "nature_reserve",
         "attraction", "island", "bay", "theme_park", "forest", "wood", "peak"}


def published(directory):
    """Never add an object omitted by the main POI privacy or source filters."""
    with (directory / "poi61.bin").open("rb") as src, \
            (directory / "poi61.tsv").open(encoding="utf8") as table:
        for block in table:
            info = block.split("\t")
            src.seek(int(info[2]))
            raw = gzip.decompress(src.read(int(info[3]))).decode("utf8")
            for line in raw.splitlines():
                fields = line.split("\t")
                if (fields[4] in KINDS and re.fullmatch(r"r[1-9]\d{0,17}", fields[3]) and
                        re.fullmatch(r"Q[1-9]\d{0,11}", fields[5])):
                    yield int(fields[3][1:]), int(fields[5][1:]), float(fields[2]), float(fields[1])


def closed(parts):
    if not parts:
        return None
    polygons, cuts, dangles, invalid = geo.polygonize_full(parts)
    if any(not extra.is_empty for extra in (cuts, dangles, invalid)):
        return None
    unified = geo.union_all(geo.get_parts(polygons))
    return unified if not unified.is_empty and unified.is_valid else None


def enclosing_polygon(db, relation, x, y):
    rings = [[], []]
    sql = """SELECT e.inner,b.coords FROM edges e LEFT JOIN boundary b ON e.way=b.id
             WHERE e.rel=? ORDER BY e.way"""
    for inner, data in db.execute(sql, (relation,)):
        if data is None:  # clipped or missing edge
            return None
        coords = np.frombuffer(zlib.decompress(data), dtype="<i4").reshape(-1, 2) / SCALE
        if len(coords) < 2:
            return None
        rings[inner].append(geo.LineString(coords))
    shape = closed(rings[0])
    if shape is None:
        return None
    if rings[1]:
        holes = closed(rings[1])
        if holes is None or not shape.covers(holes):
            return None
        shape = shape.difference(holes)
    if not shape.is_valid:
        return None
    # A disconnected exclave must not validate a different point.
    pieces = [p for p in geo.get_parts(shape) if geo.contains_xy(p, x, y)]
    return pieces[0] if len(pieces) == 1 else None


def cells(bounds):
    west, south, east, north = bounds
    xx = np.linspace(west, east, SIZE + 1) / SCALE
    yy = np.linspace(south, north, SIZE + 1) / SCALE
    # Slightly enlarge every proof cell before checking containment. The
    # stored integer limits and floating point decisions must agree at seams.
    guard = 1 / SCALE
    return geo.box(xx[None, :-1] - guard, yy[:-1, None] - guard,
                   xx[None, 1:] + guard, yy[1:, None] + guard)


def interior(shape):
    if shape is None or shape.is_empty or not shape.is_valid:
        return None
    x0, y0, x1, y1 = shape.bounds
    if math.hypot((x1 - x0) * math.cos(math.radians((y0 + y1) / 2)), y1 - y0) * 111_000 < 1_000:
        return None
    bounds = tuple(round(n * SCALE) for n in shape.bounds)
    if bounds[0] >= bounds[2] or bounds[1] >= bounds[3]:
        return None
    geo.prepare(shape)
    mask = geo.contains_properly(shape, cells(bounds))
    if not mask.any():
        return None
    return bounds, np.packbits(mask, bitorder="little").tobytes()


def write_county_ranges(db, directory):
    """One independently compressed positive grid per complete district.

    The public admin table is the only source of allowed names and IDs. No
    raw postcode, household address, labels or personal details are copied.
    """
    records = []
    with gzip.open(directory / "areas61.gz", "rt", encoding="utf8") as rows:
        for line in rows:
            fields = line.rstrip("\r\n").split("\t")
            if fields[1] != "6":
                continue
            relation = int(fields[0][1:])
            try:
                polygon = enclosing_polygon(db, relation, float(fields[6]), float(fields[5]))
                proof = interior(polygon)
            except (ValueError, geo.errors.GEOSException, zlib.error):
                continue
            if proof:
                bounds, mask = proof
                records.append((relation, *bounds, gzip.compress(mask, mtime=0)))
    records.sort()
    if len(records) != len({r[0] for r in records}):
        raise ValueError("Conflicting district proofs")
    entry = struct.Struct(">qiiiiH")
    output = directory / "county61.bin"
    with output.open("wb") as f:
        f.write(HEADER.pack(b"CT61", SIZE, len(records)))
        for record in records:
            f.write(entry.pack(*record[:-1], len(record[-1])))
        for record in records:
            f.write(record[-1])
    return len(records), output.stat().st_size


def write_ranges(db, directory):
    proofs = []
    records = sorted(set(published(directory)))
    if len({r[0] for r in records}) != len(records):
        raise ValueError("Conflicting POI records for one OSM relation")
    for relation, qid, x, y in records:
        try:
            proof = interior(enclosing_polygon(db, relation, x, y))
        except (ValueError, geo.errors.GEOSException, zlib.error):
            continue
        if proof:
            bounds, mask = proof
            proofs.append(ROW.pack(relation, qid, *bounds) + mask)
    payload = HEADER.pack(b"OS61", SIZE, len(proofs)) + b"".join(proofs)
    output = directory / "ranges61.pack"
    output.write_bytes(gzip.compress(payload, mtime=0))
    return len(proofs), output.stat().st_size
