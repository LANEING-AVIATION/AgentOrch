If WScript.Arguments.Count <> 2 Then WScript.Quit 2
Set shell = CreateObject("WScript.Shell")
Set files = CreateObject("Scripting.FileSystemObject")
runtime = "powershell.exe"
candidate = shell.ExpandEnvironmentStrings("%ProgramFiles%") & "\PowerShell\7\pwsh.exe"
If files.FileExists(candidate) Then runtime = """" & candidate & """"
shell.Run runtime & " -NoLogo -NoProfile -ExecutionPolicy RemoteSigned -File """ & WScript.Arguments(0) & """ -Profile """ & WScript.Arguments(1) & """", 0, True
