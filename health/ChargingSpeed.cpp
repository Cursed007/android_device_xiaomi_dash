// SPDX-License-Identifier: Apache-2.0

#include "ChargingSpeed.h"

#include <string_view>
#include <unordered_set>
#include <utility>

namespace dash::health {
namespace {

constexpr int kBalancedMode = 2;
constexpr int kTopMode = 4;
constexpr int kTopSic = 8;
constexpr int kNoSic = -1;

constexpr std::string_view kSmartSicField = "POWER_SUPPLY_SMART_SIC_MODE";
constexpr std::string_view kSupplyNameField = "POWER_SUPPLY_NAME";

std::string_view trimNodeValue(std::string_view value) {
    constexpr std::string_view whitespace = " \t\r\n";
    const auto first = value.find_first_not_of(whitespace);
    if (first == std::string_view::npos) {
        return {};
    }
    return value.substr(first, value.find_last_not_of(whitespace) - first + 1);
}

std::optional<int> parseSicGrade(std::string_view value) {
    if (value.size() == 1 &&
        (value[0] == '0' || value[0] == '2' || value[0] == '4' || value[0] == '8')) {
        return value[0] - '0';
    }
    return std::nullopt;
}

std::optional<int> readSic(NodeIO& io, const std::string& path, std::string* error, bool withOrigin = false) {
    std::string text;
    if (!io.read(path, &text, error)) {
        return std::nullopt;
    }

    const auto value = trimNodeValue(text);
    if (value == "-1") {
        return kNoSic;
    }
    if (withOrigin && (value == "16" || value == "18" || value == "20" || value == "24")) {
        return value == "16" ? 16 : value == "18" ? 18 : value == "20" ? 20 : 24;
    }
    const auto grade = parseSicGrade(value);
    if (!grade) {
        *error = "Invalid SIC value at " + path;
    }
    return grade;
}

}  // namespace

bool parsePowerEvent(const char* data, size_t size, PowerEvent* event) {
    *event = {};
    if (data == nullptr || size == 0 || data[size - 1] != '\0') {
        return false;
    }

    PowerEvent parsed;
    std::unordered_set<std::string_view> keys;
    std::string_view remaining(data, size);
    while (!remaining.empty()) {
        const auto end = remaining.find('\0');
        const auto field = remaining.substr(0, end);
        remaining.remove_prefix(end + 1);

        const auto separator = field.find('=');
        const auto key = field.substr(0, separator);
        if (separator == std::string_view::npos) {
            // The kernel preamble is not a key/value field.
            if (key == kSmartSicField || key == kSupplyNameField) {
                return false;
            }
            continue;
        }
        if (!keys.insert(key).second) {
            return false;
        }

        const auto value = field.substr(separator + 1);
        if (key == kSmartSicField) {
            if (!parseSicGrade(value)) {
                return false;
            }
            parsed.smartSic = true;
        } else if (key == kSupplyNameField) {
            if (value.empty()) {
                return false;
            }
            parsed.usbChanged = value == "usb";
        }
    }
    *event = parsed;
    return event->smartSic || event->usbChanged;
}

ChargingSpeedController::ChargingSpeedController(NodeIO& io, SpeedPaths paths, int initialMode)
    : io_(io), paths_(std::move(paths)) {
    state_.selectedMode = initialMode == kTopMode ? kTopMode : kBalancedMode;
}

bool ChargingSpeedController::setMode(int mode, std::string* error, SpeedFailure* failure) {
    if (failure) *failure = SpeedFailure::None;
    std::lock_guard lock(mutex_);
    error->clear();
    if (mode != kBalancedMode && mode != kTopMode) {
        if (failure) *failure = SpeedFailure::InvalidArgument;
        *error = "Unsupported charging speed mode " + std::to_string(mode);
        state_.lastError = *error;
        return false;
    }

    const bool success = apply(mode, true, error, failure);
    if (success) {
        state_.selectedMode = mode;
    }
    state_.lastError = *error;
    return success;
}

bool ChargingSpeedController::reconcile(std::string* error) {
    std::lock_guard lock(mutex_);
    error->clear();
    const bool success = apply(state_.selectedMode, false, error);
    state_.lastError = *error;
    return success;
}

SpeedState ChargingSpeedController::state() {
    std::lock_guard lock(mutex_);
    return state_;
}

std::optional<int> ChargingSpeedController::observeApplied(std::string* error) {
    const auto actual = readSic(io_, paths_.applied, error, true);
    state_.appliedSic = actual && *actual != kNoSic ? std::optional<int>(*actual & 0xF) : std::nullopt;
    state_.appliedOrigin = actual && *actual != kNoSic ? std::optional<int>(*actual & 0x10) : std::nullopt;
    return actual;
}

bool ChargingSpeedController::apply(int mode, bool explicitRequest, std::string* error, SpeedFailure* failure) {
    state_.online = false;
    state_.appliedSic.reset();
    state_.appliedOrigin.reset();
    std::string onlineText;
    if (!io_.read(paths_.online, &onlineText, error)) {
        if (failure) *failure = SpeedFailure::StateUnavailable;
        return false;
    }
    const auto online = trimNodeValue(onlineText);
    if (online == "0") {
        failedRequest_.reset();
        return true;
    }
    if (online != "1") {
        if (failure) *failure = SpeedFailure::StateUnavailable;
        *error = "Invalid USB online value at " + paths_.online;
        return false;
    }

    state_.online = true;
    const auto actual = observeApplied(error);
    if (!actual) {
        if (failure) *failure = SpeedFailure::StateUnavailable;
        return false;
    }

    int desired = 0;
    if (mode == kTopMode) {
        const auto raw = readSic(io_, paths_.smartRaw, error);
        if (!raw) {
            if (failure) *failure = SpeedFailure::StateUnavailable;
            return false;
        }
        // Source is atomic with the policy write; never infer it from a pending event.
        desired = 0x10 | (*raw == kNoSic ? kTopSic : *raw);
    }

    // A USB grade by itself does not guarantee that mi_thermald saw the request.
    const int grade = desired & 0xf;
    const auto thermal = readSic(io_, paths_.request, error);
    if (!thermal) {
        if (failure) *failure = SpeedFailure::StateUnavailable;
        return false;
    }
    if (*actual == desired && *thermal == grade) {
        failedRequest_.reset();
        return true;
    }
    // A failed request can itself cause a USB event. Retry when the driver
    // state or target changes, on reconnect, or on explicit user selection.
    if (!explicitRequest && failedRequest_ && failedRequest_->desired == desired &&
        failedRequest_->observed == *actual && failedRequest_->thermal == *thermal) {
        if (failure) *failure = failedRequest_->failure;
        *error = failedRequest_->error;
        return false;
    }

    std::string writeError;
    // One real write triggers the stock IN_MODIFY listener. Only the driver sees
    // the origin suffix. The read interface always returns the plain grade.
    const auto request = std::to_string(grade) + (mode == kTopMode ? ":smart" : ":manual");
    const bool written = io_.write(paths_.request, request, &writeError);
    const auto readback = observeApplied(error);
    const auto published = readSic(io_, paths_.request, error);
    if (!written) {
        *error = std::move(writeError);
    } else if (published != grade) {
        if (published) *error = paths_.request + " failed thermal grade verification";
    } else if (readback == desired) {
        failedRequest_.reset();
        return true;
    } else if (readback) {
        *error = paths_.applied + " readback was " + std::to_string(*readback) +
                 ", expected " + std::to_string(desired);
    }
    const auto kind = !written ? SpeedFailure::Io
            : (!published || !readback || *readback == kNoSic) ? SpeedFailure::StateUnavailable : SpeedFailure::Io;
    if (failure) *failure = kind;
    failedRequest_ = FailedRequest{desired, readback.value_or(*actual),
                                   published.value_or(*thermal), *error, kind};
    return false;
}

}  // namespace dash::health
