// SPDX-License-Identifier: Apache-2.0
#pragma once

#include <cstddef>
#include <cstdint>
#include <vector>

namespace dash::ir {

// Host experiment only. These are not advertised handset capabilities.
inline constexpr int32_t kMinHz = 30'000;
inline constexpr int32_t kMaxHz = 60'000;
inline constexpr size_t kMaxIntervals = 4096;
inline constexpr uint32_t kLimitUs = 2'000'000;  // exclusive
inline constexpr uint32_t kDuty = (1u << 16) | 3u;

enum class Error {
    ok, carrier, length, duration, unrepresentable, capacity,
    busy, unavailable, setup, write, short_write
};

struct Packet {
    uint32_t carrier_hz = 0;
    uint32_t ticks_per_bit = 0;
    uint32_t cycles = 0;
    // PWM data words followed by one time word, all little endian.
    std::vector<uint8_t> bytes;
};

// The first interval is a mark. On failure out is empty, even if reused.
Error encode(int32_t hz, const std::vector<int32_t>& intervals_us, Packet& out);

}  // namespace dash::ir
