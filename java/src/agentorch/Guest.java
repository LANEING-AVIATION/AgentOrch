package agentorch;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import static agentorch.ProbeEngine.s;

final class Guest {
    static String command(JsonNode entry) throws IOException {
        String distribution=s(entry,"distribution"),user=s(entry,"user");
        if(!distribution.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}")||!user.matches("[A-Za-z_][A-Za-z0-9_.-]*"))
            throw new IOException("Invalid distribution or Linux account");
        return "wsl.exe --distribution "+distribution+" --user "+user+" --exec /bin/bash";
    }

    static void register(Registry registry,Manage menu) throws IOException {
        String parent=s(registry.info.path("mac_index"),menu.ask("Windows 宿主 MAC").toLowerCase().replace('-',':'));
        if(!s(registry.machines.path(parent),"platform").equals("windows"))throw new IOException("Expected Windows host");
        var entry=Registry.JSON.createObjectNode().put("distribution",menu.ask("发行版名称")).put("user",menu.ask("Linux 用户"));
        String command=command(entry);
        var access=new SshAccess(registry.config,registry.info);
        var routes=access.reachable(access.candidates(parent,null));
        if(routes.isEmpty())throw new IOException("No authenticated host route");
        String result=Enrollment.execute(registry,routes.getFirst(),command+" -c \"uname -r; id -un; cat /sys/class/net/eth0/address\"");
        var lines=result.lines().toList();
        if(lines.size()!=3||!lines.getFirst().toLowerCase().contains("wsl2")||!lines.get(1).equals(s(entry,"user")))
            throw new IOException("WSL 2 verification failed");
        String id="wsl:"+parent+":"+s(entry,"distribution").toLowerCase(java.util.Locale.ROOT);
        String mac=lines.get(2).toLowerCase(java.util.Locale.ROOT);
        String owner=s(registry.info.path("mac_index"),mac);
        if(!owner.isEmpty()&&!owner.equals(parent)&&!owner.equals(id))throw new IOException("Conflicting WSL MAC");
        var node=registry.machines.with(id);
        if(!node.has("name")){
            node.put("name",s(entry,"distribution")).put("mnemonic",s(entry,"distribution"));
            node.put("virtualization","wsl2").put("platform","linux").put("parent",parent);
            node.put("access_classification",s(registry.machines.path(parent),"access_classification"));
            node.putArray("projects");
            node.putArray("aliases");
        }
        if(owner.isEmpty())node.withArray("aliases").addObject().put("type","mac").put("value",mac);
        node.set("wsl",entry);
        if(menu.ask("登记 "+id+"？[yes/no]").equalsIgnoreCase("yes"))registry.save();
    }

    static void open(Registry registry,String id) throws IOException {
        JsonNode node=registry.machines.path(id);
        if(!node.has("wsl"))throw new IOException("Unknown WSL node");
        SshAccess access=new SshAccess(registry.config,registry.info);
        var options=access.reachable(access.candidates(s(node,"parent"),null));
        if(options.isEmpty())throw new IOException("No authenticated Windows host route");
        JsonNode route=options.getFirst();
        Path pins=TerminalService.pinnedHosts(registry.config);
        try {
            var args=SshRoute.command(registry.config,route,pins,"terminal");
            args.add(command(node.path("wsl"))+" -i");
            var process=new ProcessBuilder(args).inheritIO();
            String password=s(registry.config.path("credentials").path(s(route,"credential")),"password");
            if(!password.isEmpty())process.environment().put("SSHPASS",password);
            if(process.start().waitFor()!=0)throw new IOException("WSL connection failed");
        }catch(InterruptedException error){
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted",error);
        }finally{Files.deleteIfExists(pins);}
    }
}
