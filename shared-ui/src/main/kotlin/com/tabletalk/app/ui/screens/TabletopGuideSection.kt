package com.tabletalk.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DeveloperMode
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.ScreenLockPortrait
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.TabletAndroid
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tabletalk.app.model.AudioTelemetry
import com.tabletalk.app.model.DspSettings
import com.tabletalk.app.ui.components.AcousticSliderRow
import com.tabletalk.app.ui.components.TableToneCard
import com.tabletalk.app.ui.theme.LocalTableTonePalette
import kotlin.math.roundToInt

/**
 * Native Audio Hardware Inspector, Sensory Comfort switches, and Device Guide.
 */
@Composable
fun TabletopGuideSection(
    settings: DspSettings,
    telemetry: AudioTelemetry,
    onUpdateSettings: (DspSettings) -> Unit,
    onSetMediaVolumePercent: (Int) -> Unit,
    onRaiseMediaVolumeTo65: () -> Unit,
    appVersionName: String = "0.2.0",
    appVersionCode: Int = 12,
    audioInspectorTitle: String = "Native Oboe Audio & Bluetooth",
    audioInspectorSubtitle: String = "C++17 Full-Duplex AAudio / OpenSL ES Hardware Inspector",
    onOpenBluetoothSettings: (() -> Unit)? = null,
    onOpenBluetoothDevSettings: (() -> Unit)? = null,
    platformHardwareCard: (@Composable () -> Unit)? = null,
    showDesktopShortcutsCard: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val palette = LocalTableTonePalette.current

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (platformHardwareCard != null) {
            platformHardwareCard()
        }

        if (showDesktopShortcutsCard) {
            TableToneCard {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Keyboard,
                        contentDescription = null,
                        tint = palette.accentBlue,
                    )
                    Column {
                        Text(
                            text = "Desktop Keyboard Shortcuts",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = palette.textPrimary,
                        )
                        Text(
                            text = "Fast tabletop & VTT controls on Windows, Linux & macOS",
                            fontSize = 12.sp,
                            color = palette.textSecondary,
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = palette.surfaceMuted,
                    border = BorderStroke(1.dp, palette.cardBorder),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        RouteInfoLine("Ctrl/Cmd + Shift + M", "Mute Mic / Toggle Audio")
                        RouteInfoLine("Ctrl/Cmd + Shift + F", "Toggle Floating Mini-Sheet")
                        RouteInfoLine("Space (Hold on Map)", "Laser Pointer (Click = Ping)")
                        RouteInfoLine("Ctrl/Cmd + 1..4", "Switch 4 Workspaces")
                        RouteInfoLine("Ctrl/Cmd + Shift + A / K", "Toggle ANC / Karaoke Mode")
                    }
                }
            }
        }

        // Card 1: Native Audio & Bluetooth / Endpoint Inspector
        TableToneCard {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Headphones,
                    contentDescription = null,
                    tint = palette.accentBlue,
                )
                Column {
                    Text(
                        text = audioInspectorTitle,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary,
                    )
                    Text(
                        text = audioInspectorSubtitle,
                        fontSize = 12.sp,
                        color = palette.textSecondary,
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = palette.surfaceMuted,
                border = BorderStroke(1.dp, palette.cardBorder),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    RouteInfoLine("App Version", "v$appVersionName (b$appVersionCode)")
                    if (telemetry.deviceProfileLabel.isNotBlank()) {
                        RouteInfoLine("Device Hardware", telemetry.deviceProfileLabel)
                    }
                    RouteInfoLine("Audio Engine Path", telemetry.audioBackendLabel)
                    RouteInfoLine("Active Input Mic", telemetry.activeMicLabel)
                    RouteInfoLine("Active Output Route", telemetry.activeOutputLabel)
                    RouteInfoLine(
                        "Burst & Buffer",
                        "${telemetry.sampleRate / 1000} kHz · ${telemetry.hardwareBurstFrames}f burst / ${telemetry.bufferFrames}f buf",
                    )
                    telemetry.measuredHwLatencyMs?.let { hw ->
                        RouteInfoLine("HW Timestamp Delay", "${"%.1f".format(hw)} ms")
                    }
                    RouteInfoLine(
                        "XRun / Underruns",
                        if (telemetry.underrunCount == 0) "0 drops (Clean)" else "${telemetry.underrunCount} (Auto-tuned)",
                    )
                }
            }

            AcousticSliderRow(
                title = "Bluetooth / Media Volume",
                readout = "${telemetry.mediaVolumePercent}%",
                value = telemetry.mediaVolumePercent.toFloat(),
                valueRange = 0f..100f,
                onValueChange = { onSetMediaVolumePercent(it.roundToInt()) },
                leftCaption = "0% (Mute)",
                midCaption = "50%",
                rightCaption = "100% (Max)",
            )

            if (telemetry.mediaVolumePercent < 25) {
                Button(
                    onClick = onRaiseMediaVolumeTo65,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.accentBlue,
                        contentColor = Color.White,
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Raise Media Vol to 65%", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            if (onOpenBluetoothSettings != null || onOpenBluetoothDevSettings != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (onOpenBluetoothSettings != null) {
                        OutlinedButton(
                            onClick = onOpenBluetoothSettings,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 44.dp),
                        ) {
                            Icon(Icons.Rounded.Bluetooth, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Bluetooth Settings", fontSize = 12.sp)
                        }
                    }
                    if (onOpenBluetoothDevSettings != null) {
                        OutlinedButton(
                            onClick = onOpenBluetoothDevSettings,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 44.dp),
                        ) {
                            Icon(Icons.Rounded.DeveloperMode, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("BT Dev Codecs", fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // Card 2: Sensory Comfort & Tabletop Display Controls
        TableToneCard {
            Text(
                text = "Tabletop Comfort & Display",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary,
            )

            ComfortToggleRow(
                icon = Icons.Rounded.DarkMode,
                title = "Tabletop Dim Theme",
                subtitle = "Low-glare dark interface for restaurants, bars, and sensory comfort.",
                checked = settings.darkThemeMode,
                onCheckedChange = { onUpdateSettings(settings.copy(darkThemeMode = it)) },
            )
            HorizontalDivider(color = palette.cardBorder)
            ComfortToggleRow(
                icon = Icons.Rounded.ScreenLockPortrait,
                title = "Keep Screen Awake on Table",
                subtitle = "Prevents screen timeout while open. Audio also continues running with the screen locked via Foreground Service.",
                checked = settings.keepScreenOn,
                onCheckedChange = { onUpdateSettings(settings.copy(keepScreenOn = it)) },
            )
            HorizontalDivider(color = palette.cardBorder)
            ComfortToggleRow(
                icon = Icons.Rounded.Mic,
                title = "Multi-Mic Stereo Beamforming",
                subtitle = "Uses dual-mic Griffiths-Jim spatial filtering on stereo hardware to isolate center tabletop talkers.",
                checked = settings.beamformingEnabled,
                onCheckedChange = { onUpdateSettings(settings.copy(beamformingEnabled = it)) },
            )
        }

        // Card 3: Tabletop Guide & Device-Specific Optimization
        TableToneCard {
            Text(
                text = "Tabletop Listening & Device Tuning",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary,
            )
            GuideTipItem(
                icon = Icons.Rounded.Mic,
                title = "01. Center-of-Table Placement",
                body = "Place your phone or tablet flat in the center of the table with the microphone unobstructed. TableTalk locks capture to the built-in mic so your earbud mic never overrides room pickup.",
            )
            HorizontalDivider(color = palette.cardBorder)
            GuideTipItem(
                icon = Icons.Rounded.Hearing,
                title = "02. Overstimulation & Clatter Protection",
                body = "Use Ultra-Low Lag with the Conference Table EQ to suppress low HVAC rumble while lifting 1–3 kHz speech consonants. In very loud halls, switch to Deep Noise for -20 dB downward expansion and a -2 dBFS brickwall limiter against dish clatter.",
            )
            HorizontalDivider(color = palette.cardBorder)
            GuideTipItem(
                icon = Icons.Rounded.Smartphone,
                title = "03. Google Pixel 8a Lowest-Lag Tips",
                body = "Pixel 8a runs TableTalk on AAudio MMAP Exclusive mode (single hardware burst). Pair Bluetooth LE Audio (LC3) earbuds or a USB-C wired adapter and keep Bypass Spatializer DSP enabled to stay near the hardware floor.",
            )
            HorizontalDivider(color = palette.cardBorder)
            GuideTipItem(
                icon = Icons.Rounded.TabletAndroid,
                title = "04. Amazon Alexa Tablet 8 (8.7\" · Android 16)",
                body = "Alexa Tablet 8 has no 3.5 mm jack—plug in a USB-C headset/DAC (<15 ms via Oboe AAudio + ADPF on MediaTek Kompanio 540) or pair Bluetooth 5.3 LE Audio (LC3) earbuds. Keep the single built-in mic edge unobstructed toward the speakers and rotate to landscape for the 2-column tabletop console.",
            )
        }
    }
}

@Composable
private fun RouteInfoLine(label: String, value: String) {
    val palette = LocalTableTonePalette.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, fontSize = 12.sp, color = palette.textSecondary)
        Text(
            text = value,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = palette.textPrimary,
        )
    }
}

@Composable
private fun ComfortToggleRow(
    icon: ImageVector,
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
        Row(
            modifier = Modifier
                .weight(1f)
                .padding(end = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = palette.accentBlue,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(20.dp),
            )
            Column {
                Text(
                    text = title,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                )
                Text(
                    text = subtitle,
                    fontSize = 11.sp,
                    color = palette.textSecondary,
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun GuideTipItem(
    icon: ImageVector,
    title: String,
    body: String,
) {
    val palette = LocalTableTonePalette.current
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = palette.accentBlue,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(18.dp),
        )
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = title,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.textPrimary,
            )
            Text(
                text = body,
                fontSize = 12.sp,
                color = palette.textSecondary,
            )
        }
    }
}
