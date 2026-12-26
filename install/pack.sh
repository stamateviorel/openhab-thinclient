#!/usr/bin/env bash
# ./pack.sh <add-on jar> <image folder> <output folder>: everything the openHAB machine needs, with checksums.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd); jar=$1 image=$2 out=$3
mkdir -p "$out/image"
install -m 755 "$here/install.sh" "$here/update.sh" "$here/look.sh" "$here/grow.sh" "$here/thinclient-net" "$out/"
install -m 644 "$jar" "$here/image.sh" "$out/"
if [ -f "$here/start.json" ]; then install -m 644 "$here/start.json" "$out/"; else rm -f "$out/start.json"; fi  # your own PCs, see start.example.json
for f in vmlinuz initrd.img shimx64.efi root.squashfs version; do install -m 644 "$image/$f" "$out/image/"; done
cd "$out"; sha256sum install.sh update.sh look.sh grow.sh image.sh thinclient-net ./*.jar image/* $(ls start.json 2>/dev/null) > SHA256SUMS; du -sh .
