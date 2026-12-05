#import "CoreAudioEngine.h"
#import <AVFoundation/AVFoundation.h>
#include <algorithm>
#include <cmath>
#include <cstring>

namespace tabletalk::ios {

CoreAudioEngine::~CoreAudioEngine() {
    stop();
}

void CoreAudioEngine::updateParams(const DspParams& params) {
    const uint32_t seq = mParamSeq.load(std::memory_order_relaxed);
    mParamSeq.store(seq + 1u, std::memory_order_release);
    mStagingParams = params;
    mParamSeq.store(seq + 2u, std::memory_order_release);
}

DspParams CoreAudioEngine::loadParamsLockFree() const {
    DspParams copy{};
    for (int attempt = 0; attempt < 8; ++attempt) {
        const uint32_t s1 = mParamSeq.load(std::memory_order_acquire);
        if ((s1 & 1u) != 0u) {
            continue;
        }
        copy = mStagingParams;
        std::atomic_thread_fence(std::memory_order_acquire);
        const uint32_t s2 = mParamSeq.load(std::memory_order_relaxed);
        if (s1 == s2) {
            return copy;
        }
    }
    return copy;
}

void CoreAudioEngine::triggerChime() {
    mChime.trigger();
}

uint32_t CoreAudioEngine::pushRemoteSamples(const float* samples, uint32_t count) {
    if (!samples || count == 0) return 0;
    return mRemoteInputRing.push(samples, count);
}

uint32_t CoreAudioEngine::drainOutputMono(float* dst, uint32_t maxCount) {
    if (!dst || maxCount == 0) return 0;
    return mOutputVisRing.pop(dst, maxCount);
}

uint32_t CoreAudioEngine::pushVoipFarEndSamples(const float* samples, uint32_t count) {
    if (!samples || count == 0) return 0;
    return mVoipFarEndRing.push(samples, count);
}

uint32_t CoreAudioEngine::popVoipNearEndTx(float* dst, uint32_t maxCount) {
    if (!dst || maxCount == 0) return 0;
    return mVoipTxRing.pop(dst, maxCount);
}

void CoreAudioEngine::setSampleRateAndRouteInfo(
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
) {
    mConfiguredSampleRate.store(sampleRate, std::memory_order_release);
    mConfiguredBufferFrames.store(bufferFrames, std::memory_order_release);
    mIoBufferMs.store(ioBufferMs, std::memory_order_relaxed);
    mInputLatencyMs.store(inputLatencyMs, std::memory_order_relaxed);
    mOutputLatencyMs.store(outputLatencyMs, std::memory_order_relaxed);
    mIsWiredOrUsb.store(isWiredOrUsb, std::memory_order_relaxed);
    mIsBluetooth.store(isBluetooth, std::memory_order_relaxed);
    mIsBtSco.store(isBtSco, std::memory_order_relaxed);
    mIsSpeaker.store(isSpeaker, std::memory_order_relaxed);
    mBuiltInMicLocked.store(builtInMicLocked, std::memory_order_relaxed);
}

EngineTelemetry CoreAudioEngine::readTelemetry() const {
    EngineTelemetry t{};
    t.isRunning = mRunning.load(std::memory_order_acquire);
    t.inputDb = mInputDb.load(std::memory_order_relaxed);
    t.outputDb = mOutputDb.load(std::memory_order_relaxed);
    t.gateAttenuationDb = mGateAttenDb.load(std::memory_order_relaxed);
    t.noiseFloorDb = mNoiseFloorDb.load(std::memory_order_relaxed);
    t.ancLockDb = mAncLockDb.load(std::memory_order_relaxed);
    t.compGainReductionDb = mCompRedDb.load(std::memory_order_relaxed);
    t.aecErleDb = mAecErleDb.load(std::memory_order_relaxed);
    t.aecDoubleTalk = mAecDoubleTalk.load(std::memory_order_relaxed);
    t.isClipping = mIsClipping.load(std::memory_order_relaxed);
    t.feedbackGuardClamped = mFeedbackGuardClamped.load(std::memory_order_relaxed);

    t.sampleRate = mConfiguredSampleRate.load(std::memory_order_acquire);
    t.bufferFrames = mConfiguredBufferFrames.load(std::memory_order_acquire);
    t.ioBufferMs = mIoBufferMs.load(std::memory_order_relaxed);
    t.inputLatencyMs = mInputLatencyMs.load(std::memory_order_relaxed);
    t.outputLatencyMs = mOutputLatencyMs.load(std::memory_order_relaxed);
    t.xRunCount = mXRunCount.load(std::memory_order_relaxed);

    t.isWiredOrUsb = mIsWiredOrUsb.load(std::memory_order_relaxed);
    t.isBluetooth = mIsBluetooth.load(std::memory_order_relaxed);
    t.isBtSco = mIsBtSco.load(std::memory_order_relaxed);
    t.isSpeaker = mIsSpeaker.load(std::memory_order_relaxed);
    t.builtInMicLocked = mBuiltInMicLocked.load(std::memory_order_relaxed);
    return t;
}

bool CoreAudioEngine::start(const EngineStartConfig& config) {
    stop();

    @autoreleasepool {
        AVAudioSession* session = [AVAudioSession sharedInstance];
        NSError* error = nil;

        const bool isKaraoke = (config.initialParams.processingMode == 3);
        AVAudioSessionCategoryOptions options = AVAudioSessionCategoryOptionDefaultToSpeaker;
        if (isKaraoke) {
            options |= AVAudioSessionCategoryOptionMixWithOthers;
        }
        if (config.btRouteProfile == 2) { // BT SCO Low-Lag (HFP)
            options |= AVAudioSessionCategoryOptionAllowBluetooth;
        } else {
            options |= AVAudioSessionCategoryOptionAllowBluetoothA2DP;
        }

        NSString* mode = (config.micCaptureProfile == 1)
            ? AVAudioSessionModeVoiceChat
            : AVAudioSessionModeMeasurement;

        if (![session setCategory:AVAudioSessionCategoryPlayAndRecord
                             mode:mode
                          options:options
                            error:&error]) {
            NSLog(@"TableTalk CoreAudio: setCategory failed: %@", error);
            return false;
        }

        const double targetRate = (config.sampleRateOverride > 0)
            ? static_cast<double>(config.sampleRateOverride)
            : 48000.0;
        [session setPreferredSampleRate:targetRate error:nil];

        int32_t targetFrames = config.manualBufferFrames;
        if (targetFrames <= 0) {
            if (config.bufferProfile == 1) targetFrames = 256;
            else if (config.bufferProfile == 2) targetFrames = 512;
            else targetFrames = 128;
        }
        const NSTimeInterval preferredDuration = static_cast<double>(targetFrames) / targetRate;
        [session setPreferredIOBufferDuration:preferredDuration error:nil];

        if (![session setActive:YES error:&error]) {
            NSLog(@"TableTalk CoreAudio: setActive failed: %@", error);
            return false;
        }

        // Lock capture to the built-in iPhone tabletop microphone when requested so
        // plugging in USB-C/Lightning earbuds or Bluetooth headsets doesn't steal the mic
        // and cause headset acoustic feedback squeaks.
        bool builtInMicLocked = false;
        if (config.lockBuiltInMic) {
            for (AVAudioSessionPortDescription* port in session.availableInputs) {
                if ([port.portType isEqualToString:AVAudioSessionPortBuiltInMic]) {
                    if ([session setPreferredInput:port error:nil]) {
                        builtInMicLocked = true;
                    }
                    break;
                }
            }
        }

        AVAudioSessionRouteDescription* route = session.currentRoute;
        bool isWiredOrUsb = false;
        bool isBluetooth = false;
        bool isBtSco = false;
        bool isSpeaker = false;

        for (AVAudioSessionPortDescription* outPort in route.outputs) {
            NSString* type = outPort.portType;
            if ([type isEqualToString:AVAudioSessionPortHeadphones] ||
                [type isEqualToString:AVAudioSessionPortUSBAudio] ||
                [type isEqualToString:AVAudioSessionPortLineOut]) {
                isWiredOrUsb = true;
            } else if ([type isEqualToString:AVAudioSessionPortBluetoothA2DP] ||
                       [type isEqualToString:AVAudioSessionPortBluetoothLE]) {
                isBluetooth = true;
            } else if ([type isEqualToString:AVAudioSessionPortBluetoothHFP]) {
                isBluetooth = true;
                isBtSco = true;
            } else if ([type isEqualToString:AVAudioSessionPortBuiltInSpeaker]) {
                isSpeaker = true;
            }
        }

        const double actualRateDouble = session.sampleRate > 0.0 ? session.sampleRate : 48000.0;
        const int32_t actualRate = static_cast<int32_t>(std::llround(actualRateDouble));
        const float ioBufferMs = static_cast<float>(session.IOBufferDuration * 1000.0);
        const int32_t actualFrames = std::max<int32_t>(
            32,
            static_cast<int32_t>(std::llround(session.IOBufferDuration * actualRateDouble))
        );
        const float inputLatencyMs = static_cast<float>(session.inputLatency * 1000.0);
        const float outputLatencyMs = static_cast<float>(session.outputLatency * 1000.0);

        DspParams effectiveParams = config.initialParams;
        if (isSpeaker) {
            effectiveParams.feedbackGuardActive = true;
        }
        effectiveParams.scoMode = isBtSco;
        updateParams(effectiveParams);

        setSampleRateAndRouteInfo(
            actualRate,
            actualFrames,
            ioBufferMs,
            inputLatencyMs,
            outputLatencyMs,
            isWiredOrUsb,
            isBluetooth,
            isBtSco,
            isSpeaker,
            builtInMicLocked
        );

        AudioComponentDescription desc{};
        desc.componentType = kAudioUnitType_Output;
        desc.componentSubType = kAudioUnitSubType_RemoteIO;
        desc.componentManufacturer = kAudioUnitManufacturer_Apple;

        AudioComponent comp = AudioComponentFindNext(nullptr, &desc);
        if (!comp) {
            NSLog(@"TableTalk CoreAudio: RemoteIO component not found.");
            return false;
        }

        OSStatus st = AudioComponentInstanceNew(comp, &mAudioUnit);
        if (st != noErr || !mAudioUnit) {
            NSLog(@"TableTalk CoreAudio: AudioComponentInstanceNew error %d", static_cast<int>(st));
            mAudioUnit = nullptr;
            return false;
        }

        UInt32 enableFlag = 1;
        // Enable recording input on Bus 1 (Microphone)
        st = AudioUnitSetProperty(
            mAudioUnit,
            kAudioOutputUnitProperty_EnableIO,
            kAudioUnitScope_Input,
            1,
            &enableFlag,
            sizeof(enableFlag)
        );
        if (st != noErr) {
            NSLog(@"TableTalk CoreAudio: Enable input bus 1 error %d", static_cast<int>(st));
            stop();
            return false;
        }

        // Enable playback output on Bus 0 (Headphones / Speaker)
        st = AudioUnitSetProperty(
            mAudioUnit,
            kAudioOutputUnitProperty_EnableIO,
            kAudioUnitScope_Output,
            0,
            &enableFlag,
            sizeof(enableFlag)
        );
        if (st != noErr) {
            NSLog(@"TableTalk CoreAudio: Enable output bus 0 error %d", static_cast<int>(st));
            stop();
            return false;
        }

        // Non-interleaved 32-bit float canonical linear PCM at native hardware rate
        AudioStreamBasicDescription monoFormat{};
        monoFormat.mSampleRate = actualRateDouble;
        monoFormat.mFormatID = kAudioFormatLinearPCM;
        monoFormat.mFormatFlags = kAudioFormatFlagIsFloat | kAudioFormatFlagIsNonInterleaved | kAudioFormatFlagIsPacked;
        monoFormat.mFramesPerPacket = 1;
        monoFormat.mChannelsPerFrame = 1;
        monoFormat.mBitsPerChannel = 32;
        monoFormat.mBytesPerFrame = sizeof(float);
        monoFormat.mBytesPerPacket = sizeof(float);

        st = AudioUnitSetProperty(
            mAudioUnit,
            kAudioUnitProperty_StreamFormat,
            kAudioUnitScope_Output,
            1,
            &monoFormat,
            sizeof(monoFormat)
        );
        if (st != noErr) {
            NSLog(@"TableTalk CoreAudio: Set Bus 1 stream format error %d", static_cast<int>(st));
            stop();
            return false;
        }

        AudioStreamBasicDescription stereoFormat = monoFormat;
        stereoFormat.mChannelsPerFrame = 2;

        st = AudioUnitSetProperty(
            mAudioUnit,
            kAudioUnitProperty_StreamFormat,
            kAudioUnitScope_Input,
            0,
            &stereoFormat,
            sizeof(stereoFormat)
        );
        if (st != noErr) {
            NSLog(@"TableTalk CoreAudio: Set Bus 0 stream format error %d", static_cast<int>(st));
            stop();
            return false;
        }

        UInt32 maxFrames = kMaxFrames;
        AudioUnitSetProperty(
            mAudioUnit,
            kAudioUnitProperty_MaximumFramesPerSlice,
            kAudioUnitScope_Global,
            0,
            &maxFrames,
            sizeof(maxFrames)
        );

        AURenderCallbackStruct cb{};
        cb.inputProc = &CoreAudioEngine::renderCallback;
        cb.inputProcRefCon = this;

        st = AudioUnitSetProperty(
            mAudioUnit,
            kAudioUnitProperty_SetRenderCallback,
            kAudioUnitScope_Input,
            0,
            &cb,
            sizeof(cb)
        );
        if (st != noErr) {
            NSLog(@"TableTalk CoreAudio: SetRenderCallback error %d", static_cast<int>(st));
            stop();
            return false;
        }

        mDsp.reset();
        mRemoteInputRing.clear();
        mOutputVisRing.clear();
        mVoipFarEndRing.clear();
        mVoipTxRing.clear();
        mAecErleDb.store(0.0f, std::memory_order_relaxed);
        mAecDoubleTalk.store(false, std::memory_order_relaxed);
        mXRunCount.store(0, std::memory_order_relaxed);

        st = AudioUnitInitialize(mAudioUnit);
        if (st != noErr) {
            NSLog(@"TableTalk CoreAudio: AudioUnitInitialize error %d", static_cast<int>(st));
            stop();
            return false;
        }

        mRunning.store(true, std::memory_order_release);
        st = AudioOutputUnitStart(mAudioUnit);
        if (st != noErr) {
            NSLog(@"TableTalk CoreAudio: AudioOutputUnitStart error %d", static_cast<int>(st));
            stop();
            return false;
        }

        return true;
    }
}

void CoreAudioEngine::stop() {
    mRunning.store(false, std::memory_order_release);
    if (mAudioUnit) {
        AudioOutputUnitStop(mAudioUnit);
        AudioUnitUninitialize(mAudioUnit);
        AudioComponentInstanceDispose(mAudioUnit);
        mAudioUnit = nullptr;
    }
    mInputDb.store(-85.0f, std::memory_order_relaxed);
    mOutputDb.store(-85.0f, std::memory_order_relaxed);
    mGateAttenDb.store(0.0f, std::memory_order_relaxed);
    mIsClipping.store(false, std::memory_order_relaxed);
    mFeedbackGuardClamped.store(false, std::memory_order_relaxed);
}

OSStatus CoreAudioEngine::renderCallback(
    void* inRefCon,
    AudioUnitRenderActionFlags* ioActionFlags,
    const AudioTimeStamp* inTimeStamp,
    UInt32 inBusNumber,
    UInt32 inNumberFrames,
    AudioBufferList* ioData
) {
    (void)inBusNumber;
    auto* engine = static_cast<CoreAudioEngine*>(inRefCon);
    if (!engine) return noErr;
    return engine->handleRender(ioActionFlags, inTimeStamp, inNumberFrames, ioData);
}

OSStatus CoreAudioEngine::handleRender(
    AudioUnitRenderActionFlags* ioActionFlags,
    const AudioTimeStamp* inTimeStamp,
    UInt32 inNumberFrames,
    AudioBufferList* ioData
) {
    (void)ioActionFlags;
    if (!ioData || ioData->mNumberBuffers == 0) {
        return noErr;
    }

    const uint32_t frames = (inNumberFrames <= kMaxFrames) ? inNumberFrames : kMaxFrames;
    if (inNumberFrames > kMaxFrames) {
        mXRunCount.fetch_add(1, std::memory_order_relaxed);
    }

    if (!mRunning.load(std::memory_order_acquire) || !mAudioUnit) {
        for (UInt32 b = 0; b < ioData->mNumberBuffers; ++b) {
            if (ioData->mBuffers[b].mData && ioData->mBuffers[b].mDataByteSize > 0) {
                std::memset(ioData->mBuffers[b].mData, 0, ioData->mBuffers[b].mDataByteSize);
            }
        }
        return noErr;
    }

    const DspParams params = loadParamsLockFree();
    const int32_t sampleRate = mConfiguredSampleRate.load(std::memory_order_acquire);

    if (params.captureSource == 0) {
        AudioBufferList inList{};
        inList.mNumberBuffers = 1;
        inList.mBuffers[0].mNumberChannels = 1;
        inList.mBuffers[0].mDataByteSize = frames * sizeof(float);
        inList.mBuffers[0].mData = mInputScratch;

        AudioUnitRenderActionFlags inputFlags = 0;
        const OSStatus st = AudioUnitRender(
            mAudioUnit,
            &inputFlags,
            inTimeStamp,
            1,
            frames,
            &inList
        );
        if (st != noErr) {
            std::memset(mInputScratch, 0, frames * sizeof(float));
            mXRunCount.fetch_add(1, std::memory_order_relaxed);
        }
    } else if (params.captureSource == 1) {
        mRoomSim.fillBlock(mInputScratch, static_cast<int32_t>(frames), sampleRate);
    } else {
        const uint32_t popped = mRemoteInputRing.pop(mInputScratch, frames);
        if (popped < frames) {
            std::memset(mInputScratch + popped, 0, (frames - popped) * sizeof(float));
        }
    }

    const float* voipFarPtr = nullptr;
    float* voipTxPtr = nullptr;
    if (params.voipActive) {
        const uint32_t poppedFar = mVoipFarEndRing.pop(mVoipFarScratch, frames);
        if (poppedFar < frames) {
            std::memset(mVoipFarScratch + poppedFar, 0, (frames - poppedFar) * sizeof(float));
        }
        voipFarPtr = mVoipFarScratch;
        voipTxPtr = mVoipTxScratch;
    }

    DspTelemetrySnapshot metrics{};
    mDsp.processBlock(
        mInputScratch,
        mMonoOutScratch,
        mStereoOutScratch,
        static_cast<int32_t>(frames),
        params,
        sampleRate,
        metrics,
        voipFarPtr,
        voipTxPtr
    );

    if (voipTxPtr != nullptr) {
        mVoipTxRing.push(voipTxPtr, frames);
    }

    // Generate chime cleanly in separate pre-allocated scratch buffer so both
    // mono monitor feed and stereo L/R output stay phase/pan coherent.
    std::memset(mChimeScratch, 0, frames * sizeof(float));
    mChime.mixInto(mChimeScratch, static_cast<int32_t>(frames), sampleRate);

    if (ioData->mNumberBuffers >= 2 && ioData->mBuffers[0].mData && ioData->mBuffers[1].mData) {
        float* outL = static_cast<float*>(ioData->mBuffers[0].mData);
        float* outR = static_cast<float*>(ioData->mBuffers[1].mData);
        for (uint32_t i = 0; i < frames; ++i) {
            const float c = mChimeScratch[i];
            mMonoOutScratch[i] += c;
            outL[i] = std::clamp(mStereoOutScratch[i * 2] + c, -1.0f, 1.0f);
            outR[i] = std::clamp(mStereoOutScratch[i * 2 + 1] + c, -1.0f, 1.0f);
        }
    } else if (ioData->mBuffers[0].mData) {
        float* outMono = static_cast<float*>(ioData->mBuffers[0].mData);
        for (uint32_t i = 0; i < frames; ++i) {
            mMonoOutScratch[i] += mChimeScratch[i];
            outMono[i] = std::clamp(mMonoOutScratch[i], -1.0f, 1.0f);
        }
    }

    mOutputVisRing.push(mMonoOutScratch, frames);

    mInputDb.store(metrics.inputDb, std::memory_order_relaxed);
    mOutputDb.store(metrics.outputDb, std::memory_order_relaxed);
    mGateAttenDb.store(metrics.gateAttenuationDb, std::memory_order_relaxed);
    mNoiseFloorDb.store(metrics.noiseFloorDb, std::memory_order_relaxed);
    mAncLockDb.store(metrics.ancLockDb, std::memory_order_relaxed);
    mCompRedDb.store(metrics.compGainReductionDb, std::memory_order_relaxed);
    mAecErleDb.store(metrics.aecErleDb, std::memory_order_relaxed);
    mAecDoubleTalk.store(metrics.aecDoubleTalk, std::memory_order_relaxed);
    mIsClipping.store(metrics.isClipping, std::memory_order_relaxed);
    mFeedbackGuardClamped.store(metrics.feedbackGuardClamped, std::memory_order_relaxed);

    return noErr;
}

} // namespace tabletalk::ios
