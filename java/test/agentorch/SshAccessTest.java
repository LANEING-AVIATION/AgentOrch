package agentorch;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public final class SshAccessTest {
    public static void main(String[] args) throws Exception {
        var json=new ObjectMapper();
        ObjectNode config=(ObjectNode)json.readTree(Path.of("examples/demo/AgentOrch.json").toFile());
        var info=json.readTree(Path.of("examples/demo/AgentOrchInfo.json").toFile());
        Path dir=Files.createTempDirectory("agentorch-ssh-test");
        String original="Host outside\n    Port 2222\n";
        Files.writeString(dir.resolve("config"),original);
        for(var keys:config.path("host_keys")) {
            ((ObjectNode)keys).putArray("keys").addObject().put("algorithm","ssh-ed25519").put("public_key","AAAATEST");
        }
        var access=new SshAccess(config,info);
        access.install(dir,true);
        access.install(dir,true);
        String managed=effective(dir,"dev@worker");
        assert managed.contains("proxycommand env AGENTORCH_AUTH_DIR=") : managed;
        assert managed.contains("hostkeyalias agentorch-dev@worker");
        assert !effective(dir,"other@worker").contains("proxycommand ");
        assert !effective(dir,"dev@outside").contains("proxycommand ");
        assert effective(dir,"dev@outside").contains("port 2222");
        var options=access.candidates("02:00:00:00:00:05","dev");
        assert options.size()==2;
        assert options.getFirst().path("id").asText().equals("worker-lan");
        var command=SshRoute.command(config,options.getLast(),dir.resolve("pins"),"command");
        assert command.toString().contains("127.0.0.1:22004");
        assert command.toString().contains("192.0.2.5:22");
        assert command.toString().contains("203.0.113.2");
        assert !command.toString().contains("/example/keys/worker' ");
        access.install(dir,false);
        assert Files.readString(dir.resolve("config")).equals(original);
        for(Path file:List.of(dir.resolve("config"),dir))Files.delete(file);
        System.out.println("OpenSSH allowlist and nested jump configuration passed");
    }

    private static String effective(Path dir,String destination) throws Exception {
        Process process=new ProcessBuilder("ssh","-G","-F",dir.resolve("config").toString(),destination)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        String output=new String(process.getInputStream().readAllBytes());
        if(process.waitFor()!=0)throw new AssertionError("OpenSSH rejected the configuration");
        return output;
    }
}
