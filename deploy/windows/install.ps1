<#
.SYNOPSIS
    One-time setup of TradeEngine as a Windows service (WinSW), in the directory the jar runs from today.

.DESCRIPTION
    Run once, from an elevated PowerShell, from a checkout or a copy of deploy\windows\ (the three files together):

        .\install.ps1 -AppDir C:\tradeengine\app

    -AppDir must be the directory the jar is started from today: the dry-run accounts (accumulation-*.json) live
    there and the service starts in it. If none of them is there, the script stops: started elsewhere, the dry runs
    would open new accounts from zero.

    What it does: checks Java 25 and that port 8080 is free (the old jar stopped — two Telegram bots on one token
    fight with 409), downloads WinSW 2.15.0 and checks its pinned SHA-256, writes tradeengine-service.exe/.xml and
    deploy.ps1 + schedule.ps1 into -AppDir, installs the service under your account (it asks for the account password,
    so that the service reads the same User variables as the console did), runs deploy.ps1 for the newest release and,
    if that succeeded, schedule.ps1: from then on every new release is deployed within minutes, by itself.
    A failed first deploy registers no task - docs/deploy.md, "Gdy pierwszy deploy się nie uda".

    If the application then fails on an unresolved ${...} placeholder, the service does not see the User variables;
    copy them into the service and deploy again:

        .\install.ps1 -AppDir C:\tradeengine\app -CopyUserVariables
        .\deploy.ps1 -Force

    (-CopyUserVariables on an installed service only refreshes its environment; repeat it after changing a variable.)
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$AppDir,
    [string]$JavaExe,
    [string]$SpringProfile = 'prod',
    [string]$JvmArgs = '',
    [ValidateSet('CurrentUser', 'LocalSystem')][string]$Account = 'CurrentUser',
    # Extra environment variables written into the service configuration (tests; a value must not be empty).
    [hashtable]$ExtraEnv = @{},
    [switch]$CopyUserVariables,
    [switch]$SkipStateCheck,
    [switch]$NoDeploy,
    # No scheduled task (tests; or deploys by hand only). schedule.ps1 registers it later.
    [switch]$NoSchedule,
    [string]$ServiceName = 'tradeengine'
)

Set-StrictMode -Version 2.0
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$WinSWUrl = 'https://github.com/winsw/winsw/releases/download/v2.15.0/WinSW-x64.exe'
$WinSWSha256 = '224BC2A25E9A7897CD465FA77E1E042D8FE317E48AB45C6F8AE1F15452F8F99A'   # = GitHub's asset digest

function Fail([string]$Message) { Write-Host "ERROR: $Message" -ForegroundColor Red; exit 1 }
function Step([string]$Message) { Write-Host "==> $Message" -ForegroundColor Cyan }

function Escape-Xml([string]$Text) { return [Security.SecurityElement]::Escape($Text) }

# The service's own environment (REG_MULTI_SZ "Environment" under its key), which Windows hands to the process.
function Copy-UserVariablesToService {
    $key = "HKLM:\SYSTEM\CurrentControlSet\Services\$ServiceName"
    if (-not (Test-Path $key)) { Fail "Service $ServiceName is not installed" }
    $user = [Environment]::GetEnvironmentVariables('User')
    $pairs = @()
    foreach ($name in ($user.Keys | Sort-Object)) {
        if ($name -in @('Path', 'TEMP', 'TMP', 'OneDrive', 'OneDriveConsumer')) { continue }
        $pairs += "$name=$($user[$name])"
    }
    New-ItemProperty -Path $key -Name 'Environment' -PropertyType MultiString -Value $pairs -Force | Out-Null
    Write-Host "Copied $($pairs.Count) User variables into the service environment (names only):"
    $pairs | ForEach-Object { Write-Host "    $(($_ -split '=', 2)[0])" }
}

$principal = New-Object Security.Principal.WindowsPrincipal([Security.Principal.WindowsIdentity]::GetCurrent())
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    Fail 'Run this from PowerShell started as Administrator'
}

# $AppDir is a [string] parameter: assigning Resolve-Path's object to it would turn it into text at once.
$resolved = Resolve-Path -Path $AppDir -ErrorAction SilentlyContinue
if (-not $resolved) { Fail 'AppDir does not exist' }
$AppDir = $resolved.Path.TrimEnd('\')

if ($CopyUserVariables -and (Get-Service -Name $ServiceName -ErrorAction SilentlyContinue)) {
    Step 'Service already installed - only refreshing its environment from the User variables'
    Copy-UserVariablesToService
    Write-Host 'Restart the service (or .\deploy.ps1 -Force) to use it.'
    exit 0
}

if (Get-Service -Name $ServiceName -ErrorAction SilentlyContinue) {
    Fail "Service $ServiceName already exists. To reinstall: $AppDir\tradeengine-service.exe uninstall, then run this again."
}

Step "Application directory: $AppDir"
$state = @(Get-ChildItem -Path $AppDir -Filter 'accumulation-*.json' -ErrorAction SilentlyContinue)
if ($state.Count -eq 0 -and -not $SkipStateCheck) {
    Fail ("No accumulation-*.json in $AppDir. Point -AppDir at the directory the jar runs from today, " +
          'or pass -SkipStateCheck if the dry runs really should start from zero.')
}
$state | ForEach-Object { Write-Host "    state file: $($_.Name)" }

Step 'Java'
if (-not $JavaExe) {
    $cmd = Get-Command java -ErrorAction SilentlyContinue
    if (-not $cmd) { Fail 'java is not on PATH; pass -JavaExe C:\path\to\bin\java.exe' }
    $JavaExe = $cmd.Source
}
# java -version writes to stderr; Windows PowerShell 5.1 turns redirected stderr into errors, which 'Stop' throws.
$ErrorActionPreference = 'Continue'
$versionOutput = (& $JavaExe -version 2>&1 | ForEach-Object { "$_" }) -join "`n"
$ErrorActionPreference = 'Stop'
if ($versionOutput -notmatch 'version "(\d+)') { Fail "Cannot read the Java version from: $versionOutput" }
if ([int]$Matches[1] -lt 25) { Fail "Java $($Matches[1]) at $JavaExe; the application needs 25" }
Write-Host "    $JavaExe (Java $($Matches[1]))"

Step 'Port 8080'
$listening = Get-NetTCPConnection -LocalPort 8080 -State Listen -ErrorAction SilentlyContinue
if ($listening) {
    $owner = Get-Process -Id ($listening | Select-Object -First 1).OwningProcess -ErrorAction SilentlyContinue
    Fail ("Port 8080 is taken by $($owner.ProcessName) (PID $($owner.Id)) - stop the jar running in its terminal " +
          'window first (Ctrl+C), otherwise two Telegram bots on one token fight with 409.')
}

Step 'WinSW 2.15.0'
$exe = Join-Path $AppDir 'tradeengine-service.exe'
Invoke-WebRequest -Uri $WinSWUrl -OutFile $exe -UseBasicParsing
$hash = (Get-FileHash -Path $exe -Algorithm SHA256).Hash
if ($hash -ne $WinSWSha256) {
    Remove-Item $exe -Force
    Fail "WinSW checksum mismatch: $hash (expected $WinSWSha256) - not installing"
}

Step 'Service configuration'
$envXml = ''
foreach ($name in ($ExtraEnv.Keys | Sort-Object)) {
    $envXml += "  <env name=""$(Escape-Xml $name)"" value=""$(Escape-Xml ([string]$ExtraEnv[$name]))""/>`r`n"
}
$template = Get-Content -Path (Join-Path $PSScriptRoot 'tradeengine-service.xml.template') -Raw -Encoding UTF8
$xml = $template.Replace('{{JAVA_EXE}}', (Escape-Xml $JavaExe))
$xml = $xml.Replace('{{JVM_ARGS}}', (Escape-Xml $JvmArgs))
$xml = $xml.Replace('{{PROFILE}}', (Escape-Xml $SpringProfile))
$xml = $xml.Replace('{{APP_DIR}}', (Escape-Xml $AppDir))
$xml = $xml.Replace('{{EXTRA_ENV}}', $envXml)
[IO.File]::WriteAllText((Join-Path $AppDir 'tradeengine-service.xml'), $xml, (New-Object Text.UTF8Encoding($false)))
Copy-Item -Path (Join-Path $PSScriptRoot 'deploy.ps1') -Destination (Join-Path $AppDir 'deploy.ps1') -Force
Copy-Item -Path (Join-Path $PSScriptRoot 'schedule.ps1') -Destination (Join-Path $AppDir 'schedule.ps1') -Force

Step "Installing the service ($Account)"
if ($Account -eq 'CurrentUser') {
    Write-Host "    WinSW asks for the account and its password. Account: .\$env:USERNAME (or the full name shown in"
    Write-Host '    whoami); for a Microsoft account the password is the Microsoft account password, not the PIN.'
    Write-Host '    Answer y to "allow log on as a service".'
    & $exe install /p
} else {
    & $exe install
}
if ($LASTEXITCODE -ne 0) { Fail "WinSW install failed with exit code $LASTEXITCODE" }

if ($CopyUserVariables) { Copy-UserVariablesToService }

Write-Host ''
Write-Host "Installed service $ServiceName. Logs: $AppDir\logs. Commands (elevated):"
Write-Host "    Start-Service $ServiceName / Stop-Service $ServiceName / Get-Service $ServiceName"
Write-Host "    $AppDir\deploy.ps1   (newest release)   $AppDir\deploy.ps1 -Rollback"

function Register-Schedule {
    Step 'Scheduled deploys'
    & (Join-Path $AppDir 'schedule.ps1') -AppDir $AppDir -Account $Account
    if ($LASTEXITCODE -ne 0) { Fail 'schedule.ps1 failed - the service is installed, the automatic deploys are not' }
}

if ($NoDeploy) {
    if (-not $NoSchedule) { Register-Schedule }
    exit 0
}
Step 'First deploy'
& (Join-Path $AppDir 'deploy.ps1') -AppDir $AppDir -ServiceName $ServiceName
$code = $LASTEXITCODE
if ($code -ne 0) {
    Write-Host ''
    Write-Host "The first deploy failed (exit $code), so no scheduled task was registered. docs/deploy.md," -ForegroundColor Red
    Write-Host '"Gdy pierwszy deploy się nie uda"; once fixed: .\deploy.ps1, then .\schedule.ps1' -ForegroundColor Red
    exit $code
}
if (-not $NoSchedule) { Register-Schedule }
exit 0
