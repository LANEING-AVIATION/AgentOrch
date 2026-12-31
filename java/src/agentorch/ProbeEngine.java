package agentorch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** All configured paths are reprobed for each HTTP state request. */
final class ProbeEngine {
    private static final ObjectMapper JSON=new ObjectMapper();
    private final JsonNode config,info,graph;
    private final Path sshpass;
    private final Path knownHosts;
    private final Map<String,JsonNode> routes=new HashMap<>();
    private final Map<String,String> live=new HashMap<>();
    private final Map<String,String> pathCache=new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String,Boolean> rdpCandidates=new java.util.concurrent.ConcurrentHashMap<>();
    private final Semaphore limit=new Semaphore(12);

    ProbeEngine(JsonNode config,JsonNode info,JsonNode graph,Path sshpass) {
        this.config=config;this.info=info;this.graph=graph;this.sshpass=sshpass;
        try {
            knownHosts=Files.createTempFile("agentorch-host-keys-",".txt");
            StringBuilder pins=new StringBuilder();
            config.path("host_keys").fields().forEachRemaining(entry->{
                String alias=s(entry.getValue(),"alias");
                for(JsonNode key:items(entry.getValue().path("keys")))
                    if(!alias.isEmpty()&&!s(key,"algorithm").isEmpty()&&!s(key,"public_key").isEmpty())
                        pins.append(alias).append(' ').append(s(key,"algorithm")).append(' ')
                            .append(s(key,"public_key")).append('\n');
            });
            Files.writeString(knownHosts,pins.toString());
        } catch(IOException error) {throw new IllegalStateException("Cannot prepare pinned SSH host keys",error);}
        for (JsonNode route:items(config.path("routes"))) routes.put(s(route,"id"),route);
    }

    static String s(JsonNode node,String field) {return node.path(field).asText("");}
    static Iterable<JsonNode> items(JsonNode node) {return node.isArray()?node:List.of();}
    static String aggregate(List<String> states) {
        if (states.contains("online"))return "online";
        if (states.isEmpty()||states.contains("unknown"))return "unknown";
        return "offline";
    }
    static boolean tcp(String host,int port,int millis) {
        try (Socket socket=new Socket()) {
            socket.connect(new InetSocketAddress(host,port),millis);return true;
        } catch (IOException|IllegalArgumentException error) {return false;}
    }

    record Output(int code,byte[] stdout,byte[] stderr) {
        String text() {return new String(stdout,StandardCharsets.UTF_8).trim();}
    }

    static Output run(List<String> command,int seconds,Map<String,String> environment,byte[] input) {
        try {
            ProcessBuilder builder=new ProcessBuilder(command);
            builder.redirectErrorStream(false);
            if (environment!=null)builder.environment().putAll(environment);
            Process process=builder.start();
            try (var out=process.getOutputStream()) {if (input!=null)out.write(input);}
            // Child output is bounded by the operating system pipe capacity.
            var stdout=java.util.concurrent.CompletableFuture.supplyAsync(()->{
                try {return process.getInputStream().readNBytes(65536);}catch(IOException error){return new byte[0];}
            });
            var stderr=java.util.concurrent.CompletableFuture.supplyAsync(()->{
                try {return process.getErrorStream().readNBytes(8192);}catch(IOException error){return new byte[0];}
            });
            if (!process.waitFor(seconds,TimeUnit.SECONDS)) {
                process.destroyForcibly();process.waitFor(2,TimeUnit.SECONDS);
                return new Output(124,new byte[0],new byte[0]);
            }
            return new Output(process.exitValue(),stdout.get(2,TimeUnit.SECONDS),stderr.get(2,TimeUnit.SECONDS));
        } catch (Exception error) {return new Output(125,new byte[0],new byte[0]);}
    }

    private List<String> ssh(JsonNode route,String remoteCommand,boolean stream) {
        JsonNode credential=config.path("credentials").path(s(route,"credential"));
        JsonNode pin=config.path("host_keys").path(s(route,"host_key"));
        JsonNode settings=route.path("probe");
        String key=s(credential,"identity_file"),password=s(credential,"password");
        List<String> command=new ArrayList<>();
        if (!password.isEmpty()&&Files.isExecutable(sshpass)) {
            command.add(sshpass.toString());command.add("-e");
        }
        command.addAll(List.of("ssh","-F","/dev/null","-p",Integer.toString(route.path("port").asInt(22)),
                               "-o","BatchMode="+(password.isEmpty()?"yes":"no"),
                               "-o","StrictHostKeyChecking=yes","-o","UserKnownHostsFile="+knownHosts,
                               "-o","ConnectTimeout=3",
                               "-o","ConnectionAttempts=1"));
        if (!key.isEmpty())command.addAll(List.of("-i",key,"-o","IdentitiesOnly=yes"));
        String alias=settings.path("host_key_alias").asText(s(pin,"alias"));
        if (!alias.isEmpty())command.addAll(List.of("-o","HostKeyAlias="+alias));
        if (settings.path("identity_only").asBoolean())command.addAll(List.of("-o","PreferredAuthentications=none"));
        String proxy=s(settings,"proxy_route");
        if (!proxy.isEmpty()) {
            JsonNode jump=routes.get(proxy);
            if (jump!=null) {
                String jumpKey=s(config.path("credentials").path(s(jump,"credential")),"identity_file");
                String jumpAlias=s(config.path("host_keys").path(s(jump,"host_key")),"alias");
                if (!jumpKey.isEmpty()) {
                    String proxyCommand="ssh -F /dev/null -i "+jumpKey+
                        " -o IdentitiesOnly=yes -o BatchMode=yes -o StrictHostKeyChecking=yes"+
                        " -o UserKnownHostsFile="+knownHosts+
                        (jumpAlias.isEmpty()?"":" -o HostKeyAlias="+jumpAlias)+
                        " -p "+jump.path("port").asInt(22)+" -W "+settings.path("proxy_endpoint").asText("%h:%p")+
                        " "+s(jump,"username")+"@"+s(jump,"endpoint");
                    command.addAll(List.of("-o","ProxyCommand="+proxyCommand));
                }
            }
        }
        String user=s(route,"username");
        if (!password.isEmpty())user=s(credential,"username").isEmpty()?user:s(credential,"username");
        else if (!s(settings,"username").isEmpty())user=s(settings,"username");
        String endpoint=settings.path("endpoint").asText(s(route,"endpoint"));
        command.add(user+"@"+endpoint);
        if (!stream)command.add(remoteCommand);
        return command;
    }

    private String routeProbe(JsonNode route) {
        String protocol=s(route,"protocol"),endpoint=route.path("probe").path("endpoint").asText(s(route,"endpoint"));
        int port=route.path("port").asInt(0);
        if (protocol.equals("ssh")) {
            JsonNode credential=config.path("credentials").path(s(route,"credential"));
            String password=s(credential,"password");
            if (!password.isEmpty()&&!Files.isExecutable(sshpass))return "unknown";
            Map<String,String> env=password.isEmpty()?Map.of():Map.of("SSHPASS",password);
            Output result=run(ssh(route,"hostname",false),8,env,null);
            if (result.code()==0) {
                String expected=s(route.path("probe"),"expected_hostname");
                return expected.isEmpty()||expected.equalsIgnoreCase(result.text())?"online":"offline";
            }
            if (route.path("probe").path("identity_only").asBoolean() &&
                new String(result.stderr(),StandardCharsets.UTF_8).contains("Permission denied"))return "online";
            return "offline";
        }
        if (protocol.equals("winrm"))return tcp(endpoint,port,3000)?"online":"offline";
        return tcp(endpoint,port,3000)?"online":"offline";
    }

    private String outboundProbe(JsonNode path) {
        JsonNode source=routes.get(s(path,"probe_via"));
        if (source==null||s(config.path("credentials").path(s(source,"credential")),"identity_file").isEmpty())
            return "unknown";
        String interfaceName=s(path,"source_interface").replace("'","''");
        String target=s(path,"endpoint");int port=path.path("port").asInt(0);
        String script="$a=(Get-NetIPAddress -InterfaceAlias '"+interfaceName+
          "' -AddressFamily IPv4 -ErrorAction SilentlyContinue | Where-Object {$_.AddressState -eq 'Preferred'} | Select-Object -First 1).IPAddress;"+
          "if(-not $a){'AGENTORCH_NO_SOURCE';exit};try{$c=New-Object Net.Sockets.TcpClient([Net.IPEndPoint]::new([Net.IPAddress]::Parse($a),0));"+
          "$r=$c.BeginConnect('"+target+"',"+port+",$null,$null);"+
          "if($r.AsyncWaitHandle.WaitOne(3000)){$c.EndConnect($r);'AGENTORCH_OK'}else{'AGENTORCH_TIMEOUT'};$c.Close()}catch{'AGENTORCH_FAIL'}";
        String encoded=Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_16LE));
        Output output=run(ssh(source,"powershell -NoProfile -EncodedCommand "+encoded,false),9,Map.of(),null);
        if (output.code()!=0)System.err.println("source-bound probe "+s(path,"id")+" exit "+output.code()+" "+
            new String(output.stderr(),StandardCharsets.UTF_8).replaceAll("(?i)password[^\\s]*","[redacted]").strip());
        if (output.code()!=0)return "unknown";
        return output.text().contains("AGENTORCH_OK")?"online":"offline";
    }

    private Map<String,String> outboundBatch(List<JsonNode> paths) {
        Map<String,String> results=new HashMap<>();
        if(paths.isEmpty())return results;
        JsonNode source=routes.get(s(paths.get(0),"probe_via"));
        if(source==null)return results;
        StringBuilder script=new StringBuilder("$ProgressPreference='SilentlyContinue';$jobs=@();$addrs=@{};")
            .append("Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue | ")
            .append("Where-Object {$_.AddressState -eq 'Preferred'} | ")
            .append("ForEach-Object {$addrs[$_.InterfaceAlias]=$_.IPAddress};");
        for(JsonNode path:paths) {
            String id=s(path,"id"),adapter=s(path,"source_interface").replace("'","''"),
                endpoint=s(path,"endpoint");int port=path.path("port").asInt(0);
            // All identifiers and addresses come from the validated private JSON.
            script.append("$a=$addrs['").append(adapter).append("'];")
                .append("if($a){try{$c=New-Object Net.Sockets.TcpClient([Net.IPEndPoint]::new([Net.IPAddress]::Parse($a),0));")
                .append("$r=$c.BeginConnect('").append(endpoint).append("',").append(port)
                .append(",$null,$null);$jobs+=@{id='").append(id).append("';client=$c;async=$r}}")
                .append("catch{Write-Output 'AGENTORCH|").append(id).append("|False'}}")
                .append("else{Write-Output 'AGENTORCH|").append(id).append("|False'};");
        }
        script.append("foreach($j in $jobs){$ok=$false;try{if($j.async.AsyncWaitHandle.WaitOne(1800))")
              .append("{$j.client.EndConnect($j.async);$ok=$true}}catch{};$j.client.Close();")
              .append("Write-Output ('AGENTORCH|'+$j.id+'|'+$ok)}");
        String encoded=Base64.getEncoder().encodeToString(script.toString().getBytes(StandardCharsets.UTF_16LE));
        Output output=run(ssh(source,"powershell -NoProfile -EncodedCommand "+encoded,false),18,Map.of(),null);
        if(output.code()!=0)return results;
        for(String line:output.text().split("\\R")) {
            if(!line.startsWith("AGENTORCH|"))continue;
            String[] parts=line.trim().split("\\|",3);
            if(parts.length==3)results.put(parts[1],parts[2].equalsIgnoreCase("True")?"online":"offline");
        }
        return results;
    }

    private String windowsOutboundIdentity(JsonNode element,JsonNode source) {
        String address=s(element,"target_ip");
        String mac=s(element,"source_mac").replace(':','-');
        int port=element.path("port").asInt(22);
        if(!address.matches("[0-9a-fA-F:.]+")||!mac.matches("[0-9a-fA-F-]{17}"))return "unknown";
        String script="$ProgressPreference='SilentlyContinue';"+
            "$n=Find-NetRoute -RemoteIPAddress '"+address+"' | Where-Object {$_.IPAddress} | Select-Object -First 1;"+
            "if(!$n -or (Get-NetAdapter -InterfaceIndex $n.InterfaceIndex).MacAddress -ne '"+mac+"'){exit 2};"+
            "ssh-keyscan.exe -T 3 -p "+port+" "+address+" 2>$null";
        String encoded=Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_16LE));
        String password=s(config.path("credentials").path(s(source,"credential")),"password");
        Output result=run(ssh(source,"powershell.exe -NoProfile -EncodedCommand "+encoded,false),
            8,password.isEmpty()?Map.of():Map.of("SSHPASS",password),null);
        if(result.code()!=0)return "unknown";
        for(JsonNode route:items(config.path("routes"))) {
            if(!s(route,"target").equals(s(element,"target")))continue;
            for(JsonNode key:items(config.path("host_keys").path(s(route,"host_key")).path("keys"))) {
                for(String line:result.text().split("\\R")){
                    String[] fields=line.trim().split("\\s+");
                    if(fields.length==3&&fields[1].equals(s(key,"algorithm"))&&fields[2].equals(s(key,"public_key")))
                        return "online";
                }
            }
        }
        return "unknown";
    }

    private String elementProbe(JsonNode element) {
        String id=s(element,"id"),source=info.path("mac_index").path(s(element,"source_mac")).asText();
        if (source.isEmpty())return "unknown";
        String target=s(element,"target_ip");
        if (!s(element,"protocol").equals("ssh"))return "unknown";
        if(element.path("same_subnet_required").asBoolean(false)&&!LocalNetwork.sameSubnet(target))
            return "offline";
        List<JsonNode> sources=new ArrayList<>();
        for (JsonNode route:items(config.path("routes")))
            if (s(route,"target").equals(source)&&s(route,"protocol").equals("ssh")&&
                "online".equals(live.get(s(route,"id"))))sources.add(route);
        if(!sources.isEmpty()) {
            try(var executor=Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<Boolean>> attempts=new ArrayList<>();
                for(JsonNode route:sources)attempts.add(executor.submit(()->{
                    if(s(info.path("machines").path(source),"platform").equals("windows"))
                        return windowsOutboundIdentity(element,route).equals("online");
                    List<String> command=ssh(route,"",true);
                    command.add(command.size()-1,"-W");command.add(command.size()-1,target+":"+element.path("port").asInt(22));
                    Output output=run(command,4,Map.of(),new byte[0]);
                    return output.code()==0&&output.text().startsWith("SSH-");
                }));
                for(Future<Boolean> attempt:attempts)
                    try {if(attempt.get(9,TimeUnit.SECONDS))return "online";}catch(Exception ignored){}
            }
        }
        String local=localId();
        if (source.equals(local)) {
            for (JsonNode route:items(config.path("routes"))) {
                if (s(route,"target").equals(s(element,"target"))&&s(route,"endpoint").equals(target)
                    &&"online".equals(live.get(s(route,"id")))&&route.path("via").isMissingNode()
                    &&cachedPathKind(target,22).equals("direct"))return "online";
            }
        }
        return "unknown";
    }

    private String localId() {
        var ids=info.path("machines").fieldNames();
        while(ids.hasNext()) {String id=ids.next();if(s(info.path("machines").path(id),"name").equals("local"))return id;}
        return "";
    }

    static String pathKind(JsonNode info,String endpoint,int port) {
        Output route=run(List.of("ip","-j","route","get",endpoint),3,Map.of(),null);
        if(route.code()!=0)return "unknown";
        try {
            JsonNode data=JSON.readTree(route.stdout());
            String device=data.get(0).path("dev").asText("");
            if(device.isEmpty())return "unknown";
            if(!device.equals("Meta")&&!device.startsWith("tun")&&!device.startsWith("tap"))return "direct";
            for(JsonNode machine:info.path("machines")) {
                if(!s(machine,"name").equals("local"))continue;
                for(JsonNode alias:items(machine.path("aliases"))) {
                    String name=s(alias,"interface");
                    if(name.isEmpty()||!Files.exists(Path.of("/sys/class/net",name,"device")))continue;
                    try {
                        if(Files.readString(Path.of("/sys/class/net",name,"operstate")).trim().equals("down"))continue;
                    }catch(IOException ignored){}
                    Output physical=run(List.of("curl","--noproxy","*","--interface",name,
                        "--connect-timeout","2","--max-time","3","-v",
                        "telnet://"+endpoint+":"+port),4,Map.of(),null);
                    if(new String(physical.stderr(),StandardCharsets.UTF_8).contains("Connected to"))return "direct";
                }
            }
            return "overlay";
        }catch(Exception error){return "unknown";}
    }

    private String cachedPathKind(String endpoint,int port) {
        return pathCache.computeIfAbsent(endpoint+":"+port,key->pathKind(info,endpoint,port));
    }

    private void parallel(List<Callable<Void>> work) {
        try (var executor=Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Void>> futures=new ArrayList<>();
            for (var task:work) futures.add(executor.submit(()->{
                limit.acquire();try{return task.call();}finally{limit.release();}
            }));
            for (var future:futures) try {future.get(15,TimeUnit.SECONDS);}catch(Exception ignored){}
        }
    }

    void close(){try{Files.deleteIfExists(knownHosts);}catch(IOException ignored){}}

    String routeStatus(String id) {return live.getOrDefault(id,"unknown");}

    void probeTerminalRoutes(List<JsonNode> candidates) {
        List<Callable<Void>> tasks=new ArrayList<>();
        for (JsonNode candidate:candidates) tasks.add(()->{
            live.put(s(candidate,"id"),routeProbe(candidate));
            return null;
        });
        parallel(tasks);
    }

    ObjectNode probe() {
        Map<String,String> routeResult=new java.util.concurrent.ConcurrentHashMap<>();
        List<Callable<Void>> tasks=new ArrayList<>();
        for (JsonNode route:items(config.path("routes")))tasks.add(()->{
            routeResult.put(s(route,"id"),routeProbe(route));return null;
        });
        parallel(tasks);live.putAll(routeResult);
        tasks.clear();
        Map<String,List<JsonNode>> groups=new HashMap<>();
        Set<String> outboundIds=new HashSet<>();
        for (JsonNode path:items(config.path("outbound_paths"))) {
            outboundIds.add(s(path,"id"));
            groups.computeIfAbsent(s(path,"probe_via"),key->new ArrayList<>()).add(path);
        }
        for (List<JsonNode> group:groups.values())tasks.add(()->{
            routeResult.putAll(outboundBatch(group));
            return null;
        });
        for (JsonNode route:items(config.path("routes"))) {
            if(!route.path("via").isMissingNode()||!s(route,"source").isEmpty())continue;
            String endpoint=s(route,"endpoint"),protocol=s(route,"protocol");
            if(!protocol.equals("ssh")&&!protocol.equals("winrm"))continue;
            int port=route.path("port").asInt(0);
            tasks.add(()->{
                cachedPathKind(endpoint,port);
                return null;
            });
        }
        for (JsonNode element:items(config.path("elements"))) {
            if (outboundIds.contains(s(element,"id")))continue;
            tasks.add(()->{
                routeResult.put(s(element,"id"),elementProbe(element));
                return null;
            });
        }
        var sessionNames=config.path("rdp_sessions").fieldNames();
        while(sessionNames.hasNext()) {
            String node=sessionNames.next();int index=0;
            for(JsonNode candidate:RdpService.candidates(config,info,node)) {
                String candidateId="rdp:"+node+":"+index++;
                tasks.add(()->{rdpCandidates.put(candidateId,RdpService.transportAvailable(config,info,candidate));return null;});
            }
        }
        parallel(tasks);live.putAll(routeResult);
        ObjectNode result=JSON.createObjectNode();
        result.put("checked_at",Instant.now().toString());
        ObjectNode states=result.putObject("states"),routeStates=result.putObject("routes"),
            directions=result.putObject("direction_states"),elementStates=result.putObject("element_states"),
            pathKinds=result.putObject("path_kinds");
        for (JsonNode edge:items(graph.path("edges"))) {
            List<String> statuses=new ArrayList<>();
            JsonNode ids=edge.path("path_ids");
            if (!ids.isArray()||ids.isEmpty())ids=edge.path("route_ids");
            String statusProbe=s(edge,"status_probe");
            if (!statusProbe.isEmpty()&&live.containsKey(statusProbe))ids=JSON.valueToTree(List.of(statusProbe));
            for (JsonNode id:items(ids))if (live.containsKey(id.asText()))statuses.add(live.get(id.asText()));
            for(JsonNode id:items(edge.path("rdp_candidate_ids")))
                if(rdpCandidates.containsKey(id.asText()))statuses.add(rdpCandidates.get(id.asText())?"online":"offline");
            String edgeState=aggregate(statuses);
            JsonNode routeIds=edge.path("route_ids");
            if(s(edge,"from").equals(localId())&&routeIds.isArray()&&routeIds.size()==1) {
                JsonNode access=routes.get(routeIds.get(0).asText());
                if(access!=null&&access.path("via").isMissingNode()&&
                    (s(access,"protocol").equals("ssh")||s(access,"protocol").equals("winrm"))) {
                    String kind=cachedPathKind(s(access,"endpoint"),access.path("port").asInt());
                    pathKinds.put(s(edge,"id"),kind);
                    if(kind.equals("overlay"))edgeState="offline";
                }
            }
            routeStates.put(s(edge,"id"),edgeState);
            ObjectNode lane=elementStates.putObject(s(edge,"id"));
            for (String direction:List.of("forward","reverse")) {
                List<String> values=new ArrayList<>();
                JsonNode members=edge.path(direction.equals("forward")?"element_ids":"reverse_element_ids");
                for (JsonNode id:items(members))if (live.containsKey(id.asText()))values.add(live.get(id.asText()));
                lane.put(direction,aggregate(values));
            }
            if (edge.path("reverse_route_ids").isArray()) {
                List<String> reverse=new ArrayList<>();
                for (JsonNode id:edge.path("reverse_route_ids"))if(live.containsKey(id.asText()))reverse.add(live.get(id.asText()));
                directions.putObject(s(edge,"id")).put("reverse",aggregate(reverse));
            }
        }
        states.put(localId(),"online");
        var ids=info.path("machines").fieldNames();
        while(ids.hasNext()) {
            String id=ids.next();if(id.equals(localId()))continue;
            List<String> incoming=new ArrayList<>();
            for (JsonNode edge:items(graph.path("edges")))if(s(edge,"to").equals(id))incoming.add(s(routeStates,s(edge,"id")));
            int candidateIndex=0;
            for(JsonNode ignored:RdpService.candidates(config,info,id)) {
                Boolean available=rdpCandidates.get("rdp:"+id+":"+candidateIndex++);
                if(Boolean.TRUE.equals(available))incoming.add("online");
            }
            states.put(id,aggregate(incoming));
        }
        for (JsonNode node:items(graph.path("nodes"))) {
            String id=s(node,"id");if(states.has(id))continue;
            String type=s(node,"type");
            if(type.equals("operating_system"))states.put(id,node.path("active").asBoolean()?s(states,s(node,"parent")):"offline");
            else if(type.equals("cluster")) {
                List<String> values=new ArrayList<>();
                for(JsonNode member:items(info.path("clusters").path(s(node,"name")).path("members")))values.add(s(states,member.asText()));
                states.put(id,aggregate(values));
            }else states.put(id,"unknown");
        }
        try {Files.deleteIfExists(knownHosts);}catch(IOException ignored){}
        return result;
    }
}
