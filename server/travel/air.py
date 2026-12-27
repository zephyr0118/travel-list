"""Choose airports locally. Compare public services without a flight number.

A dated itinerary, a live movement, and an offer to sell a ticket are three
different things. Never promote one to another merely because the route fits.
"""
from datetime import date, datetime, timedelta, timezone
from functools import lru_cache
from pathlib import Path
import re
from zoneinfo import ZoneInfo

from atlas.common import metres, locality
from .localities import public
from .quota import Failure


@lru_cache(maxsize=1)
def airports():
    records = {}
    try:
        for line in Path(__file__).with_name("airports.tsv").read_text("utf8").splitlines():
            code,country,size,y,x,label = line.split("\t")
            if (not re.fullmatch("[A-Z]{3}",code) or not re.fullmatch("[A-Z]{2}",country)
                    or code in records or not label or len(label)>110 or not -85<float(y)<85 or not -180<=float(x)<=180):
                return {}
            records[code]=(country,int(size),(float(y),float(x)),label)
    except (OSError, ValueError):
        return {}
    return records


def nearby(tools, city, code=""):
    if not public(city,40) or code and not re.fullmatch("[A-Z]{3}",code):
        raise Failure("invalid",sent=False)
    area=tools.area(city)
    values=[]
    for tag,(country,size,point,name) in airports().items():
        if code and tag!=code:
            continue
        if area.market in ("CN","HK","MO","TW") and country!=area.market:
            continue
        if not area.center and not code:
            continue
        distance=metres(area.center,point) if area.center else None
        if distance is not None and distance> (240000 if code else 140000):
            continue
        item=dict(iata=tag,country=country,name=name)
        if distance is not None:
            item["fromCityStraightKm"]=round(distance/1000)
        rank=(0 if size==3 else (35000 if size==2 else 85000))+(distance or 0)
        values.append((rank,tag,item))
    return [r[2] for r in sorted(values)[:4]]


def options(tools, origin, destination, day, departure="", arrival=""):
    if locality(origin)==locality(destination):
        raise Failure("invalid",sent=False)
    start=nearby(tools,origin,departure.upper())
    end=nearby(tools,destination,arrival.upper())
    refs={"airports":{"origin":start,"destination":end},
          "index":"OurAirports · 直线距仅供筛机场，不代表车程。请核对实际接驳、航站楼和跨境条件。"}
    a,b=tools.area(origin),tools.area(destination)
    if a.center and b.center:
        refs["cityStraightKm"]=round(metres(a.center,b.center)/1000)
    if not day or not start or not end:
        return dict(refs,status="suggested",retry=False,reason="未定日期或未定位到合适机场。先比较出行窗口和其他交通。")
    when=date.fromisoformat(day)
    if not a.zone or not b.zone:
        return dict(refs,status="suggested",retry=False,reason="当地时区尚未确认，用承运人页面核对。")
    now=datetime.fromtimestamp(tools.clock(), ZoneInfo(a.zone))
    delta=(when-now.date()).days
    src,dst=start[0]["iata"],end[0]["iata"]
    if src==dst:
        return dict(refs,status="suggested",retry=False,reason="两地候选机场相同，比较地面接驳。")
    refs["pair"]=[src,dst]
    if delta<0:
        return dict(refs,status="unsupported",retry=False,reason="出发日已过，不查询历史航班。")
    if not delta and tools.active("aviationstack","air_pair"):
        op="air_pair"
        path="/flights"
        query=dict(dep_iata=src,arr_iata=dst,limit=60)
    elif 0<delta<=365 and tools.active("aviationstack","air_future"):
        op="air_future"
        path="/flightsFuture"
        # flightsFuture is an *airport* board. The flights endpoint's
        # route filters do not apply. Domestic arrivals give more useful
        # early departure options where an airport's first page is capped.
        inbound = a.zone==b.zone
        query=dict(iataCode=dst if inbound else src, type="arrival" if inbound else "departure", date=day)
    else:
        return dict(refs,status="suggested",reason="此日期没有已授权的排班数据。按航段和日期向航司、铁路或授权公开搜索核价。",retry=False)
    try:
        if delta:
            sheet=tools.caps.call(tools.broker,"aviationstack",op,query,path,query,ttl=7200,priority=0,
                parse=lambda d:airport_day(d,query,int(now.timestamp())))
            refs.update(sample=sheet["sample"], checkedAt=sheet["checkedAt"])
            res=board(sheet,src,dst,day,a.zone,b.zone,sheet["checkedAt"],future=True)
        else:
            res=tools.caps.call(tools.broker,"aviationstack",op,
                dict(fromAirport=src,toAirport=dst,day=day,zone=a.zone,arrivalZone=b.zone),path,query,
                ttl=600,priority=0,parse=lambda d:board(d,src,dst,day,a.zone,b.zone,int(now.timestamp())))
        # Filtering is local; never send the passenger's constraints to the airline.
        if not delta:
            res=dict(res,records=[r for r in res["records"] if datetime.fromisoformat(r["departure"]["scheduled"])>now
                      and r["status"] in ("scheduled","unknown")])
            if not res["records"]:
                return dict(refs,status="suggested",retry=False,reason="当前回执没有仍可考虑的后续直飞，不外推为全天无航班。")
        return dict(refs,**res)
    except Failure as e:
        if "sample" in refs and e.reason=="empty":
            return dict(refs,status="suggested",retry=False,
                        reason="机场排班样本中未匹配可参考的直达航班，不能推断全天无航班。按指定日期向航司核实。")
        return dict(refs,status="unavailable",code=e.reason,retry=False,reason="该航段排班未确认。可查航司公开原文或其他交通。")


SCHEDULE_TIME = re.compile(r"\d{4}-\d\d-\d\d[T ]\d\d:\d\d(?::\d\d(?:\.\d{1,6})?)?(?:Z|[+-]\d\d:\d\d)?")
FREIGHT = re.compile(r"\bcargo\b|\bfreight\b|\bexpress cargo\b|货运|货航|航空物流", re.I)


def is_freight(row):
    for record in (row,row.get("codeshared") or {}, (row.get("flight") or {}).get("codeshared") or {}):
        airline=record.get("airline") or {}
        name=airline.get("name") or record.get("airline_name") or ""
        code=airline.get("iata") or airline.get("iataCode") or record.get("airline_iata")
        if FREIGHT.search(str(name)) or str(code).upper() in {"O3","FX","5X","CV","K4","CK"}:
            return True
    return False


def airport_day(payload, query, ts):
    """Persist a whitelisted public timetable, never a raw search response."""
    from .advisories import clean_flight
    direction=query["type"]
    airport=query["iataCode"]
    day=query["date"]
    rows, observed = [], []
    for row in payload.get("data",[])[:600]:
        try:
            entry={}
            for k in ("departure","arrival"):
                raw=row[k]
                field=raw["scheduledTime"]
                tag=raw["iataCode"].upper()
                if not SCHEDULE_TIME.fullmatch(field) or not re.fullmatch("[A-Z]{3}",tag):
                    break
                entry[k]=dict(iataCode=tag,scheduledTime=field)
                terminal=str(raw.get("terminal") or "")
                if re.fullmatch("[A-Za-z0-9 -]{1,10}",terminal):
                    entry[k]["terminal"]=terminal
            if len(entry)!=2 or entry[direction]["iataCode"]!=airport or entry[direction]["scheduledTime"][:10]!=day:
                continue
            observed.append(entry[direction]["scheduledTime"][11:16])
            if is_freight(row):
                continue
            def number(record):
                code=record["airline"]["iataCode"].upper()
                f=record["flight"]
                val=clean_flight(code+str(f["number"]))
                if not val or f.get("iataNumber") and clean_flight(f["iataNumber"])!=val:
                    raise ValueError()
                return {"airline":{"iataCode":code},"flight":{"number":str(f["number"]),"iataNumber":val}}
            entry.update(number(row))
            if row.get("codeshared"):
                entry["codeshared"]=number(row["codeshared"])
            rows.append(entry)
        except (TypeError,KeyError,ValueError,AttributeError):
            continue
    if not observed:
        raise Failure("empty")
    return dict(data=rows,checkedAt=ts,sample=dict(airport=airport,localDay=day,
                direction=direction,count=len(observed),first=min(observed),last=max(observed),
                coverage="仅为返回样本，不能据此断定首末班、是否可售或全天无航班"))


def future_record(row, origin_zone, arrival_zone):
    """Only accept dated local times. Do not infer arrival day from a clock."""
    from .advisories import clean_flight
    normal={"flight_status":"scheduled"}
    for k,z in (("departure",origin_zone),("arrival",arrival_zone)):
        raw=row[k]
        value=raw.get("scheduledTime")
        if not isinstance(value,str) or not SCHEDULE_TIME.fullmatch(value):
            return None
        moment=datetime.fromisoformat(value.replace("Z","+00:00"))
        if not moment.tzinfo:
            moment=moment.replace(tzinfo=ZoneInfo(z))
        normal[k]=dict(timezone=z,scheduled=moment.isoformat(),iata=raw.get("iataCode","").upper(),terminal=raw.get("terminal"))
    number=clean_flight(str(row.get("airline",{}).get("iataCode") or "")+str(row["flight"].get("number") or ""))
    normal["flight"]=dict(iata=number)
    partner=(row.get("codeshared") or {}).get("flight",{}).get("iataNumber")
    if clean_flight(partner):
        normal["flight"]["codeshared"]=dict(flight_iata=clean_flight(partner))
    normal["flight_date"]=normal["departure"]["scheduled"][:10]
    return normal


def board(data,src,dst,day,origin_zone,arrival_zone,ts,*,future=False):
    from .advisories import clean_flight,flight_board
    rows={}
    for item in data.get("data",[])[:600]:
        try:
            if is_freight(item):
                continue
            if future:
                item=future_record(item,origin_zone,arrival_zone)
            if not item or item.get("flight_date")!=day or (item["departure"]["iata"],item["arrival"]["iata"])!=(src,dst):
                continue
            flight=item["flight"]
            partner=clean_flight((flight.get("codeshared") or {}).get("flight_iata"))
            number=partner or clean_flight(flight.get("iata"))
            if not number:
                continue
            value=flight_board({"data":[item]},number,day,ts)["records"][0]
            if any(datetime.fromisoformat(value[k]["scheduled"]).astimezone(ZoneInfo(z)).utcoffset()!=
                   datetime.fromisoformat(value[k]["scheduled"]).utcoffset()
                   for k,z in (("departure",origin_zone),("arrival",arrival_zone))):
                continue
            stamp=number,value["departure"]["scheduled"],value["arrival"]["scheduled"]
            if stamp in rows:
                other=rows[stamp]
                numbers=set(other.get("relatedNumbers",[])+value.get("relatedNumbers",[]))
                if numbers:
                    other["relatedNumbers"]=sorted(numbers)[:8]
                if other["status"]!=value["status"] or any(
                        k in other[t] and k in value[t] and other[t][k]!=value[t][k]
                        for t in ("departure","arrival") for k in ("terminal","actual","estimated")):
                    other["status"]="conflict"
                continue
            rows[stamp]=value
        except (ValueError,KeyError,AttributeError,TypeError,IndexError,Failure):
            continue
    entries=sorted(rows.values(),key=lambda r:r["departure"]["scheduled"])
    if not entries:
        raise Failure("empty")
    return dict(status="matched",records=entries,checkedAt=ts,validUntil=ts+(7200 if future else 600),
                source="aviationstack",url="https://aviationstack.com/",kind="schedule" if future else "flight_board",
                hint="部分航班，已按当地日、机场和代码共享合并。排班不含运价或可售保证，向航司核实为客运航班后再考虑。门到门比较需另计接驳、安检、行李和当地时差。")
