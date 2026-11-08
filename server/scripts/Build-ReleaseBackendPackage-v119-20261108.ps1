[CmdletBinding()]
param(
    [string] $OutputRoot = 'D:\CodexBuild\PSQ-Release-v119-20261108\backend-package',
    [string] $PreparedSource = '',
    [string] $CargoTargetDir = 'D:\PhiBackendTarget-Pre0979',
    [switch] $SkipBuild
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression,System.IO.Compression.FileSystem
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
if (!$PreparedSource) { $PreparedSource = Join-Path $repo 'backend-source' }
$source = [IO.Path]::GetFullPath($PreparedSource).TrimEnd('\')
$name = 'server-only-upgrade-ReleaseBackend-v119-20261108'
$stage = Join-Path $OutputRoot ($name+'-stage')
$zip = Join-Path $OutputRoot ($name+'.zip')
foreach ($path in @($stage,$zip)) { if (Test-Path -LiteralPath $path) { throw "Output already exists: $path" } }
if (!(Test-Path -LiteralPath (Join-Path $source 'Cargo.toml'))) { throw 'Provide the complete prepared corresponding source.' }
if (Test-Path -LiteralPath (Join-Path $source 'src\features\image\legacy_constants.rs')) { throw 'Unpublished legacy constants must remain excluded.' }
$legacy = Import-Csv -LiteralPath (Join-Path $source 'resources\difficulty_20250214.csv') -Encoding UTF8
if (@($legacy | Where-Object { $_.id -ceq 'Verruckt.Raimukun' -and $_.IN -eq '16.1' }).Count -ne 1) { throw 'Released legacy constants baseline was changed.' }
Copy-Item -LiteralPath (Join-Path $repo 'docs\CHART-TAGS-ANALYSIS.md') -Destination (Join-Path $source 'CHART-TAGS-ANALYSIS.md') -Force
$utf8 = [Text.UTF8Encoding]::new($false)
$bom = [Text.UTF8Encoding]::new($true)
if (!$SkipBuild) {
    $env:CARGO_TARGET_DIR = $CargoTargetDir
    Push-Location $source
    try {
        & cargo build --release --locked --offline --bin phi-backend --quiet
        if ($LASTEXITCODE -ne 0) { throw 'Backend release build failed.' }
    } finally { Pop-Location }
}
$binary = Join-Path $CargoTargetDir 'release\phi-backend.exe'
if (!(Test-Path -LiteralPath $binary -PathType Leaf)) { throw 'Missing release binary.' }
foreach ($directory in @('backend','source','scripts','caddy','docs')) { New-Item -ItemType Directory -Path (Join-Path $stage $directory) -Force | Out-Null }
Copy-Item -LiteralPath $binary -Destination (Join-Path $stage 'backend\phi-backend.exe')
$templateTarget = Join-Path $stage 'backend\resources\templates\image\bn\minimal.svg.jinja'
New-Item -ItemType Directory -Path (Split-Path -Parent $templateTarget) -Force | Out-Null
Copy-Item -LiteralPath (Join-Path $source 'resources\templates\image\bn\minimal.svg.jinja') -Destination $templateTarget
$deploy = 'Deploy-ReleaseBackend-v119-20261108.ps1'
[IO.File]::WriteAllText((Join-Path $stage ('scripts\'+$deploy)),[IO.File]::ReadAllText((Join-Path $PSScriptRoot $deploy)),$bom)
Copy-Item -LiteralPath (Join-Path $repo 'server\caddy\ChartTags.caddy') -Destination (Join-Path $stage 'caddy\ChartTags.caddy')
Copy-Item -LiteralPath (Join-Path $repo 'server\SERVER-ReleaseBackend-v119-20261108.md') -Destination (Join-Path $stage 'README.md')
Copy-Item -LiteralPath (Join-Path $repo 'docs\CHART-TAGS-ANALYSIS.md') -Destination (Join-Path $stage 'docs\CHART-TAGS-ANALYSIS.md')
foreach ($file in @('THIRD_PARTY_NOTICES.md','SOURCE_OFFER.md')) { Copy-Item -LiteralPath (Join-Path $repo $file) -Destination $stage }
Copy-Item -LiteralPath (Join-Path $source 'LICENSE') -Destination $stage
function Distribution-Name([string] $Relative) {
    if ($Relative -match '(^|/)(\.\.|app-update|app-announcement|node_modules|target|\.git|\.runtime|__pycache__)(/|$)' -or
        $Relative -match '(^|/)(\.env(?!\.example$)[^/]*|config\.toml|secrets\.[^/]*|latest\.json|Publish-AppUpdate\.ps1|Publish-AppAnnouncement\.ps1|cookie\.key|song-alias-overrides\.json)$|\.(apk|jks|keystore|log|tmp|bak)$|\.(db|sqlite)(-|$)') { throw "Forbidden distribution file: $Relative" }
}
$sourceRelative = 'source\backend-source-ReleaseBackend-v119-20261108.zip'
$sourceFiles = @()
foreach ($tree in @('src','crates','info','resources\fonts','resources\templates','tests','examples')) { $sourceFiles += @(Get-ChildItem -LiteralPath (Join-Path $source $tree) -Recurse -File -Force) }
foreach ($file in @('Cargo.toml','Cargo.lock','config.example.toml','LICENSE','MODIFICATIONS.md','CHART-TAGS-ANALYSIS.md','resources\difficulty_20250214.csv')) { $sourceFiles += Get-Item -LiteralPath (Join-Path $source $file) }
$archive = [IO.Compression.ZipFile]::Open((Join-Path $stage $sourceRelative),[IO.Compression.ZipArchiveMode]::Create)
try {
    foreach ($file in $sourceFiles | Sort-Object FullName -Unique) {
        $relative = $file.FullName.Substring($source.Length+1).Replace('\','/')
        Distribution-Name $relative
        [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive,$file.FullName,$relative,[IO.Compression.CompressionLevel]::Fastest) | Out-Null
    }
    foreach ($file in @('server\scripts\Build-ReleaseBackendPackage-v119-20261108.ps1','server\scripts\Deploy-ReleaseBackend-v119-20261108.ps1','server\caddy\ChartTags.caddy','server\SERVER-ReleaseBackend-v119-20261108.md')) {
        [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive,(Join-Path $repo $file),$file.Replace('\','/'),[IO.Compression.CompressionLevel]::Fastest) | Out-Null
    }
} finally { $archive.Dispose() }
$manifest = [ordered]@{
    package=$name;kind='server-only';appVersion='Pre-0.9.8.1';compatibleVersionCode=119;createdAt='2026-11-08'
    baseline='Delivered ImageSpeed-20261107 plus V119 full-save fine-tag analysis; released legacy constants preserved'
    includesTemplateChanges=$true;includesApk=$false;modifiesAppUpdate=$false;publishesAppUpdate=$false;updatesPwa=$false;updatesAdminSite=$false;includesLegacyConstantsChanges=$false
    backendSource=$sourceRelative.Replace('\','/');databaseMigration='CREATE TABLE/INDEX IF NOT EXISTS; preserve existing SQLite files'
    updates=@('Full-save top-five fine-tag samples','Smoothed vote confidence and difficulty-matched relative ranking','Preliminary results retained; explicit single/tied/missing states','Identical screen/native/server report semantics','Includes relaxed name and alias matching for music games')
    deployed=$false
}
[IO.File]::WriteAllText((Join-Path $stage 'SERVER_ONLY_MANIFEST.json'),($manifest | ConvertTo-Json -Depth 5),$utf8)
foreach ($file in Get-ChildItem -LiteralPath $stage -Recurse -File -Force) { Distribution-Name ($file.FullName.Substring($stage.Length+1).Replace('\','/')) }
$package = [IO.Compression.ZipFile]::Open($zip,[IO.Compression.ZipArchiveMode]::Create)
try {
    foreach ($file in Get-ChildItem -LiteralPath $stage -Recurse -File -Force) {
        $relative = $file.FullName.Substring($stage.Length+1).Replace('\','/')
        [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($package,$file.FullName,$relative,[IO.Compression.CompressionLevel]::Optimal) | Out-Null
    }
} finally { $package.Dispose() }
Write-Output $zip
