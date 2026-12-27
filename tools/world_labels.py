"""Ranked city labels for low-zoom views. Public names only, no venue coordinates.
Usage from repository root: python tools/world_labels.py path/to/cities15000.zip
© GeoNames, CC BY 4.0 https://creativecommons.org/licenses/by/4.0/
The original source is https://download.geonames.org/export/dump/cities15000.zip
The companion Chinese names come from town_index.py using the same dataset.
"""
from collections import defaultdict
from hashlib import sha256
from math import floor
from pathlib import Path
from struct import pack
from zipfile import ZipFile
import gzip
import sys

from map_labels import label_issue

ASSETS = Path("app/src/main/assets")
SOURCE = "1fc54d0179faf83f29f344ff4ec863e2285c899ea65e7ff4525a84faaeccd070"


def build(path):
    if sha256(path.read_bytes()).hexdigest() != SOURCE:
        raise ValueError("Choose the cities15000 version reported in OFFLINE.md")
    aliases = defaultdict(set)
    for row in (ASSETS / "cities/towns.tsv").read_text("utf-8").splitlines():
        name, ref, *_ = row.split("\t")
        if not label_issue(name):
            aliases[ref].add(name)
    rows = []
    with ZipFile(path) as archive, archive.open("cities15000.txt") as cityfile:
        for raw in cityfile:
            f = raw.decode().split("\t")
            kind = f[7]
            if f[8] == "CN" or kind not in {"PPLC", "PPLA", "PPLA2", "PPLA3", "PPL"}:
                continue  # Mainland labels already use the admin-centre layer.
            pop = int(f[14] or "0")
            lat, lon = float(f[4]), float(f[5])
            if not (-85 < lat < 85 and -180 <= lon < 180):
                continue
            name = min(aliases[f[0]], key=lambda s: (len(s), s), default=f[1])
            if not name or len(name) > 26 or label_issue(name):
                continue
            # National / regional capitals need to remain visible on otherwise
            # sparsely populated islands. Suppress the long tail in dense areas.
            priority = max(pop, {"PPLC": 2_000_000, "PPLA": 230_000}.get(kind, 0))
            rows.append((-priority, -pop, int(f[0]), lat, lon, name))
    seen = set()
    result = []
    for _, _, _, lat, lon, name in sorted(rows):
        cell = floor(lat * 2.5), floor(lon * 2.5)
        if cell in seen:
            continue
        seen.add(cell)
        text = name.encode()
        result.append(pack(">iiB", round(lat * 1e5), round(lon * 1e5), len(text)) + text)
    dst = ASSETS / "town61.pack"
    with dst.open("wb") as output:
        with gzip.GzipFile(filename="", mode="wb", fileobj=output, mtime=0) as packed:
            packed.write(pack(">4sI", b"GN61", len(result)))
            packed.writelines(result)
    print(dst, len(result), dst.stat().st_size, sha256(dst.read_bytes()).hexdigest())


if __name__ == "__main__":
    build(Path(sys.argv[1]))
