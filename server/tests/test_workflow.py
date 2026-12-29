from concurrent.futures import ThreadPoolExecutor
import base64
import io
import json
from pathlib import Path
import sqlite3
import tempfile
import threading
import time
import unittest

from cryptography.fernet import Fernet
from travel.executor import Executor
from travel.design import make_request, choose, avoid_stairs
from travel.gateway import ASTRA, SOL, LITE, total_charge
from travel.gateway import assemble, usage, public_link
from travel.input import validate_request, selected_notes
from travel.plan import parse_reply, project, pool_moves
from travel.store import encode, fingerprint, Problem, Store, RETENTION
from travel.workflow import Planner, totals
from travel.service import serve_workers


def fixture():
    return {"question": "南京两日，不动预订", "sessionId": "mixed_trial", "date": "2026-12-27",
            "routes": True, "search": True}


def itinerary():
    return dict(tripName="江南", currency="CNY", timezone="Asia/Shanghai", startDate="2027-01-03", days=[
        dict(dayIndex=1, city="南京", items=[
            dict(title="朝天宫", startTime="09:00", durationMinutes=90, type="SIGHTSEEING"),
            dict(title="水西门", startTime="11:00", durationMinutes=45, type="FOOD", approach=15)]),
        dict(dayIndex=2, city="南京", items=[
            dict(title="南京博物院", startTime="09:00", durationMinutes=180, type="SIGHTSEEING")])])


def reply(body=None, *, text=None, calls=None):
    prose = "先到朝天宫，雨天留在室内。"
    if text is None:
        text = prose + "\n@@ALONG\n" + encode(body or itinerary()).decode()
    return dict(text=text, usage=dict(input=200, cached=120, output=10, reasoning=3, total=210),
                calls=calls or [], citations=[], searches=0, first=0.6)


def call(cid="call_1", op="place", args=None):
    return dict(name=op, arguments=json.dumps(args or {"name": "朝天宫", "city": "南京"}),
                call_id=cid, type="function_call")


class PlanningContract(unittest.TestCase):
    def test_charge_requires_consistent_explicit_currency_and_full_receipts(self):
        def row(amount, currency="CNY", **flags):
            return usage(dict(input_tokens=20, output_tokens=4, total_tokens=24,
                              charge=dict(currency=currency, amount=amount, **flags)))
        self.assertEqual(total_charge([row("0.10000"), row("0.2")]),
                         {"currency": "CNY", "amount": "0.30000"})
        self.assertEqual(row("0")["charge"]["amount"], "0")
        for incomplete in [row("4", "USD"), row(-1), row("0", estimated=True), row(True),
                           row("NaN"), row("4", "USD\n"), usage(None), {"total": 200}]:
            self.assertIsNone(total_charge([row("1"), incomplete]))
        self.assertIsNone(total_charge([]))
        self.assertIsNone(usage({"input_tokens": -1})["input"])
        self.assertIsNone(usage({"input_tokens": 4, "input_tokens_details":{"cached_tokens": 5}})["cached"])

    def test_each_tier_and_explicit_choice(self):
        self.assertEqual(choose(dict(fixture(),question="安排苏州半天")), (SOL, "medium"))
        self.assertEqual(choose(dict(fixture(),question="只做提取和排版")), (LITE, "low"))
        self.assertEqual(choose(dict(fixture(),question="赶末班轮渡")), (ASTRA, "high"))
        self.assertEqual(choose(dict(fixture(),question="无障碍换乘")), (ASTRA, "xhigh"))
        self.assertEqual(choose(dict(fixture(),model=SOL,question="无障碍换乘")), (SOL, "medium"))

    def test_trip_constraints_take_precedence_over_leisure_preferences(self):
        for q in ["扬州三天吃早茶，尽量走路", "比较两家分店的地铁接驳", "古城拍照机位"]:
            self.assertEqual(choose({"question":q}), (ASTRA, "medium"))
            self.assertEqual(choose({"question":q, "supplements":["改成赶末班车"]}), (ASTRA, "high"))
        for q in ["已订酒店，周围吃什么", "跨城高铁", "福建五天", "广州延误一小时", "地铁末班"]:
            self.assertEqual(choose({"question":q}), (ASTRA, "high"))
        self.assertEqual(choose({"question":"逛园林", "model":ASTRA}), (ASTRA, "high"))
        self.assertEqual(choose({"question":"逛园林", "model":ASTRA}, "extract"), (LITE, "low"))
        online = make_request(dict(fixture(),search=True), {}, "compose")
        local = make_request(dict(fixture(),search=False), {}, "compose")
        self.assertIn("已有充分依据", online["instructions"])
        self.assertNotIn("已有充分依据", local["instructions"])
        self.assertFalse(any(t["type"]=="web_search" for t in local.get("tools", [])))
        self.assertEqual(online["instructions"], make_request(dict(fixture(),search=True,
            question="另一个城市，换一天"), {}, "compose")["instructions"])

    def test_revision_sends_changed_days_only(self):
        baseline = itinerary()
        for d in baseline["days"]:
            for index, item in enumerate(d["items"]):
                item["id"] = f'{d["dayIndex"]}-{index}'
        request = make_request(dict(fixture(), base=baseline, intent="revise"), {}, "compose")
        self.assertNotIn("dayIndex 从 1 连续", request["instructions"])
        self.assertIn("原 dayIndex", request["instructions"])
        change = {"days":[dict(dayIndex=2, items=[
            dict(baseline["days"][1]["items"][0], startTime="10:00")])]}
        res, warnings, _ = project(change, baseline)
        self.assertFalse(warnings)
        self.assertEqual([s["id"] for d in res["days"] for s in d["items"]], ["1-0","1-1","2-0"])
        self.assertEqual(res["days"][1]["items"][0]["startTime"], "10:00")
        self.assertEqual(res["days"][0]["items"][0]["startTime"], "09:00")
        self.assertEqual(baseline["days"][1]["items"][0]["startTime"], "09:00")

    def test_avoid_stairs_uses_supplements_and_understands_step_free_travel(self):
        for condition in ("同行需要无台阶路线", "不能爬楼梯", "只坐电梯", "輪椅", "無臺階", "step-free", "avoid stairs"):
            payload = dict(question="车站到美术馆", supplements=[condition, "想吃甜品"])
            self.assertTrue(avoid_stairs(payload), condition)
            self.assertEqual(choose(payload), (ASTRA, "xhigh"))
        self.assertFalse(avoid_stairs(dict(question="不需要换乘，想看雕花楼梯")))
        self.assertFalse(avoid_stairs(dict(question="坐轮椅", supplements=["取消避台阶要求"])))
        self.assertTrue(avoid_stairs(dict(question="坐轮椅", supplements=["不允许走楼梯"])))


class LocalAtlas:
    def __init__(self):
        self.visits = []

    def place(self, title, city="", **kwargs):
        self.visits.append(title)
        return dict(status="matched", point=dict(name=title, id="a"+title, crs="WGS84",
                    confidence="high", lat=32.113, lon=118.45, city=city, source="测试"))

    def photos(self, point, limit=3):
        return {"photos": [{"url": "https://images.example.org/park.jpg"}]}

    def route(self, a, b, mode, **kw):
        return dict(status="routed", distanceM=720, mode=mode, durationMinutes=10)

    def inside(self, p, minutes=90, **kw):
        return {"nodes": [{"name": "入口"}, {"name": "出口"}], "status": "routed"}


class FakeGateway:
    def __init__(self):
        self.sent = []
        self.replies = []
        self.hook = lambda: None

    def invoke(self, auth, session, body, progress, gate):
        gate(None)
        self.sent.append(body)
        self.hook()
        progress("writing", "正在生成")
        result = self.replies.pop(0) if self.replies else reply()
        if isinstance(result, Exception):
            raise result
        return result


class Workflow(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.clock = 1798339014
        self.key = Fernet.generate_key()
        self.s = Store(self.tmp.name, self.key, lambda: self.clock)
        self.s.init()
        self.atlas, self.gateway = LocalAtlas(), FakeGateway()
        self.start()
        self.a = "Bearer test"
        self.who = self.s.enroll(self.a, "clientA")["accountId"]
        self.new()
        self.keyno = 0

    def new(self):
        self.pid = self.s.new(self.who, self.a, "request-001", fixture())[1]["id"]

    def start(self):
        self.p = Planner(self.s, self.atlas)
        self.e = Executor(self.s, self.gateway)

    def tearDown(self):
        self.tmp.cleanup()

    def run_queue(self, limit=200):
        for _ in range(limit):
            if not self.p.step() and not self.e.step():
                self.s.cleanup()
                return
        self.fail("unbounded loop")

    def state(self):
        return self.s.read(self.who, self.pid)["status"]

    def result(self):
        return self.s.read(self.who, self.pid, "result")

    def cmd(self, operation, key=None, **params):
        self.keyno += 1
        return self.s.command(self.who, self.a, self.pid, operation, key or f"command-{self.keyno}", params)

    def test_pool_moves_require_an_original_id_and_manual_review(self):
        markers = [{}, {"type": "HOTEL"}, {"type": "TRANSIT"}, {"type": "TRANSPORT"},
                   {"locked": True}, {"purchased": True}, {"actualCostMinor": 0}, {"fixedLevel": "HARD"},
                   {"status": "COMPLETED"}, {}, {}, {}]
        rows = [dict({"id": f"item-{n}", "title": f"旧站{n}", "type": "FOOD"}, **marker)
                for n, marker in enumerate(markers)]
        base = {"days": [{"dayIndex": 1, "items": rows}]}
        proposed = {"days": [{"dayIndex": 1, "items": [dict(rows[9], id="new")]},
                              {"dayIndex": 2, "items": [rows[10]]}]}
        wanted = [r["id"] for r in rows[:-1]] + ["item-0", "旧站11", "absent", {}, None]
        self.assertEqual(pool_moves(base, proposed, wanted), ["item-0"])
        self.assertEqual(pool_moves(base, proposed, None), [])
        self.assertEqual(pool_moves(base, {"days": []}, wanted), [])

    def test_local_metro_time_is_not_charged_again_at_a_locked_departure(self):
        payload = dict(fixture(),question="已购南京南站16:30出发的高铁票，至少提前45分钟到站。")
        self.cmd("cancel")
        self.pid = self.s.new(self.who, self.a, "transfer-002", payload)[1]["id"]
        rows = [dict(title="公园",startTime="11:30",type="SIGHTSEEING",durationMinutes=120),
                dict(title="公园西",boarding="公园西",dropoff="中心路",service="城市公交",
                     type="TRANSIT",subtype="bus",startTime="13:45",durationMinutes=20,approach=15),
                dict(title="中心站",boarding="中心站",dropoff="南京南站",service="地铁",
                     type="TRANSIT",subtype="metro",startTime="14:20",durationMinutes=15,approach=15),
                dict(title="南京南站",startTime="16:30",type="BUFFER",durationMinutes=0,
                     gate=45,approach=75,extraMinutes=40)]
        day = dict(dayIndex=1,city="南京",items=rows)
        original = dict(itinerary(),days=[day])
        reduced = dict(rows[-1],approachMode="walk",approach=10,gate=0,extraMinutes=0)
        patch = dict(itinerary(),days=[dict(day,items=rows[:-1]+[reduced])])
        self.gateway.replies = [reply(original),reply(text=json.dumps(patch,ensure_ascii=False))]
        self.run_queue()
        self.assertEqual(self.state(),"completed")
        result=self.result()
        last=result["plan"]["days"][0]["items"][-1]
        self.assertEqual([last.get(k) for k in ("gate","startTime","purchased","locked","approach",
                         "approachMode","extraMinutes")],[45,"16:30",True,True,10,"walk",40])
        self.assertEqual(len(self.gateway.sent),2)
        self.assertIn("站内步行","".join(result["changes"]))

    def test_complete_persistent(self):
        self.run_queue()
        self.assertEqual(self.state(), "completed")
        r = self.result()
        self.assertTrue(r["complete"])
        self.assertEqual(r["digest"], fingerprint(r["plan"]))
        a, b = r["plan"]["days"][0]["items"]
        self.assertEqual(b["route"]["durationMinutes"], 10)
        self.assertTrue(a["photos"])
        self.assertEqual(r["usage"]["total"], 210)
        self.assertEqual(r["usage"]["uncachedInput"], 80)
        store = Store(self.tmp.name, self.key)
        self.assertEqual(store.read(self.who, self.pid, "result"), r)
        for path in Path(self.tmp.name).glob("travel.sqlite3*"):
            raw = path.read_bytes()
            for sensitive in ("南京", "clientA", "Bearer test", "mixed_trial"):
                self.assertNotIn(sensitive.encode(), raw)

    def test_idempotence_and_order(self):
        with ThreadPoolExecutor(12) as pool:
            replies = list(pool.map(lambda _: self.s.new(self.who, self.a, "request-001", fixture()), range(36)))
        self.assertEqual({r[1]["id"] for r in replies}, {self.pid})
        with self.assertRaises(Problem) as ex:
            self.s.new(self.who, self.a, "request-001", dict(fixture(), question="变更"))
        self.assertEqual(ex.exception.status, 409)
        with self.s.db(True) as db:
            for n in range(215):
                self.s.publish(db, self.pid, "progress", str(n))
        seen, after = [], 0
        for _ in range(3):
            p = self.s.read(self.who, self.pid, "events", after)
            after = p["next"]
            seen += [e["seq"] for e in p["events"]]
        self.assertEqual(len(set(seen)), 216)
        self.assertEqual(seen, sorted(seen))
        self.run_queue()
        self.assertEqual(len(self.gateway.sent), 1)

    def test_other_account_and_revocation(self):
        b = self.s.enroll(self.a, "B")
        for act in [lambda: self.s.read(b["accountId"], self.pid),
                    lambda: self.s.delete(b["accountId"], self.pid),
                    lambda: self.s.identify(self.a, "clientA", b["accessToken"]),
                    lambda: self.s.command(b["accountId"], self.a, self.pid, "pause", "attack-01", {})]:
            with self.assertRaises(Problem):
                act()
        self.s.revoke(self.who)
        self.assertFalse(self.p.step())
        with self.assertRaises(Problem):
            self.s.enroll(self.a, "clientA")

    def test_pause_during_send(self):
        self.gateway.hook = lambda: self.assertEqual(self.cmd("pause")["status"], "pause_requested")
        self.run_queue()
        self.assertEqual(self.state(), "paused")
        self.assertFalse(self.atlas.visits)
        self.assertEqual(len(self.gateway.sent), 1)
        self.cmd("resume")
        self.run_queue()
        self.assertEqual(self.state(), "completed")
        self.assertEqual(len(self.gateway.sent), 1)

    def test_pause_before_send(self):
        self.p.step()
        self.p.step()
        self.cmd("pause")
        self.assertFalse(self.e.step())
        self.cmd("resume")
        self.run_queue()
        self.assertEqual(self.state(), "completed")

    def test_cancel_drops_late_reply(self):
        self.gateway.hook = lambda: self.cmd("cancel")
        self.run_queue()
        self.assertEqual(self.state(), "cancelled")
        with self.assertRaises(Problem):
            self.result()
        self.s.delete(self.who, self.pid)
        self.assertFalse(self.s.read(self.who)["plans"])

    def test_pause_tool(self):
        original = self.atlas.place
        def pause(*args, **kw):
            self.cmd("pause")
            return original(*args, **kw)
        self.atlas.place = pause
        self.run_queue()
        self.assertEqual(self.state(), "paused")
        self.assertFalse(self.result()["complete"])
        self.assertEqual(self.atlas.visits, ["朝天宫"])
        self.atlas.place = original
        self.cmd("resume")
        self.run_queue()
        self.assertEqual(len(self.atlas.visits), 3)
        self.assertEqual(len(self.gateway.sent), 1)

    def test_immediate_interruption(self):
        self.gateway.hook = lambda: self.cmd("pause", interrupt=True)
        self.run_queue()
        self.assertEqual(self.state(), "paused")
        self.gateway.hook = lambda: None
        self.cmd("resume")
        self.run_queue()
        self.assertEqual(len(self.gateway.sent), 2)
        self.assertEqual(self.state(), "completed")

    def test_crash_sent_unknown(self):
        self.p.step()
        self.p.step()
        self.e.claim()
        with self.s.db(True) as db:
            db.execute("UPDATE turns SET state='running'")
        self.start()
        self.e.recover()
        self.p.recover()
        self.run_queue()
        self.assertEqual(self.state(), "unknown")
        self.assertEqual(len(self.gateway.sent), 0)

    def test_restart_planner_after_dispatch(self):
        self.p.step()
        self.p.step()
        self.e.step()
        self.start()
        self.p.recover()
        self.run_queue()
        self.assertEqual(len(self.gateway.sent), 1)
        self.assertEqual(self.state(), "completed")
        self.clock += RETENTION+1
        self.s.cleanup()
        self.assertFalse(self.s.read(self.who)["plans"])

    def test_not_sent_retry(self):
        self.gateway.replies = [Problem(429, "gateway_429")]
        self.run_queue()
        self.assertEqual(self.state(), "running")
        self.clock += 60
        self.run_queue()
        self.assertEqual(self.state(), "completed")
        usage = self.result()["usage"]
        self.assertEqual((usage["attempts"], usage["rounds"], usage["unknown"]), (2, 1, 0))
        self.assertEqual(usage["calls"][0]["error"], "gateway_429")
        self.assertEqual(usage["uncachedInput"], 80)

    def test_billing_uncertain_and_retry_history(self):
        self.gateway.replies = [Problem(429, "gateway_429"), Problem(429, "gateway_429"),
                                Problem(502, "gateway_502")]
        for _ in range(4):
            self.run_queue()
            self.clock += 60
            self.e.recover()
        self.assertEqual(self.state(), "unknown")
        usage = totals(self.s, self.pid)
        self.assertEqual([v.get("backoff") for v in usage["calls"]], [2, 4, None])
        self.assertEqual((usage["rounds"], usage["unknown"], usage["attempts"]), (1, 1, 3))
        self.assertIsNone(usage["uncachedInput"])

    def test_pre_and_post_send_cancel_accounting(self):
        self.p.step()
        self.p.step()
        self.cmd("pause", interrupt=True)
        self.assertEqual(totals(self.s, self.pid)["unknown"], 0)
        self.cmd("resume")
        self.gateway.hook = lambda: self.cmd("cancel")
        self.run_queue()
        usage = totals(self.s, self.pid)
        self.assertEqual((usage["attempts"], usage["unknown"]), (1, 1))
        self.assertEqual(usage["calls"][0]["state"], "aborted")

    def test_locked_db_retries_without_second_send(self):
        ready, release = threading.Event(), threading.Event()

        def hold():
            with self.s.db(True):
                ready.set()
                release.wait(2)

        self.p.step()
        self.p.step()
        with ThreadPoolExecutor(2) as pool:
            self.gateway.hook = lambda: (pool.submit(hold), ready.wait(1))
            work = pool.submit(self.e.step)
            self.assertTrue(ready.wait(3))
            time.sleep(0.1)
            self.assertFalse(work.done())
            release.set()
            self.assertTrue(work.result(timeout=5))
        self.run_queue()
        self.assertEqual((len(self.gateway.sent), self.state()), (1, "completed"))

    def test_repeat_only_map_batches_still_produce_a_guide(self):
        self.gateway.replies = [reply(calls=[call(f"map_{k}")]) for k in range(3)] + [reply()]
        self.run_queue()
        self.assertTrue(self.result()["complete"])
        self.assertEqual(len(self.gateway.sent), 4)
        self.assertIn("function", [s["type"] for s in self.gateway.sent[-2]["tools"]])
        self.assertEqual([s["type"] for s in self.gateway.sent[-1]["tools"]], ["web_search"])
        self.assertIn("没有更多本地资料", self.gateway.sent[-1]["instructions"])
        self.assertEqual(sum(r["type"] == "function_call_output" for r in self.gateway.sent[-1]["input"]
                             if "type" in r), 3)

    def test_long_writer_lock_preserves_work_and_stream(self):
        """Exercise the original 8-second database busy timeout on two lanes."""
        self.p.step()
        self.p.step()
        locked, release, sent = threading.Event(), threading.Event(), threading.Event()
        closing = threading.Event()

        def writer():
            self.assertTrue(sent.wait(8))
            with self.s.db(True):
                locked.set()
                release.wait(20)

        def hold():
            sent.set()
            self.assertTrue(locked.wait(5))

        self.gateway.hook = hold
        workers = [self.e, Executor(self.s, self.gateway)]
        with self.s.keep_wal(), ThreadPoolExecutor(2) as pool:
            held = pool.submit(writer)
            service = pool.submit(serve_workers, "executor", workers, closing)
            try:
                self.assertTrue(locked.wait(10))
                time.sleep(9.5)
                self.assertFalse(closing.is_set())
                self.assertFalse(service.done())
                self.assertEqual(self.state(), "running")
                self.assertEqual(len(self.gateway.sent), 1)
            finally:
                release.set()
                held.result(timeout=5)
                closing.set()
                service.result(timeout=15)
        self.run_queue()
        self.assertEqual((len(self.gateway.sent), self.state()), (1, "completed"))
        self.assertEqual(self.result()["usage"]["unknown"], 0)

    def test_rediscovery_preserves_consent_after_upgrade(self):
        old = self.s.read(self.who, self.pid)
        with self.s.db(True) as db:
            meta = {k: old[k] for k in ("sessionId", "tripId", "baseVersion")}
            db.execute("UPDATE plans SET meta=? WHERE id=?", (self.s.seal(meta), self.pid))
        self.s.init()
        self.s.init()
        self.assertEqual(self.s.read(self.who)["plans"], [old])
        self.assertEqual([old[k] for k in ("model", "intent", "search", "routes")], ["auto", "plan", True, True])
        other = dict(fixture(), search=False, routes=True, model="gpt-6.2-sol", intent="preview")
        pid = self.s.new(self.who, self.a, "request-002", other)[1]["id"]
        snapshot = self.s.read(self.who, pid, "events")
        self.assertEqual([snapshot[k] for k in ("model", "intent", "search", "routes")],
                         ["gpt-6.2-sol", "preview", False, False])
        for key in ("question", "images", "base", "auth"):
            self.assertNotIn(key, snapshot)

    def test_two_lanes_fair_claim_before_sending(self):
        self.s.new(self.who, self.a, "request-002", fixture())
        other = self.s.enroll(self.a, "B")["accountId"]
        self.s.new(other, self.a, "request-003", fixture())
        while self.p.step():
            pass
        with ThreadPoolExecutor(2) as pool:
            claims = list(pool.map(lambda _: Executor(self.s, self.gateway).claim(), range(2)))
        self.assertEqual({r["owner"] for r in claims}, {other, self.who})
        self.assertEqual(len({r["id"] for r in claims}), 2)
        self.e.recover()
        self.run_queue()
        self.assertEqual(len(self.gateway.sent), 3)

    def test_two_lanes_graceful_stop_and_recovery(self):
        for n in range(2, 6):
            self.s.new(self.who, self.a, f"request-00{n}", fixture())
        while self.p.step():
            pass
        meet = threading.Barrier(3)
        release = threading.Event()
        closing = threading.Event()
        workers = [self.e, Executor(self.s, self.gateway)]
        self.gateway.hook = lambda: (meet.wait(5), release.wait(4))
        with ThreadPoolExecutor(1) as pool:
            work = pool.submit(serve_workers, "executor", workers, closing)
            try:
                meet.wait(5)
                closing.set()
                self.assertEqual(len(self.gateway.sent), 2)
                with self.s.db() as db:
                    self.assertEqual(dict(db.execute("SELECT state,count(*) FROM turns GROUP BY state")),
                                     {"running": 2, "queued": 3})
            finally:
                release.set()
            work.result(timeout=6)
        self.assertEqual(len(self.gateway.sent), 2)
        self.gateway.hook = lambda: None
        self.e.recover()
        self.run_queue(300)
        self.assertEqual(len(self.gateway.sent), 5)
        self.assertEqual({r["status"] for r in self.s.read(self.who)["plans"]}, {"completed"})

    def test_trip_arrival_is_not_departure(self):
        value = itinerary()
        leg, sight = value["days"][0]["items"]
        leg.update(title="南京南站", type="TRANSPORT", boarding="南京南站", dropoff="苏州站",
                   arrivalCity="苏州", city="南京")
        sight.update(title="北寺塔", city="苏州", approachMode="walk")
        used = []
        original = self.atlas.route

        def route(a, b, mode, **kw):
            used.append((a["name"], b["name"], mode))
            return original(a, b, mode, **kw)

        self.atlas.route = route
        self.gateway.replies = [reply(value)]
        self.run_queue()
        self.assertEqual(used, [("苏州站", "北寺塔", "walk")])
        result = self.result()["plan"]["days"][0]["items"]
        self.assertEqual(result[0]["arrivalPoint"]["name"], "苏州站")

    def test_unmatched_arrival_cannot_generate_false_route(self):
        value = itinerary()
        leg, sight = value["days"][0]["items"]
        leg.update(title="南京南站", type="TRANSPORT", dropoff="同名站", arrivalCity="苏州")
        sight.update(city="苏州", title="北寺塔", approachMode="walk")
        original = self.atlas.place
        self.atlas.place = lambda title, *a, **kw: ({"status": "ambiguous"} if title == "同名站"
                                                      else original(title, *a, **kw))
        self.gateway.replies = [reply(value)]
        self.run_queue()
        row = self.result()["plan"]["days"][0]["items"][1]
        self.assertEqual(row["route"]["status"], "schematic")
        self.assertNotIn("durationMinutes", row["route"])

    def test_map_gaps_result_in_actionable_hint(self):
        self.atlas.place = lambda *a, **kw: {"status": "missing"}
        queries = [call(f"leg_{i}", "route", {"city": "厦门", "origin": "港口",
                     "destination": "小巷"+str(i), "mode": "walk"}) for i in range(3)]
        self.gateway.replies = [reply(text="", calls=queries), reply()]
        self.run_queue()
        message = json.loads(self.gateway.sent[1]["input"][-1]["output"])
        self.assertIn("港口", message["unresolved"])
        self.assertIn("自动定位", message["coverage"])
        self.assertEqual(self.state(), "completed")

    def test_restaurant_uses_building_only_for_approach(self):
        original = self.atlas.place

        def indoor(title, *args, **kwargs):
            data = original(title, *args, **kwargs)
            if title == "水西门":
                data["point"].update(name="一号楼", precision="building", anchorFor=title,
                                     anchorSourceUrl="https://museum.example.org/restaurant")
            return data

        self.atlas.place = indoor
        self.atlas.facts = lambda *_: {"address": "演练地址"}
        self.run_queue()
        data = self.result()
        first, food = data["plan"]["days"][0]["items"]
        self.assertEqual(food["title"], "水西门")
        self.assertIn("一号楼", food["locationNote"])
        self.assertIn("route", food)
        self.assertNotIn("photos", food)
        self.assertNotIn("facts", food)
        self.assertIn("photos", first)
        self.assertIn("facts", first)
        self.assertIn("https://museum.example.org/restaurant", [s["url"] for s in data["sources"]])

    def test_meal_in_the_same_hotel_does_not_claim_restaurant_photos_or_hours(self):
        val = itinerary()
        hotel, food = val["days"][0]["items"]
        hotel.update(type="HOTEL", title="江南江畔旅宿")
        food.update(title=hotel["title"])
        original = self.atlas.place
        self.atlas.place = lambda t, *a, **kw: ({"status": "missing"} if kw["kind"] == "FOOD"
                                                 else original(t, *a, **kw))
        self.atlas.facts = lambda *_: {"address":"演练地点"}
        self.gateway.replies = [reply(val)]
        self.run_queue()
        stay, meal = self.result()["plan"]["days"][0]["items"]
        self.assertEqual(meal["point"]["id"], stay["point"]["id"])
        self.assertEqual(meal["point"]["precision"], "building")
        self.assertNotIn("precision", stay["point"])
        self.assertNotIn("facts", meal)
        self.assertNotIn("photos", meal)
        self.assertIn("楼内", meal["locationNote"])

    def test_hotel_meals_can_reuse_one_confirmed_stay_across_midnight_without_a_new_lookup(self):
        body = itinerary()
        stay, meal = body["days"][0]["items"]
        stay.update(type="HOTEL", title="江南江畔旅宿")
        meal.update(title=stay["title"], notes="酒店内饮早茶")
        body["days"][1]["items"] = [dict(meal, startTime="08:15", notes="在酒店内早餐")]
        original = self.atlas.place
        calls = []
        def record(title, *args, **kwargs):
            calls.append(kwargs["kind"])
            return original(title, *args, **kwargs)
        self.atlas.place = record
        self.gateway.replies = [reply(body)]
        self.run_queue()
        one, two = self.result()["plan"]["days"]
        self.assertNotIn("FOOD", calls)
        for row in (one["items"][1], two["items"][0]):
            self.assertEqual((one["items"][0]["point"]["id"],"building"),
                             (row["point"]["id"], row["point"]["precision"]))
            self.assertFalse(any(k in row for k in ("facts","photos","route")))

    def test_meal_explicitly_upstairs_uses_the_immediate_hotel_only(self):
        body = itinerary()
        stay, meal = body["days"][0]["items"]
        stay.update(type="HOTEL", title="江南江畔园林酒店(内城店)")
        meal.update(title=stay["title"], notes="楼内花园轩饮早茶，先向前台确认楼层。")
        original = self.atlas.place
        calls = []

        def record(title, *args, **kwargs):
            calls.append(kwargs["kind"])
            if kwargs["kind"] == "FOOD":
                return {"status": "suggested", "code": "similar"}
            return original(title, *args, **kwargs)

        self.atlas.place = record
        self.gateway.replies = [reply(body)]
        self.run_queue()
        host, breakfast = self.result()["plan"]["days"][0]["items"]
        self.assertNotIn("FOOD", calls)
        self.assertEqual(host["point"]["id"], breakfast["point"]["id"])
        self.assertEqual("building", breakfast["point"]["precision"])
        self.assertNotIn("precision", host["point"])
        self.assertFalse(any(key in breakfast for key in ("facts", "photos", "route", "location")))

    def test_floor_mention_alone_cannot_bind_a_branch_or_cross_another_stop(self):
        from travel.workflow import lodging_anchor
        hotel = dict(type="HOTEL", title="江边园林酒店(古城店)", point={"id":"h"})
        room = dict(type="FOOD", title=hotel["title"], notes="在楼内花园轩吃晚餐。")
        plan = dict(days=[dict(city="古城", items=[hotel, room])])
        self.assertEqual("h", lodging_anchor(plan, "古城", room, hotel, explicit=True)["id"])
        for change in (dict(notes="楼内集合，步行前往旁边小店"), dict(notes="不在楼内吃饭"),
                       dict(title="江边园林酒店(新城店)"), dict(address="外街十号"),
                       dict(notes="约在商场楼内"), dict(exitName="北门"), dict(type="ACTIVITY")):
            self.assertIsNone(lodging_anchor(plan, "古城", dict(room, **change), hotel, explicit=True))
        for previous in (None, dict(hotel, type="ACTIVITY"), dict(hotel, point={"id":"j"}),
                         dict(hotel, title="另一家店"), dict(hotel, city="别处")):
            self.assertIsNone(lodging_anchor(plan, "古城", room, previous, explicit=True))
        plan["days"][0]["items"].append(dict(hotel, point={"id":"z"}))
        self.assertIsNone(lodging_anchor(plan, "古城", room, hotel, explicit=True))

    def test_lodging_anchor_is_not_confirmation_of_a_separate_restaurant(self):
        from travel.workflow import lodging_anchor
        hotel = dict(type="HOTEL", title="江边园林酒店(古城店)", point={"id":"h"})
        room = dict(type="FOOD", title="江边园林酒店·中餐厅", notes="在酒店内饮早茶。")
        rows = [hotel, room]
        plan = dict(days=[dict(city="古城", items=rows)])
        point = lodging_anchor(plan, "古城", room, hotel)
        self.assertEqual(point, dict(id="h", precision="building", anchorFor=room["title"]))
        for note in ("在酒店附近", "不在酒店内", "同名餐厅", "在酒店内集合，步行前往对面"):
            self.assertIsNone(lodging_anchor(plan, "古城", dict(room, notes=note), hotel))
        self.assertIsNone(lodging_anchor(plan, "别处", room, hotel))
        self.assertIsNone(lodging_anchor(plan, "古城", room, None))
        rows.append(dict(hotel,title="江边园林酒店（城南店）",point={"id":"s"}))
        self.assertIsNone(lodging_anchor(plan, "古城", room, hotel))
        self.assertNotIn("precision", hotel["point"])

    def test_official_order_preserved_without_inventing_nodes(self):
        steps = [{"name": "游客中心", "mode": "步行", "note": "在这里换乘"}]
        self.atlas.inside = lambda *a, **kw: dict(status="suggested", guideSteps=steps,
            guideUrl="https://museum.example.org/visit", guideReviewed="2026-12-27", reason="示例顺序")
        self.gateway.replies = [reply(text="", calls=[call("arrival_1", "inside",
            {"city": "南京", "name": "朝天宫", "minutes": 90})]), reply()]
        self.run_queue()
        response = json.loads(self.gateway.sent[1]["input"][-1]["output"])
        self.assertEqual(response["guideSteps"], steps)
        actual = self.result()["plan"]["days"][0]["items"][0]["inside"]
        self.assertEqual(actual["guideSteps"], steps)
        self.assertNotIn("nodes", actual)
        self.assertNotIn("distanceM", actual)

    def test_retain_public_checkpoint_after_interrupted_stream(self):
        class Interrupted:
            def invoke(_, auth, session, body, progress, gate):
                gate(None)
                roles = [("reasoning", None), ("message", "commentary"), ("message", "final_answer")]
                text = "先走老街，路口向南，到牌坊后先看展厅再到码头。下雨时不走河边。\n" * 6
                pieces = ["隐藏片段" * 50, "工具进度" * 50, text + "\n@@ALONG\n{\"private\":123}"]
                events = []
                for i, (kind, phase) in enumerate(roles):
                    events.append(dict(type="response.output_item.added", output_index=i,
                            item={"type": kind, "role": "assistant", "phase": phase}))
                    events.append(dict(type="response.output_text.delta", output_index=i, delta=pieces[i]))
                stream = [b"data: "+encode(e)+b"\n\n" for e in events]
                return assemble(stream, progress)

        self.e = Executor(self.s, Interrupted())
        self.run_queue()
        result = self.result()
        self.assertEqual(self.state(), "unknown")
        self.assertFalse(result["complete"])
        self.assertEqual(result["plan"]["days"], [])
        self.assertEqual(result["usage"]["unknown"], 1)
        self.assertIn("先走老街", result["guide"])
        for label in ("隐藏片段", "工具进度", "private", "@@ALONG"):
            self.assertNotIn(label, str(result))
        self.assertEqual(result["digest"], fingerprint(result["plan"]))
        self.start()
        self.e.recover()
        self.run_queue()
        self.assertEqual(self.result(), result)
        self.assertFalse(self.gateway.sent)

    def test_save_checkpoint_on_user_stop_or_worker_crash(self):
        class Interrupted:
            def invoke(_, auth, session, body, progress, gate):
                gate(None)
                progress.checkpoint("钟楼旁的石巷下午光线更好。\n" * 14, [])
                self.assertEqual(self.cmd("cancel")["status"], "cancelled")
                return reply()
        self.e = Executor(self.s, Interrupted())
        self.run_queue()
        self.assertEqual(self.state(), "cancelled")
        self.assertIn("光线更好", self.result()["guide"])
        self.assertFalse(self.result()["complete"])
        self.assertEqual(self.result()["usage"]["unknown"], 1)
        self.assertIsNone(self.result()["usage"]["charge"])

    def test_optional_questions_continue_offline_without_a_client_command(self):
        form = dict(questions=[["one", "早茶还是晚茶？", ["早茶", "晚茶"]], ["budget", "餐饮预算？"]])
        self.gateway.replies = [reply(text="请补充 "+json.dumps(form, ensure_ascii=False)), reply()]
        self.run_queue()
        self.start()
        self.run_queue()
        self.assertEqual("completed", self.state())
        self.assertEqual(2, len(self.gateway.sent))
        self.assertIn("可修改", str(self.result()["notes"]))
        self.assertNotIn("请补充", str(self.gateway.sent[1]["input"]))
        self.assertEqual(1, self.result()["version"])
        with self.assertRaises(Problem):
            self.cmd("supplement", text="其实想吃晚茶", answerTo=1)

    def test_ambiguous_return_or_weekend_is_conditional_but_no_implicit_consent(self):
        from travel.clarification import decidable, parse
        for text in ("请补充 周末具体是哪天？", "请补充 你更喜欢逛街还是拍照？",
                     "请补充 返程时间是几点？", "请补充 从哪座城市出发？"):
            self.assertTrue(decidable(parse(text), "周末南京两天，当地游，返程未定"), text)
        for text in ("请补充 是否同意上传定位？", "请补充 去哪座城市旅行？", "请补充 从哪里出发？",
                     "请补充 是否允许改签已购高铁？", "请补充 请选择已购机票的方向"):
            self.assertFalse(decidable(parse(text), "从家到机场，赶已购航班"), text)

    def test_repeated_preferences_have_bounded_dispatch(self):
        self.gateway.replies = [reply(text="请补充 偏好哪些景点？")] * 9
        self.run_queue()
        self.assertNotEqual("waiting", self.state())
        self.assertLessEqual(len(self.gateway.sent), 3)
        self.assertTrue(self.s.read(self.who, self.pid)["error"])

    def test_questions_survive_restart_and_answers_apply_only_once(self):
        form = dict(questions=[["place","从哪里出发？"],["many","想体验什么？",["老街","园林"]]],
                    schedule=[["周六","朝天宫"]])
        self.gateway.replies = [reply(text="请补充 "+json.dumps(form, ensure_ascii=False)),reply()]
        self.run_queue()
        self.start()
        item = self.s.read(self.who, self.pid, "events")
        self.assertEqual("waiting", item["status"])
        self.assertFalse(item["error"])
        self.assertNotIn("{", item["progress"])
        self.assertEqual("many", item["clarification"]["questions"][1]["kind"])
        self.assertEqual("朝天宫", item["clarification"]["schedule"][0]["activity"])
        self.assertEqual(self.s.read(self.who)["plans"][0]["clarification"], item["clarification"])
        with self.assertRaises(Problem):
            self.cmd("supplement", text="别的回答", answerTo=2)
        for _ in range(2):
            result = self.cmd("supplement", "answer-1", text="南京站，老街和园林", answerTo=1)
            self.assertEqual(2, result["version"])
            self.assertNotIn("clarification", result)
        self.run_queue()
        self.assertEqual("completed", self.state())
        self.assertNotIn("clarification", self.s.read(self.who, self.pid))

    def test_planner_questions_are_readable_even_with_older_models(self):
        from travel.clarification import parse, FALLBACK
        text, data = parse("请补充 **出发地**\n|日期|计划|\n|---|---|\n|周六|逛街|")
        self.assertIsNone(data)
        self.assertIn("周六", text)
        self.assertNotRegex(text, r"[*|]")
        self.assertIsNone(parse("请补充信息。\n@@ALONG\n{}"))
        for form in ("{", '{"questions":[["one","请填写验证码"]]}', '{"questions":[[]]}'):
            self.assertEqual((FALLBACK,None), parse("请补充 "+form))

    def test_supplement_and_undo(self):
        self.run_queue()
        prior = self.result()
        self.cmd("supplement", "edits-11", text="晚一点")
        self.assertEqual(self.cmd("supplement", "edits-11", text="晚一点")["version"], 2)
        self.assertFalse(self.s.read(self.who, self.pid)["hasResult"])
        self.run_queue()
        self.assertEqual(self.result()["version"], 2)
        after_edit = self.result()["usage"]
        self.cmd("undo")
        self.assertEqual(self.result()["version"], 3)
        self.assertEqual(self.result()["plan"], prior["plan"])
        self.assertGreater(after_edit["attempts"], prior["usage"]["attempts"])
        self.assertEqual(self.result()["usage"], after_edit)

    def test_two_fast_supplements_keep_last_compiled_plan_even_after_undo(self):
        self.run_queue()
        self.cmd("supplement", text="住宿不变，改早班车")
        self.cmd("supplement", text="还想看博物馆")
        self.p.step()
        with self.s.db() as db:
            row = self.s.fetch(db, self.who, self.pid)
            self.assertIn("prior", self.s.open(row["context"]))
        self.assertEqual(self.cmd("undo")["status"], "paused")
        self.cmd("resume")
        self.run_queue()
        prompt = self.gateway.sent[-1]["input"][0]["content"]
        self.assertIn("上次方案", prompt)
        self.assertIn("改早班车", prompt)
        self.assertNotIn("还想看博物馆", prompt)
        self.assertEqual(len(self.gateway.sent), 2)

    def test_supplement_late_result(self):
        def update():
            self.cmd("supplement", text="改为两天")
            self.gateway.hook = lambda: None
        self.gateway.hook = update
        self.run_queue()
        self.assertEqual(self.result()["version"], 2)
        self.assertEqual(len(self.gateway.sent), 2)

    def test_changed_access_needs_invalidate_tool_and_enrichment_routes(self):
        routed, inside = [], []
        orig_route, orig_inside = self.atlas.route, self.atlas.inside

        def measure_route(a, b, mode, **kw):
            routed.append((a["name"], kw["avoid_steps"]))
            return orig_route(a, b, mode, **kw)

        def measure_inside(a, stay, **kw):
            inside.append((a["name"], kw["avoid_steps"]))
            return orig_inside(a, stay, **kw)

        self.atlas.route, self.atlas.inside = measure_route, measure_inside
        for index in range(2):
            if index:
                self.cmd("supplement", text="同行需要无台阶路线")
            requests = [call("r", "route", dict(city="南京", origin="西门", destination="东门", mode="walk")),
                        call("i", "inside", dict(city="南京", name="测试园", minutes=80))]
            self.gateway.replies = [reply(text="", calls=requests), reply()]
            self.run_queue()
        self.assertEqual([v for n,v in routed if n == "西门"], [False, True])
        self.assertEqual([v for n,v in inside if n == "测试园"], [False, True])
        first, second = self.result()["plan"]["days"][0]["items"][:2]
        self.assertTrue(first["inside"]["avoidSteps"])
        self.assertTrue(second["route"]["avoidSteps"])

    def test_valid_tool_and_untrusted_fields(self):
        data = itinerary()
        data["days"][0]["items"][0].update(point={"name": "bogus"}, locked=True, photos=["private"])
        self.gateway.replies = [reply(calls=[call()], text=""), reply(data)]
        self.run_queue()
        self.assertEqual(self.state(), "completed")
        self.assertEqual(len(self.gateway.sent), 2)
        found = self.gateway.sent[-1]["input"][-1]
        self.assertEqual(found["call_id"], "call_1")
        row = self.result()["plan"]["days"][0]["items"][0]
        self.assertEqual(row["point"]["name"], "朝天宫")
        self.assertFalse(row.get("locked"))
        self.assertNotIn("private", row["photos"])

