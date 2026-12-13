package com.tabletalk.app

import android.Manifest
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.tabletalk.app.model.CaptureSource
import com.tabletalk.app.model.PeerRole
import com.tabletalk.app.model.PlatformCapabilities
import com.tabletalk.app.model.TableWorkspace
import com.tabletalk.app.ui.TableToneApp
import com.tabletalk.app.ui.TableToneViewModel
import com.tabletalk.app.ui.components.FloatingMiniSheetActions
import com.tabletalk.app.ui.components.MapCanvasActions
import com.tabletalk.app.ui.components.NotesWorkspaceActions
import com.tabletalk.app.ui.components.SheetCanvasActions
import com.tabletalk.app.ui.screens.SheetScannerActions
import com.tabletalk.app.ui.theme.TableTalkTheme

/**
 * Main native Activity for TableTalk (ultra-low-latency tabletop voice isolation & amplification).
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val vm: TableToneViewModel = viewModel()
            val settings by vm.settings.collectAsState()
            val telemetry by vm.telemetry.collectAsState()
            val sharedTable by vm.sharedTable.collectAsState()
            val voipState by vm.voipState.collectAsState()
            val videoFrames by vm.videoFrames.collectAsState()
            val availableCameras by vm.availableCameras.collectAsState()
            val localMapCamActive by vm.localMapCamActive.collectAsState()
            val mapCamError by vm.mapCamError.collectAsState()
            val mapCamConfig by vm.mapCamConfig.collectAsState()
            val mapCamPresets by vm.mapCamPresets.collectAsState()
            val calibratingMapCam by vm.calibratingMapCam.collectAsState()
            val mapCanvasState by vm.mapCanvasState.collectAsState()
            val showQuickMapSetup by vm.showQuickMapSetup.collectAsState()
            val sheetLibrary by vm.sheetLibrary.collectAsState()
            val sheetScannerDraft by vm.sheetScannerDraft.collectAsState()
            val sheetDraftPreviewFrame by vm.sheetDraftPreviewFrame.collectAsState()
            val sheetScannerCameraOpen by vm.sheetScannerCameraOpen.collectAsState()
            val sheetScannerProcessing by vm.sheetScannerProcessing.collectAsState()
            val activeSheetInkPage by vm.activeSheetInkPage.collectAsState()
            val sheetToolbarState by vm.sheetToolbarState.collectAsState()
            val notesState by vm.notesState.collectAsState()
            val floatingMiniSheet by vm.floatingMiniSheet.collectAsState()
            val pinnedSheetInkPage by vm.pinnedSheetInkPage.collectAsState()
            val restoredZoomCrop by vm.restoredZoomCrop.collectAsState()
            val restoredZoomCropSeq by vm.restoredZoomCropSeq.collectAsState()
            val activeWorkspace by vm.activeWorkspace.collectAsState()
            val pushToTalkPressed by vm.pushToTalkPressed.collectAsState()
            val sessionBanner by vm.sessionBanner.collectAsState()
            val loopbackHistory by vm.loopbackHistory.collectAsState()

            val sheetDocumentLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenMultipleDocuments(),
            ) { uris ->
                if (uris.isNotEmpty()) {
                    vm.importSheetUris(uris)
                }
            }

            var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }
            var pendingNeedsMic by remember { mutableStateOf(false) }

            val permissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestMultiplePermissions(),
            ) { grants ->
                val micGranted = grants[Manifest.permission.RECORD_AUDIO] == true ||
                    ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED
                val needsMic = pendingNeedsMic
                val action = pendingAction
                pendingAction = null
                pendingNeedsMic = false
                if (action != null && (!needsMic || micGranted || settings.captureSource != CaptureSource.PHONE_MIC)) {
                    action()
                }
            }

            fun runWithPermissions(needsMic: Boolean, needsCamera: Boolean = false, action: () -> Unit) {
                val needed = buildList {
                    if (needsMic &&
                        ContextCompat.checkSelfPermission(
                            this@MainActivity,
                            Manifest.permission.RECORD_AUDIO,
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        add(Manifest.permission.RECORD_AUDIO)
                    }
                    if (needsCamera &&
                        ContextCompat.checkSelfPermission(
                            this@MainActivity,
                            Manifest.permission.CAMERA,
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        add(Manifest.permission.CAMERA)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        ContextCompat.checkSelfPermission(
                            this@MainActivity,
                            Manifest.permission.BLUETOOTH_CONNECT,
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        add(Manifest.permission.BLUETOOTH_CONNECT)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(
                            this@MainActivity,
                            Manifest.permission.POST_NOTIFICATIONS,
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        add(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
                if (needed.isEmpty()) {
                    action()
                } else {
                    pendingNeedsMic = needsMic
                    pendingAction = action
                    permissionLauncher.launch(needed.toTypedArray())
                }
            }

            LaunchedEffect(
                settings.keepScreenOn,
                telemetry.isRunning,
                voipState.localRole,
                mapCamConfig.dimScreenWhenDedicated,
                mapCamConfig.lockLandscape,
                calibratingMapCam,
            ) {
                val isDedicatedMapCam = voipState.localRole == PeerRole.MAP_CAM
                if (isDedicatedMapCam || (settings.keepScreenOn && telemetry.isRunning)) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                val lp = window.attributes
                val desiredBrightness = if (isDedicatedMapCam && mapCamConfig.dimScreenWhenDedicated && !calibratingMapCam) {
                    0.08f
                } else {
                    WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                }
                if (lp.screenBrightness != desiredBrightness) {
                    lp.screenBrightness = desiredBrightness
                    window.attributes = lp
                }
                requestedOrientation = if (isDedicatedMapCam && mapCamConfig.lockLandscape) {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                }
            }

            TableTalkTheme(darkTheme = settings.darkThemeMode) {
                TableToneApp(
                    settings = settings,
                    telemetry = telemetry,
                    sharedTable = sharedTable,
                    loopbackHistory = loopbackHistory,
                    onToggleEngine = {
                        if (telemetry.isRunning) {
                            vm.stopAmplifier()
                        } else {
                            val needsMic = settings.captureSource == CaptureSource.PHONE_MIC
                            runWithPermissions(needsMic = needsMic) { vm.startAmplifier() }
                        }
                    },
                    onUpdateSettings = { updated ->
                        val switchingToMic = updated.captureSource == CaptureSource.PHONE_MIC &&
                            settings.captureSource != CaptureSource.PHONE_MIC
                        if (switchingToMic) {
                            runWithPermissions(needsMic = true) { vm.updateSettings(updated) }
                        } else {
                            vm.updateSettings(updated)
                        }
                    },
                    onSelectVocalProfile = vm::selectVocalProfile,
                    onChangeBandGain = vm::changeEqBandGain,
                    onChangeRightBandGain = vm::changeRightEqBandGain,
                    onPlayTestChime = vm::playTestChime,
                    onMeasureLoopback = {
                        runWithPermissions(needsMic = true) { vm.measureLoopback() }
                    },
                    onCalibrateAnc = {
                        runWithPermissions(needsMic = true) { vm.calibrateAnc() }
                    },
                    onApplyPixel8aPreset = vm::applyPixel8aUltraLowPreset,
                    onApplyAlexaTab8Preset = vm::applyAlexaTab8Preset,
                    onSwitchToBtScoLowLag = vm::switchToBtScoLowLag,
                    onApplyMinLagPreset = vm::applyMinLagPreset,
                    onApplyBalancedPreset = vm::applyBalancedPreset,
                    onToggleKaraokeMode = {
                        val switchingOn = settings.processingMode != com.tabletalk.app.model.ProcessingMode.KARAOKE
                        val needsMic = switchingOn && settings.captureSource != CaptureSource.REMOTE_TABLE
                        if (needsMic) {
                            runWithPermissions(needsMic = true) { vm.toggleKaraokeMode() }
                        } else {
                            vm.toggleKaraokeMode()
                        }
                    },
                    onApplyLoopbackRun = vm::applyLoopbackRun,
                    onClearLoopbackHistory = vm::clearLoopbackHistory,
                    onSetMediaVolumePercent = vm::setMediaVolumePercent,
                    onRaiseMediaVolumeTo65 = vm::raiseMediaVolumeTo65,
                    onHostTable = {
                        runWithPermissions(needsMic = true) { vm.hostSharedTable() }
                    },
                    onJoinTable = { code ->
                        runWithPermissions(needsMic = true) { vm.joinSharedTable(code) }
                    },
                    onLeaveTable = vm::leaveSharedTable,
                    onToggleListenerMute = vm::toggleListenerMute,
                    voipState = voipState,
                    onJoinVoiceCall = {
                        runWithPermissions(needsMic = true) { vm.joinVoiceCall() }
                    },
                    onLeaveVoiceCall = vm::leaveVoiceCall,
                    onToggleLocalMicMute = vm::toggleLocalMicMute,
                    pushToTalkPressed = pushToTalkPressed,
                    onSetPushToTalkEnabled = vm::setPushToTalkEnabled,
                    onSetPushToTalkPressed = vm::setPushToTalkPressed,
                    sessionBanner = sessionBanner,
                    onDismissSessionBanner = vm::dismissSessionBanner,
                    onToggleAudioOnlySaver = vm::setAudioOnlySaver,
                    onSetPeerVolume = vm::setPeerVolume,
                    onTogglePeerLocalMute = vm::togglePeerLocalMute,
                    onToggleMapCamRole = {
                        if (voipState.localRole == PeerRole.MAP_CAM) {
                            vm.toggleMapCamRole()
                        } else {
                            runWithPermissions(needsMic = false, needsCamera = true) { vm.toggleMapCamRole() }
                        }
                    },
                    onJoinAsDedicatedMapCam = { code ->
                        runWithPermissions(needsMic = false, needsCamera = true) {
                            vm.joinAsDedicatedMapCam(code)
                        }
                    },
                    videoFrames = videoFrames,
                    onToggleLocalCamera = {
                        val turningOn = !voipState.localCameraEnabled
                        if (turningOn) {
                            runWithPermissions(needsMic = false, needsCamera = true) { vm.toggleLocalCamera() }
                        } else {
                            vm.toggleLocalCamera()
                        }
                    },
                    availableCameras = availableCameras,
                    localMapCamActive = localMapCamActive,
                    mapCamError = mapCamError,
                    onRefreshMapCameras = vm::refreshMapCamDevices,
                    mapCamConfig = mapCamConfig,
                    mapCamPresets = mapCamPresets,
                    calibratingMapCam = calibratingMapCam,
                    onSetCalibratingMapCam = { open ->
                        if (open) {
                            runWithPermissions(needsMic = false, needsCamera = true) { vm.setCalibratingMapCam(true) }
                        } else {
                            vm.setCalibratingMapCam(false)
                        }
                    },
                    onToggleMapCamSharing = {
                        if (localMapCamActive || voipState.mapCamStreaming) {
                            vm.toggleMapCamSharing()
                        } else {
                            runWithPermissions(needsMic = false, needsCamera = true) { vm.toggleMapCamSharing() }
                        }
                    },
                    onUpdateMapCamConfig = vm::updateMapCamConfig,
                    onSaveMapCamPreset = vm::saveMapCamPreset,
                    onSelectMapCamera = vm::selectMapCamera,
                    mapCanvasState = mapCanvasState,
                    showQuickMapSetup = showQuickMapSetup,
                    onSetShowQuickMapSetup = vm::setShowQuickMapSetup,
                    onApplyQuickMap = vm::applyQuickMap,
                    onSelectMapBackgroundMode = { mode ->
                        if (mode.name == "CAMERA_FEED" && !localMapCamActive && !voipState.mapCamStreaming && !videoFrames.containsKey("map")) {
                            runWithPermissions(needsMic = false, needsCamera = true) { vm.setMapBackgroundMode(mode) }
                        } else {
                            vm.setMapBackgroundMode(mode)
                        }
                    },
                    onSelectMapCell = vm::selectMapCell,
                    mapCanvasActions = MapCanvasActions(
                        onSelectTool = vm::selectMapTool,
                        onSelectColor = vm::selectMapColor,
                        onCycleStrokeWidth = vm::cycleMapStrokeWidth,
                        onToggleSnapToGrid = vm::toggleMapSnapToGrid,
                        onCommitStroke = vm::commitMapStroke,
                        onEraseStroke = vm::eraseMapStroke,
                        onUndo = vm::undoMapInk,
                        onRedo = vm::redoMapInk,
                        onClearInk = vm::clearMapInk,
                        onExportPng = vm::exportMapSnapshotPng,
                        onToggleAllowPlayersToDraw = vm::setAllowPlayersToDraw,
                        onLocalPointerMove = vm::publishLocalPointer,
                        onEmitPing = vm::emitMapPing,
                        onPruneEphemeral = vm::pruneMapEphemeral,
                    ),
                    frameToImageBitmap = { snap ->
                        if (snap.width > 0 && snap.height > 0 && snap.argbPixels.size >= snap.width * snap.height) {
                            Bitmap.createBitmap(snap.argbPixels, snap.width, snap.height, Bitmap.Config.ARGB_8888)
                                .asImageBitmap()
                        } else {
                            null
                        }
                    },
                    sheetLibrary = sheetLibrary,
                    sheetScannerDraft = sheetScannerDraft,
                    sheetDraftPreviewFrame = sheetDraftPreviewFrame,
                    sheetScannerCameraOpen = sheetScannerCameraOpen,
                    sheetScannerProcessing = sheetScannerProcessing,
                    sheetScannerActions = SheetScannerActions(
                        onCreateCharacter = vm::createCharacter,
                        onRenameCharacter = vm::renameCharacter,
                        onDeleteCharacter = vm::deleteCharacter,
                        onSelectCharacter = vm::selectCharacter,
                        onSelectPage = vm::selectSheetPage,
                        onReorderPage = vm::reorderSheetPage,
                        onDeletePage = vm::deleteSheetPage,
                        onSetLiveCameraOpen = { open ->
                            if (open) {
                                runWithPermissions(needsMic = false, needsCamera = true) {
                                    vm.setSheetScannerCameraOpen(true)
                                }
                            } else {
                                vm.setSheetScannerCameraOpen(false)
                            }
                        },
                        onCaptureLiveCameraFrame = vm::captureSheetFromLiveCamera,
                        onRequestImportPhotoOrPdf = {
                            sheetDocumentLauncher.launch(arrayOf("image/*", "application/pdf"))
                        },
                        onUpdateDraft = vm::updateSheetDraft,
                        onCommitDraftPage = vm::commitSheetDraftPage,
                        onSkipDraftPage = vm::skipSheetDraftPage,
                        onCancelDraft = vm::cancelSheetDraft,
                    ),
                    loadSheetPageBitmap = { charId, page ->
                        val file = vm.sheetPageFile(charId, page)
                        if (file.exists()) {
                            runCatching { BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap() }.getOrNull()
                        } else {
                            null
                        }
                    },
                    activeSheetInkPage = activeSheetInkPage,
                    sheetToolbarState = sheetToolbarState,
                    sheetCanvasActions = SheetCanvasActions(
                        onSelectTool = vm::selectSheetTool,
                        onSelectPenColor = vm::selectSheetPenColor,
                        onSelectHighlighterColor = vm::selectSheetHighlighterColor,
                        onToggleStylusOnly = vm::toggleSheetStylusOnly,
                        onUpdateStampConfig = vm::updateSheetStampConfig,
                        onCommitStroke = vm::commitSheetInkStroke,
                        onBeginEraseSession = vm::beginSheetEraseSession,
                        onEraseAt = vm::eraseSheetInkAt,
                        onEndEraseSession = vm::endSheetEraseSession,
                        onPlaceStamp = vm::placeSheetStamp,
                        onUndo = vm::undoSheetInk,
                        onRedo = vm::redoSheetInk,
                        onClearInk = vm::clearSheetInk,
                    ),
                    notesState = notesState,
                    notesActions = NotesWorkspaceActions(
                        onSelectNote = vm::selectNoteTab,
                        onCreateNote = vm::createNoteTab,
                        onRenameNote = vm::renameNoteTab,
                        onDeleteNote = vm::deleteNoteTab,
                        onUpdateBody = vm::updateNoteBody,
                        onUpdateSearch = vm::updateNotesSearch,
                        onSetSketchMode = vm::setNoteSketchMode,
                        onSelectSketchTool = vm::selectNoteSketchTool,
                        onSelectSketchPenColor = vm::selectNoteSketchPenColor,
                        onSelectSketchHighlighterColor = vm::selectNoteSketchHighlighterColor,
                        onCommitSketchStroke = vm::commitNoteSketchStroke,
                        onBeginSketchErase = vm::beginNoteSketchErase,
                        onEraseSketchAt = vm::eraseNoteSketchAt,
                        onEndSketchErase = vm::endNoteSketchErase,
                        onUndoSketch = vm::undoNoteSketch,
                        onRedoSketch = vm::redoNoteSketch,
                        onClearSketch = vm::clearNoteSketch,
                    ),
                    floatingMiniSheet = floatingMiniSheet,
                    pinnedSheetInkPage = pinnedSheetInkPage,
                    floatingMiniSheetActions = FloatingMiniSheetActions(
                        onToggleCollapse = vm::toggleFloatingMiniSheetCollapsed,
                        onToggleQuickEdit = vm::toggleFloatingMiniSheetQuickEdit,
                        onUpdateState = vm::updateFloatingMiniSheet,
                        onExpandFullScreen = vm::expandFloatingMiniSheetFullScreen,
                        onUnpin = vm::unpinFloatingMiniSheet,
                        onCommitStroke = vm::commitPinnedSheetInkStroke,
                        onBeginEraseSession = vm::beginPinnedEraseSession,
                        onEraseAt = vm::erasePinnedSheetInkAt,
                        onEndEraseSession = vm::endPinnedEraseSession,
                        onPlaceStamp = vm::placePinnedSheetStamp,
                        onUndo = vm::undoPinnedSheetInk,
                        onRedo = vm::redoPinnedSheetInk,
                        onSelectTool = vm::selectSheetTool,
                        onSelectPenColor = vm::selectSheetPenColor,
                        onUpdateStampConfig = vm::updateSheetStampConfig,
                    ),
                    onPinMiniSheet = vm::pinActivePageToMiniSheet,
                    restoredZoomCrop = restoredZoomCrop,
                    restoredZoomCropSeq = restoredZoomCropSeq,
                    selectedWorkspace = activeWorkspace,
                    onSelectWorkspace = vm::selectWorkspace,
                    onToggleFloatingMiniSheet = {
                        if (vm.toggleFloatingMiniSheetShortcut()) {
                            vm.selectWorkspace(TableWorkspace.SHEET_AND_NOTES)
                        }
                    },
                    appVersionName = BuildConfig.VERSION_NAME,
                    appVersionCode = BuildConfig.VERSION_CODE,
                    platformCapabilities = PlatformCapabilities.ANDROID,
                    onShareInvite = { roomCode, inviteUrl ->
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(
                                Intent.EXTRA_TEXT,
                                "Join my TableTalk room ($roomCode): $inviteUrl",
                            )
                        }
                        startActivity(Intent.createChooser(shareIntent, "Share Table Invite"))
                    },
                    onOpenBluetoothSettings = {
                        runCatching {
                            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                        }.onFailure {
                            Toast.makeText(this@MainActivity, "Unable to open Bluetooth settings", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onOpenBluetoothDevSettings = {
                        runCatching {
                            startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                        }.onFailure {
                            Toast.makeText(
                                this@MainActivity,
                                "Enable Developer Options in Android Settings to view BT codecs.",
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                    },
                )
            }
        }
    }
}
