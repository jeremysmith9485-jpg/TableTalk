package com.tabletalk.desktop.audio

import com.tabletalk.app.model.CaptureSource
import com.tabletalk.app.model.DspSettings
import com.tabletalk.app.model.PlatformTarget
import java.io.File
import java.nio.file.Files

enum class DesktopDriverBackend(val code: Int, val label: String) {
    AUTO(0, "Auto Low-Latency"),
    WASAPI_SHARED_RAW(1, "WASAPI Shared Raw"),
    WASAPI_EXCLUSIVE(2, "WASAPI Exclusive"),
    ASIO(3, "ASIO Direct"),
    PIPEWIRE_RT(4, "PipeWire RT"),
    ALSA_MMAP(5, "ALSA mmap"),
    JAVASOUND(6, "JVM JavaSound"),
    ;

    fun sanitizeForTarget(target: PlatformTarget): DesktopDriverBackend =
        if (this in supportedForTarget(target)) this else AUTO

    companion object {
        fun supportedForTarget(target: PlatformTarget): List<DesktopDriverBackend> = when (target) {
            PlatformTarget.WINDOWS -> listOf(
                AUTO,
                WASAPI_SHARED_RAW,
                WASAPI_EXCLUSIVE,
                ASIO,
                JAVASOUND,
            )
            PlatformTarget.LINUX -> listOf(
                AUTO,
                PIPEWIRE_RT,
                ALSA_MMAP,
                JAVASOUND,
            )
            else -> listOf(AUTO, JAVASOUND)
        }

        fun fromName(name: String?): DesktopDriverBackend =
            entries.firstOrNull { it.name == name } ?: AUTO
    }
}

data class AudioEndpointEntry(
    val id: String,
    val name: String,
    val isInput: Boolean,
    val isDefault: Boolean,
)

data class DesktopAudioConfig(
    val driverBackend: DesktopDriverBackend = DesktopDriverBackend.AUTO,
    val selectedInputId: String = "",
    val selectedOutputId: String = "",
    val linuxVirtualMicEnabled: Boolean = false,
)

data class NativeTelemetrySnapshot(
    val running: Boolean = false,
    val sampleRate: Int = 48000,
    val bufferFrames: Int = 128,
    val hardwareBurstFrames: Int = 128,
    val measuredHwLatencyMs: Float = 0f,
    val underrunCount: Int = 0,
    val inputDb: Float = -85f,
    val outputDb: Float = -85f,
    val gateAttenuationDb: Float = 0f,
    val noiseFloorDb: Float = -62f,
    val ancLockDb: Float = 0f,
    val compGainReductionDb: Float = 0f,
    val isClipping: Boolean = false,
    val feedbackGuardClamped: Boolean = false,
    val aecErleDb: Float = 0f,
    val aecDoubleTalk: Boolean = false,
    val backendLabel: String = "",
    val inputLabel: String = "",
    val outputLabel: String = "",
)

/**
 * JNI wrapper for `tabletalk_desktop_audio.dll` / `libtabletalk_desktop_audio.so`.
 * Extracts the bundled native library from classpath resources if available; otherwise
 * marks [isAvailable] = false so [DesktopAudioEngine] falls back cleanly to JVM JavaSound.
 */
object DesktopNativeBridge {
    val isAvailable: Boolean = loadNativeLibrary()

    private fun loadNativeLibrary(): Boolean {
        val osName = System.getProperty("os.name").orEmpty().lowercase()
        val archRaw = System.getProperty("os.arch").orEmpty().lowercase()
        val isWin = osName.contains("win")
        val isLinux = osName.contains("linux")
        if (!isWin && !isLinux) return false

        val osTag = if (isWin) "windows" else "linux"
        val archTag = if (archRaw.contains("aarch64") || archRaw.contains("arm64")) "arm64" else "x86_64"
        val fileName = if (isWin) "tabletalk_desktop_audio.dll" else "libtabletalk_desktop_audio.so"
        val resPath = "/native/$osTag-$archTag/$fileName"

        val extracted = runCatching {
            val stream = DesktopNativeBridge::class.java.getResourceAsStream(resPath) ?: return@runCatching null
            val tmpDir = Files.createTempDirectory("tabletalk-native").toFile().apply { deleteOnExit() }
            val outFile = File(tmpDir, fileName).apply { deleteOnExit() }
            stream.use { input -> outFile.outputStream().use { output -> input.copyTo(output) } }
            System.load(outFile.absolutePath)
            true
        }.getOrNull()
        if (extracted == true) return true

        return runCatching {
            System.loadLibrary("tabletalk_desktop_audio")
            true
        }.getOrDefault(false)
    }

    fun createDriver(): Long = if (isAvailable) nativeCreate() else 0L

    fun destroyDriver(handle: Long) {
        if (isAvailable && handle != 0L) nativeDestroy(handle)
    }

    fun listEndpoints(handle: Long): List<AudioEndpointEntry> {
        if (!isAvailable || handle == 0L) return emptyList()
        val rows = nativeListEndpoints(handle) ?: return emptyList()
        return rows.mapNotNull { row ->
            val parts = row.split('|', limit = 4)
            if (parts.size < 4) null else AudioEndpointEntry(
                id = parts[2],
                name = parts[3],
                isInput = parts[0] == "1",
                isDefault = parts[1] == "1",
            )
        }
    }

    fun start(
        handle: Long,
        config: DesktopAudioConfig,
        settings: DspSettings,
        headphonesConnected: Boolean = true,
    ): Boolean {
        if (!isAvailable || handle == 0L) return false
        val speakerphoneAec = settings.voipActive && settings.voipAecMode.resolveSpeakerphoneAec(headphonesConnected)
        return nativeStart(
            handle = handle,
            backendCode = config.driverBackend.code,
            inputId = config.selectedInputId,
            outputId = config.selectedOutputId,
            virtualMicEnabled = config.linuxVirtualMicEnabled,
            captureSource = when (settings.captureSource) {
                CaptureSource.PHONE_MIC -> 0
                CaptureSource.TEST_ROOM_SIM -> 1
                CaptureSource.REMOTE_TABLE -> 2
            },
            processingMode = settings.processingMode.ordinal,
            fidelityMode = settings.fidelityMode.ordinal,
            micCaptureProfile = settings.micCaptureProfile.ordinal,
            micGainDb = settings.micGainDb,
            voiceGainDb = settings.voiceGainDb,
            noiseReductionPercent = settings.noiseReductionPercent,
            compressorPercent = settings.compressorPercent,
            wdrcEnabled = settings.wdrcEnabled,
            stereoBalancePercent = settings.stereoBalancePercent,
            eqGains = settings.eqGains.toFloatArray(),
            perEarEqEnabled = settings.perEarEqEnabled,
            rightEqGains = settings.rightEqGains.toFloatArray(),
            btKeepAwakeCarrier = settings.btKeepAwakeCarrier,
            zeroBacklogDrain = settings.zeroBacklogDrain,
            feedbackGuardActive = false,
            scoMode = false,
            ancEnabled = settings.ancEnabled,
            ancMode = settings.ancMode.ordinal,
            ancStrengthPercent = settings.ancStrengthPercent,
            ancDelayMs = settings.ancDelayMs,
            ancPhaseDeg = settings.ancPhaseDeg,
            ancCutoffHz = settings.ancCutoffHz,
            ancMuteVoice = settings.ancMuteVoice,
            ancCalibrated = settings.ancCalibrated,
            ancSecondaryIr = settings.ancSecondaryIr.toFloatArray(),
            neuralVoiceLock = settings.neuralVoiceLock,
            beamformingEnabled = settings.beamformingEnabled,
            voipActive = settings.voipActive,
            speakerphoneAecEnabled = speakerphoneAec,
            voipMixGainDb = settings.voipMixGainDb,
            voipLocalMonitorEnabled = settings.voipLocalMonitorEnabled,
            bufferProfile = settings.bufferProfile.ordinal,
            manualBufferFrames = settings.manualBufferFrames,
            lockMinimumBuffer = settings.lockMinimumBuffer,
        )
    }

    fun stop(handle: Long) {
        if (isAvailable && handle != 0L) nativeStop(handle)
    }

    fun updateSettings(
        handle: Long,
        settings: DspSettings,
        headphonesConnected: Boolean = true,
    ) {
        if (!isAvailable || handle == 0L) return
        val speakerphoneAec = settings.voipActive && settings.voipAecMode.resolveSpeakerphoneAec(headphonesConnected)
        nativeUpdateParams(
            handle = handle,
            captureSource = when (settings.captureSource) {
                CaptureSource.PHONE_MIC -> 0
                CaptureSource.TEST_ROOM_SIM -> 1
                CaptureSource.REMOTE_TABLE -> 2
            },
            processingMode = settings.processingMode.ordinal,
            fidelityMode = settings.fidelityMode.ordinal,
            micCaptureProfile = settings.micCaptureProfile.ordinal,
            micGainDb = settings.micGainDb,
            voiceGainDb = settings.voiceGainDb,
            noiseReductionPercent = settings.noiseReductionPercent,
            compressorPercent = settings.compressorPercent,
            wdrcEnabled = settings.wdrcEnabled,
            stereoBalancePercent = settings.stereoBalancePercent,
            eqGains = settings.eqGains.toFloatArray(),
            perEarEqEnabled = settings.perEarEqEnabled,
            rightEqGains = settings.rightEqGains.toFloatArray(),
            btKeepAwakeCarrier = settings.btKeepAwakeCarrier,
            zeroBacklogDrain = settings.zeroBacklogDrain,
            feedbackGuardActive = false,
            scoMode = false,
            ancEnabled = settings.ancEnabled,
            ancMode = settings.ancMode.ordinal,
            ancStrengthPercent = settings.ancStrengthPercent,
            ancDelayMs = settings.ancDelayMs,
            ancPhaseDeg = settings.ancPhaseDeg,
            ancCutoffHz = settings.ancCutoffHz,
            ancMuteVoice = settings.ancMuteVoice,
            ancCalibrated = settings.ancCalibrated,
            ancSecondaryIr = settings.ancSecondaryIr.toFloatArray(),
            neuralVoiceLock = settings.neuralVoiceLock,
            beamformingEnabled = settings.beamformingEnabled,
            voipActive = settings.voipActive,
            speakerphoneAecEnabled = speakerphoneAec,
            voipMixGainDb = settings.voipMixGainDb,
            voipLocalMonitorEnabled = settings.voipLocalMonitorEnabled,
            bufferProfile = settings.bufferProfile.ordinal,
            manualBufferFrames = settings.manualBufferFrames,
            lockMinimumBuffer = settings.lockMinimumBuffer,
        )
    }

    fun playChime(handle: Long) {
        if (isAvailable && handle != 0L) nativePlayChime(handle)
    }

    fun pushRemoteSamples(handle: Long, samples: FloatArray, count: Int) {
        if (isAvailable && handle != 0L && count > 0) nativePushRemoteSamples(handle, samples, count)
    }

    fun clearRemote(handle: Long) {
        if (isAvailable && handle != 0L) nativeClearRemote(handle)
    }

    fun popBroadcast(handle: Long, dst: FloatArray, maxCount: Int): Int {
        if (!isAvailable || handle == 0L) return 0
        return nativePopBroadcast(handle, dst, maxCount)
    }

    fun pushVoipFarEndBlock(handle: Long, samples: FloatArray, count: Int) {
        if (isAvailable && handle != 0L && count > 0) {
            nativePushVoipFarEndBlock(handle, samples, count)
        }
    }

    fun popVoipNearEndTx(handle: Long, dst: FloatArray, maxCount: Int): Int {
        if (!isAvailable || handle == 0L || maxCount <= 0) return 0
        return nativePopVoipNearEndTx(handle, dst, maxCount)
    }

    fun readTelemetry(handle: Long): NativeTelemetrySnapshot {
        if (!isAvailable || handle == 0L) return NativeTelemetrySnapshot()
        val f = nativeReadTelemetryFloats(handle)
        val labels = nativeReadTelemetryLabels(handle)
        val flags = f[12].toInt()
        return NativeTelemetrySnapshot(
            running = f[0] > 0.5f,
            sampleRate = f[1].toInt(),
            bufferFrames = f[2].toInt(),
            hardwareBurstFrames = f[3].toInt(),
            measuredHwLatencyMs = f[4],
            underrunCount = f[5].toInt(),
            inputDb = f[6],
            outputDb = f[7],
            gateAttenuationDb = f[8],
            noiseFloorDb = f[9],
            ancLockDb = f[10],
            compGainReductionDb = f[11],
            isClipping = (flags and 1) != 0,
            feedbackGuardClamped = (flags and 2) != 0,
            aecErleDb = f.getOrElse(13) { 0f },
            aecDoubleTalk = f.getOrElse(14) { 0f } > 0.5f,
            backendLabel = labels.getOrElse(0) { "" },
            inputLabel = labels.getOrElse(1) { "" },
            outputLabel = labels.getOrElse(2) { "" },
        )
    }

    private external fun nativeCreate(): Long
    private external fun nativeDestroy(handle: Long)
    private external fun nativeListEndpoints(handle: Long): Array<String>?
    private external fun nativeStart(
        handle: Long,
        backendCode: Int,
        inputId: String,
        outputId: String,
        virtualMicEnabled: Boolean,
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
        bufferProfile: Int,
        manualBufferFrames: Int,
        lockMinimumBuffer: Boolean,
    ): Boolean

    private external fun nativeStop(handle: Long)
    private external fun nativeUpdateParams(
        handle: Long,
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
        bufferProfile: Int,
        manualBufferFrames: Int,
        lockMinimumBuffer: Boolean,
    )

    private external fun nativePlayChime(handle: Long)
    private external fun nativePushRemoteSamples(handle: Long, samples: FloatArray, count: Int)
    private external fun nativeClearRemote(handle: Long)
    private external fun nativePopBroadcast(handle: Long, dst: FloatArray, maxCount: Int): Int
    private external fun nativePushVoipFarEndBlock(handle: Long, samples: FloatArray, count: Int)
    private external fun nativePopVoipNearEndTx(handle: Long, dst: FloatArray, maxCount: Int): Int
    private external fun nativeReadTelemetryFloats(handle: Long): FloatArray
    private external fun nativeReadTelemetryLabels(handle: Long): Array<String>
}
