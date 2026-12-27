from datetime import date, datetime, timezone
import json
from pathlib import Path
import sqlite3
import tempfile
import unittest

from atlas import Atlas
from atlas.build import _SCHEMA, index_forms
from atlas.common import key, locality, public_label, readonly
from atlas.freshness import facts, regular_hours
from atlas.places import canonical
from atlas.survey import schedule


class Fixture(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.a = Atlas(self.root)
        with sqlite3.connect(self.root / "catalogue.sqlite") as db:
            db.executescript(_SCHEMA)
            for n, (i, city, area, title, kind, y, x, q, alias, parent, pid) in enumerate((
                ("w1", "甲城", "旧城", "文山寺", "temple", 31, 120, "", "文山古刹", "", ""),
                ("w2", "乙城", "江东", "文山寺", "temple", 36, 118, "", "", "", ""),
                ("Q25", "甲城", "旧城", "文山寺", "temple", 31.0002, 120, "Q25", "", "", ""),
                ("n3", "甲城", "旧城", "东门", "entrance", 31.001, 120, "", "", "文山寺", "w1"),
                ("n4", "甲城", "旧城", "西门", "exit", 31.002, 120, "", "", "文山寺", "w1"),
                ("n5", "甲城", "新城", "真味馆", "restaurant", 31.2, 120, "", "", "", ""),
                ("n6", "甲城", "旧城", "真味馆", "restaurant", 31.0003, 120, "", "", "", ""),
                ("n7", "甲城", "旧城", "甲城北站", "station", 31, 120.01, "", "甲城站", "", ""),
                ("n8", "甲城", "旧城", "甲城站", "metro", 31, 120.015, "", "", "", ""),
                ("n9", "甲城", "新城", "国际机场二号航站楼", "terminal", 31, 120.3, "", "航站楼T3", "", ""),
                ("Q321242", "大阪", "大阪市", "大阪城", "castle", 34.687, 135.526, "Q321242", "", "", ""),
                ("Q150118", "大阪", "大阪市", "大阪城公园", "park", 34.688, 135.526, "Q150118", "", "", ""),
                ("r9511883", "北京", "东城", "故宫博物院", "museum", 39.91, 116.39, "", "故宫", "", ""),
                ("n13", "甲城", "新城", "天光花园", "garden", 31.2, 120, "", "", "", ""),
                ("n14", "甲城", "旧城", "天光花园", "garden", 31.0003, 120, "", "", "", ""),
                ("n15", "大阪市", "中央区", "大阪難波駅", "station", 34.667, 135.499, "", "", "", ""),
                ("n16", "台北市", "中正区", "臺北車站", "station", 25.047, 121.517, "", "", "", ""),
            ), 1):
                db.execute("insert into poi values(?,?,?,?,?,?,?,?,?,?,?,?,?)",
                           (n, i, city, area, title, round(y*1e6), round(x*1e6), kind, q, "", "", parent, pid))
                for name, score in index_forms(title, kind, parent, alias).items():
                    db.execute("insert into term values(?,?,?)", (name, n, score))
            db.execute("pragma user_version=1")
        db.close()

    def at(self, label="文山寺", city="甲城", **kwargs):
        return self.a.place(label, city, **kwargs)["point"]


class PlaceMatching(Fixture):
    def test_alias_city_gate_and_source(self):
        self.assertEqual(self.a.place("文山寺")["code"], "multiple_cities")
        where = self.a.place("参观文山古刹", "甲城市")
        p = where["point"]
        self.assertEqual((p["id"], p["entity"], p["confidence"]), ("w1", "Q25", "high"))
        self.assertEqual(p["url"], "https://www.openstreetmap.org/way/1")
        self.assertEqual([(g["id"], g["role"]) for g in where["access"]], [("n3", "ENTRANCE"), ("n4", "EXIT")])
        self.assertEqual(self.at("文山寺東門")["parentId"], "w1")
        self.assertEqual(self.at("文山寺", "乙城")["id"], "w2")
        self.assertIsNone(self.at("文山寺", "丁城"))
        self.assertIsNone(self.at("文山寺", district="新城"))
        self.assertIsNone(self.at("文山寺", kind="HOTEL"))

    def test_reject_partial_and_private_labels(self):
        self.assertEqual(self.a.place("文山", "甲城")["status"], "suggested")
        self.assertIsNone(self.at("文山"))
        for name in [None, 1234, [], "住宅18栋102室", "手机号1234567", "http://invalid/", "a\tb", "我家", "x"*121]:
            self.assertFalse(public_label(name))
            self.assertIsNone(self.at(name))
        for name in ["公园", "东门", "午餐", "游客中心"]:
            self.assertIsNone(self.at(name))

    def test_anchors_cannot_choose_business_branch(self):
        anchor = self.at()
        self.assertIsNone(self.at("真味馆", near=anchor))
        self.assertEqual(self.at("真味馆", district="新城区")["id"], "n5")
        self.assertIsNone(self.at("天光花园"))
        self.assertEqual(self.at("天光花园", near=[anchor, anchor])["id"], "n14")
        candidates = self.a.place("真味馆", "甲城")["candidates"]
        self.assertEqual(len(candidates), 2)
        self.assertTrue(all("confidence" not in p for p in candidates))

    def test_platform_and_terminal(self):
        self.assertIsNone(self.at("甲城站", kind="RAIL"))
        self.assertEqual(self.at("甲城北站")["id"], "n7")
        self.assertEqual(self.at("甲城站", kind="METRO")["id"], "n8")
        self.assertIsNone(self.at("甲城地铁站", kind="RAIL"))
        self.assertEqual(self.at("国际机场T2")["id"], "n9")
        self.assertIsNone(self.at("航站楼T3"))

    def test_locale(self):
        self.assertEqual(locality("香港特別行政區"), "香港")
        self.assertEqual(key("近鉄奈良駅"), key("近铁奈良站"))
        self.assertEqual(self.at("大阪难波站","大阪府")["id"], "n15")
        self.assertEqual(self.at("大阪難波駅","大阪市")["name"], "大阪難波駅")
        self.assertEqual(self.at("台北车站","臺北")["id"], "n16")

    def test_canonical_public_id_only(self):
        p = self.at()
        with readonly(self.a.db_file) as db:
            self.assertIsNone(canonical(db, dict(p, id="../w1")))
            self.assertIsNone(canonical(db, dict(p, lat=32)))
            self.assertIsNone(canonical(db, dict(p, crs="GCJ02")))
            self.assertEqual(canonical(db, dict(p, entity="Q123", name="私人备注"))["entity"], "Q25")

    def test_batch_pauses_and_stops(self):
        source = {"days":[{"city":"甲城", "items":[{"title":"文山寺"}, {"title":"文山寺西门"}]}]}
        old = json.dumps(source)
        records = []
        r = self.a.enrich(source, checkpoint=records.append)
        self.assertEqual((r["status"], r["summary"]["matched"], len(records)), ("complete",2,2))
        self.assertEqual(json.dumps(source), old)
        self.assertEqual(self.a.enrich(source, deadline=0)["status"], "partial")
        self.assertEqual(self.a.matrix([self.at(),self.at("文山寺西门")], deadline=0)["routed"], 0)
        self.assertEqual(self.a.matrix([self.at()]*9)["code"], "size")
        def pause(_):
            raise InterruptedError
        with self.assertRaises(InterruptedError):
            self.a.enrich(source, checkpoint=pause)


class Dates(Fixture):
    def test_dated_exception_never_annual(self):
        castle = self.at("大阪城", "大阪")
        park = self.at("大阪城公园", "大阪")
        for day in ("2026-12-28", "2027-01-01"):
            r = self.a.facts(castle, day)
            self.assertEqual((r["timezone"], len(r["notices"])), ("Asia/Tokyo", 1))
            self.assertTrue(r["recheck"])
            self.assertNotIn("notices", self.a.facts(park, day))
        for day in ("2026-12-27","2027-01-02","2027-12-28", "2026-02-29", None):
            self.assertNotIn("notices", self.a.facts(castle, day))
        self.assertEqual(self.a.facts(self.at("台北车站","台北"))["timezone"],"Asia/Taipei")

    def test_only_operator_day_topic_and_fresh_clock(self):
        now = int(datetime(2026,12,27,10,tzinfo=timezone.utc).timestamp())
        sample = {"topic":"closure", "url":"https://www.dpm.org.cn/Visit.html", "checkedAt":now-300,
                  "checked":"2026-12-27", "applicableDate":"2026-12-28", "tentative":False,
                  "title":"故宫博物院", "fact":"测试用例，临时安排"}
        p = self.at("故宫", "北京")
        with readonly(self.a.db_file) as db:
            def check(**fields):
                return facts(db, self.root, p, "2026-12-28", evidence=[dict(sample, **fields)], now=now)
            r = check()
            self.assertEqual(r["expiresAt"], now-300+7200)
            self.assertEqual(r["verifiedTopics"][0]["topic"], "closure")
            for bad in ({"tentative":True}, {"applicableDate":"2026-12-29"}, {"checked":"2026-12-26"},
                        {"topic":"tips"}, {"title":"苏州博物馆"}, {"checkedAt":now-7201},
                        {"checkedAt":now+1}, {"checkedAt":None}, {"url":"https://www.dpm.org.cn.invalid/"},
                        {"url":"https://a.example@www.dpm.org.cn/"}, {"url":"http://www.dpm.org.cn/"}):
                self.assertTrue(check(**bad)["recheck"], msg=bad)

    def test_ordinary_week_not_holiday(self):
        monday = date(2026,12,28)
        value = schedule("Mo-Fr 09:00-17:00; PH off")
        self.assertEqual(regular_hours(value, monday), {"ordinaryWeekday":"09:00-17:00", "holidayException":True})
        self.assertFalse(regular_hours("Mo 21:00-01:00", monday))
        self.assertFalse(schedule("Mo 25:00-27:00"))
        self.assertFalse(schedule("opening hours subject to change"))

