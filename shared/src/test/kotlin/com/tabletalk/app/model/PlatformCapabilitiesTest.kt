package com.tabletalk.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformCapabilitiesTest {

    private fun PlatformCapabilities.allExposedCopyText(): String = buildString {
        appendLine(displayName)
        appendLine(micCaptureSourceLabel)
        appendLine(defaultUserName)
        appendLine(audioInspectorTitle)
        appendLine(audioInspectorSubtitle)
        appendLine(bufferSectionTitle)
        appendLine(latencyLabTitle)
        appendLine(zeroBacklogSubtitle)
        appendLine(btKeepAwakeTitle)
        appendLine(btKeepAwakeSubtitle)
        appendLine(loopbackTitle)
        appendLine(loopbackSubtitle)
        appendLine(loopbackButtonLabel)
        appendLine(dedicatedMapCamSubtitle)
        ProcessingMode.entries.forEach { appendLine(processingModeDescription(it)) }
        AudioFidelityMode.entries.forEach {
            appendLine(fidelityModeBadge(it))
            appendLine(fidelityModeDescription(it))
        }
        guideTips.forEach {
            appendLine(it.title)
            appendLine(it.body)
        }
    }

    @Test
    fun windowsAndLinuxDesktopProfiles_hideAndroidMobileIosAndCrossDesktopTerms() {
        val win = PlatformCapabilities.WINDOWS
        val winText = win.allExposedCopyText()
        assertEquals("Ctrl", win.shortcutModifierLabel)
        assertEquals("Microphone Input", win.captureSourceLabel(CaptureSource.PHONE_MIC))
        assertFalse(win.supportsBluetoothRouteSelection)
        assertFalse(win.supportsMicCaptureProfile)
        assertFalse(win.supportsAndroidDevicePresets)
        assertFalse(win.supportsSpatializerBypass)
        assertFalse(win.supportsSystemMediaVolumeControl)
        assertFalse(win.supportsKeepScreenAwakeToggle)
        assertFalse(win.supportsMapCamScreenDim)
        assertFalse(win.supportsMapCamLandscapeLock)
        assertFalse(win.supportsLinuxVirtualMic)

        val winForbidden = listOf(
            "Oboe", "AAudio", "OpenSL", "PipeWire", "ALSA", "CoreAudio", "AVAudioSession",
            "AUHAL", "Hog Mode", "Pixel 8a", "Alexa Tab", "Spatializer", "Foreground Service",
            "iPhone", "Lightning", "Phone / Tablet Mic", "Ctrl/Cmd", "locks landscape", "BT SCO", "LC3",
        )
        for (term in winForbidden) {
            assertFalse("Windows copy must not contain '$term'", winText.contains(term, ignoreCase = true))
        }

        val linux = PlatformCapabilities.LINUX
        val linuxText = linux.allExposedCopyText()
        assertEquals("Ctrl", linux.shortcutModifierLabel)
        assertEquals("Microphone Input", linux.captureSourceLabel(CaptureSource.PHONE_MIC))
        assertTrue(linux.supportsLinuxVirtualMic)
        assertFalse(linux.supportsBluetoothRouteSelection)
        assertFalse(linux.supportsAndroidDevicePresets)
        assertFalse(linux.supportsSpatializerBypass)
        assertFalse(linux.supportsSystemMediaVolumeControl)
        assertFalse(linux.supportsKeepScreenAwakeToggle)
        assertFalse(linux.supportsMapCamScreenDim)
        assertFalse(linux.supportsMapCamLandscapeLock)

        val linuxForbidden = listOf(
            "WASAPI", "ASIO", "Oboe", "AAudio", "OpenSL", "CoreAudio", "AVAudioSession",
            "AUHAL", "Hog Mode", "Pixel 8a", "Alexa Tab", "Spatializer", "Foreground Service",
            "iPhone", "Lightning", "Phone / Tablet Mic", "Ctrl/Cmd", "locks landscape", "BT SCO", "LC3",
        )
        for (term in linuxForbidden) {
            assertFalse("Linux copy must not contain '$term'", linuxText.contains(term, ignoreCase = true))
        }
    }

    @Test
    fun androidIosAndMacOsProfiles_enforcePlatformBoundariesAndRelayCodecs() {
        val android = PlatformCapabilities.ANDROID
        assertNull(android.shortcutModifierLabel)
        assertTrue(android.supportsBluetoothRouteSelection)
        assertTrue(android.supportsMicCaptureProfile)
        assertTrue(android.supportsAndroidDevicePresets)
        assertTrue(android.supportsSpatializerBypass)
        assertTrue(android.supportsSystemMediaVolumeControl)
        assertTrue(android.supportsKeepScreenAwakeToggle)
        assertTrue(android.supportsMapCamScreenDim)
        assertTrue(android.supportsMapCamLandscapeLock)
        assertFalse(android.supportsLinuxVirtualMic)
        assertEquals("Phone / Tablet Mic", android.captureSourceLabel(CaptureSource.PHONE_MIC))
        val androidText = android.allExposedCopyText()
        listOf("WASAPI", "ASIO", "PipeWire", "ALSA", "CoreAudio", "AUHAL", "iPhone", "Lightning").forEach { term ->
            assertFalse("Android copy must not contain '$term'", androidText.contains(term, ignoreCase = true))
        }

        val ios = PlatformCapabilities.IOS
        assertNull(ios.shortcutModifierLabel)
        assertTrue(ios.supportsBluetoothRouteSelection)
        assertTrue(ios.supportsMicCaptureProfile)
        assertTrue(ios.supportsKeepScreenAwakeToggle)
        assertTrue(ios.supportsMapCamScreenDim)
        assertFalse(ios.supportsMapCamLandscapeLock)
        assertFalse(ios.supportsAndroidDevicePresets)
        val iosText = ios.allExposedCopyText()
        listOf("Oboe", "AAudio", "WASAPI", "ASIO", "PipeWire", "ALSA", "AUHAL", "Hog Mode").forEach { term ->
            assertFalse("iOS copy must not contain '$term'", iosText.contains(term, ignoreCase = true))
        }

        val mac = PlatformCapabilities.MACOS
        assertEquals("Cmd", mac.shortcutModifierLabel)
        assertFalse(mac.supportsBluetoothRouteSelection)
        assertFalse(mac.supportsMicCaptureProfile)
        assertFalse(mac.supportsKeepScreenAwakeToggle)
        assertFalse(mac.supportsMapCamScreenDim)
        val macText = mac.allExposedCopyText()
        listOf("Oboe", "AAudio", "WASAPI", "ASIO", "PipeWire", "ALSA", "iPhone", "Lightning", "AVAudioSession").forEach { term ->
            assertFalse("macOS copy must not contain '$term'", macText.contains(term, ignoreCase = true))
        }

        assertEquals(listOf(StreamCodec.AUTO_OPTIMAL, StreamCodec.PCM_16BIT), StreamCodec.supportedRelayCodecs)
        assertFalse(StreamCodec.supportedRelayCodecs.contains(StreamCodec.DIRECT_PCM))
        assertEquals("IMA-ADPCM 4:1 (Fast)", StreamCodec.relayPickerLabel(StreamCodec.AUTO_OPTIMAL))
        assertEquals("16-bit PCM (Lossless)", StreamCodec.relayPickerLabel(StreamCodec.PCM_16BIT))

        assertEquals(PlatformTarget.WINDOWS, PlatformCapabilities.detectDesktopFromOsName("Windows 11").target)
        assertEquals(PlatformTarget.LINUX, PlatformCapabilities.detectDesktopFromOsName("Linux").target)
        assertEquals(PlatformTarget.MACOS, PlatformCapabilities.detectDesktopFromOsName("Mac OS X").target)
    }
}
