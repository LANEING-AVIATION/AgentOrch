package agentorch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Executors;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** Controller-side, borderless FreeRDP launcher. Credentials never enter argv. */
final class RdpService {
    private static final ObjectMapper JSON=new ObjectMapper();
    private final Map<String,Process> sessions=new ConcurrentHashMap<>();
    private final Map<String,Process> tunnels=new ConcurrentHashMap<>();

    private static String s(JsonNode node,String key) {return node.path(key).asText("");}
    private static Iterable<JsonNode> items(JsonNode node) {return node.isArray()?node:List.of();}
    private static int freePort() throws IOException {
        try (ServerSocket socket=new ServerSocket(0,1,java.net.InetAddress.getLoopbackAddress())) {return socket.getLocalPort();}
    }
    private static boolean reachable(String host,int port) {
        try(Socket socket=new Socket()) {
            socket.connect(new InetSocketAddress(host,port),1000);return true;
        }catch(IOException error){return false;}
    }
    private static JsonNode route(JsonNode config,String id) {
        for(JsonNode item:items(config.path("routes")))if(s(item,"id").equals(id))return item;
        return JSON.createObjectNode();
    }

    private static Process tunnel(JsonNode config,JsonNode candidate,JsonNode access,int localPort) throws IOException {
        JsonNode credential=config.path("credentials").path(s(access,"credential"));
        Path pins=TerminalService.pinnedHosts(config);
        Process process;
        try {
            List<String> command=TerminalService.command(config,access,pins,"forward","windows");
            command.addAll(command.size()-1,List.of("-N","-o","ExitOnForwardFailure=yes",
                "-L","127.0.0.1:"+localPort+":"+s(candidate,"endpoint")+":"+candidate.path("port").asInt(3389)));
            ProcessBuilder builder=new ProcessBuilder(command);
            String password=s(credential,"password");
            if(!password.isEmpty())builder.environment().put("SSHPASS",password);
            process=builder.redirectInput(ProcessBuilder.Redirect.from(Path.of("/dev/null").toFile()))
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        } catch(IOException error) {
            Files.deleteIfExists(pins);
            throw error;
        }
        process.onExit().thenRun(()->{try{Files.deleteIfExists(pins);}catch(IOException ignored){}});
        for(int i=0;i<25;i++) {
            if(!process.isAlive())break;
            if(reachable("127.0.0.1",localPort)&&!Thread.currentThread().isInterrupted())return process;
            try{Thread.sleep(150);}catch(InterruptedException error){Thread.currentThread().interrupt();break;}
        }
        process.destroy();throw new IOException("SSH display tunnel did not start");
    }

    static List<JsonNode> candidates(JsonNode config,JsonNode info,String node) {
        List<JsonNode> result=new ArrayList<>();
        JsonNode profile=config.path("rdp_sessions").path(node);
        JsonNode machine=info.path("machines").path(node);
        if(!profile.isObject()||!s(machine,"platform").equals("windows"))return result;
        var registered=new java.util.HashSet<String>();
        for(JsonNode candidate:items(profile.path("candidates"))) {
            result.add(candidate);
            registered.add(s(candidate,"access_route"));
        }
        for(JsonNode route:items(config.path("routes"))) {
            String id=s(route,"id");
            if(!s(route,"target").equals(node)||!s(route,"protocol").equals("ssh")||
                route.path("probe").path("identity_only").asBoolean()||registered.contains(id))continue;
            JsonNode credential=config.path("credentials").path(s(route,"credential"));
            if(!config.path("host_keys").has(s(route,"host_key"))||
                (s(credential,"password").isEmpty()&&s(credential,"identity_file").isEmpty()))continue;
            ObjectNode candidate=JSON.createObjectNode();
            candidate.put("access_route",id);
            candidate.put("endpoint","127.0.0.1");
            candidate.put("port",profile.path("desktop_port").asInt(3389));
            result.add(candidate);
        }
        return result;
    }

    private record Attempt(boolean direct,Candidate candidate) {}
    private record Candidate(String host,int port,Process tunnel) {}

    private static Candidate prepare(JsonNode config,JsonNode info,JsonNode candidate) {
        String accessId=s(candidate,"access_route");
        if(accessId.isEmpty()) {
            if(!directAvailable(info,candidate))return null;
            return new Candidate(s(candidate,"endpoint"),candidate.path("port").asInt(3389),null);
        }
        JsonNode access=route(config,accessId);
        if(!s(access,"protocol").equals("ssh"))return null;
        try {
            int port=freePort();
            return new Candidate("127.0.0.1",port,tunnel(config,candidate,access,port));
        }catch(IOException error){return null;}
    }
    static boolean transportAvailable(JsonNode config,JsonNode info,JsonNode candidate) {
        String accessId=s(candidate,"access_route");
        if(accessId.isEmpty())return directAvailable(info,candidate);
        JsonNode access=route(config,accessId);
        if(!s(access,"protocol").equals("ssh"))return false;
        try {
            int localPort=freePort();Process process=tunnel(config,candidate,access,localPort);
            process.destroy();return true;
        }catch(IOException error){return false;}
    }
    private static boolean directAvailable(JsonNode info,JsonNode candidate) {
        String host=s(candidate,"endpoint");
        int port=candidate.path("port").asInt(3389);
        if(candidate.path("same_subnet_required").asBoolean(false)&&!LocalNetwork.sameSubnet(host))return false;
        return !"overlay".equals(ProbeEngine.pathKind(info,host,port))&&reachable(host,port);
    }

    private static List<String> command(JsonNode profile,String id,String username,Candidate candidate) {
        List<String> args=new ArrayList<>(List.of("xfreerdp","/v:"+candidate.host+":"+candidate.port,
            "/u:"+username,"/from-stdin:force","/cert:"+profile.path("certificate").asText("tofu"),
            "/size:1600x1024","/audio-mode:2","+clipboard","-decorations",
            "/t:AgentOrch-"+id.substring(Math.max(0,id.length()-8))));
        if(s(profile,"graphics").equals("legacy"))args.addAll(List.of("/bpp:24","/sec:"+
            profile.path("security").asText("rdp")));
        else args.addAll(List.of("/bpp:32","/gfx","/gdi:hw","/network:lan"));
        return args;
    }

    private static boolean authenticate(List<String> base,String password) {
        List<String> args=new ArrayList<>(base);args.add("/auth-only");
        try {
                ProcessBuilder builder=new ProcessBuilder(args);
                builder.environment().put("DISPLAY",":0");
                Process process=builder.redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
                try(var out=process.getOutputStream()) {out.write((password+"\n").getBytes(StandardCharsets.UTF_8));}
                if(process.waitFor(8,TimeUnit.SECONDS)&&process.exitValue()==0)return true;
                process.destroyForcibly();
        } catch(Exception ignored) {}
        return false;
    }

    private static void confirmEmptyLogin(Process client) {
        Thread.ofVirtual().start(()->{
            for(int i=0;i<30&&client.isAlive();i++) {
                try {
                    Process search=new ProcessBuilder("xdotool","search","--onlyvisible","--pid",Long.toString(client.pid())).start();
                    String window=new String(search.getInputStream().readAllBytes(),StandardCharsets.UTF_8).trim();
                    if(!window.isEmpty()) {
                        String id=window.split("\\s+")[0];Thread.sleep(2000);
                        new ProcessBuilder("xdotool","windowactivate",id).start().waitFor(2,TimeUnit.SECONDS);
                        new ProcessBuilder("xdotool","key","--window",id,"Return").start().waitFor(2,TimeUnit.SECONDS);
                        return;
                    }
                    Thread.sleep(300);
                }catch(Exception error){return;}
            }
        });
    }

    private static ObjectNode reuse(String id,long pid) throws IOException {
        try {
            Process activate=new ProcessBuilder("xdotool","search","--onlyvisible","--pid",
                Long.toString(pid),"windowactivate").redirectErrorStream(true).start();
            if(!activate.waitFor(3,TimeUnit.SECONDS)){
                activate.destroyForcibly();
                throw new IOException("RDP window activation timed out");
            }
            if(activate.exitValue()!=0)throw new IOException("RDP client has no visible window");
            return result(id,pid,true);
        }catch(InterruptedException error){
            Thread.currentThread().interrupt();
            throw new IOException("RDP activation interrupted",error);
        }
    }

    synchronized ObjectNode launch(String id,JsonNode config,JsonNode info,String requestedRoute) throws IOException {
        Process prior=sessions.get(id);
        if(prior!=null&&prior.isAlive())return reuse(id,prior.pid());
        String title="AgentOrch-"+id.substring(Math.max(0,id.length()-8));
        for(ProcessHandle handle:ProcessHandle.allProcesses().toList()) {
            String line=handle.info().commandLine().orElse("");
            if(handle.isAlive()&&line.contains("xfreerdp")&&line.contains("/t:"+title))
                return reuse(id,handle.pid());
        }
        JsonNode profile=config.path("rdp_sessions").path(id);
        if(candidates(config,info,id).isEmpty())throw new IOException("No Windows RDP profile for this node");
        String username=s(profile,"username");
        if(username.startsWith("credential:"))
            username=s(config.path("credentials").path(username.substring(11)),"username");
        if(username.isEmpty())throw new IOException("RDP username is missing");
        String mode=s(profile,"password_mode"),password;
        if(mode.equals("empty"))password="";
        else if(mode.startsWith("credential:")) {
            password=s(config.path("credentials").path(mode.substring(11)),"password");
            if(password.isEmpty())throw new IOException("RDP credential is missing");
        }else if(mode.equals("prompt")) {
            try {
                ProcessBuilder prompt=new ProcessBuilder("zenity","--password","--title=RDP password");
                prompt.environment().put("DISPLAY",":0");
                Process dialog=prompt.start();
                byte[] bytes=dialog.getInputStream().readNBytes(4096);
                if(!dialog.waitFor(120,TimeUnit.SECONDS)||dialog.exitValue()!=0)
                    throw new IOException("RDP password entry cancelled");
                password=new String(bytes,StandardCharsets.UTF_8).stripTrailing();
            }catch(InterruptedException error){Thread.currentThread().interrupt();throw new IOException("RDP password entry interrupted",error);}
        }else throw new IOException("Unsupported RDP password mode");
        List<Candidate> prepared=new ArrayList<>();
        Candidate selected=null;
        var workers=Executors.newVirtualThreadPerTaskExecutor();
        try {
            var completed=new ExecutorCompletionService<Attempt>(workers);
            int pending=0;
            int direct=0;
            for(JsonNode candidate:candidates(config,info,id)) {
                String accessId=s(candidate,"access_route");
                if(!requestedRoute.isEmpty()&&!requestedRoute.equals(accessId))continue;
                if(accessId.isEmpty())direct++;
                completed.submit(()->{
                    Candidate preparedCandidate=prepare(config,info,candidate);
                    if(preparedCandidate!=null&&preparedCandidate.tunnel!=null){
                        synchronized(prepared){
                            if(workers.isShutdown())preparedCandidate.tunnel.destroy();
                            else prepared.add(preparedCandidate);
                        }
                    }
                    return new Attempt(accessId.isEmpty(),preparedCandidate);
                });
                pending++;
            }
            List<Candidate> deferred=new ArrayList<>();
            while(pending-->0&&selected==null) {
                Attempt attempt=completed.take().get();
                Candidate candidate=attempt.candidate();
                if(attempt.direct())direct--;


                if(candidate!=null&&candidate.tunnel==null) {
                    if(authenticate(command(profile,id,username,candidate),password))selected=candidate;
                }else if(candidate!=null)deferred.add(candidate);
                if(direct==0&&selected==null) {
                    for(Candidate relay:deferred) {
                        if(authenticate(command(profile,id,username,relay),password)){
                            selected=relay;
                            break;
                        }
                    }
                    deferred.clear();
                }
            }
        }catch(InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IOException("RDP selection interrupted",error);
        }catch(java.util.concurrent.ExecutionException error) {
            throw new IOException("RDP path check failed",error);
        }finally {
            workers.shutdownNow();
            synchronized(prepared){
                for(Candidate candidate:prepared)if(candidate!=selected)candidate.tunnel.destroy();
            }
        }
        if(selected==null)throw new IOException("No RDP path passed authentication");
        Path logDir=Path.of(System.getenv().getOrDefault("XDG_RUNTIME_DIR","/tmp"),"agentorch-rdp");
        Files.createDirectories(logDir);
        ProcessBuilder builder=new ProcessBuilder(command(profile,id,username,selected));
        builder.environment().put("DISPLAY",":0");
        builder.redirectOutput(ProcessBuilder.Redirect.appendTo(logDir.resolve("freerdp-java.log").toFile()));
        builder.redirectErrorStream(true);
        Process client=builder.start();
        try(var out=client.getOutputStream()){out.write((password+"\n").getBytes(StandardCharsets.UTF_8));}
        sessions.put(id,client);
        if(selected.tunnel!=null)tunnels.put(id,selected.tunnel);
        if(profile.path("confirm_empty_login").asBoolean()&&mode.equals("empty"))confirmEmptyLogin(client);
        Process keep=selected.tunnel;
        Thread.ofVirtual().start(()->{
            try{client.waitFor();}catch(InterruptedException error){Thread.currentThread().interrupt();}
            if(keep!=null) {keep.destroy();tunnels.remove(id,keep);}
            sessions.remove(id,client);
        });
        return result(id,client.pid(),false);
    }

    private static ObjectNode result(String id,long pid,boolean existing) {
        ObjectNode result=JSON.createObjectNode();result.put("node",id);
        result.put("client_pid",pid);if(existing)result.put("already_running",true);return result;
    }
}
