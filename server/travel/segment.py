"""Authenticated comparison of a single adjacency from a completed receipt.

The client cannot choose coordinates, supply names, dispatch arbitrary tools or
mutate a plan. A local time edit can change the departure filter only. All
provider work, including explicit refresh, has the original job/revision budget.
"""
from contextlib import contextmanager
from dataclasses import replace
from datetime import datetime, timedelta, timezone
import re
import threading
from zoneinfo import ZoneInfo

from atlas.common import coords
from . import approaches, design, itinerary, plan
from .discovery import TravelTools, public_point
from .localities import public
from .store import Obsolete, RETENTION, fingerprint, require

MODES = {"walk", "bike", "drive", "transit", "taxi"}
REQUIRED = {"version", "digest", "legId", "mode", "refresh"}
CLOCK = re.compile(r"\d{4}-\d\d-\d\dT\d\d:[0-5]\d(?:Z|[+-]\d\d:[0-5]\d)", re.ASCII)
# Collapse accidental repeat taps, including an explicit refresh. Provider
# caches have their own (longer) TTL and permission checks in Broker.
HANDOFF = 15
OP = "segment"


class _Lane:
    def __init__(self):
        self.lock = threading.Lock()
        self.users = 0


class Queue:
    """Only identical, already authenticated comparisons wait for a handoff.

    The lock protects counters only. No waiter holds a DB transaction or a
    shared API slot, and independent operations never queue behind a router.
    The lane contains no receipt, coordinates, identities or provider data.
    """
    def __init__(self, wait=2.5):
        self.lock = threading.Lock()
        self.lanes = {}
        self.wait = wait

    @contextmanager
    def slot(self, owner, pid, body):
        key = fingerprint([owner, pid, body])
        with self.lock:
            lane = self.lanes.get(key)
            waiting = lane is not None
            require(sum(item.users for item in self.lanes.values()) < 20, 429, "segment_busy")
            if not waiting:
                require(len(self.lanes) < 3, 429, "segment_busy")
                lane = self.lanes[key] = _Lane()
                # Establish the leader before another thread can join.
                lane.lock.acquire()
            lane.users += 1
        held = not waiting
        try:
            if waiting:
                held = lane.lock.acquire(timeout=self.wait)
                require(held, 429, "segment_busy")
            yield waiting
        finally:
            if held:
                lane.lock.release()
            with self.lock:
                lane.users -= 1
                if not lane.users:
                    del self.lanes[key]


def validate(body):
    require(REQUIRED <= body.keys() <= REQUIRED | {"departureAt", "resolveAccess"})
    require("resolveAccess" not in body or body["resolveAccess"] is True)
    # Undo advances the revision even after the last permitted supplement.
    # Accept every representable Android revision, then compare to the exact
    # completed version inside the owner-scoped transaction below.
    require(type(body["version"]) is int and 0 < body["version"] < (1 << 31))
    require(isinstance(body["digest"], str) and re.fullmatch(r"[0-9a-f]{64}", body["digest"]))
    require(isinstance(body["legId"], str) and re.fullmatch(r"leg_[0-9a-f]{22}", body["legId"]))
    require(isinstance(body["mode"], str) and body["mode"] in MODES)
    require(type(body["refresh"]) is bool)
    clock = body.get("departureAt")
    if clock is not None:
        require(isinstance(clock, str) and CLOCK.fullmatch(clock))
        when = datetime.fromisoformat(clock)
        require(1970 <= when.year <= 2100)


def pair(data, leg_id):
    for day in data["days"]:
        items = day["items"]
        for prev, row in zip(items, items[1:]):
            leg = row.get("route") or {}
            if leg.get("legId") != leg_id:
                continue
            require(leg_id == itinerary.leg_key(day, prev, row) and
                    leg.get("previousId") == prev["id"] and leg.get("nextId") == row["id"],
                    409, "segment_changed")
            a, b = itinerary.endpoints(prev, row)
            require(all(p and p.get("id") and coords(p) and p.get("crs") == "WGS84"
                        and p.get("confidence") == "high" and public(p.get("name"), 120)
                        for p in (a, b)) and a["id"] != b["id"]
                    and leg.get("code") != "interchange"
                    and not itinerary.internal_change(prev, row, a, b), 422, "check_endpoints")
            # Only the two public gates actually bound to this receipt. In
            # particular, do not fall back to a POI after a gate was removed.
            for source, key, pin in (("origin", "fromPointId", a), ("destination", "toPointId", b)):
                ref = leg.get(source)
                require(isinstance(ref, dict) and public_point(ref) == public_point(pin)
                        and (leg.get("status") != "routed" and key not in leg or leg.get(key) == pin["id"]),
                        422, "check_endpoints")
            return day, prev, row, a, b
    require(False, 404, "not_found")


def access_pair(tools, prev, row, mode, avoid):
    """Reuse only the receipt's public places for a previously unmeasured leg.

    Make working copies. In particular a train must still start at its arrival
    station and an explicitly chosen gate must stay fixed. No coordinate or
    gate name comes from the comparison request.
    """
    prev, row = dict(prev), dict(row)
    a, b = itinerary.endpoints(prev, row)
    bindings = {}
    for stop, pin, other, side, field in ((prev, a, b, "exit", "origin"), (row, b, a, "entry", "destination")):
        if (stop.get("point") != pin or pin == stop.get("arrivalPoint") or
                stop.get(side+"Name") or stop.get(side+"Point") or
                pin.get("role") not in ("AREA", "PEAK", "STREET", "SUBJECT") or
                pin.get("precision") in ("building", "street_corner", "street_node", "station_meeting")):
            continue
        paired = stop.get("entryPoint" if side == "exit" else "exitPoint")
        chosen = approaches.boundary(tools, pin, stop.get("access") or [], other, side == "exit",
                                     mode, avoid, paired=paired)
        if (not chosen or chosen.get("id") in (None, pin["id"], other["id"]) or
                not public(chosen.get("name"), 120) or not chosen.get("source") or
                not approaches.same_area(pin, chosen) or coords(pin) == coords(chosen) or
                (mode != "walk" and chosen.get("pedestrianOnly"))):
            continue
        if (chosen.get("role") not in ("GATE", "EXIT" if side == "exit" else "ENTRANCE", "VISITOR")
                and not (chosen.get("role") == "SUBJECT" and chosen.get("kind") == "attraction"
                         and approaches._door_suffix(pin, chosen["name"]))):
            continue
        stop[side+"Point"], stop[side+"Name"], stop[side+"Reference"] = chosen, chosen["name"], True
        bindings[field] = pin["id"]
    return prev, row, bindings


def permitted(tools, route, now):
    """Respect a capability withdrawal even during a short double-tap handoff."""
    if route.get("status") != "routed":
        return True
    mode, provider = route["mode"], route["provider"]
    op = ("drive" if route.get("basedOn") == "drive" else "transit") if mode == "taxi" else mode
    if route.get("validUntil", 0) <= now or provider != "atlas" and not tools.active(provider, op):
        return False
    if route.get("timeBasis") == "departure_filter" and not tools.active(provider, "transit_day"):
        return False
    quote = route.get("taxiEstimate")
    if quote:
        who = quote.get("provider", provider)
        return (quote.get("validUntil", route["validUntil"]) > now and tools.active(who, "taxi") and
                (who != "baidu_map" or tools.active(who, "transit")))
    return True


def lookup(store, atlas, owner, pid, idem, body, *, replay_only=False):
    validate(body)
    factory = getattr(atlas, "tools_registry", None)
    require(factory is not None, 503, "atlas_unavailable")
    version, digest, mode = body["version"], body["digest"], body["mode"]
    signature = fingerprint([OP, body])
    command = store.scope("cmd", owner, pid, idem)

    def guard(db):
        current = db.execute("""SELECT 1 FROM plans p JOIN accounts a ON a.id=p.owner
            WHERE p.id=? AND p.owner=? AND p.version=? AND p.digest=? AND p.state='completed'
            AND p.updated>=? AND p.meta=? AND a.revoked IS NULL""",
            (pid, owner, version, digest, store.clock() - RETENTION, r["meta"])).fetchone()
        if not current:
            raise Obsolete()

    with store.db() as db:
        # Followers need only the permission marker. Do not decrypt a large
        # itinerary or the original request again for every simultaneous tap.
        columns = "meta" if replay_only else "result,meta,payload"
        r = db.execute("SELECT "+columns+" FROM plans WHERE id=? AND owner=?", (pid, owner)).fetchone()
        require(r, 404, "not_found")
        guard(db)
    policy = store.open(r["meta"], {})
    require(policy.get("search") is True and policy.get("routes") is True, 409, "routes_disabled")
    if not replay_only:
        packet = store.open(r["result"], {})
        require(packet.get("complete") is True and packet.get("version") == version
                and packet.get("digest") == digest, 409, "segment_changed")
        data = packet["plan"]
        day, prev, row, a, b = pair(data, body["legId"])
        for visit, side, pin, other in ((prev, "exit", a, b), (row, "entry", b, a)):
            if pin.get("precision") == "street_node":
                require(mode == "walk" and row["route"].get("mode") == "walk"
                        and visit.get(side+"Reference") is True and visit.get(side+"Name") == pin["name"]
                        and visit.get(side+"Point") == pin
                        and approaches.street_node(visit.get("point"), pin, other), 422, "check_endpoints")
        avoid = design.avoid_stairs(store.open(r["payload"]))
        window = itinerary.window(data, day, prev, row, mode)
        original = itinerary.depart(data, day, prev)
        departure = original
        if "departureAt" in body:
            value = body["departureAt"]
            departure = datetime.fromisoformat(value) if value is not None else None
            if departure:
                local = departure.astimezone(ZoneInfo(window.zone))
                require(local.utcoffset() == departure.utcoffset(), 422, "timezone_mismatch")
                departure = local
            if mode in ("drive", "transit", "taxi"):
                budget = window.available
                if budget is not None:
                    if original and departure:
                        shift = departure.astimezone(timezone.utc) - original.astimezone(timezone.utc)
                        budget -= int(shift.total_seconds() // 60)
                    else:
                        budget = None
                window = replace(window, when=departure.isoformat(timespec="minutes") if departure else "",
                                 available=budget)

    tools = TravelTools(atlas, factory(), store, owner, pid, version, guard=guard, routes=True)
    if not replay_only and any(p.get("precision") == "street_node" for p in (a, b)):
        require(tools.enhanced, 409, "routes_disabled")
    # An interrupted request is never replayed with its original idempotency
    # key. A new explicit tap still has to pass the persistent broker limits.
    with store.db(True) as db:
        guard(db)
        now = store.clock()
        prior = db.execute("SELECT sig FROM commands WHERE plan=? AND idem=?", (pid, command)).fetchone()
        require(not prior or prior["sig"] == signature, 409, "idempotency_conflict")
        db.execute("DELETE FROM tools WHERE plan=? AND op=? AND ts<?", (pid, OP, now - HANDOFF))
        cache_key = fingerprint([signature, tools.signature])
        old = db.execute("""SELECT answer FROM tools WHERE plan=? AND version=? AND op=? AND call_id=?""",
                         (pid, version, OP, cache_key)).fetchone()
        reply = store.open(old[0]) if old else None
        if reply and not permitted(tools, reply["route"], now):
            reply = None
        if prior:
            require(reply, 409, "segment_refresh_required")
            return reply
        # A waiter can acknowledge the identical encrypted handoff only.
        # Never retry or switch providers on behalf of a waiting HTTP thread.
        require(not replay_only or reply, 429, "segment_busy")
        limit = db.execute("SELECT count(*) FROM commands WHERE plan=?", (pid,)).fetchone()[0]
        require(limit < 2048, 429, "command_limit")
        db.execute("INSERT INTO commands VALUES(?,?,?)", (pid, command, signature))
        if reply:
            return reply

    bindings = {}
    if body.get("resolveAccess") and row["route"].get("status") != "routed":
        prev, row, bindings = access_pair(tools, prev, row, mode, avoid)
        a, b = itinerary.endpoints(prev, row)
    route = tools.route(a, b, mode, window=window, avoid_steps=avoid, fresh=body["refresh"])
    if bindings and route.get("status") == "routed":
        route = dict(route, resolvedAccess=bindings)
    if mode == "walk" and avoid:
        route["avoidSteps"] = True
    provider_hint = route.get("hint")
    itinerary.identify(data, day, prev, row, mode, route)
    for field, endpoint in (("origin", a), ("destination", b)):
        if field in bindings and endpoint.get("pedestrianOnly"):
            route[field]["pedestrianOnly"] = True
    # During a DST fall-back, two instants can share the same local clock
    # and ZoneInfo. Wall-clock datetime equality ignores the fold flag.
    unchanged = departure is original or (
        departure is not None and original is not None and
        departure.astimezone(timezone.utc) == original.astimezone(timezone.utc))
    if unchanged:
        route.update(plan.connection(data, day, prev, row, route))
    else:
        # The new departure is a local comparison. Never tell a traveller a
        # changed trip still has the original latest departure or margin.
        for key in ("departureAt", "arrivalAt", "safetyMinutes", "reserveMinutes", "latestDeparture",
                    "latestDepartureAt", "withoutSafetyAt", "deadline", "nightCheck"):
            route.pop(key, None)
        if mode == "transit":
            # identify() evaluates the original clock. A locally edited
            # comparison must not inherit an unrelated night-service hint.
            if provider_hint:
                route["hint"] = provider_hint
            else:
                route.pop("hint", None)
        if departure:
            route["departureAt"] = departure.isoformat(timespec="minutes")
            if mode == "transit" and (departure.hour < 6 or departure.hour >= 22):
                route["nightCheck"] = True
            if route.get("durationSeconds"):
                zone = ZoneInfo(row.get("timezoneId") or day.get("timezoneId") or data["timezone"])
                arrival = departure.astimezone(timezone.utc) + timedelta(seconds=route["durationSeconds"])
                route["arrivalAt"] = arrival.astimezone(zone).isoformat(timespec="seconds")
    reply = dict(id=pid, version=version, digest=digest, route=route, routeDigest=fingerprint(route))
    with store.db(True) as db:
        guard(db)
        require(permitted(tools, route, store.clock()), 409, "segment_changed")
        # Retain only a short, encrypted handoff. The reservation in commands
        # survives its expiry, and is deleted with the parent plan.
        db.execute("INSERT OR REPLACE INTO tools VALUES(?,?,?,?,?,?,?)",
                   (pid, version, OP, cache_key, signature, store.seal(reply), store.clock()))
    return reply
