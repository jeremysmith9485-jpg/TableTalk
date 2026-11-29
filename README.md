# TableTalk (Cross-Platform Native Audio)

**Current Version:** `0.2.0` (`versionCode = 12` / `CURRENT_PROJECT_VERSION = 12`, Desktop MSI `1.2.0` — see [CHANGELOG.md](CHANGELOG.md), [app/build.gradle.kts](app/build.gradle.kts), and [ios/project.yml](ios/project.yml))

100% native real-time tabletop voice isolation, amplification, tunable non-ANC headphone cancellation, Karaoke vocal monitoring, and Shared Table audio (`com.tabletalk.app`) across **Android** (tuned for **Amazon Alexa Tablet 8** & **Google Pixel 8a**), **Windows** (`WASAPI`/`ASIO` + Compose Desktop), **Linux** (`PipeWire RT`/`ALSA mmap` + Virtual Mic), **iPhone / iOS 16+**, and **macOS 13+ Universal2** (`AUHAL` + `MenuBarExtra`).

## Architecture
- **Shared C++17 DSP Core & Portable SIMD** ([core/dsp/TableTalkDsp.h](core/dsp/TableTalkDsp.h), [core/dsp/TableTalkDsp.cpp](core/dsp/TableTalkDsp.cpp), [core/dsp/TableTalkSimd.h](core/dsp/TableTalkSimd.h)):
  - Zero-lookahead `0.0 ms` 5-band LR4 crowd Wiener suppressor (`LOW_LATENCY`, `DEEP_DENOISE`), `KARAOKE` vocal monitor, parallel TNR clatter guard, `FeedbackHowlGuard`, **5-band WDRC soft-speech lift + skirt-coupled spike limiter**, **independent L/R 6-band per-ear EQ**, **1-tap `FxNLMS` headphone ANC calibration**, **`StereoBeamformer`** (24-tap Griffiths-Jim broadside), and optional `5.33 ms` **`NEURAL_FOCUS`** (`NeuralVoiceMask` STFT + 24-band ERB GRU-lite + causal NACF pitch-comb lock) with `ARM NEON` and `x86_64 AVX2/FMA` SIMD.
- **Shared Kotlin Core & Compose UI** ([shared/](shared/build.gradle.kts), [shared-ui/](shared-ui/src/main/kotlin/com/tabletalk/app/ui/TableToneApp.kt)): Pure-JVM DSP reference, `AncCalibrator`, `DuganAutomixer` (`0xA3` multi-sender mixing), zero-dependency `TableJson`, and adaptive Compose UI shared across Android and Desktop.
- **Android (`app/`)**: Zero-lock C++17 Oboe full-duplex engine (`AAudio` Exclusive/MMAP/ADPF, USB-C DAC pinning, LE Audio LC3 / BT SCO Low-Lag, API 29+ `MIC_DIRECTION_TOWARDS_USER`).
- **Windows & Linux (`desktop/`)**: Compose Multiplatform Desktop + `tabletalk_desktop_audio` C++ JNI driver (`WasapiAsioEngine.cpp` `IAudioClient3` Shared Raw/Exclusive/ASIO + `PipeWireAlsaEngine.cpp` `64/48000` RT + `"TableTalk Denoised Mic"` virtual PipeWire source + ALSA mmap) with automatic `javax.sound.sampled` fallback.
- **iPhone & macOS Universal2 (`ios/`)**: Native SwiftUI + `CoreAudio` `AURemoteIO` (iOS 16+) and `AUHAL` with `HogMode`, `Accelerate vDSP`, Mach RT time-constraint policy, and `MenuBarExtra` (`TableTalkMac`).

## Build, Test & Run (PowerShell / Bash)
```powershell
# All Kotlin modules, Android debug APK & Windows Desktop app bundle
.\gradlew.bat :shared:test :desktop:test :desktop:createDistributable :app:testDebugUnitTest :app:assembleDebug

# Standalone C++17 DSP Core tests (requires CMake + C++17 compiler)
cmake -S core/dsp -B build-dsp -DCMAKE_BUILD_TYPE=Release
cmake --build build-dsp
ctest --test-dir build-dsp --output-on-failure
```

GitHub Actions ([.github/workflows/build-tabletalk.yml](.github/workflows/build-tabletalk.yml)) builds and uploads all 5 targets on push/dispatch: CTest DSP Core, Android `.apk`, Windows `.msi`, Linux `.deb`, unsigned iOS `.ipa`, and Universal2 macOS `.dmg`.
