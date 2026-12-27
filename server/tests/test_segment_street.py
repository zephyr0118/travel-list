"""Native street access. Offline catalogues, real endpoint selection and Broker."""
from copy import deepcopy
from unittest.mock import patch

from atlas.common import coords, reference
from atlas.streets import marker_at
from travel import approaches, itinerary
from travel.discovery import Window
from travel.quota import Failure
import test_routes80 as providers


def street():
    source, url = reference("w234")
    return dict(providers.point(2), name="演练步行街", role="STREET", kind="street", precision="street",
                id="w234", district="秦淮区", source=source, url=url)


def pin():
    return dict(marker_at(street(), 101, coords(providers.point(1))),
                pedestrianOnly=True, precision="street_node")


class Street(providers.Journey):
    def setUp(self):
        super().setUp()
        self.atlas.route.side_effect = lambda a,b,m,**kw: dict(status="schematic", mode=m, code="disconnected")
        self.start = dict(providers.point(0), source="演练地图", district="鼓楼区")
        self.finish = dict(providers.point(4), source="演练地图", district="秦淮区")
        self.stop = dict(id="street", type="FOOD", title="演练步行街", point=street())
        self.first = dict(id="first", type="SIGHTSEEING", title=self.start["name"], point=self.start)
        self.last = dict(id="last", type="HOTEL", title=self.finish["name"], point=self.finish)
        self.day = dict(dayIndex=1, items=[self.first, self.stop, self.last], date="2031-06-07")
        self.data = dict(timezone="Asia/Shanghai", days=[self.day])
        self.options = Window(zone="Asia/Shanghai")
        self.nodes = {101: coords(providers.point(1)), 202: coords(providers.point(3))}
        fake = patch("atlas.streets.component", return_value=(self.nodes, {101: [(202, 445, 3)]}))
        self.component = fake.start()
        self.addCleanup(fake.stop)

    def query(self, leaving=False, mode="walk", lookup=lambda sig, run: run(), avoid=False):
        prev, row = (self.stop, self.last) if leaving else (self.first, self.stop)
        approaches.bind(self.tools, prev, row, mode, avoid)
        a,b = itinerary.endpoints(prev, row)
        self.maps.pair = (providers.point(3), self.finish) if leaving else (self.start, providers.point(1))
        run = approaches.street_lookup(lookup, self.tools, prev, row, a, b, mode, avoid, self.options)
        r = run(["fixture"], lambda: self.tools.route(a,b,mode,avoid_steps=avoid,window=self.options))
        return itinerary.identify(self.data, self.day, prev, row, mode, r)

    def test_directional_binding_after_disconnected_graph_and_replay(self):
        cached = {}

        def lookup(sig, run):
            if not cached:
                cached.update(deepcopy(run()))
            return cached

        road = self.query(lookup=lookup)
        self.assertEqual(road["status"], "routed", road)
        self.assertEqual(road["provider"], "amap")
        self.assertEqual(road["destination"]["id"], "n101")
        self.assertEqual(road["toPointId"], "n101")
        self.assertEqual(self.stop["entryPoint"], pin())
        self.assertTrue(self.stop["entryReference"])
        self.assertNotIn("_streetNode", road)
        self.assertNotIn("geometry", road)
        self.assertGreater(len(road["roadGeometry"]),1)
        self.assertNotIn("exitPoint", self.stop)
        for key in ("entryName", "entryPoint", "entryReference"):
            self.stop.pop(key)
        self.assertEqual(self.query(lookup=lookup), road)
        self.assertEqual(self.stop["entryPoint"], pin())
        self.component.assert_called_once()
        self.assertEqual(self.maps.sends, [("amap","walk")])
        self.assertNotIn("演练步行街", str(self.maps.calls))
        self.assertNotIn("n101", str(self.maps.calls))
        # The broker supplies identical subsequent lookups even if a worker
        # earned a new lease and its per-step encrypted record was replaced.
        for key in ("entryName", "entryPoint", "entryReference"):
            self.stop.pop(key)
        self.assertEqual(self.query(), road)
        self.component.assert_called_once()
        self.assertEqual(self.maps.sends, [("amap","walk")])
        outgoing = self.query(True)
        self.assertEqual(outgoing["origin"]["id"], "n202")
        self.assertTrue(self.stop["exitReference"])
        self.assertEqual(self.stop["entryPoint"], pin())
        self.assertEqual(self.stop["exitPoint"]["parentId"], self.stop["point"]["id"])
        self.assertEqual(self.stop["locationNote"].count(approaches.STREET_NOTE), 1)
        self.assertEqual(self.maps.sends, [("amap","walk"), ("amap","walk")])

    def test_timing_repairs_discard_only_generated_street_labels(self):
        self.query()
        self.stop["locationNote"]="原有说明。"+self.stop["locationNote"]
        self.stop["exitName"]="演练街南门"
        approaches.clear_street_label(self.stop,street(),"entry")
        approaches.clear_street_label(self.stop,street(),"exit")
        self.assertNotIn("entryReference",self.stop)
        self.assertNotIn("entryName",self.stop)
        self.assertNotIn("entryPoint",self.stop)
        self.assertEqual(self.stop["exitName"],"演练街南门")
        self.assertEqual(self.stop["locationNote"],"原有说明。")
        self.stop["entryName"]=pin()["name"]
        approaches.clear_street_label(self.stop,street(),"entry")
        self.assertNotIn("entryName",self.stop)

    def test_no_interior_disguised_centre_or_corrupt_node(self):
        p = pin()
        for patch_data in (dict(interior=True), dict(parentId="w99"), dict(role="GATE"), dict(provider="amap"),
                           dict(lat=street()["lat"]), dict(lat=34), dict(lat=self.start["lat"]),
                           dict(city="北京"), dict(district="鼓楼区"), dict(url=p["url"]+"0"),
                           dict(name="其他分店"), dict(crs="GCJ02"), dict(confidence="low"),
                           dict(precision="street_corner"), dict(pedestrianOnly=False)):
            self.assertFalse(approaches.street_node(street(), dict(p, **patch_data), self.start), patch_data)
        self.nodes[101] = coords(self.start)
        self.nodes[202] = coords(providers.point(2.1))  # triggers native interior fallback
        self.assertEqual(self.query()["code"],"disconnected")
        self.assertFalse(self.maps.calls)
        self.assertNotIn("entryPoint",self.stop)

    def test_original_osm_walk_wins_and_disabled_maps_or_wrong_way_do_not_dispatch(self):
        self.atlas.route.side_effect = lambda a,b,m,**kw: dict(status="routed",mode=m,distanceM=455,
                                                               durationMinutes=8,geometry=[coords(a),coords(b)])
        self.assertEqual(self.query()["provider"],"atlas")
        self.assertNotIn("entryPoint",self.stop)
        self.tools.enhanced=False
        self.query(True)
        self.component.assert_not_called()
        self.assertFalse(self.maps.calls)

    def test_never_forward_a_street_node_to_another_mode(self):
        for mode in ("bike","taxi","drive","transit"):
            self.query(mode=mode)
            self.assertEqual(self.tools.route(self.start, pin(), mode)["code"], "need_entry")
            self.assertEqual(self.tools.route(pin(), self.start, mode)["code"], "need_entry")
        self.component.assert_not_called()
        self.assertFalse(self.maps.calls)

    def test_untrusted_parent_and_alternate_city_keep_original_schematic(self):
        for changed in (dict(id="Q123"), dict(source="其他地图"), dict(url="https://example.org"),
                        dict(kind="shop"), dict(district=""), dict(city="北京"),
                        dict(confidence="low"),dict(name="私人住宅")):
            self.stop["point"]=dict(street(),**changed)
            self.query()
        self.stop["point"]=street()
        self.first["point"]=dict(self.start,name="私人地址")
        self.query()
        self.component.assert_not_called()
        self.assertFalse(self.maps.calls)

    def test_unavailable_providers_preserve_the_original_marker_and_never_claim_a_gate(self):
        for who in ("amap","baidu_map","tencent_map"):
            self.maps.responses[(who,"walk")] = Failure("timeout")
        saved = deepcopy(self.stop)
        result = self.query()
        self.assertEqual(result["code"], "disconnected")
        self.assertEqual(result["destination"]["id"], street()["id"])
        self.assertEqual(self.stop,saved)
        self.assertTrue(self.maps.calls)
        self.atlas.route.assert_called_once()

    def test_no_unsupported_avoid_steps_request_or_repeated_local_walk(self):
        self.assertEqual(self.query(avoid=True)["code"],"disconnected")
        self.component.assert_not_called()
        self.assertFalse(self.maps.calls)
        self.atlas.route.assert_called_once()

    def test_street_refresh_keeps_last_transport_failure_without_local_retry(self):
        self.maps.policy["providers"] = {"amap":True}
        self.maps.responses[("amap","walk")] = Failure("timeout")
        failed=self.tools.route(self.start,pin(),"walk",fresh=True)
        self.assertEqual(failed["code"],"timeout")
        self.assertEqual(failed["status"],"schematic")
        self.atlas.route.assert_not_called()
        # A normal pedestrian gate is still entitled to Atlas fallback.
        self.assertEqual(self.tools.route(self.start,self.finish,"walk")["code"],"disconnected")
        self.atlas.route.assert_called_once()
