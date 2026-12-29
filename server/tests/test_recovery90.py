"""Fault injection at the accepted-request, optional-tool and replay boundaries."""
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import patch

from cryptography.fernet import Fernet

from test_workflow import FakeGateway, LocalAtlas, call, fixture, itinerary, reply
from travel.discovery import Registry
from travel.executor import Executor
from travel.ledger import totals
from travel.store import Problem, Store
from travel.workflow import Planner


def ready():
    plan = itinerary()
    plan["days"] = plan["days"][:1]
    plan["days"][0]["items"] = plan["days"][0]["items"][:1]
    return reply(plan)


class Recovery90(TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.now = 1798549000
        self.store = Store(self.root, Fernet.generate_key(), lambda: self.now)
        self.store.init()
        self.auth = "Bearer fixture"
        self.owner = self.store.enroll(self.auth, "recovery90")["accountId"]
        self.atlas, self.gateway = LocalAtlas(), FakeGateway()
        self.planner = Planner(self.store, self.atlas)
        self.executor = Executor(self.store, self.gateway)

    def create(self, **options):
        self.payload = dict(fixture(), **options)
        status, ticket = self.store.new(self.owner, self.auth, "lost-ack-90", self.payload)
        self.assertEqual(status, 202)
        self.pid = ticket["id"]

    def resend_ack(self):
        code, ticket = self.store.new(self.owner, self.auth, "lost-ack-90", self.payload)
        self.assertEqual((code, ticket["id"]), (200, self.pid))
        return ticket

    def command(self, action, key):
        return self.store.command(self.owner, self.auth, self.pid, action, key, {})

    def restore_workers(self):
        self.planner = Planner(self.store, self.atlas)
        self.executor = Executor(self.store, self.gateway)
        self.executor.recover()
        self.planner.recover()

    def drain(self):
        for _ in range(100):
            if not self.planner.step() and not self.executor.step():
                self.store.cleanup()
                return
        self.fail("automatic dispatch did not stop")

    def test_invalid_optional_config_cannot_poison_the_whole_worker_on_restart(self):
        config = self.root / "travel-capabilities.json"
        config.write_text('{"enabled":false,"jobUnits":1e999}', encoding="utf-8")
        self.atlas.tools_registry = Registry(self.root)
        self.create(media="complete", artLimit=2)
        self.assertTrue(self.planner.step())
        self.resend_ack()
        config.write_text('{"enabled":true,"providers":{"rail":true},"artEnabled":true}', encoding="utf-8")
        self.restore_workers()
        self.gateway.replies = [ready()]
        self.drain()
        result = self.store.read(self.owner, self.pid, "result")
        self.assertTrue(result["complete"])
        self.assertTrue(any("增强" in text for text in result["notes"]))
        self.assertEqual(len(self.gateway.sent), 1)
        names = [t.get("name", t["type"]) for t in self.gateway.sent[0]["tools"]]
        self.assertIn("web_search", names)
        self.assertIn("place", names)
        self.assertNotIn("rail", names)
        with self.store.db() as db:
            for table in ("albums", "art_calls"):
                self.assertEqual(db.execute("SELECT count(*) FROM "+table).fetchone()[0], 0)

    def test_registry_outage_exactly_at_enqueue_is_durable(self):
        config = self.root / "travel-capabilities.json"
        enabled = '{"enabled":true,"providers":{"rail":true},"artEnabled":true}'
        config.write_text(enabled, encoding="utf-8")
        self.atlas.tools_registry = Registry(self.root)
        self.create(media="complete", artLimit=2)
        self.assertTrue(self.planner.step())
        config.write_text('{"enabled":false,"jobUnits":1e999}', encoding="utf-8")
        self.assertTrue(self.planner.step())
        config.write_text(enabled, encoding="utf-8")
        self.restore_workers()
        self.gateway.replies = [ready()]
        self.drain()
        result = self.store.read(self.owner, self.pid, "result")
        self.assertTrue(result["complete"])
        self.assertTrue(any("增强" in text for text in result["notes"]))
        self.assertEqual(len(self.gateway.sent), 1)
        self.assertNotIn("rail", [t.get("name") for t in self.gateway.sent[0]["tools"]])
        with self.store.db() as db:
            for table in ("albums", "art_calls"):
                self.assertEqual(db.execute("SELECT count(*) FROM "+table).fetchone()[0], 0)

    def test_registry_failure_while_a_tool_batch_is_in_flight_closes_only_external_tools(self):
        (self.root / "travel-capabilities.json").write_text(
            '{"enabled":true,"providers":{"rail":true}}', encoding="utf-8")
        self.atlas.tools_registry = Registry(self.root)
        self.create()
        query = call("trip_1", "rail", dict(origin="南京南站", destination="上海站", day="2027-01-03", after=""))
        self.gateway.replies = [reply(text="", calls=[query]), ready()]
        self.planner.step()
        self.planner.step()
        self.executor.step()
        self.assertIn("rail", [v.get("name") for v in self.gateway.sent[0]["tools"]])

        def broken():
            raise OSError("sensitive-configuration-detail")

        self.atlas.tools_registry = broken
        with patch("travel.advisories.resolve") as provider:
            self.drain()
            provider.assert_not_called()
        self.assertEqual(len(self.gateway.sent), 2)
        self.assertTrue(self.store.read(self.owner, self.pid, "result")["complete"])
        self.assertNotIn("sensitive-configuration-detail", str(self.store.read(self.owner, self.pid, "events")))
        self.assertNotIn("rail", [v.get("name") for v in self.gateway.sent[1]["tools"]])

    def test_repeated_disabled_call_pauses_once_and_explicit_resume_keeps_the_closing_request(self):
        self.create(search=False)
        self.gateway.replies = [reply(text="", calls=[call(f"same_{i}")]) for i in range(8)]
        excerpt = "早上先到朝天宫。雨量偏大时优先看室内展览，开闭馆请以当天公告为准。" * 4
        self.gateway.replies[3]["text"] = excerpt + '\n@@ALONG\n{"internal":"not-public"}'
        self.drain()
        pause = self.resend_ack()
        self.assertEqual(pause["status"], "paused")
        self.assertIn("无新增", pause["progress"])
        self.assertFalse(pause["inflight"])
        self.assertEqual(len(self.gateway.sent), 4)
        draft = self.store.read(self.owner, self.pid, "result")
        self.assertFalse(draft["complete"])
        self.assertEqual(draft["guide"], excerpt)
        self.assertEqual(draft["plan"]["days"], [])
        self.assertNotIn("not-public", str(draft))
        closing = self.gateway.sent[-1]
        self.assertFalse(closing.get("tools"))
        self.assertIn("成稿", closing["input"][-1]["content"])
        self.assertEqual(closing["input"][-1]["role"], "developer")
        self.restore_workers()
        self.drain()
        self.assertEqual(totals(self.store, self.pid)["rounds"], 4)
        self.gateway.replies = [ready()]
        for _ in range(2):
            self.command("resume", "resume-only-once")
        self.drain()
        self.assertEqual(self.resend_ack()["status"], "completed")
        self.assertEqual(len(self.gateway.sent), 5)
        self.assertEqual(self.gateway.sent[-1], closing)
        self.assertEqual(totals(self.store, self.pid)["unknown"], 0)

    def test_repeated_invalid_calls_do_not_provoke_an_unbounded_charge_or_prevent_cancel(self):
        self.create(search=False)
        self.gateway.replies = [reply(text="", calls=[call("bad_"+str(i), args=dict(name="不完整"))])
                                for i in range(8)]
        self.drain()
        self.assertEqual(self.resend_ack()["status"], "paused")
        self.assertEqual(len(self.gateway.sent), 3)
        self.assertEqual(self.atlas.visits, [])
        self.command("cancel", "cancel-this-task")
        self.restore_workers()
        self.drain()
        self.assertEqual(self.resend_ack()["status"], "cancelled")
        self.assertEqual(len(self.gateway.sent), 3)

    def test_rotating_internal_operation_names_never_reopens_an_invalid_tool(self):
        self.create(search=False)
        self.gateway.replies = [reply(text="", calls=[call("bad_" + name, name)])
                                for name in ("compose", "repair", "photos", "extract", "facts")]
        self.drain()
        self.assertEqual(self.resend_ack()["status"], "paused")
        self.assertEqual(len(self.gateway.sent), 3)
        self.assertEqual(self.atlas.visits, [])
        tools = [v.get("name") for v in self.gateway.sent[-1]["tools"]]
        self.assertEqual(set(tools), {"place", "route", "inside"})

    def test_repeated_optional_questions_pause_with_a_usable_resume_action(self):
        self.create(routes=False, search=False)
        self.gateway.replies = [reply(text="请补充 早茶还是晚茶？")] * 3 + [ready()]
        self.drain()
        paused = self.resend_ack()
        self.assertEqual((paused["status"], paused["error"]), ("paused", "repeated_preferences"))
        self.assertIn("费用", paused["progress"])
        self.assertNotIn("clarification", paused)
        self.restore_workers()
        self.drain()
        self.assertEqual(len(self.gateway.sent), 3)
        self.assertIn("按已有条件直接成稿", self.gateway.sent[-1]["input"][-1]["content"])
        self.command("resume", "resume-defaults")
        self.command("resume", "resume-defaults")
        self.drain()
        self.assertEqual(self.resend_ack()["status"], "completed")
        self.assertEqual(len(self.gateway.sent), 4)
        self.assertEqual(self.gateway.sent[-1], self.gateway.sent[-2])
        self.assertFalse(self.gateway.sent[-1].get("tools"))

    def test_a_new_rail_answer_survives_a_blocked_map_request_in_the_same_batch(self):
        (self.root / "travel-capabilities.json").write_text(
            '{"enabled":true,"providers":{"rail":true}}', encoding="utf-8")
        self.atlas.tools_registry = Registry(self.root)
        self.create()
        rail = call("rail_check", "rail", dict(origin="南京南站", destination="上海站", day="2027-01-03", after=""))
        # Malformed map requests are never sent. The independent train query
        # still has authorisation and can resolve the remaining decision.
        invalid = lambda key: call(key, args=dict(name="不完整"))
        self.gateway.replies = [reply(text="", calls=[invalid("bad_a")]), reply(text="", calls=[invalid("bad_b")]),
                                reply(text="", calls=[invalid("bad_c"), rail]), ready()]
        with patch("travel.advisories.resolve", return_value=dict(status="matched", source="铁路样例",
                                                                  trains=[dict(train="G123")])) as provider:
            self.drain()
            provider.assert_called_once()
        self.assertEqual(self.resend_ack()["status"], "completed")
        self.assertIn("G123", str(self.gateway.sent[-1]["input"]))
        self.assertIn("rail", [v.get("name") for v in self.gateway.sent[-1]["tools"]])
        self.assertNotIn("place", [v.get("name") for v in self.gateway.sent[-1]["tools"]])

    def test_cancel_after_lost_ack_and_429_never_replays_the_backoff_on_worker_restart(self):
        self.create(routes=False, search=False)
        self.gateway.replies = [Problem(429, "gateway_429"), ready()]
        self.drain()
        self.assertEqual(self.resend_ack()["status"], "running")
        self.command("cancel", "cancel-after-429")
        self.now += 3600
        self.restore_workers()
        self.drain()
        self.assertEqual(self.resend_ack()["status"], "cancelled")
        self.assertEqual(len(self.gateway.sent), 1)
        meter = totals(self.store, self.pid)
        self.assertEqual((meter["attempts"], meter["rounds"], meter["unknown"]), (1, 0, 0))
