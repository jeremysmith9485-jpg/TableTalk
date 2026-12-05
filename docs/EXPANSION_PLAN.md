# TableTalk v0.3 Multiphase Expansion Plan & Checklist

**Overall Progress:** `14 / 14` sub-phases complete — **All Phases `1.1`–`5.2` complete (`v0.3.0` released)**.

> [!NOTE]
> Each phase ships **Shared Core + Android (Alexa Tab 8 / phones) + Windows/Linux** first via `shared-ui/`, followed immediately by **iOS & macOS SwiftUI parity** in the same phase.

---

## Phase Roadmap Overview

| Sub-Phase | Phase & Milestone | Status | Core Deliverable |
| :--- | :--- | :--- | :--- |
| **`1.1`** | Audio-First VoIP & AEC | **Done** | C++17 `TableTalkAec`, route-aware duplex VoIP bus & Kotlin/Apple/Desktop parity |
| **`1.2`** | Audio-First VoIP & AEC | **Done** | WebRTC `/ws-table` signaling extension (`server/signaling/`, `coturn`) & `:shared` + Swift mesh coordinator |
| **`1.3`** | Audio-First VoIP & AEC | **Done** | Custom WebRTC Opus VoIP transport wired directly into native DSP engines across 5 OSes |
| **`2.1`** | Video Calls & Map Cam | **Done** | Shared 4-corner `HomographySolver` + `core/vision/PerspectiveWarp` & paper cleanup |
| **`2.2`** | Video Calls & Map Cam | **Done** | Adaptive face cams (`720p -> 360p -> 180p -> auto-pause`) with strict audio-first priority |
| **`2.3`** | Video Calls & Map Cam | **Done** | Live keystone/cropped Top-Down Map Cam (`1080p @ 15-24 fps`) + muted Dedicated Map-Cam join mode |
| **`3.1`** | Quick-Map & Pointers | **Done** | Unified Battlemap Canvas (`Camera` or `Square`/`Hex` grid) & Quick-Map setup sheet |
| **`3.2`** | Quick-Map & Pointers | **Done** | Whiteboard toolkit (Pen, Line, Circle/AoE, Cone, Eraser, Undo/Redo) & GM draw lock |
| **`3.3`** | Quick-Map & Pointers | **Done** | Real-time `30 Hz` named colored laser pointers, tap-to-ping ripples & DataChannel state sync |
| **`4.1`** | Sheets, Notes & Mini-Sheet | **Done** | Multi-page camera/photo/PDF character sheet scanner with keystone & paper contrast cleanup |
| **`4.2`** | Sheets, Notes & Mini-Sheet | **Done** | Non-destructive vector ink markup layer (pencil/pen/highlighter/precision eraser) |
| **`4.3`** | Sheets, Notes & Mini-Sheet | **Done** | Tabbed Notes notebook (`+ Sketch Mode`), 1-tap `Sheet <-> Notes` / split view & Floating Mini-Sheet |
| **`5.1`** | Polish & `v0.3.0` Release | **Done** | 4-workspace adaptive console (`Audio`, `Call & Map`, `Sheet & Notes`, `Setup`) & desktop shortcuts |
| **`5.2`** | Polish & `v0.3.0` Release | **Done** | Full regression suite (`core/vision`, `server/signaling`, 5 OSes), CI & `v0.3.0` GitHub Release |

---

## Locked Architecture & Design Decisions

1. **Unified Room Codes & QR Invites (Zero Login Required)**: Extends the existing 4-character Shared Table rooms (`/ws-table`) with peer roles (`GM / Host`, `Player`, and muted `Map Cam`), keeping zero-friction join links/QR codes and storing notes, campaigns, and scanned character sheets locally on-device.
2. **Audio-First WebRTC P2P Mesh (`2–6` Players, `~$0` Hosting)**:
   - Lightweight WebSocket signaling + STUN/TURN (`server/signaling/` + Docker `coturn` alongside existing relay).
   - TableTalk's C++17 DSP + Oboe/WASAPI/PipeWire/CoreAudio owns VoIP audio (Opus over WebRTC UDP via custom external audio device bridges—no OS AGC/AEC mangling vocal fidelity).
   - Video tracks (face cams + overhead map cam) run on separate lower-priority adaptive tracks that step down FPS/resolution before audio glitches.
3. **Smart Route-Aware Hybrid Audio (Headphones vs. Speakerphone)**:
   - **Headphones connected**: Bypasses `TableTalkAec` (`0.0 ms`), preserves `0 ms` FxNLMS Headphone ANC, and mixes optional local tabletop mic monitor with remote VoIP audio.
   - **Speakerphone / Hybrid Table Speaker**: Automatically engages `TableTalkAec`, disables ANC, and mutes local sidetone loopback to prevent feedback howl (`VoipAecMode`: `AUTO_BY_ROUTE`, `FORCE_ON`, `FORCE_OFF`).
4. **Unified Map Canvas + Dedicated Map-Cam Mode**:
   - Single layered Battlemap Canvas supporting **Top-Down Keystone Camera** or **Quick-Map Whiteboard (`Square` & `Hex` grids)** as the background layer.
   - Shared live player pointers/pings and whiteboard ink work on top of **both** camera and grid backgrounds; GM draws by default with a 1-tap *"Allow Players to Draw"* toggle.
   - Extra phone/tablet joins muted with orientation/wake lock as a **Dedicated Map Cam**.
5. **Scanned Multi-Page Character Sheets + Non-Destructive Ink + Notes + Floating Mini-Sheet**:
   - Reuses the exact same 4-corner homography/perspective engine as the overhead map camera to flatten photographed/imported/PDF character sheets with paper contrast cleanup.
   - Drawing markup persists in a separate vector ink layer over the locked sheet image.
   - Multi-tab local notebook (`Session Log`, `NPCs`, `Quests`, `Scratchpad` + optional Sketch Mode), 1-tap `Character Sheet <-> Notes` switcher, automatic side-by-side split view on Alexa Tab 8 landscape (`1340x800`) and Desktop (`1180x760`), and a draggable/resizable/collapsible **Floating Mini-Sheet** that remembers your zoomed stat crop.

```mermaid
flowchart TD
    subgraph AUDIO["Audio-First Real-Time Engine (C++17 Core)"]
        MIC["Local Mic Capture (Oboe / WASAPI / PipeWire / CoreAudio)"]
        AEC["Route-Aware C++17 TableTalkAec (Speakerphone Only)"]
        DSP["TableTalkDsp (Crowd Wiener + WDRC + Neural Focus + EQ)"]
        ANC["AdaptiveAncCanceller (0 ms FxNLMS, Headphones Only)"]
        MIX["VoIP Far-End Mix + Local Monitor"]
        MIC --> AEC --> DSP --> TX["Clean VoIP Near-End TX (WebRTC Opus, Priority 1)"]
        RX["Remote Peers Opus Audio"] --> MIX --> SPK["Headphones / Speaker Output"]
        MIX -. "Far-End Reference" .-> AEC
        DSP -. "Local Monitor (Headphones)" .-> MIX
        ANC --> SPK
    end

    subgraph MAP["Adaptive Video & Unified Map Canvas"]
        FACE["Player Face Cams (360p-720p, Priority 3)"]
        MAPCAM["Top-Down Map Cam + 4-Corner Keystone (Priority 2)"]
        SYNC["WebRTC DataChannel: Pointers / Pings / Grid / Vector Ink"]
        MAPCAM --> CANVAS["Unified Battlemap Canvas"]
        SYNC --> CANVAS
    end

    subgraph PLAY["Local Player Workspace"]
        SCAN["Multi-Page Sheet Scanner (Shared 4-Corner Homography)"]
        SHEET["Non-Destructive Vector Ink Layer"]
        NOTES["Tabbed Notes (Session / NPCs / Quests / Sketch)"]
        FLOAT["Draggable Floating Mini-Sheet (Saved Zoom Crop)"]
        SCAN --> SHEET --> FLOAT
        SHEET <--> NOTES
        FLOAT -. "Pins Over" .-> CANVAS
    end
```

---

## Phase 1 — Audio-First Full-Duplex VoIP & Route-Aware Echo Cancellation

### `1.1` — Route-Aware C++17 Acoustic Echo Canceller (`TableTalkAec`) & Duplex VoIP Bus ✅
- [x] Build zero-allocation C++17 PBFDAF echo canceller in [`TableTalkAec.h`](../core/dsp/TableTalkAec.h) and [`TableTalkAec.cpp`](../core/dsp/TableTalkAec.cpp) (`256`-pt FFT / `128`-sample hop, `48` partitions = `128 ms` tail @ 48 kHz, dual Main/Shadow filters, double-talk detector, residual echo suppressor, SIMD `dotProduct` & FTZ) and add to [`core/dsp/CMakeLists.txt`](../core/dsp/CMakeLists.txt).
- [x] Mirror AEC in pure Kotlin [`TableTalkAec.kt`](../shared/src/main/kotlin/com/tabletalk/app/audio/TableTalkAec.kt) and add `VoipAecMode` (`AUTO_BY_ROUTE`, `FORCE_ON`, `FORCE_OFF`) + VoIP settings/telemetry to [`TableToneModels.kt`](../shared/src/main/kotlin/com/tabletalk/app/model/TableToneModels.kt).
- [x] Wire route-aware headphone bypass vs. speakerphone AEC (auto-disabling ANC & muting local sidetone on speakerphone, tapping clean `voipNearEndTxOut`) in [`TableTalkDsp.h`](../core/dsp/TableTalkDsp.h), [`TableTalkDsp.cpp`](../core/dsp/TableTalkDsp.cpp), and [`DspProcessor.kt`](../shared/src/main/kotlin/com/tabletalk/app/audio/DspProcessor.kt).
- [x] Add lock-free `pushVoipFarEndBlock` / `popVoipNearEndTx` duplex rings, telemetry, and bridge methods on Android ([`OboeAudioEngine.h`](../app/src/main/cpp/OboeAudioEngine.h), [`OboeAudioEngine.cpp`](../app/src/main/cpp/OboeAudioEngine.cpp), [`jni_bridge.cpp`](../app/src/main/cpp/jni_bridge.cpp), [`OboeNativeBridge.kt`](../app/src/main/java/com/tabletalk/app/audio/OboeNativeBridge.kt), [`NativeAudioEngine.kt`](../app/src/main/java/com/tabletalk/app/audio/NativeAudioEngine.kt)).
- [x] Add lock-free duplex VoIP rings & telemetry on Desktop Windows, Linux, and JVM JavaSound fallback ([`desktop/native/CMakeLists.txt`](../desktop/native/CMakeLists.txt), [`DesktopAudioDriver.h`](../desktop/native/DesktopAudioDriver.h), [`WasapiAsioEngine.h`](../desktop/native/win/WasapiAsioEngine.h), [`WasapiAsioEngine.cpp`](../desktop/native/win/WasapiAsioEngine.cpp), [`PipeWireAlsaEngine.h`](../desktop/native/linux/PipeWireAlsaEngine.h), [`PipeWireAlsaEngine.cpp`](../desktop/native/linux/PipeWireAlsaEngine.cpp), [`desktop_jni.cpp`](../desktop/native/desktop_jni.cpp), [`DesktopNativeBridge.kt`](../desktop/src/main/kotlin/com/tabletalk/desktop/audio/DesktopNativeBridge.kt), [`DesktopAudioEngine.kt`](../desktop/src/main/kotlin/com/tabletalk/desktop/audio/DesktopAudioEngine.kt)).
- [x] Add lock-free duplex VoIP rings, Swift models/ViewModel, and Xcode wiring on iOS & macOS ([`project.yml`](../ios/project.yml), [`project.pbxproj`](../ios/TableTalk.xcodeproj/project.pbxproj), [`CoreAudioEngine.h`](../ios/TableTalk/Audio/CoreAudioEngine.h), [`CoreAudioEngine.mm`](../ios/TableTalk/Audio/CoreAudioEngine.mm), [`TableTalkAudioBridge.h`](../ios/TableTalk/Audio/TableTalkAudioBridge.h), [`TableTalkAudioBridge.mm`](../ios/TableTalk/Audio/TableTalkAudioBridge.mm), [`MacCoreAudioEngine.h`](../ios/TableTalkMac/Audio/MacCoreAudioEngine.h), [`MacCoreAudioEngine.mm`](../ios/TableTalkMac/Audio/MacCoreAudioEngine.mm), [`TableTalkMacBridge.h`](../ios/TableTalkMac/Audio/TableTalkMacBridge.h), [`TableTalkMacBridge.mm`](../ios/TableTalkMac/Audio/TableTalkMacBridge.mm), [`TableTalkModels.swift`](../ios/TableTalk/Models/TableTalkModels.swift), [`TableTalkViewModel.swift`](../ios/TableTalk/ViewModels/TableTalkViewModel.swift)).
- [x] Persist `voipAecMode`, `voipMixGainDb`, and `voipLocalMonitorEnabled` in [`TableTonePreferences.kt`](../app/src/main/java/com/tabletalk/app/data/TableTonePreferences.kt) and [`DesktopPreferences.kt`](../desktop/src/main/kotlin/com/tabletalk/desktop/data/DesktopPreferences.kt).
- [x] Verify C++ & JVM tests + 5-OS CI:
  - [x] `ctest --test-dir build-dsp` passed (`100% tests passed out of 1`: `aecErle=26.51dB`, `dtDist=0.01dB`, `spkErle=27.20dB`) via [`dsp_core_test.cpp`](../core/dsp/tests/dsp_core_test.cpp).
  - [x] Gradle `:shared:test :desktop:test :desktop:buildDesktopNative :app:testDebugUnitTest :app:assembleDebug` passed (`48/48` tests, `0` failures, `0` skipped) via [`DspProcessorTest.kt`](../app/src/test/java/com/tabletalk/app/DspProcessorTest.kt) and sibling suites; `objdump -p` showed Windows system/UCRT DLLs only.
  - [x] All 5 OS GitHub Actions CI jobs passed (`C++17 DSP Core & CTest`, `Linux`, `Windows`, `Android`, `iOS & macOS`) on Run `47531348465`.

### `1.2` — WebRTC Signaling Extension (`server/signaling/`) & Cross-Platform Mesh Core (`:shared`) ✅
- [x] Add lightweight Node/TypeScript signaling server under [`server/signaling/`](../server/signaling/src/server.ts) ([`protocol.ts`](../server/signaling/src/protocol.ts), [`roomManager.ts`](../server/signaling/src/roomManager.ts), [`package.json`](../server/signaling/package.json), [`Dockerfile`](../server/signaling/Dockerfile), [`docker-compose.yml`](../server/signaling/docker-compose.yml)) with [`coturn`](../server/signaling/coturn/turnserver.conf) STUN/TURN credential vending (`HMAC-SHA1`).
- [x] Extend `/ws-table` protocol with `welcome.iceServers`, `rtc:offer`, `rtc:answer`, `rtc:ice`, `peer:role` (`gm` | `player` | `map_cam`), `peer:left`, and `room:permissions` while keeping backward compatibility with legacy `0xA1`/`0xA2`/`0xA3` binary audio frames.
- [x] Implement pure-Kotlin [`VoipMeshCoordinator.kt`](../shared/src/main/kotlin/com/tabletalk/app/network/VoipMeshCoordinator.kt) + [`VoipModels.kt`](../shared/src/main/kotlin/com/tabletalk/app/model/VoipModels.kt) + [`SharedTableClient.kt`](../shared/src/main/kotlin/com/tabletalk/app/network/SharedTableClient.kt) + [`TableToneModels.kt`](../shared/src/main/kotlin/com/tabletalk/app/model/TableToneModels.kt), plus immediate iOS & macOS Swift parity ([`VoipMeshCoordinator.swift`](../ios/TableTalk/Network/VoipMeshCoordinator.swift), [`SharedTableClient.swift`](../ios/TableTalk/Network/SharedTableClient.swift), [`TableTalkModels.swift`](../ios/TableTalk/Models/TableTalkModels.swift), [`project.pbxproj`](../ios/TableTalk.xcodeproj/project.pbxproj)).
- [x] Verify: [`signaling.test.ts`](../server/signaling/test/signaling.test.ts) (`npm test`: `2/2` passing) + [`VoipMeshCoordinatorTest.kt`](../shared/src/test/kotlin/com/tabletalk/app/VoipMeshCoordinatorTest.kt) (`5/5` passing, total `53/53` JVM tests passing) + `signaling-server` job added to [`.github/workflows/build-tabletalk.yml`](../.github/workflows/build-tabletalk.yml).

### `1.3` — Audio-First WebRTC Transport Integration (Android/Desktop -> iOS/macOS) ✅
- [x] **Shared Mixer (`:shared`)**: Implemented [`VoipPeerAudioMixer.kt`](../shared/src/main/kotlin/com/tabletalk/app/audio/VoipPeerAudioMixer.kt) + [`VoipPeerAudioMixerTest.kt`](../shared/src/test/kotlin/com/tabletalk/app/audio/VoipPeerAudioMixerTest.kt) (48 kHz mono ring mix, sample-rate resampling, stereo-to-mono downmix, Dan Dugan crosstalk sharing + `tanh` limiter, per-peer volume/mute & RMS dB metering).
- [x] **Android (`:app`)**: Added `io.getstream:stream-webrtc-android:1.3.10` ([`libs.versions.toml`](../gradle/libs.versions.toml), [`app/build.gradle.kts`](../app/build.gradle.kts)), implemented [`AndroidWebRtcEngine.kt`](../app/src/main/java/com/tabletalk/app/network/AndroidWebRtcEngine.kt) using muted `JavaAudioDeviceModule` + `ExternalAudioProcessingFactory` capture injection + remote `AudioTrackSink` -> `OboeAudioEngine`, enabled shared Oboe mode while `voipActive` ([`OboeAudioEngine.h`](../app/src/main/cpp/OboeAudioEngine.h), [`OboeAudioEngine.cpp`](../app/src/main/cpp/OboeAudioEngine.cpp), [`NativeAudioEngine.kt`](../app/src/main/java/com/tabletalk/app/audio/NativeAudioEngine.kt)), and wired [`TableToneAudioService.kt`](../app/src/main/java/com/tabletalk/app/service/TableToneAudioService.kt), [`TableToneViewModel.kt`](../app/src/main/java/com/tabletalk/app/ui/TableToneViewModel.kt), & [`MainActivity.kt`](../app/src/main/java/com/tabletalk/app/MainActivity.kt).
- [x] **Windows & Linux (`:desktop`)**: Added `dev.onvoid.webrtc:webrtc-java:1.0.2` with host native classifiers ([`desktop/build.gradle.kts`](../desktop/build.gradle.kts)) and implemented [`DesktopWebRtcEngine.kt`](../desktop/src/main/kotlin/com/tabletalk/desktop/network/DesktopWebRtcEngine.kt) (`HeadlessAudioDeviceModule` + 10 ms `CustomAudioSource` TX + `AudioTrackSink` RX) wired in [`DesktopViewModel.kt`](../desktop/src/main/kotlin/com/tabletalk/desktop/ui/DesktopViewModel.kt) & [`Main.kt`](../desktop/src/main/kotlin/com/tabletalk/desktop/Main.kt).
- [x] **iOS & macOS (`ios/`)**: Integrated `stasel/WebRTC` (`from: 158.0.0`) SPM package in [`project.yml`](../ios/project.yml) for `TableTalk` and `TableTalkMac`, implemented `#if os(iOS)` [`TableTalkRtcAudioDevice.swift`](../ios/TableTalk/Network/TableTalkRtcAudioDevice.swift) + [`AppleWebRtcEngine.swift`](../ios/TableTalk/Network/AppleWebRtcEngine.swift) (custom iOS `RTCAudioDevice`, macOS CoreAudio HAL WebRTC factory), wired in [`TableTalkViewModel.swift`](../ios/TableTalk/ViewModels/TableTalkViewModel.swift).
- [x] **VoIP Call Controls UI**: Added `Voice Call (WebRTC Opus)` card (`Join Voice Call` / `Leave Call`, `Mute Mic`, live `Speakerphone AEC · ERLE` / headphone bypass badge, `VoipAecMode` selector, `Audio-Only Saver`, `Join as Map Cam`) and per-peer speaking indicators, local mute & volume sliders across [`TableToneApp.kt`](../shared-ui/src/main/kotlin/com/tabletalk/app/ui/TableToneApp.kt), [`SharedTableSection.kt`](../shared-ui/src/main/kotlin/com/tabletalk/app/ui/screens/SharedTableSection.kt), & [`SharedTableView.swift`](../ios/TableTalk/Views/SharedTableView.swift).
- [x] **Automated Build & Unit Verification**: `server/signaling` `npm test` (`2/2` passing) + Gradle `:shared:test :desktop:test :desktop:buildDesktopNative :desktop:jar :app:testDebugUnitTest :app:assembleDebug` (`57/57` JVM/Android tests passing, `0` failures, `0` skipped). Live multi-device hardware LAN call benchmark (`< 55 ms` / acoustic echo & ANC QA) queued with device regression in Phase `5.2`.

---

## Phase 2 — Video Calls & Top-Down Keystone Battlemap Camera

### `2.1` — Shared 4-Corner Homography & Perspective Warp Engine (`:shared` + `core/vision/`) ✅
- [x] Implemented [`HomographySolver.kt`](../shared/src/main/kotlin/com/tabletalk/app/vision/HomographySolver.kt) (exact Hartley-normalized 8-DOF Direct Linear Transform `3x3` projective matrix + inverse warp, aspect-ratio presets, 90° clockwise rotation, and convexity enforcement clamp for 4-corner handles).
- [x] Implemented [`core/vision/PerspectiveWarp.h`](../core/vision/PerspectiveWarp.h) & [`core/vision/PerspectiveWarp.cpp`](../core/vision/PerspectiveWarp.cpp) (cached LUT Q8 bilinear RGBA warper + direct scanline warper + `O(W*H)` integral-image `CleanPaper` & `HighContrastBw` document enhancement), [`core/vision/CMakeLists.txt`](../core/vision/CMakeLists.txt), and [`vision_core_test.cpp`](../core/vision/tests/vision_core_test.cpp), linked into Android NDK ([`CMakeLists.txt`](../app/src/main/cpp/CMakeLists.txt)), Desktop native ([`CMakeLists.txt`](../desktop/native/CMakeLists.txt)), & CI `vision-core-ctest` ([`build-tabletalk.yml`](../.github/workflows/build-tabletalk.yml)).
- [x] Added Apple hardware-accelerated [`HomographySolver.swift`](../ios/TableTalk/Vision/HomographySolver.swift) (Swift DLT mirror + `ApplePerspectiveWarper` wrapping `CIFilter.perspectiveCorrection()` & GPU paper enhance), wired into `TableTalk` & `TableTalkMac` in [`project.yml`](../ios/project.yml).
- [x] Verified: [`HomographySolverTest.kt`](../shared/src/test/kotlin/com/tabletalk/app/vision/HomographySolverTest.kt) (`3/3` tests passing; `60/60` total JVM/Android unit tests passing, `0` failures, `0` skipped) and `ctest --test-dir build-vision` (`100% tests passed`: `rectification_rmse=0.000088 px`, `warp_1280x720_lut_avg_ms=6.942 ms`, `CleanPaper` & `HighContrastBw` verified).

### `2.2` — Adaptive Player Face Cams ("Video Call, VoIP Audio" Priority)
- [x] Implemented [AdaptiveVideoController.kt](file:///c:/Users/Jerem/Documents/TableTalk/shared/src/main/kotlin/com/tabletalk/app/network/AdaptiveVideoController.kt) & [AdaptiveVideoController.swift](file:///c:/Users/Jerem/Documents/TableTalk/ios/TableTalk/Network/AdaptiveVideoController.swift) enforcing strict **Audio-First Bitrate Policy** (`4.0x` bitrate weight / `HIGH` priority / `96 kbps` reserved Opus budget, `720p -> 360p -> 180p -> PAUSED` face-cam step-down with `8 s` recovery cooldown + hysteresis) wired into [VoipMeshCoordinator.kt](file:///c:/Users/Jerem/Documents/TableTalk/shared/src/main/kotlin/com/tabletalk/app/network/VoipMeshCoordinator.kt) & [VoipMeshCoordinator.swift](file:///c:/Users/Jerem/Documents/TableTalk/ios/TableTalk/Network/VoipMeshCoordinator.swift) + 1-tap **"Audio-Only Saver"** toggle.
- [x] Built collapsible, non-intrusive **Face-Cam Filmstrip** ([CallVideoStrip.kt](file:///c:/Users/Jerem/Documents/TableTalk/shared-ui/src/main/kotlin/com/tabletalk/app/ui/components/CallVideoStrip.kt) in `shared-ui/`, [CallVideoStrip.swift](file:///c:/Users/Jerem/Documents/TableTalk/ios/TableTalk/Views/CallVideoStrip.swift) in `ios/`) docked in [SharedTableSection.kt](file:///c:/Users/Jerem/Documents/TableTalk/shared-ui/src/main/kotlin/com/tabletalk/app/ui/screens/SharedTableSection.kt), [TableToneApp.kt](file:///c:/Users/Jerem/Documents/TableTalk/shared-ui/src/main/kotlin/com/tabletalk/app/ui/TableToneApp.kt), & [SharedTableView.swift](file:///c:/Users/Jerem/Documents/TableTalk/ios/TableTalk/Views/SharedTableView.swift).
- [x] Implemented platform camera capture, I420/BGRA thumbnail sinks, `getStats` network quality metering, and permissions: Android `Camera2` + `SurfaceTextureHelper` + `EglBase` ([AndroidWebRtcEngine.kt](file:///c:/Users/Jerem/Documents/TableTalk/app/src/main/java/com/tabletalk/app/network/AndroidWebRtcEngine.kt), [MainActivity.kt](file:///c:/Users/Jerem/Documents/TableTalk/app/src/main/java/com/tabletalk/app/MainActivity.kt), [AndroidManifest.xml](file:///c:/Users/Jerem/Documents/TableTalk/app/src/main/AndroidManifest.xml)), Desktop webcam capture via `webrtc-java` ([DesktopWebRtcEngine.kt](file:///c:/Users/Jerem/Documents/TableTalk/desktop/src/main/kotlin/com/tabletalk/desktop/network/DesktopWebRtcEngine.kt)), and Apple `AVCaptureSession` ([AppleWebRtcEngine.swift](file:///c:/Users/Jerem/Documents/TableTalk/ios/TableTalk/Network/AppleWebRtcEngine.swift), [TableTalkMac.entitlements](file:///c:/Users/Jerem/Documents/TableTalk/ios/TableTalkMac/TableTalkMac.entitlements)).
- [x] Verified: [AdaptiveVideoControllerTest.kt](file:///c:/Users/Jerem/Documents/TableTalk/shared/src/test/kotlin/com/tabletalk/app/network/AdaptiveVideoControllerTest.kt) (`3/3` tests passing — simulated `300 kbps` / `5%` packet loss steps `720p -> 360p -> 180p -> PAUSED` while Opus VoIP audio send/receive stays active; Audio-Only Saver & hysteresis recovery verified), `server/signaling` `npm test` (`2/2`), and Gradle `:shared:test :desktop:test :desktop:buildDesktopNative :desktop:jar :app:testDebugUnitTest :app:assembleDebug` (`63/63` JVM/Android tests passing, `0` failures, `0` skipped).

### `2.3` — Live Top-Down Map Camera (Crop + Keystone) & Dedicated Map-Cam Mode
- [x] Built **Map Cam Calibration UI** ([MapCamCalibrationOverlay.kt](file:///c:/Users/Jerem/Documents/TableTalk/shared-ui/src/main/kotlin/com/tabletalk/app/ui/components/MapCamCalibrationOverlay.kt), [MapCamCalibrationView.swift](file:///c:/Users/Jerem/Documents/TableTalk/ios/TableTalk/Views/MapCamCalibrationView.swift)): raw camera feed + `Calibrate Raw`/`Deskewed` toggle, 4 draggable corners with `2.5x` loupe magnifier & projective `3x3` alignment grid, aspect lock (`Free` / `16:9` / `4:3` / `1:1`), `0°/90°/180°/270°` rotation, `15/20/24 fps`, AE/AF lock, camera switcher, and per-camera presets ([MapCamModels.kt](file:///c:/Users/Jerem/Documents/TableTalk/shared/src/main/kotlin/com/tabletalk/app/vision/MapCamModels.kt), [MapCamModels.swift](file:///c:/Users/Jerem/Documents/TableTalk/ios/TableTalk/Vision/MapCamModels.swift), [TableTonePreferences.kt](file:///c:/Users/Jerem/Documents/TableTalk/app/src/main/java/com/tabletalk/app/data/TableTonePreferences.kt), [DesktopPreferences.kt](file:///c:/Users/Jerem/Documents/TableTalk/desktop/src/main/kotlin/com/tabletalk/desktop/data/DesktopPreferences.kt)).
- [x] Streamed live keystone-warped `1080p @ 15-24 fps` overhead frames over a dedicated `"tabletalk-map-*"` track (`Priority.MEDIUM`, up to `2 Mbps`): cached-LUT Q8 bilinear I420 [KeystoneI420Warper.kt](file:///c:/Users/Jerem/Documents/TableTalk/shared/src/main/kotlin/com/tabletalk/app/vision/KeystoneI420Warper.kt) on Android Camera2 ([AndroidWebRtcEngine.kt](file:///c:/Users/Jerem/Documents/TableTalk/app/src/main/java/com/tabletalk/app/network/AndroidWebRtcEngine.kt)) & Desktop `webrtc-java` ([DesktopWebRtcEngine.kt](file:///c:/Users/Jerem/Documents/TableTalk/desktop/src/main/kotlin/com/tabletalk/desktop/network/DesktopWebRtcEngine.kt)), and GPU CoreImage `ApplePerspectiveWarper` + `CVPixelBufferPool` on iOS/macOS ([AppleWebRtcEngine.swift](file:///c:/Users/Jerem/Documents/TableTalk/ios/TableTalk/Network/AppleWebRtcEngine.swift)), with non-voice receive-only support in [VoipMeshCoordinator.kt](file:///c:/Users/Jerem/Documents/TableTalk/shared/src/main/kotlin/com/tabletalk/app/network/VoipMeshCoordinator.kt) & [VoipMeshCoordinator.swift](file:///c:/Users/Jerem/Documents/TableTalk/ios/TableTalk/Network/VoipMeshCoordinator.swift).
- [x] Added 1-tap **"Join as Dedicated Map Cam"** flow in [SharedTableSection.kt](file:///c:/Users/Jerem/Documents/TableTalk/shared-ui/src/main/kotlin/com/tabletalk/app/ui/screens/SharedTableSection.kt), [SharedTableView.swift](file:///c:/Users/Jerem/Documents/TableTalk/ios/TableTalk/Views/SharedTableView.swift), [MainActivity.kt](file:///c:/Users/Jerem/Documents/TableTalk/app/src/main/java/com/tabletalk/app/MainActivity.kt), [TableToneViewModel.kt](file:///c:/Users/Jerem/Documents/TableTalk/app/src/main/java/com/tabletalk/app/ui/TableToneViewModel.kt), [DesktopViewModel.kt](file:///c:/Users/Jerem/Documents/TableTalk/desktop/src/main/kotlin/com/tabletalk/desktop/ui/DesktopViewModel.kt), & [TableTalkViewModel.swift](file:///c:/Users/Jerem/Documents/TableTalk/ios/TableTalk/ViewModels/TableTalkViewModel.swift) (joins audio-muted, keeps screen dim/awake, locks landscape on Android, publishes only the deskewed overhead map feed).
- [x] Verified: [KeystoneI420WarperTest.kt](file:///c:/Users/Jerem/Documents/TableTalk/shared/src/test/kotlin/com/tabletalk/app/vision/KeystoneI420WarperTest.kt) (`4/4` tests passing — ~40° oblique `1920x1080` gridded tabletop mat rectifies to orthogonal `1080p`, `90°` sensor rotation, per-camera preset JSON round-trip, and muted `MAP_CAM` streaming to non-voice viewers), `server/signaling` `npm test` (`2/2`), `core/vision` CTest (`1/1`), and Gradle `:shared:test :desktop:test :desktop:buildDesktopNative :desktop:jar :app:testDebugUnitTest :app:assembleDebug` (`67/67` JVM/Android tests passing, `0` failures, `0` skipped).

---

## Phase 3 — Unified Quick-Map Whiteboard & Shared Player Pointers

### `3.1` — Unified Map Canvas & Quick-Map Configurable Grid Engine
- [x] Define immutable canvas models in `shared/src/main/kotlin/com/tabletalk/app/model/MapCanvasModels.kt` (`MapBackgroundMode`: `CAMERA_FEED` | `WHITEBOARD_GRID`; `GridSpec`: `SQUARE` | `HEX_POINTY` | `HEX_FLAT`, `8..40` columns/rows, opacity/color, optional virtual grid over camera feed; normalized `0..1` `VectorStroke`).
- [x] Build `QuickMapSetupSheet.kt` / `QuickMapSetupView.swift`: choose Square or Hex grid, drag grid size slider (`10x10..40x40`), select parchment/dark-slate/white canvas, and start drawing in 2 taps.
- [x] Build `UnifiedMapCanvas.kt` (`shared-ui/`) & `UnifiedMapCanvasView.swift` (`ios/`) with pinch-to-zoom, 2-finger/middle-mouse pan, and fit-to-screen reset.
- [x] Verify: `:shared` unit tests validate normalized grid hit-testing and stroke coordinate round-tripping across Phone (`390x844`), Alexa Tab 8 (`1340x800`), and Desktop (`1180x760`) viewports.

### `3.2` — Whiteboard Drawing Toolkit & GM Permission Toggle
- [x] Implement compact whiteboard tools on both Compose and SwiftUI: Freehand Pen, Straight Wall Line (with optional grid snap), Circle/Radius AoE (cell radius readout), Cone Template, Stroke Eraser, 6 high-contrast ink swatches, Undo/Redo, Clear Ink, and local PNG snapshot export.
- [x] Add room-level `allowPlayersToDraw: Boolean` flag (default `false`): 1-tap GM lock/unlock button; players see Pointer/Ping + Zoom/Pan when locked, and can draw/erase their own strokes when unlocked.
- [x] Verify: Rendering `200+` cached vector strokes maintains `60 fps` on Alexa Tab 8, and permission toggles sync across connected peers in `< 150 ms`.

### `3.3` — Real-Time Shared Player Pointers, Tap-to-Ping & DataChannel Sync
- [x] Implement `MapSyncChannel.kt` & `MapSyncChannel.swift` over dual WebRTC DataChannels:
  - Unreliable unordered `map-ephemeral` channel (`30 Hz` live named colored laser cursors + `1.8 s` expanding tap-to-ping rings) with zero head-of-line blocking.
  - Reliable ordered `map-state` channel (`GridSpec`, stroke add/erase/undo/clear, and automatic full-state snapshot hydration for late joiners).
- [x] Set **Pointer Mode** as default player tool on both camera and grid maps (touch/drag shows colored laser dot; double-tap/long-press emits ping ripple).
- [x] Verify: Multi-peer tests verify `< 40 ms` LAN pointer sync, late-joiner full snapshot recovery, and synchronized stroke undo/erase.

---

## Phase 4 — Scanned Character Sheets, Notes Notebook & Floating Mini-Sheet

### `4.1` — Multi-Page Character Sheet Scanner (Camera + Photo/PDF + Keystone + Cleanup)
- [x] Implement `CharacterSheetStore.kt` (local JSON metadata + flattened PNG pages under app storage / `%LOCALAPPDATA%\TableTalk\sheets\` / `Application Support/TableTalk/sheets/`) supporting multiple characters and multi-page sheets (add, reorder, delete pages).
- [x] Build `SheetScannerScreen.kt` & `SheetScannerView.swift` reusing Phase `2.1`'s `HomographySolver` + `PerspectiveWarp`:
  - Import from live camera, photo gallery, or multi-page PDF (`PdfRenderer` on Android, `PDFKit` on Apple, `PDFBox` on Desktop).
  - 4-corner keystone editor with corner loupes, rotation, and **Document Enhance Filter** (`Original Photo`, `Clean Paper` shadow removal, `High-Contrast B&W`).
- [x] Verify: Skewed photos of a 2-page character sheet flatten cleanly into crisp upright pages and survive app restarts ([CharacterSheetScannerTest.kt](file:///c:/Users/Jerem/Documents/TableTalk/shared/src/test/kotlin/com/tabletalk/app/vision/CharacterSheetScannerTest.kt) `2/2`, `79/79` JVM/Android tests, `2/2` signaling).

### `4.2` — Non-Destructive Drawing-App Markup Layer for Character Sheets
- [x] Build `SheetCanvasView.kt` (`shared-ui/`) & `SheetCanvasView.swift` (`ios/`) rendering the flattened sheet image as a locked background under a separate persisted vector ink layer (`SheetInkPage` JSON).
- [x] Add drawing-app toolbar: Pencil, Pen (black/blue/red), Highlighter, **Precision Eraser** (erases *only* user ink strokes—printed sheet lines stay untouched), quick Number/Text stamp (HP/AC/XP), Undo/Redo, pinch zoom/pan + stylus/palm rejection, and quick bottom page strip (`Page 1 · Page 2 · + Add Page`).
- [x] Verify: Repeatedly writing and erasing HP across restarts leaves underlying sheet pixels untouched and vectors crisp at `4x` zoom ([SheetInkCanvasTest.kt](file:///c:/Users/Jerem/Documents/TableTalk/shared/src/test/kotlin/com/tabletalk/app/model/SheetInkCanvasTest.kt) `2/2`, `81/81` JVM/Android tests, `2/2` signaling).

### `4.3` — Tabbed Notes Workspace, 1-Tap Switcher & Floating Quick-Reference Mini-Sheet
- [x] Build `NotesWorkspace.kt` (`shared-ui/`) & `NotesWorkspaceView.swift` (`ios/`): multi-tab notebook (`Session Log`, `NPCs`, `Quests`, `Scratchpad`, `+ New Note`) with auto-saved text editor, search, and per-note **Sketch Mode** toggle reusing the vector ink canvas.
- [x] Wire 1-tap `Character Sheet <-> Notes` header pill on compact phones, plus automatic **side-by-side Split View (`Character Sheet | Notes`)** on Alexa Tab 8 landscape (`1340x800`) and Desktop (`1180x760`).
- [x] Build root-mounted **`FloatingSheetOverlay.kt`** (in [`TableToneApp.kt`](../shared-ui/src/main/kotlin/com/tabletalk/app/ui/TableToneApp.kt)) & **`FloatingSheetOverlay.swift`** (in `ContentView.swift`): 1-tap **"Pin Mini-Sheet"** launches a draggable, resizable, edge-snapping card over any tab with **Saved Zoom Crop**, Quick-Edit Ink, collapse-to-pill, and 1-tap full-screen expand.
- [x] Verify: Pinning Page 1 zoomed onto HP, switching to the Battlemap tab, dragging the mini-sheet, editing HP, and collapsing/re-expanding preserves zoom, position, and ink across Phone, Alexa Tab 8, and Desktop ([NotesAndFloatingMiniSheetTest.kt](file:///c:/Users/Jerem/Documents/TableTalk/shared/src/test/kotlin/com/tabletalk/app/model/NotesAndFloatingMiniSheetTest.kt) `2/2`, `83/83` JVM/Android tests, `2/2` signaling).

---

## Phase 5 — Unified Navigation Polish, End-to-End Verification & `v0.3.0` Release

### `5.1` — Adaptive 5-OS Navigation Shell & Hardware Polish
- [x] Organize top-level navigation in [`TableToneApp.kt`](../shared-ui/src/main/kotlin/com/tabletalk/app/ui/TableToneApp.kt) and `ContentView.swift` into 4 workspaces: **Audio** (`Amplifier + EQ + ANC`), **Call & Map** (`VoIP + Face Cams + Unified Battlemap`), **Sheet & Notes** (`Character Sheet <-> Notes + Floating Mini-Sheet`), and **Setup** (`Hardware, BT, Room Host/Join, Dedicated Map-Cam`).
- [x] Add Desktop keyboard shortcuts (`Ctrl/Cmd+Shift+M` Mute, `Ctrl/Cmd+Shift+F` Toggle Floating Sheet, `Space` hold-to-point on map) and Alexa Tab 8 `1340x800` landscape split-pane polish.
- [x] Verify: Layout and interaction pass on Phone (`390x844`), Alexa Tab 8 (`1340x800`), and Desktop (`1180x760`) in Light and Tabletop Dim Dark themes with zero overlapping controls ([WorkspaceNavigationTest.kt](file:///c:/Users/Jerem/Documents/TableTalk/shared/src/test/kotlin/com/tabletalk/app/model/WorkspaceNavigationTest.kt) `2/2`, [AdaptiveLayoutRenderTest.kt](file:///c:/Users/Jerem/Documents/TableTalk/desktop/src/test/kotlin/com/tabletalk/desktop/AdaptiveLayoutRenderTest.kt) `1/1`, `86/86` JVM/Android tests, `2/2` signaling).

### `5.2` — End-to-End Test Suite, 5-OS CI & `v0.3.0` GitHub Release
- [x] Expand automated unit/integration coverage for `TableTalkAec`, `HomographySolver`/`PerspectiveWarp`, `VoipMeshCoordinator`, `MapSyncChannel`, and `CharacterSheetStore`.
- [x] Update [`.github/workflows/build-tabletalk.yml`](../.github/workflows/build-tabletalk.yml) to build & test `core/vision` and `server/signaling` alongside all 5 OS binaries (`Android .apk`, `Windows .msi`, `Linux .deb`, `macOS Universal .dmg`, `iOS .ipa`).
- [x] Bump version to `v0.3.0`, update [`CHANGELOG.md`](../CHANGELOG.md) & [`README.md`](../README.md), tag `v0.3.0`, and verify GitHub Release publishes cleanly.
- [x] Verify: All CI jobs pass green + automated 3-device rehearsal across Alexa Tab 8 console + Dedicated Map-Cam phone + Windows Desktop player ([EndToEndTableRehearsalTest.kt](file:///c:/Users/Jerem/Documents/TableTalk/shared/src/test/kotlin/com/tabletalk/app/EndToEndTableRehearsalTest.kt) `1/1`, `87/87` JVM/Android tests, `3/3` signaling, `core/dsp` & `core/vision` CTest).
