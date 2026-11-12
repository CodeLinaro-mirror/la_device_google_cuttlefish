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

#ifndef ANDROID_C2_CUTTLEFISH_HEVC_DEC_H_
#define ANDROID_C2_CUTTLEFISH_HEVC_DEC_H_

#include <inttypes.h>
#include <atomic>
#include <functional>
#include <list>
#include <mutex>
#include <optional>
#include <unordered_map>
#include <vector>

#include <C2ComponentFactory.h>
#include <Codec2BufferUtils.h>
#include <SimpleC2Component.h>
#include <android-base/thread_annotations.h>
#include <ihevc_defs.h>
#include <ihevc_typedefs.h>
#include <ihevcd_cxa.h>
#include <media/stagefright/foundation/ColorUtils.h>
#include <util/C2InterfaceHelper.h>

namespace android {

inline constexpr char kCuttlefishHevcDecName[] = "c2.cuttlefish.hevc.decoder";

struct C2CuttlefishHevcDec : public SimpleC2Component {
  class IntfImpl;

  /**
   * Receives the decoder's output frames in SINK mode
   * (C2PortTunneledModeTuning mode_t::SINK). `queue` blocks on sink
   * backpressure until space opens or `shouldAbort` returns true (and is
   * skipped once `shouldAbort` returns true); `wake` unblocks an in-flight
   * `queue` call on flush, stop, reset, or release. Called on the decoder's
   * thread, in output order. No pixels are passed.
   */
  struct SinkOutput {
    std::function<void(uint64_t frameIndex, int64_t timestampUs,
                       bool endOfStream,
                       const std::function<bool()>& shouldAbort)>
        queue;
    std::function<void()> wake;
  };
  using SinkResolver = std::function<std::optional<SinkOutput>()>;

  C2CuttlefishHevcDec(const char* name, c2_node_id_t id,
                      const std::shared_ptr<IntfImpl>& intfImpl);
  C2CuttlefishHevcDec(const char* name, c2_node_id_t id,
                      const std::shared_ptr<C2ReflectorHelper>& helper);
  virtual ~C2CuttlefishHevcDec();

  /**
   * Puts the decoder into SINK mode using the sink returned by `resolveSink`
   * (IComponent.configureVideoSink()). Returns C2_OMITTED if SINK mode is not
   * built in, C2_BAD_STATE if the decoder is running or released (checked
   * before `resolveSink` runs), C2_BAD_VALUE if `resolveSink` returns
   * std::nullopt, and C2_NO_MEMORY on allocation failure, without disturbing
   * any sink already configured. A valid later call while stopped replaces the
   * sink. reset() and release() leave SINK mode.
   */
  c2_status_t setSinkOutput(SinkResolver resolveSink);

  // From C2Component, to track the running state and abort sink waits.
  c2_status_t queue_nb(
      std::list<std::unique_ptr<C2Work>>* const items) override;
  c2_status_t drain_nb(drain_mode_t mode) override;
  c2_status_t flush_sm(
      flush_mode_t mode,
      std::list<std::unique_ptr<C2Work>>* const flushedWork) override;
  c2_status_t start() override;
  c2_status_t stop() override;
  c2_status_t reset() override;
  c2_status_t release() override;

  // From SimpleC2Component
  c2_status_t onInit() override;
  c2_status_t onStop() override;
  void onReset() override;
  void onRelease() override;
  c2_status_t onFlush_sm() override;
  void process(const std::unique_ptr<C2Work>& work,
               const std::shared_ptr<C2BlockPool>& pool) override;
  c2_status_t drain(uint32_t drainMode,
                    const std::shared_ptr<C2BlockPool>& pool) override;

 private:
  status_t createDecoder();
  status_t setNumCores();
  status_t setParams(size_t stride, IVD_VIDEO_DECODE_MODE_T dec_mode);
  status_t getVersion();
  status_t initDecoder();
  bool setDecodeArgs(ivd_video_decode_ip_t* ps_decode_ip,
                     ivd_video_decode_op_t* ps_decode_op, C2ReadView* inBuffer,
                     C2GraphicView* outBuffer, size_t inOffset, size_t inSize,
                     uint32_t tsMarker);
  bool getVuiParams();
  c2_status_t ensureDecoderState(const std::shared_ptr<C2BlockPool>& pool);
  void finishWork(uint64_t index, const std::unique_ptr<C2Work>& work,
                  uint64_t sinkEpoch);
  // finishWork() in SINK mode: the frame goes to the sink, the work carries no
  // buffer.
  void finishWorkToSink(const SinkOutput& sink, uint64_t index,
                        const std::unique_ptr<C2Work>& work,
                        uint64_t sinkEpoch);
  // Completes a work that produced no output. In SINK mode, forwards the EOS
  // marker of an EOS input, but only from the end-of-stream drain
  // (`endOfStreamDrain`): a drain for a resolution change must not end the
  // stream early.
  void finishEmptyWork(const std::unique_ptr<C2Work>& work,
                       bool endOfStreamDrain, uint64_t sinkEpoch);
  // Leaves SINK mode.
  void clearSinkOutput();
  // Aborts any in-flight sink backpressure wait on the WorkHandler thread.
  void abortSinkWait();
  // True when a sink backpressure wait started in `sinkEpoch` must abort.
  bool shouldAbortSinkWait(uint64_t sinkEpoch) const;
  // The sink, or an empty SinkOutput when not in SINK mode.
  SinkOutput getSinkOutput();
  status_t setFlushMode();
  c2_status_t drainInternal(uint32_t drainMode,
                            const std::shared_ptr<C2BlockPool>& pool,
                            const std::unique_ptr<C2Work>& work,
                            uint64_t sinkEpoch);
  status_t resetDecoder();
  void resetPlugin();
  status_t deleteDecoder();

  // TODO:This is not the right place for this enum. These should
  // be part of c2-vndk so that they can be accessed by all video plugins
  // until then, make them feel at home
  enum {
    kNotSupported,
    kPreferBitstream,
    kPreferContainer,
  };

  std::shared_ptr<IntfImpl> mIntf;
  iv_obj_t* mDecHandle;
  std::shared_ptr<C2GraphicBlock> mOutBlock;
  uint8_t* mOutBufferFlush;
  std::vector<uint8_t> mConversionBuffer;
  MediaImage2 mConversionBufferLayout;

  size_t mNumCores;
  IV_COLOR_FORMAT_T mIvColorformat;
  uint32_t mOutputDelay;
  uint32_t mWidth;
  uint32_t mHeight;
  uint32_t mStride;
  bool mSignalledOutputEos;
  bool mSignalledError;
  bool mHeaderDecoded;
  std::atomic_uint64_t mOutIndex;

  // Color aspects. These are ISO values and are meant to detect changes in
  // aspects to avoid converting them to C2 values for each frame
  struct VuiColorAspects {
    uint8_t primaries;
    uint8_t transfer;
    uint8_t coeffs;
    uint8_t fullRange;
    uint8_t videoSignalTypePresent;
    uint8_t colourDescriptionPresent;

    // default color aspects
    VuiColorAspects()
        : primaries(2),
          transfer(2),
          coeffs(2),
          fullRange(0),
          videoSignalTypePresent(0),
          colourDescriptionPresent(0) {}

    bool operator==(const VuiColorAspects& o) const {
      return primaries == o.primaries && transfer == o.transfer &&
             coeffs == o.coeffs && fullRange == o.fullRange &&
             videoSignalTypePresent == o.videoSignalTypePresent &&
             colourDescriptionPresent == o.colourDescriptionPresent;
    }
  } mBitstreamColorAspects;

  // profile
  nsecs_t mTimeStart = 0;
  nsecs_t mTimeEnd = 0;

  // Monotonic counter incremented to abort an in-flight sink backpressure wait,
  // and active stop/reset/release depth (permanently non-zero after release()).
  std::atomic<uint64_t> mSinkEpoch{0};
  std::atomic<uint32_t> mSinkStopDepth{0};
  std::atomic<uint64_t> mDrainSinkEpoch{0};

  // Serializes queue_nb()/drain_nb() epoch stamping against flush_sm().
  // Lock order: mWorkEpochLock -> mSinkLock / SimpleC2Component locks.
  std::mutex mWorkEpochLock;

  // SINK mode. mSinkLock is never held while calling into SimpleC2Component.
  std::mutex mSinkLock;
  bool mRunning GUARDED_BY(mSinkLock) = false;
  bool mReleased GUARDED_BY(mSinkLock) = false;
  std::unordered_map<const C2Work*, uint64_t> mFrameSinkEpochs
      GUARDED_BY(mSinkLock);
  // `queue` is empty when not in SINK mode.
  SinkOutput mSinkOutput GUARDED_BY(mSinkLock);

  C2_DO_NOT_COPY(C2CuttlefishHevcDec);
};

class CuttlefishComponentStore;

std::shared_ptr<C2ComponentFactory> CreateCuttlefishHevcFactory(
    const std::shared_ptr<C2ReflectorHelper>& helper);

void RegisterCuttlefishHevcDec(
    CuttlefishComponentStore* store,
    const std::shared_ptr<C2ReflectorHelper>& helper);

}  // namespace android

#endif  // ANDROID_C2_CUTTLEFISH_HEVC_DEC_H_
