package agentorch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

final class WordNative {
    record Request(ObjectNode json, Map<String,Path> assets, Path pdf) {}

    static Request parse(String[] args) throws IOException {
        boolean save=args[args.length-1].equals("--save");
        int count=args.length-(save?1:0);
        String action=args[2];
        if(count!=(action.equals("inspect")?4:5)||save&&!List.of("section","sections").contains(action))
            throw new IOException("Invalid native Word arguments");
        ObjectNode request=Registry.JSON.createObjectNode().put("action",action).put("document",args[3]).put("save",save);
        Map<String,Path> assets=new LinkedHashMap<>();
        Path file=count==5?Path.of(args[4]).toAbsolutePath():null;
        if(List.of("com","section","sections").contains(action)){
            JsonNode payload=Registry.JSON.readTree(file.toFile());
            if(!payload.isObject())throw new IOException("Expected a JSON request object");
            List<String> fields=switch(action){
                case "com" -> List.of("path","root","op","member","value","each","where");
                case "sections" -> List.of("start","sections");
                default -> List.of("start","title","blocks","counts");
            };
            for(String field:fields)if(payload.has(field))request.set(field,payload.get(field));
            if(!action.equals("com")){
                JsonNode sections=action.equals("sections")?request.path("sections"):
                    Registry.JSON.createArrayNode().add(request);
                if(!request.path("start").canConvertToInt()||!sections.isArray()||sections.isEmpty())
                    throw new IOException("Section request requires start and section data");
                for(JsonNode section:sections){
                    if(!section.path("blocks").isArray()||!section.path("counts").isObject())
                        throw new IOException("Section requires blocks and counts");
                    for(JsonNode block:section.path("blocks"))if(block.path("kind").asText().equals("image")){
                        String name=block.path("file").asText();
                        if(!name.matches("[A-Za-z0-9][A-Za-z0-9_.-]*")||name.contains("..")||
                           !name.matches("(?i).+\\.(png|jpe?g|gif|bmp|tiff?|emf|wmf)"))
                            throw new IOException("Invalid image filename");
                        Path asset=file.getParent().resolve(name);
                        if(!Files.isRegularFile(asset))throw new IOException("Missing image: "+name);
                        assets.put(name,asset);
                    }
                }
            }
        }
        return new Request(request,assets,action.equals("pdf")?file:null);
    }

    static void run(JsonNode config,JsonNode route,Request request) throws IOException {
        Path pins=TerminalService.pinnedHosts(config);
        String name="AgentOrch-Word-"+UUID.randomUUID();
        String dir="C:\\ProgramData\\AgentOrch\\"+name;
        try {
            command(config,route,pins,"New-Item -ItemType Directory -Path '"+dir+"' | Out-Null",null,null);
            Path runtime=Path.of("runtime/windows");
            byte[] source=Files.readAllBytes(runtime.resolve("word_native.ps1"));
            byte[] bom=new byte[source.length+3];bom[0]=(byte)0xef;bom[1]=(byte)0xbb;bom[2]=(byte)0xbf;
            System.arraycopy(source,0,bom,3,source.length);
            upload(config,route,pins,dir,"word_native.ps1",bom);
            upload(config,route,pins,dir,"word_hidden.vbs",Files.readAllBytes(runtime.resolve("word_hidden.vbs")));
            upload(config,route,pins,dir,"request.json",Registry.JSON.writeValueAsBytes(request.json()));
            for(var asset:request.assets().entrySet())
                upload(config,route,pins,dir,asset.getKey(),Files.readAllBytes(asset.getValue()));
            String worker="""
                $ErrorActionPreference='Stop'
                if([Diagnostics.Process]::GetCurrentProcess().SessionId -eq 0){exit 1}
                try {$value=& 'DIR\\word_native.ps1' -RequestPath 'DIR\\request.json'}
                catch {$value=@{error=$_.Exception.Message;line=$_.InvocationInfo.ScriptLineNumber} | ConvertTo-Json -Compress}
                [IO.File]::WriteAllText('DIR\\result.tmp',($value -join "`n"),[Text.UTF8Encoding]::new($false))
                [IO.File]::Move('DIR\\result.tmp','DIR\\result.json')
                """.replace("DIR",dir);
            String task="""
                $name='NAME'
                $out='DIR\\result.json'
                $scheduler=New-Object -ComObject Schedule.Service
                $scheduler.Connect()
                $root=$scheduler.GetFolder('\\')
                $definition=$scheduler.NewTask(0)
                $user=[Security.Principal.WindowsIdentity]::GetCurrent().Name
                $definition.Principal.UserId=$user
                $definition.Principal.LogonType=3
                $definition.Principal.RunLevel=0
                $action=$definition.Actions.Create(0)
                $action.Path="$env:SystemRoot\\System32\\wscript.exe"
                $action.Arguments='//B //NoLogo "DIR\\word_hidden.vbs" TASK'
                $registered=$root.RegisterTaskDefinition($name,$definition,2,$user,$null,3)
                try {
                  $instance=$registered.Run($null)
                  for($i=0;$i -lt 480 -and !(Test-Path -LiteralPath $out);$i++){
                    Start-Sleep -Milliseconds 250
                    if($registered.State -eq 3 -and $registered.LastTaskResult -ne 0){throw 'Word worker failed'}
                  }
                  if(!(Test-Path -LiteralPath $out)){throw 'Word timeout. Inspect before retrying.'}
                } finally {
                  $registered.Stop(0)
                  $root.DeleteTask($name,0)
                }
                """.replace("NAME",name).replace("DIR",dir).replace("TASK",encode(worker));
            command(config,route,pins,task,null,null);
            Path result=Files.createTempFile("agentorch-word-", ".json");
            try {
                download(config,route,pins,dir+"\\result.json",result);
                JsonNode reply=Registry.JSON.readTree(result.toFile());
                if(reply==null)throw new IOException("Empty Word response");
                if(reply.has("error"))throw new IOException(reply.path("error").asText());
                if(request.pdf()!=null){
                    Path staged=Files.createTempFile(request.pdf().getParent(),".agentorch-word-", ".pdf");
                    try {
                        download(config,route,pins,dir+"\\review.pdf",staged);
                        try(var input=Files.newInputStream(staged)){
                            if(!new String(input.readNBytes(5),StandardCharsets.US_ASCII).equals("%PDF-"))
                                throw new IOException("Word did not return a PDF");
                        }
                        Files.move(staged,request.pdf(),java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    }finally{Files.deleteIfExists(staged);}
                }
                System.out.println(reply);
            }finally{Files.deleteIfExists(result);}
        }finally{
            try{command(config,route,pins,"Remove-Item -LiteralPath '"+dir+"' -Recurse -Force -ErrorAction SilentlyContinue",null,null);}
            catch(IOException error){System.err.println("Could not clean up Word staging directory: "+dir);}
            Files.deleteIfExists(pins);
        }
    }

    private static String encode(String script){
        return Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_16LE));
    }

    private static void upload(JsonNode config,JsonNode route,Path pins,String dir,String name,byte[] bytes) throws IOException {
        Path file=Files.createTempFile("agentorch-upload-", ".txt");
        try {
            Files.write(file,Base64.getEncoder().encode(bytes));
            String script="$buffer=New-Object char[] "+Files.size(file)+";"+
                "if([Console]::In.ReadBlock($buffer,0,$buffer.Length) -ne $buffer.Length){throw 'Truncated upload'};"+
                "[IO.File]::WriteAllBytes('"+dir+"\\"+name+"',[Convert]::FromBase64String((-join $buffer)))";
            command(config,route,pins,script,file,null);
        }finally{Files.deleteIfExists(file);}
    }

    private static void download(JsonNode config,JsonNode route,Path pins,String remote,Path output) throws IOException {
        Path text=Files.createTempFile("agentorch-download-", ".txt");
        try {
            command(config,route,pins,"[Console]::Write([Convert]::ToBase64String([IO.File]::ReadAllBytes('"+remote+"')))",null,text);
            try(var input=Base64.getDecoder().wrap(Files.newInputStream(text));var target=Files.newOutputStream(output)){
                input.transferTo(target);
            }
        }finally{Files.deleteIfExists(text);}
    }

    private static void command(JsonNode config,JsonNode route,Path pins,String script,Path input,Path output) throws IOException {
        var args=SshRoute.command(config,route,pins,"command");
        args.add("powershell.exe -NoProfile -NonInteractive -EncodedCommand "+encode("$ErrorActionPreference='Stop';$ProgressPreference='SilentlyContinue';\n"+script));
        var builder=new ProcessBuilder(args).redirectInput((input==null?Path.of("/dev/null"):input).toFile())
            .redirectError(ProcessBuilder.Redirect.INHERIT);
        if(output==null)builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        else builder.redirectOutput(output.toFile());
        String password=config.path("credentials").path(route.path("credential").asText()).path("password").asText();
        if(!password.isEmpty())builder.environment().put("SSHPASS",password);
        Process process=builder.start();
        try{
            if(!process.waitFor(145,TimeUnit.SECONDS)||process.exitValue()!=0)
                throw new IOException("Native Word SSH operation failed. Inspect before retrying.");
        }catch(InterruptedException error){
            Thread.currentThread().interrupt();throw new IOException("Word operation interrupted",error);
        }finally{if(process.isAlive())process.destroyForcibly();}
    }
}
