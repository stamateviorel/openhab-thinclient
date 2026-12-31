#!/usr/bin/env bash
# A complete start of a virtual PC (UEFI, Secure Boot) from the network on a test machine: export TEST_VM="[ssh options] user@host" (Debian, sudo without password).
# Software emulation on purpose, never -enable-kvm: a 7.3 kernel under nested KVM crashed the whole test machine.
# thread=single: with thread=multi this qemu (7.2) crashes 1 kernel start in 4 ("int3"), the old kernel as often as the new one (120 starts).
# CARD=VGA: one screen, but it still has its picture after sleeping (virtio-vga, with two screens, loses it).
# MACFILE=mac.efi: starts as an iMac18,2, without Secure Boot, with that start file. CARD=virtio-vga,max_outputs=3: three screens.
# It is slow: count on 3 to 5 minutes for a start. Needs ~3 GB of memory there.
#   prepare                     installs qemu there (and remembers exactly what was new)
#   start <openHAB port>        switches the PC on     |   shot <file.png> [0|1]   |   key <qemu key names…>
#   status                      running, or suspended when the PC sleeps     |   wakeup   what a key, the mouse or a wake signal does then
#   click <x> <y> [width height of all screens together]
#   usb in|out                  plugs a USB stick in; a second screen: `echo on > /sys/class/drm/card0-Virtual-2/status` on the PC
#   openhab <container>         gives the test openHAB the address 10.0.2.2 ("the server" as the PC sees it) and SSH to the PC
#   sound <file.wav>            what the PC played     |   off   the PC only    |   stop   everything, and qemu is removed again
# The PC has a card reader with a test card in it when /var/tmp/nn-boot/nss exists on the test machine (a certificate folder made with certutil).
# The network card has no boot program of its own (romfile=): the firmware starts from the network, as on a real PC.
set -euo pipefail
E="ssh -o BatchMode=yes ${TEST_VM:?user@host of the test machine}"
MAC=52:54:00:12:34:56 D=/var/tmp/nn-boot
qmp() { $E "python3 -I -c '
import json,socket,sys
s=socket.socket(socket.AF_UNIX); s.connect(\"$D/qmp\"); f=s.makefile(\"rw\"); f.readline()
for c in [{\"execute\":\"qmp_capabilities\"}]+json.loads(sys.stdin.read()):
    f.write(json.dumps(c)+\"\n\"); f.flush()
    while \"event\" in (r:=json.loads(f.readline())): pass
    if \"error\" in r or r.get(\"return\"): print(r)
'"; }
case "${1:-}" in
  prepare)
    $E "mkdir -p $D/tftp; [ -f $D/before ] || dpkg-query -W -f '\${Package}\n' | sort > $D/before
      sudo apt-get -qq update; sudo DEBIAN_FRONTEND=noninteractive apt-get -qq install -y --no-install-recommends qemu-system-x86 qemu-utils ovmf dosfstools mtools >/dev/null
      dpkg-query -W -f '\${Package}\n' | sort | comm -13 $D/before - > $D/installed; wc -l < $D/installed
      truncate -s 64M $D/stick.img; /sbin/mkfs.vfat -n WERFSTICK $D/stick.img >/dev/null; echo 'van de stick' > $D/t.txt; mcopy -o -i $D/stick.img $D/t.txt ::test.txt" ;;
  start)
    $E 'free -m | sed -n 2p; mkdir -p /var/tmp/nn-boot/tftp'
    for f in snponly-shim.efi snponly.efi ${MACFILE:-}; do curl -sf "http://127.0.0.1:$2/thinclient-boot/file/$f" | $E "cat > $D/tftp/$f"; done
    curl -sf "http://127.0.0.1:$2/thinclient-boot/autoexec.ipxe" | $E "cat > $D/tftp/autoexec.ipxe"
    pgrep -f "[R] 8080:127.0.0.1:$2" >/dev/null || $E -f -N -o ExitOnForwardFailure=yes -R "8080:127.0.0.1:$2"
    code=OVMF_CODE_4M.ms.fd vars=OVMF_VARS_4M.ms.fd who=; if [ -n "${MACFILE:-}" ]; then code=OVMF_CODE_4M.fd vars=OVMF_VARS_4M.fd who="-smbios 'type=1,manufacturer=Apple Inc.,product=iMac18,,2'"; fi
    $E "cp /usr/share/OVMF/$vars $D/vars.fd; card=; [ -d $D/nss ] && card='-device ccid-card-emulated,backend=certificates,db=sql:$D/nss,cert1=id-cert,cert2=signing-cert,cert3=encryption-cert'
      qemu-system-x86_64 -name nn-boot -accel tcg,thread=single,tb-size=1024 -cpu max -smp 2 -m 3072 -machine q35,smm=on \
      -global driver=cfi.pflash01,property=secure,value=on -drive if=pflash,format=raw,unit=0,readonly=on,file=/usr/share/OVMF/$code -drive if=pflash,format=raw,unit=1,file=$D/vars.fd \
      -device ${CARD:-virtio-vga,max_outputs=2},id=gpu -display none -audiodev wav,id=a,path=$D/sound.wav -device intel-hda -device hda-duplex,audiodev=a \
      $who -device qemu-xhci,id=x -device usb-tablet -device usb-ccid \$card -serial file:$D/serial \
      -netdev user,id=n,tftp=$D/tftp,bootfile=${MACFILE:-snponly-shim.efi},hostfwd=tcp:127.0.0.1:2222-:22 -device virtio-net-pci,netdev=n,mac=$MAC,romfile=,bootindex=1 \
      -qmp unix:$D/qmp,server,nowait -daemonize; echo started" ;;
  openhab)
    gw=$(docker inspect -f '{{range .NetworkSettings.Networks}}{{.Gateway}} {{end}}' "$2" | cut -d' ' -f1)
    pgrep -f "[L] $gw:2222:" >/dev/null || $E -f -N -o ExitOnForwardFailure=yes -L "$gw:2222:127.0.0.1:2222"
    docker run --rm --network "container:$2" --cap-add NET_ADMIN debian:trixie-slim sh -c "apt-get -qq update; apt-get -qq install -y --no-install-recommends iproute2 iptables >/dev/null 2>&1
      ip addr add 10.0.2.2/32 dev lo 2>/dev/null; iptables -t nat -C OUTPUT -d $gw -p tcp --dport 22 -j DNAT --to $gw:2222 2>/dev/null || iptables -t nat -A OUTPUT -d $gw -p tcp --dport 22 -j DNAT --to $gw:2222; ip -br addr show lo" ;;
  shot) echo "[{\"execute\":\"screendump\",\"arguments\":{\"filename\":\"$D/s.png\",\"format\":\"png\",\"device\":\"gpu\",\"head\":${3:-0}}}]" | qmp; $E "cat $D/s.png" > "$2" ;;
  key) shift; for k in "$@"; do printf '[{"execute":"send-key","arguments":{"keys":[%s]}}]' "$(sed 's/[^-]*/{"type":"qcode","data":"&"}/g; s/-/,/g' <<<"$k")" | qmp; done ;;
  status) echo '[{"execute":"query-status"}]' | qmp ;;
  wakeup) echo '[{"execute":"system_wakeup"}]' | qmp ;;
  click)
    e() { printf '{"execute":"input-send-event","arguments":{"events":[%s]}}' "$1"; }
    echo "[$(e "{\"type\":\"abs\",\"data\":{\"axis\":\"x\",\"value\":$(( $2 * 32767 / ${4:-1280} ))}},{\"type\":\"abs\",\"data\":{\"axis\":\"y\",\"value\":$(( $3 * 32767 / ${5:-800} ))}}")]" | qmp; sleep 0.5
    for down in true false; do echo "[$(e "{\"type\":\"btn\",\"data\":{\"button\":\"left\",\"down\":$down}}")]" | qmp; sleep 0.2; done ;;
  usb) if [ "$2" = in ]; then echo "[{\"execute\":\"blockdev-add\",\"arguments\":{\"driver\":\"raw\",\"node-name\":\"stick\",\"file\":{\"driver\":\"file\",\"filename\":\"$D/stick.img\"}}},{\"execute\":\"device_add\",\"arguments\":{\"driver\":\"usb-storage\",\"id\":\"stick0\",\"drive\":\"stick\",\"bus\":\"x.0\",\"removable\":true}}]" | qmp
       else echo '[{"execute":"device_del","arguments":{"id":"stick0"}}]' | qmp; sleep 2; echo '[{"execute":"blockdev-del","arguments":{"node-name":"stick"}}]' | qmp; fi ;;
  sound) $E "cat $D/sound.wav" > "$2" ;;
  off) echo '[{"execute":"quit"}]' | qmp || true ;;
  stop) echo '[{"execute":"quit"}]' | qmp || true; pkill -f "[R] 8080:127.0.0.1:" || true; pkill -f "[L] [0-9.]*:2222:127.0.0.1:2222" || true
    $E "[ -s $D/installed ] && sudo apt-get -qq purge -y \$(cat $D/installed) >/dev/null; rm -r $D; echo clean" ;;
  *) sed -n 2,17p "$0" ;;
esac
