# Transfer protocol

Version 1. A validated, length-prefixed binary protocol; no Java object
serialization is ever used for peer data.

## Frame layout

All integers are big-endian.

| Field | Size | Notes |
| --- | --- | --- |
| Magic | 4 bytes | `AMSH` |
| Version | 1 byte | `1`; anything else is rejected |
| Type | 1 byte | Message type code below |
| Flags | 1 byte | Reserved; must be zero in version 1 |
| Session ID | 16 bytes | UUID identifying the protocol session |
| Transfer ID | 16 bytes | UUID, all zero when not transfer-scoped |
| Payload length | 4 bytes | Unsigned; validated **before** allocation |
| Payload | N bytes | Type-specific binary encoding |

Maximum payload is 1 MiB; maximum file chunk is 256 KiB (default chunk
64 KiB). The decoder validates magic, version, type, flags and declared
length from the header before allocating the payload buffer, then validates
every field while parsing: bounded strings (strict UTF-8), bounded lists,
non-negative sizes/offsets, SHA-256 hex shape, duplicate file IDs, offer
totals matching the sum of file sizes, and no trailing bytes. A clean EOF
exactly at a frame boundary ends the stream; a partial header or payload is
a protocol error and closes the connection. Frames whose session ID does
not match the connection session are rejected.

## Message types

| Code | Message | Purpose |
| --- | --- | --- |
| 1 | `HELLO` | Display name, capabilities, max chunk, supported version range |
| 2 | `HELLO_ACK` | Display name, capabilities, max chunk, pairing-required flag, selected version |
| 3 | `PAIRING_REQUIRED` | Authenticated pairing must complete before transfer |
| 4 | `TRANSFER_OFFER` | File metadata list + total bytes |
| 5 | `TRANSFER_ACCEPT` | Accepted file IDs (receiver consent) |
| 6 | `TRANSFER_REJECT` | Receiver declined, with reason |
| 7 | `FILE_METADATA` | Single-file metadata |
| 8 | `FILE_CHUNK` | File ID, offset, bounded chunk bytes |
| 9 | `FILE_COMPLETE` | File ID + SHA-256 of received content |
| 10 | `TRANSFER_COMPLETE` | File count + total bytes |
| 11 | `TRANSFER_CANCEL` | Cancellation with reason |
| 12 | `TRANSFER_ERROR` | Machine-readable code + message |
| 13 | `PING` | Keepalive nonce |
| 14 | `PONG` | Keepalive acknowledgement |

File metadata carries file ID, name (no path separators), MIME type, size,
optional SHA-256 and chunk size. All peer-provided values are untrusted and
validated before storage is allocated.

## Handshake

The connecting side sends `HELLO`; the listening side checks the version
range, replies `HELLO_ACK`, and — until authenticated pairing exists —
`PAIRING_REQUIRED`. A completed handshake means the protocol session is
established, **not** that the peer is authenticated. No file payload may
move before authenticated pairing/TLS plus explicit receiver acceptance.

## Transfer exchange

`TRANSFER_OFFER` carries validated metadata for every file; no payload byte
moves before `TRANSFER_ACCEPT`. Each accepted file then streams as
`FILE_METADATA`, sequential `FILE_CHUNK` frames at exact offsets, and
`FILE_COMPLETE` with the sender's SHA-256. The sender ends with
`TRANSFER_COMPLETE` (file count + total bytes); after verifying and
publishing every file, the receiver acknowledges with its own
`TRANSFER_COMPLETE` carrying the same totals, and only then does the
sender report completion. Verification, storage, or protocol failures are
reported as `TRANSFER_ERROR` with a stable code (`integrity_failed`,
`storage_failed`, `protocol_violation`); either side may send
`TRANSFER_CANCEL` at any point. See docs/transfer-engine.md.
