#pragma once

#include "../DesktopAudioDriver.h"

#if defined(__linux__)

#include <atomic>
#include <mutex>
#include <thread>

namespace tabletalk::desktop {

/**
 * Linux full-duplex low-latency audio engine:
 * - PipeWire real-time stream (PW_KEY_NODE_LATENCY = "64/48000", PW_STREAM_FLAG_RT_PROCESS)
 * - Optional PipeWire virtual source ("TableTalk Denoised Mic") for Zoom/Discord/OBS/Meet
 * - ALSA mmap direct hardware fallback (SND_PCM_ACCESS_MMAP_INTERLEAVED)
 * - mlockall + SCHED_FIFO / rtkit D-Bus fallback + /dev/cpu_dma_latency=0 + SIMD FTZ
 */
class PipeWireAlsaDriver final : public DesktopAudioDriver {
public:
    PipeWireAlsaDriver() = default;
    ~PipeWireAlsaDriver() override;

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

    // Public for PipeWire C callbacks
    void onPipeWireCapture(const float* monoSamples, int32_t frames, int32_t sampleRate);
    void onPipeWireRender(float* stereoOut, int32_t frames, int32_t sampleRate);
    int32_t popVirtualMicMono(float* dst, int32_t frames);

private:
    void workerMain(
        DriverBackend backend,
        std::string inputId,
        std::string outputId,
        bool virtualMicEnabled
    );
    bool runPipeWireLoop(bool virtualMicEnabled);
    bool runAlsaMmapLoop(const std::string& inputId, const std::string& outputId);
    void processDspBlock(const float* captureMono, float* stereoOut, int32_t frames, int32_t sampleRate);

    std::mutex mParamMutex;
    DspParams mParams{};

    std::mutex mMetaMutex;
    std::string mBackendLabel = "PipeWire / ALSA Idle";
    std::string mInputLabel = "Default Mic";
    std::string mOutputLabel = "Default Headphones";

    std::atomic<bool> mRunning{false};
    std::atomic<bool> mStopRequested{false};
    std::atomic<int32_t> mSampleRate{48000};
    std::atomic<int32_t> mBufferFrames{64};
    std::atomic<int32_t> mHardwareBurstFrames{64};
    std::atomic<float> mMeasuredHwLatencyMs{2.67f};
    std::atomic<uint32_t> mUnderruns{0};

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
    LockFreeFloatRing<16384> mVirtualMicRing;
    LockFreeFloatRing<16384> mVoipFarEndRing;
    LockFreeFloatRing<16384> mVoipNearEndTxRing;

    std::vector<float> mMonoScratch;
    std::vector<float> mChimeScratch;
    std::vector<float> mStereoOutScratch;
    std::vector<float> mAdaptiveCapScratch;
    std::vector<float> mVoipFarScratch;
    std::vector<float> mVoipTxScratch;

    void* mPwMainLoop = nullptr;
    std::thread mWorker;
};

} // namespace tabletalk::desktop

#endif // __linux__
