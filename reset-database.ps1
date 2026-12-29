$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot

function Invoke-Compose {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$Arguments)
    & docker compose @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "Falha no Docker Compose ($($Arguments -join ' '))."
    }
}

$db = Join-Path $PSScriptRoot 'data\custos.db'
if (-not (Test-Path -LiteralPath $db -PathType Leaf)) {
    throw 'Banco atual não encontrado. Nenhum dado foi movido.'
}

Invoke-Compose build api
Invoke-Compose stop api
try {
    foreach ($suffix in '-wal', '-shm', '-journal') {
        if (Test-Path -LiteralPath ($db + $suffix)) {
            throw "Arquivo auxiliar SQLite encontrado ($suffix). Nenhum dado foi movido."
        }
    }

    $folder = Join-Path $PSScriptRoot 'backups'
    New-Item -ItemType Directory -Path $folder -Force | Out-Null
    $stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
    $archive = Join-Path $folder "custos-antes-do-reset-$stamp.db"
    Move-Item -LiteralPath $db -Destination $archive
    Write-Host "Banco anterior arquivado em $archive"
} catch {
    Invoke-Compose start api
    throw
}

Invoke-Compose up -d --no-build api
$ready = $false
for ($attempt = 0; $attempt -lt 15; $attempt++) {
    try {
        $health = Invoke-RestMethod 'http://127.0.0.1:8085/health' -TimeoutSec 2
        if ($health.status -eq 'ok') {
            $ready = $true
            break
        }
    } catch {
        Start-Sleep -Seconds 1
    }
}
if (-not $ready) {
    throw "A API ainda não respondeu. O banco anterior está em $archive."
}
Write-Host 'Banco novo inicializado. Gere um convite separado para cada aparelho ou navegador.'
