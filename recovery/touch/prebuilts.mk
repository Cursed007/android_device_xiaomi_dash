# SPDX-License-Identifier: Apache-2.0
LOCAL_PATH := $(call my-dir)

# Install the stock ODM inputs unchanged in the recovery ramdisk.
dash_touch_odm := vendor/xiaomi/dash/proprietary/odm
dash_touch_runtime := libc.recovery libdl.recovery libm.recovery

include $(CLEAR_VARS)
LOCAL_MODULE := dash_recovery_libtensorflowlite_touch_c
LOCAL_MODULE_OWNER := xiaomi
LOCAL_MODULE_CLASS := SHARED_LIBRARIES
LOCAL_MODULE_STEM := libtensorflowlite_touch_c
LOCAL_MODULE_SUFFIX := .so
LOCAL_MULTILIB := 64
LOCAL_STRIP_MODULE := false
LOCAL_MODULE_PATH := $(TARGET_RECOVERY_ROOT_OUT)/system/lib64
LOCAL_PREBUILT_MODULE_FILE := $(dash_touch_odm)/lib64/libtensorflowlite_touch_c.so
LOCAL_SHARED_LIBRARIES := $(dash_touch_runtime) liblog.recovery
include $(BUILD_PREBUILT)

include $(CLEAR_VARS)
LOCAL_MODULE := dash_recovery_libtouchreport
LOCAL_MODULE_OWNER := xiaomi
LOCAL_MODULE_CLASS := SHARED_LIBRARIES
LOCAL_MODULE_STEM := libtouchreport
LOCAL_MODULE_SUFFIX := .so
LOCAL_MULTILIB := 64
LOCAL_STRIP_MODULE := false
LOCAL_MODULE_PATH := $(TARGET_RECOVERY_ROOT_OUT)/system/lib64
LOCAL_PREBUILT_MODULE_FILE := $(dash_touch_odm)/lib64/libtouchreport.so
LOCAL_SHARED_LIBRARIES := $(dash_touch_runtime) liblog.recovery
include $(BUILD_PREBUILT)

include $(CLEAR_VARS)
LOCAL_MODULE := dash_recovery_libtouchreport_alg
LOCAL_MODULE_OWNER := xiaomi
LOCAL_MODULE_CLASS := SHARED_LIBRARIES
LOCAL_MODULE_STEM := libtouchreport_alg
LOCAL_MODULE_SUFFIX := .so
LOCAL_MULTILIB := 64
LOCAL_STRIP_MODULE := false
LOCAL_MODULE_PATH := $(TARGET_RECOVERY_ROOT_OUT)/system/lib64
LOCAL_PREBUILT_MODULE_FILE := $(dash_touch_odm)/lib64/libtouchreport_alg.so
LOCAL_SHARED_LIBRARIES := $(dash_touch_runtime) liblog.recovery
include $(BUILD_PREBUILT)

include $(CLEAR_VARS)
LOCAL_MODULE := dash_recovery_libtouchreport_hal
LOCAL_MODULE_OWNER := xiaomi
LOCAL_MODULE_CLASS := SHARED_LIBRARIES
LOCAL_MODULE_STEM := libtouchreport_hal
LOCAL_MODULE_SUFFIX := .so
LOCAL_MULTILIB := 64
LOCAL_STRIP_MODULE := false
LOCAL_MODULE_PATH := $(TARGET_RECOVERY_ROOT_OUT)/system/lib64
LOCAL_PREBUILT_MODULE_FILE := $(dash_touch_odm)/lib64/libtouchreport_hal.so
LOCAL_SHARED_LIBRARIES := $(dash_touch_runtime) liblog.recovery libcutils.recovery
include $(BUILD_PREBUILT)

include $(CLEAR_VARS)
LOCAL_MODULE := dash_recovery_libtouchreport_sensor
LOCAL_MODULE_OWNER := xiaomi
LOCAL_MODULE_CLASS := SHARED_LIBRARIES
LOCAL_MODULE_STEM := libtouchreport_sensor
LOCAL_MODULE_SUFFIX := .so
LOCAL_MULTILIB := 64
LOCAL_STRIP_MODULE := false
LOCAL_MODULE_PATH := $(TARGET_RECOVERY_ROOT_OUT)/system/lib64
LOCAL_PREBUILT_MODULE_FILE := $(dash_touch_odm)/lib64/libtouchreport_sensor.so
LOCAL_SHARED_LIBRARIES := $(dash_touch_runtime) liblog.recovery dash_recovery_libtensorflowlite_touch_c
include $(BUILD_PREBUILT)

include $(CLEAR_VARS)
LOCAL_MODULE := dash_recovery_touch_report
LOCAL_MODULE_OWNER := xiaomi
LOCAL_MODULE_CLASS := EXECUTABLES
LOCAL_MODULE_STEM := touch_report_debug
LOCAL_MULTILIB := 64
LOCAL_STRIP_MODULE := false
LOCAL_MODULE_PATH := $(TARGET_RECOVERY_ROOT_OUT)/system/bin
LOCAL_PREBUILT_MODULE_FILE := $(dash_touch_odm)/bin/touch_report_debug
LOCAL_SHARED_LIBRARIES := $(dash_touch_runtime) dash_recovery_libtouchreport
include $(BUILD_PREBUILT)

dash_touch_odm :=
dash_touch_runtime :=
