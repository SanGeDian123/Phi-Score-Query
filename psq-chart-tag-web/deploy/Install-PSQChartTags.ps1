param(
    [string]$InstallRoot = 'C:\Services\PSQChartTagWeb',
    [string]$PSQInstallRoot = 'C:\Services\PhigrosScore',
    [string]$NodePath = '',
    [string]$TaskName = 'PSQ-ChartTagWeb',
    [string]$CaddyTaskName = 'PhigrosScore-Caddy',
    [switch]$ValidateOnly
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'Caddy-Helpers.ps1')
$packageRoot = Split-Path $PSScriptRoot -Parent
$InstallRoot = [IO.Path]::GetFullPath($InstallRoot).TrimEnd('\')
$PSQInstallRoot = [IO.Path]::GetFullPath($PSQInstallRoot).TrimEnd('\')
if ($InstallRoot -eq $PSQInstallRoot -or $InstallRoot.StartsWith($PSQInstallRoot + '\', [StringComparison]::OrdinalIgnoreCase)) { throw 'Use a separate install directory for this service.' }
function Assert-PlainPath([string]$Path) {
    $part=[IO.Path]::GetFullPath($Path)
    while($part){ if((Test-Path -LiteralPath $part) -and ((Get-Item -LiteralPath $part -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw "Reparse point is not allowed: $part"};$parent=Split-Path -Parent $part;if($parent -eq $part){break};$part=$parent }
}
foreach($root in @($InstallRoot,$PSQInstallRoot,$packageRoot)){Assert-PlainPath $root}
if($InstallRoot.Length -lt 10 -or $InstallRoot -eq [IO.Path]::GetPathRoot($InstallRoot).TrimEnd('\') -or $PSQInstallRoot.StartsWith($InstallRoot+'\',[StringComparison]::OrdinalIgnoreCase) -or $packageRoot -eq $InstallRoot -or $packageRoot.StartsWith($InstallRoot+'\',[StringComparison]::OrdinalIgnoreCase) -or $InstallRoot.StartsWith($packageRoot+'\',[StringComparison]::OrdinalIgnoreCase)){throw 'Use separate package, web-tool and backend directories.'}
$configFile = Join-Path $InstallRoot 'config.json'
$configText = if (Test-Path -LiteralPath $configFile) { [IO.File]::ReadAllText($configFile) } else { [IO.File]::ReadAllText((Join-Path $packageRoot 'config.example.json')) }
$config = $configText | ConvertFrom-Json
if ($config.host -ne '127.0.0.1' -or $config.port -lt 1024 -or $config.port -gt 65535 -or $config.origin -ne 'https://phiscorequery.top') { throw 'Unexpected service config. Expected the PSQ HTTPS origin, loopback host.' }
if (!$NodePath) {
    $standard = Join-Path $env:ProgramFiles 'nodejs\node.exe'
    if (Test-Path -LiteralPath $standard) { $NodePath = $standard } else { $found = Get-Command node.exe -ErrorAction SilentlyContinue; if ($found) { $NodePath = $found.Source } }
}
if (!$NodePath -or !(Test-Path -LiteralPath $NodePath -PathType Leaf)) { throw 'Node.js not found. Supply -NodePath with the full path to Node.js 22.13.0 or newer.' }
$NodePath = [IO.Path]::GetFullPath($NodePath)
$nodeVersion = & $NodePath --version
if ($LASTEXITCODE -ne 0 -or [version]($nodeVersion.Trim().TrimStart('v')) -lt [version]'22.13.0') { throw 'Node.js 22.13.0 or newer is required.' }
$files = @('server.mjs','package.json','public\index.html','public\app.js','public\core.mjs','public\style.css','public\fonts\psq-hybrid.woff2','public\fonts\psq-hybrid-latin.woff2','public\fonts\OFL-1.1.txt')
foreach ($file in $files) { if (!(Test-Path -LiteralPath (Join-Path $packageRoot $file) -PathType Leaf)) { throw "Missing package file: $file" } }
& $NodePath --check (Join-Path $packageRoot 'server.mjs')
if ($LASTEXITCODE -ne 0) { throw 'Server source syntax check failed.' }
$caddyRoot = Join-Path $PSQInstallRoot 'current\caddy'
$caddyFile = Join-Path $caddyRoot 'Caddyfile'
$caddyExe = Join-Path $caddyRoot 'caddy.exe'
$caddyRunner = Join-Path $PSQInstallRoot 'current\scripts\Run-Caddy.ps1'
$secretsFile = Join-Path $PSQInstallRoot 'secrets.env'
foreach ($file in @($caddyFile,$caddyExe,$caddyRunner,$secretsFile)) { if (!(Test-Path -LiteralPath $file -PathType Leaf)) { throw "Missing server file: $file" } }
$caddyTask = Get-ScheduledTask -TaskName $CaddyTaskName
if (!@($caddyTask.Actions | Where-Object { $_.Arguments -like "*$caddyRunner*" }).Count) { throw 'The Caddy task does not use the expected runner. No task was changed.' }
$runnerFile = Join-Path $InstallRoot 'deploy\Run-Service.ps1'
$managedFiles = @($files | ForEach-Object { 'app\' + $_ }) + @('config.json','deploy\Run-Service.ps1')
foreach ($file in $managedFiles) { Assert-PlainPath (Join-Path $InstallRoot $file) }
$existingTask = Get-ScheduledTask -TaskName $TaskName -ErrorAction SilentlyContinue
if ($existingTask -and !@($existingTask.Actions | Where-Object { $_.Arguments -like "*$runnerFile*" }).Count) { throw 'An unrelated scheduled task has the same name. No task was changed.' }
$originalCaddy = [IO.File]::ReadAllText($caddyFile)
$candidateText = Get-ChartTagCaddyText -Text $originalCaddy -Domain 'phiscorequery.top' -BasePath ($config.basePath.TrimEnd('/')+'/') -Port $config.port
$tempFile = Join-Path ([IO.Path]::GetTempPath()) ('PSQ-ChartTag-' + [guid]::NewGuid().ToString('N') + '.Caddyfile')
$oldEnv = @{}; $locationPushed = $false; $changedCaddy = $false; $newTask = $false; $stoppedExisting = $false; $backupRoot = $null; $appChanged = $false
function Invoke-Caddy([string]$Mode, [string]$Path) {
    $savedPreference = $ErrorActionPreference
    try { $ErrorActionPreference = 'Continue'; $adapted = & $caddyExe $Mode --config $Path --adapter caddyfile; $code = $LASTEXITCODE; if ($code -eq 0) { $null = ($adapted -join "`n") | ConvertFrom-Json } } finally { $ErrorActionPreference = $savedPreference }
    if ($code -ne 0) { throw "Caddy $Mode failed." }
}
function Stop-TaskAndWait([string]$Name) {
    Stop-ScheduledTask -TaskName $Name
    $deadline = (Get-Date).AddSeconds(15)
    while ((Get-ScheduledTask -TaskName $Name).State -eq 'Running') { if ((Get-Date) -ge $deadline) { throw "Timed out stopping $Name." }; Start-Sleep -Milliseconds 250 }
}
try {
    $caddyEnv = @{}
    Get-Content -LiteralPath $secretsFile | ForEach-Object { if ($_ -match '^([^#=]+)=(.*)$') { $caddyEnv[$Matches[1]] = $Matches[2] } }
    $rootForward = $PSQInstallRoot -replace '\\','/'
    foreach ($pair in @(@('APP_LOG_DIR','logs'),@('APP_UPDATE_DIR','app-update'),@('APP_ANNOUNCEMENT_DIR','app-announcement'),@('APP_AVATAR_DIR','avatar'),@('APP_SOURCE_DIR','source'))) { $caddyEnv[$pair[0]] = $rootForward + '/' + $pair[1] }
    foreach ($key in $caddyEnv.Keys) { $oldEnv[$key] = [Environment]::GetEnvironmentVariable($key,'Process'); [Environment]::SetEnvironmentVariable($key,$caddyEnv[$key],'Process') }
    Push-Location -LiteralPath $caddyRoot; $locationPushed = $true
    [IO.File]::WriteAllText($tempFile,$candidateText,(New-Object Text.UTF8Encoding($false)))
    Invoke-Caddy 'adapt' $tempFile
    if ($ValidateOnly) { Write-Output 'Validation passed. No installed app, config, task or data was changed.'; return }
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    $principal = New-Object Security.Principal.WindowsPrincipal($identity)
    if (!$principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) { throw 'Run installation in an administrator PowerShell.' }
    $backupRoot = Join-Path $InstallRoot ('backups\' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff'))
    New-Item -ItemType Directory -Force -Path $backupRoot | Out-Null
    Copy-Item -LiteralPath $caddyFile -Destination (Join-Path $backupRoot 'Caddyfile')
    foreach ($file in $managedFiles) {
        $installedFile = Join-Path $InstallRoot $file
        if (Test-Path -LiteralPath $installedFile) { $backupFile = Join-Path $backupRoot $file; New-Item -ItemType Directory -Force -Path (Split-Path $backupFile -Parent) | Out-Null; Copy-Item -LiteralPath $installedFile -Destination $backupFile }
    }
    if ($existingTask) { $stoppedExisting = $true; Stop-TaskAndWait $TaskName }
    if (@(Get-NetTCPConnection -State Listen -LocalPort $config.port -ErrorAction SilentlyContinue).Count) { throw "Port $($config.port) is occupied. No process was stopped." }
    $appChanged = $true
    foreach ($file in $files) { $target = Join-Path $InstallRoot ('app\' + $file); New-Item -ItemType Directory -Force -Path (Split-Path $target -Parent) | Out-Null; Copy-Item -LiteralPath (Join-Path $packageRoot $file) -Destination $target -Force }
    if (!(Test-Path -LiteralPath $configFile)) { [IO.File]::WriteAllText($configFile,$configText,(New-Object Text.UTF8Encoding($false))) }
    New-Item -ItemType Directory -Force -Path (Join-Path $InstallRoot 'deploy'),(Join-Path $InstallRoot 'logs') | Out-Null
    Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'Run-Service.ps1') -Destination $runnerFile -Force
    if (!$existingTask) {
        $powershell = Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe'
        $arguments = '-NoProfile -ExecutionPolicy Bypass -File "{0}" -NodePath "{1}"' -f $runnerFile,$NodePath
        $action = New-ScheduledTaskAction -Execute $powershell -Argument $arguments -WorkingDirectory (Join-Path $InstallRoot 'app')
        $trigger = New-ScheduledTaskTrigger -AtStartup
        $settings = New-ScheduledTaskSettingsSet -RestartCount 20 -RestartInterval (New-TimeSpan -Minutes 1) -ExecutionTimeLimit ([TimeSpan]::Zero) -StartWhenAvailable -MultipleInstances IgnoreNew
        $principal = New-ScheduledTaskPrincipal -UserId 'SYSTEM' -LogonType ServiceAccount -RunLevel Highest
        Register-ScheduledTask -TaskName $TaskName -Action $action -Trigger $trigger -Settings $settings -Principal $principal -Description 'PSQ per-chart tag management' | Out-Null
        $newTask = $true
    }
    Start-ScheduledTask -TaskName $TaskName
    $healthUri = 'http://127.0.0.1:' + $config.port + $config.basePath.TrimEnd('/') + '/api/health'
    $deadline = (Get-Date).AddSeconds(20); $ready = $false
    do { Start-Sleep -Milliseconds 400; try { $health = Invoke-RestMethod -Uri $healthUri -TimeoutSec 2; $ready = $health.ok -and $health.service -eq 'psq-chart-tag-web' } catch { $ready = $false } } until ($ready -or (Get-Date) -ge $deadline)
    if (!$ready) { throw 'Service did not start. See the service log in the install directory.' }
    $changedCaddy = $true; Copy-Item -LiteralPath $tempFile -Destination $caddyFile -Force
    Stop-TaskAndWait $CaddyTaskName; Start-ScheduledTask -TaskName $CaddyTaskName
    $deadline = (Get-Date).AddSeconds(20); $ready = $false
    do { Start-Sleep -Milliseconds 500; try { $public = Invoke-RestMethod -Uri ($config.origin + $config.basePath.TrimEnd('/') + '/api/health') -TimeoutSec 3; $ready = $public.ok -and $public.service -eq 'psq-chart-tag-web' } catch { $ready = $false } } until ($ready -or (Get-Date) -ge $deadline)
    if (!$ready) { throw 'The PSQ HTTPS route health check failed.' }
    Write-Output ('Installed: ' + $config.origin + $config.basePath)
    Write-Output ('Backup: ' + $backupRoot)
} catch {
    $failure = $_.Exception.Message; $recovery = @()
    if ($changedCaddy) { try { Copy-Item -LiteralPath (Join-Path $backupRoot 'Caddyfile') -Destination $caddyFile -Force; Stop-TaskAndWait $CaddyTaskName; Start-ScheduledTask -TaskName $CaddyTaskName } catch { $recovery += $_.Exception.Message } }
    if ($newTask -or $stoppedExisting) { try { Stop-TaskAndWait $TaskName; if ($newTask) { Unregister-ScheduledTask -TaskName $TaskName -Confirm:$false } } catch { $recovery += $_.Exception.Message } }
    if ($appChanged -and $backupRoot) {
        foreach ($file in $managedFiles) {
            try {
                $saved = Join-Path $backupRoot $file; $target = Join-Path $InstallRoot $file
                if (Test-Path -LiteralPath $saved) { Copy-Item -LiteralPath $saved -Destination $target -Force }
                elseif (Test-Path -LiteralPath $target -PathType Leaf) { Remove-Item -LiteralPath $target -Force }
            } catch { $recovery += $_.Exception.Message }
        }
    }
    if ($stoppedExisting -and !$newTask) { try { Start-ScheduledTask -TaskName $TaskName } catch { $recovery += $_.Exception.Message } }
    if ($recovery.Count) { throw ("Installation failed: $failure. Recovery needs attention: " + ($recovery -join ' / ')) }
    throw "Installation failed: $failure. Existing Caddy configuration was preserved/restored; existing data was retained."
} finally {
    if ($locationPushed) { Pop-Location }
    foreach ($key in $oldEnv.Keys) { [Environment]::SetEnvironmentVariable($key,$oldEnv[$key],'Process') }
    if (Test-Path -LiteralPath $tempFile) { Remove-Item -LiteralPath $tempFile -Force }
}
