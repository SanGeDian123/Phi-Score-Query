param([Parameter(Mandatory = $true)][string]$NodePath)
$ErrorActionPreference = 'Stop'
$installRoot = Split-Path $PSScriptRoot -Parent
Set-Location -LiteralPath (Join-Path $installRoot 'app')
$logRoot = Join-Path $installRoot 'logs'
New-Item -ItemType Directory -Force -Path $logRoot | Out-Null
$ErrorActionPreference = 'Continue'
& $NodePath (Join-Path $installRoot 'app\server.mjs') --config (Join-Path $installRoot 'config.json') *>> (Join-Path $logRoot 'service.log')
$code = $LASTEXITCODE
if ($null -eq $code -or $code -eq 0) { $code = 1 }
exit $code
