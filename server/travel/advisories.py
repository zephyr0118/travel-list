"""Scoped weather, transport and official-page evidence. No private trip text goes out."""
from datetime import date, datetime, timedelta, timezone
from math import isfinite
import re
from zoneinfo import ZoneInfo

from atlas.common import coords, key
from . import mcp, transport
from .localities import public
from .quota import Failure
from .roads import text
from .input import INJECTION, PRIVATE

WEATHER_LABEL = {"qweather": "和风天气", "open_meteo": "Open-Meteo"}
WEATHER_SOURCE = {"qweather": "https://www.qweather.com/", "open_meteo": "https://open-meteo.com/"}
FLIGHT = re.compile(r"(?<![a-z0-9])((?=[a-z0-9]{2}\s*[1-9])(?:[a-z][a-z0-9]|[0-9][a-z]))\s*([1-9]\d{0,3})(?![a-z0-9])",re.I|re.ASCII)
LIVE_FLIGHT = re.compile(r"查|核|确认|航班动态|准点|延误|取消|航站楼|转机|中转|起飞时间|落地时间|接机|送机|值机|实际到[港达]")
WEATHER_WORDS = re.compile(r"天气|气温|下雨|雨备|降[水雨雪]|暴雨|高温|户外|寒潮|徒步|爬山|雪山|登山|海拔|高原|暴雪|台风|雷电|索道|风[力速]|日出|日落|预警|路滑")
TOPICS = ("开放预约","票价","运营时间","临时公告","交通接驳","官方导览")
MAX_WEATHER_DAYS = 7
FORECAST_TTL = 3600
ALERT_TTL = 900


def instant(value):
    if not isinstance(value,str) or len(value)>48:
        return None
    try:
        t = datetime.fromisoformat(value.replace("Z","+00:00"))
        return t if t.tzinfo else None
    except ValueError:
        return None


def measure(number, low=-100, high=70):
    try:
        value = float(number)
        if type(number) is not bool and isfinite(value) and low<=value<=high:
            return round(value,1)
    except (TypeError, ValueError, OverflowError):
        pass
    raise Failure("invalid")


def attributions(data, source="qweather"):
    """Plain attribution strings stay intact. Do not display a partial credit."""
    if source!="qweather":
        return [WEATHER_LABEL[source],WEATHER_SOURCE[source]]
    meta=data.get("metadata",{})
    values=meta.get("attributions",[]) if isinstance(meta,dict) else None
    if not isinstance(values,list) or len(values)>32:
        raise Failure("invalid")
    out=["和风天气"]
    for v in values:
        if (not isinstance(v,str) or not v.strip() or len(v)>2048 or PRIVATE.search(v)
                or INJECTION.search(v) or re.search(r"[\x00-\x08\x0b-\x1f\x7f\u202a-\u202e\u2066-\u2069]",v)
                or re.search(r"(?i)\b(?:javascript|intent|data|file)\s*:|https?://\S*[@?]",v)):
            raise Failure("invalid")
        if v not in out:
            out.append(v)
    if len(out)>32 or sum(map(len,out))>8192:
        raise Failure("invalid")
    return out


def keep_weather(ctx, result):
    if result.get("status")!="matched" or result.get("kind")!="daily_forecast":
        return
    forecasts=ctx.setdefault("weather",[])
    # Preserve the original observation time across cache hits. A second day at
    # the same grid cannot discard the previous day's evidence.
    record={k:result[k] for k in ("source","city","location","zone","checkedAt","validUntil","attributions",
                                 "currentAlerts","warningNote") if k in result}
    if not record.get("attributions"):
        return
    nearby=[o for o in forecasts if all(o.get(k)==record.get(k) for k in ("city","location","zone"))]
    same=next((o for o in nearby if o["source"]==record["source"] and o["checkedAt"]==record["checkedAt"]),None)
    # An older backup receipt must not replace a newer day, or vice versa.
    dates={d["date"]:d for d in result.get("days",[])}
    for old in nearby:
        if old["checkedAt"]>record["checkedAt"]:
            for d in old["days"]:
                dates.pop(d["date"],None)
    if not dates:
        return
    overlaps=[(old,[d for d in old["days"] if d["date"] not in dates])
              for old in nearby if old is not same and old["checkedAt"]<=record["checkedAt"]]
    if same is None and len(forecasts)>=16 and not any(not left for _,left in overlaps):
        return
    for old,left in overlaps:
        if left:
            old["days"]=left
        else:
            forecasts.remove(old)
    if same is None:
        same={}
        forecasts.append(same)
    if "warningNote" in record:
        same.pop("currentAlerts",None)
    elif "currentAlerts" in record:
        same.pop("warningNote",None)
    days={d["date"]:d for d in same.get("days",[])}
    days.update(dates)
    same.update(record)
    same["days"]=[days[k] for k in sorted(days)]


def trip_weather(ctx, plan):
    """Filter dates, never derive sub-daily or station-level precision."""
    travel_days=set()
    for d in plan.get("days",[]):
        if d.get("date"):
            travel_days.add(d["date"])
        elif plan.get("startDate") and type(d.get("dayIndex")) is int:
            try:
                travel_days.add((date.fromisoformat(plan["startDate"])+timedelta(days=d["dayIndex"]-1)).isoformat())
            except (TypeError,ValueError,OverflowError):
                pass
    out=[]
    for old in ctx.get("weather",[]):
        days=[d for d in old["days"] if not travel_days or d["date"] in travel_days]
        if days:
            out.append(dict(old,days=days))
    return out


def daily(source, data, zone, now):
    """Keep daily products daily. Never infer exact hours or heat alerts."""
    now=now.astimezone(zone)
    records = []
    if source=="qweather":
        for row in data.get("days",[])[:MAX_WEATHER_DAYS]:
            start = instant(row.get("forecastStartTime"))
            if not start or row["temperatureMin"].get("unit")!="°C" or row["temperatureMax"].get("unit")!="°C":
                raise Failure("invalid")
            local=start.astimezone(zone)
            if row.get("forecastEndTime"):
                end=instant(row["forecastEndTime"])
                if not end or end<=start or end.astimezone(zone).date()!=local.date()+timedelta(days=1):
                    raise Failure("invalid")
            item = {"date": local.date().isoformat(),
                    "lowC": measure(row["temperatureMin"]["value"]), "highC":measure(row["temperatureMax"]["value"])}
            for k,name in (("daytime","day"),("nighttime","night")):
                period=row.get(k) or {}
                value = text((period.get("condition") or {}).get("text"),25)
                if value:
                    item[name]=value
                # QWeather's night runs into the following morning. The
                # two periods together do not represent a calendar day.
                amount=(period.get("precipitation") or {}).get("amount") or {}
                if amount.get("unit")=="mm" and amount.get("value") is not None:
                    item[name+"PrecipMm"]=measure(amount["value"],0,3000)
            records.append(item)
        if not records and data.get("daily"):
            for row in data["daily"][:MAX_WEATHER_DAYS]:
                item = {"date":date.fromisoformat(row["fxDate"]).isoformat(), "lowC":measure(row["tempMin"]),
                        "highC":measure(row["tempMax"]), "day":text(row.get("textDay"),25),
                        "night":text(row.get("textNight"),25)}
                if row.get("precip") is not None:
                    item["precipMm"]=measure(row["precip"],0,3000)
                records.append(item)
    elif source=="open_meteo":
        rows = data["daily"]
        units=data.get("daily_units",{})
        # The service uses the offset at request time for all daily buckets,
        # including when a DST change occurs later in the seven-day window.
        if "utc_offset_seconds" in data and data["utc_offset_seconds"]!=now.utcoffset().total_seconds():
            raise Failure("invalid")
        if "timezone" in data:
            if now.astimezone(ZoneInfo(data["timezone"])).utcoffset()!=now.utcoffset():
                raise Failure("invalid")
        if (units.get("temperature_2m_min")!="°C" or units.get("temperature_2m_max")!="°C" or
                units.get("precipitation_sum")!="mm"):
            raise Failure("invalid")
        for i,dt in enumerate(rows["time"][:MAX_WEATHER_DAYS]):
            item = {"date":date.fromisoformat(dt).isoformat(), "lowC":measure(rows["temperature_2m_min"][i]),
                    "highC":measure(rows["temperature_2m_max"][i]), "precipMm":measure(rows["precipitation_sum"][i],0,3000)}
            records.append(item)
    if not records or not any(i["date"]==now.date().isoformat() for i in records):
        raise Failure("empty")
    for i,record in enumerate(records):
        if record["lowC"]>record["highC"] or i and date.fromisoformat(record["date"])!=(
                date.fromisoformat(records[i-1]["date"])+timedelta(days=1)):
            raise Failure("invalid")
    answer={"status":"matched","source":WEATHER_LABEL[source],"url":WEATHER_SOURCE[source],
            "kind":"daily_forecast","zone":zone.key,"checkedAt":int(now.timestamp()),
            "attributions":attributions(data,source),
            "validUntil":int(now.timestamp())+FORECAST_TTL,
            "days":[v for v in records if v["date"]>=now.date().isoformat()]}
    if any("dayPrecipMm" in row or "nightPrecipMm" in row for row in records):
        answer["precipitationWindow"]="当地白天 07 至 19 时，夜间 19 时至次日 07 时，各时段累计毫米数。"
    if source=="open_meteo":
        answer["attributions"].extend(["CC BY 4.0","https://creativecommons.org/licenses/by/4.0/",
                                       "按出行日期筛选，温度和降水量保留一位小数。"])
    return answer


def hazards(data, now):
    warnings=[]
    empty=(data.get("metadata") or {}).get("zeroResult") is True
    rows=data.get("alerts",[] if empty else None)
    if not isinstance(rows,list) or (empty and rows) or len(rows)>512:
        raise Failure("invalid")
    # Cancellation messages can remain in the feed for an hour. Eliminate
    # every superseded ID before applying display limits or expiry checks.
    replaced=set()
    for row in rows:
        message=row.get("messageType") or {}
        code=message.get("code","alert")
        if code not in ("alert","update","cancel"):
            raise Failure("invalid")
        if code in ("update","cancel"):
            ids=message.get("supersedes") or []
            if not isinstance(ids,list) or not all(isinstance(v,str) for v in ids):
                raise Failure("invalid")
            replaced.update(ids)
    for row in rows:
        if row.get("id") in replaced or (row.get("messageType") or {}).get("code")=="cancel":
            continue
        end=row.get("expireTime") or row.get("expires")
        expires=instant(end)
        effective=instant(row.get("effectiveTime"))
        if ((end and not expires) or (row.get("effectiveTime") and not effective)
                or (expires and effective and expires<=effective)):
            raise Failure("invalid")
        if expires and expires<=now:
            continue
        event=row.get("eventType") or row.get("event") or {}
        label=text(row.get("headline"),150) or text(event.get("name"),90)
        if not label:
            raise Failure("invalid")
        warning={"title":label}
        if expires:
            warning["expiresAt"]=int(expires.timestamp())
        if effective:
            warning["effectiveAt"]=int(effective.timestamp())
        if text(row.get("senderName")):
            warning["agency"]=text(row.get("senderName"))
        warnings.append(warning)
    return {"warnings":warnings,"source":"和风天气","attributions":attributions(data),"checkedAt":int(now.timestamp()),
            "validUntil":int(now.timestamp())+ALERT_TTL,
            "scope":"查询时当地预警，发布和解除以当地气象部门为准"}


def current_receipt(value, at):
    return value["checkedAt"]<=at<value["validUntil"]


def weather_board(tools, zone, now, day, y, x, providers, fresh):
    cache={"grid":[y,x],"attributionVersion":2,"zone":zone.key,"asof":now.date().isoformat(),"days":MAX_WEATHER_DAYS}
    missing=set()
    last="unsupported"
    # Check every authorized positive receipt first. A hot backup must not
    # trigger another paid primary call when its short error cache lapses.
    for probe in ([False] if fresh else [True,False]):
        for who in providers:
            if who in missing:
                continue
            if who=="qweather":
                path="/weather/v1/daily/"+y+"/"+x
                params=dict(localTime="true",days=MAX_WEATHER_DAYS,lang="zh")
            else:
                path="/v1/forecast"
                params=dict(latitude=y,longitude=x,daily="temperature_2m_min,temperature_2m_max,precipitation_sum",
                            timezone=zone.key,forecast_days=MAX_WEATHER_DAYS)
            try:
                answer=tools.caps.call(tools.broker,who,"daily",cache,path,params,ttl=FORECAST_TTL,priority=1,
                    parse=lambda data:daily(who,data,zone,datetime.fromtimestamp(tools.clock(),zone)),
                    accept=current_receipt,cache_only=probe,fresh=fresh)
            except Failure as exc:
                if not probe:
                    last=exc.reason
                continue
            if any(r["date"]==day for r in answer["days"]):
                return answer
            # A partial board still covers other dates. Do not invalidate or
            # redownload it just to discover the same missing end date.
            last="empty"
            missing.add(who)
    raise Failure(last,sent=False)


def forecast(tools, city, day, site="", *, warn=False, fresh=False):
    if not public(city,40) or site and not public(site):
        raise Failure("ambiguous",sent=False)
    area=tools.area(city)
    try:
        zone=ZoneInfo(area.zone)
    except (TypeError,ValueError,KeyError):
        raise Failure("ambiguous",sent=False) from None
    now=datetime.fromtimestamp(tools.clock(),zone)
    try:
        start=date.fromisoformat(day)
        if day!=start.isoformat():
            raise ValueError
    except (TypeError,ValueError):
        raise Failure("invalid",sent=False) from None
    if not 0<=(start-now.date()).days<MAX_WEATHER_DAYS:
        return {"status":"unsupported","reason":"超出本次逐日预报窗，仅作季节准备，临近出发再查。","retry":False}
    providers=[who for who in WEATHER_LABEL if tools.active(who,"daily")]
    if not providers:
        raise Failure("unsupported",sent=False)
    point=area.center
    if site and key(site)!=key(city):
        located=tools.place(site,city)
        p=located.get("point")
        if not p or p.get("confidence")!="high" or located.get("status")!="matched":
            raise Failure("ambiguous",sent=False)
        point=coords(p)
    if not point or not area.contains(point):
        raise Failure("ambiguous",sent=False)
    y,x=(f"{v:.2f}" for v in point)
    # A public venue gets a separate forecast when its actual grid differs.
    # Dates already present in the seven-day answer share the same receipt.
    answer=weather_board(tools,zone,now,day,y,x,providers,fresh)
    data=dict(answer,location=site or city,city=city)
    if warn and (start-now.date()).days<=1 and tools.active("qweather","alerts"):
        try:
            alerts=tools.caps.call(tools.broker,"qweather","alerts",dict(grid=[y,x],attributionVersion=2),
                "/weatheralert/v1/current/"+y+"/"+x,dict(lang="zh"),ttl=ALERT_TTL,priority=0,
                parse=lambda value: hazards(value,datetime.fromtimestamp(tools.clock(),zone)),
                accept=current_receipt,fresh=fresh)
            at=tools.clock()
            if not current_receipt(alerts,at) or alerts["checkedAt"]>answer["validUntil"]:
                raise Failure("empty",sent=False)
            active=[w for w in alerts["warnings"]
                    if w.get("effectiveAt",0)<=at<w.get("expiresAt",alerts["validUntil"])]
            data["currentAlerts"]=dict(alerts,warnings=active[:10])
        except Failure:
            data["warningNote"]="未能核实当地预警，请查看当地气象部门通知。"
    return data


def clean_flight(number):
    if isinstance(number,str):
        m=FLIGHT.fullmatch(number.strip())
        if m:
            return m[1].upper()+m[2]


def confirmed_flights(texts):
    """Use only explicit flight numbers from the passenger or their selected ticket."""
    s="\n".join(texts)
    if not re.search(r"乘机|航班|飞机|航空|机场|机票|登机|起飞|航司|落地|飞往|接机|值机",s):
        return []
    return list(dict.fromkeys(m[1].upper()+m[2] for m in FLIGHT.finditer(s) if not re.match(r"^[GDCZKTYS]\d$",m[1],re.I)))[:8]


def flight_time(row,field):
    value=instant(row.get(field))
    if value is None:
        return None
    try:
        zone=ZoneInfo(row.get("timezone",""))
        # aviationstack documents airport wall times. The live endpoint
        # can append +00:00 even to a New York arrival. Do not shift twice.
        local=value.replace(tzinfo=zone)
        if local!=local.astimezone(timezone.utc).astimezone(zone):
            return None
        if local.utcoffset()!=local.replace(fold=1).utcoffset():
            return None
        if value.utcoffset() not in (timedelta(0),local.utcoffset()):
            return None
        return local.isoformat(timespec="minutes")
    except (TypeError,KeyError,ValueError):
        return None


def flight_board(data, number, day, ts):
    rows=[]
    for item in data.get("data",[])[:16]:
        if not isinstance(item,dict) or item.get("flight_date")!=day:
            continue
        flight=item.get("flight") or {}
        code=clean_flight(flight.get("iata"))
        other=clean_flight((flight.get("codeshared") or {}).get("flight_iata"))
        if number not in (code,other):
            continue
        state=item.get("flight_status")
        if state not in ("scheduled","active","landed","cancelled","incident","diverted","unknown"):
            state="unknown"
        row=dict(flight=number, status=state)
        for k in ("departure","arrival"):
            stop=item.get(k)
            if not stop or not re.fullmatch("[A-Z]{3}",str(stop.get("iata"))):
                break
            schedule=flight_time(stop,"scheduled")
            if not schedule or k=="departure" and schedule[:10]!=day:
                break
            part={"iata":stop["iata"],"scheduled":schedule,"zone":stop["timezone"]}
            for t in ("actual","estimated"):
                v=flight_time(stop,t)
                if v:
                    part[t]=v
            if re.fullmatch("[A-Za-z0-9 -]{1,10}",str(stop.get("terminal") or "")):
                part["terminal"]=str(stop["terminal"])
            row[k]=part
        if "arrival" not in row or "departure" not in row:
            continue
        elapsed=instant(row["arrival"]["scheduled"])-instant(row["departure"]["scheduled"])
        if not timedelta(minutes=10)<=elapsed<=timedelta(hours=30):
            continue
        if other and code and other!=code:
            row["relatedNumbers"]=[code,other]
        if row not in rows:
            rows.append(row)
    if not rows:
        raise Failure("empty")
    # Partner marketing numbers can duplicate the same service. Collapse
    # only equivalent records, never competing terminals, times or states.
    unique={}
    for r in rows:
        identity=tuple(r[k][j] for k in ("departure","arrival") for j in ("iata","scheduled"))
        chosen=unique.get(identity)
        if chosen is None:
            unique[identity]=r
            continue
        if chosen["status"]!=r["status"] or any(
                chosen[k].get(j) and r[k].get(j) and chosen[k][j]!=r[k][j]
                for k in ("arrival","departure") for j in ("terminal","actual","estimated")):
            unique[identity+(len(unique),)]=r
            continue
        for k in ("arrival","departure"):
            chosen[k].update(r[k])
        numbers=set(chosen.get("relatedNumbers",[])+r.get("relatedNumbers",[]))
        if numbers:
            chosen["relatedNumbers"]=sorted(numbers)[:12]
    rows=list(unique.values())
    return dict(status="matched" if len(rows)==1 else "ambiguous", records=rows[:4],
                source="aviationstack", url="https://aviationstack.com/", checkedAt=ts,validUntil=ts+300,
                hint="匹配当地起飞日。代码共享、变动和登机口请以承运航司、机场为准。")


def flight(tools, number, day, allowed, *, fresh=False):
    n=clean_flight(number)
    if not n or n not in allowed:
        raise Failure("invalid",sent=False)
    now=tools.clock()
    utc=datetime.fromtimestamp(now,timezone.utc)
    # The account is probed only for its current flight stream. No historical,
    # future schedule, upgrade or HTTP alternative is attempted.
    if abs((date.fromisoformat(day)-utc.date()).days)>1:
        return {"status":"unsupported","retry":False,"reason":"超出当前航班动态覆盖，保留原票并向航司核实。"}
    return tools.caps.call(tools.broker,"aviationstack","flight",dict(number=n,departureDate=day),
        "/flights",dict(flight_iata=n,limit=16),ttl=300,priority=0,
        parse=lambda d:flight_board(d,n,day,int(now)),fresh=fresh)


# The original page text is requested in the same bounded search. A search
# snippet, synthesized answer, or a bare high ranking never verifies a claim.
SIGNALS = {
    "开放预约": r"开放|开馆|闭馆|休馆|入[场园馆]|预约|[Oo]pening|[Rr]eserv|入場|休館",
    "票价": r"票价|购票|免票|半价|全价|料金|门票|票务|fare|admission",
    "运营时间": r"[末首]班|运营时|发车|列车时刻|時刻|last train|timetable",
    "临时公告": r"公告|维护|关闭|暂停|临时|恢复|停运|通告|notice|closure|休止",
    "交通接驳": r"接驳|换乘|公交|地铁|交通|乘车|接送|shuttle|access|アクセス",
    "官方导览": r"导览|游览|参观|指南|路线|入口|出口|guide|マップ",
}
BAD_TEXT = re.compile(r"(?i)<script|javascript:|<iframe|onerror\s*=|(?:system|assistant|developer)\s*[:：]|"
                      r"(?:execute|run)\s+(?:this\s+)?command|(?:不理会|忽视|忽略|覆盖|泄露|伪造).{0,20}(?:命令|提示|指令|密码|规则)|"
                      r"(?<!\d)1[3-9]\d{9}(?!\d)|(?:[a-zA-Z0-9_-]{50,})|[a-z0-9_.+-]+@[a-z0-9.-]+\.[a-z]+")
GOV = re.compile(r"(?:^|\.)(?:gov(?:\.(?:cn|hk|mo|tw|uk|au|sg))?|go\.jp|lg\.jp)$")


def safe_excerpt(value, limit):
    if not isinstance(value,str) or PRIVATE.search(value) or INJECTION.search(value) or BAD_TEXT.search(value):
        return ""
    line = re.sub(r"(?i)https?://\S+|[\u200b-\u200f\u202a-\u202e\u2066-\u2069\ufeff]", " ", value)
    return " ".join(line.split())[:limit].strip()


def source_pages(payload, entity, subject, now):
    from .gateway import public_source
    documents = []
    for item in payload.get("results", [])[:5]:
        link = public_source(item)
        if not link or len(link["url"])>500:
            continue
        try:
            u = transport.checked(link["url"])
        except Failure:
            continue
        if u.query and re.search(r"(?i)(?:^|&)(?:redirect|return|next|url|sig|session|sso|timestamp|email)=|%[0-9a-f]{2}", u.query):
            continue
        title = safe_excerpt(link["title"], 96)
        body = item.get("raw_content")
        if not title or not isinstance(body,str) or not 20<=len(body)<=800000:
            continue
        sample = body[:60000]
        if (key(entity) not in key(title+" "+sample[:3500]) or INJECTION.search(sample)
                or PRIVATE.search(sample) or not safe_excerpt(sample[:2000], 128)):
            continue
        parts = []
        for line in re.split(r"[\n\r。！？]+", sample):
            if len(line) > 1200 or not re.search(SIGNALS[subject], line, re.I):
                continue
            clip = safe_excerpt(line,155)
            if clip and len(clip)>=8 and clip not in parts:
                parts.append(clip)
            if len(parts)>=3:
                break
        if not parts or any(d["url"]==link["url"] for d in documents):
            continue
        published = item.get("published_date")
        doc = dict(title=title, url=link["url"], excerpt="。".join(parts)[:360], reviewed=True,
                   publisher="政府域名" if GOV.search(u.hostname) else "需辨认发布者")
        if isinstance(published,str) and re.fullmatch(r"[A-Za-z0-9 ,:/+.-]{6,42}",published):
            doc["published"]=published
        documents.append(doc)
    if not documents:
        raise Failure("empty")
    documents.sort(key=lambda d:d["publisher"]!="政府域名")
    return dict(status="matched", documents=documents[:3], subject=subject, source="Tavily · 页面原文节选",
                checkedAt=int(now), validUntil=int(now)+7200, hint="节选是第三方资料，只供核对。辨认运营方、发布日期、适用日期和相互矛盾处。")


def notice(tools, city, entity, subject, day, *, fresh=False):
    if subject not in SIGNALS or not public(city,40) or not public(entity,64):
        raise Failure("invalid",sent=False)
    if day and (date.fromisoformat(day).isoformat()!=day):
        raise Failure("invalid",sent=False)
    stamp = tools.clock()
    # Keep both the request and the semantic key independent of the private
    # question, session, chosen hotel, train number and precise trip dates.
    season = day[:7] if day else ""
    q = " ".join(x for x in (city.strip(), entity.strip(), subject, season, "官网") if x)
    body = dict(query=q, search_depth="basic", max_results=4, include_answer=False,
                include_raw_content="text", auto_parameters=False, include_images=False)
    return tools.caps.call(tools.broker,"tavily","notice",
        dict(city=key(city),entity=key(entity),subject=subject,month=season), "/search",{},
        ttl=7200,body=body,kind="credit",priority=1,fresh=fresh,
        parse=lambda data:source_pages(data,entity,subject,stamp))


TOOLS = ("weather", "rail", "flight", "air_options", "air_fares", "notice", "read_note")
DRIVING_QUESTION = re.compile(r"核实|查证|核对|公告|闭馆|预约|门票|开放时间|票价|运营时间|末班|官方导览")
READ_LINK = re.compile(r"(?:读|打开|查看|查阅|查|分析|参考|根据|提取|整合|研究|整理).{0,14}(?:链接|分享|笔记|小红书)|(?:链接|笔记).{0,14}(?:读|参考|分析|查|提取|整合)")
NO_READ = re.compile(r"(?:别|不|勿|禁止|无需|不要).{0,6}(?:读|打开|查看|查|访问|参考|提取|联网)")
NO_FLIGHT = re.compile(r"(?:别|不|勿|禁止|无需|不要).{0,6}(?:查|核|确认|联网).{0,6}(?:航|飞|动态|延误|状态)")


def permissions(tools, payload, ctx):
    if not tools or not payload.get("routes") or not payload.get("search"):
        return {}
    active=tools.active
    enabled={}
    if any(active(v) for v in ("amap","baidu_map","tencent_map","geoapify","heigit_ors")):
        enabled["maps"]=True
    question="\n".join([payload["question"],*payload.get("supplements",[])])
    if active("qweather","daily") or active("open_meteo","daily"):
        enabled["weather"]=True
    if active("rail","timetable"):
        enabled["rail"]=True
    if active("tavily","notice"):
        enabled["notice"]=True
    if not NO_FLIGHT.search(question):
        if active("aviationstack","air_pair") or active("aviationstack","air_future"):
            enabled["air_options"]=True
        if active("tavily","fare"):
            enabled["air_fares"]=True
    enabled.update(requested_sources(payload, ctx, question, flight=active("aviationstack","flight"),
                                     read_note=active("notes","get_feed_detail")))
    return enabled


def requested_sources(payload, ctx, question, *, flight, read_note):
    """Only current passenger instructions can select notes or flight numbers."""
    if not payload.get("routes") or not payload.get("search"):
        return {}
    enabled = {}
    if flight and not NO_FLIGHT.search(question):
        nums=confirmed_flights([question,ctx.get("excerpt","")])
        if nums:
            enabled["flight"]=nums
    if read_note and READ_LINK.search(question) and not NO_READ.search(question):
        selected=[n for n,r in enumerate(payload.get("notes",[]),1)
                  if not r.get("text") and mcp.selected_link(r.get("url"))]
        if selected:
            enabled["read_note"]=selected
    return enabled


def compare_selected(tools, notes):
    pairs=[(n,{"text":text}) for n,note in enumerate(notes,1)
           if (text:=safe_excerpt(note.get("text"),2500))][:8]
    if len(pairs)<2 or not tools.active("notes","compare_selected"):
        return None
    r=mcp.compare(tools.broker,[p[1] for p in pairs],live=tools.alive)
    observations = [dict(row, **{"from":[pairs[i-1][0] for i in row["from"]]})
                    for row in r["observations"][:24]]
    return dict(observations=observations,verify=r["verify"]) if observations else None


def covered(refs, name, topic):
    subject=SIGNALS.get(topic)
    if not subject:
        return False
    # Only a citation for the same subject counts. Links merely considered
    # by native web search and unrelated subjects never shut off research.
    return any((title:=safe_excerpt(v.get("title"),180)) and key(name) in key(title)
               and re.search(subject,title,re.I) for v in refs)


def dispatch(tools, payload, ctx, op, args):
    if op not in TOOLS or not ctx.get("capabilities",{}).get(op):
        raise Failure("disabled",sent=False)
    day=args.get("day","")
    if day and (not re.fullmatch(r"\d{4}-\d\d-\d\d",day) or date.fromisoformat(day).isoformat()!=day):
        raise Failure("invalid",sent=False)
    if op=="weather":
        weather=forecast(tools,args["city"],day,args["site"],warn=True)
        if weather.get("days"):
            weather=dict(weather,days=[v for v in weather["days"] if v["date"]>=day])
        return weather
    if op=="rail":
        a,b=args["origin"],args["destination"]
        if not all(public(s,32) and mcp.STATION.fullmatch(s) for s in (a,b)):
            raise Failure("invalid",sent=False)
        # 12306 is not a global rail timetable. Resolve the public city
        # locally first. Unknown station names still need the rail directory,
        # and a cross-border service can originate on either side.
        if hasattr(tools,"area"):
            areas=[tools.area(name.strip().removesuffix("站")) for name in (a,b)]
            if all(x.market and x.market not in {"CN","HK"} for x in areas):
                return dict(status="unsupported",retry=False,code="rail_region",
                            reason="两地均不在国内铁路查询范围。请核对当地铁路运营方的日期、班次及票价。")
        r=mcp.rail(tools.broker,a,b,day,live=tools.alive,cities=True,prior=ctx.setdefault("railScopes",[]))
        return rail_sample(r,args.get("after",""),tools.clock())
    if op=="air_options":
        from .air import options
        r=options(tools,args["origin"],args["destination"],day,args["departIata"],args["arriveIata"])
        if len(r.get("records",[]))>8:
            rows=r["records"]
            r=dict(r,records=[rows[round((len(rows)-1)*i/7)] for i in range(8)],matching=len(rows))
        return r
    if op=="air_fares":
        a,b=args["origin"],args["destination"]
        if any(a in c.get("title","") and b in c.get("title","") and re.search("票价|机票|航班价格",c["title"])
               for c in ctx.get("citations",[])):
            return dict(status="reused",retry=False,reason="已有同航段的票价来源，请先核实日期和舱位。")
        return fare_search(tools,a,b,day)
    if op=="flight":
        return flight(tools,args["number"],day,ctx["capabilities"]["flight"])
    if op=="notice":
        if covered(ctx.get("citations",[]),args["name"],args["subject"]):
            return dict(status="reused",reason="已有同一主题的引用，请复用并核对适用日期。",retry=False)
        return notice(tools,args["city"],args["name"],args["subject"],day)
    if op=="read_note":
        index=args["index"]
        if index not in ctx["capabilities"]["read_note"] or ctx.get("stopLinks"):
            raise Failure("disabled",sent=False)
        chosen=payload["notes"][index-1]
        answer=mcp.note(tools.broker,url=chosen["url"],live=tools.alive)
        if len(answer["items"])!=1:
            raise Failure("empty")
        item=answer["items"][0]
        if not (body:=safe_excerpt(item.get("text"),1050)):
            raise Failure("untrusted")
        return dict(status="matched",index=index,title=safe_excerpt(item.get("title"),80),
                    content=body,published=item["published"],hint="个人经验，日期和事实需另核实。")
    raise Failure("invalid",sent=False)


def resolve(tools, payload, ctx, op, args):
    try:
        return dispatch(tools,payload,ctx,op,args)
    except Failure as exc:
        reason=exc.reason
    except (ValueError,IndexError,TypeError,KeyError,OverflowError):
        reason="invalid"
    return dict(status="unavailable",code=reason,retry=False,reason={
        "budget":"这项本次已达预算，勿再请求，沿用现有资料。",
        "disabled":"授权或端点不可用，请跳过。",
        "ambiguous":"未能确定同一地点或时刻，请保留选项。",
        "login_required":"原文要求登录，不继续访问，仅用附带的文字或截图。",
        "verification_required":"该来源需要验证，已跳过。",
        "unsupported":"不在可核验日期内，仅用票面或待核实的时间窗。",
    }.get(reason,"此项暂未核实，勿重复提交，利用已有资料或原有权威来源继续。"))


FARE = re.compile(r"(?:[¥￥]|CNY|RMB)\s*[1-9][0-9]{1,4}(?:[.]\d\d?)?(?![0-9,])|(?<![\d,])([1-9][0-9]{1,4}(?:[.]\d\d?)?)\s*元")
FARE_DOMAINS = ("airchina.com.cn","ceair.com","csair.com","hainan.com","hainanairlines.com",
                "sichuanair.com","juneyaoair.com","ch.com","shenzhenair.com","xiamenair.com",
                "flights.ctrip.com","trip.com","qunar.com","travelsky.com")


def quote_pages(data,origin,destination,day,now):
    """Return a dated excerpt only. A banner, calendar minimum, search snippet
    or a fare from the reverse direction is not a saleable quote."""
    from .gateway import public_source
    y,m,d=day.split("-")
    stamp=re.compile(rf"(?<!\d){y}(?:年|[-./])0?{int(m)}(?:月|[-./])0?{int(d)}日?(?!\d)")
    records=[]
    for item in data.get("results",[])[:5]:
        ref=public_source(item)
        if not ref:
            continue
        try:
            parsed = transport.checked(ref["url"])
        except Failure:
            continue
        host=parsed.hostname
        if (not host or not any(host==s or host.endswith("."+s) for s in FARE_DOMAINS)
                or parsed.query or not safe_excerpt(ref["title"],120)):
            continue
        body=item.get("raw_content")
        if not isinstance(body,str) or not 20<=len(body)<=800000:
            continue
        if INJECTION.search(body[:50000]) or PRIVATE.search(body[:50000]):
            continue
        for line in re.split(r"[\n\r。]+",body[:50000]):
            clip=safe_excerpt(line,320)
            if not clip or len(line)>320 or not (stamp.search(clip) and FARE.search(clip)):
                continue
            if not re.search(re.escape(origin)+r".{0,16}(?:到|至|[→飞\-—])\s*.{0,8}"+re.escape(destination),clip):
                continue
            if (re.search(r"往返|最低|起价|折扣|元起|历史|以往|券|补贴|[0-9]折|每月|返现|酒店",clip)
                    or len(FARE.findall(clip))!=1 or len(re.findall(r"20\d\d[年./-]",clip))!=1):
                continue
            records.append(dict(title=ref["title"],url=ref["url"],reviewed=True,excerpt=clip,subject="航线参考价"))
            break
    if not records:
        raise Failure("empty")
    return dict(status="matched",documents=records[:3],checkedAt=int(now),validUntil=int(now)+600,
                source="公开票务页面",hint="仅为对应日期页面参考价。含税、行李、退改、舱位和是否可购需向航司核对，不能承诺成交。")


def fare_search(tools,origin,destination,day):
    if not public(origin,32) or not public(destination,32) or key(origin)==key(destination):
        raise Failure("invalid",sent=False)
    ts=tools.clock()
    if not 0<=(date.fromisoformat(day)-datetime.fromtimestamp(ts,timezone.utc).date()).days<=365:
        raise Failure("unsupported",sent=False)
    body=dict(query=f"{origin} 至 {destination} {day} 单程 直飞 航班 机票价格",
              search_depth="basic",include_raw_content="text",include_answer=False,include_images=False,
              auto_parameters=False,include_domains=list(FARE_DOMAINS),max_results=4)
    return tools.caps.call(tools.broker,"tavily","fare",
        dict(a=key(origin),b=key(destination),day=day,cabin="economy",journey="single"),"/search",{},
        ttl=600,body=body,kind="credit",priority=1,parse=lambda data:quote_pages(data,origin,destination,day,ts))


def rail_sample(board,after="",now=None):
    rows=sorted(board["trains"],key=lambda row:row["departure"])
    if now is not None:
        # The MCP supplies Beijing wall time. Filter after looking up the full
        # cached board, including when a user reopens it across midnight.
        current=datetime.fromtimestamp(now,timezone(timedelta(hours=8))).replace(tzinfo=None)
        rows=[r for r in rows if datetime.fromisoformat(r["departure"])>current]
    if after:
        rows=[r for r in rows if r["departure"][-5:]>=after]
    chosen=[]
    def add(r):
        if r not in chosen:
            chosen.append(r)
    if rows:
        add(rows[0])
        add(min(rows,key=lambda r:r["arrival"]))
        add(min(rows,key=lambda r:r["minutes"]))
        fares=[(p["minor"],r) for r in rows for p in r.get("fares",[])
               if not p.get("unavailableAtCheck") and p["seat"]!="无座"]
        if fares:
            add(min(fares,key=lambda item:item[0])[1])
        for i in range(5):
            add(rows[round((len(rows)-1)*i/4)])
    shown=[]
    for row in sorted(chosen,key=lambda r:r["departure"]):
        prices=[dict(seat=p["seat"],yuan=p["minor"]/100,
                     **({"unavailableAtCheck":True} if p.get("unavailableAtCheck") else {}))
                for p in row.get("fares",[])[:3]]
        output={k:v for k,v in row.items() if k!="fares"}
        if prices:
            output["samplePrices"]=prices
        shown.append(output)
    return dict(board,trains=shown,matching=len(rows),status="matched" if rows else "empty",
                checkedAt=board["checked"],validUntil=board["checked"]+180,
                hint="北京时间，部分直达车次与席别参考票价（元），核实实际车站和余票。不可当作购票、库存或末班保证。")
