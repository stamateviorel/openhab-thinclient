#!/usr/bin/env bash
# install.sh in an imitation openHAB machine (systemctl, udevadm and dpkg-query are stand-ins that only note what they were asked).
# ./install_test.sh <folder made by pack.sh>
set -uo pipefail
pack=$(cd "$1" && pwd) here=$(cd "$(dirname "$0")" && pwd)
docker run --rm --name nn-tc-install-test --network none -v "$pack":/pack:ro -v "$here/../install/start.example.json":/list:ro debian:trixie-slim bash -c '
ok() { if "${@:2}" >/dev/null 2>&1; then echo "ok   $1"; else echo "FAIL $1"; fi; }
useradd -r openhab; mkdir -p /usr/share/openhab/addons /var/lib/openhab /etc/NetworkManager; echo keep > /usr/share/openhab/addons/other.jar
for c in systemctl udevadm networkctl; do printf "#!/bin/sh\necho $c \"\$@\" >> /asked\n[ \"\$1 \$2\" = \"-q is-active\" ] && exit 1\nexit 0\n" > /usr/local/bin/$c; done
printf "#!/bin/sh\necho \${V:-5.3.0-1}\n" > /usr/local/bin/dpkg-query; printf "#!/bin/sh\nprintf 200\n" > /usr/local/bin/curl; chmod +x /usr/local/bin/*
run() { bash /p/install.sh "$@"; }
no() { ! run "$@"; }
cp -r /pack /p; rm -f /p/start.json
ok "refuses without an address" no; ok "refuses a bad address" no 192.168.50 02:00:00:00:00:05; ok "refuses a bad MAC" no 192.168.50.5/24 zz
ok "refuses another openHAB version" env V=4.3.0 bash -c "! bash /p/install.sh 192.168.50.5/24 02:00:00:00:00:05"
ok "nothing was changed by that" test -z "$(ls /etc/systemd/system/openhab.service.d /var/lib/openhab/thinclient 2>/dev/null)"
run 192.168.50.5/24 02-00-00-00-00-0A; ok "installs" test $? = 0
i=/var/lib/openhab-thinclient/image; ok "image in place, openHAB can read it" runuser -u openhab -- cat $i/version $i/vmlinuz; ok "nothing big in the data folder, which goes into every back-up" test "$(du -sk /var/lib/openhab | cut -f1)" -lt 100
ok "only the right for low ports" grep -qx "AmbientCapabilities=CAP_NET_BIND_SERVICE" /etc/systemd/system/openhab.service.d/thinclient.conf
ok "the card is recognised by its MAC" grep -q "02:00:00:00:00:0a" /etc/udev/rules.d/80-thinclient-net.rules
ok "nobody else configures the card" grep -q "02:00:00:00:00:0a" /etc/NetworkManager/conf.d/thinclient-net.conf /etc/systemd/network/00-thinclient-net.network
ok "without a list of PCs none is set up" test ! -e /var/lib/openhab/thinclient/start.json; cp /list /p/start.json; run 192.168.50.5/24 02:00:00:00:00:0a >/dev/null
ok "the start list is ready, with the office address" grep -q "\"officeAddress\": \"192.168.50.5\"" /var/lib/openhab/thinclient/start.json; ok "openHAB may use it up" test "$(stat -c %U /var/lib/openhab/thinclient/start.json)" = openhab
mv /var/lib/openhab/thinclient/start.json /var/lib/openhab/thinclient/start.done.json
run 192.168.50.5/24 02:00:00:00:00:0a >/dev/null; ok "a second time (update)" test $? = 0; ok "the used start list does not come back" test ! -e /var/lib/openhab/thinclient/start.json; ok "one add-on" test "$(ls /usr/share/openhab/addons | wc -l)" = 2
o=/var/lib/openhab/thinclient/image; mkdir -p $o; cp /p/image/version $o/; echo mine > $o/own.txt; echo old > /usr/share/openhab/addons/be.geertroekeloos.openhab.thinclient-1.0.0.jar; rm $i/version; : > /asked
bash /p/update.sh >/tmp/u; ok "update.sh" grep -q "RESULT: updated" /tmp/u; ok "new add-on and Linux" bash -c "cmp /p/be.geertroekeloos.openhab.thinclient-1.0.0.jar /usr/share/openhab/addons/be.geertroekeloos.openhab.thinclient-1.0.0.jar && cmp /p/image/version $i/version"
ok "openHAB is off while the add-on changes, and on again" test "$(tr "\n" , < /asked)" = "systemctl stop openhab,systemctl start openhab,"; : > /asked; bash /p/update.sh off >/dev/null; ok "or the machine switches off" test "$(tr "\n" , < /asked)" = "systemctl stop openhab,systemctl poweroff,"; ok "the old place is empty, other files there are left alone" test "$(ls -A $o)" = own.txt
bash /p/install.sh --remove >/dev/null; ok "removes" test $? = 0
ok "leaves nothing but the data and other add-ons" test "$(ls /usr/share/openhab/addons /etc/udev/rules.d /etc/NetworkManager/conf.d /usr/local/sbin 2>/dev/null | grep -c -i thinclient) $(cat /usr/share/openhab/addons/other.jar)" = "0 keep"
cp -r /p /q; echo x >> /q/image/version; ok "refuses damaged files" bash -c "! bash /q/install.sh 192.168.50.5/24 02:00:00:00:00:0a"; bash /p/install.sh 192.168.50.5/24 02:00:00:00:00:0a >/dev/null; ok "update.sh too" bash -c "! bash /q/update.sh"
'
