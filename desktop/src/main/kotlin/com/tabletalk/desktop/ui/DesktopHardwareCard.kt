package com.tabletalk.desktop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tabletalk.app.model.PlatformCapabilities
import com.tabletalk.app.model.PlatformTarget
import com.tabletalk.app.ui.components.TableToneCard
import com.tabletalk.app.ui.theme.LocalTableTonePalette
import com.tabletalk.desktop.audio.AudioEndpointEntry
import com.tabletalk.desktop.audio.DesktopAudioConfig
import com.tabletalk.desktop.audio.DesktopDriverBackend

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DesktopHardwareCard(
    config: DesktopAudioConfig,
    endpoints: List<AudioEndpointEntry>,
    onUpdateConfig: (DesktopAudioConfig) -> Unit,
    onRefreshEndpoints: () -> Unit,
    platformTarget: PlatformTarget = PlatformCapabilities.detectDesktopFromOsName().target,
) {
    val palette = LocalTableTonePalette.current
    val isLinux = platformTarget == PlatformTarget.LINUX
    val isWindows = platformTarget == PlatformTarget.WINDOWS

    val drivers = remember(platformTarget) {
        DesktopDriverBackend.supportedForTarget(platformTarget)
    }

    val inputs = remember(endpoints) { endpoints.filter { it.isInput } }
    val outputs = remember(endpoints) { endpoints.filter { !it.isInput } }

    TableToneCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Rounded.Computer, contentDescription = null, tint = palette.accentBlue)
                Column {
                    Text(
                        text = if (isWindows) "Windows WASAPI / ASIO Audio" else "Linux PipeWire / ALSA Audio",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary,
                    )
                    Text(
                        text = "Desktop real-time driver & device routing",
                        fontSize = 12.sp,
                        color = palette.textSecondary,
                    )
                }
            }
            IconButton(onClick = onRefreshEndpoints) {
                Icon(Icons.Rounded.Refresh, contentDescription = "Refresh Audio Endpoints", tint = palette.accentBlue)
            }
        }

        Text(
            text = "Audio Driver Backend",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = palette.textSecondary,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            for (drv in drivers) {
                FilterChip(
                    selected = config.driverBackend == drv,
                    onClick = { onUpdateConfig(config.copy(driverBackend = drv)) },
                    label = { Text(drv.label, fontSize = 11.sp) },
                )
            }
        }

        EndpointPickerRow(
            title = "Input Microphone",
            selectedId = config.selectedInputId,
            entries = inputs,
            defaultLabel = "System Default Microphone",
            onSelect = { onUpdateConfig(config.copy(selectedInputId = it)) },
        )

        EndpointPickerRow(
            title = "Output Headphones",
            selectedId = config.selectedOutputId,
            entries = outputs,
            defaultLabel = "System Default Headphones",
            onSelect = { onUpdateConfig(config.copy(selectedOutputId = it)) },
        )

        if (isLinux) {
            HorizontalDivider(color = palette.cardBorder)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = "Expose \"TableTalk Denoised Mic\"",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary,
                    )
                    Text(
                        text = "Publishes a zero-latency PipeWire virtual Audio/Source for Zoom, Discord, or OBS.",
                        fontSize = 11.sp,
                        color = palette.textSecondary,
                    )
                }
                Switch(
                    checked = config.linuxVirtualMicEnabled,
                    onCheckedChange = { onUpdateConfig(config.copy(linuxVirtualMicEnabled = it)) },
                )
            }
        }
    }
}

/**
 * Compact 1-tap Input Mic & Output Speaker/Headphone switcher shown directly in
 * Call & Map on Windows and Linux desktops.
 */
@Composable
fun DesktopCallAudioSwitcher(
    config: DesktopAudioConfig,
    endpoints: List<AudioEndpointEntry>,
    onUpdateConfig: (DesktopAudioConfig) -> Unit,
    onRefreshEndpoints: () -> Unit,
) {
    val palette = LocalTableTonePalette.current
    val inputs = remember(endpoints) { endpoints.filter { it.isInput } }
    val outputs = remember(endpoints) { endpoints.filter { !it.isInput } }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompactEndpointButton(
            icon = Icons.Rounded.Mic,
            prefix = "Mic",
            selectedId = config.selectedInputId,
            entries = inputs,
            defaultLabel = "Default Mic",
            onSelect = { onUpdateConfig(config.copy(selectedInputId = it)) },
            modifier = Modifier.weight(1f),
        )
        CompactEndpointButton(
            icon = Icons.Rounded.Headphones,
            prefix = "Out",
            selectedId = config.selectedOutputId,
            entries = outputs,
            defaultLabel = "Default Output",
            onSelect = { onUpdateConfig(config.copy(selectedOutputId = it)) },
            modifier = Modifier.weight(1f),
        )
        IconButton(
            onClick = onRefreshEndpoints,
            modifier = Modifier.size(32.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Refresh,
                contentDescription = "Refresh Audio Devices",
                tint = palette.accentBlue,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun CompactEndpointButton(
    icon: ImageVector,
    prefix: String,
    selectedId: String,
    entries: List<AudioEndpointEntry>,
    defaultLabel: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalTableTonePalette.current
    var expanded by remember { mutableStateOf(false) }
    val selectedName = entries.firstOrNull { it.id == selectedId }?.name ?: defaultLabel

    Box(modifier = modifier) {
        OutlinedButton(
            onClick = { expanded = true },
            shape = RoundedCornerShape(8.dp),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 34.dp),
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(13.dp), tint = palette.accentBlue)
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = "$prefix: $selectedName",
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(defaultLabel, fontSize = 12.sp) },
                onClick = {
                    onSelect("")
                    expanded = false
                },
            )
            for (entry in entries) {
                DropdownMenuItem(
                    text = {
                        Text(
                            text = if (entry.isDefault) "${entry.name} (Default)" else entry.name,
                            fontSize = 12.sp,
                        )
                    },
                    onClick = {
                        onSelect(entry.id)
                        expanded = false
                    },
                )
            }
        }
    }
}

@Composable
private fun EndpointPickerRow(
    title: String,
    selectedId: String,
    entries: List<AudioEndpointEntry>,
    defaultLabel: String,
    onSelect: (String) -> Unit,
) {
    val palette = LocalTableTonePalette.current
    var expanded by remember { mutableStateOf(false) }
    val selectedName = entries.firstOrNull { it.id == selectedId }?.name ?: defaultLabel

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, fontSize = 12.sp, color = palette.textSecondary)
        Spacer(modifier = Modifier.width(8.dp))
        Box {
            OutlinedButton(
                onClick = { expanded = true },
                shape = RoundedCornerShape(10.dp),
            ) {
                Text(selectedName, fontSize = 12.sp, maxLines = 1)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                DropdownMenuItem(
                    text = { Text(defaultLabel, fontSize = 12.sp) },
                    onClick = {
                        onSelect("")
                        expanded = false
                    },
                )
                for (entry in entries) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = if (entry.isDefault) "${entry.name} (Default)" else entry.name,
                                fontSize = 12.sp,
                            )
                        },
                        onClick = {
                            onSelect(entry.id)
                            expanded = false
                        },
                    )
                }
            }
        }
    }
}
