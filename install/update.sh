#!/usr/bin/env bash
# A new add-on and, when the package has one, a new Linux for the thin clients. Settings and passwords stay.
# The PCs that are on work on, and get the new Linux at their next start.
#   sudo bash update.sh          openHAB restarts at the end
#   sudo bash update.sh off      the machine switches off at the end (to give it a bigger disk); openHAB has the new add-on when it is back
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd); jar=be.geertroekeloos.openhab.thinclient-1.0.0.jar; to=/usr/share/openhab/addons
[ "$(id -u)" = 0 ] || { echo "STOP: run this with sudo"; exit 1; }
[ -f "$to/$jar" ] || { echo "STOP: the add-on is not installed yet, use install.sh"; exit 1; }
( cd "$here" && sha256sum --quiet -c SHA256SUMS ) || { echo "STOP: the copied files are damaged; copy them again"; exit 1; }
. "$here/image.sh"
if [ -d "$here/image" ]; then image_fits; echo "The Linux for the thin clients ($(cat "$here/image/version"))"; image_place; fi
# openHAB is off while the add-on changes: replaced while it runs, its web server keeps pieces of the old one and may drop our pages
echo "The add-on; openHAB is away for a minute or two"
systemctl stop openhab
cp "$here/$jar" "$to/../.thinclient.new" && chmod 644 "$to/../.thinclient.new" && mv -f "$to/../.thinclient.new" "$to/$jar"
image_tidy
if [ "${1:-}" = off ]; then echo "RESULT: updated. The machine switches off now."; sync; systemctl poweroff; exit 0; fi
systemctl start openhab
for i in $(seq 90); do
  [ "$(curl -s -m 3 -o /dev/null -w '%{http_code}' http://127.0.0.1:8080/thinclient-boot/file/snponly.efi)" = 200 ] && { echo "RESULT: updated, PCs can start"; df -h / | tail -1; exit 0; }
  sleep 2
done
echo "RESULT: openHAB does not answer yet; paste this:"; tail -n 15 /var/log/openhab/openhab.log
