#!/usr/bin/env bash
# AirMesh companion diagnostics. Reports only what it can actually observe
# on this machine; absent tools/services are reported as absent, not faked.
set -u
host="${1:-127.0.0.1}"; tcp_port="${AIRMESH_TCP_PORT:-47110}"; udp_port="${AIRMESH_UDP_PORT:-47111}"
bin="$(command -v airmesh-companion || true)"
if [ -z "$bin" ]; then
  for cand in ./companion/airmesh-companion ./airmesh-companion "$(dirname "$0")/../companion/airmesh-companion"; do
    [ -x "$cand" ] && bin="$cand" && break
  done
  bin="${bin:-./companion/airmesh-companion}"
fi
echo "== binary =="; [ -x "$bin" ] && "$bin" --version || echo "not found/executable: $bin"
echo "== listening sockets (ss) =="
if command -v ss >/dev/null; then ss -tuln | grep -E ":($tcp_port|$udp_port)\b" || echo "nothing listening on $tcp_port/$udp_port"
else echo "ss not installed"; fi
echo "== TCP framed PING -> $host:$tcp_port =="
[ -x "$bin" ] && { "$bin" ping "$host" "$tcp_port" || echo "no PONG (unreachable/blocked)"; } || echo "skipped (no binary)"
echo "== UDP discovery -> $host:$udp_port =="
[ -x "$bin" ] && { "$bin" discover "$host" "$udp_port" || echo "no UDP reply (unreachable/blocked)"; } || echo "skipped (no binary)"
echo "== systemd unit =="
if command -v systemctl >/dev/null; then systemctl is-active airmesh-companion 2>/dev/null || echo "not active (or no systemd here)"
else echo "systemctl not installed"; fi
echo "== certificates (if present) =="
for c in /etc/airmesh/ca.pem /etc/airmesh/server.pem /etc/airmesh/client.pem; do
  if [ -f "$c" ]; then echo "$c:"; openssl x509 -in "$c" -noout -subject -enddate -fingerprint -sha256
  else echo "$c: absent"; fi
done
echo "note: loopback/LAN probe results do not prove Android Wi-Fi Direct behaviour."
