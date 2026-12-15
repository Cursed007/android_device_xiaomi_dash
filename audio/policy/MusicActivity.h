// SPDX-License-Identifier: Apache-2.0
#pragma once

#include <cstdint>
#include <map>
#include <set>

namespace android::dash {
// Serialized by AudioPolicyService just like AudioPolicyManager's output list.
// One MTK stream per output, even if several apps use the same mixer.
class MusicActivity {
  public:
    bool start(int32_t output, int32_t port) {
        auto& ports = mActive[output];
        return ports.insert(port).second && ports.size() == 1;
    }

    bool stop(int32_t output, int32_t port) {
        auto it = mActive.find(output);
        if (it == mActive.end() || !it->second.erase(port) || !it->second.empty()) return false;
        mActive.erase(it);
        return true;
    }

    bool close(int32_t output) { return mActive.erase(output) != 0; }

  private:
    std::map<int32_t, std::set<int32_t>> mActive;
};
}  // namespace android::dash
