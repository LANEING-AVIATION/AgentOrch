package agentorch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static agentorch.ProbeEngine.s;

/** Validate the two private documents together before publishing either one. */
final class Registry {
    static final ObjectMapper JSON=new ObjectMapper();
    final ObjectNode config,info;
    final Path directory;
    final ObjectNode machines;

    Registry(Path directory,JsonNode config,JsonNode info) {
        this.directory=directory;
        this.config=config.deepCopy();
        this.info=info.deepCopy();
        this.machines=(ObjectNode)this.info.path("machines");
    }

    JsonNode table(String name) {
        return (List.of("machines","clusters","subnets","network_links","projects").contains(name)?info:config).path(name);
    }

    private static void require(boolean condition,String message) throws IOException {
        if(!condition)throw new IOException(message);
    }

    private static Iterable<java.util.Map.Entry<String,JsonNode>> fields(JsonNode object){
        return object::fields;
    }

    void validate() throws IOException {
        ObjectNode index=JSON.createObjectNode();
        for(var member:fields(machines)) {
            String id=member.getKey();
            JsonNode node=member.getValue();
            boolean wsl=node.has("wsl");
            require(wsl||id.matches("(?:[0-9a-f]{2}:){5}[0-9a-f]{2}"),"Invalid primary MAC");
            require(!node.has("platform")||List.of("windows","linux").contains(s(node,"platform")),"Invalid platform");
            for(JsonNode os:node.path("operating_systems"))require(List.of("windows","linux").contains(os.asText()),"Invalid OS");
            for(JsonNode alias:node.path("aliases")) {
                String value=s(alias,"value").toLowerCase(java.util.Locale.ROOT);
                require(!value.isBlank()&&!index.has(value),"Duplicate or empty alias");
                if(s(alias,"type").equals("mac"))require(value.matches("(?:[0-9a-f]{2}:){5}[0-9a-f]{2}"),"Invalid MAC");
                index.put(value,id);
            }
            require(wsl||s(index,id).equals(id),"Primary MAC missing from aliases");
            for(JsonNode project:node.path("projects"))require(info.path("projects").has(project.asText()),"Unknown project");
            if(node.has("cluster"))require(info.path("clusters").has(s(node,"cluster")),"Unknown cluster");
            Set<String> ancestors=new HashSet<>();
            JsonNode cursor=node;
            while(cursor.has("parent")) {
                String parent=s(cursor,"parent");
                require(machines.has(parent)&&ancestors.add(parent),"Invalid VM ancestry");
                cursor=machines.path(parent);
            }
            if(wsl) {
                String distribution=s(node.path("wsl"),"distribution");
                require(s(node,"platform").equals("linux")&&s(node,"virtualization").equals("wsl2")
                        &&id.equals("wsl:"+s(node,"parent")+":"+distribution.toLowerCase(java.util.Locale.ROOT)),"Invalid WSL identity");
                Guest.command(node.path("wsl"));
            }
        }
        require(index.equals(info.path("mac_index")),"MAC index mismatch");
        for(JsonNode cluster:info.path("clusters")) {
            require(machines.has(s(cluster,"manager")),"Missing cluster manager");
            for(JsonNode member:cluster.path("members"))require(machines.has(member.asText()),"Unknown cluster member");
        }
        for(JsonNode subnet:info.path("subnets")) {
            for(JsonNode member:subnet.path("members"))require(machines.has(member.asText()),"Unknown subnet member");
            Set<String> parents=new HashSet<>();
            while(subnet.has("parent")){
                String parent=s(subnet,"parent");
                require(info.path("subnets").has(parent)&&parents.add(parent),"Invalid subnet ancestry");
                subnet=info.path("subnets").path(parent);
            }
        }
        Set<String> routes=new HashSet<>();
        for(JsonNode route:config.path("routes")) {
            require(!s(route,"id").isBlank()&&routes.add(s(route,"id")),"Invalid route ID");
            require(machines.has(s(route,"target")),"Unknown route target");
            if(route.has("credential"))require(config.path("credentials").has(s(route,"credential")),"Unknown credential");
            if(route.has("host_key"))require(config.path("host_keys").has(s(route,"host_key")),"Unknown host key");
            if(route.has("port"))RelayProfile.port(route.path("port"));
            for(JsonNode hop:route.path("via"))require(machines.has(hop.asText()),"Unknown relay");
        }
        for(JsonNode route:config.path("routes")) {
            if(route.path("probe").has("proxy_route"))require(routes.contains(s(route.path("probe"),"proxy_route")),"Unknown proxy");
        }
        Set<String> elements=new HashSet<>();
        for(JsonNode element:config.path("elements")){
            require(!s(element,"id").isBlank()&&elements.add(s(element,"id")),"Invalid element ID");
            String source=s(index,s(element,"source_mac"));
            require(machines.has(source)&&machines.has(s(element,"target"))&&!source.equals(s(element,"target")),"Invalid element endpoints");
            require(List.of("ssh","winrm").contains(s(element,"protocol")),"Invalid element protocol");
            RelayProfile.port(element.path("port"));
        }
        for(JsonNode link:info.path("network_links"))
            require(machines.has(s(link,"from"))&&machines.has(s(link,"to")),"Invalid network link");
        for(var entry:fields(config.path("rdp_sessions"))) {
            require(machines.has(entry.getKey()),"Unknown RDP node");
            for(JsonNode candidate:entry.getValue().path("candidates"))
                if(candidate.has("access_route"))require(routes.contains(s(candidate,"access_route")),"Unknown RDP route");
        }
        new SshAccess(config,info);
    }

    void save() throws IOException {
        ObjectNode index=info.putObject("mac_index");
        ObjectNode nodes=config.with("nodes");
        for(var member:fields(machines)) {
            String id=member.getKey();
            JsonNode machine=member.getValue();
            for(JsonNode alias:machine.path("aliases"))index.put(s(alias,"value").toLowerCase(java.util.Locale.ROOT),id);
            ObjectNode node=nodes.with(id);
            node.put("kind",machine.has("parent")?"virtual_machine":"computer");
            for(String key:List.of("platform","operating_systems","parent")){
                if(machine.has(key))node.set(key,machine.path(key));else node.remove(key);
            }
        }
        var names=nodes.fieldNames();
        while(names.hasNext()){
            String key=names.next();
            if(key.startsWith("cluster:")?!info.path("clusters").has(key.substring(8)):!machines.has(key))names.remove();
        }
        for(var cluster:fields(info.path("clusters")))nodes.with("cluster:"+cluster.getKey()).put("kind","cluster");
        validate();
        Path first=directory.resolve("AgentOrch.json"),second=directory.resolve("AgentOrchInfo.json");
        byte[] original=Files.readAllBytes(first);
        Path a=stage(config),b=null;
        try {
            b=stage(info);
            Files.move(a,first,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            try {Files.move(b,second,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
            catch(IOException failure){Files.write(first,original);throw failure;}
        } finally {
            Files.deleteIfExists(a);
            if(b!=null)Files.deleteIfExists(b);
        }
    }

    private Path stage(JsonNode document) throws IOException {
        Path file=Files.createTempFile(directory,".agentorch-", ".json",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try {
            JSON.writerWithDefaultPrettyPrinter().writeValue(file.toFile(),document);
            return file;
        }catch(IOException failure){Files.deleteIfExists(file);throw failure;}
    }
}
