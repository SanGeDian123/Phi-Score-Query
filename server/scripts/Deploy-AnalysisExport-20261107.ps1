[CmdletBinding()]
param(
    [string] $InstallRoot = 'C:\Services\PhigrosScore',
    [string] $BackendTaskName = 'PhigrosScore-Backend',
    [string] $CaddyTaskName = 'PhigrosScore-Caddy',
    [string] $BackendOrigin = 'http://127.0.0.1:3939',
    [string] $PublicOrigin = 'https://api.plc-liangpi-cup.xyz',
    [switch] $ValidateOnly
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression,System.IO.Compression.FileSystem
$bundle = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..')).TrimEnd('\')
$install = [IO.Path]::GetFullPath($InstallRoot).TrimEnd('\')
$utf8 = [Text.UTF8Encoding]::new($false)
function Plain-Path([string] $Path) {
    $part = [IO.Path]::GetFullPath($Path)
    while ($part) {
        if ((Test-Path -LiteralPath $part) -and ((Get-Item -LiteralPath $part -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw "Reparse point is not allowed: $part" }
        $parent = Split-Path -Parent $part
        if ($parent -eq $part) { break }
        $part = $parent
    }
}
function Target([string] $Relative) {
    $path = [IO.Path]::GetFullPath((Join-Path $install $Relative))
    if (!$path.StartsWith($install+'\',[StringComparison]::OrdinalIgnoreCase)) { throw 'Target escapes InstallRoot.' }
    Plain-Path $path
    return $path
}
function Required([string] $Path) {
    Plain-Path $Path
    if (!(Test-Path -LiteralPath $Path -PathType Leaf) -or (Get-Item -LiteralPath $Path).Length -eq 0) { throw "Missing file: $Path" }
}
function Distribution-Name([string] $Name) {
    if ($Name -match '(^|/)(\.\.|app-update|app-announcement|node_modules|target|\.git|\.runtime|__pycache__)(/|$)' -or
        $Name -match '(^|/)(\.env(?!\.example$)[^/]*|config\.toml|secrets\.[^/]*|latest\.json|Publish-AppUpdate\.ps1|Publish-AppAnnouncement\.ps1|cookie\.key|song-alias-overrides\.json)$|\.(apk|jks|keystore|log|tmp|bak)$|\.(db|sqlite)(-|$)' -or
        $Name.Contains('\') -or $Name.Contains(':') -or $Name.StartsWith('/')) { throw "Forbidden package file: $Name" }
}
function Status([string] $Uri, [string] $Body = '') {
    try {
        $parameters = @{Uri=$Uri;UseBasicParsing=$true;TimeoutSec=5;Headers=@{'Cache-Control'='no-cache'}}
        if ($Body) { $parameters.Method='Post';$parameters.ContentType='application/json';$parameters.Body=$Body }
        return [int](Invoke-WebRequest @parameters).StatusCode
    } catch {
        if ($_.Exception.Response) { return [int]$_.Exception.Response.StatusCode }
        return 0
    }
}
function Wait-Health([string] $Origin) {
    $deadline = (Get-Date).AddSeconds(45)
    do {
        if ((Status ($Origin.TrimEnd('/')+'/health')) -eq 200) { return }
        Start-Sleep -Milliseconds 500
    } while ((Get-Date) -lt $deadline)
    throw "Health check failed: $Origin"
}
function Probe-ChartTags([string] $Origin) {
    $base = $Origin.TrimEnd('/')+'/api/v2'
    foreach ($route in @('/chart-tags/catalog','/chart-tags/summary')) {
        if ((Status ($base+$route)) -ne 200) { throw "Chart tag route check failed: $Origin$route" }
    }
    if ((Status ($base+'/chart-tags/community/session') '{}') -ne 200) { throw 'Anonymous chart tag session route failed.' }
    foreach ($route in @('/chart-tags/chart?song_id=deploy-probe&difficulty=IN','/analysis/comprehensive','/analysis/comprehensive/image','/admin/chart-tags','/admin/chart-tags/chart?song_id=deploy-probe&difficulty=IN','/chart-tags/community/chart?song_id=deploy-probe&difficulty=IN')) {
        if ((Status ($base+$route)) -ne 401) { throw "Chart tag authentication check failed: $Origin$route" }
    }
}
function Stop-Managed($Service) {
    if ((Get-ScheduledTask -TaskName $Service.Name -ErrorAction Stop).State -eq 'Running') { Stop-ScheduledTask -TaskName $Service.Name -ErrorAction Stop }
    $deadline = (Get-Date).AddSeconds(25)
    do {
        $processes = @(Get-CimInstance Win32_Process | Where-Object { $_.ExecutablePath -and $_.ExecutablePath -ieq $Service.Exe })
        foreach ($process in $processes) {
            try { Stop-Process -Id $process.ProcessId -Force -ErrorAction Stop }
            catch { if (Get-Process -Id $process.ProcessId -ErrorAction SilentlyContinue) { throw } }
        }
        if ($processes.Count -eq 0 -and (Get-ScheduledTask -TaskName $Service.Name).State -ne 'Running') { return }
        Start-Sleep -Milliseconds 250
    } while ((Get-Date) -lt $deadline)
    throw "Task did not stop: $($Service.Name). No unknown process was terminated."
}
Plain-Path $bundle
Plain-Path $install
if ($install.Length -lt 10 -or $install -eq [IO.Path]::GetPathRoot($install).TrimEnd('\') -or $install -eq $bundle -or
    $install.StartsWith($bundle+'\',[StringComparison]::OrdinalIgnoreCase) -or $bundle.StartsWith($install+'\',[StringComparison]::OrdinalIgnoreCase)) { throw 'Extract outside the existing server installation.' }
$manifest = [IO.File]::ReadAllText((Join-Path $bundle 'SERVER_ONLY_MANIFEST.json'),[Text.Encoding]::UTF8) | ConvertFrom-Json
if ($manifest.package -ne 'server-only-upgrade-AnalysisExport-20261107' -or $manifest.kind -ne 'server-only' -or
    $manifest.includesApk -ne $false -or $manifest.modifiesAppUpdate -ne $false -or $manifest.publishesAppUpdate -ne $false -or
    $manifest.includesLegacyConstantsChanges -ne $false -or $manifest.updatesPwa -ne $false) { throw 'Unexpected server-only package.' }
foreach ($file in Get-ChildItem -LiteralPath $bundle -Recurse -File -Force) {
    Plain-Path $file.FullName
    Distribution-Name ($file.FullName.Substring($bundle.Length+1).Replace('\','/'))
}
$sourceRelative = 'source\backend-source-AnalysisExport-20261107.zip'
$backendSource = Join-Path $bundle $sourceRelative
Required $backendSource
$archive = [IO.Compression.ZipFile]::OpenRead($backendSource)
try {
    foreach ($entry in $archive.Entries) { Distribution-Name $entry.FullName }
    foreach ($name in @('Cargo.toml','Cargo.lock','src/features/music_games/mod.rs','src/features/music_games/tests.rs',
        'src/features/stats/storage/music_games.rs','src/features/chart_tags.rs','src/features/stats/storage/connection.rs','src/router.rs','src/features/game_identity.rs','src/features/stats/storage/profile.rs','src/features/image/handler/comprehensive.rs','src/features/image/renderer/phi_plugin/comprehensive.rs')) {
        if (!$archive.GetEntry($name)) { throw "Missing corresponding source: $name" }
    }
    if ($archive.GetEntry('src/features/image/legacy_constants.rs')) { throw 'Unpublished legacy constants code must remain excluded.' }
} finally { $archive.Dispose() }
Required (Join-Path $bundle 'backend\phi-backend.exe')
$stream = [IO.File]::OpenRead((Join-Path $bundle 'backend\phi-backend.exe'))
try { if ($stream.Length -lt 1024 -or $stream.ReadByte() -ne 77 -or $stream.ReadByte() -ne 90) { throw 'Invalid backend executable.' } } finally { $stream.Dispose() }
$backendExe = Target 'current\backend\phi-backend.exe'
$caddyExe = Target 'current\caddy\caddy.exe'
$caddyTarget = Target 'current\caddy\Caddyfile'
foreach ($path in @($backendExe,$caddyExe,$caddyTarget)) { Required $path }
$services = @()
foreach ($spec in @(@($BackendTaskName,$backendExe,'Run-Backend.ps1'),@($CaddyTaskName,$caddyExe,'Run-Caddy.ps1'))) {
    $task = Get-ScheduledTask -TaskName $spec[0] -ErrorAction Stop
    $runner = Target ('current\scripts\'+$spec[2])
    if (!@($task.Actions).Count) { throw "Task has no action: $($spec[0])" }
    foreach ($action in @($task.Actions)) {
        if ($action.Execute -ine $spec[1] -and $action.Arguments -notmatch [regex]::Escape($runner)) { throw "Scheduled task does not belong to InstallRoot: $($spec[0])" }
    }
    if ($task.State -ne 'Running') { throw "Existing server task must be running before upgrade: $($spec[0])" }
    $services += @{Name=$spec[0];Exe=$spec[1]}
}
$candidate = [IO.File]::ReadAllText($caddyTarget,[Text.Encoding]::UTF8)
$sourceNames = [regex]::Matches($candidate,'(?m)^[\t ]*rewrite[\t ]+\*[\t ]+/(?<name>backend-source-[A-Za-z0-9+_.-]+\.zip)[\t ]*\r?$')
if ($sourceNames.Count -ne 1) { throw 'Cannot identify the existing /source archive.' }
Required (Join-Path $bundle 'caddy\ChartTags.caddy')
$block = [IO.File]::ReadAllText((Join-Path $bundle 'caddy\ChartTags.caddy'),[Text.Encoding]::UTF8).TrimEnd()
$upstream = ([Uri]$BackendOrigin).Authority
$block = $block.Replace('127.0.0.1:3939',$upstream)
$normalized = $candidate.Replace("`r`n","`n")
if ($normalized.Contains('@psqChartTagUsers') -or $normalized.Contains('@psqChartTagAdmin')) {
    $newBlock=$block.Replace("`r`n","`n")
    if (!$normalized.Contains($newBlock)) {
        $previousBlock=$newBlock.Replace(' /api/v2/analysis/comprehensive/image','').Replace(' /api/v2/chart-tags/community/session /api/v2/chart-tags/community/chart /api/v2/chart-tags/community/proposals','')
        $oldBlock=$newBlock.Replace(' /api/v2/analysis/comprehensive/image','')
        if (!$normalized.Contains($oldBlock)) { $oldBlock=$previousBlock }
        if (!$normalized.Contains($oldBlock)) { $oldBlock=$previousBlock.Replace(' /api/v2/admin/chart-tags/chart','') }
        if (!$normalized.Contains($oldBlock)) { throw 'Custom chart tag handlers found; no files changed.' }
        $newline=if($candidate.Contains("`r`n")){"`r`n"}else{"`n"}
        $candidate=$normalized.Replace($oldBlock,$newBlock).Replace("`n",$newline)
    }
} else {
    $anchors = [regex]::Matches($candidate,'(?m)^\t@adminConsoleApi\s+path[^\r\n]*')
    if ($anchors.Count -ne 1) { throw 'Cannot identify the admin route anchor; no files changed.' }
    $newline = if ($candidate.Contains("`r`n")) { "`r`n" } else { "`n" }
    $candidate = $candidate.Insert($anchors[0].Index,($block.Replace("`r`n","`n").Replace("`n",$newline)+$newline+$newline))
}
# Use the existing server environment to resolve Caddy placeholders, without printing secrets.
foreach ($line in [IO.File]::ReadAllLines((Target 'secrets.env'))) {
    if ($line -match '^([^#=]+)=(.*)$') { [Environment]::SetEnvironmentVariable($Matches[1],$Matches[2],'Process') }
}
foreach ($pair in @(@('APP_LOG_DIR','logs'),@('APP_UPDATE_DIR','app-update'),@('APP_ANNOUNCEMENT_DIR','app-announcement'),@('APP_AVATAR_DIR','avatar'),@('APP_SOURCE_DIR','source'))) {
    [Environment]::SetEnvironmentVariable($pair[0],((Target $pair[1]) -replace '\\','/'),'Process')
}
$previousEncoding = $OutputEncoding
try {
    $OutputEncoding = $utf8
    $adapted = $candidate | & $caddyExe adapt --config - --adapter caddyfile
    if ($LASTEXITCODE -ne 0) { throw 'Patched Caddy configuration did not parse.' }
    $null = ($adapted -join "`n") | ConvertFrom-Json
} finally { $OutputEncoding = $previousEncoding }
$files = @()
foreach ($file in Get-ChildItem -LiteralPath (Join-Path $bundle 'backend') -Recurse -File) {
    $relative = $file.FullName.Substring((Join-Path $bundle 'backend').Length+1)
    if ($relative -ne 'phi-backend.exe') { throw "Unexpected runtime payload: $relative" }
    $files += @{Source=$file.FullName;Relative=('current\backend\'+$relative);Target=(Target ('current\backend\'+$relative))}
}
$files += @{Source=$backendSource;Relative=('source\'+$sourceNames[0].Groups['name'].Value);Target=(Target ('source\'+$sourceNames[0].Groups['name'].Value))}
if ($ValidateOnly) { Write-Output 'VALIDATION OK: payload, source, task ownership and patched Caddy syntax. No installed files or tasks changed; PWA and APP updates are excluded.'; return }
$principal = New-Object Security.Principal.WindowsPrincipal([Security.Principal.WindowsIdentity]::GetCurrent())
if (!$principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) { throw 'Run in administrator PowerShell on the server.' }
$backup = Target ('backup\chart-tags-'+(Get-Date -Format 'yyyyMMdd-HHmmss')+'-'+[Guid]::NewGuid().ToString('N').Substring(0,8))
$states = @()
foreach ($file in ($files+@(@{Relative='current\caddy\Caddyfile';Target=$caddyTarget}))) {
    $saved = Join-Path $backup $file.Relative
    $existed = Test-Path -LiteralPath $file.Target -PathType Leaf
    if ($existed) { New-Item -ItemType Directory -Path (Split-Path -Parent $saved) -Force | Out-Null; Copy-Item -LiteralPath $file.Target -Destination $saved }
    $states += @{Target=$file.Target;Saved=$saved;Existed=$existed}
}
$changed = $false
try {
    Stop-Managed $services[1]
    Stop-Managed $services[0]
    $changed = $true
    foreach ($file in $files) {
        New-Item -ItemType Directory -Path (Split-Path -Parent $file.Target) -Force | Out-Null
        Copy-Item -LiteralPath $file.Source -Destination $file.Target -Force
    }
    [IO.File]::WriteAllText($caddyTarget,$candidate,$utf8)
    Start-ScheduledTask -TaskName $BackendTaskName
    Wait-Health $BackendOrigin
    Probe-ChartTags $BackendOrigin
    Start-ScheduledTask -TaskName $CaddyTaskName
    Wait-Health $PublicOrigin
    Probe-ChartTags $PublicOrigin
    Write-Output "DEPLOYED OK. Backup: $backup"
    Write-Output 'PWA, admin site, APP update metadata, APKs and announcements were not changed. Existing databases, configuration and runtime CSV/artwork files were preserved; the backend initializes additive chart-tag tables.'
} catch {
    $failure = $_.Exception.Message
    try {
        Stop-Managed $services[1]
        Stop-Managed $services[0]
        if ($changed) {
            foreach ($state in $states) {
                if ($state.Existed) { Copy-Item -LiteralPath $state.Saved -Destination $state.Target -Force }
                elseif (Test-Path -LiteralPath $state.Target -PathType Leaf) { Remove-Item -LiteralPath $state.Target -Force }
            }
        }
        Start-ScheduledTask -TaskName $BackendTaskName
        Wait-Health $BackendOrigin
        Start-ScheduledTask -TaskName $CaddyTaskName
        Wait-Health $PublicOrigin
    } catch { throw "Deployment failed: $failure. Rollback requires attention: $($_.Exception.Message). Backup: $backup" }
    throw "Deployment failed: $failure. Previous server files and tasks restored. Backup: $backup. The additive SQLite table is retained."
}
