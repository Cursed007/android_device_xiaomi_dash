// SPDX-License-Identifier: Apache-2.0

#pragma once

#include "NodeIO.h"

#include <cstddef>
#include <mutex>
#include <optional>
#include <string>

namespace dash::health {

enum class SpeedFailure { None, InvalidArgument, StateUnavailable, Io };

struct SpeedPaths {
    std::string request;
    std::string applied;
    std::string smartRaw;
    std::string online;
};

struct SpeedState {
    int selectedMode = 2;
    std::optional<int> appliedSic;
    std::optional<int> appliedOrigin;
    bool online = false;
    std::string lastError;
};

struct PowerEvent {
    bool smartSic = false;
    bool usbChanged = false;
};

bool parsePowerEvent(const char* data, size_t size, PowerEvent* event);

class ChargingSpeedController {
  public:
    ChargingSpeedController(NodeIO& io, SpeedPaths paths, int initialMode = 2);

    bool setMode(int mode, std::string* error, SpeedFailure* failure = nullptr);
    bool reconcile(std::string* error);
    SpeedState state();

  private:
    struct FailedRequest {
        int desired;
        int observed;
        int thermal;
        std::string error;
        SpeedFailure failure;
    };

    bool apply(int mode, bool explicitRequest, std::string* error, SpeedFailure* failure = nullptr);
    std::optional<int> observeApplied(std::string* error);

    NodeIO& io_;
    const SpeedPaths paths_;
    std::mutex mutex_;
    SpeedState state_;
    std::optional<FailedRequest> failedRequest_;
};

}  // namespace dash::health
