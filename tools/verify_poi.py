"""Check each compressed block, source identity, coordinate and count offline.

Run from the project root. Optional first argument points to a staging directory.
No API calls. The optional geometry audit also requires numpy and shapely.
"""
import argparse
from collections import Counter
import gzip
from hashlib import sha256
import json
from pathlib import Path
from city_privacy import restricted, PRIVATE_KINDS
from map_labels import label_issue
from poi_authorities import check_index, read_areas
import re
import struct

ASSETS = Path("app/src/main/assets/cities")
REF = re.compile(r"([nwr])([1-9][0-9]*)")
QID = re.compile(r"Q[1-9][0-9]*")
def labels_ok(*names):
    return all(not label_issue(v) for v in names)


def supplemental(path):
    stats = {}
    for layer in ("wiki61", "geo61"):
        data_path = path/(layer+".bin")
        table_path = path/(layer+".tsv")
        if not data_path.exists() and not table_path.exists():
            continue
        count = aliases = 0
        seen_refs = set()
        with data_path.open("rb") as data, table_path.open(encoding="utf8") as table:
            for n, row in enumerate(table, 1):
                district, city, start, length, size = row.rstrip("\n").split("\t")
                check(labels_ok(district, city) and int(start)==data.tell(), f"{layer} table row {n}")
                lines = gzip.decompress(data.read(int(length))).decode("utf8").rstrip("\n").split("\n")
                check(len(lines)==int(size), f"{layer} block {n}")
                for line in lines:
                    count += 1
                    f = line.split("\t")
                    check(len(f)==(9 if layer=="wiki61" else 8), f"{layer} row {count}")
                    names = f[7].split("|") if f[7] else []
                    check(labels_ok(f[0], f[4], f[6], *names), f"{layer} labels {count}")
                    check(len(names)==len(set(names)) and f[0] not in names and all(names),
                          f"{layer} repeated aliases {count}")
                    aliases += len(names)
                    check(f[3] not in seen_refs, f"{layer} repeated item {count}")
                    seen_refs.add(f[3])
                    if len(f)==9:
                        check(f[3]==f[5] and QID.fullmatch(f[3]), f"{layer} entity mismatch {count}")
                        check(labels_ok(*f[8].split("|")), f"{layer} media titles {count}")
                    else:
                        check(re.fullmatch("g[1-9][0-9]*", f[3]) and not f[5],
                              f"{layer} GeoNames reference {count}")
                    check(-90<=float(f[1])<=90 and -180<=float(f[2])<=180, f"{layer} point {count}")
            check(not data.read(1), f"{layer} trailing data")
        stats[layer] = count
        stats[layer+"_aliases"] = aliases
    if (path/"world61.gz").exists():
        count = 0
        with gzip.open(path/"world61.gz", "rt", encoding="utf8") as stream:
            for count, row in enumerate(stream, 1):
                label, latitude, longitude, zone, ref = row.rstrip("\n").split("\t")
                check(labels_ok(label,zone) and ref.isdigit(), f"city aliases row {count}")
                check(-90<=float(latitude)<=90 and -180<=float(longitude)<=180, f"city point {count}")
        stats["world61"] = count
    return stats


def check(ok, message):
    if not ok:
        raise ValueError(message)


def verify_cells(db, relation, x, y, bounds, mask):
    """Compare every advertised bit to its independently decoded closed ring."""
    import numpy as np
    import shapely as geo
    from poi_ranges import SCALE, SIZE, cells, enclosing_polygon

    shape = enclosing_polygon(db, relation, x, y)
    message = f"Boundary mismatch r{relation}"
    check(shape is not None and tuple(round(b*SCALE) for b in shape.bounds) == bounds, message)
    bits = np.unpackbits(np.frombuffer(mask, dtype="u1"), bitorder="little").reshape(SIZE, SIZE)
    geo.prepare(shape)
    check(geo.contains_properly(shape, cells(bounds)[bits == 1]).all(), message)


def verify(path, deny=None, db=None):
    deny = deny or set()
    interiors = {}
    valid_cells = 0
    if (path/"ranges61.pack").is_file():
        with gzip.open(path/"ranges61.pack", "rb") as grid:
            magic, size, count = struct.unpack(">4sHH", grid.read(8))
            check(magic == b"OS61" and size == 64 and count <= 4096, "Invalid proof grid")
            for _ in range(count):
                osm, entity, west, south, east, north = struct.unpack(">qqiiii", grid.read(32))
                ref = "r"+str(osm)
                check(osm > 0 and entity > 0 and ref not in interiors, "Invalid grid identity")
                check(-1800000000 <= west < east <= 1800000000 and
                      -900000000 <= south < north <= 900000000, "Invalid grid extent")
                mask = grid.read(size*size//8)
                check(len(mask) == 512 and any(mask), "Missing interior cells")
                valid_cells += sum(b.bit_count() for b in mask)
                interiors[ref] = ("Q"+str(entity), west, south, east, north, mask)
            check(grid.read(1) == b"", "Grid trailing data")
    interior_count = len(interiors)
    withheld = set()
    if (path/"rail61.tsv").is_file():
        for ident in (path/"rail61.tsv").read_text(encoding="utf8").splitlines():
            check(REF.fullmatch(ident) and ident not in withheld and ident not in deny, "Invalid railway exclusion")
            withheld.add(ident)
    counties = {}
    areas = Counter()
    types = Counter()
    seen_areas = set()
    seen = set()
    members = set()
    bounds = set()
    links = set()
    linked = aliased = 0
    with gzip.open(path/"areas61.gz", "rt", encoding="utf8") as stream:
        for n, line in enumerate(stream, 1):
            fields = line.rstrip("\n").split("\t")
            context = f"areas61.gz row {n}"
            check(len(fields) == 12, context)
            ref, level, name, city, province = fields[:5]
            y, x, south, west, north, east = map(float, fields[5:11])
            check(ref.startswith("r") and REF.fullmatch(ref) and ref not in seen_areas, context)
            check(level in ("4", "5", "6") and name and REF.fullmatch(fields[11]), context)
            check(-90 <= south <= y <= north <= 90 and -180 <= west <= x <= east <= 180, context)
            check(labels_ok(name, city, province), context)
            seen_areas.add(ref)
            areas[level] += 1
            if level=="6":
                counties[int(ref[1:])] = (x, y)
    check(all(areas[level] for level in ("4", "5", "6")), "Incomplete hierarchy")
    with (path/"poi61.tsv").open(encoding="utf8") as table, (path/"poi61.bin").open("rb") as data:
        for n, line in enumerate(table, 1):
            context = f"poi61.tsv block {n}"
            fields = line.rstrip("\n").split("\t")
            check(len(fields) == 9, context)
            district, city = fields[:2]
            check(district and city and (district, city) not in bounds, context)
            check(labels_ok(district, city), context)
            bounds.add((district, city))
            start, length, rows = map(int, fields[2:5])
            south, west, north, east = map(float, fields[5:9])
            check(data.tell() == start and length > 0 and rows > 0, context)
            raw = data.read(length)
            check(len(raw) == length, context)
            block = gzip.decompress(raw).decode("utf8").rstrip("\n").split("\n")
            check(len(block) == rows, context)
            for i, row in enumerate(block, 1):
                failure = f"{context}, row {i}"
                cols = row.split("\t")
                check(len(cols) in (8, 11), failure)
                name, lat, lon, ref, kind, qid, commons, aliases = cols[:8]
                y, x = float(lat), float(lon)
                check(-90 <= south <= y <= north <= 90 and -180 <= west <= x <= east <= 180, failure)
                match = REF.fullmatch(ref)
                check(name and kind and match and (not qid or QID.fullmatch(qid)), failure)
                ident = 3 * int(match[2]) + "nwr".index(match[1])
                check(ident not in seen, failure+" duplicate")
                seen.add(ident)
                if ref in interiors:
                    entity, x0, y0, x1, y1, mask = interiors.pop(ref)
                    if db is not None:
                        verify_cells(db, int(ref[1:]), x, y, (x0, y0, x1, y1), mask)
                    check(entity == qid and x0 < x*10000000 < x1 and y0 < y*10000000 < y1,
                          failure+" grid mismatch")
                check(not commons or commons.startswith(("Category:", "File:")), failure)
                check(ref not in deny and kind not in PRIVATE_KINDS, failure+" restricted object")
                check(ref not in withheld or kind in {"museum","attraction","ruins"}, failure+" inactive railway")
                check(labels_ok(name, kind, commons, *aliases.split("|")), failure+" invalid public label")
                if len(cols) == 11:
                    check(cols[9] and labels_ok(cols[9]) and cols[10]!=ref and
                          REF.fullmatch(cols[10]) and kind in ("entrance", "exit", "visitor", "ticket", "subway_entrance"), failure)
                    links.add(3 * int(cols[10][1:]) + "nwr".index(cols[10][0]))
                    linked += 1
                if aliases:
                    aliased += 1
                types[kind] += 1
                members.add(city)
        check(not data.read(1), "Unexpected trailing data")
        check(len(seen) > 0 and not links.difference(seen), "Missing records or orphan entrance")
    county_count = county_cells = 0
    if (path/"county61.bin").is_file():
        with (path/"county61.bin").open("rb") as src:
            magic, side, county_count = struct.unpack(">4sHH", src.read(8))
            check(magic==b"CT61" and side==64 and 0 < county_count <= len(counties), "Invalid county header")
            directory = [struct.unpack(">qiiiiH", src.read(26)) for _ in range(county_count)]
            previous = 0
            for osm, west, south, east, north, size in directory:
                check(osm in counties and osm > previous and 20 <= size <= 1024, "Invalid county index")
                previous = osm
                x, y = counties[osm]
                check(-1800000000 <= west < x*10000000 < east <= 1800000000 and
                      -900000000 <= south < y*10000000 < north <= 900000000, "Invalid county extent")
                mask = gzip.decompress(src.read(size))
                check(len(mask)==512 and any(mask), "Invalid county mask")
                if db is not None:
                    verify_cells(db, osm, x, y, (west, south, east, north), mask)
                county_cells += sum(b.bit_count() for b in mask)
            check(src.read(1)==b"", "County trailing data")
    authorities = 0
    if (path/"authority61.tsv").is_file():
        authorities = check_index(path/"authority61.tsv", read_areas(path/"areas61.gz"), deny)
    digests = {}
    check(not interiors, "Grid without corresponding public feature")
    for name in ("areas61.gz", "poi61.bin", "poi61.tsv", "rail61.tsv", "ranges61.pack", "county61.bin", "authority61.tsv"):
        if name in ("rail61.tsv", "ranges61.pack", "county61.bin", "authority61.tsv") and not (path/name).is_file():
            continue
        with (path/name).open("rb") as stream:
            digest = sha256()
            while chunk := stream.read(1 << 20):
                digest.update(chunk)
            digests[name] = digest.hexdigest()
    for name in ("wiki61.bin", "wiki61.tsv", "geo61.bin", "geo61.tsv", "world61.gz", "sources61.txt"):
        if (path/name).is_file():
            digests[name] = sha256((path/name).read_bytes()).hexdigest()
    return dict(areas=areas, authorities=authorities, county_grids=county_count, county_cells=county_cells,
                geometry_checked_cells=(county_cells + valid_cells if db is not None else 0),
                interior_grids=interior_count, verified_cells=valid_cells,
                secondary=supplemental(path), rows=len(seen), blocks=len(bounds), parent_labels=len(members),
                linked_gates=linked, aliased=aliased, kinds=types, withheld_rail=len(withheld), sha256=digests)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path, nargs="?", default=ASSETS)
    parser.add_argument("--refs", type=Path)
    parser.add_argument("--boundaries", type=Path, help="Read-only poi_national.py SQLite database for the same PBF")
    args = parser.parse_args()
    deny = restricted(args.refs) if args.refs else set()
    if args.boundaries:
        import sqlite3
        from contextlib import closing
        with closing(sqlite3.connect(args.boundaries.resolve().as_uri()+"?mode=ro", uri=True)) as conn:
            results = verify(args.directory, deny, conn)
    else:
        results = verify(args.directory, deny)
    print(json.dumps(results, indent=2, ensure_ascii=False, sort_keys=True))
