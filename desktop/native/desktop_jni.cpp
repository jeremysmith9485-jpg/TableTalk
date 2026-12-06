#include "DesktopAudioDriver.h"
#include <jni.h>
#include <cstdint>
#include <cstring>
#include <memory>
#include <string>
#include <vector>

using namespace tabletalk;
using namespace tabletalk::desktop;

namespace {

DesktopAudioDriver* fromHandle(jlong handle) {
    return reinterpret_cast<DesktopAudioDriver*>(static_cast<uintptr_t>(handle));
}

std::string jstringToUtf8(JNIEnv* env, jstring s) {
    if (!s) return "";
    const char* chars = env->GetStringUTFChars(s, nullptr);
    std::string out = chars ? std::string(chars) : "";
    if (chars) env->ReleaseStringUTFChars(s, chars);
    return out;
}

DspParams buildDspParams(
    JNIEnv* env,
    jint captureSource,
    jint processingMode,
    jint fidelityMode,
    jint micCaptureProfile,
    jfloat micGainDb,
    jfloat voiceGainDb,
    jint noiseReductionPercent,
    jint compressorPercent,
    jboolean wdrcEnabled,
    jint stereoBalancePercent,
    jfloatArray eqGains,
    jboolean perEarEqEnabled,
    jfloatArray rightEqGains,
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
    jboolean ancMuteVoice,
    jboolean ancCalibrated,
    jfloatArray ancSecondaryIr,
    jboolean neuralVoiceLock,
    jboolean beamformingEnabled,
    jboolean voipActive,
    jboolean speakerphoneAecEnabled,
    jfloat voipMixGainDb,
    jboolean voipLocalMonitorEnabled,
    jint bufferProfile,
    jint manualBufferFrames,
    jboolean lockMinimumBuffer
) {
    DspParams p;
    p.captureSource = captureSource;
    p.processingMode = processingMode;
    p.fidelityMode = fidelityMode;
    p.micCaptureProfile = micCaptureProfile;
    p.micGainDb = micGainDb;
    p.voiceGainDb = voiceGainDb;
    p.noiseReductionPercent = noiseReductionPercent;
    p.compressorPercent = compressorPercent;
    p.wdrcEnabled = (wdrcEnabled == JNI_TRUE);
    p.stereoBalancePercent = stereoBalancePercent;
    p.perEarEqEnabled = (perEarEqEnabled == JNI_TRUE);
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
    p.ancCalibrated = (ancCalibrated == JNI_TRUE);
    p.neuralVoiceLock = (neuralVoiceLock == JNI_TRUE);
    p.beamformingEnabled = (beamformingEnabled == JNI_TRUE);
    p.voipActive = (voipActive == JNI_TRUE);
    p.speakerphoneAecEnabled = (speakerphoneAecEnabled == JNI_TRUE);
    p.voipMixGainDb = voipMixGainDb;
    p.voipLocalMonitorEnabled = (voipLocalMonitorEnabled == JNI_TRUE);
    p.bufferProfile = bufferProfile;
    p.manualBufferFrames = manualBufferFrames;
    p.lockMinimumBuffer = (lockMinimumBuffer == JNI_TRUE);

    if (eqGains) {
        jsize n = env->GetArrayLength(eqGains);
        if (n >= 6) env->GetFloatArrayRegion(eqGains, 0, 6, p.eqGains);
    }
    if (rightEqGains) {
        jsize n = env->GetArrayLength(rightEqGains);
        if (n >= 6) env->GetFloatArrayRegion(rightEqGains, 0, 6, p.rightEqGains);
    } else {
        std::memcpy(p.rightEqGains, p.eqGains, sizeof(p.eqGains));
    }
    if (ancSecondaryIr) {
        jsize n = env->GetArrayLength(ancSecondaryIr);
        int copyN = (n < DspParams::kAncIrTaps) ? static_cast<int>(n) : DspParams::kAncIrTaps;
        if (copyN > 0) env->GetFloatArrayRegion(ancSecondaryIr, 0, copyN, p.ancSecondaryIr);
    }
    return p;
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_tabletalk_desktop_audio_DesktopNativeBridge_nativeCreate(JNIEnv*, jobject) {
    auto drv = createPlatformAudioDriver();
    return static_cast<jlong>(reinterpret_cast<uintptr_t>(drv.release()));
}

JNIEXPORT void JNICALL
Java_com_tabletalk_desktop_audio_DesktopNativeBridge_nativeDestroy(JNIEnv*, jobject, jlong handle) {
    delete fromHandle(handle);
}

JNIEXPORT jobjectArray JNICALL
Java_com_tabletalk_desktop_audio_DesktopNativeBridge_nativeListEndpoints(JNIEnv* env, jobject, jlong handle) {
    auto* drv = fromHandle(handle);
    std::vector<AudioEndpointInfo> list = drv ? drv->enumerateEndpoints() : std::vector<AudioEndpointInfo>{};
    jclass strCls = env->FindClass("java/lang/String");
    jobjectArray arr = env->NewObjectArray(static_cast<jsize>(list.size()), strCls, nullptr);
    for (size_t i = 0; i < list.size(); ++i) {
        // Encoded as: "IN|DEF|id|name"
        std::string row = std::string(list[i].isInput ? "1" : "0") + "|" +
            std::string(list[i].isDefault ? "1" : "0") + "|" +
            list[i].id + "|" + list[i].name;
        jstring js = env->NewStringUTF(row.c_str());
        env->SetObjectArrayElement(arr, static_cast<jsize>(i), js);
        env->DeleteLocalRef(js);
    }
    return arr;
}

JNIEXPORT jboolean JNICALL
Java_com_tabletalk_desktop_audio_DesktopNativeBridge_nativeStart(
    JNIEnv* env,
    jobject,
    jlong handle,
    jint backendCode,
    jstring inputId,
    jstring outputId,
    jboolean virtualMicEnabled,
    jint captureSource,
    jint processingMode,
    jint fidelityMode,
    jint micCaptureProfile,
    jfloat micGainDb,
    jfloat voiceGainDb,
    jint noiseReductionPercent,
    jint compressorPercent,
    jboolean wdrcEnabled,
    jint stereoBalancePercent,
    jfloatArray eqGains,
    jboolean perEarEqEnabled,
    jfloatArray rightEqGains,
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
    jboolean ancMuteVoice,
    jboolean ancCalibrated,
    jfloatArray ancSecondaryIr,
    jboolean neuralVoiceLock,
    jboolean beamformingEnabled,
    jboolean voipActive,
    jboolean speakerphoneAecEnabled,
    jfloat voipMixGainDb,
    jboolean voipLocalMonitorEnabled,
    jint bufferProfile,
    jint manualBufferFrames,
    jboolean lockMinimumBuffer
) {
    auto* drv = fromHandle(handle);
    if (!drv) return JNI_FALSE;
    DspParams params = buildDspParams(
        env, captureSource, processingMode, fidelityMode, micCaptureProfile,
        micGainDb, voiceGainDb, noiseReductionPercent, compressorPercent, wdrcEnabled,
        stereoBalancePercent, eqGains, perEarEqEnabled, rightEqGains,
        btKeepAwakeCarrier, zeroBacklogDrain, feedbackGuardActive, scoMode,
        ancEnabled, ancMode, ancStrengthPercent, ancDelayMs, ancPhaseDeg,
        ancCutoffHz, ancMuteVoice, ancCalibrated, ancSecondaryIr,
        neuralVoiceLock, beamformingEnabled,
        voipActive, speakerphoneAecEnabled, voipMixGainDb, voipLocalMonitorEnabled,
        bufferProfile, manualBufferFrames, lockMinimumBuffer
    );
    const bool ok = drv->start(
        static_cast<DriverBackend>(backendCode),
        jstringToUtf8(env, inputId),
        jstringToUtf8(env, outputId),
        virtualMicEnabled == JNI_TRUE,
        params
    );
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_tabletalk_desktop_audio_DesktopNativeBridge_nativeStop(JNIEnv*, jobject, jlong handle) {
    if (auto* drv = fromHandle(handle)) drv->stop();
}

JNIEXPORT void JNICALL
Java_com_tabletalk_desktop_audio_DesktopNativeBridge_nativeUpdateParams(
    JNIEnv* env,
    jobject,
    jlong handle,
    jint captureSource,
    jint processingMode,
    jint fidelityMode,
    jint micCaptureProfile,
    jfloat micGainDb,
    jfloat voiceGainDb,
    jint noiseReductionPercent,
    jint compressorPercent,
    jboolean wdrcEnabled,
    jint stereoBalancePercent,
    jfloatArray eqGains,
    jboolean perEarEqEnabled,
    jfloatArray rightEqGains,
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
    jboolean ancMuteVoice,
    jboolean ancCalibrated,
    jfloatArray ancSecondaryIr,
    jboolean neuralVoiceLock,
    jboolean beamformingEnabled,
    jboolean voipActive,
    jboolean speakerphoneAecEnabled,
    jfloat voipMixGainDb,
    jboolean voipLocalMonitorEnabled,
    jint bufferProfile,
    jint manualBufferFrames,
    jboolean lockMinimumBuffer
) {
    if (auto* drv = fromHandle(handle)) {
        DspParams params = buildDspParams(
            env, captureSource, processingMode, fidelityMode, micCaptureProfile,
            micGainDb, voiceGainDb, noiseReductionPercent, compressorPercent, wdrcEnabled,
            stereoBalancePercent, eqGains, perEarEqEnabled, rightEqGains,
            btKeepAwakeCarrier, zeroBacklogDrain, feedbackGuardActive, scoMode,
            ancEnabled, ancMode, ancStrengthPercent, ancDelayMs, ancPhaseDeg,
            ancCutoffHz, ancMuteVoice, ancCalibrated, ancSecondaryIr,
            neuralVoiceLock, beamformingEnabled,
            voipActive, speakerphoneAecEnabled, voipMixGainDb, voipLocalMonitorEnabled,
            bufferProfile, manualBufferFrames, lockMinimumBuffer
        );
        drv->updateParams(params);
    }
}

JNIEXPORT void JNICALL
Java_com_tabletalk_desktop_audio_DesktopNativeBridge_nativePlayChime(JNIEnv*, jobject, jlong handle) {
    if (auto* drv = fromHandle(handle)) drv->triggerTestChime();
}

JNIEXPORT void JNICALL
Java_com_tabletalk_desktop_audio_DesktopNativeBridge_nativePushRemoteSamples(
    JNIEnv* env,
    jobject,
    jlong handle,
    jfloatArray samples,
    jint count
) {
    auto* drv = fromHandle(handle);
    if (!drv || !samples || count <= 0) return;
    std::vector<float> buf(static_cast<size_t>(count));
    env->GetFloatArrayRegion(samples, 0, count, buf.data());
    drv->pushRemoteSamples(buf.data(), count);
}

JNIEXPORT void JNICALL
Java_com_tabletalk_desktop_audio_DesktopNativeBridge_nativeClearRemote(JNIEnv*, jobject, jlong handle) {
    if (auto* drv = fromHandle(handle)) drv->clearRemoteBuffer();
}

JNIEXPORT jint JNICALL
Java_com_tabletalk_desktop_audio_DesktopNativeBridge_nativePopBroadcast(
    JNIEnv* env,
    jobject,
    jlong handle,
    jfloatArray dst,
    jint maxCount
) {
    auto* drv = fromHandle(handle);
    if (!drv || !dst || maxCount <= 0) return 0;
    std::vector<float> buf(static_cast<size_t>(maxCount));
    int32_t popped = drv->popBroadcastMono(buf.data(), maxCount);
    if (popped > 0) {
        env->SetFloatArrayRegion(dst, 0, popped, buf.data());
    }
    return popped;
}

JNIEXPORT void JNICALL
Java_com_tabletalk_desktop_audio_DesktopNativeBridge_nativePushVoipFarEndBlock(
    JNIEnv* env,
    jobject,
    jlong handle,
    jfloatArray samples,
    jint count
) {
    auto* drv = fromHandle(handle);
    if (!drv || !samples || count <= 0) return;
    std::vector<float> buf(static_cast<size_t>(count));
    env->GetFloatArrayRegion(samples, 0, count, buf.data());
    drv->pushVoipFarEndBlock(buf.data(), count);
}

JNIEXPORT jint JNICALL
Java_com_tabletalk_desktop_audio_DesktopNativeBridge_nativePopVoipNearEndTx(
    JNIEnv* env,
    jobject,
    jlong handle,
    jfloatArray dst,
    jint maxCount
) {
    auto* drv = fromHandle(handle);
    if (!drv || !dst || maxCount <= 0) return 0;
    std::vector<float> buf(static_cast<size_t>(maxCount));
    int32_t popped = drv->popVoipNearEndTx(buf.data(), maxCount);
    if (popped > 0) {
        env->SetFloatArrayRegion(dst, 0, popped, buf.data());
    }
    return popped;
}

JNIEXPORT jfloatArray JNICALL
Java_com_tabletalk_desktop_audio_DesktopNativeBridge_nativeReadTelemetryFloats(
    JNIEnv* env,
    jobject,
    jlong handle
) {
    jfloatArray arr = env->NewFloatArray(15);
    auto* drv = fromHandle(handle);
    if (!drv) return arr;
    DesktopTelemetry t = drv->readTelemetry();
    float vals[15] = {
        t.running ? 1.0f : 0.0f,
        static_cast<float>(t.sampleRate),
        static_cast<float>(t.bufferFrames),
        static_cast<float>(t.hardwareBurstFrames),
        t.measuredHwLatencyMs,
        static_cast<float>(t.underrunCount),
        t.dsp.inputDb,
        t.dsp.outputDb,
        t.dsp.gateAttenuationDb,
        t.dsp.noiseFloorDb,
        t.dsp.ancLockDb,
        t.dsp.compGainReductionDb,
        t.dsp.isClipping ? 1.0f : (t.dsp.feedbackGuardClamped ? 2.0f : 0.0f),
        t.dsp.aecErleDb,
        t.dsp.aecDoubleTalk ? 1.0f : 0.0f,
    };
    env->SetFloatArrayRegion(arr, 0, 15, vals);
    return arr;
}

JNIEXPORT jobjectArray JNICALL
Java_com_tabletalk_desktop_audio_DesktopNativeBridge_nativeReadTelemetryLabels(
    JNIEnv* env,
    jobject,
    jlong handle
) {
    jclass strCls = env->FindClass("java/lang/String");
    jobjectArray arr = env->NewObjectArray(3, strCls, nullptr);
    auto* drv = fromHandle(handle);
    DesktopTelemetry t = drv ? drv->readTelemetry() : DesktopTelemetry{};
    const char* strs[3] = {
        t.backendLabel.c_str(),
        t.inputLabel.c_str(),
        t.outputLabel.c_str(),
    };
    for (int i = 0; i < 3; ++i) {
        jstring js = env->NewStringUTF(strs[i]);
        env->SetObjectArrayElement(arr, i, js);
        env->DeleteLocalRef(js);
    }
    return arr;
}

} // extern "C"
