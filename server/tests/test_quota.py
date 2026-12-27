import multiprocessing
import tempfile
import time
import unittest
from dataclasses import replace
from datetime import datetime, timezone
from pathlib import Path

from cryptography.fernet import Fernet

from travel.store import Store, Obsolete
from travel.quota import Broker, Demand, Failure, Limit

REQ = Demand("amap", "walk", {"from": "西门", "to": "东门", "date": "2028-01-01"}, 600)
OPEN = Limit(day=500, month=1000, job=200, safety=0, concurrent=24, qps=32)


def process_client(home, secret, lock, ready, barrier, count, cap, different, index, response):
    try:
        store = Store(home, secret)
        broker = Broker(store, "me", str(index), limits={"amap": cap})
        req = replace(REQ, params=dict(key=index)) if different else REQ
        with lock:
            ready.value += 1
        barrier.wait(40)

        def fake(timeout):
            with lock:
                count.value += 1
            time.sleep(.17)
            return {"distance": 78}

        response.put(broker.run(req, fake))
    except Failure as exc:
        response.put(exc.reason)
    except Exception as exc:
        response.put(type(exc).__name__)


class Quotas(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.key = Fernet.generate_key()
        self.time = datetime(2031, 4, 30, 15, 59, 55, tzinfo=timezone.utc).timestamp()
        self.store = Store(self.directory.name, self.key, clock=lambda: int(self.time))
        self.store.init()

    def advance(self, seconds):
        self.time += seconds

    def broker(self, owner="me", job="p", revision=1, cap=OPEN, **kwargs):
        return Broker(self.store, owner, job, revision, clock=lambda: self.time, sleep=self.advance,
                      limits={"amap": cap, "rail": cap}, **kwargs)

    def concurrent(self, count, cap, different):
        ctx = multiprocessing.get_context("spawn")
        lock = ctx.Lock()
        ready, barrier, calls = ctx.Value("i", 0), ctx.Event(), ctx.Value("i", 0)
        results = ctx.Queue()
        children = [ctx.Process(target=process_client, args=(self.directory.name, self.key, lock,
                        ready, barrier, calls, cap, different, i, results)) for i in range(count)]
        try:
            for child in children:
                child.start()
            until = time.time()+40
            while ready.value < count and time.time() < until:
                time.sleep(.025)
            self.assertEqual(count, ready.value)
            barrier.set()
            got = [results.get(timeout=45) for _ in children]
            for child in children:
                child.join(30)
                self.assertEqual(0, child.exitcode)
            return calls.value, got
        finally:
            barrier.set()
            for child in children:
                if child.is_alive():
                    child.terminate()
                    child.join()
            results.close()

    def test_twenty_processes_one_wire_call(self):
        calls, answers = self.concurrent(20, OPEN, False)
        self.assertEqual([dict(distance=78)]*20, answers)
        self.assertEqual(1, calls)

    def test_last_unit_cannot_be_oversold(self):
        calls, answers = self.concurrent(8, replace(OPEN, day=2, safety=1), True)
        self.assertEqual(7, answers.count("budget"), answers)
        self.assertEqual(1, calls)

    def reject(self, code, fn):
        with self.assertRaises(Failure) as exc:
            fn()
        self.assertEqual(code, exc.exception.reason)

    def test_user_consent_and_scope_direction_ttl_and_persistence(self):
        values = []
        def send(timeout):
            values.append(True)
            return {"name": "PRIVATE-NAME"}
        a = self.broker()
        a.run(REQ, send)
        self.store.init()
        self.broker(job="other").run(REQ, send)
        self.assertEqual(1, len(values))
        self.reject("disabled", lambda: self.broker(allowed=lambda r: False).run(REQ, send))
        self.broker("them").run(REQ, send)
        a.run(replace(REQ, params={"to": "西门", "from": "东门"}), send)
        a.run(replace(REQ, version="v2"), send)
        self.advance(610)
        a.run(REQ, send)
        self.assertEqual(5, len(values))
        for file in Path(self.directory.name).glob("travel.sqlite3*"):
            self.assertNotIn(b"PRIVATE-NAME", file.read_bytes())
            self.assertNotIn("西门".encode(), file.read_bytes())

    def test_daily_reset_and_job_ceiling_across_revisions(self):
        cap = replace(OPEN, day=1, job=2)
        send = lambda _: dict(ok=True)
        self.broker(cap=cap).run(REQ, send)
        self.reject("budget", lambda: self.broker(job="p2", cap=cap).run(
            replace(REQ, endpoint="car"), send))
        self.advance(6)
        self.broker(revision=2, cap=cap).run(replace(REQ, endpoint="car"), send)
        self.advance(86400)
        self.reject("budget", lambda: self.broker(revision=3, cap=cap).run(
            replace(REQ, endpoint="cycle"), send))

    def test_shared_pool_and_credit_units(self):
        cap = replace(OPEN, day=5)
        broker = self.broker(cap=cap)
        broker.run(replace(REQ, pool="map", units=3, kind="element"), lambda _: [3])
        self.reject("budget", lambda: broker.run(replace(
            REQ, pool="map", provider="rail", units=3, kind="mcp_max"), lambda _: [4]))
        broker.run(replace(REQ, pool="map", units=2, kind="credit", endpoint="other"), lambda _: [4])
        self.assertEqual(5, sum(r["units"] for r in broker.report()["attempts"]))

    def test_timeout_counts_unsent_released_crash_is_not_reissued(self):
        self.advance(60)  # keep this test away from the reset boundary
        b = self.broker(cap=replace(OPEN, day=1))
        def offline(_):
            raise Failure("offline", sent=False)
        def timeout(_):
            raise TimeoutError()
        self.reject("offline", lambda: b.run(REQ, offline))
        self.reject("timeout", lambda: b.run(replace(REQ, retry=1), timeout))
        self.advance(9)
        self.reject("uncertain", lambda: b.run(REQ, lambda _: 5))
        self.reject("budget", lambda: b.run(replace(REQ, endpoint="car"), lambda _: 4))
        self.advance(100)
        self.reject("uncertain", lambda: self.broker().run(REQ, lambda _: 5))
        # A later, independent task can reserve the same endpoint. A crash
        # must preserve that reservation without replaying it on recovery.
        b = self.broker(job="new_task")
        with self.store.db(True) as db:
            self.assertEqual("run", b._claim(db, REQ, OPEN, b.keys(REQ), False, False, False)[0])
        self.advance(12)
        self.store.init()
        self.reject("uncertain", lambda: self.broker().run(REQ, lambda _: 5))

    def test_endpoint_breaker_cooldown_and_single_probe(self):
        b = self.broker()
        def fail(_):
            raise Failure("unavailable")
        for i in range(3):
            self.reject("unavailable", lambda: b.run(replace(REQ, params={"i": i}), fail))
        self.reject("circuit", lambda: b.run(REQ, fail))
        b.run(replace(REQ, endpoint="walk2"), lambda _: {"other": True})
        self.advance(31)
        probe = replace(REQ, params={"probe": True})
        with self.store.db(True) as db:
            state, token = b._claim(db, probe, OPEN, b.keys(probe), False, False, False)
            self.assertEqual("run", state)
        self.reject("circuit", lambda: b.run(REQ, fail))
        b._settle(probe, OPEN, b.keys(probe), token, {"v": 4}, None)
        self.assertEqual(5, b.run(REQ, lambda _: 5))

    def test_permission_per_endpoint_vs_account_limit_and_no_route(self):
        for code, shared in [("denied", False), ("credentials", True), ("exhausted", True),
                             ("empty", False), ("limited", False)]:
            req = replace(REQ, account=code)
            def fail(_):
                raise Failure(code, after=20 if code == "limited" else 0)
            b = self.broker()
            self.reject(code, lambda: b.run(req, fail))
            other = replace(req, endpoint="drive")
            if shared:
                self.reject("circuit", lambda: b.run(other, lambda _: 3))
            else:
                self.assertEqual(3, b.run(other, lambda _: 3))
            req = replace(req, params={"b": True})
            if code != "empty":
                self.reject("circuit", lambda: b.run(req, lambda _: 4))
            else:
                b.run(req, lambda _: 4)
            if code == "limited":
                self.advance(21)
                self.assertEqual(4, b.run(req, lambda _: 4))

    def test_retries_bounded_and_pause_drops_late_cache(self):
        sent = []
        def unstable(_):
            sent.append(1)
            raise Failure("unavailable")
        b = self.broker()
        self.reject("unavailable", lambda: b.run(replace(REQ, retry=9), unstable))
        self.assertEqual(2, len(sent))
        cancelled = []
        def check(_):
            if cancelled:
                raise Obsolete()
        def delayed(_):
            cancelled.append(1)
            return {"late": True}
        req = replace(REQ, endpoint="train")
        with self.assertRaises(Obsolete):
            self.broker(guard=check).run(req, delayed)
        self.assertEqual(9, b.run(req, lambda _: 9))
        with self.assertRaises(Obsolete):
            self.broker(guard=check).run(req, delayed)

    def test_reserve_for_hard_connections_and_revision_ceiling(self):
        b = self.broker(per_revision=6, maximum=10, reserve=3)
        b.run(replace(REQ, priority=2, units=3), lambda _: 1)
        self.reject("budget", lambda: b.run(replace(REQ, endpoint="alt", priority=2), lambda _: 2))
        b.run(replace(REQ, endpoint="rush", priority=0, units=3), lambda _: 3)
        self.reject("budget", lambda: b.run(replace(REQ, endpoint="last"), lambda _: 4))
        self.reject("budget", lambda: self.broker(revision=2, maximum=10).run(
            replace(REQ, endpoint="next", units=5), lambda _: 5))

if __name__ == "__main__":
    unittest.main()
