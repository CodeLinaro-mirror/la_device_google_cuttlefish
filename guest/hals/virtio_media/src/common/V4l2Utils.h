/*
 * Copyright (C) 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

#pragma once

#include <optional>
#include <string>

#include <android-base/result.h>
#include <android-base/unique_fd.h>

using ::android::base::borrowed_fd;
using ::android::base::Result;

namespace cuttlefish {
namespace virtio_media {

// Offset subtracted from /dev/video<N> node indices so virtio-media cameras
// are advertised with 0-based Android camera IDs ("0", "1", ...), matching the
// <CamcorderProfiles> entries in media_profiles*.xml:
//   - Automotive (BOARD_IS_AUTOMOTIVE): virtio-media.ko is loaded in
//     first-stage init (see shared/BoardConfig.mk) so that the
//     override_timestamp=true module option in first_stage_modules.options is
//     applied. As a result, virtio-media registers cameras starting at
//     /dev/video0 before v4l2loopback.ko loads in second-stage vendor init, so
//     no offset is needed (/dev/video0 -> ID "0").
//   - Non-automotive: both v4l2loopback.ko and virtio-media.ko load in
//     second-stage vendor init, where v4l2loopback claims /dev/video0 first and
//     virtio-media cameras start at /dev/video1, requiring an offset of 1
//     (/dev/video1 -> ID "0").
#ifdef BOARD_IS_AUTOMOTIVE
constexpr int kVideoNodeIdOffset = 0;
#else
constexpr int kVideoNodeIdOffset = 1;
#endif

Result<std::string> DevNameToCameraId(const std::string& devName);
Result<std::string> CameraIdToDevName(const std::string& cameraId);

struct CtrlRange {
  int32_t min;
  int32_t max;
  int32_t step;
  int32_t default_value;
};

Result<std::optional<CtrlRange>> GetCtrlRange(borrowed_fd fd, uint32_t ctrl_id);
Result<int64_t> GetCtrlValue(borrowed_fd fd, uint32_t ctrl_id);
Result<void> SetCtrlValue(borrowed_fd fd, uint32_t ctrl_id, int64_t value);

// Queries virtio-media "lens_facing" control value.
Result<std::optional<int64_t>> LensFacingCtrl(borrowed_fd fd);

}  // namespace virtio_media
}  // namespace cuttlefish
