"""Offline preflight regression. No service, real configuration or installer is run."""
from contextlib import closing
from io import StringIO
import json
from pathlib import Path
import shutil
import sqlite3
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from deploy import preflight


HERE = Path(__file__).resolve().parent
SERVER = HERE.parent


class DeploymentTests(unittest.TestCase):
    def setUp(self):
        sandbox = TemporaryDirectory()
        self.addCleanup(sandbox.cleanup)
        self.base = Path(sandbox.name)
        self.state = self.base / "synthetic.sqlite"
        self.script = HERE / "preflight.py"

    def sql(self, script):
        with closing(sqlite3.connect(self.state)) as db:
            db.executescript(script)

    def stage(self):
        for directory in ("travel", "atlas"):
            target = self.base / directory
            target.mkdir()
            for src in (SERVER / directory).glob("*.py"):
                shutil.copyfile(src, target / src.name)
        self.sql("pragma user_version=1;create table poi(id);")
        self.state.rename(self.base / "catalogue.sqlite")
        (self.base / "manifest.json").write_text(json.dumps(dict(version=1, points=0, labels=0,
            tiles=0, photos=0, osmAt="synthetic")), encoding="utf-8")

    def inspect(self, expected):
        output = subprocess.run([sys.executable, "-B", "-", "package", str(self.base), str(self.base)],
            cwd=self.base, input=self.script.read_bytes(), capture_output=True, timeout=20)
        self.assertEqual(expected, output.returncode, output.stdout + output.stderr)
        self.assertNotIn(str(self.base).encode(), output.stdout + output.stderr)
        self.assertFalse((self.base / "travel.sqlite3").exists())
        return output.stdout + output.stderr

    def test_staged_package_uses_actual_service_and_offline_airports(self):
        self.stage()
        shutil.copyfile(SERVER / "travel" / "airports.tsv", self.base / "travel" / "airports.tsv")
        self.assertIn(b"package ready, airports", self.inspect(0))

    def test_bad_image_pack_fails_before_activation(self):
        self.stage()
        shutil.copyfile(SERVER / "travel" / "airports.tsv", self.base / "travel" / "airports.tsv")
        pack = self.base / "atlas" / "photo-pack"
        pack.mkdir()
        (pack / "index.json").write_text('{"version":1,"entries":[],"checksum":"short"}')
        self.assertIn(b"preflight:", self.inspect(1))

    def test_missing_or_truncated_airports_is_not_a_legacy_installation(self):
        self.stage()
        self.assertIn(b"incomplete_tools", self.inspect(1))
        (self.base / "travel" / "airports.tsv").write_bytes(b"AAA\tCN\t3\t11\t11\ttest\n")
        self.assertIn(b"airport_index_invalid", self.inspect(1))

    def test_stage_does_not_provision_seal_or_rewrite_existing_credentials(self):
        installer = (HERE / "stage.sh").read_text("utf-8")
        self.assertNotIn("/etc/along-travel/seal", installer)
        self.assertNotIn("generate_key", installer)
        self.assertNotIn("install -d -m 0700 /etc/along-travel", installer)
        self.assertIn('install -m 0644 "$src/travel/airports.tsv"', installer)

    def test_rollback_keeps_inflight_and_resumable_plans(self):
        self.sql("create table plans(state,lease);create table turns(state);")
        preflight.rollback(self.state, 100)
        for state in ("queued", "running", "paused", "pause_requested", "stopping", "waiting", "partial"):
            with self.subTest(state=state):
                self.sql(f"delete from plans; insert into plans values('{state}',null);")
                with self.assertRaisesRegex(preflight.CheckFailed, "idle_queue"):
                    preflight.rollback(self.state, 100)
        self.sql("update plans set state='completed', lease='in-flight';")
        with self.assertRaises(preflight.CheckFailed):
            preflight.rollback(self.state, 100)
        self.sql("update plans set lease=null;insert into turns values('sending');")
        with self.assertRaises(preflight.CheckFailed):
            preflight.rollback(self.state, 100)
        self.sql("""update turns set state='completed';create table dispatch(outcome,expires);
                    insert into dispatch values ('sent',105);""")
        with self.assertRaises(preflight.CheckFailed):
            preflight.rollback(self.state, 100)
        before = self.state.read_bytes()
        preflight.rollback(self.state, 106)
        self.assertEqual(self.state.read_bytes(), before)

    def test_rollback_waits_for_resumable_albums_and_outstanding_art(self):
        self.sql("""create table plans(state,lease);create table turns(state);
                    create table albums(state,lease,auth);create table art_calls(state);
                    insert into plans values('completed',null);
                    insert into albums values('done',null,null);""")
        preflight.rollback(self.state, 100)
        for state in ("queued", "working", "paused"):
            with self.subTest(state=state):
                self.sql(f"update albums set state='{state}';")
                with self.assertRaisesRegex(preflight.CheckFailed, "idle_queue"):
                    preflight.rollback(self.state, 100)
        self.sql("update albums set state='cancelled'; insert into art_calls values('sent');")
        with self.assertRaisesRegex(preflight.CheckFailed, "idle_queue"):
            preflight.rollback(self.state, 100)
        self.sql("update art_calls set state='unknown';")
        before = self.state.read_bytes()
        preflight.rollback(self.state, 100)
        self.assertEqual(self.state.read_bytes(), before)

    def test_legacy_rollback_refuses_scheduled_paused_or_leased_reviews(self):
        self.sql("""create table plans(state,lease);create table turns(state);
                    create table preflight(state,lease);
                    insert into plans values('completed',null);
                    insert into preflight values('active',null);""")
        for fields in ("state='active'", "state='paused'", "state='done',lease='worker'"):
            with self.subTest(fields=fields):
                self.sql("update preflight set " + fields)
                before = self.state.read_bytes()
                with self.assertRaisesRegex(preflight.CheckFailed, "idle_queue"):
                    preflight.rollback(self.state, 100)
                self.assertEqual(self.state.read_bytes(), before)
        self.sql("update preflight set state='done',lease=null")
        preflight.rollback(self.state, 100)

    def test_legacy_rollback_preserves_caps_and_active_plan_dispatch_markers(self):
        self.sql("""create table plans(state,lease);create table turns(state);
                    create table art_calls(state,job);create table art_controls(job,cap);
                    insert into plans values('completed',null);
                    insert into art_controls values('kept',1);""")
        # An old fill would ignore the per-plan cap, even before the first send.
        with self.assertRaisesRegex(preflight.CheckFailed, "idle_queue"):
            preflight.rollback(self.state, 100)
        self.sql("update art_controls set cap=null;")
        preflight.rollback(self.state, 100)
        for state in ("ready","rejected","unknown","removed"):
            with self.subTest(state=state):
                self.sql(f"delete from art_calls;insert into art_calls values('{state}','kept');")
                before = self.state.read_bytes()
                with self.assertRaisesRegex(preflight.CheckFailed, "idle_queue"):
                    preflight.rollback(self.state, 100)
                self.assertEqual(self.state.read_bytes(),before)
        # A deleted plan no longer owns the billing marker.
        self.sql("delete from art_controls;")
        preflight.rollback(self.state, 100)

    def test_legacy_rollback_checks_an_album_hidden_behind_undo(self):
        self.sql("""create table plans(state,lease);create table turns(state);
                    create table album_snapshots(state,authorized);
                    insert into plans values('completed',null);""")
        for state,authorized in (("queued",1),("paused",1),("working",0),("done",1)):
            with self.subTest(state=state,authorized=authorized):
                self.sql(f"delete from album_snapshots;insert into album_snapshots values('{state}',{authorized});")
                before = self.state.read_bytes()
                with self.assertRaisesRegex(preflight.CheckFailed, "idle_queue"):
                    preflight.rollback(self.state, 100)
                self.assertEqual(self.state.read_bytes(),before)
        self.sql("update album_snapshots set state='done',authorized=0;")
        preflight.rollback(self.state, 100)

    def test_legacy_rollback_rejects_unrecognized_or_missing_states(self):
        self.sql("""create table plans(state,lease);create table turns(state);
                    create table albums(state,lease,auth);create table art_calls(state);
                    create table dispatch(outcome,expires);""")
        for table,values in (("turns","null"),("turns","'reserving'"),("plans","null,null"),
                             ("albums","null,null,null"),("art_calls","'preparing'"),
                             ("dispatch","'sent',null")):
            with self.subTest(table=table,values=values):
                self.sql(f"insert into {table} values({values});")
                with self.assertRaisesRegex(preflight.CheckFailed, "idle_queue"):
                    preflight.rollback(self.state, 100)
                self.sql(f"delete from {table};")
        self.sql("""insert into turns values('completed'),('failed'),('aborted'),('unknown');
                    insert into art_calls values('removed'),('unknown');""")
        preflight.rollback(self.state, 100)

    def test_only_both_new_worker_heartbeats_can_admit_the_api(self):
        self.sql("create table beats(role,stamp);insert into beats values('executor',98),('planner',101);")
        for since, now in ((100, 101), (95, 145), (95, 92)):
            with self.assertRaisesRegex(preflight.CheckFailed, "waiting_for_workers"):
                preflight.workers(self.state, since, now)
        self.sql("update beats set stamp=103;")
        preflight.workers(self.state, 100, 105)

    def test_provider_probe_redacts_details_and_does_not_open_a_socket(self):
        class Synthetic:
            errors = {"demo": "DO_NOT_PRINT"}

            @staticmethod
            def enabled(name, operation=None):
                return name in ("geoapify", "rail") and operation in (None, "poi", "timetable")

        allowed = {"demo", "geoapify", "rail"}
        with patch("sys.stdout", new=StringIO()) as out, patch("socket.socket") as dial:
            preflight.check_providers(Synthetic(), allowed, ["geoapify.poi"], self.base)
            with self.assertRaises(preflight.CheckFailed):
                preflight.check_providers(Synthetic(), allowed, ["geoapify.walk"], self.base)
            (self.base / "rail.sock").touch()
            with self.assertRaises(preflight.CheckFailed):
                preflight.check_providers(Synthetic(), allowed, ["rail.timetable"], self.base)
            dial.assert_not_called()
            self.assertNotIn("DO_NOT_PRINT", out.getvalue())
            self.assertIn("configuration_issues 1", out.getvalue())

    def test_missing_state_does_not_create_a_database(self):
        with self.assertRaises(preflight.CheckFailed):
            preflight.rollback(self.state, 100)
        self.assertFalse(self.state.exists())


if __name__ == "__main__":
    unittest.main()
