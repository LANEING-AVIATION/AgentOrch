package agentorch;

import java.nio.file.Files;
import java.nio.file.Path;

public final class WordNativeTest {
    public static void main(String[] args) throws Exception {
        Path folder=Path.of(args[0]);
        Path section=folder.resolve("section.json");
        Files.writeString(section,"""
                {"start":1,"title":"Demo","counts":{"images":1},"blocks":[{"kind":"image","file":"diagram.png"}]}
                """);
        Files.writeString(folder.resolve("diagram.png"),"test asset");
        var parsed=WordNative.parse(new String[]{"word","demo","section","测试.docx",section.toString(),"--save"});
        assert parsed.json().path("document").asText().equals("测试.docx");
        assert parsed.json().path("save").asBoolean();
        assert parsed.assets().get("diagram.png").equals(folder.resolve("diagram.png"));
        Files.writeString(section,"""
                {"start":1,"counts":{},"blocks":[{"kind":"image","file":"../outside.png"}]}
                """);
        try {
            WordNative.parse(new String[]{"word","demo","section","测试.docx",section.toString()});
            throw new AssertionError("Accepted traversal");
        }catch(java.io.IOException expected){}
        var config=Registry.JSON.readTree("""
            {"credentials":{"login":{"identity_file":"/example/key"}},
             "host_keys":{"demo":{"alias":"demo","keys":[{"algorithm":"ssh-ed25519","public_key":"AAAA"}]}}}
            """);
        var route=Registry.JSON.readTree("""
            {"id":"demo","endpoint":"192.0.2.1","username":"test","credential":"login","host_key":"demo"}
            """);
        WordNative.run(config,route,parsed);
        assert Files.readString(folder.resolve("upload.log")).contains("\"action\":\"section\"");
        Path com=folder.resolve("com.json");
        Files.writeString(com,"{\"root\":\"document\",\"path\":[{\"name\":\"Content\"}],\"op\":\"get\"}");
        WordNative.run(config,route,WordNative.parse(new String[]{"word","demo","com","测试.docx",com.toString()}));
        assert Files.readString(folder.resolve("upload.log")).contains("\"op\":\"get\"");
        var pdf=folder.resolve("export.pdf");
        WordNative.run(config,route,WordNative.parse(new String[]{"word","demo","pdf","测试.docx",pdf.toString()}));
        assert Files.readString(pdf).startsWith("%PDF-");
        assert Files.readString(folder.resolve("upload.log")).contains("测试.docx");
        System.out.println("Native Word request validation, SSH staging and PDF export passed");
    }
}
