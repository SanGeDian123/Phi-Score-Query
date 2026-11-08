[CmdletBinding()]
param(
    [string]$OutputRoot = 'D:\CodexBuild\PSQ-ChartTags-Public-20261107',
    [string]$BackendStage = '',
    [Parameter(Mandatory=$true)][string]$ValidationFile
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression,System.IO.Compression.FileSystem
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
$tool = Join-Path $repo 'psq-chart-tag-web'
if (!$BackendStage) { $BackendStage = Join-Path $OutputRoot 'server-only-upgrade-Pre-0.9.8.1-ChartTagsPublic-20261107-stage' }
$manifest = Get-Content -LiteralPath (Join-Path $BackendStage 'SERVER_ONLY_MANIFEST.json') -Raw | ConvertFrom-Json
if ($manifest.package -ne 'server-only-upgrade-Pre-0.9.8.1-ChartTagsPublic-20261107' -or $manifest.includesApk -ne $false -or $manifest.updatesPwa -ne $false) { throw 'Unexpected backend payload.' }
$name = 'PSQ-ChartTagTool-Public-20261107'
$stage = Join-Path $OutputRoot ($name+'-stage')
$zip = Join-Path $OutputRoot ($name+'.zip')
if ((Test-Path -LiteralPath $stage) -or (Test-Path -LiteralPath $zip)) { throw 'Distribution already exists; use a separate output directory.' }
if (!(Test-Path -LiteralPath $ValidationFile -PathType Leaf)) { throw 'Missing validation report.' }
New-Item -ItemType Directory -Path $stage -Force | Out-Null
foreach ($file in @('package.json','config.example.json','server.mjs','Install-ChartTagTool.ps1','Start-Local.ps1','README.md')) {
    Copy-Item -LiteralPath (Join-Path $tool $file) -Destination (Join-Path $stage $file)
}
foreach ($folder in @('public','deploy','test')) { Copy-Item -LiteralPath (Join-Path $tool $folder) -Destination (Join-Path $stage $folder) -Recurse }
Copy-Item -LiteralPath $BackendStage -Destination (Join-Path $stage 'backend-upgrade') -Recurse
Copy-Item -LiteralPath $ValidationFile -Destination (Join-Path $stage 'VALIDATION.md')
Copy-Item -LiteralPath (Join-Path $repo 'LICENSE') -Destination $stage
$archive = [IO.Compression.ZipFile]::Open($zip,[IO.Compression.ZipArchiveMode]::Create)
try {
    foreach ($file in Get-ChildItem -LiteralPath $stage -Recurse -File -Force) {
        $relative = $file.FullName.Substring($stage.Length+1).Replace('\','/')
        if ($relative -match '(^|/)(\.git|node_modules|app-update|app-announcement|target|logs|backups)(/|$)|(^|/)(config\.json|secrets\.[^/]+|\.env[^/]*)$|\.(apk|db|sqlite|jks|keystore|log|tmp|bak)$') { throw "Forbidden distribution file: $relative" }
        [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive,$file.FullName,$relative,[IO.Compression.CompressionLevel]::Optimal) | Out-Null
    }
} finally { $archive.Dispose() }
Write-Output $zip
