[CmdletBinding()]
param(
    [string] $BackendSource = 'D:\PhigrosAppBuild\minigames-server-Pre-0.9.8.1-v115-20261031\backend-source',
    [string] $BaselineSourceArchive = 'D:\PhigrosAppBuild\server-only-upgrade-Pre-0.9.8.0-WatermarkURL-20261028-stage\source\backend-source-Pre-0.9.8.0-WatermarkURL.zip',
    [string] $CargoTargetDir = 'D:\PhiBackendTarget-Pre0979',
    [string] $OutputRoot = 'D:\PhigrosAppBuild',
    [switch] $SkipBuild
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression,System.IO.Compression.FileSystem
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
$name = 'server-only-upgrade-Pre-0.9.8.1-MusicGames-v115-20261031'
$stage = Join-Path $OutputRoot ($name+'-stage')
$zip = Join-Path $OutputRoot ($name+'.zip')
foreach ($path in @($stage,$zip)) { if (Test-Path -LiteralPath $path) { throw "Output already exists: $path" } }
$overlay = @('src\features\mod.rs','src\router.rs','src\features\stats\storage.rs','src\features\stats\storage\connection.rs',
    'src\features\stats\storage\music_games.rs','src\features\music_games\mod.rs','src\features\music_games\tests.rs','src\features\rks_guess\mod.rs','src\features\game_identity.rs','src\features\stats\storage\profile.rs')
if (!(Test-Path -LiteralPath $BackendSource)) {
    Expand-Archive -LiteralPath $BaselineSourceArchive -DestinationPath $BackendSource
    foreach ($file in $overlay) {
        $target = Join-Path $BackendSource $file
        New-Item -ItemType Directory -Path (Split-Path -Parent $target) -Force | Out-Null
        Copy-Item -LiteralPath (Join-Path (Join-Path $repo 'backend-source') $file) -Destination $target
    }
    [IO.File]::AppendAllText((Join-Path $BackendSource 'MODIFICATIONS.md'),"`n`n## Pre-0.9.8.1 music games`nServer-authoritative solo, automatic two-player and custom-room letter/artwork games; durable private leaderboards. Based on the 2026-10-28 watermark server source. All three public matching queues wait at most 300 seconds. Unpublished legacy constants changes remain excluded.`n",[Text.UTF8Encoding]::new($false))
}
$configPath = Join-Path $BackendSource 'src\config.rs'
$configText = [IO.File]::ReadAllText($configPath)
if ($configText -notmatch 'fn try_global\(') {
    $anchor = [regex]::Match($configText, '(?s)    pub fn global\(\) -> &''static AppConfig \{.*?\r?\n    \}')
    if (!$anchor.Success) { throw 'Cannot add the optional config accessor to the released baseline.' }
    $configText = $configText.Insert($anchor.Index+$anchor.Length,"`n`n    pub(crate) fn try_global() -> Option<&'static AppConfig> { CONFIG.get() }")
    [IO.File]::WriteAllText($configPath,$configText,[Text.UTF8Encoding]::new($false))
}
foreach ($file in $overlay) {
    if ([IO.File]::ReadAllText((Join-Path $BackendSource $file)) -cne [IO.File]::ReadAllText((Join-Path (Join-Path $repo 'backend-source') $file))) { throw "Build input does not match the current music games source: $file" }
}
if (Test-Path -LiteralPath (Join-Path $BackendSource 'src\features\image\legacy_constants.rs')) { throw 'Unpublished legacy constants code must remain excluded.' }
$legacy = Import-Csv -LiteralPath (Join-Path $BackendSource 'resources\difficulty_20250214.csv') -Encoding UTF8
foreach ($item in @(@('玩具狂奏曲終焉.きくお','AT','16.5'),@('ハテ.rNFrums','IN','16.3'),@('DiamondDust.MasahiroGodspeedAoki','AT','16.3'),@('夢の降る日に.seatrus','IN','16.2'),@('雪降り雪が降っている.AiSSw夜輪ft結月ゆかり','AT','14.0'),@('Verruckt.Raimukun','IN','16.1'))) {
    $row = @($legacy | Where-Object { $_.id -ceq $item[0] })
    if ($row.Count -ne 1 -or $row[0].($item[1]) -ne $item[2]) { throw 'Unpublished legacy constant detected.' }
}
if (!$SkipBuild) {
    $env:CARGO_TARGET_DIR = $CargoTargetDir
    Push-Location $BackendSource
    try {
        & cargo test --release --lib --locked --offline music_games
        if ($LASTEXITCODE -ne 0) { throw 'Music games tests failed.' }
        & cargo test --release --lib --locked --offline rks_guess
        if ($LASTEXITCODE -ne 0) { throw 'RKS Guess tests failed.' }
        & cargo build --release --locked --offline --bin phi-backend
        if ($LASTEXITCODE -ne 0) { throw 'Backend release build failed.' }
    } finally { Pop-Location }
}
$binary = Join-Path $CargoTargetDir 'release\phi-backend.exe'
if (!(Test-Path -LiteralPath $binary -PathType Leaf)) { throw 'Missing release binary.' }
foreach ($directory in @('backend\resources\templates\image\bn','source','scripts','caddy')) { New-Item -ItemType Directory -Path (Join-Path $stage $directory) -Force | Out-Null }
Copy-Item -LiteralPath $binary -Destination (Join-Path $stage 'backend\phi-backend.exe')
foreach ($template in @('default','minimal','neo','firstlook')) { Copy-Item -LiteralPath (Join-Path $BackendSource ('resources\templates\image\bn\'+$template+'.svg.jinja')) -Destination (Join-Path $stage 'backend\resources\templates\image\bn') }
$bom = [Text.UTF8Encoding]::new($true)
$utf8 = [Text.UTF8Encoding]::new($false)
$deploy = 'Deploy-MusicGames-Pre-0.9.8.1.ps1'
[IO.File]::WriteAllText((Join-Path $stage ('scripts\'+$deploy)),[IO.File]::ReadAllText((Join-Path $PSScriptRoot $deploy)),$bom)
Copy-Item -LiteralPath (Join-Path $repo 'server\caddy\MusicGames.caddy') -Destination (Join-Path $stage 'caddy\MusicGames.caddy')
Copy-Item -LiteralPath (Join-Path $repo 'server\SERVER-MusicGames-Pre-0.9.8.1.md') -Destination (Join-Path $stage 'README.md')
foreach ($file in @('THIRD_PARTY_NOTICES.md','SOURCE_OFFER.md')) { Copy-Item -LiteralPath (Join-Path $repo $file) -Destination $stage }
Copy-Item -LiteralPath (Join-Path $BackendSource 'LICENSE') -Destination (Join-Path $stage 'LICENSE')
function Distribution-Name([string] $Relative) {
    if ($Relative -match '(^|/)(\.\.|app-update|app-announcement|node_modules|target|\.git|\.runtime|__pycache__)(/|$)' -or
        $Relative -match '(^|/)(\.env(?!\.example$)[^/]*|config\.toml|secrets\.[^/]*|latest\.json|Publish-AppUpdate\.ps1|Publish-AppAnnouncement\.ps1|cookie\.key|song-alias-overrides\.json)$|\.(apk|jks|keystore|log|tmp|bak)$|\.(db|sqlite)(-|$)') { throw "Forbidden distribution file: $Relative" }
}
$sourceRelative = 'source\backend-source-Pre-0.9.8.1-MusicGames-v115.zip'
$notesPath = Join-Path $BackendSource 'MODIFICATIONS.md'
if ([IO.File]::ReadAllText($notesPath) -notmatch 'v115 participant identities') {
    [IO.File]::AppendAllText($notesPath,"`n`n## v115 participant identities and artwork readiness`nGame participants use authenticated save/profile nicknames and official avatars. New guess sessions negotiate waitForArtwork and start the clock only after every active participant acknowledges a decoded image for that round; a 90-second load timeout prevents indefinite waits. Old clients keep the immediate-start protocol and separate public queues.`n",$utf8)
}
$sourceFiles = @()
foreach ($tree in @('src','crates','info','resources\fonts','resources\templates','tests','examples')) { $sourceFiles += @(Get-ChildItem -LiteralPath (Join-Path $BackendSource $tree) -Recurse -File -Force) }
foreach ($file in @('Cargo.toml','Cargo.lock','config.example.toml','LICENSE','MODIFICATIONS.md','resources\difficulty_20250214.csv')) { $sourceFiles += Get-Item -LiteralPath (Join-Path $BackendSource $file) }
$archive = [IO.Compression.ZipFile]::Open((Join-Path $stage $sourceRelative),[IO.Compression.ZipArchiveMode]::Create)
try {
    foreach ($file in $sourceFiles | Sort-Object FullName -Unique) {
        $relative = $file.FullName.Substring($BackendSource.TrimEnd('\').Length+1).Replace('\','/')
        Distribution-Name $relative
        [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive,$file.FullName,$relative,[IO.Compression.CompressionLevel]::Fastest) | Out-Null
    }
    foreach ($file in @('server\scripts\Build-MusicGamesPackage-Pre-0.9.8.1.ps1','server\scripts\Deploy-MusicGames-Pre-0.9.8.1.ps1','server\caddy\MusicGames.caddy','server\SERVER-MusicGames-Pre-0.9.8.1.md')) {
        [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive,(Join-Path $repo $file),$file.Replace('\','/'),[IO.Compression.CompressionLevel]::Fastest) | Out-Null
    }
} finally { $archive.Dispose() }
$manifest = [ordered]@{
    package=$name;kind='server-only';appVersion='Pre-0.9.8.1';compatibleVersionCode=115;createdAt='2026-10-31'
    baseline='Pre-0.9.8.0 server source plus 2026-10-28 watermark changes';baseCommit='796c817f340be428c4cf1be5d55654fdd19b1701'
    includesApk=$false;modifiesAppUpdate=$false;publishesAppUpdate=$false;includesLegacyConstantsChanges=$false
    updates=@('Letter and illustration solo games','Public matching has a fixed 300-second deadline in all three games','2-8 player custom rooms','1-20 song letter setup','Letter wins/time boards and illustration wins board','Additive music_game_wins SQLite schema','Caddy music game route with 16KB body limit','Authenticated save nicknames and avatars','Round-scoped artwork display acknowledgements start the shared guess clock','Older clients retain their original protocol')
    preserves=@('APP update manifests and announcements','existing databases and private configuration','runtime CSV, artwork, charts and aliases','PWA and admin console','unpublished legacy constants changes')
    databaseMigration='CREATE TABLE/INDEX IF NOT EXISTS; never replace or restore existing database files'
    backendSource=$sourceRelative.Replace('\','/');deployed=$false
}
[IO.File]::WriteAllText((Join-Path $stage 'SERVER_ONLY_MANIFEST.json'),($manifest | ConvertTo-Json -Depth 5),$utf8)
$archive = [IO.Compression.ZipFile]::Open($zip,[IO.Compression.ZipArchiveMode]::Create)
try {
    foreach ($file in Get-ChildItem -LiteralPath $stage -Recurse -File -Force) {
        $relative = $file.FullName.Substring($stage.Length+1).Replace('\','/')
        Distribution-Name $relative
        [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive,$file.FullName,$relative,[IO.Compression.CompressionLevel]::Fastest) | Out-Null
    }
} finally { $archive.Dispose() }
Write-Output "Package: $zip"
Write-Output "Stage: $stage"
