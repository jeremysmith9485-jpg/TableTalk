#pragma once

#include "../DesktopAudioDriver.h"

#ifdef _WIN32

#include <atomic>
#include <mutex>
#include <thread>

namespace tabletalk::desktop {

/**
 * Windows full-duplex native audio engine:
 * - WASAPI Shared Low-Latency Raw (IAudioClient3 + AUDCLNT_STREAMOPTIONS_RAW)
 * - WASAPI Exclusive Event-Driven (AUDCLNT_SHAREMODE_EXCLUSIVE + 3 ms aligned period)
 * - Dynamic COM ASIO host scanning HKLM\SOFTWARE\ASIO (zero proprietary SDK dependency)
 * - MMCSS "Pro Audio" + Windows 11 EcoQoS P-core pinning + SSE/AVX2 FTZ
 */
class WasapiAsioDriver final : public DesktopAudioDriver {
public:
    WasapiAsioDriver() = default;
    ~WasapiAsioDriver() override;

    std::vector<AudioEndpointInfo> enumerateEndpoints() override;
    bool start(
        DriverBackend backend,
        const std::string& inputEndpointId,
        const std::string& outputEndpointId,
        bool virtualMicEnabled,
        const DspParams& initialParams
    ) override;
    void stop() override;
    void updateParams(const DspParams& params) override;
    void triggerTestChime() override;
    void pushRemoteSamples(const float* samples, int32_t count) override;
    void clearRemoteBuffer() override;
    int32_t popBroadcastMono(float* dst, int32_t maxCount) override;
    void pushVoipFarEndBlock(const float* samples, int32_t count) override;
    int32_t popVoipNearEndTx(float* dst, int32_t maxCount) override;
    DesktopTelemetry readTelemetry() override;

private:
    void audioWorkerMain(
        DriverBackend requestedBackend,
        std::string inputId,
        std::string outputId
    );
    bool runWasapiDuplex(
        bool exclusivePreferred,
        const std::string& inputId,
        const std::string& outputId
    );
    bool tryRunAsio(const std::string& asioDeviceId);
    void processDspBlock(
        const float* captureMono,
        float* stereoOut,
        int32_t frames,
        int32_t sampleRate
    );

    std::mutex mParamMutex;
    DspParams mParams{};

    std::mutex mMetaMutex;
    std::string mBackendLabel = "WASAPI Idle";
    std::string mInputLabel = "Default Microphone";
    std::string mOutputLabel = "Default Headphones";

    std::atomic<bool> mRunning{false};
    std::atomic<bool> mStopRequested{false};
    std::atomic<int32_t> mSampleRate{48000};
    std::atomic<int32_t> mBufferFrames{128};
    std::atomic<int32_t> mHardwareBurstFrames{128};
    std::atomic<float> mMeasuredHwLatencyMs{0.0f};
    std::atomic<uint32_t> mUnderruns{0};
    std::atomic<int32_t> mBufferProfile{0};
    std::atomic<int32_t> mManualBufferFrames{0};
    std::atomic<bool> mLockMinimumBuffer{false};
    std::atomic<bool> mZeroBacklogDrain{true};

    std::atomic<float> mSnapInputDb{-85.0f};
    std::atomic<float> mSnapOutputDb{-85.0f};
    std::atomic<float> mSnapGateAttenDb{0.0f};
    std::atomic<float> mSnapNoiseFloorDb{-62.0f};
    std::atomic<float> mSnapAncLockDb{0.0f};
    std::atomic<float> mSnapCompRedDb{0.0f};
    std::atomic<bool> mSnapClipping{false};
    std::atomic<bool> mSnapGuardClamped{false};
    std::atomic<float> mSnapAecErleDb{0.0f};
    std::atomic<bool> mSnapAecDoubleTalk{false};

    TableTalkDsp mDsp;
    RoomSimSynth mRoomSim;
    ChimeSynth mChime;
    AdaptiveAudioRing<65536> mCaptureRing;
    LockFreeFloatRing<16384> mRemoteRing;
    LockFreeFloatRing<16384> mBroadcastRing;
    LockFreeFloatRing<16384> mVoipFarEndRing;
    LockFreeFloatRing<16384> mVoipNearEndTxRing;

    std::vector<float> mMonoScratch;
    std::vector<float> mChimeScratch;
    std::vector<float> mStereoOutScratch;
    std::vector<float> mVoipFarScratch;
    std::vector<float> mVoipTxScratch;

    std::thread mWorker;
};

} // namespace tabletalk::desktop

#endif // _WIN32
