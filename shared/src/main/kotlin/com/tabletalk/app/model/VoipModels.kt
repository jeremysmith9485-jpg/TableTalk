package com.tabletalk.app.model

import com.tabletalk.app.network.VideoQualityTier

enum class PeerRole(val wireValue: String, val label: String) {
    GM("gm", "GM / Host"),
    PLAYER("player", "Player"),
    MAP_CAM("map_cam", "Map Cam"),
    ;

    companion object {
        fun fromWire(value: String?): PeerRole =
            entries.firstOrNull { it.wireValue == value } ?: PLAYER
    }
}

data class RoomPermissions(
    val allowPlayersToDraw: Boolean = false,
)

data class IceServerSpec(
    val urls: List<String>,
    val username: String? = null,
    val credential: String? = null,
)

enum class PeerConnectionState {
    NEW,
    CONNECTING,
    CONNECTED,
    DISCONNECTED,
    FAILED,
    CLOSED,
}

enum class SignalingState {
    STABLE,
    HAVE_LOCAL_OFFER,
    HAVE_REMOTE_OFFER,
}

enum class SdpType(val wireValue: String) {
    OFFER("offer"),
    ANSWER("answer"),
    ;

    companion object {
        fun fromWire(value: String?): SdpType =
            entries.firstOrNull { it.wireValue == value } ?: OFFER
    }
}

data class SessionDescription(
    val type: SdpType,
    val sdp: String,
)

data class IceCandidateSpec(
    val sdpMid: String,
    val sdpMLineIndex: Int,
    val candidate: String,
)

data class VoipPeerState(
    val peerId: String,
    val displayName: String,
    val role: PeerRole = PeerRole.PLAYER,
    val connectionState: PeerConnectionState = PeerConnectionState.NEW,
    val signalingState: SignalingState = SignalingState.STABLE,
    val sendAudio: Boolean = true,
    val receiveAudio: Boolean = true,
    val sendVideo: Boolean = false,
    val localMuted: Boolean = false,
    val remoteAudioMuted: Boolean = false,
    val remoteVideoEnabled: Boolean = false,
    val volumeGain: Float = 1.0f,
    val rmsDb: Float = -85f,
    val isSpeaking: Boolean = false,
    val iceRestartCount: Int = 0,
)

data class VoipMeshUiState(
    val inVoiceCall: Boolean = false,
    val localPeerId: String? = null,
    val localRole: PeerRole = PeerRole.PLAYER,
    val localMicMuted: Boolean = false,
    val audioOnlySaver: Boolean = false,
    val localCameraEnabled: Boolean = false,
    val localVideoActive: Boolean = false,
    val videoTier: VideoQualityTier = VideoQualityTier.HD_720P,
    val videoTierReason: String = "Nominal",
    val mapCamStreaming: Boolean = false,
    val permissions: RoomPermissions = RoomPermissions(),
    val mapCamPeerId: String? = null,
    val activeSpeakerPeerId: String? = null,
    val peers: Map<String, VoipPeerState> = emptyMap(),
)
