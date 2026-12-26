#!/usr/bin/env bash
# Builds a FreeRDP that Debian does not have yet, with Debian's own recipe, as packages for build.sh.
#   ./freerdp.sh [output folder]      (default: ../out/debs, where build.sh looks; empty that folder to go back to Debian's)
# The version is made lower than Debian's of the same number, so Debian's takes over by itself as soon as it exists.
set -euo pipefail
VERSION=3.35.0 SHA256=573106e98d0a5cc74d7321ac0966bc0a73a5e02f2c0acca72a2de30fbe39acb8
here=$(cd "$(dirname "$0")" && pwd)
out=${1:-$here/../out/debs}
mkdir -p "$out"; out=$(cd "$out" && pwd)
docker run --rm -i --name nn-thinclient-freerdp --tmpfs /work:exec,size=6g --cpus "${CPUS:-6}" -v "$out":/out \
  -e VERSION="$VERSION" -e SHA256="$SHA256" -e JOBS="${CPUS:-6}" -e OWNER="$(id -u):$(id -g)" debian:trixie-slim bash -s <<'IN'
set -euo pipefail
export DEBIAN_FRONTEND=noninteractive
echo force-unsafe-io > /etc/dpkg/dpkg.cfg.d/throwaway
for t in deb deb-src; do echo "$t https://deb.debian.org/debian trixie main"; echo "$t https://deb.debian.org/debian trixie-backports main"; done > /etc/apt/sources.list.d/more.list
sed -i 's/https/http/' /etc/apt/sources.list.d/more.list; apt-get -qq update
apt-get -qq install -y --no-install-recommends ca-certificates curl dpkg-dev devscripts quilt >/dev/null 2>&1
cd /work
apt-get -qq source --download-only freerdp3/trixie-backports >/dev/null 2>&1
curl -sSfL -o new.tar.gz "https://github.com/FreeRDP/FreeRDP/releases/download/$VERSION/freerdp-$VERSION.tar.gz"
echo "$SHA256  new.tar.gz" | sha256sum -c -
mkdir src; tar xf new.tar.gz -C src --strip-components=1; tar xf freerdp3_*.debian.tar.xz -C src; cd src
apt-get -qq build-dep -y --no-install-recommends -t trixie-backports . >/dev/null 2>&1
# Debian's patches as far as they still fit; one that no longer does is named
for p in $(grep -vE '^\s*(#|$)' debian/patches/series 2>/dev/null | cut -d' ' -f1); do
  if patch -p1 --dry-run -sf < "debian/patches/$p" >/dev/null; then patch -p1 -sf < "debian/patches/$p"; echo "patch $p"; else echo "PATCH LEFT OUT: $p"; fi
done
sed -i -E 's/-c[1-4]\b/-c0/g; s/(DPKG_GENSYMBOLS_CHECK_LEVEL *[:?]?= *)[1-4]/\10/' debian/rules  # new functions in the libraries are no error
rm -rf debian/patches; echo '3.0 (native)' > debian/source/format
DEBEMAIL=nobody@localhost DEBFULLNAME=thinclient dch -b -v "$VERSION-0nn1" -D trixie "The newest release, for the thin clients" 2>/dev/null; sed -i '1s/-0nn1/~nn1/' debian/changelog
DPKG_GENSYMBOLS_CHECK_LEVEL=0 DEB_BUILD_OPTIONS="nocheck nodoc noautodbgsym parallel=$JOBS" dpkg-buildpackage -b -uc -us > /work/build.log 2>&1 || { grep -nE 'error|Error|missing' /work/build.log | tail -30; tail -15 /work/build.log; exit 1; }
cd /work; rm -f /out/*.deb /out/Packages; cp ./*.deb /out/; cd /out; rm -f ./*-dev_*.deb; dpkg-scanpackages -m . > Packages 2>/dev/null
chown "$OWNER" ./*; ls -la; echo "freerdp $VERSION ready"
IN
