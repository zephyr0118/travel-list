import gzip
from pathlib import Path
import sqlite3
import struct
import tempfile
import unittest
import zlib

import numpy as np
import shapely as geo

from poi_ranges import SCALE, SIZE, cells, enclosing_polygon, interior, write_county_ranges
from verify_poi import verify_cells


def encoded(coords):
    return zlib.compress(np.rint(np.array(coords)*SCALE).astype("<i4").tobytes())


class AreaProofTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.db.execute("CREATE TABLE edges(rel INTEGER, way INTEGER, inner INTEGER)")
        self.db.execute("CREATE TABLE boundary(id INTEGER, coords BLOB)")
        self.addCleanup(self.db.close)
        self.outer = [(107, 30), (108, 30), (108, 31), (107, 31), (107, 30)]
        self.hole = [(107.3, 30.3), (107.7, 30.3), (107.7, 30.7), (107.3, 30.7), (107.3, 30.3)]

    def add(self, idx, inner, coords):
        self.db.execute("INSERT INTO edges VALUES (1,?,?)", (idx, int(inner)))
        if coords is not None:
            self.db.execute("INSERT INTO boundary VALUES (?,?)", (idx, encoded(coords)))

    def test_full_cells_only_and_little_bit_order(self):
        self.add(1, False, self.outer)
        self.add(2, True, self.hole)
        shape = enclosing_polygon(self.db, 1, 107.1, 30.1)
        bounds, bits = interior(shape)
        mask = np.unpackbits(np.frombuffer(bits, dtype="u1"), bitorder="little").reshape(SIZE, SIZE)
        self.assertEqual(len(bits), SIZE * SIZE // 8)
        self.assertTrue(mask[10, 10])
        self.assertFalse(mask[0, 1])
        self.assertFalse(mask[32, 32])
        self.assertFalse(mask[19, 32])  # includes only part of a hole
        self.assertTrue(geo.contains_properly(shape, cells(bounds)[mask == 1]).all())
        self.assertIsNone(enclosing_polygon(self.db, 1, 107.5, 30.5))

    def test_disconnected_section_does_not_extend_the_main_outline(self):
        self.add(1, False, self.outer)
        self.add(2, False, [(x + 2, y) for x, y in self.outer])
        shape = enclosing_polygon(self.db, 1, 107.1, 30.1)
        self.assertTrue(geo.contains_xy(shape, 107.5, 30.5))
        self.assertFalse(geo.contains_xy(shape, 109.5, 30.5))

    def test_unclosed_hole_or_missing_member_invalidates_coverage(self):
        self.add(1, False, self.outer)
        self.add(2, True, self.hole[:-1])
        self.assertIsNone(enclosing_polygon(self.db, 1, 107.1, 30.1))
        self.db.execute("DELETE FROM edges WHERE way=2")
        self.add(3, False, None)
        self.assertIsNone(enclosing_polygon(self.db, 1, 107.1, 30.1))

    def test_county_output_is_explicitly_bound_and_reproducible(self):
        self.add(1, False, self.outer)
        self.add(2, True, self.hole)
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            with gzip.open(directory/"areas61.gz", "wt", encoding="utf8") as table:
                table.write("r1\t6\tCounty\tCity\tProvince\t30.1\t107.1\n")
                table.write("r2\t6\tMissing\tCity\tProvince\t30.1\t107.1\n")
                table.write("r3\t5\tCity\tCity\tProvince\t30.1\t107.1\n")
            count, size = write_county_ranges(self.db, directory)
            data = (directory/"county61.bin").read_bytes()
            self.assertEqual(count, 1)
            self.assertEqual(len(data), size)
            magic, side, count = struct.unpack(">4sHH", data[:8])
            self.assertEqual((magic, side, count), (b"CT61", 64, 1))
            ident, x0, y0, x1, y1, length = struct.unpack(">qiiiiH", data[8:34])
            self.assertEqual((ident, x0, y0, x1, y1),
                             (1, 107*SCALE, 30*SCALE, 108*SCALE, 31*SCALE))
            self.assertEqual(length, len(data)-34)
            mask = gzip.decompress(data[34:])
            self.assertEqual(len(mask), 512)
            self.assertTrue(mask[10*8+1] & 4)
            self.assertFalse(mask[32*8+4] & 1)
            verify_cells(self.db, 1, 107.1, 30.1, (x0, y0, x1, y1), mask)
            broken = bytearray(mask)
            broken[32*8+4] |= 1
            with self.assertRaises(ValueError):
                verify_cells(self.db, 1, 107.1, 30.1, (x0, y0, x1, y1), broken)
            self.assertEqual((count, size), write_county_ranges(self.db, directory))
            self.assertEqual(data, (directory/"county61.bin").read_bytes())

    def test_small_sites_and_broken_polygons_have_no_grid(self):
        self.assertIsNone(interior(geo.box(107, 30, 107.001, 30.001)))
        self.assertIsNone(interior(geo.Polygon([(107, 30), (108, 31), (107, 31), (108, 30)])))


if __name__ == "__main__":
    unittest.main()
