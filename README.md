# AirMesh — Secure Offline Peer-to-Peer File Transfer

AirMesh is a native Android application for exchanging files directly between
nearby devices — no internet, no backend, no cloud. Devices discover each
other over Wi-Fi Direct, pair with authenticated identity verification,
transfer files in bounded chunks over an encrypted channel, verify SHA-256
integrity, and keep a local transfer history.

Inspired by AirDrop, Quick Share and LocalSend; built as a master's-level
portfolio project in native Android, mobile networking and applied security.

## Status

Foundation, networking, transfer-engine and security milestones complete:
architecture, persistence, settings, design system, all primary screens,
real Wi-Fi Direct discovery and connection/group formation, a versioned
framed binary protocol, mutually-authenticated TLS transport with
Keystore device identity and pairing-code verification, trusted-device
pinning, version-aware permissions, a chunked streaming transfer engine
with consent-first negotiation, SHA-256 verification, safe receiving
storage and real progress, a foreground service with progress/cancel
notifications, and WorkManager maintenance cleanup. See PROGRESS.md and
docs/security.md for exactly what is built and verified, and what is not
yet (physical two-device verification).

Nothing in the production UI is simulated: nearby devices come from the
platform, file metadata comes from the Storage Access Framework, and history
comes from the local database.

## Technology stack

- Kotlin, Jetpack Compose, Material 3, Navigation Compose
- MVVM + Clean Architecture, Repository pattern, Hilt, Coroutines,
  StateFlow/SharedFlow, structured concurrency
- Room (transfer history, trusted devices), DataStore (settings)
- Wi-Fi Direct (WifiP2pManager), TCP/TLS sockets, SHA-256 integrity,
  Android Keystore identity, fingerprint pinning, WorkManager maintenance
- JUnit, MockK, Coroutines Test, Robolectric, Paparazzi screenshot tests,
  Android Lint

## Architecture

```
Compose UI → ViewModels + StateFlow → Use Cases → Repository interfaces
  → Data/infrastructure (Wi-Fi Direct, transport, Room, DataStore, SAF)
```

Single Gradle module with logical packages (`core`, `domain`, `data`,
`presentation`) to keep builds fast on an 8 GB machine.

## Build

Requirements: JDK 17, Android SDK platform 35 + build-tools 35.0.0.

```bash
./gradlew assembleDebug        # debug APK
./gradlew testDebugUnitTest    # unit + screenshot tests
./gradlew lintDebug            # Android Lint
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

minSdk 29 (Android 10): scoped storage by default and stable Wi-Fi Direct
APIs; targetSdk/compileSdk 35.

## Permissions

- `NEARBY_WIFI_DEVICES` (API 33+, never for location) or
  `ACCESS_FINE_LOCATION` (API 29–32) — required by Android for Wi-Fi Direct
  discovery results. Location is never tracked or stored.
- `POST_NOTIFICATIONS` (API 33+) — transfer progress notifications.
- `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_DATA_SYNC` — background
  transfer continuation with progress/cancel notification.
- No background location, no unrestricted storage access. Files are picked
  through the system document picker (Storage Access Framework).

## Known limitations

- Physical Wi-Fi Direct behaviour must be verified on real devices; JVM and
  emulator results do not prove it.
- Interrupted transfers restart from the beginning; resumption is not
  supported and partial data is discarded.
- QR camera scanning is not implemented; pairing verification uses the
  key-bound code shown on both devices (QR payload format is defined).
