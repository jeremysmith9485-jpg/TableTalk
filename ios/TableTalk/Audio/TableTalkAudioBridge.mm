#import "TableTalkAudioBridge.h"
#import "CoreAudioEngine.h"
#import <AVFoundation/AVFoundation.h>
#include <algorithm>
#include <memory>

@implementation TableTalkDspParamsObjC
- (instancetype)init {
    self = [super init];
    if (self) {
        _captureSource = 0;
        _processingMode = 1;
        _fidelityMode = 0;
        _micCaptureProfile = 0;
        _micGainDb = 12.0f;
        _voiceGainDb = 10.0f;
        _noiseReductionPercent = 65;
        _compressorPercent = 40;
        _wdrcEnabled = NO;
        _stereoBalancePercent = 0;
        _eqGains = @[@(-8.0), @(-2.0), @(-4.0), @(4.0), @(7.0), @(3.0)];
        _perEarEqEnabled = NO;
        _rightEqGains = @[@(-8.0), @(-2.0), @(-4.0), @(4.0), @(7.0), @(3.0)];
        _btKeepAwakeCarrier = NO;
        _zeroBacklogDrain = YES;
        _feedbackGuardActive = NO;
        _scoMode = NO;
        _ancEnabled = NO;
        _ancMode = 0;
        _ancStrengthPercent = 60;
        _ancDelayMs = 8.0f;
        _ancPhaseDeg = 0.0f;
        _ancCutoffHz = 260.0f;
        _ancMuteVoice = NO;
        _ancCalibrated = NO;
        NSMutableArray<NSNumber*>* ir = [NSMutableArray arrayWithCapacity:32];
        [ir addObject:@(1.0)];
        for (int i = 1; i < 32; ++i) [ir addObject:@(0.0)];
        _ancSecondaryIr = [ir copy];
        _neuralVoiceLock = YES;
        _beamformingEnabled = YES;
        _voipActive = NO;
        _speakerphoneAecEnabled = NO;
        _voipMixGainDb = 0.0f;
        _voipLocalMonitorEnabled = YES;
    }
    return self;
}
@end

@implementation TableTalkEngineConfigObjC
- (instancetype)init {
    self = [super init];
    if (self) {
        _lockBuiltInMic = YES;
        _initialParams = [[TableTalkDspParamsObjC alloc] init];
    }
    return self;
}
@end

@implementation TableTalkTelemetryObjC
@end

static tabletalk::DspParams ToCppParams(TableTalkDspParamsObjC* p) {
    tabletalk::DspParams cpp{};
    cpp.captureSource = p.captureSource;
    cpp.processingMode = p.processingMode;
    cpp.fidelityMode = p.fidelityMode;
    cpp.micCaptureProfile = p.micCaptureProfile;
    cpp.micGainDb = p.micGainDb;
    cpp.voiceGainDb = p.voiceGainDb;
    cpp.noiseReductionPercent = p.noiseReductionPercent;
    cpp.compressorPercent = p.compressorPercent;
    cpp.wdrcEnabled = p.wdrcEnabled;
    cpp.stereoBalancePercent = p.stereoBalancePercent;
    const NSUInteger count = std::min<NSUInteger>(p.eqGains.count, 6);
    for (NSUInteger i = 0; i < count; ++i) {
        cpp.eqGains[i] = p.eqGains[i].floatValue;
    }
    cpp.perEarEqEnabled = p.perEarEqEnabled;
    const NSUInteger rCount = std::min<NSUInteger>(p.rightEqGains.count, 6);
    for (NSUInteger i = 0; i < rCount; ++i) {
        cpp.rightEqGains[i] = p.rightEqGains[i].floatValue;
    }
    cpp.btKeepAwakeCarrier = p.btKeepAwakeCarrier;
    cpp.zeroBacklogDrain = p.zeroBacklogDrain;
    cpp.feedbackGuardActive = p.feedbackGuardActive;
    cpp.scoMode = p.scoMode;
    cpp.ancEnabled = p.ancEnabled;
    cpp.ancMode = p.ancMode;
    cpp.ancStrengthPercent = p.ancStrengthPercent;
    cpp.ancDelayMs = p.ancDelayMs;
    cpp.ancPhaseDeg = p.ancPhaseDeg;
    cpp.ancCutoffHz = p.ancCutoffHz;
    cpp.ancMuteVoice = p.ancMuteVoice;
    cpp.ancCalibrated = p.ancCalibrated;
    const NSUInteger irCount = std::min<NSUInteger>(p.ancSecondaryIr.count, tabletalk::DspParams::kAncIrTaps);
    for (NSUInteger i = 0; i < irCount; ++i) {
        cpp.ancSecondaryIr[i] = p.ancSecondaryIr[i].floatValue;
    }
    cpp.neuralVoiceLock = p.neuralVoiceLock;
    cpp.beamformingEnabled = p.beamformingEnabled;
    cpp.voipActive = p.voipActive;
    cpp.speakerphoneAecEnabled = p.speakerphoneAecEnabled;
    cpp.voipMixGainDb = p.voipMixGainDb;
    cpp.voipLocalMonitorEnabled = p.voipLocalMonitorEnabled;
    return cpp;
}

@interface TableTalkEngineBridge () {
    std::unique_ptr<tabletalk::ios::CoreAudioEngine> _engine;
    id _routeObserver;
    id _interruptObserver;
}
@end

@implementation TableTalkEngineBridge

- (instancetype)init {
    self = [super init];
    if (self) {
        _engine = std::make_unique<tabletalk::ios::CoreAudioEngine>();
        __weak TableTalkEngineBridge* weakSelf = self;
        NSNotificationCenter* nc = [NSNotificationCenter defaultCenter];

        _routeObserver = [nc addObserverForName:AVAudioSessionRouteChangeNotification
                                         object:[AVAudioSession sharedInstance]
                                          queue:[NSOperationQueue mainQueue]
                                     usingBlock:^(NSNotification* note) {
            __strong TableTalkEngineBridge* strongSelf = weakSelf;
            if (!strongSelf) return;
            NSUInteger reason = [note.userInfo[AVAudioSessionRouteChangeReasonKey] unsignedIntegerValue];
            if (reason == AVAudioSessionRouteChangeReasonNewDeviceAvailable ||
                reason == AVAudioSessionRouteChangeReasonOldDeviceUnavailable ||
                reason == AVAudioSessionRouteChangeReasonCategoryChange) {
                if (strongSelf.onRouteDidChange) {
                    strongSelf.onRouteDidChange();
                }
            }
        }];

        _interruptObserver = [nc addObserverForName:AVAudioSessionInterruptionNotification
                                             object:[AVAudioSession sharedInstance]
                                              queue:[NSOperationQueue mainQueue]
                                         usingBlock:^(NSNotification* note) {
            __strong TableTalkEngineBridge* strongSelf = weakSelf;
            if (!strongSelf) return;
            NSUInteger type = [note.userInfo[AVAudioSessionInterruptionTypeKey] unsignedIntegerValue];
            if (type == AVAudioSessionInterruptionTypeEnded) {
                NSUInteger opts = [note.userInfo[AVAudioSessionInterruptionOptionKey] unsignedIntegerValue];
                const BOOL shouldResume = (opts & AVAudioSessionInterruptionOptionShouldResume) != 0;
                if (strongSelf.onInterruptionEnded) {
                    strongSelf.onInterruptionEnded(shouldResume);
                }
            }
        }];
    }
    return self;
}

- (void)dealloc {
    NSNotificationCenter* nc = [NSNotificationCenter defaultCenter];
    if (_routeObserver) [nc removeObserver:_routeObserver];
    if (_interruptObserver) [nc removeObserver:_interruptObserver];
    if (_engine) {
        _engine->stop();
    }
}

- (BOOL)startWithConfig:(TableTalkEngineConfigObjC*)config {
    tabletalk::ios::EngineStartConfig cfg{};
    cfg.sampleRateOverride = config.sampleRateOverride;
    cfg.bufferProfile = config.bufferProfile;
    cfg.manualBufferFrames = config.manualBufferFrames;
    cfg.btRouteProfile = config.btRouteProfile;
    cfg.micCaptureProfile = config.micCaptureProfile;
    cfg.lockBuiltInMic = config.lockBuiltInMic;
    cfg.initialParams = ToCppParams(config.initialParams);
    return _engine->start(cfg) ? YES : NO;
}

- (void)stop {
    _engine->stop();
}

- (BOOL)isRunning {
    return _engine->isRunning() ? YES : NO;
}

- (void)updateParams:(TableTalkDspParamsObjC*)params {
    _engine->updateParams(ToCppParams(params));
}

- (void)triggerChime {
    _engine->triggerChime();
}

- (uint32_t)pushRemoteSamples:(const float*)samples count:(uint32_t)count {
    return _engine->pushRemoteSamples(samples, count);
}

- (uint32_t)drainOutputMono:(float*)destination maxCount:(uint32_t)maxCount {
    return _engine->drainOutputMono(destination, maxCount);
}

- (uint32_t)pushVoipFarEndSamples:(const float*)samples count:(uint32_t)count {
    return _engine->pushVoipFarEndSamples(samples, count);
}

- (uint32_t)popVoipNearEndTx:(float*)destination maxCount:(uint32_t)maxCount {
    return _engine->popVoipNearEndTx(destination, maxCount);
}

- (TableTalkTelemetryObjC*)readTelemetry {
    const auto t = _engine->readTelemetry();
    TableTalkTelemetryObjC* obj = [[TableTalkTelemetryObjC alloc] init];
    obj.isRunning = t.isRunning;
    obj.inputDb = t.inputDb;
    obj.outputDb = t.outputDb;
    obj.gateAttenuationDb = t.gateAttenuationDb;
    obj.noiseFloorDb = t.noiseFloorDb;
    obj.ancLockDb = t.ancLockDb;
    obj.compGainReductionDb = t.compGainReductionDb;
    obj.aecErleDb = t.aecErleDb;
    obj.aecDoubleTalk = t.aecDoubleTalk;
    obj.isClipping = t.isClipping;
    obj.feedbackGuardClamped = t.feedbackGuardClamped;

    obj.sampleRate = t.sampleRate;
    obj.bufferFrames = t.bufferFrames;
    obj.ioBufferMs = t.ioBufferMs;
    obj.inputLatencyMs = t.inputLatencyMs;
    obj.outputLatencyMs = t.outputLatencyMs;
    obj.xRunCount = t.xRunCount;

    obj.isWiredOrUsb = t.isWiredOrUsb;
    obj.isBluetooth = t.isBluetooth;
    obj.isBtSco = t.isBtSco;
    obj.isSpeaker = t.isSpeaker;
    obj.builtInMicLocked = t.builtInMicLocked;

    AVAudioSessionRouteDescription* route = [AVAudioSession sharedInstance].currentRoute;
    AVAudioSessionPortDescription* outPort = route.outputs.firstObject;
    AVAudioSessionPortDescription* inPort = route.inputs.firstObject;
    obj.activeOutputRouteLabel = outPort ? outPort.portName : @"Unknown Output";
    obj.activeInputRouteLabel = inPort ? inPort.portName : @"Built-in Mic";
    return obj;
}

@end
