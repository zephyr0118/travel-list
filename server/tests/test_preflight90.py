"""Bounded checks while the client is absent, using an ephemeral account."""
from datetime import datetime, timedelta, timezone
import secrets
import unittest
from unittest.mock import patch

import test_api
import test_segment
from travel import preflight
from travel.store import RETENTION
from test_workflow import fixture


class Preflight(unittest.TestCase):
    request = test_api.HTTP.request
    tearDown = test_api.HTTP.tearDown
    make = test_segment.Segment.make

    def setUp(self):
        test_api.HTTP.setUp(self)
        self.atlas = self.api.service.atlas = test_segment.Roads()
        self.now = datetime.fromisoformat("2030-07-07T08:00:00+08:00")
        self.store.clock = lambda: int(self.now.timestamp())
        agenda = test_segment.example()
        day = agenda["days"][0]
        day["city"] = "南京"
        day["items"][1].update(service="G123", boarding="南京南站", dropoff="上海站")
        self.make(data=agenda)
        self.grant = secrets.token_hex(16)
        self.worker = preflight.Worker(self.store, self.atlas)
        self.calls = []

    def change(self, action="start", key=None, **kw):
        body = dict(version=1, digest=self.body["digest"], grant=self.grant, action=action)
        return self.request("POST", self.path+"/preflight", dict(body, **kw),
                            **{"Idempotency-Key": key or secrets.token_hex(12)})

    def read(self):
        return self.request("GET", self.path+"/preflight")[1]

    def lookup(self, tools, packet, payload, task):
        self.calls.append(task["kind"])
        return dict(message="测试高温", level=2, checkedAt=self.store.clock(), validUntil=self.store.clock()+3600)

    def test_delayed_destination_clock_restart_and_same_receipt(self):
        self.assertEqual(self.read()["state"], "off")
        self.now -= timedelta(seconds=1)
        status, first = self.change(key="same-hand-off")
        self.assertEqual(status, 200)
        self.assertEqual(first["state"], "active")
        self.assertFalse(self.worker.step())
        self.assertEqual(first, self.change(key="same-hand-off")[1])
        self.assertEqual(first, self.change()[1])
        self.now += timedelta(seconds=1)
        with patch.object(preflight, "lookup", self.lookup):
            self.assertTrue(self.worker.step())
            self.worker = preflight.Worker(self.store, self.atlas)
            while self.worker.step():
                self.assertLess(len(self.calls), 8)
            self.assertEqual(self.calls.count("weather"), 1)
            self.assertEqual(self.calls.count("rail"), 1)
            result = self.read()
            self.assertTrue(result["facts"])
            self.assertEqual(len(result["facts"]), len(self.calls))
            self.assertNotIn("boarding", str(result))
            self.assertEqual(self.request("GET", self.path+"/result")[1]["plan"],self.packet["plan"])
            with self.store.db() as db:
                self.assertNotIn("测试高温".encode(), db.execute("SELECT work FROM preflight").fetchone()[0])
                self.assertEqual(db.execute("SELECT count(*) FROM turns").fetchone()[0], 0)

    def test_pause_late_result_and_irrevocable_stop(self):
        self.change()
        self.assertEqual(self.change("pause")[1]["state"], "paused")
        self.assertFalse(self.worker.step())
        self.assertEqual(self.change("resume")[1]["state"], "active")
        def withdraw(*args):
            self.assertEqual(self.change("stop")[1]["state"], "off")
            return self.lookup(*args)
        with patch.object(preflight, "lookup", withdraw):
            self.assertTrue(self.worker.step())
        self.assertEqual(self.read()["facts"], [])
        self.assertFalse(self.worker.step())
        self.assertEqual(self.change()[0], 409)
        self.grant = secrets.token_hex(16)
        self.assertEqual(self.change()[0], 200)
        self.assertEqual(self.request("DELETE", self.path)[0], 200)
        with self.store.db() as db:
            self.assertEqual(db.execute("SELECT count(*) FROM preflight").fetchone()[0], 0)

    def test_resume_after_claim_does_not_wait_for_a_dead_lease_or_repeat_spend(self):
        self.change()
        claimed = self.worker.claim()
        self.assertIsNotNone(claimed)
        self.assertEqual(self.change("pause")[1]["state"],"paused")
        resumed = self.change("resume")[1]
        self.assertLessEqual(resumed["next"],self.store.clock())
        with patch.object(preflight, "lookup", self.lookup):
            self.assertTrue(self.worker.step())
            self.assertEqual(self.calls,[])
            self.assertEqual(self.read()["facts"][0]["level"],0)
            self.assertTrue(self.worker.step())
            self.assertEqual(len(self.calls),1)
        self.assertEqual(self.read()["pending"],resumed["pending"]-2)

    def test_order_and_permission_guards(self):
        self.assertEqual(self.change(city="南京")[0], 400)
        self.assertEqual(self.change(digest="a"*64)[0], 409)
        self.assertEqual(self.change(version=True)[0], 400)
        self.assertEqual(self.change("stop")[0], 200)
        self.assertEqual(self.change()[0], 409)
        self.grant = secrets.token_hex(16)
        self.assertEqual(self.change()[0], 200)
        with self.store.db(True) as db:
            db.execute("UPDATE plans SET version=version+1 WHERE id=?", (self.id,))
        self.assertFalse(self.worker.step())
        self.assertEqual(self.read()["state"], "off")
        self.make(payload=dict(fixture(), search=False, routes=False), key="disabled-case")
        self.assertEqual(self.change()[0], 409)
        self.now += timedelta(seconds=RETENTION+1)
        self.assertEqual(self.change()[0], 409)

    def test_interrupted_or_failed_sources_never_restart_the_plan(self):
        self.change()
        work = self.worker.claim()
        self.assertIsNotNone(work)
        self.now += timedelta(minutes=5)
        with patch.object(preflight, "lookup", side_effect=RuntimeError("raw secret")):
            for _ in range(10):
                if not self.worker.step():
                    break
        result = self.read()
        self.assertNotIn("raw secret", str(result))
        self.assertTrue(result["facts"])
        self.assertTrue(all(r["level"] == 0 for r in result["facts"]))
        self.assertEqual(self.request("GET", self.path)[1]["status"], "completed")

    def test_no_zone_guess_and_no_out_of_retention_scheduling(self):
        day = self.packet["plan"]["days"][0]
        day["date"] = "2030-07-22"
        self.make(data=self.packet["plan"], key="too-far-away")
        self.assertEqual(self.change()[0], 422)
        day.update(date="2030-07-07", timezoneId="Pacific/Honolulu")
        for row in day["items"]:
            row.update(dateShift=1)
        stamp = self.store.clock()
        jobs = preflight.schedule(self.packet, fixture(), stamp, stamp+RETENTION)
        self.assertGreater(min(t["due"] for t in jobs), stamp)
        self.assertEqual(datetime.fromtimestamp(min(t["due"] for t in jobs), timezone.utc).hour, 18)

    def test_late_weather_and_changed_rail_are_scoped(self):
        from types import SimpleNamespace
        tools = SimpleNamespace(clock=self.store.clock, active=lambda *a: True, broker=None, alive=lambda:True)
        rail = dict(trains=[dict(train="G123", origin="南京南",destination="上海",departure="2030-07-08T15:20")],
                    checked=self.store.clock(),source="12306",url="https://www.12306.cn/index/")
        jobs = preflight.schedule(self.packet,fixture(),self.store.clock(),self.store.clock()+RETENTION)
        task=next(t for t in jobs if t["kind"]=="rail")
        with patch("travel.mcp.rail", return_value=rail):
            finding = preflight.lookup(tools, self.packet, fixture(), task)
            self.assertEqual(finding["level"], 2)
            self.assertIn("15:20", finding["message"])
            rail["trains"][0].update(origin="南京")
            self.assertEqual(preflight.lookup(tools, self.packet, fixture(), task)["level"], 0)
        forecast = dict(city="南京", location="南京",zone="Asia/Shanghai",source="和风天气",attributions=["和风天气"],
                        checkedAt=self.store.clock()-60,validUntil=self.store.clock()+60,
                        days=[dict(date="2030-07-08",lowC=21,highC=36)])
        task=next(t for t in jobs if t["kind"]=="weather")
        self.packet["weather"]=[forecast]
        with patch("travel.advisories.forecast", return_value={}) as query:
            self.assertEqual(preflight.lookup(tools, self.packet, fixture(), task)["level"], 2)
            query.assert_not_called()
            self.now += timedelta(minutes=2)
            self.assertEqual(preflight.lookup(tools, self.packet, fixture(), task)["level"], 0)
            query.assert_called_once()

    def test_forecast_is_checked_at_response_time_and_keeps_local_attribution(self):
        from types import SimpleNamespace
        tools = SimpleNamespace(clock=self.store.clock)
        task = dict(city="佛山市",day="2030-07-08",zone="Asia/Shanghai")
        def after_a_roundtrip(*args, **kwargs):
            self.now += timedelta(seconds=2)
            return dict(city="佛山市",location="佛山市",zone=task["zone"],source="和风天气",attributions=["和风天气"],
                checkedAt=self.store.clock(),validUntil=self.store.clock()+3600,
                days=[dict(date=task["day"],lowC=22,highC=28,day="大雨")])
        with patch("travel.advisories.forecast",side_effect=after_a_roundtrip) as query:
            forecast=preflight.weather(tools,self.packet,task)
            self.assertEqual(forecast["level"],2)
            self.assertIn("大雨",forecast["message"])
            self.assertEqual(forecast["attributions"],["和风天气"])
            query.assert_called_once()

    def test_original_anchors_and_ledger_survive_an_actual_local_route_lookup(self):
        self.now = datetime.fromisoformat("2030-07-08T13:30:00+08:00")
        self.change()
        for _ in range(8):
            if not self.worker.step():
                break
        self.assertEqual(self.atlas.records,[("南门","北门","walk",False)])
        found, = [f for f in self.read()["facts"] if f["kind"]=="route"]
        self.assertEqual(found["level"],2)
        self.assertIn("还差约 3 分钟",found["message"])
        route = found["receipt"]["route"]
        self.assertEqual(found["receipt"]["id"], self.id)
        self.assertEqual(found["receipt"]["digest"], self.packet["digest"])
        self.assertEqual(found["receipt"]["version"], self.packet["version"])
        self.assertEqual(found["receipt"]["routeDigest"], preflight.fingerprint(route))
        self.assertEqual(route["previousId"], self.packet["plan"]["days"][0]["items"][0]["id"])
        self.assertEqual(route["nextId"], found["row"])
        self.assertEqual(route["status"], "routed")
        self.assertEqual(route["shortByMinutes"], 3)
        self.assertEqual(self.read()["state"],"done")
        self.assertEqual(self.change()[1]["state"],"done")
        self.assertFalse(self.worker.step())
