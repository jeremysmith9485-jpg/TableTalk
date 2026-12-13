package com.tabletalk.app.data

import android.content.Context
import android.content.SharedPreferences
import com.tabletalk.app.model.AncMode
import com.tabletalk.app.model.AudioFidelityMode
import com.tabletalk.app.model.BtRouteProfile
import com.tabletalk.app.model.BufferProfile
import com.tabletalk.app.model.CaptureSource
import com.tabletalk.app.model.DspSettings
import com.tabletalk.app.model.LoopbackResult
import com.tabletalk.app.model.MicCaptureProfile
import com.tabletalk.app.model.ProcessingMode
import com.tabletalk.app.model.StreamCodec
import com.tabletalk.app.model.TableWorkspace
import com.tabletalk.app.model.VocalProfile
import com.tabletalk.app.model.VoipAecMode
import com.tabletalk.app.vision.MapCamCalibrationConfig
import com.tabletalk.app.vision.MapCamPresetCodec
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local SharedPreferences persistence for TableTone DSP settings and loopback history.
 */
class TableTonePreferences(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadSettings(): DspSettings {
        val raw = prefs.getString(KEY_DSP_SETTINGS, null) ?: return DspSettings()
        return runCatching {
            val json = JSONObject(raw)
            val eqArray = json.optJSONArray("eqGains")
            val eqGains = if (eqArray != null && eqArray.length() == 6) {
                List(6) { idx -> eqArray.optDouble(idx, 0.0).toFloat().coerceIn(-12f, 12f) }
            } else {
                VocalProfile.CONFERENCE.gainsDb
            }
            val rightEqArray = json.optJSONArray("rightEqGains")
            val rightEqGains = if (rightEqArray != null && rightEqArray.length() == 6) {
                List(6) { idx -> rightEqArray.optDouble(idx, 0.0).toFloat().coerceIn(-12f, 12f) }
            } else {
                eqGains
            }
            DspSettings(
                captureSource = parseEnum(json.optString("captureSource"), CaptureSource.PHONE_MIC),
                micGainDb = json.optDouble("micGainDb", 12.0).toFloat().coerceIn(-12f, 18f),
                voiceGainDb = json.optDouble("voiceGainDb", 10.0).toFloat().coerceIn(0f, 24f),
                noiseReductionPercent = json.optInt("noiseReductionPercent", 65).coerceIn(0, 100),
                compressorPercent = json.optInt("compressorPercent", 40).coerceIn(0, 100),
                wdrcEnabled = json.optBoolean("wdrcEnabled", false),
                stereoBalancePercent = json.optInt("stereoBalancePercent", 0).coerceIn(-100, 100),
                processingMode = ProcessingMode.fromWire(json.optString("processingMode")),
                fidelityMode = AudioFidelityMode.fromWire(json.optString("fidelityMode")),
                vocalProfile = parseEnum(json.optString("vocalProfile"), VocalProfile.CONFERENCE),
                eqGains = eqGains,
                perEarEqEnabled = json.optBoolean("perEarEqEnabled", false),
                rightEqGains = rightEqGains,
                btRouteProfile = parseEnum(json.optString("btRouteProfile"), BtRouteProfile.AUTO),
                streamCodec = StreamCodec.fromWire(json.optString("streamCodec")),
                bufferProfile = parseEnum(json.optString("bufferProfile"), BufferProfile.ULTRA_1X),
                sampleRateOverride = json.optInt("sampleRateOverride", 0),
                manualBufferFrames = json.optInt("manualBufferFrames", 0),
                lockMinimumBuffer = json.optBoolean("lockMinimumBuffer", false),
                btKeepAwakeCarrier = json.optBoolean("btKeepAwakeCarrier", false),
                zeroBacklogDrain = json.optBoolean("zeroBacklogDrain", true),
                bypassSpatializer = json.optBoolean("bypassSpatializer", true),
                micCaptureProfile = parseEnum(
                    json.optString("micCaptureProfile"),
                    MicCaptureProfile.TABLETOP_PURE,
                ),
                feedbackGuardOverride = json.optBoolean("feedbackGuardOverride", false),
                ancEnabled = json.optBoolean("ancEnabled", false),
                ancMode = AncMode.fromWire(json.optString("ancMode")),
                ancStrengthPercent = json.optInt("ancStrengthPercent", 60).coerceIn(0, 100),
                ancDelayMs = json.optDouble("ancDelayMs", 8.0).toFloat().coerceIn(0f, 25f),
                ancPhaseDeg = json.optDouble("ancPhaseDeg", 0.0).toFloat().coerceIn(-180f, 180f),
                ancCutoffHz = json.optDouble("ancCutoffHz", 260.0).toFloat().coerceIn(80f, 600f),
                ancMuteVoice = json.optBoolean("ancMuteVoice", false),
                ancCalibrated = json.optBoolean("ancCalibrated", false),
                ancSecondaryIr = run {
                    val irArr = json.optJSONArray("ancSecondaryIr")
                    if (irArr != null && irArr.length() == 32) {
                        List(32) { idx -> irArr.optDouble(idx, if (idx == 0) 1.0 else 0.0).toFloat().coerceIn(-4f, 4f) }
                    } else {
                        listOf(1.0f) + List(31) { 0.0f }
                    }
                },
                neuralVoiceLock = json.optBoolean("neuralVoiceLock", true),
                beamformingEnabled = json.optBoolean("beamformingEnabled", true),
                voipAecMode = parseEnum(json.optString("voipAecMode"), VoipAecMode.AUTO_BY_ROUTE),
                voipMixGainDb = json.optDouble("voipMixGainDb", 0.0).toFloat().coerceIn(-12f, 12f),
                voipLocalMonitorEnabled = json.optBoolean("voipLocalMonitorEnabled", false),
                joinMutedByDefault = json.optBoolean("joinMutedByDefault", false),
                pushToTalkEnabled = json.optBoolean("pushToTalkEnabled", false),
                darkThemeMode = json.optBoolean("darkThemeMode", false),
                keepScreenOn = json.optBoolean("keepScreenOn", true),
                serverOrigin = json.optString("serverOrigin", "https://tabletone.ai.studio")
                    .ifBlank { "https://tabletone.ai.studio" },
                userName = json.optString("userName", "Table Guest").ifBlank { "Table Guest" },
            )
        }.getOrDefault(DspSettings())
    }

    fun saveSettings(settings: DspSettings) {
        val eqArray = JSONArray().apply {
            settings.eqGains.forEach { put(it.toDouble()) }
        }
        val rightEqArray = JSONArray().apply {
            settings.rightEqGains.forEach { put(it.toDouble()) }
        }
        val json = JSONObject().apply {
            put("captureSource", settings.captureSource.name)
            put("micGainDb", settings.micGainDb.toDouble())
            put("voiceGainDb", settings.voiceGainDb.toDouble())
            put("noiseReductionPercent", settings.noiseReductionPercent)
            put("compressorPercent", settings.compressorPercent)
            put("wdrcEnabled", settings.wdrcEnabled)
            put("stereoBalancePercent", settings.stereoBalancePercent)
            put("processingMode", settings.processingMode.wireValue)
            put("fidelityMode", settings.fidelityMode.wireValue)
            put("vocalProfile", settings.vocalProfile.name)
            put("eqGains", eqArray)
            put("perEarEqEnabled", settings.perEarEqEnabled)
            put("rightEqGains", rightEqArray)
            put("btRouteProfile", settings.btRouteProfile.name)
            put("streamCodec", settings.streamCodec.wireValue)
            put("bufferProfile", settings.bufferProfile.name)
            put("sampleRateOverride", settings.sampleRateOverride)
            put("manualBufferFrames", settings.manualBufferFrames)
            put("lockMinimumBuffer", settings.lockMinimumBuffer)
            put("btKeepAwakeCarrier", settings.btKeepAwakeCarrier)
            put("zeroBacklogDrain", settings.zeroBacklogDrain)
            put("bypassSpatializer", settings.bypassSpatializer)
            put("micCaptureProfile", settings.micCaptureProfile.name)
            put("feedbackGuardOverride", settings.feedbackGuardOverride)
            put("ancEnabled", settings.ancEnabled)
            put("ancMode", settings.ancMode.wireValue)
            put("ancStrengthPercent", settings.ancStrengthPercent)
            put("ancDelayMs", settings.ancDelayMs.toDouble())
            put("ancPhaseDeg", settings.ancPhaseDeg.toDouble())
            put("ancCutoffHz", settings.ancCutoffHz.toDouble())
            put("ancMuteVoice", settings.ancMuteVoice)
            put("ancCalibrated", settings.ancCalibrated)
            put(
                "ancSecondaryIr",
                JSONArray().apply {
                    settings.ancSecondaryIr.take(32).forEach { put(it.toDouble()) }
                },
            )
            put("neuralVoiceLock", settings.neuralVoiceLock)
            put("beamformingEnabled", settings.beamformingEnabled)
            put("voipAecMode", settings.voipAecMode.name)
            put("voipMixGainDb", settings.voipMixGainDb.toDouble())
            put("voipLocalMonitorEnabled", settings.voipLocalMonitorEnabled)
            put("joinMutedByDefault", settings.joinMutedByDefault)
            put("pushToTalkEnabled", settings.pushToTalkEnabled)
            put("darkThemeMode", settings.darkThemeMode)
            put("keepScreenOn", settings.keepScreenOn)
            put("serverOrigin", settings.serverOrigin)
            put("userName", settings.userName)
        }
        prefs.edit().putString(KEY_DSP_SETTINGS, json.toString()).apply()
    }

    fun loadLoopbackHistory(): List<LoopbackResult> {
        val raw = prefs.getString(KEY_LOOPBACK_HISTORY, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val item = arr.getJSONObject(i)
                    add(
                        LoopbackResult(
                            id = item.optLong("id", i.toLong()),
                            measuredMs = item.optDouble("measuredMs", 0.0).toFloat(),
                            confidence = item.optDouble("confidence", 0.0).toFloat(),
                            routeLabel = item.optString("routeLabel", "Bluetooth"),
                            bufferProfile = parseEnum(
                                item.optString("bufferProfile"),
                                BufferProfile.ULTRA_1X,
                            ),
                            sampleRate = item.optInt("sampleRate", 48000),
                            timestampMs = item.optLong("timestampMs", 0L),
                        ),
                    )
                }
            }.take(MAX_LOOPBACK_HISTORY)
        }.getOrDefault(emptyList())
    }

    fun saveLoopbackHistory(history: List<LoopbackResult>) {
        val arr = JSONArray()
        history.take(MAX_LOOPBACK_HISTORY).forEach { entry ->
            arr.put(
                JSONObject().apply {
                    put("id", entry.id)
                    put("measuredMs", entry.measuredMs.toDouble())
                    put("confidence", entry.confidence.toDouble())
                    put("routeLabel", entry.routeLabel)
                    put("bufferProfile", entry.bufferProfile.name)
                    put("sampleRate", entry.sampleRate)
                    put("timestampMs", entry.timestampMs)
                },
            )
        }
        prefs.edit().putString(KEY_LOOPBACK_HISTORY, arr.toString()).apply()
    }

    fun loadMapCamPresets(): Map<String, MapCamCalibrationConfig> =
        MapCamPresetCodec.decodePresets(prefs.getString(KEY_MAP_CAM_PRESETS, null))

    fun saveMapCamPresets(presets: Map<String, MapCamCalibrationConfig>) {
        prefs.edit().putString(KEY_MAP_CAM_PRESETS, MapCamPresetCodec.encodePresets(presets)).apply()
    }

    fun loadLastWorkspace(): TableWorkspace =
        TableWorkspace.fromName(prefs.getString(KEY_LAST_WORKSPACE, null))

    fun saveLastWorkspace(workspace: TableWorkspace) {
        prefs.edit().putString(KEY_LAST_WORKSPACE, workspace.name).apply()
    }

    private inline fun <reified T : Enum<T>> parseEnum(raw: String?, fallback: T): T {
        if (raw.isNullOrBlank()) return fallback
        return enumValues<T>().firstOrNull { it.name == raw } ?: fallback
    }

    companion object {
        private const val PREFS_NAME = "tabletone_prefs"
        private const val KEY_DSP_SETTINGS = "tabletone_dsp_settings_v1"
        private const val KEY_LOOPBACK_HISTORY = "tabletone_loopback_history_v1"
        private const val KEY_MAP_CAM_PRESETS = "tabletone_map_cam_presets_v1"
        private const val KEY_LAST_WORKSPACE = "tabletone_last_workspace_v1"
        private const val MAX_LOOPBACK_HISTORY = 5
    }
}
