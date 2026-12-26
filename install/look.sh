#!/usr/bin/env bash
# sudo bash look.sh: why is the office network card not up? Shows what is there, and switches the card on if that has not happened by itself.
# Changes nothing else and shows no passwords.
rule=/etc/udev/rules.d/80-thinclient-net.rules
mac=$(grep -oE '([0-9a-f]{2}:){5}[0-9a-f]{2}' "$rule" 2>/dev/null | head -1); address=$(cut -d= -f2 /etc/thinclient-net.conf 2>/dev/null)
echo "machine $(hostname), $(uname -r), systemd $(systemctl --version | awk 'NR==1{print $2}'), installed for card ${mac:-NONE} with address ${address:-NONE}"
echo "- cards"; ip -br link | awk '{print $1,$2,$3}'
echo "- addresses"; ip -br -4 addr
dev=; for d in /sys/class/net/*; do [ "$(cat "$d/address" 2>/dev/null)" = "${mac:-none}" ] && dev=$(basename "$d"); done
if [ -z "$dev" ]; then echo "RESULT: no card with that MAC address on this machine"; dmesg 2>/dev/null | grep -iE 'vif|xennet|netfront' | tail -5; exit 1; fi
unit="thinclient-net@$dev.service"; echo "- $unit: $(systemctl is-active "$unit"), $(systemctl show "$unit" -p Result --value)"
udevadm info "/sys/class/net/$dev" | grep -E 'SYSTEMD_WANTS|CURRENT_TAGS|SYSTEMD_ALIAS'
if [ "$(systemctl is-active "$unit")" != active ]; then echo "- switching it on"; systemctl reset-failed "$unit" 2>/dev/null; systemctl start "$unit"; echo "  gave $?, now $(systemctl is-active "$unit")"; fi
journalctl -b -u "$unit" --no-pager -q -n 12 | cut -c1-200
echo "- now"; ip -br -4 addr show dev "$dev"; ip rule | grep 1163; ip route show table 163
ss -lnup 2>/dev/null | awk '{print $4}' | grep -E ':(67|69|4011)$' | sort | xargs echo "- listening:"
case "$(ip -4 addr show dev "$dev")" in *"${address%/*}/"*) echo "RESULT: the card is up";; *) echo "RESULT: the card is still not up";; esac
