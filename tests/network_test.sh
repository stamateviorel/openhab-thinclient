#!/usr/bin/env bash
# Tests install/thinclient-net in a throwaway container with its own little networks, away from this machine:
# an "openHAB" with one card in 10.91.1.0/24 (its normal way out) and one in 10.91.3.0/24 (the office), a router and a PC.
set -uo pipefail
here=$(cd "$(dirname "$0")" && pwd)
docker run --rm --name nn-tc-net-test --cap-add NET_ADMIN --cap-add SYS_ADMIN --security-opt apparmor=unconfined -v "$here/../install":/i:ro debian:trixie-slim bash -c '
echo force-unsafe-io > /etc/dpkg/dpkg.cfg.d/t; (apt-get -qq update && apt-get -qq install -y --no-install-recommends iproute2 iputils-ping) >/dev/null 2>&1
mount -o remount,rw /proc/sys
for n in oh router pc; do ip netns add $n; ip -n $n link set lo up; done
ip link add adm netns oh type veth peer name r1 netns router; ip link add off netns oh type veth peer name o1 netns pc
ip -n oh addr add 10.91.1.20/24 dev adm; ip -n oh link set adm up; ip -n router addr add 10.91.1.1/24 dev r1; ip -n router link set r1 up
ip -n oh route add default via 10.91.1.1; ip -n pc addr add 10.91.3.30/24 dev o1; ip -n pc link set o1 up
oh() { ip netns exec oh env ADDRESS=10.91.3.5/24 "$@"; }
routes() { ip -n oh route show table main; ip -n oh route get 10.91.3.30; ip -n oh route get 1.1.1.1; }
ok() { if "${@:2}" >/dev/null 2>&1; then echo "ok   $1"; else echo "FAIL $1"; fi; }
before=$(routes | sed "s/ *cache//;s/ uid [0-9]*//"); oh sh /i/thinclient-net up off; ok "up" test $? = 0
after=$(routes | sed "s/ *cache//;s/ uid [0-9]*//")
ok "openHAB keeps its own routes" test "$before" = "$after"
ok "from the office address over the office card" grep -q "dev off" <(ip -n oh route get 10.91.3.30 from 10.91.3.5)
ok "a PC reaches the office address" ip netns exec pc ping -q -c1 -W2 10.91.3.5
ok "openHAB answers a PC over the office card" ip netns exec oh ping -q -c1 -W2 -I 10.91.3.5 10.91.3.30
oh sh /i/thinclient-net up off; ok "a second time" test "$? $(ip -n oh rule | grep -c 10.91.3.5)" = "0 1"
oh sh /i/thinclient-net down off; ok "down removes everything" test "$(ip -n oh rule | grep -c 10.91.3.5) $(ip -n oh addr show off | grep -c 10.91.3.5)" = "0 0"
ok "and openHAB still has its own routes" test "$before" = "$(routes | sed "s/ *cache//;s/ uid [0-9]*//")"
'
