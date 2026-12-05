package com.tabletalk.app.vision

import com.tabletalk.app.model.AudioFidelityMode
import com.tabletalk.app.model.IceCandidateSpec
import com.tabletalk.app.model.PeerRole
import com.tabletalk.app.model.ProcessingMode
import com.tabletalk.app.model.SessionDescription
import com.tabletalk.app.model.SharedTableParticipant
import com.tabletalk.app.model.SharedTableRoomState
import com.tabletalk.app.model.StreamCodec
import com.tabletalk.app.network.RtcPeerEngineFactory
import com.tabletalk.app.network.RtcPeerSession
import com.tabletalk.app.network.VoipMeshCoordinator
import com.tabletalk.app.network.VoipSignalingTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.math.abs

class KeystoneI420WarperTest {

    private fun rgbToY(r: Int, g: Int, b: Int): Byte =
        (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).coerceIn(16, 235).toByte()

    private fun rgbToU(r: Int, g: Int, b: Int): Byte =
        (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(16, 240).toByte()

    private fun rgbToV(r: Int, g: Int, b: Int): Byte =
        (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(16, 240).toByte()

    @Test
    fun oblique40DegreeGriddedMatWarpsToOrthogonal1080p() {
        val srcW = 1920
        val srcH = 1080
        // ~40 deg oblique perspective trapezoid inside 1920x1080 raw frame.
        val tiltedPx = listOf(
            Point2f(420f, 160f),
            Point2f(1500f, 210f),
            Point2f(1780f, 940f),
            Point2f(140f, 900f),
        )
        val rectPx = listOf(
            Point2f(0f, 0f),
            Point2f((srcW - 1).toFloat(), 0f),
            Point2f((srcW - 1).toFloat(), (srcH - 1).toFloat()),
            Point2f(0f, (srcH - 1).toFloat()),
        )
        val srcToDst = HomographySolver.solve(tiltedPx, rectPx)
        assertNotNull(srcToDst)
        srcToDst!!

        val srcY = ByteBuffer.allocateDirect(srcW * srcH)
        val cw = srcW / 2
        val ch = srcH / 2
        val srcU = ByteBuffer.allocateDirect(cw * ch)
        val srcV = ByteBuffer.allocateDirect(cw * ch)

        // Draw tilted 16x9 checkerboard of 120x120 tabletop grid squares into raw I420 buffers.
        for (y in 0 until srcH) {
            for (x in 0 until srcW) {
                val (u, v) = srcToDst.mapPoint(x.toDouble(), y.toDouble())
                val inside = u >= 0.0 && u < srcW && v >= 0.0 && v < srcH
                val dark = if (inside) ((((u.toInt() / 120) + (v.toInt() / 120)) and 1) == 0) else false
                val luma = if (!inside) 40 else if (dark) 30 else 225
                srcY.put(y * srcW + x, rgbToY(luma, luma, luma))
            }
        }
        for (cy in 0 until ch) {
            for (cx in 0 until cw) {
                val (u, v) = srcToDst.mapPoint((cx * 2 + 0.5), (cy * 2 + 0.5))
                val dark = if (u >= 0.0 && u < srcW && v >= 0.0 && v < srcH) {
                    ((((u.toInt() / 120) + (v.toInt() / 120)) and 1) == 0)
                } else {
                    false
                }
                val r = if (dark) 30 else 225
                val g = if (dark) 40 else 230
                val b = if (dark) 120 else 210
                srcU.put(cy * cw + cx, rgbToU(r, g, b))
                srcV.put(cy * cw + cx, rgbToV(r, g, b))
            }
        }

        val normCorners = QuadCorners(
            topLeft = Point2f(420f / (srcW - 1), 160f / (srcH - 1)),
            topRight = Point2f(1500f / (srcW - 1), 210f / (srcH - 1)),
            bottomRight = Point2f(1780f / (srcW - 1), 940f / (srcH - 1)),
            bottomLeft = Point2f(140f / (srcW - 1), 900f / (srcH - 1)),
        )
        val cfg = MapCamCalibrationConfig(
            cameraId = "back-0",
            corners = normCorners,
            aspectPreset = AspectRatioPreset.WIDESCREEN_16_9,
            targetMaxDim = 1920,
        )

        val warper = KeystoneI420Warper()
        val geom = warper.resolveOutputGeometry(srcW, srcH, srcRotationDeg = 0, config = cfg)
        assertEquals(1920, geom.width)
        assertEquals(1080, geom.height)

        val dstY = ByteBuffer.allocateDirect(geom.width * geom.height)
        val dstU = ByteBuffer.allocateDirect((geom.width / 2) * (geom.height / 2))
        val dstV = ByteBuffer.allocateDirect((geom.width / 2) * (geom.height / 2))

        repeat(2) {
            warper.warpI420(
                srcWidth = srcW,
                srcHeight = srcH,
                srcY = srcY,
                srcStrideY = srcW,
                srcU = srcU,
                srcStrideU = cw,
                srcV = srcV,
                srcStrideV = cw,
                srcRotationDeg = 0,
                config = cfg,
                dstY = dstY,
                dstStrideY = geom.width,
                dstU = dstU,
                dstStrideU = geom.width / 2,
                dstV = dstV,
                dstStrideV = geom.width / 2,
            )
        }

        var mismatches = 0
        for (ty in 0 until 9) {
            for (tx in 0 until 16) {
                val px = tx * 120 + 60
                val py = ty * 120 + 60
                val ySample = dstY.get(py * geom.width + px).toInt() and 0xFF
                val expectDark = ((tx + ty) and 1) == 0
                if ((expectDark && ySample > 95) || (!expectDark && ySample < 175)) {
                    mismatches++
                }
            }
        }
        assertEquals("Expected orthogonal 16x9 deskewed mat tile centers", 0, mismatches)
    }

    @Test
    fun sensorRotation90ProducesUprightRectifiedOutput() {
        // Upright image should be 320w x 180h when raw sensor buffer is 180w x 320h rotated 90 deg CW.
        val rawW = 180
        val rawH = 320
        val dispW = 320
        val dispH = 180

        val srcY = ByteBuffer.allocateDirect(rawW * rawH)
        val cw = rawW / 2
        val ch = rawH / 2
        val srcU = ByteBuffer.allocateDirect(cw * ch)
        val srcV = ByteBuffer.allocateDirect(cw * ch)

        // Paint left half of upright display (ux < dispW/2) dark (35) and right half bright (220).
        // Under 90 deg CW sensor rotation: ux = rawH - 1 - ry, uy = rx  ==> rx = uy, ry = rawH - 1 - ux.
        for (ry in 0 until rawH) {
            val ux = rawH - 1 - ry
            val valY: Byte = (if (ux < dispW / 2) 35 else 220).toByte()
            for (rx in 0 until rawW) {
                srcY.put(ry * rawW + rx, valY)
            }
        }
        for (cy in 0 until ch) {
            for (cx in 0 until cw) {
                srcU.put(cy * cw + cx, 128.toByte())
                srcV.put(cy * cw + cx, 128.toByte())
            }
        }

        val cfg = MapCamCalibrationConfig(
            corners = QuadCorners(
                Point2f(0f, 0f),
                Point2f(1f, 0f),
                Point2f(1f, 1f),
                Point2f(0f, 1f),
            ),
            aspectPreset = AspectRatioPreset.WIDESCREEN_16_9,
            targetMaxDim = 640,
        )
        val warper = KeystoneI420Warper()
        val geom = warper.resolveOutputGeometry(rawW, rawH, srcRotationDeg = 90, config = cfg)
        assertEquals(640, geom.width)
        assertEquals(360, geom.height)

        val dstY = ByteBuffer.allocateDirect(geom.width * geom.height)
        val dstU = ByteBuffer.allocateDirect((geom.width / 2) * (geom.height / 2))
        val dstV = ByteBuffer.allocateDirect((geom.width / 2) * (geom.height / 2))
        warper.warpI420(
            rawW, rawH, srcY, rawW, srcU, cw, srcV, cw,
            srcRotationDeg = 90, config = cfg,
            dstY = dstY, dstStrideY = geom.width,
            dstU = dstU, dstStrideU = geom.width / 2,
            dstV = dstV, dstStrideV = geom.width / 2,
        )

        val leftY = dstY.get(180 * geom.width + 80).toInt() and 0xFF
        val rightY = dstY.get(180 * geom.width + 560).toInt() and 0xFF
        assertTrue("Left side should stay dark ($leftY)", leftY < 60)
        assertTrue("Right side should stay bright ($rightY)", rightY > 195)
    }

    @Test
    fun mapCamPresetCodecRoundTripsPerCameraPresets() {
        val original = mapOf(
            "back-wide" to MapCamCalibrationConfig(
                cameraId = "back-wide",
                presetName = "Overhead Tripod",
                corners = QuadCorners(
                    Point2f(0.11f, 0.09f),
                    Point2f(0.88f, 0.12f),
                    Point2f(0.95f, 0.91f),
                    Point2f(0.05f, 0.87f),
                ),
                aspectPreset = AspectRatioPreset.TABLE_4_3,
                quarterTurns = 1,
                focusExposureLocked = true,
                targetFps = 24,
                targetMaxDim = 1920,
                dimScreenWhenDedicated = true,
                lockLandscape = true,
            ),
            "usb-arm" to MapCamCalibrationConfig(
                cameraId = "usb-arm",
                presetName = "USB Boom",
                aspectPreset = AspectRatioPreset.SQUARE_1_1,
                quarterTurns = 2,
                targetFps = 15,
            ),
        )
        val encoded = MapCamPresetCodec.encodePresets(original)
        val decoded = MapCamPresetCodec.decodePresets(encoded)
        assertEquals(2, decoded.size)
        val back = decoded.getValue("back-wide")
        assertEquals("Overhead Tripod", back.presetName)
        assertEquals(AspectRatioPreset.TABLE_4_3, back.aspectPreset)
        assertEquals(1, back.quarterTurns)
        assertTrue(back.focusExposureLocked)
        assertEquals(24, back.targetFps)
        assertTrue(abs(back.corners.topLeft.x - 0.11f) < 1e-4f)
        assertEquals(AspectRatioPreset.SQUARE_1_1, decoded.getValue("usb-arm").aspectPreset)
    }

    @Test
    fun dedicatedMapCamStreams1080pToNonVoiceViewersWhileRemainingMuted() {
        class TrackSession : RtcPeerSession {
            var lastMapActive = false
            var lastMapFps = 0
            var lastMapBitrate = 0
            var sendAudio = false
            var receiveAudio = false
            var sendVideo = false
            override fun configureMedia(sendAudio: Boolean, receiveAudio: Boolean, sendVideo: Boolean) {
                this.sendAudio = sendAudio
                this.receiveAudio = receiveAudio
                this.sendVideo = sendVideo
            }
            override fun applyMapVideoProfile(active: Boolean, maxFps: Int, maxBitrateBps: Int) {
                lastMapActive = active
                lastMapFps = maxFps
                lastMapBitrate = maxBitrateBps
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

        val noOpSig = object : VoipSignalingTransport {
            override fun sendOffer(targetPeerId: String, sdp: SessionDescription) {}
            override fun sendAnswer(targetPeerId: String, sdp: SessionDescription) {}
            override fun sendIceCandidate(targetPeerId: String, candidate: IceCandidateSpec) {}
            override fun sendPeerRole(role: PeerRole, targetPeerId: String?) {}
            override fun sendRoomPermissions(permissions: com.tabletalk.app.model.RoomPermissions) {}
            override fun sendParticipantVoiceState(voipJoined: Boolean, audioMuted: Boolean, videoEnabled: Boolean) {}
        }

        val camSessions = mutableMapOf<String, TrackSession>()
        val camCoord = VoipMeshCoordinator(noOpSig, RtcPeerEngineFactory { id, _, _ ->
            TrackSession().also { camSessions[id] = it }
        })
        val viewerSessions = mutableMapOf<String, TrackSession>()
        val viewerCoord = VoipMeshCoordinator(noOpSig, RtcPeerEngineFactory { id, _, _ ->
            TrackSession().also { viewerSessions[id] = it }
        })

        val room = SharedTableRoomState(
            roomCode = "MAP1",
            hostId = "viewer1",
            hostName = "GM",
            streamCodec = StreamCodec.AUTO_OPTIMAL,
            processingMode = ProcessingMode.LOW_LATENCY,
            fidelityMode = AudioFidelityMode.SPEECH_FAST,
            streamingActive = true,
            participants = listOf(
                SharedTableParticipant("viewer1", "GM", "host", "Wired", false, 8, PeerRole.GM),
                SharedTableParticipant("cam1", "Overhead", "listener", "Dedicated Map Cam", true, 12, PeerRole.MAP_CAM, voipJoined = false, audioMuted = true, videoEnabled = true),
            ),
            mapCamPeerId = "cam1",
        )

        camCoord.setMapTargetFps(20)
        camCoord.onRoomState("cam1", room)
        val camSess = camSessions.getValue("viewer1")
        assertFalse(camSess.sendAudio)
        assertFalse(camSess.receiveAudio)
        assertFalse(camSess.sendVideo)
        assertTrue(camSess.lastMapActive)
        assertEquals(20, camSess.lastMapFps)
        assertEquals(2_000_000, camSess.lastMapBitrate)
        assertTrue(camCoord.state.value.mapCamStreaming)
        assertTrue(camCoord.state.value.localMicMuted)

        // Viewer has NOT joined voice call yet, yet still receives Dedicated Map Cam stream!
        viewerCoord.onRoomState("viewer1", room)
        assertEquals(setOf("cam1"), viewerSessions.keys)
        val vSess = viewerSessions.getValue("cam1")
        assertFalse(vSess.sendAudio)
        assertFalse(vSess.receiveAudio)
        assertFalse(vSess.lastMapActive)
    }
}
