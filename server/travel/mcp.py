"""A narrowly typed MCP client for private, socket-activated stdio readers.

No executable path, server URL, tool name, credential or raw response is
accepted from a model. Browser reads require a user-selected link or topic.
"""
from contextlib import contextmanager
from datetime import date
import json
from math import isfinite
from pathlib import Path
import re
import socket
import time
from urllib.parse import urlsplit

from . import __version__
from .input import INJECTION, PRIVATE
from .quota import Demand, Failure
from .store import Obsolete, encode

EXPECTED = {"rail": ("12306-mcp", "0.3.11"), "notes": ("along-xiaohongshu-read", "2.8.1-r1")}
METHODS = {
    "rail": {"get-stations-code-in-city": {"city"},
             "get-station-code-by-names": {"stationNames"},
             "get-tickets": {"date", "fromStation", "toStation", "format", "limitedNum", "fromScope", "toScope"}},
    "notes": {"check_login_status": set(), "get_feed_detail": {"share_url", "feed_id"},
              "search_feeds": {"keyword"}, "compare_selected": {"notes"}},
}
PROTOCOLS = {"2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05"}
STATION = re.compile(r"[\u3400-\u9fffA-Za-z0-9· ]{1,32}")
CODE = re.compile("[A-Z]{3}")
ID = re.compile("[0-9a-fA-F]{24}")
# Pinned rail reader 0.3.11 emits a single text result for a missing
# city. An empty timetable, transport failure or unknown error is distinct.
_CITY_MISSING = object()
SURROGATE = re.compile("[\ud800-\udfff]")
PERSONAL = re.compile(r"验证码|住址|小区|我家|私人|手机号|电话|证件|订单|[0-9]{7,}")


def check(ok, reason="protocol"):
    if not ok:
        raise Failure(reason)


def bounded(raw, limit=393216, depth=22):
    check(isinstance(raw,(str,bytes)) and len(raw) <= limit)
    def object_pairs(pairs):
        data = dict(pairs)
        check(len(data)==len(pairs) and not any(SURROGATE.search(k) for k in data))
        return data
    try:
        obj = json.loads(raw, parse_constant=lambda _: check(False), object_pairs_hook=object_pairs)
    except (ValueError, RecursionError, UnicodeError):
        raise Failure("protocol") from None
    stack = [(obj, 0)]
    left = 26000
    while stack:
        v, n = stack.pop()
        left -= 1
        check(n <= depth and left >= 0)
        if isinstance(v, (dict, list)):
            stack.extend((o, n+1) for o in (v.values() if isinstance(v, dict) else v))
        elif isinstance(v,float):
            check(isfinite(v))
        elif isinstance(v,str):
            check(not SURROGATE.search(v))
    return obj


def selected_link(s):
    if not isinstance(s, str) or not 15 <= len(s) <= 2400 or re.search(r"[\s\\\x00-\x1f]", s):
        return False
    try:
        u = urlsplit(s)
        # The input layer canonicalizes links and strips sharing parameters.
        # Never pass a URL with session or campaign data to a reader.
        if u.scheme != "https" or u.fragment or u.query:
            return False
        if u.netloc.lower() in ("xhslink.com", "www.xhslink.com"):
            return bool(re.fullmatch(r"/[0-9a-zA-Z/_-]{3,180}", u.path))
        return u.netloc.lower() in ("www.xiaohongshu.com", "xiaohongshu.com", "m.xiaohongshu.com",
                                      "www.rednote.com") and bool(re.fullmatch(
            r"/(?:explore|discovery/item)/[a-fA-F0-9]{24}/?", u.path))
    except ValueError:
        return False


def public_term(value):
    return (isinstance(value,str) and bool(value.strip()) and not SURROGATE.search(value)
            and not PERSONAL.search(value) and not INJECTION.search(value) and not PRIVATE.search(value))


def station_name(value):
    return public_term(value) and bool(STATION.fullmatch(value))


def arguments(provider, name, args):
    if not isinstance(name,str) or not isinstance(provider,str):
        return False
    valid = METHODS.get(provider, {}).get(name)
    if valid is None or not isinstance(args, dict) or not set(args) <= valid:
        return False
    if name == "compare_selected":
        rows = args.get("notes")
        return (isinstance(rows,list) and 2<=len(rows)<=8 and
                all(isinstance(r,dict) and set(r)=={"text"} and isinstance(r["text"],str) and
                    not SURROGATE.search(r["text"]) and 1<=len(r["text"].encode("utf-8"))<=12000 for r in rows))
    if name == "check_login_status":
        return not args
    if name == "search_feeds":
        word = args.get("keyword")
        return public_term(word) and bool(re.fullmatch(r"[^\W_][\w ·，、-]{1,47}",word))
    if name == "get_feed_detail":
        note_id = args.get("feed_id")
        return len(args) == 1 and (selected_link(args.get("share_url")) or
                                   isinstance(note_id,str) and bool(ID.fullmatch(note_id)))
    if name == "get-stations-code-in-city":
        return station_name(args.get("city"))
    if name == "get-station-code-by-names":
        if not isinstance(args.get("stationNames"),str):
            return False
        stops = args["stationNames"].split("|")
        return 1 <= len(stops) <= 6 and all(map(station_name,stops))
    if name == "get-tickets":
        try:
            when = date.fromisoformat(args["date"])
            return (when.isoformat() == args["date"] and args["format"] == "json" and
                    all(args[k+"Scope"] in ("city","exact") for k in ("from","to")) and
                    type(args["limitedNum"]) is int and 1<=args["limitedNum"]<=96 and
                    args["fromStation"] != args["toStation"] and
                    all((CODE.fullmatch(args[k+"Station"]) if args[k+"Scope"]=="exact" else station_name(args[k+"Station"]))
                        for k in ("from","to")))
        except (KeyError, ValueError, TypeError):
            return False
    return False


class Session:
    def __init__(self, provider, sock, timeout, live=None):
        self.provider, self.sock = provider, sock
        self.expiry = time.monotonic() + timeout
        self.live = live or (lambda: True)
        self.buf = b""
        self.seq, self.tools = 0, {}

    def send(self, data):
        remaining = self.expiry-time.monotonic()
        if data.get("method")=="notifications/cancelled":
            remaining = .10
        elif remaining <= 0:
            raise TimeoutError()
        self.sock.settimeout(min(.75,remaining))
        self.sock.sendall(encode({"jsonrpc": "2.0", **data}) + b"\n")

    def request(self, method, params):
        self.seq += 1
        if not self.live():
            raise Obsolete()
        try:
            self.send(dict(method=method, params=params, id=self.seq))
            notices = 0
            while True:
                if not self.live():
                    raise Obsolete()
                t = self.expiry - time.monotonic()
                if t <= 0:
                    raise TimeoutError()
                if b"\n" not in self.buf:
                    self.sock.settimeout(min(t, .35))
                    try:
                        part = self.sock.recv(16384)
                    except socket.timeout:
                        continue
                    check(part and len(part)+len(self.buf) <= 393216)
                    self.buf += part
                    continue
                line, self.buf = self.buf.split(b"\n", 1)
                obj = bounded(line)
                check(isinstance(obj, dict) and obj.get("jsonrpc") == "2.0")
                if obj.get("method") in ("notifications/message", "notifications/progress",
                                         "notifications/tools/list_changed") and "id" not in obj:
                    notices += 1
                    check(notices <= 8)
                    continue
                check(type(obj.get("id")) is int and obj["id"] == self.seq and
                      "method" not in obj and "error" not in obj)
                result = obj.get("result")
                check(isinstance(result, dict))
                return result
        except (TimeoutError, Obsolete):
            try:
                self.send(dict(method="notifications/cancelled", params={"requestId": self.seq, "reason": "stop"}))
            except OSError:
                pass
            raise

    def connect(self):
        init = self.request("initialize", dict(protocolVersion="2025-11-25", capabilities={},
            clientInfo=dict(name="along-travel", version=__version__)))
        info = init.get("serverInfo")
        check(isinstance(info, dict) and (info.get("name"), info.get("version")) == EXPECTED[self.provider])
        check(isinstance(init.get("protocolVersion"),str) and init["protocolVersion"] in PROTOCOLS and
              isinstance(init.get("capabilities"), dict) and isinstance(init["capabilities"].get("tools"),dict))
        self.send(dict(method="notifications/initialized", params={}))
        tools = self.request("tools/list", {})
        available = tools.get("tools")
        check(isinstance(available, list) and len(available) <= 64 and not tools.get("nextCursor"))
        for entry in available:
            check(isinstance(entry, dict))
            name = entry.get("name")
            check(isinstance(name,str))
            if name not in METHODS[self.provider]:
                continue
            schema = entry.get("inputSchema")
            check(name not in self.tools and isinstance(schema, dict) and schema.get("type") == "object")
            required = schema.get("required", [])
            props = schema.get("properties", {})
            check(isinstance(required,list) and all(isinstance(key,str) for key in required) and
                  set(required) <= METHODS[self.provider][name])
            check(isinstance(props,dict) and METHODS[self.provider][name] <= props.keys())
            self.tools[name] = True
        check(self.tools)
        return self

    def call(self, name, args):
        if not arguments(self.provider, name, args) or name not in self.tools:
            raise Failure("invalid", sent=False)
        reply = self.request("tools/call", {"name": name, "arguments": args})
        check(not reply.get("isError"), "unavailable")
        if "structuredContent" in reply:
            obj = reply["structuredContent"]
        else:
            chunks = reply.get("content")
            check(isinstance(chunks, list) and len(chunks) == 1 and isinstance(chunks[0], dict))
            part = chunks[0]
            check(part.get("type") == "text" and isinstance(part.get("text"), str))
            payload = part["text"].lstrip()
            if (self.provider=="rail" and name=="get-stations-code-in-city" and
                    payload.rstrip()=="Error: City not found."):
                return _CITY_MISSING
            if payload[:1] not in ("[", "{"):
                raise Failure("empty" if "未" in payload or "没有" in payload else "unavailable")
            obj = bounded(payload)
        check(isinstance(obj, (dict, list)))
        return obj


@contextmanager
def session(provider, timeout, live=None, directory="/run/along-travel-tools"):
    if provider not in EXPECTED or not hasattr(socket, "AF_UNIX"):
        raise Failure("disabled", sent=False)
    # Connector, process startup, capability discovery and all read calls
    # share one deadline, below systemd's hard runtime limit for each tool.
    if live and not live():
        raise Obsolete()
    if timeout<=0:
        raise Failure("timeout",sent=False)
    expiry = time.monotonic() + min(timeout, 22 if provider=="rail" else 50)
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as sock:
        sock.settimeout(min(1., timeout))
        try:
            sock.connect(str(Path(directory)/(provider+".sock")))
        except OSError:
            raise Failure("offline", sent=False) from None
        try:
            yield Session(provider,sock,expiry-time.monotonic(),live).connect()
        except TimeoutError:
            raise Failure("timeout") from None
        except (ValueError, OSError, TypeError, KeyError, IndexError, AttributeError):
            raise Failure("protocol") from None


def clean(text, maximum):
    if not isinstance(text, str):
        return ""
    text = re.sub(r"https?://\S+|(?:[A-Za-z0-9+/=_-]{48,})", " ", text)
    return re.sub(r"[\s\x00-\x1f\u202a-\u202e\u2066-\u2069]+", " ", text).strip()[:maximum]


def note_result(data):
    check(isinstance(data, dict))
    status = data.get("status")
    check(isinstance(status,str))
    if status != "ready":
        raise Failure({"login_required": "login_required", "verification_required": "verification_required",
                       "slow_down": "limited", "not_selected": "invalid", "browser_busy": "busy",
                       "link_unavailable": "empty", "invalid_keyword": "invalid"}.get(status, "unavailable"))
    notes = []
    items = data.get("items",[])
    check(isinstance(items,list) and len(items)<=6)
    for item in items:
        if (not isinstance(item,dict) or not isinstance(item.get("id"),str) or
                not ID.fullmatch(item["id"])):
            continue
        published = item.get("published")
        notes.append(dict(id=item["id"], title=clean(item.get("title"), 88), text=clean(item.get("text"), 1100),
                          published=published if type(published) is int and published > 0 else None))
    return {"status": "ready", "items": notes}


def note(broker, *, url=None, topic=None, live=None, connect=session):
    if url and topic:
        raise Failure("invalid", sent=False)
    method, args = (("get_feed_detail", {"share_url": url}) if url else
                    ("search_feeds", {"keyword": topic}) if topic else ("check_login_status", {}))
    if not arguments("notes", method, args):
        raise Failure("invalid", sent=False)

    def read(timeout):
        with connect("notes", timeout, live) as client:
            result = note_result(client.call(method, args))
            if url:
                path_id = urlsplit(url).path.rstrip("/").split("/")[-1]
                if ID.fullmatch(path_id) and urlsplit(url).hostname not in ("xhslink.com","www.xhslink.com"):
                    check(len(result["items"])==1 and result["items"][0]["id"].lower()==path_id.lower(),"untrusted")
            return result

    return broker.run(Demand("notes", method, args, ttl=45 if url else 8, kind="mcp_max",
                             priority=2, version=EXPECTED["notes"][1], circuit="browser"), read)


def compare(broker, rows, *, live=None, connect=session):
    # Only selected excerpts are sent to the local tool. No link, account,
    # identifier, task prompt or browser activity is needed for comparison.
    clipped = [{"text":clean(row.get("text"),2500)} for row in rows[:8]]
    args = {"notes":clipped}
    if not arguments("notes","compare_selected",args):
        raise Failure("invalid",sent=False)

    def analyse(timeout):
        with connect("notes",timeout,live) as client:
            result = client.call("compare_selected",args)
        check(isinstance(result,dict) and result.get("status")=="ready")
        observations = result.get("items",[])
        check(isinstance(observations,list) and len(observations)<=96)
        topics = {"费用","进出方向","年月","预约","排队","开放时段","开放状态","体验"}
        evidence = []
        for item in observations:
            check(isinstance(item,dict) and isinstance(item.get("topic"),str) and item["topic"] in topics)
            ids = item.get("from")
            value = item.get("value")
            check(isinstance(value,str) and 1<=len(value)<=32 and isinstance(ids,list) and 1<=len(ids)<=len(clipped))
            check(all(type(i) is int and 1<=i<=len(clipped) and
                      value in clipped[i-1]["text"].replace("：",":") for i in ids))
            check(ids==sorted(set(ids)))
            evidence.append({"topic":item["topic"],"value":value,"from":ids})
        review = result.get("review",[])
        check(isinstance(review,list) and len(review)<=len(topics) and
              all(isinstance(r,str) and r in topics for r in review))
        return dict(status="ready", observations=evidence, verify=review)
    return broker.run(Demand("notes","compare_selected",args,kind="local",ttl=900,
                             priority=1,version="8.0.0"),analyse)


def stations(raw, stops):
    check(isinstance(raw, dict))
    result = []
    for stop in stops:
        name = stop.removesuffix("站")
        row = raw.get(name)
        if (not isinstance(row, dict) or row.get("station_name") != name or
                not CODE.fullmatch(str(row.get("station_code", "")))):
            raise Failure("ambiguous")
        result.append({"name": name, "code": row["station_code"]})
    return result


def train_prices(values):
    from .roads import amount
    prices = []
    if not isinstance(values,list):
        return prices
    for entry in values[:20]:
        if not isinstance(entry,dict):
            continue
        seat = entry.get("seat_name")
        price = amount(entry.get("price"))
        if not price or not isinstance(seat,str) or not re.fullmatch(
                r"[一二三特优商务等座硬软卧铺无动高新级包厢多单人上下中床]{2,9}",seat):
            continue
        label = {"seat":seat,"minor":price,"currency":"CNY"}
        if str(entry.get("num")) in ("无","0","候补"):
            label["unavailableAtCheck"] = True
        if label not in prices:
            prices.append(label)
    return sorted(prices,key=lambda q:(q.get("unavailableAtCheck",False),q["seat"]=="无座",q["minor"]))[:6]


def city_stations(client,name):
    rows = client.call("get-stations-code-in-city",{"city":name})
    if rows is _CITY_MISSING:
        return None
    check(isinstance(rows,list) and 1<=len(rows)<=250)
    codes = {}
    for entry in rows:
        check(isinstance(entry,dict))
        code,label = entry.get("station_code"),entry.get("station_name")
        check(isinstance(code,str) and CODE.fullmatch(code) and isinstance(label,str) and STATION.fullmatch(label))
        check(code not in codes or codes[code]==label)
        codes[code] = label
    return codes


def rail_times(rows, endpoints, day):
    from datetime import datetime
    check(isinstance(rows, list))
    trips = []
    for row in rows[:96]:
        if (not isinstance(row,dict) or not isinstance(row.get("start_train_code"),str)
                or not re.fullmatch("[A-Z]?[0-9]{1,5}", row["start_train_code"])):
            continue
        labels = []
        for k, expected in zip(("from", "to"), endpoints):
            pairs = expected.get("codes") or {expected.get("code"):expected["name"]}
            code = row.get(k+"_station_telecode")
            if (not isinstance(code,str) or code not in pairs or
                    str(row.get(k+"_station","")).removesuffix("站")!=pairs[code]):
                break
            labels.append(pairs[code])
        if len(labels)!=2 or labels[0]==labels[1] or row.get("start_date")!=day:
            continue
        try:
            start = datetime.strptime(row["start_date"]+" "+row["start_time"], "%Y-%m-%d %H:%M")
            end = datetime.strptime(row["arrive_date"]+" "+row["arrive_time"], "%Y-%m-%d %H:%M")
            hh, mm = map(int, row["lishi"].split(":"))
        except (KeyError, TypeError, ValueError, AttributeError):
            continue
        if not 0<=mm<60 or not 0 < hh*60+mm < 4800 or (end-start).total_seconds() != (hh*60+mm)*60:
            continue
        trip = dict(train=row["start_train_code"],origin=labels[0],destination=labels[1],
                    departure=start.isoformat(timespec="minutes"),arrival=end.isoformat(timespec="minutes"),
                    minutes=hh*60+mm)
        fares = train_prices(row.get("prices"))
        if fares:
            trip["fares"] = fares
        if trip not in trips:
            trips.append(trip)
    if not trips:
        raise Failure("empty")
    return trips


def rail_demand(names, scope, day):
    return Demand("rail", "timetable" if day else "stations",
        {"stations": names, "date": day, "scope":scope, "zone": "Asia/Shanghai"}, ttl=180 if day else 21600,
        units=6 if day else 5 if scope.count("city")==2 else 4, kind="mcp_max", priority=0,
        version=EXPECTED["rail"][1]+"-city2")


def resolve_stations(client, names, scope):
    """Resolve city scopes before batching exact names in the same session.

    A district may be absent from the city dictionary yet have a namesake
    station. Only a confirmed dictionary miss permits the exact-name query.
    In particular, never retry an unsuccessful ticket search at another scope.
    """
    actual = list(scope)
    endpoints = [None,None]
    for i,(name,request) in enumerate(zip(names,scope)):
        if request=="city":
            codes = city_stations(client,name)
            if codes is None:
                actual[i] = "exact"
            else:
                endpoints[i] = dict(name=name,codes=codes)
    exact = [name for name,kind in zip(names,actual) if kind=="exact"]
    if exact:
        raw = client.call("get-station-code-by-names",{"stationNames":"|".join(exact)})
        found = iter(stations(raw,exact))
        for i,kind in enumerate(actual):
            if kind=="exact":
                endpoints[i] = next(found)
    if actual == ["exact","exact"] and endpoints[0]["code"]==endpoints[1]["code"]:
        raise Failure("ambiguous")
    return endpoints,actual


def rail_subset(broker, prior, names, scope, day):
    """An authorized all-city board may also answer an exact-station question.

    Never infer an empty service from a capped, expired or partial result.
    A station suffix alone is not proof of a city. Use the MCP's actual
    station names in matched records. Authorization is checked on lookup.
    """
    if not day or "exact" not in scope:
        return
    for ref in reversed(prior[-12:]):
        if ref["day"] != day:
            continue
        old_names, old_scope = ref["names"], ref["scope"]
        if not any(k=="exact" and v=="city" for k,v in zip(scope, old_scope)):
            continue
        if any((k=="city" or z=="exact") and (k!=z or n!=old)
               for k,z,n,old in zip(scope,old_scope,names,old_names)):
            continue
        cached = broker.lookup(rail_demand(old_names,old_scope,day))
        if not cached or cached.get("partial"):
            continue
        matches = [item for item in cached["trains"] if all(
            k=="city" or item[place]==name for place,k,name in zip(("origin","destination"),scope,names))]
        if matches:
            return dict(cached, trains=matches, stations=[{"name":n} for n in names])


def rail(broker, origin, destination, day=None, *, live=None, connect=session, today=None,
         cities=False, prior=()):
    from datetime import datetime, timezone, timedelta
    if not all(map(station_name,(origin,destination))):
        raise Failure("invalid", sent=False)
    names = [n.strip().removesuffix("站") for n in (origin, destination)]
    scope = ["city" if cities and not n.strip().endswith("站") else "exact" for n in (origin,destination)]
    names = [n.removesuffix("市") if s=="city" else n for n,s in zip(names,scope)]
    if names[0] == names[1] or not all(map(station_name,names)):
        raise Failure("invalid", sent=False)
    today = today or datetime.now(timezone(timedelta(hours=8))).date()
    try:
        if day is not None:
            parsed_day = date.fromisoformat(day)
            if parsed_day.isoformat()!=day:
                raise Failure("invalid",sent=False)
            if not 0 <= (parsed_day-today).days < 15:
                raise Failure("unsupported", sent=False)
    except (ValueError, TypeError):
        raise Failure("invalid", sent=False) from None

    selected = rail_subset(broker, prior, names, scope, day)
    if selected:
        return selected

    def query(timeout):
        with connect("rail", timeout, live) as client:
            endpoints,actual = resolve_stations(client,names,scope)
            result = dict(stations=[{k:v for k,v in p.items() if k!="codes"} for p in endpoints],
                          source="中国铁路12306 · 查询参考", zone="Asia/Shanghai",
                          url="https://www.12306.cn/index/", checked=int(time.time()))
            narrowed = []
            for p,asked,resolved in zip(result["stations"],scope,actual):
                if asked!=resolved:
                    p.update(scope="exact",candidate=True,requestedScope=asked)
                    narrowed.append(p["name"]+"站")
            if narrowed:
                result["scopeNotice"] = ("城市名录未匹配，仅按同名车站"+"、".join(narrowed)+
                                         "查询候选，请确认上下车站。结果不代表全区域班次。")
            if day:
                rows = client.call("get-tickets", dict(date=day, fromStation=endpoints[0].get("code",names[0]),
                    toStation=endpoints[1].get("code",names[1]), fromScope=actual[0],toScope=actual[1],
                    limitedNum=96, format="json"))
                result["trains"] = rail_times(rows, endpoints, day)
                result["partial"] = len(rows)>=96 or len(rows)!=len(result["trains"])
            return result
    result = broker.run(rail_demand(names,scope,day), query)
    if day and isinstance(prior, list) and "city" in scope:
        ref = dict(day=day,names=names,scope=scope)
        if ref not in prior:
            prior.append(ref)
    return result
