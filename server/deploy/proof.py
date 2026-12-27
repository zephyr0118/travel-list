"""Private operations proof for one synthetic rehearsal, run from a read-only systemd unit.

Provide a matching plan receipt through stdin. No text, login state or tool payload
is exported. The command requires local operator access to the service credential.
"""
from collections import Counter
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import sqlite3
import sys

from travel.store import Store, fingerprint
from travel.plan import readings, inspect


def proof(store, receipt):
    pid = receipt["id"]
    if not re.fullmatch(r"pln_[0-9a-f]{32}", pid):
        raise ValueError("invalid receipt")
    db = sqlite3.connect(store.path.resolve().as_uri() + "?mode=ro", uri=True)
    db.row_factory = sqlite3.Row
    try:
        db.execute("PRAGMA query_only=ON")
        db.execute("BEGIN")
        row = db.execute("SELECT state,version,meta,stage,updated,created,result,digest,auth IS NULL AS cleared "
                         "FROM plans WHERE id=?", (pid,)).fetchone()
        if not row or store.open(row["meta"])["sessionId"] != receipt["sessionId"]:
            raise ValueError("no match")
        events = db.execute("SELECT ts,seq,kind FROM events WHERE plan=? ORDER BY seq", (pid,)).fetchall()
        turns = db.execute("SELECT state,updated,meter FROM turns WHERE plan=? ORDER BY created", (pid,)).fetchall()
        tools = db.execute("SELECT op,count(*) AS n,min(ts),max(ts),count(DISTINCT sig) FROM tools "
                           "WHERE plan=? AND answer IS NOT NULL GROUP BY op", (pid,)).fetchall()
        record = dict(at=datetime.now(timezone.utc).isoformat(), suffix=pid[-8:],
                      state=row["state"], version=row["version"], stage=row["stage"],
                      accepted=row["created"], updated=row["updated"], credentialsCleared=bool(row["cleared"]),
                      events=dict(Counter(x["kind"] for x in events)), lastSeq=events[-1]["seq"],
                      turns=[dict(state=t["state"], at=t["updated"], **{
                          k: store.open(t["meter"], {}).get(k) for k in ("model", "total", "searches")})
                          for t in turns],
                      tools={op: dict(count=n, first=a, last=b, unique=u) for op, n, a, b, u in tools})
        res = store.open(row["result"])
        if res:
            plan = res["plan"]
            stops = readings(plan)
            record["result"] = dict(
                digest=row["digest"], checksumValid=row["digest"] == res["digest"] == fingerprint(plan),
                resultVersion=res["version"], complete=res["complete"], length=len(res.get("guide", "")),
                days=len(plan["days"]), stations=len(stops), validationErrors=len(inspect(plan)),
                points=sum(bool(s.get("point")) for s in stops),
                paths=sum(s.get("route", {}).get("status") == "routed" for s in stops),
                internal=sum(bool(s.get("inside", {}).get("nodes")) for s in stops),
                photos=sum(len(s.get("photos", [])) for s in stops), sources=len(res.get("sources", [])),
                bodyHash=hashlib.sha256(res.get("guide", "").encode()).hexdigest())
        return record
    finally:
        db.close()


if __name__ == "__main__":
    key = (Path(os.environ["CREDENTIALS_DIRECTORY"]) / "seal").read_bytes().strip()
    print(json.dumps(proof(Store("/var/lib/along-travel", key), json.load(sys.stdin))))

