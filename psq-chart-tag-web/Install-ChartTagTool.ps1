[CmdletBinding()]
param(
    [string]$BackendInstallRoot = 'C:\Services\PhigrosScore',
    [string]$ToolInstallRoot = 'C:\Services\PSQChartTagWeb',
    [string]$NodePath = '',
    [switch]$ValidateOnly
)
$ErrorActionPreference = 'Stop'
$backend = Join-Path $PSScriptRoot 'backend-upgrade\scripts\Deploy-ChartTagsPublic-20261107.ps1'
$tool = Join-Path $PSScriptRoot 'deploy\Install-PSQChartTags.ps1'
if (!(Test-Path -LiteralPath $backend -PathType Leaf)) { throw 'Use the complete distribution including backend-upgrade.' }
$backendArgs = @{ InstallRoot=$BackendInstallRoot }
$toolArgs = @{ InstallRoot=$ToolInstallRoot; PSQInstallRoot=$BackendInstallRoot }
if ($NodePath) { $toolArgs.NodePath=$NodePath }
& $backend @backendArgs -ValidateOnly
& $tool @toolArgs -ValidateOnly
if ($ValidateOnly) { Write-Output 'ALL VALIDATION OK. No server files or tasks changed.'; return }
& $backend @backendArgs
& $tool @toolArgs
Write-Output 'Backend and independent chart-tag web tool installed. Existing PWA and APP update files were preserved.'
