package dev.vklab.lab;

import android.content.Context;
import android.content.Intent;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.zip.ZipOutputStream;
import org.json.*;
import static dev.vklab.lab.ProjectSkills.*;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioAiChecks.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Synthetic data only. No provider, live pairing, approval or user account changes. */
final class SkillChecks {
    private static final String ROOT=".agents/skills/check-frame/", ID="check-frame";
    static void run(StudioAiChecks test,Context ctx)throws Exception{
        String source="#include <cstdio>\nint main(){puts(\"SKILL-ISOLATION-42\");}\n";
        Project clean=new Project("Skill test","cpp",Map.of(Project.ENTRY,source)).check();
        String text="---\r\nname: check-frame\r\ndescription: >-\r\n  验证帧\r\n  rendering\r\nmetadata:\r\n  version: '1'\r\n---\r\n# 说明\nprivate-42";
        check(description(ID,text).equals("验证帧 rendering"),"YAML folded value");
        check(description(ID,template(ID,"Check: \"test\"")).equals("Check: \"test\""),"template");
        for(String bad:List.of("name: wrong","name: check-frame\nname: check-frame","name: !bad check-frame",
                "name: &anchor check-frame","name: [check-frame]","name: check-frame\nmetadata: *x"))
            invalid("bad YAML",()->description(ID,"---\n"+bad+"\ndescription: ok\n---\nbody"));
        for(String invalid:List.of(".agents/test.md",".git/config.md","sub/.agents/skills/a/SKILL.md",
                ROOT+"../a.md",ROOT+"scripts/a.sh",ROOT+"scripts/a.py",".agents/skills/bad--name/SKILL.md",
                ".agents/skills/SKILL.md","/README.md",ROOT+"references//a.md"))
            check(!Project.deviceFileName(invalid),"unsafe path "+invalid);
        var p=clean.copy();
        p.files.put(path(ID),text);
        p.files.put(ROOT+"references/guide.md","ref-private 🧪");
        p.files.put(ROOT+"assets/bad.cpp","int studio_main(){not valid C++}");
        p.files.put(ROOT+"assets/bad.frag","not a shader");
        p.files.put(ROOT+"assets/private.glb",BOX);
        p.files.put("AGENTS.md","private-rules");
        p.files.put("README.md","private-note");
        p.files.put("private-folder/notes/budget.md","hidden");
        p.folders.add(ROOT+"empty");
        p.check();
        check(p.sameCode(clean)&&!p.graphics()&&!p.id().equals(clean.id()),"build isolation and revision");
        check(p.codeOnly().folders.isEmpty(),"document-only folders in outgoing project");
        check(p.buildInputs().folders.contains("private-folder/notes"),"compiler dropped ordinary directory");
        var shared=p.copy();
        shared.files.put("private-folder/math.cpp","int example;");
        shared.folders.add("private-folder/notes/export");
        shared.check();
        check(shared.codeOnly().folders.equals(Set.of("private-folder","private-folder/notes","private-folder/notes/export")),
                "mixed and empty folders must survive filtering");
        check(!StudioActions.needsExportChoice(clean,ShareFormat.ZIP)&&!StudioActions.needsExportChoice(p,ShareFormat.LOG),
                "ordinary handoff should stay available");
        String key="skill-test-"+UUID.randomUUID()+".json";
        try{
            p.store(ctx,key);
            sameTree(p,Project.load(ctx,key),"stored Markdown");
        }finally{ctx.deleteFile(key);}
        check(completions(p).equals(List.of("$check-frame")),"completion");
        var single=SkillBundle.read(new ByteArrayInputStream(text.getBytes(UTF_8)));
        check(single.id().equals(ID)&&single.files().get(ENTRY).equals(text),"raw SKILL.md");
        var flat=new ByteArrayOutputStream();
        try(var zip=new ZipOutputStream(flat)){
            Project.write(zip,"SKILL.md",text.getBytes(UTF_8));
            Project.write(zip,"references/test.md","ref".getBytes(UTF_8));
        }
        check(SkillBundle.read(new ByteArrayInputStream(flat.toByteArray())).files().size()==2,"flat ZIP");
        var bundle=SkillBundle.from(p,ID);
        var bytes=new ByteArrayOutputStream();
        bundle.write(bytes);
        var imported=SkillBundle.read(new ByteArrayInputStream(bytes.toByteArray()));
        check(imported.files().equals(bundle.files())&&imported.folders().equals(bundle.folders()),"skill ZIP");
        check(imported.rename("new-id").merge(clean,false).files.containsKey(path("new-id")),"renamed skill");
        invalid("duplicate",()->imported.merge(p,false));
        var poisoned=new ByteArrayOutputStream();
        try(var zip=new ZipOutputStream(poisoned)){
            Project.write(zip,ID+"/SKILL.md",text.getBytes(UTF_8));
            Project.write(zip,ID+"/../skip.md",new byte[0]);
        }
        invalid("ZIP escape",()->SkillBundle.read(new ByteArrayInputStream(poisoned.toByteArray())));
        // Standalone selector over a synthetic in-memory project, never connected to the editor.
        var store=new ProjectSkills();
        check(store.catalog(p,true,0).getJSONArray("skills").length()==0,"default off");
        var item=item(p,ID);
        check(mentions(p,"$check-frame 请检查").contains(ID),"mention");
        invalid("default read",()->store.read(p,false,ID,"",0));
        var updates=new LinkedHashMap<Item,Boolean>();
        updates.put(item,true);
        updates.put(item(p,"absent"),true);
        invalid("partial grant",()->store.select(p,updates,Use.ATTACH));
        check(store.names(Use.ATTACH).isEmpty(),"atomic choices");
        store.select(p,item,Use.AUTO,true);
        check(!store.catalog(p,false,0).toString().contains("private-42"),"lazy index");
        check(store.read(p,false,ID,"",0).getString("text").equals(text),"explicit read");
        check(store.read(p,false,ID,"references/guide.md",0).getString("text").contains("ref-private"),"read reference");
        invalid("outside references",()->store.read(p,false,ID,"assets/bad.cpp",0));
        invalid("traversal",()->store.read(p,false,ID,"references/../SKILL.md",0));
        invalid("external separation",()->store.read(p,true,ID,"",0));
        store.select(p,item,Use.ATTACH,true);
        check(!store.has(ID,Use.AUTO)&&store.attached(p,Use.ATTACH,true,10000).toString().contains("ref-private"),"chat docs");
        String preview=SharePrompt.chat(new AiPackage("",p,"",java.util.List.of()));
        check(!preview.contains("private")&&!preview.contains("check-frame"),"private documents leaked");
        String patch=obj("action","edit","edits",new JSONArray().put(obj("path","main.cpp","old","42","new","43"))).toString();
        Project restored=Project.chatReply(patch,p).project();
        check(restored.source().contains("43")&&restored.files.get(path(ID)).equals(text)&&restored.folders.equals(p.folders),"preview retention");
        check(!store.share(p,true,"go","",java.util.List.of()).copyText().contains("private"),"share is separate");
        store.select(p,item,Use.SHARE,true);
        for(ShareFormat fmt:List.of(ShareFormat.STUDIO,ShareFormat.JSON,ShareFormat.ZIP)){
            check(StudioActions.needsExportChoice(p,fmt),"automatic export would include private documents");
            bytes.reset();fmt.writeProject(p,"",bytes);
            sameTree(p,Project.read(bytes.toByteArray()),"export "+fmt.title);
            var ai=store.share(p,true,"check","",java.util.List.of());
            check(ai.delivery().contains(AiPackage.revision(p)),"patch base reflects private snapshot");
            bytes.reset();fmt.writePackage(ai,bytes);
            Project back=Project.read(bytes.toByteArray());
            check(back.files.size()==3&&back.files.containsKey(path(ID))&&!back.files.containsKey(RULES)&&
                    !back.folders.contains("private-folder"),"AI scope "+fmt.title);
            sameTree(p,back.preserveLocalFiles(p),"AI round trip");
        }
        var modified=p.copy();modified.files.put(ROOT+"references/guide.md","changed");
        invalid("updated references",()->store.read(modified,false,ID,"",0));
        mcp();
        var a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        var ui=(StudioUi)field(a,"ui");
        var runner=(DeviceRunner)field(a,"deviceRunner");
        var original=new Project[1];
        try{
            test.awaitUi(a::foreground,"editor");
            var results=new ArrayBlockingQueue<JSONObject>(1);
            test.runOnMainSync(()->{
                original[0]=a.current().copy();
                a.loadDraft(p.copy());
                a.ai();
                var assistant=(Assistant)uncheckedField(a,"assistant");
                var prompt=(android.widget.EditText)uncheckedField(assistant.codex,"input");
                var suggestions=(android.widget.MultiAutoCompleteTextView)prompt;
                check(suggestions.getAdapter().getCount()==1,"editor completion");
                a.codePage();
                check(a.modify(clean.copy(),Project.ENTRY)&&suggestions.getAdapter().getCount()==0,"stale completion");
                check(a.modify(p.copy(),Project.ENTRY)&&suggestions.getAdapter().getCount()==1,"new completion");
                a.select(path(ID));
                var actions=new StudioActions(a,ui,runner,false);
                try{
                    for(String file:List.of("README.md",path(ID))){
                        for(String op:List.of("edit","write")){
                            var denied=obj("action",op,"path",file,"text","");
                            if(op.equals("edit"))denied.put("old",p.files.get(file));
                            try{actions.confirmation(denied);throw new AssertionError("unselected document offered for review");}
                            catch(IOException expected){check("文档未选中".equals(expected.getMessage()),"preflight denial");}
                            try{actions.execute(denied);throw new AssertionError("unselected document modified");}
                            catch(IOException expected){check("文档未选中".equals(expected.getMessage()),"execution denial");}
                        }
                    }
                    var visible=actions.execute(obj("action","list"));
                    check(visible.optInt("total")==1&&actions.state().optInt("files")==1,"private list or count leaked");
                    check(actions.execute(obj("action","find","text","private")).getJSONArray("matches").length()==0,"find leaked");
                    try{actions.execute(obj("action","read","path",path(ID)));throw new AssertionError("generic read");}
                    catch(IOException expected){}
                }catch(Exception bad){throw new AssertionError(bad);}
                runner.start(p,"",results::offer);
                ui.editor.append("\n# Edited");
                check(runner.active(),"document edit stopped build");
            });
            test.awaitUi(()->!runner.active(),"skill console");
            String output=ui.console.getText().toString();
            check(results.element().optInt("exitCode",-1)==0&&output.contains("SKILL-ISOLATION-42"),output);
            var work=ctx.getFilesDir().toPath().resolve("native-build/project");
            check(!Files.exists(work.resolve(".agents"))&&!Files.exists(work.resolve("README.md")),"compiler copied docs");
        }finally{
            test.runOnMainSync(()->{runner.stop();if(original[0]!=null){a.loadDraft(original[0]);a.persist();}a.finish();});
        }
    }
    private static Object uncheckedField(Object object,String key){
        try{return field(object,key);}catch(Exception error){throw new AssertionError(error);}
    }
    private static void mcp()throws Exception{
        var mcp=new McpServer("2025-11-25","000000",obj());
        mcp.handle(obj("method","notifications/initialized"),null);
        var request=obj("id",1,"method","tools/call","params",obj("name","inspect","arguments",obj("topic","skill","name",ID)));
        int[] calls={0};
        McpServer.Calls stub=(op,body)->{
            check(op.equals("skills")&&body.optString("command").contains("skill_read"),"unexpected operation");
            calls[0]++;
            return new LocalBridge.Result(200,false,"{}".getBytes(UTF_8));
        };
        check(mcp.handle(request,stub).has("result")&&calls[0]==1,"MCP read");
        request.getJSONObject("params").getJSONObject("arguments").put("action","run");
        // Invalid tool arguments are an MCP tool failure, not a JSON-RPC transport error.
        var failure=mcp.handle(request,stub).getJSONObject("result");
        check(failure.getBoolean("isError")&&calls[0]==1,"MCP confused deputy");
    }
}
