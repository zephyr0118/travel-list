"""Already accepted 8.5 jobs preserve passenger constraints across worker upgrades."""
import json
from tempfile import TemporaryDirectory
from unittest import TestCase

from cryptography.fernet import Fernet

from test_workflow import LocalAtlas, FakeGateway, fixture
from travel import design, itinerary
from travel.executor import Executor
from travel.input import validate_request
from travel.store import Store, fingerprint
from travel.workflow import Planner


class LegacyJob90(TestCase):
    def setUp(self):
        folder = TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.store = Store(folder.name,Fernet.generate_key())
        self.store.init()
        self.owner = self.store.enroll("fixture","client")["accountId"]
        self.question = "成都两日。已购成都东站18:30返程高铁，提前45分钟进站。"
        self.memory = "常用偏好 喜欢早起拍照。上次已购广州南站15:30高铁票，提前1小时进站。"
        self.wire = dict(fixture(),question=self.question+"\n本会话偏好（本次要求优先） "+self.memory)
        self.payload = dict(self.wire,images=[],notes=[])
        self.code, receipt = self.store.new(self.owner,"fixture","old-ack-90",self.payload,fingerprint(self.wire))
        self.pid = receipt["id"]
        self.gateway = FakeGateway()
        self.executor = Executor(self.store,self.gateway)
        self.planner = Planner(self.store,LocalAtlas())

    def assert_scoped(self):
        request, = self.gateway.sent
        user = json.loads(request["input"][0]["content"])
        self.assertEqual(user["需求"],self.question)
        self.assertEqual(user["偏好参考，本次要求优先，不能据此确认票务"],self.memory)
        self.assertEqual(user["已确认的出发条件，必须单列"],itinerary.commitments(self.question))
        status, ack = self.store.new(self.owner,"fixture","old-ack-90",validate_request(self.wire),fingerprint(self.wire))
        self.assertEqual((status,ack["id"]),(200,self.pid))
        self.assertFalse(self.executor.step())
        with self.store.db() as db:
            row = db.execute("SELECT sig,payload FROM plans WHERE id=?",(self.pid,)).fetchone()
            self.assertEqual(row["sig"],fingerprint(self.wire))
            self.assertEqual(self.store.open(row["payload"]),self.payload)

    def test_queued_before_upgrade_does_not_inherit_an_old_ticket(self):
        self.assertTrue(self.planner.step())
        self.assertTrue(self.planner.step())
        self.assertTrue(self.executor.step())
        self.assert_scoped()

    def test_prepared_checkpoint_recomputes_anchors_from_current_trip(self):
        ctx = dict(phase="compose",commitments=itinerary.commitments(self.payload["question"]))
        with self.store.db(True) as db:
            db.execute("UPDATE plans SET context=? WHERE id=?",(self.store.seal(ctx),self.pid))
        self.assertTrue(self.planner.step())
        self.assertTrue(self.executor.step())
        self.assert_scoped()

    def test_unsent_turn_preserves_model_tools_and_history_after_worker_restart(self):
        ctx = dict(phase="compose",commitments=itinerary.commitments(self.payload["question"]),
                   capabilities=dict(maps=True,rail=True), history=[dict(role="assistant",content="公开营业时间待核")])
        body = design.make_request(self.payload,ctx,"compose")
        body["instructions"] = "原有指引和来源要求"
        data = dict(body=body,session="fixture",tries=1,label="合成任务")
        with self.store.db(True) as db:
            db.execute("UPDATE plans SET context=? WHERE id=?",(self.store.seal(ctx),self.pid))
            db.execute("""INSERT INTO turns(id,plan,version,step,state,seq,created,updated,request,signature)
                    VALUES('old',?,1,'compose','sending',0,1,1,?,?)""",(self.pid,self.store.seal(data),fingerprint(body)))
        self.executor.recover()
        self.planner.recover()
        self.assertTrue(self.executor.step())
        self.assert_scoped()
        user = self.gateway.sent[0]["input"][0]
        self.assertEqual(self.gateway.sent[0],dict(body,input=[user,*body["input"][1:]]))

    def test_modern_explicit_preferences_and_supplements_stay_independent(self):
        self.payload = dict(fixture(),question=self.question,preferences=self.memory,
                            supplements=["另购返程后接驳，已购成都南站20:30高铁票，提前30分钟进站。"])
        with self.store.db(True) as db:
            db.execute("UPDATE plans SET payload=? WHERE id=?",(self.store.seal(self.payload),self.pid))
        self.assertTrue(self.planner.step())
        self.assertTrue(self.planner.step())
        self.assertTrue(self.executor.step())
        user = json.loads(self.gateway.sent[0]["input"][0]["content"])
        self.assertEqual(user["需求"],self.question)
        self.assertEqual(user["偏好参考，本次要求优先，不能据此确认票务"],self.memory)
        self.assertEqual([r["time"] for r in user["已确认的出发条件，必须单列"]],["18:30","20:30"])

    def queue_legacy(self, transform=lambda data: data):
        ctx = dict(phase="compose", commitments=itinerary.commitments(self.payload["question"]))
        body = design.make_request(self.payload, ctx, "compose")
        data = transform(dict(body=body,session="fixture",tries=0,label="合成任务"))
        with self.store.db(True) as db:
            db.execute("UPDATE plans SET context=? WHERE id=?",(self.store.seal(ctx),self.pid))
            db.execute("""INSERT INTO turns(id,plan,version,step,state,seq,created,updated,request,signature)
                    VALUES('old',?,1,'compose','queued',0,1,1,?,?)""",(self.pid,self.store.seal(data),fingerprint(body)))

    def test_legacy_read_busy_requeues_before_any_send_and_survives_recovery(self):
        import sqlite3
        from unittest.mock import patch
        from travel.ledger import totals
        self.queue_legacy()
        db = self.store.db
        def contentious(write=False, **kw):
            if not write:
                raise sqlite3.OperationalError("database is locked")
            return db(write, **kw)
        with patch.object(self.store,"db",contentious):
            self.assertTrue(self.executor.step())
        self.assertFalse(self.gateway.sent)
        with db() as conn:
            row = conn.execute("SELECT state,worker,error,request,due FROM turns WHERE id='old'").fetchone()
            self.assertEqual(tuple(row[:3]),("queued",None,"local_busy"))
            self.assertIsNotNone(row["request"])
        self.store.clock = lambda: row["due"]
        self.executor.recover()
        self.planner.recover()
        self.assertTrue(self.executor.step())
        self.assert_scoped()
        ledger = totals(self.store,self.pid)
        self.assertEqual([c["sent"] for c in ledger["calls"]],[False,True])
        self.assertEqual((ledger["rounds"],ledger["unknown"]),(1,0))

    def assert_invalid_unsent(self, transform):
        from travel.ledger import totals
        self.queue_legacy(transform)
        self.assertTrue(self.executor.step())
        self.executor.recover()
        self.planner.recover()
        self.assertTrue(self.planner.step())
        self.assertFalse(self.executor.step())
        self.assertFalse(self.gateway.sent)
        state = self.store.read(self.owner,self.pid)
        self.assertFalse(state["inflight"])
        self.assertEqual(state["error"],"invalid_saved_request")
        ledger = totals(self.store,self.pid)
        self.assertEqual((ledger["attempts"],ledger["rounds"],ledger["unknown"]),(1,0,0))
        self.assertFalse(ledger["calls"][0]["sent"])

    def test_ill_shaped_compose_input_is_never_sent(self):
        self.assert_invalid_unsent(lambda d: dict(d,body=dict(d["body"],input=["invalid"])))

    def test_missing_saved_body_cannot_leave_a_sending_claim(self):
        self.assert_invalid_unsent(lambda d: {"session":d["session"],"tries":0,"label":d["label"]})

    def queued_source_labels(self, question, *, allowed=None, supplements=None):
        from types import SimpleNamespace
        from travel import advisories
        from travel.executor import queued_compose
        payload = dict(self.payload, question=question+"\n本会话偏好（本次要求优先） 上次航班 MU1234，读取小红书笔记。",
                       notes=[dict(url="https://www.xiaohongshu.com/explore/ab0123456789abc012345678",title="景区",
                                   text="",filtered=False)], supplements=supplements or [])
        if allowed is None:
            allowed = advisories.permissions(SimpleNamespace(active=lambda *args: True),payload,{})
        ctx = dict(phase="compose", capabilities=allowed)
        body = design.make_request(payload,ctx,"compose")
        with self.store.db(True) as db:
            db.execute("UPDATE plans SET payload=?,context=? WHERE id=?",
                       (self.store.seal(payload),self.store.seal(ctx),self.pid))
        updated = queued_compose(self.store,dict(plan=self.pid,version=1),body)
        for name in ("model","reasoning","instructions","include"):
            self.assertEqual(updated.get(name),body.get(name))
        original = body.get("tools",[])
        self.assertEqual(updated["tools"],[t for t in original if t in updated["tools"]])
        return json.loads(updated["input"][0]["content"]), {t.get("name") for t in updated["tools"]}

    def test_old_preferences_do_not_authorize_flight_or_note_read(self):
        view, tools = self.queued_source_labels("成都两日。")
        self.assertNotIn("可直接核对的已知航班",view)
        self.assertNotIn("可读笔记编号",view)
        self.assertNotIn("read_note",tools)
        self.assertNotIn("flight",tools)
        self.assertIn("rail",tools)
        self.assertIn("上次航班",view["偏好参考，本次要求优先，不能据此确认票务"])

    def test_old_permissions_only_retain_current_flights_and_explicitly_selected_notes(self):
        view, tools = self.queued_source_labels("这次乘航班 CA1234，读取分享笔记。")
        self.assertEqual(view["可直接核对的已知航班"],["CA1234"])
        self.assertEqual(view["可读笔记编号"],[1])
        self.assertTrue({"read_note","flight"} <= tools)

    def test_old_permission_list_is_a_ceiling_even_with_more_explicit_requests(self):
        view, tools = self.queued_source_labels("航班 CA1234 以及 MU1234，读取分享笔记。",
                                               allowed={"maps": True,"flight":["MU1234"]})
        self.assertEqual(view["可直接核对的已知航班"],["MU1234"])
        self.assertNotIn("可读笔记编号",view)
        self.assertNotIn("read_note",tools)
        view, tools = self.queued_source_labels("航班 CA1234，读取分享笔记。",allowed={})
        self.assertFalse({"read_note","flight"} & tools)

    def test_negative_supplement_removes_stale_cached_permissions(self):
        view, tools = self.queued_source_labels("航班 MU1234，读取分享笔记。",
                                              allowed=dict(maps=True,flight=["MU1234"],read_note=[1]),
                                              supplements=["不要查航班，不要读笔记。"])
        self.assertFalse({"read_note","flight"} & tools)
        self.assertNotIn("可直接核对的已知航班",view)
        self.assertNotIn("可读笔记编号",view)

    def refresh_permissions(self, question, reference, *, modern=False, saved=None,
                            disabled=(), supplements=(), excerpt="", twice=False, return_step=False):
        from copy import deepcopy
        from types import SimpleNamespace
        from travel.workflow import Step
        payload = dict(self.payload, question=question, supplements=list(supplements),
                       notes=[dict(url="https://www.xiaohongshu.com/explore/ab0123456789abc012345678",
                                   title="公园", text="", filtered=False)])
        if modern:
            payload["preferences"] = reference
        else:
            payload["question"] += "\n本会话偏好（本次要求优先） " + reference
        original = deepcopy(payload)
        ctx = dict(phase="compose")
        if saved is not None:
            ctx["capabilities"] = deepcopy(saved)
        registry = SimpleNamespace(policy={"enabled":True}, fingerprints=[], limits={},
                                   enabled=lambda provider, *args: provider not in disabled)
        atlas = SimpleNamespace(tools_registry=lambda: registry)
        for i in range(2 if twice else 1):
            if excerpt and (i or not twice):
                ctx["excerpt"] = excerpt
            row = dict(id=self.pid, owner=self.owner, version=1, payload=self.store.seal(payload),
                       context=self.store.seal(ctx), result=None)
            step = Step(self.store, atlas, row, "isolated")
            self.assertTrue(step.enhanced)
            self.assertEqual(step.payload["question"], question)
            self.assertEqual(self.store.open(row["payload"]), original)
            ctx = step.ctx
        return step if return_step else ctx["capabilities"]

    def test_legacy_registry_refresh_never_undoes_an_accepted_denial(self):
        for old in (None, {}, {"maps":True}):
            caps = self.refresh_permissions("请查航班 CA1234 和读取笔记。", "不要查航班，不要读笔记。",
                                            saved=old, twice=True)
            self.assertFalse({"flight","air_options","air_fares","read_note"} & caps.keys())
            self.assertTrue(caps["maps"] and caps["rail"])

    def test_legacy_registry_cannot_enlarge_a_saved_passenger_allowlist(self):
        for old in ({"maps":True}, {"flight":["CA1234"], "air_fares":True},
                    {"flight":"CA1234", "read_note":[True], "air_options":1}, ["flight"]):
            caps = self.refresh_permissions("核对航班 CA1234 和 MU1234，读取笔记。", "少换乘。",
                                            saved=old, twice=True)
            self.assertEqual(caps.get("flight"), ["CA1234"] if "air_fares" in old else None)
            self.assertEqual(caps.get("air_fares"), True if "air_fares" in old else None)
            self.assertFalse({"read_note","air_options"} & caps.keys())
            self.assertTrue(caps["maps"])

    def test_current_selected_sources_survive_old_and_new_worker_restarts(self):
        for modern in (True,False):
            caps = self.refresh_permissions("东京两日。", "曾乘航班 MU1234。",
                supplements=["查本次航班 CA1234，读取分享笔记。"], modern=modern, twice=True,
                saved=dict(flight=["MU1234","CA1234"], read_note=[1], air_options=True))
            self.assertEqual(caps["flight"], ["CA1234"])
            self.assertEqual(caps["read_note"], [1])
            self.assertTrue(caps["air_options"] and caps["maps"])
            caps = self.refresh_permissions("东京两日。", "曾乘航班 MU1234，读取笔记。",
                modern=modern, twice=True, excerpt="已选机票，航班 CA1234。")
            self.assertEqual(caps["flight"], ["CA1234"])
            self.assertNotIn("read_note",caps)

    def test_native_current_instructions_and_disabled_providers_remain_authoritative(self):
        query = "查航班 CA1234，读取笔记。"
        caps = self.refresh_permissions(query,"不要查航班，不要读笔记。",modern=True,twice=True)
        self.assertEqual(caps["flight"], ["CA1234"])
        self.assertEqual(caps["read_note"], [1])
        for modern in (True, False):
            for kw in (dict(supplements=["不要查航班，不要读笔记。"]),
                       dict(disabled=("aviationstack","notes","tavily"))):
                caps = self.refresh_permissions(query, "曾乘航班 MU1234。", modern=modern, twice=True,
                    saved=dict(flight=["CA1234"],read_note=[1],air_options=True,air_fares=True), **kw)
                self.assertFalse({"flight","air_options","air_fares","read_note"} & caps.keys())
                self.assertTrue(caps["maps"] and caps["rail"])

    def test_old_unsent_declarations_obey_a_late_opt_out(self):
        _, names = self.queued_source_labels("航班 MU1234，读取分享笔记。",
            allowed=dict(maps=True,flight=["MU1234"],read_note=[1],air_options=True,air_fares=True),
            supplements=["不要查航班，不要读笔记。"])
        self.assertFalse({"flight","air_options","air_fares","read_note"} & names)
        self.assertIn("route",names)

    def test_refused_number_must_not_reuse_a_stale_tool_receipt(self):
        from unittest.mock import patch
        for modern in (False,True):
            step = self.refresh_permissions("只查航班 CA1234。", "曾乘航班 MU1234。", modern=modern,
                saved=dict(flight=["CA1234","MU1234"]), twice=True, return_step=True)
            for number, allowed in (("MU1234", False), ("CA1234", True)):
                args = dict(number=number, day="2030-01-02")
                item = dict(type="function_call", name="flight", call_id="flight-"+number,
                            arguments=json.dumps(args))
                step.ctx.update(phase="tools", pending=[item], fresh=False, history=[])
                with patch.object(step, "cached", return_value=({"status":"unsupported"},False)) as read, \
                     patch.object(step, "save"):
                    step.tool()
                    self.assertEqual(read.called, allowed)
