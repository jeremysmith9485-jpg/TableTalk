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
