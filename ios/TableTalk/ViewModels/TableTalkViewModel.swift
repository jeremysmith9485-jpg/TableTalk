import AVFoundation
import Combine
import CoreImage
import Foundation
import ImageIO
import UniformTypeIdentifiers
#if os(iOS)
import UIKit
#elseif os(macOS)
import AppKit
#endif

@MainActor
final class TableTalkViewModel: ObservableObject {
    @Published var settings: DspSettings
    @Published var telemetry = AudioTelemetry()
    @Published var spectrumBins: [Float] = [Float](repeating: 0, count: 24)
    @Published var joinRoomCode: String = ""
    @Published var errorBanner: String? = nil

    #if os(macOS)
    @Published var macInputDevices: [TableTalkMacDeviceObjC] = []
    @Published var macOutputDevices: [TableTalkMacDeviceObjC] = []
    @Published var selectedMacInputId: UInt32 = 0 {
        didSet {
            if oldValue != selectedMacInputId && telemetry.isRunning {
                restartEngineIfRunning()
            }
        }
    }
    @Published var selectedMacOutputId: UInt32 = 0 {
        didSet {
            if oldValue != selectedMacOutputId && telemetry.isRunning {
                restartEngineIfRunning()
            }
        }
    }
    @Published var macHogMode: Bool = false {
        didSet {
            if oldValue != macHogMode && telemetry.isRunning {
                restartEngineIfRunning()
            }
        }
    }
    let bridge = TableTalkMacBridge()
    #else
    let bridge = TableTalkEngineBridge()
    #endif
    let jitterBuffer = RemoteJitterBuffer()
    let sharedTableClient: SharedTableClient
    let appleWebRtcEngine: AppleWebRtcEngine
    let voipCoordinator: VoipMeshCoordinator
    let mapSyncChannel = MapSyncChannel()
    @Published private(set) var voipState = VoipMeshUiState()
    @Published private(set) var videoFrames: [String: CGImage] = [:]
    @Published private(set) var availableCameras: [CameraDeviceOption] = []
    @Published private(set) var localMapCamActive: Bool = false
    @Published var mapCamError: String? = nil
    @Published private(set) var mapCamPresets: [String: MapCamCalibrationConfig] = MapCamPresetStore.loadPresets()
    @Published var mapCamConfig: MapCamCalibrationConfig = MapCamPresetStore.loadPresets().values.first ?? MapCamCalibrationConfig()
    @Published var calibratingMapCam: Bool = false
    @Published var mapCanvasState = MapCanvasState()
    @Published var showQuickMapSetup: Bool = false

    let characterSheetStore = CharacterSheetStore()
    private let sheetWarper = ApplePerspectiveWarper()
    @Published private(set) var sheetLibrary: CharacterSheetLibrary
    @Published var sheetScannerDraft: AppleSheetScannerDraft? = nil
    @Published private(set) var sheetDraftPreviewImage: CGImage? = nil
    @Published var sheetScannerCameraOpen: Bool = false
    @Published private(set) var sheetScannerProcessing: Bool = false
    @Published private(set) var sheetStatusMessage: String? = nil
    private let sheetInkHistory = SheetInkHistory()
    @Published private(set) var activeSheetInkPage: SheetInkPage = SheetInkPage(pageId: "")
    @Published var sheetToolbarState = SheetCanvasToolbarState()
    private var sheetPreviewTask: Task<Void, Never>? = nil
    private var sheetEraseSnapshot: SheetInkPage? = nil
    private var sheetEraseMutated: Bool = false

    let notesStore = NotesStore()
    private let noteSketchHistory = SheetInkHistory()
    @Published private(set) var notesState: NotesWorkspaceState
    @Published var notesSearchQuery: String = ""
    @Published var noteSketchTool: SheetInkTool = .pen
    @Published var noteSketchPenColor: UInt64 = SheetInkPalette.penSwatches[0].argb
    @Published var noteSketchHighlighterColor: UInt64 = SheetInkPalette.highlighterSwatches[0].argb
    @Published private(set) var canUndoNoteSketch: Bool = false
    @Published private(set) var canRedoNoteSketch: Bool = false
    private var noteEraseSnapshot: SheetInkPage? = nil
    private var noteEraseMutated: Bool = false

    @Published var floatingMiniSheet = FloatingMiniSheetState()
    @Published private(set) var pinnedSheetInkPage = SheetInkPage(pageId: "")
    @Published private(set) var restoredZoomCrop: SavedZoomCrop? = nil
    @Published private(set) var restoredZoomCropSeq: Int = 0
    @Published var activeWorkspace: TableWorkspace = .callAndMap {
        didSet {
            if oldValue != activeWorkspace {
                UserDefaults.standard.set(activeWorkspace.rawValue, forKey: lastWorkspaceKey)
            }
        }
    }
    @Published var spaceHoldToPoint: Bool = false
    @Published private(set) var pushToTalkPressed: Bool = false
    @Published private(set) var sessionBanner: SessionBannerEvent? = nil
    private var pinnedEraseSnapshot: SheetInkPage? = nil
    private var pinnedEraseMutated: Bool = false

    #if os(iOS)
    private var previousBrightnessBeforeMapCam: CGFloat? = nil
    #endif

    private let settingsKey = "tabletalk_ios_dsp_settings_v1"
    private let lastWorkspaceKey = "tabletalk_ios_last_workspace_v1"
    private let sessionEventDiffer = SessionEventDiffer()
    private var bannerDismissTask: Task<Void, Never>? = nil
    private var pendingAutoJoinVoice: Bool = false
    private var telemetryTimer: Timer?
    private var meterScratch = [Float](repeating: 0, count: 4096)
    private var jitterScratch = [Float](repeating: 0, count: 4096)
    private var cancellables = Set<AnyCancellable>()
    private var preKaraokeSnapshot: DspSettings? = nil
    private var lastObservedRemoteMapCamPeerId: String? = nil

    init() {
        if let data = UserDefaults.standard.data(forKey: settingsKey),
           let decoded = try? JSONDecoder().decode(DspSettings.self, from: data) {
            self.settings = decoded
        } else {
            self.settings = DspSettings()
        }
        if let savedWs = UserDefaults.standard.string(forKey: lastWorkspaceKey),
           let parsedWs = TableWorkspace(rawValue: savedWs) {
            self.activeWorkspace = parsedWs
        } else {
            self.activeWorkspace = .callAndMap
        }
        let initialLib = characterSheetStore.loadLibrary()
        self.sheetLibrary = initialLib
        if let ch = initialLib.activeCharacter, let pg = initialLib.activePage {
            self.activeSheetInkPage = characterSheetStore.loadInkPage(characterId: ch.id, page: pg)
        }
        self.notesState = notesStore.loadWorkspace()

        let engineBridge = bridge
        weak var weakBridge = bridge
        self.sharedTableClient = SharedTableClient(
            jitterBuffer: jitterBuffer,
            localSampleRateProvider: {
                let sr = Int(weakBridge?.readTelemetry().sampleRate ?? 48000)
                return sr > 0 ? sr : 48000
            }
        )

        let rtcEngine = AppleWebRtcEngine(
            popNearEndTx: { dst, maxCount in
                engineBridge.popVoipNearEndTx(dst, maxCount: maxCount)
            },
            pushFarEndRx: { src, count in
                engineBridge.pushVoipFarEndSamples(src, count: count)
            }
        )
        self.appleWebRtcEngine = rtcEngine

        let coordinator = VoipMeshCoordinator(
            signaling: self.sharedTableClient,
            engineFactory: rtcEngine
        )
        self.voipCoordinator = coordinator
        self.sharedTableClient.voipSignalingListener = coordinator
        coordinator.dataChannelListener = self.mapSyncChannel
        self.mapSyncChannel.transport = coordinator
        rtcEngine.onPeerAudioLevel = { [weak coordinator] peerId, db in
            coordinator?.updatePeerAudioLevel(peerId: peerId, rmsDb: db)
        }
        rtcEngine.onVideoFrame = { [weak self] peerId, cgImage in
            Task { @MainActor [weak self] in
                guard let self else { return }
                if let cgImage {
                    self.videoFrames[peerId] = cgImage
                } else {
                    self.videoFrames.removeValue(forKey: peerId)
                }
            }
        }
        rtcEngine.onNetworkQualitySample = { [weak coordinator, weak rtcEngine] sample in
            guard let coordinator else { return }
            let dec = coordinator.reportNetworkQuality(sample)
            let state = coordinator.state
            if !dec.videoActive || state.audioOnlySaver || !state.localCameraEnabled {
                rtcEngine?.setLocalCameraRunning(false)
            }
        }
        rtcEngine.onMapCameraStateChanged = { [weak self] active, errMsg in
            Task { @MainActor [weak self] in
                guard let self else { return }
                self.localMapCamActive = active
                if let errMsg, !errMsg.isEmpty {
                    self.mapCamError = errMsg
                } else if active {
                    self.mapCamError = nil
                }
            }
        }

        coordinator.$state
            .receive(on: DispatchQueue.main)
            .sink { [weak self] next in
                guard let self else { return }
                self.voipState = next
                self.syncMapRoomContext()
                self.syncSharedMapCamState(tableState: self.sharedTableClient.uiState, voip: next)
                self.updateDedicatedScreenBehavior(state: next, cfg: self.mapCamConfig, calibrating: self.calibratingMapCam)
            }
            .store(in: &cancellables)

        self.sharedTableClient.$uiState
            .receive(on: DispatchQueue.main)
            .sink { [weak self] tableState in
                guard let self else { return }
                self.voipCoordinator.setMapSyncActive(tableState.room != nil)
                self.syncMapRoomContext()
                self.syncSharedMapCamState(tableState: tableState, voip: self.voipState)
                let events = self.sessionEventDiffer.diff(room: tableState.room, myClientId: tableState.myClientId)
                if let latest = events.last {
                    self.showSessionBanner(latest)
                }
                if self.pendingAutoJoinVoice && tableState.room != nil {
                    self.pendingAutoJoinVoice = false
                    if self.voipState.localRole != .mapCam {
                        let initialMuted = PushToTalkEngine.resolveInitialCallMute(
                            joinMutedByDefault: self.settings.joinMutedByDefault,
                            pushToTalkEnabled: self.settings.pushToTalkEnabled,
                            localRole: self.voipState.localRole
                        )
                        self.joinVoiceCall(startMuted: initialMuted)
                    }
                }
                self.objectWillChange.send()
            }
            .store(in: &cancellables)

        self.mapSyncChannel.$state
            .receive(on: DispatchQueue.main)
            .sink { [weak self] nextCanvas in
                self?.mapCanvasState = nextCanvas
            }
            .store(in: &cancellables)

        bridge.onRouteDidChange = { [weak self] in
            Task { @MainActor [weak self] in
                guard let self, self.telemetry.isRunning else { return }
                self.restartEngineIfRunning()
            }
        }

        bridge.onInterruptionEnded = { [weak self] shouldResume in
            Task { @MainActor [weak self] in
                guard let self else { return }
                if shouldResume && !self.telemetry.isRunning {
                    self.startListening()
                }
            }
        }

        #if os(iOS)
        UIApplication.shared.isIdleTimerDisabled = settings.keepScreenOn
        #elseif os(macOS)
        refreshMacDevices()
        #endif
        startTelemetryTimer()
        let rtcForScan = self.appleWebRtcEngine
        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            let cams = rtcForScan.availableCameras()
            Task { @MainActor [weak self] in
                self?.applyScannedMapCameras(cams)
            }
        }
    }

    #if os(macOS)
    func refreshMacDevices() {
        macInputDevices = bridge.availableDevices(forInput: true)
        macOutputDevices = bridge.availableDevices(forInput: false)
    }
    #endif

    deinit {
        telemetryTimer?.invalidate()
        bridge.stop()
    }

    func toggleListening() {
        if telemetry.isRunning {
            stopListening()
        } else {
            startListening()
        }
    }

    func startListening() {
        errorBanner = nil
        if settings.captureSource == .phoneMic {
            #if os(iOS)
            let status = AVAudioSession.sharedInstance().recordPermission
            if status == .undetermined {
                AVAudioSession.sharedInstance().requestRecordPermission { [weak self] granted in
                    Task { @MainActor [weak self] in
                        guard let self else { return }
                        if granted {
                            self.launchCoreAudio()
                        } else {
                            self.errorBanner = "Microphone permission is required for tabletop listening."
                        }
                    }
                }
                return
            } else if status == .denied {
                errorBanner = "Microphone access denied. Enable TableTalk Microphone access in iOS Settings."
                return
            }
            #elseif os(macOS)
            let status = AVCaptureDevice.authorizationStatus(for: .audio)
            if status == .notDetermined {
                AVCaptureDevice.requestAccess(for: .audio) { [weak self] granted in
                    Task { @MainActor [weak self] in
                        guard let self else { return }
                        if granted {
                            self.launchCoreAudio()
                        } else {
                            self.errorBanner = "Microphone permission is required for tabletop listening."
                        }
                    }
                }
                return
            } else if status == .denied || status == .restricted {
                errorBanner = "Microphone access denied. Enable TableTalk Microphone access in System Settings > Privacy & Security."
                return
            }
            #endif
        }
        launchCoreAudio()
    }

    func stopListening() {
        bridge.stop()
        telemetry.isRunning = false
        sharedTableClient.updateHostSettings(settings, streamingActive: false)
    }

    func triggerChime() {
        bridge.triggerChime()
    }

    @discardableResult
    func pushVoipFarEndSamples(_ samples: [Float], count: Int? = nil) -> UInt32 {
        let n = min(count ?? samples.count, samples.count)
        guard n > 0 else { return 0 }
        return samples.withUnsafeBufferPointer { buf in
            guard let base = buf.baseAddress else { return 0 }
            return bridge.pushVoipFarEndSamples(base, count: UInt32(n))
        }
    }

    func popVoipNearEndTx(into destination: inout [Float], maxCount: Int? = nil) -> Int {
        let n = min(maxCount ?? destination.count, destination.count)
        guard n > 0 else { return 0 }
        return Int(destination.withUnsafeMutableBufferPointer { buf -> UInt32 in
            guard let base = buf.baseAddress else { return 0 }
            return bridge.popVoipNearEndTx(base, maxCount: UInt32(n))
        })
    }

    func syncAncDelayToHardware() {
        let measuredMs = (telemetry.inputLatencyMs + telemetry.outputLatencyMs + telemetry.ioBufferMs)
            .clamped(to: 0.0...25.0)
        let snapped = (measuredMs * 2.0).rounded() / 2.0
        updateSettings { s in
            s.ancEnabled = true
            s.ancDelayMs = snapped
        }
    }

    func updateSettings(_ mutate: (inout DspSettings) -> Void, requiresRestart: Bool = false) {
        let oldSource = settings.captureSource
        let oldKaraoke = (settings.processingMode == .karaoke)
        mutate(&settings)
        let karaokeChanged = oldKaraoke != (settings.processingMode == .karaoke)
        persistSettings()
        #if os(iOS)
        UIApplication.shared.isIdleTimerDisabled = settings.keepScreenOn
        #endif

        if telemetry.isRunning {
            #if os(iOS)
            let needPermissionFlow = (oldSource != settings.captureSource && settings.captureSource == .phoneMic && AVAudioSession.sharedInstance().recordPermission != .granted)
            #else
            let needPermissionFlow = (oldSource != settings.captureSource && settings.captureSource == .phoneMic && AVCaptureDevice.authorizationStatus(for: .audio) != .authorized)
            #endif
            if requiresRestart || karaokeChanged || needPermissionFlow {
                if oldSource != settings.captureSource && settings.captureSource == .phoneMic {
                    startListening()
                } else {
                    launchCoreAudio()
                }
            } else {
                bridge.updateParams(makeParamsObjC())
            }
            sharedTableClient.updateHostSettings(settings, streamingActive: true)
        }
    }

    func toggleKaraokeMode() {
        if settings.processingMode == .karaoke {
            let prev = preKaraokeSnapshot
            preKaraokeSnapshot = nil
            updateSettings { s in
                s.processingMode = prev?.processingMode ?? .lowLatency
                s.fidelityMode = prev?.fidelityMode ?? .speechFast
                s.vocalProfile = prev?.vocalProfile ?? .conference
                s.eqGains = prev?.eqGains ?? VocalProfile.conference.gainsDb
                s.micGainDb = prev?.micGainDb ?? 12.0
                s.voiceGainDb = prev?.voiceGainDb ?? 10.0
                s.compressorPercent = prev?.compressorPercent ?? 40
            }
        } else {
            preKaraokeSnapshot = settings
            updateSettings { s in
                if s.captureSource != .remoteTable {
                    s.captureSource = .phoneMic
                }
                s.processingMode = .karaoke
                s.fidelityMode = .hifiStereo
                s.vocalProfile = .flat
                s.eqGains = VocalProfile.flat.gainsDb
                s.micGainDb = 0.0
                s.voiceGainDb = 4.0
                s.compressorPercent = 0
                s.bufferProfile = .ultra1x
            }
        }
    }

    func selectVocalProfile(_ profile: VocalProfile) {
        updateSettings { s in
            s.vocalProfile = profile
            if profile != .custom {
                s.eqGains = profile.gainsDb
                if !s.perEarEqEnabled {
                    s.rightEqGains = profile.gainsDb
                }
            }
        }
    }

    func setEqBand(index: Int, gainDb: Float) {
        guard index >= 0 && index < 6 else { return }
        updateSettings { s in
            var copy = s.eqGains
            if copy.count != 6 { copy = VocalProfile.conference.gainsDb }
            copy[index] = gainDb
            s.eqGains = copy
            if !s.perEarEqEnabled {
                s.rightEqGains = copy
            }
            s.vocalProfile = .custom
        }
    }

    func setRightEqBand(index: Int, gainDb: Float) {
        guard index >= 0 && index < 6 else { return }
        updateSettings { s in
            var copy = s.rightEqGains
            if copy.count != 6 { copy = s.eqGains }
            copy[index] = gainDb
            s.rightEqGains = copy
            s.perEarEqEnabled = true
        }
    }

    func dismissSessionBanner() {
        bannerDismissTask?.cancel()
        bannerDismissTask = nil
        sessionBanner = nil
    }

    private func showSessionBanner(_ event: SessionBannerEvent) {
        sessionBanner = event
        bannerDismissTask?.cancel()
        bannerDismissTask = Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: 3_200_000_000)
            guard !Task.isCancelled else { return }
            if self?.sessionBanner?.id == event.id {
                self?.sessionBanner = nil
            }
        }
    }

    func hostSharedTable() {
        pendingAutoJoinVoice = true
        sharedTableClient.hostTable(
            serverOrigin: settings.serverOrigin,
            hostName: settings.userName,
            headphoneLabel: telemetry.activeOutputRouteLabel,
            settings: settings
        )
    }

    func joinSharedTable() {
        pendingAutoJoinVoice = true
        sharedTableClient.joinTable(
            serverOrigin: settings.serverOrigin,
            roomCode: joinRoomCode,
            guestName: settings.userName,
            headphoneLabel: telemetry.activeOutputRouteLabel
        )
    }

    func leaveSharedTable() {
        pendingAutoJoinVoice = false
        pushToTalkPressed = false
        sessionEventDiffer.reset()
        dismissSessionBanner()
        calibratingMapCam = false
        appleWebRtcEngine.setMapCameraRunning(false)
        voipCoordinator.setMapCamSharing(false)
        voipCoordinator.setMapSyncActive(false)
        mapSyncChannel.resetRoomSession()
        leaveVoiceCall()
        sharedTableClient.leaveRoom()
        if settings.captureSource == .remoteTable {
            updateSettings { $0.captureSource = .phoneMic }
        }
        updateDedicatedScreenBehavior(state: voipState, cfg: mapCamConfig, calibrating: false)
    }

    func joinAsDedicatedMapCam() {
        pendingAutoJoinVoice = false
        pushToTalkPressed = false
        let code = joinRoomCode.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        guard code.count == 4 else {
            errorBanner = "Enter a 4-character table room code."
            return
        }
        withCameraPermission { [weak self] in
            guard let self else { return }
            self.refreshMapCamDevices()
            self.leaveVoiceCall()
            if self.telemetry.isRunning {
                self.stopListening()
            }
            if self.settings.captureSource == .remoteTable {
                self.updateSettings { $0.captureSource = .phoneMic }
            }
            let camName = self.settings.userName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                ? "Map Cam"
                : self.settings.userName
            self.appleWebRtcEngine.updateMapCamConfig(self.mapCamConfig)
            self.voipCoordinator.setMapTargetFps(self.mapCamConfig.targetFps)
            self.appleWebRtcEngine.setMapCameraRunning(true)
            self.sharedTableClient.joinAsMapCam(
                serverOrigin: self.settings.serverOrigin,
                roomCode: code,
                camName: camName
            )
        }
    }

    func updateMapCamConfig(_ config: MapCamCalibrationConfig) {
        let clamped = config.clamped()
        mapCamConfig = clamped
        appleWebRtcEngine.updateMapCamConfig(clamped)
        voipCoordinator.setMapTargetFps(clamped.targetFps)
        updateDedicatedScreenBehavior(state: voipState, cfg: clamped, calibrating: calibratingMapCam)
    }

    func saveMapCamPreset() {
        let cfg = mapCamConfig.clamped()
        mapCamPresets[cfg.cameraId] = cfg
        MapCamPresetStore.savePresets(mapCamPresets)
    }

    func selectMapCamera(_ cameraId: String) {
        let next = mapCamPresets[cameraId] ?? MapCamCalibrationConfig(
            cameraId: cameraId,
            corners: mapCamConfig.corners,
            aspectPreset: mapCamConfig.aspectPreset,
            quarterTurns: mapCamConfig.quarterTurns,
            focusExposureLocked: mapCamConfig.focusExposureLocked,
            targetFps: mapCamConfig.targetFps,
            targetMaxDim: mapCamConfig.targetMaxDim,
            dimScreenWhenDedicated: mapCamConfig.dimScreenWhenDedicated,
            lockLandscape: mapCamConfig.lockLandscape
        )
        updateMapCamConfig(next)
    }

    func setCalibratingMapCam(_ open: Bool) {
        if open {
            withCameraPermission { [weak self] in
                guard let self else { return }
                self.calibratingMapCam = true
                self.refreshMapCamDevices()
                self.appleWebRtcEngine.updateMapCamConfig(self.mapCamConfig)
                self.appleWebRtcEngine.setMapCameraRunning(true)
                self.updateDedicatedScreenBehavior(state: self.voipState, cfg: self.mapCamConfig, calibrating: true)
            }
        } else {
            calibratingMapCam = false
            if !voipState.mapCamStreaming && voipState.localRole != .mapCam {
                appleWebRtcEngine.setMapCameraRunning(false)
            }
            updateDedicatedScreenBehavior(state: voipState, cfg: mapCamConfig, calibrating: false)
        }
    }

    func toggleMapCamSharing() {
        if voipState.localRole == .mapCam {
            toggleMapCamRole()
            return
        }
        let currentlyActive = localMapCamActive || voipState.mapCamStreaming
        if !currentlyActive {
            withCameraPermission { [weak self] in
                guard let self else { return }
                self.refreshMapCamDevices()
                self.appleWebRtcEngine.updateMapCamConfig(self.mapCamConfig)
                self.appleWebRtcEngine.setMapCameraRunning(true)
                self.mapSyncChannel.setBackgroundMode(.cameraFeed)
                self.showQuickMapSetup = false
                if self.sharedTableClient.uiState.room != nil {
                    self.voipCoordinator.setMapCamSharing(true, targetFps: self.mapCamConfig.targetFps)
                }
            }
        } else {
            if sharedTableClient.uiState.room != nil {
                voipCoordinator.setMapCamSharing(false, targetFps: mapCamConfig.targetFps)
            }
            calibratingMapCam = false
            appleWebRtcEngine.setMapCameraRunning(false)
        }
    }

    private func syncSharedMapCamState(tableState: SharedTableUiState, voip: VoipMeshUiState) {
        let room = tableState.room
        let myId = tableState.myClientId
        let remoteBroadcaster: String? = {
            guard let camId = room?.mapCamPeerId, !camId.isEmpty, camId != myId else { return nil }
            return camId
        }()
        if let remoteBroadcaster {
            if localMapCamActive && voip.localRole != .mapCam {
                calibratingMapCam = false
                appleWebRtcEngine.setMapCameraRunning(false)
            }
            if remoteBroadcaster != lastObservedRemoteMapCamPeerId || !mapCanvasState.quickMapInitialized {
                mapSyncChannel.showSharedCameraFeedLocally()
            }
            lastObservedRemoteMapCamPeerId = remoteBroadcaster
        } else {
            lastObservedRemoteMapCamPeerId = nil
            if let room,
               tableState.isHost,
               room.mapCamPeerId == nil,
               localMapCamActive,
               voip.localRole != .mapCam,
               !voip.mapCamStreaming {
                voipCoordinator.setMapCamSharing(true, targetFps: mapCamConfig.targetFps)
            }
            if (voip.localRole == .mapCam || voip.mapCamStreaming) && !mapCanvasState.quickMapInitialized {
                mapSyncChannel.showSharedCameraFeedLocally()
            }
        }
    }

    private func syncMapRoomContext() {
        let table = sharedTableClient.uiState
        mapSyncChannel.updateRoomContext(
            inRoom: table.room != nil,
            localPeerId: table.myClientId,
            displayName: settings.userName,
            localRole: voipState.localRole,
            hostPeerId: table.room?.hostId,
            allowPlayersToDraw: voipState.permissions.allowPlayersToDraw
        )
    }

    func applyQuickMap(_ spec: GridSpec) {
        mapSyncChannel.applyQuickMap(spec)
        showQuickMapSetup = false
    }

    func setMapBackgroundMode(_ mode: MapBackgroundMode) {
        mapSyncChannel.setBackgroundMode(mode)
    }

    func updateGridSpec(_ spec: GridSpec) {
        mapSyncChannel.updateGridSpec(spec)
    }

    func selectMapCell(_ cell: GridCell?) {
        mapSyncChannel.selectCell(cell)
    }

    func selectMapTool(_ tool: MapTool) {
        mapSyncChannel.selectTool(tool)
    }

    func selectMapColor(_ colorArgb: UInt64) {
        mapSyncChannel.selectColor(colorArgb)
    }

    func cycleMapStrokeWidth() {
        mapSyncChannel.cycleStrokeWidth()
    }

    func toggleMapSnapToGrid() {
        mapSyncChannel.toggleSnapToGrid()
    }

    func commitMapStroke(_ stroke: VectorStroke) {
        mapSyncChannel.commitStroke(stroke)
    }

    func eraseMapStroke(_ strokeId: String) {
        mapSyncChannel.eraseStroke(strokeId)
    }

    func undoMapInk() {
        mapSyncChannel.undo()
    }

    func redoMapInk() {
        mapSyncChannel.redo()
    }

    func clearMapInk() {
        mapSyncChannel.clearInk()
    }

    func publishLocalPointer(_ pt: NormalizedPoint, active: Bool) {
        mapSyncChannel.publishLocalPointer(x: pt.x, y: pt.y, active: active)
    }

    func emitMapPing(_ pt: NormalizedPoint) {
        mapSyncChannel.publishPing(x: pt.x, y: pt.y)
    }

    func pruneMapEphemeral(nowMs: Int64) {
        mapSyncChannel.pruneExpired(nowMs: nowMs)
    }

    func setAllowPlayersToDraw(_ allow: Bool) {
        voipCoordinator.setRoomPermissions(RoomPermissions(allowPlayersToDraw: allow))
    }

    func exportMapSnapshotPng() {
        let snapshotState = mapCanvasState
        let table = sharedTableClient.uiState
        let camCg = MapCamFrameResolver.resolve(
            inRoom: table.room != nil,
            localPeerId: table.myClientId,
            room: table.room,
            voipState: voipState,
            localMapCamActive: localMapCamActive,
            videoFrames: videoFrames
        ).activeFrame
        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            let status = Self.renderAndSavePngSnapshot(state: snapshotState, cameraCg: camCg)
            DispatchQueue.main.async {
                self?.mapSyncChannel.setExportStatus(status)
            }
        }
    }

    private static func renderAndSavePngSnapshot(state: MapCanvasState, cameraCg: CGImage?) -> String {
        let camAspect: CGFloat = {
            if let cameraCg, cameraCg.height > 0 {
                return CGFloat(cameraCg.width) / CGFloat(cameraCg.height)
            }
            return 16.0 / 9.0
        }()
        let aspect = MapGridEngine.boardAspectRatio(spec: state.gridSpec, mode: state.backgroundMode, cameraAspect: camAspect)
        let w = aspect >= 1.0 ? 1280 : max(128, Int((1280.0 * aspect).rounded()))
        let h = aspect >= 1.0 ? max(128, Int((1280.0 / aspect).rounded())) : 1280
        let cs = CGColorSpaceCreateDeviceRGB()
        let bitmapInfo = CGBitmapInfo.byteOrder32Big.rawValue | CGImageAlphaInfo.premultipliedLast.rawValue
        guard let ctx = CGContext(
            data: nil,
            width: w,
            height: h,
            bitsPerComponent: 8,
            bytesPerRow: w * 4,
            space: cs,
            bitmapInfo: bitmapInfo
        ) else {
            return "PNG export failed: bitmap context unavailable"
        }

        let rect = CGRect(x: 0, y: 0, width: w, height: h)
        if state.backgroundMode == .cameraFeed, let cameraCg {
            ctx.draw(cameraCg, in: rect)
            ctx.translateBy(x: 0, y: CGFloat(h))
            ctx.scaleBy(x: 1, y: -1)
        } else {
            ctx.translateBy(x: 0, y: CGFloat(h))
            ctx.scaleBy(x: 1, y: -1)
            let bg = state.backgroundMode == .cameraFeed ? 0xFF111827 : state.gridSpec.canvasTheme.backgroundArgb
            ctx.setFillColor(cgColor(argb: bg, alphaOverride: 1.0, space: cs))
            ctx.fill(rect)
        }

        let spec = state.gridSpec.clamped()
        if state.backgroundMode == .whiteboardGrid || spec.showOverCamera {
            ctx.setStrokeColor(cgColor(argb: spec.lineColorArgb, alphaOverride: CGFloat(spec.opacity), space: cs))
            ctx.setLineWidth(1.5)
            if spec.type == .square {
                for c in 0...spec.columns {
                    let x = (CGFloat(c) / CGFloat(spec.columns)) * CGFloat(w)
                    ctx.move(to: CGPoint(x: x, y: 0))
                    ctx.addLine(to: CGPoint(x: x, y: CGFloat(h)))
                }
                for r in 0...spec.rows {
                    let y = (CGFloat(r) / CGFloat(spec.rows)) * CGFloat(h)
                    ctx.move(to: CGPoint(x: 0, y: y))
                    ctx.addLine(to: CGPoint(x: CGFloat(w), y: y))
                }
                ctx.strokePath()
            } else {
                for r in 0..<spec.rows {
                    for c in 0..<spec.columns {
                        let verts = MapGridEngine.hexVerticesNormalized(cell: GridCell(col: c, row: r), spec: spec)
                        ctx.move(to: CGPoint(x: CGFloat(verts[0].x) * CGFloat(w), y: CGFloat(verts[0].y) * CGFloat(h)))
                        for i in 1..<verts.count {
                            ctx.addLine(to: CGPoint(x: CGFloat(verts[i].x) * CGFloat(w), y: CGFloat(verts[i].y) * CGFloat(h)))
                        }
                        ctx.closePath()
                    }
                }
                ctx.strokePath()
            }
        }

        ctx.setLineCap(.round)
        ctx.setLineJoin(.round)
        for stroke in state.strokes where !stroke.points.isEmpty {
            let lineW = max(2.0, CGFloat(stroke.widthNorm) * CGFloat(min(w, h)))
            let strokeCg = cgColor(argb: stroke.colorArgb, alphaOverride: 1.0, space: cs)
            let fillCg = cgColor(argb: stroke.colorArgb, alphaOverride: 0.22, space: cs)
            ctx.setStrokeColor(strokeCg)
            ctx.setFillColor(fillCg)
            ctx.setLineWidth(lineW)
            switch stroke.kind {
            case .freehand, .line:
                if stroke.points.count == 1 {
                    let p = stroke.points[0]
                    ctx.setFillColor(strokeCg)
                    ctx.fillEllipse(in: CGRect(
                        x: CGFloat(p.x) * CGFloat(w) - lineW * 0.5,
                        y: CGFloat(p.y) * CGFloat(h) - lineW * 0.5,
                        width: lineW,
                        height: lineW
                    ))
                } else {
                    ctx.move(to: CGPoint(x: CGFloat(stroke.points[0].x) * CGFloat(w), y: CGFloat(stroke.points[0].y) * CGFloat(h)))
                    for p in stroke.points.dropFirst() {
                        ctx.addLine(to: CGPoint(x: CGFloat(p.x) * CGFloat(w), y: CGFloat(p.y) * CGFloat(h)))
                    }
                    ctx.strokePath()
                }
            case .circleAoe:
                guard let c = stroke.points.first, let e = stroke.points.last else { continue }
                let cx = CGFloat(c.x) * CGFloat(w)
                let cy = CGFloat(c.y) * CGFloat(h)
                let r = hypot(CGFloat(e.x) * CGFloat(w) - cx, CGFloat(e.y) * CGFloat(h) - cy)
                let oval = CGRect(x: cx - r, y: cy - r, width: r * 2, height: r * 2)
                ctx.fillEllipse(in: oval)
                ctx.strokeEllipse(in: oval)
            case .coneAoe:
                guard stroke.points.count >= 3 else { continue }
                let pts = stroke.points.map { CGPoint(x: CGFloat($0.x) * CGFloat(w), y: CGFloat($0.y) * CGFloat(h)) }
                ctx.beginPath()
                ctx.move(to: pts[0])
                for p in pts.dropFirst() {
                    ctx.addLine(to: p)
                }
                ctx.closePath()
                ctx.drawPath(using: .fillStroke)
            }
        }

        guard let outImage = ctx.makeImage(),
              let docsDir = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first else {
            return "PNG export failed: output path unavailable"
        }
        let folder = docsDir.appendingPathComponent("TableTalkSnapshots", isDirectory: true)
        do {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            let fileName = "tabletalk_map_\(Int64(Date().timeIntervalSince1970 * 1000)).png"
            let outUrl = folder.appendingPathComponent(fileName)
            guard let dest = CGImageDestinationCreateWithURL(outUrl as CFURL, UTType.png.identifier as CFString, 1, nil) else {
                return "PNG export failed: encoder init error"
            }
            CGImageDestinationAddImage(dest, outImage, nil)
            if CGImageDestinationFinalize(dest) {
                return "Saved PNG: \(fileName)"
            }
            return "PNG export failed: write error"
        } catch {
            return "PNG export failed: \(error.localizedDescription)"
        }
    }

    private static func cgColor(argb: UInt64, alphaOverride: CGFloat?, space: CGColorSpace) -> CGColor {
        let a = alphaOverride ?? (CGFloat((argb >> 24) & 0xFF) / 255.0)
        let r = CGFloat((argb >> 16) & 0xFF) / 255.0
        let g = CGFloat((argb >> 8) & 0xFF) / 255.0
        let b = CGFloat(argb & 0xFF) / 255.0
        return CGColor(colorSpace: space, components: [r, g, b, a]) ?? CGColor(gray: 0, alpha: a)
    }

    func refreshMapCamDevices() {
        let cams = appleWebRtcEngine.availableCameras()
        applyScannedMapCameras(cams)
    }

    private func applyScannedMapCameras(_ cams: [CameraDeviceOption]) {
        availableCameras = cams
        let preferBack: Bool
        #if os(iOS)
        preferBack = true
        #else
        preferBack = false
        #endif
        if let pickedId = CameraDeviceRanker.pickPreferredCameraId(
            cams,
            currentCameraId: mapCamConfig.cameraId,
            preferBackFacing: preferBack
        ), pickedId != mapCamConfig.cameraId {
            let resolved = mapCamPresets[pickedId] ?? {
                var c = mapCamConfig
                c.cameraId = pickedId
                return c
            }()
            mapCamConfig = resolved
            appleWebRtcEngine.updateMapCamConfig(resolved)
        } else {
            appleWebRtcEngine.updateMapCamConfig(mapCamConfig)
        }
    }

    private func withCameraPermission(_ block: @escaping () -> Void) {
        let status = AVCaptureDevice.authorizationStatus(for: .video)
        if status == .notDetermined {
            AVCaptureDevice.requestAccess(for: .video) { [weak self] granted in
                Task { @MainActor [weak self] in
                    guard let self else { return }
                    if granted {
                        block()
                    } else {
                        self.errorBanner = "Camera access denied."
                    }
                }
            }
        } else if status == .denied || status == .restricted {
            errorBanner = "Camera access denied. Enable TableTalk Camera permission in Settings."
        } else {
            block()
        }
    }

    private func updateDedicatedScreenBehavior(state: VoipMeshUiState, cfg: MapCamCalibrationConfig, calibrating: Bool) {
        #if os(iOS)
        let isDedicated = state.localRole == .mapCam
        UIApplication.shared.isIdleTimerDisabled = settings.keepScreenOn || isDedicated
        if isDedicated && cfg.dimScreenWhenDedicated && !calibrating {
            if previousBrightnessBeforeMapCam == nil {
                previousBrightnessBeforeMapCam = UIScreen.main.brightness
            }
            UIScreen.main.brightness = 0.08
        } else if let prev = previousBrightnessBeforeMapCam {
            UIScreen.main.brightness = prev
            previousBrightnessBeforeMapCam = nil
        }
        #endif
    }

    func joinVoiceCall(startMuted: Bool? = nil) {
        updateSettings { s in
            s.captureSource = .phoneMic
            s.voipActive = true
        }
        if !telemetry.isRunning {
            startListening()
        }
        let effectiveMuted = startMuted ?? PushToTalkEngine.resolveInitialCallMute(
            joinMutedByDefault: settings.joinMutedByDefault,
            pushToTalkEnabled: settings.pushToTalkEnabled,
            localRole: voipState.localRole
        )
        pushToTalkPressed = false
        voipCoordinator.joinVoiceCall(startMuted: effectiveMuted)
    }

    func leaveVoiceCall() {
        pushToTalkPressed = false
        appleWebRtcEngine.setLocalCameraRunning(false)
        voipCoordinator.setLocalCameraEnabled(false)
        voipCoordinator.leaveVoiceCall()
        videoFrames.removeAll()
        if settings.voipActive {
            updateSettings { $0.voipActive = false }
        }
    }

    func toggleLocalMicMute() {
        voipCoordinator.setLocalMicMuted(!voipState.localMicMuted)
    }

    func setPushToTalkEnabled(_ enabled: Bool) {
        updateSettings { $0.pushToTalkEnabled = enabled }
        pushToTalkPressed = false
        if voipState.inVoiceCall {
            voipCoordinator.setLocalMicMuted(
                PushToTalkEngine.resolveMuteForPttToggle(
                    enablePtt: enabled,
                    currentlyMuted: voipState.localMicMuted,
                    localRole: voipState.localRole
                )
            )
        }
    }

    func setPushToTalkPressed(_ pressed: Bool) {
        if !pressed {
            if pushToTalkPressed {
                pushToTalkPressed = false
                if voipState.inVoiceCall && settings.pushToTalkEnabled {
                    voipCoordinator.setLocalMicMuted(
                        PushToTalkEngine.resolveMuteForPttHold(
                            pressed: false,
                            pushToTalkEnabled: true,
                            inVoiceCall: true,
                            localRole: voipState.localRole,
                            currentMuted: voipState.localMicMuted
                        )
                    )
                }
            }
            return
        }
        guard voipState.inVoiceCall, settings.pushToTalkEnabled, voipState.localRole != .mapCam else { return }
        pushToTalkPressed = true
        voipCoordinator.setLocalMicMuted(
            PushToTalkEngine.resolveMuteForPttHold(
                pressed: true,
                pushToTalkEnabled: true,
                inVoiceCall: true,
                localRole: voipState.localRole,
                currentMuted: voipState.localMicMuted
            )
        )
    }

    func toggleLocalCamera() {
        let next = !voipState.localCameraEnabled
        if next {
            let status = AVCaptureDevice.authorizationStatus(for: .video)
            if status == .notDetermined {
                AVCaptureDevice.requestAccess(for: .video) { [weak self] granted in
                    Task { @MainActor [weak self] in
                        guard let self else { return }
                        if granted {
                            self.voipCoordinator.setLocalCameraEnabled(true)
                            self.appleWebRtcEngine.setLocalCameraRunning(!self.voipState.audioOnlySaver)
                        } else {
                            self.errorBanner = "Camera access denied."
                        }
                    }
                }
                return
            } else if status == .denied || status == .restricted {
                errorBanner = "Camera access denied. Enable TableTalk Camera permission in Settings."
                return
            }
        }
        voipCoordinator.setLocalCameraEnabled(next)
        appleWebRtcEngine.setLocalCameraRunning(next && !voipState.audioOnlySaver)
    }

    func setAudioOnlySaver(_ enabled: Bool) {
        voipCoordinator.setAudioOnlySaver(enabled)
        if enabled {
            appleWebRtcEngine.setLocalCameraRunning(false)
        } else if voipState.localCameraEnabled {
            appleWebRtcEngine.setLocalCameraRunning(true)
        }
    }

    func setPeerVolume(peerId: String, gain: Float) {
        voipCoordinator.setPeerVolume(peerId: peerId, gain: gain)
    }

    func togglePeerLocalMute(peerId: String) {
        let muted = voipState.peers[peerId]?.localMuted ?? false
        voipCoordinator.setPeerLocalMuted(peerId: peerId, muted: !muted)
    }

    func toggleMapCamRole() {
        if voipState.localRole == .mapCam {
            voipCoordinator.setMapCamSharing(false)
            appleWebRtcEngine.setMapCameraRunning(calibratingMapCam)
            voipCoordinator.requestPeerRole(.player)
        } else {
            withCameraPermission { [weak self] in
                guard let self else { return }
                self.refreshMapCamDevices()
                self.leaveVoiceCall()
                if self.telemetry.isRunning { self.stopListening() }
                self.appleWebRtcEngine.updateMapCamConfig(self.mapCamConfig)
                self.voipCoordinator.setMapTargetFps(self.mapCamConfig.targetFps)
                self.appleWebRtcEngine.setMapCameraRunning(true)
                self.voipCoordinator.requestPeerRole(.mapCam)
            }
        }
    }

    private func launchCoreAudio() {
        #if os(macOS)
        bridge.setInputDeviceId(selectedMacInputId, outputDeviceId: selectedMacOutputId, hogMode: macHogMode)
        #endif
        let cfg = TableTalkEngineConfigObjC()
        cfg.sampleRateOverride = Int32(settings.sampleRateOverride)
        cfg.bufferProfile = Int32(settings.bufferProfile.rawValue)
        cfg.manualBufferFrames = 0
        cfg.btRouteProfile = Int32(settings.btRouteProfile.rawValue)
        cfg.micCaptureProfile = Int32(settings.micCaptureProfile.rawValue)
        cfg.lockBuiltInMic = settings.lockBuiltInMic
        cfg.initialParams = makeParamsObjC()

        let ok = bridge.start(withConfig: cfg)
        if !ok {
            errorBanner = "CoreAudio RemoteIO failed to start on the current audio route."
        } else {
            errorBanner = nil
            sharedTableClient.updateHostSettings(settings, streamingActive: true)
        }
    }

    private func restartEngineIfRunning() {
        guard bridge.isRunning() else { return }
        launchCoreAudio()
    }

    private func makeParamsObjC() -> TableTalkDspParamsObjC {
        let p = TableTalkDspParamsObjC()
        p.captureSource = Int32(settings.captureSource.rawValue)
        p.processingMode = Int32(settings.processingMode.rawValue)
        p.fidelityMode = Int32(settings.fidelityMode.rawValue)
        p.micCaptureProfile = Int32(settings.micCaptureProfile.rawValue)
        p.micGainDb = settings.micGainDb
        p.voiceGainDb = settings.voiceGainDb
        p.noiseReductionPercent = Int32(settings.noiseReductionPercent)
        p.compressorPercent = Int32(settings.compressorPercent)
        p.wdrcEnabled = settings.wdrcEnabled
        p.stereoBalancePercent = Int32(settings.stereoBalancePercent)
        let gains = settings.eqGains.count == 6 ? settings.eqGains : VocalProfile.conference.gainsDb
        p.eqGains = gains.map { NSNumber(value: $0) }
        p.perEarEqEnabled = settings.perEarEqEnabled
        let rGains = settings.rightEqGains.count == 6 ? settings.rightEqGains : gains
        p.rightEqGains = rGains.map { NSNumber(value: $0) }
        p.btKeepAwakeCarrier = settings.btKeepAwakeCarrier
        p.zeroBacklogDrain = settings.zeroBacklogDrain
        p.feedbackGuardActive = settings.feedbackGuardOverride || telemetry.isSpeaker
        p.scoMode = (settings.btRouteProfile == .scoVoice) || telemetry.isBtSco
        p.ancEnabled = settings.ancEnabled
        p.ancMode = Int32(settings.ancMode.rawValue)
        p.ancStrengthPercent = Int32(settings.ancStrengthPercent)
        p.ancDelayMs = settings.ancDelayMs
        p.ancPhaseDeg = settings.ancPhaseDeg
        p.ancCutoffHz = settings.ancCutoffHz
        p.ancMuteVoice = settings.ancMuteVoice
        p.ancCalibrated = settings.ancCalibrated
        let ir = settings.ancSecondaryIr.count == 32
            ? settings.ancSecondaryIr
            : [Float(1.0)] + [Float](repeating: 0.0, count: 31)
        p.ancSecondaryIr = ir.map { NSNumber(value: $0) }
        p.neuralVoiceLock = settings.neuralVoiceLock
        p.beamformingEnabled = settings.beamformingEnabled
        p.voipActive = settings.voipActive
        p.speakerphoneAecEnabled = settings.voipActive &&
            settings.voipAecMode.resolveSpeakerphoneAec(headphonesConnected: !telemetry.isSpeaker)
        p.voipMixGainDb = settings.voipMixGainDb
        p.voipLocalMonitorEnabled = settings.voipLocalMonitorEnabled
        return p
    }

    private func startTelemetryTimer() {
        telemetryTimer?.invalidate()
        telemetryTimer = Timer.scheduledTimer(withTimeInterval: 1.0 / 30.0, repeats: true) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.pollAudioLoop()
            }
        }
    }

    private func pollAudioLoop() {
        let previousSpeaker = telemetry.isSpeaker
        let raw = bridge.readTelemetry()
        let lookaheadMs: Float = (settings.processingMode == .neuralFocus) ? 5.33 : 0.0
        let airMs: Float = raw.isBluetooth
            ? (raw.isBtSco ? 32.0 : settings.btRouteProfile.estimatedAirMs)
            : 0.0
        let totalMs = raw.inputLatencyMs + raw.outputLatencyMs + raw.ioBufferMs + lookaheadMs + airMs

        telemetry = AudioTelemetry(
            isRunning: raw.isRunning,
            inputDb: raw.inputDb,
            outputDb: raw.outputDb,
            gateAttenuationDb: raw.gateAttenuationDb,
            noiseFloorDb: raw.noiseFloorDb,
            ancLockDb: raw.ancLockDb,
            compGainReductionDb: raw.compGainReductionDb,
            aecErleDb: raw.aecErleDb,
            aecDoubleTalk: raw.aecDoubleTalk,
            voipAecActive: settings.voipActive &&
                settings.voipAecMode.resolveSpeakerphoneAec(headphonesConnected: !raw.isSpeaker),
            totalLatencyMs: totalMs,
            ioBufferMs: raw.ioBufferMs,
            inputLatencyMs: raw.inputLatencyMs,
            outputLatencyMs: raw.outputLatencyMs,
            dspLookaheadMs: lookaheadMs,
            airLatencyMs: airMs,
            sampleRate: Int(raw.sampleRate),
            bufferFrames: Int(raw.bufferFrames),
            xRunCount: Int(raw.xRunCount),
            isWiredOrUsb: raw.isWiredOrUsb,
            isBluetooth: raw.isBluetooth,
            isBtSco: raw.isBtSco,
            isSpeaker: raw.isSpeaker,
            builtInMicLocked: raw.builtInMicLocked,
            feedbackGuardClamped: raw.feedbackGuardClamped,
            isClipping: raw.isClipping,
            activeOutputRouteLabel: raw.activeOutputRouteLabel,
            activeInputRouteLabel: raw.activeInputRouteLabel
        )

        if raw.isRunning && settings.voipActive && raw.isSpeaker != previousSpeaker {
            bridge.updateParams(makeParamsObjC())
        }

        if raw.isRunning {
            let drained = Int(meterScratch.withUnsafeMutableBufferPointer { buf -> UInt32 in
                guard let base = buf.baseAddress else { return 0 }
                return bridge.drainOutputMono(base, maxCount: 4096)
            })
            if drained > 0 {
                updateSpectrum(samples: meterScratch, count: drained)
                if sharedTableClient.uiState.isHost {
                    sharedTableClient.broadcastMonoSamples(
                        meterScratch,
                        frameCount: drained,
                        sampleRate: Int(raw.sampleRate),
                        codec: settings.streamCodec,
                        lowLatencyFlag: settings.processingMode != .deepDenoise
                    )
                }
            }

            if settings.captureSource == .remoteTable {
                let remoteCount = jitterBuffer.drain(into: &jitterScratch, maxFrames: 4096)
                if remoteCount > 0 {
                    jitterScratch.withUnsafeBufferPointer { buf in
                        if let base = buf.baseAddress {
                            _ = bridge.pushRemoteSamples(base, count: UInt32(remoteCount))
                        }
                    }
                }
            }
        } else if spectrumBins.contains(where: { $0 > 0.01 }) {
            spectrumBins = [Float](repeating: 0, count: 24)
        }
    }

    private func updateSpectrum(samples: [Float], count: Int) {
        let binCount = spectrumBins.count
        let stride = max(1, count / binCount)
        var next = [Float](repeating: 0, count: binCount)
        for b in 0..<binCount {
            let start = b * stride
            let end = min(count, start + stride)
            var peak: Float = 0
            if start < end {
                for i in start..<end {
                    let v = abs(samples[i])
                    if v > peak { peak = v }
                }
            }
            let level = min(1.0, max(0.0, peak * 3.2))
            next[b] = spectrumBins[b] * 0.55 + level * 0.45
        }
        spectrumBins = next
    }

    private func persistSettings() {
        if let data = try? JSONEncoder().encode(settings) {
            UserDefaults.standard.set(data, forKey: settingsKey)
        }
    }

    // MARK: - Phase 4.1 Multi-Page Character Sheet Scanner

    func loadSavedSheetPageCGImage(characterId: String, page: CharacterSheetPage) -> CGImage? {
        characterSheetStore.loadPageCGImage(characterId: characterId, page: page)
    }

    func createCharacter(name: String, subtitle: String = "") {
        let (lib, msg) = characterSheetStore.createCharacter(name: name, subtitle: subtitle)
        applySheetLibraryAndReloadInk(lib)
        sheetStatusMessage = msg
    }

    func renameCharacter(characterId: String, newName: String) {
        let (lib, msg) = characterSheetStore.renameCharacter(characterId: characterId, newName: newName)
        sheetLibrary = lib
        if !msg.isEmpty { sheetStatusMessage = msg }
    }

    func deleteCharacter(_ characterId: String) {
        let (lib, msg) = characterSheetStore.deleteCharacter(characterId: characterId)
        applySheetLibraryAndReloadInk(lib)
        sheetStatusMessage = msg
    }

    func selectCharacter(_ characterId: String) {
        let lib = characterSheetStore.selectCharacter(characterId: characterId)
        applySheetLibraryAndReloadInk(lib)
        sheetStatusMessage = nil
    }

    func selectSheetPage(characterId: String, pageId: String) {
        let lib = characterSheetStore.selectPage(characterId: characterId, pageId: pageId)
        applySheetLibraryAndReloadInk(lib)
        sheetStatusMessage = nil
    }

    func reorderSheetPage(characterId: String, fromIndex: Int, toIndex: Int) {
        let (lib, msg) = characterSheetStore.reorderPage(characterId: characterId, fromIndex: fromIndex, toIndex: toIndex)
        sheetLibrary = lib
        if !msg.isEmpty { sheetStatusMessage = msg }
    }

    func deleteSheetPage(characterId: String, pageId: String) {
        sheetInkHistory.clearPage(pageId)
        let (lib, msg) = characterSheetStore.deletePage(characterId: characterId, pageId: pageId)
        applySheetLibraryAndReloadInk(lib)
        if !msg.isEmpty { sheetStatusMessage = msg }
    }

    func setSheetScannerCameraOpen(_ open: Bool) {
        if open {
            withCameraPermission { [weak self] in
                guard let self else { return }
                self.sheetScannerCameraOpen = true
                self.refreshMapCamDevices()
                self.appleWebRtcEngine.setMapCameraRunning(true)
            }
        } else {
            sheetScannerCameraOpen = false
            if !calibratingMapCam && !voipState.mapCamStreaming && voipState.localRole != .mapCam {
                appleWebRtcEngine.setMapCameraRunning(false)
            }
        }
    }

    func captureSheetFromLiveCamera() {
        guard let cg = videoFrames["map_raw"] ?? videoFrames["local"] else { return }
        setSheetScannerCameraOpen(false)
        openScannerQueue([
            AppleScannerQueueItem(
                label: "Camera Scan",
                image: cg,
                defaultCorners: AppleSheetQuadDefaults.insetSheet,
                defaultEnhanceMode: .cleanPaper,
                defaultAspectPreset: .letterPortrait
            )
        ])
    }

    func importSheetURLs(_ urls: [URL]) {
        guard !urls.isEmpty else { return }
        sheetScannerProcessing = true
        Task { @MainActor [weak self] in
            let items = await Task.detached(priority: .userInitiated) {
                AppleSheetImporter.importURLs(urls)
            }.value
            guard let self else { return }
            self.sheetScannerProcessing = false
            if items.isEmpty {
                self.sheetStatusMessage = "No readable image or PDF pages found."
            } else {
                self.openScannerQueue(items)
            }
        }
    }

    func importSheetImageDatas(_ entries: [(label: String, data: Data)]) {
        guard !entries.isEmpty else { return }
        sheetScannerProcessing = true
        Task { @MainActor [weak self] in
            let queue = await Task.detached(priority: .userInitiated) {
                entries.compactMap { entry in
                    AppleSheetImporter.importImageData(entry.data, label: entry.label)
                }
            }.value
            guard let self else { return }
            self.sheetScannerProcessing = false
            if queue.isEmpty {
                self.sheetStatusMessage = "Unable to decode selected photos."
            } else {
                self.openScannerQueue(queue)
            }
        }
    }

    private func openScannerQueue(_ items: [AppleScannerQueueItem]) {
        guard let first = items.first else { return }
        sheetDraftPreviewImage = nil
        sheetScannerDraft = AppleSheetScannerDraft(
            sourceLabel: first.label,
            sourceImage: first.image,
            corners: first.defaultCorners,
            aspectPreset: first.defaultAspectPreset,
            quarterTurns: 0,
            enhanceMode: first.defaultEnhanceMode,
            previewFlattened: false,
            pendingQueue: Array(items.dropFirst()),
            totalBatchCount: items.count,
            batchIndex: 1
        )
    }

    func updateSheetDraft(_ draft: AppleSheetScannerDraft) {
        sheetScannerDraft = draft
        if draft.previewFlattened {
            scheduleSheetPreview(draft)
        }
    }

    private func scheduleSheetPreview(_ draft: AppleSheetScannerDraft) {
        sheetPreviewTask?.cancel()
        let warper = sheetWarper
        let sourceImg = draft.sourceImage
        let corners = draft.corners
        let aspect = draft.aspectPreset
        let turns = draft.quarterTurns
        let enhance = draft.enhanceMode
        sheetPreviewTask = Task { @MainActor [weak self] in
            let preview = await Task.detached(priority: .userInitiated) {
                let inputCI = CIImage(cgImage: sourceImg)
                return warper.renderCGImage(
                    inputCI,
                    cornersNormalized: corners,
                    targetMaxDim: 900,
                    aspectPreset: aspect,
                    quarterTurns: turns,
                    enhanceMode: enhance
                )
            }.value
            if Task.isCancelled { return }
            guard let self, self.sheetScannerDraft?.previewFlattened == true else { return }
            self.sheetDraftPreviewImage = preview
        }
    }

    func commitSheetDraftPage() {
        guard let draft = sheetScannerDraft else { return }
        let activeCharId = sheetLibrary.activeCharacter?.id
        sheetScannerProcessing = true
        let store = characterSheetStore
        let warper = sheetWarper
        let sourceImg = draft.sourceImage
        let corners = draft.corners
        let aspect = draft.aspectPreset
        let turns = draft.quarterTurns
        let enhance = draft.enhanceMode
        let label = draft.sourceLabel
        Task { @MainActor [weak self] in
            let (nextLib, msg) = await Task.detached(priority: .userInitiated) {
                let inputCI = CIImage(cgImage: sourceImg)
                let outputCG = warper.renderCGImage(
                    inputCI,
                    cornersNormalized: corners,
                    targetMaxDim: 1600,
                    aspectPreset: aspect,
                    quarterTurns: turns,
                    enhanceMode: enhance
                ) ?? sourceImg

                return store.addFlattenedPage(
                    characterId: activeCharId,
                    cgImage: outputCG,
                    title: label,
                    enhanceMode: enhance,
                    aspectPreset: aspect,
                    quarterTurns: turns
                )
            }.value
            guard let self else { return }
            self.applySheetLibraryAndReloadInk(nextLib)
            self.sheetStatusMessage = msg
            self.sheetScannerProcessing = false
            self.advanceScannerQueue(from: draft)
        }
    }

    // MARK: - Phase 4.2 Non-Destructive Sheet Ink & Stamps

    private func applySheetLibraryAndReloadInk(_ lib: CharacterSheetLibrary) {
        sheetLibrary = lib
        if let ch = lib.activeCharacter, let pg = lib.activePage {
            activeSheetInkPage = characterSheetStore.loadInkPage(characterId: ch.id, page: pg)
        } else {
            activeSheetInkPage = SheetInkPage(pageId: "")
        }
        if floatingMiniSheet.isPinned {
            if let pc = lib.characters.first(where: { $0.id == floatingMiniSheet.characterId }),
               let pp = pc.pages.first(where: { $0.id == floatingMiniSheet.pageId }) {
                pinnedSheetInkPage = characterSheetStore.loadInkPage(characterId: pc.id, page: pp)
            } else {
                floatingMiniSheet.isPinned = false
                pinnedSheetInkPage = SheetInkPage(pageId: "")
            }
        }
        refreshSheetToolbarHistoryFlags()
    }

    private func refreshSheetToolbarHistoryFlags() {
        let pgId = activeSheetInkPage.pageId
        sheetToolbarState.canUndo = sheetInkHistory.canUndo(pageId: pgId)
        sheetToolbarState.canRedo = sheetInkHistory.canRedo(pageId: pgId)
    }

    private func persistCurrentInk(charId: String, page: CharacterSheetPage, nextInk: SheetInkPage) {
        let store = characterSheetStore
        Task { @MainActor [weak self] in
            let updatedLib = await Task.detached(priority: .utility) {
                store.saveInkPage(characterId: charId, page: page, ink: nextInk)
            }.value
            guard let self else { return }
            if self.sheetLibrary.activeCharacterId == updatedLib.activeCharacterId {
                self.sheetLibrary = updatedLib
            }
        }
    }

    func selectSheetTool(_ tool: SheetInkTool) {
        sheetToolbarState.activeTool = tool
    }

    func selectSheetPenColor(_ argb: UInt64) {
        sheetToolbarState.penColorArgb = argb
    }

    func selectSheetHighlighterColor(_ argb: UInt64) {
        sheetToolbarState.highlighterColorArgb = argb
    }

    func toggleSheetStylusOnly(_ enabled: Bool) {
        sheetToolbarState.stylusOnlyDraw = enabled
    }

    func updateSheetStampConfig(preset: String, text: String) {
        sheetToolbarState.stampPreset = preset
        sheetToolbarState.stampText = text
    }

    func commitSheetInkStroke(_ stroke: SheetInkStroke) {
        guard let ch = sheetLibrary.activeCharacter, let pg = sheetLibrary.activePage else { return }
        let before = activeSheetInkPage.pageId == pg.id ? activeSheetInkPage : SheetInkPage(pageId: pg.id)
        sheetInkHistory.pushUndo(before)
        var after = before
        after.strokes.append(stroke)
        after.updatedAtMs = Int64(Date().timeIntervalSince1970 * 1000)
        activeSheetInkPage = after
        if floatingMiniSheet.isPinned && floatingMiniSheet.pageId == pg.id {
            pinnedSheetInkPage = after
        }
        refreshSheetToolbarHistoryFlags()
        persistCurrentInk(charId: ch.id, page: pg, nextInk: after)
    }

    func beginSheetEraseSession() {
        guard let pg = sheetLibrary.activePage else { return }
        sheetEraseSnapshot = activeSheetInkPage.pageId == pg.id ? activeSheetInkPage : SheetInkPage(pageId: pg.id)
        sheetEraseMutated = false
    }

    func eraseSheetInkAt(_ point: NormalizedPoint, radiusNorm: Float, pageAspect: Float) {
        guard let pg = sheetLibrary.activePage else { return }
        let current = activeSheetInkPage.pageId == pg.id ? activeSheetInkPage : SheetInkPage(pageId: pg.id)
        let result = SheetInkEngine.eraseAt(page: current, point: point, radiusNorm: radiusNorm, pageAspect: pageAspect)
        if result.changed {
            if !sheetEraseMutated, let snap = sheetEraseSnapshot {
                sheetInkHistory.pushUndo(snap)
                sheetEraseMutated = true
            }
            activeSheetInkPage = result.page
            if floatingMiniSheet.isPinned && floatingMiniSheet.pageId == pg.id {
                pinnedSheetInkPage = result.page
            }
            refreshSheetToolbarHistoryFlags()
        }
    }

    func endSheetEraseSession() {
        if sheetEraseMutated, let ch = sheetLibrary.activeCharacter, let pg = sheetLibrary.activePage,
           activeSheetInkPage.pageId == pg.id {
            persistCurrentInk(charId: ch.id, page: pg, nextInk: activeSheetInkPage)
        }
        sheetEraseSnapshot = nil
        sheetEraseMutated = false
    }

    func placeSheetStamp(_ stamp: SheetTextStamp) {
        guard let ch = sheetLibrary.activeCharacter, let pg = sheetLibrary.activePage else { return }
        let before = activeSheetInkPage.pageId == pg.id ? activeSheetInkPage : SheetInkPage(pageId: pg.id)
        sheetInkHistory.pushUndo(before)
        var after = before
        after.stamps.append(stamp)
        after.updatedAtMs = Int64(Date().timeIntervalSince1970 * 1000)
        activeSheetInkPage = after
        if floatingMiniSheet.isPinned && floatingMiniSheet.pageId == pg.id {
            pinnedSheetInkPage = after
        }
        refreshSheetToolbarHistoryFlags()
        persistCurrentInk(charId: ch.id, page: pg, nextInk: after)
    }

    func undoSheetInk() {
        guard let ch = sheetLibrary.activeCharacter, let pg = sheetLibrary.activePage else { return }
        guard let prev = sheetInkHistory.undo(current: activeSheetInkPage) else { return }
        activeSheetInkPage = prev
        if floatingMiniSheet.isPinned && floatingMiniSheet.pageId == pg.id {
            pinnedSheetInkPage = prev
        }
        refreshSheetToolbarHistoryFlags()
        persistCurrentInk(charId: ch.id, page: pg, nextInk: prev)
    }

    func redoSheetInk() {
        guard let ch = sheetLibrary.activeCharacter, let pg = sheetLibrary.activePage else { return }
        guard let next = sheetInkHistory.redo(current: activeSheetInkPage) else { return }
        activeSheetInkPage = next
        if floatingMiniSheet.isPinned && floatingMiniSheet.pageId == pg.id {
            pinnedSheetInkPage = next
        }
        refreshSheetToolbarHistoryFlags()
        persistCurrentInk(charId: ch.id, page: pg, nextInk: next)
    }

    func clearSheetInk() {
        guard let ch = sheetLibrary.activeCharacter, let pg = sheetLibrary.activePage else { return }
        let current = activeSheetInkPage
        guard !current.strokes.isEmpty || !current.stamps.isEmpty else { return }
        sheetInkHistory.pushUndo(current)
        let cleared = SheetInkPage(pageId: pg.id, updatedAtMs: Int64(Date().timeIntervalSince1970 * 1000))
        activeSheetInkPage = cleared
        if floatingMiniSheet.isPinned && floatingMiniSheet.pageId == pg.id {
            pinnedSheetInkPage = cleared
        }
        refreshSheetToolbarHistoryFlags()
        persistCurrentInk(charId: ch.id, page: pg, nextInk: cleared)
    }

    // MARK: - Phase 4.3 Notes Workspace & Floating Mini-Sheet

    private func refreshNoteSketchHistoryFlags() {
        let activeId = notesState.activeNote?.id ?? ""
        canUndoNoteSketch = noteSketchHistory.canUndo(pageId: activeId)
        canRedoNoteSketch = noteSketchHistory.canRedo(pageId: activeId)
    }

    func selectNoteTab(_ noteId: String) {
        notesState = notesStore.selectNote(noteId)
        refreshNoteSketchHistoryFlags()
    }

    func createNoteTab(title: String) {
        notesState = notesStore.createNote(title: title)
        refreshNoteSketchHistoryFlags()
    }

    func renameNoteTab(noteId: String, newTitle: String) {
        notesState = notesStore.renameNote(id: noteId, newTitle: newTitle)
    }

    func deleteNoteTab(_ noteId: String) {
        noteSketchHistory.clearPage(noteId)
        notesState = notesStore.deleteNote(noteId)
        refreshNoteSketchHistoryFlags()
    }

    func updateNoteBody(noteId: String, bodyText: String) {
        notesState = notesStore.updateNoteBody(id: noteId, bodyText: bodyText)
    }

    func setNoteSketchMode(noteId: String, sketchMode: Bool) {
        notesState = notesStore.setSketchMode(id: noteId, sketchMode: sketchMode)
        refreshNoteSketchHistoryFlags()
    }

    func commitNoteSketchStroke(noteId: String, stroke: SheetInkStroke) {
        guard let note = notesState.notes.first(where: { $0.id == noteId }) else { return }
        noteSketchHistory.pushUndo(note.sketchInk)
        var nextInk = note.sketchInk
        nextInk.strokes.append(stroke)
        nextInk.updatedAtMs = Int64(Date().timeIntervalSince1970 * 1000)
        notesState = notesStore.saveNoteSketch(id: noteId, ink: nextInk)
        refreshNoteSketchHistoryFlags()
    }

    func beginNoteSketchErase(noteId: String) {
        noteEraseSnapshot = notesState.notes.first(where: { $0.id == noteId })?.sketchInk
        noteEraseMutated = false
    }

    func eraseNoteSketchAt(noteId: String, point: NormalizedPoint, radiusNorm: Float, aspect: Float) {
        guard let idx = notesState.notes.firstIndex(where: { $0.id == noteId }) else { return }
        let res = SheetInkEngine.eraseAt(page: notesState.notes[idx].sketchInk, point: point, radiusNorm: radiusNorm, pageAspect: aspect)
        if res.changed {
            if !noteEraseMutated, let snap = noteEraseSnapshot {
                noteSketchHistory.pushUndo(snap)
                noteEraseMutated = true
            }
            notesState.notes[idx].sketchInk = res.page
            refreshNoteSketchHistoryFlags()
        }
    }

    func endNoteSketchErase(noteId: String) {
        if noteEraseMutated, let ink = notesState.notes.first(where: { $0.id == noteId })?.sketchInk {
            notesState = notesStore.saveNoteSketch(id: noteId, ink: ink)
        }
        noteEraseSnapshot = nil
        noteEraseMutated = false
    }

    func undoNoteSketch(noteId: String) {
        guard let note = notesState.notes.first(where: { $0.id == noteId }),
              let prev = noteSketchHistory.undo(current: note.sketchInk) else { return }
        notesState = notesStore.saveNoteSketch(id: noteId, ink: prev)
        refreshNoteSketchHistoryFlags()
    }

    func redoNoteSketch(noteId: String) {
        guard let note = notesState.notes.first(where: { $0.id == noteId }),
              let next = noteSketchHistory.redo(current: note.sketchInk) else { return }
        notesState = notesStore.saveNoteSketch(id: noteId, ink: next)
        refreshNoteSketchHistoryFlags()
    }

    func clearNoteSketch(noteId: String) {
        guard let note = notesState.notes.first(where: { $0.id == noteId }),
              !note.sketchInk.strokes.isEmpty else { return }
        noteSketchHistory.pushUndo(note.sketchInk)
        let cleared = SheetInkPage(pageId: noteId, updatedAtMs: Int64(Date().timeIntervalSince1970 * 1000))
        notesState = notesStore.saveNoteSketch(id: noteId, ink: cleared)
        refreshNoteSketchHistoryFlags()
    }

    func pinActivePageToMiniSheet(crop: SavedZoomCrop) {
        guard let ch = sheetLibrary.activeCharacter, let pg = sheetLibrary.activePage else { return }
        var next = floatingMiniSheet
        next.isPinned = true
        next.isCollapsed = false
        next.characterId = ch.id
        next.pageId = pg.id
        next.pageTitle = "\(ch.characterName) · \(pg.title)"
        next.savedCrop = crop
        floatingMiniSheet = next
        pinnedSheetInkPage = activeSheetInkPage.pageId == pg.id
            ? activeSheetInkPage
            : characterSheetStore.loadInkPage(characterId: ch.id, page: pg)
    }

    func updateFloatingMiniSheet(_ next: FloatingMiniSheetState) {
        floatingMiniSheet = next
    }

    func toggleFloatingMiniSheetCollapsed(_ collapsed: Bool) {
        floatingMiniSheet.isCollapsed = collapsed
    }

    func toggleFloatingMiniSheetQuickEdit(_ enabled: Bool) {
        floatingMiniSheet.quickEditInk = enabled
    }

    func unpinFloatingMiniSheet() {
        floatingMiniSheet.isPinned = false
    }

    func expandFloatingMiniSheetFullScreen() {
        restoredZoomCrop = floatingMiniSheet.savedCrop
        restoredZoomCropSeq += 1
        floatingMiniSheet.isCollapsed = true
        activeWorkspace = .sheetAndNotes
        if let cid = floatingMiniSheet.characterId, let pid = floatingMiniSheet.pageId {
            selectSheetPage(characterId: cid, pageId: pid)
        }
    }

    func toggleShortcutMute() {
        if voipState.localRole == .mapCam {
            return
        }
        if voipState.inVoiceCall {
            toggleLocalMicMute()
            return
        }
        if sharedTableClient.uiState.room != nil && !sharedTableClient.uiState.isHost && telemetry.isRunning {
            sharedTableClient.setListenerMuted(!sharedTableClient.uiState.isListenerMuted)
            return
        }
        toggleListening()
    }

    func toggleFloatingMiniSheetShortcut() {
        let ch = sheetLibrary.activeCharacter
        let pg = sheetLibrary.activePage
        let pageTitle = (ch != nil && pg != nil) ? "\(ch!.characterName) · \(pg!.title)" : nil
        let result = FloatingMiniSheetEngine.toggleShortcut(
            state: floatingMiniSheet,
            activeCharacterId: ch?.id,
            activePageId: pg?.id,
            activePageTitle: pageTitle
        )
        let newlyPinned = !floatingMiniSheet.isPinned && result.state.isPinned
        floatingMiniSheet = result.state
        if newlyPinned, let ch, let pg {
            pinnedSheetInkPage = activeSheetInkPage.pageId == pg.id
                ? activeSheetInkPage
                : characterSheetStore.loadInkPage(characterId: ch.id, page: pg)
        }
        if result.openSheetWorkspace {
            activeWorkspace = .sheetAndNotes
        }
    }

    private func resolvePinnedTarget() -> (CharacterSheetDoc, CharacterSheetPage)? {
        guard let cid = floatingMiniSheet.characterId,
              let pid = floatingMiniSheet.pageId,
              let ch = sheetLibrary.characters.first(where: { $0.id == cid }),
              let pg = ch.pages.first(where: { $0.id == pid }) else { return nil }
        return (ch, pg)
    }

    func commitPinnedSheetInkStroke(_ stroke: SheetInkStroke) {
        guard let (ch, pg) = resolvePinnedTarget() else { return }
        let before = pinnedSheetInkPage.pageId == pg.id ? pinnedSheetInkPage : SheetInkPage(pageId: pg.id)
        sheetInkHistory.pushUndo(before)
        var after = before
        after.strokes.append(stroke)
        after.updatedAtMs = Int64(Date().timeIntervalSince1970 * 1000)
        pinnedSheetInkPage = after
        if sheetLibrary.activePage?.id == pg.id { activeSheetInkPage = after }
        refreshSheetToolbarHistoryFlags()
        persistCurrentInk(charId: ch.id, page: pg, nextInk: after)
    }

    func beginPinnedEraseSession() {
        guard let (_, pg) = resolvePinnedTarget() else { return }
        pinnedEraseSnapshot = pinnedSheetInkPage.pageId == pg.id ? pinnedSheetInkPage : SheetInkPage(pageId: pg.id)
        pinnedEraseMutated = false
    }

    func erasePinnedSheetInkAt(_ point: NormalizedPoint, radiusNorm: Float, pageAspect: Float) {
        guard let (_, pg) = resolvePinnedTarget() else { return }
        let current = pinnedSheetInkPage.pageId == pg.id ? pinnedSheetInkPage : SheetInkPage(pageId: pg.id)
        let res = SheetInkEngine.eraseAt(page: current, point: point, radiusNorm: radiusNorm, pageAspect: pageAspect)
        if res.changed {
            if !pinnedEraseMutated, let snap = pinnedEraseSnapshot {
                sheetInkHistory.pushUndo(snap)
                pinnedEraseMutated = true
            }
            pinnedSheetInkPage = res.page
            if sheetLibrary.activePage?.id == pg.id { activeSheetInkPage = res.page }
            refreshSheetToolbarHistoryFlags()
        }
    }

    func endPinnedEraseSession() {
        if pinnedEraseMutated, let (ch, pg) = resolvePinnedTarget(), pinnedSheetInkPage.pageId == pg.id {
            persistCurrentInk(charId: ch.id, page: pg, nextInk: pinnedSheetInkPage)
        }
        pinnedEraseSnapshot = nil
        pinnedEraseMutated = false
    }

    func placePinnedSheetStamp(_ stamp: SheetTextStamp) {
        guard let (ch, pg) = resolvePinnedTarget() else { return }
        let before = pinnedSheetInkPage.pageId == pg.id ? pinnedSheetInkPage : SheetInkPage(pageId: pg.id)
        sheetInkHistory.pushUndo(before)
        var after = before
        after.stamps.append(stamp)
        after.updatedAtMs = Int64(Date().timeIntervalSince1970 * 1000)
        pinnedSheetInkPage = after
        if sheetLibrary.activePage?.id == pg.id { activeSheetInkPage = after }
        refreshSheetToolbarHistoryFlags()
        persistCurrentInk(charId: ch.id, page: pg, nextInk: after)
    }

    func undoPinnedSheetInk() {
        guard let (ch, pg) = resolvePinnedTarget(),
              let prev = sheetInkHistory.undo(current: pinnedSheetInkPage) else { return }
        pinnedSheetInkPage = prev
        if sheetLibrary.activePage?.id == pg.id { activeSheetInkPage = prev }
        refreshSheetToolbarHistoryFlags()
        persistCurrentInk(charId: ch.id, page: pg, nextInk: prev)
    }

    func redoPinnedSheetInk() {
        guard let (ch, pg) = resolvePinnedTarget(),
              let next = sheetInkHistory.redo(current: pinnedSheetInkPage) else { return }
        pinnedSheetInkPage = next
        if sheetLibrary.activePage?.id == pg.id { activeSheetInkPage = next }
        refreshSheetToolbarHistoryFlags()
        persistCurrentInk(charId: ch.id, page: pg, nextInk: next)
    }

    func skipSheetDraftPage() {
        guard let draft = sheetScannerDraft else { return }
        advanceScannerQueue(from: draft)
    }

    func cancelSheetDraft() {
        sheetPreviewTask?.cancel()
        sheetDraftPreviewImage = nil
        sheetScannerDraft = nil
    }

    private func advanceScannerQueue(from draft: AppleSheetScannerDraft) {
        sheetPreviewTask?.cancel()
        sheetDraftPreviewImage = nil
        guard let next = draft.pendingQueue.first else {
            sheetScannerDraft = nil
            return
        }
        sheetScannerDraft = AppleSheetScannerDraft(
            sourceLabel: next.label,
            sourceImage: next.image,
            corners: next.defaultCorners,
            aspectPreset: next.defaultAspectPreset,
            quarterTurns: 0,
            enhanceMode: next.defaultEnhanceMode,
            previewFlattened: false,
            pendingQueue: Array(draft.pendingQueue.dropFirst()),
            totalBatchCount: draft.totalBatchCount,
            batchIndex: draft.batchIndex + 1
        )
    }
}

private extension Float {
    func clamped(to range: ClosedRange<Float>) -> Float {
        Swift.min(range.upperBound, Swift.max(range.lowerBound, self))
    }
}
