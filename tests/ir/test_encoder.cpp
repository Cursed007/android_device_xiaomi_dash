// SPDX-License-Identifier: Apache-2.0
#include "mock_transport.h"

#include <cassert>
#include <cstdio>
#include <future>
#include <limits>
#include <numeric>
#include <thread>

using namespace dash::ir;

namespace {
uint32_t word(const Packet& p, size_t index) {
    uint32_t v = 0;
    for (unsigned i = 0; i < 4; ++i) {
        v |= static_cast<uint32_t>(p.bytes.at(index * 4 + i)) << (8 * i);
    }
    return v;
}

Packet check(int32_t hz, const std::vector<int32_t>& pattern) {
    Packet p;
    assert(encode(hz, pattern, p) == Error::ok);
    assert(p.carrier_hz == static_cast<uint32_t>(hz));
    const uint64_t ticks = p.ticks_per_bit;
    assert(ticks >= 144 && ticks <= 289);
    const auto total = std::accumulate(pattern.begin(), pattern.end(), uint32_t{0});
    assert(p.bytes.size() >= 8 && p.bytes.size() % 4 == 0);
    const size_t words = p.bytes.size() / 4 - 1;
    assert(words - 1 <= std::numeric_limits<uint16_t>::max());
    assert(word(p, words) == total);
    assert(words == (3 * p.cycles + 31u) / 32u);

    // Independent reference: sample the original intervals at the centre
    // of each carrier cycle. An exact tie belongs to the earlier interval.
    size_t index = 0;
    uint64_t end_us = static_cast<uint32_t>(pattern.front());
    for (size_t bit = 0; bit < words * 32; ++bit) {
        const uint64_t centre_twice = (2 * (bit / 3) + 1) * 3 * ticks;
        while (centre_twice > 52 * end_us && index + 1 < pattern.size()) {
            end_us += static_cast<uint32_t>(pattern[++index]);
        }
        const bool expected = centre_twice <= 52 * total && index % 2 == 0 && bit % 3 == 0;
        const bool high = (word(p, bit / 32) & (1u << (bit % 32))) != 0;
        assert(high == expected);
        if (high) assert((bit + 1) * ticks <= 26 * total);
    }
    assert((word(p, words - 1) >> 31) == 0);
    return p;
}

void vectors() {
    // 260 source clocks per bit = 10 us per bit, 30 us per carrier.
    const auto p = check(33'333, {30, 30, 60});
    assert(p.ticks_per_bit == 260 && p.cycles == 4);
    assert((p.bytes == std::vector<uint8_t>{0x41, 0x02, 0, 0, 120, 0, 0, 0}));
    const auto mono = check(33'333, {960});
    assert(mono.bytes.size() == 16 && word(mono, 0) == 0x49249249);
    assert(word(mono, 1) == 0x92492492 && word(mono, 2) == 0x24924924);
    const auto padded = check(33'333, {330});
    assert(padded.bytes.size() == 12 && word(padded, 1) == 0 && word(padded, 2) == 330);
    assert(word(check(33'333, {15}), 0) == 1);
    assert(word(check(33'333, {45, 30, 45}), 0) == 0x209);
    assert(check(33'333, {46, 46, 46}).cycles == 5);
    assert(check(30'000, {100, 200}).ticks_per_bit == 289);
    assert(check(60'000, {100, 200}).ticks_per_bit == 144);
    const auto burst = check(38'000, {9000, 4500, 560, 560, 560, 1690, 560});
    assert(burst.ticks_per_bit == 228 && burst.cycles == 663);
    check(38'009, {500, 125, 815, 920});
    check(60'000, {1'999'999});
    check(30'000, std::vector<int32_t>(kMaxIntervals, 34));

    // Cover every nominal carrier in the prototype range.
    for (int32_t hz = kMinHz; hz <= kMaxHz; ++hz) {
        check(hz, {34, 35, 44, 63, 125, 101, 81});
    }
}

void invalid() {
    MockTransport mock;
    auto reject = [&](int32_t hz, const std::vector<int32_t>& p, Error expected) {
        assert(mock.transmit(hz, p) == expected);
        assert(mock.opens == 0 && mock.writes == 0 && !mock.active);
    };
    for (int32_t hz : {-1, 0, 29'999, 60'001, INT32_MAX}) reject(hz, {300}, Error::carrier);
    reject(38'000, {}, Error::length);
    reject(38'000, std::vector<int32_t>(kMaxIntervals + 1, 100), Error::length);
    for (int32_t v : {INT32_MIN, -1, 0, 1'999'900, 2'000'000, INT32_MAX}) {
        reject(38'000, {100, v}, Error::duration);
    }
    reject(33'333, {14}, Error::unrepresentable);
    reject(33'333, {30, 14, 600}, Error::unrepresentable);
    Packet stale = check(38'000, {120});
    assert(encode(38'000, {0}, stale) == Error::duration);
    assert(stale.bytes.empty() && stale.cycles == 0);
}

void failures() {
    using Fault = MockTransport::Fault;
    for (const auto& [fault, status] : std::vector<std::pair<Fault, Error>>{
             {Fault::unavailable, Error::unavailable}, {Fault::carrier, Error::setup},
             {Fault::duty, Error::setup}, {Fault::write, Error::write},
             {Fault::short_write, Error::short_write}}) {
        MockTransport mock;
        mock.fault = fault;
        assert(mock.transmit(38'000, {300}) == status);
        assert(mock.opens == 1 && mock.closes == (fault == Fault::unavailable ? 0u : 1u));
        assert(mock.writes == (status == Error::setup || status == Error::unavailable ? 0u : 1u));
        assert(!mock.active && mock.accepted.empty());
        mock.fault = Fault::none;
        assert(mock.transmit(38'000, {300}) == Error::ok);
        assert(mock.carrier == 38'000 && mock.duty == 0x00010003);
        assert(!mock.active && mock.accepted == check(38'000, {300}).bytes);
    }
}

void concurrent() {
    MockTransport mock;
    std::promise<void> entered, resume;
    mock.on_open = [&] { entered.set_value(); resume.get_future().wait(); };
    std::thread first([&] { assert(mock.transmit(38'000, {300}) == Error::ok); });
    entered.get_future().wait();
    assert(mock.transmit(40'000, {500}) == Error::busy);
    resume.set_value();
    first.join();
    assert(mock.opens == 1 && mock.closes == 1 && mock.writes == 1 && !mock.active);
    mock.on_open = {};
    assert(mock.transmit(40'000, {500}) == Error::ok);
}
}  // namespace

int main() {
    vectors();
    invalid();
    failures();
    concurrent();
    std::puts("PASS: 30,001 nominal carriers, timing, packing, bounds, failures and contention");
}
