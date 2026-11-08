[CmdletBinding()]
param(
    [string] $OutputRoot = 'D:\CodexBuild\PSQ-ChartTags-Public-20261107',
    [string] $BaselineSourceArchive = 'D:\PhigrosAppBuild\server-only-upgrade-Pre-0.9.8.1-MusicGames-v115-20261031-stage\source\backend-source-Pre-0.9.8.1-MusicGames-v115.zip',
    [string] $CargoTargetDir = 'D:\PhiBackendTarget-Pre0979',
    [switch] $SkipBuild
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression,System.IO.Compression.FileSystem
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
$source = Join-Path $OutputRoot 'backend-source'
$name = 'server-only-upgrade-Pre-0.9.8.1-ChartTagsPublic-20261107'
$stage = Join-Path $OutputRoot ($name+'-stage')
$zip = Join-Path $OutputRoot ($name+'.zip')
foreach ($path in @($stage,$zip)) { if (Test-Path -LiteralPath $path) { throw "Output already exists: $path" } }
if (!(Test-Path -LiteralPath $source)) { Expand-Archive -LiteralPath $BaselineSourceArchive -DestinationPath $source }
foreach ($file in @('src\features\chart_tags.rs','src\features\mod.rs','src\router.rs','src\features\stats\storage.rs','src\features\stats\storage\connection.rs')) {
    $inputFile = Join-Path (Join-Path $repo 'backend-source') $file
    $target = Join-Path $source $file
    if ($SkipBuild) {
        if ([IO.File]::ReadAllText($inputFile) -cne [IO.File]::ReadAllText($target)) { throw "Prepared source differs: $file" }
    } else { Copy-Item -LiteralPath $inputFile -Destination $target -Force }
}
if (Test-Path -LiteralPath (Join-Path $source 'src\features\image\legacy_constants.rs')) { throw 'Unpublished legacy constants code must remain excluded.' }
$legacy = Import-Csv -LiteralPath (Join-Path $source 'resources\difficulty_20250214.csv') -Encoding UTF8
if (@($legacy | Where-Object { $_.id -ceq 'Verruckt.Raimukun' -and $_.IN -eq '16.1' }).Count -ne 1) { throw 'Released legacy constants baseline was changed.' }
Copy-Item -LiteralPath (Join-Path $repo 'docs\CHART-TAGS-ANALYSIS.md') -Destination (Join-Path $source 'CHART-TAGS-ANALYSIS.md') -Force
$utf8 = [Text.UTF8Encoding]::new($false)
$bom = [Text.UTF8Encoding]::new($true)
$notes = Join-Path $source 'MODIFICATIONS.md'
if ([IO.File]::ReadAllText($notes) -notmatch '2026-11-04 Chart tags') {
    [IO.File]::AppendAllText($notes,"`n`n## 2026-11-04 Chart tags and comprehensive analysis`nAuthenticated chart votes, moderated taxonomy, 3-8 dimensions, additive SQLite schema and P3+B27 analysis. Based on MusicGames-v115; PWA, APP updates and unpublished legacy constants are excluded.`n",$utf8)
}
if ([IO.File]::ReadAllText($notes) -notmatch '2026-11-05 Chart tag manager') {
    [IO.File]::AppendAllText($notes,"`n`n## 2026-11-05 Chart tag manager`nAuthenticated admin chart reads and idempotent votes for the standalone chart tag tool. Admin votes reuse the existing storage and do not replace community votes.`n",$utf8)
}
if ([IO.File]::ReadAllText($notes) -notmatch '2026-11-07 Public chart tags') {
    [IO.File]::AppendAllText($notes,"`n`n## 2026-11-07 Public chart tags`nScoped signed visitor sessions, independent anonymous ballots and moderated visitor proposals for the public tag web tool. Account and admin authentication remain unchanged.`n",$utf8)
}
if (!$SkipBuild) {
    $env:CARGO_TARGET_DIR = $CargoTargetDir
    Push-Location $source
    try {
        & cargo test --release --lib --locked --offline chart_tags --quiet
        if ($LASTEXITCODE -ne 0) { throw 'Chart tags tests failed.' }
        & cargo build --release --locked --offline --bin phi-backend --quiet
        if ($LASTEXITCODE -ne 0) { throw 'Backend release build failed.' }
    } finally { Pop-Location }
}
$binary = Join-Path $CargoTargetDir 'release\phi-backend.exe'
if (!(Test-Path -LiteralPath $binary -PathType Leaf)) { throw 'Missing release binary.' }
foreach ($directory in @('backend','source','scripts','caddy','docs')) { New-Item -ItemType Directory -Path (Join-Path $stage $directory) -Force | Out-Null }
Copy-Item -LiteralPath $binary -Destination (Join-Path $stage 'backend\phi-backend.exe')
$deploy = 'Deploy-ChartTagsPublic-20261107.ps1'
[IO.File]::WriteAllText((Join-Path $stage ('scripts\'+$deploy)),[IO.File]::ReadAllText((Join-Path $PSScriptRoot $deploy)),$bom)
Copy-Item -LiteralPath (Join-Path $repo 'server\caddy\ChartTags.caddy') -Destination (Join-Path $stage 'caddy\ChartTags.caddy')
Copy-Item -LiteralPath (Join-Path $repo 'server\SERVER-ChartTagsPublic-20261107.md') -Destination (Join-Path $stage 'README.md')
Copy-Item -LiteralPath (Join-Path $repo 'docs\CHART-TAGS-ANALYSIS.md') -Destination (Join-Path $stage 'docs\CHART-TAGS-ANALYSIS.md')
foreach ($file in @('THIRD_PARTY_NOTICES.md','SOURCE_OFFER.md')) { Copy-Item -LiteralPath (Join-Path $repo $file) -Destination $stage }
Copy-Item -LiteralPath (Join-Path $source 'LICENSE') -Destination $stage
function Distribution-Name([string] $Relative) {
    if ($Relative -match '(^|/)(\.\.|app-update|app-announcement|node_modules|target|\.git|\.runtime|__pycache__)(/|$)' -or
        $Relative -match '(^|/)(\.env(?!\.example$)[^/]*|config\.toml|secrets\.[^/]*|latest\.json|Publish-AppUpdate\.ps1|Publish-AppAnnouncement\.ps1|cookie\.key|song-alias-overrides\.json)$|\.(apk|jks|keystore|log|tmp|bak)$|\.(db|sqlite)(-|$)') { throw "Forbidden distribution file: $Relative" }
}
$sourceRelative = 'source\backend-source-Pre-0.9.8.1-ChartTagsPublic.zip'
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
    foreach ($file in @('server\scripts\Build-ChartTagsPublicPackage-20261107.ps1','server\scripts\Deploy-ChartTagsPublic-20261107.ps1','server\caddy\ChartTags.caddy','server\SERVER-ChartTagsPublic-20261107.md')) {
        [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive,(Join-Path $repo $file),$file.Replace('\','/'),[IO.Compression.CompressionLevel]::Fastest) | Out-Null
    }
} finally { $archive.Dispose() }
$manifest = [ordered]@{
    package=$name;kind='server-only';appVersion='Pre-0.9.8.1';compatibleVersionCode=117;createdAt='2026-11-07'
    baseline='MusicGames-v115-20261031 plus only chart tag module and four registration/storage changes'
    includesApk=$false;modifiesAppUpdate=$false;publishesAppUpdate=$false;updatesPwa=$false;updatesAdminSite=$false;includesLegacyConstantsChanges=$false
    backendSource=$sourceRelative.Replace('\','/');databaseMigration='CREATE TABLE/INDEX IF NOT EXISTS; preserve existing SQLite files'
    updates=@('Public visitor sessions, chart votes and moderated proposals','Chart tag vocabulary, authenticated votes and proposals','Admin taxonomy, review and merge APIs','Authenticated per-chart manager votes','P3+B27 comprehensive analysis','Caddy user/admin chart-tag routes')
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
