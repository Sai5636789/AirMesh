#pragma once
// AirMesh protocol v1 frame header (see docs/protocol.md).
// Layout, all integers big-endian: magic "AMSH" (4), version (1), type (1),
// flags (1, must be 0), session id (16), transfer id (16), payload length (4).
#include <array>
#include <cstdint>
#include <optional>
#include <span>
#include <vector>

namespace airmesh {

inline constexpr std::array<std::uint8_t, 4> kMagic{'A', 'M', 'S', 'H'};
inline constexpr std::uint8_t kProtocolVersion = 1;
inline constexpr std::size_t kHeaderSize = 43;
inline constexpr std::uint32_t kMaxPayload = 1u << 20;  // 1 MiB, per protocol doc

enum class MessageType : std::uint8_t {
  Hello = 1, HelloAck = 2, PairingRequired = 3, TransferOffer = 4,
  TransferAccept = 5, TransferReject = 6, FileMetadata = 7, FileChunk = 8,
  FileComplete = 9, TransferComplete = 10, TransferCancel = 11,
  TransferError = 12, Ping = 13, Pong = 14,
};

struct Frame {
  MessageType type = MessageType::Ping;
  std::array<std::uint8_t, 16> session{};
  std::array<std::uint8_t, 16> transfer{};
  std::vector<std::uint8_t> payload;
};

// Returns nullopt on any validation failure; never allocates a payload
// larger than kMaxPayload based on an untrusted declared length.
inline std::optional<Frame> decode_frame(std::span<const std::uint8_t> bytes) {
  if (bytes.size() < kHeaderSize) return std::nullopt;
  for (std::size_t i = 0; i < kMagic.size(); ++i)
    if (bytes[i] != kMagic[i]) return std::nullopt;
  if (bytes[4] != kProtocolVersion) return std::nullopt;
  if (bytes[5] < 1 || bytes[5] > 14) return std::nullopt;
  if (bytes[6] != 0) return std::nullopt;  // flags reserved, must be zero in v1
  const std::uint32_t len = (std::uint32_t(bytes[39]) << 24) |
                            (std::uint32_t(bytes[40]) << 16) |
                            (std::uint32_t(bytes[41]) << 8) | bytes[42];
  if (len > kMaxPayload) return std::nullopt;
  if (bytes.size() < kHeaderSize + len) return std::nullopt;
  Frame f;
  f.type = static_cast<MessageType>(bytes[5]);
  for (std::size_t i = 0; i < 16; ++i) f.session[i] = bytes[7 + i];
  for (std::size_t i = 0; i < 16; ++i) f.transfer[i] = bytes[23 + i];
  f.payload.assign(bytes.begin() + kHeaderSize, bytes.begin() + kHeaderSize + len);
  return f;
}

inline std::vector<std::uint8_t> encode_frame(const Frame& f) {
  std::vector<std::uint8_t> out;
  out.reserve(kHeaderSize + f.payload.size());
  out.insert(out.end(), kMagic.begin(), kMagic.end());
  out.push_back(kProtocolVersion);
  out.push_back(static_cast<std::uint8_t>(f.type));
  out.push_back(0);
  out.insert(out.end(), f.session.begin(), f.session.end());
  out.insert(out.end(), f.transfer.begin(), f.transfer.end());
  const auto len = static_cast<std::uint32_t>(f.payload.size());
  out.push_back(std::uint8_t(len >> 24)); out.push_back(std::uint8_t(len >> 16));
  out.push_back(std::uint8_t(len >> 8));  out.push_back(std::uint8_t(len));
  out.insert(out.end(), f.payload.begin(), f.payload.end());
  return out;
}

}  // namespace airmesh
