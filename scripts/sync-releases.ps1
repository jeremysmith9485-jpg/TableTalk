param(
    [switch]$DownloadLatestCi,
    [string]$RunId = "",
    [string]$RepoRoot = (Split-Path -Parent $PSScriptRoot)
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

function Find-Executable {
    param(
        [string]$CommandName,
        [string[]]$FallbackPaths
    )
    $cmd = Get-Command $CommandName -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($cmd) { return $cmd.Source }
    foreach ($p in $FallbackPaths) {
        if ($p -and (Test-Path $p)) { return $p }
    }
    return $null
}

function Get-ArtifactVersionInfo {
    param(
        [string]$FileName,
        [datetime]$LastWriteUtc
    )
    $m = [regex]::Match($FileName, '(?i)(?:^|[-_])v?(\d+)\.(\d+)\.(\d+)(?:[-._]|$)')
    if ($m.Success) {
        $maj = [int]$m.Groups[1].Value
        $min = [int]$m.Groups[2].Value
        $pat = [int]$m.Groups[3].Value
        return [pscustomobject]@{
            Major   = $maj
            Minor   = $min
            Patch   = $pat
            Label   = "v$maj.$min.$pat"
            SortKey = [long]$maj * 100000000L + [long]$min * 10000L + [long]$pat
        }
    }
    return [pscustomobject]@{
        Major   = 0
        Minor   = 0
        Patch   = 0
        Label   = $LastWriteUtc.ToString("yyyy-MM-dd")
        SortKey = 0L
    }
}

function Copy-OrMoveToArchive {
    param(
        [System.IO.FileInfo]$SourceFile,
        [string]$ArchiveRoot,
        [bool]$MoveSource
    )
    $ver = Get-ArtifactVersionInfo -FileName $SourceFile.Name -LastWriteUtc $SourceFile.LastWriteTimeUtc
    $destDir = Join-Path $ArchiveRoot $ver.Label
    New-Item -ItemType Directory -Force -Path $destDir | Out-Null

    $srcHash = (Get-FileHash -Path $SourceFile.FullName -Algorithm SHA256).Hash
    $destPath = Join-Path $destDir $SourceFile.Name

    if (Test-Path $destPath) {
        $existingHash = (Get-FileHash -Path $destPath -Algorithm SHA256).Hash
        if ($existingHash -eq $srcHash) {
            if ($MoveSource) {
                Remove-Item -Path $SourceFile.FullName -Force
            }
            return $destPath
        }
        $stem = [System.IO.Path]::GetFileNameWithoutExtension($SourceFile.Name)
        $ext = $SourceFile.Extension
        $stamp = $SourceFile.LastWriteTimeUtc.ToString("yyyyMMdd-HHmmss")
        $destPath = Join-Path $destDir "${stem}_${stamp}${ext}"
    }

    if ($MoveSource) {
        Move-Item -Path $SourceFile.FullName -Destination $destPath -Force
    } else {
        Copy-Item -Path $SourceFile.FullName -Destination $destPath -Force
    }
    return $destPath
}

function Ensure-LocalAndroidKeystoreSignature {
    param([string]$ApkPath)
    if (-not (Test-Path $ApkPath)) { return }
    $localKeystore = Join-Path $env:USERPROFILE ".android\debug.keystore"
    if (-not (Test-Path $localKeystore)) {
        Write-Warning "Local debug keystore not found at $localKeystore; keeping CI APK signature as-is."
        return
    }
    $sdkRoot = $env:ANDROID_HOME
    if ([string]::IsNullOrWhiteSpace($sdkRoot) -and $env:LOCALAPPDATA) {
        $candidate = Join-Path $env:LOCALAPPDATA "Android\Sdk"
        if (Test-Path $candidate) { $sdkRoot = $candidate }
    }
    if ([string]::IsNullOrWhiteSpace($sdkRoot)) {
        Write-Warning "Android SDK root not found; keeping CI APK signature as-is."
        return
    }
    $buildToolsRoot = Join-Path $sdkRoot "build-tools"
    if (-not (Test-Path $buildToolsRoot)) { return }
    $latestBt = Get-ChildItem -Path $buildToolsRoot -Directory | Sort-Object Name -Descending | Select-Object -First 1
    if (-not $latestBt) { return }
    $apksigner = Join-Path $latestBt.FullName "apksigner.bat"
    if (-not (Test-Path $apksigner)) { $apksigner = Join-Path $latestBt.FullName "apksigner" }
    $zipalign = Join-Path $latestBt.FullName "zipalign.exe"
    if (-not (Test-Path $zipalign)) { $zipalign = Join-Path $latestBt.FullName "zipalign" }
    if (-not (Test-Path $apksigner)) { return }

    $workApk = $ApkPath
    if (Test-Path $zipalign) {
        $alignedTmp = "$ApkPath.aligned.apk"
        & $zipalign -P 16 -f 4 $ApkPath $alignedTmp
        if ($LASTEXITCODE -eq 0 -and (Test-Path $alignedTmp)) {
            Move-Item -Path $alignedTmp -Destination $ApkPath -Force
        } else {
            Remove-Item -Path $alignedTmp -Force -ErrorAction SilentlyContinue
        }
    }

    & $apksigner sign `
        --ks $localKeystore `
        --ks-pass "pass:android" `
        --key-pass "pass:android" `
        --ks-key-alias "androiddebugkey" `
        --v1-signing-enabled true `
        --v2-signing-enabled true `
        --v3-signing-enabled true `
        $workApk
    if ($LASTEXITCODE -ne 0) {
        throw "apksigner sign failed for $workApk with exit code $LASTEXITCODE"
    }
    & $apksigner verify $workApk | Out-Null
    if ($LASTEXITCODE -ne 0) {
        throw "apksigner verify failed for $workApk with exit code $LASTEXITCODE"
    }
    Write-Output "Re-signed CI APK with consistent local keystore (V1/V2/V3): $(Split-Path -Leaf $ApkPath)"
}

$gitExe = Find-Executable -CommandName "git" -FallbackPaths @(
    (Join-Path $env:LOCALAPPDATA "Microsoft\WinGet\Packages\Git.MinGit_Microsoft.Winget.Source_8wekyb3d8bbwe\cmd\git.exe"),
    "C:\Program Files\Git\cmd\git.exe"
)
$ghExe = Find-Executable -CommandName "gh" -FallbackPaths @(
    (Join-Path $env:LOCALAPPDATA "Programs\gh\bin\gh.exe"),
    "C:\Program Files\GitHub CLI\gh.exe"
)

if ($gitExe) {
    $gitDir = Split-Path -Parent $gitExe
    if ($env:PATH -notlike "*$gitDir*") { $env:PATH = "$gitDir;$env:PATH" }
}
if ($ghExe) {
    $ghDir = Split-Path -Parent $ghExe
    if ($env:PATH -notlike "*$ghDir*") { $env:PATH = "$ghDir;$env:PATH" }
}

$releasesDir = Join-Path $RepoRoot "releases"
$currentDir = Join-Path $releasesDir "current"
$archiveDir = Join-Path $releasesDir "archive"
New-Item -ItemType Directory -Force -Path $currentDir | Out-Null
New-Item -ItemType Directory -Force -Path $archiveDir | Out-Null

$stageDir = $null
$resolvedRunId = $RunId

try {
    if ($DownloadLatestCi -or -not [string]::IsNullOrWhiteSpace($RunId)) {
        if (-not $ghExe) {
            throw "GitHub CLI (gh.exe) not found. Unable to download CI artifacts."
        }
        Push-Location $RepoRoot
        try {
            if ([string]::IsNullOrWhiteSpace($resolvedRunId)) {
                $runJson = & $ghExe run list --workflow build-tabletalk.yml --status success --limit 1 --json databaseId,headSha,displayTitle
                if ($LASTEXITCODE -ne 0) { throw "gh run list failed with exit code $LASTEXITCODE" }
                $runs = @($runJson | ConvertFrom-Json)
                if ($runs.Count -eq 0) { throw "No successful runs found for build-tabletalk.yml" }
                $resolvedRunId = [string]$runs[0].databaseId
                Write-Output "Selected latest green CI run: $resolvedRunId ($($runs[0].headSha))"
            }

            $stageDir = Join-Path $env:TEMP "tabletalk-ci-sync-$resolvedRunId"
            if (Test-Path $stageDir) { Remove-Item -Path $stageDir -Recurse -Force }
            New-Item -ItemType Directory -Force -Path $stageDir | Out-Null

            & $ghExe run download $resolvedRunId -D $stageDir
            if ($LASTEXITCODE -ne 0) { throw "gh run download $resolvedRunId failed with exit code $LASTEXITCODE" }
        } finally {
            Pop-Location
        }
    }

    $localDirs = @(
        [pscustomobject]@{ Path = (Join-Path $RepoRoot "app\build\outputs\apk\debug"); PruneOld = $false },
        [pscustomobject]@{ Path = (Join-Path $RepoRoot "app\build\outputs\apk\release"); PruneOld = $false },
        [pscustomobject]@{ Path = (Join-Path $RepoRoot "desktop\build\compose\binaries\main\msi"); PruneOld = $false },
        [pscustomobject]@{ Path = (Join-Path $RepoRoot "desktop\build\compose\binaries\main\deb"); PruneOld = $false },
        [pscustomobject]@{ Path = (Join-Path $RepoRoot "ios\build\ipa-release"); PruneOld = $true },
        [pscustomobject]@{ Path = (Join-Path $RepoRoot "ios\build\dmg-release"); PruneOld = $true }
    )

    $extensions = @(".apk", ".msi", ".deb", ".dmg", ".ipa")
    $candidates = New-Object System.Collections.Generic.List[pscustomobject]

    foreach ($src in $localDirs) {
        if (Test-Path $src.Path) {
            $files = @(Get-ChildItem -Path $src.Path -File -Recurse -ErrorAction SilentlyContinue | Where-Object { $extensions -contains $_.Extension.ToLowerInvariant() })
            foreach ($f in $files) {
                $ver = Get-ArtifactVersionInfo -FileName $f.Name -LastWriteUtc $f.LastWriteTimeUtc
                $candidates.Add([pscustomobject]@{
                    File       = $f
                    Ext        = $f.Extension.ToLowerInvariant()
                    Ver        = $ver
                    FromStage  = $false
                    PruneOld   = $src.PruneOld
                })
            }
        }
    }

    if ($stageDir -and (Test-Path $stageDir)) {
        $ciFiles = @(Get-ChildItem -Path $stageDir -File -Recurse -ErrorAction SilentlyContinue | Where-Object { $extensions -contains $_.Extension.ToLowerInvariant() })
        foreach ($f in $ciFiles) {
            if ($f.Extension.ToLowerInvariant() -eq ".apk") {
                Ensure-LocalAndroidKeystoreSignature -ApkPath $f.FullName
            }
            $ver = Get-ArtifactVersionInfo -FileName $f.Name -LastWriteUtc $f.LastWriteTimeUtc
            $candidates.Add([pscustomobject]@{
                File       = $f
                Ext        = $f.Extension.ToLowerInvariant()
                Ver        = $ver
                FromStage  = $true
                PruneOld   = $false
            })
        }
    }

    foreach ($ext in $extensions) {
        $group = @($candidates | Where-Object { $_.Ext -eq $ext } | Sort-Object `
            @{ Expression = { $_.Ver.SortKey }; Descending = $true }, `
            @{ Expression = { $_.File.LastWriteTimeUtc }; Descending = $true }, `
            @{ Expression = { $_.FromStage }; Descending = $true })

        if ($group.Count -eq 0) { continue }

        $winner = $group[0]
        $winnerFile = $winner.File
        $winnerHash = (Get-FileHash -Path $winnerFile.FullName -Algorithm SHA256).Hash

        # Archive any older/non-winner candidates
        for ($i = 1; $i -lt $group.Count; $i++) {
            $oldItem = $group[$i]
            $oldHash = (Get-FileHash -Path $oldItem.File.FullName -Algorithm SHA256).Hash
            if ($oldHash -ne $winnerHash -or $oldItem.File.Name -ne $winnerFile.Name) {
                Copy-OrMoveToArchive -SourceFile $oldItem.File -ArchiveRoot $archiveDir -MoveSource ($oldItem.PruneOld) | Out-Null
            }
        }

        # Check existing files of this extension inside releases/current
        $existingCurrent = @(Get-ChildItem -Path $currentDir -File -ErrorAction SilentlyContinue | Where-Object { $_.Extension.ToLowerInvariant() -eq $ext })
        $alreadyPresent = $false

        foreach ($curFile in $existingCurrent) {
            $curHash = (Get-FileHash -Path $curFile.FullName -Algorithm SHA256).Hash
            if ($curFile.Name -eq $winnerFile.Name -and $curHash -eq $winnerHash) {
                $alreadyPresent = $true
            } else {
                Copy-OrMoveToArchive -SourceFile $curFile -ArchiveRoot $archiveDir -MoveSource $true | Out-Null
            }
        }

        if (-not $alreadyPresent) {
            $destCurrent = Join-Path $currentDir $winnerFile.Name
            Copy-Item -Path $winnerFile.FullName -Destination $destCurrent -Force
        }
    }

    # Build MANIFEST.txt for releases/current
    $headSha = "unknown"
    if ($gitExe) {
        Push-Location $RepoRoot
        try {
            $headOut = & $gitExe rev-parse --short HEAD 2>$null
            if ($LASTEXITCODE -eq 0 -and $headOut) { $headSha = $headOut.Trim() }
        } finally {
            Pop-Location
        }
    }

    $currentArtifacts = @(Get-ChildItem -Path $currentDir -File | Where-Object { $_.Name -ne "MANIFEST.txt" } | Sort-Object Name)
    $manifestLines = New-Object System.Collections.Generic.List[string]
    $manifestLines.Add("# TableTalk Current Releases")
    $manifestLines.Add("Synced (UTC): $((Get-Date).ToUniversalTime().ToString('yyyy-MM-dd HH:mm:ss'))Z")
    $manifestLines.Add("Git HEAD: $headSha")
    if (-not [string]::IsNullOrWhiteSpace($resolvedRunId)) {
        $manifestLines.Add("CI Run ID: $resolvedRunId")
    }
    $manifestLines.Add("")
    $manifestLines.Add("Files in releases/current/:")
    foreach ($art in $currentArtifacts) {
        $hash = (Get-FileHash -Path $art.FullName -Algorithm SHA256).Hash
        $ver = Get-ArtifactVersionInfo -FileName $art.Name -LastWriteUtc $art.LastWriteTimeUtc
        $manifestLines.Add("- $($art.Name) | $($ver.Label) | $($art.Length) bytes | SHA256: $hash")
    }
    Set-Content -Path (Join-Path $currentDir "MANIFEST.txt") -Value $manifestLines -Encoding UTF8

    Write-Output "Synced releases/current ($($currentArtifacts.Count) platforms) and releases/archive."
} finally {
    if ($stageDir -and (Test-Path $stageDir)) {
        Remove-Item -Path $stageDir -Recurse -Force -ErrorAction SilentlyContinue
    }
}
