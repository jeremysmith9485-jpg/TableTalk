package com.tabletalk.app

import com.tabletalk.app.audio.TableLayoutClass
import com.tabletalk.app.audio.VoipPeerAudioMixer
import com.tabletalk.app.data.CharacterSheetStore
import com.tabletalk.app.data.NotesStore
import com.tabletalk.app.model.AudioFidelityMode
import com.tabletalk.app.model.CanvasTheme
import com.tabletalk.app.model.FloatingMiniSheetEngine
import com.tabletalk.app.model.FloatingMiniSheetState
import com.tabletalk.app.model.GridSpec
import com.tabletalk.app.model.GridType
import com.tabletalk.app.model.IceCandidateSpec
import com.tabletalk.app.model.IceServerSpec
import com.tabletalk.app.model.MapBackgroundMode
import com.tabletalk.app.model.MapInkPalette
import com.tabletalk.app.model.MapTool
import com.tabletalk.app.model.MapViewportTransform
import com.tabletalk.app.model.NavigationChromeStyle
import com.tabletalk.app.model.NormalizedPoint
import com.tabletalk.app.model.PeerConnectionState
import com.tabletalk.app.model.PeerRole
import com.tabletalk.app.model.ProcessingMode
import com.tabletalk.app.model.RoomPermissions
import com.tabletalk.app.model.SdpType
import com.tabletalk.app.model.SessionDescription
import com.tabletalk.app.model.SharedTableParticipant
import com.tabletalk.app.model.SharedTableRoomState
import com.tabletalk.app.model.SheetInkEngine
import com.tabletalk.app.model.SheetInkPage
import com.tabletalk.app.model.SheetInkStroke
import com.tabletalk.app.model.SheetInkTool
import com.tabletalk.app.model.ShortcutMuteAction
import com.tabletalk.app.model.StreamCodec
import com.tabletalk.app.model.StrokeKind
import com.tabletalk.app.model.TableWorkspace
import com.tabletalk.app.model.VectorStroke
import com.tabletalk.app.model.WorkspaceLayoutEngine
import com.tabletalk.app.model.WorkspaceShortcutEngine
import com.tabletalk.app.network.AdaptiveVideoController
import com.tabletalk.app.network.MapDataChannelTransport
import com.tabletalk.app.network.MapSyncChannel
import com.tabletalk.app.network.NetworkQualitySample
import com.tabletalk.app.network.RtcPeerEngineFactory
import com.tabletalk.app.network.RtcPeerSession
import com.tabletalk.app.network.RtcPeerSessionListener
import com.tabletalk.app.network.VideoQualityTier
import com.tabletalk.app.network.VoipMeshCoordinator
import com.tabletalk.app.network.VoipSignalingTransport
import com.tabletalk.app.vision.ArgbDocumentWarper
import com.tabletalk.app.vision.AspectRatioPreset
import com.tabletalk.app.vision.DocumentEnhanceMode
import com.tabletalk.app.vision.KeystoneI420Warper
import com.tabletalk.app.vision.MapCamCalibrationConfig
import com.tabletalk.app.vision.Point2f
import com.tabletalk.app.vision.QuadCorners
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.file.Files
import kotlin.math.abs
import kotlin.math.sin

/**
 * Full 3-device end-to-end tabletop rehearsal:
 * 1) Alexa Tablet 8 (`1340x800`) as GM / Audio Console
 * 2) Dedicated Overhead Map-Cam phone (muted, locked, streaming 1080p keystoned video)
 * 3) Windows Desktop player (`1180x760`) joining VoIP, pointers, Quick-Map, scanned Character Sheets, Notes & Mini-Sheet.
 */
class EndToEndTableRehearsalTest {

    private class FakeSession(
        val ownerId: String,
        val remoteId: String,
        val listener: RtcPeerSessionListener,
    ) : RtcPeerSession {
        var lastSendAudio = false
        var lastReceiveAudio = false
        var lastSendVideo = false
        var lastSendMapVideo = false
        var lastMapFps = 0
        val openDataChannels = HashSet<String>()

        override fun configureMedia(sendAudio: Boolean, receiveAudio: Boolean, sendVideo: Boolean) {
            lastSendAudio = sendAudio
            lastReceiveAudio = receiveAudio
            lastSendVideo = sendVideo
        }

        override fun applyMapVideoProfile(active: Boolean, maxFps: Int, maxBitrateBps: Int) {
            lastSendMapVideo = active
            lastMapFps = maxFps
        }

        override fun createOffer(): SessionDescription =
            SessionDescription(SdpType.OFFER, "v=0\r\n;offer:$ownerId->$remoteId")

        override fun createAnswer(): SessionDescription =
            SessionDescription(SdpType.ANSWER, "v=0\r\n;answer:$ownerId->$remoteId")

        override fun setLocalDescription(sdp: SessionDescription) = Unit
        override fun setRemoteDescription(sdp: SessionDescription) = Unit
        override fun rollbackLocalDescription() = Unit
        override fun addIceCandidate(candidate: IceCandidateSpec) = Unit
        override fun setReceiveAudioGain(gain: Float) = Unit
        override fun restartIce() = Unit
        override fun close() = Unit

        override fun sendDataChannelMessage(channelLabel: String, payload: String): Boolean =
            channelLabel in openDataChannels

        override fun isDataChannelOpen(channelLabel: String): Boolean = channelLabel in openDataChannels
    }

    private class RehearsalMesh {
        val coordinators = LinkedHashMap<String, VoipMeshCoordinator>()
        val sessions = LinkedHashMap<String, LinkedHashMap<String, FakeSession>>()
        val mapChannels = LinkedHashMap<String, MapSyncChannel>()
        val queue = ArrayDeque<() -> Unit>()

        fun addPeer(peerId: String, displayName: String, role: PeerRole, hostId: String): Pair<VoipMeshCoordinator, MapSyncChannel> {
            val transport = object : VoipSignalingTransport {
                override fun sendOffer(targetPeerId: String, sdp: SessionDescription) {
                    queue.add { coordinators[targetPeerId]?.onOfferReceived(peerId, sdp) }
                }

                override fun sendAnswer(targetPeerId: String, sdp: SessionDescription) {
                    queue.add { coordinators[targetPeerId]?.onAnswerReceived(peerId, sdp) }
                }

                override fun sendIceCandidate(targetPeerId: String, candidate: IceCandidateSpec) {
                    queue.add { coordinators[targetPeerId]?.onIceCandidateReceived(peerId, candidate) }
                }

                override fun sendPeerRole(role: PeerRole, targetPeerId: String?) = Unit
                override fun sendRoomPermissions(permissions: RoomPermissions) = Unit
                override fun sendParticipantVoiceState(voipJoined: Boolean, audioMuted: Boolean, videoEnabled: Boolean) = Unit
            }
            val map = LinkedHashMap<String, FakeSession>()
            sessions[peerId] = map
            val coord = VoipMeshCoordinator(
                signaling = transport,
                engineFactory = RtcPeerEngineFactory { remoteId, _, listener ->
                    FakeSession(peerId, remoteId, listener).also { map[remoteId] = it }
                },
            )
            coordinators[peerId] = coord

            val mapCh = MapSyncChannel()
            mapCh.transport = object : MapDataChannelTransport {
                override fun sendDataToPeer(targetPeerId: String, channelLabel: String, payload: String): Boolean {
                    mapChannels[targetPeerId]?.onDataChannelMessage(peerId, channelLabel, payload)
                    return true
                }

                override fun broadcastData(channelLabel: String, payload: String): Int {
                    var n = 0
                    for ((otherId, ch) in mapChannels) {
                        if (otherId == peerId) continue
                        ch.onDataChannelMessage(peerId, channelLabel, payload)
                        n++
                    }
                    return n
                }
            }
            mapCh.updateRoomContext(true, peerId, displayName, role, hostId, allowPlayersToDraw = false)
            mapChannels[peerId] = mapCh
            return coord to mapCh
        }

        fun connectMapDataPair(a: String, b: String) {
            mapChannels[a]?.onDataChannelOpen(b, VoipMeshCoordinator.MAP_EPHEMERAL_CHANNEL)
            mapChannels[b]?.onDataChannelOpen(a, VoipMeshCoordinator.MAP_EPHEMERAL_CHANNEL)
            mapChannels[a]?.onDataChannelOpen(b, VoipMeshCoordinator.MAP_STATE_CHANNEL)
            mapChannels[b]?.onDataChannelOpen(a, VoipMeshCoordinator.MAP_STATE_CHANNEL)
        }

        fun pump() {
            while (queue.isNotEmpty()) queue.removeFirst().invoke()
        }
    }

    @Test
    fun threeDeviceRehearsal_alexaTab8GmMapCamPhoneAndWindowsDesktopPlayer() {
        val sheetDir = Files.createTempDirectory("tt_e2e_sheets").toFile()
        val notesDir = Files.createTempDirectory("tt_e2e_notes").toFile()
        try {
            // 1. Adaptive 4-workspace shell checks across Alexa Tab 8 & Windows Desktop
            val alexaSpec = WorkspaceLayoutEngine.computeSpec(widthDp = 1005f, heightDp = 600f)
            assertEquals(TableLayoutClass.MEDIUM_TWO_COL, alexaSpec.layoutClass)
            assertEquals(NavigationChromeStyle.LEFT_RAIL, alexaSpec.chromeStyle)
            assertTrue(alexaSpec.useTwoPaneAudio && alexaSpec.useTwoPaneCallAndMap && alexaSpec.useTwoPaneSheetNotes)

            val desktopSpec = WorkspaceLayoutEngine.computeSpec(widthDp = 1180f, heightDp = 760f)
            assertEquals(NavigationChromeStyle.LEFT_RAIL, desktopSpec.chromeStyle)
            assertTrue(desktopSpec.useTwoPaneCallAndMap && desktopSpec.useTwoPaneSetup)

            // 2. Wire VoIP mesh + MapSyncChannel across all 3 devices
            val mesh = RehearsalMesh()
            val (gmCoord, gmMap) = mesh.addPeer("gm_alexa", "Alexa Tab 8 GM", PeerRole.GM, "gm_alexa")
            val (camCoord, camMap) = mesh.addPeer("cam_phone", "Tripod Phone", PeerRole.MAP_CAM, "gm_alexa")
            val (deskCoord, deskMap) = mesh.addPeer("desk_win", "Windows Desktop", PeerRole.PLAYER, "gm_alexa")

            val participants = listOf(
                SharedTableParticipant("gm_alexa", "Alexa Tab 8 GM", "host", "USB-C Headset", isMuted = false, rttMs = 4, peerRole = PeerRole.GM, voipJoined = true, audioMuted = false, videoEnabled = true),
                SharedTableParticipant("cam_phone", "Tripod Phone", "listener", "Map Cam", isMuted = true, rttMs = 8, peerRole = PeerRole.MAP_CAM, voipJoined = false, audioMuted = true, videoEnabled = true),
                SharedTableParticipant("desk_win", "Windows Desktop", "listener", "WASAPI Headset", isMuted = false, rttMs = 6, peerRole = PeerRole.PLAYER, voipJoined = true, audioMuted = false, videoEnabled = true),
            )
            val initialRoom = SharedTableRoomState(
                roomCode = "VTT3",
                hostId = "gm_alexa",
                hostName = "Alexa Tab 8 GM",
                streamCodec = StreamCodec.AUTO_OPTIMAL,
                processingMode = ProcessingMode.LOW_LATENCY,
                fidelityMode = AudioFidelityMode.SPEECH_FAST,
                streamingActive = true,
                participants = participants,
                mapCamPeerId = "cam_phone",
            )

            val ice = listOf(IceServerSpec(listOf("stun:stun.l.google.com:19302")))
            listOf(gmCoord, camCoord, deskCoord).forEachIndexed { idx, coord ->
                val id = listOf("gm_alexa", "cam_phone", "desk_win")[idx]
                coord.onIceServersUpdated(ice)
                coord.onRoomState(id, initialRoom)
            }
            gmCoord.joinVoiceCall()
            camCoord.requestPeerRole(PeerRole.MAP_CAM)
            camCoord.setMapCamSharing(true)
            deskCoord.joinVoiceCall()
            mesh.pump()

            // Verify MAP_CAM stays strictly audio-muted while transmitting overhead map video
            val camToDesk = mesh.sessions.getValue("cam_phone").getValue("desk_win")
            assertFalse(camToDesk.lastSendAudio)
            assertFalse(camToDesk.lastReceiveAudio)
            assertFalse(camToDesk.lastSendVideo)
            assertTrue(camToDesk.lastSendMapVideo)
            assertTrue(camToDesk.lastMapFps in 15..24)
            assertTrue(camCoord.state.value.peers.getValue("desk_win").sendVideo)
            assertEquals(
                ShortcutMuteAction.NO_OP,
                WorkspaceShortcutEngine.resolveMuteAction(
                    inVoiceCall = false,
                    localRole = PeerRole.MAP_CAM,
                    isRemoteListener = true,
                    isEngineRunning = false,
                ),
            )

            // Mark GM <-> Desktop connected and test VoIP mixer + adaptive video fallback
            mesh.sessions.getValue("gm_alexa").getValue("desk_win").listener.onConnectionStateChanged("desk_win", PeerConnectionState.CONNECTED)
            mesh.sessions.getValue("desk_win").getValue("gm_alexa").listener.onConnectionStateChanged("gm_alexa", PeerConnectionState.CONNECTED)
            assertEquals(PeerConnectionState.CONNECTED, deskCoord.state.value.peers["gm_alexa"]?.connectionState)

            val mixer = VoipPeerAudioMixer(outputSampleRate = 48000)
            mixer.registerPeer("gm_alexa")
            val farSamples = FloatArray(128) { i -> 0.25f * sin(2.0 * Math.PI * 650.0 * i / 48000.0).toFloat() }
            mixer.pushPeerFloatMono("gm_alexa", farSamples, 128, 48000)
            val mixed = FloatArray(128)
            assertEquals(1, mixer.mixInto(mixed, 128))
            assertTrue(mixed.any { abs(it) > 0.05f })

            val videoCtrl = AdaptiveVideoController(VideoQualityTier.HD_720P)
            val degraded = videoCtrl.evaluate(
                NetworkQualitySample(availableOutgoingBitrateBps = 130_000, packetLossPercent = 9.0f, rttMs = 310, timestampMs = 1000L),
            )
            assertEquals(VideoQualityTier.PAUSED, degraded.tier)
            assertEquals(4.0, degraded.audioPriorityMultiplier, 0.001)

            // 3. Overhead Map-Cam phone warps tilted I420 tabletop frame cleanly
            val i420Warper = KeystoneI420Warper()
            val rawW = 320
            val rawH = 180
            val rawY = ByteBuffer.allocateDirect(rawW * rawH).apply {
                for (i in 0 until rawW * rawH) put(((i * 3) and 255).toByte())
                rewind()
            }
            val cw = (rawW + 1) / 2
            val ch = (rawH + 1) / 2
            val rawU = ByteBuffer.allocateDirect(cw * ch).apply { rewind() }
            val rawV = ByteBuffer.allocateDirect(cw * ch).apply { rewind() }
            val camCfg = MapCamCalibrationConfig(
                corners = QuadCorners(
                    topLeft = Point2f(0.10f, 0.12f),
                    topRight = Point2f(0.88f, 0.10f),
                    bottomRight = Point2f(0.92f, 0.90f),
                    bottomLeft = Point2f(0.06f, 0.88f),
                ),
                targetMaxDim = 640,
            )
            val geom = i420Warper.resolveOutputGeometry(rawW, rawH, 0, camCfg)
            val outCw = (geom.width + 1) / 2
            val outCh = (geom.height + 1) / 2
            val dstY = ByteBuffer.allocateDirect(geom.width * geom.height)
            val dstU = ByteBuffer.allocateDirect(outCw * outCh)
            val dstV = ByteBuffer.allocateDirect(outCw * outCh)
            val warpedGeom = i420Warper.warpI420(
                srcWidth = rawW, srcHeight = rawH,
                srcY = rawY, srcStrideY = rawW,
                srcU = rawU, srcStrideU = cw,
                srcV = rawV, srcStrideV = cw,
                srcRotationDeg = 0,
                config = camCfg,
                dstY = dstY, dstStrideY = geom.width,
                dstU = dstU, dstStrideU = outCw,
                dstV = dstV, dstStrideV = outCw,
            )
            assertTrue(warpedGeom.width >= 320 && warpedGeom.height >= 180)

            // 4. Unified Quick-Map whiteboard, Space hold-to-point laser, & late-joiner sync
            mesh.connectMapDataPair("gm_alexa", "cam_phone")
            gmMap.applyQuickMap(GridSpec(type = GridType.SQUARE, columns = 16, rows = 12, canvasTheme = CanvasTheme.PARCHMENT))
            gmMap.commitStroke(
                VectorStroke(
                    id = "wall_1",
                    authorPeerId = "gm_alexa",
                    kind = StrokeKind.LINE,
                    colorArgb = 0xFF0F172AL,
                    points = listOf(NormalizedPoint(0.2f, 0.2f), NormalizedPoint(0.7f, 0.2f)),
                ),
            )
            // Dedicated Map-Cam cannot commit strokes
            assertEquals(MapTool.POINTER, camMap.state.value.activeTool)
            camMap.commitStroke(
                VectorStroke(id = "cam_bad", authorPeerId = "cam_phone", kind = StrokeKind.FREEHAND, colorArgb = 0xFFEF4444L, points = listOf(NormalizedPoint(0.5f, 0.5f))),
            )
            assertEquals(1, gmMap.state.value.strokes.size)

            // Late-joiner Desktop connects & hydrates snapshot + sends Space hold-to-point laser & ping
            mesh.connectMapDataPair("gm_alexa", "desk_win")
            assertTrue(deskMap.state.value.quickMapInitialized)
            assertEquals(MapBackgroundMode.WHITEBOARD_GRID, deskMap.state.value.backgroundMode)
            assertEquals("wall_1", deskMap.state.value.strokes.single().id)

            assertTrue(
                WorkspaceShortcutEngine.shouldActivateSpaceHoldToPoint(
                    activeWorkspace = TableWorkspace.CALL_AND_MAP,
                    quickMapSetupOpen = false,
                    calibratingMapCam = false,
                    textInputFocused = false,
                    miniSheetQuickEdit = false,
                ),
            )
            deskMap.publishLocalPointer(0.62f, 0.44f, active = true)
            deskMap.publishPing(0.62f, 0.44f)
            assertNotNull(gmMap.state.value.remotePointers["desk_win"])
            assertEquals(1, gmMap.state.value.activePings.size)

            // Desktop Ctrl+Shift+M mutes local mic during VoIP call
            assertEquals(
                ShortcutMuteAction.TOGGLE_VOIP_MIC_MUTE,
                WorkspaceShortcutEngine.resolveMuteAction(
                    inVoiceCall = deskCoord.state.value.inVoiceCall,
                    localRole = PeerRole.PLAYER,
                    isRemoteListener = false,
                    isEngineRunning = true,
                ),
            )

            // 5. Desktop scans Character Sheet, marks HP ink, pins Floating Mini-Sheet & edits Notes across restart
            val srcW = 240
            val srcH = 320
            val pixels = IntArray(srcW * srcH) { 0xFFD0D5DD.toInt() }
            val quad = QuadCorners(Point2f(0.1f, 0.1f), Point2f(0.9f, 0.08f), Point2f(0.92f, 0.92f), Point2f(0.08f, 0.90f))
            val warpedSheet = ArgbDocumentWarper.warpAndEnhance(
                source = com.tabletalk.app.network.VideoFrameSnapshot("scan", srcW, srcH, pixels, 1L),
                cornersNormalized = quad,
                targetMaxDim = 600,
                aspectPreset = AspectRatioPreset.LETTER_PORTRAIT,
                quarterTurns = 0,
                enhanceMode = DocumentEnhanceMode.CLEAN_PAPER,
            )
            val sheetStore = CharacterSheetStore(sheetDir)
            var lib = sheetStore.createCharacter("Aria Swift", "Lv 6 Bard")
            val chId = lib.activeCharacter!!.id
            lib = sheetStore.addFlattenedPage(chId, warpedSheet, "Core Stats", DocumentEnhanceMode.CLEAN_PAPER, AspectRatioPreset.LETTER_PORTRAIT)
            val pg = lib.activePage!!
            val hpStroke = SheetInkStroke(
                id = "hp_mark",
                tool = SheetInkTool.PEN,
                colorArgb = 0xFFDC2626L,
                widthNorm = 0.004f,
                alpha = 1f,
                points = listOf(NormalizedPoint(0.68f, 0.22f), NormalizedPoint(0.75f, 0.26f)),
            )
            sheetStore.saveInkPage(chId, pg, SheetInkPage(pageId = pg.id, strokes = listOf(hpStroke)))

            val crop = FloatingMiniSheetEngine.captureZoomCrop(
                transform = MapViewportTransform(scale = 2.5f, panX = -140f, panY = 120f),
                viewportW = 500f,
                viewportH = 650f,
                pageAspect = warpedSheet.width.toFloat() / warpedSheet.height.toFloat(),
            )
            val pinned = FloatingMiniSheetEngine.pinPage(FloatingMiniSheetState(), chId, pg.id, "Aria Swift · Core Stats", crop)
            val collapsedToggle = WorkspaceShortcutEngine.toggleFloatingSheetShortcut(pinned, chId, pg.id, pinned.pageTitle)
            assertTrue(collapsedToggle.nextState.isCollapsed)
            val expandedToggle = WorkspaceShortcutEngine.toggleFloatingSheetShortcut(collapsedToggle.nextState, chId, pg.id, pinned.pageTitle)
            assertFalse(expandedToggle.nextState.isCollapsed)
            assertEquals(crop.scale, expandedToggle.nextState.savedCrop.scale, 0.001f)

            val notesStore = NotesStore(notesDir)
            val wsNotes = notesStore.loadWorkspace()
            val firstNote = wsNotes.notes.first()
            notesStore.updateNoteBody(firstNote.id, "Party cleared Wave Echo Cave")
            notesStore.setSketchMode(firstNote.id, true)
            notesStore.saveNoteSketch(firstNote.id, SheetInkPage(pageId = firstNote.id, strokes = listOf(hpStroke)))

            // Restart stores & verify persistence
            val reloadedSheet = CharacterSheetStore(sheetDir)
            val reloadedLib = reloadedSheet.loadLibrary()
            val reloadedPg = reloadedLib.characters.single().pages.single()
            assertEquals(1, reloadedSheet.loadInkPage(chId, reloadedPg).strokes.size)

            val reloadedNotes = NotesStore(notesDir).loadWorkspace()
            assertEquals("Party cleared Wave Echo Cave", reloadedNotes.notes.first().bodyText)
            assertTrue(reloadedNotes.notes.first().sketchMode)
        } finally {
            sheetDir.deleteRecursively()
            notesDir.deleteRecursively()
        }
    }
}
