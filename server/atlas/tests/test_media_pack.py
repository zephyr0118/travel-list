"""Focused integration cases for the optional read-only image pack. No network."""
from contextlib import closing
from hashlib import sha256
import json
from pathlib import Path
import sqlite3
import tempfile
import time
import unittest
from unittest.mock import patch
from urllib.parse import quote

from atlas import commons, media, media_pack as pack
from atlas.cache import withdraw
from atlas.common import key


APP = Path(__file__).resolve().parents[3] / "app/src/main"
HOST = "https://example.invalid/pictures"
SUBJECT = "景山公园"
Q = "Q734499"


@unittest.skipUnless((APP / "assets/journey70/M112352920.jpg").is_file(), "Requires bundled gallery")
class PackTests(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        tmp = Path(directory.name)
        self.catalogue = tmp / "catalogue"
        self.folder = tmp / "photo-pack"
        self.cache = tmp / "cache"
        self.catalogue.mkdir()
        self.deny = self.catalogue / "photo61.tsv"
        self.deny.write_text("subject\tsource_id\toriginal_sha1\tthumbnail_sha256\n", encoding="utf-8")
        self.db = sqlite3.connect(self.catalogue / "catalogue.sqlite")
        self.addCleanup(self.db.close)
        self.db.row_factory = sqlite3.Row
        self.db.executescript("""
            create table poi(n integer primary key, id text, city text, district text, name text,
                             y integer, x integer, kind text, q text, media text, files text,
                             parent text, parent_id text);
            create table term(name text, row_num int);
            create table photo(place_id text, q text, data text);
        """)
        self.add(Q, SUBJECT)
        self.add("w29201967", "景山公園", x=116396010)
        self.add("n333", "短街", x=116396020, kind="metro")
        self.add("n444", "景山园", x=116398000)
        self.add("n555", "景山公园", city="异地市")
        self.add("n666", "景山公园正门", parent=Q)
        self.main = pack._source(self.db, Q)
        self.other = pack._source(self.db, "w29201967")
        _, self.picture, self.original = next(pack._handbook(self.db, APP))
        self.data = self.original.read_bytes()
        self.assertEqual(sha256(self.data).hexdigest(), self.picture["sha256"])
        self.public = dict(self.picture, checkedAt=int(time.time()), originalSha1="1"*40, evidence="Wikidata P18",
            remote="https://upload.wikimedia.org/wikipedia/commons/thumb/a/ab/" +
                   quote(self.picture["title"].replace(" ", "_")) + "/960px-Example.jpg")
        for p in (patch.object(pack, "PACK", self.folder),
                  patch.object(commons, "get", side_effect=AssertionError("unexpected external activity"))):
            p.start()
            self.addCleanup(p.stop)

    def add(self, ident, name, *, q=Q, x=116396000, city="北京市", kind="park", parent=""):
        row = self.db.execute("insert into poi values(null,?,?,?, ?,?,?,?,?,?,?,?,?)",
                              (ident, city, "", name, 39925000, x, kind, q, "", "", "", parent))
        self.db.execute("insert into term values(?,?)", (key(name), row.lastrowid))
        self.db.commit()

    def images(self, target=None, n=3, online=False):
        return media.photos(self.db, self.catalogue, self.cache, HOST, online, target or self.main, n)["photos"]

    def warm(self, *, lifetime=300, record=None, ident=Q, code="live"):
        (self.cache / "media").mkdir(parents=True, exist_ok=True)
        (self.cache / "media" / (self.public["sha256"] + ".jpg")).write_bytes(self.data)
        with closing(commons._open_cache(self.cache)) as db, db:
            db.execute("insert or replace into result values(?,?,?,?)",
                       (ident+"."+Q, int(time.time()) + lifetime, code, json.dumps([record or self.public])))

    def test_incremental_gallery_check_and_publication(self):
        old = (self.catalogue / "catalogue.sqlite").read_bytes()
        a = pack.build(self.catalogue, self.folder, main=APP)
        b = pack.build(self.catalogue, self.folder, main=APP)
        self.assertEqual((a["bindings"], a["newFiles"], b["newFiles"]), (2, 2, 0))
        self.assertEqual(a["manifestSha256"], b["manifestSha256"])
        self.assertTrue(pack.verify(self.catalogue, self.folder, a["manifestSha256"])["verified"])
        self.assertEqual(old, (self.catalogue / "catalogue.sqlite").read_bytes())
        self.assertEqual(len(self.images(n=1, online=True)), 1)
        entries = self.images()
        self.assertEqual(len(entries), 2)
        for item in entries:
            self.assertEqual(item["evidence"], "App handbook")
            self.assertTrue(item["licenseUrl"].startswith("https://creativecommons.org/"))
            self.assertTrue(item["sourceUrl"].startswith("https://commons.wikimedia.org/wiki/File:"))
            self.assertEqual(item["url"], HOST+"/"+item["sha256"]+".jpg")
            self.assertNotIn("remote", item)
            self.assertNotIn("sourceCheckedAt", item)
            self.assertTrue(item["author"] and item["title"] and item["modifications"])
        self.assertFalse(media.photos(self.db, self.catalogue, None, None, False, self.main, 3)["photos"])
        self.assertFalse(self.images(self.other))  # no inferred cross-label handbook use

    def test_canonical_anchor_guard_and_ambiguous_scope(self):
        pack.build(self.catalogue, self.folder, main=APP)
        self.assertFalse(self.images(dict(self.main, lat=31)))
        self.assertFalse(self.images(dict(self.main, id="unverified")))
        self.assertFalse(self.images(pack._source(self.db, "n555")))
        self.add("n777", SUBJECT, q="Q88888")
        self.assertEqual(list(pack._handbook(self.db, APP)), [])
        with self.assertRaises(ValueError):
            pack.build(self.catalogue, self.folder, main=APP)

    def test_reject_changed_pack_anchor_damaged_digest_and_index(self):
        pack.build(self.catalogue, self.folder, main=APP)
        with self.assertRaises(ValueError):
            pack.verify(self.catalogue, self.folder, "e"*64)
        self.db.execute("update poi set name='其他主体' where id=?", (Q,))
        self.db.commit()
        self.assertFalse(self.images())
        with self.assertRaises(ValueError):
            pack.verify(self.catalogue, self.folder)
        self.db.execute("update poi set name=? where id=?", (SUBJECT, Q))
        self.db.commit()
        pack._asset(self.folder, self.picture).write_bytes(b"\xff\xd8broken")
        self.assertEqual(len(self.images()), 1)
        with self.assertRaises(ValueError):
            pack.verify(self.catalogue, self.folder)
        (self.folder / "index.json").write_bytes(b"broken")
        self.assertFalse(self.images())

    def test_no_weak_alias_or_cross_branch_matching(self):
        self.assertTrue(pack._sibling(self.main, self.other))
        for k in ("n333", "n444", "n555", "n666"):
            self.assertFalse(pack._sibling(self.main, pack._source(self.db, k)))
        for changes in (dict(entity="Q999"), dict(entityEvidence="implicit"), dict(parentId=Q),
                        dict(role="GATE"), dict(role="STATION"), dict(role="BRANCH"), dict(role="PICKUP")):
            self.assertFalse(pack._sibling(self.main, dict(self.other, **changes)))
        self.assertFalse(pack._sibling(dict(self.main, id="n99"), self.other))

    def test_direct_public_snapshot_cross_language_and_dedupe(self):
        self.warm()
        self.assertFalse(self.images(self.other))  # no pack means the legacy cache path only
        pack.build(self.catalogue, self.folder, main=APP)
        result = self.images(self.other, online=True)
        self.assertEqual([x["sha256"] for x in result], [self.picture["sha256"]])
        self.assertEqual(result[0]["sourceCheckedAt"], self.public["checkedAt"])
        a = pack.build(self.catalogue, self.folder, public_cache=self.cache)
        self.assertEqual(a["bindings"], 1)
        self.assertEqual(len(self.images(self.other)), 1)  # snapshot and still-live cache overlap
        fresh = self.cache
        self.cache = fresh.parent / "blank"
        self.assertEqual(len(self.images(self.other, online=True)), 1)
        self.assertFalse(self.images(pack._source(self.db, "n555")))
        self.assertFalse(self.images(pack._source(self.db, "n333")))

    def test_expired_uncertain_or_unproven_alias_cannot_authorize_a_hit(self):
        pack.build(self.catalogue, self.folder, main=APP)
        self.warm(lifetime=-1)
        self.assertFalse(self.images(self.other))
        self.warm(code="no_evidence")
        self.assertFalse(self.images(self.other))
        self.warm(record=dict(self.public, evidence=""))
        self.assertFalse(self.images(self.other))
        with self.assertRaises(ValueError):
            pack.build(self.catalogue, self.folder, public_cache=self.cache)

    def test_reject_invalid_attribution_type_dimensions_and_unsafe_addresses(self):
        self.assertTrue(pack._acceptable(self.main, self.public))
        for patch_fields in (dict(license="CC BY-NC 4.0"), dict(licenseUrl=HOST), dict(author=""),
                             dict(modifications=""), dict(width=1), dict(height=1450), dict(sha256="../../test"),
                             dict(sourceUrl="https://commons.wikimedia.org/wiki/File:Other.jpg"),
                             dict(remote=HOST+"/not_a_photo.jpg"), dict(originalSha1="123"),
                             dict(evidence="Commons reviewed"), dict(sourceId="file"),
                             dict(checkedAt=int(time.time())+3600)):
            self.assertFalse(pack._acceptable(self.main, dict(self.public, **patch_fields)))
        for changed in (dict(width=800), dict(height=510), dict(sha256="7"*64)):
            with self.assertRaises(ValueError):
                pack._checked(self.catalogue, self.cache, self.main, dict(self.public, **changed), self.original)
        with self.assertRaises(ValueError):
            media.display(self.public, self.data, self.cache, HOST, local_only=True)
        with self.assertRaises(ValueError):
            media.display(self.picture, self.data, self.cache, "", local_only=True)

    def test_withdrawn_or_denied_images_never_republished(self):
        pack.build(self.catalogue, self.folder, main=APP)
        photos = self.images()
        withdraw(self.cache, photos[0]["sha256"])
        self.assertEqual([p["sha256"] for p in self.images()], [photos[1]["sha256"]])
        self.deny.write_text(self.deny.read_text(encoding="utf-8") + "*\t" + photos[1]["sourceId"] + "\t\t\n", encoding="utf-8")
        media.exclusions.cache_clear()
        self.assertFalse(self.images())
        with closing(commons._open_cache(self.cache)):
            pass
        with self.assertRaises(ValueError):
            pack.build(self.catalogue, self.folder, main=APP, public_cache=self.cache)

    def test_no_output_in_immutable_sources(self):
        with self.assertRaises(ValueError):
            pack.build(self.catalogue, self.catalogue / "pack", main=APP)

    def test_no_pack_does_not_change_original_lookup(self):
        with patch.object(commons, "fetch", return_value=([], "cooldown")) as fetch:
            result = media.photos(self.db, self.catalogue, self.cache, HOST, True, self.main, 3)
            self.assertEqual(result["code"], "cooldown")
            self.assertEqual(fetch.call_count, 1)
            self.assertEqual(fetch.call_args.kwargs, dict(online=True, limit=3))

    def gate(self):
        from travel.coordinates import transform, projected
        from travel.localities import point_id, LINKS, TITLES, CRS
        here, parent = "w9182", "n1991"
        self.add(here, "霞门", q="Q772981", kind="city_gate")
        self.add(parent, "霞宫", q="Q772980", kind="museum")
        self.db.execute("update poi set district='甲城区' where id in (?,?)", (here, parent))
        self.db.commit()
        self.folder.mkdir()
        for p in (patch.object(pack, "DOORS", {parent: ((here, "ENTRANCE"),)}),
                  patch.object(pack, "OPERATORS", {parent: ("霞宫", HOST, "")}),
                  patch.object(pack, "binding", side_effect=lambda obj: obj["id"] == here)):
            p.start()
            self.addCleanup(p.stop)
        who = "baidu_map"
        source = transform((39.925,116.39615), "WGS84", CRS[who], "CN")
        lat, lon = projected(source, CRS[who], "CN")
        return dict(id=point_id(who, "code"), provider=who, providerId="code", name="霞门", role="ENTRANCE",
                    kind="entrance", parentId=point_id(who,"parent"), city="北京市", district="甲城区",
                    market="CN", confidence="high", crs="WGS84", lat=lat, lon=lon,
                    sourceCrs=CRS[who], sourceLat=source[0], sourceLon=source[1], source=TITLES[who], url=LINKS[who])

    def test_external_physical_gate_may_use_reviewed_same_door_only(self):
        p = self.gate()
        original = p.copy()
        with patch.object(commons, "fetch", side_effect=AssertionError("must stay local")), \
                patch.object(pack, "supplement", return_value=[dict(code="reviewed-door")]) as supply:
            self.assertEqual(self.images(p, online=True), [dict(code="reviewed-door")])
            self.assertEqual(supply.call_count, 1)
            self.assertEqual(supply.call_args.args[4]["id"], "w9182")
            self.assertEqual(supply.call_args.kwargs, {"reviewed_only": True})
            self.assertEqual(p, original)
            for change in (dict(parentName="别宫"), dict(siteId="n000"), dict(role="EXIT", kind="exit"),
                           dict(district="乙城区"), dict(city="其他市"), dict(market="INT"), dict(lat=39.9),
                           dict(parentId=None), dict(parentId=p["id"]), dict(providerId="foreign"),
                           dict(precision="building"), dict(sourceCrs="WGS84"), dict(sourceLat=True),
                           dict(url="https://example.invalid/"), dict(confidence="low"), dict(kind="station")):
                self.assertFalse(self.images(dict(p, **change), online=True))
            self.assertEqual(supply.call_count, 1)

    def test_external_gate_ambiguity_different_parent_and_duplicate_direction(self):
        p = self.gate()
        with patch.object(pack, "DOORS", {"n1991": (("w9182", "ENTRANCE"), ("w9182", "EXIT"))}):
            self.assertIsNone(pack._gate(self.db, p))
        with patch.object(pack, "DOORS", {"n1991": (("w9182", "ENTRANCE"),), "n1992": (("w9182", "ENTRANCE"),)}), \
                patch.object(pack, "OPERATORS", {"n1991": ("甲", HOST, ""), "n1992": ("乙", HOST, "")}):
            self.assertIsNone(pack._gate(self.db, p))
        self.add("w9293", "霞门东门", q="Q772982", kind="city_gate")
        self.db.execute("update poi set district='甲城区' where id='w9293'")
        self.assertIsNone(pack._gate(self.db, p))
        self.db.execute("update poi set name='霞门' where id='w9293'")
        self.assertIsNone(pack._gate(self.db, p))
