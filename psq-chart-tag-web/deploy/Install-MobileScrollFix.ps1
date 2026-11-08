[CmdletBinding()]
param(
    [string]$InstallRoot = 'C:\Services\PSQChartTagWeb',
    [switch]$ValidateOnly
)
$ErrorActionPreference = 'Stop'
$packageRoot = Split-Path $PSScriptRoot -Parent
$InstallRoot = [IO.Path]::GetFullPath($InstallRoot).TrimEnd('\')
function Assert-PlainPath([string]$Path) {
    $part = [IO.Path]::GetFullPath($Path)
    while ($part) {
        if ((Test-Path -LiteralPath $part) -and ((Get-Item -LiteralPath $part -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw "Reparse point is not allowed: $part" }
        $parent = Split-Path -Parent $part; if ($parent -eq $part) { break }; $part = $parent
    }
}
Assert-PlainPath $packageRoot
Assert-PlainPath $InstallRoot
if ($InstallRoot.Length -lt 10 -or $InstallRoot -eq [IO.Path]::GetPathRoot($InstallRoot).TrimEnd('\') -or $packageRoot -eq $InstallRoot -or $packageRoot.StartsWith($InstallRoot+'\',[StringComparison]::OrdinalIgnoreCase)) { throw 'Extract the patch outside the installation directory.' }
$changes = @()
foreach ($relative in @('public\core.mjs','public\app.js','public\style.css')) {
    $target = Join-Path $InstallRoot ('app\'+$relative)
    $source = Join-Path $packageRoot $relative
    $baseline = Join-Path $packageRoot ('baseline\'+$relative)
    foreach ($file in @($target,$source,$baseline)) { Assert-PlainPath $file; if (!(Test-Path -LiteralPath $file -PathType Leaf)) { throw "Missing file: $file" } }
    $current = [IO.File]::ReadAllText($target)
    $updated = [IO.File]::ReadAllText($source)
    if ($current -ceq $updated) { continue }
    if ($current -cne [IO.File]::ReadAllText($baseline)) { throw 'Installed page differs from the released public version. No files changed.' }
    $changes += @{Target=$target;Source=$source;Relative=$relative}
}
if ($ValidateOnly) { Write-Output 'VALIDATION OK: known public page version; no files changed.'; return }
if (!$changes.Count) { Write-Output 'Already updated. No files changed.'; return }
$backup = Join-Path $InstallRoot ('backups\mobile-scroll-fix-'+(Get-Date -Format 'yyyyMMdd-HHmmss-fff'))
Assert-PlainPath $backup
foreach ($change in $changes) {
    $saved = Join-Path $backup $change.Relative
    New-Item -ItemType Directory -Path (Split-Path $saved -Parent) -Force | Out-Null
    Copy-Item -LiteralPath $change.Target -Destination $saved
    $change.Saved = $saved
}
function Set-PageFile([string]$Source,[string]$Target) {
    $temporary = $Target+'.mobile-scroll-fix-'+[guid]::NewGuid().ToString('N')
    try { Copy-Item -LiteralPath $Source -Destination $temporary; [IO.File]::Replace($temporary,$Target,[System.Management.Automation.Language.NullString]::Value) }
    finally { if (Test-Path -LiteralPath $temporary) { Remove-Item -LiteralPath $temporary -Force } }
}
$changed = @()
try {
    foreach ($change in $changes) { Set-PageFile $change.Source $change.Target; $changed += $change }
    Write-Output "UPDATED OK. Backup: $backup"
    Write-Output 'Reload the browser page. Backend, configuration, database and service tasks were unchanged.'
} catch {
    $failure = $_.Exception.Message
    try { for ($i=$changed.Count-1;$i -ge 0;$i--) { Set-PageFile $changed[$i].Saved $changed[$i].Target } }
    catch { throw "Update failed: $failure. Recovery needs attention. Backup: $backup" }
    throw "Update failed: $failure. Previous page files restored."
}
