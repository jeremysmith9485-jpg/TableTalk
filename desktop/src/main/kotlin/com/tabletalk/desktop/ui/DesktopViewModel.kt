package com.tabletalk.desktop.ui

import com.tabletalk.app.model.AudioFidelityMode
import com.tabletalk.app.model.BufferProfile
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
import com.tabletalk.app.model.PeerRole
import com.tabletalk.app.model.ProcessingMode
import com.tabletalk.app.model.RoomPermissions
import com.tabletalk.app.model.VectorStroke
import com.tabletalk.app.model.VocalProfile
import com.tabletalk.app.model.VoipMeshUiState
import com.tabletalk.app.network.VideoFrameSnapshot
import com.tabletalk.app.network.VoipMeshCoordinator
import com.tabletalk.app.vision.CameraDeviceOption
import com.tabletalk.app.vision.MapCamCalibrationConfig
import com.tabletalk.desktop.audio.AudioEndpointEntry
import com.tabletalk.desktop.audio.DesktopAudioConfig
import com.tabletalk.desktop.audio.DesktopAudioEngine
import com.tabletalk.desktop.data.DesktopPreferences
import com.tabletalk.desktop.network.DesktopWebRtcEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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

    init {
        engine.sharedTableClient.voipSignalingListener = voipCoordinator
        desktopWebRtcEngine.onPeerAudioLevel = voipCoordinator::updatePeerAudioLevel
        desktopWebRtcEngine.onNetworkQualitySample = { sample ->
            val dec = voipCoordinator.reportNetworkQuality(sample)
            if (!dec.videoActive || voipState.value.audioOnlySaver || !voipState.value.localCameraEnabled) {
                desktopWebRtcEngine.setLocalCameraRunning(false)
            }
        }
        scope.launch {
            voipState.collect { voip ->
                if ((voip.localRole == PeerRole.MAP_CAM || voip.mapCamStreaming || voip.mapCamPeerId != null) &&
                    !_mapCanvasState.value.quickMapInitialized
                ) {
                    _mapCanvasState.value = _mapCanvasState.value.copy(
                        backgroundMode = MapBackgroundMode.CAMERA_FEED,
                    )
                }
            }
        }
    }

    val voipState: StateFlow<VoipMeshUiState> = voipCoordinator.state
    val videoFrames: StateFlow<Map<String, VideoFrameSnapshot>> = desktopWebRtcEngine.videoFrames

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

    fun startAmplifier() {
        engine.start(_settings.value, _desktopConfig.value)
    }

    fun stopAmplifier() {
        engine.stop()
    }

    fun toggleEngine() {
        if (telemetry.value.isRunning) stopAmplifier() else startAmplifier()
    }

    fun toggleMuteOrEngine() = toggleEngine()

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
        val next = s.copy(captureSource = CaptureSource.REMOTE_TABLE)
        updateSettings(next)
        engine.sharedTableClient.joinTable(
            serverOrigin = next.serverOrigin,
            roomCode = roomCode,
            guestName = next.userName,
            headphoneLabel = telemetry.value.activeOutputLabel,
        )
        if (!telemetry.value.isRunning) startAmplifier()
    }

    fun leaveSharedTable() {
        _calibratingMapCam.value = false
        desktopWebRtcEngine.setMapCameraRunning(false)
        voipCoordinator.setMapCamSharing(false)
        leaveVoiceCall()
        engine.sharedTableClient.leaveRoom()
        if (_settings.value.captureSource == CaptureSource.REMOTE_TABLE) {
            updateSettings(_settings.value.copy(captureSource = CaptureSource.PHONE_MIC))
        }
    }

    fun joinAsDedicatedMapCam(roomCode: String) {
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
        val next = !voipState.value.mapCamStreaming
        if (next) {
            refreshMapCamDevices()
            desktopWebRtcEngine.updateMapCamConfig(_mapCamConfig.value)
            desktopWebRtcEngine.setMapCameraRunning(true)
            voipCoordinator.setMapCamSharing(true, _mapCamConfig.value.targetFps)
            _mapCanvasState.value = _mapCanvasState.value.copy(backgroundMode = MapBackgroundMode.CAMERA_FEED)
        } else {
            voipCoordinator.setMapCamSharing(false, _mapCamConfig.value.targetFps)
            if (!_calibratingMapCam.value) {
                desktopWebRtcEngine.setMapCameraRunning(false)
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
        val voip = voipState.value
        val allowed = MapWhiteboardEngine.canDraw(
            inRoom = sharedTable.value.room != null,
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
        val voip = voipState.value
        _mapCanvasState.value = MapWhiteboardEngine.commitStroke(
            state = _mapCanvasState.value,
            stroke = stroke,
            inRoom = sharedTable.value.room != null,
            localRole = voip.localRole,
            allowPlayersToDraw = voip.permissions.allowPlayersToDraw,
        ).copy(lastExportStatus = null)
    }

    fun eraseMapStroke(strokeId: String) {
        val voip = voipState.value
        val shared = sharedTable.value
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
        val voip = voipState.value
        val shared = sharedTable.value
        _mapCanvasState.value = MapWhiteboardEngine.undo(
            state = _mapCanvasState.value,
            inRoom = shared.room != null,
            localPeerId = shared.myClientId,
            localRole = voip.localRole,
            allowPlayersToDraw = voip.permissions.allowPlayersToDraw,
        ).copy(lastExportStatus = null)
    }

    fun redoMapInk() {
        val voip = voipState.value
        val shared = sharedTable.value
        _mapCanvasState.value = MapWhiteboardEngine.redo(
            state = _mapCanvasState.value,
            inRoom = shared.room != null,
            localPeerId = shared.myClientId,
            localRole = voip.localRole,
            allowPlayersToDraw = voip.permissions.allowPlayersToDraw,
        ).copy(lastExportStatus = null)
    }

    fun clearMapInk() {
        val voip = voipState.value
        val shared = sharedTable.value
        _mapCanvasState.value = MapWhiteboardEngine.clearInk(
            state = _mapCanvasState.value,
            inRoom = shared.room != null,
            localPeerId = shared.myClientId,
            localRole = voip.localRole,
            allowPlayersToDraw = voip.permissions.allowPlayersToDraw,
        ).copy(lastExportStatus = null)
    }

    fun setAllowPlayersToDraw(allow: Boolean) {
        voipCoordinator.setRoomPermissions(RoomPermissions(allowPlayersToDraw = allow))
    }

    fun exportMapSnapshotPng() {
        val snapshotState = _mapCanvasState.value
        val camSnap = videoFrames.value["map_local"] ?: videoFrames.value["map"]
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
            _mapCanvasState.value = _mapCanvasState.value.copy(lastExportStatus = status)
        }
    }

    private fun refreshMapCamDevices() {
        val cams = desktopWebRtcEngine.availableCameras()
        _availableCameras.value = cams
        val current = _mapCamConfig.value
        val validCurrent = cams.any { it.id == current.cameraId }
        if (!validCurrent && cams.isNotEmpty()) {
            val preferred = cams.first()
            val saved = _mapCamPresets.value[preferred.id]
            val resolved = saved ?: current.copy(cameraId = preferred.id)
            _mapCamConfig.value = resolved
            desktopWebRtcEngine.updateMapCamConfig(resolved)
        } else {
            desktopWebRtcEngine.updateMapCamConfig(current)
        }
    }

    fun toggleListenerMute() {
        engine.sharedTableClient.setListenerMuted(!sharedTable.value.isListenerMuted)
    }

    fun joinVoiceCall() {
        val cur = _settings.value
        val next = cur.copy(
            captureSource = CaptureSource.PHONE_MIC,
            voipActive = true,
        )
        updateSettings(next)
        if (!telemetry.value.isRunning) {
            startAmplifier()
        }
        voipCoordinator.joinVoiceCall()
    }

    fun leaveVoiceCall() {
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

    fun dispose() {
        desktopWebRtcEngine.setMapCameraRunning(false)
        voipCoordinator.leaveVoiceCall()
        desktopWebRtcEngine.release()
        engine.release()
        scope.cancel()
    }
}
