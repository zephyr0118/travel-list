"""One-leg read-only comparisons under real HTTP auth and SQLite governance."""
from concurrent.futures import ThreadPoolExecutor
import secrets
import threading
import time
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import test_api
import test_routes80 as providers
from test_workflow import fixture
from travel import itinerary
from travel.quota import Limit
from travel.store import RETENTION, fingerprint


class Roads:
    def __init__(self):
        self.records = []
        self.before = lambda: None
        self.cap = Limit(day=100, month=500, qps=30, concurrent=6, job=100, safety=0)

    def tools_registry(self):
        return SimpleNamespace(policy={"enabled": False}, fingerprints=[1], limits={"atlas": self.cap})

    def route(self, a, b, mode, *, avoid_steps):
        self.records.append((a["id"], b["id"], mode, avoid_steps))
        self.before()
        return dict(status="routed", mode=mode, distanceM=215, durationMinutes=3, durationSeconds=167,
                    geometry=[[a["lat"], a["lon"]], [b["lat"], b["lon"]]])


def location(code, role, lat):
    return dict(id=code, name="南京"+code, city="南京", role=role, lat=lat, lon=118.78,
                source="公开入口", crs="WGS84", confidence="high")


def example():
    day = dict(dayIndex=1, date="2030-07-08", items=[
        dict(id="origin", type="SIGHTSEEING", title="公园", point=location("园区", "AREA", 32.10),
             exitName="南门", exitPoint=location("南门", "EXIT", 32.103),
             startTime="14:00", durationMinutes=45),
        dict(id="end", type="TRANSPORT", title="列车", point=location("站", "STATION", 32.101),
             entryName="北门", entryPoint=location("北门", "ENTRANCE", 32.1011),
             startTime="15:30", gate=45, locked=True, durationMinutes=100)
    ])
    data = dict(timezone="Asia/Shanghai", days=[day])
    prev, row = day["items"]
    row["route"] = itinerary.identify(data, day, prev, row, "walk",
                                      {"status": "schematic", "code": "missing"})
    return data


class Segment(unittest.TestCase):
    request = test_api.HTTP.request
    tearDown = test_api.HTTP.tearDown

    def setUp(self):
        test_api.HTTP.setUp(self)
        self.roads = Roads()
        self.api.service.atlas = self.roads
        self.make()

    def make(self, payload=None, data=None, key="segment-receipt"):
        # A worker's published result; these tests never invoke a model.
        owner = self.store.identify(self.headers["Authorization"], self.headers["X-Client-Token"],
                                    self.headers["X-Travel-Authorization"])
        self.id = self.store.new(owner, self.headers["Authorization"], key, payload or fixture())[1]["id"]
        self.path = "/plans/" + self.id
        data = data or example()
        digest = fingerprint(data)
        self.body = {"version": 1, "digest": digest, "legId": data["days"][0]["items"][1]["route"]["legId"],
                     "mode": "walk", "refresh": False}
        self.packet = dict(plan=data, version=1, complete=True, digest=digest)
        with self.store.db(True) as db:
            db.execute("UPDATE plans SET state='completed', result=?, digest=?, auth=NULL WHERE id=?",
                       (self.store.seal(self.packet), digest, self.id))

    def query(self, fields=None, key=None, **headers):
        return self.request("POST", self.path + "/segment", self.body if fields is None else fields,
                            **{"Idempotency-Key": key or secrets.token_hex(12), **headers})

    def test_only_the_saved_gates_and_original_trip_limits_are_used(self):
        before = self.request("GET", self.path)[1]
        status, reply = self.query()
        self.assertEqual(status, 200, reply)
        self.assertEqual(self.roads.records, [("南门", "北门", "walk", False)])
        route = reply["route"]
        self.assertEqual(reply["digest"], self.body["digest"])
        self.assertEqual(reply["routeDigest"], fingerprint(route))
        self.assertEqual(route["provider"], "atlas")
        self.assertIn("geometry", route)
        self.assertNotIn("roadGeometry", route)
        self.assertEqual((route["legId"], route["previousId"], route["nextId"]),
                         (self.body["legId"], "origin", "end"))
        self.assertEqual(route["departureAt"], "2030-07-08T14:45+08:00")
        self.assertEqual(route["arrivalAt"], "2030-07-08T14:47:47+08:00")
        self.assertEqual((route["shortByMinutes"], route["latestDeparture"]), (3, "14:42"))
        self.assertEqual(self.request("GET", self.path + "/result")[1], self.packet)
        self.assertEqual(self.request("GET", self.path)[1], before)
        with self.store.db() as db:
            self.assertEqual(db.execute("SELECT count(*) FROM turns").fetchone()[0], 0)
            bills = db.execute("SELECT job,revision,provider,endpoint FROM dispatch").fetchall()
            owner = db.execute("SELECT owner FROM plans WHERE id=?", (self.id,)).fetchone()[0]
            self.assertEqual([tuple(i) for i in bills],
                             [(self.store.scope("tool-job", owner, self.id), 1, "atlas", "route")])

    def test_area_repair_keeps_the_original_plan_and_only_routes_the_bound_pair(self):
        data = example()
        day = data["days"][0]
        prev, row = day["items"]
        chosen = prev.pop("exitPoint")
        prev.pop("exitName")
        prev["access"] = [dict(chosen, parentId=prev["point"]["id"])]
        row["route"] = itinerary.identify(data, day, prev, row, "walk",
                                          {"status": "schematic", "code": "need_entry"})
        self.make(data=data, key="entry-for-unmeasured-park")
        for value in (False, {}, "true", 1):
            self.assertEqual(self.query(dict(self.body,resolveAccess=value))[0],400)
        self.assertFalse(self.roads.records)
        request = dict(self.body,resolveAccess=True)
        status, reply = self.query(request)
        self.assertEqual(status, 200, reply)
        route = reply["route"]
        self.assertEqual(route["resolvedAccess"], {"origin": "园区"})
        self.assertEqual(route["origin"]["id"], "南门")
        self.assertEqual(route["destination"]["id"], "北门")
        self.assertEqual(reply["routeDigest"],fingerprint(route))
        self.assertEqual(self.query(request)[1],reply)
        self.assertEqual(self.roads.records, [("南门","北门","walk",False)])
        self.assertEqual(self.request("GET",self.path+"/result")[1],self.packet)

    def test_idempotency_repeated_taps_and_restarts(self):
        fresh = dict(self.body, refresh=True)
        first = self.query(fresh, "first-refresh")
        self.assertEqual(first[0], 200)
        self.assertEqual(self.query(fresh, "first-refresh"), first)
        self.assertEqual(self.query(fresh, "repeat-refresh"), first)
        self.assertEqual(self.query(dict(fresh, mode="bike"), "first-refresh")[0], 409)
        self.assertEqual(self.request("POST", self.path+"/undo", {}, **{"Idempotency-Key":"first-refresh"})[0],409)
        with self.store.db(True) as db:
            db.execute("DELETE FROM tools WHERE op='segment'")
        self.assertEqual(self.query(fresh, "first-refresh")[0], 409)
        self.assertEqual(len(self.roads.records), 1)
        self.assertEqual(self.query()[0], 200)
        self.assertEqual(len(self.roads.records), 1)  # positive Broker cache
        self.assertEqual(self.query(fresh)[0], 200)
        self.assertEqual(len(self.roads.records), 2)

    def test_final_supplement_and_undo_cannot_strand_an_existing_receipt(self):
        # Snapshots may still be restored once the supplement cap is reached.
        with self.store.db(True) as db:
            db.execute("UPDATE plans SET version=999, result=? WHERE id=?",
                       (self.store.seal(dict(self.packet, version=999)), self.id))
        for action, data, revision in (("supplement", {"text":"调整到站时刻"}, 1000), ("undo", {}, 1001)):
            code, value = self.request("POST", self.path + "/" + action, data,
                                       **{"Idempotency-Key":"revision-" + action})
            self.assertEqual((code, value.get("version")), (200, revision))
        self.assertEqual(self.query(dict(self.body, version=999))[0], 409)
        self.assertEqual(self.query(dict(self.body, version=1 << 31))[0], 400)
        status, reply = self.query(dict(self.body, version=1001))
        self.assertEqual((status, reply.get("version")), (200, 1001))
        self.assertEqual(reply["digest"], self.packet["digest"])
        self.assertEqual(self.roads.records, [("南门", "北门", "walk", False)])

    def test_wrong_scope_request_and_owner(self):
        for change in (dict(legId="leg_"+"0"*22), dict(version=2), dict(digest="f"*64)):
            self.assertIn(self.query(dict(self.body, **change))[0], {404, 409})
        for change in (dict(legId="bad"), dict(mode="metro"), dict(mode=["taxi"]), dict(refresh=1),
                       dict(version=True), dict(departureAt="10:00"), dict(departureAt="2030-02-29T11:30+08:00"),
                       dict(departureAt="2030-02-20T11:30+07:60"), dict(address="私人地址"), dict(lat=36.2),
                       dict(steps=1), dict(avoidSteps=False)):
            self.assertEqual(self.query(dict(self.body, **change))[0], 400, change)
        self.assertEqual(self.query(dict(self.body, departureAt="2030-03-02T11:12+07:00"))[0], 422)
        self.assertEqual(self.query(**{"Idempotency-Key": ""})[0], 400)
        self.assertEqual(self.request("GET", self.path+"/segment")[0], 404)
        self.assertEqual(self.query(**{"X-Client-Token": secrets.token_hex(32)})[0], 401)
        foreign = {"X-Client-Token": secrets.token_hex(32)}
        token = self.request("POST", "/enroll", {}, **foreign)[1]["accessToken"]
        self.assertEqual(self.query(**{**foreign, "X-Travel-Authorization": token})[0], 404)
        self.assertFalse(self.roads.records)

    def test_no_authorization_or_endpoint(self):
        for n, payload in enumerate((dict(fixture(), routes=False), dict(fixture(), search=False))):
            self.make(payload=payload, key="without-permission-"+str(n))
            self.assertEqual(self.query()[0], 409)
        data = example()
        data["days"][0]["items"][0].pop("exitPoint")
        self.make(data=data, key="unverified-gate")
        self.assertEqual(self.query()[0], 422)
        self.assertFalse(self.roads.records)

    def test_private_mismatched_or_revoked_gates_never_leave(self):
        for change in ("private", "moved", "marker"):
            data = example()
            prev, row = data["days"][0]["items"]
            if change == "private":
                prev["exitPoint"]["name"] = row["route"]["origin"]["name"] = "私人住宅六号楼2102室"
            elif change == "moved":
                row["entryPoint"]["lat"] += 0.1
            else:
                row["route"]["code"] = "interchange"
            self.make(data=data, key="unsafe-segment-" + change)
            self.assertEqual(self.query()[0], 422)
        self.assertFalse(self.roads.records)
        self.make(key="new-segment")
        def withdraw():
            with self.store.db(True) as db:
                db.execute("UPDATE plans SET meta=? WHERE id=?",
                           (self.store.seal(dict(search=True, routes=False)), self.id))
        self.roads.before = withdraw
        self.assertEqual(self.query()[0], 409)
        self.assertEqual(self.query()[0], 409)
        self.assertEqual(len(self.roads.records), 1)
        with self.store.db() as db:
            self.assertFalse(db.execute("SELECT 1 FROM tools WHERE op='segment'").fetchone())

    def test_local_date_and_overnight_dont_inherit_deadline(self):
        _, result = self.query(dict(self.body, mode="taxi", departureAt="2030-07-09T23:59+08:00"))
        route = result["route"]
        self.assertEqual(route["mode"], "taxi")
        self.assertEqual(route["basedOn"], "drive")
        self.assertEqual(route["arrivalAt"], "2030-07-10T00:01:47+08:00")
        self.assertNotIn("latestDepartureAt", route)
        self.assertNotIn("taxiEstimate", route)
        self.assertNotIn("advice", route)
        self.assertEqual(len(self.roads.records), 1)
        _, again = self.query(dict(self.body, mode="drive", departureAt=None))
        self.assertNotIn("departureAt", again["route"])
        self.assertEqual(len(self.roads.records), 1)  # same Atlas drive

    def test_autumn_clock_repeat_compares_instants_not_wall_times(self):
        data = example()
        data["timezone"] = "America/New_York"
        day = data["days"][0]
        day["date"] = "2030-11-03"
        previous, row = day["items"]
        previous["startTime"] = "00:45"
        row["startTime"] = "03:00"
        row["route"] = itinerary.identify(data, day, previous, row, "walk",
                                           {"status": "schematic", "code": "missing"})
        self.make(data=data, key="repeated-hour")
        status, first = self.query(dict(self.body, departureAt="2030-11-03T01:30-04:00"))
        self.assertEqual(status, 200, first)
        self.assertIn("latestDepartureAt", first["route"])
        status, later = self.query(dict(self.body, departureAt="2030-11-03T01:30-05:00"))
        self.assertEqual(status, 200, later)
        self.assertEqual(later["route"]["departureAt"], "2030-11-03T01:30-05:00")
        self.assertEqual(later["route"]["arrivalAt"], "2030-11-03T01:32:47-05:00")
        self.assertNotIn("latestDepartureAt", later["route"])
        self.assertNotIn("deadline", later["route"])
        # Neither offset can turn the skipped spring hour into a valid clock.
        for offset in ("-04:00", "-05:00"):
            request = dict(self.body, departureAt="2030-03-10T02:15"+offset)
            self.assertEqual(self.query(request)[0], 422)
        self.assertEqual(len(self.roads.records), 1)  # same walking geometry
        self.assertEqual(self.request("GET", self.path + "/result")[1], self.packet)

    def install_providers(self):
        # The city's fake map transport runs through the real provider
        # parsers, Broker and encrypted SQLite store behind this HTTP API.
        caps = providers.OfflineMaps(self.store.root)
        self.roads.tools_registry = lambda: caps
        region = patch("travel.discovery.area_for", return_value=providers.CHINA)
        region.start()
        self.addCleanup(region.stop)
        data = example()
        day = data["days"][0]
        first, second = day["items"]
        first["exitPoint"] = dict(providers.point(0), source="公开地图")
        second["entryPoint"] = dict(providers.point(1), source="公开地图")
        second["route"] = itinerary.identify(data, day, first, second, "walk", {"status": "schematic"})
        self.make(data=data, key="offline-map-comparison")
        return caps

    def test_street_node_is_an_authorised_walk_only_and_remains_tied_to_the_way(self):
        from test_segment_street import street, pin
        caps = self.install_providers()
        data = example()
        day = data["days"][0]
        first, second = day["items"]
        first["exitPoint"] = dict(providers.point(0),source="公开地图")
        second.update(type="FOOD", title="演练步行街", point=street(), entryName=pin()["name"],
                      entryPoint=pin(), entryReference=True)
        second["route"] = itinerary.identify(data,day,first,second,"walk",
            dict(status="routed",provider="amap",fromPointId=first["exitPoint"]["id"],
                 toPointId=pin()["id"],distanceM=236,durationMinutes=3))
        self.make(data=data,key="street-public-walk")
        for mode in ("transit","drive","taxi","bike"):
            self.assertEqual(self.query(dict(self.body,mode=mode))[0],422)
        self.assertFalse(caps.calls)
        status, reply = self.query()
        self.assertEqual(status,200,reply)
        self.assertEqual(reply["route"]["destination"]["id"],pin()["id"])
        self.assertEqual(reply["route"]["destination"]["precision"],"street_node")
        self.assertEqual(caps.sends,[("amap","walk")])
        self.assertEqual(self.request("GET",self.path+"/result")[1],self.packet)
        second["point"]["id"]="w555"
        self.make(data=data,key="street-unbound")
        self.assertEqual(self.query()[0],422)
        self.assertEqual(caps.sends,[("amap","walk")])

    def test_daytime_comparison_drops_the_original_night_service_warning(self):
        caps = self.install_providers()
        caps.policy["providers"] = {"baidu_map": True}
        caps.responses["baidu_map", "transit"] = providers.baidu()
        data = self.packet["plan"]
        day = data["days"][0]
        prev, row = day["items"]
        prev["startTime"] = "00:15"
        row["route"] = itinerary.identify(data, day, prev, row, "transit", {"status": "schematic"})
        self.make(data=data, key="changed-night")
        status, original = self.query(dict(self.body, mode="transit"))
        self.assertEqual(status, 200, original)
        self.assertTrue(original["route"]["nightCheck"])
        self.assertIn("夜间", original["route"]["hint"])
        status, answer = self.query(dict(self.body, mode="transit", departureAt="2030-07-08T09:20+08:00"))
        self.assertEqual(status, 200, answer)
        route = answer["route"]
        self.assertNotIn("nightCheck", route)
        self.assertNotIn("夜间", route.get("hint", ""))
        self.assertEqual(route["departureAt"], "2030-07-08T09:20+08:00")
        self.assertEqual(self.request("GET", self.path + "/result")[1], self.packet)

    def test_vendor_geometry_is_bound_before_the_http_digest_and_never_claims_legacy_osm(self):
        caps = self.install_providers()
        for mode in ("walk", "drive", "bike"):
            with self.subTest(mode=mode):
                payload = dict(self.body, mode=mode)
                status, response = self.query(payload, key="compare-map-" + mode)
                self.assertEqual(status, 200, response)
                route = response["route"]
                self.assertEqual(route["status"], "routed", route)
                self.assertNotEqual(route["provider"], "atlas")
                self.assertNotIn("geometry", route)
                self.assertGreaterEqual(len(route["roadGeometry"]), 2)
                self.assertEqual(response["routeDigest"], fingerprint(route))
                self.assertEqual(response["digest"], self.packet["digest"])
                calls = len(caps.sends)
                self.assertEqual(self.query(payload, key="compare-map-" + mode)[1], response)
                self.assertEqual(len(caps.sends), calls)
        self.assertEqual(self.request("GET", self.path + "/result")[1], self.packet)

    def test_endpoint_prefers_dedicated_taxi_and_reuses_transit_until_scope_changes(self):
        caps = self.install_providers()
        caps.responses["baidu_map", "transit"] = providers.baidu(providers.taxi())
        caps.responses["baidu_map", "transit"]["result"]["routes"][0]["price"] = "3.05"
        cab = dict(self.body, mode="taxi")
        status, answer = self.query(cab, "published-cab")
        self.assertEqual(status, 200, answer)
        route = answer["route"]
        self.assertEqual((route["evidence"], route["durationSeconds"], route["geometry"]),
                         ("taxi_estimate", 181, []))
        self.assertNotIn("roadGeometry", route)
        self.assertEqual(answer["routeDigest"], fingerprint(route))
        self.assertEqual(route["taxiEstimate"]["fares"][0]["minor"], 1200)
        self.assertNotIn("transitFare", route)
        status, reply = self.query(dict(self.body, mode="transit"))
        self.assertEqual(status, 200, reply)
        transit = reply["route"]
        self.assertEqual((transit["mode"], transit["durationSeconds"]), ("transit", 400))
        self.assertEqual(transit["transitFare"], dict(currency="CNY", minor=305))
        self.assertEqual(reply["routeDigest"], fingerprint(transit))
        self.assertNotIn("roadGeometry", transit)
        self.assertTrue(transit["segments"])
        self.assertEqual(caps.sends, [("baidu_map", "transit")])
        caps.policy["providers"]["baidu_map"] = ["transit"]
        self.assertEqual(self.query(cab, "published-cab")[0], 409)
        next_cab = self.query(cab)[1]["route"]
        self.assertEqual(next_cab["basedOn"], "drive")
        self.assertNotIn("taxiEstimate", next_cab)
        self.assertEqual(caps.sends, [("baidu_map", "transit"), ("amap", "drive")])

    def test_endpoint_keeps_independent_fare_across_drive_and_taxi(self):
        caps = self.install_providers()
        caps.responses["baidu_map", "transit"] = providers.baidu(providers.taxi(duration=None), transit=False)
        caps.responses["amap", "drive"] = providers.primary("amap", *caps.pair, taxi_cost="14.70")
        result = self.query(dict(self.body, mode="taxi"))[1]["route"]
        self.assertEqual((result["mode"], result["provider"], result["basedOn"]), ("taxi", "amap", "drive"))
        self.assertNotIn("geometry", result)
        self.assertGreaterEqual(len(result["roadGeometry"]), 2)
        fare = result["taxiEstimate"]
        self.assertEqual((fare["provider"], fare["fares"][0]["minor"]), ("baidu_map", 1200))
        self.assertIn("checkedAt", fare)
        self.assertLessEqual(result["validUntil"], fare["validUntil"])
        drive = self.query(dict(self.body, mode="drive"))[1]["route"]
        self.assertEqual(drive["taxiEstimate"]["fares"][0]["minor"], 1470)
        self.assertEqual(caps.sends, [("baidu_map", "transit"), ("amap", "drive")])

    def test_budget_and_unavailable_transit(self):
        self.roads.cap = Limit(job=1)
        self.assertEqual(self.query()[0], 200)
        _, answer = self.query(dict(self.body, mode="bike", refresh=True))
        self.assertEqual(answer["route"]["code"], "budget")
        _, transit = self.query(dict(self.body, mode="transit"))
        self.assertNotEqual(transit["route"]["status"], "routed")
        self.assertNotIn("distanceM", transit["route"])
        self.assertEqual(len(self.roads.records), 1)

    def test_access_control_survives_cache_and_late_replies(self):
        self.assertEqual(self.query(key="original-call")[0], 200)
        with self.store.db(True) as db:
            db.execute("UPDATE plans SET state='paused' WHERE id=?", (self.id,))
        self.assertEqual(self.query(key="original-call")[0], 409)
        with self.store.db(True) as db:
            db.execute("UPDATE plans SET state='completed',updated=? WHERE id=?",
                       (self.store.clock()-RETENTION-1, self.id))
        self.assertEqual(self.query()[0], 409)
        self.make(key="other-receipt")
        self.roads.before = lambda: self.request("POST", "/revoke", {})
        self.assertEqual(self.query(dict(self.body, mode="bike"))[0], 409)
        self.assertEqual(self.query()[0], 403)
        with self.store.db() as db:
            self.assertFalse(db.execute("SELECT 1 FROM tools").fetchone())
            self.assertFalse(db.execute("SELECT 1 FROM commands").fetchone())

    def test_twenty_simultaneous_refreshes_share_one_charge(self):
        self.roads.before = lambda: time.sleep(.2)
        start = threading.Barrier(20)
        def compare(i):
            start.wait(timeout=5)
            request = dict(self.body, refresh=True)
            if i % 2:
                request = dict(reversed(list(request.items())))
            return self.query(request, key=f"same-trip-{i:04d}")
        with ThreadPoolExecutor(max_workers=20) as crew:
            replies = list(crew.map(compare, range(20)))
        self.assertEqual([r[0] for r in replies], [200]*20)
        self.assertEqual(len(self.roads.records), 1)
        self.assertEqual(len(set(r[1]["routeDigest"] for r in replies)), 1)
        self.assertFalse(self.api.service.comparisons.lanes)
        with self.store.db() as db:
            self.assertEqual(db.execute("SELECT count(*) FROM commands").fetchone()[0], 20)
            self.assertEqual(db.execute("SELECT count(*) FROM dispatch").fetchone()[0], 1)

    def test_slow_refresh_never_blocks_owner_controls_or_crosses_sessions(self):
        entered, release = threading.Event(), threading.Event()
        self.api.service.comparisons.wait = .05
        def slow():
            entered.set()
            release.wait(6)
        self.roads.before = slow
        with ThreadPoolExecutor(max_workers=1) as crew:
            first = crew.submit(self.query)
            try:
                self.assertTrue(entered.wait(4))
                self.assertEqual(self.query()[0], 429)
                self.assertEqual(self.request("GET", self.path+"/result")[1], self.packet)
                foreign = {"X-Client-Token": secrets.token_hex(32)}
                token = self.request("POST", "/enroll", {}, **foreign)[1]["accessToken"]
                self.assertEqual(self.query(**{**foreign, "X-Travel-Authorization": token})[0], 404)
                self.assertEqual(self.request("POST", "/revoke", {})[0], 200)
            finally:
                release.set()
            self.assertEqual(first.result(timeout=5)[0], 409)
        self.assertFalse(self.api.service.comparisons.lanes)
        self.assertEqual(len(self.roads.records), 1)

    def test_only_identical_keys_share_a_lane_and_new_work_has_a_hard_cap(self):
        queue = self.api.service.comparisons
        queue.wait = 0
        with queue.slot("a", self.id, self.body) as first:
            self.assertFalse(first)
            for different in (dict(self.body, mode="taxi"), dict(self.body, refresh=True),
                              dict(self.body, digest="e"*64), dict(self.body, departureAt=None)):
                with queue.slot("a", self.id, different) as waiting:
                    self.assertFalse(waiting)
            with queue.slot("b", self.id, self.body), queue.slot("a", "other", self.body):
                self.assertEqual(self.query()[0], 429)
                self.assertEqual(self.request("GET", self.path+"/result")[0], 200)
        self.assertFalse(queue.lanes)
        self.assertFalse(self.roads.records)

    def test_mobility_constraint_is_preserved(self):
        self.make(payload=dict(fixture(), question="全程只能乘电梯，请避开楼梯"), key="step-free-1")
        self.assertTrue(self.query()[1]["route"]["avoidSteps"])
        self.assertTrue(self.roads.records[0][-1])
