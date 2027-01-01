package dev.vklab.lab;

import android.content.res.AssetManager;
import android.os.Handler;
import java.io.*;
import java.util.*;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;

/** Host fixture for the real registry and socket stack. No Activity, real account or project. */
public final class StudioContractChecks {
    private static void check(boolean ok,String message){
        if(!ok)throw new AssertionError(message);
    }
    private static void contract()throws Exception{
        var external=StudioActionSchema.catalog(true);
        var internal=StudioActionSchema.catalog(false);
        var output=obj("external",external,"internal",internal);
        for(boolean remote:List.of(true,false)){
            var catalog=remote?external:internal;
            String guide=StudioActionSchema.guide(remote,!remote);
            var help=new HashSet<String>();
            for(String row:guide.split("\\n"))if(row.contains("("))help.add(row.substring(0,row.indexOf('(')));
            var defaultHelp=new HashSet<String>();
            for(String row:StudioActionSchema.guide(remote).split("\\n"))if(row.contains("("))defaultHelp.add(row.substring(0,row.indexOf('(')));
            var expected=new HashSet<>(catalog.keySet());
            expected.removeIf(StudioActionSchema::device);
            check(defaultHelp.equals(expected),"default help differs from granted tools");
            check(help.equals(catalog.keySet()),"tools help has stale or inaccessible commands");
            check(guide.contains(remote?"run(?rebuild)":"ask_user("),"missing help fields");
            if(remote)check(!guide.contains("waitMs")&&!guide.contains("capture")&&!guide.contains("usage"),
                "private fields in external help");
            else check(StudioActionSchema.signature(catalog.getJSONObject("ask_user")).contains("message"),
                "missing required question");
            var tools=new JSONObject();
            for(String name:catalog.keySet()){
                var spec=catalog.getJSONObject(name);
                var tool=StudioActionSchema.tool(name,remote);
                tools.put(name,tool);
                var fields=spec.getJSONObject("properties");
                var input=tool.getJSONObject("inputSchema");
                var required=spec.getJSONArray("required");
                check(required.getString(0).equals("action"),name);
                check(!input.getJSONObject("properties").has("action"),name);
                var sample=obj("action",name);
                for(int i=1;i<required.length();i++){
                    String key=required.getString(i);
                    var field=fields.getJSONObject(key);
                    var choices=field.optJSONArray("enum");
                    sample.put(key,choices!=null?choices.get(0):field.getString("type").equals("integer")?
                        Math.max(0,field.optInt("minimum")):key.equals("deviceFrame")?"1a2b3c4d":"example");
                }
                var parsed=StudioActionSchema.parse(sample.toString());
                check(StudioActionSchema.internalOnly(parsed)==!external.has(name),name+" scope");
                check(!tool.getString("description").isBlank()&&!StudioActionSchema.label(name).isBlank(),name);
                check(StudioActionSchema.parallel(name)==Set.of("sdk_read","sdk_search").contains(name),name);
            }
            output.put(remote?"externalTools":"internalTools",tools);
            for(String name:List.of("git_status","git_branches","git_log","git_diff","git_init","git_add","git_unstage",
                    "git_commit","git_switch","git_create_branch","git_restore_file","git_restore","open_git")){
                var tool=tools.getJSONObject(name);
                var schema=tool.getJSONObject("inputSchema");
                boolean read=Set.of("git_status","git_branches","git_log","git_diff").contains(name);
                check(tool.getJSONObject("annotations").getBoolean("readOnlyHint")==read,name);
                if(name.startsWith("git_"))check((StudioActionSchema.gitWarning(obj("action",name))!=null)==!read,name+" approval");
                var fields=schema.getJSONObject("properties").keySet();
                check(Collections.disjoint(fields,Set.of("url","email","author","token","force","approval")),name);
                if(!read&&!name.equals("open_git")&&!name.equals("git_init"))check(fields.contains("revision"),name);
            }
        }
        for(String tool:List.of("device_view","device_tap","device_swipe","device_text","device_key")){
            check(!external.has(tool)&&internal.has(tool)&&StudioActionSchema.device(tool),"device visibility");
            check(StudioActionSchema.builtIn().stream().noneMatch(t->tool.equals(t.name())),"default device grant");
            check(StudioActionSchema.builtIn(true).stream().anyMatch(t->tool.equals(t.name())),"missing device tool");
        }
        check(external.has("vr")&&!internal.has("vr"),"VR is external-only. Built-in uses handoff.");
        check(external.has("diff")&&external.has("tree"),"missing task inspection");
        check(external.getJSONObject("diff").getString("description").contains("重载后清空"),"diff scope");
        for(String name:List.of("frame","ask_user","undo","overwrite","recall","web_fetch","web_search","library_import"))
            check(!external.has(name)&&internal.has(name),name);
        for(String name:List.of("web_fetch","web_search")){
            var annotations=StudioActionSchema.tool(name,false).getJSONObject("annotations");
            check(annotations.getBoolean("readOnlyHint")&&annotations.getBoolean("openWorldHint"),name);
        }
        for(boolean outside:List.of(false,true)){
            var tool=StudioActionSchema.tool("samples",outside);
            check(tool.getJSONObject("annotations").getBoolean("readOnlyHint"),"read-only example reference");
            check(tool.getJSONObject("inputSchema").getJSONObject("dependentRequired").has("path"),"sample path scope");
        }
        var reference=obj("action","samples","sample","spatial_xr","path","main.cpp","offset",0,"limit",1);
        check(!StudioActionSchema.internalOnly(StudioActionSchema.parse(reference.toString())),"reference scope");
        check(external.has("tag")&&!external.getJSONObject("tag").getJSONObject("properties").has("to"),"tag scope");
        for(String target:List.of("list","add","remove")){
            var tag=obj("action","tag","target",target,"sample","triangle");
            if(!target.equals("list"))tag.put("text","Test");
            check(!StudioActionSchema.internalOnly(StudioActionSchema.parse(tag.toString())),"tag "+target);
        }
        for(String name:List.of("read","ui_list","skill_read","write","run","tap","handoff","tree","tag"))
            check(!StudioActionSchema.tool(name,true).getJSONObject("annotations").getBoolean("readOnlyHint"),name);
        for(var command:List.of(obj("action","run","waitMs",200),obj("action","run","keep",1),
                obj("action","tag","target","rename","text","Test","to","Secret"),
                obj("action","tag","target","delete","text","Test"),
                obj("action","write","path","main.cpp","text","x","then","run"),
                obj("action","handoff","target","share","format","zip"),obj("action","handoff","target","usage")))
            check(StudioActionSchema.internalOnly(StudioActionSchema.parse(command.toString())),"external field");
        for(var sample:List.of(obj("action","find","text","🚀".repeat(512)),
                obj("action","ui_input","target","t","text","🚀".repeat(4000)),
                obj("action","sdk_read","path","🚀".repeat(256))))
            check(StudioActionSchema.parse(sample.toString()).similar(sample),"Unicode length mismatch");
        check(!StudioActionSchema.guide(false).contains("device_view(")&&StudioActionSchema.guide(false,true).contains("device_key("),"live tool help");
        check(StudioActionSchema.publicInput("Studio test 42")&&!StudioActionSchema.publicInput("123456"),"device public text");
        for(var bad:List.of(obj("action","device_key","deviceFrame","01234567","target","home"),
                obj("action","device_view","target","other"),obj("action","device_view","package","example.test"),
                obj("action","device_text","deviceFrame","01234567","text","a;b"),
                obj("action","device_tap","deviceFrame","00000000","x",500,"y",500,"display",0),
                obj("action","device_tap","deviceFrame","0000000X","x",500,"y",500),
                obj("action","device_swipe","deviceFrame","00000000","x",0,"y",0,"endX",10,"endY",10,"durationMs",1001),
                obj("action","ui_scroll","value",0,"target","t"),obj("action","fps","value",999),
                obj("action","done","message",""),obj("action","ask_user","message",""),
                obj("action","sdk_search","text","🚀".repeat(161)),obj("action","find","text","🚀".repeat(513)),
                obj("action","samples","path","main.cpp"),obj("action","samples","sample","../openxr"),
                obj("action","samples","sample","openxr","path","../main.cpp"),
                obj("action","samples","sample","openxr","path","/main.cpp"),
                obj("action","samples","sample","openxr","path","README.md"),
                obj("action","samples","sample","openxr","path",".agents/skills/test/creds.txt"),
                obj("action","samples","sample","glb","path","assets/dawn.glb"),
                obj("action","samples","sample","openxr","path","main.cpp","limit",8001),
                obj("action","samples","sample","hello","offset",0),obj("action","samples","sample",""),
                obj("action","tag","target","list","name","X","sample","triangle"),
                obj("action","tag","target","add"),obj("action","tag","target","remove","text",""),
                obj("action","tag","target","rename","text","Test"),
                obj("action","handoff","target","details"),obj("action","handoff","target","replace"),
                obj("action","audio","target","seek"),obj("action","audio","target","seek","value",-1),
                obj("action","window","target","approval","old","manual","text","auto"),
                obj("action","window","target","orientation","old","system","text","edge"),
                obj("action","window","target","keepScreenOn","old",true,"text","false"),
                obj("action","edit","path","x","old","","text",""),obj("action","sdk_search","text","x".repeat(161)),
                obj("action","sdk_read","line",1,"offset",1,"path","x"),obj("action","sdk_read","path","x","limit",8001),
                obj("action","run","rebuild",2),obj("action","tap","x",1,"y",1,"x2",3),
                obj("action","run","waitMs",1),obj("action","run","capture",0.5),
                obj("action","log","offset",2147483648L),obj("action","read","path","x","line","1"),
                obj("action","git_status","path","private.md"),obj("action","open_git","target","push"),
                obj("action","open_git","token","example"),obj("action","handoff","target","git"),
                obj("action","git_push"),obj("action","git_clone"),obj("action","git_pull"),
                obj("action","git_restore_file","path","main.cpp"),obj("action","git_init","author","a"),
                obj("action","git_commit","revision","r","subject","ok","email","test@example.invalid"),obj("action","state","approval","auto"),obj("action","setPermissions"))){
            try{StudioActionSchema.parse(bad.toString());throw new AssertionError("accepted "+bad);}
            catch(IOException expected){}
        }
        System.out.println(output);
    }

    public static void main(String[] args)throws Exception{
        if(args.length==0){contract();return;}
        if(!args[0].equals("serve"))throw new IllegalArgumentException();
        Handler ui=new Handler();
        var reads=new SdkReads(ui);
        var assets=new AssetManager();
        try(LocalBridge service=new LocalBridge(ui,(op,body,reply)->{
            try{
                switch(op){
                    case "lifecycle" -> reply.json(obj("state","ready","access","fixture"));
                    case "catalog" -> reply.json(StudioActionSchema.catalog(true));
                    case "operate" -> {
                        var command=StudioActionSchema.parse(body.getString("command"));
                        String action=command.getString("action");
                        if(StudioActionSchema.internalOnly(command))reply.error("internal-only");
                        else if(SdkReads.supports(action)&&reads.accepts(action)){
                            reads.start(command,reply,c->SdkHeaders.query(assets,c),reply::json);
                        }else if(action.equals("state")&&!reads.busy()){
                            reply.json(obj("status","ok","source","fixture"));
                        }else if(action.equals("git_status")&&!reads.busy()){
                            reply.json(obj("initialized",false,"hasCommits",false,"saved",true,"draftUnsaved",false));
                        }else reply.error("read-only fixture");
                    }
                    default -> reply.error("unsupported");
                }
            }catch(Exception invalid){reply.error("invalid command");}
        })){
            service.startMcp(null,null,()->{});
            // The caller consumes this private pipe, removes the temporary home and never logs the URL.
            System.out.println("http://127.0.0.1:"+service.port()+"/mcp/"+service.pairId());
            new BufferedReader(new InputStreamReader(System.in)).readLine();
        }
        System.exit(0);
    }
}
