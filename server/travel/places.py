"""Explicit public-place lookup in the editor. No planner, history or saved address."""
import re

from atlas.common import coords, locality
from .discovery import TravelTools
from .localities import public
from .quota import Broker
from .store import Obsolete, require

_FIELDS = {"name", "city", "kind"}
_KINDS = {"SIGHTSEEING", "SHOPPING", "FOOD", "HOTEL", "ACTIVITY", "TRANSIT", "TRANSPORT", ""}
_ID = re.compile(r"[\w.:-]{1,128}")


class _EditorBroker(Broker):
    def __init__(self, store, owner, guard, caps):
        self.client = owner
        super().__init__(store, store.scope("editor-public-place", owner),
                         "hour-" + str(int(store.clock() // 3600)),
                         guard=guard, limits=caps.limits, wait=3., maximum=60, per_revision=60,
                         allowed=lambda d: d.provider == "atlas" or
                         (caps.policy.get("enabled") is True and caps.enabled(d.provider, d.endpoint)))

    def _reference(self, db, key):
        db.execute("INSERT OR IGNORE INTO editor_resources(sig,owner) VALUES (?,?)", (key, self.client))


def candidates(result, area, city):
    """Only display named public points, under their actual municipality and source."""
    points = []
    seen = set()
    if result.get("status") == "matched" and result.get("point"):
        raw = [result["point"]]
    elif result.get("status") in ("ambiguous", "suggested"):
        raw = result.get("candidates") or []
    else:
        return []
    for p in raw[:12]:
        if not isinstance(p, dict):
            continue
        code, name, town = p.get("id"), p.get("name"), p.get("city")
        xy = coords(p)
        if (not isinstance(code, str) or not _ID.fullmatch(code) or code in seen or
                not public(name, 96) or not public(town, 48) or not xy or
                p.get("precision") in ("building", "station_meeting", "street_corner") or
                p.get("crs") != "WGS84" or not area.contains(xy) or
                locality(town) != locality(city) or not isinstance(p.get("source"), str)):
            continue
        source = p["source"].strip()
        if not source or len(source) > 138 or any(s in source for s in ("\n", "\r", "://", "@")):
            continue
        seen.add(code)
        district = p.get("district")
        points.append(dict(id=code, name=name, city=town, district=district if public(district, 48) else "",
                           lat=xy[0], lon=xy[1], crs="WGS84", source=source))
        if len(points) == 6:
            break
    return points


def lookup(store, atlas, owner, body):
    require(isinstance(body, dict) and set(body) == _FIELDS and
            isinstance(body["kind"], str) and body["kind"] in _KINDS and
            public(body["name"]) and public(body["city"], 40) and
            not re.search(r"(?:路|街|道|弄|巷)\s*\d+号", body["name"] + " " + body["city"]), 400, "public_place_required")
    factory = getattr(atlas, "tools_registry", None)
    require(factory is not None and atlas.health().get("status") == "ready", 503, "atlas_unavailable")

    def guard(db):
        if not db.execute("SELECT 1 FROM accounts WHERE id=? AND revoked IS NULL", (owner,)).fetchone():
            raise Obsolete()

    caps = factory()
    broker = _EditorBroker(store, owner, guard, caps)
    tools = TravelTools(atlas, caps, store, owner, broker.plan, guard=guard, broker=broker)
    city, label = body["city"].strip(), body["name"].strip()
    kind = body["kind"] if body["kind"] not in ("TRANSIT", "TRANSPORT") else ""
    result = tools.place(label, city, kind=kind)
    items = candidates(result, tools.area(city), city)
    with store.db() as db:
        guard(db)
    require(result.get("status") not in ("timeout", "unavailable"), 503, "place_unavailable")
    return dict(status="choices" if items else "missing", candidates=items)
