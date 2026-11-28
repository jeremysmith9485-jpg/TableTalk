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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import com.tabletalk.app.ui.components.TableToneCard
import com.tabletalk.app.ui.theme.LocalTableTonePalette
import kotlin.math.roundToInt

/**
 * Center console card: Live EQ frequency response + spectrum visualizer, 5 Vocal Focus presets, and 6-band parametric EQ.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EqualizerSection(
    settings: DspSettings,
    spectrumBars: List<Float>,
    sampleRate: Int,
    onSelectProfile: (VocalProfile) -> Unit,
    onChangeBandGain: (bandIndex: Int, gainDb: Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalTableTonePalette.current
    val eqEnabled = settings.processingMode != ProcessingMode.UNPROCESSED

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

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (spec in EQ_BAND_SPECS) {
                val gain = settings.eqGains.getOrElse(spec.index) { 0f }
                val gainStr = when {
                    gain > 0.05f -> "+${"%.1f".format(gain)} dB"
                    gain < -0.05f -> "${"%.1f".format(gain)} dB"
                    else -> "0.0 dB"
                }
                AcousticSliderRow(
                    title = "${spec.shortFreq} · ${spec.roleLabel}",
                    readout = if (eqEnabled) gainStr else "0.0 dB",
                    value = gain,
                    valueRange = -12f..12f,
                    enabled = eqEnabled,
                    onValueChange = { raw ->
                        val snapped = ((raw * 2f).roundToInt() / 2f).coerceIn(-12f, 12f)
                        onChangeBandGain(spec.index, snapped)
                    },
                )
            }
        }
    }
}
