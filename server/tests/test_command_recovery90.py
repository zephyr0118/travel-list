"""Only local workers and synthetic receipts. No live requests."""
import tempfile
from unittest import TestCase

from cryptography.fernet import Fernet

from test_workflow import FakeGateway, LocalAtlas, call, fixture, reply
from travel.executor import Executor
from travel.store import Problem, Store, fingerprint
from travel.workflow import Planner


PROSE = "钟楼旁的石巷下午光线好，先去看老宅。下雨时从门旁廊下绕到桥头。\n"*6
PUBLIC = {"url":"https://museum.example.org/open","title":"场馆公告"}


class StopWindow90(TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.store = Store(temp.name, Fernet.generate_key(), lambda: 1798549000)
        self.store.init()
        self.auth = "Bearer synthetic"
        self.owner = self.store.enroll(self.auth, "fixture")["accountId"]
        self.gw = FakeGateway()
        self.planner = Planner(self.store, LocalAtlas())
        self.executor = Executor(self.store, self.gw)
        self.payload = dict(fixture(), routes=False, search=False)
        code, receipt = self.accept()
        self.assertEqual(code,202)
        self.pid = receipt["id"]

    def accept(self):
        return self.store.new(self.owner, self.auth, "command-window", self.payload)

    def command(self, action, **options):
        return self.store.command(self.owner, self.auth, self.pid, action, "fixture-"+action, options)

    def result(self):
        return self.store.read(self.owner,self.pid,"result")

    def stop_between_workers(self, kind, *, final=None):
        self.assertTrue(self.planner.step())
        self.assertTrue(self.planner.step())
        def invoke(auth,session,body,progress,gate):
            gate(None)
            self.gw.sent.append(body)
            progress.checkpoint(PROSE,[PUBLIC])
            if kind == "crash":
                raise SystemExit("worker stopped")
            if kind == "failed":
                raise Problem(422,"model_incomplete")
            if kind == "unknown":
                raise OSError("stream ended")
            return final or dict(reply(text=PROSE+"\n@@ALONG\n"+reply()["text"].split("@@ALONG")[-1]),
                                 citations=[PUBLIC, {"url":"http://invalid.example.org/no"}])
        self.gw.invoke = invoke
        if kind == "crash":
            with self.assertRaises(SystemExit):
                self.executor.step()
            self.executor.recover()
        else:
            self.assertTrue(self.executor.step())
        with self.store.db() as db:
            row = db.execute("SELECT state,reply FROM turns WHERE plan=?",(self.pid,)).fetchone()
            self.assertIsNotNone(row["reply"])
            self.assertEqual(row["state"], "unknown" if kind == "crash" else kind)

    def verify_cancel(self, kind):
        self.stop_between_workers(kind)
        stopped = self.command("cancel")
        self.assertEqual(stopped["status"],"cancelled")
        self.assertTrue(stopped["hasResult"])
        draft = self.result()
        self.assertFalse(draft["complete"])
        self.assertEqual(draft["plan"]["days"],[])
        self.assertEqual(draft["digest"],fingerprint(draft["plan"]))
        self.assertIn("石巷",draft["guide"])
        self.assertNotIn("@@ALONG",str(draft))
        self.assertNotIn("南京博物院",str(draft))
        self.assertEqual([s["url"] for s in draft["sources"]],[PUBLIC["url"]])
        self.assertEqual(draft["usage"]["rounds"],1)
        self.assertEqual(draft["usage"]["unknown"], int(kind!="completed"))
        self.assertIsNone(draft["usage"]["charge"])
        self.executor.recover()
        self.planner.recover()
        self.assertFalse(self.executor.step())
        self.assertFalse(self.planner.step())
        self.assertEqual(self.command("cancel"),stopped)
        self.assertEqual(self.accept(),(200,stopped))
        self.assertEqual(self.result(),draft)
        self.assertEqual(len(self.gw.sent),1)

    def test_cancel_after_send_before_planner_consumes_completed_text(self):
        self.verify_cancel("completed")

    def test_cancel_after_stream_failure_keeps_the_public_checkpoint(self):
        self.verify_cancel("unknown")

    def test_cancel_after_executor_restart_keeps_the_public_checkpoint(self):
        self.verify_cancel("crash")

    def test_cancel_after_incomplete_reply_keeps_the_public_checkpoint(self):
        self.verify_cancel("failed")

    def test_cancel_after_tool_return_does_not_publish_tool_arguments(self):
        self.stop_between_workers("completed",final=reply(text=PROSE,calls=[call()]))
        self.assertFalse(self.command("cancel")["hasResult"])

    def test_cancel_after_question_does_not_mislabel_it_as_a_draft(self):
        self.stop_between_workers("completed",final=reply(text="**请补充** 目的地是什么？"+PROSE))
        self.assertFalse(self.command("cancel")["hasResult"])

    def test_cancel_after_supplement_cannot_publish_the_old_turn(self):
        self.stop_between_workers("completed")
        updated = self.command("supplement",text="改到下周")
        self.assertEqual(updated["version"],2)
        self.assertFalse(self.command("cancel")["hasResult"])

    def test_immediate_pause_after_completed_reply_can_finish_without_rebilling(self):
        self.stop_between_workers("completed")
        self.assertTrue(self.command("pause",interrupt=True)["hasResult"])
        self.assertFalse(self.result()["complete"])
        self.assertEqual(self.command("resume")["status"],"queued")
        for _ in range(12):
            if not self.planner.step():
                break
        self.assertTrue(self.result()["complete"])
        self.assertFalse(self.executor.step())
        self.assertEqual(len(self.gw.sent),1)
