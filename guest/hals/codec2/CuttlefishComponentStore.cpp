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

#define LOG_TAG "CuttlefishComponentStore"

#include "CuttlefishComponentStore.h"

#include <C2DmaBufAllocator.h>
#include <android-base/logging.h>
#include <android-base/properties.h>
#include <utils/Log.h>

#include "C2CuttlefishHevcDec.h"

namespace android {

namespace {

bool isSinkSupported(const std::shared_ptr<C2ComponentInterface>& intf) {
  if (!intf) {
    return false;
  }
  std::unique_ptr<C2PortTunneledModeTuning::output> param =
      C2PortTunneledModeTuning::output::AllocUnique(0);
  if (!param) {
    return false;
  }
  std::vector<C2FieldSupportedValuesQuery> queries = {
      C2FieldSupportedValuesQuery::Possible(
          C2ParamField::Make(*param, param->m.mode)),
  };
  if (intf->querySupportedValues_vb(queries, C2_MAY_BLOCK) != C2_OK ||
      queries[0].status != C2_OK) {
    return false;
  }
  const uint32_t sink = static_cast<uint32_t>(C2TunneledModeStruct::SINK);
  const C2FieldSupportedValues& values = queries[0].values;
  switch (values.type) {
    case C2FieldSupportedValues::VALUES:
      for (const C2Value::Primitive& v : values.values) {
        if (v.u32 == sink) {
          return true;
        }
      }
      return false;
    case C2FieldSupportedValues::FLAGS:
      for (const C2Value::Primitive& v : values.values) {
        if ((v.u32 & sink) == sink) {
          return true;
        }
      }
      return false;
    case C2FieldSupportedValues::RANGE: {
      const auto& range = values.range;
      if (sink < range.min.u32 || sink > range.max.u32 ||
          range.num.u32 != range.denom.u32) {
        return false;
      }
      return range.step.u32 == 0 ||
             (sink - range.min.u32) % range.step.u32 == 0;
    }
    default:
      return false;
  }
}

}  // namespace

CuttlefishComponentStore::StoreInterface::StoreInterface(
    const std::shared_ptr<C2ReflectorHelper>& helper)
    : C2InterfaceHelper(helper) {
  setDerivedInstance(this);

  struct Setter {
    static C2R setIonUsage(bool /* mayBlock */, C2P<C2StoreIonUsageInfo>& me) {
      me.set().heapMask = ~0;
      me.set().allocFlags = 0;
      me.set().minAlignment = 0;
      return C2R::Ok();
    };

    static C2R setDmaBufUsage(bool /* mayBlock */,
                              C2P<C2StoreDmaBufUsageInfo>& me) {
      long long usage = (long long)me.get().m.usage;
      if (C2DmaBufAllocator::system_uncached_supported() &&
          !(usage & (C2MemoryUsage::CPU_READ | C2MemoryUsage::CPU_WRITE))) {
        strncpy(me.set().m.heapName, "system-uncached", me.v.flexCount());
      } else {
        strncpy(me.set().m.heapName, "system", me.v.flexCount());
      }
      me.set().m.allocFlags = 0;
      return C2R::Ok();
    };
  };

  addParameter(
      DefineParam(mIonUsageInfo, "ion-usage")
          .withDefault(new C2StoreIonUsageInfo())
          .withFields(
              {C2F(mIonUsageInfo, usage)
                   .flags({C2MemoryUsage::CPU_READ | C2MemoryUsage::CPU_WRITE}),
               C2F(mIonUsageInfo, capacity).inRange(0, UINT32_MAX, 1024),
               C2F(mIonUsageInfo, heapMask).any(),
               C2F(mIonUsageInfo, allocFlags).flags({}),
               C2F(mIonUsageInfo, minAlignment).equalTo(0)})
          .withSetter(Setter::setIonUsage)
          .build());

  addParameter(
      DefineParam(mDmaBufUsageInfo, "dmabuf-usage")
          .withDefault(C2StoreDmaBufUsageInfo::AllocShared(0))
          .withFields({
              C2F(mDmaBufUsageInfo, m.usage)
                  .flags({C2MemoryUsage::CPU_READ | C2MemoryUsage::CPU_WRITE}),
              C2F(mDmaBufUsageInfo, m.capacity).inRange(0, UINT32_MAX, 1024),
              C2F(mDmaBufUsageInfo, m.allocFlags).flags({}),
              C2F(mDmaBufUsageInfo, m.heapName).any(),
          })
          .withSetter(Setter::setDmaBufUsage)
          .build());
}

CuttlefishComponentStore::CuttlefishComponentStore()
    : mReflector(std::make_shared<C2ReflectorHelper>()),
      mInterface(mReflector) {
  initCodecs();
}

void CuttlefishComponentStore::initCodecs() {
  RegisterCuttlefishHevcDec(this, mReflector);
}

void CuttlefishComponentStore::registerCodec(
    std::shared_ptr<const C2Component::Traits> traits,
    std::shared_ptr<C2ComponentFactory> factory) {
  if (traits && factory) {
    mFactories[traits->name] = factory;
    mTraits.push_back(traits);
  }
}

C2String CuttlefishComponentStore::getName() const { return "cuttlefish"; }

std::vector<std::shared_ptr<const C2Component::Traits>>
CuttlefishComponentStore::listComponents() {
  return mTraits;
}

c2_status_t CuttlefishComponentStore::createComponent(
    C2String name, std::shared_ptr<C2Component>* const component) {
  auto it = mFactories.find(name);
  if (it != mFactories.end() && it->second) {
    // TODO: get a unique node ID (similar to C2PlatformComponentStore)
    c2_status_t err = it->second->createComponent(
        0, component, [](C2Component* p) { delete p; });
    if (err == C2_OK && *component && isSinkSupported((*component)->intf())) {
      std::lock_guard<std::mutex> lock(mDecodersWithSinkSupportLock);
      std::erase_if(mDecodersWithSinkSupport,
                    [](const auto& entry) { return entry.second.expired(); });
      mDecodersWithSinkSupport[component->get()] = *component;
    }
    return err;
  }
  LOG(VERBOSE) << "CuttlefishComponentStore::createComponent not found: "
               << name;
  return C2_NOT_FOUND;
}

c2_status_t CuttlefishComponentStore::configureVideoSink(
    const std::shared_ptr<C2Component>& component,
    VideoSinkResolver resolveSink) {
  if (!component) {
    return C2_BAD_VALUE;
  }
  {
    std::lock_guard<std::mutex> lock(mDecodersWithSinkSupportLock);
    auto entry = mDecodersWithSinkSupport.find(component.get());
    if (entry == mDecodersWithSinkSupport.end() || entry->second.expired()) {
      return C2_OMITTED;
    }
  }
  std::shared_ptr<C2ComponentInterface> intf = component->intf();
  if (!intf || intf->getName() != kCuttlefishHevcDecName) {
    return C2_OMITTED;
  }
  return static_cast<C2CuttlefishHevcDec*>(component.get())
      ->setSinkOutput([resolveSink = std::move(resolveSink)]()
                          -> std::optional<C2CuttlefishHevcDec::SinkOutput> {
        if (!resolveSink) {
          return std::nullopt;
        }
        std::optional<VideoSink> sink = resolveSink();
        if (!sink || !sink->queue) {
          return std::nullopt;
        }
        return C2CuttlefishHevcDec::SinkOutput{
            .queue = std::move(sink->queue),
            .wake = std::move(sink->wake),
        };
      });
}

c2_status_t CuttlefishComponentStore::createInterface(
    C2String name, std::shared_ptr<C2ComponentInterface>* const interface) {
  auto it = mFactories.find(name);
  if (it != mFactories.end() && it->second) {
    // TODO: get a unique node ID (similar to C2PlatformComponentStore)
    return it->second->createInterface(
        0, interface, [](C2ComponentInterface* p) { delete p; });
  }
  return C2_NOT_FOUND;
}

std::shared_ptr<C2ParamReflector> CuttlefishComponentStore::getParamReflector()
    const {
  return mReflector;
}

c2_status_t CuttlefishComponentStore::copyBuffer(
    std::shared_ptr<C2GraphicBuffer> /*src*/,
    std::shared_ptr<C2GraphicBuffer> /*dst*/) {
  return C2_OMITTED;
}

c2_status_t CuttlefishComponentStore::query_sm(
    const std::vector<C2Param*>& stackParams,
    const std::vector<C2Param::Index>& heapParamIndices,
    std::vector<std::unique_ptr<C2Param>>* const heapParams) const {
  return mInterface.query(stackParams, heapParamIndices, C2_MAY_BLOCK,
                          heapParams);
}

c2_status_t CuttlefishComponentStore::config_sm(
    const std::vector<C2Param*>& params,
    std::vector<std::unique_ptr<C2SettingResult>>* const failures) {
  return mInterface.config(params, C2_MAY_BLOCK, failures);
}

c2_status_t CuttlefishComponentStore::querySupportedParams_nb(
    std::vector<std::shared_ptr<C2ParamDescriptor>>* const params) const {
  return mInterface.querySupportedParams(params);
}

c2_status_t CuttlefishComponentStore::querySupportedValues_sm(
    std::vector<C2FieldSupportedValuesQuery>& fields) const {
  return mInterface.querySupportedValues(fields, C2_MAY_BLOCK);
}

}  // namespace android
