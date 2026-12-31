package agentorch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static agentorch.ProbeEngine.s;

/** OpenSSH owns the final login. The proxy carries only the target SSH byte stream. */
final class SshAccess {
    private final JsonNode config;
    private final JsonNode info;
    private final Map<String,JsonNode> routes = new LinkedHashMap<>();
    private final Map<String,JsonNode> allowlist = new LinkedHashMap<>();

    SshAccess(JsonNode config, JsonNode info) throws IOException {
        this.config = config;
        this.info = info;
        for (JsonNode route : config.path("routes")) {
            if (routes.putIfAbsent(s(route,"id"),route) != null) throw new IOException("Duplicate route ID");
        }
        for (JsonNode entry : config.path("ssh_allowlist")) {
            String user = s(entry,"user");
            String host = s(entry,"host");
            if (!user.matches("[a-zA-Z0-9_][a-zA-Z0-9_.-]*") ||
                    !host.matches("[a-zA-Z0-9][a-zA-Z0-9.-]*") ||
                    !info.path("machines").has(s(entry,"target"))) {
                throw new IOException("Invalid SSH allowlist entry");
            }
            if (allowlist.putIfAbsent(user+"@"+host.toLowerCase(java.util.Locale.ROOT),entry) != null)
                throw new IOException("Duplicate SSH allowlist entry");
        }
    }

    private String username(JsonNode route) {
        return SshRoute.user(config,route);
    }

    List<JsonNode> candidates(String target, String user) {
        List<JsonNode> result = new ArrayList<>();
        for (JsonNode route:routes.values()) {
            if (!s(route,"target").equals(target) || !s(route,"protocol").equals("ssh") ||
                    route.path("probe").path("identity_only").asBoolean() ||
                    route.path("disabled").asBoolean() || !config.path("host_keys").has(s(route,"host_key"))) continue;
            if (user != null && !username(route).equals(user)) continue;
            JsonNode credential=config.path("credentials").path(s(route,"credential"));
            if (s(credential,"identity_file").isEmpty() && s(credential,"password").isEmpty()) continue;
            result.add(route);
        }
        result.sort(Comparator.comparingInt(route -> route.path("via").size()));
        return result;
    }

    private List<JsonNode> allowed(String address) throws IOException {
        JsonNode entry = allowlist.get(address);
        if (entry == null) throw new IOException("SSH target is outside the allowlist");
        List<JsonNode> options = candidates(s(entry,"target"),s(entry,"user"));
        if (options.isEmpty()) throw new IOException("No SSH login for "+address);
        String pin = s(options.getFirst(),"host_key");
        for (JsonNode route:options) {
            if (!s(route,"host_key").equals(pin)) throw new IOException("Inconsistent target pins for "+address);
        }
        return options;
    }

    private static String path(Path path) throws IOException {
        String value=path.toAbsolutePath().normalize().toString();
        if (!value.matches("/[a-zA-Z0-9_./+-]+")) throw new IOException("Unsupported SSH configuration path");
        return value;
    }

    private static void write(Path file,String text) throws IOException {
        Path temp=Files.createTempFile(file.getParent(),".agentorch-", ".tmp",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try {
            Files.writeString(temp,text);
            Files.move(temp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    void install(Path directory,boolean enable) throws IOException {
        Files.createDirectories(directory);
        Path include=directory.resolve("agentorch.conf");
        Path pins=directory.resolve("agentorch.known_hosts");
        Path main=directory.resolve("config");
        String directive="Include "+path(include);
        String current=Files.exists(main)?Files.readString(main):"";
        String rest=current.lines().filter(line->!line.strip().equals(directive))
                .collect(java.util.stream.Collectors.joining("\n"));
        if (!enable) {
            if (!current.equals(rest)) write(main,rest+"\n");
            Files.deleteIfExists(include);
            Files.deleteIfExists(pins);
            return;
        }
        if (allowlist.isEmpty()) throw new IOException("Configure ssh_allowlist before installing");
        StringBuilder rules=new StringBuilder();
        StringBuilder known=new StringBuilder();
        String executable=path(Path.of(System.getProperty("agentorch.project"),"agentorch"));
        String auth=path(Path.of(System.getProperty("agentorch.auth")));
        for (var item:allowlist.entrySet()) {
            JsonNode entry=item.getValue();
            List<JsonNode> choices=allowed(item.getKey());
            String alias="agentorch-"+item.getKey();
            JsonNode keys=config.path("host_keys").path(s(choices.getFirst(),"host_key")).path("keys");
            if (keys.isEmpty()) throw new IOException("Missing host key for "+item.getKey());
            for (JsonNode key:keys) {
                String algorithm=s(key,"algorithm"), publicKey=s(key,"public_key");
                if (!algorithm.matches("[a-zA-Z0-9@._+-]+") || !publicKey.matches("[A-Za-z0-9+/]+=*"))
                    throw new IOException("Invalid SSH host key");
                known.append(alias+" "+algorithm+" "+publicKey+"\n");
            }
            rules.append("Match originalhost "+s(entry,"host")+" user "+s(entry,"user")+"\n");
            rules.append("    ProxyCommand env AGENTORCH_AUTH_DIR="+auth+" "+executable+" proxy "+item.getKey()+"\n");
            rules.append("    HostKeyAlias "+alias+"\n    StrictHostKeyChecking yes\n");
            rules.append("    UserKnownHostsFile "+path(pins)+"\n    GlobalKnownHostsFile /dev/null\n");
            rules.append("    IdentitiesOnly yes\n    ForwardAgent no\n");
            var identities=new java.util.LinkedHashSet<String>();
            for (JsonNode route:choices) {
                String key=s(config.path("credentials").path(s(route,"credential")),"identity_file");
                if (!key.isEmpty()) identities.add(path(Path.of(key)));
            }
            if (identities.isEmpty()) rules.append("    IdentityFile none\n");
            for (String key:identities) rules.append("    IdentityFile "+key+"\n");
        }
        rules.append("Host *\n");
        write(pins,known.toString());
        write(include,rules.toString());
        write(main,directive+"\n"+rest+"\n");
    }

    List<JsonNode> reachable(List<JsonNode> options) {
        ProbeEngine engine=new ProbeEngine(config,info,JsonNodeFactory.instance.objectNode(),
                Path.of(System.getProperty("agentorch.sshpass","")));
        try {
            engine.probeTerminalRoutes(options);
            return options.stream().filter(route->"online".equals(engine.routeStatus(s(route,"id")))).toList();
        } finally {
            engine.close();
        }
    }

    void list() throws IOException {
        List<JsonNode> all=new ArrayList<>();
        for (String address:allowlist.keySet()) all.addAll(allowed(address));
        var online=reachable(all);
        for (String address:allowlist.keySet()) {
            if (allowed(address).stream().anyMatch(online::contains)) System.out.println(address);
        }
    }

    void proxy(String address) throws IOException {
        for (JsonNode route:reachable(allowed(address))) {
            JsonNode settings=route.path("probe");
            String host=settings.path("endpoint").asText(s(route,"endpoint"));
            int port=route.path("port").asInt(22);
            JsonNode jump=SshRoute.jump(config,route);
            if (jump==null) {
                try (Socket socket=new Socket()) {
                    socket.connect(new InetSocketAddress(host,port),4000);
                    Thread.ofVirtual().start(()->{
                        try {System.in.transferTo(socket.getOutputStream());socket.shutdownOutput();}
                        catch(IOException ignored){}
                    });
                    socket.getInputStream().transferTo(System.out);
                    return;
                } catch(IOException failure) {continue;}
            }
            String destination=SshRoute.destination(route);
            Path pins=TerminalService.pinnedHosts(config);
            try {
                var command=TerminalService.command(config,jump,pins,"forward","");
                command.addAll(command.size()-1,List.of("-W",destination));
                ProcessBuilder builder=new ProcessBuilder(command).inheritIO();
                String password=s(config.path("credentials").path(s(jump,"credential")),"password");
                if (!password.isEmpty())builder.environment().put("SSHPASS",password);
                Process process=builder.start();
                try {
                    if(process.waitFor()!=0)throw new IOException("SSH relay disconnected");
                    return;
                } catch(InterruptedException error) {
                    process.destroyForcibly();
                    Thread.currentThread().interrupt();
                    throw new IOException("SSH interrupted",error);
                }
            } finally {Files.deleteIfExists(pins);}
        }
        throw new IOException("No verified route for "+address);
    }
}
