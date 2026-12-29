"""Conservative locks for an explicitly selected transport ticket.

Treat an image as untrusted input. Match exact public endpoints, service, date
and elapsed time before locking a row. A sample or a timetable is never
sufficient to mark a ticket as paid, even if it contains a paid badge.
"""
from datetime import date, timezone, timedelta
import json
import re
from zoneinfo import ZoneInfo

from atlas.common import key
from . import plan
from .localities import public

SELECT = re.compile(r"截图|票面|订单|行程单|登机牌|票据|附件|图片|票上的|照片")
KEEP = re.compile(r"保留|照着|锁[住定]|固定|不要改|已购|买好|订好|已出票|按.{0,10}(?:截图|票面|行程单|登机牌)")
PAID = re.compile(r"(?:我|我们|已经|已|自己|本人)(?:已经|已)?(?:买好|购[买入]|订好|订了|出票|已购|买了)|已购")
IGNORE = re.compile(r"不(?:再|要|必|用|按|需要).{0,6}(?:锁定|保留|截图|原票|票面)|(?:已经|已|要)?退票|取消(?:这|该|原).{0,6}票|只[作做]参考")
PUBLIC_CODE = {"flight": re.compile(r"(?:[A-Z][A-Z0-9]|[0-9][A-Z])[0-9]{1,4}[A-Z]?"),
               "rail": re.compile(r"[A-Z]?[0-9]{1,5}")}
TEST = re.compile(r"示例|演练|样例|测试|样张|假设|参考图|非真实|未购|还没买|没有买|非本人|模拟")


UNCONFIRMED = re.compile(
    r"(?:尚未|并未|还没|假如|假设|如果|要是|并非|不|未|没|没有|否认|取消|不是|是否|有无|"
    r"若|如|示例|样例|样票|比如|举例|假定)(?:[，,:：\s]*(?:我(?:们)?|您|你(?:们)?|本人|已经|还|真的|实际))?[，,:：\s]*$")
# "车票已购吗" asks about the purchase. "已购的票还能改吗" asks about
# a different action, so the already confirmed constraint must survive.
QUESTION = re.compile(r"^(?:了|的)?(?:出发|发车|开车|起飞|离港)?(?:的)?(?:返程|回程)?"
                      r"(?:车票|动车票?|高铁票?|火车票?|机票|船票|票)?(?:了|成功)?(?:吗|么|没有[?？])"
                      r"|^[^\n。，,！？?]{0,22}(?:[，,]\s*(?:现|但|目前|现在)?)?已(?:经)?(?:退票|取消|作废)")


def asserted(text, start, end):
    """Only the passenger can confirm a purchase. A condition is not an assertion."""
    return not (UNCONFIRMED.search(text[max(0, start-20):start]) or QUESTION.search(text[end:end+32]))


def confirms_payment(text):
    return any(asserted(text, hit.start(), hit.end()) for hit in PAID.finditer(text))


def endpoint(label, kind):
    if not public(label, 65):
        return ""
    name = key(label)
    if kind == "flight":
        return name.replace("国际机场", "机场").replace("航站楼", "")
    return name.removesuffix("站")


def load(question, excerpt):
    if not (SELECT.search(question) and KEEP.search(question)) or IGNORE.search(question):
        return []
    found = []
    for s in excerpt.splitlines():
        if not s.startswith("@@TICKET ") or len(s) > 950:
            continue
        try:
            row = json.loads(s[9:].strip())
            if not isinstance(row, dict):
                continue
            kind, hour, day = row["kind"], row["time"], row["date"]
            a, b = row["from"], row["to"]
            flight = row["service"].upper().replace(" ", "")
            if (not PUBLIC_CODE[kind].fullmatch(flight) or not plan.clock(hour) or
                not plan.clock(row["end"]) or date.fromisoformat(day).isoformat() != day or
                not endpoint(a, kind) or not endpoint(b, kind) or endpoint(a, kind) == endpoint(b, kind)):
                continue
            item = dict(kind=kind, date=day, boarding=a, dropoff=b, time=plan.clock(hour),
                        end=plan.clock(row["end"]), service=flight,
                        purchased=bool(confirms_payment(question) and row.get("status")=="paid" and
                                       not TEST.search(question+"\n"+excerpt)))
            ed = row.get("endDate")
            if ed:
                if not -1 <= (date.fromisoformat(ed)-date.fromisoformat(day)).days <= 3:
                    continue
                item["endDate"] = ed
            for name in ("zone", "endZone"):
                if plan.zoned(row.get(name)):
                    item[name] = row[name]
            if item not in found:
                found.append(item)
        except (TypeError, KeyError, ValueError, RecursionError, AttributeError):
            continue
    return found[:8]


def matches(trip, day, row, ticket):
    if row["type"] != "TRANSPORT" or row.get("startTime") != ticket["time"] or not day.get("date"):
        return False
    kind = ticket["kind"]
    if row.get("subtype") and row["subtype"].lower() != kind:
        return False
    label = row.get("service", "").strip().replace(" ", "").upper()
    # Accept a descriptive suffix (e.g. a carrier name). A competing
    # number in the same title still needs correction.
    numbers = re.findall(r"(?<![A-Z0-9])(?:[A-Z0-9]{2}|[A-Z])?[0-9]{1,5}[A-Z]?(?![A-Z0-9])", label)
    if numbers and numbers != [ticket["service"]]:
        return False
    for k in ("boarding", "dropoff"):
        actual = row.get(k, row["title"] if k == "boarding" else "")
        if endpoint(actual, kind) != endpoint(ticket[k], kind):
            return False
    start = plan.local_start(day, row, trip["timezone"])
    arrival = row.get("arrivalTimezoneId") or start.tzinfo.key
    if ticket.get("zone", start.tzinfo.key) != start.tzinfo.key or ticket.get("endZone", arrival) != arrival:
        return False
    if not row.get("durationMinutes") or start.date().isoformat() != ticket["date"]:
        return False
    end = (start.astimezone(timezone.utc) + timedelta(minutes=row["durationMinutes"])).astimezone(ZoneInfo(arrival))
    return (end.strftime("%H:%M")==ticket["end"] and
            ("endDate" not in ticket or end.date().isoformat()==ticket["endDate"]))


def protect(data, tickets):
    issues = []
    for ticket in tickets:
        candidates = [row for day in data["days"] for row in day["items"] if matches(data, day, row, ticket)]
        if len(candidates) != 1:
            issues.append(f"保留单独的票面 TRANSPORT，按票核对日期、时区、两端及实际分钟数 "
                          f"{ticket['date']} {ticket['time']} {ticket['boarding']} {ticket['service']} 至 "
                          f"{ticket['dropoff']} {ticket.get('endDate','')} {ticket['end']}，勿增删票面信息。")
            continue
        row = candidates[0]
        row.update(locked=True, fixedLevel="HARD", fixedDeparture=True,
                   service=ticket["service"], subtype=ticket["kind"], timeSource="selected_ticket")
        if ticket["purchased"]:
            row["purchased"] = True
    return issues
