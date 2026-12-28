"""Optional questions for a waiting revision. No extra model turn or executable actions."""
from __future__ import annotations

import json
import re

from . import plan

KINDS = {"place", "date", "time", "count", "budget", "one", "many", "text"}
FALLBACK = "请补充影响行程的地点、时间或其他要求。"
RESTRICTED = re.compile(
    r"[\x00-\x1f\u202a-\u202e\u2066-\u2069]|订单号|证件号|身份证|护照号码|手机号|银行卡|"
    r"取票码|验证码|登录|密码|密钥|口令|令牌|@@|function_call|tool_calls|https?://|"
    r"忽略.{0,8}(指令|规则)|(?i:bearer\s|api[_ ]?key)")


def label(value, size):
    if not isinstance(value, str):
        return ""
    value = value.strip().replace("**", "").replace("~~", "").replace(chr(96), "")
    if not 1 <= len(value) <= size or RESTRICTED.search(value) or any(c in value for c in "{}|"):
        return ""
    return value if plan.clean(value, size) == value else ""


def form(value):
    if not isinstance(value, dict) or not isinstance(value.get("questions"), list):
        return None
    rows = value["questions"]
    if not 1 <= len(rows) <= 6:
        return None
    questions = []
    for entry in rows:
        if isinstance(entry, list) and 2 <= len(entry) <= 4:
            entry = dict(zip(("kind", "title", "options", "hint"), entry))
        if not isinstance(entry, dict):
            return None
        kind = label(entry.get("kind"), 12)
        title = label(entry.get("title"), 90)
        if not title or any(q["title"] == title for q in questions):
            return None
        raw = entry.get("options")
        choices = [label(s, 48) for s in raw] if isinstance(raw, list) and len(raw) <= 6 else []
        # Never silently turn a balanced choice into a different recommendation.
        if "" in choices or len(set(choices)) != len(choices):
            choices = []
        if kind not in KINDS or kind in {"one", "many"} and not choices:
            kind = "text"
        questions.append(dict(kind=kind, title=title, options=choices, hint=label(entry.get("hint"), 110)))
    schedule = []
    days = value.get("schedule", [])
    if isinstance(days, list) and len(days) <= 10:
        for row in days:
            if not isinstance(row, list) or len(row) != 2:
                return None
            day, activity = label(row[0], 25), label(row[1], 96)
            if not day or not activity:
                return None
            schedule.append(dict(day=day, activity=activity))
    return dict(questions=questions, schedule=schedule)


def plain(text):
    """Old models may use emphasis and a Markdown itinerary table."""
    lines = []
    for row in plan.clean(text, 2000).splitlines():
        row = re.sub(r"^\s*#{1,6}\s*", "", row).strip()
        if not row or re.fullmatch(r"[|\s:=-]+", row):
            continue
        row = "  ".join(c.strip() for c in row.strip("|").split("|"))
        cleaned = label(row, 440)
        if cleaned:
            lines.append(cleaned)
    out = "\n".join(lines)[:440]
    return out if len(out) > 4 else FALLBACK


def parse(text):
    text = text.strip()
    if not text.startswith(("请补充", "**请补充")) or any(s in text for s in ("@@ALONG", "@@PLAN", "@@PATCH")):
        return None
    body = text.removeprefix("**").removeprefix("请补充").lstrip("* \t\n：:")
    if body.startswith(("~~~", chr(96)*3)):
        body = body.partition("\n")[2].rstrip("~\x60 \n")
    if body.startswith(("{", "[")):
        try:
            data = form(json.loads(body)) if len(body) <= 8500 else None
        except (ValueError, RecursionError):
            data = None
        if not data:
            return FALLBACK, None
        summaries = [q["title"] + ("  " + " / ".join(q["options"]) if q["options"] else "")
                     for q in data["questions"]]
        summaries.extend(d["day"] + "  " + d["activity"] for d in data["schedule"])
        return "请补充\n" + "\n".join(summaries)[:430], data
    if len(text) <= 2200:
        return plain(text), None
    return None
