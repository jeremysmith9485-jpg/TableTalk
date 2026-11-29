package com.tabletalk.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.tabletalk.app.model.AudioTelemetry
import com.tabletalk.app.model.DspSettings
import com.tabletalk.app.model.SharedTableUiState
import com.tabletalk.app.ui.theme.TableTalkTheme

@Preview(showBackground = true, widthDp = 412, heightDp = 892)
@Composable
private fun TableTalkPhonePreview() {
    TableTalkTheme(darkTheme = false) {
        TableToneApp(
            settings = DspSettings(),
            telemetry = AudioTelemetry(
                isRunning = true,
                inputDb = -46f,
                outputDb = -24f,
                totalLatencyMs = 8.5f,
                measuredHwLatencyMs = 8.0f,
                audioBackendLabel = "Oboe AAudio Exclusive",
                headphonesConnected = true,
                activeOutputLabel = "USB-C Wired DAC",
                spectrumBars = List(44) { i -> ((44 - i) / 60f).coerceIn(0.05f, 0.7f) },
            ),
            sharedTable = SharedTableUiState(),
            loopbackHistory = emptyList(),
            onToggleEngine = {},
            onUpdateSettings = {},
            onSelectVocalProfile = {},
            onChangeBandGain = { _, _ -> },
            onPlayTestChime = {},
            onMeasureLoopback = {},
            onApplyPixel8aPreset = {},
            onApplyAlexaTab8Preset = {},
            onSwitchToBtScoLowLag = {},
            onApplyMinLagPreset = {},
            onApplyBalancedPreset = {},
            onToggleKaraokeMode = {},
            onApplyLoopbackRun = {},
            onClearLoopbackHistory = {},
            onSetMediaVolumePercent = {},
            onRaiseMediaVolumeTo65 = {},
            onHostTable = {},
            onJoinTable = {},
            onLeaveTable = {},
            onToggleListenerMute = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 1005, heightDp = 600)
@Composable
private fun TableTalkAlexaTab8LandscapePreview() {
    TableTalkTheme(darkTheme = true) {
        TableToneApp(
            settings = DspSettings(darkThemeMode = true),
            telemetry = AudioTelemetry(
                isRunning = true,
                inputDb = -40f,
                outputDb = -20f,
                totalLatencyMs = 9.4f,
                measuredHwLatencyMs = 8.9f,
                audioBackendLabel = "Oboe AAudio MMAP Shared · F32 · Adaptive",
                headphonesConnected = true,
                activeOutputLabel = "USB-C DAC (USB-C)",
                deviceProfileLabel = "Amazon Alexa Tablet 8 (ATROWI · MT8189)",
                spectrumBars = List(44) { i -> ((i % 9) / 14f).coerceIn(0.1f, 0.75f) },
            ),
            sharedTable = SharedTableUiState(),
            loopbackHistory = emptyList(),
            onToggleEngine = {},
            onUpdateSettings = {},
            onSelectVocalProfile = {},
            onChangeBandGain = { _, _ -> },
            onPlayTestChime = {},
            onMeasureLoopback = {},
            onApplyPixel8aPreset = {},
            onApplyAlexaTab8Preset = {},
            onSwitchToBtScoLowLag = {},
            onApplyMinLagPreset = {},
            onApplyBalancedPreset = {},
            onToggleKaraokeMode = {},
            onApplyLoopbackRun = {},
            onClearLoopbackHistory = {},
            onSetMediaVolumePercent = {},
            onRaiseMediaVolumeTo65 = {},
            onHostTable = {},
            onJoinTable = {},
            onLeaveTable = {},
            onToggleListenerMute = {},
        )
    }
}
