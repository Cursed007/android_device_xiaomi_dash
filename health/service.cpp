// SPDX-License-Identifier: Apache-2.0
#include "ChargingLimit.h"
#include "ChargingSpeed.h"
#include "NodeIO.h"

#include <aidl/vendor/lineage/health/BnChargingControl.h>
#include <aidl/vendor/lineage/health/BnFastCharge.h>
#include <android-base/logging.h>
#include <android-base/properties.h>
#include <android-base/strings.h>
#include <android-base/unique_fd.h>
#include <android/binder_manager.h>
#include <android/binder_process.h>
#include <cutils/uevent.h>

#include <algorithm>
#include <atomic>
#include <cerrno>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <unistd.h>

namespace {
using ndk::ScopedAStatus;
namespace lh = aidl::vendor::lineage::health;
namespace dh = dash::health;

ScopedAStatus unsupported() {
    return ScopedAStatus::fromExceptionCode(EX_UNSUPPORTED_OPERATION);
}
ScopedAStatus serviceFailed(const std::string& error) {
    LOG(WARNING) << error;
    return ScopedAStatus::fromServiceSpecificErrorWithMessage(STATUS_UNKNOWN_ERROR, error.c_str());
}
ScopedAStatus failed(const std::string& error) {
    LOG(WARNING) << error;
    return ScopedAStatus::fromExceptionCodeWithMessage(EX_ILLEGAL_STATE, error.c_str());
}

class ChargingControl final : public lh::BnChargingControl {
  public:
    explicit ChargingControl(std::shared_ptr<dh::ChargingLimitController> controller)
        : mController(std::move(controller)) {}
    ScopedAStatus getSupportedMode(int32_t* value) override {
        *value = 8;  // LIMIT only. No immediate toggle, deadline or electrical bypass.
        return ScopedAStatus::ok();
    }
    ScopedAStatus getChargingLimit(lh::ChargingLimitInfo* value) override {
        dh::ChargingLimit limit{};
        std::string error;
        if (!mController->get(&limit, &error)) return failed(error);
        value->min = limit.min;
        value->max = limit.max;
        return ScopedAStatus::ok();
    }
    ScopedAStatus setChargingLimit(const lh::ChargingLimitInfo& value) override {
        std::string error;
        if (!mController->set({value.min, value.max}, &error)) return serviceFailed(error);
        return ScopedAStatus::ok();
    }
    ScopedAStatus getChargingEnabled(bool*) override { return unsupported(); }
    ScopedAStatus setChargingEnabled(bool) override { return unsupported(); }
    ScopedAStatus getChargingDeadline(int64_t*) override { return unsupported(); }
    ScopedAStatus setChargingDeadline(int64_t) override { return unsupported(); }
    binder_status_t dump(int fd, const char**, uint32_t) override {
        dh::ChargingLimit limit{};
        std::string error;
        dprintf(fd, "Dash charging: LIMIT=8; programmed thresholds, not physical charge state\n");
        if (mController->get(&limit, &error))
            dprintf(fd, "Programmed min=%d max=%d\n", limit.min, limit.max);
        else
            dprintf(fd, "Threshold state unavailable: %s\n", error.c_str());
        return STATUS_OK;
    }
  private:
    std::shared_ptr<dh::ChargingLimitController> mController;
};

class FastCharge final : public lh::BnFastCharge {
  public:
    FastCharge(std::shared_ptr<dh::ChargingSpeedController> controller, bool enabled,
               std::shared_ptr<std::atomic_bool> eventReady)
        : mController(std::move(controller)), mEnabled(enabled), mEventReady(std::move(eventReady)) {}
    ScopedAStatus getSupportedFastChargeModes(int64_t* value) override {
        *value = mEnabled ? 6 : 0;
        return ScopedAStatus::ok();
    }
    ScopedAStatus getFastChargeMode(lh::FastChargeMode* value) override {
        std::lock_guard lock(mRequestMutex);
        *value = mEnabled ? static_cast<lh::FastChargeMode>(mController->state().selectedMode)
                          : lh::FastChargeMode::NONE;
        return ScopedAStatus::ok();
    }
    ScopedAStatus setFastChargeMode(lh::FastChargeMode value, lh::FastChargeMode* applied) override {
        std::lock_guard lock(mRequestMutex);
        if (!mEnabled) return unsupported();
        if (static_cast<int>(value) != 2 && static_cast<int>(value) != 4)
            return ScopedAStatus::fromExceptionCode(EX_ILLEGAL_ARGUMENT);
        if (!mEventReady->load()) return failed("Charging event receiver unavailable");
        const int previous = mController->state().selectedMode;
        std::string error;
        dh::SpeedFailure failure = dh::SpeedFailure::None;
        if (!mController->setMode(static_cast<int>(value), &error, &failure)) {
            if (failure == dh::SpeedFailure::InvalidArgument)
                return ScopedAStatus::fromExceptionCode(EX_ILLEGAL_ARGUMENT);
            return failure == dh::SpeedFailure::StateUnavailable ? failed(error) : serviceFailed(error);
        }
        if (!android::base::SetProperty("persist.vendor.dash.charging.speed_mode",
                                       std::to_string(static_cast<int>(value)))) {
            std::string rollbackError;
            if (!mController->setMode(previous, &rollbackError))
                LOG(ERROR) << "Speed policy persistence and rollback failed: " << rollbackError;
            return serviceFailed("Could not persist the accepted charging policy");
        }
        *applied = static_cast<lh::FastChargeMode>(mController->state().selectedMode);
        return ScopedAStatus::ok();
    }
    binder_status_t dump(int fd, const char**, uint32_t) override {
        const auto state = mController->state();
        dprintf(fd, "Dash speed gate=%d event_receiver=%d selected_policy=%d online=%d\n",
                mEnabled, mEventReady->load(), state.selectedMode, state.online);
        if (state.appliedSic) dprintf(fd, "Observed SIC grade=%d (not watts)\n", *state.appliedSic);
        else dprintf(fd, "Observed SIC grade=unknown\n");
        dprintf(fd, "Observed origin=%d (0=upper,16=sensing)\n", state.appliedOrigin.value_or(-1));
        dprintf(fd, "Last error: %s\n", state.lastError.c_str());
        return STATUS_OK;
    }
  private:
    std::shared_ptr<dh::ChargingSpeedController> mController;
    const bool mEnabled;
    std::mutex mRequestMutex;
    std::shared_ptr<std::atomic_bool> mEventReady;
};

// Socket failures degrade speed control; the independently registered LIMIT service stays alive.
void monitorEvents(std::shared_ptr<dh::ChargingSpeedController> controller,
                   std::shared_ptr<std::atomic_bool> ready, std::shared_ptr<dh::NodeIO> io) {
    constexpr char owner[] = "/sys/class/power_supply/usb/dash_sic_owner";
    android::base::unique_fd socket;
    unsigned backoff = 1;
    std::string previousError;
    auto report = [&](const std::string& error) {
        if (!error.empty() && error != previousError) LOG(WARNING) << error;
        previousError = error;
    };
    auto reconcile = [&] {
        std::string error;
        controller->reconcile(&error);
        report(error);
    };
    for (;;) {
        if (!socket.ok()) {
            ready->store(false);
            socket.reset(uevent_open_socket(64 * 1024, true));
            std::string value, error;
            // Subscribe before taking notification ownership or applying restored policy.
            const bool claimed = socket.ok() && io->read(owner, &value, &error) &&
                    (android::base::Trim(value) == "1" ||
                     (io->write(owner, "1", &error) && io->read(owner, &value, &error) &&
                      android::base::Trim(value) == "1"));
            if (!claimed) {
                report(error.empty() ? "Charging event receiver/ownership unavailable" : error);
                socket.reset();
                std::this_thread::sleep_for(std::chrono::seconds(backoff));
                backoff = std::min(backoff * 2, 30u);
                continue;
            }
            ready->store(true);
            backoff = 1;
            reconcile();
        }
        char message[4096];
        const auto length = uevent_kernel_multicast_recv(socket.get(), message, sizeof(message));
        if (length < 0) {
            if (errno == EINTR) continue;
            ready->store(false);
            socket.reset();
            report("Charging event socket lost; reconnecting before reconciliation");
            std::this_thread::sleep_for(std::chrono::seconds(backoff));
            backoff = std::min(backoff * 2, 30u);
            continue;
        }
        if (length == 0) continue;
        if (static_cast<size_t>(length) >= sizeof(message)) { reconcile(); continue; }
        dh::PowerEvent event{};
        if (dh::parsePowerEvent(message, static_cast<size_t>(length), &event)) reconcile();
    }
}
}  // namespace

int main(int argc, char** argv) {
    android::base::InitLogging(argv, android::base::LogdLogger(android::base::SYSTEM));
    (void)argc;
    ABinderProcess_setThreadPoolMaxThreadCount(4);
    auto io = std::make_shared<dh::PosixNodeIO>();
    auto limits = std::make_shared<dh::ChargingLimitController>(
            *io, "/sys/class/power_supply/battery/charge_control_start_threshold",
            "/sys/class/power_supply/battery/charge_control_end_threshold");
    const dh::SpeedPaths paths{
            "/sys/devices/virtual/thermal/thermal_message/charger_temp",
            "/sys/class/power_supply/usb/dash_sic_mode",
            "/sys/class/power_supply/usb/smart_sic_mode_raw",
            "/sys/class/power_supply/usb/online"};
    const int saved = android::base::GetIntProperty("persist.vendor.dash.charging.speed_mode", 2);
    auto speed = std::make_shared<dh::ChargingSpeedController>(*io, paths, saved);
    // Capabilities are static for this process; readiness may recover independently.
    const bool enabled = android::base::GetBoolProperty("persist.vendor.dash.charging.speed_enabled", false);
    auto eventReady = std::make_shared<std::atomic_bool>(false);
    if (!enabled) {
        std::string owner, error;
        constexpr char node[] = "/sys/class/power_supply/usb/dash_sic_owner";
        if (io->read(node, &owner, &error) && android::base::Trim(owner) == "1" &&
                !io->write(node, "0", &error)) LOG(WARNING) << error;
    }
    auto control = ndk::SharedRefBase::make<ChargingControl>(limits);
    auto fast = ndk::SharedRefBase::make<FastCharge>(speed, enabled, eventReady);
    CHECK_EQ(AServiceManager_addService(control->asBinder().get(),
              (std::string(lh::IChargingControl::descriptor) + "/default").c_str()), STATUS_OK);
    CHECK_EQ(AServiceManager_addService(fast->asBinder().get(),
              (std::string(lh::IFastCharge::descriptor) + "/default").c_str()), STATUS_OK);
    LOG(INFO) << "Dash charging LIMIT registered; speed requested=" << enabled << " restored_policy=" << speed->state().selectedMode;
    if (enabled) std::thread(monitorEvents, speed, eventReady, io).detach();
    ABinderProcess_joinThreadPool();
    return EXIT_FAILURE;
}
