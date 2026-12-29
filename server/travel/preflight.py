"""Opt-in, read-only checks on an adopted final plan.

No model, booking, mutable itinerary or arbitrary remote URLs. An opaque grant
belongs to exactly one receipt. The existing broker accounts for every call.
"""
from datetime import date, datetime, time, timedelta
import json
import re
import secrets
import unicodedata
from urllib.parse import urlsplit
from zoneinfo import ZoneInfo

from . import advisories, design, itinerary, mcp, plan, segment
from .discovery import TravelTools
from .input import scope_preferences
from .localities import public
from .store import Obsolete, RETENTION, fingerprint, require

SCHEMA = """
CREATE TABLE IF NOT EXISTS preflight(
    plan TEXT PRIMARY KEY REFERENCES plans(id) ON DELETE CASCADE, version INTEGER,
    grant_id TEXT, state TEXT, due INTEGER, lease TEXT, work BLOB);
CREATE INDEX IF NOT EXISTS next_review ON preflight(state,due);
CREATE TRIGGER IF NOT EXISTS discard_review AFTER UPDATE OF version,state,digest ON plans
WHEN NEW.version<>OLD.version OR NEW.state<>'completed' OR NEW.digest IS NOT OLD.digest
BEGIN DELETE FROM preflight WHERE plan=NEW.id; END;
"""
CAP = 48
RAIL = re.compile(r"[GDCZTKYS][0-9]{1,5}")
TRANSIT = ("TRANSPORT", "TRANSIT")
CAUTION = re.compile("轮渡|渡轮|渡船|索道|缆车")
TICKET = re.compile("博物院|博物馆|美术馆|纪念馆|展览馆|科技馆|艺术馆|景区|陵园")
TERMINAL = re.compile(r"(?<![a-z0-9])(?:T(?:erminal)?[ -]*([0-9]{1,2}[a-z]?)(?![a-z0-9])"
                      r"|第?([0-9]{1,2}[a-z]?)号?航站楼)", re.I | re.ASCII)
OFF = {"state":"off","facts":[],"next":0,"pending":0}


def _terminal(label):
    # Unicode word boundaries do not split 机场T2航站楼. Multiple distinct
    # labels (T1/T2) cannot establish a single expected departure terminal.
    name = unicodedata.normalize("NFKC", label or "").strip().upper()
    if re.fullmatch(r"[0-9]{1,2}[A-Z]?", name):
        return name
    values = {a or b for a, b in TERMINAL.findall(name)}
    return next(iter(values)) if len(values) == 1 else None


def _operator_alert(row, stamp, zone, now):
    """A scoped exception from the shipped operator catalogue, not page prose."""
    old = row.get("facts") or {}
    checked = old.get("checkedAt")
    if (not isinstance(old.get("notices"), list) or not isinstance(old.get("operatorHosts"), list)
            or old.get("applicableDate") != stamp or old.get("timezone") != zone
            or type(checked) is not int or not 0 < checked <= now):
        return None
    from atlas.guides import NOTICES, OPERATORS
    point = row.get("point") or {}
    key = point.get("id")
    for item in NOTICES.get(key, ()):
        if (item["topic"] not in ("closure", "restriction") or item not in old["notices"]
                or not item["validFrom"] <= stamp <= item["validThrough"]):
            continue
        url = urlsplit(item["sourceUrl"])
        if (url.scheme != "https" or url.hostname not in old.get("operatorHosts", ())
                or key not in OPERATORS or point.get("confidence") != "high"):
            continue
        end = date.fromisoformat(stamp) + timedelta(days=1)
        until = int(datetime.combine(end, time.min, ZoneInfo(zone)).timestamp())
        if now < until:
            return finding(dict(source=OPERATORS[key][0], url=item["sourceUrl"], checkedAt=checked,
                                validUntil=until), item["scope"] + " · " + item["fact"], True)
    return None


def _covered_notice(row, task, now):
    old = row.get("facts") or {}
    if (old.get("status") != "verified" or old.get("applicableDate") != task["day"]
            or old.get("timezone", task["zone"]) != task["zone"]
            or not 0 < old.get("checkedAt", 0) <= now < old.get("expiresAt", 0)):
        return False
    topics = {x.get("topic") for x in old.get("verifiedTopics", ()) if isinstance(x, dict)}
    if task["subject"] == "临时公告":
        return bool(topics.intersection(("closure", "临时闭馆")))
    if task["subject"] == "运营时间":
        return bool(topics.intersection(("schedule", "班次")))
    hours = topics.intersection(("hours", "opening", "opening_hours", "营业", "营业时间", "开放", "开放时间"))
    booking = topics.intersection(("reservation", "预约"))
    return bool(hours and (not row.get("bookingNote") or booking))


def _permitted_flights(payload):
    """Never let a saved preference grant a new preflight lookup."""
    if not isinstance(payload.get("question"), str):
        return []
    text = "\n".join([payload["question"], *payload.get("supplements", [])])
    original = advisories.requested_sources(payload, {}, text, flight=True, read_note=False)
    # For an 8.5 receipt, intersect with the passenger's current request.
    # Preserve any previous opt-out. Never rewrite the accepted payload.
    ctx = {"capabilities": original}
    scope_preferences(payload, ctx)
    return ctx["capabilities"].get("flight", [])


def schedule(packet, payload, now, expiry):
    data = packet["plan"]
    jobs = {}
    flights = _permitted_flights(payload)
    for day in data["days"]:
        if not day.get("date"):
            continue
        for index, row in enumerate(day["items"]):
            try:
                zone = ZoneInfo(row.get("timezoneId") or day.get("timezoneId") or data["timezone"])
                local = date.fromisoformat(day["date"]) + timedelta(days=row.get("dateShift", 0))
                eve = int(datetime.combine(local-timedelta(days=1), time(8), zone).timestamp())
                end = int(datetime.combine(local+timedelta(days=1), time.min, zone).timestamp())
                target = plan.local_start(day, row, data["timezone"]) if row.get("startTime") else None
                if target and (datetime.fromtimestamp(target.timestamp(), zone) != target or
                               target.replace(fold=1).utcoffset() != target.utcoffset()):
                    target = None
            except (KeyError, TypeError, ValueError, OverflowError):
                continue
            if now >= end or eve >= expiry:
                continue
            city = row.get("city") or day.get("city")
            stamp = local.isoformat()
            when = int(target.timestamp()) if target else end

            def add(kind, priority, identity, at=eve, until=when, **extra):
                due = max(now, at)
                key = (kind, stamp, zone.key, identity)
                if due >= min(expiry, until) or key in jobs:
                    return
                jobs[key] = dict(kind=kind, priority=priority, due=due, until=until,
                                 day=stamp, zone=zone.key, **extra)

            if public(city, 40):
                add("weather", 1, city, until=end, city=city)
            if when <= now:
                continue
            service = (row.get("service") or "").strip().upper()
            subject = dict(row=row["id"])
            if row["type"] in TRANSIT and target:
                a, b = row.get("boarding"), row.get("dropoff")
                if (RAIL.fullmatch(service) and zone.key == "Asia/Shanghai"
                        and all(public(n, 32) and mcp.station_name(n) for n in (a, b))):
                    add("rail", 0, (service, a, b), **subject)
                number = advisories.clean_flight(service)
                if number and number in flights:
                    add("flight", 0, number, at=when-4*3600, **subject)
            point = row.get("point") or {}
            name = point.get("name")
            label = row["title"] + " " + service
            ferry = row.get("subtype") == "ferry" or CAUTION.search(label)
            critical = ferry or "末班" in label
            alert = _operator_alert(row, stamp, zone.key, now)
            if (point.get("confidence") == "high" and public(name,64) and public(city,40)
                    and (critical or alert or row["type"] == "SIGHTSEEING" and (
                        row.get("lastEntry") or row.get("bookingNote") or row.get("locked") or TICKET.search(name)))):
                topic = "临时公告" if ferry or alert else "运营时间" if critical else "开放预约"
                add("notice", 1 if critical or alert else 2, (city,name,topic), city=city,
                    subject=topic, **subject)
            leg = row.get("route") or {}
            if (index and target and leg.get("legId") and leg.get("mode") in segment.MODES
                    and (row["type"] in TRANSIT or row.get("locked") or row.get("lastEntry")
                         or leg.get("shortByMinutes") or leg.get("nightCheck") or critical)):
                # Short-lived departure data is useful nearer the actual leg.
                departure = itinerary.depart(data, day, day["items"][index-1])
                if departure:
                    start = int(departure.timestamp())
                    add("route", 0, leg["legId"], at=start-3*3600, until=start, **subject)
    return sorted(jobs.values(), key=lambda t:(t["due"], t["priority"]))[:CAP]


def view(store, db, parent):
    job = db.execute("SELECT * FROM preflight WHERE plan=?", (parent["id"],)).fetchone()
    if not job or parent["updated"]+RETENTION <= store.clock():
        return dict(OFF)
    work = store.open(job["work"])
    return dict(version=job["version"], digest=parent["digest"], grant=job["grant_id"],
                state=job["state"], next=job["due"], pending=len(work["pending"]),
                expires=parent["updated"]+RETENTION, facts=work["facts"])


def command(store, owner, pid, idem=None, body=None):
    with store.db(idem is not None) as db:
        r = store.fetch(db, owner, pid, summary=True)
        if idem is None:
            return view(store,db,r)
        require(set(body)=={"action","version","digest","grant"} and type(body["version"]) is int
                and isinstance(body["grant"],str) and re.fullmatch("[a-f0-9]{32}",body["grant"])
                and isinstance(body["digest"],str) and re.fullmatch("[a-f0-9]{64}",body["digest"])
                and body["action"] in ("start","pause","resume","stop"))
        act, grant = body["action"],body["grant"]
        sig = fingerprint(["preflight",body])
        key = store.scope("cmd",owner,pid,idem)
        fence = store.scope("preflight-stop",owner,pid,grant)
        prior = db.execute("SELECT sig FROM commands WHERE plan=? AND idem=?",(pid,key)).fetchone()
        if prior:
            require(prior[0] == sig,409,"idempotency_conflict")
            return view(store,db,r)
        count = db.execute("SELECT count(*) FROM commands WHERE plan=?",(pid,)).fetchone()[0]
        # Keep a withdrawal slot even if comparisons consumed the last
        # normal command. Do not create unlimited tombstones for strangers.
        current = db.execute("SELECT grant_id FROM preflight WHERE plan=?", (pid,)).fetchone()
        require(count<2048 or act=="stop" and (current and current[0]==grant or
                db.execute("SELECT 1 FROM commands WHERE plan=? AND idem=?",(pid,fence)).fetchone()),
                429,"command_limit")
        if act=="stop":
            # A queued start may arrive *after* permission has been withdrawn.
            db.execute("DELETE FROM preflight WHERE plan=? AND grant_id=?", (pid,grant))
            db.execute("INSERT OR IGNORE INTO commands VALUES(?,?,?)",(pid,fence,sig))
            if count>=2048:
                return view(store,db,r)
        else:
            expiry = r["updated"]+RETENTION
            require(r["state"]=="completed" and (r["version"],r["digest"])==(body["version"],body["digest"])
                    and store.clock()<expiry and not db.execute("SELECT 1 FROM commands WHERE plan=? AND idem=?",
                                                               (pid,fence)).fetchone(),409,"plan_changed")
            policy = store.open(r["meta"])
            require(policy.get("routes") and policy.get("search"),409,"routes_disabled")
            job = db.execute("SELECT * FROM preflight WHERE plan=?", (pid,)).fetchone()
            if job:
                require(job["grant_id"]==grant,409,"grant_changed")
                if act=="pause" and job["state"]=="active":
                    db.execute("UPDATE preflight SET state='paused',lease=NULL WHERE plan=?",(pid,))
                elif act=="resume" and job["state"]=="paused":
                    # The paused lease was fenced. Restore the original due
                    # time, not the recovery timeout. An already attempted
                    # step becomes "unknown" without resending its request.
                    due = store.open(job["work"])["pending"][0]["due"]
                    db.execute("UPDATE preflight SET state='active',due=? WHERE plan=?",(due,pid))
            else:
                require(act=="start",409,"grant_changed")
                full = store.fetch(db,owner,pid)
                packet = store.open(full["result"])
                require(packet.get("complete") and packet.get("digest")==r["digest"] and
                        packet.get("version")==r["version"],409,"plan_changed")
                tasks = schedule(packet,store.open(full["payload"]),store.clock(),expiry)
                require(tasks,422,"outside_window")
                db.execute("INSERT INTO preflight VALUES(?,?,?,'active',?,NULL,?)",
                    (pid,r["version"],grant,tasks[0]["due"],store.seal(dict(pending=tasks,facts=[]))))
        db.execute("INSERT INTO commands VALUES(?,?,?)",(pid,key,sig))
        return view(store,db,r)


def unknown():
    return dict(level=0,message="暂无可靠资料，请向运营方或当地部门确认")


def finding(source, text, risk=False, **extra):
    receipt = {k:source[k] for k in ("checkedAt","validUntil","attributions","source","url") if k in source}
    return dict(receipt,level=2 if risk else 1,message=text,**extra)


def weather(tools, packet, task):
    city, day, now = task["city"],task["day"],tools.clock()

    def eligible(record):
        return (record.get("location")==record.get("city")==city and record.get("zone")==task["zone"]
                and record.get("attributions") and record["checkedAt"]<=now<record["validUntil"]
                and any(d["date"]==day for d in record.get("days",[])))
    board = next((w for w in packet.get("weather",[]) if eligible(w)),None)
    if not board:
        board = advisories.forecast(tools,city,day,warn=True)
        # The provider stamps its answer after receiving and parsing it.
        # A request spanning a wall-clock second is not a future receipt.
        now = tools.clock()
    if not eligible(board):
        return unknown()
    d = next(d for d in board["days"] if d["date"]==day)
    alert = board.get("currentAlerts") or {}
    if alert.get("warnings") and alert["checkedAt"]<=now<alert["validUntil"]:
        starts = datetime.combine(date.fromisoformat(day), time.min, ZoneInfo(task["zone"])).timestamp()
        for w in alert["warnings"]:
            # A current local warning can explicitly end before the trip.
            # A receipt's own refresh TTL says nothing about the weather.
            if "expiresAt" in w and w["expiresAt"] <= starts:
                continue
            until = min(alert["validUntil"], w.get("expiresAt", alert["validUntil"]))
            if w.get("effectiveAt", 0) <= now < until:
                return finding(dict(alert, validUntil=until), "当地现行预警 · "+w["title"], True)
    low, high = d["lowC"],d["highC"]
    night = "夜间" + d["night"] if d.get("night") else None
    # Day and night totals refer to different windows. Never add them up.
    rain = [f"{label}降水 {d[k]:g} 毫米" for k, label in
            (("precipMm", "当日"), ("dayPrecipMm", "白天"), ("nightPrecipMm", "夜间")) if d.get(k, 0) >= 25]
    text = " · ".join(x for x in (d.get("day"), night, f"{low:g} 至 {high:g} ℃", *rain) if x)
    risk = high>=35 or low<=0 or re.search("暴雨|大雨|暴雪|雷阵雨|强风|台风",text) or rain
    return finding(board,text+("，留意户外安排" if risk else ""),bool(risk))


def lookup(tools, packet, payload, task):
    kind, day, now = task["kind"],task["day"],tools.clock()
    if kind=="weather":
        return weather(tools,packet,task)
    data = packet["plan"]
    row, = (r for d in data["days"] for r in d["items"] if r["id"]==task["row"])
    if kind=="rail" and tools.active("rail","timetable"):
        a,b = row["boarding"],row["dropoff"]
        board = mcp.rail(tools.broker,a,b,day,live=tools.alive)
        hits = [r for r in board["trains"] if r["train"]==row["service"].strip().upper() and
                r["origin"]==a.removesuffix("站") and r["destination"]==b.removesuffix("站")
                and r["departure"][:10]==day]
        if len(hits)==1:
            time_text = hits[0]["departure"][-5:]
            diff = time_text!=row["startTime"]
            return finding(dict(board,checkedAt=board["checked"],validUntil=board["checked"]+180),
                time_text+" 发车"+("，与行程不同，请查原票" if diff else " · 以原票为准"),diff)
    if kind=="flight":
        # A task queued before the upgrade may refer to an old preference.
        allowed = _permitted_flights(payload)
        if advisories.clean_flight(row["service"]) not in allowed or not tools.active("aviationstack","flight"):
            return unknown()
        report = advisories.flight(tools,row["service"],day,allowed)
        if report.get("status")=="matched":
            flight, = report["records"]
            start = flight["departure"]
            if start["zone"]!=task["zone"] or start["scheduled"][:10]!=day:
                return unknown()
            terminal = start.get("terminal")
            actual = start.get("actual") or start.get("estimated")
            status = {"cancelled":"取消","diverted":"备降","incident":"异常"}.get(flight["status"])
            expected = _terminal(row.get("boarding") or row.get("title"))
            observed = _terminal(terminal)
            moved = expected and observed and observed != expected
            when = actual or start["scheduled"]
            change = status or moved or when[:16] != day+"T"+row["startTime"]
            clock = when[11:16] if when[:10] == day else when[:16].replace("T", " ")
            line = " · ".join(x for x in (start["iata"],"航站楼 "+terminal if observed else "航站楼待核",
                "与原定航站楼不同" if moved else "",
                status or ("实际 " if start.get("actual") else "预计 " if actual else "计划 ")+
                clock, "请向航司确认") if x)
            return finding(report,line,bool(change))
    if kind=="notice":
        old = row.get("facts") or {}
        alert = _operator_alert(row, day, task["zone"], now)
        if alert:
            return alert
        if _covered_notice(row, task, now):
            return finding(dict(old,validUntil=old["expiresAt"]),"原有日期凭据仍有效，仅限已核主题")
        if old.get("operatorHosts") and tools.active("tavily","notice"):
            notice = advisories.notice(tools,task["city"],row["point"]["name"],task["subject"],day)
            # Never infer a closure or ticket status from a quote, including
            # on a government host. Require the operator's own HTTPS origin.
            for doc in notice["documents"]:
                url = urlsplit(doc["url"])
                if url.scheme=="https" and url.hostname in old.get("operatorHosts",[]) and not url.username:
                    return finding(dict(notice,url=doc["url"]),"运营方原文节选，适用日期待核 · "+doc["excerpt"][:180])
    if kind=="route":
        leg = row["route"]
        part, prev, stop, a, b = segment.pair(data,leg["legId"])
        mode = leg["mode"]
        if any(p.get("precision")=="street_node" for p in (a,b)):
            return unknown()
        # Keep the signed-off itinerary immutable. A fresh reading is a
        # comparison tied to the original two doors and travel window.
        route = dict(leg)
        if route.get("status")!="routed" or not segment.permitted(tools,route,now):
            avoid = design.avoid_stairs(payload)
            route = dict(tools.route(a,b,mode,window=itinerary.window(data,part,prev,stop,mode),
                                     avoid_steps=avoid))
            if mode=="walk" and avoid:
                route["avoidSteps"] = True
            itinerary.identify(data,part,prev,stop,mode,route)
        if (route.get("status")=="routed" and route.get("mode")==mode
                and segment.permitted(tools,route,tools.clock())):
            diff = plan.connection(data,part,prev,stop,route)
            label = {"walk":"步行","transit":"公交地铁","drive":"驾车","bike":"骑行","taxi":"打车（另计等车）"}[mode]
            summary = f"{label}约 {route['durationMinutes']} 分钟，出发前再核对"
            if diff.get("shortByMinutes"):
                summary = f"{label}约 {route['durationMinutes']} 分钟，按计划还差约 {diff['shortByMinutes']} 分钟"
            route.update(diff)
            return finding(route,summary,bool(diff.get("shortByMinutes")),reading=route)
    return unknown()


class Worker:
    """Claim only one public fact per step. A lost response is not resent."""
    def __init__(self,store,atlas):
        self.store, self.atlas = store, atlas

    def claim(self):
        store, now = self.store,self.store.clock()
        select = """SELECT f.*,p.owner,p.updated FROM preflight f JOIN plans p ON f.plan=p.id
                JOIN accounts a ON p.owner=a.id WHERE f.state='active' AND f.due<=?
                AND p.state='completed' AND p.version=f.version AND p.updated>? AND a.revoked IS NULL
                ORDER BY f.due LIMIT 1"""
        with store.db() as db:
            if not db.execute(select,(now,now-RETENTION)).fetchone():
                return None
        with store.db(True) as db:
            r = db.execute(select,(now,now-RETENTION)).fetchone()
            if not r:
                return None
            work = store.open(r["work"])
            task = work["pending"][0]
            lease = secrets.token_hex(16)
            db.execute("UPDATE preflight SET lease=?,due=?,work=? WHERE plan=?",
                (lease,now+180,store.seal(dict(work,attempted=True)),r["plan"]))
            return r,work,task,lease

    def step(self):
        claimed = self.claim()
        if not claimed:
            return False
        r,work,task,lease = claimed
        store,pid = self.store,r["plan"]

        def guard(db):
            if not db.execute("""SELECT 1 FROM preflight f JOIN plans p ON f.plan=p.id
                    JOIN accounts a ON p.owner=a.id WHERE f.plan=? AND f.lease=? AND f.state='active'
                    AND p.updated>? AND p.state='completed' AND f.version=p.version AND a.revoked IS NULL""",
                    (pid,lease,store.clock()-RETENTION)).fetchone():
                raise Obsolete()

        result = unknown()
        try:
            if not work.get("attempted") and store.clock()<task["until"]:
                with store.db() as db:
                    guard(db)
                    parent = store.fetch(db,r["owner"],pid)
                tools = TravelTools(self.atlas,self.atlas.tools_registry(),store,r["owner"],pid,r["version"],guard=guard)
                result = lookup(tools,store.open(parent["result"]),store.open(parent["payload"]),task)
                reading = result.pop("reading",None)
                if task["kind"]=="route" and reading:
                    packet = dict(id=pid,version=r["version"],digest=parent["digest"],
                                  route=reading,routeDigest=fingerprint(reading))
                    size = len(json.dumps(packet,ensure_ascii=False).encode())
                    # A long geometry cannot crowd the entire checklist out
                    # of the response. Keep its time, warning and credits.
                    if work.get("routeBytes",0)+size<=2*1024*1024:
                        result["receipt"] = packet
                        work["routeBytes"] = work.get("routeBytes",0)+size
        except Obsolete:
            return True
        except Exception:
            # An optional source may be disabled, out of budget or malformed.
            # Never promote an empty answer or preserve raw provider errors.
            result = unknown()
        try:
            with store.db(True) as db:
                guard(db)
                work.pop("attempted",None)
                work["pending"].pop(0)
                tag = {k:task[k] for k in ("kind","city","day","row","zone") if k in task}
                work["facts"].append(dict(tag,**result))
                due = work["pending"][0]["due"] if work["pending"] else 0
                db.execute("UPDATE preflight SET work=?,lease=NULL,due=?,state=? WHERE plan=?",
                    (store.seal(work),due,"active" if due else "done",pid))
        except Obsolete:
            pass
        return True
