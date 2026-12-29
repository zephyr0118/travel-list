"""Offline integration tests against a compiled public catalogue.

Set ATLAS_TEST_DATA to an existing directory. This suite never contacts any
provider. Temporary cache and reports are removed by TemporaryDirectory.
"""
from __future__ import annotations

from concurrent.futures import ThreadPoolExecutor
from contextlib import redirect_stdout
import io
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from atlas import Atlas
from atlas.benchmark import benchmark, check_path
from atlas.prewarm import prewarm
from atlas.common import metres, coords
from atlas.samples import GATES, NEGATIVE, REGIONAL_NEGATIVE


@unittest.skipUnless(os.environ.get("ATLAS_TEST_DATA"), "Set ATLAS_TEST_DATA to a compiled public catalogue")
class RealCatalogue(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.root = Path(os.environ["ATLAS_TEST_DATA"]).resolve()
        cls.scratch = tempfile.TemporaryDirectory()
        cls.addClassCleanup(cls.scratch.cleanup)
        cls.cache = Path(cls.scratch.name) / "public-cache"
        cls.url = "https://test.example.invalid/along-travel/media"
        cls.a = Atlas(cls.root, cls.cache, online=False, media_url=cls.url)
        cls.health = cls.a.health()
        if cls.health["status"] != "ready":
            raise AssertionError("ATLAS_TEST_DATA cannot be opened")

    def point(self, city, label, kind=""):
        result = self.a.place(label, city, kind=kind)
        self.assertEqual(result["status"], "matched", (city, label, result))
        p = result["point"]
        self.assertEqual((p["confidence"], p["crs"]), ("high", "WGS84"))
        self.assertTrue(p["url"].startswith("https://"))
        return p

    def test_named_public_terminal_is_distinct_from_other_airports_and_station(self):
        for name, number, ident in (("双流",1,"w372544412"),("双流",2,"w854222293"),
                                    ("天府",1,"r18562220"),("天府",2,"r18562218")):
            terminal = self.point("成都", f"成都{name}国际机场 T{number}航站楼", "AIR")
            self.assertEqual((ident,"terminal"), (terminal["id"],terminal["precision"]))
        for name,kind in (("成都双流机场 T3","AIR"),("T2","TRANSPORT"),("成都双流机场 T2","METRO")):
            self.assertNotEqual("matched",self.a.place(name,"成都",kind=kind)["status"])

    def test_front_and_rear_mountain_do_not_share_a_gate(self):
        front = self.a.place("青城山前山景区","都江堰",kind="SIGHTSEEING")
        self.assertEqual(("w410202467","AREA"),(front["point"]["id"],front["point"]["role"]))
        self.assertEqual(["w1171914288"],[p["id"] for p in front["access"]])
        self.assertEqual("visitor_centre",front["access"][0]["precision"])
        self.assertEqual("w471760326",self.point("成都","青城山(后山)")["id"])
        self.assertNotEqual("matched",self.a.place("青城山前山景区","成都",district="青羊区")["status"])
        north = [p for p in self.a.place("成都市人民公园","成都")["access"] if p["id"]=="n1192818263"][0]
        self.assertEqual(("ENTRANCE","gate_side",True),(north["role"], north["precision"], north["pedestrianOnly"]))
        self.assertIn("未核实",north["reason"])

    def test_named_arcade_and_saved_street_marker_keep_separate_evidence(self):
        for kind in ("FOOD","SIGHTSEEING"):
            street=self.point("佛山市","大良华盖路商业步行街",kind)
            self.assertEqual(("w520336814","walkway",True),(street["id"],street["kind"],street["pedestrianOnly"]))
        self.assertNotEqual("matched",self.a.place("大良华盖路商业步行街","广州市",kind="FOOD")["status"])

    def test_saved_street_gets_a_true_walk_node_only(self):
        from atlas.common import readonly
        from atlas.media import nearby_subject
        from atlas.curated import binding
        start=self.point("佛山市","清晖园博物馆","SIGHTSEEING")
        old=dict(id="ext_"+"a"*24,city="佛山市",district="顺德区",name="大良华盖路商业步行街",role="STREET",
                 kind="street",confidence="high",crs="WGS84",provider="amap",precision="street",lat=22.83918,lon=113.24737)
        with readonly(self.a.db_file) as db:
            known=nearby_subject(db,old)
            self.assertTrue(known)
            self.assertTrue(binding(known))
            self.assertEqual("w520336814",known["id"])
            for diff in (dict(city="广州市"),dict(district="禅城区"),dict(lat=22.88),dict(role="BRANCH"),
                         dict(confidence="low"),dict(name="华盖里直街"),dict(name="华盖路商业步行街餐厅"),
                         dict(kind="restaurant"),dict(precision="building"),dict(crs="GCJ02")):
                self.assertIsNone(nearby_subject(db,dict(old,**diff)),diff)
                self.assertNotEqual("routed",self.a.route(start,dict(old,**diff),"walk")["status"],diff)
        original=dict(old)
        for a,b,field,offset in ((start,old,"toPoint","endOffsetM"),(old,start,"fromPoint","startOffsetM")):
            route=self.a.route(a,b,"walk")
            self.assertEqual(route["status"],"routed",route)
            node=route[field]
            self.assertEqual((node["parentId"],node["role"]), (old["id"],"STREET_POINT"))
            self.assertTrue(node["url"].startswith("https://www.openstreetmap.org/node/"))
            self.assertTrue(1<metres(coords(node),coords(old))<=35)
            self.assertLessEqual(route[offset],1)
            self.assertGreater(route["distanceM"],route["airDistanceM"])
            self.assertIn("未含",route["assumption"])
        for mode in ("drive","bike"):
            self.assertNotEqual("routed",self.a.route(start,old,mode)["status"])
        self.assertEqual(original,old)

    def test_pedestrian_street_and_station_concourse_are_not_shops(self):
        street = self.point("顺德","华盖路步行街","SHOPPING")
        self.assertEqual(("w520336814","STREET",True),(street["id"],street["role"],street["pedestrianOnly"]))
        self.assertNotEqual("matched",self.a.place("华盖路步行街","上海",kind="SHOPPING")["status"])
        desk = self.point("京都","佐川急便 アスティ京都手荷物預かり・宅配カウンター","ACTIVITY")
        self.assertEqual(("n267316272","building"),(desk["id"],desk["precision"]))
        self.assertIn("京都",desk["name"])

    def test_local_aliases_do_not_invent_a_restaurant_or_gate(self):
        street = self.point("京都","伏見稲荷大社 裏参道","FOOD")
        self.assertEqual(("w297888106","STREET",True), (street["id"],street["role"],street["pedestrianOnly"]))
        self.assertIn("未指定餐厅",street["reason"])
        self.assertNotEqual("matched",self.a.place("伏見稲荷大社 裏参道","京都",kind="HOTEL")["status"])
        self.assertNotEqual("matched",self.a.place("伏見稲荷大社 裏参道","京都",district="東山区",kind="FOOD")["status"])
        garden = self.point("南京","愚园（胡家花园）","SIGHTSEEING")
        self.assertEqual(("w91997119","AREA"), (garden["id"],garden["role"]))
        self.assertNotEqual("matched",self.a.place("愚园（胡家花园）","上海",kind="SIGHTSEEING")["status"])

    def test_pedestrian_bridge_routes_end_on_correct_bank(self):
        bridge = self.a.place("すみだリバーウォーク","东京",kind="ACTIVITY")
        self.assertTrue(bridge["point"]["pedestrianOnly"])
        access = {p["id"]:p for p in bridge["access"]}
        west, east = access["n9663212548"], access["n7949448596"]
        self.assertTrue(west["lon"] < east["lon"] and all(p["pedestrianOnly"] for p in (west,east)))
        mall = self.point("東京", "東京ミズマチ", "ACTIVITY")
        tower = self.point("东京","東京スカイツリー","SIGHTSEEING")
        for origin,destination in [(east,mall),(mall,tower)]:
            path = self.a.route(origin,destination,"walk")
            self.assertEqual("routed",path["status"])
            self.assertTrue(0 < path["distanceM"] < 1200)
            self.assertTrue(path["durationMinutes"] > 0 and max(path["startOffsetM"],path["endOffsetM"])<=30)

    def test_stations_separate_lines_and_unassigned_platforms(self):
        if not all((self.root / pack / "entries.sqlite").is_file()
                   for pack in ("cataluna", "languedoc-roussillon")):
            self.skipTest("Optional European entrance packages")
        rail = self.point("Barcelona", "Barcelona-Sants", "RAIL")
        self.assertEqual((rail["id"], rail["localCity"], rail["city"]), ("n2158044594", "Barcelona", "巴塞罗那"))
        ambiguous = self.a.place("Sants Estació", "Barcelona", kind="METRO")
        self.assertIsNone(ambiguous["point"])
        self.assertEqual({c["line"] for c in ambiguous["candidates"]}, {"L3", "L5"})
        for label, kind in (("Sants Estació L3 L5", "METRO"), ("Sants Estació L5", "RAIL"),
                            ("Sants Estació L2", "METRO"), ("Sants Estació", "RAIL")):
            self.assertIsNone(self.a.place(label, "巴塞罗那", kind=kind)["point"])
        l3 = self.a.place("Sants Estacio L3", "Barcelona", kind="METRO")
        self.assertEqual(l3["point"]["id"], "n5312707122")
        self.assertNotIn("entity", l3["point"])
        self.assertEqual(len(l3["access"]), 4)
        self.assertTrue(all(g["anchorSourceUrl"].endswith("/relation/7646611") and
                            g["parentId"] == "n5312707122" for g in l3["access"]))
        l5 = self.a.place("Sants Estació L5", "Barcelona", kind="METRO")
        self.assertEqual(l5["point"]["id"], "n5313865123")
        self.assertFalse(l5["access"])
        transfer = self.a.route(l5["point"], rail, "walk", avoid_steps=True)
        self.assertEqual(transfer["code"], "station_transfer")
        self.assertIsNone(transfer["durationMinutes"])
        self.assertTrue(transfer["sourceUrl"].startswith("https://noticies.tmb.cat/"))
        fr = self.point("Perpignan", "Perpignan", "RAIL")
        self.assertEqual(fr["id"], "n448465221")
        for kind in ("", "TRANSIT", "METRO"):
            self.assertIsNone(self.a.place("Perpignan", "Perpignan", kind=kind)["point"])
        for title in ("Vauban", "Gare TGV"):
            z = self.a.place(title, "佩皮尼昂", kind="TRANSIT")
            self.assertEqual((z["code"], len(z["candidates"])), ("platform_direction", 2))
            self.assertIsNone(z["point"])

    def test_public_sidewalks_and_doors_have_separate_provenance(self):
        if not all((self.root / pack / "entries.sqlite").is_file()
                   for pack in ("cataluna", "languedoc-roussillon")):
            self.skipTest("Optional European entrance packages")
        modern = self.point("Barcelona", "Recinte Modernista de Sant Pau", "SIGHTSEEING")
        metro = self.point("巴塞罗那", "Sant Pau | Dos de Maig", "METRO")
        r = self.a.route(modern, metro, "walk", avoid_steps=True)
        self.assertEqual(r["status"], "routed")
        self.assertEqual((r["fromPoint"]["id"], r["fromPoint"]["precision"]),
                         ("n8225239949", "street_frontage"))
        self.assertEqual((r["toPoint"]["id"], r["toPoint"]["role"], r["toPoint"]["wheelchair"]),
                         ("n5315385231", "GATE", "yes"))
        self.assertEqual(r["toPoint"]["parentId"], metro["id"])
        self.assertFalse(r["stairs"])
        self.assertTrue(r["avoidSteps"])
        self.assertIn("临街", r["assumption"])
        self.assertIn("电梯状态", r["assumption"])
        hotel = self.point("Perpignan", "Appart'City Confort Perpignan Centre Gare", "HOTEL")
        self.assertNotIn("entity", hotel)
        shop = self.point("佩皮尼昂", "Relay Hall Saint Assiscle", "FOOD")
        self.assertEqual((shop["precision"], shop["anchorFor"]), ("building", "Relay Hall Saint Assiscle"))
        r = self.a.route(hotel, shop, "walk", avoid_steps=True)
        self.assertEqual((r["fromPoint"]["id"], r["toPoint"]["id"]), ("n8778718495", "n9293688326"))
        self.assertEqual(r["toPoint"]["parentId"], shop["id"])
        castle = self.point("Perpignan", "Le Castillet", "SIGHTSEEING")
        cinema = self.point("Perpignan", "Cinéma Le Castillet", "SIGHTSEEING")
        self.assertNotEqual(castle["id"], cinema["id"])
        r = self.a.route(castle, cinema, "walk", avoid_steps=True)
        self.assertIn("轮椅", r["assumption"])
        self.assertEqual(r["fromPoint"]["precision"], "street_frontage")

    def test_full_corpus(self):
        out = Path(self.scratch.name) / "offline"
        with redirect_stdout(io.StringIO()):
            benchmark(self.a, out, also_routes=False)
        report = json.loads((out / "report.json").read_text(encoding="utf8"))
        totals = report["totals"]
        self.assertEqual((totals["queries"], totals["expectedIds"]), (217, 56))
        self.assertGreaterEqual(totals["matched"], 195)
        self.assertGreaterEqual(totals["withPhotos"], 30)
        self.assertEqual(totals["wrongId"], 0)
        if self.health.get("regions", {}).get("kansai"):
            self.assertEqual(totals["correctId"], 56)
        self.assertEqual((totals["unreadable"], totals["invalidScenic"]), (0, 0))
        self.assertEqual(totals["correctGates"], len(GATES))
        self.assertGreaterEqual(totals["scenicWalk"], 12)

    def test_public_sample_prewarm_and_defer(self):
        with tempfile.TemporaryDirectory() as temp:
            a = Atlas(self.root, Path(temp), online=True, media_url=self.url)
            for pause, attempts in ((100, 0), (0, 3)):
                with patch("atlas.prewarm._pause", return_value=pause), \
                     patch("atlas.prewarm._photo", return_value={"code": "timeout", "photos": []}) as fetch, \
                     redirect_stdout(io.StringIO()):
                    stats = prewarm(a, samples=True, pause=0, limit=3)
                self.assertEqual((stats["requested"], stats["attempts"], fetch.call_count), (217, attempts, attempts))
                self.assertGreaterEqual(stats["readable"], 30)
                self.assertGreater(stats["offline"], 30)
                self.assertEqual(bool(stats.get("yieldSeconds")), bool(pause))
                self.assertEqual(len({c.args[1]["id"] for c in fetch.call_args_list}), attempts)

    def test_no_false_pin(self):
        for city, name, hints in NEGATIVE + REGIONAL_NEGATIVE:
            with self.subTest(city=city, name=name):
                self.assertIsNone(self.a.place(name, city, **hints)["point"])
        for city, title, kind in (
                ("香港", "港珠澳大橋香港口岸旅檢大樓", "AIR"),
                ("厦门", "镇海路站", "RAIL"), ("澳门", "哪吒庙", "SIGHTSEEING"),
                ("万宁", "分界洲岛", ""), ("北京", "惠丰饺子楼（西四南大街店）", "FOOD"),
                ("万宁", "神州半岛福朋喜来登酒店·采悦轩中餐厅", "FOOD"),
                ("海口", "神州半岛喜来登度假酒店·采悦轩中餐厅", "FOOD"),
                ("三亚", "西岛游客码头", "FERRY"), ("三亚", "西岛夏季码头", "FERRY"),
                ("三亚", "西岛肖旗港码头3号泊位", "FERRY"), ("厦门", "厦门邮轮中心厦鼓码头四号泊位", "FERRY")):
            with self.subTest(city=city, name=title):
                self.assertIsNone(self.a.place(title, city, kind=kind)["point"])

    def test_gates_and_one_way(self):
        for city, title, ident, role in GATES:
            result = self.a.place(title, city)
            self.assertTrue(any((p["id"], p["role"], p.get("parentId")) ==
                                (ident, role, result["point"]["id"]) for p in result["access"]))
        start = self.point("北京", "故宫午门")
        end = self.point("北京", "故宫神武门")
        matrix = self.a.matrix([start, end])
        self.assertEqual(matrix["status"], "partial")
        direct, reverse = matrix["cells"][0][1], matrix["cells"][1][0]
        self.assertEqual(direct["code"], "osm_graph")
        self.assertEqual(reverse["code"], "gate_direction")
        self.assertIsNone(reverse.get("durationMinutes"))
        self.assertIsNone(matrix["cells"][0][0])

    def test_name_aliases_and_ferry(self):
        ferry = self.point("厦门", "东渡客运码头", "FERRY")
        self.assertEqual(ferry["id"], "n6855784035")
        for alias in ("厦鼓码头", "邮轮中心厦鼓码头", "厦门国际邮轮中心厦鼓码头"):
            self.assertEqual(self.point("厦门", alias)["id"], ferry["id"])
        metro = self.point("厦门", "地铁邮轮中心站")
        self.assertEqual(metro["kind"], "metro")
        self.assertGreater(metres(coords(metro), coords(ferry)), 100)
        self.assertEqual(self.point("厦门", "厦门镇海路站")["kind"], "metro")
        self.assertEqual(self.point("泉州", "泉州西街钟楼")["id"], "n7644089607")
        self.assertEqual(self.point("澳门", "新馬路／大豐")["kind"], "bus_stop")
        self.assertEqual(self.point("香港", "大澳關帝古廟")["id"], "w507687002")
        self.assertEqual(self.point("香港", "港珠澳大橋香港口岸旅檢大樓")["kind"], "border_terminal")
        self.assertEqual(self.point("嘉兴", "嘉兴南站")["kind"], "train_station")

    def test_urban_names_preserve_subject_and_role(self):
        for city, title, ident in (
                ("沈阳", "沈阳故宫博物院", "r13632122"), ("沈阳", "小南教堂", "Q5976633"),
                ("泉州", "承天禅寺", "w890978653"), ("佛山", "顺德清晖园", "w195061277"),
                ("佛山", "佛山祖庙博物馆", "w195929060"), ("登封", "少林寺塔林", "w181147410"),
                ("广州", "陈氏书院", "w520935699"), ("澳门", "龍環葡韻", "n4664838891"),
                ("香港", "中環街市", "r1528216"), ("香港", "皇后像廣場", "r6970394")):
            self.assertEqual(self.point(city, title, "SIGHTSEEING")["id"], ident)
        self.assertEqual(self.point("广州", "北京路步行街", "SHOPPING")["role"], "STREET")
        self.assertEqual(self.point("登封", "嵩山少林景区", "SIGHTSEEING")["role"], "AREA")
        self.assertEqual(self.point("登封", "登封客运总站", "TRANSIT")["kind"], "bus_station")
        if self.health.get("regions", {}).get("taiwan"):
            self.assertEqual(self.point("台北", "誠品生活松菸店", "SHOPPING")["id"], "n3502704225")
            self.assertEqual(self.point("台北", "大稻埕霞海城隍庙")["id"], "w201280869")
            self.assertIsNone(self.a.place("霞海城隍庙", "台北")["point"])

    def test_border_interchanges_and_branch_identity(self):
        self.assertEqual(self.point("澳门", "媽閣站", "TRANSIT")["id"], "n11401270262")
        self.assertEqual(self.point("澳门", "澳門輕軌媽閣站", "TRANSIT")["id"], "n11401270262")
        for title in ("大澳公眾碼頭", "大澳公众码头", "中環至半山自動扶梯系統"):
            self.assertEqual(self.a.place(title, "香港")["code"], "address_only")
        self.assertIsNone(self.a.place("劉森記麵家", "香港", kind="FOOD")["point"])
        self.assertEqual(self.point("香港", "劉森記麵家（桂林街）", "FOOD")["id"], "n4714345989")
        self.assertEqual(self.point("香港", "佳佳甜品（佐敦）", "FOOD")["id"], "n13673760101")
        yuen = self.a.place("元朗站", "香港", kind="TRANSIT")
        self.assertEqual((yuen["code"], yuen["point"], len(yuen["candidates"])), ("station_mode", None, 3))
        self.assertEqual(self.point("香港", "元朗站", "METRO")["id"], "w41707454")
        self.assertEqual(self.point("香港", "輕鐵元朗站", "TRANSIT")["id"], "n6587699060")
        self.assertEqual(self.point("香港", "元朗站公共運輸交匯處", "TRANSIT")["id"], "w502324061")
        hk = self.point("香港", "港珠澳大橋香港口岸", "TRANSIT")
        self.assertEqual(hk["id"], "w536254041")
        self.assertIsNone(self.a.place("港珠澳大橋香港口岸", "澳门", kind="TRANSIT")["point"])
        interchange = self.point("香港", "深圳灣口岸公共運輸交匯處", "TRANSIT")
        self.assertEqual(interchange["id"], "w581117553")
        for start, finish in ((hk, self.point("澳门", "港珠澳大橋澳門邊檢大樓", "TRANSIT")),
                              (self.point("深圳", "深圳湾口岸", "TRANSIT"), interchange),
                              (hk, self.point("香港", "中環街市"))):
            result = self.a.route(start, finish, "drive")
            self.assertEqual((result["code"], result["durationMinutes"]), ("border", None))
        if not (self.root/"roads.sqlite").is_file():
            return
        for city, left, right in (("澳门", "大三巴街", "恋爱巷"), ("香港", "寶珠潭橋", "大澳楊侯古廟"),
                                  ("香港", "汝州街", "福榮街"), ("香港", "皇后像廣場", "中環街市"),
                                  ("香港", "中環街市", "沾仔記（威靈頓街）")):
            p, q = self.point(city, left), self.point(city, right)
            route = self.a.route(p, q)
            self.assertEqual(route["status"], "routed", (left, right, route))
            self.assertTrue(check_path(route))
            if left == "皇后像廣場":
                self.assertIn(route["fromPoint"]["id"], {"n2991175178", "n4857589318", "n6853986575", "n6853986578"})
            if left == "汝州街":
                self.assertEqual(p["precision"], "street_corner")
                self.assertEqual(self.a.route(p, q, "drive")["code"], "pedestrian")

    def test_ambiguous_station_and_street_corner(self):
        for title in ("吕厝", "邮轮中心", "建业路", "镇海路"):
            bare = self.a.place(title, "厦门")
            self.assertIsNone(bare["point"])
            self.assertEqual(bare["code"], "stop_or_place")
            metro = self.point("厦门", title+"站")
            self.assertEqual(metro["kind"], "metro")
            self.assertEqual(self.point("厦门", title, "METRO")["id"], metro["id"])
        self.assertIsNone(self.a.place("开禾路口", "厦门")["point"])
        self.assertEqual(self.point("厦门", "开禾路口公交站")["kind"], "bus_stop")
        self.assertIsNone(self.a.place("开元寺西门", "泉州")["point"])
        mall = self.a.place("中华城", "厦门")
        self.assertIsNone(mall["point"])
        self.assertEqual(len(set(p["name"] for p in mall["candidates"])), 2)
        for title in ("鼓新路", "宏宁医院旧址"):
            p = self.point("厦门", title)
            self.assertEqual((p["id"], p["precision"], p["role"]), ("n2402054329", "street_corner", "STREET_POINT"))
            self.assertTrue(p["anchorSourceUrl"].startswith("https://"))
            self.assertIn("交叉口", p["reason"])
            self.assertEqual(self.a.photos(p)["status"], "missing")
            self.assertTrue(self.a.facts(p)["recheck"])
            self.assertEqual(self.a.inside(p)["code"], "exterior")
            self.assertIsNone(self.a.place(title, "厦门", district="集美")["point"])
            self.assertIsNone(self.a.place(title, "厦门", kind="ENTRANCE")["point"])
            other = self.point("厦门", "协和礼拜堂")
            self.assertNotEqual(self.a.route(p, other, "drive")["status"], "routed")
            if (self.root/"roads.sqlite").is_file():
                path = self.a.route(p, other)
                self.assertEqual(path["status"], "routed")
                self.assertIn("街口", path["assumption"])

    def test_indoor_anchor_not_used_as_photo_or_hours(self):
        for city, title, ident in (
                ("万宁", "万宁神州半岛福朋喜来登酒店·宜客乐餐厅", "n4790348927"),
                ("万宁", "万宁神州半岛喜来登度假酒店·盛宴餐厅", "n4790348922"),
                ("万宁", "神州半岛喜来登度假酒店·采悦轩中餐厅", "n4790348922"),
                ("海口", "海口威斯汀酒店·知味餐厅", "n7683720904")):
            p = self.point(city, title, "FOOD")
            self.assertEqual((p["id"], p["precision"], p["kind"]), (ident, "building", "hotel"))
            self.assertIn("marriott.com.cn", p["anchorSourceUrl"])
            self.assertEqual(p["anchorFor"], title)
            self.assertFalse(self.a.photos(p)["photos"])
            self.assertTrue(self.a.facts(p, "2027-02-01")["recheck"])

        name = "三亚山海天大酒店，傲途格精选"
        stay = self.point("三亚", name, "HOTEL")
        meal = self.point("三亚", name, "FOOD")
        self.assertEqual(stay["id"], "n7681218278")
        self.assertNotIn("precision", stay)
        self.assertEqual((meal["id"],meal["precision"]), (stay["id"],"building"))
        self.assertFalse(self.a.photos(meal)["photos"])
        self.assertEqual(meal["anchorFor"],name)
        self.assertIn("尚未指定餐厅",meal["reason"])
        for label in ("三亚福朋喜来登酒店","聚味轩海景中餐厅","三亚福朋喜来登酒店·聚味轩海景中餐厅"):
            anchor = self.point("三亚",label,"FOOD")
            self.assertEqual((anchor["id"],anchor["precision"],anchor["anchorFor"]),("w743812645","building",label))
            self.assertFalse(self.a.photos(anchor)["photos"])

    def test_station_collision_and_exterior_walk(self):
        ambiguous = self.a.place("柳辛庄站", "石家庄市",kind="TRANSIT")
        self.assertEqual(ambiguous["code"], "station_mode")
        self.assertIsNone(ambiguous["point"])
        self.assertEqual({p["kind"] for p in ambiguous["candidates"]}, {"station","metro"})
        self.assertEqual(self.point("石家庄", "柳辛庄站", "METRO")["id"], "n7845014170")
        self.assertIsNone(self.a.place("柳辛庄（新兴皮肤病医院）", "石家庄市", kind="TRANSIT")["point"])
        self.assertIsNone(self.a.place("南仓口王家烧麦（旗舰店）", "正定县",kind="FOOD")["point"])
        self.assertIsNone(self.a.place("南仓口王家烧麦（总店）", "正定县",kind="HOTEL")["point"])
        if not (self.root/"roads.sqlite").is_file():
            return
        labels = ["隆兴寺", "天宁寺", "南仓口王家烧麦（总店）", "开元寺", "临济寺", "广惠寺华塔"]
        locations = [self.point("正定县", name, "FOOD" if "烧麦" in name else "SIGHTSEEING")
                     for name in labels]
        for origin, dest in zip(locations,locations[1:]):
            part = self.a.route(origin,dest,"walk")
            self.assertEqual(part["status"], "routed", (origin["name"],dest["name"],part))
            self.assertTrue(check_path(part))
            self.assertIn("临街",part["assumption"])
            point = part.get("fromPoint") or part["toPoint"]
            self.assertEqual((point["precision"],point["role"]), ("street_frontage","STREET_POINT"))
            self.assertTrue(point["url"].startswith("https://www.openstreetmap.org/node/"))
            self.assertNotEqual(self.a.route(point, dest, "drive")["status"],"routed")

    def test_scenic_guide_without_invented_lines(self):
        for name in ("西岛海洋文化旅游区", "亚龙湾热带天堂森林公园"):
            result = self.a.inside(self.point("三亚", name), 120)
            self.assertEqual((result["status"], result["code"]), ("suggested", "guide"))
            self.assertTrue(result["guideUrl"].startswith("https://"))
            self.assertGreaterEqual(len(result["guideSteps"]), 3)
            self.assertFalse(result["legs"])
            self.assertIsNone(result["distanceM"])
            self.assertIsNone(result["durationMinutes"])

    def test_airport_reference_directions(self):
        if not (self.root/"roads.json").is_file():
            self.skipTest("No road package")
        airport = self.point("三亚", "三亚凤凰国际机场", "AIR")
        hotel = self.point("三亚", "三亚福朋喜来登酒店", "HOTEL")
        r = self.a.route(airport, hotel, "drive")
        self.assertTrue(check_path(r))
        self.assertEqual((r["fromPoint"]["precision"],r["fromPoint"]["id"]), ("pickup_reference","n12246404902"))
        self.assertEqual(r["alternatives"][0]["fromPoint"]["id"], "n13987586393")
        self.assertEqual(r["distanceRangeM"], [12638,13327])
        self.assertEqual(r["durationRangeMinutes"], [37,39])
        self.assertIn("T1",r["assumption"])
        for a,b,mode in ((hotel,airport,"drive"),(airport,hotel,"walk"),(airport,hotel,"bike"),
                         (dict(airport,lat=hotel["lat"]),hotel,"drive")):
            self.assertNotIn("alternatives",self.a.route(a,b,mode))

    def test_road_intersection_and_passenger_ferry(self):
        harbor = self.point("三亚", "西岛肖旗港码头", "FERRY")
        self.assertEqual(harbor["id"],"n5683003447")
        self.assertEqual(self.point("三亚", "西岛冬季码头", "FERRY")["id"],"n4848404944")
        self.assertFalse(self.a.place("肖旗港码头","三亚",kind="AIR")["point"])
        self.assertFalse(self.a.place("肖旗港码头","海口",kind="FERRY")["point"])
        island = self.point("三亚","西岛海洋文化旅游区")
        if not (self.root/"roads.json").is_file():
            self.assertNotEqual(self.a.inside(island,180)["status"], "routed")
            return
        hotel = self.point("三亚", "三亚福朋喜来登酒店", "HOTEL")
        self.assertIsNone(self.a.place("情人桥", "三亚")["point"])
        bridge = self.a.place("情人桥","三亚",district="天涯区")["point"]
        self.assertEqual(bridge["id"], "w190203443")
        for target in (self.point("三亚","群众街"),bridge,harbor):
            for origin,destination,field,offset in ((target,hotel,"fromPoint","startOffsetM"),
                                                     (hotel,target,"toPoint","endOffsetM")):
                leg = self.a.route(origin,destination,"drive")
                self.assertTrue(check_path(leg), (target,leg.get("code")))
                point = leg[field]
                self.assertEqual((point["precision"],point["parentId"]),("road_connection",target["id"]))
                self.assertEqual(leg[offset],0)
                self.assertIn("停车",leg["assumption"])
                if target == harbor:
                    self.assertEqual((point["footDistanceM"],point["id"]),(226,"n13124568404"))
        r = self.a.inside(island,180)
        self.assertEqual((r["status"],r["distanceM"],r["durationMinutes"]),("routed",4780,80))
        self.assertEqual([p["id"] for p in r["nodes"]],["n4848404944","n5313520049","n4848404944"])
        self.assertTrue(all(check_path(leg) for leg in r["legs"]))
        self.assertIn("冬季码头",r["reason"])
        self.assertGreaterEqual(len(r["guideSteps"]), 3)

    def test_seafront_geometry_is_not_a_hotel_crossing(self):
        from atlas import corridor
        from unittest.mock import patch
        root = Path(os.environ.get("ATLAS_TEST_ENTRIES", self.root))
        rows = corridor.load(root)
        if not rows:
            self.skipTest("No verified promenade package")
        self.assertFalse(corridor.valid(rows[::-1]))
        self.assertFalse(corridor.valid(rows[:-1]))
        self.assertFalse(corridor.valid([(1,2,3)] + rows[1:]))
        hotel = self.point("三亚", "三亚福朋喜来登酒店", "HOTEL")
        walk = self.point("三亚","椰梦长廊")
        with patch("atlas.corridor.load",side_effect=lambda _: list(rows)):
            outbound = self.a.route(hotel,walk)
            inbound = self.a.route(walk,hotel)
            self.assertTrue(check_path(outbound))
            self.assertEqual(outbound["geometry"],inbound["geometry"][::-1])
            self.assertEqual((len(outbound["geometry"]),outbound["distanceM"]),(50,1118))
            self.assertTrue(70 < metres(coords(hotel),outbound["geometry"][0]) < 105)
            self.assertIn("过街",outbound["assumption"])
            self.assertNotEqual(self.a.route(hotel,walk,"drive").get("network"),"OSM")
            self.assertNotEqual(self.a.route(dict(hotel, lat=18.4),walk).get("network"),"OSM")
            self.assertEqual(self.a.inside(walk,19)["distanceM"],1118)
            self.assertNotEqual(self.a.inside(walk,18)["status"],"routed")

    def test_scoped_temporary_notices(self):
        sites = [self.point("小金", title) for title in ("双桥沟", "长坪沟", "海子沟")]
        for p, time in zip(sites, ("15:00", "14:30", "14:30")):
            dates = ("2026-11-30", "2026-12-01", "2027-02-28", "2027-03-01", "2027-03-31", "2027-04-01")
            notices = [self.a.facts(p, d).get("notices", []) for d in dates]
            self.assertEqual(list(map(len, notices)), [0, 2, 2, 1, 1, 0])
            self.assertIn(time, notices[4][0]["fact"])
        castle = self.point("大阪", "大阪城")
        park = self.point("大阪", "大阪城公园")
        self.assertTrue(self.a.facts(castle, "2026-12-29").get("notices"))
        self.assertFalse(self.a.facts(park, "2026-12-29").get("notices"))
        self.assertFalse(self.a.facts(castle, "2027-12-29").get("notices"))

    def test_timed_walk_and_immutable_cache(self):
        island = self.point("厦门", "鼓浪屿")
        for budget in (45, 90, 180):
            trip = self.a.inside(island, budget)
            self.assertEqual(trip["status"], "routed")
            self.assertEqual([trip["nodes"][i]["id"] for i in (0,-1)], ["r9964491"]*2)
            self.assertLessEqual(trip["durationMinutes"], budget)
            self.assertTrue(all(check_path(leg) for leg in trip["legs"]))

    def test_parallel_instances(self):
        targets = [("北京", "故宫午门"), ("厦门", "三丘田码头"), ("泉州", "开元寺"), ("苏州", "苏州博物馆")] * 9
        def query(task):
            service = Atlas(self.root, self.cache, online=False, media_url=self.url)
            city, name = task
            p = service.place(name, city)["point"]
            pictures = service.photos(p)
            for photo in pictures["photos"]:
                self.assertTrue(photo["url"].startswith(self.url+"/"))
            return p["id"], [i["sha256"] for i in pictures["photos"]]
        with ThreadPoolExecutor(max_workers=5) as pool:
            results = list(pool.map(query, targets))
        self.assertTrue(any(v for _, v in results))
        self.assertEqual(results, results[:4]*9)

    def test_road_packages(self):
        if not (self.root/"roads.json").is_file():
            self.skipTest("Optional road package is not installed")
        for city, src, dst, mode in (
                ("泉州", "泉州站", "泉州钟楼", "drive"),
                ("泉州", "西街", "泉州钟楼", "walk"),
                ("厦门", "三丘田码头", "最美转角", "walk"),
                ("厦门", "三丘田码头", "美国领事馆旧址", "walk")):
            route = self.a.route(self.point(city, src), self.point(city, dst), mode)
            self.assertEqual(route["status"], "routed", (city, src, dst, route))
            self.assertTrue(check_path(route))
            self.assertEqual(route["mode"], mode)
            self.assertIsInstance(route["checkedAt"], int)
            if src == "泉州站":
                self.assertEqual(route["fromPoint"]["id"], "n8410922481")
        if (self.root/"kansai"/"roads.json").is_file():
            plan = self.a.inside(self.point("奈良", "東大寺"), 90)
            self.assertEqual(plan["status"], "routed")
            self.assertTrue(all(check_path(leg) for leg in plan["legs"]))

