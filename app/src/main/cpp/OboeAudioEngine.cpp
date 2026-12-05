#include "OboeAudioEngine.h"
#include <android/log.h>
#include <algorithm>
#include <cmath>
#include <cstring>

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "TableTalkOboe", __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, "TableTalkOboe", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "TableTalkOboe", __VA_ARGS__)

namespace tabletalk {

namespace {
void convertMonoToFloat(const void* src, oboe::AudioFormat fmt, float* dst, int32_t count) {
    if (fmt == oboe::AudioFormat::Float) {
        std::memcpy(dst, src, static_cast<size_t>(count) * sizeof(float));
    } else if (fmt == oboe::AudioFormat::I16) {
        const auto* p = static_cast<const int16_t*>(src);
        constexpr float kInv16 = 1.0f / 32768.0f;
        for (int32_t i = 0; i < count; ++i) {
            dst[i] = static_cast<float>(p[i]) * kInv16;
        }
    } else if (fmt == oboe::AudioFormat::I32) {
        const auto* p = static_cast<const int32_t*>(src);
        constexpr double kInv32 = 1.0 / 2147483648.0;
        for (int32_t i = 0; i < count; ++i) {
            dst[i] = static_cast<float>(static_cast<double>(p[i]) * kInv32);
        }
    } else {
        std::memset(dst, 0, static_cast<size_t>(count) * sizeof(float));
    }
}
} // namespace

bool OboeAudioEngine::isSupportedPcmFormat(oboe::AudioFormat fmt) {
    return fmt == oboe::AudioFormat::Float ||
           fmt == oboe::AudioFormat::I16 ||
           fmt == oboe::AudioFormat::I32;
}

int32_t OboeAudioEngine::formatToCode(oboe::AudioFormat fmt) {
    switch (fmt) {
        case oboe::AudioFormat::I16: return 1;
        case oboe::AudioFormat::Float: return 2;
        case oboe::AudioFormat::I32: return 3;
        default: return 0;
    }
}

void OboeAudioEngine::writeOutputStereoInterleaved(
    void* audioData,
    oboe::AudioFormat fmt,
    int32_t frameOffset,
    const float* stereoInterleavedSrc,
    int32_t frames
) {
    const int32_t baseIdx = frameOffset * 2;
    if (fmt == oboe::AudioFormat::Float) {
        auto* dst = static_cast<float*>(audioData) + baseIdx;
        std::memcpy(dst, stereoInterleavedSrc, static_cast<size_t>(frames) * 2u * sizeof(float));
    } else if (fmt == oboe::AudioFormat::I16) {
        auto* dst = static_cast<int16_t*>(audioData) + baseIdx;
        for (int32_t i = 0; i < frames * 2; ++i) {
            const float s = std::max(-1.0f, std::min(1.0f, stereoInterleavedSrc[i]));
            const long si = std::lrintf(s * 32767.0f);
            dst[i] = static_cast<int16_t>(std::max(-32768L, std::min(32767L, si)));
        }
    } else if (fmt == oboe::AudioFormat::I32) {
        auto* dst = static_cast<int32_t*>(audioData) + baseIdx;
        for (int32_t i = 0; i < frames * 2; ++i) {
            const double s = std::max(-1.0, std::min(1.0, static_cast<double>(stereoInterleavedSrc[i])));
            dst[i] = static_cast<int32_t>(std::llrint(s * 2147483647.0));
        }
    }
}

OboeAudioEngine::OboeAudioEngine()
    : mMicCallback(std::make_unique<MicInputCallback>(this)) {}

OboeAudioEngine::~OboeAudioEngine() {
    stop();
}

void OboeAudioEngine::updateParams(const DspParams& params) {
    const uint32_t seq = mParamSeq.load(std::memory_order_relaxed);
    mParamSeq.store(seq + 1, std::memory_order_release);
    mSharedParams = params;
    mParamSeq.store(seq + 2, std::memory_order_release);
}

DspParams OboeAudioEngine::loadParamsLockFree() const {
    DspParams copy{};
    for (int attempt = 0; attempt < 4; ++attempt) {
        const uint32_t seq1 = mParamSeq.load(std::memory_order_acquire);
        if ((seq1 & 1U) != 0U) continue;
        copy = mSharedParams;
        const uint32_t seq2 = mParamSeq.load(std::memory_order_acquire);
        if (seq1 == seq2) break;
    }
    return copy;
}

void OboeAudioEngine::triggerTestChime() {
    mChime.trigger();
}

void OboeAudioEngine::pushRemoteAudio(const float* samples, int32_t count) {
    if (count <= 0) return;
    mRemoteInputRing.push(samples, static_cast<uint32_t>(count));
}

void OboeAudioEngine::pushVoipFarEndBlock(const float* samples, int32_t count) {
    if (!samples || count <= 0) return;
    mVoipFarEndRing.push(samples, static_cast<uint32_t>(count));
}

int32_t OboeAudioEngine::popVoipNearEndTx(float* dst, int32_t maxCount) {
    if (!dst || maxCount <= 0) return 0;
    return static_cast<int32_t>(mVoipNearEndTxRing.pop(dst, static_cast<uint32_t>(maxCount)));
}

int32_t OboeAudioEngine::drainOutputMono(float* dst, int32_t maxCount) {
    if (maxCount <= 0) return 0;
    return static_cast<int32_t>(mOutputVisRing.pop(dst, static_cast<uint32_t>(maxCount)));
}

void OboeAudioEngine::setBufferConfig(int32_t bufferProfile, int32_t manualBufferFrames, bool lockMinimumBuffer) {
    std::lock_guard<std::mutex> lock(mStreamMutex);
    mLockMinimumBuffer.store(lockMinimumBuffer, std::memory_order_relaxed);
    if (mOutputStream) {
        const int32_t clampedFrames = applyBufferSizeLocked(bufferProfile, manualBufferFrames);
        if (mLatencyTuner) {
            mLatencyTuner->setMinimumBufferSize(clampedFrames);
            mLatencyTuner->requestReset();
        }
    }
}

int32_t OboeAudioEngine::applyBufferSizeLocked(int32_t bufferProfile, int32_t manualBufferFrames) {
    if (!mOutputStream) return 96;
    const int32_t burst = std::max(16, mOutputStream->getFramesPerBurst());
    const int32_t cap = std::max(burst, mOutputStream->getBufferCapacityInFrames());
    int32_t targetFrames = (manualBufferFrames > 0)
        ? manualBufferFrames
        : (bufferProfile == 0 ? burst : (bufferProfile == 1 ? burst * 2 : burst * 4));
    if (mScoMode.load(std::memory_order_relaxed)) {
        const int32_t sr = std::max(8000, mOutputStream->getSampleRate());
        const int32_t scoFloor = std::max(burst * 2, sr / 50); // >= 20 ms floor to prevent BT PLC warbling
        targetFrames = std::max(targetFrames, scoFloor);
    } else if (mUsbMode.load(std::memory_order_relaxed)) {
        const int32_t sr = std::max(8000, mOutputStream->getSampleRate());
        const int32_t usbFloor = std::max(burst * 2, sr / 250); // >= 4 ms / 2x burst for USB isochronous jitter
        targetFrames = std::max(targetFrames, usbFloor);
    }
    const int32_t clampedFrames = std::max(burst, std::min(cap, targetFrames));
    auto res = mOutputStream->setBufferSizeInFrames(clampedFrames);
    const int32_t actual = res ? res.value() : mOutputStream->getBufferSizeInFrames();
    LOGI("Applied buffer config: target=%d actual=%d (burst=%d cap=%d sco=%d usb=%d)",
         clampedFrames,
         actual,
         burst,
         cap,
         mScoMode.load(std::memory_order_relaxed) ? 1 : 0,
         mUsbMode.load(std::memory_order_relaxed) ? 1 : 0);
    return actual;
}

bool OboeAudioEngine::openOutputStreamLocked(
    int32_t sampleRateOverride,
    bool bypassSpatializer,
    bool useVoiceCommUsage,
    bool isUsbOutput,
    bool isKaraoke,
    bool isVoipActive,
    int32_t preferredOutDeviceId
) {
    struct OutAttempt {
        oboe::PerformanceMode perf;
        oboe::SharingMode sharing;
        oboe::Usage usage;
        int32_t rate;
        int32_t deviceId;
        bool bypassSpat;
    };

    const bool forceSharedTier1 = useVoiceCommUsage || isUsbOutput || isKaraoke || isVoipActive;
    const OutAttempt attempts[3] = {
        {
            oboe::PerformanceMode::LowLatency,
            forceSharedTier1 ? oboe::SharingMode::Shared : oboe::SharingMode::Exclusive,
            useVoiceCommUsage ? oboe::Usage::VoiceCommunication : oboe::Usage::Game,
            sampleRateOverride,
            (useVoiceCommUsage || isUsbOutput) ? preferredOutDeviceId : 0,
            bypassSpatializer,
        },
        {
            oboe::PerformanceMode::LowLatency,
            oboe::SharingMode::Shared,
            useVoiceCommUsage ? oboe::Usage::VoiceCommunication : oboe::Usage::Media,
            0, // Let hardware choose native sample rate
            0,
            bypassSpatializer,
        },
        {
            oboe::PerformanceMode::None,
            oboe::SharingMode::Shared,
            useVoiceCommUsage ? oboe::Usage::VoiceCommunication : oboe::Usage::Media,
            0,
            0,
            false,
        },
    };

    for (int i = 0; i < 3; ++i) {
        const auto& a = attempts[i];
        const bool allowFallbackConv = (i > 0) || isUsbOutput;
        const oboe::SampleRateConversionQuality srcQuality = (!isUsbOutput && i == 0 && a.rate == 0)
            ? oboe::SampleRateConversionQuality::None
            : oboe::SampleRateConversionQuality::High;

        oboe::AudioStreamBuilder outBuilder;
        outBuilder.setPackageName("com.tabletalk.app")
            ->setDirection(oboe::Direction::Output)
            ->setPerformanceMode(a.perf)
            ->setSharingMode(a.sharing)
            ->setFormat(oboe::AudioFormat::Unspecified)
            ->setFormatConversionAllowed(allowFallbackConv)
            ->setChannelCount(oboe::ChannelCount::Stereo)
            ->setChannelConversionAllowed(allowFallbackConv)
            ->setUsage(a.usage)
            ->setContentType(isKaraoke ? oboe::ContentType::Music : oboe::ContentType::Speech)
            ->setSampleRateConversionQuality(srcQuality)
            ->setSpatializationBehavior(
                a.bypassSpat ? oboe::SpatializationBehavior::Never : oboe::SpatializationBehavior::Auto)
            ->setDataCallback(this)
            ->setErrorCallback(this);

        if (a.rate > 0) outBuilder.setSampleRate(a.rate);
        if (a.deviceId > 0) outBuilder.setDeviceId(a.deviceId);

        oboe::Result res = outBuilder.openStream(mOutputStream);
        if (res == oboe::Result::OK && mOutputStream && !isSupportedPcmFormat(mOutputStream->getFormat())) {
            LOGW("Output format %d unsupported directly; reopening as Float",
                 static_cast<int>(mOutputStream->getFormat()));
            mOutputStream->close();
            mOutputStream.reset();
            outBuilder.setFormat(oboe::AudioFormat::Float)
                ->setFormatConversionAllowed(true)
                ->setChannelConversionAllowed(true);
            res = outBuilder.openStream(mOutputStream);
        }

        if (res == oboe::Result::OK && mOutputStream) {
            mOutputFormat = mOutputStream->getFormat();
            mOutputStream->setPerformanceHintEnabled(true);
            if (i > 0) {
                LOGW("Output opened via fallback tier %d (API=%d Sharing=%d Fmt=%d MMap=%d SR=%d)",
                     i + 1,
                     static_cast<int>(mOutputStream->getAudioApi()),
                     static_cast<int>(mOutputStream->getSharingMode()),
                     formatToCode(mOutputFormat),
                     oboe::OboeExtensions::isMMapUsed(mOutputStream.get()) ? 1 : 0,
                     mOutputStream->getSampleRate());
            }
            return true;
        }
        LOGW("Output open tier %d failed: %s", i + 1, oboe::convertToText(res));
        mOutputStream.reset();
    }
    return false;
}

bool OboeAudioEngine::openInputStreamLocked(
    int32_t targetSampleRate,
    int32_t outputBufferCapacity,
    int32_t micCaptureProfile,
    bool preferUnprocessedMic,
    bool useCallbackMode,
    bool isVoipActive,
    int32_t preferredMicDeviceId
) {
    struct InAttempt {
        oboe::PerformanceMode perf;
        oboe::SharingMode sharing;
        oboe::InputPreset preset;
        int32_t deviceId;
    };

    const oboe::InputPreset primaryPreset = (micCaptureProfile == 1)
        ? oboe::InputPreset::VoiceCommunication
        : (preferUnprocessedMic ? oboe::InputPreset::Unprocessed : oboe::InputPreset::VoiceRecognition);

    const oboe::SharingMode tier1Sharing = isVoipActive ? oboe::SharingMode::Shared : oboe::SharingMode::Exclusive;
    const InAttempt attempts[4] = {
        {oboe::PerformanceMode::LowLatency, tier1Sharing, primaryPreset, preferredMicDeviceId},
        {oboe::PerformanceMode::LowLatency, oboe::SharingMode::Shared, primaryPreset, preferredMicDeviceId},
        {oboe::PerformanceMode::LowLatency, oboe::SharingMode::Shared, oboe::InputPreset::VoiceRecognition, preferredMicDeviceId},
        {oboe::PerformanceMode::None, oboe::SharingMode::Shared, oboe::InputPreset::Generic, 0},
    };

    for (int i = 0; i < 4; ++i) {
        const auto& a = attempts[i];
        const bool allowFallbackConv = (i > 0);
        oboe::AudioStreamBuilder inBuilder;
        inBuilder.setPackageName("com.tabletalk.app")
            ->setDirection(oboe::Direction::Input)
            ->setPerformanceMode(a.perf)
            ->setSharingMode(a.sharing)
            ->setFormat(oboe::AudioFormat::Unspecified)
            ->setFormatConversionAllowed(allowFallbackConv)
            ->setChannelCount(oboe::ChannelCount::Mono)
            ->setChannelConversionAllowed(allowFallbackConv)
            ->setSampleRate(targetSampleRate)
            ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::High)
            ->setInputPreset(a.preset);

        if (useCallbackMode) {
            inBuilder.setDataCallback(mMicCallback.get());
        } else {
            inBuilder.setBufferCapacityInFrames(std::max(1024, outputBufferCapacity * 2));
        }

        if (a.deviceId > 0) {
            inBuilder.setDeviceId(a.deviceId);
        }

        oboe::Result res = inBuilder.openStream(mInputStream);
        if (res == oboe::Result::OK && mInputStream && !isSupportedPcmFormat(mInputStream->getFormat())) {
            LOGW("Input format %d unsupported directly; reopening as Float",
                 static_cast<int>(mInputStream->getFormat()));
            mInputStream->close();
            mInputStream.reset();
            inBuilder.setFormat(oboe::AudioFormat::Float)
                ->setFormatConversionAllowed(true)
                ->setChannelConversionAllowed(true);
            res = inBuilder.openStream(mInputStream);
        }

        if (res == oboe::Result::OK && mInputStream) {
            mInputFormat = mInputStream->getFormat();
            mInputBurstFrames.store(std::max(16, mInputStream->getFramesPerBurst()), std::memory_order_relaxed);
            mUnprocessedMicUsed.store(
                mInputStream->getInputPreset() == oboe::InputPreset::Unprocessed,
                std::memory_order_relaxed);
            if (useCallbackMode) {
                mInputStream->setPerformanceHintEnabled(true);
            }
            if (i > 0) {
                LOGW("Input opened via fallback tier %d (API=%d Sharing=%d DevId=%d Fmt=%d Sync=%d SR=%d Burst=%d)",
                     i + 1,
                     static_cast<int>(mInputStream->getAudioApi()),
                     static_cast<int>(mInputStream->getSharingMode()),
                     mInputStream->getDeviceId(),
                     formatToCode(mInputFormat),
                     useCallbackMode ? 0 : 1,
                     mInputStream->getSampleRate(),
                     mInputStream->getFramesPerBurst());
            }
            return true;
        }
        LOGW("Input open tier %d failed: %s", i + 1, oboe::convertToText(res));
        mInputStream.reset();
    }
    return false;
}

bool OboeAudioEngine::start(
    int32_t sampleRateOverride,
    int32_t bufferProfile,
    int32_t manualBufferFrames,
    bool lockMinimumBuffer,
    bool bypassSpatializer,
    bool useVoiceCommUsage,
    bool isBluetoothOutput,
    bool isUsbOutput,
    bool preferUnprocessedMic,
    int32_t preferredMicDeviceId,
    int32_t preferredOutDeviceId,
    const DspParams& initialParams
) {
    std::lock_guard<std::mutex> lock(mStreamMutex);
    closeStreamsLocked();

    mDsp.reset();
    mMicInputRing.reset(256);
    mRemoteInputRing.clear();
    mOutputVisRing.clear();
    updateParams(initialParams);
    mLockMinimumBuffer.store(lockMinimumBuffer, std::memory_order_relaxed);
    mScoMode.store(useVoiceCommUsage, std::memory_order_relaxed);
    mIsBluetoothOutput.store(isBluetoothOutput, std::memory_order_relaxed);
    mUsbMode.store(isUsbOutput, std::memory_order_relaxed);
    mSyncFullDuplex.store(false, std::memory_order_relaxed);
    mUnprocessedMicUsed.store(false, std::memory_order_relaxed);
    mTelemetryInputDb.store(-85.0f, std::memory_order_relaxed);
    mTelemetryOutputDb.store(-85.0f, std::memory_order_relaxed);
    mTelemetryAncLockDb.store(0.0f, std::memory_order_relaxed);
    mTelemetryCompRedDb.store(0.0f, std::memory_order_relaxed);
    mNeedsRestart.store(false, std::memory_order_relaxed);
    mLastXRunCount.store(0, std::memory_order_relaxed);
    mQuantumCounter.store(0, std::memory_order_relaxed);
    mInputCallbackCount.store(0, std::memory_order_relaxed);

    const bool isKaraoke = (initialParams.processingMode == 3);
    const bool isVoipActive = initialParams.voipActive;
    if (!openOutputStreamLocked(sampleRateOverride, bypassSpatializer, useVoiceCommUsage, isUsbOutput, isKaraoke, isVoipActive, preferredOutDeviceId)) {
        LOGE("All output stream open tiers failed.");
        closeStreamsLocked();
        return false;
    }

    const int32_t initialBufFrames = applyBufferSizeLocked(bufferProfile, manualBufferFrames);
    const int32_t burst = std::max(16, mOutputStream->getFramesPerBurst());
    const int32_t cap = std::max(burst, mOutputStream->getBufferCapacityInFrames());
    const int32_t maxAutoBuf = useVoiceCommUsage
        ? std::min(cap, std::max(initialBufFrames, burst * 6))
        : std::min(cap, std::max(initialBufFrames, burst * 4));
    mLatencyTuner = std::make_unique<oboe::LatencyTuner>(*mOutputStream, maxAutoBuf);
    mLatencyTuner->setMinimumBufferSize(initialBufFrames);
    mLatencyTuner->setBufferSizeIncrement(burst);

    const int32_t sr = mOutputStream->getSampleRate();
    bool wantSyncFullDuplex = (initialParams.captureSource == 0) &&
                              !useVoiceCommUsage &&
                              !isBluetoothOutput &&
                              !isUsbOutput &&
                              (mOutputStream->getAudioApi() == oboe::AudioApi::AAudio);

    if (initialParams.captureSource == 0) {
        const bool opened = openInputStreamLocked(
            sr,
            cap,
            initialParams.micCaptureProfile,
            preferUnprocessedMic,
            /*useCallbackMode=*/!wantSyncFullDuplex,
            isVoipActive,
            preferredMicDeviceId);
        if (!opened) {
            if (wantSyncFullDuplex) {
                wantSyncFullDuplex = false;
                if (!openInputStreamLocked(
                        sr, cap, initialParams.micCaptureProfile, preferUnprocessedMic, true, isVoipActive, preferredMicDeviceId)) {
                    LOGE("All input stream open tiers failed.");
                    closeStreamsLocked();
                    return false;
                }
            } else {
                LOGE("All input stream open tiers failed.");
                closeStreamsLocked();
                return false;
            }
        } else if (wantSyncFullDuplex && mInputStream->getAudioApi() != oboe::AudioApi::AAudio) {
            LOGW("Input did not stay on AAudio; switching from Sync Full-Duplex to Adaptive callback");
            mInputStream->close();
            mInputStream.reset();
            wantSyncFullDuplex = false;
            if (!openInputStreamLocked(
                    sr, cap, initialParams.micCaptureProfile, preferUnprocessedMic, true, isVoipActive, preferredMicDeviceId)) {
                LOGE("Fallback callback input open failed.");
                closeStreamsLocked();
                return false;
            }
        }
    }

    mSyncFullDuplex.store(wantSyncFullDuplex, std::memory_order_release);
    if (wantSyncFullDuplex) {
        mSyncDrainCallbacks = 6;
        mSyncCushionCallbacks = (bufferProfile == 0 && lockMinimumBuffer) ? 0 : 1;
        mSyncLastSample = 0.0f;
    } else {
        const int32_t inBurst = mInputBurstFrames.load(std::memory_order_relaxed);
        const uint32_t targetFill = useVoiceCommUsage
            ? static_cast<uint32_t>(std::max(sr / 45, std::max(inBurst, burst) * 2))
            : (isBluetoothOutput
                ? static_cast<uint32_t>(std::max(sr / 85, std::max(inBurst, burst) * 2))
                : (isUsbOutput
                    ? static_cast<uint32_t>(std::max(sr / 160, std::max(inBurst, burst) * 2))
                    : static_cast<uint32_t>(std::max(128, std::max(inBurst, burst)))));
        mMicInputRing.reset(targetFill);
    }

    // CRITICAL: mark running BEFORE requestStart() so immediate SCHED_FIFO callbacks never return Stop!
    mVoipFarEndRing.clear();
    mVoipNearEndTxRing.clear();
    mRunning.store(true, std::memory_order_release);

    if (mInputStream) {
        oboe::Result res = mInputStream->requestStart();
        if (res != oboe::Result::OK) {
            LOGE("Failed to start input stream: %s", oboe::convertToText(res));
            closeStreamsLocked();
            return false;
        }
    }

    oboe::Result res = mOutputStream->requestStart();
    if (res != oboe::Result::OK) {
        LOGE("Failed to start output stream: %s", oboe::convertToText(res));
        closeStreamsLocked();
        return false;
    }

    LOGI("Started Oboe engine: API=%d Sharing=%d MMap=%d OutFmt=%d InFmt=%d Sync=%d Usb=%d InDev=%d ADPF=%d Unproc=%d SR=%d OutBurst=%d InBurst=%d Buf=%d/%d",
         static_cast<int>(mOutputStream->getAudioApi()),
         static_cast<int>(mOutputStream->getSharingMode()),
         oboe::OboeExtensions::isMMapUsed(mOutputStream.get()) ? 1 : 0,
         formatToCode(mOutputFormat),
         formatToCode(mInputFormat),
         wantSyncFullDuplex ? 1 : 0,
         isUsbOutput ? 1 : 0,
         mInputStream ? mInputStream->getDeviceId() : 0,
         mOutputStream->isPerformanceHintEnabled() ? 1 : 0,
         mUnprocessedMicUsed.load(std::memory_order_relaxed) ? 1 : 0,
         sr,
         burst,
         mInputBurstFrames.load(std::memory_order_relaxed),
         mOutputStream->getBufferSizeInFrames(),
         cap);
    return true;
}

void OboeAudioEngine::stop() {
    std::lock_guard<std::mutex> lock(mStreamMutex);
    closeStreamsLocked();
}

void OboeAudioEngine::closeStreamsLocked() {
    mRunning.store(false, std::memory_order_release);
    mSyncFullDuplex.store(false, std::memory_order_release);
    mLatencyTuner.reset();
    if (mOutputStream) {
        mOutputStream->requestStop();
        mOutputStream->close();
        mOutputStream.reset();
    }
    if (mInputStream) {
        mInputStream->requestStop();
        mInputStream->close();
        mInputStream.reset();
    }
}

int32_t OboeAudioEngine::readSyncInputChunk(float* dstMono, int32_t chunkFrames) {
    if (!mInputStream || chunkFrames <= 0) return 0;
    const int32_t n = std::min(kMaxChunkFrames, chunkFrames);
    if (mInputFormat == oboe::AudioFormat::Float) {
        auto res = mInputStream->read(dstMono, n, 0);
        return (res && res.value() > 0) ? res.value() : 0;
    }
    if (mInputFormat == oboe::AudioFormat::I16) {
        auto res = mInputStream->read(mSyncInI16Scratch, n, 0);
        const int32_t got = (res && res.value() > 0) ? std::min(n, res.value()) : 0;
        if (got > 0) {
            convertMonoToFloat(mSyncInI16Scratch, oboe::AudioFormat::I16, dstMono, got);
        }
        return got;
    }
    if (mInputFormat == oboe::AudioFormat::I32) {
        auto res = mInputStream->read(mSyncInI32Scratch, n, 0);
        const int32_t got = (res && res.value() > 0) ? std::min(n, res.value()) : 0;
        if (got > 0) {
            convertMonoToFloat(mSyncInI32Scratch, oboe::AudioFormat::I32, dstMono, got);
        }
        return got;
    }
    return 0;
}

oboe::DataCallbackResult OboeAudioEngine::MicInputCallback::onAudioReady(
    oboe::AudioStream* /*oboeStream*/,
    void* audioData,
    int32_t numFrames
) {
    if (!mParent->mRunning.load(std::memory_order_acquire)) {
        return oboe::DataCallbackResult::Stop;
    }
    if (audioData != nullptr && numFrames > 0) {
        const auto fmt = mParent->mInputFormat;
        if (fmt == oboe::AudioFormat::Float) {
            mParent->mMicInputRing.push(static_cast<const float*>(audioData), static_cast<uint32_t>(numFrames));
        } else {
            const int32_t sampleBytes = (fmt == oboe::AudioFormat::I32) ? 4 : 2;
            const auto* rawBytes = static_cast<const uint8_t*>(audioData);
            int32_t offset = 0;
            while (offset < numFrames) {
                const int32_t chunk = std::min(kMaxChunkFrames, numFrames - offset);
                convertMonoToFloat(rawBytes + offset * sampleBytes, fmt, mParent->mMicConvScratch, chunk);
                mParent->mMicInputRing.push(mParent->mMicConvScratch, static_cast<uint32_t>(chunk));
                offset += chunk;
            }
        }
        mParent->mInputCallbackCount.fetch_add(1, std::memory_order_relaxed);
    }
    return oboe::DataCallbackResult::Continue;
}

oboe::DataCallbackResult OboeAudioEngine::onAudioReady(
    oboe::AudioStream* oboeStream,
    void* audioData,
    int32_t numFrames
) {
    const int32_t bpf = std::max(1, oboeStream->getBytesPerFrame());
    if (!mRunning.load(std::memory_order_acquire)) {
        std::memset(audioData, 0, static_cast<size_t>(numFrames) * static_cast<size_t>(bpf));
        return oboe::DataCallbackResult::Stop;
    }

    const DspParams params = loadParamsLockFree();
    const int32_t sr = oboeStream->getSampleRate();
    const bool useSyncPath = (params.captureSource == 0) &&
                             mSyncFullDuplex.load(std::memory_order_acquire) &&
                             (mInputStream != nullptr);

    if (useSyncPath) {
        if (mSyncDrainCallbacks > 0) {
            int32_t drainReads = 0;
            int32_t totalRead = 0;
            while (drainReads < 16) {
                const int32_t got = readSyncInputChunk(mInScratch, std::min(kMaxChunkFrames, numFrames));
                if (got <= 0) break;
                totalRead += got;
                ++drainReads;
            }
            if (totalRead > 0) {
                mInputCallbackCount.fetch_add(1, std::memory_order_relaxed);
            }
            --mSyncDrainCallbacks;
            std::memset(audioData, 0, static_cast<size_t>(numFrames) * static_cast<size_t>(bpf));
            return oboe::DataCallbackResult::Continue;
        }
        if (mSyncCushionCallbacks > 0) {
            --mSyncCushionCallbacks;
            std::memset(audioData, 0, static_cast<size_t>(numFrames) * static_cast<size_t>(bpf));
            return oboe::DataCallbackResult::Continue;
        }
    }

    int32_t offset = 0;
    DspTelemetrySnapshot lastMetrics{};
    while (offset < numFrames) {
        const int32_t chunk = std::min(kMaxChunkFrames, numFrames - offset);

        if (params.captureSource == 0) {
            if (useSyncPath) {
                if (offset == 0) {
                    auto availRes = mInputStream->getAvailableFrames();
                    const int32_t outBurst = std::max(16, oboeStream->getFramesPerBurst());
                    const int32_t maxAvail = std::max(outBurst * 4, numFrames * 2);
                    if (availRes && availRes.value() > maxAvail) {
                        int32_t excess = availRes.value() - outBurst;
                        int32_t guard = 0;
                        while (excess > 0 && guard < 8) {
                            const int32_t d = readSyncInputChunk(mInScratch, std::min(kMaxChunkFrames, excess));
                            if (d <= 0) break;
                            excess -= d;
                            ++guard;
                        }
                    }
                }
                const int32_t got = readSyncInputChunk(mInScratch, chunk);
                if (got > 0) {
                    mInputCallbackCount.fetch_add(1, std::memory_order_relaxed);
                }
                if (got < chunk) {
                    float tail = (got > 0) ? mInScratch[got - 1] : mSyncLastSample;
                    for (int32_t i = got; i < chunk; ++i) {
                        tail *= 0.96f;
                        mInScratch[i] = tail;
                    }
                }
                mSyncLastSample = mInScratch[chunk - 1];
            } else {
                mMicInputRing.popAdaptive(mInScratch, static_cast<uint32_t>(chunk));
            }
        } else if (params.captureSource == 1) {
            mRoomSim.fillBlock(mInScratch, chunk, sr);
        } else {
            if (params.zeroBacklogDrain) {
                const uint32_t maxKeep = static_cast<uint32_t>(std::max(512, sr / 12));
                mRemoteInputRing.trimToMax(maxKeep);
            }
            const uint32_t got = mRemoteInputRing.pop(mInScratch, static_cast<uint32_t>(chunk));
            if (static_cast<int32_t>(got) < chunk) {
                std::memset(mInScratch + got, 0, static_cast<size_t>(chunk - got) * sizeof(float));
            }
        }

        const float* farPtr = nullptr;
        float* txPtr = nullptr;
        if (params.voipActive) {
            const uint32_t maxVoipKeep = static_cast<uint32_t>(std::max(1024, sr / 8));
            mVoipFarEndRing.trimToMax(maxVoipKeep);
            const uint32_t gotFar = mVoipFarEndRing.pop(mVoipFarScratch, static_cast<uint32_t>(chunk));
            if (static_cast<int32_t>(gotFar) < chunk) {
                std::memset(mVoipFarScratch + gotFar, 0, static_cast<size_t>(chunk - gotFar) * sizeof(float));
            }
            farPtr = mVoipFarScratch;
            txPtr = mVoipTxScratch;
        }

        mDsp.processBlock(mInScratch, mMonoScratch, mStereoScratch, chunk, params, sr, lastMetrics, farPtr, txPtr);
        if (txPtr != nullptr) {
            mVoipNearEndTxRing.push(mVoipTxScratch, static_cast<uint32_t>(chunk));
        }
        std::memset(mChimeScratch, 0, static_cast<size_t>(chunk) * sizeof(float));
        mChime.mixInto(mChimeScratch, chunk, sr);
        for (int32_t i = 0; i < chunk; ++i) {
            const float c = mChimeScratch[i];
            mMonoScratch[i] = std::max(-1.0f, std::min(1.0f, mMonoScratch[i] + c));
            mStereoScratch[i * 2] = std::max(-1.0f, std::min(1.0f, mStereoScratch[i * 2] + c));
            mStereoScratch[i * 2 + 1] = std::max(-1.0f, std::min(1.0f, mStereoScratch[i * 2 + 1] + c));
        }
        writeOutputStereoInterleaved(audioData, mOutputFormat, offset, mStereoScratch, chunk);

        mOutputVisRing.push(mMonoScratch, static_cast<uint32_t>(chunk));
        offset += chunk;
    }

    if (!mLockMinimumBuffer.load(std::memory_order_relaxed) && mLatencyTuner) {
        mLatencyTuner->tune();
    }

    const int32_t q = mQuantumCounter.fetch_add(1, std::memory_order_relaxed);
    if ((q & 7) == 0) {
        mTelemetryInputDb.store(lastMetrics.inputDb, std::memory_order_relaxed);
        mTelemetryOutputDb.store(lastMetrics.outputDb, std::memory_order_relaxed);
        mTelemetryGateAttenDb.store(lastMetrics.gateAttenuationDb, std::memory_order_relaxed);
        mTelemetryNoiseFloorDb.store(lastMetrics.noiseFloorDb, std::memory_order_relaxed);
        mTelemetryAncLockDb.store(lastMetrics.ancLockDb, std::memory_order_relaxed);
        mTelemetryCompRedDb.store(lastMetrics.compGainReductionDb, std::memory_order_relaxed);
        mTelemetryAecErleDb.store(lastMetrics.aecErleDb, std::memory_order_relaxed);
        mTelemetryAecDoubleTalk.store(lastMetrics.aecDoubleTalk, std::memory_order_relaxed);
        mTelemetryClipping.store(lastMetrics.isClipping, std::memory_order_relaxed);
        mTelemetryFeedbackClamped.store(lastMetrics.feedbackGuardClamped, std::memory_order_relaxed);
    }

    return oboe::DataCallbackResult::Continue;
}

void OboeAudioEngine::onErrorAfterClose(oboe::AudioStream* /*oboeStream*/, oboe::Result error) {
    LOGW("Oboe stream closed with error: %s", oboe::convertToText(error));
    mRunning.store(false, std::memory_order_release);
    if (error == oboe::Result::ErrorDisconnected) {
        mNeedsRestart.store(true, std::memory_order_release);
    }
}

EngineTelemetry OboeAudioEngine::readTelemetry() {
    EngineTelemetry t{};
    t.isRunning = mRunning.load(std::memory_order_acquire);
    t.needsRestart = mNeedsRestart.load(std::memory_order_acquire);
    t.inputDb = mTelemetryInputDb.load(std::memory_order_relaxed);
    t.outputDb = mTelemetryOutputDb.load(std::memory_order_relaxed);
    t.gateAttenuationDb = mTelemetryGateAttenDb.load(std::memory_order_relaxed);
    t.noiseFloorDb = mTelemetryNoiseFloorDb.load(std::memory_order_relaxed);
    t.ancLockDb = mTelemetryAncLockDb.load(std::memory_order_relaxed);
    t.compGainReductionDb = mTelemetryCompRedDb.load(std::memory_order_relaxed);
    t.aecErleDb = mTelemetryAecErleDb.load(std::memory_order_relaxed);
    t.aecDoubleTalk = mTelemetryAecDoubleTalk.load(std::memory_order_relaxed);
    t.isClipping = mTelemetryClipping.load(std::memory_order_relaxed);
    t.feedbackGuardClamped = mTelemetryFeedbackClamped.load(std::memory_order_relaxed);
    t.inputBurstFrames = mInputBurstFrames.load(std::memory_order_relaxed);
    t.inputCallbacks = mInputCallbackCount.load(std::memory_order_relaxed);

    std::lock_guard<std::mutex> lock(mStreamMutex);
    if (mOutputStream) {
        t.sampleRate = mOutputStream->getSampleRate();
        t.framesPerBurst = mOutputStream->getFramesPerBurst();
        t.bufferSizeInFrames = mOutputStream->getBufferSizeInFrames();
        auto xruns = mOutputStream->getXRunCount();
        t.xRunCount = xruns ? xruns.value() : 0;
        t.audioApi = (mOutputStream->getAudioApi() == oboe::AudioApi::AAudio) ? 2 : 1;
        t.sharingMode = (mOutputStream->getSharingMode() == oboe::SharingMode::Exclusive) ? 0 : 1;
        t.isMMapUsed = oboe::OboeExtensions::isMMapUsed(mOutputStream.get());
        t.outputFormat = formatToCode(mOutputStream->getFormat());
        t.isSyncFullDuplex = mSyncFullDuplex.load(std::memory_order_relaxed);
        t.adpfRequested = mOutputStream->isPerformanceHintEnabled();
        t.unprocessedMicUsed = mUnprocessedMicUsed.load(std::memory_order_relaxed);

        auto outLat = mOutputStream->calculateLatencyMillis();
        double totalHw = (outLat && outLat.value() > 0.0) ? outLat.value() : -1.0;
        if (mInputStream && totalHw > 0.0) {
            auto inLat = mInputStream->calculateLatencyMillis();
            if (inLat && inLat.value() > 0.0) {
                totalHw += inLat.value();
            }
        }
        t.measuredHwLatencyMs = static_cast<float>(totalHw);
    }
    return t;
}

} // namespace tabletalk
