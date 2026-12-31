package agentorch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static agentorch.ProbeEngine.s;

final class Enrollment {
    private static String mac(String value) {
        return value.strip().toLowerCase(java.util.Locale.ROOT).replace('-',':');
    }

    static String execute(Registry registry,JsonNode route,String command) throws IOException {
        Path pins=TerminalService.pinnedHosts(registry.config);
        try {
            var args=SshRoute.command(registry.config,route,pins,"command");
            args.add(command);
            String password=s(registry.config.path("credentials").path(s(route,"credential")),"password");
            var output=ProbeEngine.run(args,15,password.isEmpty()?Map.of():Map.of("SSHPASS",password),null);
            if(output.code()!=0)throw new IOException("SSH command failed");
            return output.text();
        }finally{Files.deleteIfExists(pins);}
    }

    static void add(Registry registry,String adapter,String ip,Manage menu) throws IOException {
        String source=s(registry.info.path("mac_index"),mac(adapter));
        if(source.isEmpty())throw new IOException("Unknown source adapter");
        if(!ip.matches("[0-9]{1,3}(?:\\.[0-9]{1,3}){3}"))throw new IOException("Expected an IPv4 address");
        var address=java.net.InetAddress.getByName(ip);
        if(address.isLoopbackAddress()||address.isMulticastAddress()||address.isAnyLocalAddress())
            throw new IOException("Invalid target address");
        String user=menu.ask("目标 SSH 用户");
        String portText=menu.ask("SSH 端口 [22]");
        int port=portText.isBlank()?22:RelayProfile.port(com.fasterxml.jackson.databind.node.TextNode.valueOf(portText));
        String id=UUID.randomUUID().toString();
        ObjectNode route=Registry.JSON.createObjectNode().put("id",id).put("protocol","ssh")
                .put("endpoint",ip).put("port",port).put("username",user).put("host_key",id).put("credential",id);
        if(!s(registry.machines.path(source),"name").equals("local")){
            var access=new SshAccess(registry.config,registry.info);
            var candidates=access.reachable(access.candidates(source,null));
            if(candidates.isEmpty())throw new IOException("No authenticated source route");
            JsonNode hop=candidates.getFirst();
            var via=route.putArray("via");
            for(JsonNode item:hop.path("via"))via.add(item);
            via.add(source);
            route.putObject("probe").put("proxy_route",s(hop,"id"));
        }
        var auth=registry.config.with("credentials").putObject(id);
        String key=menu.ask("本机私钥路径（留空使用密码）");
        if(key.isEmpty()){
            if(System.console()==null)throw new IOException("Password requires a terminal");
            auth.put("username",user).put("password",new String(System.console().readPassword("SSH 密码 ")));
        }else auth.put("identity_file",Path.of(key).toAbsolutePath().toString());
        String publicKey=menu.ask("粘贴已核实的目标 SSH 主机公钥（算法和公钥）");
        String[] parts=publicKey.split("\\s+");
        if(parts.length<2||!parts[0].matches("[A-Za-z0-9@._+-]+")||!parts[1].matches("[A-Za-z0-9+/]+=*"))
            throw new IOException("Invalid host key");
        registry.config.with("host_keys").putObject(id).put("alias",id).putArray("keys")
                .addObject().put("algorithm",parts[0]).put("public_key",parts[1]);
        String hostname=execute(registry,route,"hostname");
        if(!hostname.matches("[a-zA-Z0-9][a-zA-Z0-9_.-]*"))throw new IOException("Invalid hostname");
        String platform;
        String output;
        try {
            output=execute(registry,route,"uname -s && ip -o link");
            if(!output.startsWith("Linux"))throw new IOException("Unknown platform");
            platform="linux";
        }catch(IOException failure){
            String script="Get-NetAdapter | Where-Object {$_.Status -ne 'Disabled'} | ForEach-Object {$_.MacAddress}";
            output=execute(registry,route,"powershell.exe -NoProfile -EncodedCommand "+
                    Base64.getEncoder().encodeToString(script.getBytes(java.nio.charset.StandardCharsets.UTF_16LE)));
            platform="windows";
        }
        Set<String> macs=new LinkedHashSet<>();
        var found=java.util.regex.Pattern.compile("(?i)(?:[a-f0-9]{2}[:-]){5}[a-f0-9]{2}").matcher(output);
        while(found.find())if(!mac(found.group()).equals("00:00:00:00:00:00"))macs.add(mac(found.group()));
        if(macs.isEmpty())throw new IOException("No verified MAC");
        Set<String> existing=new LinkedHashSet<>();
        for(String value:macs)if(registry.info.path("mac_index").has(value))existing.add(s(registry.info.path("mac_index"),value));
        if(existing.size()>1||existing.contains(source))throw new IOException("Conflicting MAC ownership");
        String target=existing.isEmpty()?macs.iterator().next():existing.iterator().next();
        ObjectNode node=registry.machines.with(target);
        if(existing.isEmpty()){
            node.put("name",hostname).put("mnemonic",hostname).put("platform",platform);
            node.put("access_classification","public");
            node.putArray("projects");
        }
        var aliases=node.withArray("aliases");
        for(String value:macs)if(!registry.info.path("mac_index").has(value))aliases.addObject().put("type","mac").put("value",value);
        route.put("target",target).with("probe").put("expected_hostname",hostname);
        registry.config.withArray("routes").add(route);
        registry.config.withArray("elements").addObject().put("id",id).put("source_mac",mac(adapter))
                .put("target",target).put("target_ip",ip).put("protocol","ssh").put("port",port);
        if(menu.ask("已认证 "+hostname+"，登记并加入 SSH 白名单？[yes/no]").equalsIgnoreCase("yes")){
            registry.config.withArray("ssh_allowlist").addObject().put("user",user).put("host",hostname).put("target",target);
            registry.save();
            System.out.println("已保存。运行 agentorch install-ssh 刷新 OpenSSH 配置。");
        }
    }
}
