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
