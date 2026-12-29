"""Transactional outbox. Only opaque ids, phases and counts are plaintext."""
import hashlib
import hmac
import json
import re
import secrets
import shutil
import sqlite3
import time
from contextlib import contextmanager
from pathlib import Path

from cryptography.fernet import Fernet

from .ledger import snapshot

RETENTION = 7 * 86400
LIMIT = 24 * 1024 * 1024
FINAL = {"completed", "partial", "cancelled", "failed", "unknown"}
LOCKED = {"paused", "pause_requested", "stopping", "waiting"}
ACTIVE = {"queued", "running", "pause_requested", "paused", "stopping", "waiting"}
ACTIONS = {"cancel", "pause", "resume", "supplement", "undo"}
KEY = re.compile(r"[A-Za-z0-9_.:~-]{8,128}")
VERSION = 1
# Polling and list requests must not load a trip's encrypted media, draft, or
# model history. The result column is a presence flag in this projection.
SUMMARY = ("id,owner,idem,sig,state,created,updated,version,stage,message,meta,"
           "digest,error,lease,expires,(result IS NOT NULL) AS result")


def encode(value, canonical=False):
    return json.dumps(value, ensure_ascii=False, sort_keys=canonical, separators=(",", ":"),
                      allow_nan=False).encode()


def fingerprint(value):
    return hashlib.sha256(encode(value, True)).hexdigest()


def now():
    return int(time.time())


class Problem(Exception):
    def __init__(self, status, code):
        super().__init__(code)
        self.status, self.code = status, code


def require(condition, status=400, code="invalid_request"):
    if not condition:
        raise Problem(status, code)


class Obsolete(Exception):
    """The user has superseded the running step. Discard any late callback."""


def busy(error):
    # sqlite_errorcode on 3.11+ includes the extended result in its high bits.
    code = getattr(error, "sqlite_errorcode", None)
    if code is not None:
        return code & 255 in (5, 6)
    return str(error).lower() in ("database is locked", "database table is locked", "database is busy")


def permissions(body):
    return dict(search=bool(body.get("search")), routes=bool(body.get("search") and body.get("routes")),
                model=body.get("model", "auto"), intent=body.get("intent", "plan"))


class Store:
    def __init__(self, directory, key, clock=now):
        self.root = Path(directory)
        self.path = self.root / "travel.sqlite3"
        self.box = Fernet(key)
        self.scope_key = hmac.digest(key, b"along-travel/v1/principals", "sha256")
        self.clock = clock
        self.root.mkdir(parents=True, exist_ok=True)

    def seal(self, value):
        return self.box.encrypt(encode(value))

    def open(self, value, default=None):
        return json.loads(self.box.decrypt(value)) if value else default

    def scope(self, *parts):
        return hmac.new(self.scope_key, encode(parts), "sha256").hexdigest()

    @contextmanager
    def db(self, write=False, *, timeout=8):
        db = sqlite3.connect(self.path, timeout=timeout, isolation_level=None)
        db.row_factory = sqlite3.Row
        try:
            db.execute("PRAGMA foreign_keys=ON")
            db.execute("PRAGMA secure_delete=ON")
            db.execute("PRAGMA synchronous=FULL")
            db.execute("BEGIN IMMEDIATE" if write else "BEGIN")
            yield db
            db.commit()
        finally:
            db.close()

    @contextmanager
    def keep_wal(self):
        """Keep WAL open between polls. No snapshot, transaction or shared connection."""
        anchor = sqlite3.connect(self.path, timeout=8, isolation_level=None)
        try:
            anchor.execute("SELECT count(*) FROM beats").fetchone()
            yield
        finally:
            anchor.close()

    def init(self):
        with self.db(True) as db:
            version = db.execute("PRAGMA user_version").fetchone()[0]
            if version not in (0, VERSION):
                raise RuntimeError("unsupported schema")
            db.executescript("""
            PRAGMA journal_mode=WAL;
            BEGIN IMMEDIATE;
            CREATE TABLE IF NOT EXISTS accounts(
                id TEXT PRIMARY KEY, binding TEXT UNIQUE NOT NULL, bearer TEXT NOT NULL,
                token TEXT UNIQUE NOT NULL, created INTEGER, revoked INTEGER, last_run INTEGER DEFAULT 0);
            CREATE TABLE IF NOT EXISTS plans(
                id TEXT PRIMARY KEY, owner TEXT NOT NULL REFERENCES accounts(id),
                idem TEXT NOT NULL, sig TEXT NOT NULL, state TEXT NOT NULL,
                created INTEGER NOT NULL, updated INTEGER NOT NULL,
                version INTEGER DEFAULT 1, stage TEXT NOT NULL, message BLOB, meta BLOB,
                payload BLOB, auth BLOB, context BLOB, result BLOB, digest TEXT, error TEXT,
                due REAL DEFAULT 0, attempt INTEGER DEFAULT 0,
                lease TEXT, expires INTEGER, UNIQUE(owner,idem));
            CREATE INDEX IF NOT EXISTS ready ON plans(state,due);
            CREATE INDEX IF NOT EXISTS owned ON plans(owner,created);
            CREATE TABLE IF NOT EXISTS attachments(
                plan TEXT PRIMARY KEY REFERENCES plans(id) ON DELETE CASCADE, images BLOB NOT NULL);
            CREATE TABLE IF NOT EXISTS retired(
                idem TEXT PRIMARY KEY, expires INTEGER NOT NULL);
            CREATE TABLE IF NOT EXISTS events(
                seq INTEGER PRIMARY KEY AUTOINCREMENT, plan TEXT REFERENCES plans(id) ON DELETE CASCADE,
                ts INTEGER NOT NULL, kind TEXT NOT NULL, message BLOB, version INTEGER NOT NULL);
            CREATE INDEX IF NOT EXISTS timeline ON events(plan,seq);
            CREATE TABLE IF NOT EXISTS commands(
                plan TEXT REFERENCES plans(id) ON DELETE CASCADE, idem TEXT, sig TEXT,
                PRIMARY KEY(plan,idem));
            CREATE TABLE IF NOT EXISTS snapshots(
                plan TEXT REFERENCES plans(id) ON DELETE CASCADE, version INTEGER, result BLOB, changes BLOB,
                PRIMARY KEY(plan,version));
            CREATE TABLE IF NOT EXISTS turns(
                id TEXT PRIMARY KEY, plan TEXT REFERENCES plans(id) ON DELETE CASCADE,
                version INTEGER, step TEXT, state TEXT, seq INTEGER, created INTEGER, updated INTEGER,
                request BLOB, reply BLOB, meter BLOB, worker TEXT, due INTEGER DEFAULT 0,
                signature TEXT, error TEXT, UNIQUE(plan,version,step,seq));
            CREATE INDEX IF NOT EXISTS turn_queue ON turns(state,due,created);
            CREATE TABLE IF NOT EXISTS tools(
                plan TEXT REFERENCES plans(id) ON DELETE CASCADE, version INTEGER, op TEXT,
                call_id TEXT, sig TEXT, answer BLOB, ts INTEGER, PRIMARY KEY(plan,version,op,call_id));
            CREATE INDEX IF NOT EXISTS tool_cache ON tools(plan,op,sig);
            CREATE TABLE IF NOT EXISTS beats(role TEXT PRIMARY KEY, stamp INTEGER, execution TEXT);
            PRAGMA user_version=1;
            COMMIT;
            """)
        from .quota import SCHEMA
        from .album import SCHEMA as ALBUM
        from .preflight import SCHEMA as PREFLIGHT
        with self.db(True) as db:
            db.executescript("BEGIN IMMEDIATE;" + SCHEMA + ALBUM + PREFLIGHT + "COMMIT;")
        # Pre-release clients may need to rediscover jobs after a power loss.
        # Backfill consent using the original encrypted request only.
        with self.db(True) as db:
            for row in db.execute("SELECT id,meta FROM plans").fetchall():
                # 8.5 albums predate art_controls. Keep the dispatch marker
                # while their plan exists, including a snapshot pending undo.
                # This never grants permission or changes an existing limit.
                db.execute("""INSERT INTO art_controls(plan,job)
                              SELECT ?1,?2 WHERE EXISTS(SELECT 1 FROM art_calls WHERE job=?2)
                              OR EXISTS(SELECT 1 FROM albums WHERE plan=?1 AND auth IS NOT NULL)
                              OR EXISTS(SELECT 1 FROM album_snapshots WHERE plan=?1 AND authorized=1)
                              ON CONFLICT(plan) DO NOTHING""",
                           (row["id"], self.scope("art-plan",row["id"])))
                meta = self.open(row["meta"])
                if "search" not in meta:
                    payload = db.execute("SELECT payload FROM plans WHERE id=?", (row["id"],)).fetchone()[0]
                    meta.update(permissions(self.open(payload, {})))
                    db.execute("UPDATE plans SET meta=? WHERE id=?", (self.seal(meta), row["id"]))

    def enroll(self, auth, client):
        binding = self.scope("client", auth, client)
        # Replaying the initial handshake only returns the same account with the same
        # randomly generated secret (256 bits). It never grants access to another account.
        token = self.scope("access", binding)
        with self.db(True) as db:
            row = db.execute("SELECT * FROM accounts WHERE binding=?", (binding,)).fetchone()
            if row:
                require(row["revoked"] is None, 403, "revoked")
                owner = row["id"]
            else:
                stamp = self.clock()
                actor = self.scope("bearer", auth)
                count = db.execute("SELECT COUNT(*) FROM accounts WHERE bearer=? AND created>?",
                                   (actor, stamp - 3600)).fetchone()[0]
                require(count < 64, 429, "enrollment_limit")
                owner = "usr_" + secrets.token_hex(16)
                db.execute("INSERT INTO accounts(id,binding,bearer,token,created) VALUES(?,?,?,?,?)",
                           (owner, binding, actor, self.scope("access-hash", token), stamp))
        return {"accountId": owner, "accessToken": token, "retentionDays": RETENTION // 86400}

    def identify(self, auth, client, token):
        with self.db() as db:
            r = db.execute("SELECT * FROM accounts WHERE binding=?",
                           (self.scope("client", auth, client),)).fetchone()
            require(r and hmac.compare_digest(r["token"], self.scope("access-hash", token)),
                    401, "unauthorized")
            require(r["revoked"] is None, 403, "revoked")
            return r["id"]

    def revoke(self, owner):
        from .album import forget_art
        with self.db(True) as db:
            db.execute("UPDATE accounts SET revoked=? WHERE id=?", (self.clock(), owner))
            for row in db.execute("SELECT id FROM plans WHERE owner=?", (owner,)).fetchall():
                forget_art(self, db, row[0])
            db.execute("DELETE FROM plans WHERE owner=?", (owner,))
        return {"revoked": True}

    def publish(self, db, pid, kind, message, stage=None):
        stamp = self.clock()
        value = self.seal(message[:480])
        db.execute("UPDATE plans SET updated=?,message=?,stage=COALESCE(?,stage) WHERE id=?",
                   (stamp, value, stage, pid))
        db.execute("INSERT INTO events(plan,ts,kind,message,version) SELECT id,?,?,?,version FROM plans WHERE id=?",
                   (stamp, kind, value, pid))

    def new(self, owner, auth, idem, body, sig=None):
        require(KEY.fullmatch(idem), 400, "idempotency_required")
        signature = sig or fingerprint(body)
        index = self.scope("idem", owner, idem)
        stamp = self.clock()
        with self.db(True) as db:
            old = db.execute("SELECT "+SUMMARY+" FROM plans WHERE owner=? AND idem=?", (owner, index)).fetchone()
            require(not db.execute("SELECT 1 FROM retired WHERE idem=?", (index,)).fetchone(), 410, "deleted")
            if old:
                require(old["sig"] == signature, 409, "idempotency_conflict")
                return 200, self.view(db, old)
            require(db.execute("SELECT 1 FROM accounts WHERE id=? AND revoked IS NULL", (owner,)).fetchone(),
                    403, "revoked")
            count, all_count = db.execute(
                "SELECT COALESCE(SUM(owner=?),0),COUNT(*) FROM plans WHERE state IN (?,?,?,?,?,?)",
                (owner, *ACTIVE)).fetchone()
            require(count < 8 and all_count < 48, 429, "queue_full")
            require(shutil.disk_usage(self.root).free > 2 * 1024**3
                    and self.path.stat().st_size < 4 * 1024**3, 507, "storage_full")
            pid = "pln_" + secrets.token_hex(16)
            meta = {k: body.get(k) or "" for k in ("sessionId", "tripId", "baseVersion")}
            meta.update(permissions(body))
            # The two encrypted records commit together, before the acknowledgement.
            images = body.get("images")
            payload = dict(body, images=[], imageCount=len(images)) if images else body
            db.execute("""INSERT INTO plans(id,owner,idem,sig,state,created,updated,stage,meta,payload,auth,context)
                          VALUES(?,?,?,?,'queued',?,?,'accepted',?,?,?,?)""",
                       (pid, owner, index, signature, stamp, stamp, self.seal(meta), self.seal(payload),
                        self.seal(auth), self.seal({"phase": "start"})))
            if images:
                db.execute("INSERT INTO attachments VALUES(?,?)", (pid, self.seal(images)))
            self.publish(db, pid, "accepted", "任务与资料已保存，可以关机")
            return 202, self.view(db, self.fetch(db, owner, pid, summary=True))

    def load_images(self, db, pid, count):
        row = db.execute("SELECT images FROM attachments WHERE plan=?", (pid,)).fetchone()
        require(row, 503, "missing_attachment")
        images = self.open(row["images"])
        require(isinstance(images, list) and len(images) == count, 503, "missing_attachment")
        return images

    def recover_prose(self, reply, version, *, completed=False):
        """Recover public prose only. This is never an adoptable plan."""
        saved = self.open(reply, {})
        if completed:
            # The executor has replaced its excerpt with a final public reply.
            # A tool call, clarification or unvalidated schedule is not a draft.
            from .gateway import public_source
            from .plan import readable, source_list
            text = readable(saved.get("text"))
            if saved.get("calls") or not text or text.lstrip("* ").startswith("请补充"):
                return None
            refs = (ref for raw in saved.get("citations", ()) if (ref := public_source(raw)))
            saved = dict(excerpt=text, citations=list(source_list(refs, [])))
        prose = saved.get("excerpt")
        if not prose:
            return None
        plan = {"tripName": "未完成的攻略", "days": []}
        return dict(version=version, digest=fingerprint(plan), plan=plan, guide=prose, complete=False,
                    changes=[], sources=saved.get("citations", []),
                    notes=["这段文字在生成过程中保存，日程尚未校验。请勿依据未确认的时间购票。"])

    def inline_images(self):
        """Offline downgrade only. No other process may accept requests during it."""
        with self.db(True) as db:
            for row in db.execute("SELECT p.id,p.payload FROM plans p JOIN attachments a ON a.plan=p.id"):
                body = self.open(row["payload"])
                body["images"] = self.load_images(db, row["id"], body.pop("imageCount"))
                db.execute("UPDATE plans SET payload=? WHERE id=?", (self.seal(body), row["id"]))
            db.execute("DELETE FROM attachments")

    def fetch(self, db, owner, pid, summary=False):
        columns = SUMMARY if summary else "*"
        row = db.execute("SELECT "+columns+" FROM plans WHERE id=? AND owner=?", (pid, owner)).fetchone()
        require(row, 404, "not_found")
        return row

    def inflight(self, db, pid):
        return bool(db.execute("SELECT 1 FROM turns WHERE plan=? AND state IN ('sending','running') LIMIT 1",
                               (pid,)).fetchone())

    def view(self, db, row):
        from .album import summary
        meta = self.open(row["meta"])
        if row["state"] != "waiting":
            meta.pop("clarification", None)
        return dict(id=row["id"], status=row["state"], stage=row["stage"], version=row["version"],
                    progress=self.open(row["message"], ""), created_at=row["created"], updated_at=row["updated"],
                    error=row["error"] or "", inflight=self.inflight(db, row["id"]) or bool(row["lease"]),
                    hasResult=bool(row["result"]), resultDigest=row["digest"], **meta,
                    **(summary(db,row) if row["state"]=="completed" else {}))

    def read(self, owner, pid=None, action=None, cursor=0):
        with self.db() as db:
            if not pid:
                # Stable monotone row cursor keeps equal-second submissions on different pages.
                rows = db.execute("SELECT rowid AS n,"+SUMMARY+" FROM plans WHERE owner=? AND rowid<? ORDER BY rowid DESC LIMIT 26",
                                  (owner, cursor or (1 << 63)-1)).fetchall()
                return {"plans": [self.view(db, r) for r in rows[:25]],
                        "next": rows[24]["n"] if len(rows) > 25 else None}
            if action == "result":
                row = db.execute("SELECT result FROM plans WHERE id=? AND owner=?", (pid, owner)).fetchone()
                require(row, 404, "not_found")
                require(row["result"], 409, "not_ready")
                return self.open(row["result"])
            r = self.fetch(db, owner, pid, summary=True)
            meta = self.view(db, r)
            if action == "events":
                page = db.execute("SELECT * FROM events WHERE plan=? AND seq>? ORDER BY seq LIMIT 100",
                                  (pid, cursor)).fetchall()
                meta.update(events=[dict(seq=e["seq"], ts=e["ts"], type=e["kind"], version=e["version"],
                                        message=self.open(e["message"])) for e in page],
                            next=page[-1]["seq"] if page else cursor)
            return meta

    def delete(self, owner, pid):
        from .album import forget_art
        with self.db(True) as db:
            r = self.fetch(db, owner, pid, summary=True)
            require(r["state"] in FINAL, 409, "stop_first")
            forget_art(self, db, pid)
            db.execute("INSERT OR REPLACE INTO retired VALUES(?,?)", (r["idem"], self.clock()+RETENTION))
            db.execute("DELETE FROM plans WHERE id=? AND owner=?", (pid, owner))
        return {"deleted": True}

    def cleanup(self):
        from .quota import cleanup
        from .album import forget_art
        t = self.clock()
        with self.db(True) as db:
            cleanup(db, t)
            db.execute("DELETE FROM retired WHERE expires<?", (t,))
            for row in db.execute("""SELECT id FROM plans WHERE updated<? AND state NOT IN
                       ('running','queued','stopping','pause_requested')""", (t - RETENTION,)).fetchall():
                forget_art(self, db, row[0])
            db.execute("""INSERT OR REPLACE INTO retired SELECT idem,? FROM plans WHERE updated<? AND
                          state NOT IN ('running','queued','stopping','pause_requested')""", (t + RETENTION, t - RETENTION))
            db.execute("""DELETE FROM plans WHERE updated<? AND state NOT IN
                       ('running','queued','stopping','pause_requested')""", (t - RETENTION,))
            # Strip expired pictures and meters. Keep only an opaque dispatch
            # marker while its plan can still be resumed or rolled back.
            db.execute("""UPDATE art_calls SET asset=NULL,meter=NULL,state='removed'
                          WHERE started<? AND state!='removed'""", (t-RETENTION,))
            db.execute("""DELETE FROM art_calls WHERE started<? AND job NOT IN
                          (SELECT job FROM art_controls)""", (t-RETENTION,))
            db.execute("DELETE FROM turns WHERE plan NOT IN (SELECT id FROM plans)")
            for r in db.execute("""SELECT id,state FROM plans WHERE state IN ('pause_requested','stopping')
                          AND (lease IS NULL OR expires<?)
                          AND id NOT IN (SELECT plan FROM turns WHERE state IN ('sending','running'))""", (t,)).fetchall():
                paused = r["state"] == "pause_requested"
                state = "paused" if paused else "cancelled"
                db.execute("""UPDATE plans SET state=?,lease=NULL,expires=NULL,
                              auth=CASE WHEN ? THEN auth ELSE NULL END WHERE id=?""", (state, paused, r["id"]))
                self.publish(db, r["id"], state, "已暂停，当前结果已保存" if paused else "已停止，已有成果可查看")


    def command(self, owner, auth, pid, action, key, params):
        require(action in ACTIONS and KEY.fullmatch(key), 400, "invalid_command")
        signature = fingerprint([action, params])
        idem = self.scope("cmd", owner, pid, key)
        with self.db(True) as db:
            r = self.fetch(db, owner, pid)
            old = db.execute("SELECT sig FROM commands WHERE plan=? AND idem=?", (pid, idem)).fetchone()
            if old:
                require(old["sig"] == signature, 409, "idempotency_conflict")
                return self.view(db, r)
            status = r["state"]
            ctx = self.open(r["context"], {})
            stamp = self.clock()
            busy = self.inflight(db, pid) or bool(r["lease"] and r["expires"] >= stamp)
            if action in ("cancel", "pause"):
                require(status in ACTIVE or status == "partial" and action == "cancel", 409, "terminal")
                if action == "pause":
                    require(status not in ("stopping", "waiting"), 409, "not_running")
                pause = action == "pause"
                interrupt = not pause or params.get("interrupt") is True
                if interrupt:
                    draft = None
                    if not r["result"] and ctx.get("phase") == "compose":
                        # Match Step.turn exactly. A cancel may land after the
                        # executor's commit but before the planner reads it.
                        seq = ctx.get("turn", 0) + ctx.get("retry", 0)
                        turn = db.execute("""SELECT state,reply FROM turns WHERE plan=? AND version=?
                               AND step='compose' AND seq=? AND reply IS NOT NULL
                               AND state IN ('running','unknown','failed','completed')""",
                                          (pid, r["version"], seq)).fetchone()
                        if turn:
                            draft = self.recover_prose(turn["reply"], r["version"],
                                                       completed=turn["state"] == "completed")
                    # No replacement dispatch while a previous charge remains in flight.
                    interrupted = db.execute("""UPDATE turns SET state='aborted',request=NULL,reply=NULL
                                  WHERE plan=? AND state IN ('queued','sending','running')""", (pid,)).rowcount
                    # Record a terminal receipt even when no running turn
                    # remains to abort. Preserve existing tool accounting.
                    if draft or r["result"] and (interrupted or not pause):
                        result = draft or self.open(r["result"])
                        result["usage"] = {**(result.get("usage") or {}), **snapshot(self, db, pid)}
                        db.execute("UPDATE plans SET result=?,digest=? WHERE id=?",
                                   (self.seal(result), result["digest"], pid))
                    if pause and interrupted:
                        ctx["replayWarning"] = True
                        # Explicit restart of only the unconfirmed call, with a fresh call id.
                        ctx["retry"] = ctx.get("retry", 0) + 1
                    busy = False
                if pause:
                    state = "pause_requested" if busy else "paused"
                    msg = ("已阻止后续步骤，仍有 1 个请求在收尾" if busy else
                           "已中断，恢复时会重做未完成的步骤，可能重复计费" if interrupt and interrupted else "已暂停，进度已保存")
                else:
                    state, msg = "cancelled", "已停止新调用，保留已生成部分。上游已发生的费用可能无法撤销。"
                db.execute("""UPDATE plans SET state=?,context=?,auth=CASE WHEN ? THEN auth ELSE NULL END,
                    lease=CASE WHEN ? THEN lease ELSE NULL END,expires=CASE WHEN ? THEN expires ELSE NULL END
                    WHERE id=?""", (state, self.seal(ctx), pause, busy, busy, pid))
            elif action == "resume":
                require(status in ("paused", "partial", "waiting"), 409, "not_resumable")
                if status != "paused":
                    require(ctx.get("resumePhase"), 409, "supplement_required")
                    ctx["phase"] = ctx.pop("resumePhase")
                    ctx["retry"] = ctx.get("retry", 0) + 1
                db.execute("UPDATE plans SET state='queued',due=0,error=NULL,context=?,auth=? WHERE id=?",
                           (self.seal(ctx), self.seal(auth), pid))
                state, msg = "resumed", "将从已保存的步骤继续"
            elif action == "supplement":
                text = params.get("text", "")
                if "answerTo" in params:
                    require(status == "waiting" and type(params["answerTo"]) is int and
                            params["answerTo"] == r["version"], 409, "question_changed")
                require(isinstance(text, str) and 0 < len(text.strip()) <= 4096)
                require(status not in ("cancelled", "stopping"), 409, "stopped")
                require(r["version"] < 1000, 429, "version_limit")
                payload = self.open(r["payload"])
                edits = payload.setdefault("supplements", [])
                require(sum(map(len, edits)) + len(text) <= 32000, 413, "too_many_edits")
                db.execute("INSERT OR REPLACE INTO snapshots VALUES(?,?,?,?)",
                           (pid, r["version"], r["result"], self.seal(edits)))
                from .album import snapshot_album
                snapshot_album(db, r)
                edits.append(text.strip())
                db.execute("""UPDATE turns SET state='aborted',request=NULL,reply=NULL
                              WHERE plan=? AND state IN ('queued','running','sending')""", (pid,))
                stay = status in ("paused", "pause_requested")
                # A second edit may arrive before the first edited draft. The
                # last usable plan still anchors IDs and unmodified days.
                available = bool(r["result"]) or bool(db.execute(
                    "SELECT 1 FROM snapshots WHERE plan=? AND result IS NOT NULL LIMIT 1", (pid,)).fetchone())
                ctx = {"phase": "start", "previous": available}
                db.execute("""UPDATE plans SET state=?,version=version+1,lease=NULL,expires=NULL,due=0,
                              context=?,payload=?,auth=?,error=NULL,result=NULL,digest=NULL WHERE id=?""",
                           ("paused" if stay else "queued", self.seal(ctx), self.seal(payload), self.seal(auth), pid))
                state, msg = "supplement", "已保存补充要求" + ("，恢复时生效" if stay else "，将保留未受影响的安排")
            else:
                snap = db.execute("SELECT * FROM snapshots WHERE plan=? ORDER BY version DESC LIMIT 1",
                                  (pid,)).fetchone()
                require(snap and status not in ("cancelled", "stopping"), 409, "no_undo")
                payload = self.open(r["payload"])
                payload["supplements"] = self.open(snap["changes"])
                db.execute("""UPDATE turns SET state='aborted',request=NULL,reply=NULL
                              WHERE plan=? AND state IN ('queued','running','sending')""", (pid,))
                result = self.open(snap["result"])
                if result:
                    result["version"] = r["version"] + 1
                    result["usage"] = snapshot(self, db, pid)
                state, msg = "undo", "已撤回最近一次补充"
                outcome = "completed" if result and result.get("complete") else "paused"
                context = {"phase": "start"}
                if outcome == "paused":
                    context["previous"] = bool(db.execute(
                        "SELECT 1 FROM snapshots WHERE plan=? AND result IS NOT NULL AND version<>? LIMIT 1",
                        (pid, snap["version"])).fetchone())
                db.execute("""UPDATE plans SET state=?,stage=?,lease=NULL,expires=NULL,version=version+1,
                    payload=?,result=?,context=?,auth=?,digest=?,due=0,error=NULL WHERE id=?""",
                    (outcome, "done" if outcome == "completed" else "start", self.seal(payload),
                     self.seal(result) if result else None, self.seal(context),
                     self.seal(auth) if outcome == "paused" else None, result.get("digest") if result else None, pid))
                from .album import restore_album
                restore_album(self, db, pid, r["version"]+1, snap, auth)
                db.execute("DELETE FROM snapshots WHERE plan=? AND version=?", (pid, snap["version"]))
            if status == "waiting":
                meta = self.open(r["meta"])
                meta.pop("clarification", None)
                db.execute("UPDATE plans SET meta=? WHERE id=?", (self.seal(meta), pid))
            db.execute("INSERT INTO commands VALUES(?,?,?)", (pid, idem, signature))
            self.publish(db, pid, state, msg)
            return self.view(db, self.fetch(db, owner, pid, summary=True))

    def heartbeat(self, role, instance):
        with self.db(True, timeout=0.3) as db:
            db.execute("INSERT OR REPLACE INTO beats VALUES(?,?,?)", (role, self.clock(), instance))

    def healthy(self):
        with self.db() as db:
            live = {r["role"] for r in db.execute("SELECT * FROM beats WHERE stamp>?", (self.clock()-45,))}
        return {"planner", "executor"} <= live

