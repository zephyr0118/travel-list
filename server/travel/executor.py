"""An exclusive claimant for one model call, independent from the HTTP service."""
import http.client
import secrets
import socket
import sqlite3
import threading
import time
from .store import Obsolete, Problem, busy
from .plan import readable, source_list


def queued_compose(store, row, body):
    """Rescope an unsent 8.5 user item and withdraw stale source declarations."""
    from .input import LEGACY_PREFERENCES, SOURCE_TOOLS, scope_preferences
    items = body.get("input")
    if (not isinstance(items, list) or not items or not isinstance(items[0], dict)
            or items[0].get("role") != "user" or not isinstance(items[0].get("content"), str)):
        raise Problem(422, "invalid_saved_request")
    content = items[0].get("content")
    if LEGACY_PREFERENCES not in content:
        return body
    with store.db() as db:
        record = db.execute("SELECT payload,context FROM plans WHERE id=? AND version=?",
                            (row["plan"], row["version"])).fetchone()
    if not record:
        return body  # The existing send gate rejects obsolete turns.
    raw, ctx = store.open(record["payload"]), store.open(record["context"])
    scoped = scope_preferences(raw, ctx)
    if scoped is raw:
        return body
    from .design import make_request
    user = make_request(scoped, ctx, "compose")["input"][0]
    request = dict(body, input=[user, *items[1:]])
    if body.get("tools"):
        blocked = {name for name in SOURCE_TOOLS if not ctx.get("capabilities", {}).get(name)}
        request["tools"] = [t for t in body["tools"] if t.get("name") not in blocked]
    return request


class Executor:
    def __init__(self, store, gateway):
        self.store, self.gateway = store, gateway
        self.instance = secrets.token_hex(12)
        self.socket = None
        self.current = None
        self.guard = threading.Lock()

    def recover(self):
        # Called only by the exclusive systemd executor after the old process exits.
        with self.store.db(True) as db:
            db.execute("UPDATE turns SET state='queued',worker=NULL WHERE state='sending'")
            for r in db.execute("SELECT id,plan FROM turns WHERE state='running'").fetchall():
                db.execute("""UPDATE turns SET state='unknown',error='executor_restarted',request=NULL
                              WHERE id=?""", (r["id"],))
                db.execute("UPDATE plans SET due=0 WHERE id=?", (r["plan"],))
                self.store.publish(db, r["plan"], "interrupted", "上游调用未能确认完成，已阻止自动重发")

    def watch(self):
        current, sock = self.current, self.socket
        if current and sock:
            with self.store.db() as db:
                live = db.execute("SELECT 1 FROM turns WHERE id=? AND state='running'", (current,)).fetchone()
            if not live:
                with self.guard:
                    if self.socket is sock:
                        try:
                            sock.shutdown(socket.SHUT_RDWR)
                        except OSError:
                            pass

    def claim(self):
        with self.store.db(True) as db:
            r = db.execute("""SELECT t.*,p.owner,p.auth FROM turns t
                INNER JOIN plans p ON p.id=t.plan AND p.version=t.version
                INNER JOIN accounts a ON p.owner=a.id
                WHERE t.state='queued' AND p.state IN ('running','queued') AND t.due<=?
                    AND a.revoked IS NULL AND p.auth IS NOT NULL
                ORDER BY EXISTS(
                    SELECT 1 FROM turns active JOIN plans other ON other.id=active.plan
                    WHERE active.state IN ('sending','running') AND other.owner=p.owner
                ),a.last_run,t.rowid LIMIT 1""", (self.store.clock(),)).fetchone()
            if r:
                db.execute("UPDATE turns SET worker=?,state='sending',updated=? WHERE id=?",
                           (self.instance, self.store.clock(), r["id"]))
            return r

    def step(self):
        r = self.claim()
        if not r:
            return False
        store = self.store
        pid, tid = r["plan"], r["id"]
        data = {}
        started = time.monotonic()
        entry = {"endpoint": "responses", "stage": r["step"], "sent": False, "searches": 0}
        if r["meter"]:
            older = store.open(r["meter"])
            entry["previous"] = older.pop("previous", []) + [older]
        self.current = tid

        def gate(sock):
            with store.db(True) as db:
                alive = db.execute("""SELECT p.state FROM plans p JOIN turns t ON p.id=t.plan
                          WHERE t.id=? AND t.worker=? AND t.state='sending' AND t.version=p.version""",
                                   (tid, self.instance)).fetchone()
                if not alive:
                    raise Obsolete()
                if alive[0] not in ("queued", "running"):
                    db.execute("UPDATE turns SET state='queued',worker=NULL WHERE id=?", (tid,))
                    return False
                # If interrupted after this boundary, record a possibly billed request.
                # Keep prior 429s and connection attempts even across restarts.
                stamp = store.clock()
                started_entry = dict(entry, sent=True, state="running", tries=data.get("tries", 0),
                                     queued=max(0, stamp-max(r["created"], r["due"])))
                db.execute("UPDATE turns SET state='running',updated=?,meter=? WHERE id=?",
                           (stamp, store.seal(started_entry), tid))
                db.execute("UPDATE accounts SET last_run=1+(SELECT max(last_run) FROM accounts) WHERE id=?",
                           (r["owner"],))
                store.publish(db, pid, "model_started", data["label"], r["step"])
            entry.update(started_entry)
            with self.guard:
                self.socket = sock
            return True

        def before(sock):
            if not gate(sock):
                raise Obsolete()

        def update(kind, text):
            if kind == "search":
                entry["searches"] += 1
            # A progress message must never interrupt a billable stream. The
            # authoritative final meter and result use a durable write below.
            try:
                with store.db(True, timeout=0.12) as db:
                    if not db.execute("SELECT 1 FROM turns WHERE id=? AND state='running'", (tid,)).fetchone():
                        raise Obsolete()
                    if db.execute("SELECT state FROM plans WHERE id=?", (pid,)).fetchone()[0] == "running":
                        store.publish(db, pid, kind, text)
            except sqlite3.OperationalError as exc:
                if not busy(exc):
                    raise

        if r["step"] == "compose":
            def checkpoint(text, citations):
                # Do not publish model bytes on the events channel. Save only
                # complete lines of the human-readable answer inside the outbox.
                content = readable(text)
                if len(content) < 85 or content.startswith("请补充"):
                    return
                if content[-1] not in "。？！.?!|）)]】":
                    content = content.rpartition("\n")[0].rstrip()
                if len(content) < 85:
                    return
                value = store.seal(dict(excerpt=content, citations=list(source_list(citations, []))))
                try:
                    with store.db(True, timeout=0.3) as db:
                        if not db.execute("UPDATE turns SET reply=? WHERE id=? AND state='running' AND worker=?",
                                          (value, tid, self.instance)).rowcount:
                            raise Obsolete()
                except sqlite3.OperationalError as exc:
                    if not busy(exc):
                        raise
            update.checkpoint = checkpoint

        out, error, state = None, None, "completed"
        wait = 0
        try:
            try:
                saved = store.open(r["request"])
                if (not isinstance(saved, dict) or type(saved.get("tries", 0)) is not int
                        or not isinstance(saved.get("session"), str) or not isinstance(saved.get("label"), str)):
                    raise Problem(422, "invalid_saved_request")
                data, auth = saved, store.open(r["auth"])
                body = data["body"]
                entry.update(model=body["model"], effort=body["reasoning"]["effort"])
                if r["step"] == "compose":
                    body = queued_compose(store, r, body)
            except (KeyError, IndexError, ValueError, TypeError, AttributeError, RecursionError, OverflowError):
                # Local adaptation failed before the send gate. Never send an
                # ambiguous legacy request or strand its claim in 'sending'.
                raise Problem(422, "invalid_saved_request") from None
            out = self.gateway.invoke(auth, data["session"], body, update, before)
            entry.update(out.get("usage", {}))
            entry.update(searches=out.get("searches", 0), first=out.get("first"))
        except Obsolete:
            return True
        except Problem as exc:
            error = exc.code
            entry["error"] = error
            if (error == "not_sent" or exc.status == 429) and data.get("tries", 0) < 3:
                data["tries"] = data.get("tries", 0) + 1
                wait = max(2 ** data["tries"], getattr(exc, "retry", 0))
                state = "queued"
            else:
                state = "failed" if exc.status < 500 or error == "not_sent" else "unknown"
        except sqlite3.OperationalError as exc:
            if busy(exc) and not entry["sent"]:
                # gate() commits before the send. No bytes left this worker.
                error, wait, state = "local_busy", 2, "queued"
            else:
                error, state = "storage_error", "unknown"
        except (OSError, http.client.HTTPException, ValueError, TypeError, KeyError, sqlite3.Error):
            state, error = "unknown", "stream_interrupted"
        finally:
            with self.guard:
                self.socket = self.current = None
        entry.update(elapsed=round(time.monotonic()-started, 3), state=state, tries=data.get("tries", 0))
        if wait:
            entry["backoff"] = wait
        # Only retry local persistence. Never re-run the API when the commit is uncertain.
        while True:
            try:
                with store.db(True) as db:
                    updated = db.execute("""UPDATE turns SET state=?,reply=COALESCE(?,reply),meter=?,request=?,error=?,updated=?,
                         due=?,worker=NULL WHERE id=? AND worker=? AND state IN ('sending','running')""",
                         (state, store.seal(out) if out is not None else None, store.seal(entry),
                          store.seal(data) if wait else None, error, store.clock(), store.clock()+wait,
                          tid, self.instance)).rowcount
                    if updated:
                        db.execute("UPDATE plans SET due=0 WHERE id=?", (pid,))
                        if wait:
                            store.publish(db, pid, "backoff", f"暂未获接收，{wait} 秒后重试")
                        elif state == "completed":
                            store.publish(db, pid, "model_complete", "本次模型调用已完成，结果已保存")
                        else:
                            store.publish(db, pid, state, "模型响应未完成，正在保留已有成果")
                break
            except sqlite3.OperationalError as exc:
                if not busy(exc):
                    raise
                time.sleep(0.5)
        return True

