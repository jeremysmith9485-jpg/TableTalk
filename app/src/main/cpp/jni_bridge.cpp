#include "OboeAudioEngine.h"
#include <jni.h>
#include <memory>

namespace {
std::unique_ptr<tabletalk::OboeAudioEngine> gEngine;

tabletalk::OboeAudioEngine* getEngine() {
    if (!gEngine) {
        gEngine = std::make_unique<tabletalk::OboeAudioEngine>();
    }
    return gEngine.get();
}

tabletalk::DspParams buildParams(
    JNIEnv* env,
    jint captureSource,
    jint processingMode,
    jint fidelityMode,
    jint micCaptureProfile,
    jfloat micGainDb,
    jfloat voiceGainDb,
    jint noiseReductionPercent,
    jint stereoBalancePercent,
    jfloatArray eqGainsArr,
    jboolean btKeepAwakeCarrier,
    jboolean zeroBacklogDrain,
    jboolean feedbackGuardActive,
    jboolean scoMode,
    jboolean ancEnabled,
    jint ancMode,
    jint ancStrengthPercent,
    jfloat ancDelayMs,
    jfloat ancPhaseDeg,
    jfloat ancCutoffHz,
    jboolean ancMuteVoice
) {
    tabletalk::DspParams p{};
    p.captureSource = captureSource;
    p.processingMode = processingMode;
    p.fidelityMode = fidelityMode;
    p.micCaptureProfile = micCaptureProfile;
    p.micGainDb = micGainDb;
    p.voiceGainDb = voiceGainDb;
    p.noiseReductionPercent = noiseReductionPercent;
    p.stereoBalancePercent = stereoBalancePercent;
    p.btKeepAwakeCarrier = (btKeepAwakeCarrier == JNI_TRUE);
    p.zeroBacklogDrain = (zeroBacklogDrain == JNI_TRUE);
    p.feedbackGuardActive = (feedbackGuardActive == JNI_TRUE);
    p.scoMode = (scoMode == JNI_TRUE);
    p.ancEnabled = (ancEnabled == JNI_TRUE);
    p.ancMode = ancMode;
    p.ancStrengthPercent = ancStrengthPercent;
    p.ancDelayMs = ancDelayMs;
    p.ancPhaseDeg = ancPhaseDeg;
    p.ancCutoffHz = ancCutoffHz;
    p.ancMuteVoice = (ancMuteVoice == JNI_TRUE);

    if (eqGainsArr != nullptr && env->GetArrayLength(eqGainsArr) >= 6) {
        jfloat* elems = env->GetFloatArrayElements(eqGainsArr, nullptr);
        if (elems != nullptr) {
            for (int i = 0; i < 6; ++i) {
                p.eqGains[i] = elems[i];
            }
            env->ReleaseFloatArrayElements(eqGainsArr, elems, JNI_ABORT);
        }
    }
    return p;
}
} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_tabletalk_app_audio_OboeNativeBridge_nativeStart(
    JNIEnv* env,
    jobject /*thiz*/,
    jint sampleRateOverride,
    jint bufferProfile,
    jint manualBufferFrames,
    jboolean lockMinimumBuffer,
    jboolean bypassSpatializer,
    jboolean useVoiceCommUsage,
    jboolean isBluetoothOutput,
    jboolean isUsbOutput,
    jboolean preferUnprocessedMic,
    jint preferredMicDeviceId,
    jint preferredOutDeviceId,
    jint captureSource,
    jint processingMode,
    jint fidelityMode,
    jint micCaptureProfile,
    jfloat micGainDb,
    jfloat voiceGainDb,
    jint noiseReductionPercent,
    jint stereoBalancePercent,
    jfloatArray eqGains,
    jboolean btKeepAwakeCarrier,
    jboolean zeroBacklogDrain,
    jboolean feedbackGuardActive,
    jboolean scoMode,
    jboolean ancEnabled,
    jint ancMode,
    jint ancStrengthPercent,
    jfloat ancDelayMs,
    jfloat ancPhaseDeg,
    jfloat ancCutoffHz,
    jboolean ancMuteVoice
) {
    const auto params = buildParams(
        env,
        captureSource,
        processingMode,
        fidelityMode,
        micCaptureProfile,
        micGainDb,
        voiceGainDb,
        noiseReductionPercent,
        stereoBalancePercent,
        eqGains,
        btKeepAwakeCarrier,
        zeroBacklogDrain,
        feedbackGuardActive,
        scoMode,
        ancEnabled,
        ancMode,
        ancStrengthPercent,
        ancDelayMs,
        ancPhaseDeg,
        ancCutoffHz,
        ancMuteVoice
    );
    const bool ok = getEngine()->start(
        sampleRateOverride,
        bufferProfile,
        manualBufferFrames,
        lockMinimumBuffer == JNI_TRUE,
        bypassSpatializer == JNI_TRUE,
        useVoiceCommUsage == JNI_TRUE,
        isBluetoothOutput == JNI_TRUE,
        isUsbOutput == JNI_TRUE,
        preferUnprocessedMic == JNI_TRUE,
        preferredMicDeviceId,
        preferredOutDeviceId,
        params
    );
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_tabletalk_app_audio_OboeNativeBridge_nativeStop(JNIEnv* /*env*/, jobject /*thiz*/) {
    if (gEngine) {
        gEngine->stop();
    }
}

JNIEXPORT void JNICALL
Java_com_tabletalk_app_audio_OboeNativeBridge_nativeUpdateParams(
    JNIEnv* env,
    jobject /*thiz*/,
    jint captureSource,
    jint processingMode,
    jint fidelityMode,
    jint micCaptureProfile,
    jfloat micGainDb,
    jfloat voiceGainDb,
    jint noiseReductionPercent,
    jint stereoBalancePercent,
    jfloatArray eqGains,
    jboolean btKeepAwakeCarrier,
    jboolean zeroBacklogDrain,
    jboolean feedbackGuardActive,
    jboolean scoMode,
    jboolean ancEnabled,
    jint ancMode,
    jint ancStrengthPercent,
    jfloat ancDelayMs,
    jfloat ancPhaseDeg,
    jfloat ancCutoffHz,
    jboolean ancMuteVoice
) {
    if (!gEngine) return;
    const auto params = buildParams(
        env,
        captureSource,
        processingMode,
        fidelityMode,
        micCaptureProfile,
        micGainDb,
        voiceGainDb,
        noiseReductionPercent,
        stereoBalancePercent,
        eqGains,
        btKeepAwakeCarrier,
        zeroBacklogDrain,
        feedbackGuardActive,
        scoMode,
        ancEnabled,
        ancMode,
        ancStrengthPercent,
        ancDelayMs,
        ancPhaseDeg,
        ancCutoffHz,
        ancMuteVoice
    );
    gEngine->updateParams(params);
}

JNIEXPORT void JNICALL
Java_com_tabletalk_app_audio_OboeNativeBridge_nativeSetBufferConfig(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jint bufferProfile,
    jint manualBufferFrames,
    jboolean lockMinimumBuffer
) {
    if (!gEngine) return;
    gEngine->setBufferConfig(bufferProfile, manualBufferFrames, lockMinimumBuffer == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_tabletalk_app_audio_OboeNativeBridge_nativeTriggerChime(JNIEnv* /*env*/, jobject /*thiz*/) {
    if (gEngine) {
        gEngine->triggerTestChime();
    }
}

JNIEXPORT void JNICALL
Java_com_tabletalk_app_audio_OboeNativeBridge_nativePushRemoteAudio(
    JNIEnv* env,
    jobject /*thiz*/,
    jfloatArray samples,
    jint count
) {
    if (!gEngine || samples == nullptr || count <= 0) return;
    jfloat* ptr = env->GetFloatArrayElements(samples, nullptr);
    if (ptr != nullptr) {
        gEngine->pushRemoteAudio(ptr, count);
        env->ReleaseFloatArrayElements(samples, ptr, JNI_ABORT);
    }
}

JNIEXPORT jint JNICALL
Java_com_tabletalk_app_audio_OboeNativeBridge_nativeDrainOutputMono(
    JNIEnv* env,
    jobject /*thiz*/,
    jfloatArray outArray,
    jint maxCount
) {
    if (!gEngine || outArray == nullptr || maxCount <= 0) return 0;
    jfloat* ptr = env->GetFloatArrayElements(outArray, nullptr);
    if (ptr == nullptr) return 0;
    const jint read = gEngine->drainOutputMono(ptr, maxCount);
    env->ReleaseFloatArrayElements(outArray, ptr, 0);
    return read;
}

JNIEXPORT void JNICALL
Java_com_tabletalk_app_audio_OboeNativeBridge_nativeReadTelemetry(
    JNIEnv* env,
    jobject /*thiz*/,
    jfloatArray outFloats,
    jintArray outInts
) {
    if (!gEngine || outFloats == nullptr || outInts == nullptr) return;
    const auto t = gEngine->readTelemetry();

    jfloat floats[6] = {
        t.inputDb,
        t.outputDb,
        t.gateAttenuationDb,
        t.noiseFloorDb,
        t.measuredHwLatencyMs,
        t.ancLockDb,
    };
    jint ints[15] = {
        t.isRunning ? 1 : 0,
        t.needsRestart ? 1 : 0,
        t.isClipping ? 1 : 0,
        t.feedbackGuardClamped ? 1 : 0,
        t.sampleRate,
        t.framesPerBurst,
        t.bufferSizeInFrames,
        t.xRunCount,
        (t.audioApi * 10) + t.sharingMode,
        t.inputBurstFrames,
        t.inputCallbacks,
        t.isMMapUsed ? 1 : 0,
        t.outputFormat,
        t.isSyncFullDuplex ? 1 : 0,
        (t.adpfRequested ? 1 : 0) | (t.unprocessedMicUsed ? 2 : 0),
    };

    const jsize floatLen = env->GetArrayLength(outFloats);
    const jsize copyFloats = (floatLen < 6) ? floatLen : 6;
    if (copyFloats > 0) {
        env->SetFloatArrayRegion(outFloats, 0, copyFloats, floats);
    }
    env->SetIntArrayRegion(outInts, 0, 15, ints);
}

} // extern "C"
