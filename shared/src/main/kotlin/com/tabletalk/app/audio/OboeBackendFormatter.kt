package com.tabletalk.app.audio

import com.tabletalk.app.model.AudioFidelityMode
import com.tabletalk.app.model.BtRouteProfile

enum class TableLayoutClass {
    COMPACT,
    MEDIUM_TWO_COL,
    WIDE_THREE_COL,
}

/**
 * Pure JVM-testable formatting, device detection, responsive breakpoint,
 * and route air-latency estimation helpers.
 */
object OboeBackendFormatter {

    fun classifyTabletLayout(widthDp: Float, heightDp: Float): TableLayoutClass {
        val isLandscape = widthDp > heightDp
        return when {
            widthDp >= 1200f && isLandscape -> TableLayoutClass.WIDE_THREE_COL
            (isLandscape && widthDp >= 680f) || (!isLandscape && widthDp >= 760f) ->
                TableLayoutClass.MEDIUM_TWO_COL
            else -> TableLayoutClass.COMPACT
        }
    }

    fun isAlexaTablet8(
        manufacturer: String,
        model: String,
        device: String = "",
        board: String = "",
    ): Boolean {
        return model.startsWith("ATROWI", ignoreCase = true) ||
            model.startsWith("ATROUWI", ignoreCase = true) ||
            device.contains("roselite", ignoreCase = true) ||
            model.contains("Alexa Tablet 8", ignoreCase = true) ||
            model.contains("Alexa Tab 8", ignoreCase = true) ||
            (manufacturer.equals("Amazon", ignoreCase = true) && board.contains("mt8189", ignoreCase = true))
    }

    fun detectDeviceProfileLabel(
        manufacturer: String,
        model: String,
        device: String = "",
        board: String = "",
    ): String {
        return when {
            model.contains("Pixel 8a", ignoreCase = true) -> "Pixel 8a (AAudio MMAP)"
            isAlexaTablet8(manufacturer, model, device, board) -> when {
                model.contains("Alexa", ignoreCase = true) -> "Amazon $model (MT8189 · Android 16)"
                model.isNotBlank() -> "Amazon Alexa Tablet 8 ($model · MT8189)"
                else -> "Amazon Alexa Tablet 8 (MT8189 · Android 16)"
            }
            model.startsWith("KF", ignoreCase = true) -> "Amazon Fire ($model)"
            manufacturer.equals("Amazon", ignoreCase = true) -> "Amazon $model".trim()
            else -> "$manufacturer $model".trim()
        }
    }

    fun formatBackendLabel(
        apiCode: Int,
        sharingCode: Int,
        isMMapUsed: Boolean,
        outputFormatCode: Int,
        isSyncFullDuplex: Boolean,
    ): String {
        val base = when (apiCode) {
            2 -> buildString {
                append("Oboe AAudio")
                if (isMMapUsed) append(" MMAP")
                append(if (sharingCode == 0) " Excl" else " Shared")
            }
            else -> "Oboe OpenSL ES"
        }
        val fmtTag = when (outputFormatCode) {
            1 -> "I16"
            2 -> "F32"
            3 -> "I32"
            else -> ""
        }
        val syncTag = if (isSyncFullDuplex) "Sync" else "Adaptive"
        return buildString {
            append(base)
            if (fmtTag.isNotEmpty()) append(" · ").append(fmtTag)
            append(" · ").append(syncTag)
        }
    }

    fun estimateWirelessAirMs(
        isWired: Boolean,
        isBluetooth: Boolean,
        isLeAudio: Boolean,
        isClassicA2dp: Boolean,
        scoActive: Boolean,
        btRouteProfile: BtRouteProfile,
        fidelityMode: AudioFidelityMode,
    ): Float = when {
        isWired -> 0.5f
        !isBluetooth -> 1.5f
        isLeAudio -> if (fidelityMode == AudioFidelityMode.SPEECH_FAST) 24f else 28f
        isClassicA2dp -> BtRouteProfile.A2DP_LOW_LAG.estimatedAirMs
        btRouteProfile == BtRouteProfile.SCO_VOICE && scoActive ->
            if (fidelityMode == AudioFidelityMode.SPEECH_FAST) 28f else 32f
        fidelityMode == AudioFidelityMode.SPEECH_FAST -> btRouteProfile.speechFastAirMs
        else -> btRouteProfile.estimatedAirMs
    }
}
