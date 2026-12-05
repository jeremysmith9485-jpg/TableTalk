package com.tabletalk.app.network

import com.tabletalk.app.model.AudioFidelityMode
import com.tabletalk.app.model.IceCandidateSpec
import com.tabletalk.app.model.IceServerSpec
import com.tabletalk.app.model.PeerConnectionState
import com.tabletalk.app.model.PeerRole
import com.tabletalk.app.model.ProcessingMode
import com.tabletalk.app.model.SessionDescription
import com.tabletalk.app.model.SharedTableParticipant
import com.tabletalk.app.model.SharedTableRoomState
import com.tabletalk.app.model.StreamCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveVideoControllerTest {

    private class NoOpSignaling : VoipSignalingTransport {
        override fun sendOffer(targetPeerId: String, sdp: SessionDescription) {}
        override fun sendAnswer(targetPeerId: String, sdp: SessionDescription) {}
        override fun sendIceCandidate(targetPeerId: String, candidate: IceCandidateSpec) {}
        override fun sendPeerRole(role: PeerRole, targetPeerId: String?) {}
        override fun sendRoomPermissions(permissions: com.tabletalk.app.model.RoomPermissions) {}
        override fun sendParticipantVoiceState(voipJoined: Boolean, audioMuted: Boolean, videoEnabled: Boolean) {}
    }

    private class TrackingSession : RtcPeerSession {
        var sendAudio = false
        var receiveAudio = false
        var sendVideo = false
        var lastTier = VideoQualityTier.HD_720P
        var lastVideoActive = false

        override fun configureMedia(sendAudio: Boolean, receiveAudio: Boolean, sendVideo: Boolean) {
            this.sendAudio = sendAudio
            this.receiveAudio = receiveAudio
            this.sendVideo = sendVideo
        }

        override fun applyVideoEncodingProfile(tier: VideoQualityTier, active: Boolean) {
            this.lastTier = tier
            this.lastVideoActive = active
        }

        override fun createOffer(): SessionDescription? = null
        override fun createAnswer(): SessionDescription? = null
        override fun setLocalDescription(sdp: SessionDescription) {}
        override fun setRemoteDescription(sdp: SessionDescription) {}
        override fun rollbackLocalDescription() {}
        override fun addIceCandidate(candidate: IceCandidateSpec) {}
        override fun setReceiveAudioGain(gain: Float) {}
        override fun restartIce() {}
        override fun close() {}
    }

    @Test
    fun throttled300KbpsAnd5PercentLossStepsDownAndPreservesAudio() {
        val sessions = mutableMapOf<String, TrackingSession>()
        val coordinator = VoipMeshCoordinator(NoOpSignaling()) { peerId, _, _ ->
            TrackingSession().also { sessions[peerId] = it }
        }

        coordinator.onRoomState(
            "p1",
            SharedTableRoomState(
                roomCode = "ROOM",
                hostId = "p1",
                hostName = "GM",
                streamCodec = StreamCodec.AUTO_OPTIMAL,
                processingMode = ProcessingMode.LOW_LATENCY,
                fidelityMode = AudioFidelityMode.SPEECH_FAST,
                streamingActive = true,
                participants = listOf(
                    SharedTableParticipant("p1", "GM", "host", "Wired", false, 8, PeerRole.GM),
                    SharedTableParticipant("p2", "Aria", "listener", "Headphones", false, 15, PeerRole.PLAYER),
                    SharedTableParticipant("p3", "Borin", "listener", "Speaker", false, 20, PeerRole.PLAYER),
                ),
            ),
        )
        coordinator.joinVoiceCall()
        coordinator.setLocalCameraEnabled(true)

        assertEquals(VideoQualityTier.HD_720P, coordinator.state.value.videoTier)
        assertTrue(coordinator.state.value.localVideoActive)

        var t = 1000L
        val tiersSeen = mutableListOf(coordinator.state.value.videoTier)
        // Drive 300 kbps / 5% loss repeatedly -> must cascade 720p -> 360p -> 180p -> PAUSED while keeping audio active.
        repeat(8) {
            t += 2000L
            val dec = coordinator.reportNetworkQuality(
                NetworkQualitySample(
                    availableOutgoingBitrateBps = 300_000,
                    packetLossPercent = 5.0f,
                    rttMs = 120,
                    timestampMs = t,
                ),
            )
            assertEquals(4.0, dec.audioPriorityMultiplier, 1e-6)
            if (tiersSeen.last() != dec.tier) {
                tiersSeen.add(dec.tier)
            }
            for (s in sessions.values) {
                assertTrue("Audio send must stay active under video throttling", s.sendAudio)
                assertTrue("Audio receive must stay active under video throttling", s.receiveAudio)
            }
        }

        assertEquals(
            listOf(
                VideoQualityTier.HD_720P,
                VideoQualityTier.SD_360P,
                VideoQualityTier.LOW_180P,
                VideoQualityTier.PAUSED,
            ),
            tiersSeen,
        )
        assertFalse(coordinator.state.value.localVideoActive)
        assertFalse(sessions.getValue("p2").sendVideo)
        assertFalse(sessions.getValue("p3").lastVideoActive)
    }

    @Test
    fun audioOnlySaverImmediatelyPausesVideoAndResumesCleanly() {
        val controller = AdaptiveVideoController()
        assertTrue(controller.currentDecision().videoActive)

        val paused = controller.setAudioOnlySaver(true)
        assertEquals(VideoQualityTier.PAUSED, paused.tier)
        assertFalse(paused.videoActive)

        val ignoredRecovery = controller.evaluate(NetworkQualitySample(2_500_000, 0f, 20, 20_000L))
        assertFalse(ignoredRecovery.videoActive)

        val resumed = controller.setAudioOnlySaver(false)
        assertTrue(resumed.videoActive)
        assertEquals(VideoQualityTier.SD_360P, resumed.tier)
    }

    @Test
    fun recoveryHysteresisRequiresSustainedHeadroomAndCooldown() {
        val controller = AdaptiveVideoController(VideoQualityTier.PAUSED)
        var t = 10_000L

        // Single spike at t=10s must not jump immediately.
        controller.evaluate(NetworkQualitySample(2_000_000, 0f, 30, t))
        assertEquals(VideoQualityTier.PAUSED, controller.currentDecision().tier)

        // Sustained healthy samples lift PAUSED -> LOW_180P -> SD_360P -> HD_720P.
        repeat(5) {
            t += 2000L
            controller.evaluate(NetworkQualitySample(1_800_000, 0.2f, 35, t))
        }
        assertEquals(VideoQualityTier.LOW_180P, controller.currentDecision().tier)

        repeat(5) {
            t += 2000L
            controller.evaluate(NetworkQualitySample(1_800_000, 0.2f, 35, t))
        }
        assertEquals(VideoQualityTier.SD_360P, controller.currentDecision().tier)

        repeat(5) {
            t += 2000L
            controller.evaluate(NetworkQualitySample(1_800_000, 0.2f, 35, t))
        }
        assertEquals(VideoQualityTier.HD_720P, controller.currentDecision().tier)
    }
}
