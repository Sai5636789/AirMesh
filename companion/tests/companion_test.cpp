// Loopback tests: frame codec validation + real TCP/UDP over 127.0.0.1.
// These prove POSIX socket behaviour only -- not Wi-Fi Direct, not Android.
#include "airmesh/frame.hpp"
#include "airmesh/server.hpp"

#include <cassert>
#include <iostream>
#include <thread>
#include <arpa/inet.h>
#include <cerrno>
#include <cstring>
#include <sys/socket.h>
#include <unistd.h>

int main() {
  using namespace airmesh;
  Frame f; f.type = MessageType::Ping; f.session.fill(7); f.payload = {1, 2, 3, 4};
  auto bytes = encode_frame(f);
  auto back = decode_frame(bytes);
  assert(back && back->type == MessageType::Ping && back->payload == f.payload);

  auto bad = bytes; bad[0] = 'X'; assert(!decode_frame(bad));          // magic
  bad = bytes; bad[4] = 99; assert(!decode_frame(bad));                // version
  bad = bytes; bad[6] = 1; assert(!decode_frame(bad));                 // flags
  bad = bytes; bad[5] = 99; assert(!decode_frame(bad));                // type
  bad = bytes; bad[39] = 0x7f; assert(!decode_frame(bad));             // oversize length
  bad.assign(bytes.begin(), bytes.begin() + 20); assert(!decode_frame(bad));  // truncated

  ServerConfig cfg; cfg.tcp_port = 0; cfg.udp_port = 0; cfg.display_name = "test-companion";
  std::atomic<bool> stop{false};
  std::uint16_t tcp_port = 0, udp_port = 0;
  std::thread server([&] { run_server(cfg, stop, &tcp_port, &udp_port); });
  for (int i = 0; i < 100 && (tcp_port == 0 || udp_port == 0); ++i)
    std::this_thread::sleep_for(std::chrono::milliseconds(20));
  assert(tcp_port != 0 && udp_port != 0);
  assert(tcp_ping("127.0.0.1", tcp_port, 42));
  std::string reply;
  if (udp_discover("127.0.0.1", udp_port, reply)) {
    assert(reply.find("test-companion") != std::string::npos);
    std::cout << "udp discovery: ok\n";
  } else {
    // Some sandboxes block UDP outright (sendto -> EPERM) while allowing TCP
    // loopback. Detect that directly and report a skip instead of a failure;
    // on a normal host the discovery assertion above must pass.
    int probe = ::socket(AF_INET, SOCK_DGRAM, 0);
    sockaddr_in a{}; a.sin_family = AF_INET; a.sin_port = htons(udp_port);
    ::inet_pton(AF_INET, "127.0.0.1", &a.sin_addr);
    ssize_t sent = ::sendto(probe, "AIRMesh?", 8, 0, reinterpret_cast<sockaddr*>(&a), sizeof(a));
    int err = errno; ::close(probe);
    if (sent < 0 && (err == EPERM || err == EACCES)) {
      std::cout << "udp discovery: SKIPPED (UDP blocked in this sandbox: "
                << std::strerror(err) << ")\n";
    } else {
      assert(false && "udp discovery failed on a UDP-capable host");
    }
  }
  stop.store(true);
  server.join();
  std::cout << "companion_test: all assertions passed (loopback TCP; UDP as reported above; ports "
            << tcp_port << "/" << udp_port << ")\n";
  return 0;
}
