#!/usr/bin/env bash
# Runs inside the build container (see build.sh).
set -euo pipefail
export DEBIAN_FRONTEND=noninteractive
# this container is thrown away: do not wait for the disk after every file
echo force-unsafe-io > /etc/dpkg/dpkg.cfg.d/throwaway
apt-get -qq update
apt-get -qq install -y --no-install-recommends mmdebstrap squashfs-tools ca-certificates dpkg-dev >/dev/null 2>&1
version=$(date +%Y.%m.%d-%H%M)
parts="main contrib non-free non-free-firmware"
packages=$(tr -s ' \n' ',,' < /src/packages.txt | sed 's/,$//')
# The kernel is the newest one Debian has signed (Secure Boot needs that), wherever it stands: backports, unstable or experimental.
# Firmware, graphics drivers and FreeRDP come from the backports, the rest from stable. A FreeRDP of our own (freerdp.sh) is
# used as long as it is newer than Debian's.
# FreeRDP too: 3.15 in Debian 13 (deb13u3) drops every camera picture, its own security patch checks a converter it makes later
cat > /work/newer <<'P'
Package: *
Pin: release n=sid
Pin-Priority: -1

Package: *
Pin: release n=rc-buggy
Pin-Priority: -1

Package: src:linux src:linux-signed-amd64 src:linux-base
Pin: release n=sid
Pin-Priority: 990

Package: src:linux src:linux-signed-amd64 src:linux-base
Pin: release n=rc-buggy
Pin-Priority: 990

Package: *
Pin: origin ""
Pin-Priority: 990

Package: src:linux src:linux-signed-amd64 src:linux-base src:freerdp3 src:firmware-nonfree src:mesa src:libdrm src:llvm-toolchain-* src:spirv-llvm-translator-* src:libclc-*
Pin: release n=trixie-backports
Pin-Priority: 990
P
own=()
if ls /debs/*.deb >/dev/null 2>&1; then
  mkdir -p /work/debs; cp /debs/*.deb /work/debs/; (cd /work/debs; dpkg-scanpackages -m . > Packages 2>/dev/null)
  own=("deb [trusted=yes] copy:/work/debs ./")
fi
mmdebstrap --mode=root --variant=minbase --aptopt='APT::Install-Recommends "false"' \
  --include="$packages" \
  --dpkgopt='path-exclude=/usr/share/man/*' --dpkgopt='path-exclude=/usr/share/locale/*' \
  --dpkgopt='path-exclude=/usr/share/doc/*' --dpkgopt='path-include=/usr/share/doc/*/copyright' \
  --dpkgopt='path-exclude=/usr/share/fonts/opentype/inter/*' --dpkgopt='path-include=/usr/share/fonts/opentype/inter/Inter-[RMS]e*.otf' \
  --setup-hook='mkdir -p "$1/etc/apt/preferences.d"; cp /work/newer "$1/etc/apt/preferences.d/newer"' \
  --customize-hook='cp -a --no-preserve=ownership /src/files/. "$1/"' \
  --customize-hook='chroot "$1" env THINCLIENT_IMAGE_BUILD=1 bash /usr/lib/thinclient/setup' \
  trixie /work/root "deb https://deb.debian.org/debian trixie $parts" "deb https://deb.debian.org/debian trixie-updates $parts" \
  "deb https://deb.debian.org/debian trixie-backports $parts" "deb https://security.debian.org/debian-security trixie-security $parts" \
  "deb https://deb.debian.org/debian sid main" "deb https://deb.debian.org/debian experimental main" "${own[@]}"
echo "$version" > /work/root/etc/thinclient-version
rm -f /work/root/etc/apt/sources.list.d/*debs* 2>/dev/null || true; grep -rl '/work/debs' /work/root/etc/apt 2>/dev/null | xargs -r sed -i '/\/work\/debs/d'
chroot /work/root dpkg-query -W -f '${Package} ${Version}\n' 'linux-image-7*' 'linux-image-8*' freerdp3-x11 libgl1-mesa-dri firmware-misc-nonfree pipewire 2>/dev/null | grep -v ' $' || true
cp /work/root/boot/vmlinuz-* /out/.vmlinuz.new
cp /work/root/boot/initrd.img-* /out/.initrd.img.new
cp /work/root/usr/lib/shim/shimx64.efi.signed /out/.shimx64.efi.new
# left out: the kernel (already apart), apt's leftovers, keys that must be made on the PC itself, and firmware for Wi-Fi (they start by cable)
mksquashfs /work/root /work/root.squashfs -comp zstd -Xcompression-level 15 -b 1M -noappend -quiet -no-progress \
  -wildcards -e 'boot/*' 'var/cache/apt/*' 'var/lib/apt/lists/*' 'etc/ssh/ssh_host_*' 'usr/lib/thinclient/setup' \
  'usr/lib/firmware/rtw8*' 'usr/lib/firmware/rtlwifi' 'usr/lib/firmware/nxp' 'usr/lib/firmware/amdnpu' 'usr/lib/firmware/ti'
cp /work/root.squashfs /out/.root.squashfs.new
echo "$version" > /out/.version.new
for f in vmlinuz initrd.img shimx64.efi root.squashfs version; do
  chmod 644 "/out/.$f.new"; chown "$OWNER" "/out/.$f.new"; mv -f "/out/.$f.new" "/out/$f"
done
echo "image $version ready"
