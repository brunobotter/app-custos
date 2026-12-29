$ErrorActionPreference = 'Stop'
$exe = Join-Path $PSScriptRoot 'custos.exe'
$db = Join-Path $PSScriptRoot 'data\custos.db'
if (-not (Test-Path -LiteralPath $db -PathType Leaf)) { throw 'Banco de dados ainda não existe.' }
$folder = Join-Path $PSScriptRoot 'backups'
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
& $exe -db $db -backup (Join-Path $folder "custos-$stamp.db")
if ($LASTEXITCODE -ne 0) { throw 'Falha ao gerar backup.' }
