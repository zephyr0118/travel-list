"""Travel evidence, public entrances and immutable passenger commitments."""
from datetime import timedelta, timezone
import re

from atlas.common import coords, key, locality, metres
from . import plan, tickets
from .discovery import Window, active_point, public_point, scoped_waypoint
from .localities import GATE, gate_equivalent, public
from .store import fingerprint

_BOOKING = r"(?:已购(?:买)?(?:了)?|买好了?|已订(?:好)?|订好了?|已锁定|固定|已出票)"
_PREFIX = _BOOKING + r"(?:的)?(?:返程|回程|车票|火车票|高铁票|动车票|火车|高铁|动车|是|从|\s|[，、：:]){0,10}"
_STATION = r"(?P<station>[\u3400-\u9fffA-Za-z·]{2,14}(?:站|机场|码头|航站楼))"
_AT = r"(?P<clock>(?<!\d)\d{1,2}[:：]\d\d(?!\d))"
_LEAVES = r"\s*(?:准时)?(?:发车|出发|开车|起飞|开航|启航|离港)"
# A time before a stop might mean a booking time or an arrival. Require a
# departure verb, attached to the place, when interpreting that order.
TRAIN = re.compile(_PREFIX + _STATION + r"\s*[，,：:]?\s*" + _AT +
                   r"(?!\s*(?:到达|到站|抵达|进站|落地|降落))"
                   r"(?=[^\n。]{0,28}(?:发|开|票|航班|高铁|动车|车次|火车|乘车|起飞))")
TIME_FIRST = re.compile(_PREFIX + _AT + r"\s*(?:的)?(?:从|在)?\s*" + _STATION + _LEAVES)
BEFORE_PURCHASE = re.compile(_AT + r"\s*" + _PREFIX + _STATION + _LEAVES)
AFTER_PURCHASE = re.compile(r"(?:^|(?<=[\s，,。；;]))(?:(?:周|星期)[一二三四五六日天])?(?:从)?" +
                            _STATION + r"\s*" + _AT + _LEAVES +
                            r"(?:的)?(?:返程|回程)?(?:车票|高铁票|火车票|动车票|机票|船票)" + _BOOKING)
RESERVE = re.compile(r"(?:至少)?提前\s*(\d{1,3})\s*(分钟|小时|分)\s*(?:到|进|抵|办理)")
TIME = re.compile(r"(?<!\d)([01]?\d|2[0-3])[:：]([0-5]\d)(?!\d)")


def commitments(question):
    """Ground only explicit passenger instructions. Do not mine suggested stops or notes."""
    hits = sorted((m for rule in (TRAIN, TIME_FIRST, BEFORE_PURCHASE, AFTER_PURCHASE)
                   for m in rule.finditer(question)), key=lambda m: (m.start(), -m.end()))
    out = []
    end = -1
    for n, hit in enumerate(hits):
        if hit.start() < end or not tickets.asserted(question, hit.start(), hit.end()):
            continue
        name, hour = hit["station"], plan.clock(hit["clock"])
        if not hour or not public(name) or name.startswith(("到达", "抵达", "到站", "开往", "前往", "途经")):
            continue
        end = hit.end()
        limit = min(end + 100, hits[n+1].start()) if n+1 < len(hits) else end + 100
        tail = question[end:limit]
        reserve = RESERVE.search(tail)
        gate = (int(reserve[1]) * (60 if reserve[2] == "小时" else 1)) if reserve else 0
        if gate > 720:
            continue
        fixed = hit[0].startswith(("固定", "已锁定")) or hit[0].endswith(("固定", "已锁定"))
        if hit.re is BEFORE_PURCHASE:
            fixed = question[hit.end("clock"):end].lstrip().startswith(("固定", "已锁定"))
        booked = not fixed or tickets.confirms_payment(tail[:32])
        anchor = dict(name=name, time=hour, reserve=gate, purchased=booked)
        if anchor not in out:
            out.append(anchor)
            if len(out) == 16:
                break
    return out


def anchor_tickets(data, question):
    """Do not turn a point-in-time departure into a fictional ticket duration."""
    anchors = commitments(question)
    warnings = []
    for stop in anchors:
        label, hour, minutes = stop["name"], stop["time"], stop["reserve"]
        options = [(day, row) for day in data["days"] for row in day["items"]
                   if key(row.get("boarding") or row["title"]) == key(label) and
                   row.get("startTime") == hour and row["type"] in ("TRANSPORT","BUFFER")]
        if len(options) != 1:
            warnings.append(f"{label}须单列为 {hour} 固定发车，提前 {minutes} 分钟到站。"
                            "未知目的地可用同名 BUFFER 表示发车时刻，不填虚构的车程。")
            continue
        day, row = options[0]
        if row.get("locked") and row.get("gate", 0) < minutes:
            warnings.append(f"{label}现有锁定票的预留少于 {minutes} 分钟，保留原票，请核对")
            continue
        row.update(locked=True, fixedDeparture=True, fixedLevel="HARD",
                   gate=max(minutes, row.get("gate", 0)))
        if stop["purchased"]:
            row["purchased"] = True
        row.setdefault("subtype", "flight" if "机场" in label or "航站" in label
                       else "ferry" if "码头" in label else "rail")
    return warnings


def gate_point(tools, label, core, city, direction, access):
    """Allow named gates, not the centre of a park or an unrelated ticket office."""
    if not label or not core or not coords(core):
        return None
    # A number, direction or letter alone is not a unique public name.
    # Never ask a citywide index for "2号口" or "南门" and take its first hit.
    bare = key(label)
    station_exit = bool(re.fullmatch(r"(?:[a-z]\d?(?:[东西南北]{1,2})?口|\d{1,2}号?口)",bare))
    abbreviated = station_exit or bool(re.fullmatch(
        r"(?:[东西南北]{1,2}大?门|正大?门|主门|主?(?:出入口|入口|出口)|游客(?:服务|咨询|接待)?中心|游客服务站|访客中心)",bare))
    if abbreviated:
        name = core.get("name","")
        if (not public(name) or core.get("confidence") != "high" or
                station_exit and core.get("role")!="STATION"):
            return None
        label = key(name) + label.strip()
    if not public(label):
        return None
    from .approaches import SERVICE, visitor_point, forecourt
    if label.endswith("广场"):
        possible = [p for p in access if forecourt(core,label,p)]
        if len(possible)==1:
            return forecourt(core,label,possible[0])
        if not possible and label!=core["name"]:
            return forecourt(core,label,active_point(tools.place(label,city,near=core)))
        return None
    if SERVICE.search(label):
        possible = [p for p in access if key(p.get("name",""))==key(label) and visitor_point(core,p)]
        if len(possible)==1:
            return visitor_point(core,possible[0])
        found = active_point(tools.place(label,city,near=core))
        if found and key(found["name"])==key(label):
            return visitor_point(core,found)
        return None
    def correct(p):
        if not coords(p) or p.get("confidence") != "high":
            return False
        if p.get("role") in ("TICKET","PARKING","BRANCH","STATION","STREET","AREA") or p.get("kind") in (
                "restaurant","parking","station","bus_stop","platform","hotel","shop"):
            return False
        name = p.get("name","").replace("出入口","")
        if direction == "entry" and (p.get("role") == "EXIT" or "出口" in name):
            return False
        if direction == "exit" and "入口" in name:
            return False
        if not (p.get("role") in ("ENTRANCE", "EXIT", "GATE") or GATE.search(p.get("name", ""))):
            return False
        if p.get("parentId") and p.get("provider")==core.get("provider") and p["parentId"]!=core["id"]:
            return False
        if (p.get("crs")!="WGS84" or p.get("id")==core["id"] and p.get("role")!="GATE" and abbreviated
                or locality(p.get("city","")) not in (locality(core.get("city","")), locality(city))):
            return False
        return metres(coords(p), coords(core)) < (1700 if core.get("role")=="STATION" else 4800)
    def match(p):
        name, wanted = key(p.get("name","")), key(label)
        if abbreviated and name==bare:
            return p.get("parentId")==core["id"]
        return gate_equivalent(name,wanted) or name==key(core["name"])+wanted or wanted==key(core["name"])+name
    named = [p for p in access if correct(p) and match(p)]
    if len(named)==1:
        return named[0]
    if correct(core) and match(core):
        return core
    if station_exit and core.get("kind") in ("metro", "metro_station", "subway_station"):
        from .approaches import station_doors, station_key
        token = bare.removesuffix("口").removesuffix("号")
        expected = station_key(core["name"]) + token
        candidates = {p["id"]: p for p in station_doors(tools, core)
                      if p.get("id") and p.get("parentId") and p.get("kind") == "subway_entrance"
                      and p.get("role") in {"ENTRANCE", "GATE"} and correct(p)
                      and p.get("district") == core.get("district") and core.get("district")
                      and metres(coords(core), coords(p)) <= 550
                      and key(p.get("name","")) in (expected+"出入口", expected+"号出入口")}
        if len(candidates) == 1:
            return next(iter(candidates.values()))
        if candidates:
            return None
    p = active_point(tools.place(label, city, near=core))
    return p if p and correct(p) and match(p) else None


def endpoints(previous, row):
    alighting = previous.get("dropoff") and previous.get("type") in ("TRANSPORT", "TRANSIT")
    if alighting:
        start = previous.get("arrivalPoint")
    elif previous.get("exitName"):
        start = previous.get("exitPoint")
    else:
        start = previous.get("point")
    end = row.get("entryPoint") if row.get("entryName") else row.get("point")
    return start, end


def window(data, day, previous, row, mode):
    priority = 0 if (row.get("locked") or row.get("gate") or row.get("lastEntry") or
                     mode=="transit" or row.get("type")=="TRANSPORT") else 1
    zone = (previous.get("arrivalTimezoneId") or previous.get("timezoneId")
            or day.get("timezoneId") or data.get("timezone", ""))
    moment = depart(data, day, previous)
    when = ""
    if moment and mode in ("transit","drive","taxi"):
        when = moment.isoformat(timespec="minutes")
    budget = None
    if mode == "transit" and moment and row.get("startTime"):
        target = plan.local_start(day, row, data["timezone"])
        gap = (target.astimezone(timezone.utc) - moment.astimezone(timezone.utc)).total_seconds() // 60
        budget = int(gap) - (row.get("gate") or 0) - (row.get("extraMinutes") or 0)
    return Window(when, zone, priority, available=budget)


def depart(data, day, previous):
    if not day.get("date") or not previous.get("startTime"):
        return None
    dt = plan.local_start(day, previous, data["timezone"])
    zone = plan.ZoneInfo(previous.get("arrivalTimezoneId") or dt.tzinfo.key)
    return (dt.astimezone(timezone.utc) + timedelta(minutes=previous.get("durationMinutes",0))).astimezone(zone)


def leg_key(day, p, r):
    return "leg_" + fingerprint([day.get("dayIndex"), p["id"], r["id"]])[:22]


def identify(data, day, previous, row, mode, route):
    """Build the canonical leg. Never use a model-supplied numeric distance."""
    a,b = endpoints(previous,row)
    route.update(legId=leg_key(day,previous,row), previousId=previous["id"], nextId=row["id"], mode=mode)
    ctx = window(data,day,previous,row,mode)
    route["timezoneId"] = ctx.zone
    if a:
        route["origin"] = public_point(a)
    if b:
        route["destination"] = public_point(b)
    when = depart(data,day,previous)
    if not ctx.zone:
        route["timezoneId"] = data["timezone"]
    if when:
        route["departureAt"] = when.isoformat(timespec="minutes")
    if route.get("status") != "routed":
        route["evidence"] = "unverified"
        return route
    # A 7.0 client identifies every walk/drive/bike polyline in geometry
    # as OSM. Keep that wire format strictly for Atlas. The new client
    # validates the source, visits and receipt before drawing other lines.
    street = mode in ("walk","drive","bike") or mode=="taxi" and route.get("basedOn")=="drive"
    if street and route.get("provider") not in (None,"atlas") and route.get("geometry"):
        route["roadGeometry"] = route.pop("geometry")
    seconds = route.get("durationSeconds")
    if not seconds and route.get("durationMinutes"):
        seconds = route["durationMinutes"]*60
        route["durationSeconds"] = seconds
        route["timeResolution"] = "minute"
    if seconds and when:
        zone = plan.ZoneInfo(row.get("timezoneId") or day.get("timezoneId") or data["timezone"])
        arrival = when.astimezone(timezone.utc) + timedelta(seconds=seconds)
        route["arrivalAt"] = arrival.astimezone(zone).isoformat(timespec="seconds")
    if row.get("startTime") and route.get("durationMinutes"):
        opening = plan.local_start(day, row, data["timezone"])
        reserve = row.get("gate",0)
        travel = max(row.get("approach",0), route["durationMinutes"]) + row.get("extraMinutes",0)
        latest = opening.astimezone(timezone.utc) - timedelta(minutes=reserve + travel)
        local = latest.astimezone(plan.ZoneInfo(route["timezoneId"]))
        route.update(latestDeparture=local.strftime("%H:%M"), reserveMinutes=reserve,
                     safetyMinutes=max(0, travel-route["durationMinutes"]))
        if day.get("date"):
            route["latestDepartureAt"] = local.isoformat(timespec="minutes")
            theoretical = (latest + timedelta(minutes=route["safetyMinutes"])).astimezone(local.tzinfo)
            route["withoutSafetyAt"] = theoretical.isoformat(timespec="minutes")
        if row.get("fixedDeparture") or row.get("locked"):
            route["deadline"] = True
        if mode=="transit" and when and (when.hour<6 or when.hour>=22):
            route["nightCheck"] = True
            route["hint"] = "夜间班次未确认。请向运营方核实当日首末班，并安排替代交通。"
    return route

def timing_problems(data):
    """Describe only the deciding edges. Never send geometry back to the model."""
    bad = []
    for day in data["days"]:
        for prev, row in zip(day["items"], day["items"][1:]):
            r = row.get("route") or {}
            if not r.get("shortByMinutes"):
                continue
            bad.append({
                "dayIndex":day["dayIndex"], "from":prev["id"], "to":row["id"],
                "exit":(r.get("origin") or {}).get("name"), "entry":(r.get("destination") or {}).get("name"),
                **{k:r[k] for k in ("mode", "distanceM", "durationMinutes", "latestDepartureAt",
                                    "gapMinutes", "reserveMinutes", "safetyMinutes", "shortByMinutes") if k in r},
                "advice":r.get("advice")})
    return bad


def repair_days(data, problems):
    which = {p["dayIndex"] for p in problems}
    return [{"dayIndex":d["dayIndex"], "date":d.get("date"), "city":d.get("city"),
             "timezoneId":d.get("timezoneId"),
             "items":[{k:v for k,v in r.items() if k in {"id","title","type","city","notes","locked",
                      "fixedDeparture","approachMode","purchased",*plan.CLOCKS,*plan.MINUTES,*plan.SHORT,
                      "dateShift","timezoneId","arrivalTimezoneId"}} for r in d["items"]]}
             for d in data["days"] if d["dayIndex"] in which]


def correction_notes(data):
    """A supplier total is an estimate, never a second ride in the schedule."""
    warnings = []
    for day in data["days"]:
        for i, row in enumerate(day["items"]):
            route = row.get("route") or {}
            if route.get("nightCheck"):
                warnings.append(f"第{day['dayIndex']}天到{row['title']}为夜间接驳，班次未核实，出发前查首末班并备好替代交通。")
            if row.get("fixedDeparture") and route.get("status")!="routed":
                prev = day["items"][i-1] if i else {}
                notes = prev.get("notes") or ""
                if (prev.get("type") in ("FOOD", "ACTIVITY") and
                        prev.get("title") == (row.get("boarding") or row["title"]) and
                        prev["title"].endswith("站") and prev.get("city") == row.get("city") and
                        re.search("候车层|候车厅|候车室|站内用餐|不出站", notes) and
                        not re.search("站外|站旁|车站附近|再进站|(?<!不)出站", notes)):
                    warnings.append(f"{row['title']} {row['startTime']} 固定出发，站内步行与检票口待核。请按现场提示提前就位。")
                    continue
                warnings.append(f"{row['title']} {row['startTime']} 固定出发，路上时间未核实。"
                                "请核对接驳，提前到站。")
    return warnings


def inherit_details(old, new):
    """Preserve unmodified information omitted from a partial timing patch."""
    source = {r["id"]:r for r in plan.readings(old)}
    before_cities = {r["id"]: d.get("city") for d in old["days"] for r in d["items"]}
    after_cities = {r["id"]: d.get("city") for d in new["days"] for r in d["items"]}
    for row in plan.readings(new):
        before = source.get(row["id"])
        if not before or (row["title"],row["type"]) != (before["title"],before["type"]):
            continue
        for k in ("entryName","exitName","address","priceNote","bookingNote","openingHoursRaw",
                  "entranceNote","notes","lastEntry","closingTime","sources"):
            if k in before:
                row.setdefault(k,before[k])
        plan.keep_visit_steps(row, before, after_cities.get(row["id"]), before_cities.get(row["id"]))


def correct_interchange(data, raw, changes):
    """Repair a generated transfer estimate, never a traveller's ticket.

    A planner can initially charge the whole feeder journey again after
    explicitly projecting it into bus / metro rows. Only a same-station
    interchange in the original draft may use a corrected walking margin.
    Times, gate, safety reserve, ticket facts and incoming paid rides stay
    protected, even if the model tries changing them in the same patch.
    """
    if not isinstance(raw, dict) or not isinstance(raw.get("days"), list):
        return
    proposals = plan.day_map(raw)
    for day in data["days"]:
        proposed = proposals.get(day["dayIndex"], {}).get("items")
        if not isinstance(proposed, list):
            continue
        for prev, dest in zip(day["items"], day["items"][1:]):
            if (not dest.get("fixedDeparture") or dest.get("approachMode") not in (None, "transit")
                    or prev.get("type") != "TRANSIT" or prev.get("subtype") not in ("metro", "tram", "bus")
                    or not prev.get("dropoff") or not prev.get("durationMinutes")
                    or prev.get("locked") or prev.get("purchased") or dest.get("route")
                    or key(prev["dropoff"]) != key(dest.get("boarding") or dest["title"])):
                continue
            city = locality(dest.get("city") or day.get("city", ""))
            if not city or city != locality(prev.get("arrivalCity") or prev.get("city") or day.get("city", "")):
                continue
            found = [r for r in proposed if isinstance(r,dict) and r.get("title")==dest["title"]
                     and r.get("id",dest["id"])==dest["id"] and r.get("type")==dest["type"]
                     and r.get("startTime")==dest.get("startTime") and r.get("approachMode")=="walk"]
            if len(found)!=1:
                continue
            walk = found[0].get("approach")
            if (type(walk) is int and 0 < walk < dest.get("approach",0) and
                    dest["approach"]-walk >= prev["durationMinutes"]):
                dest.update(approach=walk, approachMode="walk")
                changes.append(f"到达{dest['title']}的接驳已单列，站内步行预留{walk}分钟，进站和机动时间另计。")


def normalize_local_rides(data):
    """Convert only a redundant, unticketed local transfer into an approach.

    Preserve the first stop, actual start and total time. A metro stop and
    an adjacent rail concourse may have different POI IDs. Never query a
    second metro ride between the two, or discard an intercity booking.
    """
    for day in data.get("days", []):
        for start, dest in zip(day["items"], day["items"][1:]):
            if (start["type"]!="TRANSIT" or start.get("subtype") not in ("metro", "bus", "tram")
                    or not start.get("startTime") or not start.get("durationMinutes") or not dest.get("startTime")
                    or not start.get("dropoff") or any(start.get(k) for k in (
                        "purchased", "locked", "fixedDeparture", "gate", "extraMinutes", "bookingNote",
                        "actualCostMinor", "arrivalTimezoneId", "exitName"))
                    or dest.get("locked") or dest.get("approachMode") not in (None,"transit","walk")):
                continue
            if locality(start.get("arrivalCity") or start.get("city") or day.get("city","")) != locality(
                    dest.get("city") or day.get("city","")):
                continue
            if locality(start.get("city") or day.get("city","")) != locality(dest.get("city") or day.get("city","")):
                continue
            if key(start["dropoff"]) not in (key(dest["title"]), key(dest.get("boarding",""))):
                continue
            boarding = start.get("boarding") or start["title"]
            if key(boarding).replace("地铁站","站")!=key(start["title"]).replace("地铁站","站"):
                continue
            dest["approachMode"]="transit"
            # Any distinct transfer margin already specified is preserved.
            dest["approach"] = min(1440, start["durationMinutes"]+dest.get("approach",0))
            start.update(type="BUFFER", subtype="departure_point", durationMinutes=0)
            for name in ("boarding","dropoff","arrivalCity","service"):
                start.pop(name,None)


def internal_change(previous, row, a, b):
    """Separate an indoor, same-name interchange from a new street journey."""
    name=previous.get("dropoff")
    if (not name or not a or not b or a["id"]==b["id"] or
            key(name)!=key(row.get("boarding") or row["title"]) or
            any(p.get("role")!="STATION" for p in (a,b))):
        return False
    return (locality(a.get("city",""))==locality(b.get("city","")) and
            metres(coords(a),coords(b))<800)
