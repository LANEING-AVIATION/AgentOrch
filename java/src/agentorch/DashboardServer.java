package agentorch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;

/** JDK 21 dashboard server. Every state request probes the entire configured graph. */
public final class DashboardServer {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Path project;
    private final Path auth;
    private final HttpServer server;
    private final RdpService rdp = new RdpService();
    private final TerminalService terminal = new TerminalService();

    public DashboardServer(Path project, Path auth, int port) throws IOException {
        this.project = project;
        this.auth = auth;
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 32);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
    }

    private JsonNode read(String file) throws IOException {
        return JSON.readTree(Files.readAllBytes(auth.resolve(file)));
    }

    private static String str(JsonNode node, String key) {
        return node.path(key).asText("");
    }

    private static String value(JsonNode node) {
        return node == null ? "" : node.asText("");
    }

    private static Iterable<JsonNode> entries(JsonNode node) {
        return node == null || !node.isArray() ? List.of() : node;
    }

    private ObjectNode graph(JsonNode config, JsonNode info) {
        ObjectNode result = JSON.createObjectNode();
        ArrayNode nodes = result.putArray("nodes");
        ArrayNode edges = result.putArray("edges");
        ObjectNode candidateLinks = result.putObject("rdp_candidate_links");
        JsonNode machines = info.path("machines");
        JsonNode clusters = info.path("clusters");
        JsonNode aliases = info.path("mac_index");
        String local = "";
        var machineNames = machines.fieldNames();
        while (machineNames.hasNext()) {
            String id = machineNames.next();
            if (str(machines.path(id), "name").equals("local")) local = id;
        }
        Map<String, String> managers = new HashMap<>();
        var clusterNames = clusters.fieldNames();
        while (clusterNames.hasNext()) {
            String id = clusterNames.next();
            managers.put(id, str(clusters.path(id), "manager"));
        }
        machineNames = machines.fieldNames();
        while (machineNames.hasNext()) {
            String id = machineNames.next();
            JsonNode machine = machines.path(id);
            ObjectNode node = nodes.addObject();
            node.put("id", id);
            node.put("name", str(machine, "name"));
            node.put("desktop_commands",str(machine,"platform").equals("windows"));
            node.put("mnemonic", str(machine, "mnemonic"));
            node.put("services", str(machine, "services"));
            ArrayNode macs=node.putArray("macs");
            for(JsonNode alias:entries(machine.path("aliases")))
                if(str(alias,"type").equals("mac"))macs.add(str(alias,"value"));
            String cluster = str(machine, "cluster");
            String parent = str(machine, "parent");
            if (parent.isEmpty() && !cluster.isEmpty())
                parent = id.equals(managers.get(cluster)) ? "cluster:" + cluster : managers.get(cluster);
            if (!parent.isEmpty()) node.put("parent", parent);
            if (!cluster.isEmpty()) node.put("cluster", cluster);
            if (machine.has("virtualization")) node.set("virtualization", machine.path("virtualization"));
            node.set("projects", machine.path("projects"));
            JsonNode systems = machine.path("operating_systems");
            if (systems.isArray()) node.set("operating_systems", systems);
            node.put("is_local", id.equals(local));
            node.put("rdp_available", !RdpService.candidates(config,info,id).isEmpty());
            boolean dual = systems.isArray() && systems.size() > 1;
            node.put("type", dual ? "dual_computer" : "computer");
            if (dual) for (JsonNode system : systems) {
                ObjectNode os = nodes.addObject();
                os.put("id", "os:" + id + ":" + system.asText());
                os.put("name", system.asText());
                os.put("mnemonic", system.asText());
                os.put("services", "Operating system");
                os.putArray("macs");
                os.put("parent", id);
                os.set("projects", machine.path("projects"));
                os.put("type", "operating_system");
                os.put("active", id.equals(local) && system.asText().equalsIgnoreCase(System.getProperty("os.name").contains("Windows") ? "windows" : "linux"));
            }
        }
        clusterNames = clusters.fieldNames();
        while (clusterNames.hasNext()) {
            String id = clusterNames.next();
            ObjectNode node = nodes.addObject();
            node.put("id", "cluster:" + id);
            node.put("name", id);
            node.put("mnemonic", str(clusters.path(id), "name"));
            node.put("services", "Computer cluster");
            node.putArray("macs");
            node.put("type", "cluster");
            ArrayNode projects = node.putArray("projects");
            var projectNames = info.path("projects").fieldNames();
            while (projectNames.hasNext()) projects.add(projectNames.next());
        }
        Map<String, ObjectNode> pairs = new LinkedHashMap<>();
        for (JsonNode route : entries(config.path("routes"))) {
            List<String> chain = new ArrayList<>();
            chain.add(value(aliases.path(str(route,"source").isEmpty() ? local : str(route,"source"))));
            if (chain.get(0).isEmpty()) chain.set(0, local);
            for (JsonNode hop : entries(route.path("via"))) chain.add(resolve(aliases, hop.asText()));
            chain.add(resolve(aliases, str(route,"target")));
            for (int i=0;i+1<chain.size();i++) {
                String from=chain.get(i), to=chain.get(i+1);
                if (!machines.has(from) || !machines.has(to) || from.equals(to)) continue;
                String pair=from+">"+to;
                ObjectNode edge=pairs.computeIfAbsent(pair, key -> {
                    ObjectNode created=JSON.createObjectNode();
                    created.put("id",key);created.put("from",from);created.put("to",to);
                    created.put("label",str(route,"protocol").toUpperCase());
                    created.put("direction","forward");created.putArray("route_ids");
                    return created;
                });
                if (i==chain.size()-2) edge.withArray("route_ids").add(str(route,"id"));
            }
        }
        for (ObjectNode edge:pairs.values()) edges.add(edge);
        Map<String,List<String>> outbound=new HashMap<>();
        for (JsonNode path:entries(config.path("outbound_paths")))
            outbound.computeIfAbsent(str(path,"source")+">"+str(path,"target"),k->new ArrayList<>()).add(str(path,"id"));
        for (JsonNode link:entries(info.path("network_links"))) {
            String from=resolve(aliases,str(link,"from")),to=resolve(aliases,str(link,"to"));
            if (!machines.has(from)||!machines.has(to)) continue;
            if (link.path("physical_endpoint").asBoolean(false)) {
                for (int i=edges.size()-1;i>=0;i--) {
                    JsonNode e=edges.get(i);
                    if ((str(e,"from").equals(from)&&str(e,"to").equals(to)) ||
                        (str(e,"from").equals(to)&&str(e,"to").equals(from))) edges.remove(i);
                }
            }
            ObjectNode edge=edges.addObject();
            edge.put("id",str(link,"id"));edge.put("from",from);edge.put("to",to);
            edge.put("label",link.path("label").asText("Network"));
            edge.put("kind","network");edge.put("physical_endpoint",link.path("physical_endpoint").asBoolean(false));
            if (link.has("evidence")) edge.set("evidence",link.path("evidence"));
            if (link.has("status_probe")) edge.set("status_probe",link.path("status_probe"));
            edge.set("path_ids",JSON.valueToTree(outbound.remove(from+">"+to)));
            edge.set("reverse_route_ids",link.path("reverse_route_ids"));
        }
        for (var group:outbound.entrySet()) {
            String[] ids=group.getKey().split(">",2);
            ObjectNode edge=edges.addObject();edge.put("id","outbound:"+group.getKey());
            edge.put("from",ids[0]);edge.put("to",ids[1]);edge.put("label","Outbound TCP");
            edge.put("kind","network");edge.set("path_ids",JSON.valueToTree(group.getValue()));
        }
        Map<String,List<String>> sshElements=new HashMap<>();
        for (JsonNode element:entries(config.path("elements"))) {
            if (!str(element,"protocol").equals("ssh")) continue;
            String from=resolve(aliases,str(element,"source_mac")),to=resolve(aliases,str(element,"target"));
            if (machines.has(from)&&machines.has(to))
                sshElements.computeIfAbsent(from+">"+to,k->new ArrayList<>()).add(str(element,"id"));
        }
        Set<String> present=new HashSet<>();
        for (JsonNode edge:edges) present.add(str(edge,"from")+">"+str(edge,"to"));
        for (String pair:sshElements.keySet()) {
            String[] sides=pair.split(">",2);
            if (!present.contains(pair)&&!present.contains(sides[1]+">"+sides[0])) {
                ObjectNode edge=edges.addObject();edge.put("id","element:"+pair);
                edge.put("from",sides[0]);edge.put("to",sides[1]);edge.put("label","SSH");
                edge.put("kind","network");edge.putArray("route_ids");present.add(pair);
            }
        }
        Set<Set<String>> networkPairs=new HashSet<>();
        for (JsonNode edge:edges) if (str(edge,"kind").equals("network"))
            networkPairs.add(Set.of(str(edge,"from"),str(edge,"to")));
        for (JsonNode edgeNode:edges) {
            ObjectNode edge=(ObjectNode)edgeNode;
            String from=str(edge,"from"),to=str(edge,"to");
            List<String> forward=sshElements.getOrDefault(from+">"+to,List.of());
            List<String> reverse=sshElements.getOrDefault(to+">"+from,List.of());
            edge.put("direct_ssh",!forward.isEmpty()||!reverse.isEmpty());
            if(!forward.isEmpty()||!reverse.isEmpty())edge.put("label","SSH");
            edge.set("element_ids",JSON.valueToTree(forward));
            edge.set("reverse_element_ids",JSON.valueToTree(reverse));
            edge.put("direction",!forward.isEmpty()&&!reverse.isEmpty()?"bidirectional":
                     !reverse.isEmpty()?"reverse":"forward");
            if (!str(edge,"kind").equals("network")&&networkPairs.contains(Set.of(from,to))) edge.put("visual",false);
        }
        Map<String,ObjectNode> edgePairs=new HashMap<>();
        for (JsonNode edge:edges) edgePairs.put(str(edge,"from")+">"+str(edge,"to"),(ObjectNode)edge);
        JsonNode sessions=config.path("rdp_sessions");
        var sessionNames=sessions.fieldNames();
        while (sessionNames.hasNext()) {
            String node=sessionNames.next();int index=0;
            for (JsonNode candidate:RdpService.candidates(config,info,node)) {
                String routeId=str(candidate,"access_route");
                JsonNode access=findRoute(config,routeId);
                List<String> chain=new ArrayList<>();chain.add(local);
                for (JsonNode hop:entries(access.path("via"))) chain.add(resolve(aliases,hop.asText()));
                if (!routeId.isEmpty() && access.isObject()) chain.add(resolve(aliases,str(access,"target")));
                if (!chain.get(chain.size()-1).equals(node)) chain.add(node);
                ArrayNode links=JSON.createArrayNode();
                ObjectNode lastEdge=null;
                for (int i=0;i+1<chain.size();i++) {
                    ObjectNode edge=edgePairs.get(chain.get(i)+">"+chain.get(i+1));
                    if(edge==null)edge=edgePairs.get(chain.get(i+1)+">"+chain.get(i));
                    if(edge!=null) {
                        links.add(str(edge,"id"));
                        lastEdge=edge;
                    }
                }
                if (links.size()==chain.size()-1) {
                    String cid="rdp:"+node+":"+index;candidateLinks.set(cid,links);
                    if(lastEdge!=null)lastEdge.withArray("rdp_candidate_ids").add(cid);
                }
                index++;
            }
        }
        result.set("subnets",info.path("subnets"));result.set("clusters",clusters);
        result.set("projects",info.path("projects"));
        result.set("rdp_candidate_links",candidateLinks);
        return result;
    }

    private static String resolve(JsonNode aliases,String id) {
        return aliases.path(id).asText(id);
    }

    private static JsonNode findRoute(JsonNode config,String id) {
        for (JsonNode route:entries(config.path("routes"))) if (str(route,"id").equals(id)) return route;
        return JSON.createObjectNode();
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path=exchange.getRequestURI().getPath();
        try {
            if (path.equals("/api/graph")) {
                respond(exchange,200,"application/json",JSON.writeValueAsBytes(graph(read("AgentOrch.json"),read("AgentOrchInfo.json"))));
            } else if (path.equals("/api/state")) {
                respond(exchange,200,"application/json",JSON.writeValueAsBytes(state(read("AgentOrch.json"),read("AgentOrchInfo.json"))));
            } else if (path.equals("/api/frontend-version")) {
                respond(exchange,200,"text/plain",Long.toString(Files.getLastModifiedTime(project.resolve("dashboard/dashboard.html")).toMillis()).getBytes(StandardCharsets.UTF_8));
            } else if (path.equals("/api/rdp/connect")) {
                String origin=exchange.getRequestHeaders().getFirst("Origin");
                if (!"POST".equals(exchange.getRequestMethod()) ||
                    !("http://127.0.0.1:8765".equals(origin)||"http://localhost:8765".equals(origin)||
                      "http://127.0.0.1:8766".equals(origin)||"http://localhost:8766".equals(origin))) {
                    respond(exchange,403,"application/json","{\"error\":\"Forbidden\"}".getBytes(StandardCharsets.UTF_8));return;
                }
                byte[] request=exchange.getRequestBody().readNBytes(513);
                if(request.length>512) {respond(exchange,413,"application/json",new byte[0]);return;}
                JsonNode input=JSON.readTree(request);
                String node=str(input,"node");
                JsonNode config=read("AgentOrch.json");
                if(!config.path("rdp_sessions").has(node)) {
                    respond(exchange,409,"application/json","{\"error\":\"No RDP profile for this node\"}".getBytes(StandardCharsets.UTF_8));return;
                }
                try {respond(exchange,200,"application/json",JSON.writeValueAsBytes(rdp.launch(node,config,read("AgentOrchInfo.json"),str(input,"route"))));}
                catch(IOException error) {
                    ObjectNode message=JSON.createObjectNode();message.put("error",error.getMessage());
                    respond(exchange,409,"application/json",JSON.writeValueAsBytes(message));
                }
            } else if (path.equals("/api/terminal/start")) {
                if(!"POST".equals(exchange.getRequestMethod())||!sameOrigin(exchange)){
                    respond(exchange,403,"application/json","{}".getBytes(StandardCharsets.UTF_8));return;
                }
                byte[] body=exchange.getRequestBody().readNBytes(513);
                if(body.length>512){respond(exchange,413,"application/json","{}".getBytes(StandardCharsets.UTF_8));return;}
                JsonNode request=JSON.readTree(body);
                String node=request.path("node").asText("");
                JsonNode config=read("AgentOrch.json"),info=read("AgentOrchInfo.json");
                try{respond(exchange,200,"application/json",JSON.writeValueAsBytes(
                    terminal.start(node,config,info,request.path("rows").asInt(24),str(request,"mode"),str(request,"route"))));}
                catch(IOException error){terminalError(exchange,error);}
            } else if (path.equals("/api/terminal/output")) {
                String id=query(exchange,"id"),cursor=query(exchange,"cursor");
                try{respond(exchange,200,"application/json",JSON.writeValueAsBytes(
                    terminal.poll(id,Long.parseLong(cursor.isEmpty()?"0":cursor))));}
                catch(IOException|NumberFormatException error){terminalError(exchange,new IOException("Terminal session unavailable"));}
            } else if (path.equals("/api/terminal/input")||path.equals("/api/terminal/close")) {
                if(!"POST".equals(exchange.getRequestMethod())||!sameOrigin(exchange)){
                    respond(exchange,403,"application/json","{}".getBytes(StandardCharsets.UTF_8));return;
                }
                byte[] body=exchange.getRequestBody().readNBytes(16385);
                if(body.length>16384){respond(exchange,413,"application/json","{}".getBytes(StandardCharsets.UTF_8));return;}
                JsonNode request=JSON.readTree(body);String id=request.path("session").asText("");
                try{
                    if(path.endsWith("/input"))terminal.input(id,java.util.Base64.getDecoder().decode(request.path("data").asText("")));
                    else terminal.close(id);
                    respond(exchange,200,"application/json","{}".getBytes(StandardCharsets.UTF_8));
                }catch(IOException|IllegalArgumentException error){terminalError(exchange,new IOException("Terminal session unavailable"));}
            } else if (path.equals("/api/node/mnemonic")) {
                if(!"POST".equals(exchange.getRequestMethod())||!sameOrigin(exchange)){
                    respond(exchange,403,"application/json","{}".getBytes(StandardCharsets.UTF_8));return;
                }
                byte[] body=exchange.getRequestBody().readNBytes(1025);
                if(body.length>1024){respond(exchange,413,"application/json","{}".getBytes(StandardCharsets.UTF_8));return;}
                JsonNode request=JSON.readTree(body);
                String id=request.path("node").asText(""),name=request.path("mnemonic").asText("").strip();
                if(name.isEmpty()||name.length()>80||name.chars().anyMatch(c->Character.isISOControl(c))){
                    terminalError(exchange,new IOException("Invalid mnemonic"));return;
                }
                try{
                    updateMnemonic(id,name);
                    ObjectNode result=JSON.createObjectNode();result.put("node",id);result.put("mnemonic",name);
                    respond(exchange,200,"application/json",JSON.writeValueAsBytes(result));
                }catch(IOException error){terminalError(exchange,error);}
            } else if (path.equals("/api/node/services")) {
                if(!"POST".equals(exchange.getRequestMethod())||!sameOrigin(exchange)){
                    respond(exchange,403,"application/json","{}".getBytes(StandardCharsets.UTF_8));return;
                }
                byte[] body=exchange.getRequestBody().readNBytes(8193);
                if(body.length>8192){respond(exchange,413,"application/json","{}".getBytes(StandardCharsets.UTF_8));return;}
                JsonNode request=JSON.readTree(body);
                String id=request.path("node").asText(""),services=request.path("services").asText("").strip();
                if(services.length()>2000||services.chars().anyMatch(c->Character.isISOControl(c)&&c!='\n'&&c!='\t')){
                    terminalError(exchange,new IOException("Invalid services"));return;
                }
                try{
                    updateInfoField(id,"services",services);
                    ObjectNode result=JSON.createObjectNode();result.put("node",id);result.put("services",services);
                    respond(exchange,200,"application/json",JSON.writeValueAsBytes(result));
                }catch(IOException error){terminalError(exchange,error);}
            } else {
                Path file=staticFile(path);
                if (file==null||!Files.isRegularFile(file)) {respond(exchange,404,"text/plain",new byte[0]);return;}
                String mime=path.endsWith(".js")?"text/javascript":path.endsWith(".css")?"text/css":
                    path.endsWith(".html")||path.equals("/")?"text/html":"application/octet-stream";
                respond(exchange,200,mime,Files.readAllBytes(file));
            }
        } catch (IOException error) {
            // The browser may cancel a full-chain refresh after headers were sent.
            exchange.close();
        } catch (Exception error) {
            respond(exchange,500,"application/json","{\"error\":\"Dashboard request failed\"}".getBytes(StandardCharsets.UTF_8));
        }
    }

    private boolean sameOrigin(HttpExchange exchange){
        String origin=exchange.getRequestHeaders().getFirst("Origin");
        int port=server.getAddress().getPort();
        return ("http://127.0.0.1:"+port).equals(origin)||("http://localhost:"+port).equals(origin);
    }
    private static String query(HttpExchange exchange,String name){
        String raw=exchange.getRequestURI().getRawQuery();if(raw==null)return "";
        for(String item:raw.split("&")){String[] pair=item.split("=",2);
            if(pair[0].equals(name)&&pair.length==2)return java.net.URLDecoder.decode(pair[1],StandardCharsets.UTF_8);}
        return "";
    }
    private static void terminalError(HttpExchange exchange,IOException error)throws IOException{
        ObjectNode message=JSON.createObjectNode();message.put("error",error.getMessage());
        respond(exchange,409,"application/json",JSON.writeValueAsBytes(message));
    }

    private synchronized void updateMnemonic(String id,String name)throws IOException{
        updateInfoField(id,id.startsWith("cluster:")?"name":"mnemonic",name);
    }

    private synchronized void updateInfoField(String id,String key,String value)throws IOException{
        Path file=auth.resolve("AgentOrchInfo.json");
        JsonNode info=JSON.readTree(Files.readAllBytes(file));
        JsonNode record=id.startsWith("cluster:")?
            info.path("clusters").path(id.substring(8)):info.path("machines").path(id);
        if(!record.isObject())throw new IOException("Unknown node");
        if(key.equals("services")&&id.startsWith("cluster:"))throw new IOException("Cluster has no services");
        ((ObjectNode)record).put(key,value);
        Path temp=Files.createTempFile(auth,".agentorch-info-",".json");
        try{
            Files.setPosixFilePermissions(temp,Files.getPosixFilePermissions(file));
            Files.write(temp,JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(info));
            Files.move(temp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{Files.deleteIfExists(temp);}
    }

    private Path staticFile(String request) {
        return switch (request) {
            case "/","/index.html" -> project.resolve("dashboard/dashboard.html");
            case "/layout.js" -> project.resolve("dashboard/layout.js");
            case "/cards.js" -> project.resolve("dashboard/dist/cards.js");
            case "/detail.js" -> project.resolve("dashboard/dist/detail.js");
            case "/detail.css" -> project.resolve("dashboard/dist/detail.css");
            case "/card.html" -> project.resolve("dashboard/card.html");
            case "/detail.html" -> project.resolve("dashboard/detail.html");
            default -> null;
        };
    }

    private static void respond(HttpExchange exchange,int code,String mime,byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type",mime+"; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control","no-store");
        exchange.sendResponseHeaders(code,body.length);
        try (var output=exchange.getResponseBody()) {output.write(body);}
    }

    private ObjectNode state(JsonNode config,JsonNode info) throws IOException {
        return new ProbeEngine(config,info,graph(config,info),
            Path.of(System.getProperty("agentorch.sshpass","/tmp/agentorch-sshpass/usr/bin/sshpass"))).probe();
    }

    public void start() {server.start();}

    public static void main(String[] args) throws Exception {
        Path project=Path.of(System.getProperty("agentorch.project", ".")).toAbsolutePath();
        Path auth=Path.of(System.getProperty("agentorch.auth", System.getProperty("user.home")+"/.config/agentorch"));
        int port=Integer.parseInt(System.getProperty("agentorch.port","8766"));
        new DashboardServer(project,auth,port).start();
        System.out.println("AgentOrch Java dashboard listening on 127.0.0.1:"+port);
    }
}
