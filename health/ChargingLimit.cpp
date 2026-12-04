// SPDX-License-Identifier: Apache-2.0

#include "ChargingLimit.h"

#include <charconv>
#include <system_error>
#include <utility>

namespace dash::health {
namespace {

constexpr int kHysteresis = 5;
constexpr int kReleaseMax = 100;
constexpr int kSnapshotAttempts = 3;
constexpr char kAsciiWhitespace[] = " \t\n\r\f\v";

bool isValidLimit(const ChargingLimit& limit) {
    if (limit.max == kReleaseMax) {
        return limit.min == 0;
    }
    return limit.max >= kHysteresis && limit.max < kReleaseMax &&
           limit.min == limit.max - kHysteresis;
}

bool readThreshold(NodeIO& io, const std::string& path, int* threshold, std::string* error) {
    std::string value;
    if (!io.read(path, &value, error)) {
        return false;
    }

    const auto start = value.find_first_not_of(kAsciiWhitespace);
    if (start != std::string::npos && value[start] >= '0' && value[start] <= '9') {
        const char* end = value.data() + value.find_last_not_of(kAsciiWhitespace) + 1;
        const auto parsed = std::from_chars(value.data() + start, end, *threshold);
        if (parsed.ec == std::errc{} && parsed.ptr == end) {
            return true;
        }
    }

    *error = "Invalid decimal charging threshold from " + path;
    return false;
}

}  // namespace

ChargingLimitController::ChargingLimitController(NodeIO& io, std::string minPath, std::string maxPath)
    : io_(io), minPath_(std::move(minPath)), maxPath_(std::move(maxPath)) {}

bool ChargingLimitController::get(ChargingLimit* limit, std::string* error) {
    const std::lock_guard<std::mutex> lock(mutex_);
    return readLimit(limit, error);
}

bool ChargingLimitController::set(const ChargingLimit& limit, std::string* error) {
    const std::lock_guard<std::mutex> lock(mutex_);
    if (!isValidLimit(limit)) {
        *error = "Unsupported pair of charging thresholds";
        return false;
    }

    ChargingLimit current;
    if (!readLimit(&current, error)) {
        return false;
    }
    if (current.min == limit.min && current.max == limit.max) {
        return true;
    }

    // MAX configures Navigation. MIN verifies the corresponding hysteresis.
    if (!io_.write(maxPath_, std::to_string(limit.max), error)) {
        *error = "Maximum threshold write failed and may have changed the thresholds: " + *error;
        return false;
    }
    if (!io_.write(minPath_, std::to_string(limit.min), error)) {
        *error = "Minimum threshold write failed after writing maximum, possibly leaving a partial update: " +
                 *error;
        return false;
    }

    ChargingLimit actual;
    if (!readLimit(&actual, error)) {
        *error = "Could not verify charging thresholds after writing: " + *error;
        return false;
    }
    if (actual.min != limit.min || actual.max != limit.max) {
        *error = "Charging threshold readback did not match the request";
        return false;
    }
    return true;
}

bool ChargingLimitController::readLimit(ChargingLimit* limit, std::string* error) {
    for (int attempt = 0; attempt < kSnapshotAttempts; ++attempt) {
        ChargingLimit current;
        int lastMax;
        if (!readThreshold(io_, maxPath_, &current.max, error) ||
            !readThreshold(io_, minPath_, &current.min, error) ||
            !readThreshold(io_, maxPath_, &lastMax, error)) {
            return false;
        }
        if (current.max != lastMax) {
            *error = "Maximum charging threshold changed while reading the limits";
            continue;
        }
        if (!isValidLimit(current)) {
            *error = "Kernel returned an invalid charging threshold pair";
            continue;
        }
        *limit = current;
        error->clear();
        return true;
    }
    return false;
}

}  // namespace dash::health
