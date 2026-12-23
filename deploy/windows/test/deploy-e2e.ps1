<#
    End-to-end test of install.ps1 + deploy.ps1 on a real Windows machine (GitHub Actions windows-latest), with a real
    WinSW service and real jars, the dev profile (H2) instead of prod, and releases from a local directory:

        <ReleaseDir>\1.0.0, 2.0.0   good builds
        <ReleaseDir>\3.0.0          builds, verifies, and fails at startup (broken YAML) - the newest one
        <BadReleaseDir>\9.9.9       2.0.0's jar with a wrong checksum
        <BadReleaseDir>\8.8.8       2.0.0's jar, correct checksum, but its build.version is not 8.8.8
        <LaterReleaseDir>\4.0.0     a good build, copied into <ReleaseDir> for the scheduled runs (stage 4)

    Then the scheduled runs (deploy.ps1 -Scheduled) and the real task from schedule.ps1, run as SYSTEM.

    Run by .github/workflows/deploy-test.yml; elevated (the runner is an administrator).
#>
param(
    [Parameter(Mandatory = $true)][string]$ReleaseDir,
    [Parameter(Mandatory = $true)][string]$BadReleaseDir,
    [Parameter(Mandatory = $true)][string]$LaterReleaseDir,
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

$HoldFile = Join-Path $AppDir 'deploy-state\hold.txt'

function Failed {
    $file = Join-Path $AppDir 'deploy-state\failed-versions.txt'
    if (Test-Path $file) { return @(Get-Content $file | ForEach-Object { $_.Trim() }) }
    return @()
}

function LastRun { return (Get-Content (Join-Path $AppDir 'logs\deploy-last-run.txt') -Raw).Trim() }

function Waiting([string]$Version) {
    return @(Select-String -Path (Join-Path $AppDir 'logs\deploy.log') -Pattern "Release $Version is waiting").Count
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
        '-AppDir', $AppDir, '-Account', 'LocalSystem', '-SpringProfile', 'dev', '-NoDeploy', '-NoSchedule') + $Arguments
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
    & '$(Join-Path $Scripts 'install.ps1')' -AppDir '$AppDir' -Account LocalSystem -SpringProfile dev -NoDeploy -NoSchedule -SkipStateCheck ``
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
Check (Test-Path $HoldFile) 'a version chosen by hand puts the automatic deploys on hold'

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
Check (-not (Test-Path $HoldFile)) '... (a plain deploy by hand lifts the hold)'
Check ((Failed) -contains '3.0.0') '... and is remembered as failed'
Check ((Running) -eq '2.0.0') '2.0.0 runs again'
Check ((Get-Content (Join-Path $AppDir 'deployed-version.txt.bak')).Trim() -eq '1.0.0') '... and the backup is 1.0.0 again'

$saved = $ReleaseDir
$ReleaseDir = $BadReleaseDir
Check ((Deploy @('-Version', '9.9.9')) -eq 3) 'a wrong checksum is refused'
Check ((Deploy @('-Version', '8.8.8')) -eq 3) 'a jar whose build.version is not the release is refused'
$ReleaseDir = $saved
Check ((Running) -eq '2.0.0') '2.0.0 was not touched by the refused ones'
Check (((Failed) -contains '9.9.9') -and ((Failed) -contains '8.8.8')) '... which are remembered as failed'
Check (-not (Test-Path $HoldFile)) '... and put nothing on hold'

Check ((Deploy @('-Rollback')) -eq 0) 'manual rollback'
Check ((Running) -eq '1.0.0') '1.0.0 runs after the rollback'
Check (Test-Path $HoldFile) '... which puts the automatic deploys on hold'
Check ((Deploy @('-Rollback')) -eq 0) 'a second manual rollback swaps back'
Check ((Running) -eq '2.0.0') '2.0.0 runs again'

# ---- Scheduled runs (stage 4). Now: 2.0.0 runs, on hold after the rollbacks, 3.0.0 (the newest) failed before.

Check ((Deploy @('-Scheduled')) -eq 0) 'a scheduled run on hold'
Check ((LastRun) -match 'on hold') '... does nothing'
Check ((Deploy @('-Scheduled')) -eq 0) 'a second scheduled run on hold'
Check ((Waiting '3.0.0') -eq 1) '... reports the waiting release once, not on every run'

Check ((Deploy @('-Resume')) -eq 0) 'resume'
Check (-not (Test-Path $HoldFile)) '... lifts the hold'
Check ((Deploy @('-Scheduled')) -eq 0) 'a scheduled run after resume'
Check ((LastRun) -match '3\.0\.0 failed before') '... skips the release that failed'
Check ((Running) -eq '2.0.0') '... and leaves 2.0.0 running'

Copy-Item -Path (Join-Path $LaterReleaseDir '4.0.0') -Destination $ReleaseDir -Recurse
Write-Host '---- release 4.0.0 published' -ForegroundColor Cyan

# A service stopped on purpose (docs/deploy.md: a failed first deploy) is never started by a scheduled run.
Stop-Service -Name tradeengine
& sc.exe config tradeengine start= demand | Out-Null
Check ((Deploy @('-Scheduled')) -eq 0) 'a scheduled run with the service stopped and set to manual start'
Check ((Get-Service tradeengine).Status -eq 'Stopped') '... leaves it stopped'
Check ((Get-Content (Join-Path $AppDir 'deployed-version.txt')).Trim() -eq '2.0.0') '... and deploys nothing'
& sc.exe config tradeengine start= delayed-auto | Out-Null
Start-Service -Name tradeengine
$up = $false
foreach ($i in 1..24) { Start-Sleep -Seconds 5; if ((Running) -eq '2.0.0') { $up = $true; break } }
Check $up '2.0.0 is up again'

# The real task, as SYSTEM, with this test's releases and health URL. Run by its trigger, as on prod:
# Start-ScheduledTask once started nothing at all (the trigger did, 5 minutes later).
& wevtutil.exe set-log Microsoft-Windows-TaskScheduler/Operational /enabled:true | Out-Null
Check (Test-Path (Join-Path $AppDir 'schedule.ps1')) 'install.ps1 copied schedule.ps1 into the application directory'
$deployArgs = "-ReleaseDir $ReleaseDir -HealthUrl $Health -StartTimeoutSec 120 -NoNotify"

function Schedule([string[]]$Arguments) {
    & powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $AppDir 'schedule.ps1') @Arguments | Out-Host
    return $LASTEXITCODE
}

function TaskDiagnostics {
    Get-ScheduledTaskInfo -TaskName tradeengine-deploy -ErrorAction SilentlyContinue | Format-List | Out-Host
    $crash = Join-Path $AppDir 'logs\deploy-crash.log'
    if (Test-Path $crash) { Write-Host '---- deploy-crash.log'; Get-Content $crash | Out-Host } else { Write-Host '---- no deploy-crash.log' }
    $action = (Get-ScheduledTask -TaskName tradeengine-deploy).Actions[0]
    Write-Host "---- the task's command, run here as $([Security.Principal.WindowsIdentity]::GetCurrent().Name): $($action.Arguments)"
    $output = cmd.exe /c "powershell.exe $($action.Arguments) 2>&1"
    Write-Host "exit $LASTEXITCODE"
    $output | Out-Host
    Get-WinEvent -LogName Microsoft-Windows-TaskScheduler/Operational -MaxEvents 15 -ErrorAction SilentlyContinue |
        Format-Table TimeCreated, Id, Message -AutoSize -Wrap | Out-Host
}

# Waits for the task to write a new outcome to deploy-last-run.txt and to stop reporting 0x41301 (running).
function WaitForTaskRun([int]$TimeoutSec) {
    $file = Join-Path $AppDir 'logs\deploy-last-run.txt'
    $before = (Get-Item $file).LastWriteTime
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    while ((Get-Date) -lt $deadline) {
        Start-Sleep -Seconds 5
        $written = (Get-Item $file).LastWriteTime -gt $before -and (LastRun) -match ' scheduled exit '
        if ($written -and (Get-ScheduledTaskInfo -TaskName tradeengine-deploy).LastTaskResult -ne 0x41301) { return $true }
    }
    TaskDiagnostics
    return $false
}

Check ((Schedule @('-AppDir', $AppDir, '-Account', 'LocalSystem', '-DeployArgs', $deployArgs)) -eq 0) 'schedule.ps1 registers the task'
$task = Get-ScheduledTask -TaskName tradeengine-deploy -ErrorAction SilentlyContinue
Check ($task -and $task.Actions[0].Arguments -match '-Scheduled') 'the task runs deploy.ps1 -Scheduled'
Check ($task -and $task.Actions[0].Arguments -match ('-AppDir "' + [regex]::Escape($AppDir) + '"')) '... for this application directory'
Check ($task -and $task.Triggers[0].Repetition.Interval -eq 'PT5M') '... every 5 minutes'
Check ($task -and -not $task.Triggers[0].Repetition.Duration) '... with no end'
Check ($task -and $task.Principal.RunLevel -eq 'Highest') '... with the highest privileges'

# Every minute from here, so that waiting for the trigger itself takes a minute, not five.
Check ((Schedule @('-AppDir', $AppDir, '-Account', 'LocalSystem', '-DeployArgs', $deployArgs, '-IntervalMinutes', '1')) -eq 0) `
    'schedule.ps1 replaces the task (every minute for the rest of the test)'
Check ((Get-ScheduledTask -TaskName tradeengine-deploy).Triggers[0].Repetition.Interval -eq 'PT1M') '... with the new interval'

Check (WaitForTaskRun 300) 'the trigger ran the task'
Check ((Get-ScheduledTaskInfo -TaskName tradeengine-deploy).LastTaskResult -eq 0) '... with exit code 0'
Check ((Running) -eq '4.0.0') '... and it deployed the new release 4.0.0 by itself'
Check ((LastRun) -match 'scheduled exit 0: deployed 4\.0\.0') '... as a scheduled run'

$lines = @(Get-Content (Join-Path $AppDir 'logs\deploy.log')).Count
Check (WaitForTaskRun 150) 'the next tick ran'
Check ((LastRun) -match '4\.0\.0 already deployed') '... with nothing to do'
Check (@(Get-Content (Join-Path $AppDir 'logs\deploy.log')).Count -eq $lines) '... and wrote nothing to deploy.log'
Check ((Running) -eq '4.0.0') '... and 4.0.0 still runs'

Check ((Schedule @('-Remove')) -eq 0) 'schedule.ps1 -Remove'
Check (-not (Get-ScheduledTask -TaskName tradeengine-deploy -ErrorAction SilentlyContinue)) '... removes the task'

if ($script:failures -gt 0) { Write-Host "$script:failures check(s) failed" -ForegroundColor Red; exit 1 }
Write-Host 'All checks passed' -ForegroundColor Green
