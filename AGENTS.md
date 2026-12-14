# AirMesh — Engineering Instructions

Permanent rules for everyone (human or agent) working in this repository.

- Inspect existing code before modifying it.
- Preserve working functionality; do not reinitialise the project between milestones.
- Use actual Android APIs. Never fabricate nearby devices, transfer progress,
  connection status, or benchmark results.
- No insecure production fallbacks (no plaintext transfer path, no trust-all
  TrustManager, no disabled certificate verification).
- Do not invent cryptographic algorithms; use established Android APIs.
- Validate all peer-provided data (names, sizes, MIME types, hashes, offsets)
  before allocating storage or processing payloads.
- Enforce receiver consent: no file payload moves before explicit acceptance.
- Bounded memory: stream files in chunks, never load whole files into memory.
- Structured concurrency; close sockets and file streams correctly.
- Respect Android permissions and lifecycle restrictions; request permissions
  only when needed and explain why.
- Secrets and signing keys stay outside source control.
- Run relevant tests after every milestone and record exact results in PROGRESS.md.
- Document incomplete features honestly; disable unfinished optional features
  rather than presenting them as working.
- Distinguish physical-device verification from emulator/loopback testing.
  Emulator or JVM results never prove Wi-Fi Direct behaviour.
- Feature-based names in commits, branches and issues; no milestone-number labels.
- Ask before destructive operations.
- Prioritise the working transfer pipeline over optional features.

## Environment notes

- Toolchain: JDK 17, Android SDK platform 35 / build-tools 35.0.0,
  Gradle 8.11.1 wrapper, AGP 8.7.3, Kotlin 2.0.21.
- minSdk 29, targetSdk/compileSdk 35.
- The build VM has no KVM: no emulator. UI is verified with Paparazzi JVM
  screenshot tests; emulator launch and physical Wi-Fi Direct verification
  happen on a Mac / physical devices.
