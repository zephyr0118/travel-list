"""Per-edge evidence through the persisted Broker. No network or credentials."""
from copy import deepcopy
from types import SimpleNamespace
from unittest.mock import Mock, patch

from travel import edge_audit, itinerary, plan
from travel.quota import Failure
from travel.store import encode, fingerprint

try:
    from . import test_routes80 as maps
except ImportError:
    import test_routes80 as maps


class EdgeEvidence(maps.Journey):
    def setUp(self):
        super().setUp()
        self.step = SimpleNamespace(version=1, tools=self.tools, ctx={})
        self.a, self.b = [dict(id=f"visit-{n}", title=f"演练地点{n}", type="SIGHTSEEING",
                               durationMinutes=25, point=maps.point(n), startTime=f"{n+10}:00")
                          for n in range(2)]
        self.day = dict(date="2031-06-07", dayIndex=1, items=[self.a, self.b])
        self.data = dict(days=[self.day], timezone="Asia/Shanghai")

    def lookup(self, memo=None, mode="walk"):
        window = itinerary.window(self.data, self.day, self.a, self.b, mode)
        producer = Mock(side_effect=lambda: self.route(mode, window=window))
        def resolve(signature, operation):
            self.assertEqual(signature, ["never expose this signature"])
            return deepcopy(memo) if memo else operation()
        route = edge_audit.lookup(self.step, self.day, self.a, self.b, mode,
                                  resolve, ["never expose this signature"], producer)
        self.assertEqual(producer.call_count, 0 if memo else 1)
        itinerary.identify(self.data, self.day, self.a, self.b, mode, route)
        route.update(plan.connection(self.data, self.day, self.a, self.b, route))
        self.b["route"] = route
        return route

    def report(self, revision=1):
        totals = self.tools.broker.report(revision)
        digest = fingerprint(self.data)
        result = dict(usage=dict(dispatch=deepcopy(totals)), version=revision, plan=self.data, digest=digest)
        # Cross an actual worker seal/open boundary and the final ctx.clear().
        ctx = self.store.open(self.store.seal(self.step.ctx))
        edge_audit.publish(result, ctx)
        dispatch = result["usage"]["dispatch"]
        self.assertEqual(fingerprint(self.data), digest)
        for field in totals:
            self.assertEqual(dispatch[field], totals[field])
        return dispatch

    def test_exact_dispatch_then_broker_cache_and_worker_memo_are_distinct(self):
        route = self.lookup()
        edge, = self.report()["edges"]
        self.assertTrue(edge["tool"])
        self.assertFalse(edge["memoized"])
        self.assertEqual(edge["legId"], route["legId"])
        self.assertEqual(route["durationMinutes"], 3)
        self.assertEqual(edge["attempts"], [
            dict(provider="amap", endpoint="walk", kind="request", outcome="ok", attempts=1, units=1)])
        self.assertEqual(edge["decisions"], [dict(provider="amap", endpoint="walk", outcome="sent", n=1)])
        self.step.ctx.clear()
        self.lookup()
        edge, = self.report()["edges"]
        self.assertFalse(edge["memoized"])
        self.assertEqual(edge["attempts"], [])
        self.assertEqual(edge["decisions"], [dict(provider="amap", endpoint="walk", outcome="hit", n=1)])
        self.step.ctx.clear()
        self.lookup(memo=route)
        edge, = self.report()["edges"]
        self.assertTrue(edge["memoized"])
        self.assertEqual((edge["attempts"], edge["decisions"]), ([], []))
        self.assertEqual(self.maps.sends, [("amap", "walk")])

    def test_fallback_contains_both_vendors_no_labels_or_coordinates(self):
        self.maps.responses["amap", "walk"] = Failure("invalid")
        route = self.lookup()
        self.assertEqual(route["provider"], "baidu_map")
        edge, = self.report()["edges"]
        self.assertEqual([(r["provider"], r["outcome"]) for r in edge["attempts"]],
                         [("amap", "invalid"), ("baidu_map", "ok")])
        for word in ["visit-", "演练地点", "never expose", "118.78", "2031-", "fixture", "owner"]:
            self.assertNotIn(word, encode(edge).decode())

    def test_non_route_and_invalid_endpoints_are_not_query_attempts(self):
        self.b.pop("point")
        self.b["route"] = itinerary.identify(self.data, self.day, self.a, self.b, "transit",
                                             dict(status="schematic", code="unresolved"))
        edge, = self.report()["edges"]
        self.assertFalse(edge["tool"])
        self.assertEqual(edge["attempts"], [])
        self.assertEqual(edge["mode"], "transit")
        self.b["route"]["legId"] = "leg_" + "f"*22
        self.assertNotIn("edges", self.report())

    def test_stale_time_gate_or_revision_never_reassigned(self):
        self.lookup()
        self.assertNotIn("edges", self.report(2))
        self.a["startTime"] = "10:01"
        self.assertNotIn("edges", self.report())
        self.a["startTime"] = "10:00"
        self.a["exitName"] = "另一扇门"
        self.a["exitPoint"] = maps.point(5)
        self.assertNotIn("edges", self.report())

    def test_busy_counter_means_unknown_and_never_changes_the_lookup(self):
        with patch.object(edge_audit, "_snapshot", return_value=None):
            route = self.lookup()
        self.assertEqual(route["status"], "routed")
        self.assertEqual(self.maps.sends, [("amap", "walk")])
        edge, = self.report()["edges"]
        self.assertTrue(edge["tool"])
        self.assertNotIn("attempts", edge)
        self.assertNotIn("decisions", edge)
        action = Mock(side_effect=TimeoutError("vendor"))
        with self.assertRaises(TimeoutError):
            edge_audit.lookup(self.step, self.day, self.a, self.b, "walk", lambda _, fn: fn(), [], action)
        action.assert_called_once_with()

    def test_untrusted_context_and_truncation_are_never_public(self):
        route = self.lookup()
        record = self.step.ctx["edgeAudit"]["rows"][route["legId"]]
        record["attempts"][0][0] = "private"
        self.assertNotIn("attempts", self.report()["edges"][0])
        with patch.object(edge_audit, "MAX_EVIDENCE", 1):
            report = self.report()
            self.assertTrue(report["edgesIncomplete"])
            self.assertEqual(report["edges"], [])
