package com.tabletalk.app.audio

import com.tabletalk.app.model.AudioFidelityMode
import com.tabletalk.app.model.BtRouteProfile

/**
 * Pure JVM-testable formatting and route air-latency estimation helpers.
 */
object OboeBackendFormatter {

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
