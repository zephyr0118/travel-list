import unittest
from unittest.mock import patch, Mock

from travel import approaches, itinerary, workflow


class Routes90(unittest.TestCase):
    def test_last_departure_before_transit_or_walk(self):
        data = {"days": [{"items": [
            dict(type="HOTEL"), dict(type="FOOD", approachMode="transit"),
            dict(type="ACTIVITY"), dict(type="TRANSPORT", title="末班轮渡", gate=25),
            dict(type="ACTIVITY", lastEntry="18:10"), dict(type="HOTEL")]}]}
        tasks = workflow.enrichment_order(data)
        routes = [item[1] for item in tasks if item[2] == 1]
        self.assertEqual(routes, [3, 4, 1, 2, 5])
        self.assertEqual(len(set(map(tuple, tasks))), len(tasks))
        self.assertEqual(5, len(routes))

    def test_local_numbered_exit_is_unique_exact_and_tied_to_station(self):
        station = dict(id="external", name="花溪(地铁站)", kind="metro", role="STATION",
                       confidence="high", city="新原市", district="白云区", provider="amap",
                       lat=30., lon=104., crs="WGS84")
        gate = dict(id="n37", name="花溪 · 2 · 出入口", kind="subway_entrance", role="ENTRANCE",
                    confidence="high", city="新原市", district="白云区", parentId="n15",
                    lat=30.001, lon=104., crs="WGS84")
        tools = Mock()
        tools.place.return_value = {"status": "missing"}
        with patch.object(approaches, "station_doors", return_value=[gate]):
            self.assertEqual(itinerary.gate_point(tools, "2号口", station, "新原", "exit", []), gate)
            tools.place.assert_not_called()
            self.assertIsNone(itinerary.gate_point(tools, "12号口", station, "新原", "exit", []))
        for other in (dict(gate, district="南城区"), dict(gate, name="南街 · 2 · 出入口"),
                      dict(gate, lat=31.), dict(gate, role="EXIT",name="花溪 · 2 · 出口"),
                      dict(gate, kind="shop"), dict(gate, name="花溪 · 2 · 入口")):
            with patch.object(approaches, "station_doors", return_value=[other]):
                self.assertIsNone(itinerary.gate_point(tools, "2号口", station, "新原", "exit", []))
        with patch.object(approaches, "station_doors", return_value=[gate,dict(gate,id="n38")]):
            self.assertIsNone(itinerary.gate_point(tools, "2号口", station, "新原", "exit", []))

    def test_only_route_evidence_becomes_a_progress_fact(self):
        row = {"type": "TRANSPORT", "title": "未核的航班号", "subtype": "flight", "gate": 30}
        self.assertIn("待核", workflow.route_update(2, 3, row, 1))
        row["route"] = dict(status="routed", mode="transit", durationMinutes=21, distanceM=7000)
        message = workflow.route_update(2, 3, row, 1)
        self.assertIn("机场", message)
        self.assertIn("21 分钟", message)
        self.assertNotIn(row["title"], message)
        self.assertNotIn("已锁定", message)
        row["route"]["status"] = "schematic"
        self.assertNotIn("21 分钟", workflow.route_update(2, 3, row, 1))
