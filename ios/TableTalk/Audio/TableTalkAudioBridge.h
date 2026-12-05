#import <Foundation/Foundation.h>

NS_ASSUME_NONNULL_BEGIN

@interface TableTalkDspParamsObjC : NSObject
@property (nonatomic, assign) int32_t captureSource;
@property (nonatomic, assign) int32_t processingMode;
@property (nonatomic, assign) int32_t fidelityMode;
@property (nonatomic, assign) int32_t micCaptureProfile;
@property (nonatomic, assign) float micGainDb;
@property (nonatomic, assign) float voiceGainDb;
@property (nonatomic, assign) int32_t noiseReductionPercent;
@property (nonatomic, assign) int32_t compressorPercent;
@property (nonatomic, assign) BOOL wdrcEnabled;
@property (nonatomic, assign) int32_t stereoBalancePercent;
@property (nonatomic, copy) NSArray<NSNumber*>* eqGains;
@property (nonatomic, assign) BOOL perEarEqEnabled;
@property (nonatomic, copy) NSArray<NSNumber*>* rightEqGains;
@property (nonatomic, assign) BOOL btKeepAwakeCarrier;
@property (nonatomic, assign) BOOL zeroBacklogDrain;
@property (nonatomic, assign) BOOL feedbackGuardActive;
@property (nonatomic, assign) BOOL scoMode;
@property (nonatomic, assign) BOOL ancEnabled;
@property (nonatomic, assign) int32_t ancMode;
@property (nonatomic, assign) int32_t ancStrengthPercent;
@property (nonatomic, assign) float ancDelayMs;
@property (nonatomic, assign) float ancPhaseDeg;
@property (nonatomic, assign) float ancCutoffHz;
@property (nonatomic, assign) BOOL ancMuteVoice;
@property (nonatomic, assign) BOOL ancCalibrated;
@property (nonatomic, copy) NSArray<NSNumber*>* ancSecondaryIr;
@property (nonatomic, assign) BOOL neuralVoiceLock;
@property (nonatomic, assign) BOOL beamformingEnabled;
@property (nonatomic, assign) BOOL voipActive;
@property (nonatomic, assign) BOOL speakerphoneAecEnabled;
@property (nonatomic, assign) float voipMixGainDb;
@property (nonatomic, assign) BOOL voipLocalMonitorEnabled;
@end

@interface TableTalkEngineConfigObjC : NSObject
@property (nonatomic, assign) int32_t sampleRateOverride;
@property (nonatomic, assign) int32_t bufferProfile;
@property (nonatomic, assign) int32_t manualBufferFrames;
@property (nonatomic, assign) int32_t btRouteProfile;
@property (nonatomic, assign) int32_t micCaptureProfile;
@property (nonatomic, assign) BOOL lockBuiltInMic;
@property (nonatomic, strong) TableTalkDspParamsObjC* initialParams;
@end

@interface TableTalkTelemetryObjC : NSObject
@property (nonatomic, assign) BOOL isRunning;
@property (nonatomic, assign) float inputDb;
@property (nonatomic, assign) float outputDb;
@property (nonatomic, assign) float gateAttenuationDb;
@property (nonatomic, assign) float noiseFloorDb;
@property (nonatomic, assign) float ancLockDb;
@property (nonatomic, assign) float compGainReductionDb;
@property (nonatomic, assign) float aecErleDb;
@property (nonatomic, assign) BOOL aecDoubleTalk;
@property (nonatomic, assign) BOOL isClipping;
@property (nonatomic, assign) BOOL feedbackGuardClamped;

@property (nonatomic, assign) int32_t sampleRate;
@property (nonatomic, assign) int32_t bufferFrames;
@property (nonatomic, assign) float ioBufferMs;
@property (nonatomic, assign) float inputLatencyMs;
@property (nonatomic, assign) float outputLatencyMs;
@property (nonatomic, assign) int32_t xRunCount;

@property (nonatomic, assign) BOOL isWiredOrUsb;
@property (nonatomic, assign) BOOL isBluetooth;
@property (nonatomic, assign) BOOL isBtSco;
@property (nonatomic, assign) BOOL isSpeaker;
@property (nonatomic, assign) BOOL builtInMicLocked;
@property (nonatomic, copy) NSString* activeOutputRouteLabel;
@property (nonatomic, copy) NSString* activeInputRouteLabel;
@end

@interface TableTalkEngineBridge : NSObject

@property (nonatomic, copy, nullable) void (^onRouteDidChange)(void);
@property (nonatomic, copy, nullable) void (^onInterruptionEnded)(BOOL shouldResume);

- (BOOL)startWithConfig:(TableTalkEngineConfigObjC*)config;
- (void)stop;
- (BOOL)isRunning;
- (void)updateParams:(TableTalkDspParamsObjC*)params;
- (void)triggerChime;
- (uint32_t)pushRemoteSamples:(const float*)samples count:(uint32_t)count;
- (uint32_t)drainOutputMono:(float*)destination maxCount:(uint32_t)maxCount;
- (uint32_t)pushVoipFarEndSamples:(const float*)samples count:(uint32_t)count;
- (uint32_t)popVoipNearEndTx:(float*)destination maxCount:(uint32_t)maxCount;
- (TableTalkTelemetryObjC*)readTelemetry;

@end

NS_ASSUME_NONNULL_END
