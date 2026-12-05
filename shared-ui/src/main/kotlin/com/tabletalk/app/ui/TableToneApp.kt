package com.tabletalk.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tabletalk.app.audio.OboeBackendFormatter
import com.tabletalk.app.audio.TableLayoutClass
import com.tabletalk.app.model.AudioTelemetry
import com.tabletalk.app.model.CharacterSheetLibrary
import com.tabletalk.app.model.CharacterSheetPage
import com.tabletalk.app.model.DspSettings
import com.tabletalk.app.model.FloatingMiniSheetEngine
import com.tabletalk.app.model.FloatingMiniSheetState
import com.tabletalk.app.model.GridCell
import com.tabletalk.app.model.GridSpec
import com.tabletalk.app.model.LoopbackResult
import com.tabletalk.app.model.MapBackgroundMode
import com.tabletalk.app.model.MapCanvasState
import com.tabletalk.app.model.NotesWorkspaceState
import com.tabletalk.app.model.SavedZoomCrop
import com.tabletalk.app.model.SharedTableUiState
import com.tabletalk.app.model.SheetCanvasToolbarState
import com.tabletalk.app.model.SheetInkPage
import com.tabletalk.app.model.SheetScannerDraft
import com.tabletalk.app.model.VocalProfile
import com.tabletalk.app.model.VoipMeshUiState
import com.tabletalk.app.network.VideoFrameSnapshot
import com.tabletalk.app.ui.screens.AmplifierSection
import com.tabletalk.app.vision.CameraDeviceOption
import com.tabletalk.app.vision.MapCamCalibrationConfig
import com.tabletalk.app.ui.components.FloatingMiniSheetActions
import com.tabletalk.app.ui.components.FloatingSheetOverlay
import com.tabletalk.app.ui.components.MapCanvasActions
import com.tabletalk.app.ui.components.NotesWorkspaceActions
import com.tabletalk.app.ui.components.SheetCanvasActions
import com.tabletalk.app.ui.screens.EqualizerSection
import com.tabletalk.app.ui.screens.SharedTableSection
import com.tabletalk.app.ui.screens.SheetScannerActions
import com.tabletalk.app.ui.screens.SheetScannerSection
import com.tabletalk.app.ui.screens.TabletopGuideSection
import com.tabletalk.app.ui.theme.LocalTableTonePalette
import com.tabletalk.app.ui.theme.TableTalkTheme

enum class TableToneTab(val label: String, val icon: ImageVector) {
    AMPLIFIER("Amplifier", Icons.Rounded.Hearing),
    EQUALIZER("Vocal EQ", Icons.Rounded.Tune),
    SHARED_TABLE("Shared Table", Icons.Rounded.Radio),
    SHEETS("Sheets", Icons.Rounded.Description),
    TABLETOP_BT("Tabletop & BT", Icons.Rounded.Settings),
}

private enum class MediumTabletMode {
    CONSOLE,
    SHARED_TABLE,
    SHEETS,
    GUIDE,
}

private enum class WideTabletMode {
    CONSOLE,
    SHEETS,
    GUIDE,
}

/**
 * Adaptive phone + 8.7" tablet (Alexa Tablet 8, 1340×800 5:3) + wide tablet TableTalk console UI.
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
    appVersionName: String = "0.2.0",
    appVersionCode: Int = 12,
    audioInspectorTitle: String = "Native Oboe Audio & Bluetooth",
    audioInspectorSubtitle: String = "C++17 Full-Duplex AAudio / OpenSL ES Hardware Inspector",
    onShareInvite: ((String, String) -> Unit)? = null,
    onOpenBluetoothSettings: (() -> Unit)? = null,
    onOpenBluetoothDevSettings: (() -> Unit)? = null,
    platformHardwareCard: (@Composable () -> Unit)? = null,
) {
    val palette = LocalTableTonePalette.current
    var selectedTab by rememberSaveable { mutableStateOf(TableToneTab.AMPLIFIER) }
    var mediumMode by rememberSaveable { mutableStateOf(MediumTabletMode.CONSOLE) }
    var wideMode by rememberSaveable { mutableStateOf(WideTabletMode.CONSOLE) }

    val isRemoteListener = sharedTable.room != null && !sharedTable.isHost

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.pageBg),
    ) {
        val density = LocalDensity.current
        val containerWPx = with(density) { maxWidth.toPx() }
        val containerHPx = with(density) { maxHeight.toPx() }
        val useSplitSheetNotes = FloatingMiniSheetEngine.shouldUseSplitView(maxWidth.value, maxHeight.value)
        val layoutClass = OboeBackendFormatter.classifyTabletLayout(maxWidth.value, maxHeight.value)
        val isWideTablet = layoutClass == TableLayoutClass.WIDE_THREE_COL
        val isMediumTablet = layoutClass == TableLayoutClass.MEDIUM_TWO_COL

        Scaffold(
            containerColor = palette.pageBg,
            topBar = {
                Surface(
                    color = palette.cardBg,
                    border = BorderStroke(1.dp, palette.cardBorder),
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
                                        fontSize = 18.sp,
                                    )
                                    Text(
                                        text = "v$appVersionName · Ultra-Low-Lag Audio",
                                        fontSize = 11.sp,
                                        color = palette.textSecondary,
                                    )
                                }
                            }
                        },
                        actions = {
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
                            if (isMediumTablet) {
                                OutlinedButton(
                                    onClick = {
                                        mediumMode = when (mediumMode) {
                                            MediumTabletMode.CONSOLE -> MediumTabletMode.SHARED_TABLE
                                            MediumTabletMode.SHARED_TABLE -> MediumTabletMode.SHEETS
                                            MediumTabletMode.SHEETS -> MediumTabletMode.GUIDE
                                            MediumTabletMode.GUIDE -> MediumTabletMode.CONSOLE
                                        }
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    modifier = Modifier.padding(end = 6.dp),
                                ) {
                                    Text(
                                        text = when (mediumMode) {
                                            MediumTabletMode.CONSOLE -> "Shared Table"
                                            MediumTabletMode.SHARED_TABLE -> "Sheets"
                                            MediumTabletMode.SHEETS -> "Tabletop & BT"
                                            MediumTabletMode.GUIDE -> "Amp + EQ"
                                        },
                                        fontSize = 12.sp,
                                    )
                                }
                            } else if (isWideTablet) {
                                OutlinedButton(
                                    onClick = {
                                        wideMode = if (wideMode == WideTabletMode.SHEETS) WideTabletMode.CONSOLE else WideTabletMode.SHEETS
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    modifier = Modifier.padding(end = 6.dp),
                                ) {
                                    Text(
                                        text = if (wideMode == WideTabletMode.SHEETS) "Console Grid" else "Sheets",
                                        fontSize = 12.sp,
                                    )
                                }
                                OutlinedButton(
                                    onClick = {
                                        wideMode = if (wideMode == WideTabletMode.GUIDE) WideTabletMode.CONSOLE else WideTabletMode.GUIDE
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    modifier = Modifier.padding(end = 8.dp),
                                ) {
                                    Text(
                                        text = if (wideMode == WideTabletMode.GUIDE) "Console Grid" else "Tabletop & BT",
                                        fontSize = 12.sp,
                                    )
                                }
                            }
                            Button(
                                onClick = onToggleEngine,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (telemetry.isRunning) palette.rosePrimary else palette.accentBlue,
                                    contentColor = Color.White,
                                ),
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .padding(end = 12.dp)
                                    .heightIn(min = 42.dp),
                            ) {
                                Icon(
                                    imageVector = if (telemetry.isRunning) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = when {
                                        telemetry.isRunning -> "Stop"
                                        isRemoteListener -> "Listen to Table"
                                        else -> "Start Amplifier"
                                    },
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        },
                    )
                }
            },
            bottomBar = {
                if (!isWideTablet && !isMediumTablet) {
                    NavigationBar(
                        containerColor = palette.cardBg,
                    ) {
                        for (tab in TableToneTab.entries) {
                            NavigationBarItem(
                                selected = selectedTab == tab,
                                onClick = { selectedTab = tab },
                                icon = {
                                    Icon(imageVector = tab.icon, contentDescription = tab.label)
                                },
                                label = {
                                    Text(text = tab.label, fontSize = 11.sp, maxLines = 1)
                                },
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            when {
                isWideTablet -> {
                    when (wideMode) {
                        WideTabletMode.GUIDE -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(innerPadding)
                                    .verticalScroll(rememberScrollState())
                                    .padding(20.dp),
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
                                )
                            }
                        }
                        WideTabletMode.SHEETS -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(innerPadding)
                                    .padding(18.dp),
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
                                    useSplitView = true,
                                    notesState = notesState,
                                    notesActions = notesActions,
                                    onPinMiniSheet = onPinMiniSheet,
                                    restoredZoomCrop = restoredZoomCrop,
                                    restoredZoomCropSeq = restoredZoomCropSeq,
                                )
                            }
                        }
                        WideTabletMode.CONSOLE -> {
                            Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(innerPadding)
                                .padding(16.dp),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .verticalScroll(rememberScrollState()),
                            ) {
                                AmplifierSection(
                                    settings = settings,
                                    telemetry = telemetry,
                                    loopbackHistory = loopbackHistory,
                                    isRemoteListener = isRemoteListener,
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
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .verticalScroll(rememberScrollState()),
                            ) {
                                SharedTableSection(
                                    settings = settings,
                                    sharedTable = sharedTable,
                                    voipState = voipState,
                                    isEngineRunning = telemetry.isRunning,
                                    voipAecActive = telemetry.voipAecActive,
                                    aecErleDb = telemetry.aecErleDb,
                                    headphonesConnected = telemetry.headphonesConnected,
                                    onUpdateSettings = onUpdateSettings,
                                    onHostTable = onHostTable,
                                    onJoinTable = onJoinTable,
                                    onLeaveTable = onLeaveTable,
                                    onToggleEngine = onToggleEngine,
                                    onToggleListenerMute = onToggleListenerMute,
                                    onJoinVoiceCall = onJoinVoiceCall,
                                    onLeaveVoiceCall = onLeaveVoiceCall,
                                    onToggleLocalMicMute = onToggleLocalMicMute,
                                    onToggleAudioOnlySaver = onToggleAudioOnlySaver,
                                    onSetPeerVolume = onSetPeerVolume,
                                    onTogglePeerLocalMute = onTogglePeerLocalMute,
                                    onToggleMapCamRole = onToggleMapCamRole,
                                    onJoinAsDedicatedMapCam = onJoinAsDedicatedMapCam,
                                    videoFrames = videoFrames,
                                    onToggleLocalCamera = onToggleLocalCamera,
                                    availableCameras = availableCameras,
                                    mapCamConfig = mapCamConfig,
                                    mapCamPresets = mapCamPresets,
                                    calibratingMapCam = calibratingMapCam,
                                    onSetCalibratingMapCam = onSetCalibratingMapCam,
                                    onToggleMapCamSharing = onToggleMapCamSharing,
                                    onUpdateMapCamConfig = onUpdateMapCamConfig,
                                    onSaveMapCamPreset = onSaveMapCamPreset,
                                    onSelectMapCamera = onSelectMapCamera,
                                    mapCanvasState = mapCanvasState,
                                    showQuickMapSetup = showQuickMapSetup,
                                    onSetShowQuickMapSetup = onSetShowQuickMapSetup,
                                    onApplyQuickMap = onApplyQuickMap,
                                    onSelectMapBackgroundMode = onSelectMapBackgroundMode,
                                    onSelectMapCell = onSelectMapCell,
                                    mapCanvasActions = mapCanvasActions,
                                    frameToImageBitmap = frameToImageBitmap,
                                    onShareInvite = onShareInvite,
                                )
                            }
                        }
                        }
                    }
                }
                isMediumTablet -> {
                    when (mediumMode) {
                        MediumTabletMode.CONSOLE -> {
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(innerPadding)
                                    .padding(14.dp),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .verticalScroll(rememberScrollState()),
                                ) {
                                    AmplifierSection(
                                        settings = settings,
                                        telemetry = telemetry,
                                        loopbackHistory = loopbackHistory,
                                        isRemoteListener = isRemoteListener,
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
                        }
                        MediumTabletMode.SHARED_TABLE -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(innerPadding)
                                    .verticalScroll(rememberScrollState())
                                    .padding(16.dp),
                            ) {
                                SharedTableSection(
                                    settings = settings,
                                    sharedTable = sharedTable,
                                    voipState = voipState,
                                    isEngineRunning = telemetry.isRunning,
                                    voipAecActive = telemetry.voipAecActive,
                                    aecErleDb = telemetry.aecErleDb,
                                    headphonesConnected = telemetry.headphonesConnected,
                                    onUpdateSettings = onUpdateSettings,
                                    onHostTable = onHostTable,
                                    onJoinTable = onJoinTable,
                                    onLeaveTable = onLeaveTable,
                                    onToggleEngine = onToggleEngine,
                                    onToggleListenerMute = onToggleListenerMute,
                                    onJoinVoiceCall = onJoinVoiceCall,
                                    onLeaveVoiceCall = onLeaveVoiceCall,
                                    onToggleLocalMicMute = onToggleLocalMicMute,
                                    onToggleAudioOnlySaver = onToggleAudioOnlySaver,
                                    onSetPeerVolume = onSetPeerVolume,
                                    onTogglePeerLocalMute = onTogglePeerLocalMute,
                                    onToggleMapCamRole = onToggleMapCamRole,
                                    onJoinAsDedicatedMapCam = onJoinAsDedicatedMapCam,
                                    videoFrames = videoFrames,
                                    onToggleLocalCamera = onToggleLocalCamera,
                                    availableCameras = availableCameras,
                                    mapCamConfig = mapCamConfig,
                                    mapCamPresets = mapCamPresets,
                                    calibratingMapCam = calibratingMapCam,
                                    onSetCalibratingMapCam = onSetCalibratingMapCam,
                                    onToggleMapCamSharing = onToggleMapCamSharing,
                                    onUpdateMapCamConfig = onUpdateMapCamConfig,
                                    onSaveMapCamPreset = onSaveMapCamPreset,
                                    onSelectMapCamera = onSelectMapCamera,
                                    mapCanvasState = mapCanvasState,
                                    showQuickMapSetup = showQuickMapSetup,
                                    onSetShowQuickMapSetup = onSetShowQuickMapSetup,
                                    onApplyQuickMap = onApplyQuickMap,
                                    onSelectMapBackgroundMode = onSelectMapBackgroundMode,
                                    onSelectMapCell = onSelectMapCell,
                                    mapCanvasActions = mapCanvasActions,
                                    frameToImageBitmap = frameToImageBitmap,
                                    onShareInvite = onShareInvite,
                                )
                            }
                        }
                        MediumTabletMode.SHEETS -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(innerPadding)
                                    .padding(14.dp),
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
                                    useSplitView = true,
                                    notesState = notesState,
                                    notesActions = notesActions,
                                    onPinMiniSheet = onPinMiniSheet,
                                    restoredZoomCrop = restoredZoomCrop,
                                    restoredZoomCropSeq = restoredZoomCropSeq,
                                )
                            }
                        }
                        MediumTabletMode.GUIDE -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(innerPadding)
                                    .verticalScroll(rememberScrollState())
                                    .padding(16.dp),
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
                                )
                            }
                        }
                    }
                }
                else -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .verticalScroll(rememberScrollState())
                            .padding(14.dp),
                    ) {
                        when (selectedTab) {
                            TableToneTab.AMPLIFIER -> AmplifierSection(
                                settings = settings,
                                telemetry = telemetry,
                                loopbackHistory = loopbackHistory,
                                isRemoteListener = isRemoteListener,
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
                            TableToneTab.EQUALIZER -> EqualizerSection(
                                settings = settings,
                                spectrumBars = telemetry.spectrumBars,
                                sampleRate = telemetry.sampleRate,
                                onSelectProfile = onSelectVocalProfile,
                                onChangeBandGain = onChangeBandGain,
                                onChangeRightBandGain = onChangeRightBandGain,
                                onUpdateSettings = onUpdateSettings,
                            )
                            TableToneTab.SHARED_TABLE -> SharedTableSection(
                                settings = settings,
                                sharedTable = sharedTable,
                                voipState = voipState,
                                isEngineRunning = telemetry.isRunning,
                                voipAecActive = telemetry.voipAecActive,
                                aecErleDb = telemetry.aecErleDb,
                                headphonesConnected = telemetry.headphonesConnected,
                                onUpdateSettings = onUpdateSettings,
                                onHostTable = onHostTable,
                                onJoinTable = onJoinTable,
                                onLeaveTable = onLeaveTable,
                                onToggleEngine = onToggleEngine,
                                onToggleListenerMute = onToggleListenerMute,
                                onJoinVoiceCall = onJoinVoiceCall,
                                onLeaveVoiceCall = onLeaveVoiceCall,
                                onToggleLocalMicMute = onToggleLocalMicMute,
                                onToggleAudioOnlySaver = onToggleAudioOnlySaver,
                                onSetPeerVolume = onSetPeerVolume,
                                onTogglePeerLocalMute = onTogglePeerLocalMute,
                                onToggleMapCamRole = onToggleMapCamRole,
                                onJoinAsDedicatedMapCam = onJoinAsDedicatedMapCam,
                                videoFrames = videoFrames,
                                onToggleLocalCamera = onToggleLocalCamera,
                                availableCameras = availableCameras,
                                mapCamConfig = mapCamConfig,
                                mapCamPresets = mapCamPresets,
                                calibratingMapCam = calibratingMapCam,
                                onSetCalibratingMapCam = onSetCalibratingMapCam,
                                onToggleMapCamSharing = onToggleMapCamSharing,
                                onUpdateMapCamConfig = onUpdateMapCamConfig,
                                onSaveMapCamPreset = onSaveMapCamPreset,
                                onSelectMapCamera = onSelectMapCamera,
                                mapCanvasState = mapCanvasState,
                                showQuickMapSetup = showQuickMapSetup,
                                onSetShowQuickMapSetup = onSetShowQuickMapSetup,
                                onApplyQuickMap = onApplyQuickMap,
                                onSelectMapBackgroundMode = onSelectMapBackgroundMode,
                                onSelectMapCell = onSelectMapCell,
                                mapCanvasActions = mapCanvasActions,
                                frameToImageBitmap = frameToImageBitmap,
                                onShareInvite = onShareInvite,
                            )
                            TableToneTab.SHEETS -> SheetScannerSection(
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
                                useSplitView = useSplitSheetNotes,
                                notesState = notesState,
                                notesActions = notesActions,
                                onPinMiniSheet = onPinMiniSheet,
                                restoredZoomCrop = restoredZoomCrop,
                                restoredZoomCropSeq = restoredZoomCropSeq,
                            )
                            TableToneTab.TABLETOP_BT -> TabletopGuideSection(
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
                            )
                        }
                    }
                }
            }
        }

        // Root-mounted Floating Quick-Reference Mini-Sheet floating cleanly over any active tab.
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
            containerWidthPx = containerWPx,
            containerHeightPx = containerHPx,
            actions = floatingMiniSheetActions.copy(
                onExpandFullScreen = {
                    selectedTab = TableToneTab.SHEETS
                    mediumMode = MediumTabletMode.SHEETS
                    wideMode = WideTabletMode.SHEETS
                    floatingMiniSheetActions.onExpandFullScreen()
                },
            ),
        )
    }
}
