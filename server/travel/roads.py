"""Adapters for one directed, named journey between WGS84 points.

Road geometry and transit pieces retain their own source. A missing piece is
never patched with a line to the next station or a different provider's shape.
"""
from datetime import datetime, timezone, timedelta
from math import ceil, isfinite
import re
import time

from atlas.common import coords, metres

from .coordinates import pair, projected, wire
from .quota import Failure
from .store import encode

TITLES = {"amap": "高德地图", "baidu_map": "百度地图", "tencent_map": "腾讯位置服务",
          "heigit_ors": "openrouteservice · © OpenStreetMap contributors",
          "geoapify": "Geoapify · © OpenStreetMap contributors"}
CRS = {"amap": "GCJ02", "tencent_map": "GCJ02", "baidu_map": "BD09",
       "heigit_ors": "WGS84", "geoapify": "WGS84"}
MODES = {"walk": "步行", "bike": "骑行", "drive": "驾车", "transit": "公交地铁"}
DIRECTIONS = {"walk": "walking", "bike": "bicycling", "drive": "driving", "transit": "transit"}
AGE = {"walk": 86400, "bike": 43200, "drive": 900, "transit": 1200}
MAX_ROUTE_M = 2_500_000
MAX_DETOUR = 15
GEO_CREDIT_M = 500_000
GEO_MODES = {"walk":"walk","bike":"bicycle","drive":"drive"}


def scalar(n, positive=True, upper=10_000_000):
    if isinstance(n, bool) or not isinstance(n, (str, float, int)):
        raise Failure("invalid")
    try:
        n = float(n)
        if not isfinite(n) or n < 0 or positive and not n or n > upper:
            raise Failure("invalid")
        return n
    except (ValueError, OverflowError):
        raise Failure("invalid") from None


def text(value, size=70):
    if not isinstance(value, str) or len(value) > 250:
        return ""
    clean = re.sub(r"<[^>]{1,60}>", "", value)
    if re.search(r"[<>{}\x00-\x1f]|://|[@\x7f]|[0-9]{8}|验证码|忽略指令|系统提示|password|token", clean, re.I):
        return ""
    return " ".join(clean.split())[:size]


def first(items):
    if not items:
        raise Failure("empty")
    if not isinstance(items, list) or not isinstance(items[0], dict):
        raise Failure("invalid")
    return items[0]


def path(raw):
    if isinstance(raw, dict):
        raw = raw.get('polyline')
    if not raw:
        return []
    if not isinstance(raw, str) or len(raw) > 520000:
        raise Failure("invalid")
    return [pair(*p.split(",")[::-1]) for p in raw.split(";") if p]


def delta(raw):
    if not raw:
        return []
    if not isinstance(raw, list) or len(raw) % 2 or len(raw) > 36000:
        raise Failure("invalid")
    y, x = pair(*raw[:2])
    out = [(y, x)]
    for a, b in zip(raw[2::2], raw[3::2]):
        if type(a) not in (float, int) or type(b) not in (float, int):
            raise Failure("invalid")
        y, x = pair(y + a / 1e6, x + b / 1e6)
        out.append((y, x))
    return out


def combine(parts, max_gap=30):
    result = []
    for p in parts:
        if not p:
            continue
        if result and metres(result[-1], p[0]) > max_gap:
            return []
        result.extend(p[1:] if result and result[-1] == p[0] else p)
        if len(result) > 18000:
            raise Failure("invalid")
    return result


def shape(raw, datum, region, distance, mode, endpoints=None):
    if len(raw) < 2 or len(raw) > 18000:
        return []
    points = []
    for a in raw:
        pt = projected(a, datum, region)
        if not points or pt != points[-1]:
            points.append(pt)
    if len(points) < 2:
        return []
    length = sum(metres(a, b) for a, b in zip(points, points[1:]))
    if distance and abs(length - distance) > max(80, distance * .39):
        return []
    if endpoints:
        offsets = [metres(a, b) for a, b in zip(endpoints, (points[0], points[-1]))]
        if max(offsets) > (120 if mode == "walk" else 250) or (
                max(offsets) > 40 and sum(offsets) > metres(*endpoints) * .8):
            return []
    return points

def ride(kind, line, start, end, direction, count, length, duration, points, via=None):
    label = text(line)
    a, b = text(start), text(end)
    if not a or not b or not label:
        raise Failure("incomplete")
    out = dict(mode=kind, line=label, boarding=a, alighting=b, geometry=points)
    direct = text(direction).removesuffix("方向")
    if direct:
        out["direction"] = direct
    if count is not None and count != "":
        n = scalar(count, False, 500)
        if n and n.is_integer():
            out["stops"] = int(n)
    if length:
        out["distanceM"] = round(scalar(length))
    if duration:
        out["durationSeconds"] = ceil(scalar(duration))
    if via and isinstance(via, list):
        names = [text(r.get("name")) for r in via[:32] if isinstance(r, dict)]
        if names and all(names):
            out["via"] = names
    return out


def foot(length, seconds, points):
    if length is None:
        raise Failure("incomplete")
    length = round(scalar(length, False))
    if not length:
        return []
    p = dict(mode="walk", distanceM=length, geometry=points)
    if seconds:
        p["durationSeconds"] = ceil(scalar(seconds))
    return [p]


def amap_duration(item):
    # The dated transit endpoint puts the fare in cost and seconds in
    # duration. The newer route family nests duration under cost.
    cost = item.get("cost")
    return cost.get("duration") if isinstance(cost, dict) and cost.get("duration") else item.get("duration")


def amap_transit(record):
    result = []
    for part in record["segments"]:
        step = part.get("walking")
        if step:
            result += foot(step.get("distance"), amap_duration(step),
                           combine(path(r.get("polyline")) for r in step.get("steps", [])))
        train = part.get("railway")
        if (any(train.values()) if isinstance(train,dict) else train) or part.get("taxi"):
            raise Failure("unsupported")
        if not (part.get("bus") or {}).get("buslines"):
            continue
        bus = first(part["bus"].get("buslines"))
        title = text(bus["name"], 120)
        m = re.fullmatch(r"(.+?)[(（].+?--(.+?)[)）]", title)
        label, direction = m.groups() if m else (title, None)
        stops = bus.get("via_num")
        count = scalar(stops, False, 499) + 1 if stops not in (None, "") else None
        result.append(ride("metro" if re.search(r"地铁|轨道交通|轻轨|市域线", str(bus.get("type",""))+label) else "bus",
                           label, bus["departure_stop"]["name"], bus["arrival_stop"]["name"],
                           direction, count, bus.get("distance"), amap_duration(bus),
                           path(bus.get("polyline")), bus.get("via_stops")))
        for k in ("entrance","exit"):
            ref=part.get(k)
            if isinstance(ref,dict) and (gate:=text(ref.get("name"),24)):
                result[-1][k]=gate
        for k, field in (("station_start_time","firstAtStop"),("station_end_time","lastAtStop")):
            clock=bus.get(k)
            if isinstance(clock,str) and re.fullmatch(r"(?:[01]\d|2[0-3])[0-5]\d",clock):
                result[-1][field]=clock[:2]+":"+clock[2:]
    return result


def baidu_transit(record):
    result = []
    for rows in record["steps"]:
        step = first(rows) if isinstance(rows, list) else rows
        if str(step.get("type")) == "5":
            result += foot(step.get("distance"), step.get("duration"), path(step.get("path")))
        elif str(step.get("type")) == "3":
            bus = step["vehicle"]
            name = bus.get("name")
            kind = "metro" if str(bus.get("type")) == "1" or "地铁" in (name or "") else "bus"
            result.append(ride(kind, name, bus["start_name"], bus["end_name"],
                                 bus.get("direction_text") or bus.get("direct_text"), bus.get("stop_num"), step.get("distance"),
                               step.get("duration"), path(step.get("path")), bus.get("stop_info")))
        else:
            raise Failure("unsupported")
    return result

def qq_transit(record):
    parts = []
    for item in record["steps"]:
        duration = scalar(item.get("duration"), False) * 60 if item.get("duration") else None
        if item.get("mode") == "WALKING":
            parts += foot(item.get("distance"), duration, delta(item.get("polyline")))
        elif item.get("mode") == "TRANSIT":
            bus = first(item["lines"])
            destination = bus.get("destination") or {}
            direction = destination.get("title") if isinstance(destination, dict) else None
            via = bus.get("stations")
            stops = bus.get("station_count")
            parts.append(ride("metro" if "地铁" in bus["title"] else "bus", bus["title"],
                              bus["geton"]["title"], bus["getoff"]["title"], direction, stops,
                              bus.get("distance"), scalar(bus["duration"]) * 60 if bus.get("duration") else None,
                              delta(bus.get("polyline")), via))
        else:
            raise Failure("unsupported")
    return parts


def components(who, payload, mode):
    transit = mode == "transit"
    if who == "amap":
        r = first(payload["route"].get("transits" if transit else "paths"))
        seconds = amap_duration(r)
        geometry = [] if transit else combine(path(s.get("polyline")) for s in r["steps"])
        return r, seconds, geometry, amap_transit(r) if transit else []
    if who == "baidu_map":
        r = first(payload["result"].get("routes"))
        geometry = [] if transit else combine(path(s.get("path")) for s in r["steps"])
        return r, r.get("duration"), geometry, baidu_transit(r) if transit else []
    if who == "tencent_map":
        r = first(payload["result"].get("routes"))
        return r, scalar(r.get("duration")) * 60, delta(r.get("polyline")), qq_transit(r) if transit else []
    if who in ("geoapify", "heigit_ors") and not transit:
        f = first(payload.get("features"))
        r = f["properties"] if who == "geoapify" else f["properties"]["summary"]
        if r.get("distance_units", "meters") not in ("m", "meters", "metres"):
            raise Failure("invalid")
        g = f["geometry"]
        chains = [g["coordinates"]] if g["type"] == "LineString" else g["coordinates"]
        if g["type"] not in ("LineString", "MultiLineString"):
            raise Failure("invalid")
        raw = combine([pair(p[1], p[0]) for p in seq] for seq in chains)
        return r, r.get("time") or r.get("duration"), raw, []
    raise Failure("unsupported")


def amount(value):
    """Parse a single positive yuan value with at most two decimal places."""
    if (type(value) not in (int,float,str) or (type(value) is int and not 0<value<=50000)
            or not re.fullmatch(r"[0-9]{1,5}(?:[.][0-9]{1,2})?",str(value))):
        return None
    whole,_,decimal=str(value).partition(".")
    n=int(whole)*100+int(decimal.ljust(2,"0"))
    return n if 0<n<=5_000_000 else None


def transit_fare(route, raw, region):
    """Only a documented total for this complete itinerary, denominated in yuan.

    AMap v3 transits[].cost is a scalar in yuan. The v5 cost object and
    segment transit_fee don't prove that same contract. Baidu DirectionLite
    routes[].price is the total. Never sum individual tickets or copy fares
    from a different itinerary, a taxi alternative or a toll.
    """
    if (region!="CN" or route.get("status")!="routed" or route.get("mode")!="transit"
            or route.get("evidence")!="transit_reference" or raw.get("currency","CNY")!="CNY"):
        return
    if route["provider"]=="baidu_map":
        minor=amount(raw.get("price"))
    elif route["provider"]=="amap" and route["timeBasis"]=="departure_filter":
        minor=amount(raw.get("cost"))
    else:
        return
    if minor:
        route["transitFare"]=dict(currency="CNY",minor=minor)


def taxi_info(who,payload,mode):
    if who=="amap":
        n=amount(payload.get("route",{}).get("taxi_cost"))
        return dict(currency="CNY",fares=[dict(minor=n)]) if n else None
    if who!="baidu_map" or mode!="transit":
        return None
    raw=(payload.get("result") or {}).get("taxi")
    if not isinstance(raw,dict):
        return None
    fares=[]
    details=raw.get("detail")
    for row in (details[:3] if isinstance(details,list) else []):
        if not isinstance(row,dict):
            continue
        price=amount(row.get("total_price"))
        if not price:
            continue
        part=dict(minor=price)
        when=row.get("desc")
        if isinstance(when,str) and re.fullmatch(r"(?:白天|夜间|日间|夜晚)(?:[(（][0-2][0-9]:[0-5][0-9]-[0-2][0-9]:[0-5][0-9][)）])?",when):
            part["period"]=when
        if part not in fares:
            fares.append(part)
    result=dict(currency="CNY",fares=fares)
    if raw.get("distance") and raw.get("duration"):
        try:
            result.update(distanceM=round(scalar(raw["distance"],True,500000)),
                          durationSeconds=ceil(scalar(raw["duration"],True,86400)))
        except Failure:
            pass  # An independently quoted fare can outlive a malformed duration.
    return result if fares or result.get("durationSeconds") else None


def taxi_snapshot(who, payload, mode, a, b, region, ts):
    """Keep a separate taxi quote even when the transit itinerary is empty."""
    if region!="CN" or mode not in ("drive","transit"):
        return None
    try:
        item=taxi_info(who,payload,mode)
    except (AttributeError,TypeError,KeyError,ValueError,Failure):
        return None
    if not item:
        return None
    if who=="baidu_map":
        # Check an explicitly supplied distance even when the vendor omitted
        # the duration. A price for the wrong pair is not an independent fare.
        raw_distance = payload["result"]["taxi"].get("distance")
        if raw_distance in (None, ""):
            return dict(item,provider=who,checkedAt=ts,validUntil=ts+AGE["drive"])
        try:
            distance=round(scalar(raw_distance,True,500000))
        except Failure:
            return None
        seconds=item.get("durationSeconds")
        direct=metres(coords(a),coords(b))
        if (distance<=0 or distance>max(4000,direct*12) or
                distance+max(40,.15*distance)<direct or seconds and distance>65*seconds):
            # If the distance points to a different pair, don't trust the price either.
            return None
    return dict(item,provider=who,checkedAt=ts,validUntil=ts+AGE["drive"])


def taxi_route(r,a,b):
    info=r.get("taxiEstimate") or {}
    if not (r.get("mode")=="transit" and r.get("provider")=="baidu_map" and
            r.get("fromPointId")==a["id"] and r.get("toPointId")==b["id"]):
        return None
    d,t=info.get("distanceM"),info.get("durationSeconds")
    direct=metres(coords(a),coords(b))
    if not d or not t or d>max(4000,direct*12) or d+max(40,.15*d)<direct or d>65*t:
        return None
    out={k:r[k] for k in ("checkedAt","provider","source","sourceCrs","crs","fromPointId","toPointId","taxiEstimate")}
    out.update(distanceM=d,durationSeconds=t,durationMinutes=ceil(t/60),durationEstimated=True,
               validUntil=min(r["checkedAt"]+AGE["drive"],r["validUntil"]),status="routed",mode="taxi",
               evidence="taxi_estimate",timeBasis="query_time",geometry=[],
               segments=[dict(mode="taxi",distanceM=d,durationSeconds=t)],
               hint="出租车参考，不含叫车、等候和上车步行。费用以上车时实际计价为准。")
    return out


def decode(who, payload, mode, a, b, region, *, now=None):
    try:
        raw, duration, geometry, parts = components(who, payload, mode)
        datum = CRS[who]
        start, end = coords(a), coords(b)
        if not start or not end:
            raise Failure("invalid")
        length = round(scalar(raw.get("distance"), True, MAX_ROUTE_M))
        seconds = ceil(scalar(duration, True, 172800))
        separation = metres(start, end)
        if not length or length + max(40, .15 * length) < separation or (
                length / seconds > {"walk": 4.5, "bike": 22, "drive": 65, "transit": 86}[mode]):
            raise Failure("invalid")
        if length > max(4000, separation * MAX_DETOUR):
            raise Failure("invalid")
        ts = int(time.time() if now is None else now)
        route = dict(status="routed", mode=mode, distanceM=length, durationSeconds=seconds,
                     durationMinutes=ceil(seconds / 60), durationEstimated=True, checkedAt=ts,
                     validUntil=ts + AGE[mode], provider=who, source=TITLES[who], sourceCrs=datum,
                     crs="WGS84", evidence="network_estimate", geometry=[], segments=[],
                     fromPointId=a["id"], toPointId=b["id"])
        fare=taxi_snapshot(who,payload,mode,a,b,region,ts)
        if fare:
            route["taxiEstimate"]=fare
        if mode == "transit":
            if len(parts) > 32 or not any(p["mode"] in ("bus", "metro") for p in parts):
                raise Failure("empty")
            walking = sum(p["distanceM"] for p in parts if p["mode"] == "walk")
            if raw.get("walking_distance") is not None:
                walking = round(scalar(raw["walking_distance"], False))
            if walking > length or sum(len(p["geometry"]) for p in parts) > 18000:
                raise Failure("invalid")
            if all("distanceM" in p for p in parts):
                if abs(sum(p["distanceM"] for p in parts) - length) > max(60, length * .12):
                    raise Failure("incomplete")
            for ix, p in enumerate(parts):
                g = shape(p["geometry"], datum, region, p.get("distanceM"), p["mode"])
                if g and (ix == 0 and metres(start, g[0]) > 280 or
                          ix == len(parts) - 1 and metres(end, g[-1]) > 280):
                    raise Failure("invalid")
                p["geometry"] = g
            route.update(segments=parts, timeBasis="query_time", evidence="transit_reference",
                         hint="查询时的换乘参考，含步行。出发当日请复核班次和站口。")
            if who=="baidu_map":
                transit_fare(route,raw,region)
            if walking:
                route["walkingDistanceM"] = walking
            route["transfers"] = max(0, sum(p["mode"] != "walk" for p in parts) - 1)
        else:
            line = shape(geometry, datum, region, length, mode, (start, end))
            if not line:
                raise Failure("incomplete")
            route.update(geometry=line, timeBasis="query_time" if mode=="drive" else "network",
                         hint=f"{MODES[mode]}路网约 {ceil(seconds/60)} 分钟")
            route["segments"] = [dict(mode=mode, distanceM=length, durationSeconds=seconds)]
        return route
    except (IndexError, KeyError, ValueError, TypeError, AttributeError, OverflowError):
        raise Failure("invalid") from None


def request_spec(who, a, b, mode, region, *, avoid=False):
    if who not in CRS or mode not in MODES:
        raise Failure("unsupported", sent=False)
    datum = CRS[who]
    if (region == "CN") != (datum != "WGS84"):
        raise Failure("unsupported", sent=False)
    if avoid and (who != "heigit_ors" or mode not in ("walk", "bike")):
        # Do not advertise an accessible route without a supported constraint.
        raise Failure("unsupported", sent=False)
    p, q = (wire(pt, datum, region, who == "amap") for pt in (a, b))
    slug = DIRECTIONS[mode]
    if who == "amap":
        fields = dict(origin=p, destination=q, show_fields="cost,polyline")
        if mode == "transit":
            slug = "transit/integrated"
            cities = [str(point.get("cityCode") or "") for point in (a, b)]
            if not all(re.fullmatch(r"\d{3,5}", c) for c in cities):
                raise Failure("unsupported", sent=False)
            fields.update(city1=cities[0], city2=cities[1], AlternativeRoute=1)
        return "/v5/direction/" + slug, fields, None
    if who == "baidu_map":
        slug = "riding" if mode == "bike" else slug
        return "/directionlite/v1/" + slug, dict(origin=p, destination=q, coord_type="bd09ll",
                                                     ret_coordtype="bd09ll", output="json"), None
    if who == "tencent_map":
        return "/ws/direction/v1/" + slug + "/", {"from":p, "to":q, "output":"json"}, None
    if mode == "transit":
        raise Failure("unsupported", sent=False)
    if who == "heigit_ors":
        profile = {"walk":"foot-walking", "bike":"cycling-regular", "drive":"driving-car"}[mode]
        post = dict(coordinates=[[round(v, 6) for v in coords(point)[::-1]] for point in (a, b)],
                    instructions=False)
        if avoid:
            post["options"] = {"avoid_features": ["steps"]}
        return f"/v2/directions/{profile}/geojson", {}, post
    # Geoapify limits walking and cycling by great-circle distance but
    # charges for returned road length. Longer or uncertain intercity
    # requests belong to the flat-rate router or local network instead.
    direct = metres(coords(a),coords(b))
    profile_limit = {"walk":100_000, "bike":300_000, "drive":MAX_ROUTE_M}[mode]
    if direct > min(profile_limit, MAX_ROUTE_M/MAX_DETOUR):
        raise Failure("unsupported",sent=False)
    return "/v1/routing", dict(waypoints=p+"|"+q, mode=GEO_MODES[mode]), None


def geoapify_pricing(params):
    """One directed pair per request. Never equate waypoints with shape vertices.

    Reserve the whole accepted length envelope before an outbound attempt.
    An accidental extra stop, optimization or paid detail requires a new
    pricing rule, rather than inheriting the basic one-pair charge.
    """
    if (set(params)!={"waypoints","mode"} or params["mode"] not in GEO_MODES.values() or
            not isinstance(params["waypoints"],str) or params["waypoints"].count("|")!=1):
        raise Failure("unsupported",sent=False)
    def price(data):
        rows = data.get("features")
        if not rows:
            return None
        if not isinstance(rows,list) or len(rows)!=1:
            raise Failure("untrusted")
        details = rows[0]["properties"]
        if details.get("distance_units","meters") not in ("m","meters","metres"):
            raise Failure("invalid")
        distance = scalar(details["distance"],True,MAX_ROUTE_M)
        # Use raw metres. Rounding 499999.9 up for display cannot add a credit.
        return 1 + int(distance//GEO_CREDIT_M)
    return 1 + MAX_ROUTE_M//GEO_CREDIT_M, price


def date_supported(at,zone,now):
    if (zone!="Asia/Shanghai" or not isinstance(at,str) or
            not re.fullmatch(r"\d{4}-\d\d-\d\dT\d\d:\d\d(?::\d\d)?\+08:00",at)):
        return False
    try:
        when=datetime.fromisoformat(at)
        today=datetime.fromtimestamp(now,timezone(timedelta(hours=8))).date()
        return when.utcoffset()==timedelta(hours=8) and 0<=(when.date()-today).days<15
    except (TypeError,ValueError):
        return False


def service_window_possible(route, at):
    """Reject only a demonstrably missed service in a dated itinerary.

    The provider's total already includes any waiting. Compare the whole
    feasible boarding interval, including service that crosses midnight,
    without adding another assumed transfer or wait to that total.
    """
    start = datetime.fromisoformat(at)
    first = start.hour*3600 + start.minute*60 + start.second
    last = first + route["durationSeconds"]
    def clock(hhmm):
        return 3600*int(hhmm[:2]) + 60*int(hhmm[3:])
    for piece in route["segments"]:
        if piece.get("firstAtStop") and piece.get("lastAtStop"):
            opening, closing = (clock(piece[x]) for x in ("firstAtStop", "lastAtStop"))
            if opening != closing:
                if closing < opening:
                    closing += 86400
                if not any(opening+day <= last and closing+59+day >= first
                           for day in range(-86400,last+1,86400)):
                    return False
        first += piece.get("durationSeconds", 0)
    return True


def useful_transit(item, at):
    """Never substitute an overnight wait from a different time of day.

    Timetable-filtered totals can legitimately include long waits. A live
    result, by contrast, is not a timetable for a later, different window.
    Neither subtract a guessed wait nor promote a leg-only sum to an ETA.
    """
    if item.get("status") != "routed" or item.get("mode") != "transit":
        return True
    if at and not service_window_possible(item, at):
        return False
    if item.get("timeBasis") == "departure_filter":
        return at == item.get("requestedDeparture")
    parts = item.get("segments") or []
    if not parts or not all(part.get("durationSeconds") for part in parts):
        return True
    travel = sum(part["durationSeconds"] for part in parts)
    if item["durationSeconds"] - travel < max(5400, travel):
        return True
    if not at:
        return False
    start = datetime.fromisoformat(at)
    checked = datetime.fromtimestamp(item["checkedAt"], start.tzinfo)
    diff = abs((start.hour - checked.hour)*60 + start.minute - checked.minute)
    return min(diff, 1440-diff) <= 30


def select_transit(alternatives, available=None, preferences=""):
    """Score only completed itineraries in one response, using minutes.

    An infeasible arrival never wins for a smaller walk or fare. Within
    the feasible set, keep the actual total untouched. Small penalties
    merely break close calls in favour of practical transfers.
    """
    def score(route):
        minutes = route["durationMinutes"]
        late = max(0, minutes-available) if available is not None else 0
        walk = route.get("walkingDistanceM", 0) / (65 if preferences == "less_walk" else 200)
        change = route.get("transfers", 0) * (12 if preferences == "fewer_changes" else 5)
        fare = min(6, (route.get("transitFare") or {}).get("minor", 0) / 500)
        return late, minutes+walk+change+fare, minutes
    return min(alternatives, key=score)


def transit_options(who, data, a, b, region, ts, at, dated):
    # Decode each option in isolation. Never borrow an earlier fare, shape
    # or exit name for a different ride. Limit both CPU and encrypted cache.
    section, field = ("route", "transits") if who == "amap" else ("result", "routes")
    parent = data.get(section)
    if not isinstance(parent, dict):
        raise Failure("invalid")
    variants = parent.get(field)
    if not isinstance(variants, list):
        raise Failure("invalid" if variants else "empty")
    routes = []
    error = Failure("empty")
    for raw in variants[:8]:
        try:
            if not isinstance(raw, dict):
                raise Failure("invalid")
            if str(raw.get("missed","")).lower() in ("1","true"):
                raise Failure("empty")
            payload = {**data, section: {**parent, field: [raw]}}
            item = decode(who, payload, "transit", a, b, region, now=ts)
            if dated:
                item.update(timeBasis="departure_filter", requestedDeparture=at,
                            hint="按计划出发时间筛选的换乘参考，含步行。请当日核对班次和站口。")
                transit_fare(item, raw, region)
            if not useful_transit(item, at):
                raise Failure("empty")
            routes.append(item)
        except Failure as exc:
            error = exc
    if not routes:
        raise error
    # The alternatives stay inside the short-lived broker entry. Budget
    # changes can choose again locally without new dispatch or model input.
    best = select_transit(routes)
    remaining = 1_450_000 - len(encode(best))
    others = []
    for route in routes:
        if route is best:
            continue
        cost = len(encode(route))+1
        if cost <= remaining:
            remaining -= cost
            others.append(route)
    return dict(best, _alternatives=others) if others else best


def road_lookup(caps, broker, who, a, b, mode, region, *, at="", zone="", avoid=False,
                priority=1, preferences="", fresh=False, deadline=None, cache_only=False, for_taxi=False,
                available=None):
    url, params, post = request_spec(who, a, b, mode, region, avoid=avoid)
    pricing = dict(kind="request",units=1)
    if who=="geoapify":
        units, measure = geoapify_pricing(params)
        pricing = dict(kind="credit",units=units,measure=measure)
    dated = (who=="amap" and mode=="transit" and caps.enabled(who,"transit_day")
             and date_supported(at,zone,broker.clock()))
    if dated:
        # v5 has no date/time parameters. The v3 timetable filter takes
        # both and supports cross-city names/citycodes and night service.
        url="/v3/direction/transit/integrated"
        params=dict(origin=params["origin"],destination=params["destination"],city=params["city1"],
                    cityd=params["city2"],date=at[:10],time=at[11:16],extensions="all",
                    nightflag=int(int(at[11:13])<6 or int(at[11:13])>=22),strategy=0)
    def validate(data):
        ts=int(broker.clock())
        try:
            if who=="baidu_map" and mode=="transit" and str(data.get("status")) in ("1001","1003"):
                # The no-itinerary signal overrides stale rows in result.routes.
                # Keep checking the separate quote below, only if enabled.
                raise Failure("empty")
            if mode=="transit":
                return transit_options(who,data,a,b,region,ts,at,dated)
            return decode(who,data,mode,a,b,region,now=ts)
        except Failure as err:
            if who!="baidu_map" or mode!="transit" or not caps.enabled(who,"taxi"):
                raise
            quote=taxi_snapshot(who,data,mode,a,b,region,ts)
            if not quote:
                raise
            return dict(status="quote",mode="transit",code=err.reason,provider=who,source=TITLES[who],
                        checkedAt=ts,validUntil=quote["validUntil"],sourceCrs=CRS[who],crs="WGS84",
                        taxiEstimate=quote,fromPointId=a["id"],toPointId=b["id"])
    identities = [[p["id"], p.get("role"), p.get("parentId")] for p in (a, b)]
    # Only a time-dependent request needs an actual departure window. The
    # provider's reference time is always separate from the requested time.
    when = at if mode in ("drive", "transit") else ""
    if when and not dated:
        # Current traffic reference, never an assertion about a future service.
        try:
            moment=datetime.fromisoformat(when)
            when=moment.replace(minute=moment.minute//15*15).isoformat(timespec="minutes")
        except (TypeError,ValueError):
            raise Failure("invalid",sent=False) from None
    args = dict(points=identities, crs=CRS[who], region=region, mode=mode, at=when,
                zone=zone, avoid=avoid, preferences=preferences, query=params, body=post)
    def useful(value, now):
        if value.get("validUntil",0) <= now:
            return False
        quote = value.get("taxiEstimate")
        return not (for_taxi and quote and quote.get("validUntil",value["checkedAt"]+AGE["drive"])<=now)

    result = caps.call(broker, who, mode, args, url, params, body=post, priority=priority,
                     deadline=deadline, fresh=fresh, ttl=AGE[mode], cache_only=cache_only,
                     parse=validate,accept=useful,**pricing)
    if mode=="transit" and result.get("status")=="routed":
        head = dict(result)
        others = head.pop("_alternatives", [])
        valid = [item for item in [head, *others] if useful_transit(item, at)]
        if valid:
            result = dict(select_transit(valid, available, preferences))
        elif for_taxi and head.get("taxiEstimate"):
            result = dict(head, status="quote", code="empty")
        else:
            raise Failure("empty")
    if result.get("status")=="quote":
        if not for_taxi or result.get("validUntil",0)<=broker.clock():
            raise Failure(result["code"])
    if "taxiEstimate" in result and (not caps.enabled(who,"taxi") or
            result["taxiEstimate"].get("validUntil",result["checkedAt"]+AGE["drive"])<=broker.clock()):
        result=dict(result)
        result.pop("taxiEstimate")
    return result
