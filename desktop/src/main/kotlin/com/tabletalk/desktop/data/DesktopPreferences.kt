package com.tabletalk.desktop.data

import com.tabletalk.app.model.AncMode
import com.tabletalk.app.model.AudioFidelityMode
import com.tabletalk.app.model.BufferProfile
import com.tabletalk.app.model.CaptureSource
import com.tabletalk.app.model.DspSettings
import com.tabletalk.app.model.MicCaptureProfile
import com.tabletalk.app.model.PlatformCapabilities
import com.tabletalk.app.model.ProcessingMode
import com.tabletalk.app.model.StreamCodec
import com.tabletalk.app.model.TableWorkspace
import com.tabletalk.app.model.VocalProfile
import com.tabletalk.app.model.VoipAecMode
import com.tabletalk.app.vision.MapCamCalibrationConfig
import com.tabletalk.app.vision.MapCamPresetCodec
import com.tabletalk.desktop.audio.DesktopAudioConfig
import com.tabletalk.desktop.audio.DesktopDriverBackend
import java.util.prefs.Preferences

/**
 * Persists Tabletop DSP settings and Desktop driver/endpoint selections via `java.util.prefs.Preferences`.
 */
class DesktopPreferences(
    private val nodeName: String = "com/tabletalk/desktop",
    private val platformCapabilities: PlatformCapabilities = PlatformCapabilities.detectDesktopFromOsName(),
) {
    private val prefs: Preferences = Preferences.userRoot().node(nodeName)

    fun loadSettings(): DspSettings {
        val defaults = DspSettings(userName = platformCapabilities.defaultUserName)
        val eqCsv = prefs.get("eqGains", defaults.eqGains.joinToString(","))
        val eq = eqCsv.split(',').mapNotNull { it.trim().toFloatOrNull() }
            .takeIf { it.size == 6 } ?: defaults.eqGains
        val rightEqCsv = prefs.get("rightEqGains", defaults.rightEqGains.joinToString(","))
        val rightEq = rightEqCsv.split(',').mapNotNull { it.trim().toFloatOrNull() }
            .takeIf { it.size == 6 } ?: defaults.rightEqGains
        val irCsv = prefs.get("ancSecondaryIr", "")
        val ir = irCsv.split(',').mapNotNull { it.trim().toFloatOrNull() }
            .takeIf { it.size == 32 } ?: defaults.ancSecondaryIr

        return DspSettings(
            captureSource = CaptureSource.entries.firstOrNull { it.name == prefs.get("captureSource", null) }
                ?: defaults.captureSource,
            micGainDb = prefs.getFloat("micGainDb", defaults.micGainDb).coerceIn(-12f, 18f),
            voiceGainDb = prefs.getFloat("voiceGainDb", defaults.voiceGainDb).coerceIn(0f, 24f),
            noiseReductionPercent = prefs.getInt("noiseReductionPercent", defaults.noiseReductionPercent).coerceIn(0, 100),
            compressorPercent = prefs.getInt("compressorPercent", defaults.compressorPercent).coerceIn(0, 100),
            wdrcEnabled = prefs.getBoolean("wdrcEnabled", defaults.wdrcEnabled),
            stereoBalancePercent = prefs.getInt("stereoBalancePercent", defaults.stereoBalancePercent).coerceIn(-100, 100),
            processingMode = ProcessingMode.entries.firstOrNull { it.name == prefs.get("processingMode", null) }
                ?: defaults.processingMode,
            fidelityMode = AudioFidelityMode.entries.firstOrNull { it.name == prefs.get("fidelityMode", null) }
                ?: defaults.fidelityMode,
            vocalProfile = VocalProfile.entries.firstOrNull { it.name == prefs.get("vocalProfile", null) }
                ?: defaults.vocalProfile,
            eqGains = eq,
            perEarEqEnabled = prefs.getBoolean("perEarEqEnabled", defaults.perEarEqEnabled),
            rightEqGains = rightEq,
            streamCodec = StreamCodec.entries.firstOrNull { it.name == prefs.get("streamCodec", null) }
                ?: defaults.streamCodec,
            bufferProfile = BufferProfile.entries.firstOrNull { it.name == prefs.get("bufferProfile", null) }
                ?: defaults.bufferProfile,
            manualBufferFrames = prefs.getInt("manualBufferFrames", defaults.manualBufferFrames).coerceIn(0, 2048),
            lockMinimumBuffer = prefs.getBoolean("lockMinimumBuffer", defaults.lockMinimumBuffer),
            btKeepAwakeCarrier = prefs.getBoolean("btKeepAwakeCarrier", defaults.btKeepAwakeCarrier),
            zeroBacklogDrain = prefs.getBoolean("zeroBacklogDrain", defaults.zeroBacklogDrain),
            micCaptureProfile = MicCaptureProfile.entries.firstOrNull { it.name == prefs.get("micCaptureProfile", null) }
                ?: defaults.micCaptureProfile,
            feedbackGuardOverride = prefs.getBoolean("feedbackGuardOverride", defaults.feedbackGuardOverride),
            ancEnabled = prefs.getBoolean("ancEnabled", defaults.ancEnabled),
            ancMode = AncMode.entries.firstOrNull { it.name == prefs.get("ancMode", null) } ?: defaults.ancMode,
            ancStrengthPercent = prefs.getInt("ancStrengthPercent", defaults.ancStrengthPercent).coerceIn(0, 100),
            ancDelayMs = prefs.getFloat("ancDelayMs", defaults.ancDelayMs).coerceIn(0f, 25f),
            ancPhaseDeg = prefs.getFloat("ancPhaseDeg", defaults.ancPhaseDeg).coerceIn(-180f, 180f),
            ancCutoffHz = prefs.getFloat("ancCutoffHz", defaults.ancCutoffHz).coerceIn(80f, 600f),
            ancMuteVoice = prefs.getBoolean("ancMuteVoice", defaults.ancMuteVoice),
            ancCalibrated = prefs.getBoolean("ancCalibrated", defaults.ancCalibrated),
            ancSecondaryIr = ir,
            neuralVoiceLock = prefs.getBoolean("neuralVoiceLock", defaults.neuralVoiceLock),
            beamformingEnabled = prefs.getBoolean("beamformingEnabled", defaults.beamformingEnabled),
            voipAecMode = VoipAecMode.entries.firstOrNull { it.name == prefs.get("voipAecMode", null) }
                ?: defaults.voipAecMode,
            voipMixGainDb = prefs.getFloat("voipMixGainDb", defaults.voipMixGainDb).coerceIn(-12f, 12f),
            voipLocalMonitorEnabled = prefs.getBoolean("voipLocalMonitorEnabled", defaults.voipLocalMonitorEnabled),
            joinMutedByDefault = prefs.getBoolean("joinMutedByDefault", defaults.joinMutedByDefault),
            pushToTalkEnabled = prefs.getBoolean("pushToTalkEnabled", defaults.pushToTalkEnabled),
            darkThemeMode = prefs.getBoolean("darkThemeMode", defaults.darkThemeMode),
            keepScreenOn = prefs.getBoolean("keepScreenOn", defaults.keepScreenOn),
            serverOrigin = prefs.get("serverOrigin", defaults.serverOrigin),
            userName = prefs.get("userName", defaults.userName),
        )
    }

    fun saveSettings(s: DspSettings) {
        prefs.put("captureSource", s.captureSource.name)
        prefs.putFloat("micGainDb", s.micGainDb)
        prefs.putFloat("voiceGainDb", s.voiceGainDb)
        prefs.putInt("noiseReductionPercent", s.noiseReductionPercent)
        prefs.putInt("compressorPercent", s.compressorPercent)
        prefs.putBoolean("wdrcEnabled", s.wdrcEnabled)
        prefs.putInt("stereoBalancePercent", s.stereoBalancePercent)
        prefs.put("processingMode", s.processingMode.name)
        prefs.put("fidelityMode", s.fidelityMode.name)
        prefs.put("vocalProfile", s.vocalProfile.name)
        prefs.put("eqGains", s.eqGains.joinToString(","))
        prefs.putBoolean("perEarEqEnabled", s.perEarEqEnabled)
        prefs.put("rightEqGains", s.rightEqGains.joinToString(","))
        prefs.put("streamCodec", s.streamCodec.name)
        prefs.put("bufferProfile", s.bufferProfile.name)
        prefs.putInt("manualBufferFrames", s.manualBufferFrames)
        prefs.putBoolean("lockMinimumBuffer", s.lockMinimumBuffer)
        prefs.putBoolean("btKeepAwakeCarrier", s.btKeepAwakeCarrier)
        prefs.putBoolean("zeroBacklogDrain", s.zeroBacklogDrain)
        prefs.put("micCaptureProfile", s.micCaptureProfile.name)
        prefs.putBoolean("feedbackGuardOverride", s.feedbackGuardOverride)
        prefs.putBoolean("ancEnabled", s.ancEnabled)
        prefs.put("ancMode", s.ancMode.name)
        prefs.putInt("ancStrengthPercent", s.ancStrengthPercent)
        prefs.putFloat("ancDelayMs", s.ancDelayMs)
        prefs.putFloat("ancPhaseDeg", s.ancPhaseDeg)
        prefs.putFloat("ancCutoffHz", s.ancCutoffHz)
        prefs.putBoolean("ancMuteVoice", s.ancMuteVoice)
        prefs.putBoolean("ancCalibrated", s.ancCalibrated)
        prefs.put("ancSecondaryIr", s.ancSecondaryIr.joinToString(","))
        prefs.putBoolean("neuralVoiceLock", s.neuralVoiceLock)
        prefs.putBoolean("beamformingEnabled", s.beamformingEnabled)
        prefs.put("voipAecMode", s.voipAecMode.name)
        prefs.putFloat("voipMixGainDb", s.voipMixGainDb)
        prefs.putBoolean("voipLocalMonitorEnabled", s.voipLocalMonitorEnabled)
        prefs.putBoolean("joinMutedByDefault", s.joinMutedByDefault)
        prefs.putBoolean("pushToTalkEnabled", s.pushToTalkEnabled)
        prefs.putBoolean("darkThemeMode", s.darkThemeMode)
        prefs.putBoolean("keepScreenOn", s.keepScreenOn)
        prefs.put("serverOrigin", s.serverOrigin)
        prefs.put("userName", s.userName)
    }

    fun loadDesktopConfig(): DesktopAudioConfig = DesktopAudioConfig(
        driverBackend = DesktopDriverBackend.fromName(prefs.get("desktopBackend", null))
            .sanitizeForTarget(platformCapabilities.target),
        selectedInputId = prefs.get("desktopInputId", ""),
        selectedOutputId = prefs.get("desktopOutputId", ""),
        linuxVirtualMicEnabled = if (platformCapabilities.supportsLinuxVirtualMic) {
            prefs.getBoolean("linuxVirtualMicEnabled", false)
        } else {
            false
        },
    )

    fun saveDesktopConfig(cfg: DesktopAudioConfig) {
        prefs.put("desktopBackend", cfg.driverBackend.name)
        prefs.put("desktopInputId", cfg.selectedInputId)
        prefs.put("desktopOutputId", cfg.selectedOutputId)
        prefs.putBoolean("linuxVirtualMicEnabled", cfg.linuxVirtualMicEnabled)
    }

    fun loadMapCamPresets(): Map<String, MapCamCalibrationConfig> =
        MapCamPresetCodec.decodePresets(prefs.get("mapCamPresetsJson", null))

    fun saveMapCamPresets(presets: Map<String, MapCamCalibrationConfig>) {
        prefs.put("mapCamPresetsJson", MapCamPresetCodec.encodePresets(presets))
    }

    fun loadLastWorkspace(): TableWorkspace =
        TableWorkspace.fromName(prefs.get("lastWorkspace", null))

    fun saveLastWorkspace(workspace: TableWorkspace) {
        prefs.put("lastWorkspace", workspace.name)
    }
}
