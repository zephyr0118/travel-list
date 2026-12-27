"""Filter public map labels, including legacy city packs built before 6.1.

Read the same published OSM extract that produced the POI index. The scratch
file contains only public object identifiers that must be excluded; do not ship
the scratch file. The report intentionally prints no labels or coordinates.
"""
import argparse
from collections import Counter
import gzip
import hashlib
import json
from pathlib import Path
import re

from map_labels import label_issue, public_map_label

ASSETS = Path("app/src/main/assets/cities")
PRIVATE_KINDS = {
    "private", "house", "detached", "semidetached_house", "semi-detached", "houseboat",
    "residential", "apartments", "dormitory", "garage", "garages", "terrace", "farmhouse",
    "bungalow", "hut", "villa", "residence", "private_house", "shed", "military",
}
PUBLIC_USES = {
    "museum", "attraction", "gallery", "hotel", "guest_house", "hostel", "restaurant",
    "cafe", "theatre", "library", "arts_centre", "place_of_worship", "memorial", "castle",
    "monument", "archaeological_site", "ruins", "fort", "city_gate", "tower", "lighthouse"
}


def excluded(tags):
    if tags.get("access") in {"no", "military", "private", "permit"} or tags.get("military") or \
            tags.get("landuse") == "military" or tags.get("office") == "military" or tags.get("private") == "yes":
        return True
    kind = tags.get("building")
    if kind in PRIVATE_KINDS or tags.get("residential") or tags.get("landuse") == "residential":
        return not any(tags.get(k) in PUBLIC_USES for k in ("tourism", "historic", "amenity", "man_made"))
    return False


def scan(pbf, sha, out):
    import osmium as osm
    with pbf.open("rb") as stream:
        if hashlib.file_digest(stream, "sha256").hexdigest() != sha.lower():
            raise ValueError("Unexpected OSM source")
    flags = osm.osm.NODE | osm.osm.WAY | osm.osm.RELATION
    processor = osm.FileProcessor(str(pbf), flags)
    processor = processor.with_filter(osm.filter.KeyFilter("access", "private", "military", "landuse", "office", "building", "residential"))
    processor = processor.with_filter(osm.filter.KeyFilter("name", "name:zh", "entrance", "information", "shop"))
    count = 0
    with out.open("w", encoding="ascii", newline="\n") as stream:
        stream.write("# " + sha.lower() + "\n")
        for item in processor:
            if excluded(item.tags):
                stream.write(item.type_str() + str(item.id) + "\n")
                count += 1
    print("Restricted public object references", count)


def restricted(path, sha=None):
    with path.open(encoding="ascii") as stream:
        line = next(stream).strip()
        if not re.fullmatch(r"# [0-9a-f]{64}", line) or (sha and line != "# " + sha.lower()):
            raise ValueError("Exclusion list does not match the source")
        result = set()
        for raw in stream:
            ref = raw.strip()
            if not re.fullmatch(r"[nwr][1-9][0-9]*", ref):
                raise ValueError("Bad source reference")
            result.add(ref)
        return result


def clean_rows(text, deny, city, counts):
    kept = []
    for raw in text.rstrip("\n").split("\n"):
        fields = raw.removesuffix("\r").split("\t")
        if len(fields) != (6 if city else 5):
            raise ValueError("Invalid legacy city row")
        counts["rows"] += 1
        name, ref, kind = fields[0], fields[3], fields[-1]
        if ref in deny or kind in PRIVATE_KINDS:
            counts["excluded_use"] += 1
            continue
        if label_issue(kind):
            counts["invalid_type"] += 1
            continue
        if label_issue(name):
            safe = public_map_label(name)
            if not safe:
                counts[label_issue(name)] += 1
                continue
            fields[0] = safe
            counts["hidden_removed"] += 1
        if not fields[0].strip():
            counts["empty"] += 1
            continue
        kept.append("\t".join(fields))
    return kept


def legacy(root, deny, write):
    """Validate all city packs and ledger hashes. Only rewrite changed blocks."""
    summary = {}
    sheets = Counter()
    changes = {}
    for file in sorted(root.glob("*.tsv.pack")):
        data = file.read_bytes()
        old = gzip.decompress(data).decode("utf8").replace("\r\n", "\n")
        rows = clean_rows(old, deny, True, sheets)
        new = "\n".join(rows)
        if new != old.rstrip("\n"):
            changes[file.name] = gzip.compress(new.encode(), mtime=0)
    summary["city_rows"] = sheets
    summary["changed_packs"] = len(changes)
    manifests = {}
    covered = set()
    for file in sorted(root.glob("*.json")):
        doc = json.loads(file.read_text("utf8"))
        if not isinstance(doc, dict) or "files" not in doc:
            continue
        changed = False
        for name, expected in doc["files"].items():
            if Path(name).name != name or not name.endswith(".pack"):
                raise ValueError("Invalid file entry")
            covered.add(name)
            if hashlib.sha256((root/name).read_bytes()).hexdigest()!=expected:
                raise ValueError("City file checksum mismatch for " + name)
            if name in changes:
                doc["files"][name] = hashlib.sha256(changes[name]).hexdigest()
                changed = True
        if changed:
            manifests[file] = json.dumps(doc, ensure_ascii=False)
    if any(path.name not in covered for path in root.glob("*.pack")):
        raise ValueError("Missing city file ledger")
    districts = Counter()
    index = root/"districts.tsv"
    lines = []
    buffer = bytearray()
    with (root/"districts.bin").open("rb") as stream:
        for line in index.read_text("utf8").splitlines():
            f = line.split("\t")
            if label_issue(f[1] if f[0] == "@" else f[0]):
                raise ValueError("Review a district label before packaging")
            if f[0] == "@":
                lines.append(line)
                continue
            if stream.tell()!=int(f[1]):
                raise ValueError("Offset mismatch")
            blob = stream.read(int(f[2]))
            text = gzip.decompress(blob).decode("utf8")
            clean = clean_rows(text, deny, False, districts)
            if not clean:
                continue
            joined = "\n".join(clean)+"\n"
            if joined!=text:
                blob = gzip.compress(joined.encode(), mtime=0)
            lines.append(f"{f[0]}\t{len(buffer)}\t{len(blob)}")
            buffer.extend(blob)
        if stream.read(1):
            raise ValueError("Unexpected trailing district data")
    summary["district_rows"] = districts
    for table in ("index.tsv", "towns.tsv", "walks.tsv"):
        for line in (root/table).read_text("utf8").splitlines():
            fields = line.split("\t")
            for text in (fields if table == "walks.tsv" else [fields[0]]):
                if label_issue(text):
                    raise ValueError("Review a label in " + table)
    def check_walk(node):
        if isinstance(node, list):
            for part in node:
                check_walk(part)
        elif isinstance(node, dict):
            for value in node.values():
                check_walk(value)
        elif isinstance(node, str) and not re.fullmatch(r"[nwr][1-9][0-9]*", node) and label_issue(node):
            raise ValueError("Review a walk label")
    check_walk(json.loads((root/"island-walk.json").read_text("utf8")))
    print(json.dumps(summary, sort_keys=True))
    if not write and (changes or any(k!="rows" and v for k,v in districts.items())):
        raise ValueError("Unsafe labels in the packaged data")
    if write:
        for name, data in changes.items():
            (root/name).write_bytes(data)
        for manifest, text in manifests.items():
            manifest.write_text(text, encoding="utf8")
        (root/"districts.bin").write_bytes(buffer)
        index.write_text("\n".join(lines)+"\n", encoding="utf8", newline="\n")


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("action", choices=["scan", "clean", "check"])
    cli.add_argument("refs", type=Path)
    cli.add_argument("--pbf", type=Path)
    cli.add_argument("--sha256")
    cli.add_argument("--root", type=Path, default=ASSETS)
    args = cli.parse_args()
    if args.action == "scan":
        if not args.pbf or not args.sha256:
            cli.error("scan needs --pbf and --sha256")
        scan(args.pbf, args.sha256, args.refs)
    else:
        legacy(args.root, restricted(args.refs, args.sha256), args.action == "clean")
