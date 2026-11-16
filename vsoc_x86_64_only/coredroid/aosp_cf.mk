#
# Copyright (C) 2026 The Android Open Source Project
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#      http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.
#

#
# Layer 0 CoreDroid Base System image (framework-free, Soong-defined)
#
PRODUCT_VENDOR_PROPERTIES += ro.zygote=no_zygote
TARGET_SUPPORTS_32_BIT_APPS := false
TARGET_SUPPORTS_64_BIT_APPS := true

$(call inherit-product, $(SRC_TARGET_DIR)/product/coredroid_base_system.mk)

WITH_DEXPREOPT := false

PRODUCT_ENFORCE_ARTIFACT_PATH_REQUIREMENTS := relaxed

#
# Minimal system_ext and product partition metadata (no Java apps/JARs or HIDL)
#
PRODUCT_PACKAGES += \
    build_flag_system_ext \
    fs_config_dirs_system_ext \
    fs_config_files_system_ext \
    group_system_ext \
    passwd_system_ext \
    selinux_policy_system_ext \
    system_ext_manifest.xml \
    system_ext-build.prop \
    build_flag_product \
    fs_config_dirs_product \
    fs_config_files_product \
    group_product \
    passwd_product \
    product_compatibility_matrix.xml \
    product_manifest.xml \
    selinux_policy_product \
    product-build.prop

PRODUCT_PACKAGES_DEBUG += \
    adb_keys

#
# Cuttlefish vendor image (kept aligned with CF vendor; drop system_ext/product framework extras)
#
LOCAL_ENABLE_FRAMEWORK_PACKAGES := false
$(call soong_config_set, audio_hal, fcm_version, SYSTEM)
LOCAL_AUDIO_PRODUCT_PACKAGE := com.android.hardware.audio
$(call inherit-product, $(SRC_TARGET_DIR)/product/base_vendor.mk)
$(call inherit-product, device/google/cuttlefish/shared/device.mk)

#
# Special settings for the target
#
$(call inherit-product, device/google/cuttlefish/vsoc_x86_64/bootloader.mk)

PRODUCT_NAME := aosp_cf_x86_64_coredroid
PRODUCT_DEVICE := vsoc_x86_64_only
PRODUCT_BRAND := Android
PRODUCT_MANUFACTURER := Google
PRODUCT_MODEL := Cuttlefish x86_64 coredroid 64-bit only
PRODUCT_SYSTEM_NAME := aosp_cf_x86_64_coredroid
PRODUCT_SYSTEM_BRAND := Android
PRODUCT_SYSTEM_MANUFACTURER := Android
PRODUCT_SYSTEM_MODEL := Cuttlefish x86_64 coredroid 64-bit only
PRODUCT_SYSTEM_DEVICE := generic

PRODUCT_VENDOR_PROPERTIES += \
    ro.soc.manufacturer=$(PRODUCT_MANUFACTURER) \
    ro.soc.model=$(PRODUCT_DEVICE)

PRODUCT_COPY_FILES += \
    device/google/cuttlefish/vsoc_x86_64_only/coredroid/init.coredroid.vendor.rc:$(TARGET_COPY_OUT_VENDOR)/etc/init/init.coredroid.vendor.rc

TARGET_BOARD_INFO_FILE ?= device/google/cuttlefish/shared/slim/android-info.txt

# Ignore all Android.mk files
PRODUCT_IGNORE_ALL_ANDROIDMK := true

# Use Soong-defined Layer 0 coredroid_system_image
USE_SOONG_DEFINED_SYSTEM_IMAGE := true
PRODUCT_SOONG_DEFINED_SYSTEM_IMAGE := coredroid_system_image

# Link keystore2's Rust SQLite crate statically against libsqlite_static_noicu
# so the framework-free Layer 0 system image does not pull libandroidicu/i18n.
$(call soong_config_set_bool,sqlite,no_icu,true)

ifeq ($(TARGET_PRODUCT),aosp_cf_x86_64_coredroid)
PRODUCT_SOONG_ONLY := $(RELEASE_SOONG_ONLY_CUTTLEFISH)
endif
