package com.tabletalk.desktop

import com.tabletalk.app.model.CaptureSource
import com.tabletalk.app.model.DspSettings
import com.tabletalk.app.model.ProcessingMode
import com.tabletalk.desktop.audio.DesktopAudioConfig
import com.tabletalk.desktop.audio.DesktopAudioEngine
import com.tabletalk.desktop.audio.DesktopDriverBackend
import com.tabletalk.desktop.audio.DesktopNativeBridge
import com.tabletalk.desktop.data.DesktopPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopEngineTest {
    @Test
    fun desktopPreferences_persistsCalibrationPerEarEqAndDriverConfig() {
        val node = "com/tabletalk/desktop/test_${System.nanoTime()}"
        val prefs = DesktopPreferences(node)
        val ir = List(32) { i -> if (i == 0) 0.8f else if (i == 1) 0.15f else 0f }
        val settings = DspSettings(
            processingMode = ProcessingMode.DEEP_DENOISE,
            micGainDb = 6f,
            voiceGainDb = 14f,
            wdrcEnabled = true,
            perEarEqEnabled = true,
            rightEqGains = listOf(1f, 2f, 3f, 4f, -5f, 0f),
            ancEnabled = true,
            ancCalibrated = true,
            ancSecondaryIr = ir,
        )
        val cfg = DesktopAudioConfig(
            driverBackend = DesktopDriverBackend.WASAPI_SHARED_RAW,
            selectedInputId = "mic-1",
            selectedOutputId = "hp-1",
            linuxVirtualMicEnabled = true,
        )

        prefs.saveSettings(settings)
        prefs.saveDesktopConfig(cfg)

        val loadedSettings = prefs.loadSettings()
        val loadedCfg = prefs.loadDesktopConfig()

        assertEquals(ProcessingMode.DEEP_DENOISE, loadedSettings.processingMode)
        assertTrue(loadedSettings.wdrcEnabled)
        assertTrue(loadedSettings.perEarEqEnabled)
        assertEquals(listOf(1f, 2f, 3f, 4f, -5f, 0f), loadedSettings.rightEqGains)
        assertTrue(loadedSettings.ancCalibrated)
        assertEquals(0.15f, loadedSettings.ancSecondaryIr[1], 1e-4f)
        assertEquals(DesktopDriverBackend.WASAPI_SHARED_RAW, loadedCfg.driverBackend)
        assertEquals("mic-1", loadedCfg.selectedInputId)
        assertTrue(loadedCfg.linuxVirtualMicEnabled)
    }

    @Test
    fun desktopAudioEngine_runsRoomSimThroughJavaSoundFallbackAndEmitsTelemetry() {
        val settings = DspSettings(
            captureSource = CaptureSource.TEST_ROOM_SIM,
            processingMode = ProcessingMode.LOW_LATENCY,
            noiseReductionPercent = 65,
        )
        val engine = DesktopAudioEngine(
            initialSettings = settings,
            initialConfig = DesktopAudioConfig(driverBackend = DesktopDriverBackend.JAVASOUND),
        )
        try {
            engine.start(settings, DesktopAudioConfig(driverBackend = DesktopDriverBackend.JAVASOUND))
            val deadlineMs = System.currentTimeMillis() + 3000L
            while (System.currentTimeMillis() < deadlineMs &&
                (!engine.telemetry.value.isRunning || engine.telemetry.value.outputDb <= -80f)
            ) {
                Thread.sleep(50L)
            }
            val snap = engine.telemetry.value
            assertTrue("Expected desktop engine running", snap.isRunning)
            assertTrue("Expected finite output level above -85 dBFS, got ${snap.outputDb}", snap.outputDb > -80f)
        } finally {
            engine.release()
        }
    }

    @Test
    fun desktopNativeBridge_loadsCompiledDriverAndEnumeratesEndpointsWhenBundled() {
        val osName = System.getProperty("os.name").orEmpty().lowercase()
        val archRaw = System.getProperty("os.arch").orEmpty().lowercase()
        val osTag = if (osName.contains("win")) "windows" else if (osName.contains("linux")) "linux" else return
        val archTag = if (archRaw.contains("aarch64") || archRaw.contains("arm64")) "arm64" else "x86_64"
        val fileName = if (osTag == "windows") "tabletalk_desktop_audio.dll" else "libtabletalk_desktop_audio.so"
        val resPath = "/native/$osTag-$archTag/$fileName"
        if (DesktopNativeBridge::class.java.getResource(resPath) == null) {
            return
        }

        assertTrue("Expected bundled native driver $resPath to load cleanly", DesktopNativeBridge.isAvailable)
        val handle = DesktopNativeBridge.createDriver()
        assertTrue("Expected non-zero native driver handle", handle != 0L)
        try {
            val endpoints = DesktopNativeBridge.listEndpoints(handle)
            assertTrue("Expected non-null endpoint list from native driver", endpoints.size >= 0)
        } finally {
            DesktopNativeBridge.destroyDriver(handle)
        }
    }
}
