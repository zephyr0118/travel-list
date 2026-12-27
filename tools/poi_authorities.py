"""Verify administrative IDs against the OSM boundary and its own centre node.

The result is an identity crosswalk for checking P131 statements only. It
contains no coordinates, labels, new places, or downloadable image addresses.
"""
import argparse
from collections import Counter
import gzip
import hashlib
from pathlib import Path
import re

from city_privacy import excluded, restricted


QID = re.compile(r"Q[1-9][0-9]*")
NODE = re.compile(r"n[1-9][0-9]*")
RELATION = re.compile(r"r[1-9][0-9]*")


def eligible(row):
    return (len(row) == 12 and RELATION.fullmatch(row[0]) and NODE.fullmatch(row[11]) and
            row[1] in ("4", "5", "6") and all(row[2:5]) and
            (row[1] == "6" or row[2] == row[3]))


def read_areas(file):
    with gzip.open(file, "rt", encoding="utf8") as stream:
        return [line.rstrip("\n").split("\t") for line in stream]


def identity(rows, subjects, deny):
    """Require independent boundary and centre agreement in the same snapshot."""
    centers = Counter(row[11] for row in rows)
    boundary_ids = Counter(subjects.get(row[0], {}).get("wikidata") for row in rows)
    center_ids = Counter(subjects.get(row[11], {}).get("wikidata") for row in rows)
    for row in sorted(rows, key=lambda r: int(r[0][1:])):
        ref, level, name = row[:3]
        anchor = row[11]
        if not eligible(row) or ref in deny or anchor in deny or centers[anchor] != 1:
            continue
        boundary, center = subjects.get(ref, {}), subjects.get(anchor, {})
        qid = boundary.get("wikidata", "")
        if not QID.fullmatch(qid) or qid != center.get("wikidata") or boundary_ids[qid] != 1 or center_ids[qid] != 1:
            continue
        if boundary.get("type") not in ("boundary", "multipolygon") or boundary.get("boundary") != "administrative":
            continue
        if boundary.get("admin_level") != level or center.get("admin_level", level) != level:
            continue
        if anchor not in boundary.get("members", ()):
            continue
        if any(name not in (tags.get("name:zh"), tags.get("name:zh-Hans"), tags.get("name"))
               for tags in (center, boundary)):
            continue
        if center.get("place") not in {"city", "town", "county", "district", "municipality", "region"}:
            continue
        # areas61 rounds the same PBF centre to six decimal places.
        if max(abs(int(center["lat"]) - float(row[5])*1e7),
               abs(int(center["lon"]) - float(row[6])*1e7)) > 5.01:
            continue
        yield ref, anchor, qid


def read_subjects(source, rows):
    import osmium as osm
    wanted = {s for row in rows for s in (row[0], row[11])}
    keys = ("name", "name:zh", "name:zh-Hans", "wikidata", "place", "admin_level", "type", "boundary")
    objects = {}
    elements = osm.FileProcessor(str(source), osm.osm.NODE | osm.osm.RELATION)
    # IdFilter uses a bitmap up to the highest OSM ID. A key filter
    # avoids allocating a multi-gigabyte bitmap for a sparse set of IDs.
    for elem in elements.with_filter(osm.filter.KeyFilter("wikidata")):
        ref = elem.type_str() + str(elem.id)
        if ref not in wanted or excluded(elem.tags):
            continue
        tags = {k: elem.tags[k] for k in keys if k in elem.tags}
        if ref.startswith("n"):
            tags.update(lat=elem.location.y, lon=elem.location.x)
        else:
            tags["members"] = {"n"+str(m.ref) for m in elem.members
                               if m.type == "n" and m.role in {"admin_centre", "label"}}
        if ref in objects:
            raise ValueError("Multiple versions of a geography ID")
        objects[ref] = tags
    return objects


def check_index(path, rows, deny):
    permitted = {(r[0], r[11]) for r in rows if eligible(r)}
    seen = set()
    count = 0
    previous = 0
    with path.open(encoding="ascii") as stream:
        for line in stream:
            ref, center, ident = line.rstrip("\n").split("\t")
            if ((ref, center) not in permitted or ref in deny or center in deny or
                    not QID.fullmatch(ident) or int(ref[1:]) <= previous or seen.intersection((ref, center, ident))):
                raise ValueError("Invalid administrative reference")
            seen.update((ref, center, ident))
            previous = int(ref[1:])
            count += 1
    if not count:
        raise ValueError("No administrative IDs verified")
    return count


def generate(source, areas, deny):
    rows = read_areas(areas)
    bindings = identity(rows, read_subjects(source, rows), deny)
    return "".join("\t".join(parts)+"\n" for parts in bindings).encode("ascii")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("pbf", type=Path)
    parser.add_argument("--refs", type=Path, required=True)
    parser.add_argument("--sha256", required=True)
    parser.add_argument("--out", type=Path, required=True, help="Staging directory containing areas61.gz")
    args = parser.parse_args()
    sha = args.sha256.lower()
    with args.pbf.open("rb") as src:
        if hashlib.file_digest(src, "sha256").hexdigest() != sha:
            raise ValueError("PBF source checksum mismatch")
    restricted_ids = restricted(args.refs, sha)
    table = args.out/"areas61.gz"
    data = generate(args.pbf, table, restricted_ids)
    if not data:
        raise ValueError("No verified administrative IDs in the source")
    dst = args.out/"authority61.tsv"
    dst.write_bytes(data)
    print("Administrative IDs", check_index(dst, read_areas(table), restricted_ids))
    print("SHA-256", hashlib.sha256(data).hexdigest())
