"""Independent leg groups, bounded re-checks and resumable model context."""
import json
import unittest

from travel import design, research
from travel.store import Problem


def leg(a, b, mode="walk", departure="2027-03-16 10:00"):
    return dict(city="佛山", destinationCity="佛山", origin=a, destination=b, mode=mode, departure=departure)


def request(edges):
    return dict(type="function_call", call_id="first", name="route",
                arguments=json.dumps(dict(legs=edges), ensure_ascii=False))


class Groups(unittest.TestCase):
    def test_one_response_can_request_a_round_trip_and_three_connections(self):
        payload = dict(search=True, routes=True, question="顺德两天", date="2027-03-16")
        req = design.make_request(payload, dict(capabilities={"maps": True}), "compose")
        product = next(t for t in req["tools"] if t.get("name") == "route")
        self.assertEqual(product["parameters"]["required"], ["legs", "refs"])
        self.assertEqual(product["parameters"]["properties"]["legs"]["maxItems"], 5)
        self.assertNotIn("legs", design.EXPANDED_ROUTE["parameters"]["properties"])
        edges = [leg("酒店", "村委会", "transit"), leg("村委会", "酒店", "transit", "2027-03-16 13:00"),
                 leg("村委会", "明远桥"), leg("明远桥", "进士牌坊"), leg("进士牌坊", "村委会")]
        batch = {}
        original = request(edges)
        children = research.expand_routes(batch, [original], True)
        self.assertEqual(len(set(v["call_id"] for v in children)), 5)
        self.assertEqual(research.expand_routes({}, [original], True), children)
        self.assertEqual(research.expand_routes({}, [original], False), [original])
        ctx = dict(batch=batch)
        for n, c in enumerate(children):
            self.assertEqual(design.check_call(c, {"maps": True}), edges[n])
            self.assertFalse(ctx.get("history"))
            research.append_answer(ctx, c, dict(status="routed", distanceM=n+301))
            ctx = json.loads(json.dumps(ctx))  # Restart even between adjacent elements.
        self.assertEqual(len(ctx["history"]), 2)
        self.assertEqual(ctx["history"][0], original)
        answer = ctx["history"][1]
        self.assertEqual(answer["call_id"], original["call_id"])
        self.assertEqual([r["distanceM"] for r in json.loads(answer["output"])["legs"]], list(range(301, 306)))

    def test_a_bad_leg_cannot_inject_an_unrelated_operation_or_suppress_a_neighbor(self):
        one = leg("村委会", "明远桥")
        for values in [[], [one]*6]:
            out = research.expand_routes({}, [request(values)], True)
            self.assertEqual(len(out), 1)
            with self.assertRaises(Problem):
                design.check_call(out[0], {"maps": True})
        a, b, c = research.expand_routes({}, [request([one, {"name": "rail"}, dict(one, destination="进士牌坊")])], True)
        self.assertEqual(design.check_call(a, {"maps": True}), one)
        self.assertEqual(b["name"], "route")
        with self.assertRaises(Problem):
            design.check_call(b, {"maps": True})
        self.assertEqual(design.check_call(c, {"maps": True})["destination"], "进士牌坊")

    def test_empty_queries_are_tracked_even_when_a_different_topic_succeeds(self):
        key = research.gap_key
        a = key("route", leg("东门", "酒店"))
        self.assertEqual(a, key("route", leg("东 门", "酒店", departure="2027-03-16 11:05")))
        self.assertNotEqual(a, key("route", leg("酒店", "东门")))
        self.assertNotEqual(key("route", leg("东门", "酒店", "transit")),
                            key("route", leg("东门", "酒店", "transit", departure="2027-03-16 11:05")))
        ctx = {}
        for i in range(2):
            ctx["batch"] = {"progress": {"map": True}}
            self.assertFalse(research.progress(ctx, "map", a, {"status": "missing", "unresolved": ["东门"]}, True))
            self.assertTrue(research.progress(ctx, "map", str(i), {"status": "matched"}, True))
            self.assertFalse(research.record_batch(ctx))
            self.assertEqual(research.exhausted(ctx, a), i == 1)
        self.assertFalse(research.exhausted(ctx, key("route", leg("南门", "酒店"))))

    def test_disjoint_empty_places_do_not_deactivate_routes(self):
        ctx = {}
        for name in ("广州", "佛山", "苏州"):
            ctx["batch"] = {"progress": {"map": False}}
            research.progress(ctx, "map", name, {"status": "missing"}, True)
            self.assertFalse(research.record_batch(ctx))
        research.progress(ctx, "map", "苏州", {"status": "missing"}, False)
        self.assertEqual(research.record_batch(ctx), {"map"})
