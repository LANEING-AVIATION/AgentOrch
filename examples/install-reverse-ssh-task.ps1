param(
    [Parameter(Mandatory=$true)][string]$Profile,
    [Parameter(Mandatory=$true)][string]$Pythonw,
    [Parameter(Mandatory=$true)][string]$TaskName
)

$ErrorActionPreference = 'Stop'
if (-not (Test-Path -LiteralPath $Profile)) { throw 'Profile not found' }
if (-not (Test-Path -LiteralPath $Pythonw)) { throw 'pythonw.exe not found' }
$action = New-ScheduledTaskAction -Execute $Pythonw -Argument ('-m agentorch.ssh_runtime "{0}"' -f $Profile)
$trigger = New-ScheduledTaskTrigger -AtStartup
$settings = New-ScheduledTaskSettingsSet -RestartCount 999 -RestartInterval (New-TimeSpan -Minutes 1) -ExecutionTimeLimit (New-TimeSpan -Seconds 0)
$principal = New-ScheduledTaskPrincipal -UserId 'SYSTEM' -LogonType ServiceAccount -RunLevel Highest
Register-ScheduledTask -TaskName $TaskName -Action $action -Trigger $trigger -Settings $settings -Principal $principal -Force
