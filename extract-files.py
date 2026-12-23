#!/usr/bin/env -S PYTHONPATH=../../../tools/extract-utils python3
#
# SPDX-FileCopyrightText: The LineageOS Project
# SPDX-License-Identifier: Apache-2.0
#

import hashlib
import os
import sys
from pathlib import Path

from extract_utils.file import File
from extract_utils.fixups_blob import (
    BlobFixupCtx,
    blob_fixup,
    blob_fixups_user_type,
)
from extract_utils.fixups_lib import (
    lib_fixups,
    lib_fixups_user_type,
)
from extract_utils.main import (
    ExtractUtils,
    ExtractUtilsModule,
)

namespace_imports = [
    'device/xiaomi/dash',
    'hardware/mediatek',
    'hardware/mediatek/libmtkperf_client',
    'hardware/xiaomi',
]


# Raw OS4.0.2.0.XPLMIXM hashes and file offsets. Only resize operator new
# calls that construct android::GraphicBuffer. In libmicamera_hal_core.so
# 0x43f280 allocates a RequestThread with the same immediate.
GRAPHIC_BUFFER_ALLOCATIONS = {
    'libcodec2_fsr.so': (
        'fa8895fcf1de0e7627095a1d9e7bec2936db005265e0b2f221d2cdf2823b2804',
        (0x211f8, 0x216a8),
    ),
    'libcom.xiaomi.grallocutils.so': (
        '92a20abf64058e330e152aedc078971519cc221574887a3829351dc7e435603a',
        (0x407c, 0x4200, 0x4430),
    ),
    'libswtcc.so': (
        '2d0eccfec5989c40ef37f2b08fdbc8d2ea733b9de7b32b20ff12fe75f6e88c43',
        (0x1997c,),
    ),
    'libmicamera_hal_core.so': (
        '8b38b916c5b2e755aeadb4185dfe60300d013fc44288047fafab9f1c3f56ea97',
        (0x3113c4, 0x313d78),
    ),
}


def blob_fixup_graphic_buffer_size(
    ctx: BlobFixupCtx,
    file: File,
    file_path: str,
    *args,
    **kwargs,
):
    expected, offsets = GRAPHIC_BUFFER_ALLOCATIONS[file.basename]
    with open(file_path, 'r+b') as f:
        data = f.read()
        if hashlib.sha256(data).hexdigest() != expected:
            raise ValueError(f'{file.dst}: review GraphicBuffer sites for this build')
        for offset in offsets:
            if data[offset:offset + 4] != bytes.fromhex('00208052'):  # mov w0, #0x100
                raise ValueError(f'{file.dst}: unexpected instruction at {offset:#x}')
        for offset in offsets:
            f.seek(offset)
            f.write(bytes.fromhex('00a68152'))  # mov w0, #0xd30


def blob_fixup_zero_wlan_wakelock_cfg(
    ctx: BlobFixupCtx,
    file: File,
    file_path: str,
    *args,
    **kwargs,
):
    with open(file_path, 'rb') as f:
        data = f.read()
    # Match the packaged Dash WLAN settings even when extracting a stock image
    # that already carries wake-lock overrides. Leave unrelated keys alone.
    import re
    for key, value in (
        (b'ScreenOnBeaconTimeoutCount', b'20'),
        (b'BcnTimeoutCountBT', b'25'),
        (b'AisRoamingNumber', b'2'),
        (b'CoexFddSupport', b'1'),
    ):
        data = re.sub(rb'(?m)^(' + key + rb'[ \t]+)[0-9]+(?=[ \t\r]*$)',
                      lambda match: match[1] + value, data)
    if b'WakeLockThreadTO' in data:
        with open(file_path, 'wb') as f:
            f.write(data)
        return
    if not data.endswith(b'\n'):
        data += b'\n'
    data = (
        b'# Zero the per-event wake-lock grace periods so WLAN timeout never '
        b'blocks suspend\n'
        b'WakeLockThreadTO 0\n'
        b'WakeLockRxTO 0\n'
        b'WakeLockTimerTO 0\n'
    ) + data
    with open(file_path, 'wb') as f:
        f.write(data)


def blob_fixup_displayconfig(
    ctx: BlobFixupCtx,
    file: File,
    file_path: str,
    *args,
    **kwargs,
):
    with open(file_path, 'r') as f:
        data = f.read()

    ramps = (
        '    <!-- Brightness ramps (perceptual brightness per second). Without them the framework falls\n'
        '         back to config_brightness_ramp_rate_*, which the overlay sets above the 0-255 scale, so\n'
        '         every change was clamped to 1.0/s and auto brightness jumped instead of fading.\n'
        '         Slow ramps are used by auto brightness, fast ones by manual changes. -->\n'
        '    <screenBrightnessRampFastDecrease>0.50</screenBrightnessRampFastDecrease>\n'
        '    <screenBrightnessRampFastIncrease>0.60</screenBrightnessRampFastIncrease>\n'
        '    <screenBrightnessRampSlowDecrease>0.10</screenBrightnessRampSlowDecrease>\n'
        '    <screenBrightnessRampSlowIncrease>0.15</screenBrightnessRampSlowIncrease>\n'
        '    <screenBrightnessRampIncreaseMaxMillis>2000</screenBrightnessRampIncreaseMaxMillis>\n'
        '    <screenBrightnessRampDecreaseMaxMillis>3000</screenBrightnessRampDecreaseMaxMillis>\n'
    )
    thresholds = (
        '    <!-- tsl2525_als reports integer lux: require more than 1 lux of change before\n'
        '         brightening, so a reading that toggles between N and N+1 does not move the screen.\n'
        '         Percentages still come from config_ambientBrighteningThresholds. -->\n'
        '    <ambientBrightnessChangeThresholds>\n'
        '        <brighteningThresholds>\n'
        '            <minimum>1</minimum>\n'
        '        </brighteningThresholds>\n'
        '    </ambientBrightnessChangeThresholds>\n'
        '    <ambientBrightnessChangeThresholdsIdle>\n'
        '        <brighteningThresholds>\n'
        '            <minimum>1</minimum>\n'
        '        </brighteningThresholds>\n'
        '    </ambientBrightnessChangeThresholdsIdle>\n'
    )

    refresh_rate = (
        '    <!-- DisplayModeDirector prefers these values over the framework config.xml resources.\n'
        '         Keep the 60 Hz default for the Settings picker (via config_defaultRefreshRate), but let\n'
        "         the framework's effective default be 120 so the render range is [min, 120] instead of\n"
        '         being capped at 60 by a [0,60] default vote. -->\n'
        '    <refreshRate>\n'
        '        <defaultRefreshRate>120</defaultRefreshRate>\n'
        '    </refreshRate>\n'
    )

    hbm_anchor = '    </highBrightnessMode>\n'
    ramp_anchor = '    <ambientLightHorizonLong>1500</ambientLightHorizonLong>\n'
    threshold_anchor = '    <ambientLightHorizonShort>1000</ambientLightHorizonShort>\n'

    if hbm_anchor in data and '<defaultRefreshRate>' not in data:
        data = data.replace(hbm_anchor, hbm_anchor + refresh_rate, 1)
    if ramp_anchor in data and 'screenBrightnessRampFastDecrease' not in data:
        data = data.replace(ramp_anchor, ramps + ramp_anchor, 1)
    if threshold_anchor in data and 'ambientBrightnessChangeThresholds' not in data:
        data = data.replace(threshold_anchor, threshold_anchor + thresholds, 1)

    # Apply after the stock anchors above, keeping the ramp and low-lux floor.
    data = data.replace(ramp_anchor, ramp_anchor.replace('1500', '10000'), 1)
    data = data.replace(threshold_anchor, threshold_anchor.replace('1000', '2000'), 1)

    with open(file_path, 'w') as f:
        f.write(data)


def lib_fixup_vendor_suffix(lib: str, partition: str, *args, **kwargs):
    return f'{lib}_{partition}' if partition == 'vendor' else None


lib_fixups: lib_fixups_user_type = {
    **lib_fixups,
    (
        'libneuron_graph_delegate.mtk',
        'libnir_neon_driver_ndk.mtk.vndk',
        'libtflite_mtk',
        'vendor.mediatek.hardware.apuware.apusys-V5-ndk',
        'vendor.mediatek.hardware.apuware.utils-V1-ndk',
        'vendor.mediatek.hardware.apuware.utils@2.0',
        'vendor.mediatek.hardware.neuropilot.agent-V1-ndk',
        'vendor.mediatek.hardware.videotelephony-V1-ndk'
    ): lib_fixup_vendor_suffix,
}


blob_fixups: blob_fixups_user_type = {
    'vendor/bin/mnld' : blob_fixup()
        .replace_needed('android.hardware.sensors-V2-ndk.so', 'android.hardware.sensors-V3-ndk.so')
        .replace_needed('libmnl.so', 'libmnl_mtk.so'),
    (
        'odm/bin/hw/vendor.xiaomi.hw.touchfeature-service',
        'odm/lib64/libadaptivehdr.so',
        'odm/lib64/libcolortempmode.so',
        'odm/lib64/libdither.so',
        'odm/lib64/libflatmode.so',
        'odm/lib64/libhistprocess.so',
        'odm/lib64/libmiBrightness.so',
        'odm/lib64/libmiSensorCtrl.so',
        'odm/lib64/libpaperMode.so',
        'odm/lib64/librhytheyecare.so',
        'odm/lib64/libsdr2hdr.so',
        'odm/lib64/libsre.so',
        'odm/lib64/libtruetone.so',
        'odm/lib64/libvideomode.so',
        'odm/lib64/libdynamicelvss.so',
        'vendor/lib64/mt6991/libaalservice.so',
        'vendor/lib64/mt6991/libpqconfig.so'
    ): blob_fixup()
        .replace_needed('android.hardware.sensors-V2-ndk.so', 'android.hardware.sensors-V3-ndk.so'),
    (
        'odm/bin/hw/vendor.xiaomi.sensor.citsensorservice.aidl',
        'odm/lib64/hw/displayfeature.default.so'
    ): blob_fixup()
        .replace_needed('android.hardware.sensors-V2-ndk.so', 'android.hardware.sensors-V3-ndk.so')
        .replace_needed('libtinyxml2.so', 'libtinyxml2-v36.so'),
    (
        'odm/lib64/camera/dynamicplugins/com.xiaomi.plugin.gainmap.so',
        'odm/lib64/camera/dynamicplugins/com.xiaomi.plugin.jpegrAggr.so',
    ): blob_fixup()
        .replace_needed('libultrahdr.so', 'libultrahdr-v36.so'),
    (
        'odm/lib64/libAncHumanPreviewBokeh.so',
        'odm/lib64/libMiEmojiEffect.so',
        'odm/lib64/libMiVideoFilter.so',
        'odm/lib64/libTrueSight.so',
        'odm/lib64/libwa_widelens_undistort.so',
        'odm/lib64/libarcsoft_beautyshot.so',
        'vendor/lib64/mt6991/libneuralnetworks_sl_driver_mtk_prebuilt.so',
        'vendor/lib64/mt6991/libneuron_adapter_mgvi.so',
        'vendor/lib64/libMiPhotoFilter.so',
        'vendor/lib64/libmcve.so'
    ): blob_fixup()
        .clear_symbol_version('AHardwareBuffer_allocate')
        .clear_symbol_version('AHardwareBuffer_createFromHandle')
        .clear_symbol_version('AHardwareBuffer_describe')
        .clear_symbol_version('AHardwareBuffer_isSupported')
        .clear_symbol_version('AHardwareBuffer_getNativeHandle')
        .clear_symbol_version('AHardwareBuffer_lock')
        .clear_symbol_version('AHardwareBuffer_lockPlanes')
        .clear_symbol_version('AHardwareBuffer_release')
        .clear_symbol_version('AHardwareBuffer_unlock'),
    (
        'odm/lib64/libmiXmlParser.so',
        'vendor/lib64/hw/audio.primary.mediatek.so',
        'vendor/lib64/hw/mt6991/vendor.mediatek.hardware.pq_aidl-impl.so',
        'vendor/lib64/libHardwareBacklightcore.so',
        'vendor/lib64/libaudiocloudctrl.so',
        'vendor/lib64/libmicamera_aidl_provider.so',
        'vendor/lib64/libpqxmlflagparser.so',
        'vendor/lib64/libpqxmlparser.so',
        'vendor/lib64/librt_extamp_intf.so',
        'vendor/lib64/libsilkybrightnesscore.so',
        'vendor/lib64/libxlog.so',
        'vendor/lib64/mt6991/lib3a.custom.ae.flow.so',
        'vendor/lib64/mt6991/libmmlpqImpl.so'
    ): blob_fixup()
        .replace_needed('libtinyxml2.so', 'libtinyxml2-v36.so'),
    (
        'odm/lib64/libmt_mitee.so',
        'odm/lib64/libgoogleid.so',
        'vendor/bin/hw/android.hardware.security.keymint@3.0-service.mitee',
    ): blob_fixup()
        .replace_needed('android.hardware.security.keymint-V3-ndk.so', 'android.hardware.security.keymint-V3-ndk-v36.so')
        .replace_needed('libkeymint_support.so', 'libkeymint_support_mtk.so')
        .remove_needed('libkeymint_remote_prov_support.so'),
    'vendor/lib64/libkeymint_support_mtk.so': blob_fixup()
        .replace_needed('android.hardware.security.keymint-V3-ndk.so', 'android.hardware.security.keymint-V4-ndk.so'),
    'system_ext/bin/hw/android.hardware.audio.parameter_parser.service': blob_fixup()
        .replace_needed('av-audio-types-aidl-ndk.so', 'av-audio-types-aidl-V3-ndk.so'),
    'system_ext/lib64/libimsma.so': blob_fixup()
        .replace_needed('libsink.so', 'libsink-mtk.so'),
    'system_ext/lib64/libsink-mtk.so': blob_fixup()
        .add_needed('libaudioclient_shim.so'),
    'system_ext/priv-app/ImsService/ImsService.apk': blob_fixup()
        .apktool_patch('blob-patches/ImsService'),
    'vendor/bin/hw/android.hardware.audio.service-aidl.mediatek': blob_fixup()
        .replace_needed('android.media.audio.common.types-V5-ndk.so', 'android.media.audio.common.types-V3-ndk.so')
        .replace_needed('libaudio_aidl_conversion_common_ndk.so', 'libaudio_aidl_conversion_common_ndk_prebuilt.so'),
    (
        'vendor/bin/hw/mt6991/android.hardware.graphics.allocator-V2-service-mediatek.mt6991',
        'vendor/lib64/egl/mt6991/libGLES_mali.so',
        'vendor/lib64/hw/mt6991/android.hardware.graphics.allocator-V2-mediatek.so',
        'vendor/lib64/hw/mt6991/mapper.mediatek.so',
        'vendor/lib64/mt6991/libmtkcam_grallocutils.so',
        'vendor/lib64/libaimemc.so',
        'vendor/lib64/libcodec2_vpp_AIMEMC_plugin.so',
        'vendor/lib64/libcodec2_vpp_AISR_plugin.so',
        'vendor/lib64/libgpud.so',
        'vendor/lib64/libmtkcam_grallocutils_aidlv2helper.so',
        'vendor/lib64/vendor.mediatek.hardware.camera.isphal-V1-ndk.so',
        'vendor/lib64/vendor.mediatek.hardware.pq_aidl-V2-ndk.so',
        'vendor/lib64/vendor.mediatek.hardware.pq_aidl-V4-ndk.so',
        'vendor/lib64/vendor.mediatek.hardware.pq_aidl-V7-ndk.so'
    ): blob_fixup()
        .replace_needed('android.hardware.graphics.common-V5-ndk.so', 'android.hardware.graphics.common-V7-ndk.so'),
    'vendor/etc/init/hw/init.batterysecret.rc': blob_fixup()
        .regex_replace('    seclabel u:r:batterysecret:s0\n', ''),
    (
        'vendor/etc/init/android.hardware.graphics.allocator-V2-service-mediatek.rc',
        'vendor/etc/init/android.hardware.graphics.composer@3.3-service.rc',
        'vendor/etc/init/arm.mali.platform-mediatek.rc'
    ): blob_fixup()
        .regex_replace('.*writepid.*\n', ''),
    'vendor/lib64/hw/android.hardware.audio.effect.aidl-impl-mediatek.so': blob_fixup()
        .replace_needed('android.media.audio.common.types-V5-ndk.so', 'android.media.audio.common.types-V3-ndk.so')
        .replace_needed('libtinyxml2.so', 'libtinyxml2-v36.so'),
    (
        'vendor/lib64/hw/audio.primary.mediatek.so',
        'vendor/lib64/android.hardware.bluetooth.audio-impl-mediatek.so',
        'vendor/lib64/libbluetooth_audio_session_aidl_mtk.so',
    ): blob_fixup()
        .replace_needed('vendor.mediatek.hardware.bluetooth.audio-V1-ndk.so', 'stock.mediatek.hardware.bluetooth.audio-V1-ndk.so'),
    'vendor/lib64/hw/android.hardware.soundtrigger3-impl.so': blob_fixup()
        .replace_needed('libaudio_aidl_conversion_common_ndk.so', 'libaudio_aidl_conversion_common_ndk_prebuilt.so'),
    'vendor/lib64/hw/hwcomposer.mtk_common.so': blob_fixup()
        .add_needed('libprocessgroup_shim.so')
        .replace_needed('libtinyxml2.so', 'libtinyxml2-v36.so'),
    (
        'vendor/lib64/hw/hwcomposer.mtk_common.so',
        'vendor/lib64/mt6991/libmtkcam_taskmgr.so',
        'vendor/lib64/libcameraopt.so'
    ): blob_fixup()
        .add_needed('libprocessgroup_shim.so'),
    (
         'vendor/lib64/soundfx/libhwdapaidl.so',
         'vendor/lib64/soundfx/libswdapaidl.so',
         'vendor/lib64/soundfx/libswgamedapaidl.so',
         'vendor/lib64/soundfx/libswspatializeraidl.so'
    ): blob_fixup()
        .replace_needed('android.media.audio.common.types-V5-ndk.so', 'android.media.audio.common.types-V3-ndk.so')
        .replace_needed('libaudio_aidl_conversion_common_ndk.so', 'libaudio_aidl_conversion_common_ndk_prebuilt.so'),
    'vendor/lib64/soundfx/libdlbvolaidl.so': blob_fixup()
        .replace_needed('android.media.audio.common.types-V5-ndk.so', 'android.media.audio.common.types-V3-ndk.so'),
    'vendor/lib64/android.hardware.audio.core-impl-mediatek.so': blob_fixup()
        .add_needed('libaudioutils_shim.so')
        .replace_needed('android.media.audio.common.types-V5-ndk.so', 'android.media.audio.common.types-V3-ndk.so')
        .replace_needed('libaudio_aidl_conversion_common_ndk.so', 'libaudio_aidl_conversion_common_ndk_prebuilt.so')
        .replace_needed('libnbaio_mono.so', 'libnbaio_mono-dash.so'),
    'vendor/lib64/libaudio_aidl_conversion_common_ndk_prebuilt.so': blob_fixup()
        .replace_needed('android.media.audio.common.types-V5-ndk.so', 'android.media.audio.common.types-V3-ndk.so'),
    # Keep stock supplicant WoWLAN triggers: cfg80211 otherwise leaves the
    # network before suspend when no wake triggers are configured.
    # WLAN: stock wifi.cfg carries no WakeLock* keys, so the driver's
    # per-event wake-lock grace periods stay at the compiled defaults
    # (WakeLockThreadTO 50 ms / WakeLockRxTO 300 ms) and every radio event
    # keeps the "WLAN timeout" wakeup source active that long. Zero both
    # so it releases immediately and never blocks suspend.
    'vendor/firmware/wifi.cfg': blob_fixup()
        .call(blob_fixup_zero_wlan_wakelock_cfg),
    'vendor/etc/displayconfig/display_id_4627039422300187648.xml': blob_fixup()
        .call(blob_fixup_displayconfig),
    'vendor/lib64/libcodec2_fsr.so': blob_fixup()
        .call(blob_fixup_graphic_buffer_size)
        .replace_needed('android.hardware.graphics.common-V5-ndk.so', 'android.hardware.graphics.common-V7-ndk.so'),
    'vendor/lib64/libcom.xiaomi.grallocutils.so': blob_fixup()
        .call(blob_fixup_graphic_buffer_size),
    # libswtcc.so (AppTCCCore) is loaded only by
    # vpp_hdrmeta_handler_plugin.so, i.e. only while VppHdrEditing runs
    # for an HDR10+ session. It does operator new(0x100) for an
    # android::GraphicBuffer exactly like the other blobs covered by
    # blob_fixup_graphic_buffer_size, but was missing from the fixup
    # list, so it under-allocates on this ROM and smashes the heap of
    # the codec2 process for the whole HDR10+ session.
    'vendor/lib64/libswtcc.so': blob_fixup()
        .call(blob_fixup_graphic_buffer_size),
    'vendor/lib64/libmicamera_hal_core.so': blob_fixup()
        .call(blob_fixup_graphic_buffer_size)
        .replace_needed('libtinyxml2.so', 'libtinyxml2-v36.so'),
    'vendor/lib64/libultrahdr-v36.so': blob_fixup()
        .replace_needed('libjpegdecoder.so', 'libjpegdecoder-v36.so')
        .replace_needed('libjpegencoder.so', 'libjpegencoder-v36.so'),
    'vendor/lib64/vendor.mediatek.hardware.pq_aidl-V7-ndk.so': blob_fixup()
        .replace_needed('android.hardware.graphics.common-V4-ndk.so', 'android.hardware.graphics.common-V7-ndk.so'),
    (
        'vendor/lib64/vendor.xiaomi.hardware.camera.injection-V1-ndk.so',
        'vendor/lib64/vendor.xiaomi.hardware.camera.injection-client.so',
        'vendor/lib64/vendor.xiaomi.hardware.camera.injection-service.so'
    ): blob_fixup()
        .replace_needed('android.hardware.camera.device-V1-ndk.so', 'android.hardware.camera.device-V2-ndk.so'),
    (
        'vendor/bin/hw/android.hardware.media.c2-mediatek-64b',
        'vendor/bin/hw/vendor.dolby.media.c2-default-service-dax',
        'vendor/bin/hw/vendor.dolby.media.c2-service-vision',
        'vendor/lib64/c2.dolby.client.so',
        'vendor/lib64/c2.dolby.hevc.dec.so',
        'vendor/lib64/c2.dolby.hevc.sec.dec.so',
        'vendor/lib64/libcodec2_mtk_vdec.so',
        'vendor/lib64/libcodec2_mtk_venc.so'
    ): blob_fixup()
        .replace_needed('libcodec2_aidl.so', 'libcodec2_aidl_prebuilt.so')
        .replace_needed('libcodec2_hidl_plugin.so', 'libcodec2_hidl_plugin_mtk.so')
        .replace_needed('libcodec2_vndk.so', 'libcodec2_vndk_mtk.so')
        .replace_needed('libcodec2_hal_common.so', 'libcodec2_hal_common_mtk.so')
        .replace_needed('libformatter.so', 'libformatter_mtk.so'),
    (
        # Keyed on the destination path: blob_fixups are looked up by file.dst,
        # so a renamed blob has to be referenced under its new name.
        'vendor/lib64/libcodec2_aidl_prebuilt.so'
    ): blob_fixup()
        .replace_needed('libcodec2_hidl_plugin.so', 'libcodec2_hidl_plugin_mtk.so')
        .replace_needed('libcodec2_vndk.so', 'libcodec2_vndk_mtk.so')
        .replace_needed('libcodec2_hal_common.so', 'libcodec2_hal_common_mtk.so'),
    (
        'vendor/lib64/libcodec2_hal_common_mtk.so',
        'vendor/lib64/libcodec2_hidl_plugin_mtk.so'
    ): blob_fixup()
        .replace_needed('libcodec2_vndk.so', 'libcodec2_vndk_mtk.so'),
}  # fmt: skip

module = ExtractUtilsModule(
    'dash',
    'xiaomi',
    blob_fixups=blob_fixups,
    lib_fixups=lib_fixups,
    namespace_imports=namespace_imports,
)

if __name__ == '__main__':
    # Never clean a vendor directory with staged firmware. Only allow
    # regeneration after verifying every Global image, including DTBO.
    radio = Path(module.vendor_path) / 'radio'
    if os.path.lexists(radio):
        if len(sys.argv) < 2 or sys.argv[1] not in ('-m', '--regenerate_makefiles'):
            raise SystemExit('Extract into a fresh vendor tree without radio/')
        from dash_firmware import check_directory

        check_directory(radio)
        module.add_firmware_proprietary_file()
    utils = ExtractUtils.device(module)
    utils.run()
