// SPDX-License-Identifier: Apache-2.0

#pragma once

#include "NodeIO.h"

#include <mutex>
#include <string>

namespace dash::health {

struct ChargingLimit {
    int min;
    int max;
};

class ChargingLimitController {
  public:
    ChargingLimitController(NodeIO& io, std::string minPath, std::string maxPath);

    bool get(ChargingLimit* limit, std::string* error);
    bool set(const ChargingLimit& limit, std::string* error);

  private:
    bool readLimit(ChargingLimit* limit, std::string* error);

    NodeIO& io_;
    const std::string minPath_;
    const std::string maxPath_;
    std::mutex mutex_;
};

}  // namespace dash::health
