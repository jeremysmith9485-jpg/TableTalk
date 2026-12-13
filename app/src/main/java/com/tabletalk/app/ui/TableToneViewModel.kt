package com.tabletalk.app.ui

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Environment
import android.os.IBinder
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tabletalk.app.data.CharacterSheetStore
import com.tabletalk.app.data.NotesStore
import com.tabletalk.app.data.SheetImporter
import com.tabletalk.app.data.TableTonePreferences
import com.tabletalk.app.model.AudioFidelityMode
import com.tabletalk.app.model.AudioTelemetry
import com.tabletalk.app.model.BtRouteProfile
import com.tabletalk.app.model.BufferProfile
import com.tabletalk.app.model.CanvasTheme
import com.tabletalk.app.model.CaptureSource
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
import com.tabletalk.app.model.MicCaptureProfile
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
import com.tabletalk.app.model.StreamCodec
import com.tabletalk.app.model.TableWorkspace
import com.tabletalk.app.model.VectorStroke
import com.tabletalk.app.model.VocalProfile
import com.tabletalk.app.model.VoipMeshUiState
import com.tabletalk.app.model.WorkspaceShortcutEngine
import com.tabletalk.app.network.MapSyncChannel
import com.tabletalk.app.network.VideoFrameSnapshot
import com.tabletalk.app.service.TableToneAudioService
import com.tabletalk.app.vision.ArgbDocumentWarper
import com.tabletalk.app.vision.CameraDeviceOption
import com.tabletalk.app.vision.CameraDeviceRanker
import com.tabletalk.app.vision.DocumentEnhanceMode
import com.tabletalk.app.vision.MapCamCalibrationConfig
import com.tabletalk.app.vision.MapCamFrameResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Coordinates TableTalk's persisted DSP preferences, loopback history,
 * Foreground Service lifecycle, and Shared Table WebSocket state.
 */
class TableToneViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = TableTonePreferences(application)

    private val _settings = MutableStateFlow(prefs.loadSettings())
    val settings: StateFlow<DspSettings> = _settings.asStateFlow()

    private val _loopbackHistory = MutableStateFlow(prefs.loadLoopbackHistory())
    val loopbackHistory: StateFlow<List<LoopbackResult>> = _loopbackHistory.asStateFlow()

    private val _telemetry = MutableStateFlow(AudioTelemetry())
    val telemetry: StateFlow<AudioTelemetry> = _telemetry.asStateFlow()

    private val _sharedTable = MutableStateFlow(SharedTableUiState())
    val sharedTable: StateFlow<SharedTableUiState> = _sharedTable.asStateFlow()

    private val _voipState = MutableStateFlow(VoipMeshUiState())
    val voipState: StateFlow<VoipMeshUiState> = _voipState.asStateFlow()

    private val _videoFrames = MutableStateFlow<Map<String, VideoFrameSnapshot>>(emptyMap())
    val videoFrames: StateFlow<Map<String, VideoFrameSnapshot>> = _videoFrames.asStateFlow()

    private val _availableCameras = MutableStateFlow<List<CameraDeviceOption>>(emptyList())
    val availableCameras: StateFlow<List<CameraDeviceOption>> = _availableCameras.asStateFlow()

    private val _localMapCamActive = MutableStateFlow(false)
    val localMapCamActive: StateFlow<Boolean> = _localMapCamActive.asStateFlow()

    private val _mapCamError = MutableStateFlow<String?>(null)
    val mapCamError: StateFlow<String?> = _mapCamError.asStateFlow()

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
    private var pendingStartMutedAfterBind: Boolean? = null

    val mapSyncChannel = MapSyncChannel()
    val mapCanvasState: StateFlow<MapCanvasState> = mapSyncChannel.state

    private val _showQuickMapSetup = MutableStateFlow(false)
    val showQuickMapSetup: StateFlow<Boolean> = _showQuickMapSetup.asStateFlow()

    val characterSheetStore = CharacterSheetStore(File(application.filesDir, "sheets"))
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

    val notesStore = NotesStore(File(application.filesDir, "notes"))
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

    private var boundService: TableToneAudioService? = null
    private var isBound = false
    private var telemetryJob: Job? = null
    private var sharedTableJob: Job? = null
    private var voipJob: Job? = null
    private var videoFramesJob: Job? = null
    private var mapCamStateJob: Job? = null
    private var mapCamErrorJob: Job? = null
    private var pendingStartAfterBind = false
    private var pendingJoinVoipAfterBind = false
    private var preKaraokeSnapshot: DspSettings? = null
    private var lastObservedRemoteMapCamPeerId: String? = null

    private fun syncSharedMapCamState(svc: TableToneAudioService, tableState: SharedTableUiState, voip: VoipMeshUiState) {
        val room = tableState.room
        val myId = tableState.myClientId
        val remoteBroadcaster = room?.mapCamPeerId?.takeIf { it.isNotBlank() && it != myId }
        if (remoteBroadcaster != null) {
            if (_localMapCamActive.value && voip.localRole != PeerRole.MAP_CAM) {
                _calibratingMapCam.value = false
                svc.webRtcEngine.setMapCameraRunning(false)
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
                _localMapCamActive.value &&
                voip.localRole != PeerRole.MAP_CAM &&
                !voip.mapCamStreaming
            ) {
                svc.voipCoordinator.setMapCamSharing(true, _mapCamConfig.value.targetFps)
            }
            if ((voip.localRole == PeerRole.MAP_CAM || voip.mapCamStreaming) &&
                !mapSyncChannel.state.value.quickMapInitialized
            ) {
                mapSyncChannel.showSharedCameraFeedLocally()
            }
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val localBinder = service as? TableToneAudioService.LocalBinder ?: return
            val svc = localBinder.service
            boundService = svc
            svc.updateSettings(_settings.value)
            syncCameraListAndPreset(svc)

            telemetryJob?.cancel()
            telemetryJob = viewModelScope.launch {
                svc.audioEngine.telemetry.collect { _telemetry.value = it }
            }

            sharedTableJob?.cancel()
            sharedTableJob = viewModelScope.launch {
                svc.sharedTableClient.uiState.collect { tableState ->
                    _sharedTable.value = tableState
                    mapSyncChannel.updateRoomContext(
                        inRoom = tableState.room != null,
                        localPeerId = tableState.myClientId,
                        displayName = _settings.value.userName,
                        localRole = _voipState.value.localRole,
                        hostPeerId = tableState.room?.hostId,
                        allowPlayersToDraw = _voipState.value.permissions.allowPlayersToDraw,
                    )
                    svc.voipCoordinator.setMapSyncActive(tableState.room != null)
                    val isMapCam = _voipState.value.localRole == PeerRole.MAP_CAM
                    syncSharedMapCamState(svc, tableState, _voipState.value)
                    val events = sessionEventDiffer.diff(tableState.room, tableState.myClientId)
                    events.lastOrNull()?.let(::showSessionBanner)
                    if (pendingAutoJoinVoice && tableState.room != null) {
                        pendingAutoJoinVoice = false
                        if (!isMapCam) {
                            val initialMuted = PushToTalkEngine.resolveInitialCallMute(
                                joinMutedByDefault = _settings.value.joinMutedByDefault,
                                pushToTalkEnabled = _settings.value.pushToTalkEnabled,
                                localRole = _voipState.value.localRole,
                            )
                            joinVoiceCall(startMuted = initialMuted)
                        }
                    }
                    val voipOn = _settings.value.voipActive || _voipState.value.inVoiceCall || pendingAutoJoinVoice
                    if (tableState.room != null && !tableState.isHost && !voipOn && !isMapCam) {
                        if (_settings.value.captureSource != CaptureSource.REMOTE_TABLE) {
                            updateSettings(_settings.value.copy(captureSource = CaptureSource.REMOTE_TABLE))
                        }
                    } else if (_settings.value.captureSource == CaptureSource.REMOTE_TABLE && (voipOn || isMapCam || tableState.room == null || tableState.isHost)) {
                        updateSettings(_settings.value.copy(captureSource = CaptureSource.PHONE_MIC))
                    }
                }
            }

            svc.voipCoordinator.dataChannelListener = mapSyncChannel
            mapSyncChannel.transport = svc.voipCoordinator

            voipJob?.cancel()
            voipJob = viewModelScope.launch {
                svc.voipCoordinator.state.collect { voip ->
                    _voipState.value = voip
                    val tableState = _sharedTable.value
                    mapSyncChannel.updateRoomContext(
                        inRoom = tableState.room != null,
                        localPeerId = tableState.myClientId,
                        displayName = _settings.value.userName,
                        localRole = voip.localRole,
                        hostPeerId = tableState.room?.hostId,
                        allowPlayersToDraw = voip.permissions.allowPlayersToDraw,
                    )
                    syncSharedMapCamState(svc, tableState, voip)
                }
            }

            videoFramesJob?.cancel()
            videoFramesJob = viewModelScope.launch {
                svc.webRtcEngine.videoFrames.collect { _videoFrames.value = it }
            }

            mapCamStateJob?.cancel()
            mapCamStateJob = viewModelScope.launch {
                svc.webRtcEngine.mapCameraRunning.collect { _localMapCamActive.value = it }
            }

            mapCamErrorJob?.cancel()
            mapCamErrorJob = viewModelScope.launch {
                svc.webRtcEngine.cameraError.collect { _mapCamError.value = it }
            }

            if (pendingStartAfterBind) {
                pendingStartAfterBind = false
                svc.startAmplifier(_settings.value)
            }
            if (pendingJoinVoipAfterBind) {
                pendingJoinVoipAfterBind = false
                val startMuted = pendingStartMutedAfterBind
                pendingStartMutedAfterBind = null
                svc.voipCoordinator.joinVoiceCall(startMuted = startMuted)
            }
            if (_sheetScannerCameraOpen.value) {
                svc.webRtcEngine.setMapCameraRunning(true)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            boundService?.voipCoordinator?.dataChannelListener = null
            mapSyncChannel.transport = null
            boundService = null
        }
    }

    init {
        bindAudioService()
    }

    private fun bindAudioService() {
        val ctx = getApplication<Application>()
        val intent = Intent(ctx, TableToneAudioService::class.java)
        isBound = ctx.bindService(intent, connection, Context.BIND_AUTO_CREATE)
    }

    override fun onCleared() {
        telemetryJob?.cancel()
        sharedTableJob?.cancel()
        voipJob?.cancel()
        videoFramesJob?.cancel()
        if (isBound) {
            runCatching { getApplication<Application>().unbindService(connection) }
            isBound = false
        }
        super.onCleared()
    }

    fun updateSettings(updated: DspSettings) {
        _settings.value = updated
        prefs.saveSettings(updated)
        boundService?.updateSettings(updated)
    }

    fun startAmplifier() {
        val ctx = getApplication<Application>()
        val intent = Intent(ctx, TableToneAudioService::class.java)
        ContextCompat.startForegroundService(ctx, intent)
        val svc = boundService
        if (svc != null) {
            svc.startAmplifier(_settings.value)
        } else {
            pendingStartAfterBind = true
            bindAudioService()
        }
    }

    fun stopAmplifier() {
        pendingStartAfterBind = false
        boundService?.stopAmplifier()
    }

    fun toggleAmplifier() {
        if (_telemetry.value.isRunning) stopAmplifier() else startAmplifier()
    }

    fun selectVocalProfile(profile: VocalProfile) {
        updateSettings(
            _settings.value.copy(
                vocalProfile = profile,
                eqGains = profile.gainsDb,
                rightEqGains = if (_settings.value.perEarEqEnabled) _settings.value.rightEqGains else profile.gainsDb,
            ),
        )
    }

    fun changeEqBandGain(bandIndex: Int, gainDb: Float) {
        val current = _settings.value.eqGains.toMutableList()
        if (bandIndex in current.indices) {
            current[bandIndex] = gainDb.coerceIn(-12f, 12f)
            updateSettings(
                _settings.value.copy(
                    vocalProfile = VocalProfile.CUSTOM,
                    eqGains = current,
                    rightEqGains = if (_settings.value.perEarEqEnabled) _settings.value.rightEqGains else current,
                ),
            )
        }
    }

    fun changeRightEqBandGain(bandIndex: Int, gainDb: Float) {
        val base = if (_settings.value.rightEqGains.size == 6) _settings.value.rightEqGains else _settings.value.eqGains
        val current = base.toMutableList()
        if (bandIndex in current.indices) {
            current[bandIndex] = gainDb.coerceIn(-12f, 12f)
            updateSettings(
                _settings.value.copy(
                    perEarEqEnabled = true,
                    rightEqGains = current,
                ),
            )
        }
    }

    fun applyPixel8aUltraLowPreset() {
        updateSettings(
            _settings.value.copy(
                processingMode = ProcessingMode.LOW_LATENCY,
                fidelityMode = AudioFidelityMode.SPEECH_FAST,
                bufferProfile = BufferProfile.ULTRA_1X,
                sampleRateOverride = 0,
                manualBufferFrames = 0,
                btRouteProfile = BtRouteProfile.AUTO,
                zeroBacklogDrain = true,
                bypassSpatializer = true,
                lockMinimumBuffer = false,
            ),
        )
    }

    fun applyAlexaTab8Preset() {
        updateSettings(
            _settings.value.copy(
                processingMode = ProcessingMode.LOW_LATENCY,
                fidelityMode = AudioFidelityMode.SPEECH_FAST,
                micCaptureProfile = MicCaptureProfile.TABLETOP_PURE,
                bufferProfile = BufferProfile.ULTRA_1X,
                sampleRateOverride = 0,
                manualBufferFrames = 0,
                btRouteProfile = BtRouteProfile.AUTO,
                zeroBacklogDrain = true,
                bypassSpatializer = true,
                lockMinimumBuffer = false,
            ),
        )
    }

    fun switchToBtScoLowLag() {
        updateSettings(
            _settings.value.copy(
                btRouteProfile = BtRouteProfile.SCO_VOICE,
                processingMode = ProcessingMode.LOW_LATENCY,
                fidelityMode = AudioFidelityMode.SPEECH_FAST,
                bufferProfile = BufferProfile.ULTRA_1X,
                sampleRateOverride = 0,
                manualBufferFrames = 0,
                zeroBacklogDrain = true,
            ),
        )
    }

    fun applyMinLagPreset() {
        updateSettings(
            _settings.value.copy(
                processingMode = ProcessingMode.UNPROCESSED,
                fidelityMode = AudioFidelityMode.SPEECH_FAST,
                streamCodec = StreamCodec.AUTO_OPTIMAL,
                bufferProfile = BufferProfile.ULTRA_1X,
                manualBufferFrames = 0,
                sampleRateOverride = 0,
                lockMinimumBuffer = true,
                btKeepAwakeCarrier = true,
                zeroBacklogDrain = true,
                bypassSpatializer = true,
            ),
        )
    }

    fun applyBalancedPreset() {
        updateSettings(
            _settings.value.copy(
                processingMode = ProcessingMode.LOW_LATENCY,
                fidelityMode = AudioFidelityMode.SPEECH_FAST,
                streamCodec = StreamCodec.AUTO_OPTIMAL,
                bufferProfile = BufferProfile.ULTRA_1X,
                manualBufferFrames = 0,
                sampleRateOverride = 0,
                lockMinimumBuffer = false,
                zeroBacklogDrain = true,
                bypassSpatializer = true,
            ),
        )
    }

    fun toggleKaraokeMode() {
        val current = _settings.value
        if (current.processingMode == ProcessingMode.KARAOKE) {
            val prev = preKaraokeSnapshot
            preKaraokeSnapshot = null
            updateSettings(
                current.copy(
                    processingMode = prev?.processingMode ?: ProcessingMode.LOW_LATENCY,
                    fidelityMode = prev?.fidelityMode ?: AudioFidelityMode.SPEECH_FAST,
                    vocalProfile = prev?.vocalProfile ?: VocalProfile.CONFERENCE,
                    eqGains = prev?.eqGains ?: VocalProfile.CONFERENCE.gainsDb,
                    micGainDb = prev?.micGainDb ?: 12.0f,
                    voiceGainDb = prev?.voiceGainDb ?: 10.0f,
                    compressorPercent = prev?.compressorPercent ?: 40,
                ),
            )
        } else {
            preKaraokeSnapshot = current
            updateSettings(
                current.copy(
                    captureSource = if (current.captureSource == CaptureSource.REMOTE_TABLE) {
                        CaptureSource.REMOTE_TABLE
                    } else {
                        CaptureSource.PHONE_MIC
                    },
                    processingMode = ProcessingMode.KARAOKE,
                    fidelityMode = AudioFidelityMode.HIFI_STEREO,
                    vocalProfile = VocalProfile.FLAT,
                    eqGains = VocalProfile.FLAT.gainsDb,
                    micGainDb = 0.0f,
                    voiceGainDb = 4.0f,
                    compressorPercent = 0,
                    bufferProfile = BufferProfile.ULTRA_1X,
                ),
            )
        }
    }

    fun playTestChime() {
        boundService?.audioEngine?.playTestChime()
    }

    fun measureLoopback() {
        boundService?.audioEngine?.startLoopbackMeasurement { result ->
            result.onSuccess { measured ->
                val updated = (listOf(measured) + _loopbackHistory.value).take(5)
                _loopbackHistory.value = updated
                prefs.saveLoopbackHistory(updated)
            }
        }
    }

    fun calibrateAnc() {
        boundService?.audioEngine?.startAncCalibration { result ->
            result.onSuccess { calibrated ->
                val snappedDelay = ((calibrated.measuredDelayMs * 2f).toInt() / 2f).coerceIn(0f, 25f)
                updateSettings(
                    _settings.value.copy(
                        ancEnabled = true,
                        ancCalibrated = true,
                        ancDelayMs = snappedDelay,
                        ancPhaseDeg = 0f,
                        ancSecondaryIr = calibrated.secondaryIr,
                    ),
                )
            }
        }
    }

    fun applyLoopbackRun(run: LoopbackResult) {
        updateSettings(
            _settings.value.copy(
                bufferProfile = run.bufferProfile,
                sampleRateOverride = run.sampleRate,
                manualBufferFrames = 0,
            ),
        )
    }

    fun clearLoopbackHistory() {
        _loopbackHistory.value = emptyList()
        prefs.saveLoopbackHistory(emptyList())
    }

    fun raiseMediaVolumeTo65() {
        boundService?.audioEngine?.raiseMediaVolumeTo65()
    }

    fun setMediaVolumePercent(percent: Int) {
        boundService?.audioEngine?.setMediaVolumePercent(percent)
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
        bannerDismissJob = viewModelScope.launch {
            delay(3200L)
            if (_sessionBanner.value?.id == event.id) {
                _sessionBanner.value = null
            }
        }
    }

    fun hostSharedTable() {
        val current = _settings.value
        pendingAutoJoinVoice = true
        val activeCapture = if (current.captureSource == CaptureSource.REMOTE_TABLE) {
            current.copy(captureSource = CaptureSource.PHONE_MIC)
        } else {
            current
        }
        updateSettings(activeCapture)
        boundService?.sharedTableClient?.hostTable(
            serverOrigin = activeCapture.serverOrigin,
            hostName = activeCapture.userName,
            headphoneLabel = _telemetry.value.activeOutputLabel,
            settings = activeCapture,
        )
    }

    fun joinSharedTable(roomCode: String) {
        val current = _settings.value
        pendingAutoJoinVoice = true
        boundService?.sharedTableClient?.joinTable(
            serverOrigin = current.serverOrigin,
            roomCode = roomCode,
            guestName = current.userName,
            headphoneLabel = _telemetry.value.activeOutputLabel,
        )
    }

    fun leaveSharedTable() {
        pendingAutoJoinVoice = false
        _pushToTalkPressed.value = false
        sessionEventDiffer.reset()
        dismissSessionBanner()
        _calibratingMapCam.value = false
        boundService?.webRtcEngine?.setMapCameraRunning(false)
        boundService?.voipCoordinator?.setMapCamSharing(false)
        boundService?.voipCoordinator?.setMapSyncActive(false)
        mapSyncChannel.resetRoomSession()
        leaveVoiceCall()
        boundService?.sharedTableClient?.leaveRoom()
        if (_settings.value.captureSource == CaptureSource.REMOTE_TABLE) {
            updateSettings(_settings.value.copy(captureSource = CaptureSource.PHONE_MIC))
        }
    }

    fun joinAsDedicatedMapCam(roomCode: String) {
        pendingAutoJoinVoice = false
        _pushToTalkPressed.value = false
        val svc = boundService ?: return
        syncCameraListAndPreset(svc)
        leaveVoiceCall()
        if (_telemetry.value.isRunning) {
            stopAmplifier()
        }
        if (_settings.value.captureSource == CaptureSource.REMOTE_TABLE) {
            updateSettings(_settings.value.copy(captureSource = CaptureSource.PHONE_MIC))
        }
        val camName = _settings.value.userName.takeIf { it.isNotBlank() && it != "Table Guest" }
            ?: "Map Cam"
        svc.webRtcEngine.updateMapCamConfig(_mapCamConfig.value)
        svc.voipCoordinator.setMapTargetFps(_mapCamConfig.value.targetFps)
        svc.webRtcEngine.setMapCameraRunning(true)
        svc.sharedTableClient.joinAsMapCam(
            serverOrigin = _settings.value.serverOrigin,
            roomCode = roomCode,
            camName = camName,
        )
    }

    fun updateMapCamConfig(config: MapCamCalibrationConfig) {
        val clamped = config.clamped()
        _mapCamConfig.value = clamped
        boundService?.webRtcEngine?.updateMapCamConfig(clamped)
        boundService?.voipCoordinator?.setMapTargetFps(clamped.targetFps)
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
        val svc = boundService ?: return
        syncCameraListAndPreset(svc)
        if (open) {
            svc.webRtcEngine.updateMapCamConfig(_mapCamConfig.value)
            svc.webRtcEngine.setMapCameraRunning(true)
        } else if (!_voipState.value.mapCamStreaming && _voipState.value.localRole != PeerRole.MAP_CAM) {
            svc.webRtcEngine.setMapCameraRunning(false)
        }
    }

    fun toggleMapCamSharing() {
        val svc = boundService ?: return
        if (_voipState.value.localRole == PeerRole.MAP_CAM) {
            toggleMapCamRole()
            return
        }
        val currentlyActive = _localMapCamActive.value || _voipState.value.mapCamStreaming
        if (!currentlyActive) {
            syncCameraListAndPreset(svc)
            svc.webRtcEngine.updateMapCamConfig(_mapCamConfig.value)
            svc.webRtcEngine.setMapCameraRunning(true)
            mapSyncChannel.setBackgroundMode(MapBackgroundMode.CAMERA_FEED)
            _showQuickMapSetup.value = false
            if (_sharedTable.value.room != null) {
                svc.voipCoordinator.setMapCamSharing(true, _mapCamConfig.value.targetFps)
            }
        } else {
            if (_sharedTable.value.room != null) {
                svc.voipCoordinator.setMapCamSharing(false, _mapCamConfig.value.targetFps)
            }
            _calibratingMapCam.value = false
            svc.webRtcEngine.setMapCameraRunning(false)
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
        val coordinator = boundService?.voipCoordinator ?: return
        coordinator.setRoomPermissions(RoomPermissions(allowPlayersToDraw = allow))
    }

    fun exportMapSnapshotPng() {
        val snapshotState = mapSyncChannel.state.value
        val table = _sharedTable.value
        val camSnap = MapCamFrameResolver.resolve(
            inRoom = table.room != null,
            localPeerId = table.myClientId,
            room = table.room,
            voipState = _voipState.value,
            localMapCamActive = _localMapCamActive.value,
            videoFrames = _videoFrames.value,
        ).activeFrame
        val app = getApplication<Application>()
        viewModelScope.launch {
            val status = withContext(Dispatchers.IO) {
                runCatching {
                    val pngBytes = MapSnapshotRenderer.renderAndEncodePng(snapshotState, camSnap)
                    val baseDir = app.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: app.filesDir
                    val outDir = File(baseDir, "TableTalk").apply { mkdirs() }
                    val outFile = File(outDir, "tabletalk_map_${System.currentTimeMillis()}.png")
                    outFile.writeBytes(pngBytes)
                    "Saved PNG: ${outFile.name}"
                }.getOrElse { err ->
                    "PNG export failed: ${err.message ?: "I/O error"}"
                }
            }
            mapSyncChannel.setExportStatus(status)
        }
    }

    fun toggleListenerMute() {
        val muted = _sharedTable.value.isListenerMuted
        boundService?.sharedTableClient?.setListenerMuted(!muted)
    }

    fun joinVoiceCall(startMuted: Boolean? = null) {
        val next = _settings.value.copy(
            captureSource = CaptureSource.PHONE_MIC,
            voipActive = true,
        )
        updateSettings(next)
        if (!_telemetry.value.isRunning) {
            startAmplifier()
        }
        val effectiveMuted = startMuted ?: PushToTalkEngine.resolveInitialCallMute(
            joinMutedByDefault = next.joinMutedByDefault,
            pushToTalkEnabled = next.pushToTalkEnabled,
            localRole = _voipState.value.localRole,
        )
        _pushToTalkPressed.value = false
        val svc = boundService
        if (svc != null) {
            svc.voipCoordinator.joinVoiceCall(startMuted = effectiveMuted)
        } else {
            pendingStartMutedAfterBind = effectiveMuted
            pendingJoinVoipAfterBind = true
        }
    }

    fun leaveVoiceCall() {
        pendingJoinVoipAfterBind = false
        pendingStartMutedAfterBind = null
        _pushToTalkPressed.value = false
        boundService?.webRtcEngine?.setLocalCameraRunning(false)
        boundService?.voipCoordinator?.setLocalCameraEnabled(false)
        boundService?.voipCoordinator?.leaveVoiceCall()
        if (_settings.value.voipActive) {
            updateSettings(_settings.value.copy(voipActive = false))
        }
    }

    fun toggleLocalMicMute() {
        boundService?.voipCoordinator?.setLocalMicMuted(!_voipState.value.localMicMuted)
    }

    fun setPushToTalkEnabled(enabled: Boolean) {
        updateSettings(_settings.value.copy(pushToTalkEnabled = enabled))
        _pushToTalkPressed.value = false
        val voip = _voipState.value
        if (voip.inVoiceCall) {
            boundService?.voipCoordinator?.setLocalMicMuted(
                PushToTalkEngine.resolveMuteForPttToggle(
                    enablePtt = enabled,
                    currentlyMuted = voip.localMicMuted,
                    localRole = voip.localRole,
                ),
            )
        }
    }

    fun setPushToTalkPressed(pressed: Boolean) {
        val voip = _voipState.value
        if (!pressed) {
            if (_pushToTalkPressed.value) {
                _pushToTalkPressed.value = false
                if (voip.inVoiceCall && _settings.value.pushToTalkEnabled) {
                    boundService?.voipCoordinator?.setLocalMicMuted(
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
        boundService?.voipCoordinator?.setLocalMicMuted(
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
        val next = !_voipState.value.localCameraEnabled
        boundService?.voipCoordinator?.setLocalCameraEnabled(next)
        boundService?.webRtcEngine?.setLocalCameraRunning(next && !_voipState.value.audioOnlySaver)
    }

    fun setAudioOnlySaver(enabled: Boolean) {
        boundService?.voipCoordinator?.setAudioOnlySaver(enabled)
        if (enabled) {
            boundService?.webRtcEngine?.setLocalCameraRunning(false)
        } else if (_voipState.value.localCameraEnabled) {
            boundService?.webRtcEngine?.setLocalCameraRunning(true)
        }
    }

    fun setPeerVolume(peerId: String, gain: Float) {
        boundService?.voipCoordinator?.setPeerVolume(peerId, gain)
    }

    fun togglePeerLocalMute(peerId: String) {
        val curMuted = _voipState.value.peers[peerId]?.localMuted ?: false
        boundService?.voipCoordinator?.setPeerLocalMuted(peerId, !curMuted)
    }

    fun toggleMapCamRole() {
        val svc = boundService ?: return
        if (_voipState.value.localRole == PeerRole.MAP_CAM) {
            svc.voipCoordinator.setMapCamSharing(false)
            svc.webRtcEngine.setMapCameraRunning(_calibratingMapCam.value)
            svc.voipCoordinator.requestPeerRole(PeerRole.PLAYER)
        } else {
            syncCameraListAndPreset(svc)
            leaveVoiceCall()
            if (_telemetry.value.isRunning) stopAmplifier()
            svc.webRtcEngine.updateMapCamConfig(_mapCamConfig.value)
            svc.voipCoordinator.setMapTargetFps(_mapCamConfig.value.targetFps)
            svc.webRtcEngine.setMapCameraRunning(true)
            svc.voipCoordinator.requestPeerRole(PeerRole.MAP_CAM)
        }
    }

    fun refreshMapCamDevices() {
        boundService?.let { syncCameraListAndPreset(it) }
    }

    private fun syncCameraListAndPreset(svc: TableToneAudioService) {
        val cams = svc.webRtcEngine.availableCameras()
        _availableCameras.value = cams
        val current = _mapCamConfig.value
        val pickedId = CameraDeviceRanker.pickPreferredCameraId(
            cameras = cams,
            currentCameraId = current.cameraId,
            preferBackFacing = true,
        )
        if (pickedId != null && pickedId != current.cameraId) {
            val saved = _mapCamPresets.value[pickedId]
            val resolved = saved ?: current.copy(cameraId = pickedId)
            _mapCamConfig.value = resolved
            svc.webRtcEngine.updateMapCamConfig(resolved)
        } else {
            svc.webRtcEngine.updateMapCamConfig(current)
        }
    }

    // -------------------------------------------------------------------------
    // Phase 4.1 — Multi-Page Character Sheet Scanner & Dossier Persistence
    // -------------------------------------------------------------------------

    fun sheetPageFile(characterId: String, page: CharacterSheetPage): File =
        characterSheetStore.pageFile(characterId, page)

    fun createCharacter(name: String, subtitle: String = "") {
        viewModelScope.launch(Dispatchers.IO) {
            val lib = characterSheetStore.createCharacter(name, subtitle)
            applySheetLibraryAndReloadInk(lib)
        }
    }

    fun renameCharacter(characterId: String, newName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _sheetLibrary.value = characterSheetStore.renameCharacter(characterId, newName)
        }
    }

    fun deleteCharacter(characterId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val lib = characterSheetStore.deleteCharacter(characterId)
            applySheetLibraryAndReloadInk(lib)
        }
    }

    fun selectCharacter(characterId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val lib = characterSheetStore.selectCharacter(characterId)
            applySheetLibraryAndReloadInk(lib)
        }
    }

    fun selectSheetPage(characterId: String, pageId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val lib = characterSheetStore.selectPage(characterId, pageId)
            applySheetLibraryAndReloadInk(lib)
        }
    }

    fun reorderSheetPage(characterId: String, fromIndex: Int, toIndex: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            _sheetLibrary.value = characterSheetStore.reorderPage(characterId, fromIndex, toIndex)
        }
    }

    fun deleteSheetPage(characterId: String, pageId: String) {
        sheetInkHistory.clearPage(pageId)
        viewModelScope.launch(Dispatchers.IO) {
            val lib = characterSheetStore.deletePage(characterId, pageId)
            applySheetLibraryAndReloadInk(lib)
        }
    }

    fun setSheetScannerCameraOpen(open: Boolean) {
        _sheetScannerCameraOpen.value = open
        val svc = boundService ?: return
        if (open) {
            syncCameraListAndPreset(svc)
            svc.webRtcEngine.setMapCameraRunning(true)
        } else if (!_calibratingMapCam.value && !_voipState.value.mapCamStreaming && _voipState.value.localRole != PeerRole.MAP_CAM) {
            svc.webRtcEngine.setMapCameraRunning(false)
        }
    }

    fun captureSheetFromLiveCamera() {
        val snap = _videoFrames.value["map_raw"] ?: _videoFrames.value["local"] ?: return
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

    fun importSheetUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val app = getApplication<Application>()
        _sheetScannerProcessing.value = true
        viewModelScope.launch {
            val items = withContext(Dispatchers.IO) {
                SheetImporter.importUris(app, uris)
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
        val rest = items.drop(1)
        _sheetDraftPreviewFrame.value = null
        val draft = SheetScannerDraft(
            sourceLabel = first.label,
            sourceFrame = first.frame,
            corners = first.defaultCorners,
            aspectPreset = first.defaultAspectPreset,
            quarterTurns = 0,
            enhanceMode = first.defaultEnhanceMode,
            previewFlattened = false,
            pendingQueue = rest,
            totalBatchCount = items.size,
            batchIndex = 1,
        )
        _sheetScannerDraft.value = draft
    }

    fun updateSheetDraft(draft: SheetScannerDraft) {
        _sheetScannerDraft.value = draft
        if (draft.previewFlattened) {
            scheduleSheetPreview(draft)
        }
    }

    private fun scheduleSheetPreview(draft: SheetScannerDraft) {
        sheetPreviewJob?.cancel()
        sheetPreviewJob = viewModelScope.launch(Dispatchers.Default) {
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
        viewModelScope.launch {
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
        val nextDraft = SheetScannerDraft(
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
        _sheetScannerDraft.value = nextDraft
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
        viewModelScope.launch(Dispatchers.IO) {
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
        viewModelScope.launch(Dispatchers.IO) {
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
        viewModelScope.launch(Dispatchers.IO) {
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
        viewModelScope.launch(Dispatchers.IO) {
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
        viewModelScope.launch(Dispatchers.IO) {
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
        viewModelScope.launch(Dispatchers.IO) {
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
        viewModelScope.launch(Dispatchers.IO) {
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
        viewModelScope.launch(Dispatchers.IO) { notesStore.saveNoteSketch(noteId, afterInk) }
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
            viewModelScope.launch(Dispatchers.IO) { notesStore.saveNoteSketch(noteId, ink) }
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
        viewModelScope.launch(Dispatchers.IO) { notesStore.saveNoteSketch(noteId, prevInk) }
    }

    fun redoNoteSketch(noteId: String) {
        val cur = _notesState.value
        val note = cur.notes.firstOrNull { it.id == noteId } ?: return
        val ink = note.sketchInk.let { if (it.pageId == noteId) it else it.copy(pageId = noteId) }
        val nextInk = noteSketchHistory.redo(ink) ?: return
        val nextState = cur.copy(notes = cur.notes.map { n -> if (n.id == noteId) n.copy(sketchInk = nextInk) else n })
        refreshNoteSketchHistoryFlags(nextState)
        viewModelScope.launch(Dispatchers.IO) { notesStore.saveNoteSketch(noteId, nextInk) }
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
        viewModelScope.launch(Dispatchers.IO) { notesStore.saveNoteSketch(noteId, cleared) }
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

    private fun resolvePinnedTarget(): Pair<com.tabletalk.app.model.CharacterSheetDoc, CharacterSheetPage>? {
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
}
