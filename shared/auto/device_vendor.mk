#
# Copyright (C) 2017 The Android Open Source Project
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

PRODUCT_MANIFEST_FILES += device/google/cuttlefish/shared/config/product_manifest.xml
SYSTEM_EXT_MANIFEST_FILES += device/google/cuttlefish/shared/config/system_ext_manifest.xml

$(call inherit-product, packages/services/Car/car_product/build/car_vendor.mk)

$(call inherit-product, frameworks/native/build/phone-xhdpi-6144-dalvik-heap.mk)
$(call inherit-product, device/google/cuttlefish/shared/biometrics_face/device_vendor.mk)
$(call inherit-product, device/google/cuttlefish/shared/biometrics_fingerprint/device_vendor.mk)
$(call inherit-product, device/google/cuttlefish/shared/bluetooth/device_vendor.mk)
$(call inherit-product, device/google/cuttlefish/shared/gnss/device_vendor.mk)
$(call inherit-product, device/google/cuttlefish/shared/graphics/device_vendor.mk)
$(call inherit-product, device/google/cuttlefish/shared/secure_element/device_vendor.mk)
$(call inherit-product, device/google/cuttlefish/shared/swiftshader/device_vendor.mk)
$(call inherit-product, device/google/cuttlefish/shared/telephony/device_vendor.mk)
$(call inherit-product, device/google/cuttlefish/shared/sensors/device_vendor.mk)
$(call inherit-product, device/google/cuttlefish/shared/device.mk)

# Extend cuttlefish common sepolicy with auto-specific functionality
BOARD_SEPOLICY_DIRS += device/google/cuttlefish/shared/auto/sepolicy \
                       device/google/cuttlefish/shared/auto/sepolicy/vendor \

SYSTEM_EXT_PRIVATE_SEPOLICY_DIRS += device/google/cuttlefish/shared/auto/sepolicy/system_ext/private
SYSTEM_EXT_PUBLIC_SEPOLICY_DIRS += device/google/cuttlefish/shared/auto/sepolicy/system_ext/public

################################################
# Begin general Android Auto Embedded configurations

PRODUCT_COPY_FILES += \
    packages/services/Car/car_product/init/init.bootstat.rc:$(TARGET_COPY_OUT_VENDOR)/etc/init/hw/init.bootstat.rc \
    packages/services/Car/car_product/init/init.car.rc:$(TARGET_COPY_OUT_VENDOR)/etc/init/hw/init.car.rc

# Override default sensor files in device_vendor.mk
LOCAL_SENSOR_FILE_OVERRIDES := true
# Add the sensor files that are supported on Automotive
PRODUCT_COPY_FILES += \
    frameworks/native/data/etc/android.hardware.sensor.accelerometer.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.sensor.accelerometer.xml \
    frameworks/native/data/etc/android.hardware.sensor.gyroscope.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.sensor.gyroscope.xml

# Empty dalvik.vm.dex2oat-cpu-set= on /product overrides car_system_ext.mk's
# physical-IVI 0,1 CPU-set pin across virtualized Cuttlefish vCPUs.
PRODUCT_PRODUCT_PROPERTIES += \
    ro.boot.uwbcountrycode=US \
    dalvik.vm.dex2oat-cpu-set= \
    dalvik.vm.dex2oat-threads=4

PRODUCT_COPY_FILES += \
    frameworks/native/data/etc/car_core_hardware.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/car_core_hardware.xml \
    frameworks/native/data/etc/android.hardware.broadcastradio.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.broadcastradio.xml \
    frameworks/native/data/etc/android.hardware.touchscreen.multitouch.distinct.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.touchscreen.multitouch.distinct.xml \
    frameworks/native/data/etc/android.hardware.screen.landscape.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.screen.landscape.xml \
    frameworks/native/data/etc/android.software.activities_on_secondary_displays.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.software.activities_on_secondary_displays.xml \

# Preinstalled packages per user type
PRODUCT_COPY_FILES += \
    device/google/cuttlefish/shared/auto/preinstalled-packages-product-car-cuttlefish.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/sysconfig/preinstalled-packages-product-car-cuttlefish.xml

# Install automotive specific battery health HAL
LOCAL_HEALTH_PRODUCT_PACKAGE := \
    android.hardware.health-service.automotive \
    android.hardware.health-service.automotive_recovery

# Include display settings for an auto device.
PRODUCT_COPY_FILES += \
    device/google/cuttlefish/shared/auto/display_settings.xml:$(TARGET_COPY_OUT_VENDOR)/etc/display_settings.xml

ENABLE_HIBERNATION_SWAP ?= false
ifeq ($(ENABLE_HIBERNATION_SWAP), true)
PRODUCT_PRODUCT_PROPERTIES += \
    ro.sys.hibernate_enabled=1 \
    ro.sys.swap_storage_device=/dev/block/by-name/hibernation

PRODUCT_COPY_FILES += \
    device/google/cuttlefish/shared/auto/hibernation_swap/fstab.hibernationswap:$(TARGET_COPY_OUT_VENDOR)/etc/fstab.hibernationswap

# Ensure the hibernation swap image is built
droidcore: $(PRODUCT_OUT)/hibernation_swap.img
endif

# vehicle HAL
ifeq ($(LOCAL_VHAL_PRODUCT_PACKAGE),)
    LOCAL_VHAL_PRODUCT_PACKAGE := com.android.hardware.automotive.vehicle.cf
    BOARD_SEPOLICY_DIRS += device/google/cuttlefish/shared/auto/sepolicy/vhal
endif
PRODUCT_PACKAGES += $(LOCAL_VHAL_PRODUCT_PACKAGE)

# Set car power policy daemon connect to VHAL timeout to 60s for emulator (default is 5s).
PRODUCT_PRODUCT_PROPERTIES += cppd.connectvhal.Timeoutmillis=60000

# Ethernet setup script for vehicle HAL
ENABLE_AUTO_ETHERNET ?= true
ifeq ($(ENABLE_AUTO_ETHERNET), true)
    PRODUCT_PACKAGES += auto_ethernet_setup_script
    PRODUCT_PACKAGES += auto_ethernet_config_script
endif

# Remote access HAL
PRODUCT_PACKAGES += android.hardware.automotive.remoteaccess@V2-default-service

# Broadcast Radio
PRODUCT_PACKAGES += android.hardware.broadcastradio-service.default
# Build the radio HAL with the gRPC client for the host virtual tuner.
$(call soong_config_set_bool,broadcastradio,virtual_tuner,true)

# IVN HAL
PRODUCT_PACKAGES += android.hardware.automotive.ivn@V1-default-service

# AudioControl HAL
# OEM may override the default service of the virtual device.
ifeq ($(LOCAL_AUDIOCONTROL_HAL_PRODUCT_PACKAGE),)
    LOCAL_AUDIOCONTROL_HAL_PRODUCT_PACKAGE := android.hardware.automotive.audiocontrol-service.example
    BOARD_SEPOLICY_DIRS += device/google/cuttlefish/shared/auto/sepolicy/audio
endif
PRODUCT_PACKAGES += $(LOCAL_AUDIOCONTROL_HAL_PRODUCT_PACKAGE)

# CAN bus HAL
PRODUCT_PACKAGES += android.hardware.automotive.can-service

# MACSEC HAL
PRODUCT_PACKAGES += android.hardware.macsec-service
PRODUCT_PACKAGES += wpa_supplicant_macsec
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/macsec/wpa_supplicant_macsec.conf:$(TARGET_COPY_OUT_VENDOR)/etc/wpa_supplicant_macsec.conf

ifeq ($(ENABLE_AUTO_ETHERNET), true)
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/macsec/init.wpa_supplicant_macsec_ns.rc:$(TARGET_COPY_OUT_VENDOR)/etc/init/init.wpa_supplicant_macsec_ns.rc
else
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/macsec/init.wpa_supplicant_macsec.rc:$(TARGET_COPY_OUT_VENDOR)/etc/init/init.wpa_supplicant_macsec.rc
endif

# Occupant Awareness HAL
PRODUCT_PACKAGES += android.hardware.automotive.occupant_awareness@1.0-service
include packages/services/Car/car_product/occupant_awareness/OccupantAwareness.mk
BOARD_SEPOLICY_DIRS += packages/services/Car/car_product/occupant_awareness/sepolicy

ENABLE_CARTELEMETRY_SERVICE ?= true

# Whether to enable HAL for emulated camera support. Two APEX variants are
# installed and selected at boot via the bootconfig property
# `androidboot.vendor.apex.com.google.emulated.camera.provider.hal`:
#   - com.google.emulated.camera.provider.hal (guest emulated camera):
#     HWL emulated camera HAL providing guest-side emulated cameras without
#     requiring host camera devices. Selected by default when Cuttlefish is
#     not launched with `--media`.
#   - com.google.emulated.camera.provider.hal.v4l2 (host emulated camera):
#     Cuttlefish virtio-media camera HAL interfacing with host-side emulated
#     cameras (e.g., v4l2_emulated_camera_mplane) surfaced to the guest
#     through virtio-media and configured via emulated_camera_config.xml.
#     Selected when Cuttlefish is launched with `--media`.
USE_EMULATED_CAMERA ?= true
$(call add_soong_config_namespace,emulated_camera)
$(call soong_config_set_bool,emulated_camera,use_emulated_camera2_hal_auto,$(USE_EMULATED_CAMERA))

# Whether to use the External Camera Provider HAL, which interfaces with
# external physical cameras (e.g., host-side USB cameras) surfaced to the guest
# through virtio-media. Mutually exclusive with USE_EMULATED_CAMERA; set
# USE_EMULATED_CAMERA := false when enabling this flag.
USE_EXT_PHYSICAL_CAMERA ?= false

ifeq ($(USE_EMULATED_CAMERA), true)
ENABLE_CAMERA_SERVICE := true
BOARD_SEPOLICY_DIRS += device/google/cuttlefish/shared/auto/sepolicy/camera
PRODUCT_PACKAGES += \
    com.google.emulated.camera.provider.hal \
    com.google.emulated.camera.provider.hal.v4l2
PRODUCT_SOONG_NAMESPACES += hardware/google/camera/devices/EmulatedCamera
PRODUCT_COPY_FILES += \
    frameworks/native/data/etc/android.hardware.camera.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.camera.xml \
    device/google/cuttlefish/shared/auto/camera/emulated_camera_config.xml:$(TARGET_COPY_OUT_VENDOR)/etc/external_camera_config.xml \
    device/google/cuttlefish/shared/auto/camera/ExampleSharedSessionConfiguration.xml:$(TARGET_COPY_OUT_SYSTEM_EXT)/etc/shared_session_config.xml
else ifeq ($(USE_EXT_PHYSICAL_CAMERA), true)
ENABLE_CAMERA_SERVICE := true
BOARD_SEPOLICY_DIRS += device/google/cuttlefish/shared/auto/sepolicy/camera
PRODUCT_PACKAGES += android.hardware.camera.provider-V1-external-service
DEVICE_MANIFEST_FILE += device/google/cuttlefish/shared/auto/camera/android.hardware.camera.provider-V1-external-service.xml
PRODUCT_COPY_FILES += \
    frameworks/native/data/etc/android.hardware.camera.external.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.camera.external.xml \
    device/google/cuttlefish/shared/auto/camera/external_camera_config.xml:$(TARGET_COPY_OUT_VENDOR)/etc/external_camera_config.xml \
    device/google/cuttlefish/shared/auto/camera/ExampleSharedSessionConfiguration.xml:$(TARGET_COPY_OUT_SYSTEM_EXT)/etc/shared_session_config.xml
endif

# EVS
# android.hardware.automotive.evs is deprecated in favor of Camera2 and is no
# longer part of the framework compatibility matrix from FCM 202704 on
# (b/575544841). Releases whose board API level is 202704 or newer therefore
# must not ship the mock EVS HAL, evsmanagerd (which aborts without a HAL) or
# the CarEvsService sample apps; the Camera2-based SampleRearViewService,
# enabled through SampleRearViewServiceOverlayCuttleFish, provides the
# rear-view camera. Builds whose board API level is still 202604 keep the
# defaults below until their release configuration is bumped. The assignments
# use := so that products which pre-set these flags before inheriting this
# file (such as the SDV targets) are covered too. RELEASE_BOARD_API_LEVEL is
# declared with an empty default and math_gt_or_eq rejects empty input, so
# an unset value keeps the defaults.
# TODO(b/582828539): Also disable cardisplayproxyd for board API level 202704
# or newer once ICarDisplayProxy/default is capped at max-level="202604" and
# gated in car_generic_system.mk / car_system_image.
ifneq (,$(RELEASE_BOARD_API_LEVEL))
ifeq (true,$(call math_gt_or_eq,$(RELEASE_BOARD_API_LEVEL),202704))
ENABLE_EVS_SERVICE := false
ENABLE_MOCK_EVSHAL := false
ENABLE_CAREVSSERVICE_SAMPLE := false
endif
endif

# For those builds, we enable EvsManager and a mock EVS HAL implementation.
# If you want to use your own EVS HAL implementation, please set ENABLE_MOCK_EVSHAL as false
# and add your HAL implementation to the product.  Please also check init.evs.rc and see how
# you can configure EvsManager to use your EVS HAL implementation.
ENABLE_EVS_SERVICE ?= true
ENABLE_MOCK_EVSHAL ?= true
ENABLE_CAREVSSERVICE_SAMPLE ?= true

ifeq ($(ENABLE_MOCK_EVSHAL), true)
CUSTOMIZE_EVS_SERVICE_PARAMETER := true
PRODUCT_PACKAGES += android.hardware.automotive.evs-aidl-default-service
PRODUCT_COPY_FILES += \
    device/google/cuttlefish/shared/auto/evs/init.evs.rc:$(TARGET_COPY_OUT_VENDOR)/etc/init/init.evs.rc
BOARD_SEPOLICY_DIRS += device/google/cuttlefish/shared/auto/sepolicy/evs
endif

BOARD_IS_AUTOMOTIVE := true

DEVICE_PACKAGE_OVERLAYS += device/google/cuttlefish/shared/auto/overlay

PRODUCT_PACKAGES += CarServiceOverlayCuttleFish SampleRearViewServiceOverlayCuttleFish
GOOGLE_CAR_SERVICE_OVERLAY += CarServiceOverlayCuttleFishGoogle CarServiceMumdRROGoogle

# Display layout for the runtime multi-display configuration
# (androidboot.product.profile=mumd). Entries for displays that are not
# connected are ignored, so this is a no-op for the default two-display boot.
# Products that ship their own layout (e.g. auto_md, auto_dd) add it before
# inheriting this file and therefore keep it (PRODUCT_COPY_FILES keeps the first
# entry for a destination).
PRODUCT_COPY_FILES += \
    device/google/cuttlefish/shared/auto/display_layout_configuration.xml:$(TARGET_COPY_OUT_VENDOR)/etc/displayconfig/display_layout_configuration.xml

PRODUCT_PACKAGES += ConnectivityOverlayCuttleFish ConnectivityOverlayCuttleFishGoogle

TARGET_BOARD_INFO_FILE ?= device/google/cuttlefish/shared/auto/android-info.txt
# Use the cuttlefish-guest-config.txtpb in the same directory as this target's
# android-info.txt. Targets not yet migrated have none, so they keep using
# android-info.txt. Do not hardcode a path here: every automotive target
# inherits this file, and the .txtpb overrides android-info.txt.
TARGET_GUEST_CONFIG_FILE ?= \
    $(wildcard $(dir $(TARGET_BOARD_INFO_FILE))cuttlefish-guest-config.txtpb)
PRODUCT_ADDITIONAL_UPDATE_PACKAGE_FILES += $(TARGET_GUEST_CONFIG_FILE)
BOARD_BOOTCONFIG += androidboot.hibernation_resume_device=259:3

# Telephony: Use Minradio RIL instead of Cuttlefish RIL
TARGET_USES_CF_RILD := false
PRODUCT_PACKAGES += com.android.hardware.radio.minradio.virtual
PRODUCT_PACKAGES += ConnectivityOverlayMinradio
PRODUCT_VENDOR_PROPERTIES += ro.telephony.default_network=33

# Disable thread network
CF_VENDOR_NO_THREADNETWORK := true

# Disable light HAL
LOCAL_ENABLE_LIGHT := false

# Disable Contexthub HAL
LOCAL_CONTEXTHUB_PRODUCT_PACKAGE :=

# Wifi setup
PRODUCT_PACKAGES += wifi_on

# Auto CF target is configured to use Configurable Audio Policy Engine if vendor audio configuration
# flag is not set. However, to prevent fallback on common cuttlefish audio configuration files, make
# use of the vendor flag even for default cuttlefish auto config.
LOCAL_USE_VENDOR_AUDIO_CONFIGURATION ?= false
ifeq ($(LOCAL_USE_VENDOR_AUDIO_CONFIGURATION),false)
LOCAL_USE_VENDOR_AUDIO_CONFIGURATION := true
$(call inherit-product, device/google/cuttlefish/shared/auto/audio_policy_engine.mk)
endif

# SDV components for vendor partition.
ifeq ($(ENABLE_SDV_INTEGRATION),true)
    $(call inherit-product, device/google/sdv/sdv_ivi/sdv_ivi_vendor.mk)
endif
