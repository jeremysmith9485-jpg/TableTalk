package com.tabletalk.app.audio

/**
 * JNI wrapper around TableTalk's C++17 Oboe full-duplex audio engine (`libtabletalk_audio.so`).
 */
object OboeNativeBridge {

    init {
        System.loadLibrary("tabletalk_audio")
    }

    data class NativeTelemetry(
        val isRunning: Boolean,
        val needsRestart: Boolean,
        val inputDb: Float,
        val outputDb: Float,
        val gateAttenuationDb: Float,
        val noiseFloorDb: Float,
        val isClipping: Boolean,
        val feedbackGuardClamped: Boolean,
        val sampleRate: Int,
        val framesPerBurst: Int,
        val inputBurstFrames: Int,
        val bufferSizeInFrames: Int,
        val xRunCount: Int,
        val inputCallbacks: Int,
        val measuredHwLatencyMs: Float?,
        val backendLabel: String,
        val isMMapUsed: Boolean = false,
        val isSyncFullDuplex: Boolean = false,
        val unprocessedMicUsed: Boolean = false,
        val ancLockDb: Float = 0f,
        val compGainReductionDb: Float = 0f,
        val aecErleDb: Float = 0f,
        val aecDoubleTalk: Boolean = false,
    )

    private val floatScratch = FloatArray(8)
    private val intScratch = IntArray(16)

    fun start(
        sampleRateOverride: Int,
        bufferProfile: Int,
        manualBufferFrames: Int,
        lockMinimumBuffer: Boolean,
        bypassSpatializer: Boolean,
        useVoiceCommUsage: Boolean,
        isBluetoothOutput: Boolean,
        isUsbOutput: Boolean,
        preferUnprocessedMic: Boolean,
        preferredMicDeviceId: Int,
        preferredOutDeviceId: Int,
        captureSource: Int,
        processingMode: Int,
        fidelityMode: Int,
        micCaptureProfile: Int,
        micGainDb: Float,
        voiceGainDb: Float,
        noiseReductionPercent: Int,
        compressorPercent: Int,
        wdrcEnabled: Boolean = false,
        stereoBalancePercent: Int,
        eqGains: FloatArray,
        perEarEqEnabled: Boolean = false,
        rightEqGains: FloatArray = eqGains,
        btKeepAwakeCarrier: Boolean,
        zeroBacklogDrain: Boolean,
        feedbackGuardActive: Boolean,
        scoMode: Boolean,
        ancEnabled: Boolean,
        ancMode: Int,
        ancStrengthPercent: Int,
        ancDelayMs: Float,
        ancPhaseDeg: Float,
        ancCutoffHz: Float,
        ancMuteVoice: Boolean,
        ancCalibrated: Boolean = false,
        ancSecondaryIr: FloatArray = FloatArray(32).apply { this[0] = 1.0f },
        neuralVoiceLock: Boolean = true,
        beamformingEnabled: Boolean = true,
        voipActive: Boolean = false,
        speakerphoneAecEnabled: Boolean = false,
        voipMixGainDb: Float = 0f,
        voipLocalMonitorEnabled: Boolean = true,
    ): Boolean = nativeStart(
        sampleRateOverride,
        bufferProfile,
        manualBufferFrames,
        lockMinimumBuffer,
        bypassSpatializer,
        useVoiceCommUsage,
        isBluetoothOutput,
        isUsbOutput,
        preferUnprocessedMic,
        preferredMicDeviceId,
        preferredOutDeviceId,
        captureSource,
        processingMode,
        fidelityMode,
        micCaptureProfile,
        micGainDb,
        voiceGainDb,
        noiseReductionPercent,
        compressorPercent,
        wdrcEnabled,
        stereoBalancePercent,
        eqGains,
        perEarEqEnabled,
        rightEqGains,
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
        ancMuteVoice,
        ancCalibrated,
        ancSecondaryIr,
        neuralVoiceLock,
        beamformingEnabled,
        voipActive,
        speakerphoneAecEnabled,
        voipMixGainDb,
        voipLocalMonitorEnabled,
    )

    fun stop() = nativeStop()

    fun updateParams(
        captureSource: Int,
        processingMode: Int,
        fidelityMode: Int,
        micCaptureProfile: Int,
        micGainDb: Float,
        voiceGainDb: Float,
        noiseReductionPercent: Int,
        compressorPercent: Int,
        wdrcEnabled: Boolean = false,
        stereoBalancePercent: Int,
        eqGains: FloatArray,
        perEarEqEnabled: Boolean = false,
        rightEqGains: FloatArray = eqGains,
        btKeepAwakeCarrier: Boolean,
        zeroBacklogDrain: Boolean,
        feedbackGuardActive: Boolean,
        scoMode: Boolean,
        ancEnabled: Boolean,
        ancMode: Int,
        ancStrengthPercent: Int,
        ancDelayMs: Float,
        ancPhaseDeg: Float,
        ancCutoffHz: Float,
        ancMuteVoice: Boolean,
        ancCalibrated: Boolean = false,
        ancSecondaryIr: FloatArray = FloatArray(32).apply { this[0] = 1.0f },
        neuralVoiceLock: Boolean = true,
        beamformingEnabled: Boolean = true,
        voipActive: Boolean = false,
        speakerphoneAecEnabled: Boolean = false,
        voipMixGainDb: Float = 0f,
        voipLocalMonitorEnabled: Boolean = true,
    ) = nativeUpdateParams(
        captureSource,
        processingMode,
        fidelityMode,
        micCaptureProfile,
        micGainDb,
        voiceGainDb,
        noiseReductionPercent,
        compressorPercent,
        wdrcEnabled,
        stereoBalancePercent,
        eqGains,
        perEarEqEnabled,
        rightEqGains,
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
        ancMuteVoice,
        ancCalibrated,
        ancSecondaryIr,
        neuralVoiceLock,
        beamformingEnabled,
        voipActive,
        speakerphoneAecEnabled,
        voipMixGainDb,
        voipLocalMonitorEnabled,
    )

    fun setBufferConfig(
        bufferProfile: Int,
        manualBufferFrames: Int,
        lockMinimumBuffer: Boolean,
    ) = nativeSetBufferConfig(bufferProfile, manualBufferFrames, lockMinimumBuffer)

    fun triggerChime() = nativeTriggerChime()

    fun pushRemoteAudio(samples: FloatArray, count: Int) = nativePushRemoteAudio(samples, count)

    fun pushVoipFarEndBlock(samples: FloatArray, count: Int) = nativePushVoipFarEndBlock(samples, count)

    fun popVoipNearEndTx(outArray: FloatArray, maxCount: Int): Int =
        nativePopVoipNearEndTx(outArray, maxCount)

    fun drainOutputMono(outArray: FloatArray, maxCount: Int): Int =
        nativeDrainOutputMono(outArray, maxCount)

    fun formatBackendLabel(
        apiCode: Int,
        sharingCode: Int,
        isMMapUsed: Boolean,
        outputFormatCode: Int,
        isSyncFullDuplex: Boolean,
    ): String = OboeBackendFormatter.formatBackendLabel(
        apiCode = apiCode,
        sharingCode = sharingCode,
        isMMapUsed = isMMapUsed,
        outputFormatCode = outputFormatCode,
        isSyncFullDuplex = isSyncFullDuplex,
    )

    fun readTelemetry(): NativeTelemetry {
        nativeReadTelemetry(floatScratch, intScratch)
        val apiCode = intScratch[8] / 10
        val sharingCode = intScratch[8] % 10
        val isMMapUsed = intScratch[11] != 0
        val outFmtCode = intScratch[12]
        val isSyncFullDuplex = intScratch[13] != 0
        val unprocessedMicUsed = (intScratch[14] and 2) != 0
        val apiLabel = formatBackendLabel(apiCode, sharingCode, isMMapUsed, outFmtCode, isSyncFullDuplex)
        val hwMs = floatScratch[4]
        return NativeTelemetry(
            isRunning = intScratch[0] != 0,
            needsRestart = intScratch[1] != 0,
            inputDb = floatScratch[0],
            outputDb = floatScratch[1],
            gateAttenuationDb = floatScratch[2],
            noiseFloorDb = floatScratch[3],
            isClipping = intScratch[2] != 0,
            feedbackGuardClamped = intScratch[3] != 0,
            sampleRate = intScratch[4].takeIf { it > 0 } ?: 48000,
            framesPerBurst = intScratch[5].takeIf { it > 0 } ?: 96,
            bufferSizeInFrames = intScratch[6].takeIf { it > 0 } ?: 96,
            xRunCount = intScratch[7],
            inputBurstFrames = intScratch[9].takeIf { it > 0 } ?: 96,
            inputCallbacks = intScratch[10],
            measuredHwLatencyMs = if (hwMs > 0f) hwMs else null,
            backendLabel = apiLabel,
            isMMapUsed = isMMapUsed,
            isSyncFullDuplex = isSyncFullDuplex,
            unprocessedMicUsed = unprocessedMicUsed,
            ancLockDb = floatScratch[5],
            compGainReductionDb = floatScratch[6],
            aecErleDb = floatScratch[7],
            aecDoubleTalk = intScratch[15] != 0,
        )
    }

    private external fun nativeStart(
        sampleRateOverride: Int,
        bufferProfile: Int,
        manualBufferFrames: Int,
        lockMinimumBuffer: Boolean,
        bypassSpatializer: Boolean,
        useVoiceCommUsage: Boolean,
        isBluetoothOutput: Boolean,
        isUsbOutput: Boolean,
        preferUnprocessedMic: Boolean,
        preferredMicDeviceId: Int,
        preferredOutDeviceId: Int,
        captureSource: Int,
        processingMode: Int,
        fidelityMode: Int,
        micCaptureProfile: Int,
        micGainDb: Float,
        voiceGainDb: Float,
        noiseReductionPercent: Int,
        compressorPercent: Int,
        wdrcEnabled: Boolean,
        stereoBalancePercent: Int,
        eqGains: FloatArray,
        perEarEqEnabled: Boolean,
        rightEqGains: FloatArray,
        btKeepAwakeCarrier: Boolean,
        zeroBacklogDrain: Boolean,
        feedbackGuardActive: Boolean,
        scoMode: Boolean,
        ancEnabled: Boolean,
        ancMode: Int,
        ancStrengthPercent: Int,
        ancDelayMs: Float,
        ancPhaseDeg: Float,
        ancCutoffHz: Float,
        ancMuteVoice: Boolean,
        ancCalibrated: Boolean,
        ancSecondaryIr: FloatArray,
        neuralVoiceLock: Boolean,
        beamformingEnabled: Boolean,
        voipActive: Boolean,
        speakerphoneAecEnabled: Boolean,
        voipMixGainDb: Float,
        voipLocalMonitorEnabled: Boolean,
    ): Boolean

    private external fun nativeStop()

    private external fun nativeUpdateParams(
        captureSource: Int,
        processingMode: Int,
        fidelityMode: Int,
        micCaptureProfile: Int,
        micGainDb: Float,
        voiceGainDb: Float,
        noiseReductionPercent: Int,
        compressorPercent: Int,
        wdrcEnabled: Boolean,
        stereoBalancePercent: Int,
        eqGains: FloatArray,
        perEarEqEnabled: Boolean,
        rightEqGains: FloatArray,
        btKeepAwakeCarrier: Boolean,
        zeroBacklogDrain: Boolean,
        feedbackGuardActive: Boolean,
        scoMode: Boolean,
        ancEnabled: Boolean,
        ancMode: Int,
        ancStrengthPercent: Int,
        ancDelayMs: Float,
        ancPhaseDeg: Float,
        ancCutoffHz: Float,
        ancMuteVoice: Boolean,
        ancCalibrated: Boolean,
        ancSecondaryIr: FloatArray,
        neuralVoiceLock: Boolean,
        beamformingEnabled: Boolean,
        voipActive: Boolean,
        speakerphoneAecEnabled: Boolean,
        voipMixGainDb: Float,
        voipLocalMonitorEnabled: Boolean,
    )

    private external fun nativeSetBufferConfig(
        bufferProfile: Int,
        manualBufferFrames: Int,
        lockMinimumBuffer: Boolean,
    )

    private external fun nativeTriggerChime()

    private external fun nativePushRemoteAudio(samples: FloatArray, count: Int)

    private external fun nativePushVoipFarEndBlock(samples: FloatArray, count: Int)

    private external fun nativePopVoipNearEndTx(outArray: FloatArray, maxCount: Int): Int

    private external fun nativeDrainOutputMono(outArray: FloatArray, maxCount: Int): Int

    private external fun nativeReadTelemetry(outFloats: FloatArray, outInts: IntArray)
}
