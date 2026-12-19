$ErrorActionPreference = 'Stop'
if ((Get-TimeZone).Id -ne 'China Standard Time') { throw 'Expected Beijing local time' }
$name = 'PSQ-PhiSync'
$root = 'C:\Services\PhigrosScore\phi-sync'
$node = 'C:\Program Files\nodejs\node.exe'
$interval = New-TimeSpan -Hours 5
$triggers = New-ScheduledTaskTrigger -Once -At ((Get-Date).Add($interval)) -RepetitionInterval $interval
$existing = Get-ScheduledTask -TaskName $name -ErrorAction SilentlyContinue
if ($existing) {
    Export-ScheduledTask -TaskName $name | Set-Content -Encoding Unicode -LiteralPath "$root\schedule-$(Get-Date -Format yyyyMMddHHmmss).xml"
    Set-ScheduledTask -TaskName $name -Trigger $triggers | Out-Null
} else {
    & $node "$root\sync.mjs"
    if ($LASTEXITCODE) { throw 'Preflight failed' }
    $action = New-ScheduledTaskAction -Execute $node -Argument '"C:\Services\PhigrosScore\phi-sync\sync.mjs" --apply' -WorkingDirectory $root
    $settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -MultipleInstances IgnoreNew -ExecutionTimeLimit (New-TimeSpan -Minutes 2)
    Register-ScheduledTask -TaskName $name -Action $action -Trigger $triggers -Settings $settings -User SYSTEM -RunLevel Highest | Out-Null
}
(Get-ScheduledTask $name).Triggers | Select-Object StartBoundary,@{n='Interval';e={$_.Repetition.Interval}},@{n='Duration';e={$_.Repetition.Duration}} | Format-Table
Get-ScheduledTaskInfo $name | Format-List NextRunTime,LastTaskResult
