param([switch]$Server,[switch]$Client,[string]$Profile='auto')

if ($Server -eq $Client) { throw 'Choose exactly one mode' }
$identity = [Security.Principal.WindowsIdentity]::GetCurrent()
$pipeName = 'AgentOrch-Desktop-' + $identity.User.Value
$source = @'
using System;
using System.Diagnostics;
using System.IO;
using System.IO.Pipes;
using System.Security.AccessControl;
using System.Security.Principal;
using System.Text;
using System.Threading.Tasks;
using System.Collections.Generic;

public static class AgentOrchDesktopPipe {
    static Dictionary<String, String[]> profiles = new Dictionary<String, String[]>(StringComparer.OrdinalIgnoreCase);
    public static void AddProfile(String id, String kind, String executable) {
        if (!System.Text.RegularExpressions.Regex.IsMatch(id, "^[a-zA-Z0-9_-]+$") ||
            (kind != "powershell" && kind != "cmd") || !Path.IsPathRooted(executable) || !File.Exists(executable))
            throw new ArgumentException("Invalid terminal profile");
        profiles[id] = new String[] { kind, executable };
    }
    static String Run(String command, String directory, String profile) {
        if (profile == "auto") profile = profiles.ContainsKey("powershell7") ? "powershell7" : "powershell5";
        if (!profiles.ContainsKey(profile)) return "Terminal profile unavailable: " + profile + "\r\n";
        String[] selected = profiles[profile];
        ProcessStartInfo start = new ProcessStartInfo();
        start.FileName = selected[1];
        start.Arguments = selected[0] == "cmd" ? "/D /Q /C " + command :
            "-NoLogo -NoProfile -NonInteractive -STA -EncodedCommand " + Convert.ToBase64String(Encoding.Unicode.GetBytes(command));
        start.WorkingDirectory = directory;
        start.UseShellExecute = false;
        start.CreateNoWindow = true;
        start.RedirectStandardOutput = true;
        start.RedirectStandardError = true;
        using (Process process = Process.Start(start)) {
            Task<String> output = Task.Run(() => process.StandardOutput.ReadToEnd());
            Task<String> error = Task.Run(() => process.StandardError.ReadToEnd());
            if (!process.WaitForExit(120000)) { process.Kill(); process.WaitForExit(5000); return "Command timed out\r\n"; }
            return output.Result + error.Result;
        }
    }
    public static void Server(String name) {
        PipeSecurity security = new PipeSecurity();
        security.SetAccessRuleProtection(true, false);
        security.AddAccessRule(new PipeAccessRule(WindowsIdentity.GetCurrent().User, PipeAccessRights.FullControl, AccessControlType.Allow));
        while (true) {
            using (NamedPipeServerStream pipe = new NamedPipeServerStream(name, PipeDirection.InOut, 1, PipeTransmissionMode.Byte, PipeOptions.None, 4096, 4096, security)) {
                pipe.WaitForConnection();
                using (StreamReader reader = new StreamReader(pipe, Encoding.UTF8, false, 4096, true))
                using (StreamWriter writer = new StreamWriter(pipe, new UTF8Encoding(false), 4096, true)) {
                    writer.AutoFlush = true;
                    String directory = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
                    String header = reader.ReadLine();
                    if (header == null || !header.StartsWith("PROFILE ")) continue;
                    String profile = header.Substring(8);
                    if (profile == "auto") profile = profiles.ContainsKey("powershell7") ? "powershell7" : "powershell5";
                    if (!profiles.ContainsKey(profile)) { writer.WriteLine("Terminal profile unavailable"); continue; }
                    writer.WriteLine("AgentOrch desktop session " + Process.GetCurrentProcess().SessionId);
                    writer.Write(Run("if (Get-Command fastfetch -ErrorAction SilentlyContinue) { fastfetch } elseif (Get-Command neofetch -ErrorAction SilentlyContinue) { neofetch }", directory,
                        profiles.ContainsKey("powershell7") ? "powershell7" : "powershell5"));
                    writer.WriteLine("AGENTORCH_READY");
                    while (pipe.IsConnected) {
                        String line = reader.ReadLine();
                        if (line == null || line.Trim().Equals("exit", StringComparison.OrdinalIgnoreCase)) break;
                        if (line.Trim().StartsWith("cd ", StringComparison.OrdinalIgnoreCase)) {
                            String next = line.Trim().Substring(3).Trim().Trim('"');
                            if (!Path.IsPathRooted(next)) next = Path.Combine(directory, next);
                            if (Directory.Exists(next)) directory = Path.GetFullPath(next);
                            else writer.WriteLine("Directory not found");
                        } else {
                            try {
                                String result = Run(line, directory, profile);
                                writer.Write(result);
                                // PowerShell CLIXML can end without a newline. Keep the protocol marker on its own line.
                                if (result.Length > 0 && !result.EndsWith("\n") && !result.EndsWith("\r"))
                                    writer.WriteLine();
                            }
                            catch (Exception error) { writer.WriteLine(error.GetType().Name + ": " + error.Message); }
                        }
                        writer.WriteLine("AGENTORCH_READY");
                    }
                }
            }
        }
    }
    public static void Client(String name, String profile) {
        using (NamedPipeClientStream pipe = new NamedPipeClientStream(".", name, PipeDirection.InOut, PipeOptions.None)) {
            pipe.Connect(5000);
            using (StreamReader reader = new StreamReader(pipe, Encoding.UTF8, false, 4096, true))
            using (StreamWriter writer = new StreamWriter(pipe, new UTF8Encoding(false), 4096, true)) {
                writer.AutoFlush = true;
                writer.WriteLine("PROFILE " + profile);
                while (true) {
                    String line;
                    while ((line = reader.ReadLine()) != null) {
                        if (line == "AGENTORCH_READY") break;
                        Console.Out.WriteLine(line);
                    }
                    if (line == null) break;
                    Console.Out.Write(profile == "cmd" ? "CMD> " : "PS> ");
                    Console.Out.Flush();
                    String input = Console.ReadLine();
                    if (input == null) break;
                    writer.WriteLine(input);
                    if (input.Trim().Equals("exit", StringComparison.OrdinalIgnoreCase)) break;
                }
            }
        }
    }
}
'@
Add-Type -TypeDefinition $source -ReferencedAssemblies @('System.Core.dll','System.dll')
if ($Server) {
    if ([Diagnostics.Process]::GetCurrentProcess().SessionId -eq 0) { throw 'Broker must run in a desktop session' }
    $directory='C:\ProgramData\AgentOrch\terminal-profiles'
    foreach($file in Get-ChildItem $directory -Filter '*.json' -ErrorAction SilentlyContinue){
        $definition=Get-Content -LiteralPath $file.FullName -Raw | ConvertFrom-Json
        [AgentOrchDesktopPipe]::AddProfile([string]$definition.id,[string]$definition.kind,[string]$definition.executable)
    }
    [AgentOrchDesktopPipe]::Server($pipeName)
} else { [AgentOrchDesktopPipe]::Client($pipeName,$Profile) }
