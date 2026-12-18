# Networking

AirMesh networking has three layers, each with one job:

1. **`WifiDirectManager`** (`data/discovery`) — the Android platform layer.
   Owns the `WifiP2pManager` channel and broadcast receiver, peer discovery
   (deduplicated, platform-reported only), connection requests, group
   formation reporting, group-owner identification, disconnect and group
   removal. Uses the application context only; the receiver is registered
   while discovery or a connection is active and unregistered on teardown.
   Every operation captures a generation token so stale platform callbacks
   cannot update a newer attempt.
2. **`PeerSessionManager`** (`data/network`) — owns one protocol session:
   socket establishment, handshake, keepalive (PING/PONG), the incoming
   message loop, and cleanup. The Wi-Fi Direct group owner listens; the
   other device connects to the owner address (the sender is not always the
   owner). The client retries briefly because a group can form before the
   owner's listening socket exists.
3. **`PeerTransport` / `DirectTcpPeerTransport`** (`core/network`) — framed
   TCP with bounded buffers, connect/read/accept timeouts, and cancellation
   that closes the blocking socket. The same implementation serves the
   Wi-Fi Direct group, loopback tests and same-LAN tests; discovery is never
   simulated.

`WifiDirectDiscoveryRepository` coordinates the layers and exposes one
`DiscoveryUiState` through StateFlow. Connection states follow
`ConnectionStateMachine`:
`IDLE → DISCOVERING → DEVICE_FOUND → CONNECTING → GROUP_FORMED →
SOCKET_CONNECTING → AUTHENTICATING → CONNECTED → DISCONNECTING →
DISCONNECTED`, with `FAILED` reachable from every active state. Invalid
transitions are rejected rather than displayed.

## Connection flow

1. User scans; `WifiP2pManager.discoverPeers` reports real nearby devices.
2. User taps Connect; `WifiP2pManager.connect` requests group formation
   (group-owner intent: auto).
3. On `WIFI_P2P_CONNECTION_CHANGED_ACTION`, `requestConnectionInfo` reports
   whether the group formed, whether this device is the owner, and the
   owner address.
4. Owner listens on TCP port 8988; the other device connects to the owner.
5. Mutually-authenticated TLS handshake (both device certificates), then
   HELLO / HELLO_ACK protocol negotiation inside it (see `protocol.md`
   and `security.md`).
6. Keepalive PING/PONG; disconnect closes the socket, cancels the session,
   cancels any pending connect, and removes the group.

## Security status

Production connections are mutually-authenticated TLS (TLS 1.3 preferred,
1.2 floor, no plaintext fallback). The presented fingerprint is evaluated
against pinned trust: trusted peers are authenticated immediately, unknown
or changed identities require explicit pairing approval with a
key-bound verification code before any payload moves. See `security.md`.

## Verification status

Protocol framing, handshake, state machine and accept-cancellation are
verified by JVM tests (see PROGRESS.md for exact counts). Two loopback
client tests cannot pass in the build VM because its sandbox intercepts Java
TCP connections; they are written for a normal machine/CI. Physical Wi-Fi
Direct discovery, group formation and peer connection require two Android
devices and are not claimed from JVM results.
