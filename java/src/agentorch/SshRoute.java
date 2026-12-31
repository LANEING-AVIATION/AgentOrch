package agentorch;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static agentorch.ProbeEngine.s;

/** Resolve registered SSH hops without forwarding any target identity to a jump host. */
final class SshRoute {
    private SshRoute() {}

    static String user(JsonNode config, JsonNode route) {
        JsonNode credential=config.path("credentials").path(s(route,"credential"));
        if (!s(credential,"password").isEmpty())return credential.path("username").asText(s(route,"username"));
        return route.path("probe").path("username").asText(s(route,"username"));
    }

    static String endpoint(JsonNode route) {
        return route.path("probe").path("endpoint").asText(s(route,"endpoint"));
    }

    static JsonNode jump(JsonNode config, JsonNode route) throws IOException {
        String proxy=s(route.path("probe"),"proxy_route");
        JsonNode via=route.path("via");
        if (proxy.isEmpty() && via.isEmpty())return null;
        String target=via.path(0).asText();
        for (JsonNode hop:config.path("routes")) {
            if (!s(hop,"protocol").equals("ssh") || hop.path("probe").path("identity_only").asBoolean()
                    || hop.path("disabled").asBoolean())continue;
            if (!proxy.isEmpty() && proxy.equals(s(hop,"id")))return hop;
            if (proxy.isEmpty() && target.equals(s(hop,"target")) && hop.path("via").isEmpty()
                    && s(hop.path("probe"),"proxy_route").isEmpty())return hop;
        }
        throw new IOException("Missing registered SSH jump route");
    }

    private static String quote(String value) throws IOException {
        if (value.contains("%") || value.contains("\n") || value.contains("\r"))
            throw new IOException("Invalid SSH parameter");
        return "'"+value.replace("'","'\"'\"'")+"'";
    }

    static String destination(JsonNode route) throws IOException {
        String target=route.path("probe").path("proxy_endpoint").asText("%h:%p")
                .replace("%h",endpoint(route)).replace("%p",route.path("port").asText("22"));
        if (!target.matches("[a-zA-Z0-9_.:-]+:[0-9]{1,5}"))throw new IOException("Invalid SSH forwarding endpoint");
        return target;
    }

    static List<String> command(JsonNode config,JsonNode route,Path pins,String mode) throws IOException {
        return command(config,route,pins,mode,new HashSet<>());
    }

    private static List<String> command(JsonNode config,JsonNode route,Path pins,String mode,Set<String> seen)
            throws IOException {
        if(!seen.add(s(route,"id")) || seen.size()>16)throw new IOException("SSH proxy cycle");
        JsonNode credential=config.path("credentials").path(s(route,"credential"));
        JsonNode pin=config.path("host_keys").path(s(route,"host_key"));
        String key=s(credential,"identity_file"),password=s(credential,"password");
        boolean probeOnly=route.path("probe").path("identity_only").asBoolean();
        if(pin.path("keys").isEmpty())throw new IOException("Missing pinned host identity");
        List<String> args=new ArrayList<>();
        if(!password.isEmpty()&&!probeOnly) {
            String helper=System.getProperty("agentorch.sshpass","");
            if(!java.nio.file.Files.isExecutable(Path.of(helper)))throw new IOException("Password SSH adapter unavailable");
            args.addAll(List.of(helper,"-e"));
        }
        args.addAll(List.of("ssh","-F","/dev/null",mode.equals("terminal")?"-tt":"-T","-p",
                Integer.toString(route.path("port").asInt(22)),"-o","StrictHostKeyChecking=yes",
                "-o","UserKnownHostsFile="+pins,"-o","GlobalKnownHostsFile=/dev/null",
                "-o","ForwardAgent=no","-o","ConnectTimeout=4","-o","ConnectionAttempts=1",
                "-o","ServerAliveInterval=15","-o","ServerAliveCountMax=2",
                "-o","BatchMode="+(password.isEmpty()||probeOnly?"yes":"no")));
        if(!key.isEmpty())args.addAll(List.of("-i",key,"-o","IdentitiesOnly=yes"));
        if(probeOnly)args.addAll(List.of("-o","PreferredAuthentications=none"));
        String alias=route.path("probe").path("host_key_alias").asText(s(pin,"alias"));
        if(!alias.isEmpty())args.addAll(List.of("-o","HostKeyAlias="+alias));
        JsonNode hop=jump(config,route);
        if(hop!=null) {
            JsonNode jumpAuth=config.path("credentials").path(s(hop,"credential"));
            if(s(jumpAuth,"identity_file").isEmpty()||!s(jumpAuth,"password").isEmpty())
                throw new IOException("Nested SSH jumps require a dedicated key");
            List<String> proxy=command(config,hop,pins,"forward",seen);
            proxy.addAll(proxy.size()-1,List.of("-W",destination(route)));
            List<String> quoted=new ArrayList<>();
            for(String arg:proxy)quoted.add(quote(arg));
            args.addAll(List.of("-o","ProxyCommand="+String.join(" ",quoted)));
        }
        String host=endpoint(route),user=user(config,route);
        if(!host.matches("[a-zA-Z0-9][a-zA-Z0-9_.:-]*") || !user.matches("[a-zA-Z0-9_][a-zA-Z0-9_.-]*"))
            throw new IOException("Invalid SSH host or account");
        args.add(user+"@"+host);
        return args;
    }
}
