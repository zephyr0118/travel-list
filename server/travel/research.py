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
    for name, fresh in ctx["batch"].get("progress", {}).items():
        repeats[name] = 0 if fresh else repeats.get(name, 0) + 1
    return paused_groups(ctx)
