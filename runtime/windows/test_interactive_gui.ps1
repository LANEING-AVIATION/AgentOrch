# Run inside the Interactive desktop with powershell5. The test owns its temporary window.
$ErrorActionPreference = 'Stop'
$session = [Diagnostics.Process]::GetCurrentProcess().SessionId
if (!$session) { throw 'An interactive desktop is required.' }
Add-Type -AssemblyName UIAutomationClient,UIAutomationTypes
$title = 'AgentOrchTest-' + [guid]::NewGuid().ToString('N')
$child = @'
Add-Type -AssemblyName PresentationFramework
$form = New-Object Windows.Window
$form.Title = '__TITLE__'
$form.Width = 240
$form.Height = 100
$button = New-Object Windows.Controls.Button
[Windows.Automation.AutomationProperties]::SetAutomationId($button,'ProbeButton')
$button.Content = 'ProbeStart'
$button.Add_Click({ $button.Content = 'ProbePassed' })
$panel = New-Object Windows.Controls.StackPanel
[void]$panel.Children.Add($button)
$form.Content = $panel
$timer = New-Object Windows.Threading.DispatcherTimer
$timer.Interval = [TimeSpan]::FromSeconds(25)
$timer.Add_Tick({ $form.Close() })
$timer.Start()
[void]$form.ShowDialog()
'@
$encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($child.Replace('__TITLE__',$title)))
$process = Start-Process powershell.exe -ArgumentList "-NoProfile -STA -EncodedCommand $encoded" -PassThru
$adapter = Join-Path $PSScriptRoot 'gui_automation.ps1'
try {
    $condition = [Windows.Automation.PropertyCondition]::new([Windows.Automation.AutomationElement]::NameProperty,$title)
    $root = [Windows.Automation.AutomationElement]::RootElement
    $window = $null
    for ($i=0; $i -lt 60 -and !$window -and !$process.HasExited; $i++) {
        Start-Sleep -Milliseconds 150
        $window = $root.FindFirst([Windows.Automation.TreeScope]::Children,$condition)
    }
    if (!$window -or $window.Current.ProcessId -ne $process.Id) { throw 'Test window unavailable.' }
    $target = @{ExpectedSessionId=$session; TargetPid=$process.Id; WindowHandle=$window.Current.NativeWindowHandle}
    $before = & $adapter -Action Tree @target | ConvertFrom-Json
    $button = $before.elements | Where-Object automationId -eq 'ProbeButton'
    if ($button.name -ne 'ProbeStart') { throw 'Initial button state missing.' }
    $result = & $adapter -Action Invoke -AutomationId ProbeButton @target | ConvertFrom-Json
    Start-Sleep -Milliseconds 300
    $after = & $adapter -Action Tree @target | ConvertFrom-Json
    $updated = $after.elements | Where-Object automationId -eq 'ProbeButton'
    if (!$result.invoked -or $updated.name -ne 'ProbePassed') { throw 'Button state did not change.' }
    [pscustomobject]@{sessionId=$session; processId=$process.Id; before=$button.name; after=$updated.name} | ConvertTo-Json -Compress
} finally {
    if (!$process.HasExited) { [void]$process.CloseMainWindow() }
}
