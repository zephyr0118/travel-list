"""Date-scoped evidence checks. No scraped text or personal request is cached."""
from __future__ import annotations

from datetime import datetime, date, timedelta, timezone
import json
import re
import time
from urllib.parse import urlsplit
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from .common import OSM_DATE, coords, key, locality, readonly, reference
from .guides import NOTICES, OPERATORS, REVIEWED
from .places import canonical
from .regions import local_pack, timezone_hint
from .supplements import JAPAN

_WEEK = ("Mo", "Tu", "We", "Th", "Fr", "Sa", "Su")
_DAY = re.compile(r"\d{4}-\d\d-\d\d")
_TOPICS = {"hours", "opening", "opening_hours", "reservation", "ticket", "fee", "closure", "access",
           "ferry", "schedule", "营业", "营业时间", "开放", "开放时间", "预约", "门票", "临时闭馆", "班次", "交通"}
_IMMEDIATE = {"closure", "schedule", "ferry", "临时闭馆", "班次", "交通"}


def service_zone(db, p):
    city = locality(p["city"])
    if city in {"新山", "johorbahru"}:
        return "Asia/Kuala_Lumpur"
    zone = timezone_hint(coords(p))
    if zone:
        return zone
    if city in JAPAN:
        return "Asia/Tokyo"
    if city in ("香港", "澳门"):
        return "Asia/Hong_Kong" if city == "香港" else "Asia/Macau"
    zones = db.execute("select distinct tz from town where name=? limit 2", (city,)).fetchall()
    if len(zones) == 1 and zones[0][0] in {"Asia/Shanghai", "Asia/Taipei", "Asia/Macau", "Asia/Hong_Kong"}:
        return zones[0][0]
    return "Asia/Shanghai"


def local_time(tz, now):
    try:
        return datetime.fromtimestamp(now, ZoneInfo(tz))
    except ZoneInfoNotFoundError:
        if tz in {"Europe/Madrid", "Europe/Paris"}:
            # No invented UTC offset around daylight saving transitions.
            raise
        # Modern visits in this catalogue's East Asian time zones.
        return datetime.fromtimestamp(now, timezone(timedelta(hours=9 if tz in {"Asia/Tokyo", "Asia/Seoul"} else 8)))


def _in_day(spec, weekday):
    if spec in ("PH", "SH"):
        return False
    for term in spec.split(","):
        ends = term.split("-")
        left, right = _WEEK.index(ends[0]), _WEEK.index(ends[-1])
        if (weekday-left) % 7 <= (right-left) % 7:
            return True
    return False


def regular_hours(value, requested):
    """Ordinary-week display only. No holiday guessing or overnight imputation."""
    matches, exceptional = [], False
    for clause in value.split("; "):
        if " " in clause:
            days, slots = clause.split(" ", 1)
            if days in {"PH", "SH"}:
                exceptional = True
                continue
            if not _in_day(days, requested.weekday()):
                continue
        else:
            slots = clause
        if slots in {"off", "closed", "24/7"}:
            matches.append(slots)
        else:
            for span in slots.split(","):
                start, end = span.split("-")
                if start >= end:
                    return {}
            matches.append(slots)
    if len(matches) != 1:
        return {}
    return {"ordinaryWeekday": matches[0], "holidayException": exceptional}


def _support(p, evidence, visit, local, hostnames):
    supported, ttl = [], []
    if not hostnames or not isinstance(evidence, list):
        return supported, ttl
    for item in evidence[:16]:
        if not isinstance(item, dict) or item.get("tentative") is not False:
            continue
        source = item.get("url")
        if not isinstance(source, str) or len(source) > 1024 or re.search(r"[\s\\\x00-\x1f]", source):
            continue
        try:
            parsed = urlsplit(source)
            if parsed.scheme != "https" or parsed.netloc.casefold() not in hostnames or parsed.fragment:
                continue
        except ValueError:
            continue
        topic = item.get("topic")
        if not isinstance(topic, str) or topic not in _TOPICS:
            continue
        # Evidence is supplied by trusted server search, never by a model alone.
        # Return indices, not untrusted text or query parameters.
        if item.get("applicableDate") != visit.isoformat():
            continue
        checked = item.get("checked")
        if not isinstance(checked, str) or not _DAY.fullmatch(checked):
            continue
        try:
            verified = date.fromisoformat(checked)
        except ValueError:
            continue
        title, fact = item.get("title"), item.get("fact")
        if not isinstance(title, str) or not isinstance(fact, str) or len(title)+len(fact) > 1400 or not fact.strip():
            continue
        identity = key(p["name"])
        if identity not in key(title+fact):
            continue
        if verified > local.date() or verified < local.date()-timedelta(days=7):
            continue
        lead = (visit-local.date()).days
        if lead < 0:
            continue
        seconds = 7200 if topic in _IMMEDIATE or lead <= 2 else 86400 if lead <= 7 else 604800
        stamp = item.get("checkedAt")
        if stamp is not None:
            if type(stamp) is not int or not 0 < stamp <= local.timestamp():
                continue
            instant = datetime.fromtimestamp(stamp, local.tzinfo)
            if instant.date() != verified:
                continue
        else:
            if seconds < 86400:
                continue
            # With a day-only stamp, assume the oldest possible observation.
            instant = datetime.combine(verified, datetime.min.time(), tzinfo=local.tzinfo)
        limit = instant + timedelta(seconds=seconds)
        if limit <= local:
            continue
        supported.append({"topic": topic, "checked": checked, "hostname": parsed.netloc.casefold()})
        ttl.append(int(limit.timestamp()))
    return supported, ttl


def facts(db, root, supplied, visit_date, *, evidence=None, now=None):
    p = canonical(db, supplied)
    stamp = int(time.time() if now is None else now)
    if not p:
        return {"status": "missing", "recheck": True, "checkedAt": stamp, "reason": "地点未确认，不能套用其他地点的公告"}
    tz = service_zone(db, p)
    try:
        today = local_time(tz, stamp)
    except ZoneInfoNotFoundError:
        return {"status": "unverified", "recheck": True, "timezone": tz, "checkedAt": stamp,
                "reason": "缺少到访地时区数据，营业与预约日期待核实"}
    valid = isinstance(visit_date, str) and bool(_DAY.fullmatch(visit_date))
    try:
        selected = date.fromisoformat(visit_date) if valid else None
    except ValueError:
        selected = None
    operator, guide, booking = OPERATORS.get(p["id"], ("", "", ""))
    hosts = {urlsplit(u).hostname for u in (guide, booking) if u}
    source, url = reference(p["id"])
    result = dict(status="unverified", recheck=True, checkedAt=stamp,
                  applicableDate=selected.isoformat() if selected else None, timezone=tz,
                  source=source, sourceUrl=url,
                  priority="high" if selected and 0 <= (selected-today.date()).days <= 7 else "normal",
                  reason="尚未核实到访日期的营业、节假日或临时安排，请以运营方公告为准")
    if operator:
        result.update(operator=operator, guideUrl=guide, guideReviewed=REVIEWED, operatorHosts=sorted(hosts))
        if booking:
            result["bookingUrl"] = booking
    regional = local_pack(root, coords(p))
    if (regional / "services.json").is_file():
        with readonly(regional / "services.sqlite") as data:
            row = data.execute("select fields from service where id=?", (p["id"],)).fetchone()
            if row:
                info = json.loads(row["fields"])
                if selected and info.get("openingHours"):
                    info.update(regular_hours(info["openingHours"], selected))
                result.update(regular=info, snapshotAt=OSM_DATE, status="provisional",
                              reason="只有地图记录的常规信息，节假日、预约和临时变更需另查")
    if selected:
        notices = [dict(n) for n in NOTICES.get(p["id"], ())
                   if n["validFrom"] <= selected.isoformat() <= n["validThrough"]]
        if notices:
            result.update(notices=notices, priority="high")
        support, ttl = _support(p, evidence, selected, today, hosts)
        if support:
            result.update(status="verified", recheck=False, verifiedTopics=support,
                          expiresAt=min(ttl), reason="仅列出的主题在指定日期有运营方来源，其他安排仍需核实")
    else:
        result.update(reason="缺少有效的到访日期，仅提供常规资料和官方入口")
    return result

