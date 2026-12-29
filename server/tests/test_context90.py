"""Offline checks for public progress and the model-only receipt projection."""
from copy import deepcopy
from datetime import datetime, timedelta
import json
from types import SimpleNamespace
from unittest import TestCase

from travel import design, research, workflow
from travel.store import encode


def train_board():
    trains = []
    for n in range(5):
        leaves = datetime(2026, 12, 30, 8 + n)
        arrives = leaves + timedelta(minutes=18 + n)
        trains.append(dict(train=f"C10{n}", origin="广州南", destination="顺德",
                           departure=leaves.isoformat(timespec="minutes"),
                           arrival=arrives.isoformat(timespec="minutes"), minutes=18+n,
                           samplePrices=[dict(seat="二等座", yuan=12.5, unavailableAtCheck=n == 1)]))
    return dict(status="matched", trains=trains, matching=15, partial=True,
                checkedAt=101, validUntil=281, zone="Asia/Shanghai",
                source="中国铁路12306 · 查询参考", url="https://www.12306.cn/index/",
                hint="部分直达车次。不可当作购票、库存或末班保证。")


def pair(op, name, args, result):
    return [dict(type="function_call", name=op, call_id=name, arguments=design.as_text(args)),
            dict(type="function_call_output", call_id=name, output=design.as_text(result))]


def leg(a, b, start="2026-12-31 16:20"):
    args = dict(city="佛山", destinationCity="广州", origin=a, destination=b,
                departure=start, mode="transit")
    result = dict(status="routed", origin=a, destination=b, mode="transit",
                  distanceM=25000, durationMinutes=55, walkingDistanceM=857,
                  durationEstimated=True, transfers=1, timeBasis="query_time",
                  evidence="transit_reference", source="测试地图", checkedAt=123, validUntil=450,
                  hint="查询时的换乘参考，含步行。出发当日请复核班次和站口。",
                  segments=[dict(mode="metro", line="地铁7号线", boarding="北滘公园", alighting="广州南站")])
    return args, result


def routes(name, *legs):
    return pair("route", name, dict(legs=[a for a, _ in legs]), dict(legs=[b for _, b in legs]))


def compose(history):
    return design.make_request(dict(question="顺德两日，需赶固定高铁", date="2026-12-29",
                                    routes=True, search=True),
                               dict(capabilities=dict(maps=True, rail=True), history=history), "compose")


class ReceiptHistory(TestCase):
    def test_web_and_map_research_preserves_optional_tools_and_permissions(self):
        payload = dict(question="顺德两日，需赶高铁", date="2026-12-29", routes=True, search=True)
        def request(payload, **ctx):
            return design.make_request(payload, ctx, "compose")
        caps = dict(maps=True, notice=True, weather=True)
        spec = request(payload, capabilities=caps)
        self.assertIn(design.WEB_ROUTE_RESEARCH, spec["instructions"])
        self.assertIn("可随时补查", spec["instructions"])
        self.assertIn(design.WEB_NOTES, spec["instructions"])
        self.assertEqual([t.get("name", t["type"]) for t in spec["tools"]],
                         ["web_search", "place", "route", "inside", "weather", "notice"])
        self.assertEqual(spec["tools"][0]["search_context_size"], "low")
        self.assertEqual(spec["include"], ["web_search_call.action.sources"])
        for flags, ctx in [({"routes": False}, {}), ({"search": False}, {}),
                           ({}, {"repeats": {"map": 2}}), ({}, {"capabilities": {}})]:
            other = request(dict(payload, **flags), **dict({"capabilities": caps}, **ctx))
            self.assertNotIn(design.WEB_ROUTE_RESEARCH, other["instructions"])
            self.assertNotIn("prompt_cache_retention", other)

    def test_train_samples_keep_every_price_warning_and_metadata(self):
        board = train_board()
        history = pair("rail", "a", dict(origin="广州南站", destination="顺德站",
                                        day="2026-12-30", after=""), board)
        before = deepcopy(history)
        model = compose(history)["input"][1:]
        self.assertLess(len(encode(model)), len(encode(history)))
        value = json.loads(model[1]["output"])
        table = value["trains"]
        value["trains"] = [dict(zip(table["fields"], row)) for row in table["rows"]]
        self.assertEqual(value, board)
        self.assertEqual(history, before)

    def test_partial_repeat_retains_first_full_receipt_and_stable_prefix(self):
        outward = leg("逢简村委会", "广州南站")
        inbound = leg("大良钟楼站", "广州南站")
        missing = (outward[0], dict(status="missing", reason="入口待核"))
        first = routes("a", outward, inbound)
        history = first + routes("b", missing, inbound) + routes("c", inbound)
        saved = deepcopy(history)
        spec, prefix = compose(history), compose(first)
        self.assertEqual(spec["input"][:3], prefix["input"])
        for field in ("model", "instructions", "tools", "reasoning"):
            self.assertEqual(spec[field], prefix[field])
        self.assertNotIn("prompt_cache_retention", spec)
        self.assertEqual(history, saved)
        self.assertLess(len(encode(spec["input"][1:])), len(encode(history)))
        source = json.loads(spec["input"][2]["output"])
        for index, (_, row) in enumerate((outward, inbound)):
            self.assertEqual(dict(source["allLegs"], **source["legs"][index]), row)
        self.assertEqual(json.loads(spec["input"][4]["output"])["legs"][0], missing[1])
        for output in spec["input"][4], spec["input"][6]:
            link = json.loads(output["output"])["legs"][-1]
            self.assertEqual((link["sameAs"], link["leg"]), ("a", 2))

    def test_never_merge_changed_endpoint_date_mode_status_or_provenance(self):
        args, result = leg("清晖园南门", "广州南站")
        first = routes("a", (args, result))
        for changes in (dict(origin="清晖园西门"), dict(destinationCity="佛山"), dict(mode="taxi"),
                        dict(departure="2027-01-01 16:20"), dict(departure="2026-12-31 16:25")):
            history = first + routes("b", (dict(args, **changes), result))
            self.assertEqual(compose(history)["input"][-1], history[-1])
        for changes in (dict(status="expired"), dict(checkedAt=124), dict(validUntil=470),
                        dict(segments=[]), dict(source="变更"), dict(durationMinutes=61)):
            history = first + routes("b", (args, dict(result, **changes)))
            self.assertEqual(compose(history)["input"][-1], history[-1])

    def test_legacy_and_unpaired_history_never_becomes_a_reference(self):
        edge = leg("大良钟楼站", "广州南站")
        call, answer = routes("a", edge)
        for prefix in ([answer], [call, dict(answer, call_id="wrong")], [dict(call, name="rail"), answer],
                       [dict(call, arguments="bad"), answer], [call, dict(answer, output="bad")]):
            history = prefix + routes("b", edge)
            self.assertEqual(compose(history)["input"][-1], history[-1])

    def test_legacy_private_stream_items_are_not_replayed(self):
        history = [{"type": "reasoning", "summary": "private trace"},
                   {"role": "assistant", "phase": "commentary", "content": "private commentary"},
                   {"type": "web_search_call", "action": {"query": "private query"}},
                   {"role": "assistant", "content": "12月31日进站条件待核"}]
        items = compose(history)["input"]
        self.assertEqual(items[1:], history[-1:])

    def test_hidden_call_cannot_supply_a_reference_or_an_orphan_output(self):
        edge = leg("大良钟楼站", "广州南站")
        hidden = routes("hidden", edge)
        hidden[0]["channel"] = "analysis"
        visible = routes("visible", edge)
        self.assertEqual(compose(hidden + visible)["input"][1:], visible)


class PublicProgress(TestCase):
    def test_workflow_only_publishes_new_verified_receipts(self):
        jobs = [
            ("rail", dict(origin="广州南站", destination="顺德站", day="2026-12-30", after=""),
             train_board(), "18 分钟"),
            ("notice", dict(name="清晖园", city="佛山", subject="开放预约", day="2026-12-31"),
             dict(status="matched", subject="开放预约", documents=[
                 dict(url="https://museum.example/open", reviewed=True, excerpt="需核对预约范围")]),
             "开放预约"),
            ("inside", dict(name="清晖园", city="佛山", minutes=90),
             dict(status="routed", nodes=["门或闸口", "九狮山", "门或闸口"], distanceM=156), "九狮山")]
        ctx = dict(phase="compose", capabilities=dict(rail=True, notice=True))
        row = dict(id="fixture", version=1, owner="test", context=ctx, result=None,
                   payload=dict(routes=True, search=True, question="顺德两日"))
        step = workflow.Step(SimpleNamespace(open=lambda x: x), None, row, "lease")
        events = []
        step.save = lambda kind, label: events.append((kind, label))
        receipts, calls = {}, []
        for op, args, answer, _ in jobs:
            for suffix in ("new", "repeat", "cached", "suggested"):
                cid = op + suffix
                data = dict(answer, status="suggested") if suffix == "suggested" else answer
                receipts[cid] = (data, suffix != "cached")
                calls.append(pair(op, cid, args, data)[0])
        step.cached = lambda op, cid, args, producer: receipts[cid]
        step.begin_tools(dict(calls=calls, text=""))
        while ctx["pending"]:
            step.tool()
        findings = [message for kind, message in events if kind == "finding"]
        self.assertEqual(len(findings), len(jobs))
        for message, (_, _, _, expected) in zip(findings, jobs):
            self.assertIn(expected, message)

    def test_rail_progress_uses_actual_candidate_without_claiming_a_booking(self):
        board = train_board()
        finding = research.finding("rail", board)
        for part in ("候选", "12月30日", "广州南", "顺德", "18 分钟", "余票"):
            self.assertIn(part, finding)
        self.assertNotIn("已购", finding)
        self.assertNotIn("末班", finding)
        self.assertIsNone(research.finding("rail", dict(board, status="unavailable")))
        for changes in (dict(origin="订单号13900000000"), dict(minutes=3),
                        dict(departure="隐私"), dict(minutes=True)):
            bad = dict(board, trains=[dict(board["trains"][0], **changes)])
            self.assertNotIn("13900000000", research.finding("rail", bad) or "")
            self.assertNotIn("分钟", research.finding("rail", bad) or "")

    def test_reference_progress_never_turns_third_party_excerpt_into_a_fact(self):
        data = dict(status="matched", subject="开放预约", documents=[
            dict(url="https://museum.example/open", reviewed=True, excerpt="保证全年开放")])
        finding = research.finding("notice", data)
        self.assertIn("开放预约", finding)
        self.assertIn("待核", finding)
        self.assertNotIn("全年开放", finding)
        self.assertIsNone(research.finding("notice", dict(data, subject="隐私")))
        self.assertIsNone(research.finding("notice", dict(data, documents=[])))

    def test_only_routed_nodes_with_distance_can_announce_an_internal_walk(self):
        data = dict(status="routed", nodes=["碧溪草堂", "船厅", "六角亭"], distanceM=610)
        finding = research.finding("inside", data)
        self.assertIn("610 米", finding)
        self.assertIn("碧溪草堂", finding)
        self.assertNotIn("分钟", finding)
        for update in (dict(status="suggested"), dict(distanceM=None), dict(nodes=[]),
                       dict(nodes=["订单号13900000000", "船厅"])):
            self.assertIsNone(research.finding("inside", dict(data, **update)))

    def test_loop_with_unknown_gates_names_the_verified_sight_instead(self):
        route = dict(status="routed", nodes=["门或闸口", "九狮山", "门或闸口"], distanceM=156)
        finding = research.finding("inside", route)
        self.assertIn("九狮山", finding)
        self.assertNotIn("门或闸口", finding)
        self.assertIsNone(research.finding("inside", dict(route, nodes=["入口", "出口"])))
