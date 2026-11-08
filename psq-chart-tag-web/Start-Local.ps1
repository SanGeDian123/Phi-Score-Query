$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot
& node.exe server.mjs
exit $LASTEXITCODE
