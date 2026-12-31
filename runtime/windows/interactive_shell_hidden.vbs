Option Explicit
Dim shell, command, result
Set shell = CreateObject("WScript.Shell")
command = Chr(34) & shell.ExpandEnvironmentStrings("%SystemRoot%") & "\System32\WindowsPowerShell\v1.0\powershell.exe" & Chr(34) & _
  " -NoLogo -NoProfile -NonInteractive -WindowStyle Hidden -ExecutionPolicy Bypass" & _
  " -File ""C:\ProgramData\AgentOrch\interactive_shell.ps1"" -Server"
Do
  result = shell.Run(command, 0, True)
  WScript.Sleep 3000
Loop
