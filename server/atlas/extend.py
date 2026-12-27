"""Add independently built public regions to a fresh directory.

Only the new copy of catalogue.sqlite is changed. Optional --link-readonly
is appropriate solely for immutable assets on the same filesystem. Stop
before any write to an existing data directory.
"""
from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import shutil
import sqlite3
from contextlib import closing

from .build import index_forms
from .common import digest
from .regional import metadata, records
from .regions import REGIONS
from .europe import EUROPE
from .verify import verify


def add_rows(db, items, *, augment=False, region=""):
    """Append a validated regional iterator without rebuilding the core."""
    n = start = db.execute("select coalesce(max(n),0) from poi").fetchone()[0]
    entries, aliases = [], []
    labels = duplicate = 0

    def flush():
        db.executemany("insert into poi values(?,?,?,?,?,?,?,?,?,?,?,?,?)", entries)
        db.executemany("insert into term values(?,?,?)", aliases)
        entries.clear()
        aliases.clear()

    batch = set()
    new_terms = set()
    for city, district, label, lat, lon, ident, kind, q, media, alt, files, parent, pid in items:
        y, x = round(float(lat)*1e6), round(float(lon)*1e6)
        if (abs(y) > 85_000_000 or abs(x) > 180_000_000 or
                not (ident.startswith(("n", "w")) or (region in EUROPE and ident.startswith("r"))) or
                media or files or parent or pid):
            raise ValueError("Unexpected regional place")
        existing = db.execute(
            "select n,city,district,name,y,x,kind from poi where id=? order by n limit 1", (ident,)).fetchone()
        if ident in batch or existing:
            # Adjacent extracts can both contain the same boundary feature.
            duplicate += 1
            # Existing features are immutable. Additional aliases are admissible
            # only for exactly the same label, coordinates, category and city.
            if augment and existing and tuple(existing[1:]) == (city, district, label, y, x, kind):
                for term, score in index_forms(label, kind, "", alt).items():
                    pair = (term, existing[0])
                    if pair not in new_terms and not db.execute(
                            "select 1 from term where name=? and row_num=? limit 1", pair).fetchone():
                        aliases.append((*pair, score))
                        new_terms.add(pair)
                        labels += 1
                if len(aliases) >= 8192:
                    flush()
                    new_terms.clear()
                    batch.clear()
            continue
        n += 1
        batch.add(ident)
        entries.append((n, ident, city, district, label, y, x, kind, q, "", "", "", ""))
        for term, score in index_forms(label, kind, "", alt).items():
            aliases.append((term, n, score))
            labels += 1
        if len(entries) >= 4096:
            flush()
            batch.clear()
            new_terms.clear()
    flush()
    return n-start, labels, duplicate


def _immutable_files(root, meta):
    for name in meta["files"]:
        if name == "catalogue.sqlite":
            continue
        if (name not in {"photo61.tsv", "poi61-source.txt", "sources61.txt", "island-walk.json"} and
                not (name.startswith("pictures/") and name.endswith(".jpg") or
                     name.startswith("walk/") and name.endswith(".bin"))):
            raise ValueError("Unexpected public file in manifest")
        fp = root / name
        if fp.is_symlink() or fp.resolve() != fp or not root in fp.resolve().parents:
            raise ValueError("Invalid public file path")
        yield fp
    for region in REGIONS:
        directory = root if region == "china" else root / region
        for package in ("services", "roads", "entries"):
            for suffix in (".json", ".sqlite"):
                fp = directory / (package+suffix)
                if fp.is_file():
                    if fp.is_symlink() or fp.resolve() != fp or root not in fp.resolve().parents:
                        raise ValueError("Unexpected optional package path")
                    yield fp


def extend(root: Path, out: Path, directories, *, link_readonly=False, augment=False):
    root = root.resolve(strict=True)
    out = out.resolve()
    if out.exists() or root in out.parents or not directories:
        raise ValueError("Use a new output outside the original package and at least one region")
    verify(root)
    meta = json.loads((root/"manifest.json").read_text(encoding="utf8"))
    sources = meta.setdefault("regions", {})
    pending = []
    requested = set()
    for work in directories:
        spec = metadata(work)
        region = spec["region"]
        if region in requested:
            raise ValueError("Duplicate regional input: "+region)
        requested.add(region)
        supplement = region in sources
        if supplement and not augment:
            raise ValueError("Region already present: "+region)
        if supplement:
            original = sources[region]
            if (spec.get("compiler") != 2 or
                    any(original[k] != spec[k] for k in ("snapshotAt", "source", "sourceSha256")) or
                    spec["points"] < original["points"]):
                raise ValueError("Not a complete same-snapshot augmentation: "+region)
        sources[region] = {k: spec[k] for k in ("snapshotAt", "source", "sourceSha256", "points")}
        if "compiler" in spec:
            sources[region]["compiler"] = spec["compiler"]
        pending.append((work, spec, supplement))
    files = list(_immutable_files(root, meta))
    out.mkdir(parents=True, exist_ok=False)
    for fp in files:
        target = out/fp.relative_to(root)
        target.parent.mkdir(parents=True, exist_ok=True)
        if link_readonly:
            os.link(fp, target)
        else:
            shutil.copyfile(fp, target)
    catalogue = out/"catalogue.sqlite"
    shutil.copyfile(root/catalogue.name, catalogue)
    with closing(sqlite3.connect(catalogue)) as db, db:
        db.execute("pragma journal_mode=MEMORY")
        db.execute("pragma cache_size=-131072")
        for work, spec, supplement in pending:
            points, terms, omitted = add_rows(db, records(work, spec), augment=supplement, region=spec["region"])
            meta["points"] += points
            meta["labels"] += terms
            if not supplement:
                meta["omitted"] += omitted
            print(spec["region"], points, "new places", terms, "labels", omitted, "existing IDs", flush=True)
    meta["files"][catalogue.name] = digest(catalogue)
    (out/"manifest.json").write_text(json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf8")
    return verify(out)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("original", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--regional", type=Path, action="append", required=True)
    parser.add_argument("--link-readonly", action="store_true")
    parser.add_argument("--augment", action="store_true",
                        help="Allow complete same-snapshot recompilations, retaining all existing POIs and terms")
    args = parser.parse_args()
    result = extend(args.original, args.output, args.regional,
                    link_readonly=args.link_readonly, augment=args.augment)
    print(json.dumps(result, ensure_ascii=False))

