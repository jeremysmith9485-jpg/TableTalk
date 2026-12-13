package com.tabletalk.app.model

/**
 * Input source for the real-time TableTalk audio engine.
 */
enum class CaptureSource(val label: String) {
    PHONE_MIC("Phone / Tablet Mic"),
    TEST_ROOM_SIM("Test Room Audio"),
    REMOTE_TABLE("Shared Table"),
}

/**
 * Processing pipeline preset balancing ultra-low latency vs. deep noise suppression.
 */
enum class ProcessingMode(
    val wireValue: String,
    val label: String,
    val badge: String,
    val description: String,
) {
    UNPROCESSED(
        wireValue = "unprocessed",
        label = "Unprocessed",
        badge = "Raw wire · ±0.98 clip",
        description = "Raw wire passthrough; bypasses EQ, room filters, noise gate, compressor, and OS AGC/NS.",
    ),
    LOW_LATENCY(
        wireValue = "low_latency",
        label = "Ultra-Low Lag",
        badge = "0 ms · 5-Band Crowd Wiener",
        description = "C++ Oboe full-duplex path with 0-ms 5-band minimum-statistics crowd Wiener suppressor, TNR clatter guard, and soft-clipper.",
    ),
    DEEP_DENOISE(
        wireValue = "deep_denoise",
        label = "Deep Noise",
        badge = "0 ms · Deep Crowd Wiener + TNR",
        description = "Dual-stage HPF, 0-ms 5-band percentile crowd Wiener suppressor (-32 dB), TNR clatter guard, and brickwall limiter.",
    ),
    KARAOKE(
        wireValue = "karaoke",
        label = "Karaoke",
        badge = "0 ms · Clean Vocal Monitor",
        description = "Clean full-range voice monitor for vocal practice: 0 dB close-mic headroom, 60 Hz pop filter, no noise gate, and backing-track mixing.",
    ),
    NEURAL_FOCUS(
        wireValue = "neural_focus",
        label = "Voice Focus",
        badge = "5.3 ms · Neural + Pitch Lock",
        description = "Streaming 5.3 ms STFT + 24-band ERB GRU-lite spectral mask & primary-speaker harmonic pitch lock for heavy cocktail-party babble.",
    ),
    ;

    companion object {
        fun fromWire(value: String?): ProcessingMode =
            entries.firstOrNull { it.wireValue == value } ?: LOW_LATENCY
    }
}

/**
 * Active Noise Cancellation synthesis mode for non-ANC headphones.
 */
enum class AncMode(
    val wireValue: String,
    val label: String,
    val description: String,
) {
    PREDICTIVE(
        wireValue = "predictive",
        label = "Predictive NLMS",
        description = "Sub-rate adaptive predictor forecasts periodic hum/fan/engine drone ahead of headphone latency.",
    ),
    DIRECT(
        wireValue = "direct",
        label = "Direct Invert",
        description = "Zero-lag broadband phase inversion with fractional delay trim for low-rumble isolation.",
    ),
    HYBRID(
        wireValue = "hybrid",
        label = "Hybrid",
        description = "Combines 72% predictive harmonic lookahead with 28% direct <110 Hz sub-bass cancellation.",
    ),
    ;

    companion object {
        fun fromWire(value: String?): AncMode =
            entries.firstOrNull { it.wireValue == value } ?: PREDICTIVE
    }
}

/**
 * Audio bandwidth and channel configuration.
 */
enum class AudioFidelityMode(
    val wireValue: String,
    val label: String,
    val shortLabel: String,
    val badge: String,
    val description: String,
) {
    SPEECH_FAST(
        wireValue = "speech_fast",
        label = "Speech-Fast",
        shortLabel = "Speech-Fast",
        badge = "Mono DMA · 110 Hz–7.2 kHz",
        description = "Vocal band pre-conditioning (110 Hz–7.2 kHz) to reduce memory bandwidth and Bluetooth air delay.",
    ),
    HIFI_STEREO(
        wireValue = "hifi_stereo",
        label = "Hi-Fi Stereo",
        shortLabel = "Hi-Fi",
        badge = "Stereo · 45 Hz–14 kHz",
        description = "Full-range voice and room ambience (45 Hz–14 kHz).",
    ),
    ;

    companion object {
        fun fromWire(value: String?): AudioFidelityMode =
            entries.firstOrNull { it.wireValue == value } ?: SPEECH_FAST
    }
}

/**
 * Android Audio Input preset profile.
 */
enum class MicCaptureProfile(val label: String, val subtitle: String) {
    TABLETOP_PURE("Tabletop Mic (Pure)", "Raw UNPROCESSED / VOICE_RECOGNITION capture without OS AGC pumping"),
    VOICE_CALL_AEC("Voice Call AEC", "Hardware echo cancellation & AGC (VOICE_COMMUNICATION)"),
}

/**
 * Target Bluetooth / wired output route estimation & routing mode.
 */
enum class BtRouteProfile(
    val label: String,
    val estimatedAirMs: Float,
    val speechFastAirMs: Float,
) {
    AUTO("Auto Best", 21.5f, 21.5f),
    LE_AUDIO_LC3("LE Audio LC3", 21.5f, 20.0f),
    SCO_VOICE("BT SCO Low-Lag", 32.0f, 28.0f),
    A2DP_LOW_LAG("A2DP Classic", 140.0f, 140.0f),
}

/**
 * Shared Table network stream codec & local quantization framing.
 */
enum class StreamCodec(
    val wireValue: String,
    val label: String,
    val shortLabel: String,
    val codecFrameMs: Float,
) {
    AUTO_OPTIMAL("auto_optimal", "Auto Optimal", "ADPCM 4:1", 0f),
    DIRECT_PCM("direct_pcm", "Direct PCM", "PCM 32f", 0f),
    ADPCM_4BIT("adpcm_4bit", "ADPCM 4:1", "ADPCM 4:1", 0f),
    PCM_16BIT("ws_pcm_16bit", "16-bit PCM", "PCM 16b", 5.3f),
    ;

    companion object {
        val supportedRelayCodecs: List<StreamCodec> = listOf(AUTO_OPTIMAL, PCM_16BIT)

        fun relayPickerLabel(codec: StreamCodec): String = when (codec) {
            PCM_16BIT -> "16-bit PCM (Lossless)"
            AUTO_OPTIMAL, DIRECT_PCM, ADPCM_4BIT -> "IMA-ADPCM 4:1 (Fast)"
        }

        fun fromWire(value: String?): StreamCodec =
            entries.firstOrNull { it.wireValue == value } ?: AUTO_OPTIMAL
    }
}

/**
 * Output audio burst size multiplier (in multiples of Oboe hardware framesPerBurst).
 */
enum class BufferProfile(
    val label: String,
    val defaultFrames: Int,
) {
    ULTRA_1X("1× Burst", 96),
    FAST_2X("2× Burst", 192),
    STABLE_4X("4× Burst", 384),
}

/**
 * Preset vocal EQ focus profiles.
 */
enum class VocalProfile(
    val label: String,
    val description: String,
    val gainsDb: List<Float>,
) {
    CONFERENCE(
        label = "Conference Table",
        description = "Suppresses room HVAC rumble and crowd mud while lifting 1–3 kHz speech clarity.",
        gainsDb = listOf(-8f, -2f, -4f, 4f, 7f, 3f),
    ),
    DEEP_VOICES(
        label = "Deep Voices",
        description = "Reinforces 250 Hz vocal warmth alongside crisp consonant definition.",
        gainsDb = listOf(-5f, 4f, 0f, 3f, 5f, 2f),
    ),
    SOFT_VOICES(
        label = "Soft & High Voices",
        description = "Elevates quiet upper-mid vocal projection while taming harsh room hiss.",
        gainsDb = listOf(-6f, 1f, 2f, 6f, 7f, -1f),
    ),
    MAX_CLARITY(
        label = "Maximum Clarity",
        description = "Steep low-frequency cut and strong consonant boost for very noisy halls.",
        gainsDb = listOf(-11f, -4f, -5f, 5f, 9f, 5f),
    ),
    FLAT(
        label = "Natural Flat",
        description = "Uncolored flat response with zero equalizer boost or cut.",
        gainsDb = listOf(0f, 0f, 0f, 0f, 0f, 0f),
    ),
    CUSTOM(
        label = "Custom Curve",
        description = "Custom 6-band vocal contour tuned manually.",
        gainsDb = listOf(-8f, -2f, -4f, 4f, 7f, 3f),
    ),
}

enum class FilterType {
    LOWPASS,
    HIGHPASS,
    BANDPASS,
    LOWSHELF,
    HIGHSHELF,
    PEAKING,
    ALLPASS,
}

data class EqBandSpec(
    val index: Int,
    val frequencyHz: Float,
    val shortFreq: String,
    val roleLabel: String,
    val filterType: FilterType,
    val q: Double,
)

val EQ_BAND_SPECS = listOf(
    EqBandSpec(0, 125f, "125 Hz", "Rumble Cut", FilterType.LOWSHELF, 0.71),
    EqBandSpec(1, 250f, "250 Hz", "Voice Body", FilterType.PEAKING, 1.10),
    EqBandSpec(2, 500f, "500 Hz", "Crowd Mud", FilterType.PEAKING, 1.20),
    EqBandSpec(3, 1000f, "1 kHz", "Vocal Core", FilterType.PEAKING, 1.20),
    EqBandSpec(4, 2500f, "2.5 kHz", "Clarity", FilterType.PEAKING, 1.30),
    EqBandSpec(5, 5000f, "5 kHz", "Articulation", FilterType.HIGHSHELF, 0.71),
)

enum class VoipAecMode(val label: String) {
    AUTO_BY_ROUTE("Auto (Speaker Only)"),
    FORCE_ON("Always On"),
    FORCE_OFF("Always Off"),
    ;

    fun resolveSpeakerphoneAec(headphonesConnected: Boolean): Boolean = when (this) {
        AUTO_BY_ROUTE -> !headphonesConnected
        FORCE_ON -> true
        FORCE_OFF -> false
    }

    companion object {
        fun fromName(name: String?): VoipAecMode =
            entries.firstOrNull { it.name == name } ?: AUTO_BY_ROUTE
    }
}

/**
 * Full user-configurable DSP & app preferences.
 */
data class DspSettings(
    val captureSource: CaptureSource = CaptureSource.PHONE_MIC,
    val micGainDb: Float = 12.0f,
    val voiceGainDb: Float = 10.0f,
    val noiseReductionPercent: Int = 65,
    val compressorPercent: Int = 40,
    val wdrcEnabled: Boolean = false,
    val stereoBalancePercent: Int = 0,
    val processingMode: ProcessingMode = ProcessingMode.LOW_LATENCY,
    val fidelityMode: AudioFidelityMode = AudioFidelityMode.SPEECH_FAST,
    val vocalProfile: VocalProfile = VocalProfile.CONFERENCE,
    val eqGains: List<Float> = VocalProfile.CONFERENCE.gainsDb,
    val perEarEqEnabled: Boolean = false,
    val rightEqGains: List<Float> = VocalProfile.CONFERENCE.gainsDb,
    val btRouteProfile: BtRouteProfile = BtRouteProfile.AUTO,
    val streamCodec: StreamCodec = StreamCodec.AUTO_OPTIMAL,
    val bufferProfile: BufferProfile = BufferProfile.ULTRA_1X,
    val sampleRateOverride: Int = 0, // 0 = Hardware native sample rate
    val manualBufferFrames: Int = 0, // 0 = Auto (1x/2x/4x hardware burst)
    val lockMinimumBuffer: Boolean = false,
    val btKeepAwakeCarrier: Boolean = false,
    val zeroBacklogDrain: Boolean = true,
    val bypassSpatializer: Boolean = true,
    val micCaptureProfile: MicCaptureProfile = MicCaptureProfile.TABLETOP_PURE,
    val feedbackGuardOverride: Boolean = false,
    val ancEnabled: Boolean = false,
    val ancMode: AncMode = AncMode.PREDICTIVE,
    val ancStrengthPercent: Int = 60,
    val ancDelayMs: Float = 8.0f,
    val ancPhaseDeg: Float = 0.0f,
    val ancCutoffHz: Float = 260.0f,
    val ancMuteVoice: Boolean = false,
    val ancCalibrated: Boolean = false,
    val ancSecondaryIr: List<Float> = listOf(1.0f) + List(31) { 0.0f },
    val neuralVoiceLock: Boolean = true,
    val beamformingEnabled: Boolean = true,
    val voipActive: Boolean = false,
    val voipAecMode: VoipAecMode = VoipAecMode.AUTO_BY_ROUTE,
    val voipMixGainDb: Float = 0.0f,
    val voipLocalMonitorEnabled: Boolean = false,
    val joinMutedByDefault: Boolean = false,
    val pushToTalkEnabled: Boolean = false,
    val darkThemeMode: Boolean = false,
    val keepScreenOn: Boolean = true,
    val serverOrigin: String = "https://tabletone.ai.studio",
    val userName: String = "Table Guest",
)

data class AncCalibrationResult(
    val measuredDelayMs: Float,
    val secondaryIr: List<Float>,
    val confidence: Float,
)

data class LoopbackResult(
    val id: Long,
    val measuredMs: Float,
    val confidence: Float,
    val routeLabel: String,
    val bufferProfile: BufferProfile,
    val sampleRate: Int,
    val timestampMs: Long,
)

/**
 * Live telemetry emitted from NativeAudioEngine (Oboe C++ engine + Android AudioManager).
 */
data class AudioTelemetry(
    val isRunning: Boolean = false,
    val inputDb: Float = -85f,
    val outputDb: Float = -85f,
    val gateAttenuationDb: Float = 0f,
    val noiseFloorDb: Float = -62f,
    val ancLockDb: Float = 0f,
    val compGainReductionDb: Float = 0f,
    val aecErleDb: Float = 0f,
    val aecDoubleTalk: Boolean = false,
    val voipAecActive: Boolean = false,
    val totalLatencyMs: Float = 0f,
    val dspQuantumMs: Float = 2.0f,
    val outputBufferMs: Float = 2.0f,
    val wirelessLinkMs: Float = 0.5f,
    val sampleRate: Int = 48000,
    val bufferFrames: Int = 96,
    val hardwareBurstFrames: Int = 96,
    val measuredHwLatencyMs: Float? = null,
    val audioBackendLabel: String = "Oboe AAudio",
    val underrunCount: Int = 0,
    val isClipping: Boolean = false,
    val headphonesConnected: Boolean = false,
    val isHighLagClassicA2dp: Boolean = false,
    val feedbackGuardClamped: Boolean = false,
    val activeOutputLabel: String = "Phone / Tablet Speaker",
    val activeMicLabel: String = "Built-in Tabletop Mic",
    val deviceProfileLabel: String = "",
    val mediaVolumePercent: Int = 65,
    val spectrumBars: List<Float> = List(44) { 0f },
    val loopbackRunning: Boolean = false,
    val ancCalibrationRunning: Boolean = false,
    val lastAncConfidence: Float? = null,
    val lastLoopbackResult: LoopbackResult? = null,
    val lastError: String? = null,
)

data class SharedTableParticipant(
    val id: String,
    val name: String,
    val role: String,
    val headphoneLabel: String,
    val isMuted: Boolean,
    val rttMs: Int?,
    val peerRole: PeerRole = if (role == "host") PeerRole.GM else PeerRole.PLAYER,
    val voipJoined: Boolean = false,
    val audioMuted: Boolean = isMuted,
    val videoEnabled: Boolean = false,
)

data class SharedTableRoomState(
    val roomCode: String,
    val hostId: String,
    val hostName: String,
    val streamCodec: StreamCodec,
    val processingMode: ProcessingMode,
    val fidelityMode: AudioFidelityMode,
    val streamingActive: Boolean,
    val participants: List<SharedTableParticipant>,
    val maxVoipPeers: Int = 6,
    val voipEnabled: Boolean = true,
    val permissions: RoomPermissions = RoomPermissions(),
    val mapCamPeerId: String? = null,
)

enum class RelayConnectionStatus(val label: String) {
    READY("Relay Ready"),
    CONNECTING("Connecting…"),
    CONNECTED("Connected"),
    DISCONNECTED("Disconnected"),
    ERROR("Connection Error"),
}

data class SharedTableUiState(
    val connectionStatus: RelayConnectionStatus = RelayConnectionStatus.READY,
    val myClientId: String? = null,
    val room: SharedTableRoomState? = null,
    val isHost: Boolean = false,
    val isListenerMuted: Boolean = false,
    val statusError: String? = null,
    val rttMs: Int? = null,
    val iceServers: List<IceServerSpec> = emptyList(),
)
