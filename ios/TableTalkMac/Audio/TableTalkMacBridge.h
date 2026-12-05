#import <Foundation/Foundation.h>
#import "../../TableTalk/Audio/TableTalkAudioBridge.h"

NS_ASSUME_NONNULL_BEGIN

@interface TableTalkMacDeviceObjC : NSObject
@property (nonatomic, assign) uint32_t deviceId;
@property (nonatomic, copy) NSString* name;
@property (nonatomic, assign) BOOL isInput;
@end

@interface TableTalkMacBridge : NSObject

@property (nonatomic, copy, nullable) void (^onRouteDidChange)(void);
@property (nonatomic, copy, nullable) void (^onInterruptionEnded)(BOOL shouldResume);

- (NSArray<TableTalkMacDeviceObjC*>*)availableDevicesForInput:(BOOL)isInput;
- (void)setInputDeviceId:(uint32_t)inputId outputDeviceId:(uint32_t)outputId hogMode:(BOOL)hogMode;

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
