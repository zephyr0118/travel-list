#!/bin/bash
# Activate one staged version. No public routing changes here.
set -euo pipefail
umask 077
[ "$#" = 1 ] && [[ $1 =~ ^[a-z0-9][a-z0-9.-]{1,50}$ ]] || exit 2
root=/opt/along-travel
version=$1
dest=$root/versions/$version
geo=$root/indices/$version
[ -f "$dest/travel/service.py" ] && [ -f "$geo/catalogue.sqlite" ]
backup=/var/backups/along-travel/"$(date -u +%Y%m%dT%H%M%SZ)-$version"
mkdir "$backup"
cd "$root"
exec 9>/run/lock/along-travel-deploy
flock -n 9
units=(along-travel@api.service along-travel@planner.service along-travel@executor.service)
if [ -L current ]; then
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
fi
if [ -f /var/lib/along-travel/travel.sqlite3 ]; then
    python3 - "$backup" <<'PY'
import sqlite3,sys
with sqlite3.connect("file:/var/lib/along-travel/travel.sqlite3?mode=ro",uri=True) as source:
    with sqlite3.connect(sys.argv[1]+"/travel.sqlite3") as target:
        source.backup(target)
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
systemctl enable --quiet --now "${units[@]}"
for n in {1..45}; do
    if curl --fail --silent --max-time 2 http://127.0.0.1:18783/v1/health; then
        echo " Active $version"
        exit 0
    fi
    sleep 1
done
restore

