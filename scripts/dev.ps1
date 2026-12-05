$ErrorActionPreference = 'Stop'
& node (Join-Path $PSScriptRoot 'dev/supervisor.mjs') dev
exit $LASTEXITCODE
