package agentorch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class RelayProfile {
    private static String value(JsonNode node,String field) throws IOException {
        String value=node.path(field).asText();
        if(value.isBlank()||value.chars().anyMatch(Character::isISOControl))
            throw new IOException("Invalid "+field);
        return value;
    }

    static int port(JsonNode node) throws IOException {
        int port=node.asInt(-1);
        if(port<1||port>65535)throw new IOException("Invalid port");
        return port;
    }

    static String compile(JsonNode profile) throws IOException {
        String engine=profile.path("engine").asText("openssh");
        if(!List.of("openssh","plink").contains(engine))throw new IOException("Unknown relay engine");
        StringBuilder output=new StringBuilder("engine="+engine+"\n");
        output.append("executable="+value(profile,profile.has("executable")?"executable":"ssh")+"\n");
        for(String key:List.of("host","user","identity_file",engine.equals("openssh")?"known_hosts_file":"host_key_fingerprint"))
            output.append(key+"="+value(profile,key)+"\n");
        for(String key:List.of("port","alive_interval","alive_failures"))
            output.append(key+"="+(profile.has(key)?port(profile.path(key)):key.equals("port")?22:key.equals("alive_interval")?30:3)+"\n");
        if(profile.has("host_key_algorithms"))output.append("host_key_algorithms="+value(profile,"host_key_algorithms")+"\n");
        for(JsonNode alias:profile.path("source_interfaces")){
            if(!engine.equals("openssh")||alias.asText().isBlank()||alias.asText().chars().anyMatch(Character::isISOControl))
                throw new IOException("Invalid source interface");
            output.append("source_interface="+alias.asText()+"\n");
        }
        Set<String> listeners=new HashSet<>();
        for(JsonNode forward:profile.path("forwards")) {
            String direction=forward.path("direction").asText("remote");
            if(!List.of("local","remote").contains(direction))throw new IOException("Invalid direction");
            String bind=forward.path("bind").asText();
            String target=forward.path("target_host").asText();
            int listen,port;
            if(forward.isTextual()){
                String[] fields=forward.asText().split(":");
                if(fields.length!=4)throw new IOException("Invalid forward");
                bind=fields[0];target=fields[2];
                listen=port(com.fasterxml.jackson.databind.node.TextNode.valueOf(fields[1]));
                port=port(com.fasterxml.jackson.databind.node.TextNode.valueOf(fields[3]));
            }else{
                listen=port(forward.path(forward.has("listen_port")?"listen_port":"remote_port"));
                port=port(forward.path("target_port"));
            }
            if(!bind.equals("127.0.0.1")||!target.matches("[A-Za-z0-9_.-]+")||!listeners.add(direction+listen))
                throw new IOException("Invalid or duplicate loopback listener");
            output.append("forward="+(direction.equals("local")?"L":"R")+"|"+bind+":"+listen+":"+target+":"+port+"\n");
        }
        if(listeners.isEmpty())throw new IOException("No forwards");
        return output.toString();
    }

    static void run(String input,String output) throws IOException {
        var profile=new ObjectMapper().readTree(Path.of(input).toFile());
        Files.writeString(Path.of(output),compile(profile));
    }
}
