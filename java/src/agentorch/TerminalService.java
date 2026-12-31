package agentorch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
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
import java.util.concurrent.ConcurrentHashMap;

/** Controller-owned SSH terminal streams. No target credential enters the dashboard API. */
final class TerminalService {
    private static final ObjectMapper JSON=new ObjectMapper();
    private final Map<String,Session> sessions=new ConcurrentHashMap<>();
    private static String s(JsonNode node,String key){return node.path(key).asText("");}
    private static Iterable<JsonNode> items(JsonNode node){return node.isArray()?node:List.of();}

    private static final class Session {
        final Process process;
        final Path pins;
        final String node,mode;
        final ByteArrayOutputStream output=new ByteArrayOutputStream();
        volatile boolean closed;
        long base=0,lastTouch=System.currentTimeMillis();
        Session(Process process,Path pins,String node,String mode){
            this.process=process;this.pins=pins;this.node=node;this.mode=mode;
            Thread.ofVirtual().start(()->{
                try(var stream=process.getInputStream()){
                    byte[] bytes=new byte[4096];int count;
                    while((count=stream.read(bytes))!=-1){
                        synchronized(this){
                            output.write(bytes,0,count);
                            if(output.size()>1024*1024){
                                byte[] all=output.toByteArray();int drop=all.length-512*1024;
                                output.reset();output.write(all,drop,all.length-drop);base+=drop;
                            }
                        }
                    }
                }catch(IOException ignored){}
                try{Files.deleteIfExists(pins);}catch(IOException ignored){}
            });
        }
        synchronized ObjectNode poll(long cursor){
            lastTouch=System.currentTimeMillis();
            byte[] bytes=output.toByteArray();long start=Math.max(base,Math.min(cursor,base+bytes.length));
            int offset=(int)(start-base),length=Math.min(32768,bytes.length-offset);
            ObjectNode result=JSON.createObjectNode();
            result.put("data",Base64.getEncoder().encodeToString(java.util.Arrays.copyOfRange(bytes,offset,offset+length)));
            result.put("cursor",start+length);result.put("alive",process.isAlive());
            result.put("mode",mode);return result;
        }
        synchronized void input(byte[] bytes)throws IOException{
            lastTouch=System.currentTimeMillis();
            process.getOutputStream().write(bytes);process.getOutputStream().flush();
        }
        void close(){
            closed=true;
            if(mode.equals("interactive")&&process.isAlive()){
                try {
                    // Release the desktop pipe before closing the SSH PTY.
                    input("exit\r".getBytes(StandardCharsets.UTF_8));
                    process.waitFor(2,java.util.concurrent.TimeUnit.SECONDS);
                }catch(IOException ignored){}catch(InterruptedException error){
                    Thread.currentThread().interrupt();
                }
            }
            process.destroy();
            try{Files.deleteIfExists(pins);}catch(IOException ignored){}
        }
    }

    static Path pinnedHosts(JsonNode config)throws IOException{
        Path file=Files.createTempFile("agentorch-terminal-hosts-",".txt");
        StringBuilder text=new StringBuilder();
        config.path("host_keys").fields().forEachRemaining(entry->{
            String alias=s(entry.getValue(),"alias");
            for(JsonNode key:items(entry.getValue().path("keys")))
                if(!alias.isEmpty()&&!s(key,"algorithm").isEmpty()&&!s(key,"public_key").isEmpty())
                    text.append(alias).append(' ').append(s(key,"algorithm")).append(' ')
                        .append(s(key,"public_key")).append('\n');
        });
        Files.writeString(file,text.toString());return file;
    }
    private static String atom(String value)throws IOException{
        if(!value.matches("[A-Za-z0-9_@./:%+\\-]+"))throw new IOException("Unsafe SSH route parameter");
        return value;
    }
    private static JsonNode route(JsonNode config,String id){
        for(JsonNode item:items(config.path("routes")))if(s(item,"id").equals(id))return item;
        return JSON.createObjectNode();
    }
    static List<String> command(JsonNode config,JsonNode route,Path pins,String mode,String platform)
        throws IOException{
        JsonNode credential=config.path("credentials").path(s(route,"credential"));
        JsonNode settings=route.path("probe");
        String password=s(credential,"password"),key=s(credential,"identity_file");
        List<String> args=new ArrayList<>();
        if(!password.isEmpty()){
            String sshpass=System.getProperty("agentorch.sshpass","");
            if(!Files.isExecutable(Path.of(sshpass)))throw new IOException("Password SSH adapter unavailable");
            args.add(sshpass);args.add("-e");
        }
        args.addAll(List.of("ssh","-F","/dev/null",mode.equals("forward")||mode.equals("command")?"-T":"-tt","-p",Integer.toString(route.path("port").asInt(22)),
            "-o","StrictHostKeyChecking=yes","-o","UserKnownHostsFile="+pins,
            "-o","ConnectTimeout=4","-o","ConnectionAttempts=1",
            "-o","ServerAliveInterval=15","-o","ServerAliveCountMax=2",
            "-o","BatchMode="+(password.isEmpty()?"yes":"no")));
        if(!key.isEmpty())args.addAll(List.of("-i",key,"-o","IdentitiesOnly=yes"));
        String alias=settings.path("host_key_alias").asText(s(config.path("host_keys").path(s(route,"host_key")),"alias"));
        if(!alias.isEmpty())args.addAll(List.of("-o","HostKeyAlias="+alias));
        String proxy=s(settings,"proxy_route");
        if(!proxy.isEmpty()){
            JsonNode jump=route(config,proxy);
            String jumpKey=s(config.path("credentials").path(s(jump,"credential")),"identity_file");
            String jumpAlias=s(config.path("host_keys").path(s(jump,"host_key")),"alias");
            if(jumpKey.isEmpty())throw new IOException("Proxy SSH identity unavailable");
            String proxyCommand="ssh -F /dev/null -i "+atom(jumpKey)+" -o IdentitiesOnly=yes"+
                " -o BatchMode=yes -o StrictHostKeyChecking=yes -o UserKnownHostsFile="+atom(pins.toString())+
                (jumpAlias.isEmpty()?"":" -o HostKeyAlias="+atom(jumpAlias))+
                " -p "+jump.path("port").asInt(22)+" -W "+atom(settings.path("proxy_endpoint").asText("%h:%p"))+
                " "+atom(s(jump,"username"))+"@"+atom(s(jump,"endpoint"));
            args.addAll(List.of("-o","ProxyCommand="+proxyCommand));
        }
        String username=password.isEmpty()?settings.path("username").asText(s(route,"username")):
            credential.path("username").asText(s(route,"username"));
        String endpoint=settings.path("endpoint").asText(s(route,"endpoint"));
        args.add(username+"@"+endpoint);
        if(mode.equals("standard")&&platform.equals("windows")){
            String startup="""
                $fetch=Get-Command fastfetch -ErrorAction SilentlyContinue
                $format=@()
                if([Environment]::OSVersion.Version.Build -le 14393){
                    $format=@("--pipe","true","--logo","none")
                }
                if($fetch){fastfetch @format}
                elseif(Test-Path "$env:ProgramData\\AgentOrch\\fastfetch.exe"){
                    & "$env:ProgramData\\AgentOrch\\fastfetch.exe" @format
                }
                elseif(Test-Path "$env:LOCALAPPDATA\\Microsoft\\WinGet\\Links\\fastfetch.exe"){
                    & "$env:LOCALAPPDATA\\Microsoft\\WinGet\\Links\\fastfetch.exe" @format
                }
                elseif(Get-Command neofetch -ErrorAction SilentlyContinue){neofetch}
                else{Write-Warning 'Fastfetch/Neofetch unavailable'}
                """;
            args.add("powershell.exe -NoLogo -NoExit -EncodedCommand "+
                Base64.getEncoder().encodeToString(startup.getBytes(StandardCharsets.UTF_16LE)));
        }
        if(mode.equals("interactive")){
            if(platform.equals("windows")){
                String profile=route.path("terminal_profile").asText("auto");
                if(!profile.matches("[A-Za-z0-9_-]+"))throw new IOException("Invalid terminal profile");
                args.add("powershell.exe -NoProfile -ExecutionPolicy Bypass -File C:\\ProgramData\\AgentOrch\\interactive_shell.ps1 -Client -Profile "+profile);
            }
            else if(platform.equals("linux"))args.add("bash /opt/agentorch/interactive-shell.sh client");
            else throw new IOException("Interactive runtime platform is unknown");
        }
        return args;
    }
    private record Preferred(JsonNode route) {}
    private record SessionKey(String node,String mode) {}
    private final Map<SessionKey,Preferred> preferred=new ConcurrentHashMap<>();

    ObjectNode start(String node,JsonNode config,JsonNode info,int rows,String requestedMode,String routeId)throws IOException{
        if(!info.path("machines").has(node))throw new IOException("Unknown node");
        String platform=s(info.path("machines").path(node),"platform");
        if(!List.of("","standard","interactive").contains(requestedMode))
            throw new IOException("Unknown terminal mode");
        if(requestedMode.equals("interactive")&&!platform.equals("windows"))
            throw new IOException("Desktop commands require Windows");
        SessionKey key=new SessionKey(node,requestedMode);
        List<JsonNode> candidates=new ArrayList<>();
        for(JsonNode item:items(config.path("routes")))
            if((routeId.isEmpty()||routeId.equals(s(item,"id")))&&s(item,"target").equals(node)&&s(item,"protocol").equals("ssh")&&
                !item.path("probe").path("identity_only").asBoolean()&&
                config.path("host_keys").has(s(item,"host_key")))candidates.add(item);
        Preferred previous=preferred.get(key);
        if(previous!=null&&candidates.contains(previous.route())){
            try{return launch(key,config,platform,rows,previous.route());}
            catch(IOException failure){preferred.remove(key,previous);}
        }
        ProbeEngine engine=new ProbeEngine(config,info,JSON.createObjectNode(),
            Path.of(System.getProperty("agentorch.sshpass","")));
        engine.probeTerminalRoutes(candidates);
        candidates.removeIf(route->!engine.routeStatus(s(route,"id")).equals("online"));
        candidates.sort(Comparator.comparingInt(r->r.path("via").isArray()?r.path("via").size():0));
        for(JsonNode candidate:candidates){
            try{return launch(key,config,platform,rows,candidate);}
            catch(IOException failure){/* Try the next verified route. */}
        }
        throw new IOException("No authenticated SSH terminal path is available");
    }

    private ObjectNode launch(SessionKey key,JsonNode config,String platform,int rows,JsonNode candidate)throws IOException{
            String node=key.node();
            String mode=key.mode().isEmpty()?candidate.path("ssh_session_mode").asText("standard"):key.mode();
            if(!mode.equals("standard")&&!mode.equals("interactive"))throw new IOException("Unsupported terminal mode");
            Path pins=pinnedHosts(config);
            try{
                List<String> args=command(config,candidate,pins,mode,platform);
                // SSH reads the remote terminal size from its local PTY.
                String shellCommand="stty raw -echo cols 512 rows "+Math.clamp(rows,2,150)+" && exec "+
                    args.stream().map(arg->"'"+arg.replace("'","'\"'\"'")+"'")
                        .collect(java.util.stream.Collectors.joining(" "));
                ProcessBuilder builder=new ProcessBuilder(
                    "script","-qef","--echo","never","-c",shellCommand,"/dev/null")
                    .redirectErrorStream(true);
                builder.environment().put("TERM","xterm-256color");
                String password=s(config.path("credentials").path(s(candidate,"credential")),"password");
                if(!password.isEmpty())builder.environment().put("SSHPASS",password);
                Process process=builder.start();
                try{Thread.sleep(500);}catch(InterruptedException error){Thread.currentThread().interrupt();}
                if(!process.isAlive())throw new IOException("SSH process exited during startup");
                if(mode.equals("standard")&&!platform.equals("windows")){
                    String startup="if command -v fastfetch >/dev/null 2>&1; then fastfetch; elif command -v neofetch >/dev/null 2>&1; then neofetch; fi";
                    process.getOutputStream().write((startup+"\r").getBytes(StandardCharsets.UTF_8));
                    process.getOutputStream().flush();
                }
                String id=UUID.randomUUID().toString();
                Session session=new Session(process,pins,node,mode);
                sessions.put(id,session);
                Preferred observed=new Preferred(candidate);
                preferred.put(key,observed);
                process.onExit().thenAccept(ended->{
                    if(!session.closed&&ended.exitValue()!=0)preferred.computeIfPresent(key,
                        (ignored,current)->current==observed?null:current);
                });
                ObjectNode result=JSON.createObjectNode();result.put("session",id);result.put("mode",mode);result.put("route",s(candidate,"id"));
                return result;
            }catch(IOException error){Files.deleteIfExists(pins);throw error;}
    }
    ObjectNode poll(String id,long cursor)throws IOException{
        Session session=sessions.get(id);if(session==null)throw new IOException("Terminal session expired");
        ObjectNode result=session.poll(cursor);if(!session.process.isAlive()&&result.path("data").asText().isEmpty()){
            sessions.remove(id,session);session.close();
        }return result;
    }
    void input(String id,byte[] bytes)throws IOException{
        Session session=sessions.get(id);if(session==null)throw new IOException("Terminal session expired");
        session.input(bytes);
    }
    void close(String id){Session session=sessions.remove(id);if(session!=null)session.close();}
}
