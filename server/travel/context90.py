"""Lossless model views of completed tool receipts. Never modify the job ledger."""
import json

from .store import encode


def _trains(board):
    rows = board.get("trains")
    if (board.get("status") != "matched" or not isinstance(rows, list) or len(rows) < 3
            or not all(isinstance(row, dict) and row for row in rows)):
        return board
    # No implicit nulls for missing prices. Preserve mixed / legacy row shapes.
    fields = list(rows[0])
    if not all(row.keys() == rows[0].keys() for row in rows):
        return board
    return dict(board, trains=dict(fields=fields, rows=[[row[k] for k in fields] for row in rows]))


def _routes(call, receipt, seen):
    args = json.loads(call["arguments"])
    if not (isinstance(args, dict) and set(args) == set(receipt) == {"legs"}
            and isinstance(args["legs"], list) and isinstance(receipt["legs"], list)
            and 1 <= len(args["legs"]) == len(receipt["legs"]) <= 5
            and all(isinstance(x, dict) for x in args["legs"] + receipt["legs"])):
        return receipt
    rows, additions = [], {}
    for index, (query, result) in enumerate(zip(args["legs"], receipt["legs"]), 1):
        row = result
        if result.get("status") == "routed" and "sameAs" not in result:
            key = encode([query, result], canonical=True)
            if key in seen:
                owner, leg = seen[key]
                link = dict(status="routed", sameAs=owner, leg=leg, note=f"与该次第{leg}段的参数和结果相同")
                if len(encode(link)) < len(encode(result)):
                    row = link
            else:
                additions[key] = call["call_id"], index
        rows.append(row)
    # Only reference prior calls. Dates, direction, time basis, actual gates,
    # evidence and expiry are all part of the identity, even in mixed batches.
    seen.update(additions)
    if len(rows) > 1 and all(r.get("status") == "routed" and "sameAs" not in r for r in rows):
        common = {k: rows[0][k] for k in ("mode", "source", "durationEstimated", "timeBasis", "evidence", "hint")
                  if k in rows[0] and all(k in r and encode(r[k]) == encode(rows[0][k]) for r in rows[1:])}
        if common:
            return dict(allLegs=common, legs=[{k: v for k, v in r.items() if k not in common} for r in rows])
    return dict(legs=rows)


def history(items):
    """A checkpoint replay has the same prefix regardless of later results."""
    seen = {}
    # A hidden call and its paired output must be removed together. Otherwise
    # a later call could point at a result the model is not permitted to see.
    def hidden(item):
        return (item.get("type") in ("reasoning", "web_search_call")
                or item.get("phase") not in (None, "final_answer")
                or item.get("channel") not in (None, "final"))

    skipped = {v["call_id"] for v in items if v.get("call_id") and hidden(v)}
    for n, item in enumerate(items):
        # Defense in depth for older checkpoints. Never propagate raw web
        # actions, commentary or reasoning even if recorded before filtering.
        if hidden(item) or item.get("call_id") in skipped:
            continue
        if n and item.get("type") == "function_call_output":
            call = items[n-1]
            if (call.get("type") == "function_call" and call.get("call_id")
                    and call["call_id"] == item.get("call_id") and call.get("name") in ("rail", "route")):
                try:
                    receipt = json.loads(item["output"])
                    if isinstance(receipt, dict):
                        view = _trains(receipt) if call["name"] == "rail" else _routes(call, receipt, seen)
                        shorter = encode(view)
                        if len(shorter) < len(item["output"].encode()):
                            item = dict(item, output=shorter.decode())
                except (KeyError, TypeError, ValueError, RecursionError):
                    # Unknown legacy format. No speculative interpretation.
                    pass
        yield item
