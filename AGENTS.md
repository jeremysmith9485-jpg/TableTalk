# TableTalk Agent & Subagent Mandatory Operating Rules

These rules apply to **every agent, planner, executor, subagent, and swarm worker** operating in this repository.

---

## 1. Mandatory Commit & Push After Every Plan Phase

Upon completing **each phase** of a plan (only after that phase's tests, builds, or checks pass cleanly):

1. **Stage & Verify**: Stage the files modified or created for that phase and inspect `git diff --cached --name-only`.
   - **Never** stage unrelated in-progress files outside your phase scope.
   - **Never** commit secrets or local environment files (`local.properties`, `*.keystore`, `*.jks`, `local.env`) or binary release directories (`/releases/`, `*.apk`, `*.ipa`, `*.msi`, `*.dmg`, `*.deb`).
2. **Commit & Push to `origin main`**:
   - Commit with a clear phase-scoped message (e.g., `Phase X.Y: <concise summary>`).
   - Run `git push origin main` immediately before starting the next phase or reporting the phase complete.
3. **Windows Portable Tool Paths**:
   - Portable Git (`MinGit`): `%LOCALAPPDATA%\Microsoft\WinGet\Packages\Git.MinGit_Microsoft.Winget.Source_8wekyb3d8bbwe\cmd\git.exe`
   - Portable GitHub CLI (`gh`): `%LOCALAPPDATA%\Programs\gh\bin\gh.exe`
   - In PowerShell 5.1, never use `&&`; chain commands with `; if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE };`.

---

## 2. Release Artifact Folders (`releases/current/` vs `releases/archive/`)

All compiled/packaged installers and app bundles are organized into two gitignored directories at the repo root:

- **`releases/current/`**: Holds **only the single most recent version** for each target platform (`.apk`, `.msi`, `.deb`, `.dmg`, `.ipa`) plus `releases/current/MANIFEST.txt`.
- **`releases/archive/<version>/`**: Holds **all superseded / past versions**, grouped by version label (e.g., `releases/archive/v0.1.1/`). **Never delete past releases**, and **never leave old versions inside `releases/current/`**.

### How to Sync Releases
After any local build or completed GitHub Actions workflow (`build-tabletalk.yml`) — including after pushing a phase:

- **Sync local builds + download latest green CI artifacts (all 5 OS targets):**
  ```powershell
  powershell -ExecutionPolicy Bypass -File scripts\sync-releases.ps1 -DownloadLatestCi
  ```
- **Sync local build outputs only:**
  ```powershell
  powershell -ExecutionPolicy Bypass -File scripts\sync-releases.ps1
  ```
- **Sync from a specific GitHub Actions run ID:**
  ```powershell
  powershell -ExecutionPolicy Bypass -File scripts\sync-releases.ps1 -RunId <run-id>
  ```

---

## 3. Unified Versioning (`gradle.properties`)

Keep **all 5 OS targets** and the **signaling server** on one unified semantic version (`MAJOR >= 1` because Windows MSI/`jpackage` requires `MAJOR >= 1`) and monotonically increasing build number:

- **Source of Truth**: `gradle.properties` (`tabletalkVersion` & `tabletalkBuildNumber`), read directly by `app/build.gradle.kts`, `desktop/build.gradle.kts`, and `.github/workflows/build-tabletalk.yml`.
- **Mirrored Locations** (keep identical whenever bumping version): `ios/project.yml`, `ios/TableTalk.xcodeproj/project.pbxproj`, `ios/TableTalk/Views/ContentView.swift`, `desktop/src/main/kotlin/com/tabletalk/desktop/Main.kt`, `shared-ui/src/main/kotlin/com/tabletalk/app/ui/TableToneApp.kt`, `shared-ui/src/main/kotlin/com/tabletalk/app/ui/screens/TabletopGuideSection.kt`, `server/signaling/package.json`, and `server/signaling/package-lock.json`.

---

## 4. Per-Platform Codecs, Settings & Terminology Isolation

Shared UI, ViewModels, models, and guides across `shared/`, `shared-ui/`, `app/`, `desktop/`, `ios/TableTalk/`, and `ios/TableTalkMac/` **MUST NOT** display codecs, audio drivers, Bluetooth/session profiles, hardware presets, OS toggles, shortcuts, or device terminology that belong to a different OS or are not genuinely implemented on that target. Always gate UI controls, enum pickers, descriptions, and defaults through `PlatformCapabilities` (Kotlin) or `#if os(iOS)` / `#if os(macOS)` (Swift).

### 5-OS Capabilities & Terminology Matrix

| OS Target | Allowed Drivers, Hardware Controls, Shortcuts & Terminology | Forbidden / Must Hide |
| :--- | :--- | :--- |
| **Android** (`PlatformTarget.ANDROID`) | C++ **Oboe** (`AAudio MMAP`, `OpenSL ES`, `ADPF`), `MicCaptureProfile` (`UNPROCESSED` / `VOICE_RECOGNITION` / `VOICE_COMMUNICATION`), `BtRouteProfile` (`Auto Best`, `LE Audio LC3`, `BT SCO Low-Lag`, `A2DP Classic`), `Pixel 8a Ultra-Low` & `Alexa Tab 8 Tabletop` presets/tips, `Bypass Spatializer DSP`, `Bluetooth / Media Volume`, `Bluetooth Settings` / `BT Dev Codecs`, `Keep Screen Awake` (Foreground Service), Dedicated Map-Cam `Dim` & `Landscape` lock, `"Phone / Tablet Mic"` | `WASAPI`, `ASIO`, `PipeWire`, `ALSA`, `CoreAudio`, `AVAudioSession`, `AUHAL`, `Hog Mode`, `iPhone`, `Lightning`, `Ctrl/Cmd` desktop shortcuts, `Direct PCM` |
| **Windows** (`PlatformTarget.WINDOWS`) | **WASAPI Shared Raw**, **WASAPI Exclusive**, **ASIO Direct**, **JVM JavaSound**, Windows endpoint pickers, `"Microphone Input"`, `Ctrl + ...` shortcuts, Windows WASAPI/ASIO tuning tips, `DAC / Headphone Keep-Awake (-78 dBFS)`, `Acoustic Loopback Delay Measurement` | `Oboe`, `AAudio`, `OpenSL ES`, `PipeWire`, `ALSA`, `"TableTalk Denoised Mic"` virtual mic, `CoreAudio`, `AVAudioSession`, `BtRouteProfile` (`LE Audio LC3`, `BT SCO`, `A2DP Classic`), `MicCaptureProfile`, `Pixel 8a` / `Alexa Tab 8` presets/tips, `Bypass Spatializer DSP`, Android `Bluetooth / Media Volume`, `Keep Screen Awake` / Foreground Service, Map-Cam `Dim` / `Landscape` lock, `"Phone / Tablet Mic"`, `"Ctrl/Cmd"`, `Direct PCM` |
| **Linux** (`PlatformTarget.LINUX`) | **PipeWire RT** (`64/48000`), **ALSA mmap**, **JVM JavaSound**, `"TableTalk Denoised Mic"` PipeWire virtual source toggle, Linux endpoint pickers, `"Microphone Input"`, `Ctrl + ...` shortcuts, Linux PipeWire RT / ALSA mmap tuning tips, `DAC / Headphone Keep-Awake (-78 dBFS)` | `WASAPI`, `ASIO`, `Oboe`, `AAudio`, `OpenSL ES`, `CoreAudio`, `AVAudioSession`, `BtRouteProfile`, `MicCaptureProfile`, `Pixel 8a` / `Alexa Tab 8` presets/tips, `Bypass Spatializer DSP`, Android `Bluetooth / Media Volume`, `Keep Screen Awake` / Foreground Service, Map-Cam `Dim` / `Landscape` lock, `"Phone / Tablet Mic"`, `"Ctrl/Cmd"`, `Direct PCM` |
| **iOS** (`#if os(iOS)` / `PlatformTarget.IOS`) | `CoreAudio AURemoteIO` (`128f/256f/512f`), `AVAudioSession` (`Tabletop Mic (Pure)` `.measurement` vs `Voice Call AEC` `.voiceChat`), genuine iOS Bluetooth routes (`AAC / A2DP (High Clarity)` vs `Bluetooth HFP (Low-Lag)`), `Lock Built-In Tabletop Mic`, `Keep Screen Awake`, Map-Cam `Dim Screen`, `USB-C / Lightning` & `AirPods` tips, `"iPhone / iPad Mic"` | `macOS CoreAudio Devices`, `AUHAL`, `Hog Mode`, `Cmd + ...` shortcuts, Android `"BT SCO"` or unselectable `"LE Audio"` route options, `Direct PCM`, `Oboe`, `WASAPI`, `PipeWire`, `ALSA` |
| **macOS** (`#if os(macOS)` / `PlatformTarget.MACOS`) | `CoreAudio AUHAL` (`64f/128f/256f`), `macOS CoreAudio Devices` Input/Output pickers, `Exclusive CoreAudio Hog Mode (1.3 ms)`, `"Mac Microphone"`, `"Mac Guest"` / `"Mac Host"`, `Cmd + ...` shortcuts & `MenuBarExtra`, USB-C/Thunderbolt audio interface & macOS AirPods tips | iOS `AVAudioSession` controls (`iOS Mic Session Mode`, `.measurement`, iOS `Bluetooth Output Mode`, `Lock Built-In Tabletop Mic`, iOS `Keep Screen Awake`, Map-Cam `Dim Screen`), `"iPhone"`, `"Lightning"`, Android `"BT SCO"`, `Direct PCM`, `Oboe`, `WASAPI`, `PipeWire`, `ALSA` |

### Network & VoIP Codec Accuracy (All 5 OSes)
- **Shared Table WebSocket Relay**: Expose **only** genuinely wired codecs: **`IMA-ADPCM 4:1` (`0xA2`)** and **`16-bit PCM` (`0xA1`)** (`StreamCodec.supportedRelayCodecs`). Never surface unimplemented placeholders such as `"Direct PCM"`.
- **P2P Mesh Voice Call**: Always label accurately as **WebRTC Opus**.
- **Verification Requirement**: Any PR/phase adding or altering audio codecs, hardware settings, or platform UI controls **must** keep `PlatformCapabilitiesTest` (and headless UI render coverage) green across all 5 OS profiles.
