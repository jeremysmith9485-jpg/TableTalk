package com.tabletalk.app.model

/**
 * Target OS runtime profiles across all 5 supported TableTalk builds.
 */
enum class PlatformTarget {
    ANDROID,
    WINDOWS,
    LINUX,
    IOS,
    MACOS,
}

data class GuideTipSpec(
    val title: String,
    val body: String,
)

/**
 * Single source of truth for per-platform codecs, audio APIs, hardware controls,
 * shortcuts, and UI terminology across Android, Windows, Linux, iOS, and macOS.
 */
data class PlatformCapabilities(
    val target: PlatformTarget,
    val displayName: String,
    val micCaptureSourceLabel: String,
    val defaultUserName: String,
    val audioInspectorTitle: String,
    val audioInspectorSubtitle: String,
    val bufferSectionTitle: String,
    val latencyLabTitle: String,
    val zeroBacklogSubtitle: String,
    val btKeepAwakeTitle: String,
    val btKeepAwakeSubtitle: String,
    val loopbackTitle: String,
    val loopbackSubtitle: String,
    val loopbackButtonLabel: String,
    val dedicatedMapCamSubtitle: String,
    val shortcutModifierLabel: String?,
    val supportsBluetoothRouteSelection: Boolean,
    val supportsMicCaptureProfile: Boolean,
    val supportsAndroidDevicePresets: Boolean,
    val supportsSpatializerBypass: Boolean,
    val supportsSystemMediaVolumeControl: Boolean,
    val supportsKeepScreenAwakeToggle: Boolean,
    val supportsMapCamScreenDim: Boolean,
    val supportsMapCamLandscapeLock: Boolean,
    val supportsLinuxVirtualMic: Boolean,
    val guideTips: List<GuideTipSpec>,
) {
    fun captureSourceLabel(source: CaptureSource): String = when (source) {
        CaptureSource.PHONE_MIC -> micCaptureSourceLabel
        CaptureSource.TEST_ROOM_SIM,
        CaptureSource.REMOTE_TABLE,
        -> source.label
    }

    fun processingModeDescription(mode: ProcessingMode): String = when (mode) {
        ProcessingMode.LOW_LATENCY -> {
            val engineName = when (target) {
                PlatformTarget.ANDROID -> "C++ Oboe"
                PlatformTarget.WINDOWS -> "WASAPI / ASIO"
                PlatformTarget.LINUX -> "PipeWire / ALSA"
                PlatformTarget.IOS -> "CoreAudio AURemoteIO"
                PlatformTarget.MACOS -> "CoreAudio AUHAL"
            }
            "$engineName full-duplex path with 0-ms 5-band minimum-statistics crowd Wiener suppressor, TNR clatter guard, and soft-clipper."
        }
        ProcessingMode.UNPROCESSED,
        ProcessingMode.DEEP_DENOISE,
        ProcessingMode.KARAOKE,
        ProcessingMode.NEURAL_FOCUS,
        -> mode.description
    }

    fun fidelityModeBadge(mode: AudioFidelityMode): String = when (mode) {
        AudioFidelityMode.SPEECH_FAST -> when (target) {
            PlatformTarget.ANDROID, PlatformTarget.IOS -> AudioFidelityMode.SPEECH_FAST.badge
            PlatformTarget.WINDOWS, PlatformTarget.LINUX, PlatformTarget.MACOS -> "Vocal Band · 110 Hz–7.2 kHz"
        }
        AudioFidelityMode.HIFI_STEREO -> AudioFidelityMode.HIFI_STEREO.badge
    }

    fun fidelityModeDescription(mode: AudioFidelityMode): String = when (mode) {
        AudioFidelityMode.SPEECH_FAST -> when (target) {
            PlatformTarget.ANDROID, PlatformTarget.IOS -> AudioFidelityMode.SPEECH_FAST.description
            PlatformTarget.WINDOWS, PlatformTarget.LINUX, PlatformTarget.MACOS ->
                "Focused vocal band conditioning (110 Hz–7.2 kHz) for crisp speech isolation."
        }
        AudioFidelityMode.HIFI_STEREO -> AudioFidelityMode.HIFI_STEREO.description
    }

    companion object {
        val ANDROID = PlatformCapabilities(
            target = PlatformTarget.ANDROID,
            displayName = "Android",
            micCaptureSourceLabel = "Phone / Tablet Mic",
            defaultUserName = "Table Guest",
            audioInspectorTitle = "Native Oboe Audio & Bluetooth",
            audioInspectorSubtitle = "C++17 Full-Duplex AAudio / OpenSL ES Hardware Inspector",
            bufferSectionTitle = "Oboe Buffer Quantum & Mic Capture",
            latencyLabTitle = "Device & Bluetooth Latency Lab",
            zeroBacklogSubtitle = "Flushes queued Oboe input frames every callback to eliminate drift.",
            btKeepAwakeTitle = "BT Keep-Awake (-78 dBFS)",
            btKeepAwakeSubtitle = "Sub-audible pilot prevents earbud A2DP sleep between words.",
            loopbackTitle = "Live Earbud Delay Measurement",
            loopbackSubtitle = "Hold one earbud 2–4 cm from your bottom mic and tap Measure to time real mouth-to-ear delay.",
            loopbackButtonLabel = "Measure Earbud Delay",
            dedicatedMapCamSubtitle = "Tripod mode: joins audio-muted, dims screen, locks landscape, streams cropped & keystoned 1080p tabletop view.",
            shortcutModifierLabel = null,
            supportsBluetoothRouteSelection = true,
            supportsMicCaptureProfile = true,
            supportsAndroidDevicePresets = true,
            supportsSpatializerBypass = true,
            supportsSystemMediaVolumeControl = true,
            supportsKeepScreenAwakeToggle = true,
            supportsMapCamScreenDim = true,
            supportsMapCamLandscapeLock = true,
            supportsLinuxVirtualMic = false,
            guideTips = listOf(
                GuideTipSpec(
                    title = "01. Center-of-Table Placement",
                    body = "Place your phone or tablet flat in the center of the table with the microphone unobstructed. TableTalk locks capture to the built-in mic so your earbud mic never overrides room pickup.",
                ),
                GuideTipSpec(
                    title = "02. Overstimulation & Clatter Protection",
                    body = "Use Ultra-Low Lag with the Conference Table EQ to suppress low HVAC rumble while lifting 1–3 kHz speech consonants. In very loud halls, switch to Deep Noise for -20 dB downward expansion and a -2 dBFS brickwall limiter against dish clatter.",
                ),
                GuideTipSpec(
                    title = "03. Google Pixel 8a Lowest-Lag Tips",
                    body = "Pixel 8a runs TableTalk on AAudio MMAP Exclusive mode (single hardware burst). Pair Bluetooth LE Audio (LC3) earbuds or a USB-C wired adapter and keep Bypass Spatializer DSP enabled to stay near the hardware floor.",
                ),
                GuideTipSpec(
                    title = "04. Amazon Alexa Tablet 8 (8.7\" · Android 16)",
                    body = "Alexa Tablet 8 has no 3.5 mm jack—plug in a USB-C headset/DAC (<15 ms via Oboe AAudio + ADPF on MediaTek Kompanio 540) or pair Bluetooth 5.3 LE Audio (LC3) earbuds. Keep the single built-in mic edge unobstructed toward the speakers and rotate to landscape for the 2-column tabletop console.",
                ),
            ),
        )

        val WINDOWS = PlatformCapabilities(
            target = PlatformTarget.WINDOWS,
            displayName = "Windows",
            micCaptureSourceLabel = "Microphone Input",
            defaultUserName = "Windows Guest",
            audioInspectorTitle = "Windows Native Audio Inspector",
            audioInspectorSubtitle = "C++17 WASAPI Shared Raw / Exclusive / ASIO & JavaSound Inspector",
            bufferSectionTitle = "WASAPI / ASIO Buffer Quantum",
            latencyLabTitle = "Audio Driver & Buffer Latency Lab",
            zeroBacklogSubtitle = "Flushes queued WASAPI / ASIO capture frames every callback to eliminate drift.",
            btKeepAwakeTitle = "DAC / Headphone Keep-Awake (-78 dBFS)",
            btKeepAwakeSubtitle = "Sub-audible pilot prevents wireless headphone or USB DAC sleep between words.",
            loopbackTitle = "Acoustic Loopback Delay Measurement",
            loopbackSubtitle = "Hold one headphone earcup 2–4 cm from your microphone and click Measure to time real round-trip delay.",
            loopbackButtonLabel = "Measure Loopback Delay",
            dedicatedMapCamSubtitle = "Overhead Cam mode: joins audio-muted and streams cropped & keystoned 1080p tabletop view.",
            shortcutModifierLabel = "Ctrl",
            supportsBluetoothRouteSelection = false,
            supportsMicCaptureProfile = false,
            supportsAndroidDevicePresets = false,
            supportsSpatializerBypass = false,
            supportsSystemMediaVolumeControl = false,
            supportsKeepScreenAwakeToggle = false,
            supportsMapCamScreenDim = false,
            supportsMapCamLandscapeLock = false,
            supportsLinuxVirtualMic = false,
            guideTips = listOf(
                GuideTipSpec(
                    title = "01. Tabletop USB Mic & Audio Interface Placement",
                    body = "Position a boundary or condenser USB microphone near the center of the play surface and select it in the Windows WASAPI / ASIO Audio card above alongside wired studio headphones.",
                ),
                GuideTipSpec(
                    title = "02. WASAPI Shared Raw vs Exclusive vs ASIO",
                    body = "WASAPI Shared Raw bypasses Windows APO effects with minimal latency while letting other desktop apps mix audio cleanly. Switch to WASAPI Exclusive or ASIO Direct with a 48 kHz interface for single-burst sub-6 ms monitoring.",
                ),
                GuideTipSpec(
                    title = "03. Overstimulation & Clatter Protection",
                    body = "Use Ultra-Low Lag with the Conference Table EQ to suppress low HVAC rumble while lifting 1–3 kHz speech consonants. In noisy rooms, switch to Deep Noise for -20 dB downward expansion and a -2 dBFS brickwall limiter against dish and dice clatter.",
                ),
            ),
        )

        val LINUX = PlatformCapabilities(
            target = PlatformTarget.LINUX,
            displayName = "Linux",
            micCaptureSourceLabel = "Microphone Input",
            defaultUserName = "Linux Guest",
            audioInspectorTitle = "Linux Native Audio Inspector",
            audioInspectorSubtitle = "C++17 PipeWire RT / ALSA mmap & JavaSound Inspector",
            bufferSectionTitle = "PipeWire / ALSA Buffer Quantum",
            latencyLabTitle = "Audio Driver & Buffer Latency Lab",
            zeroBacklogSubtitle = "Flushes queued PipeWire / ALSA capture frames every callback to eliminate drift.",
            btKeepAwakeTitle = "DAC / Headphone Keep-Awake (-78 dBFS)",
            btKeepAwakeSubtitle = "Sub-audible pilot prevents wireless headphone or USB DAC sleep between words.",
            loopbackTitle = "Acoustic Loopback Delay Measurement",
            loopbackSubtitle = "Hold one headphone earcup 2–4 cm from your microphone and click Measure to time real round-trip delay.",
            loopbackButtonLabel = "Measure Loopback Delay",
            dedicatedMapCamSubtitle = "Overhead Cam mode: joins audio-muted and streams cropped & keystoned 1080p tabletop view.",
            shortcutModifierLabel = "Ctrl",
            supportsBluetoothRouteSelection = false,
            supportsMicCaptureProfile = false,
            supportsAndroidDevicePresets = false,
            supportsSpatializerBypass = false,
            supportsSystemMediaVolumeControl = false,
            supportsKeepScreenAwakeToggle = false,
            supportsMapCamScreenDim = false,
            supportsMapCamLandscapeLock = false,
            supportsLinuxVirtualMic = true,
            guideTips = listOf(
                GuideTipSpec(
                    title = "01. Tabletop USB Mic & Audio Interface Placement",
                    body = "Position a boundary or condenser USB microphone near the center of the play surface and choose the matching capture and headphone endpoints in the Linux PipeWire / ALSA Audio card above.",
                ),
                GuideTipSpec(
                    title = "02. PipeWire RT (64/48000) & ALSA mmap Tuning",
                    body = "PipeWire RT requests a low-latency 64-frame quantum at 48 kHz with RealtimeKit thread priority. For direct dedicated USB interfaces without desktop mixing, choose ALSA mmap.",
                ),
                GuideTipSpec(
                    title = "03. Using \"TableTalk Denoised Mic\" Virtual Source",
                    body = "Enable Expose \"TableTalk Denoised Mic\" in the hardware card to publish a denoised virtual PipeWire source for Discord, OBS, or browser VTT sessions while monitoring locally.",
                ),
            ),
        )

        val IOS = PlatformCapabilities(
            target = PlatformTarget.IOS,
            displayName = "iOS",
            micCaptureSourceLabel = "iPhone / iPad Mic",
            defaultUserName = "iOS Guest",
            audioInspectorTitle = "iOS CoreAudio & Bluetooth",
            audioInspectorSubtitle = "C++17 AURemoteIO & AVAudioSession Hardware Inspector",
            bufferSectionTitle = "CoreAudio IO Buffer Profile",
            latencyLabTitle = "CoreAudio Latency Lab",
            zeroBacklogSubtitle = "Flushes queued CoreAudio input frames every callback to eliminate drift.",
            btKeepAwakeTitle = "BT Keep-Awake (-78 dBFS)",
            btKeepAwakeSubtitle = "Sub-audible pilot prevents earbud A2DP sleep between words.",
            loopbackTitle = "Live Earbud Delay Measurement",
            loopbackSubtitle = "Hold one earbud 2–4 cm from your bottom mic and tap Measure to time real mouth-to-ear delay.",
            loopbackButtonLabel = "Measure Earbud Delay",
            dedicatedMapCamSubtitle = "Tripod mode: joins audio-muted, dims screen, and streams cropped & keystoned 1080p tabletop view.",
            shortcutModifierLabel = null,
            supportsBluetoothRouteSelection = true,
            supportsMicCaptureProfile = true,
            supportsAndroidDevicePresets = false,
            supportsSpatializerBypass = false,
            supportsSystemMediaVolumeControl = false,
            supportsKeepScreenAwakeToggle = true,
            supportsMapCamScreenDim = true,
            supportsMapCamLandscapeLock = false,
            supportsLinuxVirtualMic = false,
            guideTips = listOf(
                GuideTipSpec(
                    title = "01. Wired USB-C / Lightning Headsets",
                    body = "TableTalk locks capture to the built-in bottom microphone by default. Place your device flat on the table between speakers for zero wireless air delay (~3–6 ms).",
                ),
                GuideTipSpec(
                    title = "02. Bluetooth & AirPods Setup",
                    body = "AAC / A2DP preserves full-clarity music & vocal output paired with the built-in mic; switch to Bluetooth HFP (Low-Lag) when immediacy matters most.",
                ),
            ),
        )

        val MACOS = PlatformCapabilities(
            target = PlatformTarget.MACOS,
            displayName = "macOS",
            micCaptureSourceLabel = "Mac Microphone",
            defaultUserName = "Mac Guest",
            audioInspectorTitle = "macOS CoreAudio Inspector",
            audioInspectorSubtitle = "C++17 AUHAL & Mach Real-Time Hardware Inspector",
            bufferSectionTitle = "CoreAudio IO Buffer Profile",
            latencyLabTitle = "CoreAudio Latency Lab",
            zeroBacklogSubtitle = "Flushes queued CoreAudio input frames every callback to eliminate drift.",
            btKeepAwakeTitle = "DAC / Headphone Keep-Awake (-78 dBFS)",
            btKeepAwakeSubtitle = "Sub-audible pilot prevents wireless headphone or USB DAC sleep between words.",
            loopbackTitle = "Acoustic Loopback Delay Measurement",
            loopbackSubtitle = "Hold one headphone earcup 2–4 cm from your Mac microphone and click Measure to time real round-trip delay.",
            loopbackButtonLabel = "Measure Loopback Delay",
            dedicatedMapCamSubtitle = "Overhead Cam mode: joins audio-muted and streams cropped & keystoned 1080p tabletop view.",
            shortcutModifierLabel = "Cmd",
            supportsBluetoothRouteSelection = false,
            supportsMicCaptureProfile = false,
            supportsAndroidDevicePresets = false,
            supportsSpatializerBypass = false,
            supportsSystemMediaVolumeControl = false,
            supportsKeepScreenAwakeToggle = false,
            supportsMapCamScreenDim = false,
            supportsMapCamLandscapeLock = false,
            supportsLinuxVirtualMic = false,
            guideTips = listOf(
                GuideTipSpec(
                    title = "01. USB-C & Thunderbolt Audio Interfaces",
                    body = "Select dedicated CoreAudio Input and Output devices and enable Exclusive CoreAudio Hog Mode (64 frames · 1.3 ms) with Mach real-time priority.",
                ),
                GuideTipSpec(
                    title = "02. macOS Bluetooth & AirPods Routing",
                    body = "Pair a separate Mac or USB tabletop input microphone with Bluetooth AAC output headphones so macOS stays in high-clarity playback instead of bidirectional HFP.",
                ),
            ),
        )

        fun forTarget(target: PlatformTarget): PlatformCapabilities = when (target) {
            PlatformTarget.ANDROID -> ANDROID
            PlatformTarget.WINDOWS -> WINDOWS
            PlatformTarget.LINUX -> LINUX
            PlatformTarget.IOS -> IOS
            PlatformTarget.MACOS -> MACOS
        }

        fun detectDesktopFromOsName(osName: String = System.getProperty("os.name").orEmpty()): PlatformCapabilities {
            val lower = osName.lowercase()
            return when {
                lower.contains("win") -> WINDOWS
                lower.contains("mac") || lower.contains("darwin") -> MACOS
                else -> LINUX
            }
        }
    }
}
