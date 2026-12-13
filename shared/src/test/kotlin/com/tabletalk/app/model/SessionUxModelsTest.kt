package com.tabletalk.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionUxModelsTest {

    @Test
    fun dspSettings_defaultsHaveLocalMonitorJoinMutedAndPttOff() {
        val defaults = DspSettings()
        assertFalse(defaults.voipLocalMonitorEnabled)
        assertFalse(defaults.joinMutedByDefault)
        assertFalse(defaults.pushToTalkEnabled)
    }

    @Test
    fun pushToTalkEngine_resolvesInitialToggleAndHoldMuteStatesAcrossRoles() {
        assertFalse(PushToTalkEngine.resolveInitialCallMute(joinMutedByDefault = false, pushToTalkEnabled = false, localRole = PeerRole.PLAYER))
        assertTrue(PushToTalkEngine.resolveInitialCallMute(joinMutedByDefault = true, pushToTalkEnabled = false, localRole = PeerRole.PLAYER))
        assertTrue(PushToTalkEngine.resolveInitialCallMute(joinMutedByDefault = false, pushToTalkEnabled = true, localRole = PeerRole.GM))
        assertTrue(PushToTalkEngine.resolveInitialCallMute(joinMutedByDefault = false, pushToTalkEnabled = false, localRole = PeerRole.MAP_CAM))

        // Enabling PTT starts muted; disabling returns to open mic (unless MAP_CAM)
        assertTrue(PushToTalkEngine.resolveMuteForPttToggle(enablePtt = true, currentlyMuted = false, localRole = PeerRole.PLAYER))
        assertFalse(PushToTalkEngine.resolveMuteForPttToggle(enablePtt = false, currentlyMuted = true, localRole = PeerRole.PLAYER))
        assertTrue(PushToTalkEngine.resolveMuteForPttToggle(enablePtt = false, currentlyMuted = true, localRole = PeerRole.MAP_CAM))

        // Holding PTT unmutes only while pressed inside an active PTT voice call
        assertFalse(
            PushToTalkEngine.resolveMuteForPttHold(
                pressed = true,
                pushToTalkEnabled = true,
                inVoiceCall = true,
                localRole = PeerRole.PLAYER,
                currentMuted = true,
            ),
        )
        assertTrue(
            PushToTalkEngine.resolveMuteForPttHold(
                pressed = false,
                pushToTalkEnabled = true,
                inVoiceCall = true,
                localRole = PeerRole.PLAYER,
                currentMuted = false,
            ),
        )
        // Non-PTT call leaves mute state untouched on key/press events
        assertFalse(
            PushToTalkEngine.resolveMuteForPttHold(
                pressed = false,
                pushToTalkEnabled = false,
                inVoiceCall = true,
                localRole = PeerRole.GM,
                currentMuted = false,
            ),
        )
        assertTrue(
            PushToTalkEngine.resolveMuteForPttHold(
                pressed = true,
                pushToTalkEnabled = true,
                inVoiceCall = true,
                localRole = PeerRole.MAP_CAM,
                currentMuted = true,
            ),
        )
    }

    @Test
    fun sessionEventDiffer_suppressesInitialJoinAndEmitsTransitionsCleanly() {
        val differ = SessionEventDiffer()
        val pSelf = SharedTableParticipant("me", "Alex", "host", "USB-C", false, 4)
        val pAria = SharedTableParticipant("p2", "Aria", "listener", "AirPods", false, 12)
        val pBram = SharedTableParticipant("p3", "Bram", "listener", "Headset", false, 18)

        fun room(
            code: String = "D20X",
            participants: List<SharedTableParticipant> = listOf(pSelf, pAria),
            mapCamPeerId: String? = null,
            allowPlayersToDraw: Boolean = false,
        ) = SharedTableRoomState(
            roomCode = code,
            hostId = "me",
            hostName = "Alex",
            streamCodec = StreamCodec.AUTO_OPTIMAL,
            processingMode = ProcessingMode.LOW_LATENCY,
            fidelityMode = AudioFidelityMode.SPEECH_FAST,
            streamingActive = true,
            participants = participants,
            permissions = RoomPermissions(allowPlayersToDraw = allowPlayersToDraw),
            mapCamPeerId = mapCamPeerId,
        )

        // Initial room entry snapshot produces no noisy banner burst
        assertTrue(differ.diff(room(), myClientId = "me").isEmpty())

        // Player joins
        val joinEvents = differ.diff(room(participants = listOf(pSelf, pAria, pBram)), myClientId = "me")
        assertEquals(1, joinEvents.size)
        assertEquals("Bram joined the room", joinEvents[0].message)
        assertEquals(SessionBannerKind.INFO, joinEvents[0].kind)

        // Remote participant starts Map Cam + GM unlocks drawing
        val camDrawEvents = differ.diff(
            room(
                participants = listOf(pSelf, pAria, pBram),
                mapCamPeerId = "p2",
                allowPlayersToDraw = true,
            ),
            myClientId = "me",
        )
        assertEquals(2, camDrawEvents.size)
        assertEquals("Aria started sharing Map Cam", camDrawEvents[0].message)
        assertEquals(SessionBannerKind.SUCCESS, camDrawEvents[0].kind)
        assertEquals("GM unlocked battlemap drawing for players", camDrawEvents[1].message)

        // Local user takes over Map Cam + player leaves + GM locks drawing
        val multiEvents = differ.diff(
            room(
                participants = listOf(pSelf, pAria),
                mapCamPeerId = "me",
                allowPlayersToDraw = false,
            ),
            myClientId = "me",
        )
        assertEquals(3, multiEvents.size)
        assertEquals("Bram left the room", multiEvents[0].message)
        assertEquals("You are now sharing Map Cam", multiEvents[1].message)
        assertEquals("GM locked battlemap drawing to host only", multiEvents[2].message)
        assertEquals(SessionBannerKind.WARNING, multiEvents[2].kind)

        // Leaving room resets baseline so re-joining doesn't emit stale diffs
        assertTrue(differ.diff(null, myClientId = "me").isEmpty())
        assertTrue(differ.diff(room(participants = listOf(pSelf)), myClientId = "me").isEmpty())
    }
}
