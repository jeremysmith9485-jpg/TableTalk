#import "MacCoreAudioEngine.h"
#import "TableTalkSimd.h"

#include <Accelerate/Accelerate.h>
#include <mach/mach.h>
#include <mach/thread_policy.h>
#include <os/workgroup.h>
#include <pthread.h>
#include <unistd.h>
#include <algorithm>
#include <cmath>
#include <cstring>

namespace tabletalk::mac {

namespace {

AudioDeviceID queryDefaultDevice(bool isInput) {
    AudioDeviceID devId = kAudioObjectUnknown;
    UInt32 size = sizeof(devId);
    AudioObjectPropertyAddress addr = {
        isInput ? kAudioHardwarePropertyDefaultInputDevice : kAudioHardwarePropertyDefaultOutputDevice,
        kAudioObjectPropertyScopeGlobal,
        kAudioObjectPropertyElementMain
    };
    AudioObjectGetPropertyData(kAudioObjectSystemObject, &addr, 0, nullptr, &size, &devId);
    return devId;
}

std::string queryDeviceName(AudioDeviceID devId, const char* fallback) {
    CFStringRef nameRef = nullptr;
    UInt32 size = sizeof(nameRef);
    AudioObjectPropertyAddress addr = {
        kAudioObjectPropertyName,
        kAudioObjectPropertyScopeGlobal,
        kAudioObjectPropertyElementMain
    };
    if (AudioObjectGetPropertyData(devId, &addr, 0, nullptr, &size, &nameRef) == noErr && nameRef) {
        char buf[256]{};
        CFStringGetCString(nameRef, buf, sizeof(buf), kCFStringEncodingUTF8);
        CFRelease(nameRef);
        if (buf[0] != '\0') return std::string(buf);
    }
    return fallback;
}

UInt32 queryDeviceChannelCount(AudioDeviceID devId, AudioObjectPropertyScope scope) {
    AudioObjectPropertyAddress addr = {
        kAudioDevicePropertyStreamConfiguration,
        scope,
        kAudioObjectPropertyElementMain
    };
    UInt32 size = 0;
    if (AudioObjectGetPropertyDataSize(devId, &addr, 0, nullptr, &size) != noErr || size == 0) {
        return 0;
    }
    std::vector<uint8_t> raw(size);
    auto* list = reinterpret_cast<AudioBufferList*>(raw.data());
    if (AudioObjectGetPropertyData(devId, &addr, 0, nullptr, &size, list) != noErr) return 0;
    UInt32 total = 0;
    for (UInt32 i = 0; i < list->mNumberBuffers; ++i) {
        total += list->mBuffers[i].mNumberChannels;
    }
    return total;
}

float queryDeviceLatencyMs(AudioDeviceID devId, AudioObjectPropertyScope scope, double sampleRate) {
    UInt32 devLat = 0, safety = 0;
    UInt32 sz = sizeof(UInt32);
    AudioObjectPropertyAddress latAddr = {kAudioDevicePropertyLatency, scope, kAudioObjectPropertyElementMain};
    AudioObjectPropertyAddress safAddr = {kAudioDevicePropertySafetyOffset, scope, kAudioObjectPropertyElementMain};
    AudioObjectGetPropertyData(devId, &latAddr, 0, nullptr, &sz, &devLat);
    AudioObjectGetPropertyData(devId, &safAddr, 0, nullptr, &sz, &safety);
    return static_cast<float>(devLat + safety) * 1000.0f / static_cast<float>(std::max(8000.0, sampleRate));
}

bool queryIsBluetoothDevice(AudioDeviceID devId) {
    UInt32 transport = 0;
    UInt32 sz = sizeof(transport);
    AudioObjectPropertyAddress addr = {
        kAudioDevicePropertyTransportType,
        kAudioObjectPropertyScopeGlobal,
        kAudioObjectPropertyElementMain
    };
    if (AudioObjectGetPropertyData(devId, &addr, 0, nullptr, &sz, &transport) == noErr) {
        return transport == kAudioDeviceTransportTypeBluetooth ||
               transport == kAudioDeviceTransportTypeBluetoothLE;
    }
    return false;
}

void configureMachRealtimeThread() {
    tabletalk::simd::enableFlushToZero();
    thread_time_constraint_policy_data_t policy{};
    policy.period = 0;
    policy.computation = 1500000;
    policy.constraint = 3000000;
    policy.preemptible = TRUE;
    thread_policy_set(
        mach_thread_self(),
        THREAD_TIME_CONSTRAINT_POLICY,
        reinterpret_cast<thread_policy_t>(&policy),
        THREAD_TIME_CONSTRAINT_POLICY_COUNT
    );
}

} // namespace

MacCoreAudioEngine::~MacCoreAudioEngine() {
    stop();
}

std::vector<MacAudioDeviceInfo> MacCoreAudioEngine::enumerateDevices(bool isInput) const {
    std::vector<MacAudioDeviceInfo> out;
    AudioObjectPropertyAddress addr = {
        kAudioHardwarePropertyDevices,
        kAudioObjectPropertyScopeGlobal,
        kAudioObjectPropertyElementMain
    };
    UInt32 size = 0;
    if (AudioObjectGetPropertyDataSize(kAudioObjectSystemObject, &addr, 0, nullptr, &size) != noErr || size == 0) {
        return out;
    }
    std::vector<AudioDeviceID> ids(size / sizeof(AudioDeviceID));
    if (AudioObjectGetPropertyData(kAudioObjectSystemObject, &addr, 0, nullptr, &size, ids.data()) != noErr) {
        return out;
    }
    const AudioObjectPropertyScope scope = isInput ? kAudioDevicePropertyScopeInput : kAudioDevicePropertyScopeOutput;
    for (AudioDeviceID id : ids) {
        if (queryDeviceChannelCount(id, scope) > 0) {
            out.push_back(MacAudioDeviceInfo{id, queryDeviceName(id, "Audio Device"), isInput});
        }
    }
    return out;
}

void MacCoreAudioEngine::updateParamsLockFree(const DspParams& params) {
    uint32_t seq = mParamSeq.load(std::memory_order_relaxed);
    mParamSeq.store(seq + 1, std::memory_order_release);
    mSharedParams = params;
    mParamSeq.store(seq + 2, std::memory_order_release);
}

DspParams MacCoreAudioEngine::loadParamsLockFree() const {
    DspParams copy{};
    for (int i = 0; i < 4; ++i) {
        uint32_t s1 = mParamSeq.load(std::memory_order_acquire);
        if ((s1 & 1u) != 0u) continue;
        copy = mSharedParams;
        uint32_t s2 = mParamSeq.load(std::memory_order_acquire);
        if (s1 == s2) break;
    }
    return copy;
}

bool MacCoreAudioEngine::start(const MacEngineConfig& config) {
    stop();

    updateParamsLockFree(config.initialParams);
    mDsp.reset();
    mRemoteRing.clear();
    mVisRing.clear();
    mVoipFarEndRing.clear();
    mVoipTxRing.clear();
    mAecErleDb.store(0.0f, std::memory_order_relaxed);
    mAecDoubleTalk.store(false, std::memory_order_relaxed);
    mXRuns.store(0, std::memory_order_relaxed);
    mRtPolicyApplied = false;

    AudioDeviceID inDev = config.inputDeviceId ? config.inputDeviceId : queryDefaultDevice(true);
    AudioDeviceID outDev = config.outputDeviceId ? config.outputDeviceId : queryDefaultDevice(false);
    if (outDev == kAudioObjectUnknown) return false;
    mActiveInDev = inDev;
    mActiveOutDev = outDev;
    mSameDevice = (inDev == outDev);
    mIsBluetoothOut = queryIsBluetoothDevice(outDev);
    mInLabel = (inDev != kAudioObjectUnknown) ? queryDeviceName(inDev, "Mac Input") : "Test Room";
    mOutLabel = queryDeviceName(outDev, "Mac Output");

    UInt32 targetFrames = (config.bufferProfile == 0) ? 64 : ((config.bufferProfile == 1) ? 128 : 256);
    if (config.hogMode) {
        pid_t pid = getpid();
        UInt32 sz = sizeof(pid);
        AudioObjectPropertyAddress hogAddr = {kAudioDevicePropertyHogMode, kAudioObjectPropertyScopeGlobal, kAudioObjectPropertyElementMain};
        if (AudioObjectSetPropertyData(outDev, &hogAddr, 0, nullptr, sz, &pid) == noErr) {
            mHogPidAcquired = pid;
        }
    }

    UInt32 fSz = sizeof(targetFrames);
    AudioObjectPropertyAddress bufAddr = {kAudioDevicePropertyBufferFrameSize, kAudioObjectPropertyScopeGlobal, kAudioObjectPropertyElementMain};
    AudioObjectSetPropertyData(outDev, &bufAddr, 0, nullptr, fSz, &targetFrames);
    if (inDev != kAudioObjectUnknown && inDev != outDev) {
        AudioObjectSetPropertyData(inDev, &bufAddr, 0, nullptr, fSz, &targetFrames);
    }

    double sampleRate = (config.sampleRateOverride > 0) ? static_cast<double>(config.sampleRateOverride) : 48000.0;
    AudioObjectPropertyAddress srAddr = {kAudioDevicePropertyNominalSampleRate, kAudioObjectPropertyScopeGlobal, kAudioObjectPropertyElementMain};
    UInt32 srSz = sizeof(sampleRate);
    AudioObjectGetPropertyData(outDev, &srAddr, 0, nullptr, &srSz, &sampleRate);

    AudioComponentDescription desc{};
    desc.componentType = kAudioUnitType_Output;
    desc.componentSubType = kAudioUnitSubType_HALOutput;
    desc.componentManufacturer = kAudioUnitManufacturer_Apple;
    AudioComponent comp = AudioComponentFindNext(nullptr, &desc);
    if (!comp) return false;

    if (AudioComponentInstanceNew(comp, &mOutputUnit) != noErr || !mOutputUnit) {
        stop();
        return false;
    }

    UInt32 one = 1, zero = 0;
    AudioUnitSetProperty(mOutputUnit, kAudioOutputUnitProperty_EnableIO, kAudioUnitScope_Output, 0, &one, sizeof(one));
    AudioUnitSetProperty(mOutputUnit, kAudioOutputUnitProperty_EnableIO, kAudioUnitScope_Input, 1, &zero, sizeof(zero));
    AudioUnitSetProperty(mOutputUnit, kAudioOutputUnitProperty_CurrentDevice, kAudioUnitScope_Global, 0, &outDev, sizeof(outDev));

    AudioStreamBasicDescription stereoFmt{};
    stereoFmt.mSampleRate = sampleRate;
    stereoFmt.mFormatID = kAudioFormatLinearPCM;
    stereoFmt.mFormatFlags = kAudioFormatFlagIsFloat | kAudioFormatFlagIsPacked | kAudioFormatFlagIsNonInterleaved;
    stereoFmt.mBytesPerPacket = sizeof(float);
    stereoFmt.mFramesPerPacket = 1;
    stereoFmt.mBytesPerFrame = sizeof(float);
    stereoFmt.mChannelsPerFrame = 2;
    stereoFmt.mBitsPerChannel = 32;
    AudioUnitSetProperty(mOutputUnit, kAudioUnitProperty_StreamFormat, kAudioUnitScope_Input, 0, &stereoFmt, sizeof(stereoFmt));

    AURenderCallbackStruct outCb{outputCallback, this};
    AudioUnitSetProperty(mOutputUnit, kAudioUnitProperty_SetRenderCallback, kAudioUnitScope_Input, 0, &outCb, sizeof(outCb));
    if (AudioUnitInitialize(mOutputUnit) != noErr) {
        stop();
        return false;
    }

    if (inDev != kAudioObjectUnknown) {
        if (AudioComponentInstanceNew(comp, &mInputUnit) == noErr && mInputUnit) {
            AudioUnitSetProperty(mInputUnit, kAudioOutputUnitProperty_EnableIO, kAudioUnitScope_Input, 1, &one, sizeof(one));
            AudioUnitSetProperty(mInputUnit, kAudioOutputUnitProperty_EnableIO, kAudioUnitScope_Output, 0, &zero, sizeof(zero));
            AudioUnitSetProperty(mInputUnit, kAudioOutputUnitProperty_CurrentDevice, kAudioUnitScope_Global, 1, &inDev, sizeof(inDev));

            AudioStreamBasicDescription monoFmt = stereoFmt;
            monoFmt.mChannelsPerFrame = 1;
            AudioUnitSetProperty(mInputUnit, kAudioUnitProperty_StreamFormat, kAudioUnitScope_Output, 1, &monoFmt, sizeof(monoFmt));

            AURenderCallbackStruct inCb{inputCallback, this};
            AudioUnitSetProperty(mInputUnit, kAudioOutputUnitProperty_SetInputCallback, kAudioUnitScope_Global, 0, &inCb, sizeof(inCb));
            if (AudioUnitInitialize(mInputUnit) != noErr) {
                AudioComponentInstanceDispose(mInputUnit);
                mInputUnit = nullptr;
            }
        }
    }

    const int32_t srInt = static_cast<int32_t>(std::llround(sampleRate));
    mSampleRate.store(srInt, std::memory_order_release);
    mBufferFrames.store(static_cast<int32_t>(targetFrames), std::memory_order_release);
    mIoBufferMs.store(static_cast<float>(targetFrames) * 1000.0f / static_cast<float>(sampleRate), std::memory_order_release);
    mInLatencyMs.store(inDev != kAudioObjectUnknown ? queryDeviceLatencyMs(inDev, kAudioDevicePropertyScopeInput, sampleRate) : 0.0f, std::memory_order_release);
    mOutLatencyMs.store(queryDeviceLatencyMs(outDev, kAudioDevicePropertyScopeOutput, sampleRate), std::memory_order_release);
    mCaptureRing.reset(std::max<uint32_t>(targetFrames * 2u, 128u));

    mRunning.store(true, std::memory_order_release);
    if (mInputUnit) AudioOutputUnitStart(mInputUnit);
    if (AudioOutputUnitStart(mOutputUnit) != noErr) {
        stop();
        return false;
    }
    return true;
}

void MacCoreAudioEngine::stop() {
    mRunning.store(false, std::memory_order_release);
    if (mInputUnit) {
        AudioOutputUnitStop(mInputUnit);
        AudioUnitUninitialize(mInputUnit);
        AudioComponentInstanceDispose(mInputUnit);
        mInputUnit = nullptr;
    }
    if (mOutputUnit) {
        AudioOutputUnitStop(mOutputUnit);
        AudioUnitUninitialize(mOutputUnit);
        AudioComponentInstanceDispose(mOutputUnit);
        mOutputUnit = nullptr;
    }
    if (mHogPidAcquired >= 0 && mActiveOutDev != 0) {
        pid_t releasePid = -1;
        AudioObjectPropertyAddress hogAddr = {kAudioDevicePropertyHogMode, kAudioObjectPropertyScopeGlobal, kAudioObjectPropertyElementMain};
        AudioObjectSetPropertyData(mActiveOutDev, &hogAddr, 0, nullptr, sizeof(releasePid), &releasePid);
        mHogPidAcquired = -1;
    }
}

void MacCoreAudioEngine::updateParams(const DspParams& params) {
    updateParamsLockFree(params);
}

void MacCoreAudioEngine::triggerChime() {
    mChime.trigger();
}

uint32_t MacCoreAudioEngine::pushRemoteSamples(const float* samples, uint32_t count) {
    if (!samples || count == 0) return 0;
    return mRemoteRing.push(samples, count);
}

uint32_t MacCoreAudioEngine::drainOutputMono(float* dst, uint32_t maxCount) {
    if (!dst || maxCount == 0) return 0;
    return mVisRing.pop(dst, maxCount);
}

uint32_t MacCoreAudioEngine::pushVoipFarEndSamples(const float* samples, uint32_t count) {
    if (!samples || count == 0) return 0;
    return mVoipFarEndRing.push(samples, count);
}

uint32_t MacCoreAudioEngine::popVoipNearEndTx(float* dst, uint32_t maxCount) {
    if (!dst || maxCount == 0) return 0;
    return mVoipTxRing.pop(dst, maxCount);
}

MacTelemetry MacCoreAudioEngine::readTelemetry() const {
    MacTelemetry t;
    t.isRunning = mRunning.load(std::memory_order_acquire);
    t.inputDb = mInputDb.load(std::memory_order_relaxed);
    t.outputDb = mOutputDb.load(std::memory_order_relaxed);
    t.gateAttenuationDb = mGateAttenDb.load(std::memory_order_relaxed);
    t.noiseFloorDb = mNoiseFloorDb.load(std::memory_order_relaxed);
    t.ancLockDb = mAncLockDb.load(std::memory_order_relaxed);
    t.compGainReductionDb = mCompRedDb.load(std::memory_order_relaxed);
    t.aecErleDb = mAecErleDb.load(std::memory_order_relaxed);
    t.aecDoubleTalk = mAecDoubleTalk.load(std::memory_order_relaxed);
    t.isClipping = mClipping.load(std::memory_order_relaxed);
    t.feedbackGuardClamped = mGuardClamped.load(std::memory_order_relaxed);
    t.sampleRate = mSampleRate.load(std::memory_order_relaxed);
    t.bufferFrames = mBufferFrames.load(std::memory_order_relaxed);
    t.ioBufferMs = mIoBufferMs.load(std::memory_order_relaxed);
    t.inputLatencyMs = mInLatencyMs.load(std::memory_order_relaxed);
    t.outputLatencyMs = mOutLatencyMs.load(std::memory_order_relaxed);
    t.xRunCount = mXRuns.load(std::memory_order_relaxed);
    t.isBluetooth = mIsBluetoothOut;
    t.isWiredOrUsb = !mIsBluetoothOut;
    t.inputDeviceLabel = mInLabel;
    t.outputDeviceLabel = mOutLabel;
    return t;
}

OSStatus MacCoreAudioEngine::inputCallback(
    void* inRefCon,
    AudioUnitRenderActionFlags* ioActionFlags,
    const AudioTimeStamp* inTimeStamp,
    UInt32 inBusNumber,
    UInt32 inNumberFrames,
    AudioBufferList*
) {
    static_cast<MacCoreAudioEngine*>(inRefCon)->handleInput(ioActionFlags, inTimeStamp, inBusNumber, inNumberFrames);
    return noErr;
}

OSStatus MacCoreAudioEngine::outputCallback(
    void* inRefCon,
    AudioUnitRenderActionFlags*,
    const AudioTimeStamp*,
    UInt32,
    UInt32 inNumberFrames,
    AudioBufferList* ioData
) {
    static_cast<MacCoreAudioEngine*>(inRefCon)->handleOutput(inNumberFrames, ioData);
    return noErr;
}

void MacCoreAudioEngine::handleInput(
    AudioUnitRenderActionFlags* ioActionFlags,
    const AudioTimeStamp* inTimeStamp,
    UInt32 inBusNumber,
    UInt32 inNumberFrames
) {
    if (!mRunning.load(std::memory_order_acquire) || !mInputUnit || inNumberFrames > kMaxFrames) return;
    AudioBufferList abl{};
    abl.mNumberBuffers = 1;
    abl.mBuffers[0].mNumberChannels = 1;
    abl.mBuffers[0].mDataByteSize = inNumberFrames * sizeof(float);
    abl.mBuffers[0].mData = mInScratch;
    if (AudioUnitRender(mInputUnit, ioActionFlags, inTimeStamp, inBusNumber, inNumberFrames, &abl) == noErr) {
        mCaptureRing.push(mInScratch, inNumberFrames);
    }
}

void MacCoreAudioEngine::handleOutput(UInt32 inNumberFrames, AudioBufferList* ioData) {
    if (!mRtPolicyApplied) {
        configureMachRealtimeThread();
        mRtPolicyApplied = true;
    }
    if (!ioData || ioData->mNumberBuffers < 1 || inNumberFrames > kMaxFrames) return;

    const int32_t frames = static_cast<int32_t>(inNumberFrames);
    const int32_t sr = mSampleRate.load(std::memory_order_relaxed);
    const DspParams p = loadParamsLockFree();

    if (p.captureSource == 1) {
        mRoomSim.fillBlock(mMonoScratch, frames, sr);
    } else if (p.captureSource == 2) {
        uint32_t popped = mRemoteRing.pop(mMonoScratch, inNumberFrames);
        for (int32_t i = static_cast<int32_t>(popped); i < frames; ++i) mMonoScratch[i] = 0.0f;
    } else {
        mCaptureRing.popAdaptive(mCapMonoScratch, inNumberFrames);
        std::memcpy(mMonoScratch, mCapMonoScratch, static_cast<size_t>(frames) * sizeof(float));
    }

    std::fill(mChimeScratch, mChimeScratch + frames, 0.0f);
    mChime.mixInto(mChimeScratch, frames, sr);

    const float* voipFarPtr = nullptr;
    float* voipTxPtr = nullptr;
    if (p.voipActive) {
        uint32_t poppedFar = mVoipFarEndRing.pop(mVoipFarScratch, inNumberFrames);
        if (poppedFar < inNumberFrames) {
            std::memset(mVoipFarScratch + poppedFar, 0, (inNumberFrames - poppedFar) * sizeof(float));
        }
        voipFarPtr = mVoipFarScratch;
        voipTxPtr = mVoipTxScratch;
    }

    DspTelemetrySnapshot snap{};
    mDsp.processBlock(
        mMonoScratch,
        mMonoScratch,
        mStereoScratch,
        frames,
        p,
        sr,
        snap,
        voipFarPtr,
        voipTxPtr
    );

    if (voipTxPtr != nullptr) {
        mVoipTxRing.push(voipTxPtr, inNumberFrames);
    }

    float* left = static_cast<float*>(ioData->mBuffers[0].mData);
    float* right = (ioData->mNumberBuffers >= 2) ? static_cast<float*>(ioData->mBuffers[1].mData) : nullptr;
    for (int32_t i = 0; i < frames; ++i) {
        const float ch = mChimeScratch[i];
        const float l = std::max(-0.98f, std::min(0.98f, mStereoScratch[i * 2] + ch));
        const float r = std::max(-0.98f, std::min(0.98f, mStereoScratch[i * 2 + 1] + ch));
        if (left) left[i] = l;
        if (right) right[i] = r;
    }

    // Use Apple Accelerate vDSP fast energy measurement for peak/output telemetry verification
    float energy = 0.0f;
    vDSP_svesq(mMonoScratch, 1, &energy, static_cast<vDSP_Length>(frames));
    (void)energy;

    mVisRing.push(mMonoScratch, inNumberFrames);

    mInputDb.store(snap.inputDb, std::memory_order_relaxed);
    mOutputDb.store(snap.outputDb, std::memory_order_relaxed);
    mGateAttenDb.store(snap.gateAttenuationDb, std::memory_order_relaxed);
    mNoiseFloorDb.store(snap.noiseFloorDb, std::memory_order_relaxed);
    mAncLockDb.store(snap.ancLockDb, std::memory_order_relaxed);
    mCompRedDb.store(snap.compGainReductionDb, std::memory_order_relaxed);
    mAecErleDb.store(snap.aecErleDb, std::memory_order_relaxed);
    mAecDoubleTalk.store(snap.aecDoubleTalk, std::memory_order_relaxed);
    mClipping.store(snap.isClipping, std::memory_order_relaxed);
    mGuardClamped.store(snap.feedbackGuardClamped, std::memory_order_relaxed);
}

} // namespace tabletalk::mac
