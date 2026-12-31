package agentorch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Local operator entry point. Only the controller loads the private registry. */
public final class Cli {
    private static final ObjectMapper JSON = new ObjectMapper();

    public static void main(String[] args) throws IOException {
        if (args.length == 3 && args[0].equals("profile")) {RelayProfile.run(args[1],args[2]); return;}
        Path directory = Path.of(System.getProperty("agentorch.auth"));
        JsonNode info = JSON.readTree(directory.resolve("AgentOrchInfo.json").toFile());
        JsonNode config = JSON.readTree(directory.resolve("AgentOrch.json").toFile());
        SshAccess access = new SshAccess(config, info);
        Registry registry=new Registry(directory,config,info);
        if(args.length==0 || args.length==1 && args[0].equals("manage")) {Manage.run(directory); return;}
        if(args.length==3 && args[0].equals("add")) {Enrollment.add(registry,args[1],args[2],new Manage(registry,new java.util.Scanner(System.in)));return;}
        if(args.length==1 && args[0].equals("validate")) {registry.validate(); System.out.println("OK"); return;}
        if(args.length==2 && args[0].equals("wsl")) {Guest.open(registry,args[1]); return;}
        if (args.length == 1 && args[0].equals("reachable")) {access.list(); return;}
        if (args.length == 2 && args[0].equals("proxy")) {access.proxy(args[1]); return;}
        if (args.length == 1 && List.of("install-ssh","uninstall-ssh").contains(args[0])) {
            access.install(Path.of(System.getProperty("user.home"),".ssh"),args[0].equals("install-ssh"));
            return;
        }
        if (args.length == 1 && args[0].equals("inventory")) {
            info.path("machines").fields().forEachRemaining(item -> {
                JsonNode machine = item.getValue();
                System.out.println(machine.path("mnemonic").asText() + "\t" + machine.path("platform").asText());
            });
            return;
        }
        if (args.length < 3 || !args[0].equals("word")) {
            throw new IOException("Usage: inventory | word NODE list|find|append|replace|inspect|com|section|sections|pdf [arguments] [--save]");
        }
        String node = resolve(info, args[1]);
        boolean advanced=List.of("inspect","com","section","sections","pdf").contains(args[2]);
        WordNative.Request request=advanced?WordNative.parse(args):null;
        String command=advanced?null:wordCommand(args);
        List<JsonNode> routes = new ArrayList<>();
        for (JsonNode route : config.path("routes")) {
            if (route.path("target").asText().equals(node) && route.path("protocol").asText().equals("ssh")
                    && !route.path("probe").path("identity_only").asBoolean()
                    && config.path("host_keys").has(route.path("host_key").asText())) {
                routes.add(route);
            }
        }
        routes.sort(Comparator.comparingInt(route -> route.path("via").size()));
        ProbeEngine engine = new ProbeEngine(config, info, JSON.createObjectNode(),
                Path.of(System.getProperty("agentorch.sshpass")));
        try {
            engine.probeTerminalRoutes(routes);
            for (JsonNode route : routes) {
                if (engine.routeStatus(route.path("id").asText()).equals("online")) {
                    if(advanced)WordNative.run(config,route,request);
                    else runWord(config, route, command);
                    return;
                }
            }
        } finally {
            engine.close();
        }
        throw new IOException("No authenticated SSH route");
    }

    private static String resolve(JsonNode info, String input) throws IOException {
        String alias = info.path("mac_index").path(input.toLowerCase().replace('-', ':')).asText();
        List<String> matches = new ArrayList<>();
        info.path("machines").fields().forEachRemaining(item -> {
            JsonNode machine = item.getValue();
            if (item.getKey().equals(alias) || item.getKey().equals(input)
                    || input.equals(machine.path("name").asText()) || input.equals(machine.path("mnemonic").asText())) {
                matches.add(item.getKey());
            }
        });
        if (matches.size() != 1 || !info.path("machines").path(matches.getFirst()).path("platform").asText().equals("windows")) {
            throw new IOException("Select one registered Windows node");
        }
        return matches.getFirst();
    }

    private static String encode(String script) {
        return Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_16LE));
    }

    private static String wordCommand(String[] args) throws IOException {
        boolean save = args[args.length - 1].equals("--save");
        int count = args.length - (save ? 1 : 0);
        String action = switch (args[2]) {
            case "list" -> "ListOpen";
            case "find" -> "FindOpen";
            case "append" -> "Append";
            case "replace" -> "Replace";
            default -> throw new IOException("Unknown Word operation");
        };
        int expected = switch (action) {
            case "ListOpen" -> 3;
            case "FindOpen" -> 4;
            case "Append" -> 5;
            default -> 6;
        };
        if (count != expected || (save && count < 5)) throw new IOException("Invalid Word arguments");
        ObjectNode request = JSON.createObjectNode().put("save", save);
        if (count >= 4) request.put("document", args[3]);
        if (count == 6) request.put("search", args[4]);
        if (count >= 5) request.put("text", args[count - 1]);
        String payload = Base64.getEncoder().encodeToString(JSON.writeValueAsBytes(request));
        if (payload.length() > 1800) throw new IOException("Word request too large");
        String name = "AgentOrch-Word-" + UUID.randomUUID();
        String worker = """
            $ErrorActionPreference='Stop'
            $path='C:\\ProgramData\\AgentOrch\\%s.txt'
            try {
                & 'C:\\ProgramData\\AgentOrch\\word_com.ps1' -Action %s -Payload %s |
                    Set-Content -Encoding UTF8 "$path.tmp"
                Move-Item "$path.tmp" $path
            } catch {exit 1}
            """.formatted(name, action, payload);
        String launcher = Base64.getEncoder().encodeToString(Files.readAllBytes(Path.of("runtime/windows/word_hidden.vbs")));
        String task = """
            $ErrorActionPreference='Stop'
            $ProgressPreference='SilentlyContinue'
            $name='%s'
            $out="C:\\ProgramData\\AgentOrch\\$name.txt"
            $launcher="C:\\ProgramData\\AgentOrch\\$name.vbs"
            [IO.File]::WriteAllBytes($launcher,[Convert]::FromBase64String('%s'))
            $action=New-ScheduledTaskAction -Execute "$env:SystemRoot\\System32\\wscript.exe" -Argument "//B //NoLogo $launcher %s"
            $principal=New-ScheduledTaskPrincipal -UserId ([Security.Principal.WindowsIdentity]::GetCurrent().Name) -LogonType Interactive -RunLevel Limited
            try {
                Register-ScheduledTask -TaskName $name -Action $action -Principal $principal | Out-Null
                Start-ScheduledTask -TaskName $name
                for($i=0;$i -lt 50 -and !(Test-Path $out);$i++){Start-Sleep -Milliseconds 500}
                if(!(Test-Path $out)){throw 'Word operation not confirmed'}
                Get-Content $out
            } finally {
                Unregister-ScheduledTask $name -Confirm:$false -ErrorAction SilentlyContinue
                Remove-Item $out,"$out.tmp",$launcher -ErrorAction SilentlyContinue
            }
            """.formatted(name, launcher, encode(worker));
        return "powershell.exe -NoProfile -NonInteractive -EncodedCommand " + encode(task);
    }

    private static void runWord(JsonNode config, JsonNode route, String command) throws IOException {
        Path pins = TerminalService.pinnedHosts(config);
        try {
            List<String> arguments = TerminalService.command(config, route, pins, "command", "windows");
            arguments.add(command);
            String password = config.path("credentials").path(route.path("credential").asText()).path("password").asText();
            var result = ProbeEngine.run(arguments, 45, password.isEmpty() ? Map.of() : Map.of("SSHPASS", password), null);
            if (result.code() == 0) {
                for (String line : result.text().lines().toList()) {
                    if (line.startsWith("AGENTORCH_WORD:")) {
                        System.out.println(JSON.readTree(Base64.getDecoder().decode(line.substring(15))));
                        return;
                    }
                }
            }
            throw new IOException("Word did not confirm the operation. Inspect the document before retrying.");
        } finally {
            Files.deleteIfExists(pins);
        }
    }
}
