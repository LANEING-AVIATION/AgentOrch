package agentorch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Scanner;

import static agentorch.ProbeEngine.s;

final class Manage {
    private final Registry registry;
    private final JsonNode schema;
    private final Scanner input;
    Manage(Registry registry,Scanner input) throws IOException {
        this.input=input;
        this.registry=registry;
        schema=Registry.JSON.readTree(Path.of("java/schema.json").toFile());
    }

    String ask(String prompt) {
        System.out.print(prompt+" ");
        return input.nextLine().strip();
    }

    int choose(String title,List<String> options) {
        System.out.println("\n"+title);
        for(int i=0;i<options.size();i++)System.out.println((i+1)+". "+options.get(i));
        while(true){
            String value=ask("0. 返回 / 编号");
            if(value.matches("[0-9]{1,6}")&&Integer.parseInt(value)<=options.size())return Integer.parseInt(value)-1;
        }
    }

    private List<String> keys(JsonNode table) {
        List<String> result=new ArrayList<>();
        if(table.isArray())for(JsonNode item:table)result.add(item.path("id").asText(item.path("host").asText()));
        else table.fieldNames().forEachRemaining(result::add);
        return result;
    }

    private JsonNode scalar(String type,JsonNode current) throws IOException {
        if(type.startsWith("ref:")||List.of("machine","project","route").contains(type)){
            String name=switch(type.replace("ref:","")){
                case "machine" -> "machines";
                case "project" -> "projects";
                case "route" -> "routes";
                case "cluster" -> "clusters";
                case "subnet" -> "subnets";
                case "credential" -> "credentials";
                case "host_key" -> "host_keys";
                default -> throw new IOException("Unknown reference");
            };
            List<String> options=keys(registry.table(name));
            int choice=choose("选择 "+name,options);
            return choice<0?current:TextNode.valueOf(options.get(choice));
        }
        if(type.equals("platform"))type="choice:windows,linux";
        if(type.startsWith("choice:")){
            List<String> options=List.of(type.substring(7).split(","));
            int choice=choose("选择值",options);
            return choice<0?current:TextNode.valueOf(options.get(choice));
        }
        if(type.equals("bool")){
            int choice=choose("选择值",List.of("是","否"));
            return choice<0?current:Registry.JSON.getNodeFactory().booleanNode(choice==0);
        }
        String value;
        if(type.equals("secret")){
            if(System.console()==null)throw new IOException("需要交互终端输入凭据");
            value=new String(System.console().readPassword("新值（回车保留，- 清空） "));
        }else value=ask("新值（回车保留，- 清空）");
        if(value.isEmpty())return current;
        if(value.equals("-"))return null;
        if(type.equals("port"))return Registry.JSON.getNodeFactory().numberNode(RelayProfile.port(TextNode.valueOf(value)));
        return TextNode.valueOf(value);
    }

    private JsonNode field(String type,JsonNode current) throws IOException {
        if(type.startsWith("dict:")){
            ObjectNode object=current!=null&&current.isObject()?(ObjectNode)current:Registry.JSON.createObjectNode();
            edit(object,schema.path("NESTED").path(type.substring(5)));
            return object;
        }
        if(!type.startsWith("list:"))return scalar(type,current);
        String kind=type.substring(5);
        if(schema.path("NESTED").has(kind))kind="dict:"+kind;
        ArrayNode list=current!=null&&current.isArray()?(ArrayNode)current:Registry.JSON.createArrayNode();
        while(true){
            List<String> names=new ArrayList<>();
            for(JsonNode value:list)names.add(value.isTextual()?value.asText():value.path("id").asText("记录 "+(names.size()+1)));
            names.add("新增");
            int choice=choose("列表",names);
            if(choice<0)return list;
            if(choice==list.size()){
                JsonNode value=field(kind,null);
                if(value!=null)list.add(value);
            }else{
                int action=choose("操作",List.of("修改","删除"));
                if(action==1)list.remove(choice);
                if(action==0)list.set(choice,field(kind,list.get(choice)));
            }
        }
    }

    private void edit(ObjectNode object,JsonNode fields) throws IOException {
        List<String> keys=keys(fields);
        while(true){
            List<String> labels=new ArrayList<>();
            for(String key:keys){
                JsonNode value=object.path(key);
                String label=value.isMissingNode()?"—":s(fields,key).equals("secret")?"已设置":
                        value.isContainerNode()?value.size()+" 项":value.asText();
                labels.add(key+"  "+label);
            }
            int choice=choose("编辑字段，0 完成",labels);
            if(choice<0)return;
            String key=keys.get(choice);
            JsonNode value=field(s(fields,key),object.get(key));
            if(value==null)object.remove(key);else object.set(key,value);
        }
    }

    private void collection(String name) throws IOException {
        JsonNode table=registry.table(name);
        if(table.isMissingNode())table=registry.config.putArray(name);
        List<String> names=keys(table);
        int action=choose(name,List.of("查看","添加","修改","删除"));
        if(action<0)return;
        if(action==0){names.forEach(System.out::println);return;}
        int index=action==1?-1:choose("选择记录",names);
        if(action!=1&&index<0)return;
        String id=index>=0?names.get(index):table.isObject()?ask("唯一 ID / 主 MAC"):"";
        if(action==1&&table.isObject()&&(id.isBlank()||table.has(id)))throw new IOException("ID 空白或重复");
        if(action==3){
            if(!ask("输入 DELETE 确认删除").equals("DELETE"))return;
            if(table.isObject())((ObjectNode)table).remove(id);else ((ArrayNode)table).remove(index);
        }else{
            ObjectNode record=action==1?Registry.JSON.createObjectNode():(ObjectNode)(table.isObject()?table.get(id):table.get(index));
            if(action==1&&name.equals("machines"))record.putArray("aliases").addObject().put("type","mac").put("value",id);
            edit(record,schema.path("SCHEMAS").path(name));
            if(action==1){
                if(table.isObject())((ObjectNode)table).set(id,record);else ((ArrayNode)table).add(record);
            }
        }
        registry.save();
        System.out.println("已保存");
    }

    static void run(Path directory) throws IOException {
        Scanner terminal=new Scanner(System.in);
        List<String> options=new ArrayList<>(List.of("通过 SSH 添加节点","可达节点","校验配置","进入 WSL","登记 WSL"));
        JsonNode schema=Registry.JSON.readTree(Path.of("java/schema.json").toFile());
        for(JsonNode item:schema.path("COLLECTIONS"))options.add(item.path(1).asText());
        while(true){
            Registry registry=new Registry(directory,Registry.JSON.readTree(directory.resolve("AgentOrch.json").toFile()),
                    Registry.JSON.readTree(directory.resolve("AgentOrchInfo.json").toFile()));
            Manage menu=new Manage(registry,terminal);
            int index=menu.choose("AgentOrch",options);
            if(index<0)return;
            try {
                switch(index){
                    case 0 -> Enrollment.add(registry,menu.ask("起点 MAC"),menu.ask("目标 IP"),menu);
                    case 1 -> new SshAccess(registry.config,registry.info).list();
                    case 2 -> {registry.validate();System.out.println("OK");}
                    case 3 -> Guest.open(registry,menu.ask("WSL ID"));
                    case 4 -> Guest.register(registry,menu);
                    default -> menu.collection(schema.path("COLLECTIONS").path(index-5).path(0).asText());
                }
            }catch(IOException error){System.err.println(error.getMessage());}
        }
    }
}
