package dev.vklab.lab;

import android.os.Handler;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Consumer;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;

/** JVM-only fixture with no workspace, credentials, OS commands or phone connection. */
public final class CodexProbe implements AgentDriver.Host {
    private static final boolean IMAGES=Boolean.getBoolean("probe.images");
    private static final String WHITE="iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAAAXNSR0IArs4c6QAAAARnQU1BAACxjwv8"+
        "YQUAAAAJcEhZcwAADsMAAA7DAcdvqGQAAAANSURBVBhXY/j///9/AAn7A/0FQ0XKAAAAAElFTkSuQmCC";
    private static final String BLACK="iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=";
    private String source="";
    private final List<String> events=new ArrayList<>();
    private final TaskActions actions=new TaskActions(new Handler(),(c,reply)->{
        try{
            if(!"main.cpp".equals(c.getString("path")))throw new IOException();
            switch(c.getString("action")){
                case "read" -> {
                    if(IMAGES&&source.isEmpty())reply.previewPng(obj("text",source),Base64.getDecoder().decode(BLACK));
                    else reply.json(obj("text",source));
                }
                case "write" -> {
                    if(!source.isEmpty())throw new IOException();
                    source=c.getString("text");
                    reply.json(obj("changed",true));
                }
                case "edit" -> {
                    source=Project.replaceUnique("main.cpp",source,c.getString("old"),c.getString("text"));
                    reply.json(obj("changed",true));
                }
                default -> throw new IOException();
            }
        }catch(Exception invalid){reply.error("Unexpected fixture action");}
    });
    public AgentDriver.Actions actions(){return actions;}
    public void post(String request,Consumer<String> event){throw new AssertionError("Unexpected second transport");}
    public void text(String text){}
    public void tool(String id,String name,AgentDriver.Phase phase){events.add(id+"/"+name+"/"+phase);}
    public AgentDriver.Turn update(){return null;}

    /** A fresh ephemeral ID must not give access to a resumable rollout. No turn or model I/O. */
    static void rejectResume(ProcessBuilder builder,String model)throws Exception{
        var server=builder.start();
        try(var in=server.inputReader(StandardCharsets.UTF_8);var out=server.outputWriter(StandardCharsets.UTF_8)){
            String thread=null;
            for(int i=1;i<=3;i++){
                var request=switch(i){
                    case 1 -> obj("id",1,"method","initialize","params",obj("clientInfo",obj("name","VicoFun",
                        "title","VicoFun","version",BuildConfig.VERSION_NAME),
                        "capabilities",obj("experimentalApi",true)));
                    case 2 -> obj("id",2,"method","thread/start","params",obj("isolatedDynamicTools",true,
                        "ephemeral",true,"model",model,"modelProvider","fixture","environments",new JSONArray(),
                        "baseInstructions","Use only the supplied tools.","developerInstructions","Read synthetic data.",
                        "sandbox","read-only","dynamicTools",new JSONArray().put(obj("type","function","name","read",
                            "description","Read synthetic data","inputSchema",obj("type","object","properties",obj())))));
                    default -> obj("id",3,"method","thread/resume","params",obj("threadId",thread));
                };
                if(i==2)out.write("{\"method\":\"initialized\"}\n");
                out.write(request+"\n");
                out.flush();
                JSONObject frame;
                do{frame=new JSONObject(in.readLine());}while(!frame.has("id"));
                if(frame.getInt("id")!=i||frame.has("method"))throw new IOException();
                if(i==1)frame.getJSONObject("result");
                if(i==2){
                    var result=frame.getJSONObject("result");
                    var fresh=result.getJSONObject("thread");
                    if(!fresh.getBoolean("ephemeral")||!result.getBoolean("isolatedDynamicTools"))throw new IOException();
                    thread=fresh.getString("id");
                }
                if(i==3&&frame.getJSONObject("error").getInt("code")!=-32600)throw new AssertionError();
            }
            System.out.println("PASS isolated ephemeral thread/resume rejected (-32600)");
        }finally{server.destroyForcibly().waitFor();}
    }

    public static void main(String[] args)throws Exception{
        if(!args[1].matches("[0-9]{1,5}"))throw new IllegalArgumentException();
        var builder=new ProcessBuilder(args[0],"app-server","--listen","stdio://",
            "-c","model_provider=\"fixture\"","-c","model_providers.fixture.name=\"Synthetic\"",
            "-c","model_providers.fixture.base_url=\"http://127.0.0.1:"+args[1]+"/v1\"",
            "-c","model_providers.fixture.wire_api=\"responses\"","-c","model_providers.fixture.env_key=\"FIXTURE_KEY\"",
            "-c","analytics.enabled=false","-c","feedback.enabled=false","-c","check_for_update_on_startup=false");
        boolean compact=Boolean.getBoolean("probe.compact");
        if(compact)builder.command().addAll(List.of("-c","model_auto_compact_token_limit=100000"));
        var env=builder.environment();
        env.keySet().retainAll(Set.of("SystemRoot","WINDIR","SystemDrive","ComSpec"));
        var dir=new File(".").getCanonicalPath();
        for(String key:List.of("HOME","USERPROFILE","LOCALAPPDATA","APPDATA","CODEX_HOME","TMP","TEMP"))env.put(key,dir);
        env.put("FIXTURE_KEY","offline-synthetic");
        env.put("CODEX_INTERNAL_APP_SERVER_REMOTE_CONTROL_DISABLED","1");
        builder.redirectError(ProcessBuilder.Redirect.DISCARD);
        if(Boolean.getBoolean("probe.ephemeral"))rejectResume(builder,args[3]);
        var host=new CodexProbe();
        try(var actions=host.actions;var driver=new CodexStdio(builder.start())){
            var selected=new AgentDriver.Model(args[2],args[3],System.getProperty("probe.effort","high"),0,0,IMAGES);
            String prefix="data:image/png;base64,";
            String text=driver.run(host,selected,"Only use the supplied tools.","Read, write, then edit main.cpp.",
                IMAGES?List.of(prefix+WHITE,prefix+BLACK):List.of());
            if(driver.tokens!=(compact?250308:300)||!text.equals("CHECKED")||!host.source.equals("int main(){return 42;}")||
                !host.events.equals(List.of("t1/read/STARTED","t1/read/COMPLETED","t2/write/STARTED","t2/write/COMPLETED",
                    "t3/read/STARTED","t3/read/COMPLETED","t4/edit/STARTED","t4/edit/COMPLETED","t5/read/STARTED","t5/read/COMPLETED")))
                throw new AssertionError("Unexpected action transcript");
            System.out.println("PASS "+args[2]+" "+(selected.effort().isEmpty()?"auto":selected.effort())+
                (IMAGES?" images":"")+(compact?" compaction":"")+" isolated dynamic tools="+actions.definitions().size()+
                " actions=5 tokens="+driver.tokens+" in-memory edit/readback");
        }
    }
}
