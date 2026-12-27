#!/bin/bash
# Run as root on the target. Does not modify the shared gateway or nginx.
set -euo pipefail
umask 077
[ "$#" = 3 ] || { echo "stage.sh VERSION VERIFIED_SERVER_DIR PUBLIC_DATA_DIR" >&2; exit 2; }
version=$1
src=$(realpath -e "$2")
catalogue=$(realpath -e "$3")
[[ $version =~ ^[a-z0-9][a-z0-9.-]{1,50}$ ]]
root=/opt/along-travel
dest=$root/versions/$version
geo=$root/indices/$version
[ ! -e "$dest" ] && [ ! -e "$geo" ] || { echo 'Version already exists'; exit 3; }
[ -f "$src/travel/service.py" ] && [ -f "$src/atlas/__init__.py" ] && [ -f "$catalogue/catalogue.sqlite" ]
[ -z "$(find "$src" "$catalogue" -type l -print -quit)" ]
if ! getent passwd along-travel >/dev/null; then
    useradd --system --home-dir /var/lib/along-travel --no-create-home --shell /usr/sbin/nologin --user-group along-travel
fi
install -d -m 0755 "$root" "$root/versions" "$root/indices" "$dest" "$dest/atlas" "$dest/travel" "$geo"
install -m 0644 "$src"/travel/*.py "$dest/travel/"
install -m 0644 "$src"/atlas/*.py "$dest/atlas/"
cp -R --reflink=auto "$catalogue"/. "$geo"
chown -R root:root "$geo"
find "$geo" -type d -exec chmod 0755 {} +
find "$geo" -type f -exec chmod 0644 {} +
install -d -o along-travel -g along-travel -m 0700 /var/lib/along-travel
install -d -o along-travel -g along-travel -m 0711 /var/cache/along-travel
install -d -o along-travel -g along-travel -m 0755 /var/cache/along-travel/media
install -d -m 0700 /etc/along-travel /var/backups/along-travel
if [ ! -e /etc/along-travel/seal ]; then
    [ ! -e /var/lib/along-travel/travel.sqlite3 ] || { echo 'Restore original encryption key first'; exit 4; }
    python3 -c 'from cryptography.fernet import Fernet; open("/etc/along-travel/seal","xb").write(Fernet.generate_key())'
fi
install -D -m 0644 "$src/deploy/along-travel@.service" "$dest/along-travel@.service"
for name in locations limits; do
    install -m 0644 "$src/deploy/along-travel.$name.conf" "$dest/along-travel.$name.conf"
done
cd "$dest"
runuser -u along-travel -- python3 -B -c 'from atlas import Atlas; import sys; a=Atlas(sys.argv[1]); print(a.health()); assert a.health()["status"]=="ready"' "$geo"
systemd-analyze verify "$dest/along-travel@.service"

