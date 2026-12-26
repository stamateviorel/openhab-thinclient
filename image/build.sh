#!/usr/bin/env bash
# Builds the Linux the thin clients run in memory: vmlinuz, initrd.img, root.squashfs, shimx64.efi, version.
#   ./build.sh [output folder]        (default: ../out/image)
# Everything happens in a throwaway container, in memory; it needs about 5 GB of it for a few minutes.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
out=${1:-$here/../out/image}
mkdir -p "$out"; out=$(cd "$out" && pwd)
debs=${DEBS:-$here/../out/debs}; mkdir -p "$debs"; debs=$(cd "$debs" && pwd)  # what freerdp.sh made; empty = Debian's FreeRDP
docker run --rm --name nn-thinclient-image --cap-add SYS_ADMIN --security-opt apparmor=unconfined \
  --tmpfs /work:exec,dev,suid,size=6g --tmpfs /var/cache/apt:size=600m --cpus "${CPUS:-6}" \
  -v "$here":/src:ro -v "$out":/out -v "$debs":/debs:ro -e OWNER="$(id -u):$(id -g)" debian:trixie-slim bash /src/inside.sh
ls -la "$out"
