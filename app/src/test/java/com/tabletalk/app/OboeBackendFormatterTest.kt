package com.tabletalk.app

import com.tabletalk.app.audio.OboeBackendFormatter
import com.tabletalk.app.audio.TableLayoutClass
import com.tabletalk.app.model.AudioFidelityMode
import com.tabletalk.app.model.BtRouteProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    @Test
    fun detectDeviceProfileLabel_identifiesAlexaTablet8SeparatelyFromLegacyFire() {
        assertTrue(OboeBackendFormatter.isAlexaTablet8("Amazon", "ATROWI", "roselite"))
        assertTrue(OboeBackendFormatter.isAlexaTablet8("Amazon", "ATROUWI", "roselite"))
        assertTrue(OboeBackendFormatter.isAlexaTablet8("Amazon", "Alexa Tablet 8", "roselite"))
        assertTrue(OboeBackendFormatter.isAlexaTablet8("Amazon", "Unknown", "", "mt8189"))
        assertFalse(OboeBackendFormatter.isAlexaTablet8("Amazon", "KFONWI", "onyx", "mt8168"))

        assertEquals(
            "Amazon Alexa Tablet 8 (ATROWI · MT8189)",
            OboeBackendFormatter.detectDeviceProfileLabel("Amazon", "ATROWI", "roselite"),
        )
        assertEquals(
            "Amazon Alexa Tablet 8 (ATROUWI · MT8189)",
            OboeBackendFormatter.detectDeviceProfileLabel("Amazon", "ATROUWI", "roselite"),
        )
        assertEquals(
            "Amazon Alexa Tablet 8 (MT8189 · Android 16)",
            OboeBackendFormatter.detectDeviceProfileLabel("Amazon", "Alexa Tablet 8", "roselite"),
        )
        assertEquals(
            "Amazon Fire (KFONWI)",
            OboeBackendFormatter.detectDeviceProfileLabel("Amazon", "KFONWI", "onyx"),
        )
        assertEquals(
            "Pixel 8a (AAudio MMAP)",
            OboeBackendFormatter.detectDeviceProfileLabel("Google", "Pixel 8a", "akita"),
        )
    }

    @Test
    fun classifyTabletLayout_optimizesAlexaTablet8PortraitAndLandscape() {
        // Phone portrait
        assertEquals(TableLayoutClass.COMPACT, OboeBackendFormatter.classifyTabletLayout(412f, 892f))
        // Alexa Tablet 8 portrait (8.7" 1340x800 across tvdpi / 180 dpi) stays full-width tabbed
        assertEquals(TableLayoutClass.COMPACT, OboeBackendFormatter.classifyTabletLayout(600f, 1005f))
        assertEquals(TableLayoutClass.COMPACT, OboeBackendFormatter.classifyTabletLayout(711f, 1191f))
        // Alexa Tablet 8 landscape (hdpi / tvdpi / 180 dpi) uses 2-column tabletop console
        assertEquals(TableLayoutClass.MEDIUM_TWO_COL, OboeBackendFormatter.classifyTabletLayout(893f, 533f))
        assertEquals(TableLayoutClass.MEDIUM_TWO_COL, OboeBackendFormatter.classifyTabletLayout(1005f, 600f))
        assertEquals(TableLayoutClass.MEDIUM_TWO_COL, OboeBackendFormatter.classifyTabletLayout(1191f, 711f))
        // Wide 11"+ tablet landscape uses 3-column grid
        assertEquals(TableLayoutClass.WIDE_THREE_COL, OboeBackendFormatter.classifyTabletLayout(1280f, 800f))
    }
}
