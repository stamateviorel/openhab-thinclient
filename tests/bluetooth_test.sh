#!/usr/bin/env bash
# Bluetooth of the image against virtual radios, on a test machine (Debian, sudo without password; its kernel needs hci_vhci): export TEST_VM="[ssh options] user@host".
#   tools <folder>   makes the devices (Bumble) and the radios (BlueZ's btvirt; repaired: with two connections at once it lost every packet of the second)
#   prepare <image folder> <folder of tools>
#   run [part…]  the test itself, about 2 minutes        |   sh <command>   inside the image        |   stop   everything away, also the driver
# The image is only mounted there (about 300 MB of memory, nothing else is touched). Starting for real is boot_test.sh's work.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd); E="ssh -o BatchMode=yes ${TEST_VM:?user@host of the test machine}"; D=/var/tmp/nn-bt R=/var/tmp/nn-bt/root
case "${1:-}" in
  tools)
    mkdir -p "$2"; docker run --rm --cpus 8 -v "$2":/o -e O="$(id -u):$(id -g)" debian:trixie-slim bash -ec '
      sed -i "s/^Types: deb$/Types: deb deb-src/" /etc/apt/sources.list.d/debian.sources; apt-get -qq update; (apt-get -qq install -y dpkg-dev python3-pip; apt-get -qq build-dep -y --no-install-recommends bluez) >/dev/null 2>&1
      pip -q install --break-system-packages --root-user-action ignore --target /o/lib bumble & cd /tmp; apt-get -qq source bluez >/dev/null 2>&1; cd bluez-*/
      python3 -c "
s=open(\"emulator/btdev.c\").read(); a=\"\tconn1 = conn_new(dev, handle, type);\"; assert s.count(a) == 1
s=s.replace(a, \"\twhile (queue_find(dev->conns, match_handle, UINT_TO_PTR(handle)) || queue_find(remote->conns, match_handle, UINT_TO_PTR(handle)))\n\t\thandle++;\n\"+a)  # the same number on both sides
import re; s, n=re.subn(r\"(->acl_mtu =) 192;\", r\"\\1 1021;\", s); s, m=re.subn(r\"(->acl_max_pkt =) 1;\", r\"\\1 8;\", s); assert n and m, (n, m)  # buffers of a real card; with one small one music blocks everything
open(\"emulator/btdev.c\",\"w\").write(s)"
      mkdir -p lib/bluetooth; cp lib/*.h lib/bluetooth/; (./configure --enable-testing --disable-systemd --disable-cups --disable-obex --disable-manpages --disable-udev --disable-mesh && make -j8 emulator/btvirt) > /tmp/log 2>&1 || { tail -20 /tmp/log; exit 1; }
      cp emulator/btvirt /o/; wait; chown -R $O /o; ls /o' ;;
  prepare)
    $E "mkdir -p $D/{low,up,work,root,bumble}; cat > $D/low.squashfs" < "$2/root.squashfs"
    tar -C "$3" -cz . | $E "tar -C $D/bumble -xz"
    $E "set -e; sudo mount -t squashfs -o loop,ro $D/low.squashfs $D/low; sudo mount -t overlay overlay -o lowerdir=$D/low,upperdir=$D/up,workdir=$D/work $R
      for m in dev proc sys; do sudo mount --rbind /\$m $R/\$m; sudo mount --make-rslave $R/\$m; done; sudo mount -t tmpfs -o mode=755 tmpfs $R/run; sudo mount -t tmpfs tmpfs $R/tmp; sudo chmod 1777 $R/tmp
      sudo mkdir -p $R/run/systemd/resolve; cat /etc/resolv.conf | sudo tee $R/run/systemd/resolve/stub-resolv.conf >/dev/null
      sudo chroot $R sh -c 'apt-get -qq update; apt-get -qq install -y --no-install-recommends evtest >/dev/null 2>&1; command -v evtest'
      sudo mkdir -p $R/bumble; sudo mount --bind $D/bumble $R/bumble; sudo modprobe -a hci_vhci uhid" ;;
  run)
    tar -C "$here" -c bluetooth_devices.py bluetooth_test.py | $E "sudo tar -C $R/tmp -x"
    $E "sudo tee $R/etc/bluetooth/main.conf >/dev/null" < "$here/../image/files/etc/bluetooth/main.conf"
    for f in bluetooth session; do $E "sudo tee $R/usr/lib/thinclient/$f >/dev/null" < "$here/../image/files/usr/lib/thinclient/$f"; done
    $E "sudo tee $R/etc/wireplumber/wireplumber.conf.d/50-thinclient.conf >/dev/null" < "$here/../image/files/etc/wireplumber/wireplumber.conf.d/50-thinclient.conf"
    $E "sudo timeout -k 10 280 chroot $R python3 /tmp/bluetooth_test.py ${*:2}" ;;
  sh) shift; $E "sudo chroot $R $*" ;;
  stop)
    $E "for p in \$(sudo ls -d /proc/[0-9]*); do [ \"\$(sudo readlink \$p/root)\" = $R ] && sudo kill \${p#/proc/}; done; sleep 2
      sudo umount -R $R; sudo umount $D/low; sudo modprobe -r hci_vhci uhid bnep rfcomm 2>/dev/null; sudo modprobe -r bluetooth 2>/dev/null; mount | grep nn-bt || sudo rm -rf --one-file-system $D; ls -d $D 2>/dev/null; lsmod | grep -c blue || true" ;;
  *) sed -n 2,6p "$0" ;;
esac
