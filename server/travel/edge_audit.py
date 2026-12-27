"""Optional, bounded evidence for delivered route comparisons.

A worker exclusively leases one plan revision while enriching an adjacency.
Read only that revision's settled Broker counters around its synchronous
lookup. Never record user labels, IDs from vendors, clocks, coordinates, keys,
or messages. A missing snapshot remains unknown. Do not retry a lookup.
"""
import re

from . import itinerary
from .quota import REASONS
from .store import encode, fingerprint


LIMIT = 256
MAX_EVIDENCE = 96 * 1024
LEG = re.compile(r"leg_[0-9a-f]{22}")
PROVIDERS = {"atlas", "amap", "baidu_map", "tencent_map", "heigit_ors", "geoapify"}
MODES = {"walk", "bike", "drive", "transit", "taxi"}
ENDPOINTS = MODES | {"route", "district"}
OUTCOMES = REASONS | {"ok", "hit", "joined", "unsent", "sent", "cooldown"}
KINDS = {"request", "local", "credit"}


def _snapshot(step):
    """Two indexed reads in one short transaction. Never wait on the network."""
    try:
        broker = step.tools.broker
        if broker.revision != step.version:
            return None
        args = (broker.job, broker.revision)
        with broker.store.db(timeout=.04) as db:
            attempts = db.execute("""SELECT provider,endpoint,outcome,kind,count(*),sum(units)
                FROM dispatch WHERE job=? AND revision=?
                GROUP BY provider,endpoint,outcome,kind""", args)
            sent = {tuple(row[:4]): tuple(row[4:]) for row in attempts if row[1] in ENDPOINTS}
            totals = db.execute("""SELECT provider,endpoint,outcome,n
                FROM dispatch_stats WHERE job=? AND revision=?""", args)
            decisions = {tuple(row[:3]): (row[3],) for row in totals if row[1] in ENDPOINTS}
        return sent, decisions
    except Exception:
        return None


def _delta(before, after):
    result = []
    for key in sorted(before.keys() | after.keys()):
        prev, current = before.get(key), after.get(key)
        if prev == current:
            continue
        if not current:
            return None
        previous = prev or (0,)*len(current)
        diff = [n-m for n, m in zip(current, previous)]
        if any(n <= 0 for n in diff):
            return None  # a concurrent settlement cannot safely be attributed
        result.append([*key, *diff])
    return result


def _binding(day, previous, row, mode, route):
    # This hash stays inside the encrypted worker context. A repair can
    # reuse the same visit IDs while changing either the clock or the gates.
    start, end = itinerary.endpoints(previous, row)
    return fingerprint([day.get("date"), day.get("timezoneId"), previous.get("startTime"),
                        previous.get("durationMinutes"), previous.get("timezoneId"),
                        previous.get("arrivalTimezoneId"), previous.get("dateShift"),
                        row.get("startTime"), row.get("timezoneId"), row.get("dateShift"),
                        (start or {}).get("id"), (end or {}).get("id"), mode,
                        *[route.get(field) for field in ("status", "provider", "checkedAt", "distanceM",
                                                       "durationMinutes", "fromPointId", "toPointId", "code")]])


def lookup(step, day, previous, row, mode, lookup, signature, producer):
    """Run the original lookup exactly once and return the identical object."""
    before = _snapshot(step)
    executed = False

    def observed():
        nonlocal executed
        executed = True
        return producer()

    result = lookup(signature, observed)
    try:
        after = _snapshot(step)
        leg = itinerary.leg_key(day, previous, row)
        state = step.ctx.get("edgeAudit")
        if not state or state.get("version") != step.version:
            state = {"version": step.version, "rows": {}}
            step.ctx["edgeAudit"] = state
        records = state["rows"]
        if len(records) >= LIMIT and leg not in records:
            state["truncated"] = True
            return result
        record = {"binding": _binding(day, previous, row, mode, result), "executed": executed}
        if before is not None and after is not None:
            attempts = _delta(before[0], after[0])
            decisions = _delta(before[1], after[1])
            if attempts is not None and decisions is not None and len(attempts)+len(decisions) <= 32:
                record.update(attempts=attempts, decisions=decisions)
        if len(encode(record)) <= 2400:
            records[leg] = record
        else:
            records.pop(leg, None)
            state["truncated"] = True
    except Exception:
        pass  # optional diagnostics must not affect a delivered itinerary
    return result


def _public_counts(rows, wire):
    if not isinstance(rows, list) or len(rows) > 32:
        return None
    result = []
    for raw in rows:
        if not isinstance(raw, list) or len(raw) != (6 if wire else 4):
            return None
        provider, endpoint, outcome = raw[:3]
        if provider not in PROVIDERS or endpoint not in ENDPOINTS or outcome not in OUTCOMES:
            return None
        if any(type(n) is not int or not 1 <= n <= 9999 for n in raw[4 if wire else 3:]):
            return None
        item = dict(provider=provider, endpoint=endpoint, outcome=outcome)
        if wire:
            if raw[3] not in KINDS:
                return None
            item.update(kind=raw[3], attempts=raw[4], units=raw[5])
        else:
            item.update(n=raw[3])
        result.append(item)
    return result


def _edge(records, day, previous, row):
    route = row.get("route") or {}
    leg, mode = route.get("legId"), route.get("mode")
    if not isinstance(leg, str) or not LEG.fullmatch(leg) or mode not in MODES:
        return None
    if leg != itinerary.leg_key(day, previous, row):
        return None
    item = dict(legId=leg, mode=mode)
    record = records.get(leg)
    if record and record.get("binding") == _binding(day, previous, row, mode, route):
        executed = record.get("executed")
        if type(executed) is not bool:
            return None
        item.update(tool=True, memoized=not executed)
        attempts = _public_counts(record.get("attempts"), True)
        decisions = _public_counts(record.get("decisions"), False)
        if attempts is not None and decisions is not None:
            item.update(attempts=attempts, decisions=decisions)
        return item
    if route.get("status") == "schematic" and route.get("code") in ("unresolved", "interchange"):
        item.update(tool=False, attempts=[], decisions=[])
        return item
    return None


def publish(result, ctx):
    """Attach only the final revision's matching rows outside the plan digest."""
    try:
        state = ctx.get("edgeAudit") or {}
        records = state.get("rows", {}) if result.get("version") == state.get("version") else {}
        usage = result["usage"]["dispatch"]
        items, size = [], 0
        incomplete = state.get("truncated") is True
        for day in result["plan"]["days"]:
            rows = day["items"]
            for previous, row in zip(rows, rows[1:]):
                edge = _edge(records, day, previous, row)
                if not edge:
                    continue
                size += len(encode(edge)) + 1
                if len(items) >= LIMIT or size > MAX_EVIDENCE:
                    incomplete = True
                    break
                items.append(edge)
        if not items and not incomplete:
            return
        fields = dict(edges=items, edgesIncomplete=incomplete)
        if len(encode(result)) + len(encode(fields)) + 8 <= 8*1024**2:
            usage.update(fields)
    except Exception:
        pass

def rebind_walks(ctx, source, updated):
    """Keep dispatch attribution across local timing-only corrections.

    Both the endpoints and the underlying observation must be identical.
    A shifted motorised departure can never inherit an old receipt.
    """
    records=(ctx.get("edgeAudit") or {}).get("rows",{})
    for old,new in zip(source["days"], updated["days"]):
        for i in range(1,len(old["items"])):
            p,a=old["items"][i-1:i+1]
            q,b=new["items"][i-1:i+1]
            before,after=a.get("route") or {},b.get("route") or {}
            mode=before.get("mode")
            record=records.get(before.get("legId"))
            if not record or record.get("binding")!=_binding(old,p,a,mode,before):
                continue
            if any(before.get(k)!=after.get(k) for k in ("provider","legId","mode","checkedAt","durationSeconds",
                    "durationMinutes","distanceM","origin","destination","fromPointId","toPointId")):
                continue
            if mode not in ("walk","bike") and before.get("departureAt")!=after.get("departureAt"):
                continue
            record["binding"]=_binding(new,q,b,mode,after)
