# Benchmarking and research evaluation

## Question

How do chunk size, streaming I/O, and authenticated encryption affect
throughput, memory consumption, and reliability in offline mobile P2P
transfers?

## Harness

`TransferBenchmark` (test sources) runs the real engine, protocol codec,
negotiation, streaming file I/O and SHA-256 verification end to end over
in-memory pipes, with deterministic pseudo-random source files streamed
from disk (never loaded whole). Only the socket is replaced. Throughput
is decimal MB/s = bytes / seconds / 1,000,000. One warm-up run precedes
the matrix; each cell is a single trial. Chunk sizes above 256 KiB are
rejected by the protocol's bounded-frame design
(`AirMeshProtocol.MAX_CHUNK_SIZE`), so the 1 MiB cell does not exist —
that cap is a deliberate memory/DoS bound, and the data below shows it
costs little.

**Environment label: in-memory pipes on the build VM** (Linux amd64,
4 cores, OpenJDK 17.0.21). These numbers measure engine + protocol +
host disk cost. They are **not** Wi-Fi Direct, loopback-socket, or
physical-device throughput and must not be compared with those without
stating the difference.

## Measured results (2026-12-18, single trial per cell, all verified)

| Size | Chunk | Prep (SHA-256) | Transfer | Throughput | Integrity re-check | Heap Δ |
| --- | --- | --- | --- | --- | --- | --- |
| 1 MB | 16 KiB | 2 ms | 162 ms | 6.2 MB/s | 2 ms | +10.1 MB |
| 1 MB | 64 KiB | 58 ms | 29 ms | 34.5 MB/s | 59 ms | +10.0 MB |
| 1 MB | 256 KiB | 2 ms | 20 ms | 50.0 MB/s | 2 ms | +11.8 MB |
| 10 MB | 16 KiB | 14 ms | 465 ms | 21.5 MB/s | 14 ms | +17.8 MB |
| 10 MB | 64 KiB | 56 ms | 109 ms | 91.7 MB/s | 14 ms | +9.0 MB |
| 10 MB | 256 KiB | 14 ms | 71 ms | 140.8 MB/s | 14 ms | +42.2 MB |
| 50 MB | 16 KiB | 69 ms | 1108 ms | 45.1 MB/s | 74 ms | +43.0 MB |
| 50 MB | 64 KiB | 66 ms | 503 ms | 99.4 MB/s | 115 ms | +36.9 MB |
| 50 MB | 256 KiB | 67 ms | 328 ms | 152.4 MB/s | 118 ms | +66.1 MB |
| 100 MB | 16 KiB | 124 ms | 1778 ms | 56.2 MB/s | 126 ms | +77.2 MB |
| 100 MB | 64 KiB | 126 ms | 373 ms | 268.1 MB/s | 140 ms | +73.7 MB |
| 100 MB | 256 KiB | 126 ms | 355 ms | 281.7 MB/s | 123 ms | +133.1 MB |

All 12 transfers completed with SHA-256 verified on both sides
(success rate 12/12 in this environment).

## Reading the results

- **Chunk size dominates at small chunks.** 16 KiB is 2–5x slower than
  64 KiB: per-frame codec, channel and coroutine overhead is charged per
  chunk. 64 → 256 KiB gains are smaller and inconsistent (within noise
  at 100 MB), which supports keeping the 256 KiB protocol cap and the
  64 KiB default.
- **Duration scales sub-linearly** once fixed negotiation cost is
  amortised; small files are dominated by setup, not bytes.
- **Integrity cost is small:** sender prep hashing and receiver
  re-check each run at roughly 700–800 MB/s on this host, an order of
  magnitude above transfer throughput here. SHA-256 is not the bottleneck.
- **Memory:** heap deltas are noisy (GC timing, pipe buffers, page cache
  effects) and grow with chunk size, but stay far below file size at
  100 MB — consistent with bounded streaming buffers rather than
  whole-file loading. Treat heap Δ as indicative, not peak RSS.
- **Authenticated encryption overhead is not isolated here.** The
  harness replaces the socket, so TLS record processing is excluded;
  mutual-TLS correctness (handshake, pin mismatch abort) is covered by
  tests, not by these throughput numbers. A plaintext-vs-TLS comparison
  belongs on physical devices, where radio throughput is the real limit.
- **Reliability:** rejection, cancellation, corruption and interruption
  behaviour are covered by the test suite (see testing.md), not by this
  benchmark.

## Limitations

Single trial per cell on a shared VM; no socket, radio, Android runtime
or TLS in the path; host disk is not phone flash. Physical Wi-Fi Direct
benchmarking (connect/auth time, radio throughput, battery) requires two
devices and is pending — see the checklist in testing.md. No number in
this document should be quoted as device transfer speed.
