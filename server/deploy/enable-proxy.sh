#!/bin/bash
# Add one include to the given HTTPS site, preserving its other locations.
# The limits file belongs under http {}, never in the site's server {} block.
set -euo pipefail
umask 077
site=$(realpath -e "$1")
[ -f "$site" ] && [ -f /opt/along-travel/current/along-travel.locations.conf ]
nginx -t
curl -fsS --max-time 5 http://127.0.0.1:18783/v1/health
dest=/etc/nginx/snippets/along-travel.locations.conf
zone=/etc/nginx/conf.d/along-travel.conf
line="    include $dest;"
test "$(grep -c 'include /etc/nginx/snippets/along-releases.locations.conf;' "$site")" = 1
prev=/var/backups/along-travel/"$(date -u +%Y%m%dT%H%M%SZ)-proxy"
mkdir "$prev"
cp -p "$site" "$prev/site"
if [ -e "$dest" ]; then cp -p "$dest" "$prev/locations"; fi
if [ -e "$zone" ]; then cp -p "$zone" "$prev/limits"; fi
restore() {
    trap - ERR
    cp -p "$prev/site" "$site"
    if [ -e "$prev/locations" ]; then cp -p "$prev/locations" "$dest"; else unlink "$dest"; fi
    if [ -e "$prev/limits" ]; then cp -p "$prev/limits" "$zone"; else unlink "$zone"; fi
    nginx -t && systemctl reload nginx
    exit 1
}
trap restore ERR
install -m 0644 /opt/along-travel/current/along-travel.locations.conf "$dest"
install -m 0644 /opt/along-travel/current/along-travel.limits.conf "$zone"
if ! grep -qF "$line" "$site"; then
    python3 - "$site" "$line" <<'PY'
import sys
from pathlib import Path
p = Path(sys.argv[1])
src = p.read_bytes()
needle = b"include /etc/nginx/snippets/along-releases.locations.conf;"
assert src.count(needle) == 1 and b"along-travel.locations.conf" not in src
p.write_bytes(src.replace(needle, needle+b"\n"+sys.argv[2].encode()))
PY
fi
nginx -t
systemctl reload nginx
up=0
for n in {1..8}; do
    if curl -fsS --max-time 5 https://140.83.39.23/along-travel/v1/health; then up=1; break; fi
    sleep 1
done
test "$up" = 1
for route in /along-ai/v1/models /along-ai/v1/tasks /along-travel/v1/plans; do
    test "$(curl -sS --max-time 5 -o /dev/null -w '%{http_code}' "https://140.83.39.23$route")" = "401"
done
curl -fsS --max-time 8 -o /dev/null https://140.83.39.23/along-releases/stable.json
echo " Checked API, old API, access control and stable feed. Backup $prev"

