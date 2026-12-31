# Windows interactive GUI automation

Run automated GUI work inside the Windows user's AgentOrch Interactive runtime. The local FreeRDP window is reserved for human use. The Windows UI Automation adapter operates on a specified window and does not send keys, pointer input, or activation events through a local display client.

Install `runtime/windows/gui_automation.ps1` alongside the existing Interactive broker on the Windows node. In an AgentOrch terminal that reports the expected desktop session, use an absolute script path and pass the actual target PID and window handle. Obtain the handle in that same desktop session.

```powershell
& C:\ProgramData\AgentOrch\gui_automation.ps1 -Action Tree -ExpectedSessionId 1 -TargetPid 1234 -WindowHandle 65546
& C:\ProgramData\AgentOrch\gui_automation.ps1 -Action Invoke -ExpectedSessionId 1 -TargetPid 1234 -WindowHandle 65546 -AutomationId ConfirmButton
```

Tree results are bounded. Invoke requires a complete selector search, a unique match, and UI Automation Invoke support. A disconnected or locked desktop can prevent the application or Windows UI Automation provider from making controls available. Report that condition rather than switching to local RDP. A successful Invoke return means the provider accepted the invocation. Verify application-specific effects independently.

For applications that do not expose the needed control, treat screenshot perception and remote input as separate adapters. This adapter has no coordinate fallback.

## Windows 7 SP1 console test

Use WMF 5.1, the powershell5 profile, and a logged-on desktop running the Interactive broker. Place test_interactive_gui.ps1 beside gui_automation.ps1 and run it in Interactive. It locates a temporary WPF window by title and PID, reads the button, invokes its AutomationId and checks the changed label. The temporary dialog closes automatically.

The Win7 SP1 x64 console trial with PowerShell 5.1.14409.1005 and no local FreeRDP client returned session 1, PID 2968 and HWND 262626. The UIA tree showed ProbeStart before Invoke and ProbePassed afterwards. The WPF text child shared the button name, so the test uses AutomationId. A WinForms button appeared as a Pane without Invoke support. A console window can also share the PID, so select the expected window title.
