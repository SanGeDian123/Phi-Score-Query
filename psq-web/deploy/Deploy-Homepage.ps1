[CmdletBinding()]
param(
    [string]$InstallRoot = 'C:\Services\PSQWeb',
    [switch]$ValidateOnly,
    [switch]$Rollback
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath $InstallRoot).Path.TrimEnd('\')
$dist = Join-Path $root 'dist'
$server = Join-Path $root 'server\index.mjs'
$meta = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'homepage.json') -Raw | ConvertFrom-Json
$id = $meta.id
if ($id -notmatch '^psq-home-\d{17}$') { throw 'Invalid homepage build identifier.' }
$payload = Join-Path $PSScriptRoot $id
$target = Join-Path $dist "assets\$id"
$backup = Join-Path $root ".backups\$id"
$original = Join-Path $backup 'index.original.mjs'
$candidate = Join-Path $backup 'index.site.mjs'
$utf8 = New-Object System.Text.UTF8Encoding($false)
$node = Join-Path $env:ProgramFiles 'nodejs\node.exe'
if (!(Test-Path -LiteralPath $node)) { $node = (Get-Command node.exe).Source }
$port = 4173
foreach ($line in [IO.File]::ReadAllLines((Join-Path $root '.env'))) {
    if ($line -match '^\s*PSQ_PORT\s*=\s*["'']?(\d+)') { $port = [int]$Matches[1] }
}
$base = "http://127.0.0.1:$port"
$release = Get-Content -LiteralPath (Join-Path $dist 'release.json') -Raw | ConvertFrom-Json
$access = Get-Content -LiteralPath (Join-Path $root 'access.config.json') -Raw | ConvertFrom-Json
if ($release.productVersion -ne $meta.productVersion -or $access.websitePreviewPath -ne '/preview/') {
    throw 'Unsupported version or preview route. No changes were made.'
}
function Get-Digest([string]$Path) { (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash }
function Assert-WebsiteFiles([string]$Directory) {
    foreach ($item in $meta.hashes.PSObject.Properties) {
        if ($item.Name -notmatch '^(index\.html|main-[\w-]+\.(js|css)|psq-landing-[\w-]+\.woff2|psq-qq-group-[\w-]+\.jpg)$') { throw 'Unexpected asset name.' }
        if ((Get-Digest (Join-Path $Directory $item.Name)) -ne $item.Value) { throw "Invalid asset: $($item.Name)" }
    }
}
function Get-AppState {
    $files = @('index.html','release.json','sw.js','manifest.webmanifest','startup.js','startup.css')
    $files += @(Get-ChildItem -LiteralPath (Join-Path $dist 'assets') -File | ForEach-Object { 'assets\' + $_.Name })
    foreach ($name in ($files | Sort-Object)) { $name + ':' + (Get-Digest (Join-Path $dist $name)) }
}
function Get-ResponseDigest([string]$Path) {
    $client = New-Object Net.WebClient
    $sha = [Security.Cryptography.SHA256]::Create()
    try { return [BitConverter]::ToString($sha.ComputeHash($client.DownloadData($base+$Path))).Replace('-','') }
    finally { $sha.Dispose(); $client.Dispose() }
}
function Wait-Healthy {
    $end = (Get-Date).AddSeconds(30)
    do {
        try {
            $health = Invoke-RestMethod -Uri "$base/api/health" -TimeoutSec 3
            if ($health.ok -and $health.webBuild -eq $release.webBuild -and $health.productVersion -eq $release.productVersion) { return }
        } catch {}
        Start-Sleep -Milliseconds 500
    } while ((Get-Date) -lt $end)
    throw 'Health check failed or webBuild changed.'
}
function Stop-SiteTask {
    Stop-ScheduledTask -TaskPath '\' -TaskName 'PSQ-Web'
    $end = (Get-Date).AddSeconds(20)
    while ((Get-ScheduledTask -TaskPath '\' -TaskName 'PSQ-Web').State -eq 'Running' -or
           @(Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue).Count) {
        if ((Get-Date) -ge $end) { throw 'The original task did not stop. No other process was terminated.' }
        Start-Sleep -Milliseconds 250
    }
}
function Start-SiteTask {
    Start-ScheduledTask -TaskPath '\' -TaskName 'PSQ-Web'
    Wait-Healthy
}
$task = Get-ScheduledTask -TaskPath '\' -TaskName 'PSQ-Web'
if ($task.State -ne 'Running' -or @($task.Actions).Count -ne 1) { throw 'Expected one running PSQ-Web task.' }
$action = @($task.Actions)[0]
$runner = Join-Path $root 'deploy\Run-PSQWeb.ps1'
if (!$action.WorkingDirectory -or [IO.Path]::GetFullPath($action.WorkingDirectory).TrimEnd('\') -ne $root -or
    $action.Arguments -notmatch ('(?:^|["\s])(?:' + [regex]::Escape($runner) + '|' + [regex]::Escape($server) + ')(?=$|["\s])')) {
    throw 'The scheduled task does not match this installation.'
}
Wait-Healthy
$before = @(Get-AppState)
$appHash = Get-ResponseDigest '/app/'
if ($appHash -ne (Get-Digest (Join-Path $dist 'index.html'))) { throw 'Different live app shell or closed route.' }
$oldHome = Get-ResponseDigest '/'
$source = [IO.File]::ReadAllText($server)
$marker = "    let file = resolve(dist, '.' + decodeURIComponent(url.pathname));"
$hook = "    if (launch.websiteOpen && ['/', '/preview', '/preview/'].includes(url.pathname)) file = join(dist, 'assets', '$id', 'index.html');"
# Recognise only the route installed by an earlier homepage-only package.
function Get-HomepageEntry([string]$Router) {
    $ids = [regex]::Matches($Router, 'psq-home-\d{17}')
    if ($ids.Count -eq 0) { return (Join-Path $dist 'index.html') }
    $previousId = $ids[0].Value
    if ($ids.Count -ne 1 -or !$Router.Contains($hook.Replace($id, $previousId))) {
        throw 'Unrecognised homepage router. No changes made.'
    }
    return (Join-Path $dist "assets\$previousId\index.html")
}
if ($Rollback) {
    if ((Get-Digest $server) -ne (Get-Digest $candidate) -or !$source.Contains($hook)) { throw 'Current router is not this deployment.' }
    $next = $original
    $expected = Get-Digest (Get-HomepageEntry ([IO.File]::ReadAllText($original)))
} else {
    Assert-WebsiteFiles $payload
    $expected = $meta.hashes.'index.html'
    if ($source.Contains($hook) -and $oldHome -eq $expected) { Write-Output 'Already installed.'; return }
    if ($oldHome -ne (Get-Digest (Get-HomepageEntry $source)) -or $source.IndexOf($marker) -lt 0 -or $source.IndexOf($marker) -ne $source.LastIndexOf($marker) -or
        !$source.Contains('const launch = launchStatus(access)') -or !$source.Contains('const privatePage =')) {
        throw 'The production router differs from the supported shared shell. No changes were made.'
    }
    $priorId = [regex]::Match($source, 'psq-home-\d{17}').Value
    if ($priorId) { $updated = $source.Replace($hook.Replace($id, $priorId), $hook) }
    else { $updated = $source.Replace($marker, $marker + [Environment]::NewLine + $hook) }
    $next = $candidate
}
Write-Output "PSQ-Web $($release.webBuild) | homepage $id | root $root"
if ($ValidateOnly) { Write-Output 'Preflight passed. No changes made.'; return }
if (!$Rollback) {
    if (!(Test-Path -LiteralPath $backup)) {
        New-Item -ItemType Directory -Path $backup | Out-Null
        Copy-Item -LiteralPath $server -Destination $original
        [IO.File]::WriteAllText($candidate,$updated,$utf8)
    }
    if ((Get-Digest $server) -ne (Get-Digest $original) -or
        [IO.File]::ReadAllText($candidate) -cne $updated) { throw 'Backup conflict.' }
    if (!(Test-Path -LiteralPath $target)) {
        New-Item -ItemType Directory -Path $target | Out-Null
        foreach ($name in $meta.hashes.PSObject.Properties.Name) {
            Copy-Item -LiteralPath (Join-Path $payload $name) -Destination (Join-Path $target $name)
        }
    }
    Assert-WebsiteFiles $target
}
& $node --check $next
if ($LASTEXITCODE -ne 0) { throw 'Route syntax verification failed.' }
$staged = Join-Path $backup ('stage-' + [guid]::NewGuid().ToString('N') + '.mjs')
$previous = Join-Path $backup ('before-' + [guid]::NewGuid().ToString('N') + '.mjs')
Copy-Item -LiteralPath $next -Destination $staged
$switched = $false
try {
    Stop-SiteTask
    if ([IO.File]::ReadAllText($server) -cne $source) { throw 'The server changed during preflight.' }
    [IO.File]::Replace($staged, $server, $previous)
    $switched = $true
    Start-SiteTask
    foreach ($path in @('/', '/preview/', '/preview')) {
        if ((Get-ResponseDigest $path) -ne $expected) { throw "Wrong homepage: $path" }
    }
    if (!$Rollback) {
        foreach ($item in $meta.hashes.PSObject.Properties) {
            if ((Get-ResponseDigest "/assets/$id/$($item.Name)") -ne $item.Value) { throw "Unreachable asset: $($item.Name)" }
        }
    }
    if ((Get-ResponseDigest '/app/') -ne $appHash -or (Compare-Object $before @(Get-AppState))) { throw 'App integrity check failed.' }
    if ($Rollback) { Write-Output 'Original website restored.' }
    else { Write-Output 'New website active. App shell, webBuild, assets and worker are unchanged.' }
    Write-Output "Backup: $backup"
} catch {
    $failure = $_
    if ($switched) {
        Stop-SiteTask
        [IO.File]::Replace($previous, $server, $staged)
    }
    if ((Get-ScheduledTask -TaskPath '\' -TaskName 'PSQ-Web').State -ne 'Running') { Start-SiteTask }
    if ((Get-ResponseDigest '/') -ne $oldHome) { throw "Recovery needs attention. Backup: $backup" }
    throw $failure
}
