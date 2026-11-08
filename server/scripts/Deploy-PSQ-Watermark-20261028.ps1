[CmdletBinding()]
param(
    [ValidateSet('All','Backend','PWA')][string] $Component = 'All',
    [string] $InstallRoot = 'C:\Services\PhigrosScore',
    [string] $WebInstallRoot = 'C:\Services\PSQWeb',
    [string] $BackendTaskName = 'PhigrosScore-Backend',
    [string] $WebTaskName = 'PSQ-Web',
    [string] $BackendOrigin = 'http://127.0.0.1:3939',
    [string] $PublicOrigin = 'https://api.plc-liangpi-cup.xyz',
    [string] $WebPublicOrigin = 'https://phiscorequery.top',
    [switch] $ValidateOnly
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression,System.IO.Compression.FileSystem
$bundle = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..')).TrimEnd('\')
$InstallRoot = [IO.Path]::GetFullPath($InstallRoot).TrimEnd('\')
$WebInstallRoot = [IO.Path]::GetFullPath($WebInstallRoot).TrimEnd('\')
$withBackend = $Component -in @('All','Backend')
$withWeb = $Component -in @('All','PWA')
function Assert-PlainPath([string] $Path) {
    $part = [IO.Path]::GetFullPath($Path)
    while ($part) {
        if ((Test-Path -LiteralPath $part) -and ((Get-Item -LiteralPath $part -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw "Reparse point is not allowed: $part" }
        $parent = Split-Path -Parent $part
        if ($parent -eq $part) { break }
        $part = $parent
    }
}
function Checked([string] $Root, [string] $Relative) {
    $path = [IO.Path]::GetFullPath((Join-Path $Root $Relative))
    if (!$path.StartsWith($Root+'\',[StringComparison]::OrdinalIgnoreCase)) { throw 'Path escapes its root.' }
    Assert-PlainPath $path
    return $path
}
function Assert-Root([string] $Root) {
    if ($Root.Length -lt 10 -or $Root -eq [IO.Path]::GetPathRoot($Root).TrimEnd('\') -or $Root -eq $bundle -or
        $Root.StartsWith($bundle+'\',[StringComparison]::OrdinalIgnoreCase) -or $bundle.StartsWith($Root+'\',[StringComparison]::OrdinalIgnoreCase)) { throw 'Extract outside the existing installations.' }
    Assert-PlainPath $Root
}
function Required([string] $Path) {
    Assert-PlainPath $Path
    if (!(Test-Path -LiteralPath $Path -PathType Leaf) -or (Get-Item -LiteralPath $Path).Length -eq 0) { throw "Missing file: $Path" }
}
function Read-Json([string] $Path) { [IO.File]::ReadAllText($Path,[Text.Encoding]::UTF8) | ConvertFrom-Json }
function Wait-Health([string] $Origin, [string] $Build = '') {
    $route = if ($Build) { '/api/health' } else { '/health' }
    $deadline = (Get-Date).AddSeconds(45)
    do {
        try {
            $response = Invoke-WebRequest ($Origin.TrimEnd('/')+$route) -UseBasicParsing -TimeoutSec 4 -Headers @{'Cache-Control'='no-cache'}
            if ($response.StatusCode -eq 200) {
                if (!$Build) { return }
                $health = $response.Content | ConvertFrom-Json
                if ($health.ok -and $health.webBuild -eq $Build) { return }
            }
        } catch { }
        Start-Sleep -Milliseconds 500
    } while ((Get-Date) -lt $deadline)
    throw "Health/version check failed: $Origin$route"
}
function Stop-ManagedTask($Service) {
    if ((Get-ScheduledTask -TaskName $Service.Name -ErrorAction Stop).State -eq 'Running') { Stop-ScheduledTask -TaskName $Service.Name -ErrorAction Stop }
    $deadline = (Get-Date).AddSeconds(25)
    do {
        $active = $false
        if ($Service.Exe) {
            $processes = @(Get-CimInstance Win32_Process | Where-Object { $_.ExecutablePath -and $_.ExecutablePath -ieq $Service.Exe })
            foreach ($process in $processes) {
                try { Stop-Process -Id $process.ProcessId -Force -ErrorAction Stop }
                catch { if (Get-Process -Id $process.ProcessId -ErrorAction SilentlyContinue) { throw } }
            }
            $active = $processes.Count -gt 0
        }
        if ($Service.Port) { $active = @(Get-NetTCPConnection -LocalPort $Service.Port -State Listen -ErrorAction SilentlyContinue).Count -gt 0 }
        if (!$active -and (Get-ScheduledTask -TaskName $Service.Name).State -ne 'Running') { return }
        Start-Sleep -Milliseconds 250
    } while ((Get-Date) -lt $deadline)
    throw "Task/port did not stop: $($Service.Name). No unknown process was terminated."
}
function Atomic-Copy([string] $Source, [string] $Destination) {
    New-Item -ItemType Directory -Path (Split-Path -Parent $Destination) -Force | Out-Null
    $temp = $Destination+'.watermark-'+[Guid]::NewGuid().ToString('N')
    $previous = $Destination+'.previous-'+[Guid]::NewGuid().ToString('N')
    try {
        Copy-Item -LiteralPath $Source -Destination $temp
        if (Test-Path -LiteralPath $Destination -PathType Leaf) { [IO.File]::Replace($temp,$Destination,$previous,$true) }
        else { [IO.File]::Move($temp,$Destination) }
    } finally { foreach ($path in @($temp,$previous)) { if (Test-Path -LiteralPath $path -PathType Leaf) { Remove-Item -LiteralPath $path -Force } } }
}
Assert-PlainPath $bundle
$manifest = Read-Json (Join-Path $bundle 'SERVER_ONLY_MANIFEST.json')
if ($manifest.package -ne 'server-only-upgrade-Pre-0.9.8.0-WatermarkURL-20261028' -or $manifest.kind -ne 'server-only' -or
    $manifest.includesApk -ne $false -or $manifest.modifiesAppUpdate -ne $false -or $manifest.includesLegacyConstantsChanges -ne $false) { throw 'Unexpected watermark-only package.' }
foreach ($file in Get-ChildItem -LiteralPath $bundle -Recurse -File -Force) {
    Assert-PlainPath $file.FullName
    if ($file.Name -in @('latest.json','.env','config.toml','cookie.key','Publish-AppUpdate.ps1') -or $file.Name -match '\.apk$|\.(db|sqlite)(-|$)|\.log$') { throw 'Unexpected private, user-data or APP-publishing file.' }
}
$files = @()
$services = @()
$stamp = 'watermark-url-'+(Get-Date -Format 'yyyyMMdd-HHmmss')+'-'+[Guid]::NewGuid().ToString('N').Substring(0,8)
if ($withBackend) {
    Assert-Root $InstallRoot
    $backendExe = Checked $InstallRoot 'current\backend\phi-backend.exe'
    $caddyConfig = Checked $InstallRoot 'current\caddy\Caddyfile'
    Required $backendExe
    Required $caddyConfig
    $sourceNames = [regex]::Matches([IO.File]::ReadAllText($caddyConfig),'(?m)^[\t ]*rewrite[\t ]+\*[\t ]+/(?<name>backend-source-[A-Za-z0-9+_.-]+\.zip)[\t ]*\r?$')
    if ($sourceNames.Count -ne 1) { throw 'Cannot identify the installed /source archive; no files changed.' }
    $backendSource = Join-Path $bundle 'source\backend-source-Pre-0.9.8.0-WatermarkURL.zip'
    Required $backendSource
    $archive = [IO.Compression.ZipFile]::OpenRead($backendSource)
    try {
        if ($archive.GetEntry('src/features/image/legacy_constants.rs')) { throw 'Unreleased legacy-constants hot-update code is not allowed.' }
        foreach ($entry in @('Cargo.toml','Cargo.lock','src/features/image/renderer/text.rs','src/features/image/handler/time_rewind.rs','resources/difficulty_20250214.csv')) {
            if (!$archive.GetEntry($entry)) { throw "Missing corresponding source: $entry" }
        }
    } finally { $archive.Dispose() }
    foreach ($file in Get-ChildItem -LiteralPath (Join-Path $bundle 'backend') -Recurse -File) {
        $relative = 'current\backend\'+$file.FullName.Substring((Join-Path $bundle 'backend').Length+1)
        if ($file.Extension -ieq '.csv' -or $file.Name -ieq 'config.toml') { throw 'Runtime constants/config files must not be included.' }
        $files += @{Source=$file.FullName;Root=$InstallRoot;Relative=$relative}
    }
    Required (Join-Path $bundle 'backend\phi-backend.exe')
    $stream = [IO.File]::OpenRead((Join-Path $bundle 'backend\phi-backend.exe'))
    try { if ($stream.Length -lt 1024 -or $stream.ReadByte() -ne 77 -or $stream.ReadByte() -ne 90) { throw 'Invalid backend executable.' } } finally { $stream.Dispose() }
    $files += @{Source=$backendSource;Root=$InstallRoot;Relative=('source\'+$sourceNames[0].Groups['name'].Value)}
    $task = Get-ScheduledTask -TaskName $BackendTaskName -ErrorAction Stop
    $runner = Checked $InstallRoot 'current\scripts\Run-Backend.ps1'
    if (!@($task.Actions).Count) { throw 'Backend task has no action.' }
    foreach ($action in @($task.Actions)) {
        if ($action.Execute -ine $backendExe -and $action.Arguments -notmatch [regex]::Escape($runner)) { throw 'Backend task does not belong to InstallRoot.' }
    }
    $services += @{Name=$BackendTaskName;Exe=$backendExe;Port=0;WasRunning=($task.State -eq 'Running')}
}
if ($withWeb) {
    Assert-Root $WebInstallRoot
    if ($WebInstallRoot -eq $InstallRoot -or $WebInstallRoot.StartsWith($InstallRoot+'\',[StringComparison]::OrdinalIgnoreCase) -or $InstallRoot.StartsWith($WebInstallRoot+'\',[StringComparison]::OrdinalIgnoreCase)) { throw 'Backend and PWA installations must be separate.' }
    foreach ($relative in @('.env','server\index.mjs','dist\release.json')) { Required (Checked $WebInstallRoot $relative) }
    $release = Read-Json (Join-Path $bundle 'web\dist\release.json')
    if ($release.webBuild -ne $manifest.webBuild) { throw 'PWA build does not match the manifest.' }
    Required (Join-Path $bundle 'web\dist\index.html')
    Required (Join-Path $bundle 'web\dist\sw.js')
    $task = Get-ScheduledTask -TaskName $WebTaskName -ErrorAction Stop
    if (!@($task.Actions).Count) { throw 'PWA task has no action.' }
    foreach ($action in @($task.Actions)) {
        $runner = Checked $WebInstallRoot 'deploy\Run-PSQWeb.ps1'
        $server = Checked $WebInstallRoot 'server\index.mjs'
        if (!$action.WorkingDirectory -or [IO.Path]::GetFullPath($action.WorkingDirectory).TrimEnd('\') -ine $WebInstallRoot -or
            ($action.Arguments -notmatch [regex]::Escape($runner) -and $action.Arguments -notmatch [regex]::Escape($server))) { throw 'PWA task does not belong to WebInstallRoot.' }
    }
    $port = 4173
    foreach ($line in [IO.File]::ReadAllLines((Checked $WebInstallRoot '.env'))) { if ($line -match '^\s*PSQ_PORT\s*=\s*["'']?(\d+)["'']?\s*$') { $port = [int]$Matches[1] } }
    if ($port -lt 1 -or $port -gt 65535) { throw 'Invalid PSQ_PORT.' }
    foreach ($file in Get-ChildItem -LiteralPath (Join-Path $bundle 'web') -Recurse -File) { $files += @{Source=$file.FullName;Root=$WebInstallRoot;Relative=$file.FullName.Substring((Join-Path $bundle 'web').Length+1)} }
    $services += @{Name=$WebTaskName;Exe='';Port=$port;WasRunning=($task.State -eq 'Running')}
}
foreach ($file in $files) { $file.Target = Checked $file.Root $file.Relative }
if ($ValidateOnly) { Write-Output "VALIDATION OK: $Component. No files or tasks changed; no APP update or constants update published."; return }
$principal = New-Object Security.Principal.WindowsPrincipal([Security.Principal.WindowsIdentity]::GetCurrent())
if (!$principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) { throw 'Run in administrator PowerShell on the server.' }
$states = @()
foreach ($file in $files) {
    $saved = Checked $file.Root ('backup\'+$stamp+'\'+$file.Relative)
    $existed = Test-Path -LiteralPath $file.Target -PathType Leaf
    if ($existed) { New-Item -ItemType Directory -Path (Split-Path -Parent $saved) -Force | Out-Null; Copy-Item -LiteralPath $file.Target -Destination $saved }
    $states += @{File=$file;Saved=$saved;Existed=$existed;Changed=$false}
}
$touchedServices = @()
try {
    foreach ($service in $services) { $touchedServices += $service; Stop-ManagedTask $service }
    foreach ($state in $states) { $state.Changed = $true; Atomic-Copy $state.File.Source $state.File.Target }
    foreach ($service in $services) { Start-ScheduledTask -TaskName $service.Name }
    if ($withBackend) { Wait-Health $BackendOrigin; if ($PublicOrigin) { Wait-Health $PublicOrigin } }
    if ($withWeb) { Wait-Health "http://127.0.0.1:$port" $manifest.webBuild; if ($WebPublicOrigin) { Wait-Health $WebPublicOrigin $manifest.webBuild } }
    foreach ($service in $services) { if ((Get-ScheduledTask -TaskName $service.Name).State -ne 'Running') { throw "Task exited: $($service.Name)" } }
    Write-Output "DEPLOYED OK: $Component. Backup directory: backup\$stamp under each selected installation."
    Write-Output 'Constants, APP updates, private configuration, sessions, Node service, Caddy and user data were preserved.'
} catch {
    $failure = $_.Exception.Message
    try {
        foreach ($service in $touchedServices) { Stop-ManagedTask $service }
        foreach ($state in $states) {
            if (!$state.Changed) { continue }
            if ($state.Existed) { Atomic-Copy $state.Saved $state.File.Target }
            elseif (Test-Path -LiteralPath $state.File.Target -PathType Leaf) { Remove-Item -LiteralPath $state.File.Target -Force }
        }
        foreach ($service in $touchedServices) { if ($service.WasRunning) { Start-ScheduledTask -TaskName $service.Name } }
    } catch { throw "Upgrade failed: $failure. Recovery failed: $($_.Exception.Message). Backup: $stamp" }
    throw "Upgrade failed; previous files and task states restored: $failure. Backup: $stamp"
}
