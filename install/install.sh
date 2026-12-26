#!/usr/bin/env bash
# Puts the thin client server on the openHAB machine (Debian, openHAB from its package).
#   sudo bash install.sh <office address/prefix> <MAC of the office network card>     install or update
#   sudo bash install.sh --remove                                                     take everything away again
# openHAB restarts at the end. The office card may be attached before or after this step.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
jar=be.geertroekeloos.openhab.thinclient
addons=/usr/share/openhab/addons
data=/var/lib/openhab
dropin=/etc/systemd/system/openhab.service.d/thinclient.conf
rule=/etc/udev/rules.d/80-thinclient-net.rules
unit=/etc/systemd/system/thinclient-net@.service
conf=/etc/thinclient-net.conf
nm=/etc/NetworkManager/conf.d/thinclient-net.conf
networkd=/etc/systemd/network/00-thinclient-net.network
say() { printf '%s\n' "$*"; }
stop() { say "STOP: $*"; exit 1; }

[ "$(id -u)" = 0 ] || stop "run this with sudo"
[ -d "$addons" ] && [ -d "$data" ] && systemctl cat openhab.service >/dev/null 2>&1 || stop "openHAB (Debian package) not found on this machine"

if [ "${1:-}" = --remove ]; then
  for u in $(systemctl list-units --all --plain --no-legend 'thinclient-net@*' | awk '{print $1}'); do systemctl stop "$u" || true; done
  rm -f "$addons"/$jar-*.jar "$dropin" "$rule" "$unit" "$conf" "$nm" "$networkd" /usr/local/sbin/thinclient-net
  systemctl daemon-reload; udevadm control --reload
  systemctl restart openhab
  say "Removed. The SSH key stays in $data/thinclient and the image in /var/lib/openhab-thinclient; delete those folders yourself if you want."
  exit 0
fi

address=${1:-} mac=$(printf '%s' "${2:-}" | tr 'A-F-' 'a-f:')
[[ $address =~ ^([0-9]{1,3}\.){3}[0-9]{1,3}/[0-9]{1,2}$ ]] || stop "first argument: the office address, for example 192.168.50.5/24"
[[ $mac =~ ^([0-9a-f]{2}:){5}[0-9a-f]{2}$ ]] || stop "second argument: the MAC address of the office network card"
version=$(dpkg-query -W -f '${Version}' openhab 2>/dev/null || echo unknown)
case "$version" in 5.3*|5.4*|5.5*) ;; *) stop "this add-on is made for openHAB 5.3; this machine has $version" ;; esac
( cd "$here" && sha256sum --quiet -c SHA256SUMS ) || stop "the copied files are damaged; copy them again"
. "$here/image.sh"
image_fits

say "1/4 The Linux for the thin clients ($(cat "$here/image/version"))"
image_place
install -d -o openhab -g openhab -m 755 "$data/thinclient"

if [ -f "$here/start.json" ] && [ ! -e "$data/thinclient/start.done.json" ]; then
  # used once, when an administrator opens the page and there is no thin client server yet
  sed "s/@ADDRESS@/${address%/*}/" "$here/start.json" > "$data/thinclient/start.json"; chown openhab:openhab "$data/thinclient/start.json"; chmod 644 "$data/thinclient/start.json"
fi

say "2/4 The office network card $mac gets $address, only for the thin clients"
printf 'ADDRESS=%s\n' "$address" > "$conf"
install -m 755 "$here/thinclient-net" /usr/local/sbin/thinclient-net
# openHAB's own network settings stay as they are: nothing else may configure this card
if [ -d /etc/NetworkManager ]; then mkdir -p "$(dirname "$nm")"; printf '[keyfile]\nunmanaged-devices+=mac:%s\n' "$mac" > "$nm"; systemctl reload NetworkManager 2>/dev/null || true; fi
mkdir -p /etc/systemd/network "$(dirname "$rule")"; printf '[Match]\nMACAddress=%s\n\n[Link]\nUnmanaged=yes\n' "$mac" > "$networkd"
if systemctl -q is-active systemd-networkd; then networkctl reload || true; fi
cat > "$unit" <<UNIT
[Unit]
Description=Office network card %i for the thin clients
BindsTo=sys-subsystem-net-devices-%i.device
After=sys-subsystem-net-devices-%i.device
Before=openhab.service

[Service]
Type=oneshot
RemainAfterExit=yes
EnvironmentFile=$conf
ExecStart=/usr/local/sbin/thinclient-net up %i
ExecStop=/usr/local/sbin/thinclient-net down %i
UNIT
# not only "add": a card plugged in while running gets its final name just after that ("move"), and only then is it the right one
printf 'ACTION!="remove", SUBSYSTEM=="net", ATTR{address}=="%s", TAG+="systemd", ENV{SYSTEMD_WANTS}+="thinclient-net@$name.service"\n' "$mac" > "$rule"

say "3/4 openHAB may use the boot ports"
mkdir -p "$(dirname "$dropin")"
printf '# ports 67 and 69 for the thin clients, without giving openHAB any other right\n[Service]\nAmbientCapabilities=CAP_NET_BIND_SERVICE\n' > "$dropin"
systemctl daemon-reload; udevadm control --reload
for d in /sys/class/net/*; do
  if [ "$(cat "$d/address" 2>/dev/null)" = "$mac" ]; then systemctl restart "thinclient-net@$(basename "$d").service"; found=1; fi
done
[ -n "${found:-}" ] || say "    (the card is not attached yet; it is set up by itself when it is)"

say "4/4 The add-on; openHAB restarts now"
rm -f "$addons"/$jar-*.jar
install -m 644 "$here"/$jar-*.jar "$addons/"
image_tidy
systemctl restart openhab
for i in $(seq 90); do
  [ "$(curl -s -m 3 -o /dev/null -w '%{http_code}' http://127.0.0.1:8080/thinclient/index.html)" = 200 ] && { say "Done. Open http://$(hostname -I | awk '{print $1}'):8080/thinclient"; exit 0; }
  sleep 2
done
say "openHAB is still starting. Look at http://$(hostname -I | awk '{print $1}'):8080/thinclient in a few minutes."
