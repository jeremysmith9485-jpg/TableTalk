package com.tabletalk.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tabletalk.app.model.PeerRole
import com.tabletalk.app.model.VoipMeshUiState
import com.tabletalk.app.network.VideoFrameSnapshot
import com.tabletalk.app.ui.theme.LocalTableTonePalette

/**
 * Collapsible horizontal Face-Cam Filmstrip docked cleanly inside the TableTalk VoIP view.
 * Opus VoIP audio always remains highest priority; video tiles gracefully show initials when
 * Audio-Only Saver or auto-pause engages.
 */
@Composable
fun CallVideoStrip(
    userName: String,
    voipState: VoipMeshUiState,
    videoFrames: Map<String, VideoFrameSnapshot>,
    frameToImageBitmap: (VideoFrameSnapshot) -> ImageBitmap?,
    onToggleLocalCamera: () -> Unit,
    onToggleAudioOnlySaver: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalTableTonePalette.current
    var collapsed by rememberSaveable { mutableStateOf(false) }

    val remoteVoicePeers = remember(voipState.peers) {
        voipState.peers.values
            .filter { it.role != PeerRole.MAP_CAM }
            .sortedBy { it.displayName.lowercase() }
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = palette.surfaceMuted,
        border = BorderStroke(1.dp, palette.cardBorder),
        modifier = modifier.fillMaxWidth(),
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
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { collapsed = !collapsed },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = if (collapsed) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess,
                        contentDescription = if (collapsed) "Expand Face Cams" else "Collapse Face Cams",
                        tint = palette.textSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Face Cams",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary,
                    )
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (voipState.localVideoActive) palette.accentBlueTint else palette.cardBg,
                        border = BorderStroke(1.dp, palette.cardBorder),
                    ) {
                        Text(
                            text = voipState.videoTier.label,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (voipState.localVideoActive) palette.accentBlue else palette.textSecondary,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                        )
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = { onToggleAudioOnlySaver(!voipState.audioOnlySaver) },
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = if (voipState.audioOnlySaver) "Saver On" else "Audio Saver",
                            fontSize = 10.sp,
                            color = if (voipState.audioOnlySaver) palette.emeraldText else palette.textSecondary,
                        )
                    }

                    OutlinedButton(
                        onClick = onToggleLocalCamera,
                        enabled = voipState.inVoiceCall && voipState.localRole != PeerRole.MAP_CAM,
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Icon(
                            imageVector = if (voipState.localCameraEnabled) {
                                Icons.Rounded.Videocam
                            } else {
                                Icons.Rounded.VideocamOff
                            },
                            contentDescription = null,
                            tint = if (voipState.localCameraEnabled) palette.emeraldText else palette.textSecondary,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (voipState.localCameraEnabled) "Cam On" else "Cam Off",
                            fontSize = 11.sp,
                        )
                    }
                }
            }

            AnimatedVisibility(visible = !collapsed) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    VideoParticipantTile(
                        displayName = if (userName.isBlank()) "You" else "$userName (You)",
                        snapshot = videoFrames["local"],
                        frameToImageBitmap = frameToImageBitmap,
                        isSpeaking = false,
                        isMuted = voipState.localMicMuted,
                    )

                    for (peer in remoteVoicePeers) {
                        VideoParticipantTile(
                            displayName = peer.displayName,
                            snapshot = videoFrames[peer.peerId],
                            frameToImageBitmap = frameToImageBitmap,
                            isSpeaking = peer.isSpeaking,
                            isMuted = peer.localMuted || peer.remoteAudioMuted,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoParticipantTile(
    displayName: String,
    snapshot: VideoFrameSnapshot?,
    frameToImageBitmap: (VideoFrameSnapshot) -> ImageBitmap?,
    isSpeaking: Boolean,
    isMuted: Boolean,
) {
    val palette = LocalTableTonePalette.current
    val bitmap = remember(snapshot) { snapshot?.let(frameToImageBitmap) }
    val initials = remember(displayName) {
        displayName.trim().split(" ").filter { it.isNotEmpty() }.take(2)
            .joinToString("") { it.first().uppercase() }
            .ifEmpty { "TT" }
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Color(0xFF111827),
        border = BorderStroke(
            width = if (isSpeaking) 2.dp else 1.dp,
            color = if (isSpeaking) palette.emeraldText else palette.cardBorder,
        ),
        modifier = Modifier.size(width = 136.dp, height = 94.dp),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = displayName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Text(
                    text = initials,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White.copy(alpha = 0.78f),
                    modifier = Modifier.align(Alignment.Center),
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomStart)
                    .background(Color.Black.opacityFallback(0.58f))
                    .padding(horizontal = 6.dp, vertical = 3.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = displayName,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (isMuted) {
                    Icon(
                        imageVector = Icons.Rounded.MicOff,
                        contentDescription = "Muted",
                        tint = palette.rosePrimary,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }
        }
    }
}

private fun Color.opacityFallback(alpha: Float): Color = copy(alpha = alpha)
