# 
# SPDX-FileCopyrightText: The LineageOS Project
# SPDX-License-Identifier: Apache-2.0
#
LOCAL_PATH := $(call my-dir)
include $(LOCAL_PATH)/kernel/dtb.mk
include kernel/platform/kernel-6.6/build/bazel_mgk_rules/android/modules.mk

# Both inputs must invalidate the assembled ramdisk on an incremental build.
$(call intermediates-dir-for,PACKAGING,recovery)/ramdisk_files-timestamp: \
    device/xiaomi/dash/sepolicy/recovery/prepare_contexts.py \
    device/xiaomi/dash/sepolicy/recovery/touch_file_contexts

include device/xiaomi/dash/recovery/touch/prebuilts.mk
