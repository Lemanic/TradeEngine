<#
.SYNOPSIS
    Registers (or removes) the scheduled task that runs deploy.ps1 -Scheduled every few minutes: a tag pushed on
    GitHub becomes a deploy on this machine with nobody touching it.

.DESCRIPTION
    install.ps1 runs this after a successful first deploy. By hand, from an elevated PowerShell in the application
    directory:

        .\schedule.ps1            # register (or replace) the task tradeengine-deploy, every 5 minutes
        .\schedule.ps1 -Remove    # remove it; deploys are then by hand only (.\deploy.ps1)

    The task runs whether anybody is logged on or not, with the highest privileges (deploy.ps1 stops and starts the
    service). Under -Account CurrentUser it runs as you with S4U - no password stored - so deploy.ps1 reads your
    User variables for the Telegram messages. LocalSystem is for tests: it does not see them, so it sends nothing.

    Pausing the automatic deploys without removing the task: .\deploy.ps1 -Hold, and .\deploy.ps1 -Resume.
#>
[CmdletBinding()]
param(
    [string]$AppDir = $PSScriptRoot,
    [ValidateSet('CurrentUser', 'LocalSystem')][string]$Account = 'CurrentUser',
    [ValidateRange(1, 1440)][int]$IntervalMinutes = 5,
    # Tests only: more arguments for deploy.ps1 (a local release directory, another health URL).
    [string]$DeployArgs = '',
    [string]$TaskName = 'tradeengine-deploy',
    [switch]$Remove
)

Set-StrictMode -Version 2.0
$ErrorActionPreference = 'Stop'

function Fail([string]$Message) { Write-Host "ERROR: $Message" -ForegroundColor Red; exit 1 }

$principal = New-Object Security.Principal.WindowsPrincipal([Security.Principal.WindowsIdentity]::GetCurrent())
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    Fail 'Run this from PowerShell started as Administrator'
}

if ($Remove) {
    if (Get-ScheduledTask -TaskName $TaskName -ErrorAction SilentlyContinue) {
        Unregister-ScheduledTask -TaskName $TaskName -Confirm:$false
        Write-Host "Removed the task $TaskName. Deploys are by hand now: .\deploy.ps1"
    } else {
        Write-Host "There is no task $TaskName"
    }
    exit 0
}

# $AppDir is a [string] parameter: assigning Resolve-Path's object to it would turn it into text at once.
$resolved = Resolve-Path -Path $AppDir -ErrorAction SilentlyContinue
if (-not $resolved) { Fail 'AppDir does not exist' }
$AppDir = $resolved.Path.TrimEnd('\')
$deploy = Join-Path $AppDir 'deploy.ps1'
if (-not (Test-Path $deploy)) { Fail "No deploy.ps1 in $AppDir - run install.ps1 first" }

# -AppDir explicitly: under powershell.exe -File, deploy.ps1's default ($PSScriptRoot) came out empty on the
# Windows test, and every run of the task died at its first Join-Path.
$arguments = "-NoProfile -NonInteractive -ExecutionPolicy Bypass -File `"$deploy`" -Scheduled -AppDir `"$AppDir`""
if ($DeployArgs) { $arguments = "$arguments $DeployArgs" }
$action = New-ScheduledTaskAction -Execute 'powershell.exe' -Argument $arguments -WorkingDirectory $AppDir

# No -RepetitionDuration: repeats with no end (and goes on after a restart of Windows).
$trigger = New-ScheduledTaskTrigger -Once -At (Get-Date).AddMinutes($IntervalMinutes) `
    -RepetitionInterval (New-TimeSpan -Minutes $IntervalMinutes)

# IgnoreNew: a deploy that waits for a slow start is not joined by the next tick (deploy.ps1 has a mutex as well).
$settings = New-ScheduledTaskSettingsSet -MultipleInstances IgnoreNew -ExecutionTimeLimit (New-TimeSpan -Minutes 30) `
    -StartWhenAvailable -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries

if ($Account -eq 'LocalSystem') {
    $runAs = New-ScheduledTaskPrincipal -UserId 'SYSTEM' -LogonType ServiceAccount -RunLevel Highest
    $who = 'SYSTEM'
} else {
    $who = [Security.Principal.WindowsIdentity]::GetCurrent().Name
    $runAs = New-ScheduledTaskPrincipal -UserId $who -LogonType S4U -RunLevel Highest
}

$task = New-ScheduledTask -Action $action -Trigger $trigger -Settings $settings -Principal $runAs `
    -Description 'TradeEngine: deploys the newest GitHub release (deploy.ps1 -Scheduled). Pause: deploy.ps1 -Hold.'
Register-ScheduledTask -TaskName $TaskName -InputObject $task -Force | Out-Null

Write-Host "Registered the task $TaskName as $who, every $IntervalMinutes min:"
Write-Host "    powershell.exe $arguments"
Write-Host "What the last run did: $AppDir\logs\deploy-last-run.txt; what deployed: $AppDir\logs\deploy.log"
exit 0
