package com.tabletalk.desktop.ui

import com.tabletalk.app.data.CharacterSheetStore
import com.tabletalk.app.data.NotesStore
import com.tabletalk.app.model.AudioFidelityMode
import com.tabletalk.app.model.BufferProfile
import com.tabletalk.app.model.CaptureSource
import com.tabletalk.app.model.CharacterSheetDoc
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
import com.tabletalk.app.model.MapSnapshotRenderer
import com.tabletalk.app.model.MapTool
import com.tabletalk.app.model.NormalizedPoint
import com.tabletalk.app.model.NotesWorkspaceState
import com.tabletalk.app.model.PeerRole
import com.tabletalk.app.model.ProcessingMode
import com.tabletalk.app.model.PushToTalkEngine
import com.tabletalk.app.model.RoomPermissions
import com.tabletalk.app.model.SavedZoomCrop
import com.tabletalk.app.model.ScannerQueueItem
import com.tabletalk.app.model.SessionBannerEvent
import com.tabletalk.app.model.SessionEventDiffer
import com.tabletalk.app.model.SharedTableUiState
import com.tabletalk.app.model.SheetCanvasToolbarState
import com.tabletalk.app.model.SheetInkEngine
import com.tabletalk.app.model.SheetInkHistory
import com.tabletalk.app.model.SheetInkPage
import com.tabletalk.app.model.SheetInkStroke
import com.tabletalk.app.model.SheetInkTool
import com.tabletalk.app.model.SheetQuadDefaults
import com.tabletalk.app.model.SheetScannerDraft
import com.tabletalk.app.model.SheetTextStamp
import com.tabletalk.app.model.ShortcutMuteAction
import com.tabletalk.app.model.TableWorkspace
import com.tabletalk.app.model.VectorStroke
import com.tabletalk.app.model.VocalProfile
import com.tabletalk.app.model.VoipMeshUiState
import com.tabletalk.app.model.WorkspaceShortcutEngine
import com.tabletalk.app.network.MapSyncChannel
import com.tabletalk.app.network.VideoFrameSnapshot
import com.tabletalk.app.network.VoipMeshCoordinator
import com.tabletalk.app.vision.ArgbDocumentWarper
import com.tabletalk.app.vision.CameraDeviceOption
import com.tabletalk.app.vision.CameraDeviceRanker
import com.tabletalk.app.vision.DocumentEnhanceMode
import com.tabletalk.app.vision.MapCamCalibrationConfig
import com.tabletalk.app.vision.MapCamFrameResolver
import com.tabletalk.desktop.audio.AudioEndpointEntry
import com.tabletalk.desktop.audio.DesktopAudioConfig
import com.tabletalk.desktop.audio.DesktopAudioEngine
import com.tabletalk.desktop.data.DesktopPreferences
import com.tabletalk.desktop.data.DesktopSheetImporter
import com.tabletalk.desktop.network.DesktopWebRtcEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Desktop UI ViewModel managing [DesktopAudioEngine], [DesktopPreferences], ANC/loopback sweeps,
 * keyboard shortcuts, and Shared Table WebSocket state.
 */
class DesktopViewModel(
    private val prefs: DesktopPreferences = DesktopPreferences(),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _settings = MutableStateFlow(prefs.loadSettings())
    val settings: StateFlow<DspSettings> = _settings.asStateFlow()

    private val _desktopConfig = MutableStateFlow(prefs.loadDesktopConfig())
    val desktopConfig: StateFlow<DesktopAudioConfig> = _desktopConfig.asStateFlow()

    val engine = DesktopAudioEngine(
        initialSettings = _settings.value,
        initialConfig = _desktopConfig.value,
    )

    private val desktopWebRtcEngine = DesktopWebRtcEngine(
        popNearEndTx = engine::popVoipNearEndTx,
        pushFarEndRx = engine::pushVoipFarEndBlock,
    )

    val voipCoordinator = VoipMeshCoordinator(
        signaling = engine.sharedTableClient,
        engineFactory = desktopWebRtcEngine,
    )

    val mapSyncChannel = MapSyncChannel()
    val mapCanvasState: StateFlow<MapCanvasState> = mapSyncChannel.state

    val characterSheetStore = CharacterSheetStore(CharacterSheetStore.defaultDesktopRootDir())
    private val _sheetLibrary = MutableStateFlow(characterSheetStore.loadLibrary())
    val sheetLibrary: StateFlow<CharacterSheetLibrary> = _sheetLibrary.asStateFlow()

    private val _sheetScannerDraft = MutableStateFlow<SheetScannerDraft?>(null)
    val sheetScannerDraft: StateFlow<SheetScannerDraft?> = _sheetScannerDraft.asStateFlow()

    private val _sheetDraftPreviewFrame = MutableStateFlow<VideoFrameSnapshot?>(null)
    val sheetDraftPreviewFrame: StateFlow<VideoFrameSnapshot?> = _sheetDraftPreviewFrame.asStateFlow()

    private val _sheetScannerCameraOpen = MutableStateFlow(false)
    val sheetScannerCameraOpen: StateFlow<Boolean> = _sheetScannerCameraOpen.asStateFlow()

    private val _sheetScannerProcessing = MutableStateFlow(false)
    val sheetScannerProcessing: StateFlow<Boolean> = _sheetScannerProcessing.asStateFlow()

    private val sheetInkHistory = SheetInkHistory()
    private val _activeSheetInkPage = MutableStateFlow(
        run {
            val ch = _sheetLibrary.value.activeCharacter
            val pg = _sheetLibrary.value.activePage
            if (ch != null && pg != null) characterSheetStore.loadInkPage(ch.id, pg) else SheetInkPage("")
        },
    )
    val activeSheetInkPage: StateFlow<SheetInkPage> = _activeSheetInkPage.asStateFlow()

    private val _sheetToolbarState = MutableStateFlow(SheetCanvasToolbarState())
    val sheetToolbarState: StateFlow<SheetCanvasToolbarState> = _sheetToolbarState.asStateFlow()

    private var sheetPreviewJob: Job? = null
    private var sheetEraseSnapshot: SheetInkPage? = null
    private var sheetEraseMutated: Boolean = false

    val notesStore = NotesStore(NotesStore.defaultDesktopRootDir())
    private val noteSketchHistory = SheetInkHistory()
    private val _notesState = MutableStateFlow(notesStore.loadWorkspace())
    val notesState: StateFlow<NotesWorkspaceState> = _notesState.asStateFlow()
    private var noteEraseSnapshot: SheetInkPage? = null
    private var noteEraseMutated: Boolean = false

    private val _floatingMiniSheet = MutableStateFlow(FloatingMiniSheetState())
    val floatingMiniSheet: StateFlow<FloatingMiniSheetState> = _floatingMiniSheet.asStateFlow()

    private val _pinnedSheetInkPage = MutableStateFlow(SheetInkPage(""))
    val pinnedSheetInkPage: StateFlow<SheetInkPage> = _pinnedSheetInkPage.asStateFlow()

    private val _restoredZoomCrop = MutableStateFlow<SavedZoomCrop?>(null)
    val restoredZoomCrop: StateFlow<SavedZoomCrop?> = _restoredZoomCrop.asStateFlow()

    private val _restoredZoomCropSeq = MutableStateFlow(0)
    val restoredZoomCropSeq: StateFlow<Int> = _restoredZoomCropSeq.asStateFlow()

    private var pinnedEraseSnapshot: SheetInkPage? = null
    private var pinnedEraseMutated: Boolean = false

    val voipState: StateFlow<VoipMeshUiState> = voipCoordinator.state
    val videoFrames: StateFlow<Map<String, VideoFrameSnapshot>> = desktopWebRtcEngine.videoFrames

    private val _availableCameras = MutableStateFlow<List<CameraDeviceOption>>(emptyList())
    val availableCameras: StateFlow<List<CameraDeviceOption>> = _availableCameras.asStateFlow()

    val localMapCamActive: StateFlow<Boolean> = desktopWebRtcEngine.mapCameraRunning
    val mapCamError: StateFlow<String?> = desktopWebRtcEngine.cameraError

    private val _mapCamPresets = MutableStateFlow(prefs.loadMapCamPresets())
    val mapCamPresets: StateFlow<Map<String, MapCamCalibrationConfig>> = _mapCamPresets.asStateFlow()

    private val _mapCamConfig = MutableStateFlow(
        _mapCamPresets.value.values.firstOrNull() ?: MapCamCalibrationConfig(),
    )
    val mapCamConfig: StateFlow<MapCamCalibrationConfig> = _mapCamConfig.asStateFlow()

    private val _calibratingMapCam = MutableStateFlow(false)
    val calibratingMapCam: StateFlow<Boolean> = _calibratingMapCam.asStateFlow()

    private val _activeWorkspace = MutableStateFlow(prefs.loadLastWorkspace())
    val activeWorkspace: StateFlow<TableWorkspace> = _activeWorkspace.asStateFlow()

    private val _pushToTalkPressed = MutableStateFlow(false)
    val pushToTalkPressed: StateFlow<Boolean> = _pushToTalkPressed.asStateFlow()

    private val sessionEventDiffer = SessionEventDiffer()
    private val _sessionBanner = MutableStateFlow<SessionBannerEvent?>(null)
    val sessionBanner: StateFlow<SessionBannerEvent?> = _sessionBanner.asStateFlow()
    private var bannerDismissJob: Job? = null
    private var pendingAutoJoinVoice: Boolean = false

    private val _showQuickMapSetup = MutableStateFlow(false)
    val showQuickMapSetup: StateFlow<Boolean> = _showQuickMapSetup.asStateFlow()

    private val _loopbackHistory = MutableStateFlow<List<LoopbackResult>>(emptyList())
    val loopbackHistory: StateFlow<List<LoopbackResult>> = _loopbackHistory.asStateFlow()

    private val _calibratingAnc = MutableStateFlow(false)
    private val _measuringLoopback = MutableStateFlow(false)
    private val _lastAncConf = MutableStateFlow<Float?>(null)
    private val _mediaVolPercent = MutableStateFlow(75)

    val telemetry = combine(
        engine.telemetry,
        _calibratingAnc,
        _measuringLoopback,
        _lastAncConf,
        _mediaVolPercent,
    ) { t, cal, lb, conf, vol ->
        t.copy(
            ancCalibrationRunning = cal,
            loopbackRunning = lb,
            lastAncConfidence = conf ?: t.lastAncConfidence,
            mediaVolumePercent = vol,
        )
    }.stateIn(scope, SharingStarted.Eagerly, engine.telemetry.value)

    val sharedTable = engine.sharedTableClient.uiState
    val endpoints: StateFlow<List<AudioEndpointEntry>> = engine.endpoints

    private var lastNonKaraokeMode: ProcessingMode =
        if (_settings.value.processingMode == ProcessingMode.KARAOKE) ProcessingMode.LOW_LATENCY
        else _settings.value.processingMode
    private var lastObservedRemoteMapCamPeerId: String? = null

    init {
        engine.sharedTableClient.voipSignalingListener = voipCoordinator
        voipCoordinator.dataChannelListener = mapSyncChannel
        mapSyncChannel.transport = voipCoordinator
        desktopWebRtcEngine.onPeerAudioLevel = voipCoordinator::updatePeerAudioLevel
        desktopWebRtcEngine.onNetworkQualitySample = { sample ->
            val dec = voipCoordinator.reportNetworkQuality(sample)
            if (!dec.videoActive || voipState.value.audioOnlySaver || !voipState.value.localCameraEnabled) {
                desktopWebRtcEngine.setLocalCameraRunning(false)
            }
        }
        scope.launch {
            sharedTable.collect { tableState ->
                val voip = voipState.value
                mapSyncChannel.updateRoomContext(
                    inRoom = tableState.room != null,
                    localPeerId = tableState.myClientId,
                    displayName = _settings.value.userName,
                    localRole = voip.localRole,
                    hostPeerId = tableState.room?.hostId,
                    allowPlayersToDraw = voip.permissions.allowPlayersToDraw,
                )
                voipCoordinator.setMapSyncActive(tableState.room != null)
                syncSharedMapCamState(tableState, voip)
                val events = sessionEventDiffer.diff(tableState.room, tableState.myClientId)
                events.lastOrNull()?.let(::showSessionBanner)
                if (pendingAutoJoinVoice && tableState.room != null) {
                    pendingAutoJoinVoice = false
                    if (voip.localRole != PeerRole.MAP_CAM) {
                        val initialMuted = PushToTalkEngine.resolveInitialCallMute(
                            joinMutedByDefault = _settings.value.joinMutedByDefault,
                            pushToTalkEnabled = _settings.value.pushToTalkEnabled,
                            localRole = voip.localRole,
                        )
                        joinVoiceCall(startMuted = initialMuted)
                    }
                }
            }
        }
        scope.launch(Dispatchers.IO) {
            refreshMapCamDevices()
        }
        scope.launch {
            voipState.collect { voip ->
                val tableState = sharedTable.value
                mapSyncChannel.updateRoomContext(
                    inRoom = tableState.room != null,
                    localPeerId = tableState.myClientId,
                    displayName = _settings.value.userName,
                    localRole = voip.localRole,
                    hostPeerId = tableState.room?.hostId,
                    allowPlayersToDraw = voip.permissions.allowPlayersToDraw,
                )
                syncSharedMapCamState(tableState, voip)
            }
        }
    }

    private fun syncSharedMapCamState(tableState: SharedTableUiState, voip: VoipMeshUiState) {
        val room = tableState.room
        val myId = tableState.myClientId
        val remoteBroadcaster = room?.mapCamPeerId?.takeIf { it.isNotBlank() && it != myId }
        if (remoteBroadcaster != null) {
            if (localMapCamActive.value && voip.localRole != PeerRole.MAP_CAM) {
                _calibratingMapCam.value = false
                desktopWebRtcEngine.setMapCameraRunning(false)
            }
            if (remoteBroadcaster != lastObservedRemoteMapCamPeerId || !mapSyncChannel.state.value.quickMapInitialized) {
                mapSyncChannel.showSharedCameraFeedLocally()
            }
            lastObservedRemoteMapCamPeerId = remoteBroadcaster
        } else {
            lastObservedRemoteMapCamPeerId = null
            if (room != null &&
                tableState.isHost &&
                room.mapCamPeerId == null &&
                localMapCamActive.value &&
                voip.localRole != PeerRole.MAP_CAM &&
                !voip.mapCamStreaming
            ) {
                voipCoordinator.setMapCamSharing(true, _mapCamConfig.value.targetFps)
            }
            if ((voip.localRole == PeerRole.MAP_CAM || voip.mapCamStreaming) &&
                !mapSyncChannel.state.value.quickMapInitialized
            ) {
                mapSyncChannel.showSharedCameraFeedLocally()
            }
        }
    }

    fun selectWorkspace(workspace: TableWorkspace) {
        if (_activeWorkspace.value != workspace) {
            _activeWorkspace.value = workspace
            prefs.saveLastWorkspace(workspace)
        }
    }

    fun dismissSessionBanner() {
        bannerDismissJob?.cancel()
        bannerDismissJob = null
        _sessionBanner.value = null
    }

    private fun showSessionBanner(event: SessionBannerEvent) {
        _sessionBanner.value = event
        bannerDismissJob?.cancel()
        bannerDismissJob = scope.launch {
            delay(3200L)
            if (_sessionBanner.value?.id == event.id) {
                _sessionBanner.value = null
            }
        }
    }

    fun startAmplifier() {
        engine.start(_settings.value, _desktopConfig.value)
    }

    fun stopAmplifier() {
        engine.stop()
    }

    fun toggleEngine() {
        if (telemetry.value.isRunning) stopAmplifier() else startAmplifier()
    }

    fun toggleMuteOrEngine() {
        val table = sharedTable.value
        val voip = voipState.value
        val action = WorkspaceShortcutEngine.resolveMuteAction(
            inVoiceCall = voip.inVoiceCall,
            localRole = voip.localRole,
            isRemoteListener = table.room != null && !table.isHost,
            isEngineRunning = telemetry.value.isRunning,
        )
        when (action) {
            ShortcutMuteAction.TOGGLE_VOIP_MIC_MUTE -> toggleLocalMicMute()
            ShortcutMuteAction.TOGGLE_LISTENER_MUTE -> toggleListenerMute()
            ShortcutMuteAction.TOGGLE_AMPLIFIER_ENGINE -> toggleEngine()
            ShortcutMuteAction.NO_OP -> Unit
        }
    }

    fun toggleFloatingMiniSheetShortcut(): Boolean {
        val lib = _sheetLibrary.value
        val ch = lib.activeCharacter
        val pg = lib.activePage
        val res = WorkspaceShortcutEngine.toggleFloatingSheetShortcut(
            current = _floatingMiniSheet.value,
            activeCharacterId = ch?.id,
            activePageId = pg?.id,
            activePageTitle = if (ch != null && pg != null) "${ch.characterName} · ${pg.title}" else null,
        )
        val newlyPinned = !_floatingMiniSheet.value.isPinned && res.nextState.isPinned
        _floatingMiniSheet.value = res.nextState
        if (newlyPinned && ch != null && pg != null) {
            _pinnedSheetInkPage.value = if (_activeSheetInkPage.value.pageId == pg.id) {
                _activeSheetInkPage.value
            } else {
                characterSheetStore.loadInkPage(ch.id, pg)
            }
        }
        return res.shouldOpenSheetWorkspace
    }

    fun toggleAncQuick() {
        updateSettings(_settings.value.copy(ancEnabled = !_settings.value.ancEnabled))
    }

    fun updateSettings(updated: DspSettings) {
        if (updated.processingMode != ProcessingMode.KARAOKE) {
            lastNonKaraokeMode = updated.processingMode
        }
        _settings.value = updated
        prefs.saveSettings(updated)
        engine.updateSettings(updated)
        if (sharedTable.value.isHost) {
            engine.sharedTableClient.updateHostSettings(updated, telemetry.value.isRunning)
        }
    }

    fun updateDesktopConfig(updated: DesktopAudioConfig) {
        _desktopConfig.value = updated
        prefs.saveDesktopConfig(updated)
        engine.updateDesktopConfig(updated)
    }

    fun refreshEndpoints() = engine.refreshEndpoints()

    fun selectVocalProfile(profile: VocalProfile) {
        updateSettings(
            _settings.value.copy(
                vocalProfile = profile,
                eqGains = profile.gainsDb,
            ),
        )
    }

    fun changeEqBandGain(bandIndex: Int, gainDb: Float) {
        val next = _settings.value.eqGains.toMutableList()
        if (bandIndex in next.indices) {
            next[bandIndex] = gainDb.coerceIn(-12f, 12f)
            updateSettings(_settings.value.copy(vocalProfile = VocalProfile.CUSTOM, eqGains = next))
        }
    }

    fun changeRightEqBandGain(bandIndex: Int, gainDb: Float) {
        val next = _settings.value.rightEqGains.toMutableList()
        if (bandIndex in next.indices) {
            next[bandIndex] = gainDb.coerceIn(-12f, 12f)
            updateSettings(_settings.value.copy(rightEqGains = next))
        }
    }

    fun playTestChime() = engine.playTestChime()

    fun toggleKaraokeMode() {
        val cur = _settings.value
        val next = if (cur.processingMode == ProcessingMode.KARAOKE) {
            cur.copy(processingMode = lastNonKaraokeMode)
        } else {
            cur.copy(processingMode = ProcessingMode.KARAOKE)
        }
        updateSettings(next)
    }

    fun applyPixel8aPreset() {
        updateSettings(
            _settings.value.copy(
                processingMode = ProcessingMode.LOW_LATENCY,
                fidelityMode = AudioFidelityMode.SPEECH_FAST,
                bufferProfile = BufferProfile.ULTRA_1X,
                noiseReductionPercent = 65,
            ),
        )
    }

    fun applyAlexaTab8Preset() {
        updateSettings(
            _settings.value.copy(
                processingMode = ProcessingMode.LOW_LATENCY,
                fidelityMode = AudioFidelityMode.HIFI_STEREO,
                bufferProfile = BufferProfile.FAST_2X,
                noiseReductionPercent = 70,
            ),
        )
    }

    fun switchToBtScoLowLag() {
        updateSettings(_settings.value.copy(bufferProfile = BufferProfile.FAST_2X))
    }

    fun applyMinLagPreset() {
        updateSettings(
            _settings.value.copy(
                processingMode = ProcessingMode.LOW_LATENCY,
                bufferProfile = BufferProfile.ULTRA_1X,
                noiseReductionPercent = 55,
            ),
        )
    }

    fun applyBalancedPreset() {
        updateSettings(
            _settings.value.copy(
                processingMode = ProcessingMode.DEEP_DENOISE,
                bufferProfile = BufferProfile.FAST_2X,
                noiseReductionPercent = 75,
            ),
        )
    }

    fun calibrateAnc() {
        if (_calibratingAnc.value) return
        val wasRunning = telemetry.value.isRunning
        scope.launch {
            _calibratingAnc.value = true
            try {
                if (wasRunning) engine.stop()
                val res = engine.calibrateAncOnce(_settings.value)
                _lastAncConf.value = res.confidence
                updateSettings(
                    _settings.value.copy(
                        ancEnabled = true,
                        ancDelayMs = res.measuredDelayMs.coerceIn(0f, 25f),
                        ancCalibrated = res.confidence > 0.12f,
                        ancSecondaryIr = res.secondaryIr,
                    ),
                )
            } finally {
                _calibratingAnc.value = false
                if (wasRunning) engine.start(_settings.value, _desktopConfig.value)
            }
        }
    }

    fun measureLoopback() {
        if (_measuringLoopback.value) return
        val wasRunning = telemetry.value.isRunning
        scope.launch {
            _measuringLoopback.value = true
            try {
                if (wasRunning) engine.stop()
                val res = engine.measureLoopbackOnce(_settings.value)
                _loopbackHistory.value = (listOf(res) + _loopbackHistory.value).take(8)
            } finally {
                _measuringLoopback.value = false
                if (wasRunning) engine.start(_settings.value, _desktopConfig.value)
            }
        }
    }

    fun applyLoopbackRun(run: LoopbackResult) {
        updateSettings(
            _settings.value.copy(
                bufferProfile = run.bufferProfile,
                ancDelayMs = run.measuredMs.coerceIn(0f, 25f),
            ),
        )
    }

    fun clearLoopbackHistory() {
        _loopbackHistory.value = emptyList()
    }

    fun setMediaVolumePercent(percent: Int) {
        _mediaVolPercent.value = percent.coerceIn(0, 100)
    }

    fun raiseMediaVolumeTo65() {
        _mediaVolPercent.value = 65
    }

    fun hostSharedTable() {
        val s = _settings.value
        pendingAutoJoinVoice = true
        engine.sharedTableClient.hostTable(
            serverOrigin = s.serverOrigin,
            hostName = s.userName,
            headphoneLabel = telemetry.value.activeOutputLabel,
            settings = s,
        )
        if (!telemetry.value.isRunning) startAmplifier()
    }

    fun joinSharedTable(roomCode: String) {
        val s = _settings.value
        pendingAutoJoinVoice = true
        engine.sharedTableClient.joinTable(
            serverOrigin = s.serverOrigin,
            roomCode = roomCode,
            guestName = s.userName,
            headphoneLabel = telemetry.value.activeOutputLabel,
        )
        if (!telemetry.value.isRunning) startAmplifier()
    }

    fun leaveSharedTable() {
        pendingAutoJoinVoice = false
        _pushToTalkPressed.value = false
        sessionEventDiffer.reset()
        dismissSessionBanner()
        _calibratingMapCam.value = false
        desktopWebRtcEngine.setMapCameraRunning(false)
        voipCoordinator.setMapCamSharing(false)
        voipCoordinator.setMapSyncActive(false)
        mapSyncChannel.resetRoomSession()
        leaveVoiceCall()
        engine.sharedTableClient.leaveRoom()
        if (_settings.value.captureSource == CaptureSource.REMOTE_TABLE) {
            updateSettings(_settings.value.copy(captureSource = CaptureSource.PHONE_MIC))
        }
    }

    fun joinAsDedicatedMapCam(roomCode: String) {
        pendingAutoJoinVoice = false
        _pushToTalkPressed.value = false
        refreshMapCamDevices()
        leaveVoiceCall()
        if (telemetry.value.isRunning) {
            stopAmplifier()
        }
        val next = if (_settings.value.captureSource == CaptureSource.REMOTE_TABLE) {
            _settings.value.copy(captureSource = CaptureSource.PHONE_MIC).also(::updateSettings)
        } else {
            _settings.value
        }
        val camName = next.userName.takeIf { it.isNotBlank() && it != "Table Guest" } ?: "Map Cam"
        desktopWebRtcEngine.updateMapCamConfig(_mapCamConfig.value)
        voipCoordinator.setMapTargetFps(_mapCamConfig.value.targetFps)
        desktopWebRtcEngine.setMapCameraRunning(true)
        engine.sharedTableClient.joinAsMapCam(
            serverOrigin = next.serverOrigin,
            roomCode = roomCode,
            camName = camName,
        )
    }

    fun updateMapCamConfig(config: MapCamCalibrationConfig) {
        val clamped = config.clamped()
        _mapCamConfig.value = clamped
        desktopWebRtcEngine.updateMapCamConfig(clamped)
        voipCoordinator.setMapTargetFps(clamped.targetFps)
    }

    fun saveMapCamPreset() {
        val cfg = _mapCamConfig.value.clamped()
        val updated = LinkedHashMap(_mapCamPresets.value)
        updated[cfg.cameraId] = cfg
        _mapCamPresets.value = updated
        prefs.saveMapCamPresets(updated)
    }

    fun selectMapCamera(cameraId: String) {
        val saved = _mapCamPresets.value[cameraId]
        val next = saved ?: _mapCamConfig.value.copy(cameraId = cameraId)
        updateMapCamConfig(next)
    }

    fun setCalibratingMapCam(open: Boolean) {
        _calibratingMapCam.value = open
        refreshMapCamDevices()
        if (open) {
            desktopWebRtcEngine.updateMapCamConfig(_mapCamConfig.value)
            desktopWebRtcEngine.setMapCameraRunning(true)
        } else if (!voipState.value.mapCamStreaming && voipState.value.localRole != PeerRole.MAP_CAM) {
            desktopWebRtcEngine.setMapCameraRunning(false)
        }
    }

    fun toggleMapCamSharing() {
        if (voipState.value.localRole == PeerRole.MAP_CAM) {
            toggleMapCamRole()
            return
        }
        val currentlyActive = localMapCamActive.value || voipState.value.mapCamStreaming
        if (!currentlyActive) {
            refreshMapCamDevices()
            desktopWebRtcEngine.updateMapCamConfig(_mapCamConfig.value)
            desktopWebRtcEngine.setMapCameraRunning(true)
            mapSyncChannel.setBackgroundMode(MapBackgroundMode.CAMERA_FEED)
            _showQuickMapSetup.value = false
            if (sharedTable.value.room != null) {
                voipCoordinator.setMapCamSharing(true, _mapCamConfig.value.targetFps)
            }
        } else {
            if (sharedTable.value.room != null) {
                voipCoordinator.setMapCamSharing(false, _mapCamConfig.value.targetFps)
            }
            _calibratingMapCam.value = false
            desktopWebRtcEngine.setMapCameraRunning(false)
        }
    }

    fun setShowQuickMapSetup(show: Boolean) {
        _showQuickMapSetup.value = show
    }

    fun applyQuickMap(spec: GridSpec) {
        mapSyncChannel.applyQuickMap(spec)
        _showQuickMapSetup.value = false
    }

    fun setMapBackgroundMode(mode: MapBackgroundMode) {
        mapSyncChannel.setBackgroundMode(mode)
    }

    fun updateGridSpec(spec: GridSpec) {
        mapSyncChannel.updateGridSpec(spec)
    }

    fun selectMapCell(cell: GridCell?) {
        mapSyncChannel.selectCell(cell)
    }

    fun selectMapTool(tool: MapTool) {
        mapSyncChannel.selectTool(tool)
    }

    fun selectMapColor(colorArgb: Long) {
        mapSyncChannel.selectColor(colorArgb)
    }

    fun cycleMapStrokeWidth() {
        mapSyncChannel.cycleStrokeWidth()
    }

    fun toggleMapSnapToGrid() {
        mapSyncChannel.toggleSnapToGrid()
    }

    fun commitMapStroke(stroke: VectorStroke) {
        mapSyncChannel.commitStroke(stroke)
    }

    fun eraseMapStroke(strokeId: String) {
        mapSyncChannel.eraseStroke(strokeId)
    }

    fun undoMapInk() {
        mapSyncChannel.undo()
    }

    fun redoMapInk() {
        mapSyncChannel.redo()
    }

    fun clearMapInk() {
        mapSyncChannel.clearInk()
    }

    fun publishLocalPointer(pt: NormalizedPoint, active: Boolean) {
        mapSyncChannel.publishLocalPointer(pt.x, pt.y, active)
    }

    fun emitMapPing(pt: NormalizedPoint) {
        mapSyncChannel.publishPing(pt.x, pt.y)
    }

    fun pruneMapEphemeral(nowMs: Long) {
        mapSyncChannel.pruneExpired(nowMs)
    }

    fun setAllowPlayersToDraw(allow: Boolean) {
        voipCoordinator.setRoomPermissions(RoomPermissions(allowPlayersToDraw = allow))
    }

    fun exportMapSnapshotPng() {
        val snapshotState = mapSyncChannel.state.value
        val table = sharedTable.value
        val camSnap = MapCamFrameResolver.resolve(
            inRoom = table.room != null,
            localPeerId = table.myClientId,
            room = table.room,
            voipState = voipState.value,
            localMapCamActive = localMapCamActive.value,
            videoFrames = videoFrames.value,
        ).activeFrame
        scope.launch {
            val status = withContext(Dispatchers.IO) {
                runCatching {
                    val pngBytes = MapSnapshotRenderer.renderAndEncodePng(snapshotState, camSnap)
                    val outDir = File(File(System.getProperty("user.home"), "Pictures"), "TableTalk").apply { mkdirs() }
                    val outFile = File(outDir, "tabletalk_map_${System.currentTimeMillis()}.png")
                    outFile.writeBytes(pngBytes)
                    "Saved PNG: ${outFile.absolutePath}"
                }.getOrElse { err ->
                    "PNG export failed: ${err.message ?: "I/O error"}"
                }
            }
            mapSyncChannel.setExportStatus(status)
        }
    }

    fun refreshMapCamDevices() {
        val cams = desktopWebRtcEngine.availableCameras()
        _availableCameras.value = cams
        val current = _mapCamConfig.value
        val pickedId = CameraDeviceRanker.pickPreferredCameraId(
            cameras = cams,
            currentCameraId = current.cameraId,
            preferBackFacing = false,
        )
        if (pickedId != null && pickedId != current.cameraId) {
            val saved = _mapCamPresets.value[pickedId]
            val resolved = saved ?: current.copy(cameraId = pickedId)
            _mapCamConfig.value = resolved
            desktopWebRtcEngine.updateMapCamConfig(resolved)
        } else {
            desktopWebRtcEngine.updateMapCamConfig(current)
        }
    }

    fun toggleListenerMute() {
        engine.sharedTableClient.setListenerMuted(!sharedTable.value.isListenerMuted)
    }

    fun joinVoiceCall(startMuted: Boolean? = null) {
        val cur = _settings.value
        val next = cur.copy(
            captureSource = CaptureSource.PHONE_MIC,
            voipActive = true,
        )
        updateSettings(next)
        if (!telemetry.value.isRunning) {
            startAmplifier()
        }
        val effectiveMuted = startMuted ?: PushToTalkEngine.resolveInitialCallMute(
            joinMutedByDefault = next.joinMutedByDefault,
            pushToTalkEnabled = next.pushToTalkEnabled,
            localRole = voipState.value.localRole,
        )
        _pushToTalkPressed.value = false
        voipCoordinator.joinVoiceCall(startMuted = effectiveMuted)
    }

    fun leaveVoiceCall() {
        _pushToTalkPressed.value = false
        desktopWebRtcEngine.setLocalCameraRunning(false)
        voipCoordinator.setLocalCameraEnabled(false)
        voipCoordinator.leaveVoiceCall()
        if (_settings.value.voipActive) {
            updateSettings(_settings.value.copy(voipActive = false))
        }
    }

    fun toggleLocalMicMute() {
        voipCoordinator.setLocalMicMuted(!voipState.value.localMicMuted)
    }

    fun setPushToTalkEnabled(enabled: Boolean) {
        updateSettings(_settings.value.copy(pushToTalkEnabled = enabled))
        _pushToTalkPressed.value = false
        val voip = voipState.value
        if (voip.inVoiceCall) {
            voipCoordinator.setLocalMicMuted(
                PushToTalkEngine.resolveMuteForPttToggle(
                    enablePtt = enabled,
                    currentlyMuted = voip.localMicMuted,
                    localRole = voip.localRole,
                ),
            )
        }
    }

    fun setPushToTalkPressed(pressed: Boolean) {
        val voip = voipState.value
        if (!pressed) {
            if (_pushToTalkPressed.value) {
                _pushToTalkPressed.value = false
                if (voip.inVoiceCall && _settings.value.pushToTalkEnabled) {
                    voipCoordinator.setLocalMicMuted(
                        PushToTalkEngine.resolveMuteForPttHold(
                            pressed = false,
                            pushToTalkEnabled = true,
                            inVoiceCall = true,
                            localRole = voip.localRole,
                            currentMuted = voip.localMicMuted,
                        ),
                    )
                }
            }
            return
        }
        if (!voip.inVoiceCall || !_settings.value.pushToTalkEnabled || voip.localRole == PeerRole.MAP_CAM) {
            return
        }
        _pushToTalkPressed.value = true
        voipCoordinator.setLocalMicMuted(
            PushToTalkEngine.resolveMuteForPttHold(
                pressed = true,
                pushToTalkEnabled = true,
                inVoiceCall = true,
                localRole = voip.localRole,
                currentMuted = voip.localMicMuted,
            ),
        )
    }

    fun toggleLocalCamera() {
        val next = !voipState.value.localCameraEnabled
        voipCoordinator.setLocalCameraEnabled(next)
        desktopWebRtcEngine.setLocalCameraRunning(next && !voipState.value.audioOnlySaver)
    }

    fun setAudioOnlySaver(enabled: Boolean) {
        voipCoordinator.setAudioOnlySaver(enabled)
        if (enabled) {
            desktopWebRtcEngine.setLocalCameraRunning(false)
        } else if (voipState.value.localCameraEnabled) {
            desktopWebRtcEngine.setLocalCameraRunning(true)
        }
    }

    fun setPeerVolume(peerId: String, gain: Float) {
        voipCoordinator.setPeerVolume(peerId, gain)
    }

    fun togglePeerLocalMute(peerId: String) {
        val curMuted = voipState.value.peers[peerId]?.localMuted ?: false
        voipCoordinator.setPeerLocalMuted(peerId, !curMuted)
    }

    fun toggleMapCamRole() {
        val currentRole = voipState.value.localRole
        if (currentRole == PeerRole.MAP_CAM) {
            voipCoordinator.setMapCamSharing(false)
            desktopWebRtcEngine.setMapCameraRunning(_calibratingMapCam.value)
            voipCoordinator.requestPeerRole(PeerRole.PLAYER)
        } else {
            refreshMapCamDevices()
            leaveVoiceCall()
            if (telemetry.value.isRunning) stopAmplifier()
            desktopWebRtcEngine.updateMapCamConfig(_mapCamConfig.value)
            voipCoordinator.setMapTargetFps(_mapCamConfig.value.targetFps)
            desktopWebRtcEngine.setMapCameraRunning(true)
            voipCoordinator.requestPeerRole(PeerRole.MAP_CAM)
        }
    }

    // -------------------------------------------------------------------------
    // Phase 4.1 — Multi-Page Character Sheet Scanner & Dossier Persistence
    // -------------------------------------------------------------------------

    fun sheetPageFile(characterId: String, page: CharacterSheetPage): File =
        characterSheetStore.pageFile(characterId, page)

    fun createCharacter(name: String, subtitle: String = "") {
        scope.launch(Dispatchers.IO) {
            val lib = characterSheetStore.createCharacter(name, subtitle)
            applySheetLibraryAndReloadInk(lib)
        }
    }

    fun renameCharacter(characterId: String, newName: String) {
        scope.launch(Dispatchers.IO) {
            _sheetLibrary.value = characterSheetStore.renameCharacter(characterId, newName)
        }
    }

    fun deleteCharacter(characterId: String) {
        scope.launch(Dispatchers.IO) {
            val lib = characterSheetStore.deleteCharacter(characterId)
            applySheetLibraryAndReloadInk(lib)
        }
    }

    fun selectCharacter(characterId: String) {
        scope.launch(Dispatchers.IO) {
            val lib = characterSheetStore.selectCharacter(characterId)
            applySheetLibraryAndReloadInk(lib)
        }
    }

    fun selectSheetPage(characterId: String, pageId: String) {
        scope.launch(Dispatchers.IO) {
            val lib = characterSheetStore.selectPage(characterId, pageId)
            applySheetLibraryAndReloadInk(lib)
        }
    }

    fun reorderSheetPage(characterId: String, fromIndex: Int, toIndex: Int) {
        scope.launch(Dispatchers.IO) {
            _sheetLibrary.value = characterSheetStore.reorderPage(characterId, fromIndex, toIndex)
        }
    }

    fun deleteSheetPage(characterId: String, pageId: String) {
        sheetInkHistory.clearPage(pageId)
        scope.launch(Dispatchers.IO) {
            val lib = characterSheetStore.deletePage(characterId, pageId)
            applySheetLibraryAndReloadInk(lib)
        }
    }

    fun setSheetScannerCameraOpen(open: Boolean) {
        _sheetScannerCameraOpen.value = open
        if (open) {
            refreshMapCamDevices()
            desktopWebRtcEngine.setMapCameraRunning(true)
        } else if (!_calibratingMapCam.value && !voipState.value.mapCamStreaming && voipState.value.localRole != PeerRole.MAP_CAM) {
            desktopWebRtcEngine.setMapCameraRunning(false)
        }
    }

    fun captureSheetFromLiveCamera() {
        val snap = videoFrames.value["map_raw"] ?: videoFrames.value["local"] ?: return
        setSheetScannerCameraOpen(false)
        openScannerQueue(
            listOf(
                ScannerQueueItem(
                    label = "Camera Scan",
                    frame = snap,
                    defaultCorners = SheetQuadDefaults.INSET_SHEET,
                    defaultEnhanceMode = DocumentEnhanceMode.CLEAN_PAPER,
                ),
            ),
        )
    }

    fun importSheetFiles(files: List<File>) {
        if (files.isEmpty()) return
        _sheetScannerProcessing.value = true
        scope.launch {
            val items = withContext(Dispatchers.IO) {
                DesktopSheetImporter.importFiles(files)
            }
            _sheetScannerProcessing.value = false
            if (items.isEmpty()) {
                _sheetLibrary.value = _sheetLibrary.value.copy(
                    statusMessage = "No readable image or PDF pages found in selection.",
                )
            } else {
                openScannerQueue(items)
            }
        }
    }

    private fun openScannerQueue(items: List<ScannerQueueItem>) {
        val first = items.firstOrNull() ?: return
        _sheetDraftPreviewFrame.value = null
        _sheetScannerDraft.value = SheetScannerDraft(
            sourceLabel = first.label,
            sourceFrame = first.frame,
            corners = first.defaultCorners,
            aspectPreset = first.defaultAspectPreset,
            quarterTurns = 0,
            enhanceMode = first.defaultEnhanceMode,
            previewFlattened = false,
            pendingQueue = items.drop(1),
            totalBatchCount = items.size,
            batchIndex = 1,
        )
    }

    fun updateSheetDraft(draft: SheetScannerDraft) {
        _sheetScannerDraft.value = draft
        if (draft.previewFlattened) {
            scheduleSheetPreview(draft)
        }
    }

    private fun scheduleSheetPreview(draft: SheetScannerDraft) {
        sheetPreviewJob?.cancel()
        sheetPreviewJob = scope.launch(Dispatchers.Default) {
            val preview = ArgbDocumentWarper.warpPreviewSnapshot(draft, previewMaxDim = 900)
            withContext(Dispatchers.Main) {
                if (_sheetScannerDraft.value === draft || _sheetScannerDraft.value?.previewFlattened == true) {
                    _sheetDraftPreviewFrame.value = preview
                }
            }
        }
    }

    fun commitSheetDraftPage() {
        val draft = _sheetScannerDraft.value ?: return
        val activeCharId = _sheetLibrary.value.activeCharacter?.id
        _sheetScannerProcessing.value = true
        scope.launch {
            val nextLib = withContext(Dispatchers.Default) {
                val rendered = ArgbDocumentWarper.warpAndEnhance(
                    source = draft.sourceFrame,
                    cornersNormalized = draft.corners,
                    targetMaxDim = 1600,
                    aspectPreset = draft.aspectPreset,
                    quarterTurns = draft.quarterTurns,
                    enhanceMode = draft.enhanceMode,
                )
                withContext(Dispatchers.IO) {
                    characterSheetStore.addFlattenedPage(
                        characterId = activeCharId,
                        rendered = rendered,
                        title = draft.sourceLabel,
                        enhanceMode = draft.enhanceMode,
                        aspectPreset = draft.aspectPreset,
                        quarterTurns = draft.quarterTurns,
                    )
                }
            }
            applySheetLibraryAndReloadInk(nextLib)
            _sheetScannerProcessing.value = false
            advanceScannerQueue(draft)
        }
    }

    fun skipSheetDraftPage() {
        val draft = _sheetScannerDraft.value ?: return
        advanceScannerQueue(draft)
    }

    fun cancelSheetDraft() {
        sheetPreviewJob?.cancel()
        _sheetDraftPreviewFrame.value = null
        _sheetScannerDraft.value = null
    }

    private fun advanceScannerQueue(draft: SheetScannerDraft) {
        sheetPreviewJob?.cancel()
        _sheetDraftPreviewFrame.value = null
        val next = draft.pendingQueue.firstOrNull()
        if (next == null) {
            _sheetScannerDraft.value = null
            return
        }
        _sheetScannerDraft.value = SheetScannerDraft(
            sourceLabel = next.label,
            sourceFrame = next.frame,
            corners = next.defaultCorners,
            aspectPreset = next.defaultAspectPreset,
            quarterTurns = 0,
            enhanceMode = next.defaultEnhanceMode,
            previewFlattened = false,
            pendingQueue = draft.pendingQueue.drop(1),
            totalBatchCount = draft.totalBatchCount,
            batchIndex = draft.batchIndex + 1,
        )
    }

    // -------------------------------------------------------------------------
    // Phase 4.2 — Non-Destructive Drawing-App Markup Layer for Character Sheets
    // -------------------------------------------------------------------------

    private suspend fun applySheetLibraryAndReloadInk(lib: CharacterSheetLibrary) {
        val ch = lib.activeCharacter
        val pg = lib.activePage
        val loadedInk = if (ch != null && pg != null) {
            withContext(Dispatchers.IO) { characterSheetStore.loadInkPage(ch.id, pg) }
        } else {
            SheetInkPage("")
        }
        val mini = _floatingMiniSheet.value
        val pinnedChar = lib.characters.firstOrNull { it.id == mini.characterId }
        val pinnedPage = pinnedChar?.pages?.firstOrNull { it.id == mini.pageId }
        val pinnedInk = if (pinnedChar != null && pinnedPage != null) {
            withContext(Dispatchers.IO) { characterSheetStore.loadInkPage(pinnedChar.id, pinnedPage) }
        } else {
            SheetInkPage("")
        }
        withContext(Dispatchers.Main.immediate) {
            _sheetLibrary.value = lib
            _activeSheetInkPage.value = loadedInk
            if (mini.isPinned && (pinnedChar == null || pinnedPage == null)) {
                _floatingMiniSheet.value = mini.copy(isPinned = false)
                _pinnedSheetInkPage.value = SheetInkPage("")
            } else {
                _pinnedSheetInkPage.value = pinnedInk
            }
            refreshSheetToolbarHistoryFlags()
        }
    }

    private fun refreshSheetToolbarHistoryFlags() {
        val pgId = _activeSheetInkPage.value.pageId
        _sheetToolbarState.value = _sheetToolbarState.value.copy(
            canUndo = sheetInkHistory.canUndo(pgId),
            canRedo = sheetInkHistory.canRedo(pgId),
        )
    }

    private fun persistCurrentInk(charId: String, page: CharacterSheetPage, nextInk: SheetInkPage) {
        scope.launch(Dispatchers.IO) {
            characterSheetStore.saveInkPage(charId, page, nextInk)
        }
    }

    fun selectSheetTool(tool: SheetInkTool) {
        _sheetToolbarState.value = _sheetToolbarState.value.copy(activeTool = tool)
    }

    fun selectSheetPenColor(argb: Long) {
        _sheetToolbarState.value = _sheetToolbarState.value.copy(penColorArgb = argb)
    }

    fun selectSheetHighlighterColor(argb: Long) {
        _sheetToolbarState.value = _sheetToolbarState.value.copy(highlighterColorArgb = argb)
    }

    fun toggleSheetStylusOnly(enabled: Boolean) {
        _sheetToolbarState.value = _sheetToolbarState.value.copy(stylusOnlyDraw = enabled)
    }

    fun updateSheetStampConfig(preset: String, text: String) {
        _sheetToolbarState.value = _sheetToolbarState.value.copy(
            stampPreset = preset,
            stampText = text,
        )
    }

    fun commitSheetInkStroke(stroke: SheetInkStroke) {
        val ch = _sheetLibrary.value.activeCharacter ?: return
        val pg = _sheetLibrary.value.activePage ?: return
        val before = _activeSheetInkPage.value.let { if (it.pageId == pg.id) it else SheetInkPage(pg.id) }
        sheetInkHistory.pushUndo(before)
        val after = before.copy(
            strokes = before.strokes + stroke,
            updatedAtMs = System.currentTimeMillis(),
        )
        _activeSheetInkPage.value = after
        if (_floatingMiniSheet.value.isPinned && _floatingMiniSheet.value.pageId == pg.id) {
            _pinnedSheetInkPage.value = after
        }
        refreshSheetToolbarHistoryFlags()
        persistCurrentInk(ch.id, pg, after)
    }

    fun beginSheetEraseSession() {
        val pg = _sheetLibrary.value.activePage ?: return
        val current = _activeSheetInkPage.value.let { if (it.pageId == pg.id) it else SheetInkPage(pg.id) }
        sheetEraseSnapshot = current
        sheetEraseMutated = false
    }

    fun eraseSheetInkAt(pt: NormalizedPoint, radiusNorm: Float, pageAspect: Float) {
        val pg = _sheetLibrary.value.activePage ?: return
        val current = _activeSheetInkPage.value.let { if (it.pageId == pg.id) it else SheetInkPage(pg.id) }
        val next = SheetInkEngine.eraseAt(current, pt, radiusNorm, pageAspect)
        if (next !== current) {
            if (!sheetEraseMutated) {
                sheetEraseSnapshot?.let(sheetInkHistory::pushUndo)
                sheetEraseMutated = true
            }
            _activeSheetInkPage.value = next
            if (_floatingMiniSheet.value.isPinned && _floatingMiniSheet.value.pageId == pg.id) {
                _pinnedSheetInkPage.value = next
            }
            refreshSheetToolbarHistoryFlags()
        }
    }

    fun endSheetEraseSession() {
        val ch = _sheetLibrary.value.activeCharacter
        val pg = _sheetLibrary.value.activePage
        if (sheetEraseMutated && ch != null && pg != null && _activeSheetInkPage.value.pageId == pg.id) {
            persistCurrentInk(ch.id, pg, _activeSheetInkPage.value)
        }
        sheetEraseSnapshot = null
        sheetEraseMutated = false
    }

    fun placeSheetStamp(stamp: SheetTextStamp) {
        val ch = _sheetLibrary.value.activeCharacter ?: return
        val pg = _sheetLibrary.value.activePage ?: return
        val before = _activeSheetInkPage.value.let { if (it.pageId == pg.id) it else SheetInkPage(pg.id) }
        sheetInkHistory.pushUndo(before)
        val after = before.copy(
            stamps = before.stamps + stamp,
            updatedAtMs = System.currentTimeMillis(),
        )
        _activeSheetInkPage.value = after
        if (_floatingMiniSheet.value.isPinned && _floatingMiniSheet.value.pageId == pg.id) {
            _pinnedSheetInkPage.value = after
        }
        refreshSheetToolbarHistoryFlags()
        persistCurrentInk(ch.id, pg, after)
    }

    fun undoSheetInk() {
        val ch = _sheetLibrary.value.activeCharacter ?: return
        val pg = _sheetLibrary.value.activePage ?: return
        val current = _activeSheetInkPage.value
        val prev = sheetInkHistory.undo(current) ?: return
        _activeSheetInkPage.value = prev
        if (_floatingMiniSheet.value.isPinned && _floatingMiniSheet.value.pageId == pg.id) {
            _pinnedSheetInkPage.value = prev
        }
        refreshSheetToolbarHistoryFlags()
        persistCurrentInk(ch.id, pg, prev)
    }

    fun redoSheetInk() {
        val ch = _sheetLibrary.value.activeCharacter ?: return
        val pg = _sheetLibrary.value.activePage ?: return
        val current = _activeSheetInkPage.value
        val next = sheetInkHistory.redo(current) ?: return
        _activeSheetInkPage.value = next
        if (_floatingMiniSheet.value.isPinned && _floatingMiniSheet.value.pageId == pg.id) {
            _pinnedSheetInkPage.value = next
        }
        refreshSheetToolbarHistoryFlags()
        persistCurrentInk(ch.id, pg, next)
    }

    fun clearSheetInk() {
        val ch = _sheetLibrary.value.activeCharacter ?: return
        val pg = _sheetLibrary.value.activePage ?: return
        val current = _activeSheetInkPage.value
        if (current.strokes.isEmpty() && current.stamps.isEmpty()) return
        sheetInkHistory.pushUndo(current)
        val cleared = SheetInkPage(pageId = pg.id, updatedAtMs = System.currentTimeMillis())
        _activeSheetInkPage.value = cleared
        if (_floatingMiniSheet.value.isPinned && _floatingMiniSheet.value.pageId == pg.id) {
            _pinnedSheetInkPage.value = cleared
        }
        refreshSheetToolbarHistoryFlags()
        persistCurrentInk(ch.id, pg, cleared)
    }

    // -------------------------------------------------------------------------
    // Phase 4.3 — Tabbed Notes Workspace & Floating Quick-Reference Mini-Sheet
    // -------------------------------------------------------------------------

    private fun refreshNoteSketchHistoryFlags(state: NotesWorkspaceState = _notesState.value) {
        val activeId = state.activeNote?.id.orEmpty()
        _notesState.value = state.copy(
            canUndoSketch = noteSketchHistory.canUndo(activeId),
            canRedoSketch = noteSketchHistory.canRedo(activeId),
        )
    }

    fun selectNoteTab(noteId: String) {
        val prev = _notesState.value
        scope.launch(Dispatchers.IO) {
            val loaded = notesStore.selectNote(noteId)
            withContext(Dispatchers.Main.immediate) {
                refreshNoteSketchHistoryFlags(
                    loaded.copy(
                        searchQuery = prev.searchQuery,
                        sketchTool = prev.sketchTool,
                        sketchPenColorArgb = prev.sketchPenColorArgb,
                        sketchHighlighterColorArgb = prev.sketchHighlighterColorArgb,
                    ),
                )
            }
        }
    }

    fun createNoteTab(title: String) {
        val prev = _notesState.value
        scope.launch(Dispatchers.IO) {
            val loaded = notesStore.createNote(title)
            withContext(Dispatchers.Main.immediate) {
                refreshNoteSketchHistoryFlags(
                    loaded.copy(
                        searchQuery = prev.searchQuery,
                        sketchTool = prev.sketchTool,
                        sketchPenColorArgb = prev.sketchPenColorArgb,
                        sketchHighlighterColorArgb = prev.sketchHighlighterColorArgb,
                    ),
                )
            }
        }
    }

    fun renameNoteTab(noteId: String, newTitle: String) {
        val prev = _notesState.value
        scope.launch(Dispatchers.IO) {
            val loaded = notesStore.renameNote(noteId, newTitle)
            withContext(Dispatchers.Main.immediate) {
                refreshNoteSketchHistoryFlags(
                    loaded.copy(
                        searchQuery = prev.searchQuery,
                        sketchTool = prev.sketchTool,
                        sketchPenColorArgb = prev.sketchPenColorArgb,
                        sketchHighlighterColorArgb = prev.sketchHighlighterColorArgb,
                    ),
                )
            }
        }
    }

    fun deleteNoteTab(noteId: String) {
        noteSketchHistory.clearPage(noteId)
        val prev = _notesState.value
        scope.launch(Dispatchers.IO) {
            val loaded = notesStore.deleteNote(noteId)
            withContext(Dispatchers.Main.immediate) {
                refreshNoteSketchHistoryFlags(
                    loaded.copy(
                        searchQuery = prev.searchQuery,
                        sketchTool = prev.sketchTool,
                        sketchPenColorArgb = prev.sketchPenColorArgb,
                        sketchHighlighterColorArgb = prev.sketchHighlighterColorArgb,
                    ),
                )
            }
        }
    }

    fun updateNoteBody(noteId: String, bodyText: String) {
        val next = _notesState.value.copy(
            notes = _notesState.value.notes.map { n ->
                if (n.id == noteId) n.copy(bodyText = bodyText, updatedAtMs = System.currentTimeMillis()) else n
            },
        )
        _notesState.value = next
        scope.launch(Dispatchers.IO) {
            notesStore.updateNoteBody(noteId, bodyText)
        }
    }

    fun updateNotesSearch(query: String) {
        _notesState.value = _notesState.value.copy(searchQuery = query)
    }

    fun setNoteSketchMode(noteId: String, sketchMode: Boolean) {
        val next = _notesState.value.copy(
            notes = _notesState.value.notes.map { n ->
                if (n.id == noteId) n.copy(sketchMode = sketchMode) else n
            },
        )
        _notesState.value = next
        scope.launch(Dispatchers.IO) {
            notesStore.setSketchMode(noteId, sketchMode)
        }
    }

    fun selectNoteSketchTool(tool: SheetInkTool) {
        _notesState.value = _notesState.value.copy(sketchTool = tool)
    }

    fun selectNoteSketchPenColor(argb: Long) {
        _notesState.value = _notesState.value.copy(sketchPenColorArgb = argb)
    }

    fun selectNoteSketchHighlighterColor(argb: Long) {
        _notesState.value = _notesState.value.copy(sketchHighlighterColorArgb = argb)
    }

    fun commitNoteSketchStroke(noteId: String, stroke: SheetInkStroke) {
        val cur = _notesState.value
        val note = cur.notes.firstOrNull { it.id == noteId } ?: return
        val beforeInk = note.sketchInk.let { if (it.pageId == noteId) it else it.copy(pageId = noteId) }
        noteSketchHistory.pushUndo(beforeInk)
        val afterInk = beforeInk.copy(strokes = beforeInk.strokes + stroke, updatedAtMs = System.currentTimeMillis())
        val nextState = cur.copy(notes = cur.notes.map { n -> if (n.id == noteId) n.copy(sketchInk = afterInk) else n })
        refreshNoteSketchHistoryFlags(nextState)
        scope.launch(Dispatchers.IO) { notesStore.saveNoteSketch(noteId, afterInk) }
    }

    fun beginNoteSketchErase(noteId: String) {
        val note = _notesState.value.notes.firstOrNull { it.id == noteId } ?: return
        noteEraseSnapshot = note.sketchInk.let { if (it.pageId == noteId) it else it.copy(pageId = noteId) }
        noteEraseMutated = false
    }

    fun eraseNoteSketchAt(noteId: String, pt: NormalizedPoint, radiusNorm: Float, aspect: Float) {
        val cur = _notesState.value
        val note = cur.notes.firstOrNull { it.id == noteId } ?: return
        val ink = note.sketchInk.let { if (it.pageId == noteId) it else it.copy(pageId = noteId) }
        val nextInk = SheetInkEngine.eraseAt(ink, pt, radiusNorm, aspect)
        if (nextInk !== ink) {
            if (!noteEraseMutated) {
                noteEraseSnapshot?.let(noteSketchHistory::pushUndo)
                noteEraseMutated = true
            }
            val nextState = cur.copy(notes = cur.notes.map { n -> if (n.id == noteId) n.copy(sketchInk = nextInk) else n })
            refreshNoteSketchHistoryFlags(nextState)
        }
    }

    fun endNoteSketchErase(noteId: String) {
        val ink = _notesState.value.notes.firstOrNull { it.id == noteId }?.sketchInk
        if (noteEraseMutated && ink != null) {
            scope.launch(Dispatchers.IO) { notesStore.saveNoteSketch(noteId, ink) }
        }
        noteEraseSnapshot = null
        noteEraseMutated = false
    }

    fun undoNoteSketch(noteId: String) {
        val cur = _notesState.value
        val note = cur.notes.firstOrNull { it.id == noteId } ?: return
        val ink = note.sketchInk.let { if (it.pageId == noteId) it else it.copy(pageId = noteId) }
        val prevInk = noteSketchHistory.undo(ink) ?: return
        val nextState = cur.copy(notes = cur.notes.map { n -> if (n.id == noteId) n.copy(sketchInk = prevInk) else n })
        refreshNoteSketchHistoryFlags(nextState)
        scope.launch(Dispatchers.IO) { notesStore.saveNoteSketch(noteId, prevInk) }
    }

    fun redoNoteSketch(noteId: String) {
        val cur = _notesState.value
        val note = cur.notes.firstOrNull { it.id == noteId } ?: return
        val ink = note.sketchInk.let { if (it.pageId == noteId) it else it.copy(pageId = noteId) }
        val nextInk = noteSketchHistory.redo(ink) ?: return
        val nextState = cur.copy(notes = cur.notes.map { n -> if (n.id == noteId) n.copy(sketchInk = nextInk) else n })
        refreshNoteSketchHistoryFlags(nextState)
        scope.launch(Dispatchers.IO) { notesStore.saveNoteSketch(noteId, nextInk) }
    }

    fun clearNoteSketch(noteId: String) {
        val cur = _notesState.value
        val note = cur.notes.firstOrNull { it.id == noteId } ?: return
        val ink = note.sketchInk.let { if (it.pageId == noteId) it else it.copy(pageId = noteId) }
        if (ink.strokes.isEmpty() && ink.stamps.isEmpty()) return
        noteSketchHistory.pushUndo(ink)
        val cleared = SheetInkPage(pageId = noteId, updatedAtMs = System.currentTimeMillis())
        val nextState = cur.copy(notes = cur.notes.map { n -> if (n.id == noteId) n.copy(sketchInk = cleared) else n })
        refreshNoteSketchHistoryFlags(nextState)
        scope.launch(Dispatchers.IO) { notesStore.saveNoteSketch(noteId, cleared) }
    }

    fun pinActivePageToMiniSheet(crop: SavedZoomCrop) {
        val ch = _sheetLibrary.value.activeCharacter ?: return
        val pg = _sheetLibrary.value.activePage ?: return
        _floatingMiniSheet.value = FloatingMiniSheetEngine.pinPage(
            existing = _floatingMiniSheet.value,
            characterId = ch.id,
            pageId = pg.id,
            pageTitle = "${ch.characterName} · ${pg.title}",
            crop = crop,
        )
        _pinnedSheetInkPage.value = if (_activeSheetInkPage.value.pageId == pg.id) {
            _activeSheetInkPage.value
        } else {
            characterSheetStore.loadInkPage(ch.id, pg)
        }
    }

    fun updateFloatingMiniSheet(next: FloatingMiniSheetState) {
        _floatingMiniSheet.value = next
    }

    fun toggleFloatingMiniSheetCollapsed(collapsed: Boolean) {
        _floatingMiniSheet.value = FloatingMiniSheetEngine.setCollapsed(_floatingMiniSheet.value, collapsed)
    }

    fun toggleFloatingMiniSheetQuickEdit(enabled: Boolean) {
        _floatingMiniSheet.value = _floatingMiniSheet.value.copy(quickEditInk = enabled)
    }

    fun unpinFloatingMiniSheet() {
        _floatingMiniSheet.value = _floatingMiniSheet.value.copy(isPinned = false)
    }

    fun expandFloatingMiniSheetFullScreen() {
        val mini = _floatingMiniSheet.value
        val charId = mini.characterId
        val pageId = mini.pageId
        _restoredZoomCrop.value = mini.savedCrop
        _restoredZoomCropSeq.value = _restoredZoomCropSeq.value + 1
        _floatingMiniSheet.value = FloatingMiniSheetEngine.setCollapsed(mini, true)
        if (!charId.isNullOrBlank() && !pageId.isNullOrBlank()) {
            selectSheetPage(charId, pageId)
        }
    }

    private fun resolvePinnedTarget(): Pair<CharacterSheetDoc, CharacterSheetPage>? {
        val mini = _floatingMiniSheet.value
        val ch = _sheetLibrary.value.characters.firstOrNull { it.id == mini.characterId } ?: return null
        val pg = ch.pages.firstOrNull { it.id == mini.pageId } ?: return null
        return ch to pg
    }

    fun commitPinnedSheetInkStroke(stroke: SheetInkStroke) {
        val (ch, pg) = resolvePinnedTarget() ?: return
        val before = _pinnedSheetInkPage.value.let { if (it.pageId == pg.id) it else SheetInkPage(pg.id) }
        sheetInkHistory.pushUndo(before)
        val after = before.copy(strokes = before.strokes + stroke, updatedAtMs = System.currentTimeMillis())
        _pinnedSheetInkPage.value = after
        if (_sheetLibrary.value.activePage?.id == pg.id) _activeSheetInkPage.value = after
        refreshSheetToolbarHistoryFlags()
        persistCurrentInk(ch.id, pg, after)
    }

    fun beginPinnedEraseSession() {
        val (_, pg) = resolvePinnedTarget() ?: return
        pinnedEraseSnapshot = _pinnedSheetInkPage.value.let { if (it.pageId == pg.id) it else SheetInkPage(pg.id) }
        pinnedEraseMutated = false
    }

    fun erasePinnedSheetInkAt(pt: NormalizedPoint, radiusNorm: Float, pageAspect: Float) {
        val (_, pg) = resolvePinnedTarget() ?: return
        val current = _pinnedSheetInkPage.value.let { if (it.pageId == pg.id) it else SheetInkPage(pg.id) }
        val next = SheetInkEngine.eraseAt(current, pt, radiusNorm, pageAspect)
        if (next !== current) {
            if (!pinnedEraseMutated) {
                pinnedEraseSnapshot?.let(sheetInkHistory::pushUndo)
                pinnedEraseMutated = true
            }
            _pinnedSheetInkPage.value = next
            if (_sheetLibrary.value.activePage?.id == pg.id) _activeSheetInkPage.value = next
            refreshSheetToolbarHistoryFlags()
        }
    }

    fun endPinnedEraseSession() {
        val target = resolvePinnedTarget()
        if (pinnedEraseMutated && target != null && _pinnedSheetInkPage.value.pageId == target.second.id) {
            persistCurrentInk(target.first.id, target.second, _pinnedSheetInkPage.value)
        }
        pinnedEraseSnapshot = null
        pinnedEraseMutated = false
    }

    fun placePinnedSheetStamp(stamp: SheetTextStamp) {
        val (ch, pg) = resolvePinnedTarget() ?: return
        val before = _pinnedSheetInkPage.value.let { if (it.pageId == pg.id) it else SheetInkPage(pg.id) }
        sheetInkHistory.pushUndo(before)
        val after = before.copy(stamps = before.stamps + stamp, updatedAtMs = System.currentTimeMillis())
        _pinnedSheetInkPage.value = after
        if (_sheetLibrary.value.activePage?.id == pg.id) _activeSheetInkPage.value = after
        refreshSheetToolbarHistoryFlags()
        persistCurrentInk(ch.id, pg, after)
    }

    fun undoPinnedSheetInk() {
        val (ch, pg) = resolvePinnedTarget() ?: return
        val prev = sheetInkHistory.undo(_pinnedSheetInkPage.value) ?: return
        _pinnedSheetInkPage.value = prev
        if (_sheetLibrary.value.activePage?.id == pg.id) _activeSheetInkPage.value = prev
        refreshSheetToolbarHistoryFlags()
        persistCurrentInk(ch.id, pg, prev)
    }

    fun redoPinnedSheetInk() {
        val (ch, pg) = resolvePinnedTarget() ?: return
        val next = sheetInkHistory.redo(_pinnedSheetInkPage.value) ?: return
        _pinnedSheetInkPage.value = next
        if (_sheetLibrary.value.activePage?.id == pg.id) _activeSheetInkPage.value = next
        refreshSheetToolbarHistoryFlags()
        persistCurrentInk(ch.id, pg, next)
    }

    fun dispose() {
        desktopWebRtcEngine.setMapCameraRunning(false)
        voipCoordinator.leaveVoiceCall()
        desktopWebRtcEngine.release()
        engine.release()
        scope.cancel()
    }
}
