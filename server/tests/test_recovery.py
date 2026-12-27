"""Abrupt process loss against isolated files and a loopback Responses fixture."""
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from cryptography.fernet import Fernet
from travel.store import Store
from travel.executor import Executor
from travel.gateway import Gateway
from travel.workflow import Planner, totals

ROOT = Path(__file__).resolve().parents[1]
CHILD = """
from pathlib import Path
import sys, time
from travel.store import Store
from travel.gateway import Gateway
from travel.executor import Executor
root, port, stage = sys.argv[1:]
worker = Executor(Store(root, (Path(root) / "fixture").read_bytes()), Gateway(port=int(port)))
if stage == "before":
    assert worker.claim()
else:
    assert worker.step()
time.sleep(60)
"""


class ProcessRecovery(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        key = Fernet.generate_key()
        self.root = Path(tmp.name)
        (self.root/"fixture").write_bytes(key)
        self.db = Store(self.root, key)
        self.db.init()
        owner = self.db.enroll("Bearer synthetic", "installation-A")["accountId"]
        self.owner = owner
        data = dict(question="正定一日", date="2026-12-27", sessionId="synthetic-recovery")
        self.pid = self.db.new(owner, "Bearer synthetic", "synthetic-request", data)[1]["id"]
        self.planner = Planner(self.db, None)
        self.assertTrue(self.planner.step())
        self.assertTrue(self.planner.step())
        self.calls = []
        self.release = threading.Event()
        self.block = False
        parent = self

        class Fixture(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def do_POST(self):
                body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
                parent.calls.append((self.path, body.get("stream")))
                self.send_response(200)
                self.send_header("Content-Type", "text/event-stream")
                self.end_headers()

                def emit(kind, **data):
                    self.wfile.write(b"data: " + json.dumps(dict(type="response."+kind, **data)).encode()+b"\n\n")
                    self.wfile.flush()

                emit("output_item.added", output_index=0,
                     item=dict(type="message", role="assistant", phase="commentary"))
                emit("output_text.delta", output_index=0, delta="非最终阶段")
                emit("output_item.added", output_index=1, item=dict(type="message", role="assistant",
                                                                    phase="final_answer"))
                public = "先在古城步行，按预约时间进馆，留好返程交通时间。" * 12
                emit("output_text.delta", output_index=1, delta=public)
                if parent.block:
                    parent.release.wait(35)
                    return
                plan = {"tripName": "正定", "days": [{"dayIndex": 1, "city": "正定", "items": [
                    {"title": "隆兴寺", "startTime": "09:00", "durationMinutes": 90}]}]}
                output = public+"\n@@ALONG\n"+json.dumps(plan, ensure_ascii=False)
                emit("completed", response=dict(status="completed", usage={"total_tokens": 73},
                     output=[dict(type="message", role="assistant", content=[dict(type="output_text", text=output)])]))

        self.http = ThreadingHTTPServer(("127.0.0.1", 0), Fixture)
        self.addCleanup(self.http.server_close)
        self.addCleanup(self.http.shutdown)
        self.addCleanup(self.release.set)
        thread = threading.Thread(target=self.http.serve_forever, args=(0.05,), daemon=True)
        thread.start()
        self.worker = Executor(self.db, Gateway(port=self.http.server_port))

    def lose_child(self, stage):
        env = dict(os.environ, PYTHONPATH=os.pathsep.join((str(ROOT), os.environ.get("PYTHONPATH", ""))))
        child = subprocess.Popen([sys.executable, "-B", "-c", CHILD, str(self.root), str(self.http.server_port), stage],
                                 cwd=ROOT, env=env, stdin=subprocess.DEVNULL)
        try:
            end = time.monotonic()+25
            expected = {"before": ("sending", 0), "during": ("running", 1), "after": ("completed", 1)}[stage]
            while True:
                self.assertIsNone(child.poll())
                with self.db.db() as db:
                    state = db.execute("SELECT state,reply IS NOT NULL FROM turns WHERE plan=?", (self.pid,)).fetchone()
                if tuple(state) == expected:
                    break
                if time.monotonic() > end:
                    self.fail("worker did not reach the expected durable state")
                time.sleep(0.04)
        finally:
            if child.poll() is None:
                child.kill()
            child.wait(timeout=10)
            self.release.set()
        self.worker.recover()

    def test_crash_during_http_keeps_public_excerpt_only(self):
        self.block = True
        self.lose_child("during")
        self.assertFalse(self.worker.step())
        self.assertTrue(self.planner.step())
        self.assertFalse(self.planner.step())
        snapshot = self.db.read(self.owner, self.pid)
        self.assertEqual(snapshot["status"], "unknown")
        draft = self.db.read(self.owner, self.pid, "result")
        self.assertFalse(draft["complete"])
        self.assertFalse(draft["plan"]["days"])
        self.assertIn("按预约时间", draft["guide"])
        self.assertNotIn("非最终阶段", draft["guide"])
        self.assertEqual(len(self.calls), 1)
        self.assertEqual(totals(self.db, self.pid)["unknown"], 1)

    def test_crashes_on_both_sides_of_send_cause_only_one_post(self):
        self.lose_child("before")
        self.assertFalse(self.calls)
        self.lose_child("after")
        self.assertFalse(self.worker.step())
        self.assertEqual(self.calls, [("/v1/responses", True)])
        for _ in range(6):
            if not self.planner.step():
                break
        self.assertEqual(self.db.read(self.owner, self.pid)["status"], "completed")
        result = self.db.read(self.owner, self.pid, "result")
        self.assertEqual(result["usage"]["total"], 73)
        self.assertEqual(result["plan"]["days"][0]["items"][0]["title"], "隆兴寺")
        self.assertNotIn("非最终阶段", result["guide"])
        self.assertEqual(len(self.calls), 1)

