# TableTalk Changelog

Version numbers are tracked here and defined in `app/build.gradle.kts` (`appVersionName` / `appVersionCode`) and `ios/TableTalk.xcodeproj` (`MARKETING_VERSION` / `CURRENT_PROJECT_VERSION`).

## v0.0.8 (Build 8)
- **Added Native iPhone (iOS 16+) Version (`ios/`)**:
  - **Shared C++17 DSP Core**: Compiles the exact same zero-lookahead [TableTalkDsp.h](app/src/main/cpp/TableTalkDsp.h) & [TableTalkDsp.cpp](app/src/main/cpp/TableTalkDsp.cpp) engine (5-band 0-ms crowd Wiener suppressor, 1.33-ms 257-bin STFT spectral crowd OM-LSA suppressor, parallel TNR clatter guard, `FeedbackHowlGuard`, 6-band vocal EQ, Room Sim, and Chime Synth).
  - **Lock-Free CoreAudio `AURemoteIO` Engine** ([CoreAudioEngine.mm](ios/TableTalk/Audio/CoreAudioEngine.mm), [TableTalkAudioBridge.mm](ios/TableTalk/Audio/TableTalkAudioBridge.mm)): Full-duplex C++/Objective-C++ audio unit running `AVAudioSessionModeMeasurement` (`TABLETOP_PURE`), 128-frame (`2.67 ms`) hardware IO buffer target, built-in iPhone mic lock (`AVAudioSessionPortBuiltInMic`) to avoid USB-C/Lightning headset feedback squeaks, live route-change auto-restart, and background audio mode.
  - **Native SwiftUI 4-Tab App** (`Amplifier`, `Vocal EQ`, `Shared Table`, `Tabletop`): Includes real-time telemetry/spectrum meters, CoreImage QR code invites, and wire-compatible Shared Table WebSocket streaming (`0xA1` PCM16 & `0xA2` 4-bit IMA-ADPCM) so iPhones and Android devices share rooms seamlessly.
  - **Xcode Project & Automated Cloud Build** ([ios/TableTalk.xcodeproj](ios/TableTalk.xcodeproj/project.pbxproj), [ios/project.yml](ios/project.yml), [.github/workflows/build-tabletalk.yml](.github/workflows/build-tabletalk.yml)): Builds both `TableTalk-v0.0.8-debug.apk` and an unsigned sideloadable `TableTalk-v0.0.8-ios-unsigned.ipa` on GitHub Actions (`macos-15`).

## v0.0.7 (Build 7)
- **Crowd-Targeted Background Noise Cancellation Upgrade** (validated against curated CC0 1.0 Public Domain indoor crowd recordings from Internet Archive *Red Library: Crowds Indoor 1* — restaurant, bar, large crowd murmur, and hall chatter):
  - **2.0 ms Spectral Crowd Suppressor (OM-LSA) in `DEEP_DENOISE`** (`SpectralCrowdSuppressor` in C++17 `TableTalkDsp` & Kotlin): Zero-allocation zero-padded 256-pt linear-convolution STFT (96-sample `sqrt(Hann)` window, 32-sample hop, 95-sample = 1.98 ms @ 48 kHz lookahead, exact unity COLA) with 8-window percentile Minimum Statistics, conditional IMCRA noise PSD estimation, Spectral Flatness + Local Peak Contrast foreground speech detector, OM-LSA gain with 3-bin anti-musical-noise smoothing, and parallel 0-ms high-band TNR clatter guard.
  - **Upgraded 0-ms `MultibandNoiseSuppressor` in `LOW_LATENCY`**: Replaced the `-36 dBFS` loud-crowd ceiling wall with a narrowband-tonality guard (`> 18 dB` above loudest other band) + 8-window (1.44 s) percentile Minimum Statistics tracker and crowd-aware Speech Presence Probability (`SPP`) adaptive oversubtraction so loud restaurant/bar crowd babble (`-30` to `-20 dBFS`) is firmly suppressed without choking modulated or continuous tonal speech.
  - **Latency Telemetry**: Added the 96-sample spectral lookahead (`2.0 ms @ 48 kHz`) to `NativeAudioEngine` latency telemetry when `DEEP_DENOISE` noise reduction is active.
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
