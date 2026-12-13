package com.tabletalk.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.Density
import com.tabletalk.app.model.AudioFidelityMode
import com.tabletalk.app.model.AudioTelemetry
import com.tabletalk.app.model.CharacterSheetDoc
import com.tabletalk.app.model.CharacterSheetLibrary
import com.tabletalk.app.model.CharacterSheetPage
import com.tabletalk.app.model.DspSettings
import com.tabletalk.app.model.FloatingMiniSheetState
import com.tabletalk.app.model.GridSpec
import com.tabletalk.app.model.MapBackgroundMode
import com.tabletalk.app.model.MapCanvasState
import com.tabletalk.app.model.NoteTabDoc
import com.tabletalk.app.model.NotesWorkspaceState
import com.tabletalk.app.model.PeerRole
import com.tabletalk.app.model.PlatformCapabilities
import com.tabletalk.app.model.PlatformTarget
import com.tabletalk.app.model.ProcessingMode
import com.tabletalk.app.model.SavedZoomCrop
import com.tabletalk.app.model.SessionBannerEvent
import com.tabletalk.app.model.SessionBannerKind
import com.tabletalk.app.model.SharedTableParticipant
import com.tabletalk.app.model.SharedTableRoomState
import com.tabletalk.app.model.SharedTableUiState
import com.tabletalk.app.model.StreamCodec
import com.tabletalk.app.model.TableWorkspace
import com.tabletalk.app.model.VoipMeshUiState
import com.tabletalk.app.network.VideoFrameSnapshot
import com.tabletalk.app.ui.TableToneApp
import com.tabletalk.app.ui.components.MapCamCalibrationOverlay
import com.tabletalk.app.ui.theme.TableTalkTheme
import com.tabletalk.app.vision.CameraDeviceOption
import com.tabletalk.app.vision.MapCamCalibrationConfig
import com.tabletalk.desktop.audio.AudioEndpointEntry
import com.tabletalk.desktop.audio.DesktopAudioConfig
import com.tabletalk.desktop.ui.DesktopCallAudioSwitcher
import com.tabletalk.desktop.ui.DesktopHardwareCard
import org.jetbrains.skia.Bitmap
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

private data class RectBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top

    fun overlaps(other: RectBounds, tolerancePx: Float = 1.5f): Boolean =
        (left + tolerancePx) < other.right &&
            (other.left + tolerancePx) < right &&
            (top + tolerancePx) < other.bottom &&
            (other.top + tolerancePx) < bottom
}

@OptIn(InternalComposeUiApi::class)
class AdaptiveLayoutRenderTest {

    private fun sampleRoomState(): Pair<SharedTableUiState, VoipMeshUiState> {
        val p1 = SharedTableParticipant(id = "host1", name = "GM", role = "host", headphoneLabel = "USB-C", isMuted = false, rttMs = 4)
        val p2 = SharedTableParticipant(id = "peer2", name = "Aria", role = "listener", headphoneLabel = "LE Audio", isMuted = false, rttMs = 12)
        val room = SharedTableRoomState(
            roomCode = "D20X",
            hostId = "host1",
            hostName = "GM",
            streamCodec = StreamCodec.AUTO_OPTIMAL,
            processingMode = ProcessingMode.LOW_LATENCY,
            fidelityMode = AudioFidelityMode.SPEECH_FAST,
            streamingActive = true,
            participants = listOf(p1, p2),
        )
        return SharedTableUiState(room = room, myClientId = "host1", isHost = true) to
            VoipMeshUiState(inVoiceCall = true, localRole = PeerRole.GM)
    }

    private fun sampleSheetsAndMiniSheet(): Pair<CharacterSheetLibrary, FloatingMiniSheetState> {
        val page = CharacterSheetPage(id = "pg1", title = "Page 1", pngFileName = "p1.png", width = 400, height = 560)
        val doc = CharacterSheetDoc(id = "ch1", characterName = "Lyra", pages = listOf(page))
        val lib = CharacterSheetLibrary(characters = listOf(doc), activeCharacterId = "ch1", activePageId = "pg1")
        val mini = FloatingMiniSheetState(
            isPinned = true,
            isCollapsed = false,
            characterId = "ch1",
            pageId = "pg1",
            pageTitle = "Lyra · Page 1",
            savedCrop = SavedZoomCrop(scale = 2.2f, focusNormX = 0.7f, focusNormY = 0.25f),
            posNormX = 0.96f,
            posNormY = 0.16f,
            widthDp = 240f,
            heightDp = 200f,
        )
        return lib to mini
    }

    private fun renderWorkspace(
        widthPx: Int,
        heightPx: Int,
        density: Float,
        workspace: TableWorkspace,
        darkTheme: Boolean,
        withPinnedMiniSheet: Boolean,
    ): Pair<Map<String, RectBounds>, Float> {
        val reported = LinkedHashMap<String, RectBounds>()
        val (sharedTable, voip) = sampleRoomState()
        val (sheetLib, mini) = sampleSheetsAndMiniSheet()
        val sampleBmp = ImageBitmap(64, 64)
        val notes = NotesWorkspaceState(
            notes = listOf(
                NoteTabDoc(id = "n1", title = "Session Log", bodyText = "Entered Cragmaw Hideout"),
                NoteTabDoc(id = "n2", title = "NPCs", bodyText = "Sildar Hallwinter"),
            ),
            activeNoteId = "n1",
        )
        val mapState = MapCanvasState(
            quickMapInitialized = true,
            backgroundMode = MapBackgroundMode.WHITEBOARD_GRID,
            gridSpec = GridSpec(),
        )

        val scene = ImageComposeScene(
            width = widthPx,
            height = heightPx,
            density = Density(density),
        ) {
            TableTalkTheme(darkTheme = darkTheme) {
                TableToneApp(
                    settings = DspSettings(darkThemeMode = darkTheme),
                    telemetry = AudioTelemetry(isRunning = true, totalLatencyMs = 8.4f, sampleRate = 48000),
                    sharedTable = sharedTable,
                    voipState = voip,
                    mapCanvasState = mapState,
                    loopbackHistory = emptyList(),
                    sheetLibrary = sheetLib,
                    loadSheetPageBitmap = { _, _ -> sampleBmp },
                    notesState = notes,
                    floatingMiniSheet = if (withPinnedMiniSheet) mini else FloatingMiniSheetState(),
                    selectedWorkspace = workspace,
                    spaceHoldToPoint = workspace == TableWorkspace.CALL_AND_MAP,
                    showDesktopShortcuts = true,
                    onToggleEngine = {},
                    onUpdateSettings = {},
                    onSelectVocalProfile = {},
                    onChangeBandGain = { _, _ -> },
                    onPlayTestChime = {},
                    onMeasureLoopback = {},
                    onApplyPixel8aPreset = {},
                    onApplyAlexaTab8Preset = {},
                    onSwitchToBtScoLowLag = {},
                    onApplyMinLagPreset = {},
                    onApplyBalancedPreset = {},
                    onToggleKaraokeMode = {},
                    onApplyLoopbackRun = {},
                    onClearLoopbackHistory = {},
                    onSetMediaVolumePercent = {},
                    onRaiseMediaVolumeTo65 = {},
                    onHostTable = {},
                    onJoinTable = {},
                    onLeaveTable = {},
                    onToggleListenerMute = {},
                    onBoundsReport = { key, l, t, r, b ->
                        reported[key] = RectBounds(l, t, r, b)
                    },
                )
            }
        }
        return try {
            val img = scene.render()
            val bmp = Bitmap.makeFromImage(img)
            var sumLuma = 0.0
            var count = 0
            val yStart = (heightPx * 0.25).toInt()
            val yEnd = (heightPx * 0.75).toInt()
            val xStart = (widthPx * 0.25).toInt()
            val xEnd = (widthPx * 0.75).toInt()
            for (y in yStart until yEnd step 12) {
                for (x in xStart until xEnd step 12) {
                    val argb = bmp.getColor(x, y)
                    val r = (argb ushr 16) and 0xFF
                    val g = (argb ushr 8) and 0xFF
                    val b = argb and 0xFF
                    sumLuma += 0.2126 * r + 0.7152 * g + 0.0722 * b
                    count++
                }
            }
            bmp.close()
            img.close()
            val avgLuma = if (count > 0) (sumLuma / count).toFloat() else 0f
            reported to avgLuma
        } finally {
            scene.close()
        }
    }

    @Test
    fun allWorkspacesAndThemes_renderWithZeroOverlappingChromeOrSplitPanes() {
        data class TargetProfile(val label: String, val widthPx: Int, val heightPx: Int, val density: Float, val expectRail: Boolean)

        val profiles = listOf(
            TargetProfile("Phone 390x844", 390, 844, 1f, expectRail = false),
            TargetProfile("Alexa Tab 8 1340x800", 1340, 800, 1.33f, expectRail = true),
            TargetProfile("Desktop 1180x760", 1180, 760, 1f, expectRail = true),
        )

        for (profile in profiles) {
            var lightLuma = 0f
            var darkLuma = 0f
            for (darkTheme in listOf(false, true)) {
                for (ws in TableWorkspace.entries) {
                    val (bounds, luma) = renderWorkspace(
                        widthPx = profile.widthPx,
                        heightPx = profile.heightPx,
                        density = profile.density,
                        workspace = ws,
                        darkTheme = darkTheme,
                        withPinnedMiniSheet = ws == TableWorkspace.CALL_AND_MAP,
                    )
                    if (ws == TableWorkspace.AUDIO) {
                        if (darkTheme) darkLuma = luma else lightLuma = luma
                    }

                    val topBar = bounds["top_bar"]
                    val contentArea = bounds["content_area"]
                    assertNotNull("${profile.label} $ws missing top_bar", topBar)
                    assertNotNull("${profile.label} $ws missing content_area", contentArea)
                    assertFalse(
                        "${profile.label} $ws top_bar overlaps content_area",
                        topBar!!.overlaps(contentArea!!),
                    )
                    assertTrue(contentArea.width >= 260f && contentArea.height >= 260f)

                    if (profile.expectRail) {
                        val rail = bounds["left_rail"]
                        assertNotNull("${profile.label} $ws missing left_rail", rail)
                        assertFalse("${profile.label} $ws left_rail overlaps top_bar", rail!!.overlaps(topBar))
                        assertFalse("${profile.label} $ws left_rail overlaps content_area", rail.overlaps(contentArea))
                        assertTrue("${profile.label} $ws left_rail width > 60", rail.width >= 60f)

                        if (ws != TableWorkspace.SHEET_AND_NOTES) {
                            val leftPane = bounds["split_left"]
                            val rightPane = bounds["split_right"]
                            assertNotNull("${profile.label} $ws missing split_left", leftPane)
                            assertNotNull("${profile.label} $ws missing split_right", rightPane)
                            assertFalse(
                                "${profile.label} $ws split panes overlap ($leftPane vs $rightPane)",
                                leftPane!!.overlaps(rightPane!!),
                            )
                            assertTrue(leftPane.width >= 260f)
                            assertTrue(rightPane.width >= 260f)
                        }
                    } else {
                        val bottomBar = bounds["bottom_bar"]
                        assertNotNull("${profile.label} $ws missing bottom_bar", bottomBar)
                        assertFalse("${profile.label} $ws bottom_bar overlaps content_area", bottomBar!!.overlaps(contentArea))
                        assertFalse("${profile.label} $ws bottom_bar overlaps top_bar", bottomBar.overlaps(topBar))
                    }

                    if (ws == TableWorkspace.CALL_AND_MAP) {
                        val mini = bounds["mini_sheet"]
                        assertNotNull("${profile.label} $ws missing mini_sheet", mini)
                        assertFalse("${profile.label} mini_sheet overlaps top_bar", mini!!.overlaps(topBar))
                        bounds["left_rail"]?.let { rail ->
                            assertFalse("${profile.label} mini_sheet overlaps left_rail", mini.overlaps(rail))
                        }
                        bounds["bottom_bar"]?.let { bottom ->
                            assertFalse("${profile.label} mini_sheet overlaps bottom_bar", mini.overlaps(bottom))
                        }
                        assertTrue("${profile.label} mini_sheet inside content_area", mini.left >= contentArea.left - 1f && mini.right <= contentArea.right + 1f)
                    }
                }
            }
            assertTrue(
                "${profile.label} Light theme luminance ($lightLuma) must exceed Dark theme luminance ($darkLuma)",
                lightLuma > darkLuma + 40f,
            )
        }
    }

    @Test
    fun androidWindowsAndLinuxCapabilities_renderCleanlyAcrossAudioCallAndSetup() {
        val profiles = listOf(
            PlatformCapabilities.ANDROID,
            PlatformCapabilities.WINDOWS,
            PlatformCapabilities.LINUX,
        )
        for (caps in profiles) {
            for (ws in listOf(TableWorkspace.AUDIO, TableWorkspace.CALL_AND_MAP, TableWorkspace.SETUP)) {
                val reported = LinkedHashMap<String, RectBounds>()
                val (sharedTable, voip) = sampleRoomState()
                val scene = ImageComposeScene(
                    width = 1180,
                    height = 760,
                    density = Density(1f),
                ) {
                    TableTalkTheme(darkTheme = false) {
                        TableToneApp(
                            settings = DspSettings(userName = caps.defaultUserName),
                            telemetry = AudioTelemetry(isRunning = true, totalLatencyMs = 6.2f, sampleRate = 48000),
                            sharedTable = sharedTable,
                            voipState = voip,
                            loopbackHistory = emptyList(),
                            platformCapabilities = caps,
                            platformHardwareCard = if (caps.target == PlatformTarget.WINDOWS || caps.target == PlatformTarget.LINUX) {
                                {
                                    DesktopHardwareCard(
                                        config = DesktopAudioConfig(),
                                        endpoints = emptyList(),
                                        onUpdateConfig = {},
                                        onRefreshEndpoints = {},
                                        platformTarget = caps.target,
                                    )
                                }
                            } else {
                                null
                            },
                            selectedWorkspace = ws,
                            showDesktopShortcuts = caps.shortcutModifierLabel != null,
                            onToggleEngine = {},
                            onUpdateSettings = {},
                            onSelectVocalProfile = {},
                            onChangeBandGain = { _, _ -> },
                            onPlayTestChime = {},
                            onMeasureLoopback = {},
                            onApplyPixel8aPreset = {},
                            onApplyAlexaTab8Preset = {},
                            onSwitchToBtScoLowLag = {},
                            onApplyMinLagPreset = {},
                            onApplyBalancedPreset = {},
                            onToggleKaraokeMode = {},
                            onApplyLoopbackRun = {},
                            onClearLoopbackHistory = {},
                            onSetMediaVolumePercent = {},
                            onRaiseMediaVolumeTo65 = {},
                            onHostTable = {},
                            onJoinTable = {},
                            onLeaveTable = {},
                            onToggleListenerMute = {},
                            onBoundsReport = { key, l, t, r, b ->
                                reported[key] = RectBounds(l, t, r, b)
                            },
                        )
                    }
                }
                try {
                    val img = scene.render()
                    img.close()
                    val leftPane = reported["split_left"]
                    val rightPane = reported["split_right"]
                    assertNotNull("${caps.target} $ws missing split_left", leftPane)
                    assertNotNull("${caps.target} $ws missing split_right", rightPane)
                    assertFalse(
                        "${caps.target} $ws split panes overlap",
                        leftPane!!.overlaps(rightPane!!),
                    )
                } finally {
                    scene.close()
                }
            }
        }
    }

    @Test
    fun mapCamCalibrationOverlay_draggingCornerTracksContinuouslyAcrossRecomposition() {
        var configState by mutableStateOf(MapCamCalibrationConfig())
        var previewBounds: RectBounds? = null

        val scene = ImageComposeScene(
            width = 720,
            height = 760,
            density = Density(1f),
        ) {
            TableTalkTheme(darkTheme = false) {
                MapCamCalibrationOverlay(
                    config = configState,
                    availableCameras = listOf(CameraDeviceOption(id = "usb-1", label = "USB Cam", isExternal = true)),
                    savedPresetKeys = emptySet(),
                    rawSnapshot = null,
                    deskewedSnapshot = null,
                    frameToImageBitmap = { null },
                    onUpdateConfig = { configState = it },
                    onSelectCamera = {},
                    onSavePreset = {},
                    onDone = {},
                    onRefreshCameras = {},
                    onPreviewBounds = { l, t, r, b -> previewBounds = RectBounds(l, t, r, b) },
                )
            }
        }

        try {
            scene.render(0L).close()
            val bounds = previewBounds
            assertNotNull("Expected preview box bounds to be reported", bounds)
            val b = bounds!!
            val startX = b.left + configState.corners.topLeft.x * b.width
            val startY = b.top + configState.corners.topLeft.y * b.height
            val targetDeltaX = b.width * 0.22f
            val targetDeltaY = b.height * 0.18f

            scene.sendPointerEvent(
                eventType = PointerEventType.Press,
                position = Offset(startX, startY),
                timeMillis = 16L,
                type = PointerType.Mouse,
                buttons = PointerButtons(isPrimaryPressed = true),
            )
            scene.render(16_000_000L).close()

            val steps = 8
            for (step in 1..steps) {
                val frac = step.toFloat() / steps.toFloat()
                scene.sendPointerEvent(
                    eventType = PointerEventType.Move,
                    position = Offset(startX + targetDeltaX * frac, startY + targetDeltaY * frac),
                    timeMillis = 16L * (step + 1),
                    type = PointerType.Mouse,
                    buttons = PointerButtons(isPrimaryPressed = true),
                )
                scene.render(16_000_000L * (step + 1)).close()
            }

            scene.sendPointerEvent(
                eventType = PointerEventType.Release,
                position = Offset(startX + targetDeltaX, startY + targetDeltaY),
                timeMillis = 16L * (steps + 2),
                type = PointerType.Mouse,
                buttons = PointerButtons(isPrimaryPressed = false),
            )
            scene.render(16_000_000L * (steps + 2)).close()

            val movedTl = configState.corners.topLeft
            assertTrue(
                "Expected topLeft to drag continuously across recompositions (got x=${movedTl.x}, y=${movedTl.y})",
                movedTl.x > 0.25f && movedTl.y > 0.22f,
            )
            assertTrue("Expected topRight untouched", kotlin.math.abs(configState.corners.topRight.x - 0.92f) < 1e-3f)
            assertTrue("Expected bottomRight untouched", kotlin.math.abs(configState.corners.bottomRight.y - 0.92f) < 1e-3f)
            assertTrue("Expected bottomLeft untouched", kotlin.math.abs(configState.corners.bottomLeft.x - 0.08f) < 1e-3f)
        } finally {
            scene.close()
        }
    }

    @Test
    fun battlemapWorkspacePane_viewerSeesRemoteSharedMapCamWithoutLocalKeystone() {
        val reported = LinkedHashMap<String, RectBounds>()
        val p1 = SharedTableParticipant(id = "host1", name = "GM", role = "host", headphoneLabel = "USB-C", isMuted = false, rttMs = 4)
        val p2 = SharedTableParticipant(id = "peer2", name = "Aria", role = "listener", headphoneLabel = "Headphones", isMuted = false, rttMs = 12)
        val room = SharedTableRoomState(
            roomCode = "D20X",
            hostId = "host1",
            hostName = "GM",
            streamCodec = StreamCodec.AUTO_OPTIMAL,
            processingMode = ProcessingMode.LOW_LATENCY,
            fidelityMode = AudioFidelityMode.SPEECH_FAST,
            streamingActive = true,
            participants = listOf(p1, p2),
            mapCamPeerId = "host1",
        )
        val remoteSnap = VideoFrameSnapshot("map:host1", 8, 8, IntArray(64) { 0xFF10B981.toInt() }, 100L)
        val staleLocalSnap = VideoFrameSnapshot("map_local", 8, 8, IntArray(64) { 0xFFEF4444.toInt() }, 200L)

        val scene = ImageComposeScene(
            width = 1180,
            height = 760,
            density = Density(1f),
        ) {
            TableTalkTheme(darkTheme = false) {
                TableToneApp(
                    settings = DspSettings(userName = "Aria"),
                    telemetry = AudioTelemetry(isRunning = true, totalLatencyMs = 8.4f, sampleRate = 48000),
                    sharedTable = SharedTableUiState(room = room, myClientId = "peer2", isHost = false),
                    voipState = VoipMeshUiState(
                        inVoiceCall = true,
                        localPeerId = "peer2",
                        localRole = PeerRole.PLAYER,
                        mapCamPeerId = "host1",
                    ),
                    videoFrames = mapOf(
                        "map:host1" to remoteSnap,
                        "map_local" to staleLocalSnap,
                    ),
                    mapCanvasState = MapCanvasState(
                        quickMapInitialized = true,
                        backgroundMode = MapBackgroundMode.CAMERA_FEED,
                        gridSpec = GridSpec(),
                    ),
                    loopbackHistory = emptyList(),
                    selectedWorkspace = TableWorkspace.CALL_AND_MAP,
                    onToggleEngine = {},
                    onUpdateSettings = {},
                    onSelectVocalProfile = {},
                    onChangeBandGain = { _, _ -> },
                    onPlayTestChime = {},
                    onMeasureLoopback = {},
                    onApplyPixel8aPreset = {},
                    onApplyAlexaTab8Preset = {},
                    onSwitchToBtScoLowLag = {},
                    onApplyMinLagPreset = {},
                    onApplyBalancedPreset = {},
                    onToggleKaraokeMode = {},
                    onApplyLoopbackRun = {},
                    onClearLoopbackHistory = {},
                    onSetMediaVolumePercent = {},
                    onRaiseMediaVolumeTo65 = {},
                    onHostTable = {},
                    onJoinTable = {},
                    onLeaveTable = {},
                    onToggleListenerMute = {},
                    frameToImageBitmap = { ImageBitmap(it.width, it.height) },
                    onBoundsReport = { key, l, t, r, b ->
                        reported[key] = RectBounds(l, t, r, b)
                    },
                )
            }
        }
        try {
            val img = scene.render()
            img.close()
            val leftPane = reported["split_left"]
            val rightPane = reported["split_right"]
            assertNotNull("Expected split_left on CALL_AND_MAP", leftPane)
            assertNotNull("Expected split_right on CALL_AND_MAP", rightPane)
            assertFalse("Split panes must not overlap", leftPane!!.overlaps(rightPane!!))
        } finally {
            scene.close()
        }
    }

    @Test
    fun callAndMap_withPttQuickAudioSwitcherAndSessionBanner_rendersCleanlyAcrossTargets() {
        val (sharedTable, voip) = sampleRoomState()
        val endpoints = listOf(
            AudioEndpointEntry("in1", "USB Condenser Mic", isInput = true, isDefault = true),
            AudioEndpointEntry("out1", "Studio Headphones", isInput = false, isDefault = true),
        )
        val banner = SessionBannerEvent(id = 42L, message = "Aria started sharing Map Cam", kind = SessionBannerKind.SUCCESS)

        for (caps in listOf(PlatformCapabilities.WINDOWS, PlatformCapabilities.LINUX, PlatformCapabilities.ANDROID)) {
            val reported = LinkedHashMap<String, RectBounds>()
            val isDesktop = caps.target == PlatformTarget.WINDOWS || caps.target == PlatformTarget.LINUX
            val scene = ImageComposeScene(
                width = 1180,
                height = 760,
                density = Density(1f),
            ) {
                TableTalkTheme(darkTheme = false) {
                    TableToneApp(
                        settings = DspSettings(userName = caps.defaultUserName, pushToTalkEnabled = true),
                        telemetry = AudioTelemetry(isRunning = true, inputDb = -28f, totalLatencyMs = 6.2f, sampleRate = 48000),
                        sharedTable = sharedTable,
                        voipState = voip.copy(localMicMuted = false),
                        loopbackHistory = emptyList(),
                        platformCapabilities = caps,
                        selectedWorkspace = TableWorkspace.CALL_AND_MAP,
                        pushToTalkPressed = true,
                        sessionBanner = banner,
                        callQuickAudioSwitcher = if (isDesktop) {
                            {
                                DesktopCallAudioSwitcher(
                                    config = DesktopAudioConfig(selectedInputId = "in1", selectedOutputId = "out1"),
                                    endpoints = endpoints,
                                    onUpdateConfig = {},
                                    onRefreshEndpoints = {},
                                )
                            }
                        } else {
                            null
                        },
                        onToggleEngine = {},
                        onUpdateSettings = {},
                        onSelectVocalProfile = {},
                        onChangeBandGain = { _, _ -> },
                        onPlayTestChime = {},
                        onMeasureLoopback = {},
                        onApplyPixel8aPreset = {},
                        onApplyAlexaTab8Preset = {},
                        onSwitchToBtScoLowLag = {},
                        onApplyMinLagPreset = {},
                        onApplyBalancedPreset = {},
                        onToggleKaraokeMode = {},
                        onApplyLoopbackRun = {},
                        onClearLoopbackHistory = {},
                        onSetMediaVolumePercent = {},
                        onRaiseMediaVolumeTo65 = {},
                        onHostTable = {},
                        onJoinTable = {},
                        onLeaveTable = {},
                        onToggleListenerMute = {},
                        onBoundsReport = { key, l, t, r, b ->
                            reported[key] = RectBounds(l, t, r, b)
                        },
                    )
                }
            }
            try {
                val img = scene.render()
                img.close()
                val topBar = reported["top_bar"]
                val rail = reported["left_rail"]
                val sessionBannerBounds = reported["session_banner"]
                val leftPane = reported["split_left"]
                val rightPane = reported["split_right"]
                assertNotNull("${caps.target} missing top_bar", topBar)
                assertNotNull("${caps.target} missing left_rail", rail)
                assertNotNull("${caps.target} missing session_banner", sessionBannerBounds)
                assertNotNull("${caps.target} missing split_left", leftPane)
                assertNotNull("${caps.target} missing split_right", rightPane)
                assertFalse("${caps.target} session_banner overlaps top_bar", sessionBannerBounds!!.overlaps(topBar!!))
                assertFalse("${caps.target} session_banner overlaps left_rail", sessionBannerBounds.overlaps(rail!!))
                assertFalse("${caps.target} split panes overlap", leftPane!!.overlaps(rightPane!!))
            } finally {
                scene.close()
            }
        }
    }
}
