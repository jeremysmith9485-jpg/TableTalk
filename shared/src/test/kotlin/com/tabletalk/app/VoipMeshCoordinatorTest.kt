package com.tabletalk.app

import com.tabletalk.app.audio.RemoteJitterBuffer
import com.tabletalk.app.model.AudioFidelityMode
import com.tabletalk.app.model.IceCandidateSpec
import com.tabletalk.app.model.IceServerSpec
import com.tabletalk.app.model.PeerConnectionState
import com.tabletalk.app.model.PeerRole
import com.tabletalk.app.model.ProcessingMode
import com.tabletalk.app.model.RoomPermissions
import com.tabletalk.app.model.SdpType
import com.tabletalk.app.model.SessionDescription
import com.tabletalk.app.model.SharedTableParticipant
import com.tabletalk.app.model.SharedTableRoomState
import com.tabletalk.app.model.SignalingState
import com.tabletalk.app.model.StreamCodec
import com.tabletalk.app.model.VoipMeshUiState
import com.tabletalk.app.network.MapSyncChannel
import com.tabletalk.app.network.RtcPeerEngineFactory
import com.tabletalk.app.network.RtcPeerSession
import com.tabletalk.app.network.RtcPeerSessionListener
import com.tabletalk.app.network.SharedTableClient
import com.tabletalk.app.network.VideoFrameSnapshot
import com.tabletalk.app.network.VoipDataChannelListener
import com.tabletalk.app.network.VoipMeshCoordinator
import com.tabletalk.app.network.VoipSignalingListener
import com.tabletalk.app.network.VoipSignalingTransport
import com.tabletalk.app.vision.MapCamFrameResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoipMeshCoordinatorTest {

    private class FakeSession(
        val ownerId: String,
        val remoteId: String,
        val listener: RtcPeerSessionListener,
    ) : RtcPeerSession {
        var lastSendAudio = false
        var lastReceiveAudio = false
        var lastSendVideo = false
        var lastMapVideoActive = false
        var lastGain = 1.0f
        var rollbackCount = 0
        var restartCount = 0
        var closed = false
        var offerSeq = 0
        var localSdp: SessionDescription? = null
        var remoteSdp: SessionDescription? = null
        val addedIce = ArrayList<IceCandidateSpec>()
        val sentDataMessages = ArrayList<Pair<String, String>>()
        val openDataChannels = HashSet<String>()

        override fun configureMedia(sendAudio: Boolean, receiveAudio: Boolean, sendVideo: Boolean) {
            lastSendAudio = sendAudio
            lastReceiveAudio = receiveAudio
            lastSendVideo = sendVideo
        }

        override fun applyMapVideoProfile(active: Boolean, maxFps: Int, maxBitrateBps: Int) {
            lastMapVideoActive = active
        }

        override fun createOffer(): SessionDescription {
            offerSeq++
            return SessionDescription(SdpType.OFFER, "v=0\r\n;offer:$ownerId->$remoteId#$offerSeq")
        }

        override fun createAnswer(): SessionDescription =
            SessionDescription(SdpType.ANSWER, "v=0\r\n;answer:$ownerId->$remoteId")

        override fun setLocalDescription(sdp: SessionDescription) {
            localSdp = sdp
        }

        override fun setRemoteDescription(sdp: SessionDescription) {
            remoteSdp = sdp
        }

        override fun rollbackLocalDescription() {
            rollbackCount++
            localSdp = null
        }

        override fun addIceCandidate(candidate: IceCandidateSpec) {
            addedIce.add(candidate)
        }

        override fun setReceiveAudioGain(gain: Float) {
            lastGain = gain
        }

        override fun restartIce() {
            restartCount++
        }

        override fun close() {
            closed = true
        }

        override fun sendDataChannelMessage(channelLabel: String, payload: String): Boolean {
            if (closed || channelLabel !in openDataChannels) return false
            sentDataMessages.add(channelLabel to payload)
            return true
        }

        override fun isDataChannelOpen(channelLabel: String): Boolean = !closed && channelLabel in openDataChannels
    }

    private class InMemoryBus {
        val transports = LinkedHashMap<String, PeerTransport>()
        val coordinators = LinkedHashMap<String, VoipMeshCoordinator>()
        val sessions = LinkedHashMap<String, LinkedHashMap<String, FakeSession>>()
        val queuedMessages = ArrayDeque<() -> Unit>()

        inner class PeerTransport(val localId: String) : VoipSignalingTransport {
            val sentRoles = ArrayList<Pair<PeerRole, String?>>()
            val sentPermissions = ArrayList<RoomPermissions>()
            val sentVoiceStates = ArrayList<Triple<Boolean, Boolean, Boolean>>()
            val sentMapCamSharing = ArrayList<Boolean>()

            override fun sendOffer(targetPeerId: String, sdp: SessionDescription) {
                queuedMessages.add {
                    coordinators[targetPeerId]?.onOfferReceived(localId, sdp)
                }
            }

            override fun sendAnswer(targetPeerId: String, sdp: SessionDescription) {
                queuedMessages.add {
                    coordinators[targetPeerId]?.onAnswerReceived(localId, sdp)
                }
            }

            override fun sendIceCandidate(targetPeerId: String, candidate: IceCandidateSpec) {
                queuedMessages.add {
                    coordinators[targetPeerId]?.onIceCandidateReceived(localId, candidate)
                }
            }

            override fun sendPeerRole(role: PeerRole, targetPeerId: String?) {
                sentRoles.add(role to targetPeerId)
            }

            override fun sendRoomPermissions(permissions: RoomPermissions) {
                sentPermissions.add(permissions)
            }

            override fun sendParticipantVoiceState(voipJoined: Boolean, audioMuted: Boolean, videoEnabled: Boolean) {
                sentVoiceStates.add(Triple(voipJoined, audioMuted, videoEnabled))
            }

            override fun sendMapCamSharing(sharing: Boolean) {
                sentMapCamSharing.add(sharing)
            }
        }

        fun createPeer(peerId: String): VoipMeshCoordinator {
            val t = PeerTransport(peerId)
            transports[peerId] = t
            val sessionMap = LinkedHashMap<String, FakeSession>()
            sessions[peerId] = sessionMap
            val coord = VoipMeshCoordinator(
                signaling = t,
                engineFactory = RtcPeerEngineFactory { remoteId, _, listener ->
                    val fs = FakeSession(peerId, remoteId, listener)
                    sessionMap[remoteId] = fs
                    fs
                },
            )
            coordinators[peerId] = coord
            return coord
        }

        fun pumpAll() {
            while (queuedMessages.isNotEmpty()) {
                queuedMessages.removeFirst().invoke()
            }
        }
    }

    private fun makeRoom(
        peerIds: List<String>,
        hostId: String = peerIds.first(),
        mapCamId: String? = null,
    ): SharedTableRoomState {
        val participants = ArrayList<SharedTableParticipant>()
        for ((idx, id) in peerIds.withIndex()) {
            val isHost = id == hostId
            participants.add(
                SharedTableParticipant(
                    id = id,
                    name = "Peer $idx",
                    role = if (isHost) "host" else "listener",
                    headphoneLabel = "Headphones",
                    isMuted = false,
                    rttMs = 12,
                    peerRole = if (isHost) PeerRole.GM else PeerRole.PLAYER,
                    voipJoined = true,
                    audioMuted = false,
                    videoEnabled = false,
                ),
            )
        }
        if (mapCamId != null) {
            participants.add(
                SharedTableParticipant(
                    id = mapCamId,
                    name = "Overhead Cam",
                    role = "listener",
                    headphoneLabel = "Dedicated Map Cam",
                    isMuted = true,
                    rttMs = 10,
                    peerRole = PeerRole.MAP_CAM,
                    voipJoined = false,
                    audioMuted = true,
                    videoEnabled = true,
                ),
            )
        }
        return SharedTableRoomState(
            roomCode = "ABCD",
            hostId = hostId,
            hostName = "Peer 0",
            streamCodec = StreamCodec.AUTO_OPTIMAL,
            processingMode = ProcessingMode.LOW_LATENCY,
            fidelityMode = AudioFidelityMode.SPEECH_FAST,
            streamingActive = true,
            participants = participants,
            maxVoipPeers = 6,
            voipEnabled = true,
            permissions = RoomPermissions(allowPlayersToDraw = false),
            mapCamPeerId = mapCamId,
        )
    }

    @Test
    fun sixPeerFullMesh_handlesSimultaneousGlareAndEarlyIceBuffering() {
        val bus = InMemoryBus()
        val ids = listOf("p1", "p2", "p3", "p4", "p5", "p6")
        val coords = ids.associateWith { bus.createPeer(it) }
        val room = makeRoom(ids)

        // All 6 join simultaneously so every link generates dual offers (maximum glare!)
        ids.forEach { id ->
            val c = coords.getValue(id)
            c.onIceServersUpdated(listOf(IceServerSpec(listOf("stun:stun.l.google.com:19302"))))
            c.onRoomState(id, room)
            c.joinVoiceCall()
        }

        // Send early remote ICE candidate before delivering offers/answers on link p6 -> p1 (polite p1 buffers pre-SDP)
        val earlyCand = IceCandidateSpec("0", 0, "candidate:early 1 UDP 2122 10.0.0.1 5000 typ host")
        bus.sessions.getValue("p6").getValue("p1").listener.onLocalIceCandidate("p1", earlyCand)

        bus.pumpAll()

        // Mark all peer sessions connected after SDP settles
        for (a in ids) {
            for (b in ids) {
                if (a != b) {
                    val s = bus.sessions.getValue(a).getValue(b)
                    s.listener.onConnectionStateChanged(b, PeerConnectionState.CONNECTED)
                    assertEquals(SignalingState.STABLE, coords.getValue(a).state.value.peers.getValue(b).signalingState)
                    assertEquals(PeerConnectionState.CONNECTED, coords.getValue(a).state.value.peers.getValue(b).connectionState)
                }
            }
            assertEquals(5, coords.getValue(a).state.value.peers.size)
        }

        // Verify polite peer rolled back colliding offer and impolite peer accepted answer, plus early ICE flushed
        val s1on6 = bus.sessions.getValue("p1").getValue("p6")
        assertTrue("Expected early ICE candidate flushed into p1->p6 session", s1on6.addedIce.contains(earlyCand))
        assertTrue(s1on6.rollbackCount >= 1)
    }

    @Test
    fun gmDisconnectAndTransfer_closesDepartedSessionsAndUpdatesRoles() {
        val bus = InMemoryBus()
        val ids = listOf("p1", "p2", "p3")
        val coords = ids.associateWith { bus.createPeer(it) }
        val room = makeRoom(ids, hostId = "p1")

        ids.forEach { id ->
            val c = coords.getValue(id)
            c.onRoomState(id, room)
            c.joinVoiceCall()
        }
        bus.pumpAll()

        val p1OnP2 = bus.sessions.getValue("p2").getValue("p1")
        val p1OnP3 = bus.sessions.getValue("p3").getValue("p1")
        assertFalse(p1OnP2.closed)

        val transferredRoom = makeRoom(listOf("p2", "p3"), hostId = "p2")
        coords.getValue("p2").onPeerLeft("p1")
        coords.getValue("p2").onRoomState("p2", transferredRoom)
        coords.getValue("p3").onPeerLeft("p1")
        coords.getValue("p3").onRoomState("p3", transferredRoom)

        assertTrue(p1OnP2.closed)
        assertTrue(p1OnP3.closed)
        assertEquals(PeerRole.GM, coords.getValue("p2").state.value.localRole)
        assertNull(coords.getValue("p2").state.value.peers["p1"])
        assertEquals(1, coords.getValue("p2").state.value.peers.size)
    }

    @Test
    fun dedicatedMapCam_staysMutedDoesNotUseVoiceSlotAndPublishesVideoOnly() {
        val bus = InMemoryBus()
        val voiceIds = listOf("p1", "p2", "p3", "p4", "p5", "p6")
        val allCoords = (voiceIds + "cam1").associateWith { bus.createPeer(it) }
        val room = makeRoom(voiceIds, hostId = "p1", mapCamId = "cam1")

        val camCoord = allCoords.getValue("cam1")
        camCoord.onRoomState("cam1", room)
        camCoord.joinVoiceCall() // MAP_CAM must refuse audio and remain muted

        val camState = camCoord.state.value
        assertEquals(PeerRole.MAP_CAM, camState.localRole)
        assertFalse(camState.inVoiceCall)
        assertTrue(camState.localMicMuted)
        assertEquals("cam1", camState.mapCamPeerId)
        // Map cam should NOT consume a voice slot or send/receive audio on any peer
        for ((_, peerState) in camState.peers) {
            assertFalse(peerState.sendAudio)
            assertFalse(peerState.receiveAudio)
            assertTrue(peerState.sendVideo)
        }

        val hostCoord = allCoords.getValue("p1")
        hostCoord.onRoomState("p1", room)
        hostCoord.joinVoiceCall()
        val hostPeers = hostCoord.state.value.peers
        // 5 remote voice peers + 1 map_cam = 6 remote peer entries tracked by host
        assertEquals(6, hostPeers.size)
        val camViewedByHost = hostPeers.getValue("cam1")
        assertFalse(camViewedByHost.sendAudio)
        assertFalse(camViewedByHost.receiveAudio)
    }

    @Test
    fun peerControlsSpeakingHysteresisAndIceRestartRecovery() {
        val bus = InMemoryBus()
        val p1 = bus.createPeer("p1")
        val p2 = bus.createPeer("p2")
        val room = makeRoom(listOf("p1", "p2"), hostId = "p1")

        p1.onRoomState("p1", room)
        p2.onRoomState("p2", room)
        p1.joinVoiceCall()
        p2.joinVoiceCall()
        bus.pumpAll()

        // Speaking hysteresis (-48 on, -54 off)
        p1.updatePeerAudioLevel("p2", -50f)
        assertFalse(p1.state.value.peers.getValue("p2").isSpeaking)
        p1.updatePeerAudioLevel("p2", -42f)
        assertTrue(p1.state.value.peers.getValue("p2").isSpeaking)
        assertEquals("p2", p1.state.value.activeSpeakerPeerId)
        p1.updatePeerAudioLevel("p2", -52f) // stays speaking in hysteresis band
        assertTrue(p1.state.value.peers.getValue("p2").isSpeaking)
        p1.updatePeerAudioLevel("p2", -58f)
        assertFalse(p1.state.value.peers.getValue("p2").isSpeaking)
        assertNull(p1.state.value.activeSpeakerPeerId)

        // Volume gain clamping & local mute
        p1.setPeerVolume("p2", 5.0f)
        val sess2on1 = bus.sessions.getValue("p1").getValue("p2")
        assertEquals(2.0f, sess2on1.lastGain, 0.001f)
        p1.setPeerLocalMuted("p2", true)
        assertEquals(0.0f, sess2on1.lastGain, 0.001f)

        // Permissions only sent by GM
        p2.setRoomPermissions(RoomPermissions(allowPlayersToDraw = true))
        assertTrue(bus.transports.getValue("p2").sentPermissions.isEmpty())
        p1.setRoomPermissions(RoomPermissions(allowPlayersToDraw = true))
        assertEquals(1, bus.transports.getValue("p1").sentPermissions.size)

        // ICE restart up to 3 times on disconnect
        sess2on1.listener.onConnectionStateChanged("p2", PeerConnectionState.DISCONNECTED)
        assertEquals(1, sess2on1.restartCount)
        sess2on1.listener.onConnectionStateChanged("p2", PeerConnectionState.CONNECTED)
        assertEquals(0, p1.state.value.peers.getValue("p2").iceRestartCount)
    }

    @Test
    fun sharedTableClient_parsesWelcomeIceV2RoomStateAndRtcSignals() {
        val client = SharedTableClient(
            jitterBuffer = RemoteJitterBuffer(),
            localSampleRateProvider = { 48000 },
        )
        val receivedOffers = ArrayList<Pair<String, SessionDescription>>()
        val receivedRooms = ArrayList<SharedTableRoomState>()
        val leftPeers = ArrayList<String>()

        client.voipSignalingListener = object : VoipSignalingListener {
            override fun onIceServersUpdated(iceServers: List<IceServerSpec>) {}
            override fun onRoomState(localPeerId: String?, room: SharedTableRoomState) {
                receivedRooms.add(room)
            }
            override fun onPeerLeft(peerId: String) {
                leftPeers.add(peerId)
            }
            override fun onRoomClosed() {}
            override fun onOfferReceived(fromPeerId: String, sdp: SessionDescription) {
                receivedOffers.add(fromPeerId to sdp)
            }
            override fun onAnswerReceived(fromPeerId: String, sdp: SessionDescription) {}
            override fun onIceCandidateReceived(fromPeerId: String, candidate: IceCandidateSpec) {}
        }

        client.handleJsonMessageForTest(
            """{"type":"welcome","clientId":"c1","protocolVersion":2,"iceServers":[{"urls":["stun:stun.l.google.com:19302"]},{"urls":["turn:t.local:3478"],"username":"u","credential":"p"}]}"""
        )
        assertEquals("c1", client.uiState.value.myClientId)
        assertEquals(2, client.uiState.value.iceServers.size)
        assertEquals("u", client.uiState.value.iceServers[1].username)

        client.handleJsonMessageForTest(
            """{"type":"room:state","room":{"roomCode":"WXYZ","hostId":"c1","hostName":"GM","streamCodec":"adpcm_4bit","processingMode":"low_latency","audioFidelityMode":"speech_fast","streamingActive":true,"maxVoipPeers":6,"voipEnabled":true,"permissions":{"allowPlayersToDraw":true},"mapCamPeerId":"cam9","participants":[{"id":"c1","name":"GM","role":"host","headphoneLabel":"USB","isMuted":false,"rttMs":9,"peerRole":"gm","voipJoined":true,"audioMuted":false,"videoEnabled":true},{"id":"cam9","name":"Map Cam","role":"listener","headphoneLabel":"Dedicated Map Cam","isMuted":true,"rttMs":12,"peerRole":"map_cam","voipJoined":false,"audioMuted":true,"videoEnabled":true}]}}"""
        )
        assertEquals(1, receivedRooms.size)
        val room = receivedRooms[0]
        assertTrue(room.permissions.allowPlayersToDraw)
        assertEquals("cam9", room.mapCamPeerId)
        assertEquals(PeerRole.MAP_CAM, room.participants[1].peerRole)

        client.handleJsonMessageForTest(
            """{"type":"rtc:offer","fromPeerId":"c2","sdp":{"type":"offer","sdp":"v=0\r\n"}}"""
        )
        assertEquals(1, receivedOffers.size)
        assertEquals("c2", receivedOffers[0].first)

        client.handleJsonMessageForTest("""{"type":"peer:left","peerId":"c2"}""")
        assertEquals(listOf("c2"), leftPeers)
    }

    @Test
    fun gmPermissionToggleUpdatesOptimisticallyAndRejectsNonGm() {
        val bus = InMemoryBus()
        val gm = bus.createPeer("p-gm")
        val p1 = bus.createPeer("p-1")
        val initialRoom = makeRoom(listOf("p-gm", "p-1"), hostId = "p-gm")
        gm.onRoomState("p-gm", initialRoom)
        p1.onRoomState("p-1", initialRoom)

        assertFalse(gm.state.value.permissions.allowPlayersToDraw)
        assertFalse(p1.state.value.permissions.allowPlayersToDraw)

        // Non-GM attempt is ignored
        p1.setRoomPermissions(RoomPermissions(allowPlayersToDraw = true))
        assertTrue(bus.transports["p-1"]!!.sentPermissions.isEmpty())
        assertFalse(p1.state.value.permissions.allowPlayersToDraw)

        // GM toggle updates local state immediately and emits signaling update
        gm.setRoomPermissions(RoomPermissions(allowPlayersToDraw = true))
        assertTrue(gm.state.value.permissions.allowPlayersToDraw)
        assertEquals(listOf(RoomPermissions(allowPlayersToDraw = true)), bus.transports["p-gm"]!!.sentPermissions)

        // Server broadcast confirms to p1
        val updatedRoom = initialRoom.copy(permissions = RoomPermissions(allowPlayersToDraw = true))
        p1.onRoomState("p-1", updatedRoom)
        assertTrue(p1.state.value.permissions.allowPlayersToDraw)
    }

    @Test
    fun mapSyncActiveConnectsDataChannelsWithoutVoiceAndRoutesPayloads() {
        val bus = InMemoryBus()
        val gm = bus.createPeer("gm")
        val p1 = bus.createPeer("p1")
        val room = makeRoom(listOf("gm", "p1"), hostId = "gm")

        val disconnectedEvents = ArrayList<String>()
        val gmChannel = MapSyncChannel()
        gmChannel.updateRoomContext(true, "gm", "GM", PeerRole.GM, "gm", allowPlayersToDraw = false)
        gm.dataChannelListener = object : VoipDataChannelListener {
            override fun onDataChannelOpen(peerId: String, channelLabel: String) {
                gmChannel.onDataChannelOpen(peerId, channelLabel)
            }

            override fun onDataChannelMessage(peerId: String, channelLabel: String, payload: String) {
                gmChannel.onDataChannelMessage(peerId, channelLabel, payload)
            }

            override fun onPeerDisconnected(peerId: String) {
                disconnectedEvents.add(peerId)
                gmChannel.onPeerDisconnected(peerId)
            }
        }
        gmChannel.transport = gm

        gm.onRoomState("gm", room)
        p1.onRoomState("p1", room)

        // Before mapSyncActive or joinVoiceCall, no peer slots exist for voice-only player p1
        assertTrue(gm.state.value.peers.isEmpty())

        gm.setMapSyncActive(true)
        p1.setMapSyncActive(true)
        bus.pumpAll()

        // Connected without voice call: sendAudio=false, receiveAudio=false, sendVideo=false
        val gmPeer = gm.state.value.peers["p1"]!!
        assertFalse(gm.state.value.inVoiceCall)
        assertFalse(gmPeer.sendAudio)
        assertFalse(gmPeer.receiveAudio)
        assertFalse(gmPeer.sendVideo)

        val sessOnGm = bus.sessions.getValue("gm").getValue("p1")
        sessOnGm.openDataChannels.add(VoipMeshCoordinator.MAP_STATE_CHANNEL)
        sessOnGm.openDataChannels.add(VoipMeshCoordinator.MAP_EPHEMERAL_CHANNEL)
        sessOnGm.listener.onDataChannelOpen("p1", VoipMeshCoordinator.MAP_STATE_CHANNEL)

        assertTrue(sessOnGm.sentDataMessages.any { it.first == VoipMeshCoordinator.MAP_STATE_CHANNEL })

        // Simulated remote pointer arrival and clean disconnect notification
        sessOnGm.listener.onDataChannelMessage(
            "p1",
            VoipMeshCoordinator.MAP_EPHEMERAL_CHANNEL,
            """{"t":"ptr","pid":"p1","n":"P1","x":0.4,"y":0.5,"c":4293870660,"a":true,"seq":1,"ts":1}""",
        )
        assertTrue(gmChannel.state.value.remotePointers.containsKey("p1"))

        gm.onPeerLeft("p1")
        assertEquals(listOf("p1"), disconnectedEvents)
        assertFalse(gmChannel.state.value.remotePointers.containsKey("p1"))
    }

    @Test
    fun sharedRoomMapCam_singleBroadcasterTakeoverAndFrameResolverIsolation() {
        val bus = InMemoryBus()
        val gm = bus.createPeer("gm")
        val p1 = bus.createPeer("p1")
        val p2 = bus.createPeer("p2")
        val room = makeRoom(listOf("gm", "p1", "p2"), hostId = "gm")

        gm.onRoomState("gm", room)
        p1.onRoomState("p1", room)
        p2.onRoomState("p2", room)
        gm.joinVoiceCall()
        p1.joinVoiceCall()
        p2.joinVoiceCall()
        bus.pumpAll()

        // GM starts sharing Map Cam -> sends mapCamSharing(true), updates mapCamPeerId, and enables map video profile
        gm.setMapCamSharing(true)
        assertEquals(listOf(true), bus.transports.getValue("gm").sentMapCamSharing)
        assertEquals("gm", gm.state.value.mapCamPeerId)
        assertTrue(gm.state.value.mapCamStreaming)
        assertTrue(bus.sessions.getValue("gm").getValue("p1").lastMapVideoActive)

        // Room broadcasts that p2 has taken over Map Cam -> GM must auto-stop its map stream
        val p2CamRoom = room.copy(mapCamPeerId = "p2")
        gm.onRoomState("gm", p2CamRoom)
        assertFalse(gm.state.value.mapCamStreaming)
        assertEquals("p2", gm.state.value.mapCamPeerId)
        assertFalse(bus.sessions.getValue("gm").getValue("p1").lastMapVideoActive)

        // Frame resolver isolation: viewer p1 with a stale local frame must still see ONLY gm's remote stream
        val gmRoom = room.copy(mapCamPeerId = "gm")
        val remoteSnap = VideoFrameSnapshot("map:gm", 4, 4, IntArray(16) { 0xFF00FF00.toInt() }, 100L)
        val staleLocalSnap = VideoFrameSnapshot("map_local", 4, 4, IntArray(16) { 0xFFFF0000.toInt() }, 200L)
        val resolved = MapCamFrameResolver.resolve(
            inRoom = true,
            localPeerId = "p1",
            room = gmRoom,
            voipState = VoipMeshUiState(localPeerId = "p1", localRole = PeerRole.PLAYER, mapCamPeerId = "gm"),
            localMapCamActive = true,
            videoFrames = mapOf(
                "map:gm" to remoteSnap,
                "map_local" to staleLocalSnap,
            ),
        )
        assertTrue(resolved.isViewingRemoteBroadcaster)
        assertFalse(resolved.isLocalBroadcaster)
        assertEquals("gm", resolved.broadcasterPeerId)
        assertEquals(remoteSnap, resolved.activeFrame)
    }
}
