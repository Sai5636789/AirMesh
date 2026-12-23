#include "airmesh/server.hpp"
#include "airmesh/frame.hpp"

#include <arpa/inet.h>
#include <netinet/in.h>
#include <poll.h>
#include <sys/socket.h>
#include <unistd.h>

#include <cstring>
#include <iostream>

namespace airmesh {
namespace {

struct Fd {
  int fd = -1;
  explicit Fd(int f) : fd(f) {}
  ~Fd() { if (fd >= 0) ::close(fd); }
  Fd() = default; Fd(const Fd&) = delete; Fd& operator=(const Fd&) = delete;
};

bool fill_addr(sockaddr_in& addr, const std::string& host, std::uint16_t port) {
  addr = {};
  addr.sin_family = AF_INET;
  addr.sin_port = htons(port);
  return ::inet_pton(AF_INET, host.c_str(), &addr.sin_addr) == 1;
}

std::uint16_t bound_port(int fd) {
  sockaddr_in a{}; socklen_t n = sizeof(a);
  if (::getsockname(fd, reinterpret_cast<sockaddr*>(&a), &n) != 0) return 0;
  return ntohs(a.sin_port);
}

bool read_exact(int fd, std::uint8_t* buf, std::size_t n) {
  std::size_t got = 0;
  while (got < n) {
    ssize_t r = ::recv(fd, buf + got, n - got, 0);
    if (r <= 0) return false;
    got += static_cast<std::size_t>(r);
  }
  return true;
}

bool write_all(int fd, const std::uint8_t* buf, std::size_t n) {
  std::size_t sent = 0;
  while (sent < n) {
    ssize_t r = ::send(fd, buf + sent, n - sent, MSG_NOSIGNAL);
    if (r <= 0) return false;
    sent += static_cast<std::size_t>(r);
  }
  return true;
}

void handle_tcp_client(int client) {
  timeval tv{5, 0};
  ::setsockopt(client, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
  std::vector<std::uint8_t> header(kHeaderSize);
  if (!read_exact(client, header.data(), header.size())) return;
  // Validate declared length before allocating the payload (protocol rule).
  auto probe = decode_frame(header);  // fails if payload bytes are missing...
  const std::uint32_t len = (std::uint32_t(header[39]) << 24) |
                            (std::uint32_t(header[40]) << 16) |
                            (std::uint32_t(header[41]) << 8) | header[42];
  if (len > kMaxPayload) return;
  std::vector<std::uint8_t> bytes = header;
  bytes.resize(kHeaderSize + len);
  if (len > 0 && !read_exact(client, bytes.data() + kHeaderSize, len)) return;
  auto frame = decode_frame(bytes);
  if (!frame) return;  // invalid frame: close, per protocol doc
  (void)probe;
  if (frame->type == MessageType::Ping) {
    Frame pong; pong.type = MessageType::Pong;
    pong.session = frame->session; pong.payload = frame->payload;
    auto out = encode_frame(pong);
    write_all(client, out.data(), out.size());
  }
}

}  // namespace

int run_server(const ServerConfig& cfg, std::atomic<bool>& stop,
               std::uint16_t* bound_tcp_port, std::uint16_t* bound_udp_port) {
  Fd tcp{::socket(AF_INET, SOCK_STREAM, 0)};
  Fd udp{::socket(AF_INET, SOCK_DGRAM, 0)};
  if (tcp.fd < 0 || udp.fd < 0) return 1;
  int one = 1;
  ::setsockopt(tcp.fd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof(one));
  sockaddr_in addr{};
  if (!fill_addr(addr, cfg.bind_address, cfg.tcp_port)) return 2;
  if (::bind(tcp.fd, reinterpret_cast<sockaddr*>(&addr), sizeof(addr)) != 0) return 3;
  if (::listen(tcp.fd, 8) != 0) return 4;
  if (!fill_addr(addr, cfg.bind_address, cfg.udp_port)) return 2;
  if (::bind(udp.fd, reinterpret_cast<sockaddr*>(&addr), sizeof(addr)) != 0) return 5;
  if (bound_tcp_port) *bound_tcp_port = bound_port(tcp.fd);
  if (bound_udp_port) *bound_udp_port = bound_port(udp.fd);
  std::cerr << "airmesh-companion listening tcp=" << bound_port(tcp.fd)
            << " udp=" << bound_port(udp.fd) << " bind=" << cfg.bind_address << "\n";

  while (!stop.load()) {
    pollfd fds[2]{{tcp.fd, POLLIN, 0}, {udp.fd, POLLIN, 0}};
    if (::poll(fds, 2, 200) < 0) return 6;
    if (fds[0].revents & POLLIN) {
      int client = ::accept(tcp.fd, nullptr, nullptr);
      if (client >= 0) { handle_tcp_client(client); ::close(client); }
    }
    if (fds[1].revents & POLLIN) {
      char buf[512]; sockaddr_in from{}; socklen_t flen = sizeof(from);
      ssize_t n = ::recvfrom(udp.fd, buf, sizeof(buf) - 1, 0,
                             reinterpret_cast<sockaddr*>(&from), &flen);
      if (n > 0) {
        buf[n] = '\0';
        if (std::strcmp(buf, "AIRMesh?") == 0) {
          std::string reply = "{\"service\":\"airmesh-companion\",\"name\":\"" +
              cfg.display_name + "\",\"protocol\":1,\"tcp_port\":" +
              std::to_string(bound_port(tcp.fd)) + "}";
          ::sendto(udp.fd, reply.data(), reply.size(), 0,
                   reinterpret_cast<sockaddr*>(&from), flen);
        }
      }
    }
  }
  return 0;
}

bool tcp_ping(const std::string& host, std::uint16_t port, std::uint64_t nonce) {
  Fd fd{::socket(AF_INET, SOCK_STREAM, 0)};
  if (fd.fd < 0) return false;
  timeval tv{3, 0};
  ::setsockopt(fd.fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
  sockaddr_in addr{};
  if (!fill_addr(addr, host, port)) return false;
  if (::connect(fd.fd, reinterpret_cast<sockaddr*>(&addr), sizeof(addr)) != 0) return false;
  Frame ping; ping.type = MessageType::Ping; ping.session.fill(0xA5);
  for (int i = 7; i >= 0; --i) { ping.payload.push_back(std::uint8_t(nonce >> (i * 8))); }
  auto bytes = encode_frame(ping);
  if (!write_all(fd.fd, bytes.data(), bytes.size())) return false;
  std::vector<std::uint8_t> reply(bytes.size());
  if (!read_exact(fd.fd, reply.data(), reply.size())) return false;
  auto frame = decode_frame(reply);
  return frame && frame->type == MessageType::Pong && frame->payload == ping.payload;
}

bool udp_discover(const std::string& host, std::uint16_t port, std::string& reply) {
  Fd fd{::socket(AF_INET, SOCK_DGRAM, 0)};
  if (fd.fd < 0) return false;
  timeval tv{3, 0};
  ::setsockopt(fd.fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
  sockaddr_in addr{};
  if (!fill_addr(addr, host, port)) return false;
  const char* probe = "AIRMesh?";
  if (::sendto(fd.fd, probe, std::strlen(probe), 0,
               reinterpret_cast<sockaddr*>(&addr), sizeof(addr)) < 0) return false;
  char buf[1024];
  ssize_t n = ::recv(fd.fd, buf, sizeof(buf) - 1, 0);
  if (n <= 0) return false;
  reply.assign(buf, buf + n);
  return reply.find("airmesh-companion") != std::string::npos;
}

}  // namespace airmesh
