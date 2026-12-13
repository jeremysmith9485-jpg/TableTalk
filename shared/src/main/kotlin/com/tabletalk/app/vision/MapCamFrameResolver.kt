package com.tabletalk.app.vision

import com.tabletalk.app.model.PeerRole
import com.tabletalk.app.model.SharedTableRoomState
import com.tabletalk.app.model.VoipMeshUiState
import com.tabletalk.app.network.VideoFrameSnapshot

/**
 * Resolved view of the room's active battlemap camera feed, separating remote viewers from the
 * active local broadcaster so viewers never see their own webcam by mistake.
 */
data class ResolvedMapCamState(
    val activeFrame: VideoFrameSnapshot? = null,
    val broadcasterPeerId: String? = null,
    val broadcasterName: String? = null,
    val isLocalBroadcaster: Boolean = false,
    val isViewingRemoteBroadcaster: Boolean = false,
)

/**
 * Pure, cross-platform resolver selecting the single shared Map Cam video frame for the active
 * room (or the local offline preview when not in a room).
 */
object MapCamFrameResolver {

    fun resolve(
        inRoom: Boolean,
        localPeerId: String?,
        room: SharedTableRoomState?,
        voipState: VoipMeshUiState,
        localMapCamActive: Boolean,
        videoFrames: Map<String, VideoFrameSnapshot>,
    ): ResolvedMapCamState {
        if (!inRoom || room == null) {
            return ResolvedMapCamState(
                activeFrame = videoFrames["map_local"],
                broadcasterPeerId = null,
                broadcasterName = null,
                isLocalBroadcaster = localMapCamActive,
                isViewingRemoteBroadcaster = false,
            )
        }

        val broadcasterId = room.mapCamPeerId?.takeIf { it.isNotBlank() }
            ?: voipState.mapCamPeerId?.takeIf { it.isNotBlank() }

        if (broadcasterId != null && broadcasterId != localPeerId) {
            val broadcaster = room.participants.firstOrNull { it.id == broadcasterId }
            val frame = videoFrames["map:$broadcasterId"]
                ?: videoFrames["map"]
                ?: if (broadcaster?.peerRole == PeerRole.MAP_CAM) videoFrames[broadcasterId] else null
            return ResolvedMapCamState(
                activeFrame = frame,
                broadcasterPeerId = broadcasterId,
                broadcasterName = broadcaster?.name?.takeIf { it.isNotBlank() } ?: "Table Map Cam",
                isLocalBroadcaster = false,
                isViewingRemoteBroadcaster = true,
            )
        }

        val localIsBroadcaster = (broadcasterId != null && broadcasterId == localPeerId) ||
            voipState.mapCamStreaming ||
            voipState.localRole == PeerRole.MAP_CAM
        if (localIsBroadcaster) {
            val localName = room.participants.firstOrNull { it.id == localPeerId }?.name?.takeIf { it.isNotBlank() } ?: "You"
            return ResolvedMapCamState(
                activeFrame = videoFrames["map_local"],
                broadcasterPeerId = localPeerId,
                broadcasterName = localName,
                isLocalBroadcaster = true,
                isViewingRemoteBroadcaster = false,
            )
        }

        // Race guard: if a remote "map:<peerId>" stream arrived slightly before room:state propagated.
        val arrivingEntry = videoFrames.entries.firstOrNull {
            it.key.startsWith("map:") && it.key != "map:$localPeerId"
        }
        if (arrivingEntry != null) {
            val arrivingPeerId = arrivingEntry.key.removePrefix("map:")
            val participant = room.participants.firstOrNull { it.id == arrivingPeerId }
            return ResolvedMapCamState(
                activeFrame = arrivingEntry.value,
                broadcasterPeerId = arrivingPeerId,
                broadcasterName = participant?.name?.takeIf { it.isNotBlank() } ?: "Table Map Cam",
                isLocalBroadcaster = false,
                isViewingRemoteBroadcaster = true,
            )
        }

        return ResolvedMapCamState(
            activeFrame = null,
            broadcasterPeerId = null,
            broadcasterName = null,
            isLocalBroadcaster = false,
            isViewingRemoteBroadcaster = false,
        )
    }
}
