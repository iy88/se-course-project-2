$ErrorActionPreference = 'Stop'
& node (Join-Path $PSScriptRoot 'dev/supervisor.mjs') @args
exit $LASTEXITCODE
