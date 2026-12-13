package com.tabletalk.app.network

import com.tabletalk.app.model.IceCandidateSpec
import com.tabletalk.app.model.IceServerSpec
import com.tabletalk.app.model.PeerConnectionState
import com.tabletalk.app.model.PeerRole
import com.tabletalk.app.model.RoomPermissions
import com.tabletalk.app.model.SessionDescription
import com.tabletalk.app.model.SharedTableParticipant
import com.tabletalk.app.model.SharedTableRoomState
import com.tabletalk.app.model.SignalingState
import com.tabletalk.app.model.VoipMeshUiState
import com.tabletalk.app.model.VoipPeerState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

interface VoipSignalingListener {
    fun onIceServersUpdated(iceServers: List<IceServerSpec>)
    fun onRoomState(localPeerId: String?, room: SharedTableRoomState)
    fun onPeerLeft(peerId: String)
    fun onRoomClosed()
    fun onOfferReceived(fromPeerId: String, sdp: SessionDescription)
    fun onAnswerReceived(fromPeerId: String, sdp: SessionDescription)
    fun onIceCandidateReceived(fromPeerId: String, candidate: IceCandidateSpec)
}

interface VoipSignalingTransport {
    fun sendOffer(targetPeerId: String, sdp: SessionDescription)
    fun sendAnswer(targetPeerId: String, sdp: SessionDescription)
    fun sendIceCandidate(targetPeerId: String, candidate: IceCandidateSpec)
    fun sendPeerRole(role: PeerRole, targetPeerId: String? = null)
    fun sendRoomPermissions(permissions: RoomPermissions)
    fun sendParticipantVoiceState(voipJoined: Boolean, audioMuted: Boolean, videoEnabled: Boolean)
    fun sendMapCamSharing(sharing: Boolean) {}
}

interface RtcPeerSessionListener {
    fun onLocalIceCandidate(peerId: String, candidate: IceCandidateSpec)
    fun onConnectionStateChanged(peerId: String, state: PeerConnectionState)
    fun onNegotiationNeeded(peerId: String)
    fun onDataChannelOpen(peerId: String, channelLabel: String) {}
    fun onDataChannelMessage(peerId: String, channelLabel: String, payload: String) {}
}

interface VoipDataChannelListener {
    fun onDataChannelOpen(peerId: String, channelLabel: String)
    fun onDataChannelMessage(peerId: String, channelLabel: String, payload: String)
    fun onPeerDisconnected(peerId: String)
}

interface MapDataChannelTransport {
    fun sendDataToPeer(peerId: String, channelLabel: String, payload: String): Boolean
    fun broadcastData(channelLabel: String, payload: String): Int
}

interface RtcPeerSession {
    fun configureMedia(sendAudio: Boolean, receiveAudio: Boolean, sendVideo: Boolean)
    fun applyVideoEncodingProfile(tier: VideoQualityTier, active: Boolean) {}
    fun applyMapVideoProfile(active: Boolean, maxFps: Int = 20, maxBitrateBps: Int = 2_000_000) {}
    fun sendDataChannelMessage(channelLabel: String, payload: String): Boolean = false
    fun isDataChannelOpen(channelLabel: String): Boolean = false
    fun createOffer(): SessionDescription?
    fun createAnswer(): SessionDescription?
    fun setLocalDescription(sdp: SessionDescription)
    fun setRemoteDescription(sdp: SessionDescription)
    fun rollbackLocalDescription()
    fun addIceCandidate(candidate: IceCandidateSpec)
    fun setReceiveAudioGain(gain: Float)
    fun restartIce()
    fun close()
}

fun interface RtcPeerEngineFactory {
    fun createSession(
        peerId: String,
        iceServers: List<IceServerSpec>,
        listener: RtcPeerSessionListener,
    ): RtcPeerSession
}

/**
 * Pure-Kotlin 2-6 peer WebRTC mesh coordinator using W3C Perfect Negotiation
 * (`isPolite = localPeerId < remotePeerId`), early ICE buffering, automatic ICE
 * restart recovery, voice-level speaking hysteresis, and Dedicated `MAP_CAM` role rules.
 */
class VoipMeshCoordinator(
    private val signaling: VoipSignalingTransport,
    private val engineFactory: RtcPeerEngineFactory,
) : VoipSignalingListener, MapDataChannelTransport {

    companion object {
        const val MAX_TOTAL_VOIP_PEERS = 6
        const val MAX_REMOTE_VOICE_PEERS = MAX_TOTAL_VOIP_PEERS - 1
        const val MAX_ICE_RESTART_ATTEMPTS = 3
        const val MAP_EPHEMERAL_CHANNEL = "map-ephemeral"
        const val MAP_STATE_CHANNEL = "map-state"
        private const val SPEAK_ON_THRESHOLD_DB = -48f
        private const val SPEAK_OFF_THRESHOLD_DB = -54f
    }

    @Volatile
    var dataChannelListener: VoipDataChannelListener? = null

    private data class PeerSlot(
        val session: RtcPeerSession,
        var displayName: String,
        var role: PeerRole,
        var connectionState: PeerConnectionState = PeerConnectionState.NEW,
        var signalingState: SignalingState = SignalingState.STABLE,
        var makingOffer: Boolean = false,
        var ignoreOffer: Boolean = false,
        var hasRemoteDescription: Boolean = false,
        val pendingRemoteIce: MutableList<IceCandidateSpec> = mutableListOf(),
        var sendAudio: Boolean = true,
        var receiveAudio: Boolean = true,
        var sendVideo: Boolean = false,
        var localMuted: Boolean = false,
        var remoteAudioMuted: Boolean = false,
        var remoteVideoEnabled: Boolean = false,
        var volumeGain: Float = 1.0f,
        var rmsDb: Float = -85f,
        var isSpeaking: Boolean = false,
        var iceRestartCount: Int = 0,
    )

    private val lock = Any()
    private val peerSlots = LinkedHashMap<String, PeerSlot>()

    private var iceServers: List<IceServerSpec> = emptyList()
    private var localPeerId: String? = null
    private var currentRoom: SharedTableRoomState? = null
    private var inVoiceCall: Boolean = false
    private var localRole: PeerRole = PeerRole.PLAYER
    private var localMicMuted: Boolean = false
    private var audioOnlySaver: Boolean = false
    private var localCameraEnabled: Boolean = false
    private var mapCamSharing: Boolean = false
    private var mapSyncActive: Boolean = false
    private var mapTargetFps: Int = 20
    private val adaptiveVideo = AdaptiveVideoController()

    private val _state = MutableStateFlow(VoipMeshUiState())
    val state: StateFlow<VoipMeshUiState> = _state.asStateFlow()

    fun setMapSyncActive(active: Boolean) {
        val toNegotiate = synchronized(lock) {
            if (mapSyncActive == active) return
            mapSyncActive = active
            val added = reconcileSessionsLocked()
            updateMediaConfigsLocked()
            emitStateLocked()
            added
        }
        for (peerId in toNegotiate) {
            initiateOffer(peerId)
        }
    }

    override fun sendDataToPeer(peerId: String, channelLabel: String, payload: String): Boolean {
        val session = synchronized(lock) { peerSlots[peerId]?.session } ?: return false
        return session.sendDataChannelMessage(channelLabel, payload)
    }

    override fun broadcastData(channelLabel: String, payload: String): Int {
        val sessions = synchronized(lock) { peerSlots.values.map { it.session } }
        var sentCount = 0
        for (session in sessions) {
            if (session.sendDataChannelMessage(channelLabel, payload)) {
                sentCount++
            }
        }
        return sentCount
    }

    fun joinVoiceCall(startMuted: Boolean? = null) {
        val (shouldPublish, toNegotiate) = synchronized(lock) {
            if (localRole == PeerRole.MAP_CAM) {
                inVoiceCall = false
                localMicMuted = true
                return@synchronized Pair(false, emptyList<String>())
            }
            inVoiceCall = true
            if (startMuted != null) {
                localMicMuted = startMuted
            }
            val list = reconcileSessionsLocked()
            emitStateLocked()
            Pair(currentRoom != null, list)
        }
        if (shouldPublish) {
            val videoOn = localCameraEnabled && !audioOnlySaver && adaptiveVideo.currentDecision().videoActive
            signaling.sendParticipantVoiceState(
                voipJoined = true,
                audioMuted = localMicMuted,
                videoEnabled = videoOn,
            )
        }
        for (peerId in toNegotiate) {
            initiateOffer(peerId)
        }
    }

    fun leaveVoiceCall() {
        val (shouldPublish, toNegotiate) = synchronized(lock) {
            inVoiceCall = false
            val toAdd = reconcileSessionsLocked()
            emitStateLocked()
            Pair(currentRoom != null, toAdd)
        }
        if (shouldPublish) {
            val mapActive = localRole == PeerRole.MAP_CAM || mapCamSharing
            signaling.sendParticipantVoiceState(
                voipJoined = false,
                audioMuted = localMicMuted || localRole == PeerRole.MAP_CAM,
                videoEnabled = mapActive,
            )
        }
        for (peerId in toNegotiate) {
            initiateOffer(peerId)
        }
    }

    fun setLocalMicMuted(muted: Boolean) {
        val (effectiveMuted, videoOn) = synchronized(lock) {
            localMicMuted = if (localRole == PeerRole.MAP_CAM) true else muted
            updateMediaConfigsLocked()
            emitStateLocked()
            val vOn = (localRole == PeerRole.MAP_CAM) ||
                (inVoiceCall && localCameraEnabled && !audioOnlySaver && adaptiveVideo.currentDecision().videoActive)
            localMicMuted to vOn
        }
        if (currentRoom != null) {
            signaling.sendParticipantVoiceState(
                voipJoined = inVoiceCall && localRole != PeerRole.MAP_CAM,
                audioMuted = effectiveMuted,
                videoEnabled = videoOn,
            )
        }
    }

    fun setAudioOnlySaver(enabled: Boolean) {
        val videoOn = synchronized(lock) {
            audioOnlySaver = enabled
            adaptiveVideo.setAudioOnlySaver(enabled)
            updateMediaConfigsLocked()
            emitStateLocked()
            (localRole == PeerRole.MAP_CAM) ||
                (inVoiceCall && localCameraEnabled && !audioOnlySaver && adaptiveVideo.currentDecision().videoActive)
        }
        if (currentRoom != null) {
            signaling.sendParticipantVoiceState(
                voipJoined = inVoiceCall && localRole != PeerRole.MAP_CAM,
                audioMuted = localMicMuted || localRole == PeerRole.MAP_CAM,
                videoEnabled = videoOn,
            )
        }
    }

    fun setLocalCameraEnabled(enabled: Boolean) {
        val videoOn = synchronized(lock) {
            localCameraEnabled = if (localRole == PeerRole.MAP_CAM) false else enabled
            updateMediaConfigsLocked()
            emitStateLocked()
            (localRole == PeerRole.MAP_CAM) ||
                (inVoiceCall && localCameraEnabled && !audioOnlySaver && adaptiveVideo.currentDecision().videoActive)
        }
        if (currentRoom != null) {
            signaling.sendParticipantVoiceState(
                voipJoined = inVoiceCall && localRole != PeerRole.MAP_CAM,
                audioMuted = localMicMuted || localRole == PeerRole.MAP_CAM,
                videoEnabled = videoOn,
            )
        }
    }

    fun setMapCamSharing(enabled: Boolean, targetFps: Int = mapTargetFps) {
        val (shouldPublish, videoOn, toNegotiate) = synchronized(lock) {
            mapCamSharing = enabled
            mapTargetFps = targetFps.coerceIn(15, 24)
            val myId = localPeerId
            if (myId != null) {
                currentRoom = currentRoom?.let { r ->
                    val nextCamId = when {
                        enabled -> myId
                        r.mapCamPeerId == myId && localRole != PeerRole.MAP_CAM -> null
                        else -> r.mapCamPeerId
                    }
                    if (nextCamId != r.mapCamPeerId) r.copy(mapCamPeerId = nextCamId) else r
                }
            }
            val toAdd = reconcileSessionsLocked()
            updateMediaConfigsLocked()
            emitStateLocked()
            val vOn = (localRole == PeerRole.MAP_CAM) || mapCamSharing ||
                (inVoiceCall && localCameraEnabled && !audioOnlySaver && adaptiveVideo.currentDecision().videoActive)
            Triple(currentRoom != null, vOn, toAdd)
        }
        if (shouldPublish) {
            signaling.sendMapCamSharing(enabled)
            signaling.sendParticipantVoiceState(
                voipJoined = inVoiceCall && localRole != PeerRole.MAP_CAM,
                audioMuted = localMicMuted || localRole == PeerRole.MAP_CAM,
                videoEnabled = videoOn,
            )
        }
        for (peerId in toNegotiate) {
            initiateOffer(peerId)
        }
    }

    fun setMapTargetFps(targetFps: Int) {
        synchronized(lock) {
            mapTargetFps = targetFps.coerceIn(15, 24)
            updateMediaConfigsLocked()
            emitStateLocked()
        }
    }

    fun reportNetworkQuality(sample: NetworkQualitySample): AdaptiveVideoDecision {
        val (decision, shouldPublish, videoOn) = synchronized(lock) {
            val dec = adaptiveVideo.evaluate(sample)
            updateMediaConfigsLocked()
            emitStateLocked()
            val vOn = (localRole == PeerRole.MAP_CAM) ||
                (inVoiceCall && localCameraEnabled && !audioOnlySaver && dec.videoActive)
            Triple(dec, currentRoom != null, vOn)
        }
        if (shouldPublish) {
            signaling.sendParticipantVoiceState(
                voipJoined = inVoiceCall && localRole != PeerRole.MAP_CAM,
                audioMuted = localMicMuted || localRole == PeerRole.MAP_CAM,
                videoEnabled = videoOn,
            )
        }
        return decision
    }

    fun setPeerVolume(peerId: String, gain: Float) {
        val clamped = gain.coerceIn(0f, 2.0f)
        synchronized(lock) {
            val slot = peerSlots[peerId] ?: return
            slot.volumeGain = clamped
            slot.session.setReceiveAudioGain(if (slot.localMuted || !slot.receiveAudio) 0f else clamped)
            emitStateLocked()
        }
    }

    fun setPeerLocalMuted(peerId: String, muted: Boolean) {
        synchronized(lock) {
            val slot = peerSlots[peerId] ?: return
            slot.localMuted = muted
            slot.session.setReceiveAudioGain(if (muted || !slot.receiveAudio) 0f else slot.volumeGain)
            emitStateLocked()
        }
    }

    fun updatePeerAudioLevel(peerId: String, rmsDb: Float) {
        synchronized(lock) {
            val slot = peerSlots[peerId] ?: return
            slot.rmsDb = rmsDb
            slot.isSpeaking = if (slot.localMuted || !slot.receiveAudio || slot.remoteAudioMuted) {
                false
            } else if (slot.isSpeaking) {
                rmsDb >= SPEAK_OFF_THRESHOLD_DB
            } else {
                rmsDb >= SPEAK_ON_THRESHOLD_DB
            }
            emitStateLocked()
        }
    }

    fun setRoomPermissions(permissions: RoomPermissions) {
        val updated = synchronized(lock) {
            if (localRole != PeerRole.GM) return
            currentRoom = currentRoom?.copy(permissions = permissions)
            emitStateLocked()
            permissions
        }
        signaling.sendRoomPermissions(updated)
    }

    fun requestPeerRole(role: PeerRole, targetPeerId: String? = null) {
        signaling.sendPeerRole(role, targetPeerId)
    }

    fun triggerNegotiation(peerId: String) {
        initiateOffer(peerId)
    }

    override fun onIceServersUpdated(iceServers: List<IceServerSpec>) {
        synchronized(lock) {
            this.iceServers = iceServers
        }
    }

    override fun onRoomState(localPeerId: String?, room: SharedTableRoomState) {
        val toNegotiate = synchronized(lock) {
            this.localPeerId = localPeerId
            this.currentRoom = room
            val me = localPeerId?.let { id -> room.participants.firstOrNull { it.id == id } }
            if (me != null) {
                localRole = me.peerRole
                if (me.peerRole == PeerRole.MAP_CAM) {
                    inVoiceCall = false
                    localMicMuted = true
                }
            } else if (localPeerId != null && localPeerId == room.hostId) {
                localRole = PeerRole.GM
            }
            if (mapCamSharing &&
                localRole != PeerRole.MAP_CAM &&
                room.mapCamPeerId != null &&
                room.mapCamPeerId != localPeerId
            ) {
                mapCamSharing = false
            }
            val added = reconcileSessionsLocked()
            updateMediaConfigsLocked()
            emitStateLocked()
            added
        }
        for (peerId in toNegotiate) {
            initiateOffer(peerId)
        }
    }

    override fun onPeerLeft(peerId: String) {
        val removed = synchronized(lock) {
            val slot = peerSlots.remove(peerId)
            slot?.session?.close()
            currentRoom = currentRoom?.let { r ->
                r.copy(
                    participants = r.participants.filterNot { it.id == peerId },
                    mapCamPeerId = if (r.mapCamPeerId == peerId) null else r.mapCamPeerId,
                )
            }
            emitStateLocked()
            slot != null
        }
        if (removed) {
            dataChannelListener?.onPeerDisconnected(peerId)
        }
    }

    override fun onRoomClosed() {
        val closedIds = synchronized(lock) {
            val ids = peerSlots.keys.toList()
            inVoiceCall = false
            mapSyncActive = false
            currentRoom = null
            closeAllSessionsLocked()
            emitStateLocked()
            ids
        }
        for (id in closedIds) {
            dataChannelListener?.onPeerDisconnected(id)
        }
    }

    override fun onOfferReceived(fromPeerId: String, sdp: SessionDescription) {
        val result: Triple<RtcPeerSession, List<IceCandidateSpec>, SessionDescription?> = synchronized(lock) {
            val myId = localPeerId ?: return
            val slot = ensureSessionForSignalLocked(fromPeerId) ?: return
            val isPolite = myId < fromPeerId
            val offerCollision = slot.makingOffer || slot.signalingState != SignalingState.STABLE
            slot.ignoreOffer = !isPolite && offerCollision
            if (slot.ignoreOffer) {
                return
            }
            if (offerCollision) {
                slot.session.rollbackLocalDescription()
                slot.signalingState = SignalingState.STABLE
            }
            slot.session.setRemoteDescription(sdp)
            slot.hasRemoteDescription = true
            slot.signalingState = SignalingState.HAVE_REMOTE_OFFER

            val buffered = if (slot.pendingRemoteIce.isNotEmpty()) {
                val copy = slot.pendingRemoteIce.toList()
                slot.pendingRemoteIce.clear()
                copy
            } else {
                emptyList()
            }

            val answer = slot.session.createAnswer()
            if (answer != null) {
                slot.session.setLocalDescription(answer)
                slot.signalingState = SignalingState.STABLE
            }
            emitStateLocked()
            Triple(slot.session, buffered, answer)
        }
        for (c in result.second) {
            result.first.addIceCandidate(c)
        }
        val answerToSend = result.third
        if (answerToSend != null) {
            signaling.sendAnswer(fromPeerId, answerToSend)
        }
    }

    override fun onAnswerReceived(fromPeerId: String, sdp: SessionDescription) {
        val toFlush = synchronized(lock) {
            val slot = peerSlots[fromPeerId] ?: return
            if (slot.signalingState != SignalingState.HAVE_LOCAL_OFFER) {
                return
            }
            slot.ignoreOffer = false
            slot.session.setRemoteDescription(sdp)
            slot.hasRemoteDescription = true
            slot.signalingState = SignalingState.STABLE
            val buffered = if (slot.pendingRemoteIce.isNotEmpty()) {
                val copy = slot.pendingRemoteIce.toList()
                slot.pendingRemoteIce.clear()
                copy
            } else {
                emptyList()
            }
            emitStateLocked()
            Pair(slot.session, buffered)
        }
        for (c in toFlush.second) {
            toFlush.first.addIceCandidate(c)
        }
    }

    override fun onIceCandidateReceived(fromPeerId: String, candidate: IceCandidateSpec) {
        val targetSession: RtcPeerSession? = synchronized(lock) {
            val slot = peerSlots[fromPeerId] ?: return
            if (slot.ignoreOffer) return
            if (!slot.hasRemoteDescription) {
                slot.pendingRemoteIce.add(candidate)
                null
            } else {
                slot.session
            }
        }
        targetSession?.addIceCandidate(candidate)
    }

    private fun initiateOffer(peerId: String) {
        val offerToSend: SessionDescription? = synchronized(lock) {
            val slot = peerSlots[peerId] ?: return
            if (slot.makingOffer || slot.signalingState != SignalingState.STABLE) {
                return
            }
            slot.makingOffer = true
            try {
                val offer = slot.session.createOffer() ?: return
                slot.session.setLocalDescription(offer)
                slot.signalingState = SignalingState.HAVE_LOCAL_OFFER
                emitStateLocked()
                offer
            } finally {
                slot.makingOffer = false
            }
        }
        if (offerToSend != null) {
            signaling.sendOffer(peerId, offerToSend)
        }
    }

    private fun reconcileSessionsLocked(): List<String> {
        val room = currentRoom
        val myId = localPeerId
        if (room == null || myId == null) {
            closeAllSessionsLocked()
            return emptyList()
        }

        val publishingMap = localRole == PeerRole.MAP_CAM || mapCamSharing
        val desired = LinkedHashMap<String, SharedTableParticipant>()
        if (!inVoiceCall && !publishingMap && !mapSyncActive) {
            val camId = room.mapCamPeerId
            if (camId != null && camId != myId) {
                room.participants.firstOrNull { it.id == camId }?.let { desired[it.id] = it }
            }
        } else {
            var voiceSlotsUsed = 0
            for (p in room.participants) {
                if (p.id == myId) continue
                if (p.peerRole == PeerRole.MAP_CAM) {
                    desired[p.id] = p
                } else if (voiceSlotsUsed < MAX_REMOTE_VOICE_PEERS) {
                    desired[p.id] = p
                    voiceSlotsUsed++
                }
            }
        }

        val removedIds = peerSlots.keys.filter { !desired.containsKey(it) }
        for (id in removedIds) {
            peerSlots.remove(id)?.session?.close()
        }

        val newlyCreated = ArrayList<String>()
        for ((peerId, p) in desired) {
            val existing = peerSlots[peerId]
            if (existing == null) {
                peerSlots[peerId] = createPeerSlotLocked(p)
                newlyCreated.add(peerId)
            } else {
                existing.displayName = p.name
                existing.role = p.peerRole
                existing.remoteAudioMuted = p.audioMuted
                existing.remoteVideoEnabled = p.videoEnabled
                applyMediaFlagsLocked(existing)
            }
        }
        return newlyCreated
    }

    private fun ensureSessionForSignalLocked(fromPeerId: String): PeerSlot? {
        peerSlots[fromPeerId]?.let { return it }
        val room = currentRoom ?: return null
        val participant = room.participants.firstOrNull { it.id == fromPeerId } ?: return null
        val publishingMap = localRole == PeerRole.MAP_CAM || mapCamSharing
        val receiveOnlyMapView = !inVoiceCall && !publishingMap &&
            (participant.peerRole == PeerRole.MAP_CAM || participant.id == room.mapCamPeerId)
        if (!inVoiceCall && !publishingMap && !mapSyncActive && !receiveOnlyMapView) return null
        if (participant.peerRole != PeerRole.MAP_CAM) {
            val voiceCount = peerSlots.values.count { it.role != PeerRole.MAP_CAM }
            if (voiceCount >= MAX_REMOTE_VOICE_PEERS) return null
        }
        val slot = createPeerSlotLocked(participant)
        peerSlots[fromPeerId] = slot
        return slot
    }

    private fun createPeerSlotLocked(p: SharedTableParticipant): PeerSlot {
        val listener = object : RtcPeerSessionListener {
            override fun onLocalIceCandidate(peerId: String, candidate: IceCandidateSpec) {
                signaling.sendIceCandidate(peerId, candidate)
            }

            override fun onConnectionStateChanged(peerId: String, state: PeerConnectionState) {
                val shouldRestartOffer = synchronized(lock) {
                    val slot = peerSlots[peerId] ?: return
                    slot.connectionState = state
                    val myId = localPeerId
                    val needOffer = if (state == PeerConnectionState.CONNECTED) {
                        slot.iceRestartCount = 0
                        false
                    } else if ((state == PeerConnectionState.DISCONNECTED || state == PeerConnectionState.FAILED) &&
                        slot.iceRestartCount < MAX_ICE_RESTART_ATTEMPTS
                    ) {
                        slot.iceRestartCount++
                        slot.session.restartIce()
                        val polite = myId != null && myId < peerId
                        !polite || slot.signalingState == SignalingState.STABLE
                    } else {
                        false
                    }
                    emitStateLocked()
                    needOffer
                }
                if (shouldRestartOffer) {
                    initiateOffer(peerId)
                }
            }

            override fun onNegotiationNeeded(peerId: String) {
                initiateOffer(peerId)
            }

            override fun onDataChannelOpen(peerId: String, channelLabel: String) {
                dataChannelListener?.onDataChannelOpen(peerId, channelLabel)
            }

            override fun onDataChannelMessage(peerId: String, channelLabel: String, payload: String) {
                dataChannelListener?.onDataChannelMessage(peerId, channelLabel, payload)
            }
        }
        val session = engineFactory.createSession(p.id, iceServers, listener)
        val slot = PeerSlot(
            session = session,
            displayName = p.name,
            role = p.peerRole,
            remoteAudioMuted = p.audioMuted,
            remoteVideoEnabled = p.videoEnabled,
        )
        applyMediaFlagsLocked(slot)
        return slot
    }

    private fun updateMediaConfigsLocked() {
        for (slot in peerSlots.values) {
            applyMediaFlagsLocked(slot)
        }
    }

    private fun applyMediaFlagsLocked(slot: PeerSlot) {
        val localIsMapCam = localRole == PeerRole.MAP_CAM
        val remoteIsMapCam = slot.role == PeerRole.MAP_CAM
        val decision = adaptiveVideo.currentDecision()
        val sendAudio = !localIsMapCam && !remoteIsMapCam && inVoiceCall && !localMicMuted
        val receiveAudio = !localIsMapCam && !remoteIsMapCam && inVoiceCall
        val sendFaceVideo = !localIsMapCam && inVoiceCall && localCameraEnabled && !audioOnlySaver && decision.videoActive
        val sendMapVideo = (localIsMapCam || mapCamSharing) && !remoteIsMapCam
        slot.sendAudio = sendAudio
        slot.receiveAudio = receiveAudio
        slot.sendVideo = sendFaceVideo || sendMapVideo
        slot.session.configureMedia(sendAudio, receiveAudio, sendFaceVideo)
        slot.session.applyVideoEncodingProfile(decision.tier, sendFaceVideo)
        slot.session.applyMapVideoProfile(sendMapVideo, mapTargetFps, 2_000_000)
        slot.session.setReceiveAudioGain(if (slot.localMuted || !receiveAudio) 0f else slot.volumeGain)
    }

    private fun closeAllSessionsLocked() {
        for (slot in peerSlots.values) {
            slot.session.close()
        }
        peerSlots.clear()
    }

    private fun emitStateLocked() {
        var loudestId: String? = null
        var loudestDb = SPEAK_OFF_THRESHOLD_DB
        val snapshotPeers = LinkedHashMap<String, VoipPeerState>(peerSlots.size)
        for ((peerId, s) in peerSlots) {
            if (s.isSpeaking && s.rmsDb >= loudestDb) {
                loudestDb = s.rmsDb
                loudestId = peerId
            }
            snapshotPeers[peerId] = VoipPeerState(
                peerId = peerId,
                displayName = s.displayName,
                role = s.role,
                connectionState = s.connectionState,
                signalingState = s.signalingState,
                sendAudio = s.sendAudio,
                receiveAudio = s.receiveAudio,
                sendVideo = s.sendVideo,
                localMuted = s.localMuted,
                remoteAudioMuted = s.remoteAudioMuted,
                remoteVideoEnabled = s.remoteVideoEnabled,
                volumeGain = s.volumeGain,
                rmsDb = s.rmsDb,
                isSpeaking = s.isSpeaking,
                iceRestartCount = s.iceRestartCount,
            )
        }

        val decision = adaptiveVideo.currentDecision()
        val effectiveVideoActive = localRole == PeerRole.MAP_CAM ||
            (inVoiceCall && localCameraEnabled && !audioOnlySaver && decision.videoActive)

        _state.value = VoipMeshUiState(
            inVoiceCall = inVoiceCall && localRole != PeerRole.MAP_CAM,
            localPeerId = localPeerId,
            localRole = localRole,
            localMicMuted = localMicMuted || localRole == PeerRole.MAP_CAM,
            audioOnlySaver = audioOnlySaver,
            localCameraEnabled = localCameraEnabled && localRole != PeerRole.MAP_CAM,
            localVideoActive = effectiveVideoActive,
            videoTier = decision.tier,
            videoTierReason = decision.reason,
            mapCamStreaming = localRole == PeerRole.MAP_CAM || mapCamSharing,
            permissions = currentRoom?.permissions ?: RoomPermissions(),
            mapCamPeerId = currentRoom?.mapCamPeerId,
            activeSpeakerPeerId = loudestId,
            peers = snapshotPeers,
        )
    }
}
