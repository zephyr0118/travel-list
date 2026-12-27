"""Check all source-compiled hashes and optional package identities off the request path."""
from __future__ import annotations

import argparse
import json
from pathlib import Path

from . import Atlas
from .common import OSM_DATE, SOURCE_COMMIT, VERSION, digest, readonly
from .regions import REGIONS
from .europe import EUROPE


def verify(root: Path):
    root = root.resolve()
    meta = json.loads((root / "manifest.json").read_text(encoding="utf8"))
    if meta["sourceCommit"] != SOURCE_COMMIT or meta["osmAt"] != OSM_DATE or meta["version"] != VERSION:
        raise ValueError("Unexpected source/version")
    report = Atlas(root).health()
    if report.get("status") != "ready":
        raise ValueError("Unreadable public catalogue")
    objects = dict(meta["files"])
    for region, (url, fingerprint) in REGIONS.items():
        directory = root if region == "china" else root / region
        spec = meta.get("regions", {}).get(region)
        if spec is not None and (spec["source"] != url or spec["sourceSha256"] != fingerprint or
                                 spec["snapshotAt"] != OSM_DATE):
            raise ValueError("Regional catalogue is not pinned to the expected source")
        for package in ("services", "roads", "entries"):
            manifest = directory / (package+".json")
            filename = directory / (package+".sqlite")
            if not manifest.exists() and not filename.exists():
                continue
            extra = json.loads(manifest.read_text(encoding="utf8"))
            if extra["snapshotAt"] != OSM_DATE or extra["source"] != url or not fingerprint:
                raise ValueError("Mismatched optional package source")
            objects[filename.relative_to(root).as_posix()] = extra["sha256"]
            label = package if region == "china" else region+"-"+package
            if package == "entries":
                graph = (directory / "roads.sqlite").relative_to(root).as_posix()
                if region not in ("china", *EUROPE) or extra["graphSha256"] != objects.get(graph):
                    raise ValueError("Entrance sidecar was not compiled against the installed graph")
            report[label] = {k: v for k,v in extra.items() if k in
                             ("service", "ways", "edges", "tiles", "boxes", "entries", "locations",
                              "corridorNodes", "wheelchairYes")}
            with readonly(filename) as db:
                if db.execute("pragma user_version").fetchone()[0] != 1:
                    raise ValueError("Unsupported optional package version")
                table, field = {"roads": ("road", "tiles"), "services": ("service", "service"),
                                "entries": ("entry", "entries")}[package]
                if db.execute("select count(*) from " + table).fetchone()[0] != extra[field]:
                    raise ValueError("Incomplete optional package")
                if package == "entries" and "corridorNodes" in extra:
                    from . import corridor
                    if (db.execute("select count(*) from corridor").fetchone()[0] != extra["corridorNodes"] or
                            len(corridor.load(directory)) != extra["corridorNodes"]):
                        raise ValueError("Unexpected pedestrian path in entrance sidecar")
    if not {"catalogue.sqlite", "photo61.tsv", "poi61-source.txt", "sources61.txt",
            "island-walk.json", "walk/streets.bin", "walk/streetkeys.bin"} <= objects.keys():
        raise ValueError("Incomplete core manifest")
    if sum(k.startswith("pictures/") for k in objects) != meta["photos"]:
        raise ValueError("Incomplete image manifest")
    total = 0
    for name, expected in objects.items():
        path = (root/name).resolve()
        if root not in path.parents or digest(path) != expected:
            raise ValueError("Public file digest mismatch: "+name)
        total += path.stat().st_size
    with readonly(root / "catalogue.sqlite") as db:
        if db.execute("pragma quick_check").fetchone()[0] != "ok":
            raise ValueError("Invalid catalogue")
        for table, field in (("poi", "points"), ("term", "labels"), ("tile", "tiles"), ("photo", "photos")):
            if db.execute("select count(*) from "+table).fetchone()[0] != meta[field]:
                raise ValueError("Incomplete public index")
    return dict(report, checkedFiles=len(objects), checkedBytes=total)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("data", type=Path)
    print(json.dumps(verify(parser.parse_args().data), ensure_ascii=False))

