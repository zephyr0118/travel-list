from copy import deepcopy
import unittest

from travel.plan import connection
from travel.workflow import HUB, station_kind, route_mode, stop_context, metro_line, resolve_stop


class Connections(unittest.TestCase):
    plan = {"timezone": "Asia/Shanghai"}
    day = {"date": "2027-01-20"}
    walk = {"mode": "walk", "status": "routed", "durationMinutes": 40}

    def test_one_approach_and_one_gate(self):
        last = dict(type="SIGHTSEEING", startTime="09:00", durationMinutes=120)
        next_stop = dict(startTime="12:30", gate=20, approach=40)
        self.assertEqual(connection(self.plan, self.day, last, next_stop, self.walk), {})
        last["startTime"] = "09:40"
        snapshot = deepcopy([last, next_stop, self.walk])
        data = connection(self.plan, self.day, last, next_stop, self.walk)
        self.assertEqual((data["shortByMinutes"], data["gapMinutes"]), (10, 50))
        self.assertIn("11:30", data["advice"])
        self.assertEqual(snapshot, [last, next_stop, self.walk])
        for key, value in [("locked", True), ("type", "TRANSPORT")]:
            frozen = connection(self.plan, self.day, dict(last, **{key: value}), next_stop, self.walk)
            self.assertIn("保留上站", frozen["advice"])
            self.assertNotIn("11:30", frozen["advice"])

    def test_overnight_time_zones_and_missing_date(self):
        flight = dict(startTime="22:30", type="TRANSPORT", durationMinutes=130, arrivalTimezoneId="Asia/Tokyo")
        next_stop = dict(startTime="02:10", dateShift=1, timezoneId="Asia/Tokyo")
        warning = connection(self.plan, self.day, flight, next_stop, self.walk)
        self.assertEqual(warning["shortByMinutes"], 10)
        self.assertEqual(connection(self.plan, {}, flight, next_stop, self.walk), {})

    def test_never_time_an_unrouted_segment_or_move_a_booking(self):
        a = dict(startTime="08:30", type="SIGHTSEEING", durationMinutes=50)
        b = dict(startTime="09:20")
        self.assertEqual(connection(self.plan, {}, a, b, dict(self.walk, status="schematic")), {})
        result = connection(self.plan, {}, a, b, dict(self.walk, toPoint=dict(precision="street_frontage")))
        self.assertEqual(result["shortByMinutes"], 40)
        self.assertIn("临街", result["advice"])

    def test_station_modes_do_not_propagate_from_incidental_directions(self):
        row = dict(type="TRANSIT", subtype="metro", notes="从国铁出站口步行到地铁")
        self.assertEqual(station_kind(row, "柳辛庄站"), "METRO")
        self.assertEqual(station_kind(dict(row, subtype="", service="高铁 G125"), "石家庄站"), "RAIL")
        self.assertEqual(station_kind(dict(row, service="换乘高铁"), "柳辛庄站"), "TRANSIT")
        self.assertEqual(station_kind(dict(row, subtype=""), "柳辛庄站"), "TRANSIT")
        self.assertEqual(station_kind(dict(type="BUFFER"), "柳辛庄地铁站"), "METRO")
        self.assertEqual(station_kind(dict(type="FOOD"), "站前拉面馆"), "FOOD")

    def test_first_short_walk_to_a_bus_is_not_a_whole_day_hike(self):
        for text in ["步行至南门，再坐地铁到终点", "步行约8分钟，换乘3路公交"]:
            self.assertEqual(route_mode(dict(type="FOOD", notes=text), "", {}), "transit")
        self.assertEqual(route_mode(dict(type="FOOD", notes="步行至地铁口旁边的甜品店"), "", {}), "walk")

    def test_buffer_follows_only_a_named_public_stop_in_the_right_city(self):
        items = [dict(type="TRANSPORT", subtype="rail", title="Barcelona Sants",
                      boarding="Barcelona-Sants", dropoff="Perpignan", arrivalCity="佩皮尼昂"),
                 dict(type="HOTEL", city="佩皮尼昂", title="旅宿"),
                 dict(type="NOTE", title="见面地点", city="佩皮尼昂")]
        data = {"days":[{"city":"巴塞罗那", "items":items}]}
        self.assertEqual(stop_context(data,"巴塞罗那","Barcelona Sants"),"RAIL")
        self.assertEqual(stop_context(data,"佩皮尼昂","Perpignan"),"RAIL")
        self.assertEqual(stop_context(data,"佩皮尼昂","旅宿"),"HOTEL")
        self.assertRegex("Gare de Perpignan", HUB)
        self.assertRegex("Estació de França", HUB)
        self.assertNotRegex("Café de la Gare", HUB)
        self.assertIsNone(stop_context(data,"巴塞罗那","Perpignan"))
        self.assertIsNone(stop_context(data,"佩皮尼昂","见面地点"))
        self.assertIsNone(stop_context(data,"","旅宿"))
        items.append(dict(type="HOTEL", title="Barcelona Sants"))
        self.assertIsNone(stop_context(data,"巴塞罗那","Barcelona Sants"))

    def test_public_checkpoints_are_distinct_from_shops_in_the_terminal(self):
        for label in ("拱北口岸", "深圳湾口岸", "港珠澳大橋澳門口岸", "關閘邊檢大樓",
                      "香港口岸旅檢大樓", "深圳灣口岸公共運輸交匯處", "东渡客运大楼"):
            with self.subTest(label=label):
                self.assertRegex(label, HUB)
                self.assertEqual(station_kind({"type":"BUFFER"}, label), "TRANSIT")
        self.assertEqual(station_kind({"type":"BUFFER"}, "机场巴士總站"), "BUS")
        self.assertNotRegex("拱北口岸附近先吃饭", HUB)
        for label, kind in [("轮渡码头茶室","FOOD"), ("新机场酒店","HOTEL"), ("地铁站便利店","SHOPPING")]:
            self.assertEqual(station_kind({"type":kind}, label), kind)

    def test_only_one_explicit_metro_line_can_select_a_verified_platform(self):
        service = {"service":"TMB L5 · Cornellà Centre方向"}
        self.assertEqual(metro_line(service, "METRO"), "L5")
        self.assertFalse(metro_line(service, "RAIL"))
        for other in ({"service":"L3 换 L5"}, {"notes":"推荐换乘 L5"}, {"service":"KL5102"}):
            self.assertFalse(metro_line(other, "METRO"))
        class Station:
            def place(self, name, city, **kwargs):
                if name == "Sants Estació L5" and city == "巴塞罗那":
                    return dict(status="matched", point=dict(id="line5", confidence="high", crs="WGS84"))
                return dict(status="ambiguous", candidates=[{"id":"a"},{"id":"b"}])
        for line in ("L3",""):
            answer = resolve_stop(Station(), "Sants Estació", "巴塞罗那", "METRO", line)
            self.assertEqual(answer["status"], "ambiguous")
            self.assertEqual(len(answer["candidates"]), 2)
        answer = resolve_stop(Station(), "Sants Estació", "巴塞罗那", "METRO", "L5")
        self.assertEqual(answer["point"]["id"], "line5")
