#!/usr/bin/env bash
# Generate throwaway local certs and run the mTLS loopback handshake test.
set -euo pipefail
cd "$(dirname "$0")/../.."
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
scripts/mtls/generate-ca-and-peers.sh "$tmp/certs" >/dev/null
python3 scripts/mtls/mtls_handshake.py "$tmp/certs"
