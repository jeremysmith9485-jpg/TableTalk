# TableTalk Changelog

Version numbers are tracked here with `gradle.properties` (`tabletalkVersion` / `tabletalkBuildNumber`) as the single source of truth across all 5 OS targets and `server/signaling`.

## v1.3.3 (Build 17)
- **Ultra-Low-Latency Windows USB Webcam Mic Capture & Tight WASAPI Render Pacing**:
  - Updated `configureLowLatencyClientProps` in [WasapiAsioEngine.cpp](desktop/native/win/WasapiAsioEngine.cpp) to request `AudioCategory_Other` / `AudioCategory_Media` with `AUDCLNT_STREAMOPTIONS_RAW` instead of `AudioCategory_Communications`, preventing Windows 11 from inserting high-latency (`25–45 ms`) Voice Clarity / System AEC lookahead APOs onto USB webcam microphones.
  - Replaced full-endpoint WASAPI Shared render stuffing (`renBufFrames - padding`) with a tight buffer-profile-aware `maxRenderTargetFrames` cap (`2×` burst in `1× Burst` mode) and minimal `burst`-frame pre-start priming, eliminating `15–40 ms` of dead OS render queue latency.
  - Added `IAudioClient3` `defP` retry + `capMinHns` `IAudioClient::Initialize` fallback, self-calibrating USB webcam packet tracking (`observedCapPacketFrames`), tight `AdaptiveAudioRing` `targetFill`/`primeFill` separation, and smooth crossfaded `trimExcess` (`zeroBacklogDrain`) in [TableTalkDsp.h](core/dsp/TableTalkDsp.h) and [WasapiAsioEngine.cpp](desktop/native/win/WasapiAsioEngine.cpp), cutting USB webcam ring buffering down to `~9 ms` with zero clicks.
  - Wired `bufferProfile`, `manualBufferFrames`, and `lockMinimumBuffer` across [DesktopNativeBridge.kt](desktop/src/main/kotlin/com/tabletalk/desktop/audio/DesktopNativeBridge.kt), [desktop_jni.cpp](desktop/native/desktop_jni.cpp), and [DesktopPreferences.kt](desktop/src/main/kotlin/com/tabletalk/desktop/data/DesktopPreferences.kt), added stale-buffer drain in `startJvmJavaSound`, and added C++ / Kotlin regression coverage in [dsp_core_test.cpp](core/dsp/tests/dsp_core_test.cpp) and [DesktopEngineTest.kt](desktop/src/test/kotlin/com/tabletalk/desktop/DesktopEngineTest.kt).

## v1.3.2 (Build 16)
- **Windows Native WASAPI/ASIO Audio Fix & Zero-Click Buffering**:
  - Fixed [desktop/build.gradle.kts](desktop/build.gradle.kts) CMake Ninja generator + compiler configuration and added static `/MT` MSVC runtime linkage in [desktop/native/CMakeLists.txt](desktop/native/CMakeLists.txt) so CI-built Windows MSIs always bundle `tabletalk_desktop_audio.dll` (and fail CI if missing).
  - Updated [WasapiAsioEngine.cpp](desktop/native/win/WasapiAsioEngine.cpp) to remove `AUDCLNT_STREAMOPTIONS_MATCH_FORMAT`, support 24-bit PCM conversion, resample mismatched capture-to-render sample rates (e.g., `16/44.1 kHz` USB mics to `48 kHz`), size `AdaptiveAudioRing` above capture period + render burst to eliminate `10 ms` starvation clicking, and fix Exclusive event-wait render pacing.
  - Increased `startJvmJavaSound` line buffering & silence priming in [DesktopAudioEngine.kt](desktop/src/main/kotlin/com/tabletalk/desktop/audio/DesktopAudioEngine.kt) and moved `DesktopViewModel` property initialization ahead of `init {}` in [DesktopViewModel.kt](desktop/src/main/kotlin/com/tabletalk/desktop/ui/DesktopViewModel.kt) to eliminate startup `NullPointerException` on the AWT EDT.
- **Android Reliable Sideload & Upgrade APK Packaging**:
  - Updated [app/build.gradle.kts](app/build.gradle.kts) and [build-tabletalk.yml](.github/workflows/build-tabletalk.yml) to package non-debuggable V1+V2+V3-signed Release APKs (`TableTalk-v1.3.2-release.apk`) and updated [sync-releases.ps1](scripts/sync-releases.ps1) to align/sign downloaded CI APKs with the consistent local signing certificate (`SHA-256: 66f0e2af...`).

## v1.3.1 (Build 15)
- **Strict Per-Platform Codecs, Settings & Terminology Isolation Across All 5 OSes**:
  - Added [PlatformCapabilities](shared/src/main/kotlin/com/tabletalk/app/model/PlatformCapabilities.kt) and [DesktopDriverBackend](desktop/src/main/kotlin/com/tabletalk/desktop/audio/DesktopNativeBridge.kt) target filtering so **Android** (Oboe/AAudio/OpenSL ES, LE Audio LC3, BT SCO, Spatializer bypass, Pixel 8a & Alexa Tab 8 presets/tips, Phone/Tablet Mic), **Windows** (`WASAPI Shared Raw`/`Exclusive`/`ASIO Direct`, `Ctrl + ...` shortcuts, Windows tips), and **Linux** (`PipeWire RT`/`ALSA mmap`, `"TableTalk Denoised Mic"` virtual mic, `Ctrl + ...` shortcuts, Linux tips) show only hardware controls, codecs, and terminology supported on that OS.
  - Restricted Shared Table WebSocket Relay codec pickers in both Kotlin (`StreamCodec.supportedRelayCodecs`) and Swift (`StreamCodec.supportedRelayCodecs`) to the two implemented relay codecs (`IMA-ADPCM 4:1` `0xA2` and `16-bit PCM` `0xA1`).
  - Separated `#if os(iOS)` vs `#if os(macOS)` CoreAudio controls, Bluetooth routes (`AAC / A2DP` vs `Bluetooth HFP`), buffer quantum labels (`128f/256f/512f` vs `64f/128f/256f`), mic labels, and guide cards across [TableTalkModels.swift](ios/TableTalk/Models/TableTalkModels.swift), [AmplifierView.swift](ios/TableTalk/Views/AmplifierView.swift), [TabletopGuideView.swift](ios/TableTalk/Views/TabletopGuideView.swift), [SharedTableView.swift](ios/TableTalk/Views/SharedTableView.swift), and [SharedTableClient.swift](ios/TableTalk/Network/SharedTableClient.swift).
  - Codified mandatory **Rule 4 (Per-Platform Codecs, Settings & Terminology Isolation)** in [AGENTS.md](AGENTS.md) and added automated unit & headless UI verification in [PlatformCapabilitiesTest.kt](shared/src/test/kotlin/com/tabletalk/app/model/PlatformCapabilitiesTest.kt), [DesktopEngineTest.kt](desktop/src/test/kotlin/com/tabletalk/desktop/DesktopEngineTest.kt), and [AdaptiveLayoutRenderTest.kt](desktop/src/test/kotlin/com/tabletalk/desktop/AdaptiveLayoutRenderTest.kt).

## v1.3.0 (Build 14)
- **Unified Multi-Platform Versioning (`1.3.0` / Build `14`)**:
  - Defined `tabletalkVersion=1.3.0` and `tabletalkBuildNumber=14` in [gradle.properties](gradle.properties) as the single source of truth consumed by [app/build.gradle.kts](app/build.gradle.kts) and [desktop/build.gradle.kts](desktop/build.gradle.kts) (aligning Android, iOS, macOS, Windows MSI, Linux DEB, and `server/signaling` onto the same `MAJOR >= 1` version required by WiX/MSI).
  - Updated [ios/project.yml](ios/project.yml), [project.pbxproj](ios/TableTalk.xcodeproj/project.pbxproj), [ContentView.swift](ios/TableTalk/Views/ContentView.swift), [Main.kt](desktop/src/main/kotlin/com/tabletalk/desktop/Main.kt), [TableToneApp.kt](shared-ui/src/main/kotlin/com/tabletalk/app/ui/TableToneApp.kt), [TabletopGuideSection.kt](shared-ui/src/main/kotlin/com/tabletalk/app/ui/screens/TabletopGuideSection.kt), and [package.json](server/signaling/package.json) to `1.3.0` (Build `14`), and updated [.github/workflows/build-tabletalk.yml](.github/workflows/build-tabletalk.yml) to read `tabletalkVersion` dynamically from `gradle.properties`.

## v0.3.0 (Build 13)
- **Audio-First WebRTC VoIP Mesh & Route-Aware Echo Cancellation (`TableTalkAec`)**:
  - Added zero-allocation C++17 PBFDAF acoustic echo canceller ([TableTalkAec.h](core/dsp/TableTalkAec.h), [TableTalkAec.cpp](core/dsp/TableTalkAec.cpp)) (`>= 18 dB` ERLE, double-talk protection, dynamic path shift re-convergence, `0.0 ms` headphone bypass preserving `FxNLMS` ANC) wired into Android Oboe, Desktop WASAPI/PipeWire/ALSA, and Apple CoreAudio (`AURemoteIO` / `AUHAL`).
  - Extended `server/signaling/` (`/ws-table`) and Docker `coturn` for `2–6` player VoIP signaling, ephemeral TURN credentials, `PeerRole` (`GM`, `PLAYER`, muted `MAP_CAM`), and `VoipMeshCoordinator` + `VoipPeerAudioMixer` (Dugan gain-sharing) across Kotlin and Swift.
- **Adaptive Face Cams & Live Keystoned Top-Down Map Cam (`core/vision/`)**:
  - Built C++17 `core/vision/PerspectiveWarp` (`HomographySolver`, direct/LUT bilinear Q8 warp, adaptive `CleanPaper` & `HighContrastBw` enhancement) plus zero-copy `KeystoneI420Warper` for `1080p @ 15–24 fps` overhead map streaming and muted **Dedicated Map-Cam** tripod mode.
  - Added adaptive face cam strip (`720p -> 360p -> 180p -> auto-pause`) with `4x` Opus audio priority and **Audio-Only Saver** toggle.
- **Unified Tactical Battlemap, Whiteboard Toolkit & `30 Hz` Live Pointers**:
  - Built `UnifiedMapCanvas` (`CAMERA_FEED` or `Square`/`Hex` `WHITEBOARD_GRID`), Quick-Map setup sheet, O(1) incremental offscreen ink caching, Pen, Wall Line, Circle/Cone AoE distance overlays, Eraser, Undo/Redo, PNG export, GM *"Allow Players to Draw"* lock, `30 Hz` named laser pointers, tap-to-ping ripples, and reliable late-joiner snapshot sync (`MapSyncChannel`).
- **Multi-Page Character Sheet Scanner, Vector Markup, Tabbed Notes & Floating Mini-Sheet**:
  - Implemented `CharacterSheetStore` and `SheetScannerScreen` / `SheetScannerView` supporting camera, gallery, and multi-page PDF import with 4-corner keystone editor, rotation, and shadow cleanup.
  - Added non-destructive `SheetCanvasView` vector ink layer (Pencil, Pen, Highlighter, Precision Eraser, Text/Number Stamp, stylus rejection), `NotesStore` & tabbed `NotesWorkspace` with per-note Sketch Mode, 1-tap `Character Sheet <-> Notes` / split view, and root-mounted draggable/resizable edge-snapping `FloatingSheetOverlay` with Saved Zoom Crop & Quick-Edit Ink.
- **Adaptive 4-Workspace 5-OS Shell & Full Verification**:
  - Unified Phone (`390x844`), Alexa Tablet 8 (`1340x800`), and Desktop (`1180x760`) around 4 workspaces (`Audio`, `Call & Map`, `Sheet & Notes`, `Setup`) with bottom bar / left rail navigation, Desktop shortcuts (`Ctrl/Cmd+Shift+M`, `Ctrl/Cmd+Shift+F`, `Space` hold-to-point, `Ctrl/Cmd+1..4`), headless `AdaptiveLayoutRenderTest`, `EndToEndTableRehearsalTest`, C++17 CTest suites (`core/dsp` & `core/vision`), and automated 8-job 5-OS CI & GitHub Release publishing.

## v0.2.0 (Build 12)
- **Shared C++17 DSP Core (`core/dsp/`) & Cross-Platform SIMD (`TableTalkSimd.h`)**:
  - Extracted `TableTalkDsp.h/.cpp` into `core/dsp/` with portable `ARM NEON` (`__aarch64__`) and `x86_64 AVX2/FMA` (`__AVX2__`) intrinsics and standalone `CMake` + `CTest` verification (`dsp_core_test.cpp`).
- **1-Tap `FxNLMS` Headphone ANC Calibration Sweep (`0.0 ms` Runtime Latency)**:
  - Added 3-second `45–450 Hz` logarithmic chirp (`AncCalibrator.kt`) and regularized Toeplitz Wiener deconvolver recovering each earbud pair's 32-tap sub-rate secondary path IR $\hat{S}(z)$, feeding Filtered-X NLMS (`+10.76 dB` verified gain over uncalibrated NLMS on dispersive buds).
- **5-Band Multiband WDRC Spike Limiting & Independent L/R Per-Ear Audiogram EQ**:
  - Upgraded the compressor to per-band LR4 spike limiting (clamps `5 kHz` silverware clinks by `>= 10 dB` with `< 0.6 dB` simultaneous `1.2 kHz` speech ducking), optional soft-consonant WDRC lift, and independent Left/Right 6-band EQ in Android Oboe stereo, Desktop, iOS, and macOS.
- **Native Windows, Linux, and macOS Universal2 Desktop Versions**:
  - Extracted `:shared` (pure Kotlin/JVM) and `shared-ui/` (shared Compose UI) and built `:desktop` (`WasapiAsioEngine.cpp` WASAPI `IAudioClient3` Shared Raw / Exclusive / dynamic ASIO + `PipeWireAlsaEngine.cpp` `64/48000` RT + `"TableTalk Denoised Mic"` PipeWire source + ALSA mmap fallback + `javax.sound.sampled` fallback) and `TableTalkMac` (`MacCoreAudioEngine.mm` `AUHAL` + `HogMode` + `MenuBarExtra`).
- **Optional Hybrid On-Device Neural Voice Focus (`ProcessingMode.NEURAL_FOCUS`)**:
  - Added streaming `5.33 ms` `512/256` `sqrt(Hann)` STFT + 24-band ERB GRU-lite spectral mask and primary-speaker pitch-comb lock (`F0*` in `85–320 Hz`) while keeping `LOW_LATENCY`, `DEEP_DENOISE`, `KARAOKE`, and `AdaptiveAncCanceller` at `0.0 ms`.
- **Multi-Mic Beamforming, Dugan Automixer & 5-OS CI**:
  - Added 24-tap `StereoBeamformer` (Griffiths-Jim broadside + API 29+ `MIC_DIRECTION_TOWARDS_USER`), `DuganAutomixer` (`0xA3` multi-sender framing keeping total mix gain $\le 1.0$), and 5-job GitHub Actions workflow (`dsp-core-ctest`, `android`, `windows`, `linux`, `apple`).

## v0.1.1 (Build 11)
- **Fast-Attack Spike Compressor (`compressorPercent`: `0–100%`)** across Android & iOS:
  - **Dual-Envelope Zero-Lookahead Peak Tamer** ([TableTalkDsp.cpp](app/src/main/cpp/TableTalkDsp.cpp), [DspProcessor.kt](app/src/main/java/com/tabletalk/app/audio/DspProcessor.kt), [AmplifierSection.kt](app/src/main/java/com/tabletalk/app/ui/screens/AmplifierSection.kt), [AmplifierView.swift](ios/TableTalk/Views/AmplifierView.swift)): Adds a dedicated **Spike Compressor** slider (default `40%`, bypassed in `UNPROCESSED` and defaulted to `0%` in Karaoke) combining a `0.12 ms / 16 ms` fast peak follower with a slew-guarded `85 ms / 140 ms` sustained envelope and continuous soft knee (`-6` to `-22 dBFS` threshold, `1.6:1` to `12:1` ratio) plus live `compGainReductionDb` clamping telemetry to suppress silverware clanks, coughs, and loud shouts without punching ducking holes in quiet speech.
- **Tunable Headphone Active Noise Cancellation (`AdaptiveAncCanceller`)** across Android & iOS:
  - **Turns Non-ANC Headphones Into Tunable ANC Headphones** ([TableTalkDsp.cpp](app/src/main/cpp/TableTalkDsp.cpp), [BiquadFilter.kt](app/src/main/java/com/tabletalk/app/audio/BiquadFilter.kt), [AmplifierSection.kt](app/src/main/java/com/tabletalk/app/ui/screens/AmplifierSection.kt), [AmplifierView.swift](ios/TableTalk/Views/AmplifierView.swift)): Adds a pre-HPF low-frequency reference path (`5 Hz` DC blocker + tunable `80–600 Hz` Butterworth LPF) with **Predictive NLMS** (sub-rate `~3 kHz` 40-tap Leaky NLMS forward predictor compensating headphone hardware latency on HVAC/engine/fan harmonics), **Direct Invert** (zero-lag broadband phase inversion + `0–25 ms` delay line), and **Hybrid** mode (`72%` predictive + `28%` direct `<110 Hz` sub-bass), plus continuous `-180°..+180°` quadrature all-pass **Phase Trim**, `0–100%` **Anti-Noise Strength** (`50%` = `1×` match, `100%` = `3×`), **Pure Quiet (Mute Voice)** mode, live `ancLockDb` telemetry, and automatic speaker Feedback Guard mute.

## v0.0.10 (Build 10)
- **Separate Input Gain (Mic Preamp) & Voice Boost Controls** across Android & iOS:
  - **Independent Front-End Headroom (`micGainDb`: `-12` to `+18 dB`, `0.5 dB` step, `0 dB` quick reset)** ([TableTalkDsp.cpp](app/src/main/cpp/TableTalkDsp.cpp), [DspProcessor.kt](app/src/main/java/com/tabletalk/app/audio/DspProcessor.kt), [AmplifierSection.kt](app/src/main/java/com/tabletalk/app/ui/screens/AmplifierSection.kt), [AmplifierView.swift](ios/TableTalk/Views/AmplifierView.swift)): Separates pre-DSP microphone preamp gain from post-DSP Voice Boost (`0` to `+24 dB`) with smooth `12 ms` gain ramping so loud tabletop voices can be padded before hitting the limiter while clean denoised voice can be boosted independently.

## v0.0.9 (Build 9)
- **Amazon Alexa Tablet 8 Hardware & Layout Optimization** (replaces legacy Kindle Fire HD 8 targeting):
  - **Device Detection & Telemetry** ([OboeBackendFormatter.kt](app/src/main/java/com/tabletalk/app/audio/OboeBackendFormatter.kt), [NativeAudioEngine.kt](app/src/main/java/com/tabletalk/app/audio/NativeAudioEngine.kt)): Identifies Alexa Tablet 8 (`ATROWI`, `ATROUWI`, codename `roselite`, MediaTek Kompanio 540 `MT8189`, Android 16) separately from legacy `KF*` Fire tablets.
  - **No-3.5mm-Jack Audio & 8.7" 5:3 Console**: Pins USB-C DAC/headset endpoints cleanly on Oboe Tier 1 (`OboeAudioEngine.cpp`), replaces the `Fire HD 8 Tabletop` preset and guide with `Alexa Tab 8 Tabletop` (USB-C / BT 5.3 LE Audio LC3 + `TABLETOP_PURE`), and uses orientation-aware breakpoints so the 8.7" `1340×800` display gets full-width tabs in portrait and the 2-column `Amplifier | Vocal EQ` console in landscape.
- **Added Karaoke / Vocal Practice Mode (`ProcessingMode.KARAOKE`)** across Android & iOS:
  - **One-Tap Practice Toggle**: Adds a one-tap **Karaoke / Vocal Practice** card on the Amplifier screen that configures `0.0 ms` full-range vocal monitoring (`0 dB` close-mic unity headroom, `60 Hz` plosive pop filter, bypassed LPF/noise suppressor/howl notch, Natural Flat EQ, `+4 dB` monitor gain, and transparent soft-knee peak limiting above `0.78`) and restores previous tabletop conversation settings when turned off.
  - **Backing-Track Mixing**: Opens Android Oboe in `SharingMode::Shared` (`ContentType::Music`) and iOS `AVAudioSession` with `.mixWithOthers` in Karaoke mode so YouTube, Spotify, or Apple Music backing tracks keep playing alongside live voice monitoring.

## v0.0.8 (Build 8)
- **Added Native iPhone (iOS 16+) Version (`ios/`)**:
  - **Shared C++17 DSP Core**: Compiles the exact same zero-lookahead [TableTalkDsp.h](app/src/main/cpp/TableTalkDsp.h) & [TableTalkDsp.cpp](app/src/main/cpp/TableTalkDsp.cpp) engine (5-band 0-ms crowd Wiener suppressor for both `LOW_LATENCY` and `DEEP_DENOISE`, parallel TNR clatter guard, `FeedbackHowlGuard`, 6-band vocal EQ, Room Sim, and Chime Synth).
  - **Lock-Free CoreAudio `AURemoteIO` Engine** ([CoreAudioEngine.mm](ios/TableTalk/Audio/CoreAudioEngine.mm), [TableTalkAudioBridge.mm](ios/TableTalk/Audio/TableTalkAudioBridge.mm)): Full-duplex C++/Objective-C++ audio unit running `AVAudioSessionModeMeasurement` (`TABLETOP_PURE`), 128-frame (`2.67 ms`) hardware IO buffer target, built-in iPhone mic lock (`AVAudioSessionPortBuiltInMic`) to avoid USB-C/Lightning headset feedback squeaks, live route-change auto-restart, and background audio mode.
  - **Native SwiftUI 4-Tab App** (`Amplifier`, `Vocal EQ`, `Shared Table`, `Tabletop`): Includes real-time telemetry/spectrum meters, CoreImage QR code invites, and wire-compatible Shared Table WebSocket streaming (`0xA1` PCM16 & `0xA2` 4-bit IMA-ADPCM) so iPhones and Android devices share rooms seamlessly.
  - **Xcode Project & Automated Cloud Build** ([ios/TableTalk.xcodeproj](ios/TableTalk.xcodeproj/project.pbxproj), [ios/project.yml](ios/project.yml), [.github/workflows/build-tabletalk.yml](.github/workflows/build-tabletalk.yml)): Builds both `TableTalk-v0.0.8-debug.apk` and an unsigned sideloadable `TableTalk-v0.0.8-ios-unsigned.ipa` on GitHub Actions (`macos-15`).

## v0.0.7 (Build 7)
- **Crowd-Targeted Background Noise Cancellation Upgrade** (validated against curated CC0 1.0 Public Domain indoor crowd recordings from Internet Archive *Red Library: Crowds Indoor 1* — restaurant, bar, large crowd murmur, and hall chatter):
  - **Unified 0-ms Crowd-Calibrated `MultibandNoiseSuppressor` across `LOW_LATENCY` & `DEEP_DENOISE`** (`TableTalkDsp` in C++17 & `BiquadFilter.kt` in Kotlin): Replaced the `-36 dBFS` loud-crowd ceiling wall with a narrowband + low-modulation sustained-tone guard (`bandDb > -48 dBFS` and either `> 11.5 dB` above loudest other band or `modDepth < 0.06` in `240–3800 Hz`), an 8-window (`1.20 s`) block-mean ~18th-percentile Minimum Statistics tracker with `40 ms` warmup gate, crowd-aware Speech Presence Probability (`SPP`) + Band-0 fundamental modulation cue, and smooth adaptive oversubtraction targeting the `240–1600 Hz` indoor crowd babble zone.
  - **`DEEP_DENOISE` 97 Hz 4th-Order HPF & Deep Crowd Wiener**: Pairs a voice-preserving `97 Hz` 4th-order HPF (at 90% NR) with `-24` to `-32 dB` per-band crowd attenuation depth, `1.38×` oversubtraction scaling, faster `42 ms` pause release, and stronger crowd-floor bias (`0.0 ms` algorithmic lookahead).
- Fixed high-pitched squeak / feedback whistle specific to **USB-C headphones**:
  - **Built-in Tabletop Mic Lock Across Fallback Tiers**: Kept `preferredMicDeviceId` active on Tiers 1, 2, and 3 in `openInputStreamLocked` so fallback never silently grabs the USB-C headset’s inline microphone.
  - **USB-C Shared Low-Latency + Clock-Drift Bridge**: Detects `TYPE_USB_HEADSET` and `TYPE_USB_DEVICE`; opens USB-C output in `SharingMode::Shared` + `Usage::Game` with `High` SRC quality and a `>= 4 ms` / `>= 2× burst` floor instead of finicky USB MMAP `Exclusive`, and bridges the USB-C DAC crystal vs. internal mic crystal cleanly via `AdaptiveAudioRing` (`~6 ms`).
  - **Live Route-Change Auto-Restart**: Automatically restarts the engine if plugging/unplugging USB-C headphones changes the active output device ID or USB route while listening.
  - **Zero-Delay Feedback / Howl Notch Guard (`FeedbackHowlGuard`)**: Detects sustained (`>= 65 ms`) unmodulated narrowband tones above `1.8 kHz` (`> -20 dBFS`) and smoothly engages a high-Q (`Q = 6.0`, `-18 dB`) notch + gentle duck without affecting modulated speech.

## v0.0.6 (Build 6)
- Upgraded background noise suppression to a **zero-lookahead 5-band hearing-aid DSP pipeline** in both C++ (`TableTalkDsp`) and reference Kotlin (`DspProcessor`):
  - **Phase-Coherent 5-Band LR4 Crossover Tree** (240 / 650 / 1600 / 3800 Hz with all-pass phase alignment and unity magnitude sum) running pre-EQ with 0 samples algorithmic delay.
  - **Modulation-Gated IMCRA Noise Floor**: Tracks per-band fast power vs. syllabic modulation depth so steady HVAC/crowd rumble adapts quickly while modulated speech never gets gated silent.
  - **Decision-Directed Per-Band Wiener Suppressor**: Separately suppresses low rumble (`< 240 Hz`) and high hiss (`> 3800 Hz`) even during active speech, with cross-band vocal presence protection in Bands 1 & 4.
  - **Zero-Delay Transient Clatter Guard (TNR)**: Fast-attack / slow-release impulse detector on Bands 3 & 4 softens silverware, dishes, and sharp clinks without muddying voice formants.

## v0.0.5 (Build 5)
- Core Engine Low-Latency Pack (Items 2–6):
  - **Synchronous Full-Duplex AAudio Path (Item 2)**: For same-clock wired, USB-C, and speaker routes on AAudio, `OboeAudioEngine` now reads microphone frames non-blocking directly inside `onAudioReady`, bypassing cross-thread ring priming latency while preserving `AdaptiveAudioRing` for asynchronous Bluetooth / OpenSL ES clocks.
  - **Native Hardware Format & Zero-SRC Tier 1 (Item 3)**: Opens streams with `AudioFormat::Unspecified` (converting `I16` / `I32` / `Float` inline with zero algorithmic delay and falling back cleanly if an exotic format appears), disables software conversions on native-rate Tier 1 output (`SampleRateConversionQuality::None`, `setPackageName`), and surfaces live `OboeExtensions::isMMapUsed()` and format tags (`F32`/`I16`/`I32`) in telemetry.
  - **ADPF & Oboe `LatencyTuner` (Item 4)**: Enables `setPerformanceHintEnabled(true)` (ADPF CPU clock/core hinting on API 33+) and integrates `oboe::LatencyTuner` honoring `lockMinimumBuffer` and the `>= 20 ms` BT SCO safety floor.
  - **`InputPreset::Unprocessed` Auto-Probe (Item 5)**: Queries `AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED` at runtime so Pixel 8a uses raw `Unprocessed` capture on Tier 1 while Fire HD 8 / older HALs fall back safely to `VoiceRecognition`.
  - **Bluetooth LE Audio / GMAP Guard (Item 6)**: Detects `TYPE_BLE_HEADSET` / `TYPE_BLE_SPEAKER` / `TYPE_BLE_BROADCAST` and keeps `Usage::Game` + `MODE_NORMAL` active instead of forcing Classic SCO / `MODE_IN_COMMUNICATION`.

## v0.0.4 (Build 4)
- Fixed robotic / garbled audio in **BT SCO Low-Lag** mode:
  - Replaced abrupt zero-padding and ring trimming in `OboeAudioEngine` with `AdaptiveAudioRing`, an adaptive fractional-drift SPSC ring buffer with soft crossfade on rare underruns/overruns to bridge asynchronous microphone and Bluetooth SCO radio clocks cleanly.
  - Upgraded Oboe resamplers from `SampleRateConversionQuality::Fastest` to `High` and stopped forcing `16000 Hz` in SCO mode so the HAL negotiates native wideband eSCO cleanly without double-resampling aliasing.
  - Opened Bluetooth SCO output streams in `SharingMode::Shared` with `Usage::VoiceCommunication` and enforced a `>= 20 ms` (`>= 2x burst`) SCO buffer floor to prevent Bluetooth PLC warbling.
  - Added SCO-aware DSP conditioning (`-3 dBFS` headroom ceiling at `0.72f`, `<= 5.5 kHz` low-pass roll-off, suppressed `5 kHz` boost and `-78 dBFS` pilot tone) and a `150 ms` eSCO negotiation settle window before opening Oboe streams.

## v0.0.3 (Build 3)
- **Fire HD 8 & Cross-Device Reliability Fixes (Eliminated Silence Across Settings)**:
  - Fixed Oboe startup race condition (`mRunning` set before `requestStart()` so audio callbacks never self-stop on first burst).
  - Switched to a **dual-callback lock-free mic ring** + **3-tier stream open fallback ladder** (`Exclusive` -> `LowLatency Shared` -> `PerformanceMode::None Shared`, native sample rate & unspecified device ID fallback) so every setting combination opens reliably on Fire OS 7/8 and Pixel 8a.
  - Added live `setBufferConfig()` resizing so changing Buffer Quantum (`1×`/`2×`/`4×`), Manual Buffer Size (`64f`..`512f`), or `Lock Minimum Buffer`, plus changing Processing Mode, Fidelity, or EQ, applies seamlessly with **zero stream restarts and zero audio dropouts**.
  - Hardened C++17 & Kotlin DSP against `NaN`/denormal latching (removed `-ffast-math`, added `std::isfinite` guards, reset filters on enable/rate change, and switched noise-floor tracking to time-based `[-80, -36] dBFS` so continuous speech is never gated silent).
  - Made Bluetooth SCO routing asynchronous with a 1500 ms `ACTION_SCO_AUDIO_STATE_UPDATED` handshake + graceful fallback and `STREAM_VOICE_CALL` volume binding.
  - Added a zero-frame mic watchdog fallback (`preferredMicDeviceId -> 0`) and automatic `RECORD_AUDIO` permission check when switching back from `Test Room Audio` to `Phone / Tablet Mic`.

## v0.0.2 (Build 2)
- Renamed app from `TableTone` to **TableTalk** across launcher label, header, notifications, and guide screens.
- Replaced blocking Java `AudioRecord`/`AudioTrack` loop with a zero-lock **C++17 Google Oboe (`1.11.0`) full-duplex engine** (`AAudio` Exclusive MMAP + `OpenSL ES` fallback) compiled for `arm64-v8a`, `armeabi-v7a`, and `x86_64`.
- Added real **Bluetooth SCO Low-Lag** routing (`MODE_IN_COMMUNICATION` on Pixel 8a and Fire HD 8), Classic A2DP high-lag detection, and one-tap **Pixel 8a Ultra-Low** / **Fire HD 8 Tabletop** latency presets.
- Added 2-column responsive layout for 8-inch landscape tablets (Amazon Fire HD 8) and versioned APK output (`TableTalk-v0.0.2-debug.apk`).

## v0.0.1 (Build 1)
- Initial native Kotlin + Jetpack Compose replication of `tabletone.ai.studio`.
