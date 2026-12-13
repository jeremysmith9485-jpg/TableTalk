import Foundation

enum CaptureSource: Int, CaseIterable, Codable, Identifiable {
    case phoneMic = 0
    case testRoomSim = 1
    case remoteTable = 2

    var id: Int { rawValue }

    var label: String {
        switch self {
        case .phoneMic:
            #if os(macOS)
            return "Mac Microphone"
            #else
            return "iPhone / iPad Mic"
            #endif
        case .testRoomSim: return "Test Room Audio"
        case .remoteTable: return "Shared Table"
        }
    }
}

enum ProcessingMode: Int, CaseIterable, Codable, Identifiable {
    case unprocessed = 0
    case lowLatency = 1
    case deepDenoise = 2
    case karaoke = 3
    case neuralFocus = 4

    var id: Int { rawValue }

    var wireValue: String {
        switch self {
        case .unprocessed: return "unprocessed"
        case .lowLatency: return "low_latency"
        case .deepDenoise: return "deep_denoise"
        case .karaoke: return "karaoke"
        case .neuralFocus: return "neural_focus"
        }
    }

    var label: String {
        switch self {
        case .unprocessed: return "Unprocessed"
        case .lowLatency: return "Ultra-Low Lag"
        case .deepDenoise: return "Deep Noise"
        case .karaoke: return "Karaoke"
        case .neuralFocus: return "Voice Focus"
        }
    }

    var badge: String {
        switch self {
        case .unprocessed: return "Raw wire · ±0.98 clip"
        case .lowLatency: return "0 ms · 5-Band Crowd Wiener"
        case .deepDenoise: return "0 ms · Deep Crowd Wiener + TNR"
        case .karaoke: return "0 ms · Clean Vocal Monitor"
        case .neuralFocus: return "5.3 ms · Neural + Pitch Lock"
        }
    }

    var detail: String {
        switch self {
        case .unprocessed:
            #if os(macOS)
            return "Raw CoreAudio AUHAL passthrough; bypasses EQ, room filters, noise suppression, and compressor."
            #else
            return "Raw CoreAudio .measurement passthrough; bypasses EQ, room filters, noise suppression, and compressor."
            #endif
        case .lowLatency:
            return "Zero-lookahead 5-band minimum-statistics crowd Wiener suppressor, TNR clatter guard, and soft-clipper."
        case .deepDenoise:
            return "Dual-stage HPF, 0-ms 5-band percentile crowd Wiener suppressor (-32 dB), TNR clatter guard, and limiter."
        case .karaoke:
            return "Clean full-range voice monitor for vocal practice: 0 dB close-mic headroom, 60 Hz pop filter, no noise gate, and backing-track mixing."
        case .neuralFocus:
            return "Streaming 5.3 ms STFT + 24-band ERB GRU-lite spectral mask & primary-speaker pitch lock for heavy cocktail-party babble."
        }
    }

    static func fromWire(_ value: String?) -> ProcessingMode {
        allCases.first { $0.wireValue == value } ?? .lowLatency
    }
}

enum AudioFidelityMode: Int, CaseIterable, Codable, Identifiable {
    case speechFast = 0
    case hifiStereo = 1

    var id: Int { rawValue }

    var wireValue: String {
        switch self {
        case .speechFast: return "speech_fast"
        case .hifiStereo: return "hifi_stereo"
        }
    }

    var label: String {
        switch self {
        case .speechFast: return "Speech-Fast"
        case .hifiStereo: return "Hi-Fi Stereo"
        }
    }

    var badge: String {
        switch self {
        case .speechFast: return "Vocal Band · 110 Hz–7.2 kHz"
        case .hifiStereo: return "Full Range · 45 Hz–14 kHz"
        }
    }

    static func fromWire(_ value: String?) -> AudioFidelityMode {
        allCases.first { $0.wireValue == value } ?? .speechFast
    }
}

enum MicCaptureProfile: Int, CaseIterable, Codable, Identifiable {
    case tabletopPure = 0
    case voiceCallAec = 1

    var id: Int { rawValue }

    var label: String {
        switch self {
        case .tabletopPure: return "Tabletop Mic (Pure)"
        case .voiceCallAec: return "Voice Call AEC"
        }
    }

    var subtitle: String {
        switch self {
        case .tabletopPure: return "iOS .measurement mode: raw hardware capture without OS AGC pumping"
        case .voiceCallAec: return "iOS .voiceChat mode: Apple echo cancellation & AGC"
        }
    }
}

enum BtRouteProfile: Int, CaseIterable, Codable, Identifiable {
    case auto = 0
    case leAudioLc3 = 1
    case scoVoice = 2
    case a2dpClassic = 3

    var id: Int { rawValue }

    static var supportedCases: [BtRouteProfile] {
        [.auto, .scoVoice]
    }

    var label: String {
        switch self {
        case .auto, .leAudioLc3, .a2dpClassic: return "AAC / A2DP (High Clarity)"
        case .scoVoice: return "Bluetooth HFP (Low-Lag)"
        }
    }

    var estimatedAirMs: Float {
        switch self {
        case .auto: return 22.0
        case .leAudioLc3: return 21.5
        case .scoVoice: return 32.0
        case .a2dpClassic: return 130.0
        }
    }
}

enum StreamCodec: String, CaseIterable, Codable, Identifiable {
    case autoOptimal = "auto_optimal"
    case directPcm = "direct_pcm"
    case adpcm4Bit = "adpcm_4bit"
    case pcm16Bit = "ws_pcm_16bit"

    static let supportedRelayCodecs: [StreamCodec] = [.autoOptimal, .pcm16Bit]

    var id: String { rawValue }

    var label: String {
        switch self {
        case .autoOptimal: return "Auto Optimal"
        case .directPcm: return "Direct PCM"
        case .adpcm4Bit: return "ADPCM 4:1"
        case .pcm16Bit: return "16-bit PCM"
        }
    }

    var relayPickerLabel: String {
        switch self {
        case .pcm16Bit: return "16-bit PCM (Lossless)"
        case .autoOptimal, .directPcm, .adpcm4Bit: return "IMA-ADPCM 4:1 (Fast)"
        }
    }

    static func fromWire(_ value: String?) -> StreamCodec {
        allCases.first { $0.rawValue == value } ?? .autoOptimal
    }
}

enum BufferProfile: Int, CaseIterable, Codable, Identifiable {
    case ultra1x = 0
    case fast2x = 1
    case stable4x = 2

    var id: Int { rawValue }

    var label: String {
        #if os(macOS)
        switch self {
        case .ultra1x: return "Ultra (64f · 1.3 ms)"
        case .fast2x: return "Fast (128f · 2.7 ms)"
        case .stable4x: return "Stable (256f · 5.3 ms)"
        }
        #else
        switch self {
        case .ultra1x: return "Ultra (128f · 2.7 ms)"
        case .fast2x: return "Fast (256f · 5.3 ms)"
        case .stable4x: return "Stable (512f · 10.7 ms)"
        }
        #endif
    }

    var defaultFrames: Int {
        #if os(macOS)
        switch self {
        case .ultra1x: return 64
        case .fast2x: return 128
        case .stable4x: return 256
        }
        #else
        switch self {
        case .ultra1x: return 128
        case .fast2x: return 256
        case .stable4x: return 512
        }
        #endif
    }
}

enum VocalProfile: String, CaseIterable, Codable, Identifiable {
    case conference
    case deepVoices
    case softVoices
    case maxClarity
    case flat
    case custom

    var id: String { rawValue }

    var label: String {
        switch self {
        case .conference: return "Conference Table"
        case .deepVoices: return "Deep Voices"
        case .softVoices: return "Soft & High Voices"
        case .maxClarity: return "Maximum Clarity"
        case .flat: return "Natural Flat"
        case .custom: return "Custom Curve"
        }
    }

    var description: String {
        switch self {
        case .conference:
            return "Suppresses room HVAC rumble and crowd mud while lifting 1–3 kHz speech clarity."
        case .deepVoices:
            return "Reinforces 250 Hz vocal warmth alongside crisp consonant definition."
        case .softVoices:
            return "Elevates quiet upper-mid vocal projection while taming harsh room hiss."
        case .maxClarity:
            return "Steep low-frequency cut and strong consonant boost for very noisy halls."
        case .flat:
            return "Uncolored flat response with zero equalizer boost or cut."
        case .custom:
            return "Custom 6-band vocal contour tuned manually."
        }
    }

    var gainsDb: [Float] {
        switch self {
        case .conference: return [-8, -2, -4, 4, 7, 3]
        case .deepVoices: return [-5, 4, 0, 3, 5, 2]
        case .softVoices: return [-6, 1, 2, 6, 7, -1]
        case .maxClarity: return [-11, -4, -5, 5, 9, 5]
        case .flat: return [0, 0, 0, 0, 0, 0]
        case .custom: return [-8, -2, -4, 4, 7, 3]
        }
    }
}

struct EqBandSpec: Identifiable {
    let index: Int
    let frequencyHz: Float
    let shortFreq: String
    let roleLabel: String
    var id: Int { index }

    static let all: [EqBandSpec] = [
        EqBandSpec(index: 0, frequencyHz: 125, shortFreq: "125 Hz", roleLabel: "Rumble Cut"),
        EqBandSpec(index: 1, frequencyHz: 250, shortFreq: "250 Hz", roleLabel: "Voice Body"),
        EqBandSpec(index: 2, frequencyHz: 500, shortFreq: "500 Hz", roleLabel: "Crowd Mud"),
        EqBandSpec(index: 3, frequencyHz: 1000, shortFreq: "1 kHz", roleLabel: "Vocal Core"),
        EqBandSpec(index: 4, frequencyHz: 2500, shortFreq: "2.5 kHz", roleLabel: "Clarity"),
        EqBandSpec(index: 5, frequencyHz: 5000, shortFreq: "5 kHz", roleLabel: "Articulation"),
    ]
}

enum AncMode: Int, Codable, CaseIterable, Identifiable {
    case predictive = 0
    case direct = 1
    case hybrid = 2

    var id: Int { rawValue }

    var label: String {
        switch self {
        case .predictive: return "Predictive NLMS"
        case .direct: return "Direct Invert"
        case .hybrid: return "Hybrid"
        }
    }

    var detail: String {
        switch self {
        case .predictive: return "Adaptive lookahead forecasts steady hum/fan/engine drone ahead of headphone lag."
        case .direct: return "Zero-lag broadband phase inversion with fractional delay trim."
        case .hybrid: return "Combines 72% predictive harmonic lookahead with 28% direct sub-bass cancellation."
        }
    }
}

enum VoipAecMode: Int, Codable, CaseIterable, Identifiable {
    case autoByRoute = 0
    case forceOn = 1
    case forceOff = 2

    var id: Int { rawValue }

    var label: String {
        switch self {
        case .autoByRoute: return "Auto (Speakerphone AEC)"
        case .forceOn: return "Always On"
        case .forceOff: return "Bypass (Headphones)"
        }
    }

    func resolveSpeakerphoneAec(headphonesConnected: Bool) -> Bool {
        switch self {
        case .autoByRoute: return !headphonesConnected
        case .forceOn: return true
        case .forceOff: return false
        }
    }
}

struct DspSettings: Codable, Equatable {
    var captureSource: CaptureSource = .phoneMic
    var micGainDb: Float = 12.0
    var voiceGainDb: Float = 10.0
    var noiseReductionPercent: Int = 65
    var compressorPercent: Int = 40
    var wdrcEnabled: Bool = false
    var stereoBalancePercent: Int = 0
    var processingMode: ProcessingMode = .lowLatency
    var fidelityMode: AudioFidelityMode = .speechFast
    var vocalProfile: VocalProfile = .conference
    var eqGains: [Float] = VocalProfile.conference.gainsDb
    var perEarEqEnabled: Bool = false
    var rightEqGains: [Float] = VocalProfile.conference.gainsDb
    var btRouteProfile: BtRouteProfile = .auto
    var streamCodec: StreamCodec = .autoOptimal
    var bufferProfile: BufferProfile = .ultra1x
    var sampleRateOverride: Int = 0
    var micCaptureProfile: MicCaptureProfile = .tabletopPure
    var lockBuiltInMic: Bool = true
    var feedbackGuardOverride: Bool = false
    var ancEnabled: Bool = false
    var ancMode: AncMode = .predictive
    var ancStrengthPercent: Int = 60
    var ancDelayMs: Float = 8.0
    var ancPhaseDeg: Float = 0.0
    var ancCutoffHz: Float = 260.0
    var ancMuteVoice: Bool = false
    var ancCalibrated: Bool = false
    var ancSecondaryIr: [Float] = [1.0] + [Float](repeating: 0.0, count: 31)
    var neuralVoiceLock: Bool = true
    var beamformingEnabled: Bool = true
    var voipActive: Bool = false
    var voipAecMode: VoipAecMode = .autoByRoute
    var voipMixGainDb: Float = 0.0
    var voipLocalMonitorEnabled: Bool = false
    var joinMutedByDefault: Bool = false
    var pushToTalkEnabled: Bool = false
    var zeroBacklogDrain: Bool = true
    var btKeepAwakeCarrier: Bool = false
    var darkThemeMode: Bool = false
    var keepScreenOn: Bool = true
    var serverOrigin: String = "https://tabletone.ai.studio"
    #if os(macOS)
    var userName: String = "Mac Guest"
    #else
    var userName: String = "iOS Guest"
    #endif

    init() {}

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let d = DspSettings()
        captureSource = try c.decodeIfPresent(CaptureSource.self, forKey: .captureSource) ?? d.captureSource
        micGainDb = try c.decodeIfPresent(Float.self, forKey: .micGainDb) ?? d.micGainDb
        voiceGainDb = try c.decodeIfPresent(Float.self, forKey: .voiceGainDb) ?? d.voiceGainDb
        noiseReductionPercent = try c.decodeIfPresent(Int.self, forKey: .noiseReductionPercent) ?? d.noiseReductionPercent
        compressorPercent = try c.decodeIfPresent(Int.self, forKey: .compressorPercent) ?? d.compressorPercent
        wdrcEnabled = try c.decodeIfPresent(Bool.self, forKey: .wdrcEnabled) ?? d.wdrcEnabled
        stereoBalancePercent = try c.decodeIfPresent(Int.self, forKey: .stereoBalancePercent) ?? d.stereoBalancePercent
        processingMode = try c.decodeIfPresent(ProcessingMode.self, forKey: .processingMode) ?? d.processingMode
        fidelityMode = try c.decodeIfPresent(AudioFidelityMode.self, forKey: .fidelityMode) ?? d.fidelityMode
        vocalProfile = try c.decodeIfPresent(VocalProfile.self, forKey: .vocalProfile) ?? d.vocalProfile
        eqGains = try c.decodeIfPresent([Float].self, forKey: .eqGains) ?? d.eqGains
        perEarEqEnabled = try c.decodeIfPresent(Bool.self, forKey: .perEarEqEnabled) ?? d.perEarEqEnabled
        rightEqGains = try c.decodeIfPresent([Float].self, forKey: .rightEqGains) ?? eqGains
        btRouteProfile = try c.decodeIfPresent(BtRouteProfile.self, forKey: .btRouteProfile) ?? d.btRouteProfile
        streamCodec = try c.decodeIfPresent(StreamCodec.self, forKey: .streamCodec) ?? d.streamCodec
        bufferProfile = try c.decodeIfPresent(BufferProfile.self, forKey: .bufferProfile) ?? d.bufferProfile
        sampleRateOverride = try c.decodeIfPresent(Int.self, forKey: .sampleRateOverride) ?? d.sampleRateOverride
        micCaptureProfile = try c.decodeIfPresent(MicCaptureProfile.self, forKey: .micCaptureProfile) ?? d.micCaptureProfile
        lockBuiltInMic = try c.decodeIfPresent(Bool.self, forKey: .lockBuiltInMic) ?? d.lockBuiltInMic
        feedbackGuardOverride = try c.decodeIfPresent(Bool.self, forKey: .feedbackGuardOverride) ?? d.feedbackGuardOverride
        ancEnabled = try c.decodeIfPresent(Bool.self, forKey: .ancEnabled) ?? d.ancEnabled
        ancMode = try c.decodeIfPresent(AncMode.self, forKey: .ancMode) ?? d.ancMode
        ancStrengthPercent = try c.decodeIfPresent(Int.self, forKey: .ancStrengthPercent) ?? d.ancStrengthPercent
        ancDelayMs = try c.decodeIfPresent(Float.self, forKey: .ancDelayMs) ?? d.ancDelayMs
        ancPhaseDeg = try c.decodeIfPresent(Float.self, forKey: .ancPhaseDeg) ?? d.ancPhaseDeg
        ancCutoffHz = try c.decodeIfPresent(Float.self, forKey: .ancCutoffHz) ?? d.ancCutoffHz
        ancMuteVoice = try c.decodeIfPresent(Bool.self, forKey: .ancMuteVoice) ?? d.ancMuteVoice
        ancCalibrated = try c.decodeIfPresent(Bool.self, forKey: .ancCalibrated) ?? d.ancCalibrated
        ancSecondaryIr = try c.decodeIfPresent([Float].self, forKey: .ancSecondaryIr) ?? d.ancSecondaryIr
        neuralVoiceLock = try c.decodeIfPresent(Bool.self, forKey: .neuralVoiceLock) ?? d.neuralVoiceLock
        beamformingEnabled = try c.decodeIfPresent(Bool.self, forKey: .beamformingEnabled) ?? d.beamformingEnabled
        voipActive = d.voipActive
        voipAecMode = try c.decodeIfPresent(VoipAecMode.self, forKey: .voipAecMode) ?? d.voipAecMode
        voipMixGainDb = try c.decodeIfPresent(Float.self, forKey: .voipMixGainDb) ?? d.voipMixGainDb
        voipLocalMonitorEnabled = try c.decodeIfPresent(Bool.self, forKey: .voipLocalMonitorEnabled) ?? d.voipLocalMonitorEnabled
        joinMutedByDefault = try c.decodeIfPresent(Bool.self, forKey: .joinMutedByDefault) ?? d.joinMutedByDefault
        pushToTalkEnabled = try c.decodeIfPresent(Bool.self, forKey: .pushToTalkEnabled) ?? d.pushToTalkEnabled
        zeroBacklogDrain = try c.decodeIfPresent(Bool.self, forKey: .zeroBacklogDrain) ?? d.zeroBacklogDrain
        btKeepAwakeCarrier = try c.decodeIfPresent(Bool.self, forKey: .btKeepAwakeCarrier) ?? d.btKeepAwakeCarrier
        darkThemeMode = try c.decodeIfPresent(Bool.self, forKey: .darkThemeMode) ?? d.darkThemeMode
        keepScreenOn = try c.decodeIfPresent(Bool.self, forKey: .keepScreenOn) ?? d.keepScreenOn
        serverOrigin = try c.decodeIfPresent(String.self, forKey: .serverOrigin) ?? d.serverOrigin
        userName = try c.decodeIfPresent(String.self, forKey: .userName) ?? d.userName
    }
}

struct AudioTelemetry {
    var isRunning: Bool = false
    var inputDb: Float = -85
    var outputDb: Float = -85
    var gateAttenuationDb: Float = 0
    var noiseFloorDb: Float = -62
    var ancLockDb: Float = 0
    var compGainReductionDb: Float = 0
    var aecErleDb: Float = 0
    var aecDoubleTalk: Bool = false
    var voipAecActive: Bool = false
    var totalLatencyMs: Float = 0
    var ioBufferMs: Float = 2.7
    var inputLatencyMs: Float = 0
    var outputLatencyMs: Float = 0
    var dspLookaheadMs: Float = 0
    var airLatencyMs: Float = 0
    var sampleRate: Int = 48000
    var bufferFrames: Int = 128
    var xRunCount: Int = 0
    var isWiredOrUsb: Bool = false
    var isBluetooth: Bool = false
    var isBtSco: Bool = false
    var isSpeaker: Bool = false
    var builtInMicLocked: Bool = false
    var feedbackGuardClamped: Bool = false
    var isClipping: Bool = false
    var activeOutputRouteLabel: String = "Speaker / Headphones"
    #if os(macOS)
    var activeInputRouteLabel: String = "Mac Microphone"
    #else
    var activeInputRouteLabel: String = "iPhone / iPad Mic"
    #endif
}

enum RelayConnectionStatus: String {
    case ready = "Ready"
    case connecting = "Connecting"
    case connected = "Connected"
    case disconnected = "Reconnecting"
    case error = "Error"
}

enum PeerRole: String, CaseIterable, Codable, Identifiable {
    case gm = "gm"
    case player = "player"
    case mapCam = "map_cam"

    var id: String { rawValue }

    var label: String {
        switch self {
        case .gm: return "GM / Host"
        case .player: return "Player"
        case .mapCam: return "Map Cam"
        }
    }

    static func fromWire(_ value: String?) -> PeerRole {
        allCases.first { $0.rawValue == value } ?? .player
    }
}

struct RoomPermissions: Equatable, Codable {
    var allowPlayersToDraw: Bool = false
}

struct IceServerSpec: Equatable, Codable {
    let urls: [String]
    var username: String? = nil
    var credential: String? = nil
}

enum PeerConnectionState: String {
    case new = "new"
    case connecting = "connecting"
    case connected = "connected"
    case disconnected = "disconnected"
    case failed = "failed"
    case closed = "closed"
}

enum SignalingState: String {
    case stable = "stable"
    case haveLocalOffer = "have_local_offer"
    case haveRemoteOffer = "have_remote_offer"
}

enum SdpType: String {
    case offer = "offer"
    case answer = "answer"

    static func fromWire(_ value: String?) -> SdpType {
        value == "answer" ? .answer : .offer
    }
}

struct SessionDescription: Equatable {
    let type: SdpType
    let sdp: String
}

struct IceCandidateSpec: Equatable {
    let sdpMid: String
    let sdpMLineIndex: Int
    let candidate: String
}

struct VoipPeerState: Equatable, Identifiable {
    let peerId: String
    var displayName: String
    var role: PeerRole = .player
    var connectionState: PeerConnectionState = .new
    var signalingState: SignalingState = .stable
    var sendAudio: Bool = true
    var receiveAudio: Bool = true
    var sendVideo: Bool = false
    var localMuted: Bool = false
    var remoteAudioMuted: Bool = false
    var remoteVideoEnabled: Bool = false
    var volumeGain: Float = 1.0
    var rmsDb: Float = -85.0
    var isSpeaking: Bool = false
    var iceRestartCount: Int = 0

    var id: String { peerId }
}

struct VoipMeshUiState: Equatable {
    var inVoiceCall: Bool = false
    var localPeerId: String? = nil
    var localRole: PeerRole = .player
    var localMicMuted: Bool = false
    var audioOnlySaver: Bool = false
    var localCameraEnabled: Bool = false
    var localVideoActive: Bool = false
    var videoTier: VideoQualityTier = .hd720p
    var videoTierReason: String = "Nominal"
    var mapCamStreaming: Bool = false
    var permissions: RoomPermissions = RoomPermissions()
    var mapCamPeerId: String? = nil
    var activeSpeakerPeerId: String? = nil
    var peers: [String: VoipPeerState] = [:]
}

struct SharedTableParticipant: Identifiable {
    let id: String
    let name: String
    let role: String
    let headphoneLabel: String
    let isMuted: Bool
    let rttMs: Int?
    let peerRole: PeerRole
    let voipJoined: Bool
    let audioMuted: Bool
    let videoEnabled: Bool

    init(
        id: String,
        name: String,
        role: String,
        headphoneLabel: String,
        isMuted: Bool,
        rttMs: Int?,
        peerRole: PeerRole? = nil,
        voipJoined: Bool = false,
        audioMuted: Bool? = nil,
        videoEnabled: Bool = false
    ) {
        self.id = id
        self.name = name
        self.role = role
        self.headphoneLabel = headphoneLabel
        self.isMuted = isMuted
        self.rttMs = rttMs
        self.peerRole = peerRole ?? (role == "host" ? .gm : .player)
        self.voipJoined = voipJoined
        self.audioMuted = audioMuted ?? isMuted
        self.videoEnabled = videoEnabled
    }
}

struct SharedTableRoomState {
    let roomCode: String
    let hostId: String
    let hostName: String
    let streamCodec: StreamCodec
    let processingMode: ProcessingMode
    let fidelityMode: AudioFidelityMode
    let streamingActive: Bool
    let participants: [SharedTableParticipant]
    let maxVoipPeers: Int
    let voipEnabled: Bool
    var permissions: RoomPermissions
    var mapCamPeerId: String?

    init(
        roomCode: String,
        hostId: String,
        hostName: String,
        streamCodec: StreamCodec,
        processingMode: ProcessingMode,
        fidelityMode: AudioFidelityMode,
        streamingActive: Bool,
        participants: [SharedTableParticipant],
        maxVoipPeers: Int = 6,
        voipEnabled: Bool = true,
        permissions: RoomPermissions = RoomPermissions(),
        mapCamPeerId: String? = nil
    ) {
        self.roomCode = roomCode
        self.hostId = hostId
        self.hostName = hostName
        self.streamCodec = streamCodec
        self.processingMode = processingMode
        self.fidelityMode = fidelityMode
        self.streamingActive = streamingActive
        self.participants = participants
        self.maxVoipPeers = maxVoipPeers
        self.voipEnabled = voipEnabled
        self.permissions = permissions
        self.mapCamPeerId = mapCamPeerId
    }
}

struct SharedTableUiState {
    var connectionStatus: RelayConnectionStatus = .ready
    var myClientId: String? = nil
    var room: SharedTableRoomState? = nil
    var isHost: Bool = false
    var isListenerMuted: Bool = false
    var rttMs: Int? = nil
    var statusError: String? = nil
    var iceServers: [IceServerSpec] = []
}

enum SessionBannerKind: Equatable {
    case info
    case success
    case warning
}

struct SessionBannerEvent: Equatable, Identifiable {
    let id: Int64
    let message: String
    let kind: SessionBannerKind
}

enum PushToTalkEngine {
    static func resolveInitialCallMute(
        joinMutedByDefault: Bool,
        pushToTalkEnabled: Bool,
        localRole: PeerRole
    ) -> Bool {
        localRole == .mapCam || joinMutedByDefault || pushToTalkEnabled
    }

    static func resolveMuteForPttToggle(
        enablePtt: Bool,
        currentlyMuted: Bool,
        localRole: PeerRole
    ) -> Bool {
        if localRole == .mapCam { return true }
        return enablePtt ? true : false
    }

    static func resolveMuteForPttHold(
        pressed: Bool,
        pushToTalkEnabled: Bool,
        inVoiceCall: Bool,
        localRole: PeerRole,
        currentMuted: Bool
    ) -> Bool {
        if localRole == .mapCam { return true }
        if !inVoiceCall || !pushToTalkEnabled { return currentMuted }
        return !pressed
    }
}

final class SessionEventDiffer {
    private var lastRoomCode: String?
    private var lastParticipantNames: [String: String] = [:]
    private var lastMapCamPeerId: String?
    private var lastAllowPlayersToDraw: Bool?
    private var nextId: Int64 = 1

    func diff(room: SharedTableRoomState?, myClientId: String?) -> [SessionBannerEvent] {
        guard let room else {
            reset()
            return []
        }

        var currentNames: [String: String] = [:]
        for p in room.participants {
            currentNames[p.id] = p.name
        }

        if lastRoomCode != room.roomCode {
            lastRoomCode = room.roomCode
            lastParticipantNames = currentNames
            lastMapCamPeerId = room.mapCamPeerId
            lastAllowPlayersToDraw = room.permissions.allowPlayersToDraw
            return []
        }

        var events: [SessionBannerEvent] = []

        for p in room.participants {
            if p.id != myClientId && lastParticipantNames[p.id] == nil {
                events.append(SessionBannerEvent(id: nextId, message: "\(p.name) joined the room", kind: .info))
                nextId += 1
            }
        }

        for (prevId, prevName) in lastParticipantNames {
            if prevId != myClientId && currentNames[prevId] == nil {
                events.append(SessionBannerEvent(id: nextId, message: "\(prevName) left the room", kind: .info))
                nextId += 1
            }
        }

        if room.mapCamPeerId != lastMapCamPeerId {
            if let newCamId = room.mapCamPeerId {
                if newCamId == myClientId {
                    events.append(SessionBannerEvent(id: nextId, message: "You are now sharing Map Cam", kind: .success))
                } else {
                    let name = currentNames[newCamId] ?? lastParticipantNames[newCamId] ?? "Table Map Cam"
                    events.append(SessionBannerEvent(id: nextId, message: "\(name) started sharing Map Cam", kind: .success))
                }
            } else {
                events.append(SessionBannerEvent(id: nextId, message: "Map Cam sharing stopped", kind: .info))
            }
            nextId += 1
        }

        if let prevDraw = lastAllowPlayersToDraw, room.permissions.allowPlayersToDraw != prevDraw {
            if room.permissions.allowPlayersToDraw {
                events.append(SessionBannerEvent(id: nextId, message: "GM unlocked battlemap drawing for players", kind: .success))
            } else {
                events.append(SessionBannerEvent(id: nextId, message: "GM locked battlemap drawing to host only", kind: .warning))
            }
            nextId += 1
        }

        lastParticipantNames = currentNames
        lastMapCamPeerId = room.mapCamPeerId
        lastAllowPlayersToDraw = room.permissions.allowPlayersToDraw
        return events
    }

    func reset() {
        lastRoomCode = nil
        lastParticipantNames = [:]
        lastMapCamPeerId = nil
        lastAllowPlayersToDraw = nil
    }
}
