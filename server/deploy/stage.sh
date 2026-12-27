#!/bin/bash
# Run as root on the target. Does not modify the shared gateway or nginx.
set -euo pipefail
umask 077
[ "$EUID" = 0 ] || exit 2
[ "$#" = 3 ] || [ "$#" = 4 ] || { echo "stage.sh VERSION VERIFIED_SERVER_DIR PUBLIC_DATA_DIR [PHOTO_PACK_SHA256]" >&2; exit 2; }
version=$1
src=$(realpath -e "$2")
catalogue=$(realpath -e "$3")
[[ $version =~ ^[a-z0-9][a-z0-9.-]{1,50}$ ]]
root=/opt/along-travel
dest=$root/versions/$version
geo=$root/indices/$version
[ ! -e "$dest" ] && [ ! -e "$geo" ] && [ ! -L "$dest" ] && [ ! -L "$geo" ] ||
    { echo 'Version already exists'; exit 3; }
for path in "$src/travel/service.py" "$src/atlas/__init__.py" "$src/deploy/preflight.py" \
            "$catalogue/catalogue.sqlite" "$catalogue/manifest.json"; do
    test -f "$path"
done
unsafe=$(find "$src" "$catalogue" ! -type d ! -type f -print -quit)
test -z "$unsafe"
if [ -f "$src/travel/air.py" ]; then
    test -s "$src/travel/airports.tsv" || { echo 'Missing airport index'; exit 4; }
fi
pack=$src/atlas/photo-pack
if [ -d "$pack" ] || [ "$#" = 4 ]; then
    test -d "$pack/images" && test -s "$pack/index.json" || exit 4
    [[ ${4:-} =~ ^[0-9a-f]{64}$ ]] || { echo 'Expected a trusted photo manifest digest'; exit 4; }
    test "$(sha256sum "$pack/index.json" | cut -d ' ' -f 1)" = "$4"
fi
# Keep existing ACLs and ownership, particularly provider access and seal.
# This deployment never provisions, opens, copies or replaces a seal.
test -d /etc/along-travel
test ! -L /etc/along-travel
directory() {
    local path=$1 mode=$2 user=${3:-root}
    test ! -L "$path"
    if [ ! -e "$path" ]; then
        install -d -o "$user" -g "$user" -m "$mode" "$path"
    fi
    test -d "$path"
}
if ! getent passwd along-travel >/dev/null; then
    useradd --system --home-dir /var/lib/along-travel --no-create-home --shell /usr/sbin/nologin --user-group along-travel
fi
for path in "$root" "$root/versions" "$root/indices"; do directory "$path" 0755; done
mkdir -m 0755 "$dest" "$dest/atlas" "$dest/travel" "$geo"
install -m 0644 "$src"/travel/*.py "$dest/travel/"
install -m 0644 "$src"/atlas/*.py "$dest/atlas/"
if [ -f "$src/travel/air.py" ]; then
    install -m 0644 "$src/travel/airports.tsv" "$dest/travel/"
    cmp -s "$src/travel/airports.tsv" "$dest/travel/airports.tsv"
fi
cp -R --reflink=auto "$catalogue"/. "$geo"
chown -R root:root "$geo"
find "$geo" -type d -exec chmod 0755 {} +
find "$geo" -type f -exec chmod 0644 {} +
if [ -d "$pack" ]; then
    target=$dest/atlas/photo-pack
    mkdir -m 0755 "$target" "$target/images"
    install -m 0644 "$pack/index.json" "$target/"
    install -m 0644 "$pack"/images/*.jpg "$target/images/"
    (cd "$dest" && runuser -u along-travel -- /usr/bin/python3 -B -m atlas.media_pack verify "$geo" "$target" --sha256 "$4")
fi
directory /var/lib/along-travel 0700 along-travel
directory /var/cache/along-travel 0711 along-travel
directory /var/cache/along-travel/media 0755 along-travel
directory /var/backups/along-travel 0700
install -m 0644 "$src/deploy/preflight.py" "$dest/"
install -D -m 0644 "$src/deploy/along-travel@.service" "$dest/along-travel@.service"
for name in locations limits; do
    install -m 0644 "$src/deploy/along-travel.$name.conf" "$dest/along-travel.$name.conf"
done
runuser -u along-travel -- /usr/bin/python3 -I -B "$dest/preflight.py" package "$dest" "$geo"
systemd-analyze verify "$dest/along-travel@.service"

