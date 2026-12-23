#!/usr/bin/env bash
# Build a .deb staging tree from the compiled companion binary.
# Usage: packaging/build-deb.sh [output.deb]   (run from companion/)
set -euo pipefail
cd "$(dirname "$0")/.."
out="${1:-airmesh-companion_0.1.0_amd64.deb}"
make -s airmesh-companion
stage="$(mktemp -d)"; trap 'rm -rf "$stage"' EXIT
chmod 755 "$stage"  # mktemp is 700; dpkg-deb requires 0755..0775
install -Dm755 airmesh-companion "$stage/usr/bin/airmesh-companion"
install -Dm644 systemd/airmesh-companion.service "$stage/lib/systemd/system/airmesh-companion.service"
install -Dm644 packaging/companion.conf "$stage/etc/airmesh/companion.conf"
install -Dm755 ../scripts/airmesh-diagnose.sh "$stage/usr/bin/airmesh-diagnose"
mkdir -p "$stage/DEBIAN"
chmod 755 "$stage/DEBIAN"
cp packaging/debian/control "$stage/DEBIAN/control"
dpkg-deb --build --root-owner-group "$stage" "$out"
echo "built $out"
dpkg-deb --info "$out" | head -n 20
