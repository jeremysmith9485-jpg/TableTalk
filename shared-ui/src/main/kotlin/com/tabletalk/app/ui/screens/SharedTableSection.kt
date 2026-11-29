package com.tabletalk.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tabletalk.app.model.DspSettings
import com.tabletalk.app.model.RelayConnectionStatus
import com.tabletalk.app.model.SharedTableUiState
import com.tabletalk.app.model.StreamCodec
import com.tabletalk.app.network.QrCodeGenerator
import com.tabletalk.app.ui.components.SegmentedSelector
import com.tabletalk.app.ui.components.TableToneCard
import com.tabletalk.app.ui.theme.LocalTableTonePalette

private enum class TableModeTab(val label: String) {
    HOST("Host Table Mic"),
    JOIN("Join Table"),
}

/**
 * Shared Table multi-listener audio relay over WebSocket + QR code invite.
 */
@Composable
fun SharedTableSection(
    settings: DspSettings,
    sharedTable: SharedTableUiState,
    isEngineRunning: Boolean,
    onUpdateSettings: (DspSettings) -> Unit,
    onHostTable: () -> Unit,
    onJoinTable: (roomCode: String) -> Unit,
    onLeaveTable: () -> Unit,
    onToggleEngine: () -> Unit,
    onToggleListenerMute: () -> Unit,
    onShareInvite: ((roomCode: String, inviteUrl: String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val palette = LocalTableTonePalette.current
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current

    var selectedTab by rememberSaveable { mutableStateOf(TableModeTab.HOST) }
    var roomCodeInput by rememberSaveable { mutableStateOf("") }
    var showQr by rememberSaveable { mutableStateOf(true) }
    var showServerSettings by rememberSaveable { mutableStateOf(false) }
    var copiedBanner by remember { mutableStateOf(false) }

    TableToneCard(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Shared Table Audio",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary,
                )
                Text(
                    text = "Place your Fire HD 8 or Pixel 8a at the center of the table; others listen on their own headphones.",
                    fontSize = 12.sp,
                    color = palette.textSecondary,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            val statusColor = when (sharedTable.connectionStatus) {
                RelayConnectionStatus.CONNECTED -> palette.emeraldText
                RelayConnectionStatus.ERROR -> palette.rosePrimary
                RelayConnectionStatus.CONNECTING -> palette.accentBlue
                else -> palette.textSecondary
            }
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = palette.surfaceMuted,
                border = BorderStroke(1.dp, palette.cardBorder),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(statusColor),
                    )
                    Text(
                        text = sharedTable.connectionStatus.label,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = statusColor,
                    )
                }
            }
        }

        sharedTable.statusError?.let { statusErr ->
            Surface(
                color = palette.roseBg,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, palette.rosePrimary.copy(alpha = 0.35f)),
            ) {
                Text(
                    text = statusErr,
                    color = palette.rosePrimary,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }

        val activeRoom = sharedTable.room
        if (activeRoom == null) {
            SegmentedSelector(
                options = TableModeTab.entries,
                selected = selectedTab,
                labelProvider = { it.label },
                onSelect = { selectedTab = it },
            )

            OutlinedTextField(
                value = settings.userName,
                onValueChange = { onUpdateSettings(settings.copy(userName = it)) },
                label = { Text("Your Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
            )

            if (selectedTab == TableModeTab.JOIN) {
                OutlinedTextField(
                    value = roomCodeInput,
                    onValueChange = { raw ->
                        val filtered = raw.uppercase().filter { it.isLetterOrDigit() }.take(4)
                        roomCodeInput = filtered
                    },
                    label = { Text("4-Character Table Code") },
                    placeholder = { Text("e.g. A7K2") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Table Stream Codec",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary,
                    )
                    SegmentedSelector(
                        options = listOf(StreamCodec.AUTO_OPTIMAL, StreamCodec.PCM_16BIT),
                        selected = if (settings.streamCodec == StreamCodec.PCM_16BIT) {
                            StreamCodec.PCM_16BIT
                        } else {
                            StreamCodec.AUTO_OPTIMAL
                        },
                        labelProvider = {
                            if (it == StreamCodec.PCM_16BIT) "16-bit PCM" else "ADPCM 4:1 (Fast)"
                        },
                        onSelect = { onUpdateSettings(settings.copy(streamCodec = it)) },
                    )
                }
            }

            Button(
                onClick = {
                    if (selectedTab == TableModeTab.HOST) {
                        onHostTable()
                    } else {
                        onJoinTable(roomCodeInput)
                    }
                },
                enabled = selectedTab == TableModeTab.HOST || roomCodeInput.length == 4,
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.accentBlue,
                    contentColor = Color.White,
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Icon(
                    imageVector = if (selectedTab == TableModeTab.HOST) Icons.Rounded.Radio else Icons.Rounded.Headphones,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (selectedTab == TableModeTab.HOST) {
                        "Create Shared Table"
                    } else {
                        "Connect Headphones to Table"
                    },
                    fontWeight = FontWeight.SemiBold,
                )
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = palette.surfaceMuted,
                border = BorderStroke(1.dp, palette.cardBorder),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showServerSettings = !showServerSettings }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Relay Server URL",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.textSecondary,
                        )
                        Icon(
                            imageVector = if (showServerSettings) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            tint = palette.textSecondary,
                        )
                    }
                    AnimatedVisibility(visible = showServerSettings) {
                        OutlinedTextField(
                            value = settings.serverOrigin,
                            onValueChange = { onUpdateSettings(settings.copy(serverOrigin = it)) },
                            label = { Text("Shared Table Relay Origin") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                            shape = RoundedCornerShape(10.dp),
                        )
                    }
                }
            }
        } else {
            val inviteUrl = "${settings.serverOrigin.trimEnd('/')}/?room=${activeRoom.roomCode}"
            val qrMatrix = remember(inviteUrl) {
                runCatching { QrCodeGenerator.encodeMatrix(inviteUrl) }.getOrNull()
            }

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = palette.surfaceMuted,
                border = BorderStroke(1.dp, palette.cardBorder),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column {
                            Text(
                                text = "Table Room Code",
                                fontSize = 11.sp,
                                color = palette.textSecondary,
                            )
                            Text(
                                text = activeRoom.roomCode,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 26.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 4.sp,
                                color = palette.textPrimary,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(
                                onClick = { showQr = !showQr },
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.heightIn(min = 42.dp),
                            ) {
                                Icon(Icons.Rounded.QrCode2, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(if (showQr) "Hide QR" else "QR", fontSize = 12.sp)
                            }
                            OutlinedButton(
                                onClick = {
                                    clipboard.setText(AnnotatedString(inviteUrl))
                                    copiedBanner = true
                                },
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.heightIn(min = 42.dp),
                            ) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(if (copiedBanner) "Copied" else "Copy", fontSize = 12.sp)
                            }
                        }
                    }

                    if (showQr && qrMatrix != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = Color.White,
                                border = BorderStroke(1.dp, palette.cardBorder),
                            ) {
                                Canvas(
                                    modifier = Modifier
                                        .size(104.dp)
                                        .padding(6.dp),
                                ) {
                                    val count = qrMatrix.size.coerceAtLeast(1)
                                    val cellW = size.width / count
                                    val cellH = size.height / count
                                    for (y in 0 until count) {
                                        for (x in 0 until count) {
                                            if (qrMatrix.get(x, y)) {
                                                drawRect(
                                                    color = Color.Black,
                                                    topLeft = Offset(x * cellW, y * cellH),
                                                    size = Size(cellW + 0.5f, cellH + 0.5f),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = activeRoom.hostName,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp,
                                    color = palette.textPrimary,
                                )
                                Text(
                                    text = "Others around the table can scan with their phone camera to hear this mic on their own headphones.",
                                    fontSize = 11.sp,
                                    color = palette.textSecondary,
                                )
                                OutlinedButton(
                                    onClick = {
                                        if (onShareInvite != null) {
                                            onShareInvite(activeRoom.roomCode, inviteUrl)
                                        } else {
                                            clipboard.setText(
                                                AnnotatedString(
                                                    "Join my TableTalk room (${activeRoom.roomCode}): $inviteUrl",
                                                ),
                                            )
                                            copiedBanner = true
                                        }
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(if (onShareInvite != null) "Share Invite" else "Copy Invite Link", fontSize = 12.sp)
                                }
                            }
                        }
                    }

                    if (sharedTable.isHost) {
                        Button(
                            onClick = onToggleEngine,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isEngineRunning) palette.rosePrimary else palette.accentBlue,
                                contentColor = Color.White,
                            ),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 44.dp),
                        ) {
                            Text(
                                text = if (isEngineRunning) {
                                    "Stop Table Microphone Broadcast"
                                } else {
                                    "Start Table Microphone Broadcast"
                                },
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (activeRoom.streamingActive) {
                                    "● Host mic is streaming live"
                                } else {
                                    "○ Waiting for host to start mic"
                                },
                                fontSize = 12.sp,
                                color = if (activeRoom.streamingActive) palette.emeraldText else palette.textSecondary,
                                modifier = Modifier.weight(1f),
                            )
                            Button(
                                onClick = {
                                    if (!isEngineRunning) onToggleEngine() else onToggleListenerMute()
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = palette.textPrimary,
                                    contentColor = Color.White,
                                ),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Icon(
                                    imageVector = if (sharedTable.isListenerMuted) {
                                        Icons.AutoMirrored.Rounded.VolumeOff
                                    } else {
                                        Icons.AutoMirrored.Rounded.VolumeUp
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = when {
                                        !isEngineRunning -> "Tap to Hear Audio"
                                        sharedTable.isListenerMuted -> "Unmute My Feed"
                                        else -> "Mute My Feed"
                                    },
                                    fontSize = 12.sp,
                                )
                            }
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Groups,
                            contentDescription = null,
                            tint = palette.textSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "Connected at Table (${activeRoom.participants.size})",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary,
                        )
                    }
                    Text(
                        text = "${activeRoom.processingMode.label} · ${activeRoom.streamCodec.shortLabel}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = palette.textSecondary,
                    )
                }

                for (p in activeRoom.participants) {
                    HorizontalDivider(color = palette.cardBorder)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${p.name} (${p.role})",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.textPrimary,
                            )
                            Text(
                                text = p.headphoneLabel,
                                fontSize = 11.sp,
                                color = palette.textSecondary,
                            )
                        }
                        Text(
                            text = when {
                                p.isMuted -> "Muted"
                                p.rttMs != null -> "${p.rttMs} ms"
                                else -> "Live"
                            },
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = if (p.isMuted) palette.rosePrimary else palette.emeraldText,
                        )
                    }
                }
            }

            OutlinedButton(
                onClick = onLeaveTable,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp),
            ) {
                Text("Leave Shared Table", color = palette.rosePrimary, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
