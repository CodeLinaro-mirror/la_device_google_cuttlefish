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
#include <functional>
#include <map>
#include <memory>
#include <mutex>
#include <optional>
#include <string>
#include <vector>

#include <C2Component.h>
#include <C2ComponentFactory.h>
#include <C2Config.h>
#include <android-base/thread_annotations.h>
#include <util/C2InterfaceHelper.h>

namespace android {

class CuttlefishComponentStore : public C2ComponentStore {
 public:
  CuttlefishComponentStore();
  ~CuttlefishComponentStore() override = default;

  void registerCodec(std::shared_ptr<const C2Component::Traits> traits,
                     std::shared_ptr<C2ComponentFactory> factory);

  /**
   * Receives a decoder's output frames in SINK mode: `queue` blocks on sink
   * backpressure until space opens or `shouldAbort` returns true; `wake`
   * unblocks an in-flight `queue` call on flush, stop, reset, or release.
   */
  struct VideoSink {
    std::function<void(uint64_t frameIndex, int64_t timestampUs,
                       bool endOfStream,
                       const std::function<bool()>& shouldAbort)>
        queue;
    std::function<void()> wake;
  };
  using VideoSinkResolver = std::function<std::optional<VideoSink>()>;

  /**
   * Puts a component created by this store into SINK mode using the sink
   * returned by `resolveSink` (invoked only after checking SINK support and
   * component state). Returns C2_OMITTED for components without SINK mode (or
   * not created by this store), C2_BAD_STATE if the component is running or
   * released, and C2_BAD_VALUE if `resolveSink` returns std::nullopt without
   * disturbing any sink already configured.
   */
  c2_status_t configureVideoSink(const std::shared_ptr<C2Component>& component,
                                 VideoSinkResolver resolveSink);

  C2String getName() const override;
  std::vector<std::shared_ptr<const C2Component::Traits>> listComponents()
      override;
  c2_status_t createComponent(
      C2String name, std::shared_ptr<C2Component>* const component) override;
  c2_status_t createInterface(
      C2String name,
      std::shared_ptr<C2ComponentInterface>* const interface) override;
  std::shared_ptr<C2ParamReflector> getParamReflector() const override;
  c2_status_t copyBuffer(std::shared_ptr<C2GraphicBuffer> src,
                         std::shared_ptr<C2GraphicBuffer> dst) override;
  c2_status_t query_sm(
      const std::vector<C2Param*>& stackParams,
      const std::vector<C2Param::Index>& heapParamIndices,
      std::vector<std::unique_ptr<C2Param>>* const heapParams) const override;
  c2_status_t config_sm(
      const std::vector<C2Param*>& params,
      std::vector<std::unique_ptr<C2SettingResult>>* const failures) override;
  c2_status_t querySupportedParams_nb(
      std::vector<std::shared_ptr<C2ParamDescriptor>>* const params)
      const override;
  c2_status_t querySupportedValues_sm(
      std::vector<C2FieldSupportedValuesQuery>& fields) const override;

 private:
  void initCodecs();

  class StoreInterface : public C2InterfaceHelper {
   public:
    explicit StoreInterface(const std::shared_ptr<C2ReflectorHelper>& helper);

    std::shared_ptr<C2StoreIonUsageInfo> mIonUsageInfo;
    std::shared_ptr<C2StoreDmaBufUsageInfo> mDmaBufUsageInfo;
  };

  std::shared_ptr<C2ReflectorHelper> mReflector;
  StoreInterface mInterface;
  std::map<C2String, std::shared_ptr<C2ComponentFactory>> mFactories;
  std::vector<std::shared_ptr<const C2Component::Traits>> mTraits;

  // Decoders with SINK support created by this store, by address, so that only
  // components owned by this store are dispatched in configureVideoSink().
  std::mutex mDecodersWithSinkSupportLock;
  std::map<const C2Component*, std::weak_ptr<C2Component>>
      mDecodersWithSinkSupport GUARDED_BY(mDecodersWithSinkSupportLock);
};

}  // namespace android
