// SPDX-License-Identifier: Apache-2.0
#include "encoder.h"

#include <limits>

namespace dash::ir {
namespace {
constexpr uint64_t kClockHz = 26'000'000;
constexpr uint64_t kTicksPerUs = kClockHz / 1'000'000;
constexpr uint64_t kBitsPerCycle = 3;
constexpr uint64_t kMaxWords = uint64_t{1} + std::numeric_limits<uint16_t>::max();

uint64_t nearest(uint64_t numerator, uint64_t denominator) {
    return (numerator + denominator / 2) / denominator;
}
}  // namespace

Error encode(int32_t hz, const std::vector<int32_t>& intervals_us, Packet& out) {
    out = {};
    if (hz < kMinHz || hz > kMaxHz) return Error::carrier;
    if (intervals_us.empty() || intervals_us.size() > kMaxIntervals) return Error::length;

    // Fixed high/total = 1/3. Both PWM bit levels use the same divider.
    const auto ticks = nearest(kClockHz, static_cast<uint32_t>(hz) * kBitsPerCycle);
    const auto period = ticks * kBitsPerCycle;
    std::vector<uint32_t> edges;
    edges.reserve(intervals_us.size());
    uint64_t total = 0;
    for (int32_t us : intervals_us) {
        if (us <= 0) return Error::duration;
        total += static_cast<uint32_t>(us);
        if (total >= kLimitUs) return Error::duration;
        // Round absolute edges to avoid accumulating interval rounding error.
        const auto cycle = nearest(total * kTicksPerUs, period);
        if (cycle <= (edges.empty() ? 0 : edges.back())) return Error::unrepresentable;
        edges.push_back(static_cast<uint32_t>(cycle));
    }

    const auto words = (edges.back() * kBitsPerCycle + 31) / 32;
    if (words > kMaxWords) return Error::capacity;
    out.carrier_hz = static_cast<uint32_t>(hz);
    out.ticks_per_bit = static_cast<uint32_t>(ticks);
    out.cycles = edges.back();
    out.bytes.assign(static_cast<size_t>(words * 4), 0);
    // A mark uses repeating 100 in time order, hypothesizing LSB-first PWM.
    // Every space, low phase and alignment bit remains zero.
    for (size_t i = 0; i < edges.size(); i += 2) {
        const auto start = i == 0 ? 0 : edges[i - 1];
        for (uint32_t c = start; c < edges[i]; ++c) {
            const size_t bit = static_cast<size_t>(c * kBitsPerCycle);
            out.bytes[bit / 8] |= static_cast<uint8_t>(1u << (bit % 8));
        }
    }
    // Driver sleeps the requested duration. Idle alignment is not part of it.
    for (unsigned shift = 0; shift < 32; shift += 8) {
        out.bytes.push_back(static_cast<uint8_t>(total >> shift));
    }
    return Error::ok;
}

}  // namespace dash::ir
