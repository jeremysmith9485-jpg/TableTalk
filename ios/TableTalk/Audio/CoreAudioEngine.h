#pragma once

#include "TableTalkDsp.h"
#include <AudioToolbox/AudioToolbox.h>
#include <atomic>
#include <cstdint>

namespace tabletalk::ios {

struct EngineStartConfig {
    int32_t sampleRateOverride = 0;   // 0 = preferred 48 kHz / native hardware rate
    int32_t bufferProfile = 0;        // 0 = 128f, 1 = 256f, 2 = 512f
    int32_t manualBufferFrames = 0;   // 0 = automatic from bufferProfile
    int32_t btRouteProfile = 0;       // 0 = AUTO, 1 = LE_AUDIO, 2 = SCO_VOICE, 3 = A2DP
    int32_t micCaptureProfile = 0;    // 0 = TABLETOP_PURE (.measurement), 1 = VOICE_CALL_AEC (.voiceChat)
    bool lockBuiltInMic = true;       // Keep tabletop iPhone mic active even with USB-C/Lightning/BT headsets
    DspParams initialParams{};
};

struct EngineTelemetry {
    bool isRunning = false;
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
    int32_t bufferFrames = 128;
    float ioBufferMs = 2.67f;
    float inputLatencyMs = 0.0f;
    float outputLatencyMs = 0.0f;
    int32_t xRunCount = 0;

    bool isWiredOrUsb = false;
    bool isBluetooth = false;
    bool isBtSco = false;
    bool isSpeaker = false;
    bool builtInMicLocked = false;
};

/**
 * Real-time lock-free CoreAudio AURemoteIO full-duplex engine for iOS 16+.
 * Zero heap allocations, zero mutexes, and zero Objective-C/Swift calls inside renderCallback.
 */
class CoreAudioEngine {
public:
    static constexpr uint32_t kMaxFrames = 4096;

    CoreAudioEngine() = default;
    ~CoreAudioEngine();

    CoreAudioEngine(const CoreAudioEngine&) = delete;
    CoreAudioEngine& operator=(const CoreAudioEngine&) = delete;

    bool start(const EngineStartConfig& config);
    void stop();
    bool isRunning() const { return mRunning.load(std::memory_order_acquire); }

    void updateParams(const DspParams& params);
    void triggerChime();

    uint32_t pushRemoteSamples(const float* samples, uint32_t count);
    uint32_t drainOutputMono(float* dst, uint32_t maxCount);
    uint32_t pushVoipFarEndSamples(const float* samples, uint32_t count);
    uint32_t popVoipNearEndTx(float* dst, uint32_t maxCount);
    EngineTelemetry readTelemetry() const;

    void setSampleRateAndRouteInfo(
        int32_t sampleRate,
        int32_t bufferFrames,
        float ioBufferMs,
        float inputLatencyMs,
        float outputLatencyMs,
        bool isWiredOrUsb,
        bool isBluetooth,
        bool isBtSco,
        bool isSpeaker,
        bool builtInMicLocked
    );

private:
    static OSStatus renderCallback(
        void* inRefCon,
        AudioUnitRenderActionFlags* ioActionFlags,
        const AudioTimeStamp* inTimeStamp,
        UInt32 inBusNumber,
        UInt32 inNumberFrames,
        AudioBufferList* ioData
    );

    OSStatus handleRender(
        AudioUnitRenderActionFlags* ioActionFlags,
        const AudioTimeStamp* inTimeStamp,
        UInt32 inNumberFrames,
        AudioBufferList* ioData
    );

    DspParams loadParamsLockFree() const;

    AudioComponentInstance mAudioUnit = nullptr;
    std::atomic<bool> mRunning{false};
    std::atomic<int32_t> mConfiguredSampleRate{48000};
    std::atomic<int32_t> mConfiguredBufferFrames{128};

    // Seqlock-protected parameters passed from UI thread to real-time audio callback
    DspParams mStagingParams{};
    std::atomic<uint32_t> mParamSeq{0};

    // Real-time DSP & pre-allocated scratch buffers (never resized on audio thread)
    TableTalkDsp mDsp;
    RoomSimSynth mRoomSim;
    ChimeSynth mChime;
    float mInputScratch[kMaxFrames]{};
    float mMonoOutScratch[kMaxFrames]{};
    float mStereoOutScratch[kMaxFrames * 2]{};
    float mChimeScratch[kMaxFrames]{};
    float mVoipFarScratch[kMaxFrames]{};
    float mVoipTxScratch[kMaxFrames]{};

    // Lock-free SPSC rings for Shared Table remote ingress & UI visualizer egress
    LockFreeFloatRing<32768> mRemoteInputRing;
    LockFreeFloatRing<16384> mOutputVisRing;
    LockFreeFloatRing<16384> mVoipFarEndRing;
    LockFreeFloatRing<16384> mVoipTxRing;

    // Telemetry atomics updated by audio callback and session queries
    std::atomic<float> mInputDb{-85.0f};
    std::atomic<float> mOutputDb{-85.0f};
    std::atomic<float> mGateAttenDb{0.0f};
    std::atomic<float> mNoiseFloorDb{-62.0f};
    std::atomic<float> mAncLockDb{0.0f};
    std::atomic<float> mCompRedDb{0.0f};
    std::atomic<float> mAecErleDb{0.0f};
    std::atomic<bool> mAecDoubleTalk{false};
    std::atomic<bool> mIsClipping{false};
    std::atomic<bool> mFeedbackGuardClamped{false};
    std::atomic<int32_t> mXRunCount{0};

    std::atomic<float> mIoBufferMs{2.67f};
    std::atomic<float> mInputLatencyMs{0.0f};
    std::atomic<float> mOutputLatencyMs{0.0f};
    std::atomic<bool> mIsWiredOrUsb{false};
    std::atomic<bool> mIsBluetooth{false};
    std::atomic<bool> mIsBtSco{false};
    std::atomic<bool> mIsSpeaker{false};
    std::atomic<bool> mBuiltInMicLocked{false};
};

} // namespace tabletalk::ios
