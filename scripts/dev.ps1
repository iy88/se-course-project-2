$ErrorActionPreference = 'Stop'
& node (Join-Path $PSScriptRoot 'dev/supervisor.mjs') dev @args
exit $LASTEXITCODE
