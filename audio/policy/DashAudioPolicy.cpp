// Copyright (C) The Android Open Source Project
// SPDX-License-Identifier: Apache-2.0

#include <AudioPolicyManager.h>
#include <android-base/properties.h>

#include <type_traits>

#include "ForwardingClient.h"
#include "MusicActivity.h"

namespace android {
namespace dash {
namespace {

class DashClient final : public ForwardingClient {
  public:
    using ForwardingClient::ForwardingClient;

    void startMusic(audio_io_handle_t output, audio_port_handle_t port) {
        if (mMusic.start(output, port)) {
            mClient.setParameters(output, String8("customStartStreamType=3"));
        }
    }

    void stopMusic(audio_io_handle_t output, audio_port_handle_t port) {
        if (mMusic.stop(output, port)) endMusic(output);
    }

    // AudioPolicyManager::closeOutput is not virtual. The HAL client sees
    // normal, forced, and internal reopen paths before the handle is retired.
    status_t closeOutput(audio_io_handle_t output) override {
        if (mMusic.close(output)) endMusic(output);
        return mClient.closeOutput(output);
    }

  private:
    void endMusic(audio_io_handle_t output) {
        mClient.setParameters(output, String8("customStopStreamType=3"));
    }

    MusicActivity mMusic;
};

// The base manager also closes outputs in its destructor. Construct the
// client first so it outlives that cleanup, even after a failed initialize().
struct ClientOwner {
    explicit ClientOwner(AudioPolicyClientInterface& client) : mDashClient(client) {}
    DashClient mDashClient;
};

class DashPolicy final : private ClientOwner, public AudioPolicyManager {
  public:
    DashPolicy(const sp<const AudioPolicyConfig>& config, EngineInstance&& engine,
               AudioPolicyClientInterface& client)
        : ClientOwner(client), AudioPolicyManager(config, std::move(engine), &mDashClient) {}

    status_t startOutput(audio_port_handle_t port, float* volume, bool* muted) override {
        const auto status = AudioPolicyManager::startOutput(port, volume, muted);
        if (status != NO_ERROR) return status;
        const auto output = mOutputs.getOutputForClient(port);
        if (output == nullptr || output->isDuplicated() ||
            output->mIoHandle == AUDIO_IO_HANDLE_NONE)
            return status;
        const auto client = output->getClient(port);
        if (client != nullptr && client->stream() == AUDIO_STREAM_MUSIC &&
            client->attributes().usage == AUDIO_USAGE_MEDIA &&
            output->supportedDevices().types().count(AUDIO_DEVICE_OUT_SPEAKER)) {
            mDashClient.startMusic(output->mIoHandle, port);
        }
        return status;
    }

    status_t stopOutput(audio_port_handle_t port) override {
        const auto output = mOutputs.getOutputForClient(port);
        const auto handle = output == nullptr ? AUDIO_IO_HANDLE_NONE : output->mIoHandle;
        const auto status = AudioPolicyManager::stopOutput(port);
        if (status == NO_ERROR && handle != AUDIO_IO_HANDLE_NONE) {
            mDashClient.stopMusic(handle, port);
        }
        return status;
    }
};

}  // namespace
}  // namespace dash

// Match the platform factory's AIDL and XML configuration paths. All routing
// and volume decisions remain in the ROM's default AudioPolicyManager.
extern "C" __attribute__((visibility("default"))) AudioPolicyInterface* createAudioPolicyManager(
    AudioPolicyClientInterface* client) {
    media::AudioPolicyConfig hal;
    const bool fromHal = client->getAudioPolicyConfig(&hal) == OK;
    auto config = fromHal ? AudioPolicyConfig::loadFromApmAidlConfigWithFallback(hal)
                          : AudioPolicyConfig::loadFromApmXmlConfigWithFallback();
    const auto& suffix = config->getEngineLibraryNameSuffix();
    auto engine = fromHal ? loadApmEngineLibraryAndCreateEngine(suffix, hal.engineConfig)
                          : loadApmEngineLibraryAndCreateEngine(suffix);
    const bool enabled = base::GetBoolProperty("ro.debuggable", false) &&
                         base::GetProperty("ro.build.type", "") == "userdebug" &&
                         base::GetProperty("ro.product.device", "") == "dash";
    std::unique_ptr<AudioPolicyManager> manager;
    if (enabled) {
        manager = std::make_unique<dash::DashPolicy>(config, std::move(engine), *client);
    } else {
        manager = std::make_unique<AudioPolicyManager>(config, std::move(engine), client);
    }
    if (manager->initialize() != NO_ERROR) return nullptr;
    return manager.release();
}

extern "C" __attribute__((visibility("default"))) void destroyAudioPolicyManager(
    AudioPolicyInterface* manager) {
    delete manager;
}

static_assert(
    std::is_same_v<decltype(&createAudioPolicyManager), CreateAudioPolicyManagerInstance>);
static_assert(
    std::is_same_v<decltype(&destroyAudioPolicyManager), DestroyAudioPolicyManagerInstance>);
}  // namespace android
