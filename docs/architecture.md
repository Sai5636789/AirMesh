# Architecture

Single Gradle module, logical packages, MVVM + repository pattern, Hilt DI,
coroutines with structured concurrency, StateFlow UI state.

```mermaid
flowchart TD
  UI[Compose screens + dialogs] --> VM[ViewModels]
  VM --> UC[Use cases]
  UC --> RI[Repository interfaces]
  RI --> COORD[TransferCoordinator]
  RI --> ROOM[(Room: history, trusted devices)]
  RI --> DS[(DataStore: settings)]
  COORD --> ENG[FileTransferEngine]
  COORD --> SESS[PeerSessionManager]
  SESS --> TLS[SecurePeerTransport - mutual TLS]
  SESS --> WFD[WifiDirectManager]
  ENG --> PROTO[Protocol v1 codec]
  TLS --> PROTO
```

- `presentation/` — Compose Material 3 screens (Home, Nearby, File
  selection, Transfer, History, Trusted devices, Settings), pairing and
  incoming-offer dialogs. Screens render real state or honest empty states.
- `domain/` — repository interfaces and use cases.
- `data/` — Wi-Fi Direct, session management, Room/DataStore/SAF
  implementations, Keystore identity, transfer coordinator.
- `core/` — protocol, transport, security (identity, pinned trust),
  transfer engine, database schema, design system, pure helpers. Core code
  has no Android UI dependencies and is JVM-testable.
- `services/` — foreground transfer service, WorkManager maintenance.

The transfer engine lives in the app-scoped coordinator, independent of
any Compose screen, so rotation/navigation/backgrounding do not interrupt
a transfer. Progress is throttled before reaching UI and notifications.
