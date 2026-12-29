"""Billing tombstones must outlive images for old albums still in use."""
from tempfile import TemporaryDirectory
from unittest import TestCase
from cryptography.fernet import Fernet

from test_album85 import sight
from test_workflow import fixture
from travel.album import reserve, schedule
from travel.input import validate_request
from travel.store import RETENTION, Store, fingerprint


class ArtUpgrade90(TestCase):
    def setUp(self):
        root = TemporaryDirectory()
        self.addCleanup(root.cleanup)
        self.now = 1798549000
        self.s = Store(root.name, Fernet.generate_key(),lambda:self.now)
        self.s.init()
        self.user = self.s.enroll("fixture","client")["accountId"]
        self.payload = validate_request(dict(fixture(), media="illustrated"))
        _, item = self.s.new(self.user,"fixture","old-album",self.payload)
        self.pid = item["id"]
        self.job = self.s.scope("art-plan",self.pid)
        self.request = {"prompt":"synthetic"}
        data = dict(days=[dict(dayIndex=1,date="2027-05-12",items=[sight(1)])])
        result = dict(plan=data,digest=fingerprint(data),version=1,complete=True)
        with self.s.db(True) as db:
            schedule(self.s,db,self.pid,1,result,self.payload)
            db.execute("UPDATE plans SET result=?,digest=?,state='completed',auth=NULL WHERE id=?",
                       (self.s.seal(result),result["digest"],self.pid))
            db.execute("UPDATE albums SET state='paused' WHERE plan=?",(self.pid,))
            # 8.5 databases have albums and calls, but no art_controls row.
            db.execute("DELETE FROM art_controls WHERE plan=?",(self.pid,))

    def test_old_unconfirmed_call_cannot_be_rebought_after_retention(self):
        with self.s.db(True) as db:
            signature, hit = reserve(self.s,db,"actor",self.job,self.request)
            self.assertTrue(signature)
            self.assertIsNone(hit)
            db.execute("UPDATE art_calls SET state='unknown',asset=?,meter=? WHERE signature=?",
                       (self.s.seal({"old":"asset"}),self.s.seal({"total":5}),signature))
        self.now += RETENTION+1
        with self.s.db(True) as db:
            db.execute("UPDATE plans SET updated=? WHERE id=?",(self.now,self.pid))
        self.s.init()
        self.s.init()
        self.s.cleanup()
        with self.s.db(True) as db:
            self.assertEqual(reserve(self.s,db,"actor",self.job,self.request),(None,{"code":"removed"}))
            self.assertEqual(tuple(db.execute("SELECT state,asset,meter FROM art_calls").fetchone()),
                             ("removed",None,None))
        self.s.delete(self.user,self.pid)
        self.s.cleanup()
        with self.s.db() as db:
            self.assertEqual(db.execute("SELECT count(*) FROM art_controls").fetchone()[0],0)
            self.assertEqual(db.execute("SELECT count(*) FROM art_calls").fetchone()[0],0)

    def test_upgrade_keeps_old_paused_authorization_and_existing_ceiling(self):
        self.s.init()
        with self.s.db(True) as db:
            self.assertEqual(db.execute("SELECT count(*) FROM art_controls WHERE job=?",(self.job,)).fetchone()[0],1)
            db.execute("UPDATE art_controls SET cap=1 WHERE plan=?",(self.pid,))
        self.s.init()
        with self.s.db() as db:
            self.assertEqual(db.execute("SELECT cap FROM art_controls WHERE job=?",(self.job,)).fetchone()[0],1)
            self.assertEqual(db.execute("SELECT state FROM albums WHERE plan=?",(self.pid,)).fetchone()[0],"paused")
            self.assertEqual(db.execute("SELECT count(*) FROM art_calls").fetchone()[0],0)

    def test_saved_album_waiting_for_undo_also_keeps_the_marker(self):
        self.s.command(self.user,"fixture",self.pid,"supplement","next-plan",{"text":"再加半天"})
        self.s.init()
        with self.s.db() as db:
            self.assertEqual(db.execute("SELECT count(*) FROM albums").fetchone()[0],0)
            self.assertEqual(db.execute("SELECT count(*) FROM album_snapshots").fetchone()[0],1)
            self.assertEqual(db.execute("SELECT count(*) FROM art_controls WHERE job=?",(self.job,)).fetchone()[0],1)
