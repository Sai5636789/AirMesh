# Background execution

- `TransferForegroundService` (`dataSync` type,
  `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_DATA_SYNC` permissions) is
  started only from user-initiated send/accept actions, as Android
  requires. It shows a persistent notification with real progress
  (percent, bytes, speed) and a Cancel action that takes the same path as
  the in-app button, posts a completion/error notification, and stops
  itself at terminal state.
- The engine is app-scoped, so backgrounding, screen-off, rotation and
  navigation do not cancel a transfer in supported scenarios.
- WorkManager is used for deferred maintenance only: a daily cleanup of
  abandoned receiving-staging files older than 24 hours (symlink-safe).
  It never runs transfers.
- No wake locks are held indefinitely; discovery is lifecycle-aware and
  stops when leaving the Nearby flow.
- Interrupted transfers restart from the beginning; partial data is
  discarded and history records the failure. Resumption is not claimed.
