package com.tabletalk.app.vision

import com.tabletalk.app.network.TableJsonArr
import com.tabletalk.app.network.TableJsonObj

data class CameraDeviceOption(
    val id: String,
    val label: String,
    val isBackFacing: Boolean = false,
)

/**
 * Per-camera crop/keystone calibration & stream configuration for top-down Battlemap capture.
 */
data class MapCamCalibrationConfig(
    val cameraId: String = "default",
    val presetName: String = "Default Tabletop",
    val corners: QuadCorners = QuadCorners(),
    val aspectPreset: AspectRatioPreset = AspectRatioPreset.WIDESCREEN_16_9,
    val quarterTurns: Int = 0,
    val focusExposureLocked: Boolean = false,
    val targetFps: Int = 20,
    val targetMaxDim: Int = 1920,
    val dimScreenWhenDedicated: Boolean = true,
    val lockLandscape: Boolean = true,
) {
    fun clamped(): MapCamCalibrationConfig = copy(
        cameraId = cameraId.ifBlank { "default" },
        presetName = presetName.ifBlank { "Default Tabletop" },
        corners = HomographySolver.orderAndClampConvex(corners, minMargin = 0.01f),
        quarterTurns = ((quarterTurns % 4) + 4) % 4,
        targetFps = targetFps.coerceIn(15, 24),
        targetMaxDim = targetMaxDim.coerceIn(640, 1920),
    )
}

/**
 * Pure-Kotlin JSON codec persisting per-camera [MapCamCalibrationConfig] presets across restarts.
 */
object MapCamPresetCodec {

    fun encodePresets(presets: Map<String, MapCamCalibrationConfig>): String {
        val root = TableJsonObj()
        for ((key, rawCfg) in presets) {
            val cfg = rawCfg.clamped()
            val pts = cfg.corners.asList()
            val cornersArr = TableJsonArr()
            for (pt in pts) {
                cornersArr.add(
                    TableJsonObj()
                        .put("x", pt.x.toDouble())
                        .put("y", pt.y.toDouble()),
                )
            }
            root.put(
                key,
                TableJsonObj()
                    .put("cameraId", cfg.cameraId)
                    .put("presetName", cfg.presetName)
                    .put("corners", cornersArr)
                    .put("aspectPreset", cfg.aspectPreset.name)
                    .put("quarterTurns", cfg.quarterTurns)
                    .put("focusExposureLocked", cfg.focusExposureLocked)
                    .put("targetFps", cfg.targetFps)
                    .put("targetMaxDim", cfg.targetMaxDim)
                    .put("dimScreenWhenDedicated", cfg.dimScreenWhenDedicated)
                    .put("lockLandscape", cfg.lockLandscape),
            )
        }
        return root.toJsonString()
    }

    fun decodePresets(raw: String?): Map<String, MapCamCalibrationConfig> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val root = TableJsonObj.parseObject(raw)
            val result = LinkedHashMap<String, MapCamCalibrationConfig>()
            for (key in root.keys()) {
                val obj = root.optObj(key) ?: continue
                val cornersArr = obj.optArr("corners")
                val quad = if (cornersArr != null && cornersArr.length() == 4) {
                    val pts = (0 until 4).map { idx ->
                        val pObj = cornersArr.getRaw(idx) as? TableJsonObj
                        Point2f(
                            x = pObj?.optDouble("x", 0.5)?.toFloat() ?: 0.5f,
                            y = pObj?.optDouble("y", 0.5)?.toFloat() ?: 0.5f,
                        )
                    }
                    QuadCorners(pts[0], pts[1], pts[2], pts[3])
                } else {
                    QuadCorners()
                }
                val aspectName = obj.optString("aspectPreset", AspectRatioPreset.WIDESCREEN_16_9.name)
                val aspect = AspectRatioPreset.entries.firstOrNull { it.name == aspectName }
                    ?: AspectRatioPreset.WIDESCREEN_16_9
                val cfg = MapCamCalibrationConfig(
                    cameraId = obj.optString("cameraId", key).ifBlank { key },
                    presetName = obj.optString("presetName", "Saved Tabletop").ifBlank { "Saved Tabletop" },
                    corners = quad,
                    aspectPreset = aspect,
                    quarterTurns = obj.optInt("quarterTurns", 0),
                    focusExposureLocked = obj.optBoolean("focusExposureLocked", false),
                    targetFps = obj.optInt("targetFps", 20),
                    targetMaxDim = obj.optInt("targetMaxDim", 1920),
                    dimScreenWhenDedicated = obj.optBoolean("dimScreenWhenDedicated", true),
                    lockLandscape = obj.optBoolean("lockLandscape", true),
                ).clamped()
                result[key] = cfg
            }
            result
        }.getOrDefault(emptyMap())
    }
}
