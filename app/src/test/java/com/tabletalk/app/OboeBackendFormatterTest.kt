package com.tabletalk.app

import com.tabletalk.app.audio.OboeBackendFormatter
import com.tabletalk.app.model.AudioFidelityMode
import com.tabletalk.app.model.BtRouteProfile
import org.junit.Assert.assertEquals
import org.junit.Test

class OboeBackendFormatterTest {

    @Test
    fun formatBackendLabel_formatsMmapSyncAndFormatTags() {
        assertEquals(
            "Oboe AAudio MMAP Excl · F32 · Sync",
            OboeBackendFormatter.formatBackendLabel(
                apiCode = 2,
                sharingCode = 0,
                isMMapUsed = true,
                outputFormatCode = 2,
                isSyncFullDuplex = true,
            ),
        )
        assertEquals(
            "Oboe OpenSL ES · I16 · Adaptive",
            OboeBackendFormatter.formatBackendLabel(
                apiCode = 1,
                sharingCode = 1,
                isMMapUsed = false,
                outputFormatCode = 1,
                isSyncFullDuplex = false,
            ),
        )
    }

    @Test
    fun estimateWirelessAirMs_prefersLeAudioLowLagEvenIfScoSelected() {
        val leAir = OboeBackendFormatter.estimateWirelessAirMs(
            isWired = false,
            isBluetooth = true,
            isLeAudio = true,
            isClassicA2dp = false,
            scoActive = false,
            btRouteProfile = BtRouteProfile.SCO_VOICE,
            fidelityMode = AudioFidelityMode.SPEECH_FAST,
        )
        assertEquals(24f, leAir, 0.01f)

        val wiredAir = OboeBackendFormatter.estimateWirelessAirMs(
            isWired = true,
            isBluetooth = false,
            isLeAudio = false,
            isClassicA2dp = false,
            scoActive = false,
            btRouteProfile = BtRouteProfile.AUTO,
            fidelityMode = AudioFidelityMode.SPEECH_FAST,
        )
        assertEquals(0.5f, wiredAir, 0.01f)
    }
}
