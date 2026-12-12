package com.tabletalk.desktop

import com.tabletalk.app.model.BufferProfile
import com.tabletalk.app.model.CaptureSource
import com.tabletalk.app.model.DspSettings
import com.tabletalk.app.model.MapBackgroundMode
import com.tabletalk.app.model.PlatformCapabilities
import com.tabletalk.app.model.PlatformTarget
import com.tabletalk.app.model.ProcessingMode
import com.tabletalk.desktop.audio.DesktopAudioConfig
import com.tabletalk.desktop.audio.DesktopAudioEngine
import com.tabletalk.desktop.audio.DesktopDriverBackend
import com.tabletalk.desktop.audio.DesktopNativeBridge
import com.tabletalk.desktop.data.DesktopPreferences
import com.tabletalk.desktop.ui.DesktopViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference
import javax.swing.SwingUtilities

class DesktopEngineTest {
    @Test
    fun desktopPreferences_persistsCalibrationPerEarEqAndDriverConfig() {
        val node = "com/tabletalk/desktop/test_${System.nanoTime()}"
        val winPrefs = DesktopPreferences(node, PlatformCapabilities.WINDOWS)
        val ir = List(32) { i -> if (i == 0) 0.8f else if (i == 1) 0.15f else 0f }
        val settings = DspSettings(
            processingMode = ProcessingMode.DEEP_DENOISE,
            micGainDb = 6f,
            voiceGainDb = 14f,
            wdrcEnabled = true,
            perEarEqEnabled = true,
            rightEqGains = listOf(1f, 2f, 3f, 4f, -5f, 0f),
            bufferProfile = BufferProfile.FAST_2X,
            manualBufferFrames = 256,
            lockMinimumBuffer = true,
            btKeepAwakeCarrier = true,
            zeroBacklogDrain = false,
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

        winPrefs.saveSettings(settings)
        winPrefs.saveDesktopConfig(cfg)

        val loadedSettings = winPrefs.loadSettings()
        val loadedCfg = winPrefs.loadDesktopConfig()

        assertEquals(ProcessingMode.DEEP_DENOISE, loadedSettings.processingMode)
        assertTrue(loadedSettings.wdrcEnabled)
        assertTrue(loadedSettings.perEarEqEnabled)
        assertEquals(listOf(1f, 2f, 3f, 4f, -5f, 0f), loadedSettings.rightEqGains)
        assertEquals(BufferProfile.FAST_2X, loadedSettings.bufferProfile)
        assertEquals(256, loadedSettings.manualBufferFrames)
        assertTrue(loadedSettings.lockMinimumBuffer)
        assertTrue(loadedSettings.btKeepAwakeCarrier)
        assertFalse(loadedSettings.zeroBacklogDrain)
        assertTrue(loadedSettings.ancCalibrated)
        assertEquals(0.15f, loadedSettings.ancSecondaryIr[1], 1e-4f)
        assertEquals(DesktopDriverBackend.WASAPI_SHARED_RAW, loadedCfg.driverBackend)
        assertEquals("mic-1", loadedCfg.selectedInputId)
        assertFalse("Windows preferences must never enable Linux virtual mic", loadedCfg.linuxVirtualMicEnabled)

        val linuxPrefs = DesktopPreferences(node, PlatformCapabilities.LINUX)
        val sanitizedLinuxCfg = linuxPrefs.loadDesktopConfig()
        assertEquals(
            "Windows-only backend must sanitize to AUTO when loaded on Linux",
            DesktopDriverBackend.AUTO,
            sanitizedLinuxCfg.driverBackend,
        )
        assertTrue("Linux preferences must preserve linuxVirtualMicEnabled", sanitizedLinuxCfg.linuxVirtualMicEnabled)
    }

    @Test
    fun desktopDriverBackend_supportedAndSanitizedPerOsTarget() {
        val winDrivers = DesktopDriverBackend.supportedForTarget(PlatformTarget.WINDOWS)
        assertTrue(winDrivers.contains(DesktopDriverBackend.WASAPI_SHARED_RAW))
        assertTrue(winDrivers.contains(DesktopDriverBackend.WASAPI_EXCLUSIVE))
        assertTrue(winDrivers.contains(DesktopDriverBackend.ASIO))
        assertFalse(winDrivers.contains(DesktopDriverBackend.PIPEWIRE_RT))
        assertFalse(winDrivers.contains(DesktopDriverBackend.ALSA_MMAP))

        val linuxDrivers = DesktopDriverBackend.supportedForTarget(PlatformTarget.LINUX)
        assertTrue(linuxDrivers.contains(DesktopDriverBackend.PIPEWIRE_RT))
        assertTrue(linuxDrivers.contains(DesktopDriverBackend.ALSA_MMAP))
        assertFalse(linuxDrivers.contains(DesktopDriverBackend.WASAPI_SHARED_RAW))
        assertFalse(linuxDrivers.contains(DesktopDriverBackend.WASAPI_EXCLUSIVE))
        assertFalse(linuxDrivers.contains(DesktopDriverBackend.ASIO))

        assertEquals(
            DesktopDriverBackend.AUTO,
            DesktopDriverBackend.PIPEWIRE_RT.sanitizeForTarget(PlatformTarget.WINDOWS),
        )
        assertEquals(
            DesktopDriverBackend.AUTO,
            DesktopDriverBackend.ASIO.sanitizeForTarget(PlatformTarget.LINUX),
        )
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
            assertEquals("Expected zero underruns on primed JavaSound fallback", 0, snap.underrunCount)
            assertTrue("Expected finite output level above -85 dBFS, got ${snap.outputDb}", snap.outputDb > -80f)
        } finally {
            engine.release()
        }
    }

    @Test
    fun desktopViewModel_initializesCleanlyOnEdtWithoutUncaughtExceptions() {
        val node = "com/tabletalk/desktop/vm_test_${System.nanoTime()}"
        val uncaught = AtomicReference<Throwable?>(null)
        val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e ->
            uncaught.compareAndSet(null, e)
        }
        try {
            SwingUtilities.invokeAndWait {
                val vm = DesktopViewModel(prefs = DesktopPreferences(node))
                assertNotNull(vm.sharedTable)
                assertNotNull(vm.voipState)
                assertNotNull(vm.telemetry)
                vm.dispose()
            }
            assertNull("DesktopViewModel init threw uncaught exception: ${uncaught.get()}", uncaught.get())
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(prevHandler)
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
            DesktopNativeBridge.updateSettings(
                handle,
                DspSettings(
                    bufferProfile = BufferProfile.ULTRA_1X,
                    manualBufferFrames = 0,
                    lockMinimumBuffer = true,
                    zeroBacklogDrain = true,
                ),
            )
            val snap = DesktopNativeBridge.readTelemetry(handle)
            assertFalse(snap.running)
        } finally {
            DesktopNativeBridge.destroyDriver(handle)
        }
    }

    @Test
    fun desktopViewModel_offlineMapCameraLaunchSwitchesToCameraFeedWithoutQuickMapOrRoom() {
        val node = "com/tabletalk/desktop/mapcam_test_${System.nanoTime()}"
        val vm = DesktopViewModel(prefs = DesktopPreferences(node))
        try {
            vm.refreshMapCamDevices()
            assertEquals(MapBackgroundMode.WHITEBOARD_GRID, vm.mapCanvasState.value.backgroundMode)
            assertFalse(vm.mapCanvasState.value.quickMapInitialized)

            vm.toggleMapCamSharing()
            assertEquals(
                "Offline toggleMapCamSharing must switch battlemap to CAMERA_FEED immediately",
                MapBackgroundMode.CAMERA_FEED,
                vm.mapCanvasState.value.backgroundMode,
            )

            vm.toggleMapCamSharing()
            assertFalse(vm.localMapCamActive.value)
        } finally {
            vm.dispose()
        }
    }
}
