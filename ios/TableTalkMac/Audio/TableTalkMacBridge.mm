#import "TableTalkMacBridge.h"
#import "MacCoreAudioEngine.h"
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

@implementation TableTalkMacDeviceObjC
@end

static tabletalk::DspParams ToMacCppParams(TableTalkDspParamsObjC* p) {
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
    for (NSUInteger i = 0; i < count; ++i) cpp.eqGains[i] = p.eqGains[i].floatValue;
    cpp.perEarEqEnabled = p.perEarEqEnabled;
    const NSUInteger rCount = std::min<NSUInteger>(p.rightEqGains.count, 6);
    for (NSUInteger i = 0; i < rCount; ++i) cpp.rightEqGains[i] = p.rightEqGains[i].floatValue;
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
    for (NSUInteger i = 0; i < irCount; ++i) cpp.ancSecondaryIr[i] = p.ancSecondaryIr[i].floatValue;
    cpp.neuralVoiceLock = p.neuralVoiceLock;
    cpp.beamformingEnabled = p.beamformingEnabled;
    cpp.voipActive = p.voipActive;
    cpp.speakerphoneAecEnabled = p.speakerphoneAecEnabled;
    cpp.voipMixGainDb = p.voipMixGainDb;
    cpp.voipLocalMonitorEnabled = p.voipLocalMonitorEnabled;
    return cpp;
}

@interface TableTalkMacBridge () {
    std::unique_ptr<tabletalk::mac::MacCoreAudioEngine> _engine;
    uint32_t _selectedInId;
    uint32_t _selectedOutId;
    BOOL _hogMode;
}
@end

@implementation TableTalkMacBridge

- (instancetype)init {
    self = [super init];
    if (self) {
        _engine = std::make_unique<tabletalk::mac::MacCoreAudioEngine>();
        _selectedInId = 0;
        _selectedOutId = 0;
        _hogMode = NO;
    }
    return self;
}

- (void)dealloc {
    if (_engine) _engine->stop();
}

- (NSArray<TableTalkMacDeviceObjC*>*)availableDevicesForInput:(BOOL)isInput {
    auto list = _engine->enumerateDevices(isInput);
    NSMutableArray<TableTalkMacDeviceObjC*>* out = [NSMutableArray arrayWithCapacity:list.size()];
    for (const auto& d : list) {
        TableTalkMacDeviceObjC* item = [[TableTalkMacDeviceObjC alloc] init];
        item.deviceId = d.deviceId;
        item.name = [NSString stringWithUTF8String:d.name.c_str()] ?: @"Audio Device";
        item.isInput = d.isInput;
        [out addObject:item];
    }
    return out;
}

- (void)setInputDeviceId:(uint32_t)inputId outputDeviceId:(uint32_t)outputId hogMode:(BOOL)hogMode {
    _selectedInId = inputId;
    _selectedOutId = outputId;
    _hogMode = hogMode;
}

- (BOOL)startWithConfig:(TableTalkEngineConfigObjC*)config {
    tabletalk::mac::MacEngineConfig cfg{};
    cfg.inputDeviceId = _selectedInId;
    cfg.outputDeviceId = _selectedOutId;
    cfg.sampleRateOverride = config.sampleRateOverride;
    cfg.bufferProfile = config.bufferProfile;
    cfg.hogMode = _hogMode;
    cfg.initialParams = ToMacCppParams(config.initialParams);
    return _engine->start(cfg) ? YES : NO;
}

- (void)stop { _engine->stop(); }
- (BOOL)isRunning { return _engine->isRunning() ? YES : NO; }
- (void)updateParams:(TableTalkDspParamsObjC*)params { _engine->updateParams(ToMacCppParams(params)); }
- (void)triggerChime { _engine->triggerChime(); }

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
    obj.isBtSco = NO;
    obj.isSpeaker = NO;
    obj.builtInMicLocked = t.builtInMicLocked;
    obj.activeOutputRouteLabel = [NSString stringWithUTF8String:t.outputDeviceLabel.c_str()] ?: @"Mac Output";
    obj.activeInputRouteLabel = [NSString stringWithUTF8String:t.inputDeviceLabel.c_str()] ?: @"Mac Input";
    return obj;
}

@end
