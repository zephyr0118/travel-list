"""Keep short public source notes across independent Responses calls."""
import json
from .gateway import public_source
from .store import encode


def with_refs(spec):
    params = spec["parameters"]
    refs = {"type": "array", "items": {
        "type": "object", "properties": {"url": {"type": "string"}, "fact": {"type": "string"}},
        "additionalProperties": False, "required": ["url", "fact"]}}
    return {**spec, "parameters": {
        **params, "properties": {**params["properties"], "refs": refs},
        "required": [*params["required"], "refs"]}}


def unpack(reply, *, search):
    """Remove source notes before validating, caching or forwarding tool arguments.

    An action.sources entry is not by itself a citation or proof of its content.
    Retain only a model's explicit short note with an exact, same-turn public
    source. Never replay queries, internal reasoning items or raw page data.
    """
    from .advisories import safe_excerpt
    allowed = {v["url"] for key in ("citations", "checked") for r in reply.get(key, ())
               if (v := public_source(r))} if search else set()
    findings, calls, count = {}, [], 0
    for call in reply["calls"]:
        raw = call.get("arguments")
        if not isinstance(raw, str) or not search or len(raw) > 12000:
            calls.append(call)
            continue
        try:
            args = json.loads(raw)
        except (ValueError, RecursionError):
            calls.append(call)
            continue
        if not isinstance(args, dict) or "refs" not in args:
            calls.append(call)
            continue
        refs = args.pop("refs")
        try:
            arguments = encode(args).decode()
        except (ValueError, RecursionError):
            arguments = "{}"
        calls.append(dict(call, arguments=arguments))
        if not isinstance(refs, list):
            continue
        for r in refs[:6]:
            page = public_source(r)
            if not page or len(page["url"]) > 430 or page["url"] not in allowed:
                continue
            fact = r.get("fact")
            if not isinstance(fact, str) or len(fact) > 160 or "://" in fact:
                continue
            fact = safe_excerpt(fact, 160)
            if not fact or count >= 6:
                continue
            notes = findings.setdefault(page["url"], [])
            if fact not in notes:
                notes.append(fact)
                count += 1
    return calls, {url: "。".join(notes) for url, notes in findings.items()}


def compact_return(history, call, result):
    """Shorten only byte-identical data still present in the model input.

    Do not reuse a quote across dates, departure times or a change in status.
    This compacts the prompt only. The full answer stays in the tool ledger.
    """
    full = encode(result).decode()
    if len(full) < 240 or result.get("status") not in ("routed", "matched"):
        return full
    for index in range(len(history)-1, 0, -1):
        output, earlier = history[index], history[index-1]
        if (output.get("type") == "function_call_output" and output.get("output") == full
                and earlier.get("type") == "function_call" and earlier.get("call_id") == output.get("call_id")
                and earlier.get("name") == call.get("name") and earlier.get("arguments") == call.get("arguments")):
            return encode({"status": result["status"], "sameAs": earlier["call_id"],
                           "note": "参数与完整结果均相同，沿用上次数据。"}).decode()
    return full


def group(name):
    return "map" if name in ("place", "inside", "route") else name


def paused_groups(ctx):
    groups = ctx.get("repeats")
    if groups is None:
        # A 7.x worker may have checkpointed a run with only map tools.
        return {"map"} if ctx.get("stalled", 0) >= 2 else set()
    return {name for name, count in groups.items() if count >= 2}


def record_batch(ctx):
    """Do not withdraw unrelated capabilities after repeated empty results."""
    repeats = ctx.setdefault("repeats", {})
    stale = ctx.setdefault("staleFacts", {})
    for name, fresh in ctx["batch"].get("progress", {}).items():
        # Do not remove an entire capability because two different towns lack a result.
        first = any(k not in stale for k in ctx["batch"].get("topics", {}).get(name, []))
        repeats[name] = 0 if fresh else 1 if first else repeats.get(name, 0) + 1
    for key, gained in ctx["batch"].get("gains", {}).items():
        stale[key] = 0 if gained else min(2, stale.get(key, 0) + 1)
    return paused_groups(ctx)


def route_set(spec):
    """The model groups independent edges. The provider never gets an n×n matrix."""
    params = dict(type="object", required=["legs"], additionalProperties=False,
                  properties={"legs": dict(type="array", items=spec["parameters"], minItems=1, maxItems=5)})
    return dict(spec, parameters=params, description=(
        "把能独立决定的去程、返程、接驳合为 legs（1–5 段，顺序返回，按段计费）。"
        "每条边只选最合适的一种，已有可用结果不重查。"+spec["description"]))


def expand_routes(batch, calls, allowed):
    """One restartable work item per leg, one function_call_output per real model call."""
    from .store import fingerprint
    expanded = []
    for call in calls:
        if allowed and call.get("name") == "route":
            try:
                raw = json.loads(call["arguments"])
            except (ValueError, TypeError, RecursionError, KeyError):
                raw = None
            if (isinstance(raw, dict) and set(raw) == {"legs"} and
                    isinstance(raw["legs"], list) and 1 <= len(raw["legs"]) <= 5):
                parent = call["call_id"]
                queued = []
                for n, item in enumerate(raw["legs"]):
                    # "legs" from an untrusted model cannot inject another operation.
                    child_id = "edge_" + fingerprint([parent, n])
                    try:
                        arguments = encode(item).decode()
                    except (ValueError, RecursionError):
                        arguments = "{}"
                    queued.append(dict(call, arguments=arguments, call_id=child_id, parent=parent))
                batch.setdefault("routeSets", {})[parent] = dict(call=call, results=[], count=len(queued))
                expanded.extend(queued)
                continue
        expanded.append(call)
    batch["total"] = len(expanded)
    return expanded


def append_answer(ctx, call, result):
    history = ctx.setdefault("history", [])
    if "parent" in call:
        series = ctx["batch"]["routeSets"][call["parent"]]
        series["results"].append(result)
        if len(series["results"]) < series["count"]:
            return
        call = series["call"]
        result = {"legs": series["results"]}
        del ctx["batch"]["routeSets"][call["call_id"]]
    output = compact_return(history, call, result)
    history.extend([call, dict(type="function_call_output", call_id=call["call_id"], output=output)])


def gap_key(op, args):
    """Fold spelling noise, never collapse terminals, directions or departure windows."""
    import re
    import unicodedata
    from .store import fingerprint
    def normalized(v):
        if not isinstance(v, str):
            return v
        return re.sub(r"[\s（）()·]+", "", unicodedata.normalize("NFKC", v).casefold())
    fields = {k: normalized(v) for k, v in args.items()}
    if op == "route" and fields.get("mode") in ("walk", "bike"):
        fields.pop("departure", None)
    return fingerprint([op, fields])


def progress(ctx, group, gap, answer, novel):
    """Do not let a successful rail lookup repeatedly subsidise a missing map point."""
    changes = ctx["batch"].setdefault("gains", {})
    ctx["batch"].setdefault("topics", {}).setdefault(group, []).append(gap)
    # A first miss, an echoed argument or a new request id are not new evidence.
    useful = (answer.get("status") in ("matched", "routed") or
              any(answer.get(k) for k in ("candidates", "nodes", "documents", "guideSteps")))
    gained = bool(novel and useful)
    changes[gap] = changes.get(gap, False) or gained
    return gained


def exhausted(ctx, gap):
    return ctx.get("staleFacts", {}).get(gap, 0) >= 2


def _rail_finding(answer):
    """Show a sampled train, never a sale, last service or an accepted plan."""
    from datetime import datetime, timedelta
    from .localities import public
    rows = answer.get("trains")
    if not isinstance(rows, list) or answer.get("zone") != "Asia/Shanghai":
        return None
    for row in rows:
        if not isinstance(row, dict):
            continue
        origin, destination, minutes = (row.get(k) for k in ("origin", "destination", "minutes"))
        if not (public(origin, 18) and public(destination, 18) and origin != destination
                and type(minutes) is int and 0 < minutes < 4800):
            continue
        try:
            departure = datetime.fromisoformat(row["departure"])
            arrival = datetime.fromisoformat(row["arrival"])
            if (departure.tzinfo or arrival.tzinfo or departure.isoformat(timespec="minutes") != row["departure"]
                    or arrival.isoformat(timespec="minutes") != row["arrival"]
                    or arrival - departure != timedelta(minutes=minutes)):
                continue
        except (KeyError, TypeError, ValueError):
            continue
        return (f"铁路候选 · {departure.month}月{departure.day}日 {departure:%H:%M} "
                f"{origin}至{destination}，车程 {minutes} 分钟，余票待核")
    return None


def finding(op, answer):
    """A short, verified event for the encrypted timeline. No model trace or query text."""
    from .localities import public
    status = answer.get("status")
    if op == "inside" and status == "routed":
        from atlas.walk import NAMES
        nodes, distance = answer.get("nodes"), answer.get("distanceM")
        if (isinstance(nodes, list) and len(nodes) >= 2 and type(distance) is int and distance > 0
                and all(public(n, 24) for n in nodes)):
            # Generic map labels are not named gates, particularly on loops.
            if nodes[0] != nodes[-1] and nodes[0] not in NAMES and nodes[-1] not in NAMES:
                return f"园内步行候选 · {nodes[0]}到{nodes[-1]}，沿线约 {distance} 米"
            name = next((n for n in nodes if n not in NAMES), None)
            if name:
                return f"园内步行候选 · 沿线有{name}，所查路段约 {distance} 米"
    if op == "route" and status == "routed":
        origin, destination = answer.get("origin"), answer.get("destination")
        minutes = answer.get("durationMinutes")
        mode = {"walk": "步行", "transit": "公共交通", "drive": "驾车", "bike": "骑行",
                "taxi": "打车（不含等车）"}.get(answer.get("mode"))
        if (mode and type(minutes) is int and 0 < minutes < 1440 and
                public(origin, 24) and public(destination, 24)):
            return f"候选接驳 · {origin}到{destination}，{mode}约 {minutes} 分钟"
    if status == "matched":
        if op == "place":
            label = (answer.get("point") or {}).get("name")
            if public(label, 30):
                return f"已定位 {label}"
        if op == "rail":
            return _rail_finding(answer)
        if op == "notice":
            from .advisories import SIGNALS
            topic, docs = answer.get("subject"), answer.get("documents")
            if isinstance(topic, str) and topic in SIGNALS and isinstance(docs, list):
                urls = {page["url"] for d in docs if (page := public_source(d))
                        and d.get("reviewed") is True and d.get("excerpt")}
                if urls:
                    return f"已取得 {len(urls)} 份{topic}资料，适用日期待核"
        return {"air_options": "已找到候选航班，正在比较两端接驳",
                "weather": "已拿到逐日预报，正在核对户外安排",
                "read_note": "已读取这次选定的笔记"}.get(op)
    return None
