# TableTalk (Cross-Platform Native Audio & Tabletop Companion)

**Current Version:** `0.3.0` (`versionCode = 13` / `CURRENT_PROJECT_VERSION = 13`, Desktop MSI/DEB `1.3.0` — see [CHANGELOG.md](CHANGELOG.md), [app/build.gradle.kts](app/build.gradle.kts), [desktop/build.gradle.kts](desktop/build.gradle.kts), and [ios/project.yml](ios/project.yml))

100% native real-time tabletop voice isolation, tunable non-ANC headphone cancellation, Karaoke vocal monitoring, audio-first `2–6` player WebRTC VoIP, live keystoned overhead Map Cam, unified Square/Hex whiteboard battlemap with live pointers/pings, scanned multi-page character sheets with non-destructive vector ink, tabbed Notes, and Floating Quick-Reference Mini-Sheet (`com.tabletalk.app`) across **Android** (tuned for **Amazon Alexa Tablet 8** & **Google Pixel 8a**), **Windows** (`WASAPI`/`ASIO` + Compose Desktop), **Linux** (`PipeWire RT`/`ALSA mmap` + Virtual Mic), **iPhone / iOS 16+**, and **macOS 13+ Universal2** (`AUHAL` + `MenuBarExtra`).

## 4-Workspace Adaptive Console & Shortcuts
- **Audio**: Real-time Amplifier (`0.0 ms` crowd Wiener DSP, `FxNLMS` headphone ANC, `NEURAL_FOCUS`, Karaoke mode) + 6-band Per-Ear Vocal EQ.
- **Call & Map**: WebRTC Opus VoIP call controls, per-peer volume mixer, adaptive face cams (`720p -> 360p -> 180p -> PAUSED`), overhead Map Cam / Square & Hex Quick-Map whiteboard, `30 Hz` live colored laser pointers, and tap-to-ping ripples.
- **Sheet & Notes**: Multi-page camera/gallery/PDF Character Sheet scanner with keystone & paper cleanup, non-destructive vector ink markup, tabbed Notes with Sketch Mode, 1-tap switcher on phones, automatic Split View on tablets/desktop, and root-mounted **Floating Mini-Sheet** with Saved Zoom Crop.
- **Setup**: Shared Table host/join (`4-char` room codes + QR invites), Dedicated Map-Cam tripod mode, hardware audio inspector, and Desktop shortcuts:
  - `Ctrl/Cmd + Shift + M`: Mute / Unmute Mic (or Toggle Amplifier/Listener)
  - `Ctrl/Cmd + Shift + F`: Toggle Floating Quick-Reference Mini-Sheet
  - `Space` (hold on Battlemap): Temporary Laser Pointer (click to ping)
  - `Ctrl/Cmd + 1..4`: Switch workspaces

## Architecture
- **Shared C++17 DSP & AEC Core (`core/dsp/`)**: Zero-lookahead `0.0 ms` 5-band LR4 crowd Wiener suppressor, `TableTalkAec` PBFDAF echo canceller (`>= 18 dB` ERLE, double-talk guard, zero-latency headphone bypass), `FxNLMS` ANC calibration, `StereoBeamformer`, `NeuralVoiceMask`, and `ARM NEON` / `x86_64 AVX2/FMA` SIMD ([TableTalkDsp.h](core/dsp/TableTalkDsp.h), [TableTalkAec.h](core/dsp/TableTalkAec.h)).
- **Shared C++17 Vision Core (`core/vision/`)**: 8-DOF Hartley homography solver, Q8 bilinear direct & LUT `PerspectiveWarp`, `CleanPaper` shadow normalization, and `HighContrastBw` cleanup ([PerspectiveWarp.h](core/vision/PerspectiveWarp.h)).
- **Signaling & TURN (`server/signaling/`)**: TypeScript WebSocket signaling server (`/ws-table`, `/health`), `coturn` HMAC-SHA1 ephemeral TURN credentials, `6`-voice-peer cap, muted `map_cam` role, and binary relay fallback ([server.ts](server/signaling/src/server.ts)).
- **Shared Kotlin Core & Compose UI (`shared/`, `shared-ui/`)**: `VoipMeshCoordinator`, `VoipPeerAudioMixer`, `AdaptiveVideoController`, `KeystoneI420Warper`, `MapSyncChannel`, `CharacterSheetStore`, `SheetInkEngine`, `NotesStore`, `FloatingMiniSheetEngine`, and `WorkspaceLayoutEngine`.
- **Android (`app/`), Windows & Linux (`desktop/`), iPhone & macOS (`ios/`)**: Full platform-native audio engines (`Oboe`, `WASAPI/ASIO`, `PipeWire/ALSA`, `AURemoteIO`, `AUHAL`), PDF/photo sheet importers, camera pipelines, and SwiftUI parity.

## Build, Test & Run (PowerShell / Bash)
```powershell
# All Kotlin modules, Desktop native audio + JAR, headless layout checks & Android Debug APK
.\gradlew.bat --no-daemon :shared:test :desktop:test :desktop:buildDesktopNative :desktop:jar :app:testDebugUnitTest :app:assembleDebug

# WebRTC Signaling Server & 3-device rehearsal tests
Push-Location server\signaling; npm ci; npm test; Pop-Location

# Standalone C++17 DSP & Vision CTest suites (requires CMake + C++17 compiler)
cmake -S core/dsp -B build-dsp -DCMAKE_BUILD_TYPE=Release -DTABLETALK_DSP_BUILD_TESTS=ON; cmake --build build-dsp; ctest --test-dir build-dsp --output-on-failure
cmake -S core/vision -B build-vision -DCMAKE_BUILD_TYPE=Release -DTABLETALK_VISION_BUILD_TESTS=ON; cmake --build build-vision; ctest --test-dir build-vision --output-on-failure
```

GitHub Actions ([.github/workflows/build-tabletalk.yml](.github/workflows/build-tabletalk.yml)) runs 7 build & test jobs (`signaling-server`, `dsp-core-ctest`, `vision-core-ctest`, `android`, `windows`, `linux`, `apple`) and automatically publishes GitHub Releases on `v*` tags (`Android .apk`, `Windows .msi`, `Linux .deb`, `macOS Universal .dmg`, unsigned `iOS .ipa`, and `SHA256SUMS.txt`).
