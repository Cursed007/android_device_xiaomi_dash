// SPDX-License-Identifier: Apache-2.0
#pragma once

#include "encoder.h"

#include <functional>
#include <mutex>
#include <utility>

namespace dash::ir {

// A synchronous test double. Inspect state only between requests.
class MockTransport {
  public:
    enum class Fault { none, unavailable, carrier, duty, write, short_write };
    Fault fault = Fault::none;
    std::function<void()> on_open;
    unsigned opens = 0, closes = 0, writes = 0;
    bool active = false;
    uint32_t carrier = 0, duty = 0;
    std::vector<uint8_t> accepted;

    Error transmit(int32_t hz, const std::vector<int32_t>& pattern) {
        Packet packet;
        const Error result = encode(hz, pattern, packet);
        if (result != Error::ok) return result;
        std::unique_lock<std::mutex> lock(mutex_, std::try_to_lock);
        if (!lock) return Error::busy;
        ++opens;
        if (fault == Fault::unavailable) return Error::unavailable;
        struct Session {
            MockTransport& mock;
            ~Session() {
                mock.active = false;
                ++mock.closes;
            }
        } session{*this};
        if (on_open) on_open();
        if (fault == Fault::carrier) return Error::setup;
        carrier = packet.carrier_hz;
        if (fault == Fault::duty) return Error::setup;
        duty = kDuty;
        active = true;
        ++writes;
        if (fault == Fault::write) return Error::write;
        // Retrying the remaining bytes would create a different transaction.
        if (fault == Fault::short_write) return Error::short_write;
        accepted = std::move(packet.bytes);
        return Error::ok;
    }

  private:
    std::mutex mutex_;
};

}  // namespace dash::ir
