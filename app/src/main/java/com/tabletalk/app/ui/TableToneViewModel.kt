package com.tabletalk.app.ui

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Environment
import android.os.IBinder
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tabletalk.app.data.TableTonePreferences
import com.tabletalk.app.model.AudioFidelityMode
import com.tabletalk.app.model.AudioTelemetry
import com.tabletalk.app.model.BtRouteProfile
import com.tabletalk.app.model.BufferProfile
import com.tabletalk.app.model.CanvasTheme
import com.tabletalk.app.model.CaptureSource
import com.tabletalk.app.model.DspSettings
import com.tabletalk.app.model.GridCell
import com.tabletalk.app.model.GridSpec
import com.tabletalk.app.model.LoopbackResult
import com.tabletalk.app.model.MapBackgroundMode
import com.tabletalk.app.model.MapCanvasState
import com.tabletalk.app.model.MapInkPalette
import com.tabletalk.app.model.MapSnapshotRenderer
import com.tabletalk.app.model.MapTool
import com.tabletalk.app.model.MapWhiteboardEngine
import com.tabletalk.app.model.MicCaptureProfile
import com.tabletalk.app.model.PeerRole
import com.tabletalk.app.model.ProcessingMode
import com.tabletalk.app.model.RoomPermissions
import com.tabletalk.app.model.SharedTableUiState
import com.tabletalk.app.model.StreamCodec
import com.tabletalk.app.model.VectorStroke
import com.tabletalk.app.model.VocalProfile
import com.tabletalk.app.model.VoipMeshUiState
import com.tabletalk.app.network.VideoFrameSnapshot
import com.tabletalk.app.service.TableToneAudioService
import com.tabletalk.app.vision.CameraDeviceOption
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

    private val _mapCanvasState = MutableStateFlow(MapCanvasState())
    val mapCanvasState: StateFlow<MapCanvasState> = _mapCanvasState.asStateFlow()

    private val _showQuickMapSetup = MutableStateFlow(false)
    val showQuickMapSetup: StateFlow<Boolean> = _showQuickMapSetup.asStateFlow()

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

            voipJob?.cancel()
            voipJob = viewModelScope.launch {
                svc.voipCoordinator.state.collect { voip ->
                    _voipState.value = voip
                    if ((voip.localRole == PeerRole.MAP_CAM || voip.mapCamStreaming || voip.mapCamPeerId != null) &&
                        !_mapCanvasState.value.quickMapInitialized
                    ) {
                        _mapCanvasState.value = _mapCanvasState.value.copy(
                            backgroundMode = MapBackgroundMode.CAMERA_FEED,
                        )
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
        }

        override fun onServiceDisconnected(name: ComponentName?) {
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
            _mapCanvasState.value = _mapCanvasState.value.copy(backgroundMode = MapBackgroundMode.CAMERA_FEED)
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
        val clamped = spec.clamped()
        val prevTheme = _mapCanvasState.value.gridSpec.canvasTheme
        val curColor = _mapCanvasState.value.selectedColorArgb
        val nextColor = if (curColor == prevTheme.primaryInkArgb) clamped.canvasTheme.primaryInkArgb else curColor
        _mapCanvasState.value = _mapCanvasState.value.copy(
            backgroundMode = MapBackgroundMode.WHITEBOARD_GRID,
            gridSpec = clamped,
            selectedColorArgb = nextColor,
            quickMapInitialized = true,
            highlightedCell = null,
            lastExportStatus = null,
        )
        _showQuickMapSetup.value = false
    }

    fun setMapBackgroundMode(mode: MapBackgroundMode) {
        _mapCanvasState.value = _mapCanvasState.value.copy(
            backgroundMode = mode,
            quickMapInitialized = true,
            lastExportStatus = null,
        )
    }

    fun updateGridSpec(spec: GridSpec) {
        _mapCanvasState.value = _mapCanvasState.value.copy(
            gridSpec = spec.clamped(),
        )
    }

    fun selectMapCell(cell: GridCell?) {
        _mapCanvasState.value = _mapCanvasState.value.copy(highlightedCell = cell)
    }

    fun selectMapTool(tool: MapTool) {
        val voip = _voipState.value
        val allowed = MapWhiteboardEngine.canDraw(
            inRoom = _sharedTable.value.room != null,
            localRole = voip.localRole,
            allowPlayersToDraw = voip.permissions.allowPlayersToDraw,
        )
        _mapCanvasState.value = _mapCanvasState.value.copy(
            activeTool = MapWhiteboardEngine.effectiveTool(tool, allowed),
            lastExportStatus = null,
        )
    }

    fun selectMapColor(colorArgb: Long) {
        _mapCanvasState.value = _mapCanvasState.value.copy(
            selectedColorArgb = colorArgb,
            lastExportStatus = null,
        )
    }

    fun cycleMapStrokeWidth() {
        val presets = MapInkPalette.WIDTH_PRESETS
        val cur = _mapCanvasState.value.strokeWidthNorm
        val idx = presets.indexOfFirst { kotlin.math.abs(it - cur) < 0.001f }
        val next = presets[(if (idx < 0) 1 else idx + 1) % presets.size]
        _mapCanvasState.value = _mapCanvasState.value.copy(strokeWidthNorm = next)
    }

    fun toggleMapSnapToGrid() {
        _mapCanvasState.value = _mapCanvasState.value.copy(
            snapToGrid = !_mapCanvasState.value.snapToGrid,
        )
    }

    fun commitMapStroke(stroke: VectorStroke) {
        val voip = _voipState.value
        val inRoom = _sharedTable.value.room != null
        _mapCanvasState.value = MapWhiteboardEngine.commitStroke(
            state = _mapCanvasState.value,
            stroke = stroke,
            inRoom = inRoom,
            localRole = voip.localRole,
            allowPlayersToDraw = voip.permissions.allowPlayersToDraw,
        ).copy(lastExportStatus = null)
    }

    fun eraseMapStroke(strokeId: String) {
        val voip = _voipState.value
        val shared = _sharedTable.value
        _mapCanvasState.value = MapWhiteboardEngine.eraseStroke(
            state = _mapCanvasState.value,
            strokeId = strokeId,
            inRoom = shared.room != null,
            localPeerId = shared.myClientId,
            localRole = voip.localRole,
            allowPlayersToDraw = voip.permissions.allowPlayersToDraw,
        ).copy(lastExportStatus = null)
    }

    fun undoMapInk() {
        val voip = _voipState.value
        val shared = _sharedTable.value
        _mapCanvasState.value = MapWhiteboardEngine.undo(
            state = _mapCanvasState.value,
            inRoom = shared.room != null,
            localPeerId = shared.myClientId,
            localRole = voip.localRole,
            allowPlayersToDraw = voip.permissions.allowPlayersToDraw,
        ).copy(lastExportStatus = null)
    }

    fun redoMapInk() {
        val voip = _voipState.value
        val shared = _sharedTable.value
        _mapCanvasState.value = MapWhiteboardEngine.redo(
            state = _mapCanvasState.value,
            inRoom = shared.room != null,
            localPeerId = shared.myClientId,
            localRole = voip.localRole,
            allowPlayersToDraw = voip.permissions.allowPlayersToDraw,
        ).copy(lastExportStatus = null)
    }

    fun clearMapInk() {
        val voip = _voipState.value
        val shared = _sharedTable.value
        _mapCanvasState.value = MapWhiteboardEngine.clearInk(
            state = _mapCanvasState.value,
            inRoom = shared.room != null,
            localPeerId = shared.myClientId,
            localRole = voip.localRole,
            allowPlayersToDraw = voip.permissions.allowPlayersToDraw,
        ).copy(lastExportStatus = null)
    }

    fun setAllowPlayersToDraw(allow: Boolean) {
        val coordinator = boundService?.voipCoordinator ?: return
        coordinator.setRoomPermissions(RoomPermissions(allowPlayersToDraw = allow))
    }

    fun exportMapSnapshotPng() {
        val snapshotState = _mapCanvasState.value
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
            _mapCanvasState.value = _mapCanvasState.value.copy(lastExportStatus = status)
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
}
