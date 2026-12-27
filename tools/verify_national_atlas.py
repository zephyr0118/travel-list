"""Check every regional tile and compare road coverage to the old city extracts.

Run after national_atlas.py with the same Python environment:
    python tools/verify_national_atlas.py --work WORK --result coverage.json

This measures *map detail* only. It does not count verified directions. A
settlement is covered if a real street segment is within 3 km of its tagged OSM
centre. Coordinates use an equirectangular distance local to each centre.
"""
from __future__ import annotations

import argparse
from collections import Counter, defaultdict
import gzip
from math import cos, floor, radians
import json
from pathlib import Path
import struct
from time import perf_counter
from national_atlas import BASE, LEVEL, file_hash, grid, place_rows, text_json, legacy_bounds
from map_labels import label_issue
import numpy as np

CITIES = Path("app/src/main/assets/cities")
RADIUS = 3000.
SCALE_M = 111195.
LABELS = ("city", "county_or_district", "town")
SAMPLE = {"park", "museum", "attraction", "site", "place_of_worship", "garden",
          "viewpoint", "ruins", "temple", "theme_park", "nature_reserve", "memorial",
          "gallery", "protected_area", "fort", "castle", "aquarium", "national_park", "zoo"}
KINDS = ("motorway", "trunk", "primary", "secondary", "tertiary", "local",
         "metro", "rail", "river", "coast", "water", "park", "labels")


def check(ok, text="Malformed tile"):
    if not ok:
        raise ValueError(text)


class Coverage:
    def __init__(self, work, places=None):
        self.by_cell = defaultdict(list)
        self.points = {}
        self.previous = {}
        self.regional = {}
        for lat, lon, rank, name, _, source in place_rows(work):
            if rank < len(LABELS):
                self.add(source, lat, lon, LABELS[rank], name)
        if places:
            self.crosscheck(places)

    def add(self, source, lat, lon, group, name):
        self.points[source] = (lat, lon, group, name)
        # For latitudes covered by the extract, this bounding box encloses
        # the full 3km circle. Exact testing uses each node's latitude.
        for y in range(floor((lat - .028) * 4), floor((lat + .028) * 4) + 1):
            for x in range(floor((lon - .05) * 4), floor((lon + .05) * 4) + 1):
                self.by_cell[x, y].append(source)

    def crosscheck(self, root):
        """All UI area centres, plus one public sight for each eligible POI block.
        Choose independently of visual coverage and routing accessibility."""
        with gzip.open(root / "areas61.gz", "rt", encoding="utf8") as stream:
            for row in stream:
                fields = row.rstrip("\n").split("\t")
                self.add("region-" + fields[0], float(fields[5]), float(fields[6]),
                         "admin_level_" + fields[1], fields[2])
        with (root / "poi61.bin").open("rb") as data, (root / "poi61.tsv").open(encoding="utf8") as index:
            for i, row in enumerate(index):
                meta = row.rstrip("\n").split("\t")
                check(data.tell() == int(meta[2]), "POI block position mismatch")
                blob = gzip.decompress(data.read(int(meta[3]))).decode("utf8")
                options = []
                for entry in blob.splitlines():
                    f = entry.split("\t")
                    if f[4] in SAMPLE:
                        # Stable permutation of OSM object IDs in each block.
                        priority = (int(f[3][1:]) * 2_654_435_761) % (2 ** 32)
                        options.append((priority, f[3], float(f[1]), float(f[2]), f[4]))
                if options:
                    _, ref, lat, lon, kind = min(options)
                    self.add(("sample", i, ref), lat, lon, "sight_per_poi_block", kind)

    def assess(self, lines, result, cell=None):
        if not lines:
            return
        if cell and cell not in self.by_cell:
            return
        xy = np.concatenate(lines)
        if not cell:
            x0, y0 = np.floor(np.min(xy, axis=0) * 4).astype(int)
            x1, y1 = np.floor(np.max(xy, axis=0) * 4).astype(int)
            candidates = {i for x in range(x0, x1 + 1) for y in range(y0, y1 + 1)
                          for i in self.by_cell.get((x, y), ())}
        else:
            candidates = self.by_cell[cell]
        # Do not join the end of a way to the start of the next one.
        keep = np.ones(len(xy) - 1, dtype=bool)
        keep[np.cumsum([len(v) for v in lines[:-1]], dtype=int) - 1] = False
        p, q = xy[:-1][keep], xy[1:][keep]
        ax, ay = p.T
        bx, by = q.T
        x0, x1 = np.minimum(ax, bx), np.maximum(ax, bx)
        y0, y1 = np.minimum(ay, by), np.maximum(ay, by)
        nearest = self.regional if cell else self.previous
        for source in candidates:
            if nearest.get(source, RADIUS) < 250:
                continue
            lat, lon, _, _ = self.points[source]
            region = (x1 >= lon - .05) & (x0 <= lon + .05) & (y1 >= lat - .028) & (y0 <= lat + .028)
            if not region.any():
                continue
            east = SCALE_M * cos(radians(lat))
            u, v = (ax[region] - lon) * east, (ay[region] - lat) * SCALE_M
            du, dv = (bx[region] - ax[region]) * east, (by[region] - ay[region]) * SCALE_M
            d = np.maximum(du * du + dv * dv, 1e-10)
            t = np.clip(-(u * du + v * dv) / d, 0., 1.)
            d2 = float(np.min((u + t * du) ** 2 + (v + t * dv) ** 2))
            if d2 <= RADIUS ** 2:
                nearest[source] = min(nearest.get(source, RADIUS), d2 ** .5)
                result.add(source)


def baseline(root, coverage):
    names = []
    present = set()
    for line in (root / "index.tsv").read_text("utf8").splitlines():
        name = line.split("\t")[0]
        pack = root / (name + ".pack")
        if not pack.exists():
            continue
        names.append(name)
        streets = []
        with gzip.open(pack, "rb") as src:
            while fields := src.read(3):
                kind, n = struct.unpack(">BH", fields)
                raw = src.read(8 * n)
                if kind in (4, 5, 6) and n >= 2:
                    path = np.frombuffer(raw, dtype=">i4").reshape(n, 2)
                    streets.append(path[:, ::-1] * 1e-5)
        coverage.assess(streets, present)
    return set(names), present


def decode(tile, compressed, stats, coverage, present):
    detail, y, x = grid(tile)
    check(detail in (0, 1))
    src = gzip.decompress(compressed)
    check(src[:4] == b"RA61")
    i = 4

    def uint():
        nonlocal i
        result = 0
        for shift in (0, 7, 14, 21):
            b = src[i]
            i += 1
            result |= (b & 127) << shift
            if b < 128:
                return result
        raise ValueError("Varint overflow")

    n = uint()
    check(n == (6250 if detail else 2500))
    a = b = 0
    roads = []
    collect = detail and (x, y) in coverage.by_cell
    for layer, name in enumerate(KINDS[:-1]):
        paths = uint()
        check(paths < 500_000)
        for _ in range(paths):
            vertices = uint()
            check(2 <= vertices <= 1_000_000)
            stats[name] += vertices
            path = [] if collect and layer <= 5 else None
            for _ in range(vertices):
                u = uint()
                v = uint()
                a += (u >> 1) ^ -(u & 1)
                b += (v >> 1) ^ -(v & 1)
                check(0 <= a <= n and 0 <= b <= n)
                if path is not None:
                    path.append(((x + a / n) / 4, (y + b / n) / 4))
            if path:
                roads.append(path)
    words = uint()
    check(words < 50_000)
    stats["labels"] += words
    for _ in range(words):
        rank = src[i]
        i += 1
        check(rank <= 9)
        check(uint() <= n and uint() <= n)
        count = uint()
        check(1 <= count <= 512)
        label = src[i:i + count].decode("utf8")
        check(label.strip() and not label_issue(label), "Invalid public map text")
        i += count
    check(i == len(src))
    coverage.assess(roads, present, (x, y))


def audit(work, package, cities, places=None):
    start = perf_counter()
    source = json.loads((work / "source.json").read_text("utf8"))
    meta = json.loads((package / "source.json").read_text("utf8"))
    check(source["sha256"] == meta["sha256"], "Wrong settlement source")
    for file in ("tiles.idx", "tiles.atlas", "overview.atlas"):
        check(file_hash(package / file) == meta["files"][file], "File digest mismatch")
    data = (package / "tiles.idx").read_bytes()
    magic, count = struct.unpack_from(">4sI", data)
    check(magic == b"RI61" and count == meta["tiles"] and len(data) == 8 + count * 12)
    rows = list(struct.iter_unpack(">III", data[8:]))
    check(all(a[0] < b[0] for a, b in zip(rows, rows[1:])))
    if "legacyBounds" in meta:
        check(meta["legacyBounds"] == legacy_bounds(cities.parent), "Legacy inventory mismatch")
    coverage = Coverage(work, places)
    old_names, old = baseline(cities, coverage)
    print("baseline", len(old_names), "packs", len(old), "centres", round(perf_counter() - start), "s", flush=True)
    present = set()
    stats = [Counter(), Counter()]
    with (package / "tiles.atlas").open("rb") as streets, (package / "overview.atlas").open("rb") as regional:
        for i, (tile, pos, size) in enumerate(sorted(rows, key=lambda r: r[1])):
            tier = tile // LEVEL
            src = streets if tier else regional
            check(0 < size < 8_000_000 and src.tell() == pos)
            layer = stats[tier]
            layer["tiles"] += 1
            layer["bytes"] += size
            layer["largest"] = max(layer["largest"], size)
            decode(tile, src.read(size), layer, coverage, present)
            if (i + 1) % 5000 == 0:
                print(i + 1, "tiles", round(perf_counter() - start), "s", flush=True)
        check(not streets.read(1) and not regional.read(1))
    groups = defaultdict(set)
    for i, (_, _, group, name) in coverage.points.items():
        groups[group].add(i)
        if group == "city" and name.removesuffix("市") not in old_names:
            groups["city_outside_original_names"].add(i)
    totals = {name: {"centres": len(ids), "original": len(ids & old), "new_package": len(ids & present),
                     "union": len(ids & (old | present)), "newly_covered": len(ids & (present - old))}
              for name, ids in groups.items()}
    proximity = {}
    for limit in (250, 1000, 3000):
        proximity[str(limit)] = {
            name: dict(samples=len(ids),
                       previous=sum(coverage.previous.get(i, 1e8) <= limit for i in ids),
                       regional=sum(coverage.regional.get(i, 1e8) <= limit for i in ids),
                       combined=sum(min(coverage.regional.get(i, 1e8), coverage.previous.get(i, 1e8)) <= limit
                                    for i in ids))
            for name, ids in groups.items()
        }
    print("verified in", round(perf_counter() - start), "s", totals, flush=True)
    return {"centre_road_radius_metres": int(RADIUS), "settlements": totals, "by_radius": proximity,
            "city_packs": len(old_names), "regional": dict(stats[0]), "detailed": dict(stats[1]),
            "sha256": meta["files"]}


if __name__ == "__main__":
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument("--work", type=Path, required=True)
    args.add_argument("--package", type=Path, default=BASE)
    args.add_argument("--cities", type=Path, default=CITIES)
    args.add_argument("--places", type=Path, help="Also check UI area and public sight sample coverage")
    args.add_argument("--result", type=Path, required=True)
    opt = args.parse_args()
    text_json(opt.result, audit(opt.work, opt.package, opt.cities, opt.places))
