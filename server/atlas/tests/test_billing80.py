"""Atlas media through the durable broker using only package fixtures."""
from contextlib import closing
from hashlib import sha256
import json
from pathlib import Path
import sqlite3
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from cryptography.fernet import Fernet

from atlas import Atlas, commons, media
from atlas.cache import withdraw
from atlas.tests.test_media import examples, _HOST, _SOURCE
from travel import transport
from travel.capabilities import Capabilities
from travel.discovery import TravelTools
from travel.quota import Failure
from travel.store import Store, Obsolete


class PhotoDispatch(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.cache = self.root / "public"
        self.clock = 1_850_000_000.
        self.store = Store(self.root / "jobs", Fernet.generate_key(), clock=lambda:int(self.clock))
        self.store.init()
        self.point, entity, page = examples()
        self.image = _SOURCE.read_bytes()
        self.responses = [json.dumps({"entities":{"Q345":entity}}).encode(),
                          json.dumps({"query":{"pages":[page]}}).encode(), self.image]
        self.atlas = Atlas(self.root, self.cache, online=True, media_url=_HOST)
        (self.root / "photo61.tsv").write_text("subject\tsource_id\toriginal_sha1\tthumbnail_sha256\n",encoding="utf8")
        with closing(sqlite3.connect(self.atlas.db_file)) as db:
            db.execute("CREATE TABLE photo(place_id,q,data)")
        self.enterContext(patch.object(media, "canonical", side_effect=lambda db, point:point))
        self.enterContext(patch.object(commons, "_COOLDOWN", 0))
        self.legacy = self.enterContext(patch.object(commons, "_read", side_effect=AssertionError("unmetered")))
        self.network = self.enterContext(patch.object(transport, "fetch", side_effect=self.responses))

    def tearDown(self):
        self.legacy.assert_not_called()
        self.assertIsNone(commons._DISPATCH.get())

    def tools(self, owner="one", *, guard=None, routes=True, settings=None):
        def advance(seconds):
            self.clock += seconds
        config = Capabilities(self.root, switches=settings or {})
        # Keep the legacy public reader available when all *new* APIs are off.
        tools = TravelTools(self.atlas, config, self.store, owner, "photo", routes=routes, guard=guard)
        tools.broker.clock = lambda:self.clock
        tools.broker.sleep = advance
        return tools

    @staticmethod
    def receipts(tools):
        return sorted((v["endpoint"], v["outcome"], v["units"]) for v in tools.broker.report()["attempts"]
                      if v["provider"] == "wikimedia")

    def test_live_metadata_and_image_have_separate_receipts_public_hits_are_free(self):
        t = self.tools()
        answer = t.photos(self.point)
        self.assertEqual("matched", answer["status"], answer)
        self.assertEqual([("entity","ok",1),("metadata","ok",1),("thumbnail","ok",1)], self.receipts(t))
        self.assertEqual(3, self.network.call_count)
        for call, origin, mime in zip(self.network.call_args_list,
                ("www.wikidata.org","commons.wikimedia.org","upload.wikimedia.org"),
                ("application/json","application/json","image/jpeg")):
            self.assertEqual({origin}, call.kwargs["hosts"])
            self.assertEqual(mime, call.kwargs["media_type"])
            self.assertTrue(call.kwargs["raw"])
            self.assertGreater(call.args[1], 0)
            self.assertLessEqual(call.args[1], 2.6)
            self.assertNotIn("31.1", call.args[0])
            self.assertNotIn("河畔古寺", call.args[0])
        self.store.init()
        successor = self.tools("other")
        self.assertEqual("matched", successor.photos(self.point)["status"])
        self.assertFalse(self.receipts(successor))
        self.assertEqual(3, self.network.call_count)
        self.assertEqual(1, withdraw(self.cache,sha256(self.image).hexdigest())["cacheEntries"])
        self.assertFalse(t.photos(self.point)["photos"])
        self.assertEqual(3, self.network.call_count)
        for file in self.store.root.glob("travel.sqlite3*"):
            raw = file.read_bytes()
            for part in (b"Public_Place.jpg", b"wikidata.org", b"Q345", self.image[:80]):
                self.assertNotIn(part, raw)

    def test_budget_stops_before_second_call_and_preserves_public_resume_point(self):
        t = self.tools()
        t.broker.maximum = 1
        self.assertEqual("budget", t.photos(self.point)["code"])
        self.assertEqual([("entity","ok",1)], self.receipts(t))
        self.assertEqual(1, self.network.call_count)
        other = self.tools("two")
        self.assertEqual("matched", other.photos(self.point)["status"])
        self.assertEqual([("metadata","ok",1),("thumbnail","ok",1)], self.receipts(other))
        self.assertEqual(3, self.network.call_count)

    def test_no_network_consent_or_media_policy_skips_without_poisoning_another_plan(self):
        for t in (self.tools(routes=False), self.tools(settings={"providers":{"wikimedia":False}})):
            self.assertEqual("disabled", t.photos(self.point)["code"])
            self.assertFalse(self.receipts(t))
            self.network.assert_not_called()
        self.assertEqual("matched", self.tools("enabled").photos(self.point)["status"])

    def test_paused_between_responses_never_sends_the_next_request(self):
        def guard(_):
            if self.network.called:
                raise Obsolete()
        t = self.tools(guard=guard)
        with self.assertRaises(Obsolete):
            t.photos(self.point)
        self.assertEqual([("entity","ok",1)],self.receipts(t))
        self.assertEqual(1,self.network.call_count)
        with closing(commons._open_cache(self.cache)) as db:
            self.assertEqual((0,),db.execute("SELECT count(*) FROM result").fetchone())
            self.assertEqual(("",),db.execute("SELECT active FROM throttle").fetchone())

    def test_api_200_maxlag_charges_one_and_blocks_subsequent_hosts(self):
        self.network.side_effect = [b'{"error":{"code":"maxlag"}}']
        t = self.tools()
        self.assertEqual("throttled", t.photos(self.point)["code"])
        self.assertEqual([("entity","limited",1)], self.receipts(t))
        self.assertEqual(1,self.network.call_count)
        with self.store.db() as db:
            self.assertGreaterEqual(db.execute("SELECT max(retry) FROM breaker").fetchone()[0],self.clock+300)

    def test_http_429_keeps_long_retry_after(self):
        self.network.side_effect = Failure("limited", after=1800)
        t = self.tools()
        self.assertEqual("throttled", t.photos(self.point)["code"])
        self.assertEqual([("entity","limited",1)], self.receipts(t))
        with self.store.db() as db:
            self.assertGreaterEqual(db.execute("SELECT max(retry) FROM breaker").fetchone()[0],self.clock+1800)

    def test_unverified_identity_never_leaves_catalogue(self):
        t = self.tools()
        for row in (dict(self.point,entity="bad"),dict(self.point,role="EXIT"),
                    dict(self.point,precision="street_corner")):
            self.assertEqual("missing", t.photos(row)["status"])
        self.network.assert_not_called()
        self.assertFalse(self.receipts(t))


if __name__ == "__main__":
    unittest.main()
