[CmdletBinding()]
param(
    [string] $BackendSource = 'D:\PhigrosAppBuild\watermark-url-preview-20261028\backend-source',
    [string] $WebSource = 'D:\PhigrosAppBuild\watermark-url-release-20261028\psq-web',
    [string] $WebDist = 'D:\PhigrosAppBuild\watermark-url-release-20261028\web-dist',
    [string] $BackendExe = 'D:\PhiBackendTarget-Pre0979\release\phi-backend.exe',
    [string] $OutputRoot = 'D:\PhigrosAppBuild'
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression,System.IO.Compression.FileSystem
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
$name = 'server-only-upgrade-Pre-0.9.8.0-WatermarkURL-20261028'
$stage = Join-Path $OutputRoot ($name+'-stage')
$zip = Join-Path $OutputRoot ($name+'.zip')
foreach ($path in @($stage,$zip)) { if (Test-Path -LiteralPath $path) { throw "Output already exists: $path" } }
if (Test-Path -LiteralPath (Join-Path $BackendSource 'src\features\image\legacy_constants.rs')) { throw 'Use the released baseline plus watermark changes, not the dirty legacy-constants workspace.' }
$rewind = [IO.File]::ReadAllText((Join-Path $BackendSource 'src\features\image\handler\time_rewind.rs'))
if ($rewind -notmatch 'include_bytes!' -or $rewind -match 'legacy_constants::snapshot') { throw 'Unexpected legacy-constants implementation.' }
$legacy = Import-Csv -LiteralPath (Join-Path $BackendSource 'resources\difficulty_20250214.csv') -Encoding UTF8
foreach ($expected in @(@('玩具狂奏曲終焉.きくお','AT','16.5'),@('ハテ.rNFrums','IN','16.3'),@('DiamondDust.MasahiroGodspeedAoki','AT','16.3'),@('夢の降る日に.seatrus','IN','16.2'),@('雪降り雪が降っている.AiSSw夜輪ft結月ゆかり','AT','14.0'))) {
    $rows = @($legacy | Where-Object { $_.id -ceq $expected[0] })
    if ($rows.Count -ne 1 -or $rows[0].($expected[1]) -ne $expected[2]) { throw 'Unreleased legacy constant found in the build input.' }
}
$release = Get-Content -LiteralPath (Join-Path $WebDist 'release.json') -Raw -Encoding UTF8 | ConvertFrom-Json
if ($release.webBuild -ne 'Pre-0.9.8.0-web.2+20261028-WatermarkURL') { throw 'Unexpected PWA build.' }
foreach ($path in @($BackendExe,(Join-Path $WebDist 'sw.js'))) { if (!(Test-Path -LiteralPath $path -PathType Leaf)) { throw "Missing build output: $path" } }
foreach ($directory in @('backend\resources\templates\image\bn','source','scripts','web')) { New-Item -ItemType Directory -Path (Join-Path $stage $directory) -Force | Out-Null }
Copy-Item -LiteralPath $BackendExe -Destination (Join-Path $stage 'backend\phi-backend.exe')
foreach ($template in @('default','minimal','neo','firstlook')) { Copy-Item -LiteralPath (Join-Path $BackendSource ('resources\templates\image\bn\'+$template+'.svg.jinja')) -Destination (Join-Path $stage 'backend\resources\templates\image\bn') }
Copy-Item -LiteralPath $WebDist -Destination (Join-Path $stage 'web\dist') -Recurse
Copy-Item -LiteralPath (Join-Path $WebSource 'release.config.json') -Destination (Join-Path $stage 'web\release.config.json')
$bom = [Text.UTF8Encoding]::new($true)
$utf8 = [Text.UTF8Encoding]::new($false)
$deploy = 'Deploy-PSQ-Watermark-20261028.ps1'
[IO.File]::WriteAllText((Join-Path $stage ('scripts\'+$deploy)),[IO.File]::ReadAllText((Join-Path $PSScriptRoot $deploy)),$bom)
Copy-Item -LiteralPath (Join-Path $repo 'server\SERVER-WatermarkURL-20261028.md') -Destination (Join-Path $stage 'README.md')
foreach ($file in @('THIRD_PARTY_NOTICES.md','SOURCE_OFFER.md')) { Copy-Item -LiteralPath (Join-Path $repo $file) -Destination $stage }
Copy-Item -LiteralPath (Join-Path $BackendSource 'LICENSE') -Destination (Join-Path $stage 'LICENSE')
function Archive-Source([string] $Root,[string] $Destination,[string[]] $Trees,[string[]] $RootFiles) {
    $files = @()
    foreach ($tree in $Trees) { $files += @(Get-ChildItem -LiteralPath (Join-Path $Root $tree) -Recurse -File -Force) }
    foreach ($file in $RootFiles) { $files += Get-Item -LiteralPath (Join-Path $Root $file) }
    $archive = [IO.Compression.ZipFile]::Open($Destination,[IO.Compression.ZipArchiveMode]::Create)
    try {
        foreach ($file in $files | Sort-Object FullName -Unique) {
            $relative = $file.FullName.Substring($Root.TrimEnd('\').Length+1).Replace('\','/')
            if ($relative -match '(^|/)(node_modules|target|\.git|\.runtime|__pycache__)(/|$)' -or $file.Name -in @('.env','config.toml','cookie.key','latest.json') -or $file.Name -match '\.apk$|\.(db|sqlite)(-|$)|\.log$|\.tsbuildinfo$') { throw "Unexpected source file: $relative" }
            [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive,$file.FullName,$relative,[IO.Compression.CompressionLevel]::Fastest) | Out-Null
        }
    } finally { $archive.Dispose() }
}
$backendArchive = 'backend-source-Pre-0.9.8.0-WatermarkURL.zip'
Archive-Source $BackendSource (Join-Path $stage ('source\'+$backendArchive)) @('src','crates','info','resources\fonts','resources\templates','tests','examples') @('Cargo.toml','Cargo.lock','config.example.toml','LICENSE','MODIFICATIONS.md','resources\difficulty_20250214.csv')
Archive-Source $WebSource (Join-Path $stage 'source\psq-web-Pre-0.9.8.0-web.2-WatermarkURL.zip') @('src','public','server','scripts','deploy') @('package.json','package-lock.json','tsconfig.json','vite.config.ts','index.html','release.config.json','access.config.json','README.md','DEPLOY.md','LICENSE','NOTICE','.env.example','Start-PSQWeb.ps1','Start-PSQWeb.cmd','Start-PSQWeb.sh')
$manifest = [ordered]@{
    package=$name;kind='server-only';appVersion='Pre-0.9.8.0';createdAt='2026-10-28'
    baseCommit='796c817f340be428c4cf1be5d55654fdd19b1701';webBuild=$release.webBuild
    includesApk=$false;modifiesAppUpdate=$false;publishesAppUpdate=$false;includesLegacyConstantsChanges=$false
    updates=@('PSQ website URL appended to all branded image footers','B19, Phi-Plugin BP30 and check-in URL on a new line','Single-song URL on the same line as version information')
    preserves=@('all runtime CSV constants','legacy constants corrections and hot-update remain unpublished','APP update manifests and APKs','databases and announcements','Caddy and private configuration','PWA Node service, access settings, .env and .runtime')
    backendSource=('source/'+$backendArchive);deployed=$false
}
[IO.File]::WriteAllText((Join-Path $stage 'SERVER_ONLY_MANIFEST.json'),($manifest | ConvertTo-Json -Depth 5),$utf8)
$archive = [IO.Compression.ZipFile]::Open($zip,[IO.Compression.ZipArchiveMode]::Create)
try {
    foreach ($file in Get-ChildItem -LiteralPath $stage -Recurse -File -Force) {
        $relative = $file.FullName.Substring($stage.Length+1).Replace('\','/')
        if ($relative -match '(^|/)(app-update|node_modules|\.runtime|\.git)(/|$)' -or $file.Name -in @('.env','config.toml','cookie.key','latest.json') -or $file.Extension -ieq '.apk') { throw "Forbidden package file: $relative" }
        [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive,$file.FullName,$relative,[IO.Compression.CompressionLevel]::Fastest) | Out-Null
    }
} finally { $archive.Dispose() }
Write-Output "Package: $zip"
Write-Output "Stage: $stage"
