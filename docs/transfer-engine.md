# File transfer engine

The transfer engine moves real files over the framed protocol session:
consent-first negotiation, bounded-chunk streaming, SHA-256 verification
before anything is published, and mutual completion so neither side claims
success it did not observe.

## Security boundary (read first)

The current handshake is unauthenticated — authenticated pairing and TLS
are the next milestone. Until then the production coordinator refuses to
run the engine over a live session: outgoing sends are declined with a
clear message and incoming offers are rejected. The engine is fully built
and verified in isolated tests; when pairing lands, the handshake stops
reporting `pairingRequired` for trusted peers and the same code path opens
without engine changes. AirMesh never sends file payload over an
unauthenticated session.

## Flow

```mermaid
sequenceDiagram
    participant S as Sender
    participant R as Receiver
    S->>S: prepare files (streaming size + SHA-256, staging if size unknown)
    S->>R: TRANSFER_OFFER (names, sizes, MIME, digests, chunk size)
    R->>R: validate metadata, storage, digests present
    R->>R: user sees consent dialog — no payload accepted yet
    alt user rejects / invalid / busy / unauthenticated
        R-->>S: TRANSFER_REJECT (reason)
    else user accepts
        R-->>S: TRANSFER_ACCEPT (accepted file IDs)
        loop each file, sequentially
            S->>R: FILE_METADATA (must match the offer)
            loop bounded chunks (default 64 KiB)
                S->>R: FILE_CHUNK (file ID, offset, bytes)
                R->>R: offset/size checked, written to temp, digested
            end
            S->>R: FILE_COMPLETE (SHA-256)
            R->>R: verify size + digest, then publish
        end
        S->>R: TRANSFER_COMPLETE (file count, total bytes)
        R-->>S: TRANSFER_COMPLETE (acknowledgement after verification)
    end
```

Either side may send `TRANSFER_CANCEL` at any point; verification or
storage failures are reported as `TRANSFER_ERROR` with a stable code
(`integrity_failed`, `storage_failed`, `protocol_violation`).

## Preparation (sender)

- Metadata comes from the Storage Access Framework via ContentResolver;
  content URIs are never treated as filesystem paths.
- Size and SHA-256 are computed by streaming in bounded buffers.
- Providers without a reliable size are staged into app cache while
  hashing, so the offer always carries an exact size.
- A configurable maximum file size (default 16 GiB) is enforced before
  offering and during staging.
- A file that changes size between selection and preparation — or while
  sending — fails the transfer instead of sending inconsistent bytes.

## Streaming

- Default chunk size 64 KiB, negotiated per file in the offer and bounded
  by the protocol maximum (256 KiB).
- Sequential files within one session; per-file and overall progress.
- Backpressure is end to end: the receiver's bounded inbox channel fills,
  the session loop stops reading the socket, and TCP flow control slows
  the sender. Nothing buffers unboundedly; whole files are never loaded
  into memory.
- Progress is computed from actual bytes with a monotonic clock, smoothed
  throughput, and an ETA that stays unknown until enough data exists.
  UI updates are throttled (250 ms) and Room checkpoints more so (1 s).
- Cancellation is cooperative between chunks plus a peer notification;
  a peer cancel observed by the sender's inbox watcher stops streaming
  even though the sender is otherwise not reading while sending. A peer
  cancel or error mid-stream ends the session: the peer has stopped
  reading payload, in-flight frames cannot be resynchronised, and closing
  the connection is what unblocks a wedged chunk write. The user
  reconnects for another transfer.

## Receiving and storage

- Offers are validated before the consent dialog: metadata rules, maximum
  size, digest present, usable sanitised name, and enough free storage
  (with margin) for the whole offer.
- Payload frames arriving before acceptance are not routed to the engine.
- Bytes land in app-controlled temporary storage (`.incoming/<transfer>/`)
  with peer names sanitised (path traversal stripped) and transfer/file
  IDs filtered before they touch the filesystem.
- Every chunk is checked: expected file, exact offset, negotiated chunk
  size, and never more bytes than offered.
- A file is published only after its size and SHA-256 verify:
  MediaStore `Download/AirMesh` when the save-to-downloads setting allows,
  otherwise the app-specific Downloads directory. Publishing never
  overwrites — collisions get `name (1).ext` style names (MediaStore
  renames its own collisions).
- Failed, cancelled, or interrupted files are discarded from temporary
  storage and never presented as received. Files already verified and
  published earlier in a multi-file transfer stay published; the session
  is recorded failed, not completed.
- Received files are never executed or opened automatically.

## State machine and history

`CREATED → WAITING_FOR_ACCEPTANCE → ACCEPTED → PREPARING → TRANSFERRING →
VERIFYING → COMPLETED`, with `REJECTED` / `CANCELLED` / `FAILED` reachable
from active states. `PAUSED` is not exposed until genuine resumption
exists. Transitions are validated, terminal states are locked, and every
meaningful change is persisted to Room (session, per-file results,
attempt record) without per-chunk writes. History therefore records real
outcomes, including declines and preparation failures.

## Verification

Engine behaviour is verified over real framed bytes on in-memory pipes
(the actual codec, negotiation, chunking and digest checks; only the
socket is substituted) plus coordinator-to-coordinator tests covering the
unauthenticated gate, consent, decline, and history on both sides. A
loopback-TCP variant is written for normal machines/CI. Physical
device-to-device transfer over Wi-Fi Direct remains to be verified on two
Android devices and is never claimed from JVM results.
