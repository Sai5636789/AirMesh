# AirMesh — Progress

## Foundation, architecture and UI

Status: built and verified locally (see verification below). Emulator launch
and physical-device checks are pending a Mac / physical Android devices —
the build VM has no KVM, so no emulator can run there.

Built:
- Gradle Kotlin DSL project, version catalog, single app module with logical
  packages (core / domain / data / presentation), Hilt DI, MVVM with
  immutable UI state, StateFlow screens, SharedFlow events.
- Domain models for devices, peer identity, connection/transfer sessions,
  file metadata/chunks, progress, results, trusted devices, typed errors,
  and the connection/transfer state machines.
- Room schema v1: transfer sessions, transfer files, transfer attempts,
  trusted devices; DAOs with Flow observation; repository implementations.
- DataStore settings: display name, theme, notifications, discovery,
  save-to-downloads. No cryptographic material in DataStore.
- Compose Material 3 UI: Home, Nearby, File selection (real SAF picker with
  real metadata), Transfer detail, History with filters, Trusted devices,
  Settings; bottom navigation; dark/light themes; previews. Production
  screens show real data or honest empty states — no fabricated devices or
  progress. The Nearby Connect action is disabled until the transport
  milestone rather than pretending to connect.
- Real Wi-Fi Direct discovery (WifiP2pManager): peer discovery, broadcast
  receiver lifecycle, deduplicated peer list, honest failure states.
- Version-aware permission manager (NEARBY_WIFI_DEVICES on API 33+, fine
  location below, POST_NOTIFICATIONS on API 33+) with rationale UI and
  graceful denial handling.

Verification: recorded below after the run.

Verification (build VM, 2026-12-12):
- Toolchain installed persistently under the home directory: Temurin JDK
  17.0.21, Android SDK platform 35 + build-tools 35.0.0 + platform-tools
  (fetched as direct archives because sdkmanager's Java networking is
  blocked in this VM), Gradle 8.11.1. Wrapper files are committed, so
  `./gradlew` works on a normal machine.
- BLOCKER in this VM: Java processes cannot open TCP connections here
  (sandbox policy: "Other TCP connections is turned off for this
  assistant"). Gradle always forks a daemon and talks to it over a
  loopback socket, and dependency downloads also run in the daemon JVM,
  so `./gradlew assembleDebug`, `testDebugUnitTest`, `lintDebug` and
  Paparazzi recording cannot run in this VM. This needs the user to set
  Manage permissions -> Direct network protocols -> Other TCP connections
  to Ask (then approve), or a build on the Mac.
- Fallback verification actually run: all 36 Kotlin source files (main +
  test) compiled cleanly with the Kotlin 2.0.21 compiler and the Compose
  compiler plugin against the real dependency jars (fetched with curl,
  222 artifacts resolved) and android.jar API 35 — 0 errors, 0 warnings,
  272 class files. Annotation processing (Hilt/Room code generation) was
  not part of this manual compile.
- Pure JVM unit tests actually run: 14/14 passed (permission rules,
  metadata validation + name sanitisation, formatters/progress,
  Home/History ViewModels with MockK). This caught and fixed a real test
  bug (StateFlow WhileSubscribed needs a collector).
- Written but NOT run in this VM (need Gradle/Android runtime): Room and
  DataStore Robolectric tests, Paparazzi screenshot tests for Home,
  Nearby, File selection, Transfer, History, Trusted devices, Settings.
- APK: not produced in this VM (Gradle blocker above). Emulator launch,
  physical-device and Wi-Fi Direct verification: pending Mac/devices.

## Wi-Fi Direct connection and networking protocol

Built:
- Dedicated `WifiDirectManager`: channel lifecycle, broadcast handling
  (state/peers/connection/this-device/discovery), deduplicated discovery,
  real connection requests, group-formation reporting, group-owner
  identification, cancel/disconnect/group removal, permission-revocation and
  Wi-Fi-off handling, generation tokens so stale callbacks cannot update a
  newer attempt.
- Connection state machine with validated transitions
  (IDLE → DISCOVERING → DEVICE_FOUND → CONNECTING → GROUP_FORMED →
  SOCKET_CONNECTING → AUTHENTICATING → CONNECTED → DISCONNECTING →
  DISCONNECTED, FAILED from active states), exposed via StateFlow.
- Versioned binary protocol v1: length-prefixed framing (magic, version,
  type, flags, session/transfer UUIDs, payload length validated before
  allocation), all 14 message types (HELLO, HELLO_ACK, PAIRING_REQUIRED,
  TRANSFER_OFFER/ACCEPT/REJECT, FILE_METADATA, FILE_CHUNK, FILE_COMPLETE,
  TRANSFER_COMPLETE, TRANSFER_CANCEL, TRANSFER_ERROR, PING, PONG), strict
  field validation, no Java object serialization. See docs/protocol.md.
- TCP transport abstraction: group owner listens on port 8988, the other
  device connects (with brief retry while the owner's socket starts);
  connect/read/accept timeouts, bounded buffers, framed send/receive,
  cancellation that closes the blocking socket, structured cleanup. The
  same transport serves loopback/same-LAN tests without simulating
  discovery. See docs/networking.md.
- Handshake with version/capability negotiation. It is unauthenticated
  until pairing/TLS: the UI states pairing is required before transfer,
  incoming offers are rejected, and no file payload moves yet.
- Nearby UI on real connection state: Connect performs the real Wi-Fi
  Direct flow, connecting/connected banner with Cancel/Disconnect, honest
  status and error text. Home reflects connecting/connected peer.

Verification (build VM, 2026-12-15):
- Full Kotlin compile of all 45 repository source files (main + test) plus
  a generated BuildConfig stub, Kotlin 2.0.21 + Compose compiler plugin
  against the real dependency jars and android.jar API 35: 0 errors,
  0 warnings, 376 class files. Hilt/Room annotation processing is not part
  of this manual compile (Gradle still cannot run in this VM — Java TCP is
  intercepted by the sandbox, breaking the Gradle daemon channel).
- JVM unit tests run: 29/31 passed. The 14 foundation tests still pass;
  new coverage: protocol codec round-trips for all 14 message types,
  malformed magic/version/type/flags, oversized-length rejection from the
  header, truncation, trailing bytes, invalid offer totals, path-traversal
  names (8), state machine + generation guard (4), handshake over in-memory
  channels (2), accept-cancellation closing the listening socket (1).
- Attempted but blocked by sandbox TCP interception (client connect()
  succeeds to an interceptor even for a closed port; the local server never
  accepts): loopback handshake/ping-pong and closed-port failure tests (2).
  They are written for a normal machine/CI and are not claimed as passing.
- Written but not run (need Gradle/Android runtime): Room/DataStore
  Robolectric tests, Paparazzi screenshots. APK/Lint not produced here.
- Physical Wi-Fi Direct discovery, group formation and peer connection:
  pending two Android devices; never claimed from JVM results.

## File transfer engine

Built:
- Consent-first negotiation over the framed protocol: validated
  TRANSFER_OFFER, explicit receiver accept/reject, no payload byte before
  acceptance, partial-accept support, mutual TRANSFER_COMPLETE
  acknowledgement after receiver verification.
- Chunked streaming engine (default 64 KiB, protocol-bounded), sequential
  multiple files, end-to-end backpressure through a bounded inbox channel,
  cancellation from either side, idle/offer timeouts, real progress with
  smoothed throughput and honest ETA from a monotonic clock.
- Sender preparation: SAF metadata via ContentResolver, streaming size +
  SHA-256, staging for providers without a reliable size, configurable
  maximum file size, changed-file detection.
- Safe receiving: offer validation (metadata, digest present, storage
  headroom) before the consent dialog, temporary app-controlled storage,
  sanitised names, path-traversal/overwrite prevention, per-chunk offset
  and size checks, SHA-256 verification before publishing to MediaStore
  Downloads (`Download/AirMesh`) or app-specific storage, discard of
  failed/cancelled/interrupted partials.
- Transfer state machine with validated transitions (PAUSED never exposed
  until resumption exists), Room persistence of sessions, per-file results
  and attempts with throttled progress checkpoints; history records real
  outcomes including declines and preparation failures.
- UI wired to live engine state: send action with pairing gate, global
  incoming-request consent dialog, transfer screen with live progress,
  speed, ETA, current file and working cancel.
- Security boundary: the session is still unauthenticated, so the
  production coordinator refuses payload in both directions (sends
  declined with a clear message, offers rejected) until pairing/TLS
  lands. The engine is verified in isolated tests only.
- A peer cancel/error mid-stream ends the session: the peer has stopped
  reading payload, in-flight frames cannot be resynchronised, and closing
  the connection unblocks a wedged chunk write.

Verification (build VM, 2026-12-16):
- Full Kotlin compile of all 64 repository source files (main + test)
  plus a generated BuildConfig stub, Kotlin 2.0.21 + Compose compiler
  plugin against the real dependency jars and android.jar API 35:
  0 errors, 0 warnings, 568 class files. Hilt/Room annotation processing
  is not part of this manual compile (Gradle still cannot run in this
  VM — Java TCP is intercepted by the sandbox).
- JVM tests run: 58 passed. All 29 previously runnable tests still pass;
  new coverage: transfer state machine (4), progress/ETA/throttling (4),
  SHA-256 (3), receiving store publish/unique-name/traversal/discard (4),
  outgoing preparation incl. unknown-size staging and limits (4), engine
  over real framed bytes on in-memory pipes — empty/small/multi-chunk/
  multi-file verified transfer, rejection moves no payload, receiver
  cancellation, corrupted-payload integrity failure on both sides,
  interrupted connection cleanup, wrong-offset protocol violation, offer
  validation (7), coordinator gate/consent/decline/history end to end (3).
  Verification caught and fixed two real bugs: a false "file grew" error
  after peer-cancel, and a sender wedge when the peer stops reading.
- Attempted but blocked by sandbox TCP interception (client connect goes
  to an interceptor; the local server accept times out): loopback
  handshake/ping-pong, closed-port failure, and the new full loopback
  socket transfer test (3). Written for a normal machine/CI, not claimed.
- Written but not run (need Gradle/Android runtime): Room/DataStore
  Robolectric tests, Paparazzi screenshots. APK/Lint not produced here.
- Physical device-to-device transfer over Wi-Fi Direct: pending two
  Android devices and the pairing milestone; never claimed from JVM
  results.

## Security, background transfers and recovery

Built:
- Android Keystore device identity: EC P-256 key pair generated in the
  Keystore with a self-signed certificate; private key non-exportable,
  never in DataStore/Room/logs. Public identity is the SHA-256 fingerprint
  of the encoded public key; names/MAC/Wi-Fi Direct IDs are never
  identities.
- Mutually-authenticated TLS production transport (`SecurePeerTransport`):
  both sides present device certificates, group owner requires client
  auth, TLS 1.3 preferred with TLS 1.2 floor, no plaintext mode or
  downgrade. The plain TCP transport remains test-only and is never bound
  in production DI. `PinnedTrustManager` validates the single self-signed
  leaf, captures its fingerprint, and aborts on pin mismatch — no
  trust-all, no disabled verification.
- Authenticated pairing: after TLS + HELLO, the presented fingerprint is
  evaluated against Room-pinned trust. Trusted peers authenticate
  immediately (last-connected refreshed). Unknown identities get a global
  pairing dialog with a short authentication string derived from both
  public keys (bound to the session identities; a substituted key yields
  different codes) plus the full fingerprint; payload stays refused until
  explicit approval pins the fingerprint. A trusted name with a changed
  key warns explicitly and re-pairing replaces the old record only on
  approval. QR payload encode/strict-parse is defined for out-of-band
  fingerprint verification; camera scanning UI is not in this milestone.
- Trusted devices persist in Room; list/remove (revokes trust) in
  Settings, re-pair via the pairing dialog.
- Payload gate wired end to end: the coordinator allows payload only over
  an authenticated session (TLS + pinned/approved identity) and still
  requires explicit receiver acceptance per offer. Duplicate transfer IDs
  in a session are rejected. Existing hardening (bounded frames, metadata
  validation, traversal/overwrite prevention, storage checks, offset
  checks, SHA-256 before publish) is unchanged.
- Foreground service (`dataSync`, started only from send/accept user
  actions): background continuation, persistent notification with real
  progress (percent, bytes, speed), Cancel action on the same path as the
  in-app button, completion/error notification, self-stop at terminal
  state. The engine lives in the app-scoped coordinator, independent of
  the Compose screen.
- WorkManager deferred maintenance only: daily cleanup of abandoned
  receiving-staging files older than 24 hours, never following symlinks
  out of the staging root. Never used to run transfers.
- Recovery: resumption is not supported. Interrupted transfers discard
  partials, history records the failure, sessions left non-terminal by
  process death are marked failed on next launch, and the user restarts
  from the beginning. No pause/resume is claimed. See docs/security.md.

Verification (build VM, 2026-12-17):
- Full Kotlin compile of all 75 repository source files (main + test)
  plus a generated BuildConfig stub, Kotlin 2.0.21 + Compose compiler
  plugin against the real dependency jars and android.jar API 35:
  0 errors, 0 warnings, 637 class files. Hilt/Room annotation processing
  is not part of this manual compile (Gradle still cannot run in this
  VM — Java TCP is intercepted by the sandbox).
- JVM tests run: 70 passed. All 58 previously runnable tests still pass;
  new coverage: fingerprint stability/format, pairing-code symmetry and
  middleman-substitution mismatch, self-pairing refusal, QR payload
  round-trip + malformed rejection, trust evaluation incl. changed
  identity (6), real mutual-TLS handshake with data over in-memory
  SSLEngine buffers using the production TLS factory, pin-mismatch abort,
  first-contact identity capture with matching pairing codes, malformed
  chain rejection, TLS protocol floor (5), staging cleanup incl.
  empty-directory pruning and missing root (2).
- Attempted but blocked by sandbox TCP interception: loopback handshake/
  ping-pong, closed-port failure, full loopback socket transfer, and the
  new loopback mutual-TLS socket test (4). Written for a normal
  machine/CI, not claimed.
- Written but not run (need Gradle/Android runtime): Room/DataStore
  Robolectric tests, Paparazzi screenshots. APK/Lint not produced here.
- Physical two-device pairing and transfer over Wi-Fi Direct: pending two
  Android devices; never claimed from JVM results. No end-to-end security
  claim until that verification happens.

## Polish, benchmarking and release readiness

Built:
- Functionality audit: no dead buttons, TODOs, fake devices/progress or
  placeholder states found; icon buttons already carry content
  descriptions, decorative icons sit beside text labels. Added transfer
  progress semantics for screen readers and haptic confirmation on
  pairing approval and incoming-offer acceptance.
- Benchmark harness (`TransferBenchmark`, test sources): real engine,
  protocol, streaming I/O and SHA-256 over in-memory pipes, deterministic
  streamed source files, decimal MB/s, warm-up run, CSV output. Matrix
  1/10/50/100 MB x 16/64/256 KiB chunks (1 MiB exceeds the protocol's
  256 KiB bounded-frame cap by design). Results and research evaluation
  in docs/benchmarking.md.
- Documentation completed: architecture, database, background-execution,
  benchmarking, testing (incl. 20-step physical-device checklist,
  pending) and troubleshooting docs added; security audit checklist
  appended to docs/security.md; README updated with actual results.
- CI workflow (tests, Lint, debug APK + artifact upload) is ready in
  `.github/workflows/ci.yml` for manual addition; physical Wi-Fi Direct
  tests are deliberately not in CI.

Verification (build VM, 2026-12-18):
- Full Kotlin compile of all 77 repository source files (main + test)
  plus a generated BuildConfig stub, Kotlin 2.0.21 + Compose compiler
  plugin against the real dependency jars and android.jar API 35:
  0 errors, 0 warnings, 647 class files.
- JVM tests run: 72 passed (70 previous + benchmark throughput math and
  a small verified benchmark transfer).
- Benchmarks actually run (in-memory pipes, host JVM, single trial per
  cell, all 12 transfers SHA-256 verified): 100 MB in 1778 ms at
  16 KiB chunks (56.2 MB/s), 373 ms at 64 KiB (268.1 MB/s), 355 ms at
  256 KiB (281.7 MB/s); SHA-256 prep/re-check ~125 ms per 100 MB.
  These measure engine/protocol/host-disk cost only — not Wi-Fi Direct,
  socket, TLS or device throughput. Full table in docs/benchmarking.md.
- APK: `./gradlew assembleDebug` attempted and still blocked in this VM
  (Gradle daemon Java TCP interception); no APK produced here. Build on
  a normal machine or via CI; install with
  `adb install -r app/build/outputs/apk/debug/app-debug.apk`.
- Attempted but blocked by sandbox TCP interception: loopback socket
  tests (4). Written for a normal machine/CI, not claimed.
- Written but not run (need Gradle/Android runtime): Room/DataStore
  Robolectric tests, Paparazzi screenshots, Lint.
- Physical two-device discovery/pairing/transfer/background behaviour:
  pending two Android devices (checklist in docs/testing.md); never
  claimed from JVM results. No end-to-end security claim until then.
