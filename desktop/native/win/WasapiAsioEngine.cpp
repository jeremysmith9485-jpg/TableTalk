#ifdef _WIN32

#ifndef NOMINMAX
#define NOMINMAX
#endif
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif

#include "WasapiAsioEngine.h"
#include "TableTalkSimd.h"

#include <windows.h>
#include <initguid.h>
#include <mmdeviceapi.h>
#include <audioclient.h>
#include <avrt.h>
#include <mmreg.h>
#include <ksmedia.h>
#include <functiondiscoverykeys_devpkey.h>

#include <algorithm>
#include <cmath>
#include <cstring>
#include <string>

namespace tabletalk::desktop {

namespace {

std::string wideToUtf8(const wchar_t* wstr) {
    if (!wstr || !*wstr) return "";
    int needed = WideCharToMultiByte(CP_UTF8, 0, wstr, -1, nullptr, 0, nullptr, nullptr);
    if (needed <= 1) return "";
    std::string out(static_cast<size_t>(needed - 1), '\0');
    WideCharToMultiByte(CP_UTF8, 0, wstr, -1, out.data(), needed, nullptr, nullptr);
    return out;
}

std::wstring utf8ToWide(const std::string& str) {
    if (str.empty()) return L"";
    int needed = MultiByteToWideChar(CP_UTF8, 0, str.c_str(), -1, nullptr, 0);
    if (needed <= 1) return L"";
    std::wstring out(static_cast<size_t>(needed - 1), L'\0');
    MultiByteToWideChar(CP_UTF8, 0, str.c_str(), -1, out.data(), needed);
    return out;
}

template <typename T>
void safeRelease(T*& ptr) {
    if (ptr) {
        ptr->Release();
        ptr = nullptr;
    }
}

void enableRealtimeThreadHardening(HANDLE& mmcssHandle) {
    DWORD taskIndex = 0;
    mmcssHandle = AvSetMmThreadCharacteristicsW(L"Pro Audio", &taskIndex);
    if (mmcssHandle) {
        AvSetMmThreadPriority(mmcssHandle, AVRT_PRIORITY_CRITICAL);
    }
    SetThreadPriority(GetCurrentThread(), THREAD_PRIORITY_TIME_CRITICAL);

    // Dynamically disable Windows 11 EcoQoS throttling so audio thread stays on P-cores.
    using SetThreadInfoFn = BOOL(WINAPI*)(HANDLE, THREAD_INFORMATION_CLASS, LPVOID, DWORD);
    if (HMODULE k32 = GetModuleHandleW(L"kernel32.dll")) {
        auto fn = reinterpret_cast<SetThreadInfoFn>(GetProcAddress(k32, "SetThreadInformation"));
        if (fn) {
            struct PowerThrottlingStateLocal {
                ULONG Version;
                ULONG ControlMask;
                ULONG StateMask;
            } state{1u, 1u, 0u};
            // ThreadPowerThrottling == 4 on Windows 10/11
            fn(GetCurrentThread(), static_cast<THREAD_INFORMATION_CLASS>(4), &state, sizeof(state));
        }
    }
    tabletalk::simd::enableFlushToZero();
}

void convertToMono(
    const BYTE* src,
    uint32_t frames,
    const WAVEFORMATEX* fmt,
    float* dstMono
) {
    if (!src || !fmt || frames == 0) return;
    const uint16_t ch = std::max<uint16_t>(1, fmt->nChannels);
    const bool isFloat = (fmt->wFormatTag == WAVE_FORMAT_IEEE_FLOAT) ||
        (fmt->wFormatTag == WAVE_FORMAT_EXTENSIBLE && fmt->cbSize >= 22 &&
         std::memcmp(&reinterpret_cast<const WAVEFORMATEXTENSIBLE*>(fmt)->SubFormat,
                     &KSDATAFORMAT_SUBTYPE_IEEE_FLOAT, sizeof(GUID)) == 0);

    if (isFloat && fmt->wBitsPerSample == 32) {
        const float* f = reinterpret_cast<const float*>(src);
        for (uint32_t i = 0; i < frames; ++i) {
            float sum = 0.0f;
            for (uint16_t c = 0; c < ch; ++c) sum += f[i * ch + c];
            dstMono[i] = sum / static_cast<float>(ch);
        }
        return;
    }

    if (fmt->wBitsPerSample == 16) {
        const int16_t* s = reinterpret_cast<const int16_t*>(src);
        constexpr float kInv = 1.0f / 32768.0f;
        for (uint32_t i = 0; i < frames; ++i) {
            float sum = 0.0f;
            for (uint16_t c = 0; c < ch; ++c) sum += static_cast<float>(s[i * ch + c]) * kInv;
            dstMono[i] = sum / static_cast<float>(ch);
        }
        return;
    }

    if (fmt->wBitsPerSample == 24) {
        const uint8_t* p = reinterpret_cast<const uint8_t*>(src);
        constexpr float kInv = 1.0f / 8388608.0f;
        for (uint32_t i = 0; i < frames; ++i) {
            float sum = 0.0f;
            for (uint16_t c = 0; c < ch; ++c) {
                const uint32_t off = (i * ch + c) * 3u;
                const int32_t s24 = static_cast<int32_t>(p[off]) |
                    (static_cast<int32_t>(p[off + 1]) << 8) |
                    (static_cast<int32_t>(static_cast<int8_t>(p[off + 2])) << 16);
                sum += static_cast<float>(s24) * kInv;
            }
            dstMono[i] = sum / static_cast<float>(ch);
        }
        return;
    }

    if (fmt->wBitsPerSample == 32) {
        const int32_t* s = reinterpret_cast<const int32_t*>(src);
        constexpr float kInv = 1.0f / 2147483648.0f;
        for (uint32_t i = 0; i < frames; ++i) {
            float sum = 0.0f;
            for (uint16_t c = 0; c < ch; ++c) sum += static_cast<float>(s[i * ch + c]) * kInv;
            dstMono[i] = sum / static_cast<float>(ch);
        }
        return;
    }

    std::fill(dstMono, dstMono + frames, 0.0f);
}

void writeStereoInterleavedToFormat(
    const float* stereoIn,
    uint32_t frames,
    const WAVEFORMATEX* fmt,
    BYTE* dst
) {
    if (!stereoIn || !fmt || !dst || frames == 0) return;
    const uint16_t ch = std::max<uint16_t>(1, fmt->nChannels);
    const bool isFloat = (fmt->wFormatTag == WAVE_FORMAT_IEEE_FLOAT) ||
        (fmt->wFormatTag == WAVE_FORMAT_EXTENSIBLE && fmt->cbSize >= 22 &&
         std::memcmp(&reinterpret_cast<const WAVEFORMATEXTENSIBLE*>(fmt)->SubFormat,
                     &KSDATAFORMAT_SUBTYPE_IEEE_FLOAT, sizeof(GUID)) == 0);

    if (isFloat && fmt->wBitsPerSample == 32) {
        float* f = reinterpret_cast<float*>(dst);
        for (uint32_t i = 0; i < frames; ++i) {
            const float l = stereoIn[i * 2];
            const float r = stereoIn[i * 2 + 1];
            if (ch == 1) {
                f[i] = 0.5f * (l + r);
            } else {
                f[i * ch] = l;
                f[i * ch + 1] = r;
                for (uint16_t c = 2; c < ch; ++c) f[i * ch + c] = 0.0f;
            }
        }
        return;
    }

    if (fmt->wBitsPerSample == 16) {
        int16_t* s = reinterpret_cast<int16_t*>(dst);
        for (uint32_t i = 0; i < frames; ++i) {
            const float l = std::max(-1.0f, std::min(1.0f, stereoIn[i * 2]));
            const float r = std::max(-1.0f, std::min(1.0f, stereoIn[i * 2 + 1]));
            if (ch == 1) {
                s[i] = static_cast<int16_t>(0.5f * (l + r) * 32767.0f);
            } else {
                s[i * ch] = static_cast<int16_t>(l * 32767.0f);
                s[i * ch + 1] = static_cast<int16_t>(r * 32767.0f);
                for (uint16_t c = 2; c < ch; ++c) s[i * ch + c] = 0;
            }
        }
        return;
    }

    if (fmt->wBitsPerSample == 24) {
        uint8_t* p = reinterpret_cast<uint8_t*>(dst);
        auto write24 = [](uint8_t* slot, float sample) {
            const float clamped = std::max(-1.0f, std::min(1.0f, sample));
            const int32_t v = static_cast<int32_t>(clamped * 8388607.0f);
            slot[0] = static_cast<uint8_t>(v & 0xFF);
            slot[1] = static_cast<uint8_t>((v >> 8) & 0xFF);
            slot[2] = static_cast<uint8_t>((v >> 16) & 0xFF);
        };
        for (uint32_t i = 0; i < frames; ++i) {
            const float l = stereoIn[i * 2];
            const float r = stereoIn[i * 2 + 1];
            const uint32_t base = i * ch * 3u;
            if (ch == 1) {
                write24(p + base, 0.5f * (l + r));
            } else {
                write24(p + base, l);
                write24(p + base + 3u, r);
                for (uint16_t c = 2; c < ch; ++c) {
                    const uint32_t zOff = base + static_cast<uint32_t>(c) * 3u;
                    p[zOff] = 0;
                    p[zOff + 1] = 0;
                    p[zOff + 2] = 0;
                }
            }
        }
        return;
    }

    if (fmt->wBitsPerSample == 32) {
        int32_t* s = reinterpret_cast<int32_t*>(dst);
        for (uint32_t i = 0; i < frames; ++i) {
            const float l = std::max(-1.0f, std::min(1.0f, stereoIn[i * 2]));
            const float r = std::max(-1.0f, std::min(1.0f, stereoIn[i * 2 + 1]));
            if (ch == 1) {
                s[i] = static_cast<int32_t>(0.5f * (l + r) * 2147483647.0f);
            } else {
                s[i * ch] = static_cast<int32_t>(l * 2147483647.0f);
                s[i * ch + 1] = static_cast<int32_t>(r * 2147483647.0f);
                for (uint16_t c = 2; c < ch; ++c) s[i * ch + c] = 0;
            }
        }
        return;
    }

    std::memset(dst, 0, static_cast<size_t>(frames) * fmt->nBlockAlign);
}

void enumerateWasapiFlow(
    IMMDeviceEnumerator* enumerator,
    EDataFlow flow,
    bool isInput,
    std::vector<AudioEndpointInfo>& out
) {
    IMMDevice* defaultDev = nullptr;
    std::string defaultId;
    if (SUCCEEDED(enumerator->GetDefaultAudioEndpoint(flow, eConsole, &defaultDev)) && defaultDev) {
        LPWSTR defIdW = nullptr;
        if (SUCCEEDED(defaultDev->GetId(&defIdW)) && defIdW) {
            defaultId = wideToUtf8(defIdW);
            CoTaskMemFree(defIdW);
        }
        safeRelease(defaultDev);
    }

    IMMDeviceCollection* coll = nullptr;
    if (FAILED(enumerator->EnumAudioEndpoints(flow, DEVICE_STATE_ACTIVE, &coll)) || !coll) {
        return;
    }
    UINT count = 0;
    coll->GetCount(&count);
    for (UINT i = 0; i < count; ++i) {
        IMMDevice* dev = nullptr;
        if (FAILED(coll->Item(i, &dev)) || !dev) continue;
        LPWSTR idW = nullptr;
        std::string idStr;
        if (SUCCEEDED(dev->GetId(&idW)) && idW) {
            idStr = wideToUtf8(idW);
            CoTaskMemFree(idW);
        }
        std::string friendly = isInput ? "Microphone" : "Playback Device";
        IPropertyStore* store = nullptr;
        if (SUCCEEDED(dev->OpenPropertyStore(STGM_READ, &store)) && store) {
            PROPVARIANT var;
            PropVariantInit(&var);
            if (SUCCEEDED(store->GetValue(PKEY_Device_FriendlyName, &var)) && var.vt == VT_LPWSTR) {
                friendly = wideToUtf8(var.pwszVal);
            }
            PropVariantClear(&var);
            safeRelease(store);
        }
        out.push_back(AudioEndpointInfo{
            idStr,
            friendly,
            isInput,
            !defaultId.empty() && (idStr == defaultId),
        });
        safeRelease(dev);
    }
    safeRelease(coll);
}

void enumerateAsioRegistryDrivers(std::vector<AudioEndpointInfo>& out) {
    HKEY root = nullptr;
    if (RegOpenKeyExW(HKEY_LOCAL_MACHINE, L"SOFTWARE\\ASIO", 0, KEY_READ, &root) != ERROR_SUCCESS) {
        return;
    }
    wchar_t subName[256];
    for (DWORD idx = 0;; ++idx) {
        DWORD nameLen = 256;
        if (RegEnumKeyExW(root, idx, subName, &nameLen, nullptr, nullptr, nullptr, nullptr) != ERROR_SUCCESS) {
            break;
        }
        HKEY subKey = nullptr;
        if (RegOpenKeyExW(root, subName, 0, KEY_READ, &subKey) == ERROR_SUCCESS) {
            wchar_t clsidBuf[128]{};
            DWORD bufBytes = sizeof(clsidBuf);
            if (RegQueryValueExW(subKey, L"CLSID", nullptr, nullptr, reinterpret_cast<LPBYTE>(clsidBuf), &bufBytes) == ERROR_SUCCESS) {
                std::string drv = wideToUtf8(subName);
                std::string clsid = wideToUtf8(clsidBuf);
                out.push_back(AudioEndpointInfo{"asio:" + clsid, "ASIO: " + drv, true, false});
                out.push_back(AudioEndpointInfo{"asio:" + clsid, "ASIO: " + drv, false, false});
            }
            RegCloseKey(subKey);
        }
    }
    RegCloseKey(root);
}

std::string queryDeviceName(IMMDevice* dev, const char* fallback) {
    std::string friendly = fallback;
    IPropertyStore* store = nullptr;
    if (dev && SUCCEEDED(dev->OpenPropertyStore(STGM_READ, &store)) && store) {
        PROPVARIANT var;
        PropVariantInit(&var);
        if (SUCCEEDED(store->GetValue(PKEY_Device_FriendlyName, &var)) && var.vt == VT_LPWSTR) {
            friendly = wideToUtf8(var.pwszVal);
        }
        PropVariantClear(&var);
        safeRelease(store);
    }
    return friendly;
}

} // namespace

WasapiAsioDriver::~WasapiAsioDriver() {
    stop();
}

std::vector<AudioEndpointInfo> WasapiAsioDriver::enumerateEndpoints() {
    std::vector<AudioEndpointInfo> out;
    const HRESULT hrCo = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
    const bool didInit = (hrCo == S_OK || hrCo == S_FALSE);

    IMMDeviceEnumerator* enumerator = nullptr;
    if (SUCCEEDED(CoCreateInstance(__uuidof(MMDeviceEnumerator), nullptr, CLSCTX_ALL,
                                   __uuidof(IMMDeviceEnumerator), reinterpret_cast<void**>(&enumerator))) && enumerator) {
        enumerateWasapiFlow(enumerator, eCapture, true, out);
        enumerateWasapiFlow(enumerator, eRender, false, out);
        safeRelease(enumerator);
    }
    enumerateAsioRegistryDrivers(out);

    if (didInit) CoUninitialize();
    return out;
}

bool WasapiAsioDriver::start(
    DriverBackend backend,
    const std::string& inputEndpointId,
    const std::string& outputEndpointId,
    bool,
    const DspParams& initialParams
) {
    stop();
    {
        std::lock_guard<std::mutex> lock(mParamMutex);
        mParams = initialParams;
    }
    mBufferProfile.store(initialParams.bufferProfile, std::memory_order_release);
    mManualBufferFrames.store(initialParams.manualBufferFrames, std::memory_order_release);
    mLockMinimumBuffer.store(initialParams.lockMinimumBuffer, std::memory_order_release);
    mZeroBacklogDrain.store(initialParams.zeroBacklogDrain, std::memory_order_release);
    mDsp.reset();
    mRemoteRing.clear();
    mBroadcastRing.clear();
    mVoipFarEndRing.clear();
    mVoipNearEndTxRing.clear();
    mSnapAecErleDb.store(0.0f, std::memory_order_relaxed);
    mSnapAecDoubleTalk.store(false, std::memory_order_relaxed);
    mUnderruns.store(0, std::memory_order_relaxed);
    mStopRequested.store(false, std::memory_order_release);
    mRunning.store(true, std::memory_order_release);

    mWorker = std::thread(&WasapiAsioDriver::audioWorkerMain, this, backend, inputEndpointId, outputEndpointId);
    return true;
}

void WasapiAsioDriver::stop() {
    mStopRequested.store(true, std::memory_order_release);
    if (mWorker.joinable()) {
        mWorker.join();
    }
    mRunning.store(false, std::memory_order_release);
}

void WasapiAsioDriver::updateParams(const DspParams& params) {
    {
        std::lock_guard<std::mutex> lock(mParamMutex);
        mParams = params;
    }
    mBufferProfile.store(params.bufferProfile, std::memory_order_release);
    mManualBufferFrames.store(params.manualBufferFrames, std::memory_order_release);
    mLockMinimumBuffer.store(params.lockMinimumBuffer, std::memory_order_release);
    mZeroBacklogDrain.store(params.zeroBacklogDrain, std::memory_order_release);
}

void WasapiAsioDriver::triggerTestChime() {
    mChime.trigger();
}

void WasapiAsioDriver::pushRemoteSamples(const float* samples, int32_t count) {
    if (samples && count > 0) {
        mRemoteRing.push(samples, static_cast<uint32_t>(count));
    }
}

void WasapiAsioDriver::clearRemoteBuffer() {
    mRemoteRing.clear();
}

int32_t WasapiAsioDriver::popBroadcastMono(float* dst, int32_t maxCount) {
    if (!dst || maxCount <= 0) return 0;
    return static_cast<int32_t>(mBroadcastRing.pop(dst, static_cast<uint32_t>(maxCount)));
}

void WasapiAsioDriver::pushVoipFarEndBlock(const float* samples, int32_t count) {
    if (samples && count > 0) {
        mVoipFarEndRing.push(samples, static_cast<uint32_t>(count));
    }
}

int32_t WasapiAsioDriver::popVoipNearEndTx(float* dst, int32_t maxCount) {
    if (!dst || maxCount <= 0) return 0;
    return static_cast<int32_t>(mVoipNearEndTxRing.pop(dst, static_cast<uint32_t>(maxCount)));
}

DesktopTelemetry WasapiAsioDriver::readTelemetry() {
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

void WasapiAsioDriver::processDspBlock(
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
        const uint32_t popped = mRemoteRing.pop(mMonoScratch.data(), static_cast<uint32_t>(frames));
        for (int32_t i = static_cast<int32_t>(popped); i < frames; ++i) mMonoScratch[i] = 0.0f;
    } else {
        std::memcpy(mMonoScratch.data(), captureMono, static_cast<size_t>(frames) * sizeof(float));
    }

    const float* voipFarPtr = nullptr;
    float* voipTxPtr = nullptr;
    if (p.voipActive) {
        const uint32_t poppedFar = mVoipFarEndRing.pop(mVoipFarScratch.data(), static_cast<uint32_t>(frames));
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

    for (int32_t i = 0; i < frames; ++i) {
        stereoOut[i * 2] = std::max(-0.98f, std::min(0.98f, stereoOut[i * 2] + mChimeScratch[i]));
        stereoOut[i * 2 + 1] = std::max(-0.98f, std::min(0.98f, stereoOut[i * 2 + 1] + mChimeScratch[i]));
    }
    if (voipTxPtr != nullptr) {
        mVoipNearEndTxRing.push(voipTxPtr, static_cast<uint32_t>(frames));
    }
    mBroadcastRing.push(mMonoScratch.data(), static_cast<uint32_t>(frames));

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

bool WasapiAsioDriver::tryRunAsio(const std::string& asioDeviceId) {
    if (asioDeviceId.rfind("asio:", 0) != 0) return false;
    CLSID clsid{};
    const std::wstring clsidW = utf8ToWide(asioDeviceId.substr(5));
    if (FAILED(CLSIDFromString(clsidW.c_str(), &clsid))) return false;

    // Minimal COM IASIO vtable check; proprietary ASIO callbacks vary by OEM driver version.
    // Attempt CoCreateInstance to verify driver loads cleanly, then report unavailability if
    // the driver refuses pure-COM initialization so WasapiAsioDriver falls through to WASAPI Raw.
    IUnknown* drv = nullptr;
    if (FAILED(CoCreateInstance(clsid, nullptr, CLSCTX_INPROC_SERVER, clsid, reinterpret_cast<void**>(&drv))) || !drv) {
        return false;
    }
    safeRelease(drv);
    return false;
}

bool WasapiAsioDriver::runWasapiDuplex(
    bool exclusivePreferred,
    const std::string& inputId,
    const std::string& outputId
) {
    IMMDeviceEnumerator* enumerator = nullptr;
    if (FAILED(CoCreateInstance(__uuidof(MMDeviceEnumerator), nullptr, CLSCTX_ALL,
                                __uuidof(IMMDeviceEnumerator), reinterpret_cast<void**>(&enumerator))) || !enumerator) {
        return false;
    }

    IMMDevice* capDev = nullptr;
    IMMDevice* renDev = nullptr;
    if (!inputId.empty() && inputId.rfind("asio:", 0) != 0) {
        enumerator->GetDevice(utf8ToWide(inputId).c_str(), &capDev);
    }
    if (!capDev) {
        enumerator->GetDefaultAudioEndpoint(eCapture, eConsole, &capDev);
    }
    if (!outputId.empty() && outputId.rfind("asio:", 0) != 0) {
        enumerator->GetDevice(utf8ToWide(outputId).c_str(), &renDev);
    }
    if (!renDev) {
        enumerator->GetDefaultAudioEndpoint(eRender, eConsole, &renDev);
    }
    safeRelease(enumerator);

    if (!capDev || !renDev) {
        safeRelease(capDev);
        safeRelease(renDev);
        return false;
    }

    {
        std::lock_guard<std::mutex> lock(mMetaMutex);
        mInputLabel = queryDeviceName(capDev, "Windows Capture");
        mOutputLabel = queryDeviceName(renDev, "Windows Playback");
    }

    IAudioClient3* renClient3 = nullptr;
    IAudioClient* renClient = nullptr;
    IAudioClient3* capClient3 = nullptr;
    IAudioClient* capClient = nullptr;

    if (FAILED(renDev->Activate(__uuidof(IAudioClient3), CLSCTX_ALL, nullptr, reinterpret_cast<void**>(&renClient3)))) {
        renDev->Activate(__uuidof(IAudioClient), CLSCTX_ALL, nullptr, reinterpret_cast<void**>(&renClient));
    } else {
        renClient = renClient3;
    }
    if (FAILED(capDev->Activate(__uuidof(IAudioClient3), CLSCTX_ALL, nullptr, reinterpret_cast<void**>(&capClient3)))) {
        capDev->Activate(__uuidof(IAudioClient), CLSCTX_ALL, nullptr, reinterpret_cast<void**>(&capClient));
    } else {
        capClient = capClient3;
    }
    safeRelease(capDev);
    safeRelease(renDev);

    if (!renClient || !capClient) {
        safeRelease(renClient);
        safeRelease(capClient);
        return false;
    }

    auto configureLowLatencyClientProps = [](IAudioClient* client, bool isCapture) {
        IAudioClient2* c2 = nullptr;
        if (SUCCEEDED(client->QueryInterface(__uuidof(IAudioClient2), reinterpret_cast<void**>(&c2))) && c2) {
            AudioClientProperties props{};
            props.cbSize = sizeof(AudioClientProperties);
            props.bIsOffload = FALSE;
            // Avoid AudioCategory_Communications on USB webcam capture so Windows 11 does not
            // attach high-latency Voice Clarity / system AEC APO lookahead stages.
            props.eCategory = isCapture ? AudioCategory_Other : AudioCategory_Media;
            // 0x1 = AUDCLNT_STREAMOPTIONS_RAW (bypass APO effects while preserving shared format)
            props.Options = static_cast<AUDCLNT_STREAMOPTIONS>(0x1);
            if (FAILED(c2->SetClientProperties(&props))) {
                props.eCategory = isCapture ? AudioCategory_Media : AudioCategory_Other;
                if (FAILED(c2->SetClientProperties(&props))) {
                    props.eCategory = AudioCategory_Other;
                    props.Options = AUDCLNT_STREAMOPTIONS_NONE;
                    c2->SetClientProperties(&props);
                }
            }
            safeRelease(c2);
        }
    };

    if (!exclusivePreferred) {
        configureLowLatencyClientProps(renClient, false);
        configureLowLatencyClientProps(capClient, true);
    }

    WAVEFORMATEX* renFmt = nullptr;
    WAVEFORMATEX* capFmt = nullptr;
    renClient->GetMixFormat(&renFmt);
    capClient->GetMixFormat(&capFmt);
    if (!renFmt || !capFmt) {
        if (renFmt) CoTaskMemFree(renFmt);
        if (capFmt) CoTaskMemFree(capFmt);
        safeRelease(renClient);
        safeRelease(capClient);
        return false;
    }

    const int32_t sampleRate = static_cast<int32_t>(renFmt->nSamplesPerSec);
    const int32_t capSampleRate = static_cast<int32_t>(capFmt->nSamplesPerSec);
    mSampleRate.store(sampleRate, std::memory_order_release);

    REFERENCE_TIME renDefHns = 0, renMinHns = 0;
    REFERENCE_TIME capDefHns = 0, capMinHns = 0;
    renClient->GetDevicePeriod(&renDefHns, &renMinHns);
    capClient->GetDevicePeriod(&capDefHns, &capMinHns);

    HANDLE renEvent = CreateEventW(nullptr, FALSE, FALSE, nullptr);
    HANDLE capEvent = CreateEventW(nullptr, FALSE, FALSE, nullptr);

    bool isExclusive = false;
    bool usedLowLatency3 = false;
    bool capLowLatency3 = false;
    UINT32 renBufFrames = 0;
    UINT32 capBufFrames = 0;
    UINT32 renActualPeriod = 0;
    UINT32 capActualPeriod = 0;

    HRESULT hrRen = E_FAIL;
    HRESULT hrCap = E_FAIL;

    if (exclusivePreferred) {
        const REFERENCE_TIME exclPeriod = 30000; // 3.0 ms
        hrRen = renClient->Initialize(
            AUDCLNT_SHAREMODE_EXCLUSIVE,
            AUDCLNT_STREAMFLAGS_EVENTCALLBACK,
            exclPeriod,
            exclPeriod,
            renFmt,
            nullptr
        );
        hrCap = capClient->Initialize(
            AUDCLNT_SHAREMODE_EXCLUSIVE,
            AUDCLNT_STREAMFLAGS_EVENTCALLBACK,
            exclPeriod,
            exclPeriod,
            capFmt,
            nullptr
        );
        if (SUCCEEDED(hrRen) && SUCCEEDED(hrCap)) {
            isExclusive = true;
        } else {
            // Re-fallback cleanly via Shared Raw on next attempt
            CoTaskMemFree(renFmt);
            CoTaskMemFree(capFmt);
            CloseHandle(renEvent);
            CloseHandle(capEvent);
            safeRelease(renClient);
            safeRelease(capClient);
            return runWasapiDuplex(false, inputId, outputId);
        }
    }

    if (!isExclusive) {
        if (renClient3) {
            UINT32 defP = 0, fundP = 0, minP = 0, maxP = 0;
            if (SUCCEEDED(renClient3->GetSharedModeEnginePeriod(renFmt, &defP, &fundP, &minP, &maxP))) {
                if (minP > 0) {
                    hrRen = renClient3->InitializeSharedAudioStream(
                        AUDCLNT_STREAMFLAGS_EVENTCALLBACK,
                        minP,
                        renFmt,
                        nullptr
                    );
                    if (SUCCEEDED(hrRen)) {
                        usedLowLatency3 = true;
                        renActualPeriod = minP;
                    }
                }
                if (!usedLowLatency3 && defP > 0 && defP != minP) {
                    hrRen = renClient3->InitializeSharedAudioStream(
                        AUDCLNT_STREAMFLAGS_EVENTCALLBACK,
                        defP,
                        renFmt,
                        nullptr
                    );
                    if (SUCCEEDED(hrRen)) {
                        usedLowLatency3 = true;
                        renActualPeriod = defP;
                    }
                }
            }
        }
        if (!usedLowLatency3) {
            const REFERENCE_TIME renDur = (renMinHns > 0) ? renMinHns : 0;
            hrRen = renClient->Initialize(
                AUDCLNT_SHAREMODE_SHARED,
                AUDCLNT_STREAMFLAGS_EVENTCALLBACK,
                renDur, 0, renFmt, nullptr
            );
            renActualPeriod = (renDefHns > 0 && sampleRate > 0)
                ? static_cast<UINT32>((renDefHns * static_cast<REFERENCE_TIME>(sampleRate)) / 10000000LL)
                : 480u;
        }

        if (capClient3) {
            UINT32 defP = 0, fundP = 0, minP = 0, maxP = 0;
            if (SUCCEEDED(capClient3->GetSharedModeEnginePeriod(capFmt, &defP, &fundP, &minP, &maxP))) {
                if (minP > 0) {
                    hrCap = capClient3->InitializeSharedAudioStream(
                        AUDCLNT_STREAMFLAGS_EVENTCALLBACK,
                        minP,
                        capFmt,
                        nullptr
                    );
                    if (SUCCEEDED(hrCap)) {
                        capLowLatency3 = true;
                        capActualPeriod = minP;
                    }
                }
                if (!capLowLatency3 && defP > 0 && defP != minP) {
                    hrCap = capClient3->InitializeSharedAudioStream(
                        AUDCLNT_STREAMFLAGS_EVENTCALLBACK,
                        defP,
                        capFmt,
                        nullptr
                    );
                    if (SUCCEEDED(hrCap)) {
                        capLowLatency3 = true;
                        capActualPeriod = defP;
                    }
                }
            }
        }
        if (!capLowLatency3) {
            const REFERENCE_TIME capDur = (capMinHns > 0) ? capMinHns : 100000;
            hrCap = capClient->Initialize(
                AUDCLNT_SHAREMODE_SHARED,
                AUDCLNT_STREAMFLAGS_EVENTCALLBACK,
                capDur, 0, capFmt, nullptr
            );
        }
    }

    if (FAILED(hrRen) || FAILED(hrCap)) {
        CoTaskMemFree(renFmt);
        CoTaskMemFree(capFmt);
        CloseHandle(renEvent);
        CloseHandle(capEvent);
        safeRelease(renClient);
        safeRelease(capClient);
        return false;
    }

    renClient->SetEventHandle(renEvent);
    capClient->SetEventHandle(capEvent);
    renClient->GetBufferSize(&renBufFrames);
    capClient->GetBufferSize(&capBufFrames);

    IAudioRenderClient* renderSvc = nullptr;
    IAudioCaptureClient* captureSvc = nullptr;
    renClient->GetService(__uuidof(IAudioRenderClient), reinterpret_cast<void**>(&renderSvc));
    capClient->GetService(__uuidof(IAudioCaptureClient), reinterpret_cast<void**>(&captureSvc));

    if (!renderSvc || !captureSvc) {
        safeRelease(renderSvc);
        safeRelease(captureSvc);
        CoTaskMemFree(renFmt);
        CoTaskMemFree(capFmt);
        CloseHandle(renEvent);
        CloseHandle(capEvent);
        safeRelease(renClient);
        safeRelease(capClient);
        return false;
    }

    const uint32_t burst = isExclusive
        ? std::max<uint32_t>(64u, renBufFrames)
        : std::max<uint32_t>(64u, (renActualPeriod > 0) ? renActualPeriod : std::max<uint32_t>(64u, renBufFrames / 2u));
    mHardwareBurstFrames.store(static_cast<int32_t>(burst), std::memory_order_release);

    auto computeMaxRenderTarget = [&](uint32_t curBurst, uint32_t maxEndpointFrames, int32_t bufProf, int32_t manualFrames, bool lockMin) -> UINT32 {
        if (isExclusive) return maxEndpointFrames;
        UINT32 desired = curBurst * 2u;
        if (!lockMin && manualFrames > 0) {
            desired = std::max<UINT32>(curBurst + 64u, static_cast<UINT32>(manualFrames));
        } else if (lockMin || bufProf <= 0) {
            desired = (curBurst <= 256u)
                ? (curBurst * 2u)
                : (curBurst + std::max<UINT32>(128u, curBurst / 2u));
        } else if (bufProf == 1) {
            desired = (curBurst <= 256u) ? (curBurst * 3u) : (curBurst * 2u);
        } else {
            desired = (curBurst <= 256u) ? (curBurst * 4u) : (curBurst * 3u);
        }
        return std::min<UINT32>(maxEndpointFrames, std::max<UINT32>(curBurst, desired));
    };

    struct RingTargetPlan {
        uint32_t targetFill;
        uint32_t primeFill;
        uint32_t maxPostPush;
    };
    auto computeRingTargets = [&](uint32_t capPkt, uint32_t curBurst, int32_t bufProf, bool lockMin) -> RingTargetPlan {
        if (isExclusive) {
            const uint32_t exclTarget = std::max<uint32_t>(curBurst * 2u, 192u);
            return RingTargetPlan{exclTarget, exclTarget, exclTarget * 2u + curBurst};
        }
        const uint32_t extra = (lockMin || bufProf <= 0)
            ? 80u
            : ((bufProf == 1) ? (curBurst + 128u) : (curBurst * 2u + 256u));
        const uint32_t targetFill = capPkt / 2u + curBurst + extra;
        const uint32_t primeFill = capPkt + curBurst + extra;
        const uint32_t maxPostPush = capPkt + curBurst * 2u + extra + 96u;
        return RingTargetPlan{targetFill, primeFill, maxPostPush};
    };

    uint32_t capPeriodFrames = burst;
    if (!isExclusive) {
        if (capLowLatency3 && capActualPeriod > 0 && capSampleRate > 0) {
            capPeriodFrames = static_cast<uint32_t>(
                (static_cast<uint64_t>(capActualPeriod) * static_cast<uint64_t>(sampleRate) +
                 static_cast<uint64_t>(capSampleRate) - 1ull) /
                static_cast<uint64_t>(capSampleRate)
            );
        } else if (capDefHns > 0 && sampleRate > 0) {
            capPeriodFrames = std::max<uint32_t>(
                64u,
                static_cast<uint32_t>((capDefHns * static_cast<REFERENCE_TIME>(sampleRate)) / 10000000LL)
            );
        } else {
            capPeriodFrames = 480u;
        }
    }

    const int32_t initBufProf = mBufferProfile.load(std::memory_order_acquire);
    const int32_t initManualFrames = mManualBufferFrames.load(std::memory_order_acquire);
    const bool initLockMin = mLockMinimumBuffer.load(std::memory_order_acquire);
    UINT32 maxRenderTargetFrames = computeMaxRenderTarget(burst, renBufFrames, initBufProf, initManualFrames, initLockMin);
    mBufferFrames.store(static_cast<int32_t>(maxRenderTargetFrames), std::memory_order_release);

    const RingTargetPlan initRingPlan = computeRingTargets(capPeriodFrames, burst, initBufProf, initLockMin);
    mCaptureRing.reset(initRingPlan.targetFill, initRingPlan.primeFill);

    REFERENCE_TIME renLatHns = 0, capLatHns = 0;
    renClient->GetStreamLatency(&renLatHns);
    capClient->GetStreamLatency(&capLatHns);
    const float driverStreamLatencyMs = static_cast<float>(renLatHns + capLatHns) / 10000.0f;
    float smoothedLatencyMs = driverStreamLatencyMs +
        (static_cast<float>(initRingPlan.targetFill + maxRenderTargetFrames) * 1000.0f / static_cast<float>(sampleRate));
    mMeasuredHwLatencyMs.store(smoothedLatencyMs, std::memory_order_release);

    {
        std::lock_guard<std::mutex> lock(mMetaMutex);
        if (isExclusive) {
            mBackendLabel = "WASAPI Exclusive RT (" + std::to_string(burst) + "f)";
        } else if (usedLowLatency3) {
            mBackendLabel = "WASAPI Shared Raw (" + std::to_string(burst) + "f)";
        } else {
            mBackendLabel = "WASAPI Shared (" + std::to_string(burst) + "f)";
        }
    }

    // Prime only minimal silence frames on render before Start() to avoid full-ring queue delay
    const UINT32 primeFrames = isExclusive
        ? renBufFrames
        : std::min<UINT32>(renBufFrames, burst);
    BYTE* initData = nullptr;
    if (primeFrames > 0 && SUCCEEDED(renderSvc->GetBuffer(primeFrames, &initData)) && initData) {
        std::memset(initData, 0, static_cast<size_t>(primeFrames) * renFmt->nBlockAlign);
        renderSvc->ReleaseBuffer(primeFrames, AUDCLNT_BUFFERFLAGS_SILENT);
    }

    capClient->Start();
    renClient->Start();

    std::vector<float> capTempMono(4096);
    std::vector<float> resampledCapMono(4096);
    std::vector<float> adaptiveCap(4096);
    mStereoOutScratch.resize(8192);

    double capResamplePos = 0.0;
    float prevCapMonoSample = 0.0f;
    bool hasPrevCapSample = false;
    const double capToRenStep = (sampleRate > 0 && capSampleRate > 0)
        ? (static_cast<double>(capSampleRate) / static_cast<double>(sampleRate))
        : 1.0;
    const UINT32 minRenderWrite = std::max<UINT32>(64u, burst / 2u);
    uint32_t observedCapPacketFrames = capPeriodFrames;
    uint32_t capPacketCount = 0;
    uint32_t smallerPacketStreak = 0;

    HANDLE handles[2] = {capEvent, renEvent};
    while (!mStopRequested.load(std::memory_order_acquire)) {
        const DWORD waitRes = WaitForMultipleObjects(2, handles, FALSE, 40);
        if (waitRes == WAIT_FAILED) break;

        // Drain all available capture packets into lock-free clock-drift AdaptiveAudioRing
        UINT32 pktFrames = 0;
        while (SUCCEEDED(captureSvc->GetNextPacketSize(&pktFrames)) && pktFrames > 0) {
            BYTE* capBytes = nullptr;
            UINT32 numCap = 0;
            DWORD flags = 0;
            if (FAILED(captureSvc->GetBuffer(&capBytes, &numCap, &flags, nullptr, nullptr))) break;
            if (capTempMono.size() < numCap) capTempMono.resize(numCap);
            if ((flags & AUDCLNT_BUFFERFLAGS_SILENT) != 0 || !capBytes) {
                std::fill(capTempMono.begin(), capTempMono.begin() + numCap, 0.0f);
            } else {
                convertToMono(capBytes, numCap, capFmt, capTempMono.data());
            }
            uint32_t pushedFrames = 0;
            if (capSampleRate == sampleRate || capToRenStep <= 0.0) {
                pushedFrames = mCaptureRing.push(capTempMono.data(), numCap);
            } else if (numCap > 0) {
                if (!hasPrevCapSample) {
                    prevCapMonoSample = capTempMono[0];
                    hasPrevCapSample = true;
                }
                resampledCapMono.clear();
                while (capResamplePos < static_cast<double>(numCap)) {
                    const int32_t i0 = static_cast<int32_t>(std::floor(capResamplePos));
                    const double frac = capResamplePos - static_cast<double>(i0);
                    const int32_t i1 = i0 + 1;
                    if (i1 >= static_cast<int32_t>(numCap)) {
                        break;
                    }
                    const float s0 = (i0 < 0) ? prevCapMonoSample : capTempMono[static_cast<size_t>(i0)];
                    const float s1 = (i1 < 0) ? prevCapMonoSample : capTempMono[static_cast<size_t>(i1)];
                    resampledCapMono.push_back(s0 + static_cast<float>(frac) * (s1 - s0));
                    capResamplePos += capToRenStep;
                }
                capResamplePos -= static_cast<double>(numCap);
                prevCapMonoSample = capTempMono[numCap - 1u];
                if (!resampledCapMono.empty()) {
                    pushedFrames = mCaptureRing.push(resampledCapMono.data(), static_cast<uint32_t>(resampledCapMono.size()));
                }
            }
            captureSvc->ReleaseBuffer(numCap);

            if (pushedFrames >= 64u && pushedFrames <= 1024u) {
                ++capPacketCount;
                if (capPacketCount >= 4u) {
                    if (pushedFrames > observedCapPacketFrames) {
                        observedCapPacketFrames = pushedFrames;
                        smallerPacketStreak = 0;
                    } else if (pushedFrames + 32u < observedCapPacketFrames) {
                        ++smallerPacketStreak;
                        if (smallerPacketStreak >= 32u) {
                            observedCapPacketFrames = std::max<uint32_t>(64u, pushedFrames);
                            smallerPacketStreak = 0;
                        }
                    } else {
                        smallerPacketStreak = 0;
                    }
                }
            }
        }

        const int32_t curBufProf = mBufferProfile.load(std::memory_order_acquire);
        const int32_t curManualFrames = mManualBufferFrames.load(std::memory_order_acquire);
        const bool curLockMin = mLockMinimumBuffer.load(std::memory_order_acquire);
        const bool curZeroBacklog = mZeroBacklogDrain.load(std::memory_order_acquire);

        maxRenderTargetFrames = computeMaxRenderTarget(burst, renBufFrames, curBufProf, curManualFrames, curLockMin);
        mBufferFrames.store(static_cast<int32_t>(maxRenderTargetFrames), std::memory_order_relaxed);

        const RingTargetPlan livePlan = computeRingTargets(observedCapPacketFrames, burst, curBufProf, curLockMin);
        mCaptureRing.setTargetFill(livePlan.targetFill, livePlan.primeFill);
        if (!isExclusive && curZeroBacklog) {
            mCaptureRing.trimExcess(livePlan.maxPostPush, livePlan.primeFill);
        }

        const bool shouldRender = isExclusive ? (waitRes == WAIT_OBJECT_0 + 1) : true;
        if (shouldRender) {
            UINT32 padding = 0;
            UINT32 availWrite = 0;
            if (isExclusive) {
                availWrite = renBufFrames;
                padding = renBufFrames;
            } else if (SUCCEEDED(renClient->GetCurrentPadding(&padding))) {
                if (padding == 0 && !mStopRequested.load(std::memory_order_acquire)) {
                    mUnderruns.fetch_add(1, std::memory_order_relaxed);
                }
                availWrite = (maxRenderTargetFrames > padding) ? (maxRenderTargetFrames - padding) : 0u;
            }
            if ((isExclusive && availWrite > 0) || (!isExclusive && availWrite >= minRenderWrite)) {
                BYTE* renBytes = nullptr;
                if (SUCCEEDED(renderSvc->GetBuffer(availWrite, &renBytes)) && renBytes) {
                    if (adaptiveCap.size() < availWrite) adaptiveCap.resize(availWrite);
                    if (mStereoOutScratch.size() < static_cast<size_t>(availWrite) * 2u) {
                        mStereoOutScratch.resize(static_cast<size_t>(availWrite) * 2u);
                    }
                    mCaptureRing.popAdaptive(adaptiveCap.data(), availWrite);
                    processDspBlock(
                        adaptiveCap.data(),
                        mStereoOutScratch.data(),
                        static_cast<int32_t>(availWrite),
                        sampleRate
                    );
                    writeStereoInterleavedToFormat(mStereoOutScratch.data(), availWrite, renFmt, renBytes);
                    renderSvc->ReleaseBuffer(availWrite, 0);
                }
            }
            const float instLatencyMs = driverStreamLatencyMs +
                (static_cast<float>(mCaptureRing.available() + padding) * 1000.0f / static_cast<float>(sampleRate));
            smoothedLatencyMs += 0.08f * (instLatencyMs - smoothedLatencyMs);
            mMeasuredHwLatencyMs.store(smoothedLatencyMs, std::memory_order_relaxed);
        }
    }

    renClient->Stop();
    capClient->Stop();

    safeRelease(renderSvc);
    safeRelease(captureSvc);
    CoTaskMemFree(renFmt);
    CoTaskMemFree(capFmt);
    CloseHandle(renEvent);
    CloseHandle(capEvent);
    safeRelease(renClient);
    safeRelease(capClient);
    return true;
}

void WasapiAsioDriver::audioWorkerMain(
    DriverBackend requestedBackend,
    std::string inputId,
    std::string outputId
) {
    const HRESULT hrCo = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
    const bool didInit = (hrCo == S_OK || hrCo == S_FALSE);

    HANDLE mmcssHandle = nullptr;
    enableRealtimeThreadHardening(mmcssHandle);

    bool handled = false;
    if (requestedBackend == DriverBackend::Asio) {
        handled = tryRunAsio(inputId.rfind("asio:", 0) == 0 ? inputId : outputId);
    }
    if (!handled) {
        runWasapiDuplex(requestedBackend == DriverBackend::WasapiExclusive, inputId, outputId);
    }

    if (mmcssHandle) AvRevertMmThreadCharacteristics(mmcssHandle);
    if (didInit) CoUninitialize();
}

std::unique_ptr<DesktopAudioDriver> createPlatformAudioDriver() {
    return std::make_unique<WasapiAsioDriver>();
}

} // namespace tabletalk::desktop

#endif // _WIN32
