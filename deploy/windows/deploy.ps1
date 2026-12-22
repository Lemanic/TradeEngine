<#
.SYNOPSIS
    Deploys a TradeEngine release on this machine: download, verify, swap the jar, restart the service, check that
    the new version is up — and put the previous jar back if it is not.

.DESCRIPTION
    Run from an elevated PowerShell (stopping and starting a service needs it), in the application directory where
    install.ps1 put this script:

        .\deploy.ps1                      # newest release on GitHub
        .\deploy.ps1 -Version 2026.12.22  # a given release (also the way to go back further than one version)
        .\deploy.ps1 -Rollback            # swap back to the previous jar (tradeengine.jar <-> tradeengine.jar.bak)

    Steps: newest/given release -> nothing to do if it already runs -> download tradeengine.jar + .sha256 -> SHA-256
    and build.version inside the jar must match -> optional attestation check (gh) -> stop service -> current jar
    becomes tradeengine.jar.bak -> new jar -> start -> wait for /actuator/health UP and /actuator/info = new version
    -> on timeout: previous jar back, start, check again. A Telegram message reports the outcome.

    Exit codes: 0 deployed (or already running), 1 failed and rolled back, 2 failed and NOT running (no previous jar,
    or the rollback failed too: start it by hand), 3 refused before touching anything (download, checksum, version).

    Schema migrations run inside the new jar (Flyway) at its start. A rollback keeps the migrated schema: fine for
    additive migrations, which is what every migration should be.
#>
[CmdletBinding()]
param(
    [string]$Version,
    [switch]$Rollback,
    [switch]$Force,
    [string]$AppDir = $PSScriptRoot,
    [string]$Repo = 'Lemanic/TradeEngine',
    # Tests only: releases from a directory <ReleaseDir>\<version>\tradeengine.jar(.sha256) instead of GitHub.
    [string]$ReleaseDir,
    [string]$HealthUrl = 'http://127.0.0.1:8091/actuator',
    [int]$StartTimeoutSec = 300,
    [string]$ServiceName = 'tradeengine',
    [switch]$RequireAttestation,
    [switch]$NoNotify
)

Set-StrictMode -Version 2.0
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'   # Invoke-WebRequest is many times slower with the progress bar on 5.1
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$Jar = Join-Path $AppDir 'tradeengine.jar'
$Bak = Join-Path $AppDir 'tradeengine.jar.bak'
$LogDir = Join-Path $AppDir 'logs'
$DownloadDir = Join-Path $AppDir 'downloads'
$VersionFile = Join-Path $AppDir 'deployed-version.txt'
$BakVersionFile = Join-Path $AppDir 'deployed-version.txt.bak'
# The .bak from before the current deploy: put back by an automatic rollback, so that -Rollback afterwards still
# reaches the version before the one that is running again.
$OlderBak = Join-Path $AppDir 'tradeengine.jar.bak2'
$OlderBakVersionFile = Join-Path $AppDir 'deployed-version.txt.bak2'

New-Item -ItemType Directory -Force -Path $LogDir, $DownloadDir | Out-Null
$LogFile = Join-Path $LogDir 'deploy.log'

function Write-Log([string]$Message, [string]$Level = 'INFO') {
    $line = '{0} {1,-5} {2}' -f (Get-Date -Format 'yyyy-MM-dd HH:mm:ss'), $Level, $Message
    Add-Content -Path $LogFile -Value $line -Encoding UTF8
    if ($Level -eq 'ERROR') { Write-Host $line -ForegroundColor Red }
    elseif ($Level -eq 'WARN') { Write-Host $line -ForegroundColor Yellow }
    else { Write-Host $line }
}

function Get-EnvValue([string]$Name) {
    # The process first, then the User variables straight from the registry: a scheduled task or an old console may
    # carry an environment from before the variable was set.
    $value = [Environment]::GetEnvironmentVariable($Name, 'Process')
    if (-not $value) { $value = [Environment]::GetEnvironmentVariable($Name, 'User') }
    return $value
}

function Send-Telegram([string]$Text) {
    if ($NoNotify) { return }
    $token = Get-EnvValue 'TELEGRAM_BOT_TOKEN'
    $chat = Get-EnvValue 'TELEGRAM_CHAT_ID'
    if (-not $token -or -not $chat) { Write-Log 'No TELEGRAM_BOT_TOKEN / TELEGRAM_CHAT_ID - no message sent' 'WARN'; return }
    try {
        # sendMessage only: no getUpdates, so it does not collide with the application's long-polling bot.
        # JSON as explicit UTF-8 bytes: Windows PowerShell 5.1 would form-encode Polish letters and emoji wrongly.
        $json = @{ chat_id = $chat; text = $Text } | ConvertTo-Json -Compress
        Invoke-RestMethod -Method Post -Uri "https://api.telegram.org/bot$token/sendMessage" `
            -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($json)) `
            -TimeoutSec 15 | Out-Null
    } catch {
        Write-Log "Telegram message not sent: $($_.Exception.Message -replace [regex]::Escape($token), '***')" 'WARN'
    }
}

function Get-RunningVersion {
    try {
        $info = Invoke-RestMethod -Uri "$HealthUrl/info" -TimeoutSec 5
        if ($info.build -and $info.build.version) { return [string]$info.build.version }
    } catch { }
    return $null
}

function Get-JarVersion([string]$Path) {
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [IO.Compression.ZipFile]::OpenRead($Path)
    try {
        $entry = $zip.GetEntry('META-INF/build-info.properties')
        if (-not $entry) { return $null }
        $reader = New-Object IO.StreamReader($entry.Open())
        try { $text = $reader.ReadToEnd() } finally { $reader.Dispose() }
        foreach ($line in $text -split "`n") {
            if ($line -match '^build\.version=(.+)$') { return $Matches[1].Trim() }
        }
        return $null
    } finally { $zip.Dispose() }
}

function Wait-Healthy([string]$Expected, [int]$TimeoutSec) {
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    $last = ''
    while ((Get-Date) -lt $deadline) {
        Start-Sleep -Seconds 5
        try {
            $health = Invoke-RestMethod -Uri "$HealthUrl/health" -TimeoutSec 5
            if ($health.status -eq 'UP') {
                $running = Get-RunningVersion
                if ($running -eq $Expected) { return $true }
                $last = "UP, but version '$running' instead of '$Expected'"
            } else {
                $last = "health $($health.status)"
            }
        } catch {
            $last = "not answering ($((Get-Service -Name $ServiceName).Status))"
        }
    }
    Write-Log "Not healthy after $TimeoutSec s: $last" 'ERROR'
    return $false
}

function Stop-App {
    $service = Get-Service -Name $ServiceName
    if ($service.Status -ne 'Stopped') {
        Write-Log "Stopping service $ServiceName"
        Stop-Service -Name $ServiceName -Force
        $service.WaitForStatus('Stopped', [TimeSpan]::FromSeconds(120))
    }
    # WinSW kills java on its own stop timeout; give Windows a moment to release the jar file.
    Start-Sleep -Seconds 2
}

function Start-App {
    Write-Log "Starting service $ServiceName"
    Start-Service -Name $ServiceName
}

function Show-LogTail {
    $out = Get-ChildItem -Path $LogDir -Filter 'tradeengine-service*.out.log' -ErrorAction SilentlyContinue |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if ($out) {
        Write-Log "Last lines of $($out.Name):" 'WARN'
        Get-Content -Path $out.FullName -Tail 40 | ForEach-Object { Write-Host "    $_" }
    }
}

function Read-VersionFile([string]$Path) {
    if (Test-Path $Path) { return (Get-Content -Path $Path -Raw).Trim() }
    return $null
}

# Restores the previous jar and checks it comes up. Returns $true when the previous version runs again.
function Restore-Previous([string]$Reason) {
    if (-not (Test-Path $Bak)) {
        Write-Log "No previous jar to go back to. $Reason" 'ERROR'
        return $false
    }
    $previous = Read-VersionFile $BakVersionFile
    if (-not $previous) { $previous = Get-JarVersion $Bak }
    Write-Log "Rolling back to $previous"
    Stop-App
    Copy-Item -Path $Bak -Destination $Jar -Force
    if ($previous) { Set-Content -Path $VersionFile -Value $previous -Encoding ASCII }
    if (Test-Path $OlderBak) {
        Move-Item -Path $OlderBak -Destination $Bak -Force
        if (Test-Path $OlderBakVersionFile) { Move-Item -Path $OlderBakVersionFile -Destination $BakVersionFile -Force }
        else { Remove-Item -Path $BakVersionFile -Force -ErrorAction SilentlyContinue }
    } else {
        # There was nothing before; the .bak now equals the running jar and would only mislead -Rollback.
        Remove-Item -Path $Bak, $BakVersionFile -Force -ErrorAction SilentlyContinue
    }
    Start-App
    return (Wait-Healthy $previous $StartTimeoutSec)
}

# Releases: GitHub, or a local directory in tests. Returns @{ Version; JarUrl; ShaUrl } (URLs or local paths).
function Resolve-Release([string]$Wanted) {
    if ($ReleaseDir) {
        if (-not $Wanted) {
            $Wanted = Get-ChildItem -Path $ReleaseDir -Directory | ForEach-Object { $_.Name } |
                Sort-Object { [version]$_ } -Descending | Select-Object -First 1
        }
        $dir = Join-Path $ReleaseDir $Wanted
        return @{ Version = $Wanted; JarUrl = (Join-Path $dir 'tradeengine.jar'); ShaUrl = (Join-Path $dir 'tradeengine.jar.sha256') }
    }
    if ($Wanted) { $uri = "https://api.github.com/repos/$Repo/releases/tags/v$Wanted" }
    else { $uri = "https://api.github.com/repos/$Repo/releases/latest" }
    $release = Invoke-RestMethod -Uri $uri -Headers @{ Accept = 'application/vnd.github+json' } -TimeoutSec 30
    $jarAsset = $release.assets | Where-Object { $_.name -eq 'tradeengine.jar' }
    $shaAsset = $release.assets | Where-Object { $_.name -eq 'tradeengine.jar.sha256' }
    if (-not $jarAsset -or -not $shaAsset) { throw "Release $($release.tag_name) has no tradeengine.jar / .sha256" }
    return @{ Version = ($release.tag_name -replace '^v', ''); JarUrl = $jarAsset.browser_download_url; ShaUrl = $shaAsset.browser_download_url }
}

function Get-File([string]$Source, [string]$Target) {
    if ($ReleaseDir) { Copy-Item -Path $Source -Destination $Target -Force }
    else { Invoke-WebRequest -Uri $Source -OutFile $Target -UseBasicParsing -TimeoutSec 600 }
}

# Downloads and verifies; returns the verified jar's path. Throws on any mismatch (nothing touched yet).
function Get-VerifiedJar($Release) {
    $dir = Join-Path $DownloadDir $Release.Version
    New-Item -ItemType Directory -Force -Path $dir | Out-Null
    $jarPath = Join-Path $dir 'tradeengine.jar'
    $shaPath = Join-Path $dir 'tradeengine.jar.sha256'
    Write-Log "Downloading $($Release.Version)"
    Get-File $Release.JarUrl $jarPath
    Get-File $Release.ShaUrl $shaPath

    $expected = ((Get-Content -Path $shaPath -Raw).Trim() -split '\s+')[0]
    $actual = (Get-FileHash -Path $jarPath -Algorithm SHA256).Hash
    if ($actual -ne $expected) { throw "SHA-256 mismatch: file $actual, release says $expected" }

    $inside = Get-JarVersion $jarPath
    if ($inside -ne $Release.Version) { throw "The jar says build.version '$inside', the release is '$($Release.Version)'" }

    $gh = Get-Command gh -ErrorAction SilentlyContinue
    if ($gh -and -not $ReleaseDir) {
        # Windows PowerShell 5.1 turns redirected stderr of a program into errors, which 'Stop' would throw.
        $ErrorActionPreference = 'Continue'
        & $gh.Source attestation verify $jarPath --repo $Repo *> $null
        $ErrorActionPreference = 'Stop'
        if ($LASTEXITCODE -ne 0) {
            if ($RequireAttestation) { throw 'gh attestation verify failed' }
            Write-Log 'gh attestation verify failed (not logged in to gh?) - continuing on the checksum alone' 'WARN'
        } else {
            Write-Log 'Attestation verified: built by this repository''s release workflow'
        }
    } elseif ($RequireAttestation) {
        throw 'gh is not installed, cannot verify the attestation'
    }
    Write-Log "Verified $($Release.Version) (SHA-256 $actual)"
    return $jarPath
}

function Remove-OldDownloads {
    Get-ChildItem -Path $DownloadDir -Directory | Sort-Object LastWriteTime -Descending |
        Select-Object -Skip 3 | Remove-Item -Recurse -Force -ErrorAction SilentlyContinue
}

# ── main ─────────────────────────────────────────────────────────────────────────────────────────────────────────

# One deploy at a time: a manual run and the scheduled one must not swap jars under each other.
$mutex = New-Object Threading.Mutex($false, 'Global\tradeengine-deploy')
if (-not $mutex.WaitOne(0)) { Write-Log 'Another deploy is running - exiting' 'WARN'; exit 3 }

try {
    if (-not (Get-Service -Name $ServiceName -ErrorAction SilentlyContinue)) {
        Write-Log "Service $ServiceName is not installed - run install.ps1 first" 'ERROR'; exit 3
    }
    $host_ = $env:COMPUTERNAME

    if ($Rollback) {
        if (-not (Test-Path $Bak)) { Write-Log 'No tradeengine.jar.bak - nothing to roll back to' 'ERROR'; exit 3 }
        $current = Read-VersionFile $VersionFile
        $previous = Read-VersionFile $BakVersionFile
        if (-not $previous) { $previous = Get-JarVersion $Bak }
        Write-Log "Manual rollback: $current -> $previous"
        Stop-App
        $swap = "$Jar.swap"
        Move-Item -Path $Jar -Destination $swap -Force
        Move-Item -Path $Bak -Destination $Jar -Force
        Move-Item -Path $swap -Destination $Bak -Force
        if ($previous) { Set-Content -Path $VersionFile -Value $previous -Encoding ASCII }
        if ($current) { Set-Content -Path $BakVersionFile -Value $current -Encoding ASCII }
        Start-App
        if (Wait-Healthy $previous $StartTimeoutSec) {
            Write-Log "Rolled back to $previous" ; Send-Telegram "↩️ TradeEngine: cofnięte do $previous (z $current) na $host_"
            exit 0
        }
        Show-LogTail
        Send-Telegram "🛑 TradeEngine: cofnięcie do $previous NIE wstało na $host_ — sprawdź ręcznie"
        exit 2
    }

    try {
        $release = Resolve-Release $Version
    } catch {
        Write-Log "Cannot read the release: $($_.Exception.Message)" 'ERROR'; exit 3
    }
    $target = $release.Version
    $running = Get-RunningVersion
    if (-not $running -and (Get-Service -Name $ServiceName).Status -eq 'Running') { $running = Read-VersionFile $VersionFile }

    if ($running -eq $target -and -not $Force) {
        Write-Log "Already running $target - nothing to do"
        exit 0
    }
    Write-Log "Deploying $target (running now: $(if ($running) { $running } else { 'nothing / unknown' }))"

    try {
        $newJar = Get-VerifiedJar $release
    } catch {
        Write-Log "Refused $target before touching anything: $($_.Exception.Message)" 'ERROR'
        Send-Telegram "⚠️ TradeEngine: deploy $target odrzucony przed podmianą — $($_.Exception.Message)"
        exit 3
    }

    Stop-App
    Remove-Item -Path $OlderBak, $OlderBakVersionFile -Force -ErrorAction SilentlyContinue
    if (Test-Path $Bak) {
        Copy-Item -Path $Bak -Destination $OlderBak -Force
        if (Test-Path $BakVersionFile) { Copy-Item -Path $BakVersionFile -Destination $OlderBakVersionFile -Force }
    }
    if (Test-Path $Jar) {
        Copy-Item -Path $Jar -Destination $Bak -Force
        $current = Read-VersionFile $VersionFile
        if (-not $current) { $current = Get-JarVersion $Jar }
        if ($current) { Set-Content -Path $BakVersionFile -Value $current -Encoding ASCII }
    }
    Copy-Item -Path $newJar -Destination $Jar -Force
    Set-Content -Path $VersionFile -Value $target -Encoding ASCII
    Start-App

    if (Wait-Healthy $target $StartTimeoutSec) {
        Write-Log "Deployed $target"
        Remove-Item -Path $OlderBak, $OlderBakVersionFile -Force -ErrorAction SilentlyContinue
        Send-Telegram "✅ TradeEngine $target wdrożony na $host_"
        Remove-OldDownloads
        exit 0
    }

    Show-LogTail
    if (Restore-Previous "Version $target did not come up.") {
        $back = Read-VersionFile $VersionFile
        Write-Log "Deploy of $target FAILED, rolled back to $back" 'ERROR'
        Send-Telegram "❌ TradeEngine: deploy $target nieudany, wróciłem do $back na $host_ (log: logs\deploy.log)"
        exit 1
    }
    Show-LogTail
    Write-Log "Deploy of $target FAILED and the application is NOT running" 'ERROR'
    Send-Telegram "🛑 TradeEngine: deploy $target nieudany i aplikacja NIE działa na $host_ — wymaga ręcznej interwencji"
    exit 2
} finally {
    $mutex.ReleaseMutex()
    $mutex.Dispose()
}
