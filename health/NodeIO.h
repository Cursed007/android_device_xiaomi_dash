// SPDX-License-Identifier: Apache-2.0

#pragma once

#include <string>

namespace dash::health {

class NodeIO {
  public:
    virtual ~NodeIO() = default;
    virtual bool read(const std::string& path, std::string* value, std::string* error) = 0;
    virtual bool write(const std::string& path, const std::string& value, std::string* error) = 0;
};

class PosixNodeIO final : public NodeIO {
  public:
    bool read(const std::string& path, std::string* value, std::string* error) override;
    bool write(const std::string& path, const std::string& value, std::string* error) override;
};

}  // namespace dash::health
