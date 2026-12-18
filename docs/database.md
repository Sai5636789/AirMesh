# Database

Room schema v1 (`core/database`), no destructive migration fallback.

| Table | Contents |
| --- | --- |
| transfer_sessions | direction, peer name + verified fingerprint, state, totals, integrity, failure reason, timestamps, duration |
| transfer_files | per-file metadata, digest, saved URI, result |
| transfer_attempts | attempt history per session |
| trusted_devices | pinned SHA-256 fingerprint (primary key), display name, date paired, last connection |

Settings (display name, theme, notifications, discovery, save location)
live in DataStore. No cryptographic material is stored in Room or
DataStore; the identity private key never leaves the Android Keystore.
Progress checkpoints are throttled to avoid excessive DB writes during a
transfer. Sessions left non-terminal by process death are marked failed on
next launch.
