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

#define LOG_TAG "android.hardware.media.c2-service-cuttlefish"

#include <csignal>
#include <cstring>
#include <memory>
#include <string>

#include <android-base/logging.h>
#include <android/binder_manager.h>
#include <android/binder_process.h>
#include <codec2/aidl/ComponentStore.h>
#include <minijail.h>

#include "CuttlefishComponentStore.h"
// TODO(b/579049322): make the presentation HAL unconditional once media.c2 V3
// and presentation V1 are frozen.
#ifdef ENABLE_PRESENTATION_HAL
#include <aidl/android/hardware/media/presentation/IPresentation.h>
#include "FrameSink.h"
#include "PresentationHal.h"
#endif

static constexpr char kBaseSeccompPolicyPath[] =
    "/vendor/etc/seccomp_policy/"
    "android.hardware.media.c2-cuttlefish-seccomp.policy";

int main(int /* argc */, char** /* argv */) {
  LOG(DEBUG) << "android.hardware.media.c2-service-cuttlefish starting...";
  signal(SIGPIPE, SIG_IGN);
  android::SetUpMinijail(kBaseSeccompPolicyPath, "");

  ABinderProcess_setThreadPoolMaxThreadCount(8);
  ABinderProcess_startThreadPool();

  using namespace ::aidl::android::hardware::media::c2;
  std::shared_ptr<android::CuttlefishComponentStore> nativeStore =
      std::make_shared<android::CuttlefishComponentStore>();
  std::shared_ptr<utils::ComponentStore> store =
      ::ndk::SharedRefBase::make<utils::ComponentStore>(nativeStore);

#ifdef ENABLE_PRESENTATION_HAL
  // SINK output (IComponent.configureVideoSink()) into the reference
  // presentation session in this process: Claim() atomically consumes an
  // unclaimed FrameSink handle allocated by createStream().
  // TODO(b/579049322): make unconditional once media.c2 V3 and presentation V1
  // are frozen.
  using ::aidl::android::hardware::media::presentation::FrameSink;
  store->setVideoSinkConfigurator(
      [nativeStore](const std::shared_ptr<C2Component>& component,
                    const std::shared_ptr<IComponent>& /*aidlComponent*/,
                    const native_handle_t* handle) -> c2_status_t {
        return nativeStore->configureVideoSink(
            component,
            [handle]()
                -> std::optional<android::CuttlefishComponentStore::VideoSink> {
              std::shared_ptr<FrameSink> sink = FrameSink::Claim(handle);
              if (!sink) {
                return std::nullopt;
              }
              return android::CuttlefishComponentStore::VideoSink{
                  .queue =
                      [sink](uint64_t frameIndex, int64_t timestampUs,
                             bool endOfStream,
                             const std::function<bool()>& shouldAbort) {
                        sink->queueFrame(
                            static_cast<int64_t>(frameIndex), timestampUs,
                            endOfStream ? FrameSink::FLAG_END_OF_STREAM : 0u,
                            shouldAbort);
                      },
                  .wake = [sink] { sink->wake(); },
              };
            });
      });
#endif

  const std::string serviceName =
      std::string(IComponentStore::descriptor) + "/default";
  binder_exception_t ex =
      AServiceManager_addService(store->asBinder().get(), serviceName.c_str());
  if (ex != EX_NONE) {
    LOG(ERROR) << "Cannot register Codec2 service with instance name \""
               << serviceName << "\".";
    return EXIT_FAILURE;
  }

  LOG(INFO) << "Codec2 IComponentStore service registered as \"" << serviceName << "\"";

#ifdef ENABLE_PRESENTATION_HAL
  // The reference presentation HAL runs in this process so that SINK-mode
  // decoders in this store can claim FrameSink handles in-process. It is only
  // built and declared in VINTF when unfrozen AIDL interfaces are enabled.
  using ::aidl::android::hardware::media::presentation::IPresentation;
  using ::aidl::android::hardware::media::presentation::PresentationHal;
  const std::string presentationName =
      std::string(IPresentation::descriptor) + "/default";
  if (AServiceManager_isDeclared(presentationName.c_str())) {
    std::shared_ptr<PresentationHal> presentation =
        ::ndk::SharedRefBase::make<PresentationHal>();
    binder_status_t status = AServiceManager_addService(
        presentation->asBinder().get(), presentationName.c_str());
    if (status != STATUS_OK) {
      // Keep serving Codec2 even if the presentation HAL can't be registered.
      LOG(ERROR) << "Cannot register presentation service with instance name \""
                 << presentationName << "\".";
    } else {
      LOG(INFO) << "Presentation service registered as \"" << presentationName
                << "\"";
    }
  }
#endif

  ABinderProcess_joinThreadPool();
  return EXIT_FAILURE;
}
