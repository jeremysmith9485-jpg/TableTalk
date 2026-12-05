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
import com.tabletalk.app.model.GridCell
import com.tabletalk.app.model.GridSpec
import com.tabletalk.app.model.LoopbackResult
import com.tabletalk.app.model.MapBackgroundMode
import com.tabletalk.app.model.MapCanvasState
import com.tabletalk.app.model.MapSnapshotRenderer
import com.tabletalk.app.model.MapTool
import com.tabletalk.app.model.MicCaptureProfile
import com.tabletalk.app.model.NormalizedPoint
import com.tabletalk.app.model.PeerRole
import com.tabletalk.app.model.ProcessingMode
import com.tabletalk.app.model.RoomPermissions
import com.tabletalk.app.model.ScannerQueueItem
import com.tabletalk.app.model.SharedTableUiState
import com.tabletalk.app.model.SheetQuadDefaults
import com.tabletalk.app.model.SheetScannerDraft
import com.tabletalk.app.model.StreamCodec
import com.tabletalk.app.model.VectorStroke
import com.tabletalk.app.model.VocalProfile
import com.tabletalk.app.model.VoipMeshUiState
import com.tabletalk.app.network.MapSyncChannel
import com.tabletalk.app.network.VideoFrameSnapshot
import com.tabletalk.app.service.TableToneAudioService
import com.tabletalk.app.vision.ArgbDocumentWarper
import com.tabletalk.app.vision.CameraDeviceOption
import com.tabletalk.app.vision.DocumentEnhanceMode
import com.tabletalk.app.vision.MapCamCalibrationConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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

    private val _mapCamPresets = MutableStateFlow(prefs.loadMapCamPresets())
    val mapCamPresets: StateFlow<Map<String, MapCamCalibrationConfig>> = _mapCamPresets.asStateFlow()

    private val _mapCamConfig = MutableStateFlow(
        _mapCamPresets.value.values.firstOrNull() ?: MapCamCalibrationConfig(),
    )
    val mapCamConfig: StateFlow<MapCamCalibrationConfig> = _mapCamConfig.asStateFlow()

    private val _calibratingMapCam = MutableStateFlow(false)
    val calibratingMapCam: StateFlow<Boolean> = _calibratingMapCam.asStateFlow()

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

    private var sheetPreviewJob: Job? = null

    private var boundService: TableToneAudioService? = null
    private var isBound = false
    private var telemetryJob: Job? = null
    private var sharedTableJob: Job? = null
    private var voipJob: Job? = null
    private var videoFramesJob: Job? = null
    private var pendingStartAfterBind = false
    private var pendingJoinVoipAfterBind = false
    private var preKaraokeSnapshot: DspSettings? = null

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
                    val voipOn = _settings.value.voipActive || _voipState.value.inVoiceCall
                    val isMapCam = _voipState.value.localRole == PeerRole.MAP_CAM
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
                    if ((voip.localRole == PeerRole.MAP_CAM || voip.mapCamStreaming || voip.mapCamPeerId != null) &&
                        !mapSyncChannel.state.value.quickMapInitialized
                    ) {
                        mapSyncChannel.setBackgroundMode(MapBackgroundMode.CAMERA_FEED)
                    }
                }
            }

            videoFramesJob?.cancel()
            videoFramesJob = viewModelScope.launch {
                svc.webRtcEngine.videoFrames.collect { _videoFrames.value = it }
            }

            if (pendingStartAfterBind) {
                pendingStartAfterBind = false
                svc.startAmplifier(_settings.value)
            }
            if (pendingJoinVoipAfterBind) {
                pendingJoinVoipAfterBind = false
                svc.voipCoordinator.joinVoiceCall()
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

    fun hostSharedTable() {
        val current = _settings.value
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
        boundService?.sharedTableClient?.joinTable(
            serverOrigin = current.serverOrigin,
            roomCode = roomCode,
            guestName = current.userName,
            headphoneLabel = _telemetry.value.activeOutputLabel,
        )
    }

    fun leaveSharedTable() {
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
        val next = !_voipState.value.mapCamStreaming
        if (next) {
            syncCameraListAndPreset(svc)
            svc.webRtcEngine.updateMapCamConfig(_mapCamConfig.value)
            svc.webRtcEngine.setMapCameraRunning(true)
            svc.voipCoordinator.setMapCamSharing(true, _mapCamConfig.value.targetFps)
            mapSyncChannel.setBackgroundMode(MapBackgroundMode.CAMERA_FEED)
        } else {
            svc.voipCoordinator.setMapCamSharing(false, _mapCamConfig.value.targetFps)
            if (!_calibratingMapCam.value) {
                svc.webRtcEngine.setMapCameraRunning(false)
            }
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
        val camSnap = _videoFrames.value["map_local"] ?: _videoFrames.value["map"]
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

    fun joinVoiceCall() {
        val next = _settings.value.copy(
            captureSource = CaptureSource.PHONE_MIC,
            voipActive = true,
        )
        updateSettings(next)
        if (!_telemetry.value.isRunning) {
            startAmplifier()
        }
        val svc = boundService
        if (svc != null) {
            svc.voipCoordinator.joinVoiceCall()
        } else {
            pendingJoinVoipAfterBind = true
        }
    }

    fun leaveVoiceCall() {
        pendingJoinVoipAfterBind = false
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

    private fun syncCameraListAndPreset(svc: TableToneAudioService) {
        val cams = svc.webRtcEngine.availableCameras()
        _availableCameras.value = cams
        val current = _mapCamConfig.value
        val validCurrent = cams.any { it.id == current.cameraId }
        if (!validCurrent && cams.isNotEmpty()) {
            val preferred = cams.firstOrNull { it.isBackFacing } ?: cams.first()
            val saved = _mapCamPresets.value[preferred.id]
            val resolved = saved ?: current.copy(cameraId = preferred.id)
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
            _sheetLibrary.value = characterSheetStore.createCharacter(name, subtitle)
        }
    }

    fun renameCharacter(characterId: String, newName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _sheetLibrary.value = characterSheetStore.renameCharacter(characterId, newName)
        }
    }

    fun deleteCharacter(characterId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _sheetLibrary.value = characterSheetStore.deleteCharacter(characterId)
        }
    }

    fun selectCharacter(characterId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _sheetLibrary.value = characterSheetStore.selectCharacter(characterId)
        }
    }

    fun selectSheetPage(characterId: String, pageId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _sheetLibrary.value = characterSheetStore.selectPage(characterId, pageId)
        }
    }

    fun reorderSheetPage(characterId: String, fromIndex: Int, toIndex: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            _sheetLibrary.value = characterSheetStore.reorderPage(characterId, fromIndex, toIndex)
        }
    }

    fun deleteSheetPage(characterId: String, pageId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _sheetLibrary.value = characterSheetStore.deletePage(characterId, pageId)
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
            _sheetLibrary.value = nextLib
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
}
