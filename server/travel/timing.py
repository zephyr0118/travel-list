"""Bounded, reversible timing repair for a generated draft.

Keep the received plan untouched until the whole proposal passes. A change
which requires a new transport observation or user tradeoff is not a clock
repair. Leave it to the original scoped planner and its evidence checks.
"""
from copy import deepcopy
from datetime import timedelta, timezone
import re

from . import itinerary, plan


_FIXED = re.compile(r"已预约|已订票|已付款|已预订|必须|不可更改|持票|末班|日出|日落|潮汐|取行李|寄存|安检|退房|排队|补给|午休|厕所")
_ACTIVITY = {"ACTIVITY", "SIGHTSEEING", "SHOPPING", "FOOD"}
_TIMED = {"transit", "drive", "taxi"}
_STROLL = re.compile(r"散步|漫步|边走边看|沿.{1,16}步行")
_STAY = re.compile(r"休息|取票|拍照|排队|楼梯|登山|入场|检票|徒步|过河|集合|寄存|[0-9]+\s*分钟")


def movable(row):
    return (row["type"] in _ACTIVITY and not any(row.get(k) for k in
            ("locked", "fixedDeparture", "purchased", "mustGo", "service", "arrivalTimezoneId",
             "actualCompletedAt", "arrivedAt", "bufferLocked", "travelWindow", "inside"))
            and row.get("actualCostMinor") is None and row.get("status") in (None, "PLANNED")
            and row.get("priority") != "MUST_GO" and row.get("fixedLevel") in (None, "FLEXIBLE")
            and not _FIXED.search(row["title"]+" "+(row.get("bookingNote") or ""))
            and not itinerary.TIME.search(row.get("notes") or "")
            and bool(row.get("startTime")) and bool(row.get("durationMinutes")))


def flexible(row, onward=None):
    if not movable(row):
        return 0
    stay = row["durationMinutes"]
    road = row.get("route") or {}
    words = row.get("notes") or ""
    # In an explicitly described walk-through, time on both sides is
    # already booked on the pedestrian network. Keep an on-site pause.
    if (row["type"]=="ACTIVITY" and 10<=stay<=30 and not row.get("bookingNote") and
            _STROLL.search(words) and not _STAY.search(words) and
            all(r.get("mode")=="walk" and r.get("status")=="routed" and
                r.get("durationSeconds",0)>0 for r in (road, onward or {}))):
        pause = max(5, stay//2, row.get("minDurationMinutes") or 0)
        return max(0, min(stay-pause, onward["durationSeconds"]//60))
    floor = max(30 if row["type"]=="FOOD" else 15,
                row.get("minDurationMinutes") or max(30, (stay*2+2)//3))
    return max(0, stay-floor)


def _gap(data, day, prev, item):
    left = plan.local_start(day,prev,data["timezone"]).astimezone(timezone.utc)
    right = plan.local_start(day,item,data["timezone"]).astimezone(timezone.utc)
    return int((right-left).total_seconds()//60) - prev["durationMinutes"]


def _try_day(data, day):
    rows = day["items"]
    for i,(prev,item) in enumerate(zip(rows,rows[1:]),1):
        route = item.get("route") or {}
        if not prev.get("startTime") or not item.get("startTime") or prev.get("durationMinutes") is None:
            if route.get("shortByMinutes"):
                return False
            continue
        if route.get("status")!="routed" or not route.get("durationMinutes"):
            continue
        gap = _gap(data,day,prev,item)
        minutes = max(item.get("approach",0),route["durationMinutes"],(route.get("durationSeconds",0)+59)//60)
        short = minutes+item.get("extraMinutes",0)+item.get("gate",0)-gap
        if short<=0:
            continue
        if short>90:
            return False
        following = rows[i+1].get("route") if i+1<len(rows) else None
        # A constrained next departure cannot be justified by yesterday's
        # timetable or by treating an unavailable connection as zero.
        movable_end = (i+1==len(rows) or
                       following and following.get("status")=="routed" and following.get("mode") in ("walk","bike"))
        remaining = short
        if movable(item):
            start = plan.local_start(day,item,data["timezone"])
            after = (start.astimezone(timezone.utc)+timedelta(minutes=short)).astimezone(start.tzinfo)
            if (after.date()==start.date() and after.utcoffset()==start.utcoffset() and
                    (not item.get("lastEntry") or after.strftime("%H:%M")<=item["lastEntry"])):
                stay = item["durationMinutes"]
                cut = 0 if movable_end else short
                if item.get("closingTime"):
                    close_h, close_m = map(int,item["closingTime"].split(":"))
                    close = close_h*60+close_m+(1440 if close_h<=5 and start.hour>=18 else 0)
                    cut = max(cut,after.hour*60+after.minute+stay-close)
                if cut<=flexible(item,following):
                    item["startTime"]=after.strftime("%H:%M")
                    item["durationMinutes"]-=cut
                    remaining = 0
        if remaining:
            if route.get("mode") in _TIMED or flexible(prev,route)<remaining:
                return False
            prev["durationMinutes"]-=remaining
    return True


def propose(data):
    """Return the complete validated copy and exact deltas, or no proposal."""
    problems=itinerary.timing_problems(data)
    if not problems:
        return None
    days={p["dayIndex"] for p in problems}
    changed=deepcopy(data)
    notes=[]
    for source,day in zip(data["days"],changed["days"]):
        if day["dayIndex"] not in days:
            continue
        if not _try_day(changed,day):
            return None
        rows=day["items"]
        for i,(old,row) in enumerate(zip(source["items"],rows)):
            actions=[]
            if old.get("startTime")!=row.get("startTime"):
                actions.append(f"{old['startTime']} 调至 {row['startTime']}")
            if old.get("durationMinutes")!=row.get("durationMinutes"):
                actions.append(f"停留缩短 {old['durationMinutes']-row['durationMinutes']} 分钟")
            if actions:
                notes.append(f"第{day['dayIndex']}天 · {row['title']} "+ "，".join(actions))
            if not i:
                continue
            prev=rows[i-1]
            prior=source["items"][i-1]
            moved = (prior.get("startTime"),prior.get("durationMinutes"))!=(prev.get("startTime"),prev.get("durationMinutes"))
            if not moved and row.get("startTime")==old.get("startTime"):
                continue
            r=row.get("route") or {}
            if r.get("status")!="routed" or not r.get("durationMinutes"):
                return None
            before=itinerary.depart(data,source,prior)
            after=itinerary.depart(changed,day,prev)
            if r.get("mode") in _TIMED and (before!=after or (before is None and moved)):
                return None
            for k in ("shortByMinutes","gapMinutes","advice","latestDeparture","latestDepartureAt",
                      "withoutSafetyAt","arrivalAt","departureAt","nightCheck","deadline"):
                r.pop(k,None)
            itinerary.identify(changed,day,prev,row,r["mode"],r)
            r.update(plan.connection(changed,day,prev,row,r))
    if not notes or plan.inspect(changed) or itinerary.timing_problems(changed):
        return None
    return changed,notes
