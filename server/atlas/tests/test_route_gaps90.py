"""Offline street approaches. The measured segment excludes getting to a door."""
import os
from pathlib import Path
import socket
import time
import unittest
from unittest.mock import patch

from atlas import Atlas, places, walk
from atlas.common import coords, metres, OSM_DATE, readonly
from atlas.waypoints import walk_frontage


class ReviewedFrontageTest(unittest.TestCase):
    def test_only_exact_reviewed_catalogue_entry(self):
        pin = dict(id="w1094066480", name="南京市博物馆", kind="museum", role="SUBJECT",
                   city="南京市", district="秦淮区", lat=32.03757, lon=118.769966,
                   crs="WGS84", confidence="high", snapshotAt=OSM_DATE)
        self.assertIsNotNone(walk_frontage(pin))
        for edit in (dict(id="w1094066481"), dict(city="上海市"), dict(district="鼓楼区"),
                     dict(name="南京博物院"), dict(role="EXIT"), dict(kind="gate"),
                     dict(lat=32.03), dict(crs="GCJ02"), dict(snapshotAt="2020-01-01"),
                     dict(confidence="low")):
            with self.subTest(edit=edit):
                self.assertIsNone(walk_frontage(dict(pin, **edit)))


@unittest.skipUnless(os.environ.get("ATLAS_TEST_DATA"), "Set ATLAS_TEST_DATA to a compiled catalogue")
class LocalRouteTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.atlas = Atlas(Path(os.environ["ATLAS_TEST_DATA"]), online=False)

    def point(self, ident):
        with readonly(self.atlas.db_file) as db:
            return places.canonical(db, places.point(places.by_id(db, ident)))

    def test_measured_walk_is_scoped_to_public_streets(self):
        pairs = (
            ("w1094066480", "w146496700", "n10019970994", "n4315401128", 208),
            ("w146496700", "w155883046", "n771184500", "n4225751323", 268),
            ("w1094066480", "w91997119", "n10019970994", "n1068746683", 2509),
            ("w300425536", "w299981954", "n420510627", "n3040919379", 3269),
        )
        with patch.object(socket.socket, "connect", side_effect=AssertionError("Unexpected network")):
            for start, end, first, last, distance in pairs:
                with self.subTest(start=start, end=end):
                    a, b = self.point(start), self.point(end)
                    result = self.atlas.route(a, b, "walk")
                    self.assertEqual(result["status"], "routed", result.get("code"))
                    self.assertEqual(result["network"], "RD70")
                    self.assertEqual(result["distanceM"], distance)
                    self.assertIn("临街", result["assumption"])
                    self.assertEqual((result["startOffsetM"], result["endOffsetM"]), (0, 0))
                    for owner, field, ident, i in ((a, "fromPoint", first, 0), (b, "toPoint", last, -1)):
                        point = result[field]
                        self.assertEqual((point["id"], point["parentId"]), (ident, owner["id"]))
                        self.assertLess(metres(coords(point), result["geometry"][i]), 1)
                        if owner["role"] == "STREET":
                            continue
                        self.assertEqual(point["role"], "STREET_POINT")
                        self.assertEqual(point["precision"], "street_frontage")
                        self.assertTrue(point["pedestrianOnly"])
                        self.assertEqual(point["anchorFor"], owner["name"])
                        self.assertTrue(point["anchorSourceUrl"].startswith("https://"))
                        self.assertEqual(point["catalogueOffsetM"], round(metres(coords(owner), coords(point))))
                        self.assertGreater(point["catalogueOffsetM"], 20)

    def test_no_vehicle_or_unreviewed_gate_substitution(self):
        a, b = self.point("w1094066480"), self.point("w91997119")
        for mode in ("drive", "bike", "transit"):
            with self.subTest(mode=mode):
                self.assertNotEqual(self.atlas.route(a, b, mode)["status"], "routed")
        self.assertIsNone(walk_frontage(self.point("w198552142")))  # 华盖山栈道
        self.assertIsNone(walk_frontage(self.point("n4283186307")))  # 天津之眼
        # An explicit exit cannot be used in the opposite direction, nor
        # replaced by a nearby street when the user is entering the garden.
        with readonly(self.atlas.db_file) as db, patch("atlas.walk.access", return_value=[
                dict(b, id="n1", role="EXIT")]):
            self.assertIsNone(walk.endpoint(db, self.atlas.root, b, coords(a), False,
                                            "walk", time.monotonic()+2, False))
