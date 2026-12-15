// Copyright (C) 2026 The LineageOS Project
// SPDX-License-Identifier: Apache-2.0
#pragma once

#include <AudioPolicyInterface.h>

#include <utility>

namespace android::dash {
// Preserve the platform's client API. This delegate lets us observe HAL output
// closure even when the policy manager reopens an output internally.
class ForwardingClient : public AudioPolicyClientInterface {
  public:
    explicit ForwardingClient(AudioPolicyClientInterface& client) : mClient(client) {}
    status_t getAudioPolicyConfig(media::AudioPolicyConfig* config) override {
        return mClient.getAudioPolicyConfig(config);
    }
    audio_module_handle_t loadHwModule(const char* name) override {
        return mClient.loadHwModule(name);
    }
    status_t openOutput(audio_module_handle_t module, audio_io_handle_t* output,
                        audio_config_t* halConfig, audio_config_base_t* mixerConfig,
                        const sp<DeviceDescriptorBase>& device, uint32_t* latencyMs,
                        audio_output_flags_t* flags, audio_attributes_t audioAttributes,
                        int32_t mixPortHalId) override {
        return mClient.openOutput(module, output, halConfig, mixerConfig, device, latencyMs, flags,
                                  audioAttributes, mixPortHalId);
    }
    audio_io_handle_t openDuplicateOutput(audio_io_handle_t output1,
                                          audio_io_handle_t output2) override {
        return mClient.openDuplicateOutput(output1, output2);
    }
    status_t closeOutput(audio_io_handle_t output) override { return mClient.closeOutput(output); }
    status_t suspendOutput(audio_io_handle_t output) override {
        return mClient.suspendOutput(output);
    }
    status_t restoreOutput(audio_io_handle_t output) override {
        return mClient.restoreOutput(output);
    }
    status_t openInput(audio_module_handle_t module, audio_io_handle_t* input,
                       audio_config_t* config, audio_devices_t* device, const String8& address,
                       audio_source_t source, audio_input_flags_t flags,
                       int32_t mixPortHalId) override {
        return mClient.openInput(module, input, config, device, address, source, flags,
                                 mixPortHalId);
    }
    status_t closeInput(audio_io_handle_t input) override { return mClient.closeInput(input); }
    status_t setPortsVolume(const std::vector<audio_port_handle_t>& ports, float volume, bool muted,
                            audio_io_handle_t output, int delayMs) override {
        return mClient.setPortsVolume(ports, volume, muted, output, delayMs);
    }
    void setParameters(audio_io_handle_t ioHandle, const String8& keyValuePairs,
                       int delayMs) override {
        mClient.setParameters(ioHandle, keyValuePairs, delayMs);
    }
    String8 getParameters(audio_io_handle_t ioHandle, const String8& keys) override {
        return mClient.getParameters(ioHandle, keys);
    }
    status_t setVoiceVolume(float volume, int delayMs) override {
        return mClient.setVoiceVolume(volume, delayMs);
    }
    status_t moveEffects(audio_session_t session, audio_io_handle_t srcOutput,
                         audio_io_handle_t dstOutput) override {
        return mClient.moveEffects(session, srcOutput, dstOutput);
    }
    void setEffectSuspended(int effectId, audio_session_t sessionId, bool suspended) override {
        mClient.setEffectSuspended(effectId, sessionId, suspended);
    }
    status_t createAudioPatch(const struct audio_patch* patch, audio_patch_handle_t* handle,
                              int delayMs) override {
        return mClient.createAudioPatch(patch, handle, delayMs);
    }
    status_t releaseAudioPatch(audio_patch_handle_t handle, int delayMs) override {
        return mClient.releaseAudioPatch(handle, delayMs);
    }
    status_t setAudioPortConfig(const struct audio_port_config* config, int delayMs) override {
        return mClient.setAudioPortConfig(config, delayMs);
    }
    void onAudioPortListUpdate() override { mClient.onAudioPortListUpdate(); }
    void onAudioPatchListUpdate() override { mClient.onAudioPatchListUpdate(); }
    void onAudioVolumeGroupChanged(volume_group_t group, int flags) override {
        mClient.onAudioVolumeGroupChanged(group, flags);
    }
    audio_unique_id_t newAudioUniqueId(audio_unique_id_use_t use) override {
        return mClient.newAudioUniqueId(use);
    }
    void onDynamicPolicyMixStateUpdate(String8 regId, int32_t state) override {
        mClient.onDynamicPolicyMixStateUpdate(std::move(regId), state);
    }
    void onRecordingConfigurationUpdate(int event, const record_client_info_t* clientInfo,
                                        const audio_config_base_t* clientConfig,
                                        std::vector<effect_descriptor_t> clientEffects,
                                        const audio_config_base_t* deviceConfig,
                                        std::vector<effect_descriptor_t> effects,
                                        audio_patch_handle_t patchHandle,
                                        audio_source_t source) override {
        mClient.onRecordingConfigurationUpdate(event, clientInfo, clientConfig,
                                               std::move(clientEffects), deviceConfig,
                                               std::move(effects), patchHandle, source);
    }
    void onRoutingUpdated() override { mClient.onRoutingUpdated(); }
    void onVolumeRangeInitRequest() override { mClient.onVolumeRangeInitRequest(); }
    void setSoundTriggerCaptureState(bool active) override {
        mClient.setSoundTriggerCaptureState(active);
    }
    status_t getAudioPort(struct audio_port_v7* port) override {
        return mClient.getAudioPort(port);
    }
    status_t updateSecondaryOutputs(
        const TrackSecondaryOutputsMap& trackSecondaryOutputs) override {
        return mClient.updateSecondaryOutputs(trackSecondaryOutputs);
    }
    status_t setDeviceConnectedState(const struct audio_port_v7* port,
                                     media::DeviceConnectedState state) override {
        return mClient.setDeviceConnectedState(port, state);
    }
    status_t invalidateTracks(const std::vector<audio_port_handle_t>& portIds) override {
        return mClient.invalidateTracks(portIds);
    }
    status_t getAudioMixPort(const struct audio_port_v7* devicePort, struct audio_port_v7* mixPort,
                             int32_t mixPortHalId) override {
        return mClient.getAudioMixPort(devicePort, mixPort, mixPortHalId);
    }
    status_t setTracksInternalMute(
        const std::vector<media::TrackInternalMuteInfo>& tracksInternalMute) override {
        return mClient.setTracksInternalMute(tracksInternalMute);
    }
    status_t getMmapPolicyInfos(
        media::audio::common::AudioMMapPolicyType policyType,
        std::vector<media::audio::common::AudioMMapPolicyInfo>* policyInfos) override {
        return mClient.getMmapPolicyInfos(policyType, policyInfos);
    }
    error::BinderResult<bool> checkPermissionForInput(const AttributionSourceState& attr,
                                                      const PermissionReqs& req) override {
        return mClient.checkPermissionForInput(attr, req);
    }
    status_t getFlushFromFrameSupport(
        audio_module_handle_t module, const media::audio::common::AudioPortConfig& config,
        media::audio::common::FlushFromFrameSupport* support) const override {
        return mClient.getFlushFromFrameSupport(module, config, support);
    }

  protected:
    AudioPolicyClientInterface& mClient;
};
}  // namespace android::dash
