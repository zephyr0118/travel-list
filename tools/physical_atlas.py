"""Offline world overview. Made with Natural Earth, public domain.

Download the three ne_50m_<name>.zip files from
https://naturalearth.s3.amazonaws.com/50m_physical/ into one directory.
From the project root: python tools/physical_atlas.py <directory>
Uses only the Python standard library. No administrative boundaries.
"""
from pathlib import Path
from zipfile import ZipFile
from hashlib import sha256
from math import asinh, pi, radians, tan
from argparse import ArgumentParser
from struct import unpack_from, iter_unpack
import gzip

SOURCE = {
    "land": "0b8e670cf80dce9cbebe2a193bc44ba5602758c22e1fa603980553646d7ff162",
    "lakes": "f28d42c286d96b57a17aac2cbeb432f8c65532c20063495711fbc64e24666df3",
    "rivers_lake_centerlines": "c607d9d7e7702827a7996fff6dc17b87a338c5ed3b52d12c402e0c9669cc7b56",
}
OUT = Path("app/src/main/assets/earth61.pack")
SCALE = 1_000_000


def varint(buf, n):
    while n >= 128:
        buf.append((n & 127) | 128)
        n >>= 7
    buf.append(n)


def signed(buf, n):
    varint(buf, 2 * n if n >= 0 else -2 * n - 1)


def rings(path):
    with ZipFile(path) as archive:
        data = archive.read(path.stem + ".shp")
    i = 100
    while i < len(data):
        _, words = unpack_from(">II", data, i)
        if words == 2 and unpack_from("<i", data, i + 8)[0] == 0:
            i += 12  # Explicit null shape.
            continue
        kind, n, m = unpack_from("<i32xii", data, i + 8)
        if kind not in (3, 5) or not (0 <= n <= m <= 100000) or words * 2 != 44 + 4 * n + 16 * m:
            raise ValueError("Unexpected shape")
        start = i + 52
        segments = unpack_from("<" + "i" * n, data, start) + (m,)
        start += 4 * n
        for a, z in zip(segments, segments[1:]):
            result = []
            for lon, lat in iter_unpack("<dd", data[start + a * 16:start + z * 16]):
                x = round((lon + 180) / 360 * SCALE)
                y = round((1 - asinh(tan(radians(max(-85, min(85, lat))))) / pi) * .5 * SCALE)
                if not result or result[-1] != (x, y):
                    result.append((x, y))
            if len(result) >= 2:
                yield result
        i += 8 + words * 2


def build(folder):
    buf = bytearray(b"EA61")
    for key, fingerprint in SOURCE.items():
        path = folder / ("ne_50m_" + key + ".zip")
        if sha256(path.read_bytes()).hexdigest() != fingerprint:
            raise ValueError("Source checksum mismatch: " + path.name)
        contours = list(rings(path))
        varint(buf, len(contours))
        for contour in contours:
            varint(buf, len(contour))
            a = b = 0
            for x, y in contour:
                signed(buf, x - a)
                signed(buf, y - b)
                a, b = x, y
        print(key, len(contours), sum(map(len, contours)))
    compressed = gzip.compress(buf, compresslevel=9, mtime=0)
    OUT.write_bytes(compressed)
    print("Pack", len(compressed), "bytes")


if __name__ == "__main__":
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    build(parser.parse_args().folder)
