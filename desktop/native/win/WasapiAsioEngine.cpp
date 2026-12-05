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
    }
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
    std::lock_guard<std::mutex> lock(mParamMutex);
    mParams = params;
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

    auto setRawProps = [](IAudioClient* client) {
        IAudioClient2* c2 = nullptr;
        if (SUCCEEDED(client->QueryInterface(__uuidof(IAudioClient2), reinterpret_cast<void**>(&c2))) && c2) {
            AudioClientProperties props{};
            props.cbSize = sizeof(AudioClientProperties);
            props.bIsOffload = FALSE;
            props.eCategory = AudioCategory_Communications;
            // 0x1 = AUDCLNT_STREAMOPTIONS_RAW, 0x2 = AUDCLNT_STREAMOPTIONS_MATCH_FORMAT
            props.Options = static_cast<AUDCLNT_STREAMOPTIONS>(0x1 | 0x2);
            if (FAILED(c2->SetClientProperties(&props))) {
                props.Options = AUDCLNT_STREAMOPTIONS_NONE;
                c2->SetClientProperties(&props);
            }
            safeRelease(c2);
        }
    };

    if (!exclusivePreferred) {
        setRawProps(renClient);
        setRawProps(capClient);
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
    mSampleRate.store(sampleRate, std::memory_order_release);

    HANDLE renEvent = CreateEventW(nullptr, FALSE, FALSE, nullptr);
    HANDLE capEvent = CreateEventW(nullptr, FALSE, FALSE, nullptr);

    bool isExclusive = false;
    UINT32 renBufFrames = 0;
    UINT32 capBufFrames = 0;
    UINT32 renMinPeriod = 0;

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
        bool usedLowLatency3 = false;
        if (renClient3) {
            UINT32 defP = 0, fundP = 0, minP = 0, maxP = 0;
            if (SUCCEEDED(renClient3->GetSharedModeEnginePeriod(renFmt, &defP, &fundP, &minP, &maxP)) && minP > 0) {
                renMinPeriod = minP;
                hrRen = renClient3->InitializeSharedAudioStream(
                    AUDCLNT_STREAMFLAGS_EVENTCALLBACK,
                    minP,
                    renFmt,
                    nullptr
                );
                usedLowLatency3 = SUCCEEDED(hrRen);
            }
        }
        if (!usedLowLatency3) {
            hrRen = renClient->Initialize(
                AUDCLNT_SHAREMODE_SHARED,
                AUDCLNT_STREAMFLAGS_EVENTCALLBACK,
                0, 0, renFmt, nullptr
            );
        }

        bool capLowLatency3 = false;
        if (capClient3) {
            UINT32 defP = 0, fundP = 0, minP = 0, maxP = 0;
            if (SUCCEEDED(capClient3->GetSharedModeEnginePeriod(capFmt, &defP, &fundP, &minP, &maxP)) && minP > 0) {
                hrCap = capClient3->InitializeSharedAudioStream(
                    AUDCLNT_STREAMFLAGS_EVENTCALLBACK,
                    minP,
                    capFmt,
                    nullptr
                );
                capLowLatency3 = SUCCEEDED(hrCap);
            }
        }
        if (!capLowLatency3) {
            hrCap = capClient->Initialize(
                AUDCLNT_SHAREMODE_SHARED,
                AUDCLNT_STREAMFLAGS_EVENTCALLBACK,
                0, 0, capFmt, nullptr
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

    const uint32_t burst = (renMinPeriod > 0) ? renMinPeriod : std::max<uint32_t>(64u, renBufFrames / 2u);
    mHardwareBurstFrames.store(static_cast<int32_t>(burst), std::memory_order_release);
    mBufferFrames.store(static_cast<int32_t>(renBufFrames), std::memory_order_release);
    mCaptureRing.reset(std::max<uint32_t>(burst * 2u, 192u));

    REFERENCE_TIME renLatHns = 0, capLatHns = 0;
    renClient->GetStreamLatency(&renLatHns);
    capClient->GetStreamLatency(&capLatHns);
    const float hwMs = static_cast<float>(renLatHns + capLatHns) / 10000.0f +
        (static_cast<float>(burst) * 1000.0f / static_cast<float>(sampleRate));
    mMeasuredHwLatencyMs.store(hwMs, std::memory_order_release);

    {
        std::lock_guard<std::mutex> lock(mMetaMutex);
        mBackendLabel = isExclusive ? "WASAPI Exclusive RT" : "WASAPI Shared Low-Latency Raw";
    }

    // Prime initial silence on render before Start()
    BYTE* initData = nullptr;
    if (SUCCEEDED(renderSvc->GetBuffer(renBufFrames, &initData)) && initData) {
        std::memset(initData, 0, static_cast<size_t>(renBufFrames) * renFmt->nBlockAlign);
        renderSvc->ReleaseBuffer(renBufFrames, 0);
    }

    capClient->Start();
    renClient->Start();

    std::vector<float> capTempMono(4096);
    std::vector<float> adaptiveCap(4096);
    mStereoOutScratch.resize(8192);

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
            mCaptureRing.push(capTempMono.data(), numCap);
            captureSvc->ReleaseBuffer(numCap);
        }

        // Fill all writable render frames
        UINT32 padding = 0;
        if (SUCCEEDED(renClient->GetCurrentPadding(&padding))) {
            const UINT32 availWrite = isExclusive ? renBufFrames : (renBufFrames - padding);
            if (availWrite > 0) {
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
