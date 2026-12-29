"""Select physical access points before dispatching a routing request."""
import re
import sqlite3
import struct
import time
from pathlib import Path

from atlas.common import coords, key, locality, metres, readonly, reference
from .localities import public

BOUNDARY = {"GATE", "ENTRANCE", "EXIT"}
LARGE = {"AREA", "PEAK", "STREET"}
SERVICE = re.compile(r"(?:游客(?:服务|接待|咨询)?中心|游客服务站|访客中心|案内所|Visitor ?Cent(?:er|re))$",re.I)
PRIMARY = re.compile(r"(?:正大?门|主门|主出入口|主入口|主出口|main ?(?:gate|entrance|exit))$",re.I)
DOOR = re.compile(r"(?:旅游区|风景区|景区)?(?:正大?门|主门|[东南西北]{1,2}大?门|[主东南西北]?(?:出入口|入口|出口))$")
VISIT_STREET = re.compile(r"(?:步行街|文化街|商业街|老街|古街|街区|夜市)$")


def station_key(name):
    return re.sub(r"(?:地铁站|地鐵站|地下鉄駅|站|駅)$", "", key(name))


def station_doors(tools, core):
    """Find entrances attached to the named metro, not nearby buildings.
    Multiple platforms may refer to the same station. The caller still needs
    an exact, unique door number. Do not geocode the number in isolation.
    """
    from atlas import places
    from .discovery import scoped_waypoint
    database = getattr(getattr(tools, "atlas", None), "db_file", None)
    label = station_key(core.get("name", ""))
    if (not isinstance(database, Path) or not callable(getattr(tools, "local", None))
            or not core.get("district") or not core.get("city") or len(label) < 2
            or not public(label) or core.get("kind") not in ("metro", "metro_station", "subway_station")
            or not coords(core) or core.get("role") != "STATION" or core.get("confidence") != "high"):
        return []

    def read(seconds):
        deadline = time.monotonic() + min(1., seconds)
        hits, seen = {}, set()
        try:
            with readonly(database) as db:
                for query in (label, label+"站"):
                    for row in places._query(db, query, False):
                        if time.monotonic() >= deadline:
                            return dict(status="missing")
                        if (row["id"] in seen or row["kind"] != "metro" or row["district"] != core["district"]
                                or locality(row["city"]) != locality(core["city"])
                                or station_key(row["name"]) != label):
                            continue
                        parent = places.point(row)
                        if metres(coords(core), coords(parent)) > 350:
                            continue
                        seen.add(row["id"])
                        if len(seen) > 8:
                            return dict(status="ambiguous")
                        for gate in places.access(db, row["id"]):
                            if gate.get("parentId") == row["id"] and gate.get("kind") == "subway_entrance":
                                hits[gate["id"]] = gate
            if 0 < len(hits) <= 64:
                return dict(status="matched", access=list(hits.values()))
        except (OSError, sqlite3.Error, KeyError, ValueError):
            pass
        return dict(status="missing")

    params = dict(metroDoors=1, site=scoped_waypoint(core), name=label,
                  city=core["city"], district=core["district"], snapshot=core.get("snapshotAt"))
    return tools.local("place", params, read).get("access", [])


def requires_entry(point):
    return point and point.get("role") in LARGE and point.get("kind") != "walkway"


def same_area(core, other):
    if not coords(core) or not coords(other) or other.get("crs")!="WGS84" or other.get("confidence")!="high":
        return False
    if other.get("provider")==core.get("provider") and other.get("parentId") not in (None, core["id"]):
        return False
    if (not core.get("city") or locality(core.get("city",""))!=locality(other.get("city","")) or
            all(p.get("district") for p in (core,other)) and
            locality(core["district"])!=locality(other["district"])):
        return False
    return metres(coords(core),coords(other))<(1700 if core["role"]=="STATION" else 4800)


def visitor_point(core, candidate):
    if not candidate or candidate.get("role") not in ("VISITOR","SUBJECT") or not same_area(core,candidate):
        return
    if candidate.get("kind") in ("parking","station","bus_stop","hotel","restaurant","shop","ticket"):
        return
    label=candidate.get("name","")
    if not public(label) or not SERVICE.search(label):
        return
    target=key(core["name"])
    name=key(SERVICE.sub("",label))
    # A visitor centre is a public meeting point, not a verified park gate.
    # Reject a branch, parking lot or a different attraction in the district.
    if not target or name!=target and candidate.get("parentId")!=core["id"]:
        return
    return dict(candidate, role="VISITOR", kind="visitor", precision="visitor_centre")


def forecourt(core, label, candidate):
    """A named public square may be a meeting point, never an inferred gate."""
    if not candidate or candidate.get("role") not in ("SUBJECT","VISITOR") or not same_area(core,candidate):
        return
    if (core.get("role") not in ("SUBJECT","STATION","AREA","STREET") or core.get("confidence")!="high" or
            candidate.get("kind") in ("hotel","parking","bus_stop","station","restaurant","shop","ticket") or
            metres(coords(core),coords(candidate))>900 or
            core["city"].removesuffix("市")!=candidate["city"].removesuffix("市")):
        return
    def clean(value):
        return re.sub(r"[\s·-]+","",value)
    site=clean(core["name"])
    name=clean(candidate.get("name",""))
    if (len(site)<2 or not public(label) or not public(candidate.get("name")) or name!=clean(label) or
            not re.fullmatch(re.escape(site)+r"(?:[东南西北]门?|站前|门前|入口|出口|前|中心)?广场",name)):
        return
    return dict(candidate, role="VISITOR", kind="visitor", precision="forecourt")


def _door_suffix(core, name):
    """Require a complete owner name followed only by a gate designation.
    西湖大学北门 is not an entrance to 西湖, irrespective of distance.
    """
    label = key(name)
    site = key(core["name"])
    town = locality(core["city"])
    for prefix in (site, town+site, town+"市"+site):
        if label.startswith(prefix) and DOOR.fullmatch(label[len(prefix):]):
            return True
    return False


def _indexed_access(tools, core):
    """A public gate can be independently indexed, without a parent ID.
    A prefix is for discovery only. Confirm the individual named node by
    exact catalogue lookup before considering it for a route.
    """
    from atlas import places
    from .discovery import scoped_waypoint
    database = getattr(getattr(tools, "atlas", None), "db_file", None)
    if not isinstance(database,Path) or not core.get("district") or not callable(getattr(tools,"local",None)):
        return []

    def read(seconds):
        deadline = time.monotonic() + min(1., seconds)
        hits = {}
        try:
            with readonly(database) as db:
                site = key(core["name"])
                town = locality(core["city"])
                for prefix in dict.fromkeys((site, town+site)):
                    for row in places._query(db, prefix, True):
                        if time.monotonic() > deadline:
                            return dict(status="missing")
                        if (row["id"] in hits or row["kind"] not in ("entrance","gate","exit","attraction","visitor")
                                or not row["id"].startswith("n") or not row["name"]
                                or locality(row["city"])!=town or row["district"]!=core["district"]):
                            continue
                        pin = places.point(row)
                        label = pin["name"]
                        if (not public(label) or not (_door_suffix(core,label) or
                                SERVICE.search(label) and key(SERVICE.sub("",label))==site)):
                            continue
                        hits[pin["id"]] = label
                        if len(hits)>6:
                            return dict(status="ambiguous")
                selected = []
                for ref,label in hits.items():
                    if time.monotonic() > deadline:
                        break
                    answer = places.lookup(db,label,core["city"],district=core["district"])
                    pin = answer.get("point")
                    if (answer["status"]=="matched" and pin and pin["id"]==ref and pin["name"]==label
                            and same_area(core,pin) and metres(coords(core),coords(pin))<=900):
                        selected.append(pin)
                return dict(status="matched" if selected else "missing", access=selected)
        except (sqlite3.Error, OSError, ValueError, KeyError):
            return dict(status="missing")

    params = dict(accessNames=1, site=scoped_waypoint(core), name=core["name"],
                  city=core["city"], district=core["district"], snapshot=core.get("snapshotAt"))
    return tools.local("place",params,read).get("access",[])


def boundary(tools, point, access, other, departure, mode, avoid, *, paired=None):
    if (not point or not coords(other) or coords(point) in (None,(0,0)) or not point.get("id")
            or point.get("confidence")!="high"):
        return
    role=point.get("role")
    if role in BOUNDARY or role in {"PICKUP","VISITOR","STREET_POINT"}:
        return
    if mode=="transit" and role=="STATION":
        return
    allowed = {"GATE","EXIT" if departure else "ENTRANCE"}
    def usable(p):
        if (not p or not p.get("source") or not p.get("id") or p["id"]==point["id"]
                or not p.get("name") or not same_area(point,p) or coords(p) in ((0,0),coords(point))
                or avoid and p.get("wheelchair")=="no" or mode!="walk" and p.get("pedestrianOnly")
                or p.get("country") and point.get("country") and p["country"]!=point["country"]):
            return False
        name = p["name"].replace("出入口","")
        if "出口" in name and not departure or "入口" in name and departure:
            return False
        return not re.search(r"员工|职工|内部专用|禁止通行|仅供车辆|施工|封闭|应急|消防|后勤|停车场|staff only", name, re.I)

    def prefer(p):
        return (avoid and p.get("wheelchair")!="yes", not PRIMARY.search(p["name"]),
                metres(coords(p),coords(other)), p["id"])

    def pick(options, *, indexed=False):
        valid = [p for p in options if usable(p)]
        doors = [p for p in valid if p.get("role") in allowed or
                 indexed and p.get("role")=="SUBJECT" and p.get("kind")=="attraction"
                 and _door_suffix(point,p["name"]) and metres(coords(point),coords(p))<=900]
        if doors:
            return min(doors,key=prefer)
        if requires_entry(point):
            for candidates in ([v for p in valid if (v:=visitor_point(point,p))],
                               [v for p in valid if (v:=forecourt(point,p["name"],p))]):
                if candidates:
                    return min(candidates,key=prefer)

    # Reuse an already bound bidirectional approach. One-way entrances,
    # walking-only points and inaccessible gates are checked again for this leg.
    existing = None
    if requires_entry(point) and paired:
        existing = pick([paired],indexed=True)
        if existing and (not avoid or existing.get("wheelchair")=="yes"):
            return existing
    selected = pick(access)
    if selected:
        return selected
    if existing:
        return existing
    if departure and mode=="walk" and role=="AREA":
        # The inventory still calls these entrances. The reviewed outside
        # approach is independent of which exit the venue will allow today.
        sides = [p for p in access if p.get("precision")=="gate_side" and p.get("pedestrianOnly")
                 and p.get("role")=="ENTRANCE" and p.get("reason") and usable(p)
                 and not (avoid and p.get("wheelchair")!="yes")]
        if len(sides)==1:
            return dict(sides[0], role="GATE", name=sides[0]["name"]+"外")
    if (not requires_entry(point) or not getattr(tools,"enhanced",False)
            or not (public(point.get("city")) and public(point.get("name")))
            or role=="STREET" and not VISIT_STREET.search(point["name"])):
        return
    if tools.area(point["city"]).market!="CN":
        return
    local = pick(_indexed_access(tools,point),indexed=True)
    if local:
        return local
    # Native street geometry has a dedicated pedestrian resolver. Never
    # expand an unverified street marker into a remote point search.
    if role=="STREET" and point.get("precision")=="street":
        return
    # One qualified public search, never city-wide aliases or guesses at a
    # compass direction. Leave an unresolved point to the explicit selector.
    label=point["name"]+("游客中心" if role=="PEAK" else "游客服务中心")
    placed=tools.place(label,point["city"],near=point)
    if placed.get("status")=="matched" and usable(placed.get("point")):
        return visitor_point(point,placed["point"])


def bind(tools, previous, row, mode, avoid):
    arrived = previous.get("dropoff") and previous["type"] in ("TRANSPORT","TRANSIT")
    a = previous.get("arrivalPoint" if arrived else "point")
    b = row.get("point")
    if not a or not b or a["id"]==b["id"]:
        return
    # A staging stop at the very same named gate must use the parent's
    # verified entrance. Do not generate a road between two providers'
    # pins for the same place. Never unify distinct entrances or branches.
    for stop, core, adjacent, direction in ((previous, a, row, "entry"), (row, b, previous, "exit")):
        gate=adjacent.get(direction+"Point")
        if (arrived or not gate or stop.get("type") not in ("BUFFER","ACTIVITY","FREE_TIME") or
                stop.get("locked") or core.get("role") not in BOUNDARY or gate.get("role") not in BOUNDARY
                or core.get("provider")==gate.get("provider") or not same_area(adjacent["point"],gate)
                or key(core["name"])!=key(gate["name"]) or key(stop["title"])!=key(core["name"])
                or locality(core.get("city",""))!=locality(gate["city"])
                or locality(core.get("district",""))!=locality(gate.get("district",""))
                or metres(coords(core),coords(gate))>100):
            continue
        if stop is previous:
            stop.update(exitName=gate["name"],exitPoint=gate,exitReference=True)
        else:
            stop.update(entryName=gate["name"],entryPoint=gate,entryReference=True)
    for leave,stop,core,other,direction in ((True,previous,a,b,"exit"),(False,row,b,a,"entry")):
        if leave and arrived or stop.get(direction+"Name"):
            continue
        paired=stop.get("entryPoint" if leave else "exitPoint")
        selected = boundary(tools,core,stop.get("access",[]),other,leave,mode,avoid,paired=paired)
        if not selected:
            continue
        stop[direction+"Name"]=selected["name"]
        stop[direction+"Point"]=selected
        stop[direction+"Reference"]=True
        if selected.get("precision") in ("visitor_centre","forecourt"):
            meeting_note(stop,selected)
        if selected.get("precision")=="gate_side" and selected.get("reason"):
            note=selected["reason"]
            if note not in stop.get("locationNote",""):
                stop["locationNote"]="。".join(filter(None,[stop.get("locationNote","").rstrip("。"),note]))


def meeting_note(stop, point=None):
    note = ("接驳按广场集合点计算，不代表正式出入口，请另留进出时间。"
            if (point or {}).get("precision")=="forecourt" else
            "接驳仅算到游客中心，进出景区和园内移动请另留时间。")
    if note not in stop.get("locationNote",""):
        stop["locationNote"]=stop.get("locationNote","")+note


# The point belongs to a named public street, not to a shop or building.
# Both the original way and the directional node must be native OSM objects.
STREET_NOTE = "接驳仅算到街道步行点，不代表门店或出入口。街内步行和停留请另留时间。"


def _osm(point, prefix):
    ident = point.get("id") if isinstance(point, dict) else None
    return (isinstance(ident, str) and re.fullmatch(prefix+r"[1-9][0-9]{0,17}", ident)
            and point.get("provider") in (None, "atlas") and point.get("confidence") == "high"
            and coords(point) not in (None, (0., 0.))
            and reference(ident) == (point.get("source"), point.get("url")))


def _street(core):
    return (_osm(core, "w") and core.get("role") == "STREET" and core.get("kind") == "street"
            and core.get("precision") == "street" and public(core.get("name"))
            and public(core.get("city")) and public(core.get("district")))


def clear_street_label(stop, core, side):
    """A partial timing repair may retain only the generated display name.
    Never geocode that label as a gate or reuse the old neighbour's node.
    """
    if not _street(core) or stop.get(side+"Name") != core["name"]+" · 步行路段":
        return
    point = stop.get(side+"Point") or {}
    if point and point.get("precision") != "street_node":
        return
    for field in ("Name", "Point", "Reference"):
        stop.pop(side+field, None)
    if STREET_NOTE in (stop.get("locationNote") or ""):
        note = stop.pop("locationNote").replace(STREET_NOTE, "")
        if note:
            stop["locationNote"] = note


def street_node(core, pin, other):
    """Validate the OSM provenance on initial dispatch and single-edge replay."""
    return bool(_street(core) and _osm(pin, "n") and pin.get("role") == "STREET_POINT"
                and pin.get("kind") == "street_point" and pin.get("precision") == "street_node"
                and pin.get("pedestrianOnly") is True and "interior" not in pin
                and pin.get("name") == core["name"]+" · 步行路段"
                and pin.get("parentId") == core["id"] and pin.get("city") == core["city"]
                and pin.get("district") == core["district"]
                and 4 <= metres(coords(pin), coords(core)) <= 3000 and coords(other)
                and other.get("id") != pin["id"] and metres(coords(pin), coords(other)) >= 25)


def _access_node(tools, core, other, avoid, priority):
    from atlas import streets
    from .discovery import scoped_waypoint

    def resolve(seconds):
        try:
            node = streets.endpoint(tools.atlas.root, core, coords(other),
                                    time.monotonic()+min(1.5, seconds), avoid)
        except (streets.BudgetExceeded, OSError, ValueError, KeyError, IndexError, struct.error):
            node = None
        if node:
            node = dict(node, precision="street_node", pedestrianOnly=True)
            if street_node(core, node, other):
                return dict(status="matched", point=node)
        return dict(status="missing", code="street")

    params = dict(streetNode=1, street=scoped_waypoint(core), name=core["name"],
                  other=scoped_waypoint(other), avoid=avoid, snapshot=core.get("snapshotAt"))
    result = tools.local("place", params, resolve, priority=priority)
    pin = result.get("point") if result.get("status") == "matched" else None
    return pin if street_node(core, pin, other) else None


def street_lookup(lookup, tools, previous, row, a, b, mode, avoid, window):
    """Wrap one encrypted step receipt. Recover only a disconnected walk.

    The original graph gets first refusal. Do not publish a node until an
    authorised router actually returns a walk bound to it. Restore the
    same node on lease replay, before auditing and identifying the leg.
    """
    if (mode != "walk" or not getattr(tools, "enhanced", False)
            or not hasattr(getattr(tools, "atlas", None), "root")):
        return lookup
    if _street(a):
        stop, side, core, other = previous, "exit", a, b
    elif _street(b):
        stop, side, core, other = row, "entry", b, a
    else:
        return lookup
    if (stop.get("point") != core or stop.get(side+"Name") or stop.get(side+"Point")
            or not coords(other) or other.get("confidence") != "high" or not public(other.get("name"), 120)
            or requires_entry(other) or other.get("role") in ("BUILDING", "STREET_POINT")
            or not public(other.get("city")) or locality(core["city"]) != locality(other["city"])):
        return lookup

    def wrapped(signature, producer):
        def query():
            first = producer()
            if first.get("status") != "schematic" or first.get("code") not in ("disconnected", "coverage"):
                return first
            from .discovery import ordered
            areas = tools.regions(a, b)
            options = [w for w in ordered(tools.caps, areas[0], mode)
                       if (not avoid or w == "heigit_ors") and tools.active(w, mode)] if areas else []
            if not options:
                return first
            pin = _access_node(tools, core, other, avoid, window.priority)
            if not pin:
                return first
            start, end = (pin, b) if side == "exit" else (a, pin)
            match = tools.route(start, end, mode, avoid_steps=avoid, window=window)
            if (match.get("status") != "routed" or match.get("mode") != mode
                    or match.get("provider") not in options or not tools.active(match["provider"], mode)
                    or match.get("fromPointId") != start["id"] or match.get("toPointId") != end["id"]
                    or match.get("fromPoint") or match.get("toPoint")):
                return first
            return dict(match, _streetNode=pin)

        answer = lookup([*signature, "street-node-v1", core["name"], core["district"]], query)
        if "_streetNode" not in answer:
            return answer
        answer = dict(answer)
        node = answer.pop("_streetNode")
        if (not street_node(core, node, other) or answer.get("mode") != "walk"
                or answer.get("status") != "routed"
                or answer.get("fromPointId") != (node if side == "exit" else a)["id"]
                or answer.get("toPointId") != (node if side == "entry" else b)["id"]):
            return dict(status="schematic", mode="walk", code="street", reason="街道步行点待核对")
        stop[side+"Point"] = node
        stop[side+"Name"] = node["name"]
        stop[side+"Reference"] = True
        if STREET_NOTE not in (stop.get("locationNote") or ""):
            stop["locationNote"] = (stop.get("locationNote") or "")+STREET_NOTE
        return answer
    return wrapped
