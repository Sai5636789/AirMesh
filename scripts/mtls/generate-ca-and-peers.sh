#!/usr/bin/env bash
# Local X.509 CA + server/client peer certificates for mTLS testing.
# EC P-256, matching the Android app's device-identity curve (docs/security.md).
# Usage: scripts/mtls/generate-ca-and-peers.sh [output-dir]   (default ./mtls-certs)
# Generated private keys are secrets: keep them out of source control.
set -euo pipefail
out="${1:-mtls-certs}"; mkdir -p "$out"; cd "$out"
days=365
openssl ecparam -genkey -name prime256v1 -noout -out ca-key.pem
openssl req -new -x509 -key ca-key.pem -out ca.pem -days "$days" \
  -subj "/CN=AirMesh Local Test CA" \
  -addext "basicConstraints=critical,CA:TRUE" -addext "keyUsage=critical,keyCertSign,cRLSign"
for peer in server client; do
  openssl ecparam -genkey -name prime256v1 -noout -out "$peer-key.pem"
  openssl req -new -key "$peer-key.pem" -out "$peer.csr" -subj "/CN=airmesh-$peer"
  printf 'subjectAltName=DNS:localhost,IP:127.0.0.1\nextendedKeyUsage=serverAuth,clientAuth\nbasicConstraints=CA:FALSE\n' > "$peer.ext"
  openssl x509 -req -in "$peer.csr" -CA ca.pem -CAkey ca-key.pem -CAcreateserial \
    -out "$peer.pem" -days "$days" -extfile "$peer.ext"
  rm -f "$peer.csr" "$peer.ext"
done
chmod 600 ca-key.pem server-key.pem client-key.pem
openssl verify -CAfile ca.pem server.pem client.pem
for c in ca.pem server.pem client.pem; do
  echo "$c  $(openssl x509 -in "$c" -noout -fingerprint -sha256)"
done
echo "certs in $out -- private keys are secrets, do not commit them"
