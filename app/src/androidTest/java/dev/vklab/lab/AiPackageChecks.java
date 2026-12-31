package dev.vklab.lab;

import android.graphics.Bitmap;
import android.content.Intent;
import java.io.*;
import java.util.*;
import java.util.zip.*;
import org.json.JSONArray;
import static java.nio.charset.StandardCharsets.UTF_8;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioAiChecks.*;

final class AiPackageChecks {
    private static Map<String,byte[]> unzip(AiPackage request)throws Exception{
        var out=new ByteArrayOutputStream();
        request.write(out);
        var items=new LinkedHashMap<String,byte[]>();
        try(var zip=new ZipInputStream(new ByteArrayInputStream(out.toByteArray()))){
            for(ZipEntry entry;(entry=zip.getNextEntry())!=null;)
                check(items.put(entry.getName(),zip.readAllBytes())==null,"duplicate creation package path");
        }
        return items;
    }
    private static byte[] reply(Map<String,byte[]> items,String prefix)throws IOException{
        var out=new ByteArrayOutputStream();
        try(var zip=new ZipOutputStream(out)){
            for(var entry:items.entrySet())if(entry.getKey().startsWith("project/"))
                Project.write(zip,prefix+entry.getKey().substring(8),entry.getValue());
        }
        return out.toByteArray();
    }
    private static void libraryRoundTrip()throws Exception{
        // Opaque transport only. The linker separately checks actual ELF and ABI.
        byte[] mapped=new byte[ProjectStorage.INLINE+1];
        new Random(41).nextBytes(mapped);
        var data=Map.of("third_party/codec/lib/x86_64/libcodec.so",mapped,
            "third_party/codec/lib/arm64-v8a/libcodec.so","YWJj".getBytes(UTF_8));
        var source=new Project("Codec","cpp",Map.of("main.cpp","int main(){}"));
        data.forEach((path,bytes)->source.files.put(path,Base64.getEncoder().encodeToString(bytes)));
        source.check();
        var request=new AiPackage("test",source,"",List.of());
        var full=new ByteArrayOutputStream();
        request.write(full);
        var items=unzip(request);
        // External tools can write project.json last.
        items.put("project/project.json",items.remove("project/project.json"));
        for(byte[] archive:List.of(full.toByteArray(),reply(items,""),reply(items,"结果/"))){
            Project restored=Project.incoming(new ByteArrayInputStream(archive),null).project();
            sameTree(source,restored,"SDK ZIP");
            for(var file:data.entrySet())try(var in=ProjectStorage.open(restored.files.get(file.getKey()))){
                check(Arrays.equals(file.getValue(),in.readAllBytes()),"raw SDK bytes "+file.getKey());
            }
        }
        invalid("nested wrapper",()->Project.read(reply(items,"outer/inner/")));
    }
    static void run(Project tree)throws Exception{
        libraryRoundTrip();
        String prompt="  保持文件结构 🌙\n只改第二行。  ";
        AiPackage blank=new AiPackage(prompt,null,"",List.of());
        var bare=unzip(blank);
        var jsonBytes=new ByteArrayOutputStream();
        blank.writeJson(jsonBytes);
        var json=new org.json.JSONObject(jsonBytes.toString(UTF_8));
        check(blank.filename(ShareFormat.ZIP).equals("VicoFun-AI.zip")&&
            new String(bare.get("README.md"),UTF_8).startsWith("# VicoFun 创作包"),"blank creation package branding");
        for(String expected:List.of("VicoFun","Android","C++17","Vulkan","OpenXR","PICO Spatial","空白 C++","SDK 头文件",
                "TinyGLTF","<tiny_gltf_v3.h>","glTF/GLB","studio_permissions.hpp"))
            check(SharePrompt.ENVIRONMENT.contains(expected),"missing environment detail "+expected);
        String zipGuide=new String(bare.get("README.md"),UTF_8)+new String(bare.get("开发规范.md"),UTF_8)+
            new String(bare.get("交付说明.md"),UTF_8);
        for(String part:List.of(blank.copyText(),ShareFormat.ZIP.caption()+zipGuide,
                ShareFormat.STUDIO.caption()+json.getString("开发规范")+json.getString("交付说明"))){
            check(part.contains(SharePrompt.PREVIEW)&&part.indexOf(SharePrompt.ENVIRONMENT)==part.lastIndexOf(SharePrompt.ENVIRONMENT)
                &&!part.contains("terminal_pipe")&&!part.contains("Hello World")&&part.contains(SharePrompt.MISSING)
                &&part.contains(SharePrompt.REPLY)&&part.getBytes(UTF_8).length<4096,"compact read-only environment");
        }
        check(ShareFormat.JSON.caption().equals(ShareFormat.STUDIO.caption()),"one document caption");
        check(SharePrompt.DIRECT.contains("terminal_pipe")&&SharePrompt.DIRECT.contains("sdk_read"),"operator guide intact");
        check(prompt.equals(json.getString("prompt"))&&!json.has("project")&&!json.has("log")&&!json.has("screenshot"),"JSON opt-in");
        check(bare.keySet().equals(Set.of("创作需求.txt","开发规范.md","交付说明.md","README.md")),"no source, log or image");
        check(Arrays.equals(bare.get("创作需求.txt"),prompt.getBytes(UTF_8)),"verbatim request");
        check(!blank.copyText().contains("\"base\"")&&!blank.copyText().contains("assets/box.glb\":"),"no accidental patch or source");
        check(!AiPackage.preferZip(new Project("Small","cpp",Map.of("main.cpp","int main(){}"))),"small project");
        var large=tree.copy();
        byte[] model=new byte[310000];
        new Random(5).nextBytes(model);
        large.files.put("assets/模型/mesh.bin",Base64.getEncoder().encodeToString(model));
        large.check();
        var pixel=Bitmap.createBitmap(2,2,Bitmap.Config.ARGB_8888);
        var request=new AiPackage(prompt,large,"test log",List.of(AiImage.freeze("one",pixel)));
        check(request.filename(ShareFormat.ZIP).equals(large.name+"-AI.zip"),"keep the author's project name");
        check(DebugLog.format(large,null,"",null,"").startsWith("VicoFun "+BuildConfig.VERSION_NAME+"  ·  "+large.name),
            "diagnostics identify this build and project");
        check(AiPackage.preferZip(large)&&request.copyText()==null,"oversize switches to file without truncation");
        var items=unzip(request);
        jsonBytes.reset();
        request.writeJson(jsonBytes);
        json=new org.json.JSONObject(jsonBytes.toString(UTF_8));
        sameTree(large,Project.from(json.getJSONObject("project")),"JSON fallback with resources");
        var document=new ByteArrayOutputStream();
        large.writeDocument(document);
        check(json.getJSONObject("project").toString().equals(new org.json.JSONObject(document.toString(UTF_8)).toString()),
            "AI JSON must contain the same project as a standalone .vkstudio file");
        // A 0.10 prompt still identifies the same working tree after storage migration.
        var legacy=new TreeMap<String,String>();
        var sent=json.getJSONObject("project").getJSONObject("files");
        for(String key:large.files.keySet())legacy.put(key,Project.modelFile(key)?Protocol.hash(sent.getString(key)):sent.getString(key));
        String oldId=Protocol.hash(new org.json.JSONObject(legacy).toString()+large.mode+new JSONArray(new TreeSet<>(large.folders)));
        String oldBase=Protocol.hash(large.name+"\n"+oldId).substring(0,16);
        var oldEdit=obj("action","edit","base",oldBase,"edits",new JSONArray().put(
                obj("path","src/math/answer.cpp","old","6*7","new","42"))).toString().getBytes(UTF_8);
        var upgraded=Project.incoming(oldEdit,large).project();
        check(upgraded.files.get("src/math/answer.cpp").contains("return 42;"),"old revision after upgrade");
        invalid("stale old revision",()->Project.incoming(oldEdit,upgraded));
        check(prompt.equals(json.getString("prompt"))&&json.getString("log").equals("test log")&&
            json.getString("screenshot").equals(AiScreenshot.dataUrl(pixel)),"JSON selected data");
        check(Arrays.equals(items.get("screenshot.png"),AiScreenshot.png(pixel))&&
            Arrays.equals(items.get("log.txt"),"test log".getBytes(UTF_8)),"selected attachments");
        check(Arrays.equals(items.get("project/assets/模型/mesh.bin"),model),"raw model bytes");
        check(new String(items.get("交付说明.md"),UTF_8).contains(AiPackage.revision(large)),"base in ZIP");
        byte[] complete=reply(items,"");
        sameTree(large,Project.read(complete),"root ZIP reply");
        invalid("incomplete ZIP",()->Project.read(Arrays.copyOf(complete,complete.length-22)));
        sameTree(large,Project.read(reply(items,"result/")),"wrapped ZIP reply");
        byte[] unsafe=reply(items,"../");
        invalid("wrapped traversal",()->Project.read(unsafe));
        for(var format:List.of(ShareFormat.STUDIO,ShareFormat.JSON,ShareFormat.ZIP)){
            var archive=new ByteArrayOutputStream();
            format.writePackage(request,archive);
            sameTree(large,Project.read(archive.toByteArray()),"AI package import "+format);
            if(format.document())check(Arrays.equals(jsonBytes.toByteArray(),archive.toByteArray()),"AI document bytes");
            archive.reset();
            format.writeProject(large,null,archive);
            sameTree(large,Project.read(archive.toByteArray()),"project export "+format);
            if(format.document())check(Arrays.equals(document.toByteArray(),archive.toByteArray()),"project document bytes");
        }
        var noCode=new ByteArrayOutputStream();
        blank.writeJson(noCode);
        invalid("package without project",()->Project.read(noCode.toByteArray()));
        var conflicting=new org.json.JSONObject(jsonBytes.toString(UTF_8)).put("files",new org.json.JSONObject());
        invalid("ambiguous package",()->Project.read(conflicting.toString().getBytes(UTF_8)));
        var nested=new org.json.JSONObject(jsonBytes.toString(UTF_8)).put("project",json);
        invalid("nested package",()->Project.read(nested.toString().getBytes(UTF_8)));
        var unexpected=new ByteArrayOutputStream();
        try(var out=new ZipOutputStream(unexpected)){
            for(var entry:items.entrySet())Project.write(out,entry.getKey(),entry.getValue());
            Project.write(out,"unrelated.bin",model);
        }
        invalid("unknown package attachment",()->Project.read(unexpected.toByteArray()));
        var small=new AiPackage(prompt,tree,"",List.of());
        String base=AiPackage.revision(tree);
        var withImage=new AiPackage(prompt,tree,"",List.of(AiImage.freeze("one",pixel)));
        String copy=small.copyText(),note="仅发送文字，未包含所选参考图。\n";
        String photo=withImage.copyText(true);
        check(copy.startsWith("需求\n"+prompt+"\n")&&copy.contains(tree.shareData().toString())&&copy.endsWith(small.delivery())
            &&copy.contains("\"base\":\""+base+"\"")&&copy.indexOf(base)==copy.lastIndexOf(base),"one applicable revision");
        check(photo.contains("随附参考图 1 张")&&!photo.contains(note)&&photo.endsWith(small.delivery()),"image delivery scope");
        var text=Assistant.textIntent(withImage.copyText());
        check(Intent.ACTION_SEND.equals(text.getAction())&&"text/plain".equals(text.getType())
            &&text.getStringExtra(Intent.EXTRA_TEXT).contains(note)&&text.getStringExtra(Intent.EXTRA_TEXT).replace(note,"").equals(copy)
            &&!text.hasExtra(Intent.EXTRA_STREAM)&&text.getClipData()==null
            &&text.getComponent()==null&&text.getPackage()==null,"plain text only, no forced receiver");
        check(small.copyText().contains(base)&&small.copyText().contains("result.zip")&&
            small.copyText().contains("result.vkstudio"),"adaptive copy");
        String file="src/math/answer.cpp";
        var edits=new JSONArray().put(obj("path",file,"old","6*7","new","21*2"))
            .put(obj("path",file,"old","21*2","new","42"));
        String edit=obj("action","edit","base",base,"edits",edits).toString();
        var incoming=Project.incoming(("```json\n"+edit+"\n```").getBytes(UTF_8),tree);
        check(incoming.edits().length()==2,"structured edit preview");
        Project expected=tree.copy();
        expected.files.put(file,expected.files.get(file).replace("6*7","42"));
        sameTree(expected,incoming.project(),"sequential edits");
        String replyText="已修改。\r\n```json\r\n"+edit+"\r\n```\r\n请确认。";
        sameTree(expected,Project.incoming(replyText.getBytes(UTF_8),tree).project(),"prose around edit");
        String program="#include <cstdio>\nint main(){ return 42; }";
        String fenced="示例\n```cpp\n"+program+"\n```\n";
        check(Project.incoming(fenced.getBytes(UTF_8),tree).project().source().equals(program),"prose around C++");
        invalid("multiple blocks",()->Project.incoming((fenced+replyText).getBytes(UTF_8),tree));
        invalid("partial block",()->Project.incoming(("```cpp\n"+program).getBytes(UTF_8),tree));
        invalid("prose mentioning include",()->Project.incoming("请添加 #include <cstdio>".getBytes(UTF_8),tree));
        invalid("paste outgoing request",()->Project.incoming(small.copyText().getBytes(UTF_8),tree));
        String prefix="unchanged\n".repeat(100);
        String preview=StudioActivity.previewEdit(prefix+"return 41;",prefix+"return 42;");
        check(preview.contains("return 41;")&&preview.contains("return 42;"),"show late change");
        invalid("stale patch",()->Project.incoming(edit.getBytes(UTF_8),expected));
        var invalidChanges=List.of(
            obj("path",file,"old","","new","x"),
            obj("path",file,"old","n","new","x"),
            obj("path",file,"old","6*0","new","x"),
            obj("path","../main.cpp","old","int","new","x"),
            obj("path","assets/box.glb","old",tree.files.get("assets/box.glb"),"new","YWI="),
            obj("path",file,"old","21*2","new","bad\0text"));
        for(int i=0;i<invalidChanges.size();i++){
            var rows=new JSONArray().put(edits.get(0)).put(invalidChanges.get(i));
            byte[] bad=obj("action","edit","base",base,"edits",rows).toString().getBytes(UTF_8);
            invalid("invalid edit "+i,()->Project.incoming(bad,tree));
        }
        invalid("missing base",()->Project.incoming(edit.replace(base,"").getBytes(UTF_8),tree));
        String duplicate=edit.replace("\"path\":","\"path\":\"main.cpp\",\"path\":");
        invalid("duplicate path field",()->Project.incoming(duplicate.getBytes(UTF_8),tree));
        check(AiPackage.revision(tree).equals(base)&&tree.files.get(file).contains("6*7"),"original unchanged");
    }
}
