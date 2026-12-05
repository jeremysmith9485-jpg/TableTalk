#pragma once

#include "TableTalkDsp.h"
#include <AudioToolbox/AudioToolbox.h>
#include <CoreAudio/CoreAudio.h>
#include <atomic>
#include <cstdint>
#include <string>
#include <sys/types.h>
#include <vector>

namespace tabletalk::mac {

struct MacAudioDeviceInfo {
    AudioDeviceID deviceId = 0;
    std::string name;
    bool isInput = true;
};

struct MacEngineConfig {
    AudioDeviceID inputDeviceId = 0;   // 0 = kAudioHardwarePropertyDefaultInputDevice
    AudioDeviceID outputDeviceId = 0;  // 0 = kAudioHardwarePropertyDefaultOutputDevice
    int32_t sampleRateOverride = 0;
    int32_t bufferProfile = 0;
    bool hogMode = false;
    DspParams initialParams{};
};

struct MacTelemetry {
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
    int32_t bufferFrames = 64;
    float ioBufferMs = 1.33f;
    float inputLatencyMs = 0.0f;
    float outputLatencyMs = 0.0f;
    int32_t xRunCount = 0;

    bool isWiredOrUsb = true;
    bool isBluetooth = false;
    bool builtInMicLocked = false;
    std::string inputDeviceLabel = "Mac Default Input";
    std::string outputDeviceLabel = "Mac Default Output";
};

/**
 * Native macOS CoreAudio AUHAL (kAudioUnitSubType_HALOutput) full-duplex engine.
 * Features independent input/output device AUHALs bridged by AdaptiveAudioRing,
 * kAudioDevicePropertyLatency/SafetyOffset ANC sync, optional HogMode, os_workgroup_t +
 * Mach THREAD_TIME_CONSTRAINT_POLICY, and Accelerate vDSP metering.
 */
class MacCoreAudioEngine {
public:
    static constexpr uint32_t kMaxFrames = 4096;

    MacCoreAudioEngine() = default;
    ~MacCoreAudioEngine();

    std::vector<MacAudioDeviceInfo> enumerateDevices(bool isInput) const;

    bool start(const MacEngineConfig& config);
    void stop();
    bool isRunning() const { return mRunning.load(std::memory_order_acquire); }

    void updateParams(const DspParams& params);
    void triggerChime();
    uint32_t pushRemoteSamples(const float* samples, uint32_t count);
    uint32_t drainOutputMono(float* dst, uint32_t maxCount);
    uint32_t pushVoipFarEndSamples(const float* samples, uint32_t count);
    uint32_t popVoipNearEndTx(float* dst, uint32_t maxCount);
    MacTelemetry readTelemetry() const;

private:
    static OSStatus inputCallback(
        void* inRefCon,
        AudioUnitRenderActionFlags* ioActionFlags,
        const AudioTimeStamp* inTimeStamp,
        UInt32 inBusNumber,
        UInt32 inNumberFrames,
        AudioBufferList* ioData
    );
    static OSStatus outputCallback(
        void* inRefCon,
        AudioUnitRenderActionFlags* ioActionFlags,
        const AudioTimeStamp* inTimeStamp,
        UInt32 inBusNumber,
        UInt32 inNumberFrames,
        AudioBufferList* ioData
    );

    void handleInput(
        AudioUnitRenderActionFlags* ioActionFlags,
        const AudioTimeStamp* inTimeStamp,
        UInt32 inBusNumber,
        UInt32 inNumberFrames
    );
    void handleOutput(UInt32 inNumberFrames, AudioBufferList* ioData);

    void updateParamsLockFree(const DspParams& params);
    DspParams loadParamsLockFree() const;

    AudioComponentInstance mInputUnit = nullptr;
    AudioComponentInstance mOutputUnit = nullptr;
    AudioDeviceID mActiveInDev = 0;
    AudioDeviceID mActiveOutDev = 0;
    pid_t mHogPidAcquired = -1;

    std::atomic<bool> mRunning{false};
    std::atomic<uint32_t> mParamSeq{0};
    DspParams mSharedParams{};

    TableTalkDsp mDsp;
    RoomSimSynth mRoomSim;
    ChimeSynth mChime;
    AdaptiveAudioRing<65536> mCaptureRing;
    LockFreeFloatRing<16384> mRemoteRing;
    LockFreeFloatRing<16384> mVisRing;
    LockFreeFloatRing<16384> mVoipFarEndRing;
    LockFreeFloatRing<16384> mVoipTxRing;

    float mInScratch[kMaxFrames]{};
    float mCapMonoScratch[kMaxFrames]{};
    float mMonoScratch[kMaxFrames]{};
    float mChimeScratch[kMaxFrames]{};
    float mStereoScratch[kMaxFrames * 2]{};
    float mVoipFarScratch[kMaxFrames]{};
    float mVoipTxScratch[kMaxFrames]{};

    std::atomic<float> mInputDb{-85.0f};
    std::atomic<float> mOutputDb{-85.0f};
    std::atomic<float> mGateAttenDb{0.0f};
    std::atomic<float> mNoiseFloorDb{-62.0f};
    std::atomic<float> mAncLockDb{0.0f};
    std::atomic<float> mCompRedDb{0.0f};
    std::atomic<float> mAecErleDb{0.0f};
    std::atomic<bool> mAecDoubleTalk{false};
    std::atomic<bool> mClipping{false};
    std::atomic<bool> mGuardClamped{false};
    std::atomic<int32_t> mSampleRate{48000};
    std::atomic<int32_t> mBufferFrames{64};
    std::atomic<float> mIoBufferMs{1.33f};
    std::atomic<float> mInLatencyMs{0.0f};
    std::atomic<float> mOutLatencyMs{0.0f};
    std::atomic<int32_t> mXRuns{0};

    bool mRtPolicyApplied = false;
    bool mSameDevice = false;
    bool mIsBluetoothOut = false;
    std::string mInLabel = "Mac Input";
    std::string mOutLabel = "Mac Output";
};

} // namespace tabletalk::mac
