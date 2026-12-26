#!/usr/bin/env bash
# install/grow.sh on three trial disks, grown while mounted and in use. Needs root and loop devices: on a test machine, not on one you need.
#   scp install/grow.sh <test machine>:/var/tmp/nn-grow.sh; ssh <test machine> sudo bash -s < tests/grow_test.sh
set -u; cd /var/tmp && mkdir -p nn-grow && cd nn-grow
try() { # name, layout, partition with the system, make the others
  echo "== $1"; rm -f d.img; truncate -s 3G d.img; printf '%s\n' "$2" | sfdisk -q d.img; L=$(losetup -Pf --show d.img); mkfs.ext4 -q "${L}p$3"; eval "$4"
  mkdir -p m e/etc/initramfs-tools; mount "${L}p$3" m; head -c 200M /dev/urandom > m/data; s=$(sha256sum < m/data); u=$(blkid -o value -s UUID "${L}p$3")
  printf 'UUID=%s / ext4 errors=remount-ro 0 1\n# swap was on xvda5\nUUID=1111 none            swap    sw              0       0\n/dev/sr0 /media/cdrom0 udf,iso9660 user,noauto 0 0\n' "$u" > e/etc/fstab
  truncate -s 14G d.img; losetup -c "$L"; ( while :; do echo x >> m/busy; sleep 0.05; done ) & B=$!
  TEST_MNT=$PWD/m TEST_ETC=$PWD/e/etc TEST_DISK=$L bash /var/tmp/nn-grow.sh; kill $B
  [ "$(sha256sum < m/data)" = "$s" ] && echo "ok   data the same"; cat e/etc/fstab | tail -3; umount m; e2fsck -fn "${L}p$3" >/dev/null 2>&1 && echo "ok   file system clean"; sfdisk -V "$L" 2>&1 | tail -1
  [ "$(blkid -o value -s UUID "${L}p$3")" = "$u" ] && echo "ok   same UUID"; losetup -d "$L"; rm -rf m e d.img; }
try "Debian: system, then swap in an extended partition" $'label: dos\nstart=2048,size=4100000,type=83,bootable\nstart=4104190,size=2000000,type=5\nstart=4104192,size=1999998,type=82' 1 'mkswap -q ${L}p5 >/dev/null'
try "GPT, system last" $'label: gpt\nsize=100M,type=U\nsize=2500M,type=L' 2 'mkfs.vfat ${L}p1 >/dev/null 2>&1 || true'
try "data behind the system: must stop" $'label: dos\nstart=2048,size=4100000,type=83\nsize=1000000,type=83' 1 'mkfs.ext4 -q ${L}p2'
cd /; rm -rf /var/tmp/nn-grow /var/tmp/nn-grow.sh
