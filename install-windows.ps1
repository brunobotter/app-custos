[CmdletBinding()]
param(
    [string]$Root = $PSScriptRoot,
    [string]$Listen = '127.0.0.1:8085'
)
$ErrorActionPreference = 'Stop'
$Root = (Resolve-Path -LiteralPath $Root).Path
$exe = Join-Path $Root 'custos.exe'
$db = Join-Path $Root 'data\custos.db'
if (-not (Test-Path -LiteralPath $exe -PathType Leaf)) {
    throw 'Compile custos.exe antes de registrar as tarefas.'
}
$user = [System.Security.Principal.WindowsIdentity]::GetCurrent().Name
$server = New-ScheduledTaskAction -Execute $exe -Argument ('-db "{0}" -listen "{1}"' -f $db,$Listen) -WorkingDirectory $Root
$settings = New-ScheduledTaskSettingsSet -ExecutionTimeLimit ([TimeSpan]::Zero) -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries
Register-ScheduledTask -TaskName 'Custos - API' -Action $server -Trigger (New-ScheduledTaskTrigger -AtLogOn -User $user) -Settings $settings -User $user -Force | Out-Null
$backup = New-ScheduledTaskAction -Execute 'powershell.exe' -Argument ('-NoProfile -File "{0}"' -f (Join-Path $Root 'backup.ps1')) -WorkingDirectory $Root
$daily = New-ScheduledTaskSettingsSet -StartWhenAvailable -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries
Register-ScheduledTask -TaskName 'Custos - Backup' -Action $backup -Trigger (New-ScheduledTaskTrigger -Daily -At '21:00') -Settings $daily -User $user -Force | Out-Null
Start-ScheduledTask -TaskName 'Custos - API'
