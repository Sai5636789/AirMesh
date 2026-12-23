# Desktop companion (C++20, POSIX)

`companion/` is a small Linux desktop companion for protocol and diagnostics
work. It speaks the AirMesh protocol v1 frame format (docs/protocol.md) over
plain POSIX TCP/UDP sockets. It is **not** a file-transfer peer: no Wi-Fi
Direct, no pairing, no payload transfer, and a PONG never means a peer is
authenticated. The Android app remains the only transfer implementation.

## What it does

- `serve` — TCP listener answering framed `PING` with `PONG` (same session id
  and nonce payload); UDP listener answering the ASCII probe `AIRMesh?` with
  a JSON descriptor (`service`, `name`, `protocol`, `tcp_port`). Binds
  loopback by default; LAN binding is an explicit `--bind 0.0.0.0` opt-in.
  Invalid frames (bad magic/version/flags/type, declared payload over the
  1 MiB cap) close the connection, matching the protocol rules.
- `ping <host> <tcp-port>` — framed PING client, exit 0 only on a matching PONG.
- `discover <host> <udp-port>` — UDP discovery probe client.
- `scripts/airmesh-diagnose.sh` — reports binary version, listening sockets,
  live PING/discovery results, systemd state and certificate expiry/fingerprints
  for whatever is actually present on the machine.

## Build and test

```sh
cd companion
make test        # g++ -std=c++20; frame codec + real loopback TCP/UDP tests
make             # ./airmesh-companion
# or: cmake -S . -B build && cmake --build build && ctest --test-dir build
./airmesh-companion serve &          # 127.0.0.1:47110/tcp, 47111/udp
./airmesh-companion ping 127.0.0.1 47110
./airmesh-companion discover 127.0.0.1 47111
../scripts/airmesh-diagnose.sh
```

Loopback results prove POSIX socket behaviour on this machine only. They say
nothing about Android Wi-Fi Direct, which still needs two physical devices
(docs/testing.md).

## Packaging (.deb + systemd)

```sh
cd companion && packaging/build-deb.sh   # airmesh-companion_0.1.0_amd64.deb
sudo apt install ./airmesh-companion_0.1.0_amd64.deb
sudo systemctl enable --now airmesh-companion
```

The package installs `/usr/bin/airmesh-companion`, `/usr/bin/airmesh-diagnose`,
`/etc/airmesh/companion.conf` and a hardened systemd unit
(`companion/systemd/airmesh-companion.service`: DynamicUser, ProtectSystem=strict,
no capabilities, address families restricted to IP). Defaults stay on loopback;
edit the config to bind a LAN address only on a trusted network, since the
probes are unauthenticated by design.
