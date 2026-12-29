"""Offline image queue, disclosure, billing and race checks."""
import base64
import io
import tempfile
import unittest
from unittest.mock import Mock
from cryptography.fernet import Fernet
from PIL import Image

from travel.album import AlbumWorker, album, candidates, control, schedule
from travel.input import validate_request
from travel.store import Store, Problem, fingerprint
from test_workflow import fixture
from atlas.selection import illustration, rank
from hashlib import sha256


def sight(i, name="水乡公园"):
    return dict(id=str(i), title=name, type="SIGHTSEEING",
                point=dict(id="w"+str(i), name=name, city="佛山", lat=23, lon=113,
                           confidence="high", role="SUBJECT", crs="WGS84"))


class Album(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        stream = io.BytesIO()
        # Textured patches remain visible at the 240px review size. Sensor
        # noise alone should be rejected after downsampling.
        Image.effect_noise((240, 160), 52).resize((960, 640)).save(stream, "JPEG", quality=90)
        cls.data = stream.getvalue()

    def setUp(self):
        root = tempfile.TemporaryDirectory()
        self.addCleanup(root.cleanup)
        self.store = Store(root.name, Fernet.generate_key())
        self.store.init()
        self.user = self.store.enroll("a","client")["accountId"]
        self.model = Mock()
        self.model.artwork.return_value = self.data, {"total": 127}
        self.worker = AlbumWorker(self.store, None, self.model)
        self.worker.real = Mock(return_value={"code":"no_evidence"})
        self.worker.policy = lambda: 6
        self.n = 0

    def create(self, items=None, media="illustrated", user=None, **options):
        self.n += 1
        body = validate_request(dict(fixture(), media=media, **options))
        _, job = self.store.new(user or self.user,"a","request-"+str(self.n),body)
        pid = job["id"]
        data = dict(days=[dict(dayIndex=1,date="2027-05-12",items=items or [sight(1)])])
        result = dict(plan=data, digest=fingerprint(data), version=1, complete=True)
        with self.store.db(True) as db:
            schedule(self.store, db, pid, 1, result, body)
            db.execute("UPDATE plans SET result=?,digest=?,state='completed',auth=NULL WHERE id=?",
                       (self.store.seal(result),result["digest"],pid))
        return pid

    def action(self, pid, key, command):
        data = self.store.read(self.user, pid)
        return control(self.store, self.user, pid, key, dict(action=command, version=data["version"],
                                                            digest=data["resultDigest"]))

    def run_all(self):
        for _ in range(20):
            if not self.worker.step():
                return
        self.fail("queue did not drain")

    def test_dedup_after_restart_and_across_devices_with_same_gateway_account(self):
        pid = self.create([sight(1),dict(sight(1),id="second")])
        before = self.store.read(self.user, pid, "result")
        self.assertTrue(before["complete"])
        self.assertFalse(self.model.artwork.called)
        self.assertTrue(self.worker.step())
        self.assertEqual(self.worker.real.call_count, 1)
        self.worker.recover()
        self.run_all()
        first = album(self.store, self.user, pid)
        self.assertEqual(first["state"],"done")
        entry, = first["entries"]
        self.assertEqual(entry["kind"],"illustration")
        self.assertEqual(entry["label"],"AI 示意")
        self.assertEqual(entry["rows"],["1","second"])
        self.assertNotIn(fixture()["question"],self.model.artwork.call_args.args[1]["prompt"])
        self.assertEqual(before,self.store.read(self.user, pid, "result"))
        self.store.init()
        other = self.store.enroll("a","client2")["accountId"]
        with self.assertRaises(Problem):
            album(self.store, other, pid)
        copy = self.create([dict(sight(1),startTime="15:30")],user=other)
        self.run_all()
        self.assertTrue(album(self.store,other,copy)["entries"][0]["cached"])
        self.assertEqual(self.model.artwork.call_count,1)
        with self.store.db() as db:
            self.assertIsNone(db.execute("SELECT auth FROM albums WHERE plan=?", (pid,)).fetchone()[0])

    def test_explicit_cache_only_refresh_reuses_version_and_never_calls_online_or_art(self):
        street = sight(2)
        rows = [sight(1), street, dict(street,id="again",type="FOOD")]
        pid = self.create(items=rows,media="real")
        self.run_all()
        before = album(self.store,self.user,pid)
        self.assertEqual(before["state"],"done")
        # Simulate receipts from a preceding photo pack, leaving the
        # original itinerary, row IDs, authorisations and digest untouched.
        old = [dict(v,checkedPack="old") for v in before["entries"]]
        with self.store.db(True) as db:
            db.execute("UPDATE albums SET receipt=? WHERE plan=?",(self.store.seal(old),pid))
        self.worker.real.reset_mock()
        self.worker.atlas = Mock(spec=["photos"])
        def offline(point, *, limit, local_only):
            self.assertTrue(local_only)
            return {"photos":[{"test":"licensed"}]} if point["id"]=="w2" else {"code":"no_evidence"}
        self.worker.atlas.photos.side_effect = offline
        self.assertTrue(album(self.store,self.user,pid)["cacheEligible"])
        self.action(pid,"one","cached")
        self.action(pid,"one","cached")
        self.run_all()
        after = album(self.store,self.user,pid)
        self.assertEqual((after["digest"],after["state"],after["dispatched"]),(before["digest"],"done",0))
        self.assertFalse(after["cacheEligible"])
        self.assertEqual(len(after["entries"]),2)
        self.assertEqual(set(next(e for e in after["entries"] if e["kind"]=="photo")["rows"]),{"2","again"})
        self.assertEqual(next(e for e in after["entries"] if e["kind"]=="missing")["code"],"no_evidence")
        self.assertEqual(self.worker.atlas.photos.call_count,2)
        self.worker.real.assert_not_called()
        self.model.artwork.assert_not_called()
        with self.assertRaises(Problem):
            self.action(pid,"another","cached")
        self.assertEqual(album(self.store,self.user,pid),after)

    def test_cache_only_refresh_never_replaces_a_drawing_or_an_ambiguous_charge(self):
        pid=self.create(media="complete")
        self.model.artwork.side_effect=TimeoutError()
        self.run_all()
        before=album(self.store,self.user,pid)
        self.assertFalse(before["cacheEligible"])
        with self.assertRaises(Problem):
            self.action(pid,"older","cached")
        self.assertEqual(album(self.store,self.user,pid),before)

    def test_real_or_missing_does_not_start_generation(self):
        real = self.create()
        self.worker.real.return_value = {"photos":[dict(width=900, height=600, quality=80)]}
        self.run_all()
        self.assertEqual(album(self.store,self.user,real)["entries"][0]["kind"], "photo")
        self.worker.real.return_value = {"code":"budget"}
        self.create(media="real")
        self.run_all()
        self.assertFalse(self.model.artwork.called)
        with self.assertRaises(Problem):
            validate_request(dict(fixture(), search=False, media="illustrated"))
        self.assertEqual(validate_request(dict(fixture(), intent="revise", media="illustrated"))["media"],"real")

    def test_no_implicit_generation_with_a_previous_trip_or_attached_notes(self):
        for item in (dict(tripId="previous"), dict(baseVersion="previous"),
                     dict(notes=[dict(text="手记", title="旅途")])):
            with self.subTest(fields=list(item)):
                self.assertEqual(validate_request(dict(fixture(), media="illustrated", **item))["media"],"real")

    def test_no_fake_access_points_or_orders(self):
        items = [sight(i,n) for i,n in enumerate(("南门","站牌位置","码头","无障碍通道","A出口","机场","停车场","西侧售票口","East Gate"))]
        items.extend(dict(sight(i+20), type=t) for i,t in enumerate(("TRANSIT","TRANSPORT","NOTE","BUFFER","HOTEL")))
        items.append(dict(sight(40),point=dict(sight(40)["point"],role="VISITOR")))
        todo,_ = candidates({"days":[{"items":items}]})
        self.assertFalse(any(s["art"] for s in todo))
        self.create(items)
        self.run_all()
        self.assertFalse(self.model.artwork.called)

    def test_late_timeout_never_stalls_the_next_real_photo(self):
        self.store.clock = lambda: 1700000000
        pid = self.create([sight(1), sight(2), sight(3)], media="real")
        photo = {"width": 1200, "height": 800, "quality": 80}
        self.worker.real.side_effect = [TimeoutError(), {"photos": [photo]}, ValueError(), TimeoutError()]
        self.run_all()
        data = album(self.store, self.user, pid)
        self.assertEqual(data["state"], "queued")
        self.assertEqual([e["kind"] for e in data["entries"]], ["photo", "missing"])
        self.store.clock = lambda: 1700000008
        self.run_all()
        final = album(self.store, self.user, pid)
        self.assertEqual(final["state"], "done")
        self.assertEqual([e.get("code") for e in final["entries"]], [None,"invalid_media","network"])
        self.assertEqual(self.worker.real.call_count, 4)
        self.model.artwork.assert_not_called()

    def test_haikou_and_named_child_sights_are_not_access_points(self):
        city = sight(1, "骑楼老街")
        city["point"]["city"] = "海口"
        parent, child = sight(2, "钟山风景区"), sight(3, "美龄宫")
        parent["point"].update(city="南京市", role="AREA")
        child["point"].update(city="南京市", kind="attraction", parentId=parent["point"]["id"])
        blocked = [dict(child, point=dict(child["point"], **case)) for case in (
            dict(role="ENTRANCE"), dict(role="AREA"), dict(kind="shop"), dict(parentId="w3"),
            dict(precision="building"), dict(confidence="low"), dict(lat=0, lon=0))]
        blocked += [dict(child, title="其他景点"), dict(city, title="骑楼老街出口"),
                    dict(city, point=dict(city["point"], city="私人住所"))]
        todo, _ = candidates({"days": [{"items": blocked}]})
        self.assertFalse(any(e["art"] for e in todo))
        pid = self.create([city, parent, child], media="complete")
        self.run_all()
        entries = album(self.store, self.user, pid)["entries"]
        self.assertEqual([e["pointId"] for e in entries], ["w1", "w2", "w3"])
        self.assertEqual(self.model.artwork.call_count, 3)
        prompts = [c.args[1]["prompt"] for c in self.model.artwork.call_args_list]
        self.assertIn("海口 · 骑楼老街", prompts[0])
        self.assertIn("南京市 · 美龄宫", prompts[2])
        self.assertNotIn("钟山", prompts[2])
        again = self.create([child], media="complete")
        self.run_all()
        self.assertTrue(album(self.store, self.user, again)["entries"][0]["cached"])
        self.assertEqual(self.model.artwork.call_count, 3)

    def test_shared_point_looks_up_once_but_never_paints_a_gate_row(self):
        visit = sight(1)
        gate = dict(visit, id="gate", title="公园检票口")
        self.worker.real.return_value = {"photos": [{"width": 640, "height": 400}]}
        for rows in ([gate, visit], [visit, gate]):
            pid = self.create(rows, media="complete")
            self.run_all()
            entries = album(self.store, self.user, pid)["entries"]
            self.assertEqual([(e["rows"], e["kind"]) for e in entries],
                             [(["gate"], "photo"), (["1"], "illustration")])
        self.worker.real.return_value = {"photos": [{"width": 960, "height": 640}]}
        pid = self.create([gate, visit], media="complete")
        self.run_all()
        entry, = album(self.store, self.user, pid)["entries"]
        self.assertEqual(entry["kind"], "photo")
        self.assertCountEqual(entry["rows"], ["1", "gate"])
        self.assertEqual(self.worker.real.call_count, 3)
        self.model.artwork.assert_called_once()

    def test_refill_distinguishes_unknown_photo_from_unknown_charge_and_keeps_weak_real(self):
        weak = {"width": 700, "height": 400, "quality": 55}
        pid = self.create([sight(1), sight(2)], media="real")
        self.worker.real.side_effect = [{"photos": [weak]}, {"code": "uncertain"},
                                        {"code": "no_evidence"}, {"code": "no_evidence"}]
        self.run_all()
        before = album(self.store, self.user, pid)
        body = dict(action="fill", version=1, digest=before["digest"])
        control(self.store, self.user, pid, "fill-once", body, "a")
        self.model.artwork.side_effect = [TimeoutError(), (self.data, {})]
        self.run_all()
        first, second = album(self.store, self.user, pid)["entries"]
        self.assertEqual((first["code"], first["photos"]), ("unknown", [weak]))
        self.assertEqual((second["kind"], second["purpose"]), ("illustration", "cover"))
        with self.assertRaisesRegex(Problem, "no_missing_sights"):
            control(self.store, self.user, pid, "fill-again", body, "a")
        self.assertEqual(self.model.artwork.call_count, 2)

    def test_weak_photo_kept_separate_from_cover_undo_never_requeues(self):
        pid = self.create()
        photo = {"width": 900, "height": 320, "quality": 64}
        self.worker.real.return_value = {"photos": [photo]}
        self.run_all()
        before, = album(self.store, self.user, pid)["entries"]
        self.assertEqual((before["kind"],before["purpose"],before["realStatus"]),("illustration","cover","weak"))
        self.assertEqual(before["photos"], [photo])
        self.store.command(self.user,"a",pid,"supplement","edit-item",dict(text="晚点出发"))
        self.store.command(self.user,"a",pid,"undo","undo-item",{})
        self.run_all()
        after = album(self.store, self.user, pid)
        self.assertEqual((after["version"],after["state"],after["entries"]), (3,"done",[before]))
        self.model.artwork.assert_called_once()
        self.worker.real.assert_called_once()
        self.store.delete(self.user,pid)
        with self.store.db() as db:
            self.assertEqual(db.execute("SELECT COUNT(*) FROM album_snapshots").fetchone()[0],0)
            self.assertEqual(tuple(db.execute("SELECT state,asset,meter FROM art_calls").fetchone()),("removed",None,None))
        self.create()
        self.run_all()
        self.model.artwork.assert_called_once()

    def test_undo_while_a_job_is_running_requires_explicit_resume(self):
        pid = self.create()
        self.worker.step()
        self.store.command(self.user, "a", pid, "supplement", "delay-arrival", dict(text="在车站停留十分钟"))
        self.store.command(self.user, "a", pid, "undo", "revert-delay", {})
        self.run_all()
        self.assertEqual(album(self.store,self.user,pid)["state"], "paused")
        self.model.artwork.assert_not_called()
        self.action(pid,"resume-after","resume")
        self.run_all()
        self.model.artwork.assert_called_once()
        self.store.revoke(self.user)
        with self.store.db() as db:
            self.assertEqual(tuple(db.execute("SELECT state,asset FROM art_calls").fetchone()),("removed",None))

    def test_pause_cancel_race_suppresses_late_asset(self):
        pid = self.create()
        self.assertEqual(self.action(pid,"pause-cmd","pause")["albumState"],"paused")
        self.run_all()
        self.assertFalse(self.worker.real.called)
        self.action(pid,"resume-cmd","resume")
        self.worker.step()
        def delayed(*args):
            self.action(pid,"cancel-cmd","cancel")
            return self.data, {}
        self.model.artwork.side_effect = delayed
        self.run_all()
        self.assertEqual(album(self.store,self.user,pid)["entries"],[])
        self.assertEqual(self.action(pid,"cancel-cmd","cancel")["albumState"],"cancelled")
        self.assertTrue(self.store.read(self.user,pid,"result")["complete"])

    def test_deleted_or_revised_plan_does_not_receive_late_response(self):
        for action in ("delete", "supplement"):
            pid = self.create([sight(self.n+10)])
            self.worker.step()
            def delayed(*args):
                if action=="delete":
                    self.store.delete(self.user,pid)
                else:
                    self.store.command(self.user,"a",pid,action,"edit-item",dict(text="下午去博物馆"))
                return self.data, {}
            self.model.artwork.side_effect = delayed
            self.run_all()
            with self.assertRaises(Problem):
                album(self.store,self.user,pid)
            if action=="delete":
                with self.store.db() as db:
                    self.assertEqual(tuple(db.execute("SELECT state,asset FROM art_calls").fetchone()), ("removed",None))

    def test_ambiguous_send_is_not_retried(self):
        self.model.artwork.side_effect = TimeoutError()
        first = self.create([sight(1), sight(2), sight(3)])
        self.run_all()
        self.assertEqual([i["code"] for i in album(self.store,self.user,first)["entries"]],
                         ["unknown","withheld","withheld"])
        self.worker.recover()
        pid = self.create()
        self.run_all()
        self.assertEqual(self.model.artwork.call_count,1)
        self.assertEqual(album(self.store,self.user,pid)["entries"][0]["code"],"uncertain")

    def test_legacy_inline_album_honours_its_original_consent(self):
        pid = self.create([sight(i) for i in range(5)])
        self.run_all()
        self.assertEqual(self.model.artwork.call_count,3)
        self.assertEqual([x.get("purpose") for x in album(self.store,self.user,pid)["entries"]
                         if x["kind"] == "illustration"],["cover","stop","stop"])
        other = self.create([sight(12)])
        self.run_all()
        self.assertEqual(album(self.store,self.user,other)["entries"][0]["kind"], "illustration")
        self.assertEqual(self.model.artwork.call_count,4)

    def test_priority_ranks_visits_before_drawing_and_exposes_remaining(self):
        rows = [dict(sight(i), durationMinutes=m) for i, m in enumerate((15, 90, 155, 45, 30))]
        rows[-1].update(locked=True)
        pid = self.create(rows, media="priority")
        self.assertEqual(album(self.store, self.user, pid)["estimatedNew"], 3)
        for _ in rows:
            self.assertTrue(self.worker.step())
        self.assertFalse(self.model.artwork.called)
        self.worker.step()
        part = album(self.store, self.user, pid)
        self.assertEqual((part["estimatedNew"], part["dispatched"], part["pending"]), (2, 1, 2))
        self.action(pid, "halt", "pause")
        self.worker.recover()
        self.assertFalse(self.worker.step())
        self.action(pid, "go", "resume")
        self.run_all()
        data = album(self.store, self.user, pid)
        self.assertEqual([e["pointId"] for e in data["entries"] if e.get("separate")], ["w4","w2","w1"])
        self.assertEqual((data["dispatched"], data["estimatedNew"]), (3,0))
        self.assertEqual(self.model.artwork.call_count, 3)

    def test_art_limit_reserves_unknowns_and_checks_cache_after_limit_and_on_refill(self):
        self.create([sight(6)], media="complete")
        self.run_all()
        self.model.artwork.side_effect = TimeoutError()
        pid = self.create([sight(2), sight(3), sight(6)], media="complete", artLimit=1)
        self.assertEqual(album(self.store, self.user, pid)["estimatedNew"], 1)
        self.run_all()
        data = album(self.store, self.user, pid)
        self.assertEqual([e.get("code") for e in data["entries"]], ["unknown","budget",None])
        self.assertTrue(data["entries"][2]["cached"])
        self.assertEqual((data["artLimit"], data["unconfirmed"], data["dispatched"]), (1,1,1))
        self.worker.recover()
        control(self.store, self.user, pid, "manual", dict(action="fill", version=1, digest=data["digest"]), "a")
        self.run_all()
        self.assertEqual(self.model.artwork.call_count, 2)
        self.assertEqual(album(self.store, self.user, pid)["artLimit"], 1)

    def test_expiring_pixels_does_not_free_a_slot_on_a_recent_revision(self):
        from travel.store import RETENTION
        when = 1798010000
        self.store.clock = lambda: when
        pid = self.create([sight(1), sight(2)], media="complete", artLimit=1)
        self.run_all()
        when += RETENTION+30
        with self.store.db(True) as db:
            db.execute("UPDATE plans SET updated=? WHERE id=?", (when, pid))
        self.store.cleanup()
        data = album(self.store, self.user, pid)
        self.assertEqual(data["dispatched"], 1)
        with self.store.db() as db:
            self.assertEqual(tuple(db.execute("SELECT state,asset,meter FROM art_calls").fetchone()),
                             ("removed", None, None))
        body = dict(action="fill", version=1, digest=data["digest"],artLimit=9)
        control(self.store, self.user, pid, "extend", body, "a")
        self.run_all()
        self.model.artwork.assert_called_once()
        self.assertEqual(album(self.store,self.user,pid)["artLimit"],1)
        self.store.delete(self.user,pid)
        self.store.cleanup()
        with self.store.db() as db:
            self.assertEqual(db.execute("SELECT count(*) FROM art_controls").fetchone()[0],0)
            self.assertEqual(db.execute("SELECT count(*) FROM art_calls").fetchone()[0],0)

    def test_limit_types_and_consent_are_strict(self):
        for budget in (0, True, 2.5, "3", 1000, None):
            with self.assertRaises(Problem):
                validate_request(dict(fixture(), media="complete", artLimit=budget))
        for media in ("illustrated","real"):
            with self.assertRaises(Problem):
                validate_request(dict(fixture(), media=media, artLimit=2))
        body = validate_request(dict(fixture(), media="priority", artLimit=2, tripId="old"))
        self.assertEqual(body["media"], "real")
        self.assertNotIn("artLimit", body)

    def test_different_scenes_choose_a_coherent_style_but_do_not_rebuy(self):
        park = sight(1, "芳草公园")
        self.create([sight(2, "逢简水乡"), park], media="complete")
        self.run_all()
        self.create([sight(3, "星光夜市"), park], media="complete")
        self.run_all()
        prompts = [c.args[1]["prompt"] for c in self.model.artwork.call_args_list]
        self.assertEqual(len(prompts), 3)
        self.assertTrue(all("淡彩" in p and "春季" in p for p in prompts[:2]))
        self.assertIn("蓝调", prompts[2])
        self.assertNotIn("逢简水乡", prompts[1])

    def test_complete_fills_all_missing_sights_and_detaches_pixels(self):
        from travel.album import artwork
        pid = self.create([sight(i) for i in range(7)], media="complete")
        self.run_all()
        data = album(self.store,self.user,pid)
        self.assertEqual(self.model.artwork.call_count,7)
        self.assertEqual(len(data["entries"]),7)
        for entry in data["entries"]:
            self.assertTrue(entry["separate"])
            self.assertNotIn("content",entry)
        sha = data["entries"][0]["sha256"]
        image = artwork(self.store,self.user,pid,sha,data["digest"])
        self.assertEqual(sha256(base64.b64decode(image["content"])).hexdigest(),sha)
        with self.assertRaises(Problem):
            artwork(self.store,"stranger",pid,sha,data["digest"])
        with self.assertRaises(Problem):
            artwork(self.store,self.user,pid,sha,"0"*64)
        other = self.create([sight(3),sight(8)],media="complete")
        self.run_all()
        self.assertEqual(self.model.artwork.call_count,8)
        self.assertTrue(album(self.store,self.user,other)["entries"][0]["cached"])

    def test_refill_migrates_inline_images_without_rebuying_them(self):
        from travel.album import artwork
        pid = self.create([sight(i) for i in range(4)])
        self.run_all()
        before = album(self.store, self.user, pid)
        prior = [e for e in before["entries"] if "content" in e]
        self.assertEqual(len(prior), 3)
        body = dict(action="fill", version=1, digest=before["digest"])
        control(self.store, self.user, pid, "upgrade", body, "a")
        self.run_all()
        after = album(self.store, self.user, pid)
        self.assertEqual(len(after["entries"]), 4)
        self.assertTrue(all(e["separate"] and "content" not in e for e in after["entries"]))
        part = artwork(self.store, self.user, pid, prior[0]["sha256"], after["digest"])
        self.assertEqual(prior[0]["content"], part["content"])
        self.assertEqual(self.model.artwork.call_count, 4)

    def test_concurrent_plan_waits_for_inflight_image_instead_of_losing_it(self):
        self.store.clock = lambda: 1700000000
        self.create(media="complete")
        self.worker.step()
        second = self.create(media="complete")
        self.worker.step()  # both real lookups complete before either dispatch
        other = AlbumWorker(self.store, None, self.model)
        other.policy, other.real = self.worker.policy, self.worker.real

        def during_send(*args):
            self.model.artwork.side_effect = None
            other.step()  # matching pending charge
            return self.data, {}

        self.model.artwork.side_effect = during_send
        self.worker.step()
        self.assertEqual(album(self.store, self.user, second)["state"], "queued")
        self.assertFalse(other.step())
        self.store.clock = lambda: 1700000005
        self.run_all()
        entry, = album(self.store, self.user, second)["entries"]
        self.assertTrue(entry["cached"])
        self.model.artwork.assert_called_once()

    def test_already_delivered_real_only_album_can_be_filled_once(self):
        pid = self.create([sight(1),sight(2)],media="real")
        self.run_all()
        prev = album(self.store,self.user,pid)
        body = dict(action="fill", version=1, digest=prev["digest"])
        with self.assertRaises(Problem):
            control(self.store,self.user,pid,"missing-auth",body)
        for _ in range(2):
            control(self.store,self.user,pid,"explicit",body,"a")
        self.run_all()
        self.assertEqual(self.model.artwork.call_count,2)
        after = album(self.store,self.user,pid)
        self.assertEqual(len(after["entries"]),2)
        self.assertGreater(after["serial"],prev["serial"])
        with self.assertRaises(Problem):
            control(self.store,self.user,pid,"another",body,"a")
        self.assertEqual(self.store.read(self.user,pid)["version"],1)

    def test_bad_image_and_near_duplicate(self):
        self.model.artwork.return_value = b"bad", {}
        pid = self.create()
        self.run_all()
        self.assertEqual(album(self.store,self.user,pid)["entries"][0]["code"],"rejected")
        self.assertEqual(self.model.artwork.call_count,1)
        with self.assertRaises(ValueError):
            illustration(b"bad")
        folder = self.store.root/"media"
        folder.mkdir()
        def item(data):
            digest = sha256(data).hexdigest()
            (folder/(digest+".jpg")).write_bytes(data)
            return dict(width=960, height=640, sha256=digest)
        empty = io.BytesIO()
        Image.new("RGB",(960,640),"black").save(empty,"JPEG")
        ranked = rank([item(empty.getvalue()),item(self.data),item(self.data+b"x")],self.store.root)
        self.assertEqual(len(ranked),1)
        self.assertIn("focus", ranked[0])
        self.assertEqual(6,len(ranked[0]["cropHints"]))
        self.assertTrue(all(.1 <= v <= .9 for v in ranked[0]["cropHints"]))

    def test_cover_comparison_is_cached_and_not_used_on_a_regular_listing(self):
        from atlas.selection import compare_thumbnails
        folder = self.store.root/"media"
        folder.mkdir()
        pictures = []
        for i in range(2):
            data=self.data+bytes([i])
            digest=sha256(data).hexdigest()
            (folder/(digest+".jpg")).write_bytes(data)
            pictures.append(dict(sha256=digest,width=960,height=640,originalSha1=str(i)*40))
        compare_thumbnails.cache_clear()
        self.assertEqual(1,len(rank(pictures,self.store.root)))
        self.assertEqual(0,compare_thumbnails.cache_info().misses)
        for _ in range(2):
            first,=rank(pictures,self.store.root,feature=True,primary="1"*40)
            self.assertEqual("1"*40,first["originalSha1"])
        self.assertEqual(1,compare_thumbnails.cache_info().misses)
        self.assertEqual(1,compare_thumbnails.cache_info().hits)
