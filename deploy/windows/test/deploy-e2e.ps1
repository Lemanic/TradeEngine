<#
    End-to-end test of install.ps1 + deploy.ps1 on a real Windows machine (GitHub Actions windows-latest), with a real
    WinSW service and real jars, the dev profile (H2) instead of prod, and releases from a local directory:

        <ReleaseDir>\1.0.0, 2.0.0   good builds
        <ReleaseDir>\3.0.0          builds, verifies, and fails at startup (broken YAML) - the newest one
        <BadReleaseDir>\9.9.9       2.0.0's jar with a wrong checksum
        <BadReleaseDir>\8.8.8       2.0.0's jar, correct checksum, but its build.version is not 8.8.8

    Run by .github/workflows/deploy-test.yml; elevated (the runner is an administrator).
#>
param(
    [Parameter(Mandatory = $true)][string]$ReleaseDir,
    [Parameter(Mandatory = $true)][string]$BadReleaseDir,
    [string]$AppDir = 'C:\te-app'
)

Set-StrictMode -Version 2.0
$ErrorActionPreference = 'Stop'
$Scripts = Split-Path -Parent $PSScriptRoot
$Health = 'http://127.0.0.1:8081/actuator'
$script:failures = 0

function Check([bool]$Condition, [string]$What) {
    if ($Condition) { Write-Host "PASS  $What" -ForegroundColor Green }
    else { Write-Host "FAIL  $What" -ForegroundColor Red; $script:failures++ }
}

function Running {
    try { return [string](Invoke-RestMethod -Uri "$Health/info" -TimeoutSec 5).build.version } catch { return $null }
}

function Deploy([string[]]$Arguments) {
    $all = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', (Join-Path $AppDir 'deploy.ps1'),
        '-AppDir', $AppDir, '-ReleaseDir', $ReleaseDir, '-HealthUrl', $Health, '-StartTimeoutSec', '120', '-NoNotify') + $Arguments
    Write-Host "---- deploy.ps1 $($Arguments -join ' ')" -ForegroundColor Cyan
    & powershell.exe @all | Out-Host
    return $LASTEXITCODE
}

function Install([string[]]$Arguments) {
    $all = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', (Join-Path $Scripts 'install.ps1'),
        '-AppDir', $AppDir, '-Account', 'LocalSystem', '-SpringProfile', 'dev', '-NoDeploy') + $Arguments
    Write-Host "---- install.ps1 $($Arguments -join ' ')" -ForegroundColor Cyan
    # Kept, so that a refusal is checked by its reason: a crash also ends with a non-zero code.
    $script:installOutput = (& powershell.exe @all | ForEach-Object { "$_" }) -join "`n"
    $code = $LASTEXITCODE
    Write-Host $script:installOutput
    return $code
}

New-Item -ItemType Directory -Force -Path $AppDir | Out-Null

# install.ps1 takes a hashtable for -ExtraEnv, which -File cannot pass; this wrapper can.
$wrapper = Join-Path $env:TEMP 'install-with-env.ps1'
# An exception in install.ps1 must not end the wrapper with 0.
Set-Content -Path $wrapper -Encoding UTF8 -Value @"
`$ErrorActionPreference = 'Stop'
try {
    & '$(Join-Path $Scripts 'install.ps1')' -AppDir '$AppDir' -Account LocalSystem -SpringProfile dev -NoDeploy -SkipStateCheck ``
        -ExtraEnv @{ DB_USER = 'sa'; DB_PASSWORD = 'x'; TELEGRAM_BOT_TOKEN = 'x'; TELEGRAM_CHAT_ID = '0' }
    exit `$LASTEXITCODE
} catch {
    Write-Host "install.ps1 threw: `$_"
    exit 99
}
"@

Check (((Install @()) -eq 1) -and ($script:installOutput -match 'No accumulation-\*\.json')) 'install refuses a directory without the dry-run state files'
Check (-not (Get-Service tradeengine -ErrorAction SilentlyContinue)) '... and installs nothing'

& powershell.exe -NoProfile -ExecutionPolicy Bypass -File $wrapper | Out-Host
Check ($LASTEXITCODE -eq 0) 'install with -SkipStateCheck'
$service = Get-Service tradeengine -ErrorAction SilentlyContinue
Check ($service -and $service.StartType -eq 'Automatic') 'the service starts automatically'
if (-not $service) { Write-Host 'No service, nothing more to test' -ForegroundColor Red; exit 1 }
Check (((Install @('-SkipStateCheck')) -eq 1) -and ($script:installOutput -match 'already exists')) 'a second install refuses an existing service'

Check ((Deploy @('-Version', '1.0.0')) -eq 0) 'first deploy 1.0.0'
Check ((Running) -eq '1.0.0') '1.0.0 runs'

Check ((Deploy @('-Version', '2.0.0')) -eq 0) 'upgrade to 2.0.0'
Check ((Running) -eq '2.0.0') '2.0.0 runs'
Check ((Get-Content (Join-Path $AppDir 'deployed-version.txt.bak')).Trim() -eq '1.0.0') 'the previous jar is kept as 1.0.0'

# WinSW restarts a crashed application on its own. Before the broken release: Windows counts service failures
# for an hour (resetfailure), and after those the restart delay is already 5 minutes.
Get-CimInstance Win32_Process -Filter "Name = 'java.exe'" |
    Where-Object { $_.CommandLine -like '*tradeengine.jar*' } |
    ForEach-Object { Stop-Process -Id $_.ProcessId -Force }
$back = $false
foreach ($i in 1..30) { Start-Sleep -Seconds 5; if ((Running) -eq '2.0.0') { $back = $true; break } }
Check $back 'a killed java is restarted by the service'

Check ((Deploy @('-Version', '2.0.0')) -eq 0) 'the same version again'
Check ((Select-String -Path (Join-Path $AppDir 'logs\deploy.log') -Pattern 'Already running 2.0.0' -Quiet)) '... is a no-op'

Check ((Deploy @()) -eq 1) 'the newest release (3.0.0) fails to start and is rolled back'
Check ((Running) -eq '2.0.0') '2.0.0 runs again'
Check ((Get-Content (Join-Path $AppDir 'deployed-version.txt.bak')).Trim() -eq '1.0.0') '... and the backup is 1.0.0 again'

$saved = $ReleaseDir
$ReleaseDir = $BadReleaseDir
Check ((Deploy @('-Version', '9.9.9')) -eq 3) 'a wrong checksum is refused'
Check ((Deploy @('-Version', '8.8.8')) -eq 3) 'a jar whose build.version is not the release is refused'
$ReleaseDir = $saved
Check ((Running) -eq '2.0.0') '2.0.0 was not touched by the refused ones'

Check ((Deploy @('-Rollback')) -eq 0) 'manual rollback'
Check ((Running) -eq '1.0.0') '1.0.0 runs after the rollback'
Check ((Deploy @('-Rollback')) -eq 0) 'a second manual rollback swaps back'
Check ((Running) -eq '2.0.0') '2.0.0 runs again'

if ($script:failures -gt 0) { Write-Host "$script:failures check(s) failed" -ForegroundColor Red; exit 1 }
Write-Host 'All checks passed' -ForegroundColor Green
