package com.tabletalk.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.BluetoothAudio
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tabletalk.app.model.AudioFidelityMode
import com.tabletalk.app.model.AudioTelemetry
import com.tabletalk.app.model.BtRouteProfile
import com.tabletalk.app.model.BufferProfile
import com.tabletalk.app.model.CaptureSource
import com.tabletalk.app.model.DspSettings
import com.tabletalk.app.model.LoopbackResult
import com.tabletalk.app.model.MicCaptureProfile
import com.tabletalk.app.model.ProcessingMode
import com.tabletalk.app.ui.components.AcousticSliderRow
import com.tabletalk.app.ui.components.LevelMeterBar
import com.tabletalk.app.ui.components.OptionChip
import com.tabletalk.app.ui.components.SegmentedSelector
import com.tabletalk.app.ui.components.TableToneCard
import com.tabletalk.app.ui.theme.LocalTableTonePalette
import kotlin.math.roundToInt

/**
 * Voice Amplifier card: C++ Oboe status, BT A2DP lag warning, DSP controls, meters, and Latency Lab.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AmplifierSection(
    settings: DspSettings,
    telemetry: AudioTelemetry,
    loopbackHistory: List<LoopbackResult>,
    isRemoteListener: Boolean,
    onToggleEngine: () -> Unit,
    onUpdateSettings: (DspSettings) -> Unit,
    onPlayTestChime: () -> Unit,
    onMeasureLoopback: () -> Unit,
    onApplyPixel8aPreset: () -> Unit,
    onApplyAlexaTab8Preset: () -> Unit,
    onSwitchToBtScoLowLag: () -> Unit,
    onApplyMinLagPreset: () -> Unit,
    onApplyBalancedPreset: () -> Unit,
    onToggleKaraokeMode: () -> Unit,
    onApplyLoopbackRun: (LoopbackResult) -> Unit,
    onClearLoopbackHistory: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalTableTonePalette.current
    var labExpanded by rememberSaveable { mutableStateOf(false) }

    TableToneCard(modifier = modifier) {
        // Card Header: Title, Live Status & Oboe Hardware Engine Pill, Start/Stop button
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Voice Amplifier",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (telemetry.isRunning) palette.emeraldText else palette.textSecondary),
                    )
                    val srKhz = telemetry.sampleRate / 1000
                    Text(
                        text = "${if (telemetry.isRunning) "Live" else "Standby"} · ${"%.1f".format(telemetry.totalLatencyMs)} ms · $srKhz kHz",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        color = if (telemetry.isRunning) palette.emeraldText else palette.textSecondary,
                    )
                }
                Text(
                    text = "DSP ${"%.1f".format(telemetry.dspQuantumMs)} ms · Buf ${"%.1f".format(telemetry.outputBufferMs)} ms · Link ${"%.1f".format(telemetry.wirelessLinkMs)} ms",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = palette.textSecondary,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Button(
                onClick = onToggleEngine,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (telemetry.isRunning) palette.rosePrimary else palette.textPrimary,
                    contentColor = Color.White,
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.heightIn(min = 44.dp),
            ) {
                Text(
                    text = if (telemetry.isRunning) "Stop" else "Start Listening",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                )
            }
        }

        // Native Oboe Hardware Engine Pill
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = palette.accentBlueTint,
            border = BorderStroke(1.dp, palette.accentBlue.copy(alpha = 0.22f)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Memory,
                    contentDescription = null,
                    tint = palette.accentBlue,
                    modifier = Modifier.size(16.dp),
                )
                val hwSuffix = telemetry.measuredHwLatencyMs?.let { " · HW ${"%.1f".format(it)} ms" } ?: ""
                Text(
                    text = "${telemetry.audioBackendLabel} · ${telemetry.hardwareBurstFrames}f burst$hwSuffix",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.accentBlue,
                )
            }
        }

        // One-Tap Karaoke / Vocal Practice Mode Card
        val isKaraoke = settings.processingMode == ProcessingMode.KARAOKE
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = if (isKaraoke) palette.emeraldBg else palette.surfaceMuted,
            border = BorderStroke(
                1.dp,
                if (isKaraoke) palette.emeraldText.copy(alpha = 0.45f) else palette.cardBorder,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable { onToggleKaraokeMode() },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Mic,
                        contentDescription = null,
                        tint = if (isKaraoke) palette.emeraldText else palette.accentBlue,
                        modifier = Modifier.size(20.dp),
                    )
                    Column {
                        Text(
                            text = "Karaoke / Vocal Practice",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary,
                        )
                        Text(
                            text = "Clean full-range voice to your ears · mixes with backing music",
                            fontSize = 11.sp,
                            color = palette.textSecondary,
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Switch(
                    checked = isKaraoke,
                    onCheckedChange = { onToggleKaraokeMode() },
                )
            }
        }

        // Error banner if mic or audio setup failed
        if (telemetry.lastError != null) {
            Surface(
                color = palette.roseBg,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, palette.rosePrimary.copy(alpha = 0.4f)),
            ) {
                Text(
                    text = telemetry.lastError,
                    color = palette.rosePrimary,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        // Classic Bluetooth A2DP High-Lag Warning Card
        if (telemetry.isHighLagClassicA2dp && settings.btRouteProfile != BtRouteProfile.SCO_VOICE) {
            Surface(
                color = palette.amberBg,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, palette.amberBorder),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.BluetoothAudio,
                            contentDescription = null,
                            tint = palette.amberText,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "Classic Bluetooth A2DP detected (~140+ ms earbud buffer). Switch to BT SCO Low-Lag, pair LE Audio (LC3) earbuds, or plug in a USB-C headset/DAC to cut echo.",
                            fontSize = 12.sp,
                            color = palette.amberText,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    OutlinedButton(
                        onClick = onSwitchToBtScoLowLag,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.heightIn(min = 40.dp),
                    ) {
                        Text("Switch to BT SCO Low-Lag", fontSize = 12.sp)
                    }
                }
            }
        }

        // Headphone Feedback Guard banner when phone/tablet speaker output is active on mic
        if (!telemetry.headphonesConnected &&
            settings.captureSource == CaptureSource.PHONE_MIC &&
            !isRemoteListener &&
            !settings.feedbackGuardOverride
        ) {
            Surface(
                color = palette.amberBg,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, palette.amberBorder),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = palette.amberText,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "Headphone Feedback Guard: Gain clamped at +6.0 dB while speaker is active to prevent acoustic squeal.",
                            fontSize = 12.sp,
                            color = palette.amberText,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    OutlinedButton(
                        onClick = { onUpdateSettings(settings.copy(feedbackGuardOverride = true)) },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.heightIn(min = 40.dp),
                    ) {
                        Text("I Have Bluetooth Headphones Connected", fontSize = 12.sp)
                    }
                }
            }
        }

        // Audio Capture Source
        if (isRemoteListener) {
            Surface(
                color = palette.accentBlueTint,
                shape = RoundedCornerShape(12.dp),
            ) {
                Text(
                    text = "Source locked to Shared Table audio stream while connected as a listener.",
                    fontSize = 12.sp,
                    color = palette.accentBlue,
                    modifier = Modifier.padding(12.dp),
                )
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Audio Capture Source",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                )
                SegmentedSelector(
                    options = listOf(CaptureSource.PHONE_MIC, CaptureSource.TEST_ROOM_SIM),
                    selected = if (settings.captureSource == CaptureSource.TEST_ROOM_SIM) {
                        CaptureSource.TEST_ROOM_SIM
                    } else {
                        CaptureSource.PHONE_MIC
                    },
                    labelProvider = { it.label },
                    onSelect = { onUpdateSettings(settings.copy(captureSource = it)) },
                )
            }
        }

        // Processing Mode
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Processing Mode",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                )
                Text(
                    text = settings.processingMode.badge,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = palette.textSecondary,
                )
            }
            SegmentedSelector(
                options = ProcessingMode.entries,
                selected = settings.processingMode,
                labelProvider = {
                    when (it) {
                        ProcessingMode.UNPROCESSED -> "Raw"
                        ProcessingMode.LOW_LATENCY -> "Ultra-Low"
                        ProcessingMode.DEEP_DENOISE -> "Deep Noise"
                        ProcessingMode.KARAOKE -> "Karaoke"
                    }
                },
                onSelect = {
                    if (it == ProcessingMode.KARAOKE && settings.processingMode != ProcessingMode.KARAOKE) {
                        onToggleKaraokeMode()
                    } else {
                        onUpdateSettings(settings.copy(processingMode = it))
                    }
                },
            )
            Text(
                text = settings.processingMode.description,
                fontSize = 12.sp,
                color = palette.textSecondary,
            )
        }

        // Bandwidth & Fidelity
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Bandwidth & Fidelity",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                )
                Text(
                    text = settings.fidelityMode.badge,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = palette.textSecondary,
                )
            }
            SegmentedSelector(
                options = AudioFidelityMode.entries,
                selected = settings.fidelityMode,
                labelProvider = { it.label },
                onSelect = { onUpdateSettings(settings.copy(fidelityMode = it)) },
            )
            Text(
                text = settings.fidelityMode.description,
                fontSize = 12.sp,
                color = palette.textSecondary,
            )
        }

        HorizontalDivider(color = palette.cardBorder)

        // Input Gain / Mic Preamp (-12 to +18 dB, step 0.5)
        val effectiveMicGain = if (telemetry.feedbackGuardClamped && settings.micGainDb > 12f) {
            12f
        } else {
            settings.micGainDb
        }
        val micSign = if (effectiveMicGain > 0f) "+" else ""
        AcousticSliderRow(
            title = "Input Gain (Mic Preamp)",
            subtitle = "Pre-DSP mic trim · lower for cleanest quality, keep Input below -6 dB",
            readout = "$micSign${"%.1f".format(effectiveMicGain)} dB",
            value = settings.micGainDb,
            valueRange = -12f..18f,
            onValueChange = { raw ->
                val snapped = ((raw * 2f).roundToInt() / 2f).coerceIn(-12f, 18f)
                onUpdateSettings(settings.copy(micGainDb = snapped))
            },
            leftCaption = "-12 dB (Pad)",
            midCaption = "0 dB (Unity / Clean)",
            rightCaption = "+18 dB (High)",
            readoutColor = if (telemetry.feedbackGuardClamped && settings.micGainDb > 12f) {
                palette.amberText
            } else {
                palette.accentBlue
            },
            trailingAction = if (settings.micGainDb != 0f) {
                {
                    TextButton(
                        onClick = { onUpdateSettings(settings.copy(micGainDb = 0f)) },
                    ) {
                        Text("0 dB", fontSize = 11.sp)
                    }
                }
            } else {
                null
            },
        )

        // Voice Boost (+0 to +24 dB, step 0.5)
        val effectiveGain = if (telemetry.feedbackGuardClamped) {
            settings.voiceGainDb.coerceAtMost(6f)
        } else {
            settings.voiceGainDb
        }
        AcousticSliderRow(
            title = if (isKaraoke) "Vocal Monitor Boost" else "Voice Boost",
            subtitle = "Post-DSP output lift · amplifies denoised voice separately from mic gain",
            readout = "+${"%.1f".format(effectiveGain)} dB",
            value = settings.voiceGainDb,
            valueRange = 0f..24f,
            onValueChange = { raw ->
                val snapped = ((raw * 2f).roundToInt() / 2f).coerceIn(0f, 24f)
                onUpdateSettings(settings.copy(voiceGainDb = snapped))
            },
            leftCaption = "0 dB (Flat)",
            midCaption = if (isKaraoke) "+6 dB (Practice)" else "+12 dB (Table Boost)",
            rightCaption = "+24 dB (Max)",
            readoutColor = if (telemetry.feedbackGuardClamped && settings.voiceGainDb > 6f) {
                palette.amberText
            } else {
                palette.accentBlue
            },
        )

        // Background Noise Reduction (0 to 100%, step 5%)
        val nrEnabled = settings.processingMode != ProcessingMode.UNPROCESSED &&
            settings.processingMode != ProcessingMode.KARAOKE
        AcousticSliderRow(
            title = "Background Noise Reduction",
            readout = if (nrEnabled) "${settings.noiseReductionPercent} %" else "Bypassed",
            value = settings.noiseReductionPercent.toFloat(),
            valueRange = 0f..100f,
            enabled = nrEnabled,
            onValueChange = { raw ->
                val snapped = ((raw / 5f).roundToInt() * 5).coerceIn(0, 100)
                onUpdateSettings(settings.copy(noiseReductionPercent = snapped))
            },
            leftCaption = "0% (Bypass)",
            midCaption = "65% (Conference)",
            rightCaption = "100% (Loud Hall)",
        )

        // Ear Balance (-100% to +100%, step 5%)
        val balText = when {
            settings.stereoBalancePercent == 0 -> "Center"
            settings.stereoBalancePercent < 0 -> "${-settings.stereoBalancePercent}% Left"
            else -> "${settings.stereoBalancePercent}% Right"
        }
        AcousticSliderRow(
            title = "Ear Balance (L / R)",
            subtitle = "0.0 ms stereo trim · active in all modes",
            readout = balText,
            value = settings.stereoBalancePercent.toFloat(),
            valueRange = -100f..100f,
            onValueChange = { raw ->
                val snapped = ((raw / 5f).roundToInt() * 5).coerceIn(-100, 100)
                onUpdateSettings(settings.copy(stereoBalancePercent = snapped))
            },
            leftCaption = "100% Left",
            midCaption = "Center (L=R)",
            rightCaption = "100% Right",
            trailingAction = if (settings.stereoBalancePercent != 0) {
                {
                    TextButton(
                        onClick = { onUpdateSettings(settings.copy(stereoBalancePercent = 0)) },
                    ) {
                        Text("Center", fontSize = 11.sp)
                    }
                }
            } else {
                null
            },
        )

        HorizontalDivider(color = palette.cardBorder)

        // Live Level Meters + Chime Test
        LevelMeterBar(
            label = "Ambient Input Level",
            dbValue = telemetry.inputDb,
            isRunning = telemetry.isRunning,
            barColor = palette.textSecondary,
        )
        LevelMeterBar(
            label = "Amplified Output Level",
            dbValue = telemetry.outputDb,
            isRunning = telemetry.isRunning,
            barColor = if (telemetry.isClipping) palette.rosePrimary else palette.accentBlue,
            badgeText = if (telemetry.isClipping) "Peak Clip" else null,
            badgeColor = palette.rosePrimary,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Route: ${telemetry.activeOutputLabel}",
                fontSize = 12.sp,
                color = palette.textSecondary,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = onPlayTestChime,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.heightIn(min = 40.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Play Test Chime", fontSize = 12.sp)
            }
        }

        HorizontalDivider(color = palette.cardBorder)

        // Bluetooth Route Profile & Buffer Quantum
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Bluetooth Route Profile",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = palette.textPrimary,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (route in BtRouteProfile.entries) {
                    OptionChip(
                        label = route.label,
                        selected = settings.btRouteProfile == route,
                        onClick = { onUpdateSettings(settings.copy(btRouteProfile = route)) },
                    )
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Oboe Buffer Quantum & Mic Capture",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = palette.textPrimary,
            )
            SegmentedSelector(
                options = BufferProfile.entries,
                selected = settings.bufferProfile,
                labelProvider = { it.label },
                onSelect = { onUpdateSettings(settings.copy(bufferProfile = it)) },
            )
            SegmentedSelector(
                options = MicCaptureProfile.entries,
                selected = settings.micCaptureProfile,
                labelProvider = { it.label },
                enabled = settings.processingMode != ProcessingMode.UNPROCESSED,
                onSelect = { onUpdateSettings(settings.copy(micCaptureProfile = it)) },
            )
        }

        // Collapsible Bluetooth & Device Latency Lab
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = palette.surfaceMuted,
            border = BorderStroke(1.dp, palette.cardBorder),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { labExpanded = !labExpanded }
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Speed,
                            contentDescription = null,
                            tint = palette.accentBlue,
                            modifier = Modifier.size(18.dp),
                        )
                        Column {
                            Text(
                                text = "Device & Bluetooth Latency Lab",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                                color = palette.textPrimary,
                            )
                            val srLabel = if (settings.sampleRateOverride == 0) "Auto SR" else "${settings.sampleRateOverride / 1000} kHz"
                            val bufLabel = if (settings.manualBufferFrames == 0) "Auto (${telemetry.bufferFrames}f)" else "${settings.manualBufferFrames}f"
                            Text(
                                text = "$srLabel · $bufLabel · XRuns: ${telemetry.underrunCount}",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                color = palette.textSecondary,
                            )
                        }
                    }
                    Icon(
                        imageVector = if (labExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = if (labExpanded) "Collapse" else "Expand",
                        tint = palette.textSecondary,
                    )
                }

                AnimatedVisibility(visible = labExpanded) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, bottom = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "One-Tap Latency Presets",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.textPrimary,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                OptionChip(
                                    label = "Pixel 8a Ultra-Low",
                                    selected = false,
                                    onClick = onApplyPixel8aPreset,
                                )
                                OptionChip(
                                    label = "Alexa Tab 8 Tabletop",
                                    selected = false,
                                    onClick = onApplyAlexaTab8Preset,
                                )
                                OptionChip(
                                    label = "Classic BT SCO",
                                    selected = settings.btRouteProfile == BtRouteProfile.SCO_VOICE,
                                    onClick = onSwitchToBtScoLowLag,
                                )
                                OptionChip(
                                    label = "Min-Lag Raw",
                                    selected = settings.processingMode == ProcessingMode.UNPROCESSED && settings.lockMinimumBuffer,
                                    onClick = onApplyMinLagPreset,
                                )
                                OptionChip(
                                    label = "Balanced Speech",
                                    selected = false,
                                    onClick = onApplyBalancedPreset,
                                )
                            }
                        }

                        // Live Earbud Delay Measurement
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = palette.cardBg,
                            border = BorderStroke(1.dp, palette.cardBorder),
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "Live Earbud Delay Measurement",
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 12.sp,
                                        color = palette.textPrimary,
                                    )
                                    Text(
                                        text = when {
                                            telemetry.loopbackRunning -> "Measuring…"
                                            telemetry.lastLoopbackResult != null -> "${"%.1f".format(telemetry.lastLoopbackResult.measuredMs)} ms"
                                            else -> "Ready"
                                        },
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = palette.accentBlue,
                                    )
                                }
                                Text(
                                    text = "Hold one earbud 2–4 cm from your bottom mic and tap Measure to time real mouth-to-ear delay.",
                                    fontSize = 11.sp,
                                    color = palette.textSecondary,
                                )
                                Button(
                                    onClick = onMeasureLoopback,
                                    enabled = !telemetry.loopbackRunning,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.GraphicEq,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = if (telemetry.loopbackRunning) "Listening for Impulse…" else "Measure Earbud Delay",
                                        fontSize = 12.sp,
                                    )
                                }

                                if (loopbackHistory.isNotEmpty()) {
                                    val bestId = loopbackHistory.minByOrNull { it.measuredMs }?.id
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "Measured Runs (${loopbackHistory.size})",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = palette.textSecondary,
                                        )
                                        TextButton(onClick = onClearLoopbackHistory) {
                                            Text("Clear", fontSize = 11.sp)
                                        }
                                    }
                                    for (run in loopbackHistory) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = "${"%.1f".format(run.measuredMs)} ms · ${run.bufferProfile.label}${if (run.id == bestId) " (Best)" else ""}",
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 11.sp,
                                                color = if (run.id == bestId) palette.emeraldText else palette.textPrimary,
                                                modifier = Modifier.weight(1f),
                                            )
                                            TextButton(onClick = { onApplyLoopbackRun(run) }) {
                                                Text("Apply", fontSize = 11.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Sample Rate Override
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "Sample Rate Override (Active ${telemetry.sampleRate / 1000} kHz)",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.textPrimary,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                val rates = listOf(0 to "Auto", 48000 to "48 kHz", 24000 to "24 kHz", 16000 to "16 kHz")
                                for ((rate, label) in rates) {
                                    OptionChip(
                                        label = label,
                                        selected = settings.sampleRateOverride == rate,
                                        onClick = { onUpdateSettings(settings.copy(sampleRateOverride = rate)) },
                                    )
                                }
                            }
                        }

                        // Manual Buffer Size
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "Manual Buffer Size (Active ${telemetry.bufferFrames}f)",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.textPrimary,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                val frames = listOf(0, 64, 96, 128, 192, 256, 384, 512)
                                for (f in frames) {
                                    OptionChip(
                                        label = if (f == 0) "Auto" else "${f}f",
                                        selected = settings.manualBufferFrames == f,
                                        onClick = { onUpdateSettings(settings.copy(manualBufferFrames = f)) },
                                    )
                                }
                            }
                        }

                        // 4 Latency Switches
                        LabToggleRow(
                            title = "Lock Minimum Buffer",
                            subtitle = "Locks buffer to 1× hardware burst and disables StutterGuard expansion.",
                            checked = settings.lockMinimumBuffer,
                            onCheckedChange = { onUpdateSettings(settings.copy(lockMinimumBuffer = it)) },
                        )
                        LabToggleRow(
                            title = "BT Keep-Awake (-78 dBFS)",
                            subtitle = "Sub-audible pilot prevents earbud A2DP sleep between words.",
                            checked = settings.btKeepAwakeCarrier,
                            onCheckedChange = { onUpdateSettings(settings.copy(btKeepAwakeCarrier = it)) },
                        )
                        LabToggleRow(
                            title = "Zero-Backlog Mic Drain",
                            subtitle = "Flushes queued Oboe input frames every callback to eliminate drift.",
                            checked = settings.zeroBacklogDrain,
                            onCheckedChange = { onUpdateSettings(settings.copy(zeroBacklogDrain = it)) },
                        )
                        LabToggleRow(
                            title = "Bypass Spatializer DSP",
                            subtitle = "Skips ~45 ms Android Spatial Audio head-tracking stage on Pixel 8a.",
                            checked = settings.bypassSpatializer,
                            onCheckedChange = { onUpdateSettings(settings.copy(bypassSpatializer = it)) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LabToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = LocalTableTonePalette.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(
                text = title,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.textPrimary,
            )
            Text(
                text = subtitle,
                fontSize = 11.sp,
                color = palette.textSecondary,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
