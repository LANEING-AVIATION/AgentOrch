[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidateSet('Tree','Invoke')][string]$Action,
    [Parameter(Mandatory)][ValidateRange(1,2147483647)][int]$TargetPid,
    [Parameter(Mandatory)][ValidateRange(1,65535)][int]$ExpectedSessionId,
    [Parameter(Mandatory)][long]$WindowHandle,
    [string]$AutomationId,
    [string]$Name,
    [ValidateRange(1,3000)][int]$MaxNodes = 500
)

$ErrorActionPreference = 'Stop'
$session = [Diagnostics.Process]::GetCurrentProcess().SessionId
if ($session -ne $ExpectedSessionId) {
    throw "Expected interactive session $ExpectedSessionId, got $session."
}
$process = Get-Process -Id $TargetPid
if ($process.SessionId -ne $session) { throw 'Target is in a different session.' }
if ($WindowHandle -le 0) { throw 'A positive target window handle is required.' }
if ($Action -eq 'Invoke' -and -not ($AutomationId -or $Name)) {
    throw 'Invoke requires an exact AutomationId or Name.'
}

Add-Type -AssemblyName UIAutomationClient,UIAutomationTypes
$window = [System.Windows.Automation.AutomationElement]::FromHandle([IntPtr]$WindowHandle)
if (-not $window -or $window.Current.ProcessId -ne $TargetPid) {
    throw 'Window no longer belongs to the target process.'
}

$walker = [System.Windows.Automation.TreeWalker]::RawViewWalker
$queue = New-Object 'System.Collections.Generic.Queue[object]'
$queue.Enqueue($window)
$items = New-Object 'System.Collections.Generic.List[object]'
$matches = New-Object 'System.Collections.Generic.List[object]'
$visited = 0

while ($queue.Count -gt 0 -and $visited -lt $MaxNodes) {
    $element = $queue.Dequeue()
    $visited++
    $current = $element.Current
    if ($current.ProcessId -ne $TargetPid) { continue }
    if ($Action -eq 'Tree') {
        $items.Add([pscustomobject]@{
            name = $current.Name
            automationId = $current.AutomationId
            role = $current.ControlType.ProgrammaticName
            enabled = $current.IsEnabled
            offscreen = $current.IsOffscreen
        })
    } elseif ((-not $AutomationId -or $current.AutomationId -ceq $AutomationId) -and
              (-not $Name -or $current.Name -ceq $Name)) {
        $matches.Add($element)
    }
    $child = $walker.GetFirstChild($element)
    while ($child -and ($queue.Count + $visited) -le $MaxNodes) {
        $queue.Enqueue($child)
        $child = $walker.GetNextSibling($child)
    }
}
$truncated = $queue.Count -gt 0

if ($Action -eq 'Tree') {
    [pscustomobject]@{
        sessionId = $session
        processId = $TargetPid
        windowHandle = $WindowHandle
        truncated = $truncated
        elements = @($items.ToArray())
    } | ConvertTo-Json -Depth 4 -Compress
    exit
}

if ($truncated) { throw 'Selector search incomplete. Increase MaxNodes or scope to a smaller window.' }
if ($matches.Count -ne 1) { throw "Expected one exact control match, found $($matches.Count)." }
$control = $matches[0]
if ($control.Current.ProcessId -ne $TargetPid -or -not $control.Current.IsEnabled) {
    throw 'The target control is unavailable or disabled.'
}
$pattern = $null
if (-not $control.TryGetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern, [ref]$pattern)) {
    throw 'The target control does not support UI Automation Invoke.'
}
$pattern.Invoke()
[pscustomobject]@{
    sessionId = $session
    processId = $TargetPid
    windowHandle = $WindowHandle
    invoked = $true
} | ConvertTo-Json -Compress
