# Security design

AirMesh has no server and no accounts. Trust is established directly
between the two devices, and every production connection is encrypted.

## Device identity

Each install generates an EC P-256 key pair inside the Android Keystore
(alias `airmesh-device-identity`) with a self-signed certificate. The
private key is non-exportable: it is used through Keystore-backed TLS key
managers and never read into app memory as key material, never written to
DataStore/Room, and never logged.

The public identity is the SHA-256 fingerprint of the X.509
SubjectPublicKeyInfo encoding. Display names, MAC addresses and Wi-Fi
Direct device IDs are display/connection information only — they are never
treated as identities.

If the Keystore entry is lost (factory reset, cleared app data on some
devices), a new identity is generated. Peers then see an identity change
and must explicitly re-pair; trust is never transferred silently.

## Encrypted transport

Production connections are mutually-authenticated TLS over the Wi-Fi Direct
TCP socket (`SecurePeerTransport`):

- Both sides present their device certificate; the group owner requires
  client authentication (`needClientAuth`).
- TLS 1.3 is preferred, TLS 1.2 is the floor. Nothing older is offered.
- There is no plaintext mode and no downgrade path. The plain TCP
  transport exists only for isolated tests and is never bound in
  production dependency injection.
- `PinnedTrustManager` validates the peer certificate shape (single
  self-signed leaf, currently valid) and captures its public-key
  fingerprint. When an expected fingerprint is supplied, a mismatch
  aborts the handshake. AirMesh peers are not Web PKI hosts, so there is
  no CA chain to validate; trust comes from fingerprint pinning, below.
  This is not a trust-all manager, and certificate verification is never
  disabled.

Encryption alone does not authorise file transfer. Payload moves only when
the presented fingerprint is trusted (pinned or pairing-approved) **and**
the receiver explicitly accepts the transfer offer.

## Authenticated pairing

After the TLS handshake and protocol HELLO, the presented fingerprint is
evaluated against stored trust (`TrustEvaluator`):

- **Trusted** — fingerprint is pinned. The session is authenticated
  immediately; last-connected time and display name are refreshed.
- **Unknown** — never paired. A pairing dialog shows a short
  authentication string (SAS) and the full fingerprint. No payload moves
  until the user confirms the code matches the other device and taps
  Trust, which pins the fingerprint in Room.
- **Identity changed** — the peer claims a trusted device's display name
  but presents a different key. The dialog warns explicitly; approving
  re-pairs and replaces the old trust record, declining ends the session.
  A changed key is never accepted silently.

The pairing code is derived from both devices' public keys
(`PairingCode`, SHA-256 over a domain separator and the canonically
ordered keys, 48 bits shown as `xxxx-xxxx-xxxx`). It is cryptographically
bound to the TLS session identities: a man-in-the-middle substituting its
own key produces different codes on the two screens. Both sides derive the
identical code regardless of who initiated.

A QR payload format (`airmesh://pair?v=1&fp=<fingerprint>&name=<name>`,
strictly parsed by `PairingPayload`) is defined for out-of-band fingerprint
verification. Camera scanning UI is not part of this milestone; the SAS
comparison is the shipped verification mechanism.

Trusted devices can be listed and removed in Settings → Trusted devices.
Removing trust revokes the pin: the device must pair again. Re-pairing a
changed identity replaces the old record only after explicit approval.

## Hardening

- Receiver consent is mandatory: no payload byte moves before explicit
  acceptance, and payload frames arriving before acceptance are not routed
  to the engine.
- All peer data is validated before allocation: frame lengths are checked
  from the header, message fields are strictly decoded, file metadata
  (name, size, MIME, digest) is validated before the consent dialog, and
  chunk offsets/sizes are checked per chunk.
- Received names are sanitised; path traversal and overwrites are
  prevented; bytes land in app-controlled staging and are published only
  after SHA-256 verification. Received files are never executed or opened
  automatically.
- Storage exhaustion is checked before acceptance (offer total vs
  available bytes) and bounded buffers/backpressure cap memory use.
- Duplicate transfer IDs within a session are rejected.
- One active transfer at a time; concurrent offers are rejected with a
  clear reason rather than queued silently.
- Sensitive material is not logged: no keys, no file contents, no
  fingerprints beyond what the pairing/trusted-devices UI shows the user.
- `SecureRandom` is used where randomness is required (certificate
  serials; session/transfer IDs are random UUIDs). No custom cryptographic
  primitives anywhere: TLS, SHA-256 and EC keys are platform APIs.

## Background execution and recovery

- Transfers run in an app-scoped coordinator, independent of the current
  Compose screen. A `dataSync` foreground service (started only from
  user-initiated send/accept actions) keeps the process alive in the
  background and shows a notification with real progress and a Cancel
  action wired to the same cancellation path as the in-app button. A
  completion/error notification is posted at the terminal state.
- WorkManager is used for deferred maintenance only: a daily worker
  deletes abandoned receiving-staging files older than 24 hours (never
  following symlinks out of the staging root). It never runs transfers.
- Resumption is **not** supported. If a transfer is interrupted
  (disconnect, cancel, process death), partial data is discarded, history
  records the failure honestly, and the user restarts from the beginning.
  Sessions left non-terminal by process death are marked failed on next
  launch. No pause/resume is claimed anywhere in the UI.

## Verification status

- JVM tests cover fingerprint/SAS/QR-payload/trust evaluation, the pinned
  trust manager (pin match, pin mismatch abort, malformed chains), and a
  real mutual-TLS handshake with data transfer over in-memory SSLEngine
  buffers using the production TLS context factory.
- A loopback-socket mutual-TLS test exists for normal machines/CI; the
  build VM intercepts Java TCP, so it cannot run there.
- Physical two-device pairing/transfer over Wi-Fi Direct is **not yet
  verified** and is never claimed from JVM results. No end-to-end security
  claim is made until that verification happens.

## Security audit checklist

Checked against the codebase (grep + tests), not a professional audit:

- [x] No hardcoded keys or secrets; identity generated in Keystore.
- [x] No trust-all TrustManager; only `PinnedTrustManager`, mismatch aborts.
- [x] No plaintext production path or silent downgrade; plain TCP is
      test-only and never bound in production DI.
- [x] Authenticated pairing before payload; changed identities warn and
      require explicit re-pair; trust revocation removes the pin.
- [x] Explicit receiver acceptance per offer; no payload before consent.
- [x] Bounded frames validated before allocation; metadata, offsets,
      sizes and digests validated; duplicate transfer IDs rejected.
- [x] Sanitised file names, traversal/overwrite prevention, storage
      headroom checks, staging in app-controlled storage, publish only
      after SHA-256 verification, received files never auto-executed.
- [x] No credentials or key material in logs (no production logging of
      peer data); SecureRandom for crypto randomness; no custom crypto.
- [ ] Physical two-device verification of pairing/encryption: pending.
- [ ] QR camera scanning UI: not implemented (payload format defined;
      key-bound code comparison is the shipped verification).
- [ ] Resumption after interruption: not supported; restart only.
