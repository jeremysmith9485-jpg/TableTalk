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
import com.tabletalk.app.model.AncMode
import com.tabletalk.app.model.AudioFidelityMode
import com.tabletalk.app.model.AudioTelemetry
import com.tabletalk.app.model.BtRouteProfile
import com.tabletalk.app.model.BufferProfile
import com.tabletalk.app.model.CaptureSource
import com.tabletalk.app.model.DspSettings
import com.tabletalk.app.model.LoopbackResult
import com.tabletalk.app.model.MicCaptureProfile
import com.tabletalk.app.model.PlatformCapabilities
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
    onCalibrateAnc: (() -> Unit)? = null,
    onApplyPixel8aPreset: () -> Unit,
    onApplyAlexaTab8Preset: () -> Unit,
    onSwitchToBtScoLowLag: () -> Unit,
    onApplyMinLagPreset: () -> Unit,
    onApplyBalancedPreset: () -> Unit,
    onToggleKaraokeMode: () -> Unit,
    onApplyLoopbackRun: (LoopbackResult) -> Unit,
    onClearLoopbackHistory: () -> Unit,
    platformCapabilities: PlatformCapabilities = PlatformCapabilities.ANDROID,
    modifier: Modifier = Modifier,
) {
    val palette = LocalTableTonePalette.current
    var labExpanded by rememberSaveable { mutableStateOf(false) }
    var advancedDspExpanded by rememberSaveable { mutableStateOf(false) }
    val isKaraoke = settings.processingMode == ProcessingMode.KARAOKE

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
                    text = if (telemetry.isRunning) "Stop Audio" else "Start Audio",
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

        // Error banner if mic or audio setup failed
        telemetry.lastError?.let { errMsg ->
            Surface(
                color = palette.roseBg,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, palette.rosePrimary.copy(alpha = 0.4f)),
            ) {
                Text(
                    text = errMsg,
                    color = palette.rosePrimary,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        // Classic Bluetooth A2DP High-Lag Warning Card
        if (platformCapabilities.supportsBluetoothRouteSelection &&
            telemetry.isHighLagClassicA2dp &&
            settings.btRouteProfile != BtRouteProfile.SCO_VOICE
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
                        Text(
                            text = if (platformCapabilities.supportsBluetoothRouteSelection) {
                                "I Have Bluetooth Headphones Connected"
                            } else {
                                "I Have Headphones Connected"
                            },
                            fontSize = 12.sp,
                        )
                    }
                }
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
                        ProcessingMode.NEURAL_FOCUS -> "Voice Focus"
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
                text = platformCapabilities.processingModeDescription(settings.processingMode),
                fontSize = 12.sp,
                color = palette.textSecondary,
            )
            if (settings.processingMode == ProcessingMode.NEURAL_FOCUS) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = "Lock Primary Speaker Pitch",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary,
                        )
                        Text(
                            text = "Locks foreground harmonic comb F0* while rejecting background talkers (~5.3 ms lookahead).",
                            fontSize = 11.sp,
                            color = palette.textSecondary,
                        )
                    }
                    Switch(
                        checked = settings.neuralVoiceLock,
                        onCheckedChange = { onUpdateSettings(settings.copy(neuralVoiceLock = it)) },
                    )
                }
            }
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

        // Tunable Headphone Active Noise Cancellation (ANC)
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = if (settings.ancEnabled) palette.accentBlueTint else palette.surfaceMuted,
            border = BorderStroke(
                1.dp,
                if (settings.ancEnabled) palette.accentBlue.copy(alpha = 0.38f) else palette.cardBorder,
            ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = null,
                            tint = if (settings.ancEnabled) palette.accentBlue else palette.textSecondary,
                            modifier = Modifier.size(20.dp),
                        )
                        Column {
                            Text(
                                text = "Headphone Active Noise Cancellation",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.textPrimary,
                            )
                            val ancStatus = if (!settings.ancEnabled) {
                                "Tunable phase-inverted anti-noise for non-ANC headphones"
                            } else if (!telemetry.headphonesConnected && !settings.feedbackGuardOverride) {
                                "Paused on speaker · plug headphones or override Feedback Guard"
                            } else {
                                val calTag = if (settings.ancCalibrated) "FxNLMS Calibrated · " else ""
                                "Active · ${calTag}Hum Lock +${"%.1f".format(telemetry.ancLockDb)} dB"
                            }
                            Text(
                                text = ancStatus,
                                fontSize = 11.sp,
                                color = if (settings.ancEnabled && !telemetry.headphonesConnected && !settings.feedbackGuardOverride) {
                                    palette.amberText
                                } else {
                                    palette.textSecondary
                                },
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Switch(
                        checked = settings.ancEnabled,
                        onCheckedChange = { enabled ->
                            onUpdateSettings(settings.copy(ancEnabled = enabled))
                        },
                    )
                }

                if (settings.ancEnabled) {
                    TextButton(
                        onClick = { advancedDspExpanded = true },
                        modifier = Modifier.align(Alignment.End),
                    ) {
                        Text("Fine-tune ANC in Advanced DSP →", fontSize = 11.sp)
                    }
                }
            }
        }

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

        // Progressive disclosure: Advanced DSP & Tuning
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = palette.surfaceMuted,
            border = BorderStroke(1.dp, palette.cardBorder),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { advancedDspExpanded = !advancedDspExpanded }
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Advanced DSP & Tuning",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                            color = palette.textPrimary,
                        )
                        Text(
                            text = "Spike Compressor, WDRC, ANC Fine-Tune, Balance, Source & Latency Lab",
                            fontSize = 11.sp,
                            color = palette.textSecondary,
                        )
                    }
                    Icon(
                        imageVector = if (advancedDspExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = if (advancedDspExpanded) "Collapse Advanced DSP" else "Expand Advanced DSP",
                        tint = palette.textSecondary,
                    )
                }

                AnimatedVisibility(visible = advancedDspExpanded) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, bottom = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        HorizontalDivider(color = palette.cardBorder)
                        AdvancedCaptureAndFidelityBlock(
                            settings = settings,
                            isRemoteListener = isRemoteListener,
                            platformCapabilities = platformCapabilities,
                            onUpdateSettings = onUpdateSettings,
                        )
                        AdvancedDynamicsBlock(
                            settings = settings,
                            telemetry = telemetry,
                            onUpdateSettings = onUpdateSettings,
                        )
                        if (settings.ancEnabled) {
                            AdvancedAncFineTuningBlock(
                                settings = settings,
                                telemetry = telemetry,
                                onUpdateSettings = onUpdateSettings,
                                onCalibrateAnc = onCalibrateAnc,
                            )
                        }

                        if (platformCapabilities.supportsBluetoothRouteSelection) {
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
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = platformCapabilities.bufferSectionTitle,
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
            if (platformCapabilities.supportsMicCaptureProfile) {
                SegmentedSelector(
                    options = MicCaptureProfile.entries,
                    selected = settings.micCaptureProfile,
                    labelProvider = { it.label },
                    enabled = settings.processingMode != ProcessingMode.UNPROCESSED,
                    onSelect = { onUpdateSettings(settings.copy(micCaptureProfile = it)) },
                )
            }
        }

        // Secondary Vocal Practice Mode (moved below core tabletop controls)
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

        // Collapsible Device & Driver Latency Lab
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
                                text = platformCapabilities.latencyLabTitle,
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
                                if (platformCapabilities.supportsAndroidDevicePresets) {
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
                                }
                                if (platformCapabilities.supportsBluetoothRouteSelection) {
                                    OptionChip(
                                        label = "Classic BT SCO",
                                        selected = settings.btRouteProfile == BtRouteProfile.SCO_VOICE,
                                        onClick = onSwitchToBtScoLowLag,
                                    )
                                }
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

                        // Live Loopback Delay Measurement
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
                                        text = platformCapabilities.loopbackTitle,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 12.sp,
                                        color = palette.textPrimary,
                                    )
                                    val lastLoopback = telemetry.lastLoopbackResult
                                    Text(
                                        text = when {
                                            telemetry.loopbackRunning -> "Measuring…"
                                            lastLoopback != null -> "${"%.1f".format(lastLoopback.measuredMs)} ms"
                                            else -> "Ready"
                                        },
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = palette.accentBlue,
                                    )
                                }
                                Text(
                                    text = platformCapabilities.loopbackSubtitle,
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
                                        text = if (telemetry.loopbackRunning) "Listening for Impulse…" else platformCapabilities.loopbackButtonLabel,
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

                        // Latency Switches
                        LabToggleRow(
                            title = "Lock Minimum Buffer",
                            subtitle = "Locks buffer to 1× hardware burst and disables StutterGuard expansion.",
                            checked = settings.lockMinimumBuffer,
                            onCheckedChange = { onUpdateSettings(settings.copy(lockMinimumBuffer = it)) },
                        )
                        LabToggleRow(
                            title = platformCapabilities.btKeepAwakeTitle,
                            subtitle = platformCapabilities.btKeepAwakeSubtitle,
                            checked = settings.btKeepAwakeCarrier,
                            onCheckedChange = { onUpdateSettings(settings.copy(btKeepAwakeCarrier = it)) },
                        )
                        LabToggleRow(
                            title = "Zero-Backlog Mic Drain",
                            subtitle = platformCapabilities.zeroBacklogSubtitle,
                            checked = settings.zeroBacklogDrain,
                            onCheckedChange = { onUpdateSettings(settings.copy(zeroBacklogDrain = it)) },
                        )
                        if (platformCapabilities.supportsSpatializerBypass) {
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
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdvancedCaptureAndFidelityBlock(
    settings: DspSettings,
    isRemoteListener: Boolean,
    platformCapabilities: PlatformCapabilities,
    onUpdateSettings: (DspSettings) -> Unit,
) {
    val palette = LocalTableTonePalette.current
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
                labelProvider = { platformCapabilities.captureSourceLabel(it) },
                onSelect = { onUpdateSettings(settings.copy(captureSource = it)) },
            )
        }
    }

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
                text = platformCapabilities.fidelityModeBadge(settings.fidelityMode),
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
            text = platformCapabilities.fidelityModeDescription(settings.fidelityMode),
            fontSize = 12.sp,
            color = palette.textSecondary,
        )
    }
}

@Composable
private fun AdvancedDynamicsBlock(
    settings: DspSettings,
    telemetry: AudioTelemetry,
    onUpdateSettings: (DspSettings) -> Unit,
) {
    val palette = LocalTableTonePalette.current
    val compEnabled = settings.processingMode != ProcessingMode.UNPROCESSED
    val grSuffix = if (compEnabled && settings.compressorPercent > 0 && telemetry.compGainReductionDb >= 0.5f) {
        " (-${"%.1f".format(telemetry.compGainReductionDb)} dB)"
    } else {
        ""
    }
    AcousticSliderRow(
        title = "Spike Compressor",
        subtitle = "0.05 ms 5-band zero-ducking peak tamer · clamps clanks without dipping speech",
        readout = when {
            !compEnabled -> "Bypassed"
            settings.compressorPercent == 0 -> "Off"
            else -> "${settings.compressorPercent}%$grSuffix"
        },
        value = settings.compressorPercent.toFloat(),
        valueRange = 0f..100f,
        enabled = compEnabled,
        onValueChange = { raw ->
            val snapped = ((raw / 5f).roundToInt() * 5).coerceIn(0, 100)
            onUpdateSettings(settings.copy(compressorPercent = snapped))
        },
        leftCaption = "0% (Off)",
        midCaption = "40% (Table Guard)",
        rightCaption = "100% (Max Shield)",
        readoutColor = if (compEnabled && telemetry.compGainReductionDb >= 3.0f) {
            palette.amberText
        } else {
            palette.accentBlue
        },
    )

    val wdrcAllowed = settings.processingMode != ProcessingMode.UNPROCESSED &&
        settings.processingMode != ProcessingMode.KARAOKE
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(
                text = "Soft Speech Lift (5-Band WDRC)",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (wdrcAllowed) palette.textPrimary else palette.textSecondary,
            )
            Text(
                text = "0.0 ms multiband lift on quiet consonants (-54 to -22 dBFS) without raising rumble",
                fontSize = 11.sp,
                color = palette.textSecondary,
            )
        }
        Switch(
            checked = settings.wdrcEnabled && wdrcAllowed,
            enabled = wdrcAllowed,
            onCheckedChange = { enabled ->
                onUpdateSettings(settings.copy(wdrcEnabled = enabled))
            },
        )
    }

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
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdvancedAncFineTuningBlock(
    settings: DspSettings,
    telemetry: AudioTelemetry,
    onUpdateSettings: (DspSettings) -> Unit,
    onCalibrateAnc: (() -> Unit)?,
) {
    val palette = LocalTableTonePalette.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "ANC Fine-Tuning",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = palette.textPrimary,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            OptionChip(
                label = "Subtle Hum (180 Hz)",
                selected = settings.ancMode == AncMode.PREDICTIVE &&
                    settings.ancCutoffHz <= 190f &&
                    !settings.ancMuteVoice,
                onClick = {
                    onUpdateSettings(
                        settings.copy(
                            ancMode = AncMode.PREDICTIVE,
                            ancStrengthPercent = 50,
                            ancCutoffHz = 180f,
                            ancMuteVoice = false,
                        ),
                    )
                },
            )
            OptionChip(
                label = "Cabin / Fan (260 Hz)",
                selected = settings.ancMode == AncMode.PREDICTIVE &&
                    settings.ancCutoffHz in 240f..280f &&
                    !settings.ancMuteVoice,
                onClick = {
                    onUpdateSettings(
                        settings.copy(
                            ancMode = AncMode.PREDICTIVE,
                            ancStrengthPercent = 65,
                            ancCutoffHz = 260f,
                            ancMuteVoice = false,
                        ),
                    )
                },
            )
            OptionChip(
                label = "Deep Hybrid (400 Hz)",
                selected = settings.ancMode == AncMode.HYBRID &&
                    settings.ancCutoffHz >= 380f &&
                    !settings.ancMuteVoice,
                onClick = {
                    onUpdateSettings(
                        settings.copy(
                            ancMode = AncMode.HYBRID,
                            ancStrengthPercent = 75,
                            ancCutoffHz = 400f,
                            ancMuteVoice = false,
                        ),
                    )
                },
            )
            OptionChip(
                label = "Pure Quiet (Mute Voice)",
                selected = settings.ancMuteVoice,
                onClick = {
                    onUpdateSettings(settings.copy(ancMuteVoice = !settings.ancMuteVoice))
                },
            )
        }

        SegmentedSelector(
            options = AncMode.entries,
            selected = settings.ancMode,
            labelProvider = { it.label },
            onSelect = { mode -> onUpdateSettings(settings.copy(ancMode = mode)) },
        )
        Text(
            text = settings.ancMode.description,
            fontSize = 11.sp,
            color = palette.textSecondary,
        )

        AcousticSliderRow(
            title = "Anti-Noise Strength",
            readout = "${settings.ancStrengthPercent} %",
            value = settings.ancStrengthPercent.toFloat(),
            valueRange = 0f..100f,
            onValueChange = { raw ->
                val snapped = ((raw / 5f).roundToInt() * 5).coerceIn(0, 100)
                onUpdateSettings(settings.copy(ancStrengthPercent = snapped))
            },
            leftCaption = "0% (Off)",
            midCaption = "50% (1× Match)",
            rightCaption = "100% (3× Deep)",
        )

        val hwSyncCandidate = (
            telemetry.lastLoopbackResult?.measuredMs
                ?: telemetry.measuredHwLatencyMs
                ?: telemetry.totalLatencyMs
            ).coerceIn(0f, 25f)
        val snappedHwSync = ((hwSyncCandidate * 2f).roundToInt() / 2f).coerceIn(0f, 25f)
        AcousticSliderRow(
            title = "Latency Match",
            subtitle = "Lookahead (Predictive) or delay (Direct) to align anti-noise at ear",
            readout = "${"%.1f".format(settings.ancDelayMs)} ms",
            value = settings.ancDelayMs,
            valueRange = 0f..25f,
            onValueChange = { raw ->
                val snapped = ((raw * 2f).roundToInt() / 2f).coerceIn(0f, 25f)
                onUpdateSettings(settings.copy(ancDelayMs = snapped))
            },
            leftCaption = "0.0 ms",
            midCaption = "12.5 ms",
            rightCaption = "25.0 ms",
            trailingAction = {
                TextButton(
                    onClick = { onUpdateSettings(settings.copy(ancDelayMs = snappedHwSync)) },
                ) {
                    Text("Sync HW", fontSize = 11.sp)
                }
            },
        )

        val phaseSign = if (settings.ancPhaseDeg > 0f) "+" else ""
        AcousticSliderRow(
            title = "Phase Trim",
            readout = "$phaseSign${settings.ancPhaseDeg.roundToInt()}°",
            value = settings.ancPhaseDeg,
            valueRange = -180f..180f,
            onValueChange = { raw ->
                val snapped = ((raw / 5f).roundToInt() * 5f).coerceIn(-180f, 180f)
                onUpdateSettings(settings.copy(ancPhaseDeg = snapped))
            },
            leftCaption = "-180°",
            midCaption = "0° (180° Invert)",
            rightCaption = "+180°",
            trailingAction = if (settings.ancPhaseDeg != 0f) {
                {
                    TextButton(
                        onClick = { onUpdateSettings(settings.copy(ancPhaseDeg = 0f)) },
                    ) {
                        Text("0°", fontSize = 11.sp)
                    }
                }
            } else {
                null
            },
        )

        AcousticSliderRow(
            title = "ANC Bandwidth Cutoff",
            readout = "${settings.ancCutoffHz.roundToInt()} Hz",
            value = settings.ancCutoffHz,
            valueRange = 80f..600f,
            onValueChange = { raw ->
                val snapped = ((raw / 20f).roundToInt() * 20f).coerceIn(80f, 600f)
                onUpdateSettings(settings.copy(ancCutoffHz = snapped))
            },
            leftCaption = "80 Hz (Sub-Hum)",
            midCaption = "260 Hz (HVAC / Fan)",
            rightCaption = "600 Hz (Low-Mid)",
        )

        if (onCalibrateAnc != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = onCalibrateAnc,
                    enabled = !telemetry.ancCalibrationRunning && !telemetry.loopbackRunning,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 40.dp),
                ) {
                    Text(
                        text = when {
                            telemetry.ancCalibrationRunning -> "Sweeping 45–450 Hz (3s)…"
                            settings.ancCalibrated -> "Re-Calibrate Headphones (3s Sweep)"
                            else -> "Calibrate Headphones (3s Sweep)"
                        },
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                if (settings.ancCalibrated) {
                    TextButton(
                        onClick = {
                            onUpdateSettings(
                                settings.copy(
                                    ancCalibrated = false,
                                    ancSecondaryIr = listOf(1.0f) + List(31) { 0.0f },
                                ),
                            )
                        },
                    ) {
                        Text("Reset", fontSize = 11.sp)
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
