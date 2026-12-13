package com.tabletalk.desktop

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.tabletalk.app.model.PlatformCapabilities
import com.tabletalk.app.model.ProcessingMode
import com.tabletalk.app.model.TableWorkspace
import com.tabletalk.app.model.WorkspaceShortcutEngine
import com.tabletalk.app.ui.TableToneApp
import com.tabletalk.app.ui.components.FloatingMiniSheetActions
import com.tabletalk.app.ui.components.MapCanvasActions
import com.tabletalk.app.ui.components.NotesWorkspaceActions
import com.tabletalk.app.ui.components.SheetCanvasActions
import com.tabletalk.app.ui.screens.SheetScannerActions
import com.tabletalk.app.ui.theme.TableTalkTheme
import com.tabletalk.desktop.audio.DesktopNativeBridge
import com.tabletalk.desktop.ui.DesktopCallAudioSwitcher
import com.tabletalk.desktop.ui.DesktopHardwareCard
import com.tabletalk.desktop.ui.DesktopViewModel
import java.awt.FileDialog
import java.awt.Frame
import java.awt.SystemTray
import java.awt.image.BufferedImage
import java.io.File
import java.io.FilenameFilter
import java.io.PrintWriter
import java.io.StringWriter
import java.time.Instant
import javax.imageio.ImageIO
import javax.swing.JOptionPane

private object TableTalkTrayIcon : Painter() {
    override val intrinsicSize: Size = Size(64f, 64f)
    override fun DrawScope.onDraw() {
        drawCircle(color = Color(0xFF2563EB))
        drawCircle(color = Color.White, radius = size.minDimension * 0.24f)
    }
}

private fun startupLogFile(): File {
    val base = System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }
        ?: System.getProperty("user.home")
    return File(File(base, "TableTalk"), "startup.log")
}

private fun writeStartupLog(message: String, error: Throwable? = null) {
    runCatching {
        val logFile = startupLogFile()
        logFile.parentFile?.mkdirs()
        val sb = StringBuilder()
            .append('[')
            .append(Instant.now())
            .append("] ")
            .append(message)
            .append('\n')
        if (error != null) {
            val sw = StringWriter()
            error.printStackTrace(PrintWriter(sw))
            sb.append(sw.toString())
            if (!sb.endsWith('\n')) sb.append('\n')
        }
        logFile.appendText(sb.toString())
    }
}

private fun showFatalErrorDialog(title: String, error: Throwable) {
    writeStartupLog(title, error)
    runCatching {
        val logPath = startupLogFile().absolutePath
        val detail = "${error::class.java.simpleName}: ${error.message ?: "Unknown error"}\n\nLog saved to:\n$logPath"
        JOptionPane.showMessageDialog(null, detail, title, JOptionPane.ERROR_MESSAGE)
    }
}

fun main() {
    Thread.setDefaultUncaughtExceptionHandler { t, e ->
        writeStartupLog("Uncaught exception on ${t.name}", e)
    }
    writeStartupLog(
        "Launching TableTalk Desktop: os=${System.getProperty("os.name")} " +
            "arch=${System.getProperty("os.arch")} java=${System.getProperty("java.version")} " +
            "nativeBridge=${DesktopNativeBridge.isAvailable}",
    )

    try {
        application {
            val vm = remember { DesktopViewModel() }
            DisposableEffect(Unit) {
                onDispose { vm.dispose() }
            }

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
            val loopbackHistory by vm.loopbackHistory.collectAsState()
            val desktopConfig by vm.desktopConfig.collectAsState()
            val endpoints by vm.endpoints.collectAsState()
            val activeWorkspace by vm.activeWorkspace.collectAsState()
            val pushToTalkPressed by vm.pushToTalkPressed.collectAsState()
            val sessionBanner by vm.sessionBanner.collectAsState()

            var windowVisible by remember { mutableStateOf(true) }
            var spaceHoldToPoint by remember { mutableStateOf(false) }
            val traySupported = remember { runCatching { SystemTray.isSupported() }.getOrDefault(false) }

            LaunchedEffect(settings.pushToTalkEnabled, voipState.inVoiceCall) {
                if (!settings.pushToTalkEnabled || !voipState.inVoiceCall) {
                    vm.setPushToTalkPressed(false)
                }
            }

            LaunchedEffect(activeWorkspace, showQuickMapSetup, calibratingMapCam, floatingMiniSheet.quickEditInk) {
                if (!WorkspaceShortcutEngine.shouldActivateSpaceHoldToPoint(
                        activeWorkspace = activeWorkspace,
                        quickMapSetupOpen = showQuickMapSetup,
                        calibratingMapCam = calibratingMapCam,
                        textInputFocused = false,
                        miniSheetQuickEdit = floatingMiniSheet.quickEditInk,
                    )
                ) {
                    spaceHoldToPoint = false
                }
            }

            if (traySupported) {
                Tray(
                    icon = TableTalkTrayIcon,
                    tooltip = if (telemetry.isRunning) "TableTalk · Listening" else "TableTalk · Standby",
                    onAction = { windowVisible = true },
                    menu = {
                        Item(if (telemetry.isRunning) "Stop Listening" else "Start Listening") {
                            vm.toggleEngine()
                        }
                        Item("Toggle Floating Mini-Sheet") {
                            windowVisible = true
                            if (vm.toggleFloatingMiniSheetShortcut()) {
                                vm.selectWorkspace(TableWorkspace.SHEET_AND_NOTES)
                            }
                        }
                        Item(if (settings.ancEnabled) "Disable Headphone ANC" else "Enable Headphone ANC") {
                            vm.toggleAncQuick()
                        }
                        Item(
                            if (settings.processingMode == ProcessingMode.KARAOKE) "Exit Karaoke Mode" else "Enter Karaoke Mode",
                        ) {
                            vm.toggleKaraokeMode()
                        }
                        Separator()
                        Item(if (windowVisible) "Hide Window to Tray" else "Show TableTalk Window") {
                            windowVisible = !windowVisible
                        }
                        Item("Quit TableTalk") {
                            vm.dispose()
                            exitApplication()
                        }
                    },
                )
            }

            if (windowVisible) {
                val windowState = rememberWindowState(width = 1180.dp, height = 760.dp)
                Window(
                    onCloseRequest = {
                        if (telemetry.isRunning && traySupported) {
                            windowVisible = false
                        } else {
                            vm.dispose()
                            exitApplication()
                        }
                    },
                    state = windowState,
                    title = "TableTalk v1.3.7 — Audio-First VoIP, Battlemap & Tabletop Voice Console",
                    icon = TableTalkTrayIcon,
                    onPreviewKeyEvent = { event ->
                        val primaryMod = event.isCtrlPressed || event.isMetaPressed
                        if (event.type == KeyEventType.KeyDown && primaryMod && event.isShiftPressed) {
                            when (event.key) {
                                Key.M -> {
                                    vm.toggleMuteOrEngine()
                                    true
                                }
                                Key.F -> {
                                    if (vm.toggleFloatingMiniSheetShortcut()) {
                                        vm.selectWorkspace(TableWorkspace.SHEET_AND_NOTES)
                                    }
                                    true
                                }
                                Key.A -> {
                                    vm.toggleAncQuick()
                                    true
                                }
                                Key.K -> {
                                    vm.toggleKaraokeMode()
                                    true
                                }
                                else -> false
                            }
                        } else if (event.type == KeyEventType.KeyDown && primaryMod && !event.isShiftPressed) {
                            when (event.key) {
                                Key.One -> {
                                    vm.selectWorkspace(TableWorkspace.AUDIO)
                                    true
                                }
                                Key.Two -> {
                                    vm.selectWorkspace(TableWorkspace.CALL_AND_MAP)
                                    true
                                }
                                Key.Three -> {
                                    vm.selectWorkspace(TableWorkspace.SHEET_AND_NOTES)
                                    true
                                }
                                Key.Four -> {
                                    vm.selectWorkspace(TableWorkspace.SETUP)
                                    true
                                }
                                else -> false
                            }
                        } else if (event.key == Key.Spacebar && !primaryMod && !event.isAltPressed) {
                            if (event.type == KeyEventType.KeyDown) {
                                val canActivate = WorkspaceShortcutEngine.shouldActivateSpaceHoldToPoint(
                                    activeWorkspace = activeWorkspace,
                                    quickMapSetupOpen = showQuickMapSetup,
                                    calibratingMapCam = calibratingMapCam,
                                    textInputFocused = false,
                                    miniSheetQuickEdit = floatingMiniSheet.quickEditInk,
                                )
                                if (canActivate) {
                                    spaceHoldToPoint = true
                                    true
                                } else {
                                    false
                                }
                            } else if (event.type == KeyEventType.KeyUp && spaceHoldToPoint) {
                                spaceHoldToPoint = false
                                true
                            } else {
                                false
                            }
                        } else if (event.key == Key.V && event.type == KeyEventType.KeyUp && pushToTalkPressed) {
                            vm.setPushToTalkPressed(false)
                            true
                        } else {
                            false
                        }
                    },
                    onKeyEvent = { event ->
                        val primaryMod = event.isCtrlPressed || event.isMetaPressed
                        if (event.key == Key.V &&
                            !primaryMod &&
                            !event.isAltPressed &&
                            !event.isShiftPressed &&
                            settings.pushToTalkEnabled &&
                            voipState.inVoiceCall &&
                            voipState.localRole != com.tabletalk.app.model.PeerRole.MAP_CAM
                        ) {
                            when (event.type) {
                                KeyEventType.KeyDown -> {
                                    vm.setPushToTalkPressed(true)
                                    true
                                }
                                KeyEventType.KeyUp -> {
                                    vm.setPushToTalkPressed(false)
                                    true
                                }
                                else -> false
                            }
                        } else {
                            false
                        }
                    },
                ) {
                    LaunchedEffect(Unit) {
                        window.toFront()
                        window.requestFocus()
                        writeStartupLog("Main window shown (${window.width}x${window.height})")
                    }

                    val platformCaps = remember { PlatformCapabilities.detectDesktopFromOsName() }
                    TableTalkTheme(darkTheme = settings.darkThemeMode) {
                        TableToneApp(
                            settings = settings,
                            telemetry = telemetry,
                            sharedTable = sharedTable,
                            loopbackHistory = loopbackHistory,
                            onToggleEngine = vm::toggleEngine,
                            onUpdateSettings = vm::updateSettings,
                            onSelectVocalProfile = vm::selectVocalProfile,
                            onChangeBandGain = vm::changeEqBandGain,
                            onChangeRightBandGain = vm::changeRightEqBandGain,
                            onPlayTestChime = vm::playTestChime,
                            onMeasureLoopback = vm::measureLoopback,
                            onCalibrateAnc = vm::calibrateAnc,
                            onApplyPixel8aPreset = vm::applyPixel8aPreset,
                            onApplyAlexaTab8Preset = vm::applyAlexaTab8Preset,
                            onSwitchToBtScoLowLag = vm::switchToBtScoLowLag,
                            onApplyMinLagPreset = vm::applyMinLagPreset,
                            onApplyBalancedPreset = vm::applyBalancedPreset,
                            onToggleKaraokeMode = vm::toggleKaraokeMode,
                            onApplyLoopbackRun = vm::applyLoopbackRun,
                            onClearLoopbackHistory = vm::clearLoopbackHistory,
                            onSetMediaVolumePercent = vm::setMediaVolumePercent,
                            onRaiseMediaVolumeTo65 = vm::raiseMediaVolumeTo65,
                            onHostTable = vm::hostSharedTable,
                            onJoinTable = vm::joinSharedTable,
                            onLeaveTable = vm::leaveSharedTable,
                            onToggleListenerMute = vm::toggleListenerMute,
                            voipState = voipState,
                            onJoinVoiceCall = vm::joinVoiceCall,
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
                            onToggleMapCamRole = vm::toggleMapCamRole,
                            onJoinAsDedicatedMapCam = vm::joinAsDedicatedMapCam,
                            videoFrames = videoFrames,
                            onToggleLocalCamera = vm::toggleLocalCamera,
                            availableCameras = availableCameras,
                            localMapCamActive = localMapCamActive,
                            mapCamError = mapCamError,
                            onRefreshMapCameras = vm::refreshMapCamDevices,
                            mapCamConfig = mapCamConfig,
                            mapCamPresets = mapCamPresets,
                            calibratingMapCam = calibratingMapCam,
                            onSetCalibratingMapCam = vm::setCalibratingMapCam,
                            onToggleMapCamSharing = vm::toggleMapCamSharing,
                            onUpdateMapCamConfig = vm::updateMapCamConfig,
                            onSaveMapCamPreset = vm::saveMapCamPreset,
                            onSelectMapCamera = vm::selectMapCamera,
                            mapCanvasState = mapCanvasState,
                            showQuickMapSetup = showQuickMapSetup,
                            onSetShowQuickMapSetup = vm::setShowQuickMapSetup,
                            onApplyQuickMap = vm::applyQuickMap,
                            onSelectMapBackgroundMode = vm::setMapBackgroundMode,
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
                                    BufferedImage(snap.width, snap.height, BufferedImage.TYPE_INT_ARGB).apply {
                                        setRGB(0, 0, snap.width, snap.height, snap.argbPixels, 0, snap.width)
                                    }.toComposeImageBitmap()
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
                                onSetLiveCameraOpen = vm::setSheetScannerCameraOpen,
                                onCaptureLiveCameraFrame = vm::captureSheetFromLiveCamera,
                                onRequestImportPhotoOrPdf = {
                                    val dialog = FileDialog(null as Frame?, "Import Character Sheet Photos or PDFs", FileDialog.LOAD).apply {
                                        isMultipleMode = true
                                        filenameFilter = FilenameFilter { _, name ->
                                            val lower = name.lowercase()
                                            lower.endsWith(".pdf") ||
                                                lower.endsWith(".png") ||
                                                lower.endsWith(".jpg") ||
                                                lower.endsWith(".jpeg") ||
                                                lower.endsWith(".bmp")
                                        }
                                        isVisible = true
                                    }
                                    val chosen = dialog.files?.toList().orEmpty()
                                    if (chosen.isNotEmpty()) {
                                        vm.importSheetFiles(chosen)
                                    }
                                },
                                onUpdateDraft = vm::updateSheetDraft,
                                onCommitDraftPage = vm::commitSheetDraftPage,
                                onSkipDraftPage = vm::skipSheetDraftPage,
                                onCancelDraft = vm::cancelSheetDraft,
                            ),
                            loadSheetPageBitmap = { charId, page ->
                                val file = vm.sheetPageFile(charId, page)
                                if (file.exists()) {
                                    runCatching { ImageIO.read(file)?.toComposeImageBitmap() }.getOrNull()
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
                            platformCapabilities = platformCaps,
                            appVersionName = "1.3.7",
                            appVersionCode = 21,
                            audioInspectorTitle = platformCaps.audioInspectorTitle,
                            audioInspectorSubtitle = platformCaps.audioInspectorSubtitle,
                            platformHardwareCard = {
                                DesktopHardwareCard(
                                    config = desktopConfig,
                                    endpoints = endpoints,
                                    onUpdateConfig = vm::updateDesktopConfig,
                                    onRefreshEndpoints = vm::refreshEndpoints,
                                    platformTarget = platformCaps.target,
                                )
                            },
                            callQuickAudioSwitcher = {
                                DesktopCallAudioSwitcher(
                                    config = desktopConfig,
                                    endpoints = endpoints,
                                    onUpdateConfig = vm::updateDesktopConfig,
                                    onRefreshEndpoints = vm::refreshEndpoints,
                                )
                            },
                            selectedWorkspace = activeWorkspace,
                            onSelectWorkspace = vm::selectWorkspace,
                            onToggleFloatingMiniSheet = {
                                if (vm.toggleFloatingMiniSheetShortcut()) {
                                    vm.selectWorkspace(TableWorkspace.SHEET_AND_NOTES)
                                }
                            },
                            spaceHoldToPoint = spaceHoldToPoint,
                            showDesktopShortcuts = true,
                        )
                    }
                }
            }
        }
    } catch (t: Throwable) {
        showFatalErrorDialog("TableTalk failed to start", t)
    }
}
