#include "airmesh/server.hpp"

#include <csignal>
#include <cstdlib>
#include <iostream>
#include <string>

namespace {
std::atomic<bool> g_stop{false};
void on_signal(int) { g_stop.store(true); }
void usage() {
  std::cout <<
    "airmesh-companion -- desktop protocol/diagnostics companion (no Wi-Fi Direct, no file transfer)\n"
    "  serve [--bind 127.0.0.1] [--tcp-port 47110] [--udp-port 47111] [--name NAME]\n"
    "  ping <host> <tcp-port>       framed PING, expects PONG\n"
    "  discover <host> <udp-port>   UDP discovery probe\n"
    "  --version | --help\n";
}
}  // namespace

int main(int argc, char** argv) {
  if (argc < 2) { usage(); return 2; }
  std::string cmd = argv[1];
  if (cmd == "--help" || cmd == "-h") { usage(); return 0; }
  if (cmd == "--version") { std::cout << "airmesh-companion 0.1.0 (protocol v1)\n"; return 0; }
  if (cmd == "ping" && argc == 4) {
    bool ok = airmesh::tcp_ping(argv[2], std::uint16_t(std::atoi(argv[3])), 0xA17E5ull);
    std::cout << (ok ? "PONG ok\n" : "no PONG\n");
    return ok ? 0 : 1;
  }
  if (cmd == "discover" && argc == 4) {
    std::string reply;
    bool ok = airmesh::udp_discover(argv[2], std::uint16_t(std::atoi(argv[3])), reply);
    std::cout << (ok ? reply + "\n" : "no reply\n");
    return ok ? 0 : 1;
  }
  if (cmd == "serve") {
    airmesh::ServerConfig cfg;
    for (int i = 2; i + 1 < argc; i += 2) {
      std::string k = argv[i], v = argv[i + 1];
      if (k == "--bind") cfg.bind_address = v;
      else if (k == "--tcp-port") cfg.tcp_port = std::uint16_t(std::atoi(v.c_str()));
      else if (k == "--udp-port") cfg.udp_port = std::uint16_t(std::atoi(v.c_str()));
      else if (k == "--name") cfg.display_name = v;
      else { usage(); return 2; }
    }
    std::signal(SIGINT, on_signal);
    std::signal(SIGTERM, on_signal);
    return airmesh::run_server(cfg, g_stop);
  }
  usage();
  return 2;
}
