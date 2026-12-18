# Testing

## Automated (JVM, run in the build VM)

Manual Kotlin compile of all sources + JUnit suite (Gradle cannot run in
the build VM: Java TCP interception breaks the daemon channel; the same
tests run under `./gradlew testDebugUnitTest` on a normal machine/CI).

Coverage: permission rules, metadata validation + name sanitisation,
formatters/progress, protocol codec round-trips for all 14 message types
and malformed-frame rejection, connection/transfer state machines,
handshake, engine over real framed bytes on in-memory pipes (empty/small/
multi-chunk/multi-file, rejection moves no payload, cancellation,
corrupted-payload integrity failure, interruption, wrong offset), offer
validation, coordinator consent/history, identity fingerprint + pairing
code + QR payload, trust evaluation incl. changed identity, real
mutual-TLS handshake over in-memory SSLEngine buffers with pin-mismatch
abort, staging cleanup, ViewModels, benchmark math + small verified
benchmark transfer. Latest run: see PROGRESS.md for exact counts.

## Written, not run in the build VM

Loopback socket tests (handshake/ping-pong, closed-port failure, full
socket transfer, mutual-TLS socket) — blocked by sandbox TCP
interception, written for CI/Mac. Room/DataStore Robolectric tests and
Paparazzi screenshot tests need the Gradle/Android runtime.

## Physical-device checklist (pending, two Android devices)

1. Install debug APK on both devices. 2. Grant nearby/notification
permissions. 3. Turn internet off, keep Wi-Fi on. 4. Discover the peer.
5. Connect over Wi-Fi Direct. 6. Compare pairing codes, trust the device.
7. Select a file. 8. Send the offer. 9. Accept on the receiver.
10. Watch real progress/speed/ETA. 11. Verify SHA-256 status.
12. Open the received file from Downloads/AirMesh. 13. Check history on
both sides. 14. Send multiple files. 15. Cancel mid-transfer; confirm
nothing is published. 16. Background the app; confirm notification
progress. 17. Cancel from the notification. 18. Disconnect mid-transfer;
confirm failure is recorded and partials discarded. 19. Reconnect to the
trusted device; confirm no re-pairing prompt. 20. Remove trust; confirm
the next connection asks to pair again.

Physical Wi-Fi Direct behaviour is **not verified** until this checklist
passes on real hardware. JVM/emulator results never prove it.
