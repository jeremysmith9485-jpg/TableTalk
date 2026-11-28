# TableTalk (Native Android & iOS)

**Current Version:** `0.0.8` (`versionCode = 8` / `CURRENT_PROJECT_VERSION = 8` — see [CHANGELOG.md](CHANGELOG.md), [app/build.gradle.kts](app/build.gradle.kts), and [ios/project.yml](ios/project.yml))

100% native tabletop voice isolation, amplification, and Shared Table audio app (`com.tabletalk.app`) for **Android** (Kotlin + Jetpack Compose + C++17 Oboe, tuned for **Google Pixel 8a** and **Amazon Fire HD 8**) and **iPhone / iOS 16+** (SwiftUI + CoreAudio `AURemoteIO` + shared C++17 DSP).

## Architecture
- **Shared C++17 DSP Core** ([TableTalkDsp.h](app/src/main/cpp/TableTalkDsp.h), [TableTalkDsp.cpp](app/src/main/cpp/TableTalkDsp.cpp)): Bit-identical zero-lookahead 5-band LR4 crowd Wiener suppressor, 1.33-ms asymmetric 512/32 STFT OM-LSA spectral crowd suppressor, TNR silverware clatter guard, `FeedbackHowlGuard`, 6-band vocal EQ, Room Sim, and Chime Synth compiled into both Android (`libtabletalk_audio.so`) and iOS (`TableTalk.app`).
- **Android: Zero-Lock C++17 Oboe Full-Duplex Engine** ([OboeAudioEngine.cpp](app/src/main/cpp/OboeAudioEngine.cpp)): Output-driven single-callback `AAudio` Exclusive / Synchronous or Shared (`Usage::Game`, `SpatializationBehavior::Never` on API 32+) with `OpenSL ES` fallback for Fire OS 7, USB-C headset `AdaptiveAudioRing`, and BT SCO Low-Lag routing ([NativeAudioEngine.kt](app/src/main/java/com/tabletalk/app/audio/NativeAudioEngine.kt)).
- **iPhone (iOS 16+): Lock-Free CoreAudio `AURemoteIO` Engine** ([CoreAudioEngine.mm](ios/TableTalk/Audio/CoreAudioEngine.mm), [TableTalkAudioBridge.mm](ios/TableTalk/Audio/TableTalkAudioBridge.mm)): Configures `AVAudioSession` `.playAndRecord` with `.measurement` mode (`Tabletop Pure`), targets 128-frame (`2.67 ms` @ 48 kHz) hardware I/O buffers, locks capture to `AVAudioSessionPortBuiltInMic` so USB-C/Lightning headset mics don't trigger squeaks, and runs `UIBackgroundModes: audio` with zero Objective-C/Swift calls inside the real-time render callback.
- **Cross-Platform Shared Table Relay** ([SharedTableClient.kt](app/src/main/java/com/tabletalk/app/network/SharedTableClient.kt), [SharedTableClient.swift](ios/TableTalk/Network/SharedTableClient.swift)): Wire-compatible WebSocket rooms (`0xA1` 16-bit PCM / `0xA2` 4-bit IMA-ADPCM + offline QR code invites) so Android and iPhone users can join the same table.

## Android: Build, Test & Install (PowerShell)
```powershell
.\gradlew.bat testDebugUnitTest assembleDebug
adb install -r app\build\outputs\apk\debug\TableTalk-v0.0.8-debug.apk
adb shell am start -n com.tabletalk.app/.MainActivity
```

## iPhone (iOS 16+): Build & Install
Compiling and signing iOS `.ipa` binaries requires macOS + Xcode:
1. **Option 1 — Open in Xcode on a Mac**:
   - Open [ios/TableTalk.xcodeproj](ios/TableTalk.xcodeproj) in Xcode 15+.
   - Select the **TableTalk** target -> **Signing & Capabilities** -> pick your Apple ID / Personal Team (or paid Developer Team) and change Bundle Identifier if needed.
   - Plug in your iPhone via USB-C/Lightning and press **Run** (`Cmd+R`).
2. **Option 2 — Automated GitHub Actions Cloud Build (from Windows, no Mac required)**:
   - Push this repository to GitHub; [.github/workflows/build-tabletalk.yml](.github/workflows/build-tabletalk.yml) automatically builds both `TableTalk-v0.0.8-debug.apk` (on `ubuntu-latest`) and `TableTalk-v0.0.8-ios-unsigned.ipa` (on `macos-15`).
   - Download `TableTalk-v0.0.8-ios-unsigned.ipa` from the workflow artifacts and sideload onto your iPhone using **AltStore**, **SideStore**, or **Sideloadly**.
