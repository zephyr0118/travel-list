#!/bin/bash
# Activate one staged version. No public routing changes here.
set -Eeuo pipefail
umask 077
[ "$EUID" = 0 ] || exit 2
[ "$#" = 1 ] && [[ $1 =~ ^[a-z0-9][a-z0-9.-]{1,50}$ ]] || exit 2
deploy=$(dirname "$(realpath -e "${BASH_SOURCE[0]}")")
preflight() {
    runuser -u along-travel -- /usr/bin/python3 -I -B - "$@" < "$deploy/preflight.py"
}
root=/opt/along-travel
version=$1
dest=$root/versions/$version
geo=$root/indices/$version
state=/var/lib/along-travel/travel.sqlite3
test -f "$dest/travel/service.py"
test -f "$dest/along-travel@.service"
test -f "$geo/catalogue.sqlite"
test ! -L "$dest"
test ! -L "$geo"
cd "$root"
exec 9>/run/lock/along-travel-deploy
flock -n 9
preflight package "$dest" "$geo"
backup=/var/backups/along-travel/"$(date -u +%Y%m%dT%H%M%SZ)-$version"
mkdir "$backup"
units=(along-travel@api.service along-travel@planner.service along-travel@executor.service)
rollback=0
legacy_previous=0
started=0
if [ -L current ]; then
    test -f "$state"
    for feature in quota album preflight; do
        if [ ! -f "current/travel/$feature.py" ] && [ -f "$dest/travel/$feature.py" ]; then
            legacy_previous=1
        elif [ -f "current/travel/$feature.py" ] && [ ! -f "$dest/travel/$feature.py" ]; then
            rollback=1
        fi
    done
    if [ "$rollback" = 1 ]; then preflight rollback "$state"; fi
    readlink -e current > "$backup/previous"
    readlink -e data > "$backup/previous-index"
    cp -p /etc/systemd/system/along-travel@.service "$backup/"
elif [ -e current ] || [ -e data ]; then
    echo 'Unmanaged installation'
    exit 3
fi
change() {
    ln -s "$1" "$2-$$"
    mv -Tf "$2-$$" "$2"
}
restore() {
    trap - ERR
    systemctl stop "${units[@]}" || :
    if [ -f "$backup/previous" ]; then
        if [ "$started" = 1 ] && [ "$legacy_previous" = 1 ] &&
                ! preflight rollback "$state"; then
            # A new worker or API could already have checkpointed new work.
            # Preserve the current DB and consumer, never replace accepted jobs.
            systemctl start "${units[@]}" || :
            echo 'Activation failed. Legacy rollback deferred to protect queued plans.' >&2
            exit 5
        fi
        change "$(cat "$backup/previous")" current
        change "$(cat "$backup/previous-index")" data
        install -m 0644 "$backup/along-travel@.service" /etc/systemd/system/
        systemctl daemon-reload
        systemctl start "${units[@]}"
    fi
    echo 'Activation failed. Check the backup directory.' >&2
    exit 4
}
trap restore ERR
if [ -L current ]; then
    # Give the outbox time to finish active model requests. Status, commands,
    # and the short local planning steps remain available during that drain.
    systemctl stop along-travel@executor.service
    systemctl stop along-travel@api.service along-travel@planner.service
    # Close the race with new work accepted while the executor was draining.
    if [ "$rollback" = 1 ]; then preflight rollback "$state"; fi
fi
if [ -f "$state" ]; then
    /usr/bin/python3 -I -B - "$backup" <<'PY'
import sqlite3,sys
with sqlite3.connect("file:/var/lib/along-travel/travel.sqlite3?mode=ro",uri=True) as source:
    with sqlite3.connect(sys.argv[1]+"/travel.sqlite3") as target:
        source.backup(target)
        if target.execute("PRAGMA quick_check").fetchall() != [("ok",)]:
            raise SystemExit("Invalid database backup")
PY
fi
if [ -f current/travel/service.py ] && grep -q 'inline-images' current/travel/service.py &&
        ! grep -q 'inline-images' "$dest/travel/service.py"; then
    # Only needed when rolling back to an early preview with inline uploads.
    systemd-run --quiet --pipe --wait --collect --uid=along-travel -p WorkingDirectory="$root/current" \
        -p LoadCredential=seal:/etc/along-travel/seal /usr/bin/python3 -B -m travel.service inline-images
fi
change "$dest" current
change "$geo" data
install -m 0644 "$dest/along-travel@.service" /etc/systemd/system/
systemctl daemon-reload
systemd-run --quiet --pipe --wait --collect --uid=along-travel -p WorkingDirectory="$dest" \
    -p LoadCredential=seal:/etc/along-travel/seal /usr/bin/python3 -B -m travel.service init
systemctl enable --quiet "${units[@]}"
started=1
# The existing beats can be less than 45 s old, even after a clean stop.
since=$(( $(date +%s) + 1 ))
systemctl start along-travel@planner.service along-travel@executor.service
for n in {1..45}; do
    if preflight workers "$state" "$since" 2>/dev/null; then break; fi
    sleep 1
done
preflight workers "$state" "$since"
systemctl start along-travel@api.service
for n in {1..45}; do
    if systemctl is-active --quiet "${units[0]}" && systemctl is-active --quiet "${units[1]}" &&
            systemctl is-active --quiet "${units[2]}" &&
            curl --fail --silent --max-time 2 --output /dev/null http://127.0.0.1:18783/v1/health; then
        echo " Active $version"
        exit 0
    fi
    sleep 1
done
restore

