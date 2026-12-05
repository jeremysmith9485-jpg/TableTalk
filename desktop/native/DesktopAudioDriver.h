#pragma once

#include "TableTalkDsp.h"
#include <cstdint>
#include <memory>
#include <string>
#include <vector>

namespace tabletalk::desktop {

enum class DriverBackend : int32_t {
    Auto = 0,
    WasapiSharedRaw = 1,
    WasapiExclusive = 2,
    Asio = 3,
    PipeWireRt = 4,
    AlsaMmap = 5,
};

struct AudioEndpointInfo {
    std::string id;
    std::string name;
    bool isInput = true;
    bool isDefault = false;
};

struct DesktopTelemetry {
    DspTelemetrySnapshot dsp{};
    bool running = false;
    int32_t sampleRate = 48000;
    int32_t bufferFrames = 96;
    int32_t hardwareBurstFrames = 96;
    float measuredHwLatencyMs = 0.0f;
    uint32_t underrunCount = 0;
    std::string backendLabel;
    std::string inputLabel;
    std::string outputLabel;
};

class DesktopAudioDriver {
public:
    virtual ~DesktopAudioDriver() = default;

    virtual std::vector<AudioEndpointInfo> enumerateEndpoints() = 0;
    virtual bool start(
        DriverBackend backend,
        const std::string& inputEndpointId,
        const std::string& outputEndpointId,
        bool virtualMicEnabled,
        const DspParams& initialParams
    ) = 0;
    virtual void stop() = 0;
    virtual void updateParams(const DspParams& params) = 0;
    virtual void triggerTestChime() = 0;
    virtual void pushRemoteSamples(const float* samples, int32_t count) = 0;
    virtual void clearRemoteBuffer() = 0;
    virtual int32_t popBroadcastMono(float* dst, int32_t maxCount) = 0;
    virtual void pushVoipFarEndBlock(const float* samples, int32_t count) = 0;
    virtual int32_t popVoipNearEndTx(float* dst, int32_t maxCount) = 0;
    virtual DesktopTelemetry readTelemetry() = 0;
};

std::unique_ptr<DesktopAudioDriver> createPlatformAudioDriver();

} // namespace tabletalk::desktop
