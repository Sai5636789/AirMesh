# X.509 / mTLS tooling (local test CA)

The Android app authenticates peers with self-signed EC P-256 device
certificates pinned by public-key fingerprint (docs/security.md) — there is
no CA in production. For desktop-side testing of the same primitives
(TLS 1.2 floor, mutual certificate presentation, rejection of
certificate-less peers), `scripts/mtls/` provides a throwaway local CA:

```sh
scripts/mtls/test-mtls.sh                      # generate + handshake test, cleans up
scripts/mtls/generate-ca-and-peers.sh mtls-certs   # keep certs for manual tests
python3 scripts/mtls/mtls_handshake.py mtls-certs
openssl s_server -accept 8443 -cert mtls-certs/server.pem -key mtls-certs/server-key.pem \
  -CAfile mtls-certs/ca.pem -Verify 1 -tls1_2
openssl s_client -connect 127.0.0.1:8443 -cert mtls-certs/client.pem \
  -key mtls-certs/client-key.pem -CAfile mtls-certs/ca.pem -verify_return_error
```

Certificates are EC P-256 (`prime256v1`, the app's curve), SAN
`DNS:localhost, IP:127.0.0.1`, EKU serverAuth+clientAuth, 365-day validity.
`mtls_handshake.py` verifies both directions over loopback and asserts a
client presenting no certificate is rejected — the same fail-closed shape as
the app's `needClientAuth` + pinned-fingerprint check, with CA verification
standing in for pinning.

Private keys generated here are secrets: the scripts chmod them 600, and they
must never be committed (`.gitignore` already covers key material patterns
used by the app; keep generated dirs out of the tree or delete them).
This tooling proves local X.509/mTLS configuration only — not Android
Keystore behaviour and not Wi-Fi Direct.
