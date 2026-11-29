package com.tabletalk.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tabletalk.app.model.DspSettings
import com.tabletalk.app.model.EQ_BAND_SPECS
import com.tabletalk.app.model.ProcessingMode
import com.tabletalk.app.model.VocalProfile
import com.tabletalk.app.ui.components.AcousticSliderRow
import com.tabletalk.app.ui.components.EqualizerVisualizer
import com.tabletalk.app.ui.components.OptionChip
import com.tabletalk.app.ui.components.SegmentedSelector
import com.tabletalk.app.ui.components.TableToneCard
import com.tabletalk.app.ui.theme.LocalTableTonePalette
import kotlin.math.roundToInt

private enum class EqEarChannel(val label: String) {
    LEFT("Left Ear"),
    RIGHT("Right Ear"),
}

/**
 * Center console card: Live EQ frequency response + spectrum visualizer, 5 Vocal Focus presets, and 6-band per-ear EQ.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EqualizerSection(
    settings: DspSettings,
    spectrumBars: List<Float>,
    sampleRate: Int,
    onSelectProfile: (VocalProfile) -> Unit,
    onChangeBandGain: (bandIndex: Int, gainDb: Float) -> Unit,
    onChangeRightBandGain: ((bandIndex: Int, gainDb: Float) -> Unit)? = null,
    onUpdateSettings: ((DspSettings) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val palette = LocalTableTonePalette.current
    val eqEnabled = settings.processingMode != ProcessingMode.UNPROCESSED
    var selectedEar by rememberSaveable { mutableStateOf(EqEarChannel.LEFT) }
    val editingRight = settings.perEarEqEnabled && selectedEar == EqEarChannel.RIGHT && onChangeRightBandGain != null
    val activeGains = if (editingRight) settings.rightEqGains else settings.eqGains

    TableToneCard(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Vocal Frequency Equalizer",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary,
                )
                Text(
                    text = "6-band parametric voice shaping",
                    fontSize = 12.sp,
                    color = palette.textSecondary,
                )
            }
            TextButton(onClick = { onSelectProfile(VocalProfile.FLAT) }) {
                Text("Reset Flat", fontSize = 12.sp)
            }
        }

        EqualizerVisualizer(
            settings = settings,
            spectrumBars = spectrumBars,
            sampleRate = sampleRate,
        )

        if (!eqEnabled) {
            Surface(
                color = palette.surfaceMuted,
                shape = RoundedCornerShape(10.dp),
            ) {
                Text(
                    text = "Equalizer is bypassed in Unprocessed mode. Switch to Ultra-Low Lag or Deep Noise to engage vocal shaping.",
                    fontSize = 12.sp,
                    color = palette.textSecondary,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Vocal Focus Profiles",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = palette.textPrimary,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val presetProfiles = listOf(
                    VocalProfile.CONFERENCE,
                    VocalProfile.DEEP_VOICES,
                    VocalProfile.SOFT_VOICES,
                    VocalProfile.MAX_CLARITY,
                    VocalProfile.FLAT,
                )
                for (profile in presetProfiles) {
                    OptionChip(
                        label = profile.label,
                        selected = settings.vocalProfile == profile,
                        onClick = { onSelectProfile(profile) },
                    )
                }
            }
            Text(
                text = settings.vocalProfile.description,
                fontSize = 12.sp,
                color = palette.textSecondary,
            )
        }

        HorizontalDivider(color = palette.cardBorder)

        if (onUpdateSettings != null && onChangeRightBandGain != null) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Per-Ear Audiogram (Independent L / R)",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary,
                        )
                        Text(
                            text = "Set separate 6-band targets for Left and Right ears",
                            fontSize = 11.sp,
                            color = palette.textSecondary,
                        )
                    }
                    Switch(
                        checked = settings.perEarEqEnabled,
                        enabled = eqEnabled,
                        onCheckedChange = { enabled ->
                            onUpdateSettings(
                                settings.copy(
                                    perEarEqEnabled = enabled,
                                    rightEqGains = if (enabled && settings.rightEqGains.size != 6) settings.eqGains else settings.rightEqGains,
                                ),
                            )
                        },
                    )
                }

                if (settings.perEarEqEnabled) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SegmentedSelector(
                            options = EqEarChannel.entries,
                            selected = selectedEar,
                            labelProvider = { it.label },
                            onSelect = { selectedEar = it },
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = {
                                val src = if (selectedEar == EqEarChannel.LEFT) settings.eqGains else settings.rightEqGains
                                onUpdateSettings(
                                    settings.copy(
                                        eqGains = src,
                                        rightEqGains = src,
                                    ),
                                )
                            },
                        ) {
                            Text(if (selectedEar == EqEarChannel.LEFT) "Copy L → R" else "Copy R → L", fontSize = 11.sp)
                        }
                    }
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (spec in EQ_BAND_SPECS) {
                val gain = activeGains.getOrElse(spec.index) { 0f }
                val gainStr = when {
                    gain > 0.05f -> "+${"%.1f".format(gain)} dB"
                    gain < -0.05f -> "${"%.1f".format(gain)} dB"
                    else -> "0.0 dB"
                }
                AcousticSliderRow(
                    title = if (editingRight) "${spec.shortFreq} · ${spec.roleLabel} (R)" else "${spec.shortFreq} · ${spec.roleLabel}",
                    readout = if (eqEnabled) gainStr else "0.0 dB",
                    value = gain,
                    valueRange = -12f..12f,
                    enabled = eqEnabled,
                    onValueChange = { raw ->
                        val snapped = ((raw * 2f).roundToInt() / 2f).coerceIn(-12f, 12f)
                        if (editingRight) {
                            onChangeRightBandGain?.invoke(spec.index, snapped)
                        } else {
                            onChangeBandGain(spec.index, snapped)
                        }
                    },
                )
            }
        }
    }
}
