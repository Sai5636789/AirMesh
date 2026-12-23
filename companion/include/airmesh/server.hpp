#pragma once
#include <atomic>
#include <cstdint>
#include <string>

namespace airmesh {

struct ServerConfig {
  std::string bind_address = "127.0.0.1";  // loopback by default; opt in to LAN explicitly
  std::uint16_t tcp_port = 47110;
  std::uint16_t udp_port = 47111;
  std::string display_name = "airmesh-companion";
};

// Blocking poll loop: TCP accepts one framed connection at a time and answers
// PING with PONG (same session id + payload nonce); UDP answers the ASCII
// probe "AIRMesh?" with a small JSON descriptor. This is a desktop companion
// for protocol/diagnostics work -- it does NOT do Wi-Fi Direct, pairing, or
// file transfer, and it never claims a peer is authenticated.
// Returns 0 on clean stop, non-zero on socket setup failure. When a port is
// 0 the OS picks one; bound_tcp_port/bound_udp_port (if non-null) receive it.
int run_server(const ServerConfig& cfg, std::atomic<bool>& stop,
               std::uint16_t* bound_tcp_port = nullptr,
               std::uint16_t* bound_udp_port = nullptr);

// Client helpers used by the CLI and the loopback tests.
bool tcp_ping(const std::string& host, std::uint16_t port, std::uint64_t nonce);
bool udp_discover(const std::string& host, std::uint16_t port, std::string& reply);

}  // namespace airmesh
