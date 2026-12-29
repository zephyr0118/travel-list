"""Build one safe itinerary snapshot from a completed guide and its projection.

Only the Atlas adapter can supply coordinates, geometry or licensed media. In
particular, even a well-formed model reply cannot create a navigation point.
"""
import json
import math
import re
from copy import deepcopy
from datetime import date, datetime, timedelta, timezone
from urllib.parse import urlsplit
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from .gateway import public_link
from .input import INJECTION, NAME, PRIVATE
from .store import fingerprint

KINDS = {"SIGHTSEEING", "FOOD", "HOTEL", "TRANSIT", "TRANSPORT", "SHOPPING", "ACTIVITY", "FREE_TIME",
         "BUFFER", "NOTE"}
TYPES = {"景点": "SIGHTSEEING", "RESTAURANT": "FOOD", "MEAL": "FOOD", "餐饮": "FOOD", "住宿": "HOTEL",
         "交通": "TRANSIT", "ATTRACTION": "SIGHTSEEING", "TRAIN": "TRANSPORT", "FLIGHT": "TRANSPORT"}
SHORT = ("subtype", "address", "entryName", "exitName", "boarding", "dropoff", "arrivalCity", "service", "entranceNote", "priceNote",
         "bookingNote", "openingHoursRaw")
CLOCKS = ("startTime", "lastEntry", "closingTime")
MINUTES = ("durationMinutes", "approach", "extraMinutes", "gate")
UNSAFE = re.compile(r"(?i)(?:javascript|file|data|content|intent|https?|tel|sms):|[\x00-\x08]|"
                    r"\bBearer\s+[\w-]{10,}|@@(?:ALONG|PLAN|PATCH)|function_call|tool_calls")
URLS = re.compile(r"https?://[^\s<>）】\]\"'，。、；\u4e00-\u9fff]+", re.I)
FENCE = re.compile(r"(?im)^\s*(?:@@ALONG|@@PLAN|"+chr(96)*3+r"json)\s*")
REFERENCE = re.compile(r"[\ue200-\ue2ff](?:cite|navlist|entity|image_group)?[^\n\ue201]{0,240}\ue201|"
                       r"【\d+†[^】]{0,120}】")
STABLE_FIELDS = ("title", "startTime", "durationMinutes", "type", "city", "timezoneId", "arrivalTimezoneId",
                 "dateShift", "service", "gate", "approach", "lastEntry", "closingTime", "extraMinutes")


def clean(value, limit=360):
    if not isinstance(value, str):
        return ""
    v = REFERENCE.sub("", value)
    v = re.sub(r"\[([^\]]{1,250})\]\(https?://[^\s)]*\)", r"\1", v)
    v = URLS.sub("", v)
    v = re.sub(r"[\x00-\x08\x0b-\x1f\x7f\ud800-\udfff]", "", v).strip()
    if PRIVATE.search(v) or INJECTION.search(v) or UNSAFE.search(v):
        return ""
    return v[:limit]


def readable(text):
    if not isinstance(text, str) or text.strip().startswith(("{", "[{")):
        return ""
    parts = []
    for line in FENCE.split(text, maxsplit=1)[0].splitlines():
        if line.strip().startswith(chr(96)*3):
            # Public transit, walking diagrams and packing lists are often
            # fenced as text. Suppress the fence without losing the next days.
            continue
        if line.strip().startswith(("{", "[{", '"days"', '"items"')):
            break
        parts.append(clean(line, 3600))
    return re.sub(r"\n{3,}", "\n\n", "\n".join(parts)).strip()[:158000]


def parse_reply(text):
    """A fenced object or a plain object can follow unrestricted, citable prose."""
    pieces = FENCE.split(text, maxsplit=1)
    guide, raw = (pieces[0], pieces[1]) if len(pieces) > 1 else ("", text)
    raw = raw.strip()
    if not raw.startswith("{") and "{" in raw:
        at = raw.index("{")
        guide = guide or raw[:at]
        raw = raw[at:]
    parsed = None
    for attempt in (raw, re.sub(r",\s*([}\]])", r"\1", REFERENCE.sub("", raw))):
        try:
            parsed, _ = json.JSONDecoder().raw_decode(attempt)
            break
        except (ValueError, RecursionError):
            pass
    if not isinstance(parsed, dict):
        return readable(guide or text), None, ""
    if "guide" in parsed:
        guide = guide or parsed["guide"]
    plan = parsed.get("plan", parsed)
    return readable(guide), plan if isinstance(plan, dict) else None, clean(parsed.get("correction"))


def zoned(value):
    if isinstance(value, str) and len(value) <= 64 and (value == "UTC" or "/" in value):
        try:
            ZoneInfo(value)
            return value
        except (ZoneInfoNotFoundError, ValueError):
            pass
    return None


def iso(value):
    try:
        if isinstance(value, str) and len(value) == 10:
            return date.fromisoformat(value).isoformat()
    except ValueError:
        pass


def clock(value):
    match = re.fullmatch(r"(\d{1,2})[:：](\d{2})(?::00)?", str(value or "").strip(), re.ASCII)
    if match and int(match[1]) < 24 and int(match[2]) < 60:
        return match[1].zfill(2) + ":" + match[2]


def number(value, low, high):
    if isinstance(value, str) and re.fullmatch(r"-?\d{1,8}", value):
        value = int(value)
    return value if type(value) is int and low <= value <= high else None


def currency(value):
    return value if isinstance(value, str) and re.fullmatch(r"[A-Z]{3}", value) else None


def visit_steps(raw):
    """Small, text-only on-site suggestions. They cannot generate pins, walking
    times, citations, reservations or additional stops in the day schedule.

    Reject the whole sequence on a malformed middle step. Joining the sides of
    a missing transfer can be more misleading than having no sequence at all.
    """
    if not isinstance(raw, list) or not 2 <= len(raw) <= 8:
        return None
    result = []
    for step in raw:
        if not isinstance(step, list) or len(step) != 2:
            return None
        pair = []
        for s, limit in zip(step, (48, 120)):
            if (not isinstance(s, str) or not s.strip() or len(s) > limit or
                    clean(s, limit) != s.strip() or re.search(
                        r"[\r\n\t\x7f-\x9f\u202a-\u202e\u2066-\u2069]|\d{1,2}[:：]\d{2}|"
                        r"-?\d{1,3}\.\d{4,}\s*[,，/ ]\s*-?\d{1,3}\.\d{4,}", s)):
                return None
            pair.append(s.strip())
        if pair[0] == pair[1] or (result and pair[0] == result[-1][0]):
            return None
        result.append(pair)
    return result


def keep_visit_steps(row, prior, town, old_town):
    """A compact timing correction omits long text. Preserve only suggestions
    from the same visit with the same gates and stay. Never copy a location."""
    if (prior and "visitSteps" not in row and prior.get("visitSteps")
            and row["type"] in ("SIGHTSEEING", "ACTIVITY")
            and (prior.get("city") or old_town) == (row.get("city") or town)
            and all(prior.get(k) == row.get(k) for k in (
                "title", "type", "address", "entryName", "exitName", "durationMinutes", "notes"))):
        steps = visit_steps(prior["visitSteps"])
        if steps:
            row["visitSteps"] = steps


def item(raw, day, position):
    title = clean(raw.get("title") or raw.get("name"), 180)
    if not title:
        return None
    kind = str(raw.get("type", "SIGHTSEEING")).upper()
    kind = TYPES.get(kind, kind)
    r = {"title": title, "type": kind if kind in KINDS else "ACTIVITY"}
    uid = raw.get("id")
    r["id"] = uid if isinstance(uid, str) and NAME.fullmatch(uid) else (
        "s_" + fingerprint([day, position, title])[:20])
    for k in (*SHORT, "city", "notes"):
        s = clean(raw.get(k), 3000 if k == "notes" else 40 if k == "city" else 348)
        if s:
            r[k] = s
    for k in CLOCKS:
        if clock(raw.get(k)):
            r[k] = clock(raw[k])
    for k in (*MINUTES, "dateShift"):
        n = number(raw.get(k), -2 if k == "dateShift" else 0, 3 if k == "dateShift" else 1440)
        if n is not None:
            r[k] = n
    for k in ("timezoneId", "arrivalTimezoneId"):
        if zoned(raw.get(k)) and (k == "timezoneId" or r["type"] in ("TRANSIT", "TRANSPORT")):
            r[k] = raw[k]
    if currency(raw.get("currency")):
        r["currency"] = raw["currency"]
    if raw.get("approachMode") in ("walk", "drive", "bike", "transit", "taxi"):
        r["approachMode"] = raw["approachMode"]
    if kind in ("SIGHTSEEING", "ACTIVITY"):
        steps = visit_steps(raw.get("visitSteps"))
        if steps:
            r["visitSteps"] = steps
    return r


def day_map(plan):
    result = {}
    for d in (plan or {}).get("days") or []:
        if isinstance(d, dict) and type(d.get("dayIndex")) is int:
            result[d["dayIndex"]] = d
    return result


_RESERVATION = re.compile(r"已(?:预约|预订|订票|预定|出票|付款|购票|购入|买票|购买)|"
                          r"(?:预约|预订|订票|购票|出票|付款)成功|不可更改")


def has_commitment(row):
    # Conservative edit protection, never a purchase confirmation.
    note = row.get("bookingNote")
    return bool(row.get("locked") or row.get("purchased") or row.get("fixedDeparture")
                or row.get("fixedLevel") == "HARD"
                or isinstance(note, str) and _RESERVATION.search("".join(note.split())))


def protect(plan, base, messages, changes, protect_hotels=True):
    """Untrusted edits cannot delete or modify a protected row or move its day."""
    if not base:
        return
    old = day_map(base)
    anchors = {}
    incoming = day_map(plan)
    for idx, d in old.items():
        for pos, row in enumerate(d.get("items", [])):
            if (has_commitment(row)
                    or row.get("status") in ("DONE", "COMPLETED", "CHECKED_IN")
                    or row.get("actualCostMinor") is not None or protect_hotels and row.get("type") == "HOTEL"):
                anchors[row["id"]] = (idx, pos, row)
    for idx, d in incoming.items():
        d["items"] = [r for r in d["items"] if r["id"] not in anchors or anchors[r["id"]][0] == idx]
    for uid, (idx, pos, row) in anchors.items():
        if idx not in incoming:
            messages.append(f"第{idx}天的锁定安排不能移除")
            continue
        items = incoming[idx]["items"]
        target = next((p for p, r in enumerate(items) if r["id"] == uid), None)
        if target is None:
            target = next((p for p, r in enumerate(items) if r["title"] == row["title"]
                           and r["id"] not in anchors), None)
        safe = item(row, idx, pos)
        if not safe:
            messages.append(f"第{idx}天锁点需要确认")
            continue
        # A row also inherits a date, timezone and city. A revision changing
        # those defaults would otherwise move a locked train without touching
        # a single ticket field.
        prior, edited = old[idx], incoming[idx]
        original_date = iso(prior.get("date"))
        if original_date and edited.get("date") != original_date:
            edited["date"] = original_date
            changes.append(f"第{idx}天保留锁定安排的原日期")
        original_zone = zoned(prior.get("timezoneId")) or zoned(base.get("timezone")) or "Asia/Shanghai"
        if not safe.get("timezoneId") and original_zone != (edited.get("timezoneId") or plan["timezone"]):
            safe["timezoneId"] = original_zone
            changes.append(f"第{idx}天保留{row['title']}的原时区")
        city = clean(prior.get("city"), 40)
        if city and city != edited.get("city") and not safe.get("city"):
            safe["city"] = city
        safe["locked"] = True
        if row.get("purchased") is True:
            safe.update(purchased=True, fixedLevel="HARD")
        if row.get("fixedDeparture") is True:
            safe["fixedDeparture"] = True
        if target is None:
            items.insert(min(pos, len(items)), safe)
            changes.append(f"第{idx}天保留锁定的{row['title']}")
        else:
            if any(items[target].get(k) != safe.get(k) for k in STABLE_FIELDS):
                changes.append(f"第{idx}天已还原{row['title']}的锁定信息")
            items[target] = safe
    for idx, d in incoming.items():
        original = {i["id"]: i for i in old.get(idx, {}).get("items", []) if i.get("id")}
        for r in d["items"]:
            before = original.pop(r["id"], None)
            keep_visit_steps(r, before, d.get("city"), old.get(idx, {}).get("city"))
            if not before:
                changes.append(f"第{idx}天新增{r['title']}")
            elif r["title"] != before["title"] or r.get("startTime") != before.get("startTime"):
                changes.append(f"第{idx}天 {before['title']} {before.get('startTime','')} → "
                               f"{r['title']} {r.get('startTime','')}".strip())
        changes.extend(f"第{idx}天移出{r['title']}" for r in original.values())


def pool_moves(base, schedule, requested):
    """Only pass on explicitly deferred, unlocked stops for the user to review.

    An omitted station is not evidence of a removal request. Never identify an
    old stop from a matching title, and never demote a cross-day reschedule.
    """
    if not base or not isinstance(requested, list) or not schedule.get("days"):
        return []
    ids = {key for key in requested if isinstance(key, str) and NAME.fullmatch(key)}
    if not ids:
        return []
    live = readings(schedule)
    ids.difference_update(row["id"] for row in live)
    names = {row["title"] for row in live}
    changed = {day["dayIndex"] for day in schedule["days"] if day.get("items")}
    return [row["id"] for day in base["days"] if day["dayIndex"] in changed
            for row in day["items"] if row.get("id") in ids and row.get("title") not in names
            and row.get("type") not in ("HOTEL", "TRANSPORT", "TRANSIT")
            and not (has_commitment(row) or row.get("actualCostMinor") is not None
                     or row.get("status") not in (None, "PLANNED"))]


def project(raw, base=None, *, protect_hotels=True, check_times=True):
    """Normalize the allow-list, preserving stable ids for ordinary revisions."""
    raw = raw if isinstance(raw, dict) else {}
    base = base or {}
    plan = {
        "tripName": clean(raw.get("tripName"), 180) or clean(base.get("tripName"), 180) or "旅行手记",
        "currency": currency(raw.get("currency")) or currency(base.get("currency")) or "CNY",
        "timezone": zoned(raw.get("timezone")) or zoned(base.get("timezone")) or "Asia/Shanghai",
        "days": []
    }
    start = iso(base.get("startDate")) or iso(raw.get("startDate"))
    if start:
        plan["startDate"] = start
    if clean(raw.get("preferences")):
        plan["preferences"] = clean(raw["preferences"])
    issues, changes, ds = [], [], day_map(base)
    days = raw.get("days")
    if not isinstance(days, list) or not days:
        return plan, ["需要非空日程"], changes
    if len(days) > 366:
        return plan, ["天数超出日历范围"], changes
    updated = set()
    for pos, d in enumerate(days):
        if not isinstance(d, dict):
            issues.append(f"第{pos+1}天格式错误")
            continue
        idx = number(d.get("dayIndex", pos+1), 1, 366)
        if not idx or idx in updated:
            issues.append(f"第{pos+1}天序号重复或无效")
            continue
        updated.add(idx)
        ds[idx] = d
    if not ds:
        return plan, issues or ["没有日程"], changes
    original = day_map(base)
    for idx in range(1, max(ds)+1):
        d = ds.get(idx, {})
        day = {"dayIndex": idx, "items": []}
        city = clean(d.get("city") or original.get(idx, {}).get("city"), 40)
        if city:
            day["city"] = city
        if zoned(d.get("timezoneId")):
            day["timezoneId"] = d["timezoneId"]
        actual = (date.fromisoformat(start) + timedelta(days=idx-1)).isoformat() if start else iso(d.get("date"))
        if actual:
            day["date"] = actual
        items = d.get("items", [])
        if not isinstance(items, list) or len(items) > 256:
            items = []
        old = original.get(idx, {}).get("items", [])
        for n, entry in enumerate(items):
            if not isinstance(entry, dict):
                issues.append(f"第{idx}天第{n+1}站格式错误")
                continue
            if entry.get("alternative") is True:
                continue
            r = item(entry, idx, n)
            if not r:
                issues.append(f"第{idx}天第{n+1}站缺少名称")
                continue
            hits = [v for v in old if v.get("title") == r["title"] and v.get("id")]
            if not entry.get("id") and len(hits) == 1:
                r["id"] = hits[0]["id"]
            if entry.get("startTime") and "startTime" not in r:
                issues.append(f"第{idx}天{r['title']}时刻无效")
            if entry.get("durationMinutes") is not None and "durationMinutes" not in r:
                issues.append(f"第{idx}天{r['title']}停留时长无效")
            if entry.get("timezoneId") and "timezoneId" not in r:
                issues.append(f"第{idx}天{r['title']}时区无效")
            day["items"].append(r)
        plan["days"].append(day)
    protect(plan, base, issues, changes, protect_hotels)
    if check_times:
        issues.extend(inspect(plan))
    return plan, list(dict.fromkeys(issues)), list(dict.fromkeys(changes))


def local_start(day, row, fallback):
    zone = ZoneInfo(row.get("timezoneId") or day.get("timezoneId") or fallback)
    at_day = date.fromisoformat(day.get("date") or "2024-02-01")
    h, m = map(int, row["startTime"].split(":"))
    return datetime.combine(at_day + timedelta(days=row.get("dateShift", 0)), datetime.min.time(), zone).replace(
        hour=h, minute=m)


def connection(plan, day, previous, current, route):
    """A road ETA is not a reservation. Annotate tight changes without moving booked times."""
    label = {"walk": "步行", "bike": "骑行", "drive": "驾车", "transit": "公交地铁", "taxi": "打车"}.get(route.get("mode"))
    duration = route.get("durationMinutes")
    if route.get("status") != "routed" or not label or type(duration) is not int or duration < 1:
        return {}
    street = any((route.get(k) or {}).get("precision") == "street_frontage"
                 for k in ("fromPoint", "toPoint"))
    note = "仅算到临街侧，进出景点另留时间" if street else ""
    extra = {"advice": note} if note else {}
    if not (previous.get("startTime") and previous.get("durationMinutes") is not None and current.get("startTime")):
        return extra
    a = local_start(day, previous, plan["timezone"])
    b = local_start(day, current, plan["timezone"])
    if not day.get("date") and a.tzinfo != b.tzinfo:
        return extra
    # Elapsed time already includes any flight/train and crossing midnight.
    # The approach estimate describes the same trip as the road, never add both.
    arrival_zone = ZoneInfo(previous.get("arrivalTimezoneId") or a.tzinfo.key)
    end = a.astimezone(timezone.utc) + timedelta(minutes=previous["durationMinutes"])
    gap = int((b.astimezone(timezone.utc) - end).total_seconds() // 60)
    reserve = current.get("gate", 0) + current.get("extraMinutes", 0)
    short = max(duration, current.get("approach", 0)) + reserve - gap
    if short <= 0:
        return extra
    depart = (end - timedelta(minutes=short)).astimezone(arrival_zone)
    info = f"{label}约 {duration} 分钟"
    if reserve:
        info += f"，另需预留 {reserve} 分钟"
    if has_commitment(previous) or previous["type"] in ("TRANSIT", "TRANSPORT") or short >= previous["durationMinutes"]:
        action = "保留上站时间，调整接驳或后续安排"
    else:
        action = f"如可提前离开，建议 {depart:%H:%M} 前出发"
    return {"gapMinutes": gap, "shortByMinutes": short,
            "advice": "。".join(filter(None, [f"{info}，按现有间隔还差约 {short} 分钟", action, note]))}


def inspect(plan):
    faults = []
    seen = set()
    prior, previous = None, None
    for day in plan["days"]:
        idx = day["dayIndex"]
        if not day["items"]:
            faults.append(f"第{idx}天缺少安排")
        if not day.get("date"):
            prior, previous = None, None
        unique = set()
        for r in day["items"]:
            label = f"第{idx}天{r['title']}"
            zone = ZoneInfo(r.get("timezoneId") or day.get("timezoneId") or plan["timezone"])
            key = r["title"], r.get("startTime"), zone.key, r.get("dateShift", 0)
            if r["id"] in seen or key in unique:
                faults.append(f"{label}站点或编号重复")
            seen.add(r["id"])
            unique.add(key)
            if r.get("arrivalTimezoneId") and not (r.get("durationMinutes") and r.get("startTime")):
                faults.append(f"{label}跨区交通缺少出发时刻或实际历时")
            if not r.get("startTime"):
                if not r.get("locked") and r["type"] not in ("NOTE", "HOTEL", "FREE_TIME"):
                    faults.append(f"{label}需标明建议时间")
                continue
            h, m = map(int, r["startTime"].split(":"))
            dt = local_start(day, r, plan["timezone"])
            tick = dt.astimezone(timezone.utc)
            if dt != tick.astimezone(zone) or dt.utcoffset() != dt.replace(fold=1).utcoffset():
                faults.append(f"{label}时刻跨夏令时跳转，请选择明确时刻")
            duration = r.get("durationMinutes", 0)
            if not duration and r.get("type") in ("SIGHTSEEING", "FOOD", "TRANSPORT", "TRANSIT", "ACTIVITY") and not r.get("locked"):
                faults.append(f"{label}需有可用的停留或经过时间")
            if prior is not None:
                allowance = int((tick-prior).total_seconds()//60)
                cost = sum(r.get(k, 0) for k in ("approach", "extraMinutes", "gate"))
                if allowance < cost:
                    faults.append(f"{label}距上站{previous}结束留出{allowance}分钟，缺{cost-allowance}分钟")
            if r.get("lastEntry") and r["startTime"] > r["lastEntry"]:
                faults.append(f"{label}超过末次入场")
            if r.get("closingTime"):
                hh, mm = map(int, r["closingTime"].split(":"))
                closing = hh*60 + mm
                if closing <= 5*60 and h >= 18:
                    closing += 1440
                if h*60+m+duration > closing:
                    faults.append(f"{label}离开晚于闭馆")
            prior = tick + timedelta(minutes=duration)
            previous = r["title"]
    return faults


def source_list(citations, notes):
    seen = set()
    for c in citations:
        url = c["url"]
        if public_link(url) and url not in seen:
            seen.add(url)
            source = {"title": clean(c.get("title"), 180) or urlsplit(url).hostname, "url": url, "type": "web"}
            if type(c.get("checkedAt")) is int and c["checkedAt"] > 0:
                source["checkedAt"] = c["checkedAt"]
                source["topic"] = clean(c.get("topic"), 100) or "行程参考"
            yield source
    for n, note in enumerate(notes, 1):
        if note["url"] and note["url"] not in seen:
            seen.add(note["url"])
            label = "分享资料" if note["text"] else "仅链接，未读到正文"
            yield {"title": f"笔记 {n} · {clean(note['title'], 120) or label}", "url": note["url"], "type": "note"}


def bind_sources(plan, citations, prose, checked):
    """Only attach an exact returned URL next to a sentence naming this place.

    A matching title or a web search count alone cannot verify a fact.
    """
    observed = {c["url"]: c for c in citations if c.get("type") == "web"}
    if not observed:
        return
    for line in prose.split("@@ALONG", 1)[0].splitlines():
        refs = [url for url in observed if url in line]
        if not refs:
            continue
        fact = clean(line, 600).strip("| #*>")
        hits = [r for d in plan["days"] for r in d["items"] if len(r["title"]) >= 2 and r["title"] in fact]
        if len(hits) != 1:
            continue
        row = hits[0]
        for url in refs:
            dest = row.setdefault("sources", [])
            if url not in (c["url"] for c in dest) and len(dest) < 8:
                dest.append(dict(observed[url], fact=fact, checked=checked, topic=observed[url].get("topic", "行程参考"), tentative=True))


def readings(plan):
    return [r for d in plan.get("days", []) for r in d["items"]]


def from_days(plan):
    lines = [plan["tripName"]]
    for d in plan["days"]:
        lines.append(f"\n第{d['dayIndex']}天  " + d.get("city", ""))
        lines.extend("  ".join([r.get("startTime", ""), r["title"], r.get("notes", "")]).strip() for r in d["items"])
    return "\n".join(lines)

