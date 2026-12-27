#!/bin/bash
# Manual health and rollback check. Read-only. No client credentials are needed.
set -euo pipefail
test "$EUID" = 0
test -f /opt/along-travel/current/travel/service.py
deploy=$(dirname "$(realpath -e "${BASH_SOURCE[0]}")")
preflight() {
    runuser -u along-travel -- /usr/bin/python3 -I -B - "$@" < "$deploy/preflight.py"
}
prefix=${1:-https://140.83.39.23}
[[ "$prefix" =~ ^https://[A-Za-z0-9.-]+$ ]]
if [ "$#" -gt 0 ]; then shift; fi
nginx -t
date -u
readlink -e /opt/along-travel/current /opt/along-travel/data
preflight package /opt/along-travel/current /opt/along-travel/data
if [ "$#" -gt 0 ]; then
    # The operator explicitly names expected providers or endpoints. No
    # handshake here: invoking a reader can itself consume an upstream call.
    preflight providers /opt/along-travel/current "$@"
    for requested in "$@"; do
        case "${requested%%.*}" in
            rail|notes) systemctl is-active --quiet "along-${requested%%.*}.socket" ;;
        esac
    done
fi
for role in api planner executor
do
    name=along-travel@$role
    echo "$name"
    systemctl is-active --quiet "$name"
    systemctl show -p ActiveState -p MemoryCurrent -p NRestarts "$name"
done
probe() {
    local label="$1" url="$2" expected="$3" code
    code=$(curl --max-time 10 --silent --output /dev/null -w '%{http_code}' "$url") ||
        { echo "$label unavailable" >&2; return 1; }
    echo "$code $label"
    test "$code" = "$expected"
}
probe local-health "http://127.0.0.1:18783/v1/health" 200
probe public-health "$prefix/along-travel/v1/health" 200
probe update-feed "$prefix/along-releases/stable.json" 200
for path in along-travel/v1/plans along-ai/v1/models along-ai/v1/tasks
do
    probe "${path##*/}-auth" "$prefix/$path" 401
done
runuser -u along-travel -- /usr/bin/python3 -I -B - <<'PY'
import shutil
import sqlite3
import time
from contextlib import closing
from pathlib import Path

base = Path("/var/lib/along-travel")
dbfile = base / "travel.sqlite3"
now = int(time.time())
warnings = []
with closing(sqlite3.connect(dbfile.as_uri()+"?mode=ro", uri=True, timeout=6)) as db:
    db.execute("PRAGMA query_only=ON")
    db.execute("BEGIN")
    tables = {r[0] for r in db.execute("SELECT name FROM sqlite_master WHERE type='table'")}
    for table in ("plans", "turns", "albums", "art_calls"):
        if table not in tables and table in ("albums", "art_calls"):
            continue
        counts = dict(db.execute("SELECT state,count(*) FROM "+table+" GROUP BY state"))
        print(table, counts)
    missing = {"planner", "executor"}
    for role, age in db.execute("SELECT role,?-stamp FROM beats", (now,)):
        if role not in missing:
            continue
        missing.remove(role)
        print("heartbeat_seconds", role, age)
        if age >= 45 or age < -5:
            warnings.append("heartbeat "+role)
    if missing:
        warnings.append("missing_heartbeat")
    print("last_day", dict(db.execute("SELECT state,count(*) FROM plans WHERE updated>=? GROUP BY state", (now-86400,))))
    # Observe a slow plan without starting a new model request or resetting a lease.
    for metric, query in {
        "oldest_queued_seconds":"SELECT ?-min(created) FROM plans WHERE state='queued'",
        "oldest_activity_seconds":"SELECT ?-min(updated) FROM plans WHERE state='running'",
        "expired_leases":"SELECT count(*) FROM plans WHERE lease IS NOT NULL AND expires<?",
    }.items():
        value=db.execute(query, (now,)).fetchone()[0]
        print(metric, value or 0)
        if metric=="expired_leases" and value:
            warnings.append(metric)
    done_auth = db.execute("""SELECT count(*) FROM plans WHERE state IN
        ('completed','failed','unknown','cancelled','partial') AND auth IS NOT NULL""").fetchone()[0]
    if "albums" in tables:
        done_auth += db.execute("""SELECT count(*) FROM albums WHERE state IN
            ('done','failed','cancelled') AND auth IS NOT NULL""").fetchone()[0]
    if "art_calls" in tables:
        stale = db.execute("SELECT count(*) FROM art_calls WHERE state='sent' AND started<?",
                           (now - 900,)).fetchone()[0]
        if stale:
            warnings.append("image_receipt_pending")
    if done_auth:
        warnings.append("credentials_pending_cleanup")
    free=shutil.disk_usage(base).free
    print("free_bytes",free,"db_bytes",dbfile.stat().st_size)
    if free <= 2*1024**3 or dbfile.stat().st_size >= 4*1024**3:
        warnings.append("storage")
if warnings:
    print("Review", ", ".join(warnings))
    raise SystemExit(1)
PY
echo 'All health checks passed'
