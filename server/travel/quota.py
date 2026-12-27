"""The travel service's one dispatch boundary. Never put a query in the journal.

A cache entry identifies a *licensed result*, a charge identifies an attempt.
They deliberately have different lifetimes. BEGIN IMMEDIATE joins processes,
including the API process and workers restarting mid-request.
"""
from dataclasses import dataclass, field
from datetime import datetime, timedelta, timezone
import secrets
import time
from zoneinfo import ZoneInfo
from typing import Callable

from .store import Obsolete, encode

SCHEMA = """
CREATE TABLE IF NOT EXISTS dispatch(
  id TEXT PRIMARY KEY, sig TEXT NOT NULL, job TEXT NOT NULL, revision INTEGER,
  provider TEXT NOT NULL, pool TEXT NOT NULL, endpoint TEXT NOT NULL,
  started REAL NOT NULL, expires REAL NOT NULL, settled REAL, units INTEGER,
  kind TEXT NOT NULL, priority INTEGER, outcome TEXT NOT NULL);
CREATE INDEX IF NOT EXISTS pool_history ON dispatch(pool,started);
CREATE INDEX IF NOT EXISTS job_history ON dispatch(job,revision);
CREATE INDEX IF NOT EXISTS recent_lookup ON dispatch(sig,started);
-- A one-time snapshot on upgrade, empty on a fresh install. Only the HTTP
-- adapter had credential-specific pools and needs to rebind these entries.
CREATE TABLE IF NOT EXISTS legacy_pools AS
  SELECT DISTINCT provider,pool,0 AS moved FROM dispatch;
CREATE TABLE IF NOT EXISTS resource(
  sig TEXT PRIMARY KEY, expires REAL NOT NULL, result BLOB);
CREATE INDEX IF NOT EXISTS gc_resource ON resource(expires);
-- On-demand editor searches never create a plan. Their signatures are
-- domain-separated from plans and bound to an enrolled installation.
CREATE TABLE IF NOT EXISTS editor_resources(
  sig TEXT PRIMARY KEY REFERENCES resource(sig) ON DELETE CASCADE,
  owner TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE);
CREATE INDEX IF NOT EXISTS editor_client ON editor_resources(owner);
CREATE TRIGGER IF NOT EXISTS release_editor_resources BEFORE UPDATE OF revoked ON accounts
WHEN NEW.revoked IS NOT NULL
BEGIN
  DELETE FROM resource WHERE sig IN (SELECT sig FROM editor_resources WHERE owner=OLD.id);
END;
-- Only the owner-scoped, encrypted task cache is linked here. The public
-- Atlas catalogue and its separately governed image cache are independent.
CREATE TABLE IF NOT EXISTS resource_plans(
  sig TEXT NOT NULL REFERENCES resource(sig) ON DELETE CASCADE,
  plan TEXT NOT NULL REFERENCES plans(id) ON DELETE CASCADE,
  PRIMARY KEY(sig,plan));
CREATE INDEX IF NOT EXISTS plan_resources ON resource_plans(plan,sig);
CREATE TRIGGER IF NOT EXISTS release_plan_resources BEFORE DELETE ON plans
BEGIN
  DELETE FROM resource WHERE sig IN (
    SELECT link.sig FROM resource_plans link WHERE link.plan=OLD.id AND NOT EXISTS (
      SELECT 1 FROM resource_plans other WHERE other.sig=link.sig AND other.plan!=OLD.id));
END;
CREATE TABLE IF NOT EXISTS breaker(
  scope TEXT PRIMARY KEY, fails INTEGER NOT NULL, retry REAL, probe TEXT, reason TEXT);
CREATE TABLE IF NOT EXISTS tool_activity(
  job TEXT PRIMARY KEY, touched REAL NOT NULL);
CREATE TABLE IF NOT EXISTS dispatch_stats(
  job TEXT, revision INTEGER, provider TEXT, endpoint TEXT, outcome TEXT, n INTEGER,
  PRIMARY KEY(job,revision,provider,endpoint,outcome));
"""

# Local ceilings, never advertised balances. See CAPABILITIES.md for reset assumptions.
@dataclass(frozen=True)
class Limit:
    day: int = 240
    month: int = 3000
    qps: int = 2
    concurrent: int = 2
    job: int = 90
    safety: int = 2
    timeout: float = 6.
    zone: str = "Asia/Shanghai"
    period: str = "daily"
    endpoint: int = 0
    cooldown: float = 0.


LIMITS = {
    "amap": Limit(420, 6000, 3, 2, 160),
    "baidu_map": Limit(340, 5400, 3, 2, 140),
    "tencent_map": Limit(320, 5100, 2, 2, 140),
    "qweather": Limit(100, 900, 2, 2, 12, 2, 4.5, period="monthly"),
    "geoapify": Limit(550, 8500, 3, 2, 170, zone="UTC"),
    "heigit_ors": Limit(320, 4900, 1, 1, 130, zone="UTC", period="rolling"),
    "tavily": Limit(30, 190, 1, 1, 6, 2, 7., "UTC", "monthly"),
    "aviationstack": Limit(7, 34, 1, 1, 3, 1, 6., "UTC", "monthly"),
    "rail": Limit(96, 820, 1, 1, 20, 2, 22., cooldown=.7),
    "notes": Limit(30, 300, 1, 1, 8, 2, 26., cooldown=2.4),
    "atlas": Limit(18000, 260000, 40, 12, 1600, 0, 15., "UTC"),
    "wikimedia": Limit(1200, 24000, 1, 1, 180, 3, 2.6, "UTC"),
    "source": Limit(100, 1200, 1, 1, 10, 2, 4., "UTC"),
    "open_meteo": Limit(90, 1300, 1, 1, 8, 3, 4., "UTC"),
}

# These are safe, fixed signals. No upstream messages or HTTP exception arguments.
REASONS = frozenset((
    "denied", "credentials", "limited", "exhausted", "unavailable", "timeout",
    "empty", "invalid", "ambiguous", "untrusted", "offline", "unsupported",
    "disabled", "login_required", "verification_required", "cancelled", "busy",
    "budget", "protocol", "circuit", "uncertain", "wait", "incomplete",
))


class Failure(Exception):
    def __init__(self, reason, *, after=0, sent=True, shared=False):
        self.reason = reason if reason in REASONS else "unavailable"
        self.after = min(32 * 86400, max(0, float(after)))
        self.sent = sent
        self.shared = shared
        super().__init__(self.reason)


@dataclass(frozen=True)
class Demand:
    provider: str
    endpoint: str
    params: dict
    ttl: int = 0
    units: int = 1
    kind: str = "request"
    # 0 deadline/critical, 1 route/location, 2 optional research, 3 media
    priority: int = 1
    account: str = "default"
    pool: str = ""
    retry: int = 0
    version: str = "v1"
    coalesce: bool = True
    interval: float = 0.
    # A single response may answer two intents with different shelf lives.
    # This predicate is local to the reader and deliberately not a cache key.
    accept: Callable | None = field(default=None, repr=False, compare=False)
    # Multiple methods can depend on one live service (e.g. a browser session)
    # without sharing their results or bypassing method-specific authorization.
    circuit: str = ""
    # A variable-price operation reserves its accepted upper bound. A local,
    # per-attempt receipt can release the excess at the time of settlement.
    billed: Callable | None = field(default=None, repr=False, compare=False)
    # The credential can rotate without changing this account's balance.
    credential: str = field(default="", repr=False)


def boundaries(ts, limit):
    zone = (timezone(timedelta(hours=8)) if limit.zone == "Asia/Shanghai" else
            timezone.utc if limit.zone == "UTC" else ZoneInfo(limit.zone))
    start = datetime.fromtimestamp(ts, zone).replace(hour=0, minute=0, second=0, microsecond=0)
    month = start.replace(day=1)
    next_month = (month + timedelta(days=32)).replace(day=1)
    expiry = next_month if limit.period == "monthly" else start + timedelta(days=1)
    return (ts - 86400 if limit.period == "rolling" else start.timestamp(),
            month.timestamp(), expiry.timestamp())


class Broker:
    def __init__(self, store, owner, plan, revision=1, *, guard=None, allowed=None,
                 limits=None, maximum=560, per_revision=360, reserve=0, wait=7.,
                 clock=time.time, sleep=time.sleep, seconds=480):
        self.store = store
        self.owner = owner
        self.plan = plan
        self.job = store.scope("tool-job", owner, plan)
        self.revision = revision
        self.guard = guard or (lambda db: None)
        self.allowed = allowed or (lambda request: True)
        self.limits = LIMITS if limits is None else limits
        self.clock, self.sleep, self.wait, self.seconds = clock, sleep, wait, seconds
        self.maximum, self.per_revision = maximum, per_revision
        self.reserve = min(max(0, reserve), per_revision // 2)

    def _signature(self, d, pool):
        endpoint = self.store.scope(pool, d.provider, d.endpoint)
        return self.store.scope("resource", self.owner, endpoint, d.version, encode(d.params, True).decode())

    def _identity(self, d, pool):
        return self.store.scope("resource-pool", d.pool or d.provider, d.credential) if d.credential else pool

    def keys(self, d):
        pool = self.store.scope("resource-pool", d.pool or d.provider, d.account)
        identity = self._identity(d, pool)
        breaker = self.store.scope(identity, d.provider, d.circuit or d.endpoint)
        return pool, breaker, self._signature(d, identity)

    def _attempt_key(self, db, d, keys, now):
        pool, _, cache_key = keys
        if not d.credential:
            return cache_key
        # A positive cache result requires the same credential. Pending and
        # uncertain attempts, provider QPS, units and resets survive rotation.
        key = self._signature(d, pool)
        if d.pool or d.account != "default":
            return key
        legacy = db.execute("SELECT pool,moved FROM legacy_pools WHERE provider=?", (d.provider,)).fetchall()
        for old, moved in legacy:
            if old == pool:
                continue
            if not moved:
                # Under the same BEGIN IMMEDIATE as the first new reservation,
                # reconcile prior units without touching timestamps or outcomes.
                db.execute("UPDATE dispatch SET pool=? WHERE provider=? AND pool=?", (pool, d.provider, old))
                db.execute("""INSERT INTO breaker(scope,fails,retry,probe,reason)
                    SELECT ?,fails,retry,probe,reason FROM breaker
                    WHERE scope=? AND reason IN ('limited','exhausted')
                    ON CONFLICT(scope) DO UPDATE SET fails=excluded.fails,retry=excluded.retry,
                    probe=excluded.probe,reason=excluded.reason WHERE excluded.retry>breaker.retry""",
                    (pool, old))
                db.execute("DELETE FROM breaker WHERE scope=? AND reason IN ('limited','exhausted')", (old,))
                db.execute("UPDATE legacy_pools SET moved=? WHERE provider=? AND pool=?", (now, d.provider, old))
            # Prior signatures are opaque. Match them lazily for this precise
            # owner and request without recording a URL or retaining old keys.
            db.execute("UPDATE dispatch SET sig=? WHERE sig=? AND provider=? AND pool=?",
                       (key, self._signature(d, old), d.provider, pool))
        return key

    def _count(self, db, d, status):
        db.execute("INSERT OR REPLACE INTO tool_activity VALUES(?,?)", (self.job, self.clock()))
        db.execute("""INSERT INTO dispatch_stats VALUES(?,?,?,?,?,1)
                      ON CONFLICT(job,revision,provider,endpoint,outcome) DO UPDATE SET n=n+1""",
                   (self.job, self.revision, d.provider, d.endpoint, status))

    def _reference(self, db, key):
        # A cache hit can keep an existing result useful to another authorized
        # plan. Only link real, matching receipts, never arbitrary input labels.
        db.execute("""INSERT OR IGNORE INTO resource_plans(sig,plan)
                      SELECT ?,id FROM plans WHERE id=? AND owner=?""", (key, self.plan, self.owner))

    def _claim(self, db, d, cap, keys, fresh, waited, bypass):
        self.guard(db)
        if not self.allowed(d):
            return "disabled", None
        now = self.clock()
        pool, endpoint, cache_key = keys
        key = self._attempt_key(db, d, keys, now)
        last = db.execute("""SELECT id,started,expires,outcome FROM dispatch WHERE sig=?
                             ORDER BY started DESC,rowid DESC LIMIT 1""", (key,)).fetchone()
        # A forced refresh may join another refresh of the same key. Waiting
        # for provider QPS or another key's lease does not refresh this result.
        if fresh and last and last["outcome"] == "sent" and last["expires"] > now:
            return "join", .075
        cached = db.execute("SELECT * FROM resource WHERE sig=? AND expires>?", (cache_key, now)).fetchone()
        if cached and d.coalesce and not bypass and (not fresh or waited):
            try:
                item = self.store.open(cached["result"])
                if item["status"] != "ok":
                    reply = item["status"], None
                elif d.accept is None or d.accept(item["value"], now):
                    reply = "joined" if waited else "hit", item["value"]
                else:
                    reply = None
            except Exception:
                db.execute("DELETE FROM resource WHERE sig=?", (cache_key,))
            else:
                if reply is not None:
                    self._reference(db, cache_key)
                    return reply
        if last is not None and last["outcome"] == "sent":
            if last["expires"] > now:
                return "join", .075
            # Crash or lost worker. Preserve the charge, and never replay it on restart.
            db.execute("UPDATE dispatch SET outcome='uncertain',settled=? WHERE id=? AND outcome='sent'",
                       (now, last["id"]))
            return "uncertain", None
        if last and not bypass and not d.coalesce and (waited or now - last["started"] < 1):
            # A non-storable result cannot be replayed to a new owner. Never
            # turn a concurrent waiter into a second payment.
            return "busy", None
        if last and not bypass and last["outcome"] in ("uncertain", "timeout", "cancelled"):
            if now - last["started"] < max(60, cap.timeout * 2):
                return "uncertain", None
        if not bypass and not fresh and last and last["outcome"] in ("unavailable", "timeout", "uncertain", "offline") and (
                db.execute("""SELECT 1 FROM dispatch WHERE sig=? AND job=? AND revision=? AND
                outcome IN ('unavailable','timeout','uncertain','offline') AND
                (outcome IN ('timeout','uncertain') OR started>=?)""",
                (key, self.job, self.revision, now-600)).fetchone()):
            return "uncertain", None
        states = db.execute("SELECT * FROM breaker WHERE scope IN (?,?,?)",
                            (pool, self._identity(d, pool), endpoint)).fetchall()
        for state in states:
            if state["retry"] > now:
                return "circuit", None
            if state["probe"] and db.execute(
                "SELECT 1 FROM dispatch WHERE id=? AND outcome='sent' AND expires>?",
                (state["probe"], now)).fetchone():
                return "circuit", None
        day, month, _ = boundaries(now, cap)
        total, rev, subgroup, external, current = db.execute("""
            SELECT coalesce(sum(units),0), coalesce(sum(CASE WHEN revision=? THEN units END),0),
                   coalesce(sum(CASE WHEN pool=? THEN units END),0),
                   coalesce(sum(CASE WHEN provider!='atlas' THEN units END),0),
                   coalesce(sum(CASE WHEN provider!='atlas' AND revision=? THEN units END),0)
            FROM dispatch WHERE job=? AND outcome!='unsent'""",
            (self.revision, pool, self.revision, self.job)).fetchone()
        reserve = self.reserve if d.priority > 1 else 0
        if subgroup + d.units > cap.job or total + d.units > self.maximum + 1600 or rev + d.units > self.per_revision + 1200:
            return "budget", None
        if d.provider != "atlas" and (external + d.units > self.maximum - reserve or
                                       current + d.units > self.per_revision - reserve):
            return "budget", None
        if d.provider != "atlas":
            aggregate = db.execute("""SELECT coalesce(sum(max(0,coalesce(settled,min(expires,?))-started)),0)
                FROM dispatch WHERE job=? AND revision=? AND outcome!='unsent' AND provider!='atlas'""",
                (now, self.job, self.revision)).fetchone()[0]
            if aggregate >= self.seconds - (min(30, self.seconds/5) if d.priority > 1 else 0):
                return "budget", None
        daily, monthly, ep = db.execute("""
            SELECT coalesce(sum(CASE WHEN started>=? THEN units END),0),
                   coalesce(sum(CASE WHEN started>=? THEN units END),0),
                   coalesce(sum(CASE WHEN endpoint=? AND started>=? THEN units END),0)
            FROM dispatch WHERE pool=? AND started>=? AND outcome!='unsent'""",
            (day, month, d.endpoint, day, pool, min(day, month))).fetchone()
        if daily + d.units > cap.day - cap.safety or monthly + d.units > cap.month - cap.safety or (
                cap.endpoint and ep + d.units > cap.endpoint - cap.safety):
            return "budget", None
        if d.interval:
            last = db.execute("""SELECT max(coalesce(settled,started)) FROM dispatch
                WHERE pool=? AND endpoint=? AND started>? AND outcome!='unsent'""",
                (pool,d.endpoint,now-d.interval-cap.timeout-5)).fetchone()[0]
            if last is not None and last+d.interval>now:
                return "limited", None
        activity = db.execute("""SELECT started,outcome,expires,settled FROM dispatch
            WHERE pool=? AND started>? AND outcome!='unsent' ORDER BY started DESC""",
                              (pool, now-max(90., cap.timeout+6))).fetchall()
        if sum(a["outcome"] == "sent" and a["expires"] > now for a in activity) >= cap.concurrent:
            return "wait", .12
        # Socket-activated readers can still be closing the previous browser
        # or worker after the result is returned. This spans endpoints/jobs.
        if cap.cooldown:
            ready = max((a["settled"] for a in activity if a["settled"] is not None), default=0) + cap.cooldown
            if ready > now:
                return "wait", ready-now
        recent = [a["started"] for a in activity if a["started"] > now-1.]
        if len(recent) >= cap.qps:
            return "wait", max(.02, recent[cap.qps-1] + 1.01 - now)
        token = secrets.token_hex(16)
        db.execute("INSERT INTO dispatch VALUES(?,?,?,?,?,?,?,?,?,NULL,?,?,?,'sent')",
                   (token, key, self.job, self.revision, d.provider, pool, d.endpoint, now,
                    now + cap.timeout + 4, d.units, d.kind, d.priority))
        for state in states:
            if state["retry"]:
                db.execute("UPDATE breaker SET probe=? WHERE scope=?", (token, state["scope"]))
        return "run", token

    def _trip(self, db, d, cap, now, keys, error, token):
        pool, endpoint, _ = keys
        reason = error.reason if error else "ok"
        identity = self._identity(d, pool)
        scope = pool if error and (error.shared or reason == "exhausted") else endpoint
        if reason == "credentials":
            scope = identity
        old = db.execute("SELECT * FROM breaker WHERE scope=?", (scope,)).fetchone()
        # A concurrent, earlier success must not clear a newly opened circuit.
        if old and old["retry"] and old["probe"] != token:
            old = None
        if reason in ("ok", "empty", "invalid", "ambiguous", "unsupported"):
            db.execute("""DELETE FROM breaker WHERE scope IN (?,?,?) AND (probe=? OR retry=0)""",
                       (pool, identity, endpoint, token))
            return
        db.execute("UPDATE breaker SET probe=NULL WHERE probe=?", (token,))
        if reason in ("disabled", "cancelled", "busy"):
            return
        count = (old["fails"] if old else 0) + 1
        delay = error.after
        if reason == "exhausted":
            delay = max(delay, 86400 if cap.period == "rolling" else boundaries(now, cap)[2] - now)
        elif reason in ("credentials", "denied", "untrusted"):
            delay = max(delay, 1800)
        elif reason in ("limited", "login_required", "verification_required"):
            delay = max(delay, 3 if reason == "limited" else 600)
        elif count >= 3:
            delay = max(delay, 30 * (2 ** min(5, count-3)))
        db.execute("""INSERT INTO breaker VALUES(?,?,?,NULL,?) ON CONFLICT(scope)
            DO UPDATE SET fails=excluded.fails,retry=max(breaker.retry,excluded.retry),
            probe=NULL,reason=excluded.reason""", (scope, count, now+delay if delay else 0, reason))

    def _settle(self, d, cap, keys, token, value, error):
        units = d.units
        if d.billed is not None and d.kind=="credit" and (not error or error.sent):
            try:
                actual = d.billed()
                if type(actual) is int and 1 <= actual <= units:
                    units = actual
            except Exception:
                # No verified receipt: keep the entire reservation.
                pass
        with self.store.db(True) as db:
            now = self.clock()
            status = ("ok" if not error else error.reason) if not error or error.sent else "unsent"
            if not db.execute("UPDATE dispatch SET outcome=?,settled=?,units=? WHERE id=? AND outcome='sent'",
                              (status, now, units, token)).rowcount:
                raise Obsolete()
            self._trip(db, d, cap, now, keys, error, token)
            self._count(db, d, "sent" if status != "unsent" else "unsent")
            try:
                self.guard(db)
                active = self.allowed(d)
            except Obsolete:
                active = False
            if not active:
                return False
            ttl = d.ttl
            if error:
                ttl = 0 if not error.sent else (45 if error.reason in ("empty", "ambiguous") else 6)
            # An encrypted two-second handoff for current waiters. No off-task
            # persistence at all for scopes where storage is not permitted.
            if not d.coalesce:
                ttl = 0
            elif not error and ttl == 0:
                ttl = 2
            if ttl > 0:
                entry = self.store.seal(dict(status=status, value=value))
                # REPLACE would delete references held by other live plans.
                db.execute("""INSERT INTO resource VALUES(?,?,?) ON CONFLICT(sig) DO UPDATE
                              SET expires=excluded.expires,result=excluded.result""", (keys[-1], now + ttl, entry))
                self._reference(db, keys[-1])
            return True

    def run(self, d, send, *, fresh=False, deadline=None):
        """send(timeout) must send at most the reserved units. Never auto-follow redirects."""
        if (d.provider not in self.limits or not isinstance(d.units, int) or d.units < 1 or
                d.kind not in {"request","element","page","item","credit","mcp_max","local"}):
            raise Failure("invalid", sent=False)
        cap = self.limits[d.provider]
        keys = self.keys(d)
        stop = self.clock() + self.wait + cap.timeout
        if deadline is not None:
            stop = min(stop, deadline)
        attempt = 0
        while True:
            waited = False
            queue_end = min(stop, self.clock() + self.wait)
            while True:
                with self.store.db(True) as db:
                    state, data = self._claim(db, d, cap, keys, fresh, waited, bool(attempt))
                    if state not in ("wait", "join", "run"):
                        self._count(db, d, state)
                if state not in ("wait", "join"):
                    break
                if self.clock() + data > queue_end:
                    raise Failure("busy", sent=False)
                waited = waited or state == "join"
                self.sleep(min(.25, data))
            if state in ("hit", "joined"):
                return data
            if state != "run":
                raise Failure(state, sent=False)
            value = error = None
            started = False
            try:
                available = min(cap.timeout, stop - self.clock())
                if available < .15:
                    raise Failure("busy", sent=False)
                with self.store.db() as db:
                    self.guard(db)
                    if not self.allowed(d):
                        raise Failure("disabled", sent=False)
                started = True
                value = send(available)
                if value is None:
                    raise Failure("empty")
                if len(encode(value)) > 1_500_000:
                    raise Failure("untrusted")
            except Obsolete:
                error = Failure("cancelled", sent=started)
            except Failure as exc:
                error = exc
            except TimeoutError:
                error = Failure("timeout")
            except Exception:
                error = Failure("unavailable")
            if not self._settle(d, cap, keys, data, None if error else value, error):
                raise Obsolete()
            if not error:
                return value
            if error.reason == "cancelled":
                raise Obsolete()
            if (error.reason != "unavailable" or attempt >= min(1, d.retry) or
                    self.clock() + .6 >= stop or error.after > 0):
                raise error
            attempt += 1
            self.sleep(.3)

    def lookup(self, d):
        """Authorized positive cache pass across all options before any new dispatch."""
        if not d.coalesce or d.provider not in self.limits:
            return None
        key = self.keys(d)[-1]
        with self.store.db(True) as db:
            self.guard(db)
            if not self.allowed(d):
                return None
            row = db.execute("SELECT result FROM resource WHERE sig=? AND expires>?",
                             (key, self.clock())).fetchone()
            if row:
                try:
                    obj = self.store.open(row[0])
                    usable = obj["status"] == "ok" and (d.accept is None or d.accept(obj["value"], self.clock()))
                except Exception:
                    db.execute("DELETE FROM resource WHERE sig=?", (key,))
                else:
                    if usable:
                        self._reference(db, key)
                        self._count(db, d, "hit")
                        return obj["value"]
        return None

    def report(self, revision=None):
        clause = "job=?" + (" AND revision=?" if revision is not None else "")
        args = (self.job,) if revision is None else (self.job, revision)
        with self.store.db() as db:
            rows = db.execute("""SELECT provider,endpoint,kind,outcome,count(*) attempts,sum(units) units
                FROM dispatch WHERE """ + clause + " GROUP BY provider,endpoint,kind,outcome", args)
            usage = [dict(r) for r in rows]
            summary = db.execute("""SELECT provider,endpoint,outcome,sum(n) n FROM dispatch_stats WHERE """ +
                                 clause + " GROUP BY provider,endpoint,outcome", args)
            return dict(attempts=usage, decisions=[dict(r) for r in summary], externalBalance=None)


def cleanup(db, stamp):
    db.execute("DELETE FROM resource WHERE expires<=?", (stamp,))
    db.execute("DELETE FROM dispatch WHERE started<?", (stamp-63*86400,))
    db.execute("DELETE FROM legacy_pools WHERE moved>0 AND moved<?", (stamp-63*86400,))
    db.execute("DELETE FROM dispatch_stats WHERE job IN (SELECT job FROM tool_activity WHERE touched<?)",
               (stamp-63*86400,))
    db.execute("DELETE FROM tool_activity WHERE touched<?", (stamp-63*86400,))
    db.execute("DELETE FROM breaker WHERE retry>0 AND retry<?", (stamp-7*86400,))
