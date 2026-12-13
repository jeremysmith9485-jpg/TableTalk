package com.tabletalk.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tabletalk.app.model.AudioSubPane
import com.tabletalk.app.model.AudioTelemetry
import com.tabletalk.app.model.CharacterSheetLibrary
import com.tabletalk.app.model.CharacterSheetPage
import com.tabletalk.app.model.DspSettings
import com.tabletalk.app.model.FloatingMiniSheetState
import com.tabletalk.app.model.GridCell
import com.tabletalk.app.model.GridSpec
import com.tabletalk.app.model.LoopbackResult
import com.tabletalk.app.model.MapBackgroundMode
import com.tabletalk.app.model.MapCanvasState
import com.tabletalk.app.model.NavigationChromeStyle
import com.tabletalk.app.model.NotesWorkspaceState
import com.tabletalk.app.model.PlatformCapabilities
import com.tabletalk.app.model.SavedZoomCrop
import com.tabletalk.app.model.SessionBannerEvent
import com.tabletalk.app.model.SessionBannerKind
import com.tabletalk.app.model.SharedTableUiState
import com.tabletalk.app.model.SheetCanvasToolbarState
import com.tabletalk.app.model.SheetInkPage
import com.tabletalk.app.model.SheetScannerDraft
import com.tabletalk.app.model.TableWorkspace
import com.tabletalk.app.model.VocalProfile
import com.tabletalk.app.model.VoipMeshUiState
import com.tabletalk.app.model.WorkspaceLayoutEngine
import com.tabletalk.app.model.WorkspaceShortcutEngine
import com.tabletalk.app.network.VideoFrameSnapshot
import com.tabletalk.app.ui.components.FloatingMiniSheetActions
import com.tabletalk.app.ui.components.FloatingSheetOverlay
import com.tabletalk.app.ui.components.MapCanvasActions
import com.tabletalk.app.ui.components.NotesWorkspaceActions
import com.tabletalk.app.ui.components.SegmentedSelector
import com.tabletalk.app.ui.components.SheetCanvasActions
import com.tabletalk.app.ui.screens.AmplifierSection
import com.tabletalk.app.ui.screens.BattlemapWorkspacePane
import com.tabletalk.app.ui.screens.CallControlsPane
import com.tabletalk.app.ui.screens.EqualizerSection
import com.tabletalk.app.ui.screens.RoomSetupSection
import com.tabletalk.app.ui.screens.SheetScannerActions
import com.tabletalk.app.ui.screens.SheetScannerSection
import com.tabletalk.app.ui.screens.TabletopGuideSection
import com.tabletalk.app.ui.theme.LocalTableTonePalette
import com.tabletalk.app.vision.CameraDeviceOption
import com.tabletalk.app.vision.MapCamCalibrationConfig

private data class Quadruple<A, B, C, D>(
    val first: A,
    val second: B,
    val third: C,
    val fourth: D,
)

private fun TableWorkspace.icon(): ImageVector = when (this) {
    TableWorkspace.AUDIO -> Icons.Rounded.Hearing
    TableWorkspace.CALL_AND_MAP -> Icons.Rounded.Groups
    TableWorkspace.SHEET_AND_NOTES -> Icons.Rounded.Description
    TableWorkspace.SETUP -> Icons.Rounded.Settings
}

private fun Modifier.reportBounds(
    regionKey: String,
    reporter: ((String, Float, Float, Float, Float) -> Unit)?,
): Modifier = if (reporter == null) {
    this
} else {
    this.onGloballyPositioned { coords ->
        val r = coords.boundsInRoot()
        reporter(regionKey, r.left, r.top, r.right, r.bottom)
    }
}

/**
 * Adaptive 4-workspace TableTalk console shell supporting Phones (`390x844`),
 * Amazon Alexa Tablet 8 (`1340x800`), and Desktop (`1180x760`+).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TableToneApp(
    settings: DspSettings,
    telemetry: AudioTelemetry,
    sharedTable: SharedTableUiState,
    loopbackHistory: List<LoopbackResult>,
    onToggleEngine: () -> Unit,
    onUpdateSettings: (DspSettings) -> Unit,
    onSelectVocalProfile: (VocalProfile) -> Unit,
    onChangeBandGain: (Int, Float) -> Unit,
    onChangeRightBandGain: ((Int, Float) -> Unit)? = null,
    onPlayTestChime: () -> Unit,
    onMeasureLoopback: () -> Unit,
    onCalibrateAnc: (() -> Unit)? = null,
    onApplyPixel8aPreset: () -> Unit,
    onApplyAlexaTab8Preset: () -> Unit,
    onSwitchToBtScoLowLag: () -> Unit,
    onApplyMinLagPreset: () -> Unit,
    onApplyBalancedPreset: () -> Unit,
    onToggleKaraokeMode: () -> Unit,
    onApplyLoopbackRun: (LoopbackResult) -> Unit,
    onClearLoopbackHistory: () -> Unit,
    onSetMediaVolumePercent: (Int) -> Unit,
    onRaiseMediaVolumeTo65: () -> Unit,
    onHostTable: () -> Unit,
    onJoinTable: (String) -> Unit,
    onLeaveTable: () -> Unit,
    onToggleListenerMute: () -> Unit,
    voipState: VoipMeshUiState = VoipMeshUiState(),
    onJoinVoiceCall: () -> Unit = {},
    onLeaveVoiceCall: () -> Unit = {},
    onToggleLocalMicMute: () -> Unit = {},
    onToggleAudioOnlySaver: (Boolean) -> Unit = {},
    onSetPeerVolume: (String, Float) -> Unit = { _, _ -> },
    onTogglePeerLocalMute: (String) -> Unit = {},
    onToggleMapCamRole: () -> Unit = {},
    onJoinAsDedicatedMapCam: (String) -> Unit = {},
    videoFrames: Map<String, VideoFrameSnapshot> = emptyMap(),
    onToggleLocalCamera: () -> Unit = {},
    availableCameras: List<CameraDeviceOption> = emptyList(),
    localMapCamActive: Boolean = false,
    mapCamError: String? = null,
    onRefreshMapCameras: () -> Unit = {},
    mapCamConfig: MapCamCalibrationConfig = MapCamCalibrationConfig(),
    mapCamPresets: Map<String, MapCamCalibrationConfig> = emptyMap(),
    calibratingMapCam: Boolean = false,
    onSetCalibratingMapCam: (Boolean) -> Unit = {},
    onToggleMapCamSharing: () -> Unit = {},
    onUpdateMapCamConfig: (MapCamCalibrationConfig) -> Unit = {},
    onSaveMapCamPreset: () -> Unit = {},
    onSelectMapCamera: (String) -> Unit = {},
    mapCanvasState: MapCanvasState = MapCanvasState(),
    showQuickMapSetup: Boolean = false,
    onSetShowQuickMapSetup: (Boolean) -> Unit = {},
    onApplyQuickMap: (GridSpec) -> Unit = {},
    onSelectMapBackgroundMode: (MapBackgroundMode) -> Unit = {},
    onSelectMapCell: (GridCell?) -> Unit = {},
    mapCanvasActions: MapCanvasActions = MapCanvasActions(),
    frameToImageBitmap: (VideoFrameSnapshot) -> ImageBitmap? = { null },
    sheetLibrary: CharacterSheetLibrary = CharacterSheetLibrary(),
    sheetScannerDraft: SheetScannerDraft? = null,
    sheetDraftPreviewFrame: VideoFrameSnapshot? = null,
    sheetScannerCameraOpen: Boolean = false,
    sheetScannerProcessing: Boolean = false,
    sheetScannerActions: SheetScannerActions = SheetScannerActions(),
    loadSheetPageBitmap: (String, CharacterSheetPage) -> ImageBitmap? = { _, _ -> null },
    activeSheetInkPage: SheetInkPage = SheetInkPage(""),
    sheetToolbarState: SheetCanvasToolbarState = SheetCanvasToolbarState(),
    sheetCanvasActions: SheetCanvasActions = SheetCanvasActions(),
    notesState: NotesWorkspaceState = NotesWorkspaceState(),
    notesActions: NotesWorkspaceActions = NotesWorkspaceActions(),
    floatingMiniSheet: FloatingMiniSheetState = FloatingMiniSheetState(),
    pinnedSheetInkPage: SheetInkPage = SheetInkPage(""),
    floatingMiniSheetActions: FloatingMiniSheetActions = FloatingMiniSheetActions(),
    onPinMiniSheet: (SavedZoomCrop) -> Unit = {},
    restoredZoomCrop: SavedZoomCrop? = null,
    restoredZoomCropSeq: Int = 0,
    platformCapabilities: PlatformCapabilities = PlatformCapabilities.ANDROID,
    appVersionName: String = "1.3.7",
    appVersionCode: Int = 21,
    audioInspectorTitle: String = platformCapabilities.audioInspectorTitle,
    audioInspectorSubtitle: String = platformCapabilities.audioInspectorSubtitle,
    onShareInvite: ((String, String) -> Unit)? = null,
    onOpenBluetoothSettings: (() -> Unit)? = null,
    onOpenBluetoothDevSettings: (() -> Unit)? = null,
    platformHardwareCard: (@Composable () -> Unit)? = null,
    selectedWorkspace: TableWorkspace? = null,
    onSelectWorkspace: ((TableWorkspace) -> Unit)? = null,
    onToggleFloatingMiniSheet: (() -> Unit)? = null,
    spaceHoldToPoint: Boolean = false,
    showDesktopShortcuts: Boolean = false,
    pushToTalkPressed: Boolean = false,
    onSetPushToTalkEnabled: (Boolean) -> Unit = {},
    onSetPushToTalkPressed: (Boolean) -> Unit = {},
    sessionBanner: SessionBannerEvent? = null,
    onDismissSessionBanner: () -> Unit = {},
    callQuickAudioSwitcher: (@Composable () -> Unit)? = null,
    onBoundsReport: ((regionKey: String, left: Float, top: Float, right: Float, bottom: Float) -> Unit)? = null,
) {
    val palette = LocalTableTonePalette.current
    var internalWorkspace by rememberSaveable { mutableStateOf(TableWorkspace.DEFAULT_LAUNCH) }
    var audioSubPane by rememberSaveable { mutableStateOf(AudioSubPane.AMPLIFIER) }

    val activeWorkspace = selectedWorkspace ?: internalWorkspace
    val selectWorkspace: (TableWorkspace) -> Unit = { ws ->
        internalWorkspace = ws
        onSelectWorkspace?.invoke(ws)
    }

    val isRemoteListener = sharedTable.room != null && !sharedTable.isHost

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.pageBg),
    ) {
        val spec = remember(maxWidth.value, maxHeight.value) {
            WorkspaceLayoutEngine.computeSpec(maxWidth.value, maxHeight.value)
        }
        val showMiniPinButton = floatingMiniSheet.isPinned || sheetLibrary.activePage != null

        Scaffold(
            containerColor = palette.pageBg,
            topBar = {
                Surface(
                    color = palette.cardBg,
                    border = BorderStroke(1.dp, palette.cardBorder),
                    modifier = Modifier.reportBounds("top_bar", onBoundsReport),
                ) {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = palette.cardBg,
                            titleContentColor = palette.textPrimary,
                        ),
                        title = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = palette.accentBlueTint,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Hearing,
                                        contentDescription = null,
                                        tint = palette.accentBlue,
                                        modifier = Modifier
                                            .padding(6.dp)
                                            .size(20.dp),
                                    )
                                }
                                Column {
                                    Text(
                                        text = "TableTalk",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = if (spec.compactHeaderActions) 16.sp else 18.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val sub = if (spec.compactHeaderActions) {
                                        if (telemetry.isRunning) {
                                            "v$appVersionName · ${"%.1f".format(telemetry.totalLatencyMs)} ms"
                                        } else {
                                            "v$appVersionName · ${activeWorkspace.compactLabel}"
                                        }
                                    } else if (telemetry.isRunning) {
                                        "v$appVersionName · ${"%.1f".format(telemetry.totalLatencyMs)} ms · ${telemetry.sampleRate / 1000} kHz"
                                    } else {
                                        "v$appVersionName · ${activeWorkspace.subtitle}"
                                    }
                                    Text(
                                        text = sub,
                                        fontSize = 11.sp,
                                        color = palette.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        },
                        actions = {
                            val activeRoom = sharedTable.room
                            if (!spec.compactHeaderActions && activeRoom != null) {
                                Surface(
                                    onClick = { selectWorkspace(TableWorkspace.CALL_AND_MAP) },
                                    shape = RoundedCornerShape(999.dp),
                                    color = if (voipState.inVoiceCall) palette.emeraldBg else palette.accentBlueTint,
                                    border = BorderStroke(
                                        1.dp,
                                        if (voipState.inVoiceCall) {
                                            palette.emeraldText.copy(alpha = 0.45f)
                                        } else {
                                            palette.accentBlue.copy(alpha = 0.35f)
                                        },
                                    ),
                                    modifier = Modifier.padding(end = 4.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(if (voipState.inVoiceCall) palette.emeraldText else palette.accentBlue),
                                        )
                                        Text(
                                            text = if (voipState.inVoiceCall) {
                                                "In Call · ${activeRoom.roomCode}"
                                            } else {
                                                "Room ${activeRoom.roomCode}"
                                            },
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (voipState.inVoiceCall) palette.emeraldText else palette.accentBlue,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }

                            if (showMiniPinButton) {
                                IconButton(
                                    onClick = {
                                        if (onToggleFloatingMiniSheet != null) {
                                            onToggleFloatingMiniSheet()
                                        } else if (floatingMiniSheet.isPinned) {
                                            floatingMiniSheetActions.onToggleCollapse(!floatingMiniSheet.isCollapsed)
                                        } else {
                                            val ch = sheetLibrary.activeCharacter
                                            val pg = sheetLibrary.activePage
                                            val res = WorkspaceShortcutEngine.toggleFloatingSheetShortcut(
                                                current = floatingMiniSheet,
                                                activeCharacterId = ch?.id,
                                                activePageId = pg?.id,
                                                activePageTitle = if (ch != null && pg != null) "${ch.characterName} · ${pg.title}" else null,
                                            )
                                            floatingMiniSheetActions.onUpdateState(res.nextState)
                                            if (res.shouldOpenSheetWorkspace) {
                                                selectWorkspace(TableWorkspace.SHEET_AND_NOTES)
                                            }
                                        }
                                    },
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.PushPin,
                                        contentDescription = "Toggle Floating Mini-Sheet",
                                        tint = if (floatingMiniSheet.isPinned && !floatingMiniSheet.isCollapsed) {
                                            palette.accentBlue
                                        } else {
                                            palette.textSecondary
                                        },
                                    )
                                }
                            }

                            IconButton(
                                onClick = {
                                    onUpdateSettings(settings.copy(darkThemeMode = !settings.darkThemeMode))
                                },
                            ) {
                                Icon(
                                    imageVector = if (settings.darkThemeMode) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                                    contentDescription = "Toggle Tabletop Dim Theme",
                                    tint = palette.textSecondary,
                                )
                            }

                            Button(
                                onClick = onToggleEngine,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (telemetry.isRunning) palette.rosePrimary else palette.accentBlue,
                                    contentColor = Color.White,
                                ),
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(
                                    horizontal = if (spec.compactHeaderActions) 10.dp else 14.dp,
                                    vertical = 8.dp,
                                ),
                                modifier = Modifier
                                    .padding(end = if (spec.compactHeaderActions) 8.dp else 12.dp)
                                    .heightIn(min = 40.dp),
                            ) {
                                Icon(
                                    imageVector = if (telemetry.isRunning) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = when {
                                        telemetry.isRunning -> if (spec.compactHeaderActions) "Stop" else "Stop Audio"
                                        isRemoteListener -> "Listen"
                                        spec.compactHeaderActions -> "Start"
                                        else -> "Start Audio"
                                    },
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                )
                            }
                        },
                    )
                }
            },
            bottomBar = {
                if (spec.chromeStyle == NavigationChromeStyle.BOTTOM_BAR) {
                    Surface(
                        color = palette.cardBg,
                        modifier = Modifier.reportBounds("bottom_bar", onBoundsReport),
                    ) {
                        Column {
                            HorizontalDivider(color = palette.cardBorder)
                            NavigationBar(
                                containerColor = palette.cardBg,
                            ) {
                                for (ws in TableWorkspace.entries) {
                                    NavigationBarItem(
                                        selected = activeWorkspace == ws,
                                        onClick = { selectWorkspace(ws) },
                                        icon = {
                                            Icon(
                                                imageVector = ws.icon(),
                                                contentDescription = ws.label,
                                            )
                                        },
                                        label = {
                                            Text(
                                                text = ws.compactLabel,
                                                fontSize = 11.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            },
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (spec.chromeStyle == NavigationChromeStyle.LEFT_RAIL) {
                    Row(
                        modifier = Modifier
                            .fillMaxHeight()
                            .reportBounds("left_rail", onBoundsReport),
                    ) {
                        NavigationRail(
                            containerColor = palette.cardBg,
                            modifier = Modifier.width(spec.railWidthDp.dp),
                        ) {
                            Spacer(modifier = Modifier.weight(0.2f))
                            for (ws in TableWorkspace.entries) {
                                val badgeDot = (ws == TableWorkspace.CALL_AND_MAP && voipState.inVoiceCall) ||
                                    (ws == TableWorkspace.SHEET_AND_NOTES && floatingMiniSheet.isPinned)
                                NavigationRailItem(
                                    selected = activeWorkspace == ws,
                                    onClick = { selectWorkspace(ws) },
                                    icon = {
                                        Box {
                                            Icon(
                                                imageVector = ws.icon(),
                                                contentDescription = ws.label,
                                            )
                                            if (badgeDot) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(7.dp)
                                                        .align(Alignment.TopEnd)
                                                        .clip(CircleShape)
                                                        .background(
                                                            if (ws == TableWorkspace.CALL_AND_MAP) {
                                                                palette.emeraldText
                                                            } else {
                                                                palette.accentBlue
                                                            },
                                                        ),
                                                )
                                            }
                                        }
                                    },
                                    label = {
                                        Text(
                                            text = ws.compactLabel,
                                            fontSize = 10.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                )
                            }
                            Spacer(modifier = Modifier.weight(1f))
                        }
                        VerticalDivider(color = palette.cardBorder)
                    }
                }

                // Workspace content stage + root-mounted Floating Mini-Sheet strictly bounded inside it
                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .reportBounds("content_area", onBoundsReport),
                ) {
                    val density = LocalDensity.current
                    val contentWPx = with(density) { maxWidth.toPx() }
                    val contentHPx = with(density) { maxHeight.toPx() }

                    when (activeWorkspace) {
                        TableWorkspace.AUDIO -> {
                            if (spec.useTwoPaneAudio) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(14.dp),
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxHeight()
                                            .reportBounds("split_left", onBoundsReport)
                                            .verticalScroll(rememberScrollState()),
                                    ) {
                                        AmplifierSection(
                                            settings = settings,
                                            telemetry = telemetry,
                                            loopbackHistory = loopbackHistory,
                                            isRemoteListener = isRemoteListener,
                                            platformCapabilities = platformCapabilities,
                                            onToggleEngine = onToggleEngine,
                                            onUpdateSettings = onUpdateSettings,
                                            onPlayTestChime = onPlayTestChime,
                                            onMeasureLoopback = onMeasureLoopback,
                                            onCalibrateAnc = onCalibrateAnc,
                                            onApplyPixel8aPreset = onApplyPixel8aPreset,
                                            onApplyAlexaTab8Preset = onApplyAlexaTab8Preset,
                                            onSwitchToBtScoLowLag = onSwitchToBtScoLowLag,
                                            onApplyMinLagPreset = onApplyMinLagPreset,
                                            onApplyBalancedPreset = onApplyBalancedPreset,
                                            onToggleKaraokeMode = onToggleKaraokeMode,
                                            onApplyLoopbackRun = onApplyLoopbackRun,
                                            onClearLoopbackHistory = onClearLoopbackHistory,
                                        )
                                    }
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxHeight()
                                            .reportBounds("split_right", onBoundsReport)
                                            .verticalScroll(rememberScrollState()),
                                    ) {
                                        EqualizerSection(
                                            settings = settings,
                                            spectrumBars = telemetry.spectrumBars,
                                            sampleRate = telemetry.sampleRate,
                                            onSelectProfile = onSelectVocalProfile,
                                            onChangeBandGain = onChangeBandGain,
                                            onChangeRightBandGain = onChangeRightBandGain,
                                            onUpdateSettings = onUpdateSettings,
                                        )
                                    }
                                }
                            } else {
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .verticalScroll(rememberScrollState())
                                        .padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    SegmentedSelector(
                                        options = AudioSubPane.entries,
                                        selected = audioSubPane,
                                        labelProvider = { it.label },
                                        onSelect = { audioSubPane = it },
                                    )
                                    when (audioSubPane) {
                                        AudioSubPane.AMPLIFIER -> AmplifierSection(
                                            settings = settings,
                                            telemetry = telemetry,
                                            loopbackHistory = loopbackHistory,
                                            isRemoteListener = isRemoteListener,
                                            platformCapabilities = platformCapabilities,
                                            onToggleEngine = onToggleEngine,
                                            onUpdateSettings = onUpdateSettings,
                                            onPlayTestChime = onPlayTestChime,
                                            onMeasureLoopback = onMeasureLoopback,
                                            onCalibrateAnc = onCalibrateAnc,
                                            onApplyPixel8aPreset = onApplyPixel8aPreset,
                                            onApplyAlexaTab8Preset = onApplyAlexaTab8Preset,
                                            onSwitchToBtScoLowLag = onSwitchToBtScoLowLag,
                                            onApplyMinLagPreset = onApplyMinLagPreset,
                                            onApplyBalancedPreset = onApplyBalancedPreset,
                                            onToggleKaraokeMode = onToggleKaraokeMode,
                                            onApplyLoopbackRun = onApplyLoopbackRun,
                                            onClearLoopbackHistory = onClearLoopbackHistory,
                                        )
                                        AudioSubPane.EQUALIZER -> EqualizerSection(
                                            settings = settings,
                                            spectrumBars = telemetry.spectrumBars,
                                            sampleRate = telemetry.sampleRate,
                                            onSelectProfile = onSelectVocalProfile,
                                            onChangeBandGain = onChangeBandGain,
                                            onChangeRightBandGain = onChangeRightBandGain,
                                            onUpdateSettings = onUpdateSettings,
                                        )
                                    }
                                }
                            }
                        }

                        TableWorkspace.CALL_AND_MAP -> {
                            if (spec.useTwoPaneCallAndMap) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(14.dp),
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .weight(spec.callPaneWeight)
                                            .fillMaxHeight()
                                            .reportBounds("split_left", onBoundsReport)
                                            .verticalScroll(rememberScrollState()),
                                    ) {
                                        CallControlsPane(
                                            settings = settings,
                                            sharedTable = sharedTable,
                                            voipState = voipState,
                                            voipAecActive = telemetry.voipAecActive,
                                            aecErleDb = telemetry.aecErleDb,
                                            headphonesConnected = telemetry.headphonesConnected,
                                            videoFrames = videoFrames,
                                            mapCamConfig = mapCamConfig,
                                            platformCapabilities = platformCapabilities,
                                            onUpdateSettings = onUpdateSettings,
                                            onUpdateMapCamConfig = onUpdateMapCamConfig,
                                            onJoinVoiceCall = onJoinVoiceCall,
                                            onLeaveVoiceCall = onLeaveVoiceCall,
                                            onToggleLocalMicMute = onToggleLocalMicMute,
                                            onToggleAudioOnlySaver = onToggleAudioOnlySaver,
                                            onSetPeerVolume = onSetPeerVolume,
                                            onTogglePeerLocalMute = onTogglePeerLocalMute,
                                            onToggleMapCamRole = onToggleMapCamRole,
                                            onToggleLocalCamera = onToggleLocalCamera,
                                            onHostTable = onHostTable,
                                            onJoinTable = onJoinTable,
                                            onLeaveTable = onLeaveTable,
                                            onJoinAsDedicatedMapCam = onJoinAsDedicatedMapCam,
                                            onShareInvite = onShareInvite,
                                            onOpenSetup = { selectWorkspace(TableWorkspace.SETUP) },
                                            onOpenQuickMap = { onSetShowQuickMapSetup(true) },
                                            onLaunchMapCamera = onToggleMapCamSharing,
                                            frameToImageBitmap = frameToImageBitmap,
                                            inputDb = telemetry.inputDb,
                                            isAudioRunning = telemetry.isRunning,
                                            pushToTalkPressed = pushToTalkPressed,
                                            onSetPushToTalkEnabled = onSetPushToTalkEnabled,
                                            onSetPushToTalkPressed = onSetPushToTalkPressed,
                                            callQuickAudioSwitcher = callQuickAudioSwitcher,
                                        )
                                    }
                                    Column(
                                        modifier = Modifier
                                            .weight(spec.mapPaneWeight)
                                            .fillMaxHeight()
                                            .reportBounds("split_right", onBoundsReport)
                                            .verticalScroll(rememberScrollState()),
                                    ) {
                                        BattlemapWorkspacePane(
                                            sharedTable = sharedTable,
                                            voipState = voipState,
                                            videoFrames = videoFrames,
                                            availableCameras = availableCameras,
                                            localMapCamActive = localMapCamActive,
                                            mapCamError = mapCamError,
                                            mapCamConfig = mapCamConfig,
                                            mapCamPresets = mapCamPresets,
                                            calibratingMapCam = calibratingMapCam,
                                            mapCanvasState = mapCanvasState,
                                            showQuickMapSetup = showQuickMapSetup,
                                            spaceHoldToPoint = spaceHoldToPoint,
                                            expandedCanvas = true,
                                            onSetCalibratingMapCam = onSetCalibratingMapCam,
                                            onToggleMapCamSharing = onToggleMapCamSharing,
                                            onUpdateMapCamConfig = onUpdateMapCamConfig,
                                            onSaveMapCamPreset = onSaveMapCamPreset,
                                            onSelectMapCamera = onSelectMapCamera,
                                            onRefreshMapCameras = onRefreshMapCameras,
                                            onSetShowQuickMapSetup = onSetShowQuickMapSetup,
                                            onApplyQuickMap = onApplyQuickMap,
                                            onSelectMapBackgroundMode = onSelectMapBackgroundMode,
                                            onSelectMapCell = onSelectMapCell,
                                            mapCanvasActions = mapCanvasActions,
                                            frameToImageBitmap = frameToImageBitmap,
                                            onOpenSetup = { selectWorkspace(TableWorkspace.SETUP) },
                                        )
                                    }
                                }
                            } else {
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .verticalScroll(rememberScrollState())
                                        .padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    CallControlsPane(
                                        settings = settings,
                                        sharedTable = sharedTable,
                                        voipState = voipState,
                                        voipAecActive = telemetry.voipAecActive,
                                        aecErleDb = telemetry.aecErleDb,
                                        headphonesConnected = telemetry.headphonesConnected,
                                        videoFrames = videoFrames,
                                        mapCamConfig = mapCamConfig,
                                        platformCapabilities = platformCapabilities,
                                        onUpdateSettings = onUpdateSettings,
                                        onUpdateMapCamConfig = onUpdateMapCamConfig,
                                        onJoinVoiceCall = onJoinVoiceCall,
                                        onLeaveVoiceCall = onLeaveVoiceCall,
                                        onToggleLocalMicMute = onToggleLocalMicMute,
                                        onToggleAudioOnlySaver = onToggleAudioOnlySaver,
                                        onSetPeerVolume = onSetPeerVolume,
                                        onTogglePeerLocalMute = onTogglePeerLocalMute,
                                        onToggleMapCamRole = onToggleMapCamRole,
                                        onToggleLocalCamera = onToggleLocalCamera,
                                        onHostTable = onHostTable,
                                        onJoinTable = onJoinTable,
                                        onLeaveTable = onLeaveTable,
                                        onJoinAsDedicatedMapCam = onJoinAsDedicatedMapCam,
                                        onShareInvite = onShareInvite,
                                        onOpenSetup = { selectWorkspace(TableWorkspace.SETUP) },
                                        onOpenQuickMap = { onSetShowQuickMapSetup(true) },
                                        onLaunchMapCamera = onToggleMapCamSharing,
                                        frameToImageBitmap = frameToImageBitmap,
                                        inputDb = telemetry.inputDb,
                                        isAudioRunning = telemetry.isRunning,
                                        pushToTalkPressed = pushToTalkPressed,
                                        onSetPushToTalkEnabled = onSetPushToTalkEnabled,
                                        onSetPushToTalkPressed = onSetPushToTalkPressed,
                                        callQuickAudioSwitcher = callQuickAudioSwitcher,
                                    )
                                    BattlemapWorkspacePane(
                                        sharedTable = sharedTable,
                                        voipState = voipState,
                                        videoFrames = videoFrames,
                                        availableCameras = availableCameras,
                                        localMapCamActive = localMapCamActive,
                                        mapCamError = mapCamError,
                                        mapCamConfig = mapCamConfig,
                                        mapCamPresets = mapCamPresets,
                                        calibratingMapCam = calibratingMapCam,
                                        mapCanvasState = mapCanvasState,
                                        showQuickMapSetup = showQuickMapSetup,
                                        spaceHoldToPoint = spaceHoldToPoint,
                                        expandedCanvas = false,
                                        onSetCalibratingMapCam = onSetCalibratingMapCam,
                                        onToggleMapCamSharing = onToggleMapCamSharing,
                                        onUpdateMapCamConfig = onUpdateMapCamConfig,
                                        onSaveMapCamPreset = onSaveMapCamPreset,
                                        onSelectMapCamera = onSelectMapCamera,
                                        onRefreshMapCameras = onRefreshMapCameras,
                                        onSetShowQuickMapSetup = onSetShowQuickMapSetup,
                                        onApplyQuickMap = onApplyQuickMap,
                                        onSelectMapBackgroundMode = onSelectMapBackgroundMode,
                                        onSelectMapCell = onSelectMapCell,
                                        mapCanvasActions = mapCanvasActions,
                                        frameToImageBitmap = frameToImageBitmap,
                                        onOpenSetup = { selectWorkspace(TableWorkspace.SETUP) },
                                    )
                                }
                            }
                        }

                        TableWorkspace.SHEET_AND_NOTES -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(if (spec.useTwoPaneSheetNotes) 14.dp else 12.dp),
                            ) {
                                SheetScannerSection(
                                    library = sheetLibrary,
                                    scannerDraft = sheetScannerDraft,
                                    draftPreviewFrame = sheetDraftPreviewFrame,
                                    liveCameraOpen = sheetScannerCameraOpen,
                                    liveCameraFrame = videoFrames["map_raw"] ?: videoFrames["local"],
                                    isProcessing = sheetScannerProcessing,
                                    actions = sheetScannerActions,
                                    frameToImageBitmap = frameToImageBitmap,
                                    loadPageImageBitmap = loadSheetPageBitmap,
                                    activeInkPage = activeSheetInkPage,
                                    sheetToolbarState = sheetToolbarState,
                                    sheetCanvasActions = sheetCanvasActions,
                                    useSplitView = spec.useTwoPaneSheetNotes,
                                    notesState = notesState,
                                    notesActions = notesActions,
                                    onPinMiniSheet = onPinMiniSheet,
                                    restoredZoomCrop = restoredZoomCrop,
                                    restoredZoomCropSeq = restoredZoomCropSeq,
                                )
                            }
                        }

                        TableWorkspace.SETUP -> {
                            if (spec.useTwoPaneSetup) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(14.dp),
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxHeight()
                                            .reportBounds("split_left", onBoundsReport)
                                            .verticalScroll(rememberScrollState()),
                                    ) {
                                        RoomSetupSection(
                                            settings = settings,
                                            sharedTable = sharedTable,
                                            isEngineRunning = telemetry.isRunning,
                                            platformCapabilities = platformCapabilities,
                                            onUpdateSettings = onUpdateSettings,
                                            onHostTable = onHostTable,
                                            onJoinTable = onJoinTable,
                                            onLeaveTable = onLeaveTable,
                                            onToggleEngine = onToggleEngine,
                                            onToggleListenerMute = onToggleListenerMute,
                                            onJoinAsDedicatedMapCam = onJoinAsDedicatedMapCam,
                                            onShareInvite = onShareInvite,
                                            onOpenCallAndMap = { selectWorkspace(TableWorkspace.CALL_AND_MAP) },
                                        )
                                    }
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxHeight()
                                            .reportBounds("split_right", onBoundsReport)
                                            .verticalScroll(rememberScrollState()),
                                    ) {
                                        TabletopGuideSection(
                                            settings = settings,
                                            telemetry = telemetry,
                                            onUpdateSettings = onUpdateSettings,
                                            onSetMediaVolumePercent = onSetMediaVolumePercent,
                                            onRaiseMediaVolumeTo65 = onRaiseMediaVolumeTo65,
                                            appVersionName = appVersionName,
                                            appVersionCode = appVersionCode,
                                            audioInspectorTitle = audioInspectorTitle,
                                            audioInspectorSubtitle = audioInspectorSubtitle,
                                            onOpenBluetoothSettings = onOpenBluetoothSettings,
                                            onOpenBluetoothDevSettings = onOpenBluetoothDevSettings,
                                            platformHardwareCard = platformHardwareCard,
                                            showDesktopShortcutsCard = showDesktopShortcuts,
                                            platformCapabilities = platformCapabilities,
                                        )
                                    }
                                }
                            } else {
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .verticalScroll(rememberScrollState())
                                        .padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    RoomSetupSection(
                                        settings = settings,
                                        sharedTable = sharedTable,
                                        isEngineRunning = telemetry.isRunning,
                                        platformCapabilities = platformCapabilities,
                                        onUpdateSettings = onUpdateSettings,
                                        onHostTable = onHostTable,
                                        onJoinTable = onJoinTable,
                                        onLeaveTable = onLeaveTable,
                                        onToggleEngine = onToggleEngine,
                                        onToggleListenerMute = onToggleListenerMute,
                                        onJoinAsDedicatedMapCam = onJoinAsDedicatedMapCam,
                                        onShareInvite = onShareInvite,
                                        onOpenCallAndMap = { selectWorkspace(TableWorkspace.CALL_AND_MAP) },
                                    )
                                    TabletopGuideSection(
                                        settings = settings,
                                        telemetry = telemetry,
                                        onUpdateSettings = onUpdateSettings,
                                        onSetMediaVolumePercent = onSetMediaVolumePercent,
                                        onRaiseMediaVolumeTo65 = onRaiseMediaVolumeTo65,
                                        appVersionName = appVersionName,
                                        appVersionCode = appVersionCode,
                                        audioInspectorTitle = audioInspectorTitle,
                                        audioInspectorSubtitle = audioInspectorSubtitle,
                                        onOpenBluetoothSettings = onOpenBluetoothSettings,
                                        onOpenBluetoothDevSettings = onOpenBluetoothDevSettings,
                                        platformHardwareCard = platformHardwareCard,
                                        showDesktopShortcutsCard = showDesktopShortcuts,
                                        platformCapabilities = platformCapabilities,
                                    )
                                }
                            }
                        }
                    }

                    // Root-mounted Floating Quick-Reference Mini-Sheet floating over any workspace
                    val pinnedChar = sheetLibrary.characters.firstOrNull { it.id == floatingMiniSheet.characterId }
                    val pinnedPage = pinnedChar?.pages?.firstOrNull { it.id == floatingMiniSheet.pageId }
                    val pinnedBitmap = remember(pinnedChar?.id, pinnedPage?.id, pinnedPage?.pngFileName) {
                        if (pinnedChar != null && pinnedPage != null) {
                            loadSheetPageBitmap(pinnedChar.id, pinnedPage)
                        } else {
                            null
                        }
                    }
                    FloatingSheetOverlay(
                        miniState = floatingMiniSheet,
                        pinnedPage = pinnedPage,
                        pinnedBitmap = pinnedBitmap,
                        pinnedInk = pinnedSheetInkPage,
                        toolbarState = sheetToolbarState,
                        containerWidthPx = contentWPx,
                        containerHeightPx = contentHPx,
                        actions = floatingMiniSheetActions.copy(
                            onExpandFullScreen = {
                                selectWorkspace(TableWorkspace.SHEET_AND_NOTES)
                                floatingMiniSheetActions.onExpandFullScreen()
                            },
                        ),
                        modifier = Modifier.reportBounds("mini_sheet", onBoundsReport),
                    )

                    androidx.compose.animation.AnimatedVisibility(
                        visible = sessionBanner != null,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 10.dp, start = 16.dp, end = 16.dp)
                            .reportBounds("session_banner", onBoundsReport),
                    ) {
                        sessionBanner?.let { banner ->
                            val (bg, border, fg, icon) = when (banner.kind) {
                                SessionBannerKind.SUCCESS -> Quadruple(
                                    palette.emeraldBg,
                                    palette.emeraldText.copy(alpha = 0.45f),
                                    palette.emeraldText,
                                    Icons.Rounded.CheckCircle,
                                )
                                SessionBannerKind.WARNING -> Quadruple(
                                    palette.amberBg,
                                    palette.amberBorder,
                                    palette.amberText,
                                    Icons.Rounded.WarningAmber,
                                )
                                SessionBannerKind.INFO -> Quadruple(
                                    palette.accentBlueTint,
                                    palette.accentBlue.copy(alpha = 0.4f),
                                    palette.accentBlue,
                                    Icons.Rounded.Info,
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = bg,
                                border = BorderStroke(1.dp, border),
                                shadowElevation = 4.dp,
                                modifier = Modifier.clickable(onClick = onDismissSessionBanner),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        imageVector = icon,
                                        contentDescription = null,
                                        tint = fg,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = banner.message,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = fg,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
