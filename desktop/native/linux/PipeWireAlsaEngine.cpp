#if defined(__linux__)

#include "PipeWireAlsaEngine.h"
#include "TableTalkSimd.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <fcntl.h>
#include <pthread.h>
#include <sched.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#include <unistd.h>

#if defined(TABLETALK_HAVE_PIPEWIRE)
#include <pipewire/pipewire.h>
#include <spa/param/audio/format-utils.h>
#endif

#if defined(TABLETALK_HAVE_ALSA)
#include <alsa/asoundlib.h>
#endif

#if defined(TABLETALK_HAVE_DBUS)
#include <dbus/dbus.h>
#endif

namespace tabletalk::desktop {

namespace {

int openCpuDmaLatencyZero() {
    int fd = ::open("/dev/cpu_dma_latency", O_WRONLY | O_CLOEXEC);
    if (fd >= 0) {
        int32_t zero = 0;
        ssize_t written = ::write(fd, &zero, sizeof(zero));
        (void)written;
    }
    return fd;
}

void elevateRealtimeLinuxThread() {
    ::mlockall(MCL_CURRENT | MCL_FUTURE);
    tabletalk::simd::enableFlushToZero();

    struct sched_param sp{};
    sp.sched_priority = 70;
    if (::pthread_setschedparam(::pthread_self(), SCHED_FIFO, &sp) == 0) {
        return;
    }

#if defined(TABLETALK_HAVE_DBUS)
    DBusError err;
    dbus_error_init(&err);
    DBusConnection* bus = dbus_bus_get(DBUS_BUS_SYSTEM, &err);
    if (bus) {
        DBusMessage* msg = dbus_message_new_method_call(
            "org.freedesktop.RealtimeKit1",
            "/org/freedesktop/RealtimeKit1",
            "org.freedesktop.RealtimeKit1",
            "MakeThreadRealtime"
        );
        if (msg) {
            uint64_t tid = static_cast<uint64_t>(::syscall(SYS_gettid));
            uint32_t prio = 20;
            dbus_message_append_args(
                msg,
                DBUS_TYPE_UINT64, &tid,
                DBUS_TYPE_UINT32, &prio,
                DBUS_TYPE_INVALID
            );
            DBusMessage* reply = dbus_connection_send_with_reply_and_block(bus, msg, 150, &err);
            if (reply) dbus_message_unref(reply);
            dbus_message_unref(msg);
        }
        dbus_connection_unref(bus);
    }
    if (dbus_error_is_set(&err)) dbus_error_free(&err);
#endif
}

} // namespace

PipeWireAlsaDriver::~PipeWireAlsaDriver() {
    stop();
}

std::vector<AudioEndpointInfo> PipeWireAlsaDriver::enumerateEndpoints() {
    std::vector<AudioEndpointInfo> out;
#if defined(TABLETALK_HAVE_ALSA)
    void** hints = nullptr;
    if (snd_device_name_hint(-1, "pcm", &hints) == 0 && hints) {
        for (void** n = hints; *n != nullptr; ++n) {
            char* name = snd_device_name_get_hint(*n, "NAME");
            char* desc = snd_device_name_get_hint(*n, "DESC");
            char* ioid = snd_device_name_get_hint(*n, "IOID");
            if (name) {
                std::string nm(name);
                if (nm != "null" && (nm.rfind("hw:", 0) == 0 || nm.rfind("plughw:", 0) == 0 || nm == "default")) {
                    std::string label = desc ? std::string(desc) : nm;
                    std::replace(label.begin(), label.end(), '\n', ' ');
                    bool allowIn = !ioid || std::string(ioid) == "Input";
                    bool allowOut = !ioid || std::string(ioid) == "Output";
                    if (allowIn) out.push_back(AudioEndpointInfo{nm, label, true, nm == "default"});
                    if (allowOut) out.push_back(AudioEndpointInfo{nm, label, false, nm == "default"});
                }
            }
            if (name) free(name);
            if (desc) free(desc);
            if (ioid) free(ioid);
        }
        snd_device_name_free_hint(hints);
    }
#endif
    return out;
}

bool PipeWireAlsaDriver::start(
    DriverBackend backend,
    const std::string& inputEndpointId,
    const std::string& outputEndpointId,
    bool virtualMicEnabled,
    const DspParams& initialParams
) {
    stop();
    {
        std::lock_guard<std::mutex> lock(mParamMutex);
        mParams = initialParams;
    }
    mDsp.reset();
    mCaptureRing.reset(128u);
    mRemoteRing.clear();
    mBroadcastRing.clear();
    mVirtualMicRing.clear();
    mVoipFarEndRing.clear();
    mVoipNearEndTxRing.clear();
    mSnapAecErleDb.store(0.0f, std::memory_order_relaxed);
    mSnapAecDoubleTalk.store(false, std::memory_order_relaxed);
    mUnderruns.store(0, std::memory_order_relaxed);
    mStopRequested.store(false, std::memory_order_release);
    mRunning.store(true, std::memory_order_release);

    mWorker = std::thread(
        &PipeWireAlsaDriver::workerMain,
        this,
        backend,
        inputEndpointId,
        outputEndpointId,
        virtualMicEnabled
    );
    return true;
}

void PipeWireAlsaDriver::stop() {
    mStopRequested.store(true, std::memory_order_release);
#if defined(TABLETALK_HAVE_PIPEWIRE)
    if (mPwMainLoop) {
        pw_main_loop_quit(static_cast<struct pw_main_loop*>(mPwMainLoop));
    }
#endif
    if (mWorker.joinable()) {
        mWorker.join();
    }
    mRunning.store(false, std::memory_order_release);
}

void PipeWireAlsaDriver::updateParams(const DspParams& params) {
    std::lock_guard<std::mutex> lock(mParamMutex);
    mParams = params;
}

void PipeWireAlsaDriver::triggerTestChime() {
    mChime.trigger();
}

void PipeWireAlsaDriver::pushRemoteSamples(const float* samples, int32_t count) {
    if (samples && count > 0) {
        mRemoteRing.push(samples, static_cast<uint32_t>(count));
    }
}

void PipeWireAlsaDriver::clearRemoteBuffer() {
    mRemoteRing.clear();
}

int32_t PipeWireAlsaDriver::popBroadcastMono(float* dst, int32_t maxCount) {
    if (!dst || maxCount <= 0) return 0;
    return static_cast<int32_t>(mBroadcastRing.pop(dst, static_cast<uint32_t>(maxCount)));
}

void PipeWireAlsaDriver::pushVoipFarEndBlock(const float* samples, int32_t count) {
    if (samples && count > 0) {
        mVoipFarEndRing.push(samples, static_cast<uint32_t>(count));
    }
}

int32_t PipeWireAlsaDriver::popVoipNearEndTx(float* dst, int32_t maxCount) {
    if (!dst || maxCount <= 0) return 0;
    return static_cast<int32_t>(mVoipNearEndTxRing.pop(dst, static_cast<uint32_t>(maxCount)));
}

int32_t PipeWireAlsaDriver::popVirtualMicMono(float* dst, int32_t frames) {
    if (!dst || frames <= 0) return 0;
    uint32_t popped = mVirtualMicRing.pop(dst, static_cast<uint32_t>(frames));
    for (int32_t i = static_cast<int32_t>(popped); i < frames; ++i) dst[i] = 0.0f;
    return frames;
}

DesktopTelemetry PipeWireAlsaDriver::readTelemetry() {
    DesktopTelemetry t;
    t.running = mRunning.load(std::memory_order_acquire);
    t.sampleRate = mSampleRate.load(std::memory_order_acquire);
    t.bufferFrames = mBufferFrames.load(std::memory_order_acquire);
    t.hardwareBurstFrames = mHardwareBurstFrames.load(std::memory_order_acquire);
    t.measuredHwLatencyMs = mMeasuredHwLatencyMs.load(std::memory_order_acquire);
    t.underrunCount = mUnderruns.load(std::memory_order_acquire);
    t.dsp.inputDb = mSnapInputDb.load(std::memory_order_relaxed);
    t.dsp.outputDb = mSnapOutputDb.load(std::memory_order_relaxed);
    t.dsp.gateAttenuationDb = mSnapGateAttenDb.load(std::memory_order_relaxed);
    t.dsp.noiseFloorDb = mSnapNoiseFloorDb.load(std::memory_order_relaxed);
    t.dsp.ancLockDb = mSnapAncLockDb.load(std::memory_order_relaxed);
    t.dsp.compGainReductionDb = mSnapCompRedDb.load(std::memory_order_relaxed);
    t.dsp.isClipping = mSnapClipping.load(std::memory_order_relaxed);
    t.dsp.feedbackGuardClamped = mSnapGuardClamped.load(std::memory_order_relaxed);
    t.dsp.aecErleDb = mSnapAecErleDb.load(std::memory_order_relaxed);
    t.dsp.aecDoubleTalk = mSnapAecDoubleTalk.load(std::memory_order_relaxed);

    std::lock_guard<std::mutex> lock(mMetaMutex);
    t.backendLabel = mBackendLabel;
    t.inputLabel = mInputLabel;
    t.outputLabel = mOutputLabel;
    return t;
}

void PipeWireAlsaDriver::processDspBlock(
    const float* captureMono,
    float* stereoOut,
    int32_t frames,
    int32_t sampleRate
) {
    DspParams p;
    {
        std::lock_guard<std::mutex> lock(mParamMutex);
        p = mParams;
    }

    if (static_cast<int32_t>(mMonoScratch.size()) < frames) {
        mMonoScratch.resize(static_cast<size_t>(frames));
        mChimeScratch.resize(static_cast<size_t>(frames));
    }
    if (p.voipActive && static_cast<int32_t>(mVoipFarScratch.size()) < frames) {
        mVoipFarScratch.resize(static_cast<size_t>(frames));
        mVoipTxScratch.resize(static_cast<size_t>(frames));
    }

    if (p.captureSource == 1) {
        mRoomSim.fillBlock(mMonoScratch.data(), frames, sampleRate);
    } else if (p.captureSource == 2) {
        uint32_t popped = mRemoteRing.pop(mMonoScratch.data(), static_cast<uint32_t>(frames));
        for (int32_t i = static_cast<int32_t>(popped); i < frames; ++i) mMonoScratch[i] = 0.0f;
    } else {
        std::memcpy(mMonoScratch.data(), captureMono, static_cast<size_t>(frames) * sizeof(float));
    }

    const float* voipFarPtr = nullptr;
    float* voipTxPtr = nullptr;
    if (p.voipActive) {
        uint32_t poppedFar = mVoipFarEndRing.pop(mVoipFarScratch.data(), static_cast<uint32_t>(frames));
        for (int32_t i = static_cast<int32_t>(poppedFar); i < frames; ++i) {
            mVoipFarScratch[static_cast<size_t>(i)] = 0.0f;
        }
        voipFarPtr = mVoipFarScratch.data();
        voipTxPtr = mVoipTxScratch.data();
    }

    std::fill(mChimeScratch.begin(), mChimeScratch.begin() + frames, 0.0f);
    mChime.mixInto(mChimeScratch.data(), frames, sampleRate);

    DspTelemetrySnapshot snap{};
    mDsp.processBlock(
        mMonoScratch.data(),
        mMonoScratch.data(),
        stereoOut,
        frames,
        p,
        sampleRate,
        snap,
        voipFarPtr,
        voipTxPtr
    );

    if (voipTxPtr != nullptr) {
        mVoipNearEndTxRing.push(voipTxPtr, static_cast<uint32_t>(frames));
    }
    mVirtualMicRing.push(mMonoScratch.data(), static_cast<uint32_t>(frames));
    mBroadcastRing.push(mMonoScratch.data(), static_cast<uint32_t>(frames));

    for (int32_t i = 0; i < frames; ++i) {
        stereoOut[i * 2] = std::max(-0.98f, std::min(0.98f, stereoOut[i * 2] + mChimeScratch[i]));
        stereoOut[i * 2 + 1] = std::max(-0.98f, std::min(0.98f, stereoOut[i * 2 + 1] + mChimeScratch[i]));
    }

    mSnapInputDb.store(snap.inputDb, std::memory_order_relaxed);
    mSnapOutputDb.store(snap.outputDb, std::memory_order_relaxed);
    mSnapGateAttenDb.store(snap.gateAttenuationDb, std::memory_order_relaxed);
    mSnapNoiseFloorDb.store(snap.noiseFloorDb, std::memory_order_relaxed);
    mSnapAncLockDb.store(snap.ancLockDb, std::memory_order_relaxed);
    mSnapCompRedDb.store(snap.compGainReductionDb, std::memory_order_relaxed);
    mSnapClipping.store(snap.isClipping, std::memory_order_relaxed);
    mSnapGuardClamped.store(snap.feedbackGuardClamped, std::memory_order_relaxed);
    mSnapAecErleDb.store(snap.aecErleDb, std::memory_order_relaxed);
    mSnapAecDoubleTalk.store(snap.aecDoubleTalk, std::memory_order_relaxed);
}

void PipeWireAlsaDriver::onPipeWireCapture(const float* monoSamples, int32_t frames, int32_t sampleRate) {
    if (monoSamples && frames > 0) {
        mSampleRate.store(sampleRate, std::memory_order_relaxed);
        mCaptureRing.push(monoSamples, static_cast<uint32_t>(frames));
    }
}

void PipeWireAlsaDriver::onPipeWireRender(float* stereoOut, int32_t frames, int32_t sampleRate) {
    if (!stereoOut || frames <= 0) return;
    if (static_cast<int32_t>(mAdaptiveCapScratch.size()) < frames) {
        mAdaptiveCapScratch.resize(static_cast<size_t>(frames));
    }
    mSampleRate.store(sampleRate, std::memory_order_relaxed);
    mBufferFrames.store(frames, std::memory_order_relaxed);
    mHardwareBurstFrames.store(frames, std::memory_order_relaxed);
    mMeasuredHwLatencyMs.store(static_cast<float>(frames) * 2000.0f / static_cast<float>(sampleRate), std::memory_order_relaxed);
    mCaptureRing.popAdaptive(mAdaptiveCapScratch.data(), static_cast<uint32_t>(frames));
    processDspBlock(mAdaptiveCapScratch.data(), stereoOut, frames, sampleRate);
}

#if defined(TABLETALK_HAVE_PIPEWIRE)
struct PwStreamPair {
    PipeWireAlsaDriver* driver = nullptr;
    struct pw_stream* capStream = nullptr;
    struct pw_stream* renStream = nullptr;
    struct pw_stream* vmicStream = nullptr;
};

static void pwOnCaptureProcess(void* userdata) {
    auto* ctx = static_cast<PwStreamPair*>(userdata);
    struct pw_buffer* b = pw_stream_dequeue_buffer(ctx->capStream);
    if (!b) return;
    struct spa_data* d = &b->buffer->datas[0];
    if (d->data && d->chunk) {
        const float* in = static_cast<const float*>(d->data) + (d->chunk->offset / sizeof(float));
        int32_t frames = static_cast<int32_t>(d->chunk->size / sizeof(float));
        ctx->driver->onPipeWireCapture(in, frames, 48000);
    }
    pw_stream_queue_buffer(ctx->capStream, b);
}

static void pwOnRenderProcess(void* userdata) {
    auto* ctx = static_cast<PwStreamPair*>(userdata);
    struct pw_buffer* b = pw_stream_dequeue_buffer(ctx->renStream);
    if (!b) return;
    struct spa_data* d = &b->buffer->datas[0];
    if (d->data) {
        uint32_t stride = sizeof(float) * 2u;
        int32_t nFrames = static_cast<int32_t>(d->maxsize / stride);
        if (b->requested > 0 && static_cast<int32_t>(b->requested) < nFrames) {
            nFrames = static_cast<int32_t>(b->requested);
        }
        float* out = static_cast<float*>(d->data);
        ctx->driver->onPipeWireRender(out, nFrames, 48000);
        d->chunk->offset = 0;
        d->chunk->stride = static_cast<int32_t>(stride);
        d->chunk->size = static_cast<uint32_t>(nFrames) * stride;
    }
    pw_stream_queue_buffer(ctx->renStream, b);
}

static void pwOnVirtualMicProcess(void* userdata) {
    auto* ctx = static_cast<PwStreamPair*>(userdata);
    struct pw_buffer* b = pw_stream_dequeue_buffer(ctx->vmicStream);
    if (!b) return;
    struct spa_data* d = &b->buffer->datas[0];
    if (d->data) {
        uint32_t stride = sizeof(float);
        int32_t nFrames = static_cast<int32_t>(d->maxsize / stride);
        if (b->requested > 0 && static_cast<int32_t>(b->requested) < nFrames) {
            nFrames = static_cast<int32_t>(b->requested);
        }
        ctx->driver->popVirtualMicMono(static_cast<float*>(d->data), nFrames);
        d->chunk->offset = 0;
        d->chunk->stride = static_cast<int32_t>(stride);
        d->chunk->size = static_cast<uint32_t>(nFrames) * stride;
    }
    pw_stream_queue_buffer(ctx->vmicStream, b);
}
#endif

bool PipeWireAlsaDriver::runPipeWireLoop(bool virtualMicEnabled) {
#if defined(TABLETALK_HAVE_PIPEWIRE)
    pw_init(nullptr, nullptr);
    struct pw_main_loop* loop = pw_main_loop_new(nullptr);
    if (!loop) return false;
    mPwMainLoop = loop;

    PwStreamPair ctx{};
    ctx.driver = this;

    struct pw_stream_events capEvents{};
    capEvents.version = PW_VERSION_STREAM_EVENTS;
    capEvents.process = pwOnCaptureProcess;

    struct pw_stream_events renEvents{};
    renEvents.version = PW_VERSION_STREAM_EVENTS;
    renEvents.process = pwOnRenderProcess;

    struct pw_stream_events vmicEvents{};
    vmicEvents.version = PW_VERSION_STREAM_EVENTS;
    vmicEvents.process = pwOnVirtualMicProcess;

    ctx.capStream = pw_stream_new_simple(
        pw_main_loop_get_loop(loop),
        "TableTalk Capture",
        pw_properties_new(
            PW_KEY_MEDIA_TYPE, "Audio",
            PW_KEY_MEDIA_CATEGORY, "Capture",
            PW_KEY_MEDIA_ROLE, "Communication",
            PW_KEY_NODE_LATENCY, "64/48000",
            nullptr
        ),
        &capEvents,
        &ctx
    );
    ctx.renStream = pw_stream_new_simple(
        pw_main_loop_get_loop(loop),
        "TableTalk Monitor",
        pw_properties_new(
            PW_KEY_MEDIA_TYPE, "Audio",
            PW_KEY_MEDIA_CATEGORY, "Playback",
            PW_KEY_MEDIA_ROLE, "Communication",
            PW_KEY_NODE_LATENCY, "64/48000",
            nullptr
        ),
        &renEvents,
        &ctx
    );

    if (!ctx.capStream || !ctx.renStream) {
        if (ctx.capStream) pw_stream_destroy(ctx.capStream);
        if (ctx.renStream) pw_stream_destroy(ctx.renStream);
        pw_main_loop_destroy(loop);
        mPwMainLoop = nullptr;
        return false;
    }

    uint8_t bufCap[1024];
    struct spa_pod_builder bCap = SPA_POD_BUILDER_INIT(bufCap, sizeof(bufCap));
    struct spa_audio_info_raw infoMono{};
    infoMono.format = SPA_AUDIO_FORMAT_F32;
    infoMono.rate = 48000;
    infoMono.channels = 1;
    const struct spa_pod* pCap = spa_format_audio_raw_build(&bCap, SPA_PARAM_EnumFormat, &infoMono);

    uint8_t bufRen[1024];
    struct spa_pod_builder bRen = SPA_POD_BUILDER_INIT(bufRen, sizeof(bufRen));
    struct spa_audio_info_raw infoStereo{};
    infoStereo.format = SPA_AUDIO_FORMAT_F32;
    infoStereo.rate = 48000;
    infoStereo.channels = 2;
    const struct spa_pod* pRen = spa_format_audio_raw_build(&bRen, SPA_PARAM_EnumFormat, &infoStereo);

    const uint32_t flags = PW_STREAM_FLAG_AUTOCONNECT | PW_STREAM_FLAG_MAP_BUFFERS | PW_STREAM_FLAG_RT_PROCESS;
    pw_stream_connect(ctx.capStream, PW_DIRECTION_INPUT, PW_ID_ANY, static_cast<enum pw_stream_flags>(flags), &pCap, 1);
    pw_stream_connect(ctx.renStream, PW_DIRECTION_OUTPUT, PW_ID_ANY, static_cast<enum pw_stream_flags>(flags), &pRen, 1);

    if (virtualMicEnabled) {
        ctx.vmicStream = pw_stream_new_simple(
            pw_main_loop_get_loop(loop),
            "TableTalk Denoised Mic",
            pw_properties_new(
                PW_KEY_MEDIA_TYPE, "Audio",
                PW_KEY_MEDIA_CLASS, "Audio/Source",
                PW_KEY_MEDIA_ROLE, "Communication",
                PW_KEY_NODE_NAME, "tabletalk_denoised_mic",
                PW_KEY_NODE_DESCRIPTION, "TableTalk Denoised Mic",
                PW_KEY_NODE_LATENCY, "64/48000",
                nullptr
            ),
            &vmicEvents,
            &ctx
        );
        if (ctx.vmicStream) {
            pw_stream_connect(ctx.vmicStream, PW_DIRECTION_OUTPUT, PW_ID_ANY, static_cast<enum pw_stream_flags>(flags), &pCap, 1);
        }
    }

    {
        std::lock_guard<std::mutex> lock(mMetaMutex);
        mBackendLabel = virtualMicEnabled ? "PipeWire RT (64f) + Virtual Mic" : "PipeWire RT (64f / 48 kHz)";
        mInputLabel = "PipeWire Default Mic";
        mOutputLabel = "PipeWire Headphones";
    }

    pw_main_loop_run(loop);

    if (ctx.vmicStream) pw_stream_destroy(ctx.vmicStream);
    pw_stream_destroy(ctx.renStream);
    pw_stream_destroy(ctx.capStream);
    pw_main_loop_destroy(loop);
    mPwMainLoop = nullptr;
    return true;
#else
    (void)virtualMicEnabled;
    return false;
#endif
}

bool PipeWireAlsaDriver::runAlsaMmapLoop(const std::string& inputId, const std::string& outputId) {
#if defined(TABLETALK_HAVE_ALSA)
    const char* inDev = inputId.empty() ? "default" : inputId.c_str();
    const char* outDev = outputId.empty() ? "default" : outputId.c_str();

    snd_pcm_t* cap = nullptr;
    snd_pcm_t* ren = nullptr;
    if (snd_pcm_open(&cap, inDev, SND_PCM_STREAM_CAPTURE, 0) < 0) return false;
    if (snd_pcm_open(&ren, outDev, SND_PCM_STREAM_PLAYBACK, 0) < 0) {
        snd_pcm_close(cap);
        return false;
    }

    auto configurePcm = [](snd_pcm_t* pcm, unsigned int channels, snd_pcm_uframes_t& outPeriod, unsigned int& outRate) -> bool {
        snd_pcm_hw_params_t* hw = nullptr;
        snd_pcm_hw_params_alloca(&hw);
        snd_pcm_hw_params_any(pcm, hw);
        if (snd_pcm_hw_params_set_access(pcm, hw, SND_PCM_ACCESS_MMAP_INTERLEAVED) < 0) {
            if (snd_pcm_hw_params_set_access(pcm, hw, SND_PCM_ACCESS_RW_INTERLEAVED) < 0) return false;
        }
        snd_pcm_hw_params_set_format(pcm, hw, SND_PCM_FORMAT_S16_LE);
        snd_pcm_hw_params_set_channels(pcm, hw, channels);
        snd_pcm_hw_params_set_rate_near(pcm, hw, &outRate, nullptr);
        outPeriod = 128;
        snd_pcm_hw_params_set_period_size_near(pcm, hw, &outPeriod, nullptr);
        unsigned int periods = 2;
        snd_pcm_hw_params_set_periods_near(pcm, hw, &periods, nullptr);
        return snd_pcm_hw_params(pcm, hw) >= 0;
    };

    unsigned int capRate = 48000, renRate = 48000;
    snd_pcm_uframes_t capPeriod = 128, renPeriod = 128;
    if (!configurePcm(cap, 1, capPeriod, capRate) || !configurePcm(ren, 2, renPeriod, renRate)) {
        snd_pcm_close(cap);
        snd_pcm_close(ren);
        return false;
    }

    const int32_t sr = static_cast<int32_t>(renRate);
    const int32_t period = static_cast<int32_t>(renPeriod);
    mSampleRate.store(sr, std::memory_order_release);
    mHardwareBurstFrames.store(period, std::memory_order_release);
    mBufferFrames.store(period * 2, std::memory_order_release);
    mMeasuredHwLatencyMs.store(static_cast<float>(period * 2) * 1000.0f / static_cast<float>(sr), std::memory_order_release);
    {
        std::lock_guard<std::mutex> lock(mMetaMutex);
        mBackendLabel = "ALSA mmap RT";
        mInputLabel = inDev;
        mOutputLabel = outDev;
    }

    std::vector<int16_t> capPcm(static_cast<size_t>(period));
    std::vector<int16_t> renPcm(static_cast<size_t>(period) * 2u);
    std::vector<float> capFloat(static_cast<size_t>(period));
    mStereoOutScratch.resize(static_cast<size_t>(period) * 2u);

    snd_pcm_prepare(cap);
    snd_pcm_prepare(ren);

    while (!mStopRequested.load(std::memory_order_acquire)) {
        snd_pcm_sframes_t rc = snd_pcm_readi(cap, capPcm.data(), capPeriod);
        if (rc < 0) {
            mUnderruns.fetch_add(1, std::memory_order_relaxed);
            snd_pcm_recover(cap, static_cast<int>(rc), 1);
            std::fill(capFloat.begin(), capFloat.end(), 0.0f);
        } else {
            for (int32_t i = 0; i < period; ++i) {
                capFloat[i] = static_cast<float>(capPcm[i]) / 32768.0f;
            }
        }
        processDspBlock(capFloat.data(), mStereoOutScratch.data(), period, sr);
        for (int32_t i = 0; i < period * 2; ++i) {
            const float v = std::max(-1.0f, std::min(1.0f, mStereoOutScratch[i]));
            renPcm[i] = static_cast<int16_t>(v * 32767.0f);
        }
        snd_pcm_sframes_t wc = snd_pcm_writei(ren, renPcm.data(), renPeriod);
        if (wc < 0) {
            mUnderruns.fetch_add(1, std::memory_order_relaxed);
            snd_pcm_recover(ren, static_cast<int>(wc), 1);
        }
    }

    snd_pcm_close(cap);
    snd_pcm_close(ren);
    return true;
#else
    (void)inputId;
    (void)outputId;
    return false;
#endif
}

void PipeWireAlsaDriver::workerMain(
    DriverBackend backend,
    std::string inputId,
    std::string outputId,
    bool virtualMicEnabled
) {
    elevateRealtimeLinuxThread();
    int dmaFd = openCpuDmaLatencyZero();

    bool ok = false;
    if (backend != DriverBackend::AlsaMmap) {
        ok = runPipeWireLoop(virtualMicEnabled);
    }
    if (!ok && !mStopRequested.load(std::memory_order_acquire)) {
        runAlsaMmapLoop(inputId, outputId);
    }

    if (dmaFd >= 0) ::close(dmaFd);
}

std::unique_ptr<DesktopAudioDriver> createPlatformAudioDriver() {
    return std::make_unique<PipeWireAlsaDriver>();
}

} // namespace tabletalk::desktop

#endif // __linux__
