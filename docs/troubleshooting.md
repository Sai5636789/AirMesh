# Troubleshooting

- **No devices found:** Wi-Fi must be on (internet is not needed). On
  Android 13+ grant Nearby devices permission; on Android 10–12 grant
  fine location (platform requirement for Wi-Fi Direct results; location
  is never tracked). Keep both devices on the Nearby screen.
- **Connection fails or stalls:** cancel and retry; group formation can
  take several seconds. Toggle Wi-Fi if the platform reports busy.
- **Pairing codes differ:** do not trust. Codes are derived from both
  public keys, so a mismatch means the identities differ from what each
  side presented.
- **Identity changed warning:** the peer's key differs from the pinned
  one (reinstall/factory reset, or a different device with the same
  name). Re-pair only if you recognise the device.
- **Transfer declined:** the receiver rejected, or pairing was not
  approved. No payload moves without both.
- **Integrity failure:** received bytes did not match the expected
  SHA-256; the file is discarded, not published. Retry the transfer.
- **Interrupted transfer:** partials are discarded by design; restart
  from the beginning. History records the failure reason.
- **Received files:** published to `Download/AirMesh` via MediaStore
  (or app-specific storage if that setting is off).
