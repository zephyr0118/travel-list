"""Accounting for a whole plan. Restoring an older itinerary does not reverse its charges."""
from decimal import Decimal, InvalidOperation
import re


def confirmed_charge(value):
    """Accept an explicit settlement only, never infer a price from a model id."""
    if not isinstance(value, dict) or value.get("estimated") is not None and value["estimated"] is not False:
        return None
    amount, currency = value.get("amount"), value.get("currency")
    if not isinstance(currency, str) or not re.fullmatch(r"[A-Z]{3}", currency):
        return None
    if type(amount) not in (int, float, str) or len(str(amount)) > 22:
        return None
    if not re.fullmatch(r"[0-9]{1,12}(?:\.[0-9]{1,8})?", str(amount)):
        return None
    try:
        return {"amount": format(Decimal(str(amount)), "f"), "currency": currency}
    except InvalidOperation:
        return None


def total_charge(attempts):
    charges = [confirmed_charge(row.get("charge")) for row in attempts]
    if not charges or not all(charges) or len({entry["currency"] for entry in charges}) != 1:
        return None
    amount = sum(Decimal(entry["amount"]) for entry in charges)
    return confirmed_charge({"currency": charges[0]["currency"], "amount": format(amount, "f")})


def snapshot(store, db, pid):
    """Read one consistent state, including in-transaction cancellations."""
    ledger = []
    unknown = 0
    for meter, state in db.execute("SELECT meter,state FROM turns WHERE plan=? ORDER BY rowid", (pid,)):
        if not meter:
            # A pre-upgrade request may have lost its terminal event.
            unknown += state == "unknown"
            continue
        last = store.open(meter)
        ledger.extend(last.pop("previous", []))
        if last["state"] == "running":
            last["state"] = state
        ledger.append(last)
    tools = {r[0]: r[1] for r in db.execute(
        "SELECT op,count(*) FROM tools WHERE plan=? GROUP BY op", (pid,))}
    usage = {k: sum(v.get(k) or 0 for v in ledger) for k in ("input", "output", "total", "cached", "reasoning",
                                                            "searches")}
    sent = [v for v in ledger if v["sent"] and v.get("error") != "gateway_429"]
    usage["unknown"] = unknown + sum(v.get("total") is None for v in sent)
    usage["rounds"] = len(sent)
    usage["attempts"] = len(ledger)
    usage["uncachedInput"] = (None if unknown or any(v.get("cached") is None or v.get("input") is None for v in sent)
                              else max(0, usage["input"]-usage["cached"]))
    return {**usage, "tools": tools, "calls": ledger, "charge": None if unknown else total_charge(sent)}


def totals(store, pid):
    with store.db() as db:
        return snapshot(store, db, pid)
