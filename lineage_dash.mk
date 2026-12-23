#
# SPDX-FileCopyrightText: The LineageOS Project
# SPDX-License-Identifier: Apache-2.0
#

# Vanilla bring-up; minimal Google services are qualified separately.
WITH_GMS := false
TARGET_FACE_UNLOCK_SUPPORTED := true

# Exclude MatLog and its extra kernel log buffer from release builds.
ifeq ($(TARGET_BUILD_VARIANT),user)
TARGET_DISABLE_MATLOG := true
endif

# Apply the API 37 replacement only to the exact upstream file it extends.
dash_safety_config := packages/modules/Permission/SafetyCenter/Resources/res/raw-v37/safety_center_config.xml
ifneq ($(wildcard $(dash_safety_config)),)
ifeq ($(firstword $(shell sha256sum $(dash_safety_config))),ee590400c819f9263e4e972b1fc5e6375bfefabbe84f5ac5f715e51232e2c4cd)
PRODUCT_PACKAGES += DashSafetyCenterOverlay
endif
endif

# The device already includes its dedicated Dolby controller.
TARGET_EXCLUDES_AUDIOFX := true

# Inherit from those products. Most specific first.
$(call inherit-product, $(SRC_TARGET_DIR)/product/core_64_bit_only.mk)
$(call inherit-product, $(SRC_TARGET_DIR)/product/full_base_telephony.mk)

# Inherit from dash device
$(call inherit-product, device/xiaomi/dash/device.mk)

# Inherit some common LineageOS stuff.
$(call inherit-product, vendor/lineage/config/common_full_phone.mk)

# Firmware must be available before the touch driver starts in recovery.
PRODUCT_COPY_FILES += \
    vendor/xiaomi/dash/proprietary/odm/firmware/novatek_nt38771_p10u_fw_tm.bin:$(TARGET_COPY_OUT_RECOVERY)/root/lib/firmware/novatek_nt38771_p10u_fw_tm.bin \
    vendor/xiaomi/dash/proprietary/odm/firmware/novatek_nt38771_p10u_fw_csot.bin:$(TARGET_COPY_OUT_RECOVERY)/root/lib/firmware/novatek_nt38771_p10u_fw_csot.bin

# Recovery needs the same THP coordinate processing as Android, without mounting odm.
# These are existing matched Xiaomi prebuilts; Android keeps its normal variants.
PRODUCT_PACKAGES += \
    dash_recovery_touch_start.recovery \
    dash_recovery_touch_report \
    dash_recovery_libtouchreport \
    dash_recovery_libtouchreport_alg \
    dash_recovery_libtouchreport_hal \
    dash_recovery_libtouchreport_sensor \
    dash_recovery_libtensorflowlite_touch_c

PRODUCT_COPY_FILES += \
    vendor/xiaomi/dash/proprietary/odm/firmware/p10u_nova_tm_thp_config.ini:$(TARGET_COPY_OUT_RECOVERY)/root/system/etc/recovery-touch/p10u_nova_tm_thp_config.ini \
    vendor/xiaomi/dash/proprietary/odm/firmware/p10u_nova_csot_thp_config.ini:$(TARGET_COPY_OUT_RECOVERY)/root/system/etc/recovery-touch/p10u_nova_csot_thp_config.ini \
    vendor/xiaomi/dash/proprietary/odm/firmware/film_model.tflite:$(TARGET_COPY_OUT_RECOVERY)/root/system/etc/recovery-touch/film_model.tflite \
    vendor/xiaomi/dash/proprietary/odm/firmware/smooth.tflite:$(TARGET_COPY_OUT_RECOVERY)/root/system/etc/recovery-touch/smooth.tflite \
    vendor/xiaomi/dash/proprietary/odm/firmware/water_check.tflite:$(TARGET_COPY_OUT_RECOVERY)/root/system/etc/recovery-touch/water_check.tflite

# Keep userdebug useful for bring-up while preserving authenticated ADB.
ifeq ($(TARGET_BUILD_VARIANT),userdebug)
PRODUCT_NOT_DEBUGGABLE_IN_USERDEBUG :=

# Install the Binder service behind the Rooted debugging developer option.
PRODUCT_PACKAGES += adb_root
endif

# Device identifier.
PRODUCT_DEVICE := dash
PRODUCT_NAME := lineage_dash
PRODUCT_BRAND := POCO
PRODUCT_MODEL := 2602BPC18G
PRODUCT_MANUFACTURER := Xiaomi

# Device attestation
PRODUCT_BRAND_FOR_ATTESTATION := $(PRODUCT_BRAND)
PRODUCT_DEVICE_FOR_ATTESTATION := $(PRODUCT_DEVICE)
PRODUCT_MODEL_FOR_ATTESTATION := $(PRODUCT_MODEL)
PRODUCT_NAME_FOR_ATTESTATION := dash_global
PRODUCT_MANUFACTURER_FOR_ATTESTATION := $(PRODUCT_MANUFACTURER)

# GMS
PRODUCT_GMS_CLIENTID_BASE := android-xiaomi

# Properties
PRODUCT_BUILD_PROP_OVERRIDES += \
    BuildDesc="missi-user 17 CP2A.260605.016 17OS4.0.261117.161010231.MTPEGL.S release-keys" \
    BuildFingerprint=POCO/dash_global/dash:17/CP2A.260605.016/17OS4.0.261117.161010231.MTPEGL.S:user/release-keys \
    DeviceName=dash \
    DeviceProduct=dash_global \
    SystemDevice=dash \
    SystemName=dash_global
