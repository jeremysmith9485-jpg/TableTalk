#pragma once

#include "TableTalkDsp.h"
#include <oboe/Oboe.h>
#include <atomic>
#include <memory>
#include <mutex>

namespace tabletalk {

struct EngineTelemetry {
    bool isRunning = false;
    bool needsRestart = false;
    float inputDb = -85.0f;
    float outputDb = -85.0f;
    float gateAttenuationDb = 0.0f;
    float noiseFloorDb = -62.0f;
    float ancLockDb = 0.0f;
    float compGainReductionDb = 0.0f;
    float aecErleDb = 0.0f;
    bool aecDoubleTalk = false;
    bool isClipping = false;
    bool feedbackGuardClamped = false;
    int32_t sampleRate = 48000;
    int32_t framesPerBurst = 96;
    int32_t inputBurstFrames = 96;
    int32_t bufferSizeInFrames = 96;
    int32_t xRunCount = 0;
    int32_t inputCallbacks = 0;
    float measuredHwLatencyMs = -1.0f;
    int32_t audioApi = 0;      // 0=Unspecified, 1=OpenSLES, 2=AAudio
    int32_t sharingMode = 0;   // 0=Exclusive, 1=Shared
    bool isMMapUsed = false;
    int32_t outputFormat = 0;  // 1=I16, 2=Float, 3=I32
    bool isSyncFullDuplex = false;
    bool adpfRequested = false;
    bool unprocessedMicUsed = false;
};

/**
 * Dual-callback full-duplex Oboe audio engine.
 * - 3-tier stream open fallback ladder ensures audio never fails silently on Amazon Alexa Tablet 8 (MT8189 / Android 16) and Google Pixel 8a.
 * - Live setBufferConfig() resizes output burst without stopping streams.
 * - Zero locks and zero heap allocations in audio callbacks.
 */
class OboeAudioEngine : public oboe::AudioStreamDataCallback, public oboe::AudioStreamErrorCallback {
public:
    static constexpr int32_t kMaxChunkFrames = 1024;

    OboeAudioEngine();
    ~OboeAudioEngine() override;

    bool start(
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
    );

    void stop();
    void updateParams(const DspParams& params);
    void setBufferConfig(int32_t bufferProfile, int32_t manualBufferFrames, bool lockMinimumBuffer);
    void triggerTestChime();
    void pushRemoteAudio(const float* samples, int32_t count);
    void pushVoipFarEndBlock(const float* samples, int32_t count);
    int32_t popVoipNearEndTx(float* dst, int32_t maxCount);
    int32_t drainOutputMono(float* dst, int32_t maxCount);
    EngineTelemetry readTelemetry();

    oboe::DataCallbackResult onAudioReady(
        oboe::AudioStream* oboeStream,
        void* audioData,
        int32_t numFrames
    ) override;

    void onErrorAfterClose(oboe::AudioStream* oboeStream, oboe::Result error) override;

private:
    class MicInputCallback : public oboe::AudioStreamDataCallback {
    public:
        explicit MicInputCallback(OboeAudioEngine* parent) : mParent(parent) {}
        oboe::DataCallbackResult onAudioReady(
            oboe::AudioStream* oboeStream,
            void* audioData,
            int32_t numFrames
        ) override;
    private:
        OboeAudioEngine* mParent;
    };

    bool openOutputStreamLocked(
        int32_t sampleRateOverride,
        bool bypassSpatializer,
        bool useVoiceCommUsage,
        bool isUsbOutput,
        bool isKaraoke,
        bool isVoipActive,
        int32_t preferredOutDeviceId
    );
    bool openInputStreamLocked(
        int32_t targetSampleRate,
        int32_t outputBufferCapacity,
        int32_t micCaptureProfile,
        bool preferUnprocessedMic,
        bool useCallbackMode,
        bool isVoipActive,
        int32_t preferredMicDeviceId
    );
    int32_t applyBufferSizeLocked(int32_t bufferProfile, int32_t manualBufferFrames);
    void closeStreamsLocked();
    DspParams loadParamsLockFree() const;
    int32_t readSyncInputChunk(float* dstMono, int32_t chunkFrames);
    static bool isSupportedPcmFormat(oboe::AudioFormat fmt);
    static int32_t formatToCode(oboe::AudioFormat fmt);
    static void writeOutputStereoInterleaved(
        void* audioData,
        oboe::AudioFormat fmt,
        int32_t frameOffset,
        const float* stereoInterleavedSrc,
        int32_t frames
    );

    std::mutex mStreamMutex;
    std::shared_ptr<oboe::AudioStream> mInputStream;
    std::shared_ptr<oboe::AudioStream> mOutputStream;
    std::unique_ptr<MicInputCallback> mMicCallback;
    std::unique_ptr<oboe::LatencyTuner> mLatencyTuner;

    // Seqlock parameter slots (written on control thread, read lock-free in callbacks)
    std::atomic<uint32_t> mParamSeq{0};
    DspParams mSharedParams{};

    // Atomic configuration & status flags
    std::atomic<bool> mRunning{false};
    std::atomic<bool> mNeedsRestart{false};
    std::atomic<bool> mLockMinimumBuffer{false};
    std::atomic<bool> mScoMode{false};
    std::atomic<bool> mIsBluetoothOutput{false};
    std::atomic<bool> mUsbMode{false};
    std::atomic<bool> mSyncFullDuplex{false};
    std::atomic<bool> mUnprocessedMicUsed{false};
    std::atomic<int32_t> mInputBurstFrames{96};
    std::atomic<int32_t> mLastXRunCount{0};
    std::atomic<int32_t> mQuantumCounter{0};
    std::atomic<int32_t> mInputCallbackCount{0};
    oboe::AudioFormat mOutputFormat = oboe::AudioFormat::Float;
    oboe::AudioFormat mInputFormat = oboe::AudioFormat::Float;

    // Output-callback-only state for synchronous FullDuplexStream-style read path
    int32_t mSyncDrainCallbacks = 0;
    int32_t mSyncCushionCallbacks = 0;
    float mSyncLastSample = 0.0f;

    // Atomic telemetry snapshots written periodically from output callback
    std::atomic<float> mTelemetryInputDb{-85.0f};
    std::atomic<float> mTelemetryOutputDb{-85.0f};
    std::atomic<float> mTelemetryGateAttenDb{0.0f};
    std::atomic<float> mTelemetryNoiseFloorDb{-62.0f};
    std::atomic<float> mTelemetryAncLockDb{0.0f};
    std::atomic<float> mTelemetryCompRedDb{0.0f};
    std::atomic<float> mTelemetryAecErleDb{0.0f};
    std::atomic<bool> mTelemetryAecDoubleTalk{false};
    std::atomic<bool> mTelemetryClipping{false};
    std::atomic<bool> mTelemetryFeedbackClamped{false};

    // Output-callback-only DSP & pre-allocated scratch buffers
    TableTalkDsp mDsp;
    RoomSimSynth mRoomSim;
    ChimeSynth mChime;
    float mInScratch[kMaxChunkFrames]{};
    float mVoipFarScratch[kMaxChunkFrames]{};
    float mVoipTxScratch[kMaxChunkFrames]{};
    float mMonoScratch[kMaxChunkFrames]{};
    float mStereoScratch[kMaxChunkFrames * 2]{};
    float mChimeScratch[kMaxChunkFrames]{};
    int16_t mSyncInI16Scratch[kMaxChunkFrames]{};
    int32_t mSyncInI32Scratch[kMaxChunkFrames]{};

    // Input-callback-only format conversion scratch buffer
    float mMicConvScratch[kMaxChunkFrames]{};

    // Lock-free rings between callbacks and network/UI threads
    AdaptiveAudioRing<16384> mMicInputRing;
    LockFreeFloatRing<16384> mRemoteInputRing;
    LockFreeFloatRing<16384> mVoipFarEndRing;
    LockFreeFloatRing<16384> mVoipNearEndTxRing;
    LockFreeFloatRing<16384> mOutputVisRing;
};

} // namespace tabletalk
