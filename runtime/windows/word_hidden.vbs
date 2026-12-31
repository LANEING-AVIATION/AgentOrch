Option Explicit
Dim shell, command, result
Set shell = CreateObject("WScript.Shell")
command = Chr(34) & shell.ExpandEnvironmentStrings("%SystemRoot%") & "\System32\WindowsPowerShell\v1.0\powershell.exe" & Chr(34) & _
  " -NoLogo -NoProfile -NonInteractive -WindowStyle Hidden -STA -EncodedCommand " & WScript.Arguments(0)
result = shell.Run(command, 0, True)
WScript.Quit result
