// SPDX-License-Identifier: Apache-2.0
#include <android-base/file.h>
#include <android-base/properties.h>
#include <android-base/strings.h>

#include <algorithm>
#include <string>

int main() {
    const auto token = android::base::GetProperty("sys.dash.power_probe.request", "");
    if (token.size() != 32 || !std::all_of(token.begin(), token.end(), [](char c) {
            return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
        })) {
        return 1;
    }
    std::string value;
    if (!android::base::ReadFileToString("/dev/cpuctl/top-app/cpu.uclamp.min", &value)) {
        value = "?";
    }
    value = android::base::Trim(value);
    if (value.empty() || value.size() > 16) value = "?";
    return android::base::SetProperty("sys.dash.power_probe.reply", token + " " + value) ? 0 : 1;
}
