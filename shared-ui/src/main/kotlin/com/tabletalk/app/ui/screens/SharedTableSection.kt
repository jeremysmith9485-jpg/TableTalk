package com.tabletalk.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.TextButton
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tabletalk.app.model.DspSettings
import com.tabletalk.app.model.GridCell
import com.tabletalk.app.model.GridSpec
import com.tabletalk.app.model.MapBackgroundMode
import com.tabletalk.app.model.MapCanvasState
import com.tabletalk.app.model.PeerConnectionState
import com.tabletalk.app.model.PeerRole
import com.tabletalk.app.model.PlatformCapabilities
import com.tabletalk.app.model.RelayConnectionStatus
import com.tabletalk.app.model.SharedTableUiState
import com.tabletalk.app.model.StreamCodec
import com.tabletalk.app.model.VoipAecMode
import com.tabletalk.app.model.VoipMeshUiState
import com.tabletalk.app.network.QrCodeGenerator
import com.tabletalk.app.network.VideoFrameSnapshot
import com.tabletalk.app.ui.components.CallVideoStrip
import com.tabletalk.app.ui.components.MapCamCalibrationOverlay
import com.tabletalk.app.ui.components.MapCanvasActions
import com.tabletalk.app.ui.components.QuickMapSetupSheet
import com.tabletalk.app.ui.components.SegmentedSelector
import com.tabletalk.app.ui.components.TableToneCard
import com.tabletalk.app.ui.components.UnifiedMapCanvas
import com.tabletalk.app.ui.theme.LocalTableTonePalette
import com.tabletalk.app.vision.CameraDeviceOption
import com.tabletalk.app.vision.MapCamCalibrationConfig
import com.tabletalk.app.vision.MapCamFrameResolver
import kotlin.math.roundToInt

private enum class TableModeTab(val label: String) {
    HOST("Create Room"),
    JOIN("Join Room"),
}

/**
 * Room Host / Join, QR invite, Dedicated Map-Cam tripod entry, and Relay URL configuration.
 * Hosted inside the Setup workspace.
 */
@Composable
fun RoomSetupSection(
    settings: DspSettings,
    sharedTable: SharedTableUiState,
    isEngineRunning: Boolean,
    onUpdateSettings: (DspSettings) -> Unit,
    onHostTable: () -> Unit,
    onJoinTable: (roomCode: String) -> Unit,
    onLeaveTable: () -> Unit,
    onToggleEngine: () -> Unit,
    onToggleListenerMute: () -> Unit,
    onJoinAsDedicatedMapCam: (String) -> Unit = {},
    onShareInvite: ((roomCode: String, inviteUrl: String) -> Unit)? = null,
    onOpenCallAndMap: (() -> Unit)? = null,
    platformCapabilities: PlatformCapabilities = PlatformCapabilities.ANDROID,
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
                    text = "Shared Table Room & Relay",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary,
                )
                Text(
                    text = "Room connection, audio relay codec, and server URL.",
                    fontSize = 12.sp,
                    color = palette.textSecondary,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            ConnectionStatusPill(sharedTable.connectionStatus)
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
                        roomCodeInput = raw.uppercase().filter { it.isLetterOrDigit() }.take(4)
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
                        options = StreamCodec.supportedRelayCodecs,
                        selected = if (settings.streamCodec == StreamCodec.PCM_16BIT) {
                            StreamCodec.PCM_16BIT
                        } else {
                            StreamCodec.AUTO_OPTIMAL
                        },
                        labelProvider = { StreamCodec.relayPickerLabel(it) },
                        onSelect = { onUpdateSettings(settings.copy(streamCodec = it)) },
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Join voice call muted",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.textSecondary,
                )
                Switch(
                    checked = settings.joinMutedByDefault,
                    onCheckedChange = { onUpdateSettings(settings.copy(joinMutedByDefault = it)) },
                )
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
                        "Create Room & Join Call"
                    } else {
                        "Join Room & Call"
                    },
                    fontWeight = FontWeight.SemiBold,
                )
            }

            if (selectedTab == TableModeTab.JOIN) {
                OutlinedButton(
                    onClick = { onJoinAsDedicatedMapCam(roomCodeInput) },
                    enabled = roomCodeInput.length == 4,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Videocam,
                        contentDescription = null,
                        modifier = Modifier.size(17.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Join as Dedicated Map Cam",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Text(
                    text = platformCapabilities.dedicatedMapCamSubtitle,
                    fontSize = 11.sp,
                    color = palette.textSecondary,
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
                                    text = "Scan to join this room's low-lag table audio, voice call, and live battlemap.",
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

                    if (onOpenCallAndMap != null) {
                        OutlinedButton(
                            onClick = onOpenCallAndMap,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Rounded.Call, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Open Call & Map Workspace", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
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
    }
}

/**
 * Left pane of Call & Map workspace: room summary badge, WebRTC Opus Voice Call controls,
 * Adaptive Face Cams strip, Dedicated Map-Cam mode bar, and Per-Peer Volume Mixer.
 */
@Composable
fun CallControlsPane(
    settings: DspSettings,
    sharedTable: SharedTableUiState,
    voipState: VoipMeshUiState,
    voipAecActive: Boolean,
    aecErleDb: Float,
    headphonesConnected: Boolean,
    videoFrames: Map<String, VideoFrameSnapshot>,
    mapCamConfig: MapCamCalibrationConfig,
    platformCapabilities: PlatformCapabilities = PlatformCapabilities.ANDROID,
    onUpdateSettings: (DspSettings) -> Unit,
    onUpdateMapCamConfig: (MapCamCalibrationConfig) -> Unit,
    onJoinVoiceCall: () -> Unit,
    onLeaveVoiceCall: () -> Unit,
    onToggleLocalMicMute: () -> Unit,
    onToggleAudioOnlySaver: (Boolean) -> Unit,
    onSetPeerVolume: (String, Float) -> Unit,
    onTogglePeerLocalMute: (String) -> Unit,
    onToggleMapCamRole: () -> Unit,
    onToggleLocalCamera: () -> Unit,
    onHostTable: () -> Unit,
    onJoinTable: (String) -> Unit = {},
    onLeaveTable: () -> Unit = {},
    onJoinAsDedicatedMapCam: (String) -> Unit = {},
    onShareInvite: ((roomCode: String, inviteUrl: String) -> Unit)? = null,
    onOpenSetup: () -> Unit,
    onOpenQuickMap: () -> Unit,
    onLaunchMapCamera: () -> Unit = {},
    frameToImageBitmap: (VideoFrameSnapshot) -> ImageBitmap?,
    inputDb: Float = -85f,
    isAudioRunning: Boolean = false,
    pushToTalkPressed: Boolean = false,
    onSetPushToTalkEnabled: (Boolean) -> Unit = {},
    onSetPushToTalkPressed: (Boolean) -> Unit = {},
    callQuickAudioSwitcher: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val palette = LocalTableTonePalette.current
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    val activeRoom = sharedTable.room
    var selectedRoomTab by rememberSaveable { mutableStateOf(TableModeTab.HOST) }
    var roomCodeInput by rememberSaveable { mutableStateOf("") }
    var showInlineQr by rememberSaveable { mutableStateOf(false) }
    var copiedInvite by remember { mutableStateOf(false) }
    var callSettingsExpanded by rememberSaveable { mutableStateOf(false) }

    TableToneCard(modifier = modifier) {
        if (activeRoom == null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Table Room & Voice Call",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary,
                    )
                    Text(
                        text = "Create a room or enter a 4-character code to join voice & shared map.",
                        fontSize = 12.sp,
                        color = palette.textSecondary,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                ConnectionStatusPill(sharedTable.connectionStatus)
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

            SegmentedSelector(
                options = TableModeTab.entries,
                selected = selectedRoomTab,
                labelProvider = { it.label },
                onSelect = { selectedRoomTab = it },
            )

            OutlinedTextField(
                value = settings.userName,
                onValueChange = { onUpdateSettings(settings.copy(userName = it)) },
                label = { Text("Your Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
            )

            if (selectedRoomTab == TableModeTab.JOIN) {
                OutlinedTextField(
                    value = roomCodeInput,
                    onValueChange = { raw ->
                        roomCodeInput = raw.uppercase().filter { it.isLetterOrDigit() }.take(4)
                    },
                    label = { Text("4-Character Room Code") },
                    placeholder = { Text("e.g. A7K2") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Join voice call muted",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.textSecondary,
                )
                Switch(
                    checked = settings.joinMutedByDefault,
                    onCheckedChange = { onUpdateSettings(settings.copy(joinMutedByDefault = it)) },
                )
            }

            Button(
                onClick = {
                    if (selectedRoomTab == TableModeTab.HOST) {
                        onHostTable()
                    } else {
                        onJoinTable(roomCodeInput)
                    }
                },
                enabled = selectedRoomTab == TableModeTab.HOST || roomCodeInput.length == 4,
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.accentBlue,
                    contentColor = Color.White,
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 46.dp),
            ) {
                Icon(
                    imageVector = if (selectedRoomTab == TableModeTab.HOST) Icons.Rounded.Radio else Icons.Rounded.Headphones,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (selectedRoomTab == TableModeTab.HOST) "Create Room & Join Call" else "Join Room & Call",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            if (selectedRoomTab == TableModeTab.JOIN) {
                OutlinedButton(
                    onClick = { onJoinAsDedicatedMapCam(roomCodeInput) },
                    enabled = roomCodeInput.length == 4,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 40.dp),
                ) {
                    Icon(Icons.Rounded.Videocam, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Join as Dedicated Tripod Cam", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            TextButton(
                onClick = onOpenSetup,
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                modifier = Modifier.align(Alignment.End),
            ) {
                Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Relay Server & Audio Settings → Setup", fontSize = 11.sp)
            }
        } else {
            val inviteUrl = "${settings.serverOrigin.trimEnd('/')}/?room=${activeRoom.roomCode}"
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Room ${activeRoom.roomCode}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary,
                    )
                    Text(
                        text = if (sharedTable.isHost) "Host / GM" else "Guest · Host: ${activeRoom.hostName}",
                        fontSize = 11.sp,
                        color = palette.textSecondary,
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    sharedTable.rttMs?.let { rtt ->
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = palette.accentBlueTint,
                        ) {
                            Text(
                                text = "$rtt ms",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.accentBlue,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(inviteUrl))
                            copiedInvite = true
                        },
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy invite link", modifier = Modifier.size(13.dp))
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(if (copiedInvite) "Copied" else "Copy", fontSize = 10.sp)
                    }
                    OutlinedButton(
                        onClick = { showInlineQr = !showInlineQr },
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Icon(Icons.Rounded.QrCode2, contentDescription = "Show QR code", modifier = Modifier.size(13.dp))
                        Spacer(modifier = Modifier.width(3.dp))
                        Text("QR", fontSize = 10.sp)
                    }
                    TextButton(
                        onClick = onLeaveTable,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                    ) {
                        Text("Leave", fontSize = 11.sp, color = palette.rosePrimary, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            AnimatedVisibility(visible = showInlineQr) {
                val qrMatrix = remember(inviteUrl) {
                    runCatching { QrCodeGenerator.encodeMatrix(inviteUrl) }.getOrNull()
                }
                if (qrMatrix != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = palette.surfaceMuted,
                        border = BorderStroke(1.dp, palette.cardBorder),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Color.White,
                                border = BorderStroke(1.dp, palette.cardBorder),
                            ) {
                                Canvas(
                                    modifier = Modifier
                                        .size(90.dp)
                                        .padding(5.dp),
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
                                    text = "Scan to join Room ${activeRoom.roomCode}",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.textPrimary,
                                )
                                Text(
                                    text = "Shares low-lag voice call and the room's Map Cam feed.",
                                    fontSize = 11.sp,
                                    color = palette.textSecondary,
                                )
                                OutlinedButton(
                                    onClick = {
                                        if (onShareInvite != null) {
                                            onShareInvite(activeRoom.roomCode, inviteUrl)
                                        } else {
                                            clipboard.setText(
                                                AnnotatedString("Join my TableTalk room (${activeRoom.roomCode}): $inviteUrl"),
                                            )
                                            copiedInvite = true
                                        }
                                    },
                                    shape = RoundedCornerShape(8.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                ) {
                                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(13.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(if (onShareInvite != null) "Share Invite" else "Copy Invite Link", fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = palette.surfaceMuted,
                border = BorderStroke(
                    width = 1.dp,
                    color = if (voipState.inVoiceCall) palette.emeraldText.copy(alpha = 0.45f) else palette.cardBorder,
                ),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Voice Call",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = palette.textPrimary,
                            )
                            val aecBadgeText = if (voipAecActive) {
                                "Speaker AEC · ERLE ${"%.1f".format(aecErleDb)} dB"
                            } else if (headphonesConnected) {
                                "Headphones · Clear Voice Audio"
                            } else {
                                "Speaker Mode · Echo Suppression Ready"
                            }
                            Text(
                                text = aecBadgeText,
                                fontSize = 11.sp,
                                color = if (voipAecActive) palette.emeraldText else palette.textSecondary,
                            )
                        }
                        val statusLabel = when {
                            voipState.localRole == PeerRole.MAP_CAM -> "Map Cam (Muted)"
                            voipState.inVoiceCall -> "In Call · ${voipState.peers.size + 1}/${activeRoom.maxVoipPeers}"
                            else -> "Standby"
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (voipState.inVoiceCall) palette.accentBlueTint else palette.cardBg,
                            border = BorderStroke(1.dp, palette.cardBorder),
                        ) {
                            Text(
                                text = statusLabel,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (voipState.inVoiceCall) palette.accentBlue else palette.textSecondary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = {
                                if (voipState.inVoiceCall) onLeaveVoiceCall() else onJoinVoiceCall()
                            },
                            enabled = voipState.localRole != PeerRole.MAP_CAM,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (voipState.inVoiceCall) palette.rosePrimary else palette.accentBlue,
                                contentColor = Color.White,
                            ),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 42.dp),
                        ) {
                            Icon(
                                imageVector = if (voipState.inVoiceCall) Icons.Rounded.CallEnd else Icons.Rounded.Call,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (voipState.inVoiceCall) "Leave Call" else "Join Call",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        if (voipState.inVoiceCall && voipState.localRole != PeerRole.MAP_CAM) {
                            if (settings.pushToTalkEnabled) {
                                val holdLabel = when {
                                    pushToTalkPressed -> "Talking…"
                                    platformCapabilities.shortcutModifierLabel != null -> "Hold to Talk (V)"
                                    else -> "Hold to Talk"
                                }
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (pushToTalkPressed) palette.emeraldBg else palette.cardBg,
                                    border = BorderStroke(
                                        1.dp,
                                        if (pushToTalkPressed) palette.emeraldText else palette.cardBorder,
                                    ),
                                    modifier = Modifier
                                        .heightIn(min = 42.dp)
                                        .pointerInput(settings.pushToTalkEnabled, voipState.inVoiceCall) {
                                            detectTapGestures(
                                                onPress = {
                                                    onSetPushToTalkPressed(true)
                                                    try {
                                                        tryAwaitRelease()
                                                    } finally {
                                                        onSetPushToTalkPressed(false)
                                                    }
                                                },
                                            )
                                        },
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Icon(
                                            imageVector = if (pushToTalkPressed) Icons.Rounded.Mic else Icons.Rounded.MicOff,
                                            contentDescription = holdLabel,
                                            tint = if (pushToTalkPressed) palette.emeraldText else palette.textSecondary,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Text(
                                            text = holdLabel,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (pushToTalkPressed) palette.emeraldText else palette.textPrimary,
                                        )
                                        MiniMicLevelBars(
                                            inputDb = inputDb,
                                            isMuted = voipState.localMicMuted,
                                            isActive = isAudioRunning,
                                        )
                                    }
                                }
                            } else {
                                OutlinedButton(
                                    onClick = onToggleLocalMicMute,
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier.heightIn(min = 42.dp),
                                ) {
                                    Icon(
                                        imageVector = if (voipState.localMicMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                                        contentDescription = if (voipState.localMicMuted) "Unmute mic" else "Mute mic",
                                        tint = if (voipState.localMicMuted) palette.rosePrimary else palette.emeraldText,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = if (voipState.localMicMuted) "Unmute" else "Mute",
                                        fontSize = 11.sp,
                                    )
                                    Spacer(modifier = Modifier.width(5.dp))
                                    MiniMicLevelBars(
                                        inputDb = inputDb,
                                        isMuted = voipState.localMicMuted,
                                        isActive = isAudioRunning,
                                    )
                                }
                            }
                            OutlinedButton(
                                onClick = onToggleLocalCamera,
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.heightIn(min = 42.dp),
                            ) {
                                Icon(
                                    imageVector = if (voipState.localCameraEnabled) Icons.Rounded.Videocam else Icons.Rounded.VideocamOff,
                                    contentDescription = "Toggle face cam",
                                    tint = if (voipState.localCameraEnabled) palette.emeraldText else palette.textSecondary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }

                    if (voipState.inVoiceCall && voipState.localRole != PeerRole.MAP_CAM) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FilterChip(
                                selected = !settings.pushToTalkEnabled,
                                onClick = { onSetPushToTalkEnabled(false) },
                                label = { Text("Open Mic", fontSize = 11.sp) },
                            )
                            FilterChip(
                                selected = settings.pushToTalkEnabled,
                                onClick = { onSetPushToTalkEnabled(true) },
                                label = { Text("Push-to-Talk", fontSize = 11.sp) },
                            )
                        }
                    }

                    if (callQuickAudioSwitcher != null) {
                        callQuickAudioSwitcher()
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { callSettingsExpanded = !callSettingsExpanded }
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Tune,
                                contentDescription = null,
                                tint = palette.textSecondary,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = "Call Settings",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.textSecondary,
                            )
                        }
                        Icon(
                            imageVector = if (callSettingsExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            tint = palette.textSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                    }

                    AnimatedVisibility(visible = callSettingsExpanded) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = "Echo Cancellation",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.textSecondary,
                                )
                                SegmentedSelector(
                                    options = VoipAecMode.entries,
                                    selected = settings.voipAecMode,
                                    labelProvider = { mode ->
                                        when (mode) {
                                            VoipAecMode.AUTO_BY_ROUTE -> "Auto"
                                            VoipAecMode.FORCE_ON -> "Force AEC"
                                            VoipAecMode.FORCE_OFF -> "Bypass"
                                        }
                                    },
                                    onSelect = { mode -> onUpdateSettings(settings.copy(voipAecMode = mode)) },
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(
                                        text = "Push-to-Talk Mode",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = palette.textPrimary,
                                    )
                                    Text(
                                        text = if (platformCapabilities.shortcutModifierLabel != null) {
                                            "Mutes until Hold to Talk or V is held"
                                        } else {
                                            "Mutes until Hold to Talk is pressed"
                                        },
                                        fontSize = 10.sp,
                                        color = palette.textSecondary,
                                    )
                                }
                                Switch(
                                    checked = settings.pushToTalkEnabled,
                                    onCheckedChange = onSetPushToTalkEnabled,
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(
                                        text = "Hear Room Mic (Local Monitor)",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = palette.textPrimary,
                                    )
                                    Text(
                                        text = "Mix local room voices into headphones during voice calls",
                                        fontSize = 10.sp,
                                        color = palette.textSecondary,
                                    )
                                }
                                Switch(
                                    checked = settings.voipLocalMonitorEnabled,
                                    onCheckedChange = {
                                        onUpdateSettings(settings.copy(voipLocalMonitorEnabled = it))
                                    },
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Audio-Only Saver",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = palette.textPrimary,
                                )
                                Switch(
                                    checked = voipState.audioOnlySaver,
                                    onCheckedChange = onToggleAudioOnlySaver,
                                )
                            }

                            if (!sharedTable.isHost) {
                                OutlinedButton(
                                    onClick = onToggleMapCamRole,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 38.dp),
                                ) {
                                    Icon(Icons.Rounded.Videocam, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = if (voipState.localRole == PeerRole.MAP_CAM) {
                                            "Switch to Player"
                                        } else {
                                            "Switch to Dedicated Map Cam"
                                        },
                                        fontSize = 11.sp,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (voipState.inVoiceCall) {
                CallVideoStrip(
                    userName = settings.userName,
                    voipState = voipState,
                    videoFrames = videoFrames,
                    frameToImageBitmap = frameToImageBitmap,
                    onToggleLocalCamera = onToggleLocalCamera,
                    onToggleAudioOnlySaver = onToggleAudioOnlySaver,
                )
            }

            if (voipState.localRole == PeerRole.MAP_CAM) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (platformCapabilities.supportsMapCamScreenDim) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Dim", fontSize = 11.sp, color = palette.textSecondary)
                                Spacer(modifier = Modifier.width(4.dp))
                                Switch(
                                    checked = mapCamConfig.dimScreenWhenDedicated,
                                    onCheckedChange = { onUpdateMapCamConfig(mapCamConfig.copy(dimScreenWhenDedicated = it)) },
                                )
                            }
                        }
                        if (platformCapabilities.supportsMapCamLandscapeLock) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Landscape", fontSize = 11.sp, color = palette.textSecondary)
                                Spacer(modifier = Modifier.width(4.dp))
                                Switch(
                                    checked = mapCamConfig.lockLandscape,
                                    onCheckedChange = { onUpdateMapCamConfig(mapCamConfig.copy(lockLandscape = it)) },
                                )
                            }
                        }
                    }

                    OutlinedButton(
                        onClick = onToggleMapCamRole,
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text("Exit Map Cam", fontSize = 11.sp, color = palette.rosePrimary)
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
                    val peerState = voipState.peers[p.id]
                    val isSpeaking = peerState?.isSpeaking == true
                    val isActiveSpeaker = voipState.activeSpeakerPeerId == p.id
                    HorizontalDivider(color = palette.cardBorder)
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (isActiveSpeaker) palette.accentBlueTint.copy(alpha = 0.35f) else Color.Transparent,
                        border = if (isSpeaking) BorderStroke(1.dp, palette.emeraldText) else null,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 6.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(9.dp)
                                            .clip(CircleShape)
                                            .background(
                                                when {
                                                    isSpeaking -> palette.emeraldText
                                                    peerState?.connectionState == PeerConnectionState.CONNECTED -> palette.accentBlue
                                                    else -> palette.textSecondary.copy(alpha = 0.45f)
                                                },
                                            ),
                                    )
                                    Column {
                                        Text(
                                            text = "${p.name} · ${p.peerRole.label}",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = palette.textPrimary,
                                        )
                                        val connSuffix = peerState?.connectionState?.let { " · ${it.name.lowercase()}" } ?: ""
                                        Text(
                                            text = "${p.headphoneLabel}$connSuffix",
                                            fontSize = 11.sp,
                                            color = palette.textSecondary,
                                        )
                                    }
                                }
                                Text(
                                    text = when {
                                        p.audioMuted || peerState?.localMuted == true -> "Muted"
                                        isSpeaking -> "Speaking"
                                        p.rttMs != null -> "${p.rttMs} ms"
                                        else -> "Live"
                                    },
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    color = if (p.audioMuted || peerState?.localMuted == true) palette.rosePrimary else palette.emeraldText,
                                )
                            }

                            if (peerState != null && peerState.role != PeerRole.MAP_CAM) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    IconButton(
                                        onClick = { onTogglePeerLocalMute(p.id) },
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        Icon(
                                            imageVector = if (peerState.localMuted) {
                                                Icons.AutoMirrored.Rounded.VolumeOff
                                            } else {
                                                Icons.AutoMirrored.Rounded.VolumeUp
                                            },
                                            contentDescription = "Mute peer",
                                            tint = if (peerState.localMuted) palette.rosePrimary else palette.textSecondary,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    Slider(
                                        value = peerState.volumeGain,
                                        onValueChange = { gain -> onSetPeerVolume(p.id, gain) },
                                        valueRange = 0f..2f,
                                        enabled = !peerState.localMuted,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = "${(peerState.volumeGain * 100f).roundToInt()}%",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        color = palette.textSecondary,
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

/**
 * Right pane of Call & Map workspace: Unified Battlemap Canvas (Camera Feed or Square/Hex Grid),
 * Quick Map setup sheet, whiteboard toolkit, laser pointers, and overhead Map-Cam keystone editor.
 */
@Composable
fun BattlemapWorkspacePane(
    sharedTable: SharedTableUiState,
    voipState: VoipMeshUiState,
    videoFrames: Map<String, VideoFrameSnapshot>,
    availableCameras: List<CameraDeviceOption>,
    localMapCamActive: Boolean = false,
    mapCamError: String? = null,
    mapCamConfig: MapCamCalibrationConfig,
    mapCamPresets: Map<String, MapCamCalibrationConfig>,
    calibratingMapCam: Boolean,
    mapCanvasState: MapCanvasState,
    showQuickMapSetup: Boolean,
    spaceHoldToPoint: Boolean = false,
    expandedCanvas: Boolean = false,
    onSetCalibratingMapCam: (Boolean) -> Unit,
    onToggleMapCamSharing: () -> Unit,
    onUpdateMapCamConfig: (MapCamCalibrationConfig) -> Unit,
    onSaveMapCamPreset: () -> Unit,
    onSelectMapCamera: (String) -> Unit,
    onRefreshMapCameras: () -> Unit = {},
    onSetShowQuickMapSetup: (Boolean) -> Unit,
    onApplyQuickMap: (GridSpec) -> Unit,
    onSelectMapBackgroundMode: (MapBackgroundMode) -> Unit,
    onSelectMapCell: (GridCell?) -> Unit,
    mapCanvasActions: MapCanvasActions,
    frameToImageBitmap: (VideoFrameSnapshot) -> ImageBitmap?,
    onOpenSetup: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val palette = LocalTableTonePalette.current
    val activeRoom = sharedTable.room
    val inRoom = activeRoom != null
    val mapCamRunning = localMapCamActive ||
        voipState.mapCamStreaming ||
        voipState.localRole == PeerRole.MAP_CAM
    val resolvedMap = MapCamFrameResolver.resolve(
        inRoom = inRoom,
        localPeerId = sharedTable.myClientId,
        room = activeRoom,
        voipState = voipState,
        localMapCamActive = localMapCamActive,
        videoFrames = videoFrames,
    )
    val showMapSection = resolvedMap.activeFrame != null ||
        resolvedMap.isLocalBroadcaster ||
        resolvedMap.isViewingRemoteBroadcaster ||
        calibratingMapCam
    var cameraPickerExpanded by rememberSaveable { mutableStateOf(false) }

    TableToneCard(modifier = modifier) {
        if (inRoom && (resolvedMap.isViewingRemoteBroadcaster || resolvedMap.isLocalBroadcaster)) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (resolvedMap.isViewingRemoteBroadcaster) palette.emeraldBg else palette.accentBlueTint,
                border = BorderStroke(
                    1.dp,
                    if (resolvedMap.isViewingRemoteBroadcaster) {
                        palette.emeraldText.copy(alpha = 0.45f)
                    } else {
                        palette.accentBlue.copy(alpha = 0.45f)
                    },
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(
                                    if (resolvedMap.isViewingRemoteBroadcaster) palette.emeraldText else palette.accentBlue,
                                ),
                        )
                        Text(
                            text = if (resolvedMap.isViewingRemoteBroadcaster) {
                                "Shared Map Cam · ${resolvedMap.broadcasterName}"
                            } else {
                                "Sharing Your Map Cam"
                            },
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (resolvedMap.isViewingRemoteBroadcaster) palette.emeraldText else palette.accentBlue,
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (resolvedMap.isViewingRemoteBroadcaster && voipState.localRole != PeerRole.MAP_CAM) {
                            OutlinedButton(
                                onClick = onToggleMapCamSharing,
                                shape = RoundedCornerShape(8.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text("Take Over Cam", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                        } else if (resolvedMap.isLocalBroadcaster && voipState.localRole != PeerRole.MAP_CAM) {
                            OutlinedButton(
                                onClick = { onSetCalibratingMapCam(!calibratingMapCam) },
                                shape = RoundedCornerShape(8.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            ) {
                                Icon(Icons.Rounded.Crop, contentDescription = null, modifier = Modifier.size(13.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(if (calibratingMapCam) "Done Crop" else "Keystone", fontSize = 11.sp)
                            }
                            Button(
                                onClick = onToggleMapCamSharing,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = palette.rosePrimary,
                                    contentColor = Color.White,
                                ),
                                shape = RoundedCornerShape(8.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text("Stop", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }

        if (showQuickMapSetup) {
            QuickMapSetupSheet(
                initialSpec = mapCanvasState.gridSpec,
                onLaunchQuickMap = onApplyQuickMap,
                onCancel = { onSetShowQuickMapSetup(false) },
            )
        }

        if (showMapSection || mapCanvasState.quickMapInitialized) {
            val activeMapSnap = resolvedMap.activeFrame
            val cameraBitmap = remember(activeMapSnap) { activeMapSnap?.let(frameToImageBitmap) }
            UnifiedMapCanvas(
                canvasState = mapCanvasState,
                cameraBitmap = cameraBitmap,
                calibratingKeystone = calibratingMapCam && !resolvedMap.isViewingRemoteBroadcaster,
                showKeystoneButton = resolvedMap.isLocalBroadcaster || (!inRoom && mapCamRunning),
                inRoom = inRoom,
                localPeerId = if (inRoom) sharedTable.myClientId else "local",
                localRole = if (inRoom) voipState.localRole else PeerRole.GM,
                allowPlayersToDraw = if (inRoom) voipState.permissions.allowPlayersToDraw else true,
                spaceHoldToPoint = spaceHoldToPoint,
                expandedCanvas = expandedCanvas,
                mapCamRunning = resolvedMap.isLocalBroadcaster || (!inRoom && mapCamRunning),
                mapCamError = if (resolvedMap.isViewingRemoteBroadcaster) null else mapCamError,
                isViewingRemoteMapCam = resolvedMap.isViewingRemoteBroadcaster,
                remoteBroadcasterName = resolvedMap.broadcasterName,
                onLaunchMapCamera = onToggleMapCamSharing,
                onRefreshCameras = onRefreshMapCameras,
                actions = mapCanvasActions.copy(
                    onSelectBackgroundMode = onSelectMapBackgroundMode,
                    onOpenGridSetup = { onSetShowQuickMapSetup(!showQuickMapSetup) },
                    onToggleKeystone = { onSetCalibratingMapCam(!calibratingMapCam) },
                    onSelectCell = onSelectMapCell,
                ),
            )
        } else if (!showQuickMapSetup) {
            Text(
                text = "Shared Battlemap & Map Cam",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary,
            )
            Text(
                text = "Share an overhead camera feed that everyone in your room sees together, or draw on a Grid Map.",
                fontSize = 12.sp,
                color = palette.textSecondary,
            )
        }

        val showPrimaryLaunchRow = voipState.localRole != PeerRole.MAP_CAM &&
            !resolvedMap.isLocalBroadcaster &&
            !resolvedMap.isViewingRemoteBroadcaster
        if (showPrimaryLaunchRow) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onToggleMapCamSharing,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (mapCamRunning) palette.rosePrimary else palette.accentBlue,
                        contentColor = Color.White,
                    ),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1.1f),
                ) {
                    Icon(
                        imageVector = if (mapCamRunning) Icons.Rounded.VideocamOff else Icons.Rounded.Videocam,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = when {
                            mapCamRunning -> "Stop Map Camera"
                            inRoom -> "Share Map Cam"
                            else -> "Open Map Camera"
                        },
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                if (!showMapSection && !mapCanvasState.quickMapInitialized) {
                    OutlinedButton(
                        onClick = { onSetShowQuickMapSetup(!showQuickMapSetup) },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.GridOn, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(5.dp))
                        Text("Create Grid Map", fontSize = 12.sp)
                    }
                }
            }
        }

        val showCameraPickerCard = !resolvedMap.isViewingRemoteBroadcaster &&
            (resolvedMap.isLocalBroadcaster || calibratingMapCam || (!inRoom && mapCamRunning) || mapCamError != null || cameraPickerExpanded)
        if (!resolvedMap.isViewingRemoteBroadcaster && !resolvedMap.isLocalBroadcaster && !calibratingMapCam && !(!inRoom && mapCamRunning) && mapCamError == null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { cameraPickerExpanded = !cameraPickerExpanded }
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Cameraswitch,
                        contentDescription = null,
                        tint = palette.textSecondary,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "Camera Source (${availableCameras.size})",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.textSecondary,
                    )
                }
                Icon(
                    imageVector = if (cameraPickerExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = palette.textSecondary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }

        AnimatedVisibility(visible = showCameraPickerCard) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = palette.surfaceMuted,
                border = BorderStroke(1.dp, palette.cardBorder),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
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
                                imageVector = Icons.Rounded.Cameraswitch,
                                contentDescription = null,
                                tint = palette.textSecondary,
                                modifier = Modifier.size(15.dp),
                            )
                            Text(
                                text = "Map Cameras (${availableCameras.size})",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.textPrimary,
                            )
                        }
                        OutlinedButton(
                            onClick = onRefreshMapCameras,
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(13.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Refresh", fontSize = 10.sp)
                        }
                    }

                    if (availableCameras.isEmpty()) {
                        Text(
                            text = "No cameras detected — connect a webcam and tap Refresh.",
                            fontSize = 11.sp,
                            color = palette.textSecondary,
                        )
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            for (cam in availableCameras) {
                                FilterChip(
                                    selected = cam.id == mapCamConfig.cameraId,
                                    onClick = { onSelectMapCamera(cam.id) },
                                    label = {
                                        val virtualSuffix = if (cam.isVirtual) " · Virtual" else ""
                                        val presetSuffix = if (mapCamPresets.containsKey(cam.id)) " ★" else ""
                                        Text(
                                            text = "${cam.label}$virtualSuffix$presetSuffix",
                                            fontSize = 11.sp,
                                        )
                                    },
                                )
                            }
                        }
                    }

                    if (!mapCamError.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = palette.roseBg,
                            border = BorderStroke(1.dp, palette.rosePrimary.copy(alpha = 0.35f)),
                        ) {
                            Text(
                                text = mapCamError,
                                fontSize = 11.sp,
                                color = palette.rosePrimary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }
        }

        if (calibratingMapCam && !resolvedMap.isViewingRemoteBroadcaster) {
            MapCamCalibrationOverlay(
                config = mapCamConfig,
                availableCameras = availableCameras,
                savedPresetKeys = mapCamPresets.keys,
                rawSnapshot = videoFrames["map_raw"],
                deskewedSnapshot = videoFrames["map_local"],
                frameToImageBitmap = frameToImageBitmap,
                onUpdateConfig = onUpdateMapCamConfig,
                onSelectCamera = onSelectMapCamera,
                onSavePreset = onSaveMapCamPreset,
                onDone = { onSetCalibratingMapCam(false) },
                onRefreshCameras = onRefreshMapCameras,
            )
        }
    }
}

/**
 * Combined Shared Table compatibility wrapper composing [RoomSetupSection], [CallControlsPane],
 * and [BattlemapWorkspacePane].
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
    voipState: VoipMeshUiState = VoipMeshUiState(),
    voipAecActive: Boolean = false,
    aecErleDb: Float = 0f,
    headphonesConnected: Boolean = false,
    onJoinVoiceCall: () -> Unit = {},
    onLeaveVoiceCall: () -> Unit = {},
    onToggleLocalMicMute: () -> Unit = {},
    onToggleAudioOnlySaver: (Boolean) -> Unit = {},
    onSetPeerVolume: (String, Float) -> Unit = { _, _ -> },
    onTogglePeerLocalMute: (String) -> Unit = {},
    onToggleMapCamRole: () -> Unit = {},
    onJoinAsDedicatedMapCam: (String) -> Unit = {},
    videoFrames: Map<String, VideoFrameSnapshot> = emptyMap(),
    onToggleLocalCamera: () -> Unit = {},
    availableCameras: List<CameraDeviceOption> = emptyList(),
    localMapCamActive: Boolean = false,
    mapCamError: String? = null,
    onRefreshMapCameras: () -> Unit = {},
    mapCamConfig: MapCamCalibrationConfig = MapCamCalibrationConfig(),
    mapCamPresets: Map<String, MapCamCalibrationConfig> = emptyMap(),
    calibratingMapCam: Boolean = false,
    onSetCalibratingMapCam: (Boolean) -> Unit = {},
    onToggleMapCamSharing: () -> Unit = {},
    onUpdateMapCamConfig: (MapCamCalibrationConfig) -> Unit = {},
    onSaveMapCamPreset: () -> Unit = {},
    onSelectMapCamera: (String) -> Unit = {},
    mapCanvasState: MapCanvasState = MapCanvasState(),
    showQuickMapSetup: Boolean = false,
    onSetShowQuickMapSetup: (Boolean) -> Unit = {},
    onApplyQuickMap: (GridSpec) -> Unit = {},
    onSelectMapBackgroundMode: (MapBackgroundMode) -> Unit = {},
    onSelectMapCell: (GridCell?) -> Unit = {},
    mapCanvasActions: MapCanvasActions = MapCanvasActions(),
    frameToImageBitmap: (VideoFrameSnapshot) -> ImageBitmap? = { null },
    onShareInvite: ((roomCode: String, inviteUrl: String) -> Unit)? = null,
    platformCapabilities: PlatformCapabilities = PlatformCapabilities.ANDROID,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        RoomSetupSection(
            settings = settings,
            sharedTable = sharedTable,
            isEngineRunning = isEngineRunning,
            onUpdateSettings = onUpdateSettings,
            onHostTable = onHostTable,
            onJoinTable = onJoinTable,
            onLeaveTable = onLeaveTable,
            onToggleEngine = onToggleEngine,
            onToggleListenerMute = onToggleListenerMute,
            onJoinAsDedicatedMapCam = onJoinAsDedicatedMapCam,
            onShareInvite = onShareInvite,
            platformCapabilities = platformCapabilities,
        )
        CallControlsPane(
            settings = settings,
            sharedTable = sharedTable,
            voipState = voipState,
            voipAecActive = voipAecActive,
            aecErleDb = aecErleDb,
            headphonesConnected = headphonesConnected,
            videoFrames = videoFrames,
            mapCamConfig = mapCamConfig,
            platformCapabilities = platformCapabilities,
            onUpdateSettings = onUpdateSettings,
            onUpdateMapCamConfig = onUpdateMapCamConfig,
            onJoinVoiceCall = onJoinVoiceCall,
            onLeaveVoiceCall = onLeaveVoiceCall,
            onToggleLocalMicMute = onToggleLocalMicMute,
            onToggleAudioOnlySaver = onToggleAudioOnlySaver,
            onSetPeerVolume = onSetPeerVolume,
            onTogglePeerLocalMute = onTogglePeerLocalMute,
            onToggleMapCamRole = onToggleMapCamRole,
            onToggleLocalCamera = onToggleLocalCamera,
            onHostTable = onHostTable,
            onJoinTable = onJoinTable,
            onLeaveTable = onLeaveTable,
            onJoinAsDedicatedMapCam = onJoinAsDedicatedMapCam,
            onShareInvite = onShareInvite,
            onOpenSetup = {},
            onOpenQuickMap = { onSetShowQuickMapSetup(true) },
            onLaunchMapCamera = onToggleMapCamSharing,
            frameToImageBitmap = frameToImageBitmap,
        )
        BattlemapWorkspacePane(
            sharedTable = sharedTable,
            voipState = voipState,
            videoFrames = videoFrames,
            availableCameras = availableCameras,
            localMapCamActive = localMapCamActive,
            mapCamError = mapCamError,
            mapCamConfig = mapCamConfig,
            mapCamPresets = mapCamPresets,
            calibratingMapCam = calibratingMapCam,
            mapCanvasState = mapCanvasState,
            showQuickMapSetup = showQuickMapSetup,
            onSetCalibratingMapCam = onSetCalibratingMapCam,
            onToggleMapCamSharing = onToggleMapCamSharing,
            onUpdateMapCamConfig = onUpdateMapCamConfig,
            onSaveMapCamPreset = onSaveMapCamPreset,
            onSelectMapCamera = onSelectMapCamera,
            onRefreshMapCameras = onRefreshMapCameras,
            onSetShowQuickMapSetup = onSetShowQuickMapSetup,
            onApplyQuickMap = onApplyQuickMap,
            onSelectMapBackgroundMode = onSelectMapBackgroundMode,
            onSelectMapCell = onSelectMapCell,
            mapCanvasActions = mapCanvasActions,
            frameToImageBitmap = frameToImageBitmap,
        )
    }
}

@Composable
private fun ConnectionStatusPill(status: RelayConnectionStatus) {
    val palette = LocalTableTonePalette.current
    val statusColor = when (status) {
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
                text = status.label,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = statusColor,
            )
        }
    }
}

@Composable
private fun MiniMicLevelBars(
    inputDb: Float,
    isMuted: Boolean,
    isActive: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = LocalTableTonePalette.current
    val norm = if (!isActive || isMuted) {
        0f
    } else {
        ((inputDb + 60f) / 48f).coerceIn(0f, 1f)
    }
    val thresholds = floatArrayOf(0.12f, 0.30f, 0.50f, 0.72f, 0.90f)
    val heightsDp = floatArrayOf(6f, 9f, 13f, 16f, 18f)
    val activeColor = if (norm > 0.85f) palette.rosePrimary else palette.emeraldText
    val inactiveColor = palette.textSecondary.copy(alpha = 0.28f)

    Row(
        modifier = modifier.height(18.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        for (i in thresholds.indices) {
            val lit = norm >= thresholds[i]
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(heightsDp[i].dp)
                    .clip(RoundedCornerShape(1.5.dp))
                    .background(if (lit) activeColor else inactiveColor),
            )
        }
    }
}
