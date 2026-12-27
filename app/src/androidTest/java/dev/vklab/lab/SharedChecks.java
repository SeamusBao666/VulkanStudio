package dev.vklab.lab;

import java.io.IOException;
import java.util.Map;
import org.json.JSONArray;
import static dev.vklab.lab.Protocol.obj;

/** Same assertions on the host JVM and on the Android 16 instrumentation fixture. */
final class SharedChecks {
    private static void check(boolean value,String label){if(!value)throw new AssertionError(label);}
    public static void main(String[] args)throws Exception{run();}
    private static void providerStream()throws Exception{
        var accepted=new int[1];
        var observer=new ModelProvider.Observer(){
            @Override public void delta(String text){throw new AssertionError("raw stream leaked to UI");}
            @Override public void usage(long input,long cache,long output){
                check(input==31&&cache==4&&output==9,"stream accounting");
                accepted[0]++;
            }
        };
        var marker="  \\n"+java.util.UUID.randomUUID()+"  ";
        String event=obj("choices",new JSONArray().put(obj("index",0,"delta",obj("reasoning_content",marker))),
            "usage",obj("prompt_tokens",31,"prompt_cache_hit_tokens",4,"completion_tokens",9)).toString();
        String data="data: "+event+"\n\n", end="data: [DONE]\n\n";
        var rows=new java.util.ArrayList<String>();
        var utf8=java.nio.charset.StandardCharsets.UTF_8;
        var reply=new ApiReply(ApiVendor.DEEPSEEK,observer);
        reply.forward(new java.io.ByteArrayInputStream((data+end).getBytes(utf8)),
            "text/event-stream; charset=UTF-8",()->{},rows::add);
        check(rows.equals(java.util.List.of(event,"[DONE]"))&&accepted[0]==1,"changed provider data");
        for(String bad:java.util.List.of(data,"data: {\"x\":1,\"x\":2}\n\n"+end,
                "data: {\"error\":{\"code\":429}}\n\n"+end)){
            try{
                new ApiReply(ApiVendor.DEEPSEEK,observer).forward(
                    new java.io.ByteArrayInputStream(bad.getBytes(utf8)),"text/event-stream",()->{},s->{});
                throw new AssertionError("invalid stream accepted");
            }catch(java.io.IOException expected){check(accepted[0]==1,"partial accounting");}
        }
    }
    private static void window()throws Exception{
        var spec=WindowSettings.DEFAULT;
        for(String field:WindowSettings.FIELDS){
            for(String value:WindowSettings.options(field)){
                var next=spec.replace(field,spec.json().optString(field),value);
                check(WindowSettings.from(next.store(obj())).equals(next),"window readback");
                check(next.json().optString(field).equals(value),"window field "+field);
                for(String other:WindowSettings.FIELDS)if(!other.equals(field))
                    check(next.json().opt(other).equals(spec.json().opt(other)),"window clobbered "+other);
                spec=next;
            }
        }
        var before=new Project("Window","cpp",Map.of(Project.ENTRY,"int main(){}"));
        var after=before.copy();
        after.window=before.window.replace("display","normal","edge");
        check(!before.sameContents(after)&&after.copy().sameContents(after),"window revision");
        try{after.window.replace("display","normal","immersive");throw new AssertionError("stale window edit");}
        catch(IOException expected){}
        try{spec.replace("orientation","locked","edge");throw new AssertionError("cross-field value");}
        catch(IOException expected){}
        check(!Project.deviceFileName(TaskChanges.WINDOW),"window path collision");
        var delta=new TaskChanges();
        delta.record(before,after);
        var diff=TaskChanges.from(delta.archive()).diff(TaskChanges.WINDOW,0).getString("diff");
        check(diff.contains("normal")&&diff.contains("edge"),"missing window diff");
        delta.record(after,before);
        check(delta.empty(),"window revert");
        var privateEdit=before.copy();
        privateEdit.files.put("private.md","not in public changes");
        privateEdit.files.put(".agents/skills/x/SKILL.md","private workflow");
        delta.record(before,privateEdit);
        check(delta.empty()&&delta.archive().length()==0,"document in task changes");
    }
    private static void expectConflict(EditGuard guard,String action,String path)throws Exception{
        try{guard.check(action,path,path);throw new AssertionError("unprotected manual edit: "+action);}
        catch(EditGuard.Conflict expected){}
    }
    private static void versions()throws Exception{
        var first=new EditGuard();
        var other=new EditGuard();
        String path="src/main.cpp";
        first.modified(path);
        var stale=first.revision(path);
        first.modified(path);
        other.modified(path);
        first.read(path,stale,0,10,10);
        var latest=first.revision(path);
        first.read(path,latest,10,10,10);
        for(String op:java.util.List.of("edit","write","remove","move","undo","redo"))expectConflict(first,op,path);
        expectConflict(first,"move","src");
        first.read(path,latest,0,4,10);
        first.check("edit",path,path);
        expectConflict(first,"write",path);
        first.edited(path);
        first.read(path,latest,0,10,10);
        var afterEdit=first.revision(path);
        first.read(path,afterEdit,4,10,10);
        expectConflict(first,"remove",path);
        first.read(path,afterEdit,0,5,10);
        first.read(path,afterEdit,4,10,10);
        first.check("write",path,path);
        expectConflict(other,"edit",path);
        first.modified(path);
        first.read(path,afterEdit,0,10,10);
        expectConflict(first,"edit",path);
        first.read(path,first.revision(path),0,0,0);
        first.check("write",path,path);
        var before=new Project("Guard","cpp",Map.of(Project.ENTRY,"int main(){}"));
        var after=before.copy();
        after.files.put("private.md","not in shared change set");
        after.files.put(path,"new file");
        check(EditGuard.differences(before,after).equals(java.util.Set.of(path)),"edit isolation");
    }
    static void run()throws Exception{
        versions();
        window();
        providerStream();
        counters();
        var defaults=new TaskBudget(new AgentLimits(Map.of()));
        var selected=new TaskBudget(new AgentLimits(Map.of("REPEATS",4)));
        var read=obj("action","read","path",Project.ENTRY);
        var page=obj("text","response");
        var log=obj("action","log");
        for(int i=0;i<130;i++){
            check(defaults.externalResult("read",read,page,false)==null,"implicit loop limit");
            check(selected.externalResult("log",log,obj("log","still running"),true)==null,"poll counted as repetition");
        }
        for(int i=1;i<=4;i++)check((selected.externalResult("read",read,page,false)==null)==(i<4),"chosen repeat boundary");
        selected.changed();
        check(selected.externalResult("read",read,page,false)==null,"revision reset");
        String path=Project.ENTRY,source="int main(){return 0;}\n";
        var files=obj(path,source);
        Project.applyEdits(files,new JSONArray().put(obj("path",path,"old","return 0","new","return 7")));
        check(files.getString(path).equals(Project.replaceUnique(path,source,"return 0","return 7")),"edit parity");
        for(String old:new String[]{"","unknown","n"}){
            try{Project.replaceUnique(path,source,old,"bad");throw new AssertionError("nonunique old text");}
            catch(IOException expected){}
        }
        for(String invalid:new String[]{"../main.cpp","assets/image.png","/main.cpp"}){
            try{Project.replaceUnique(invalid,source,"0","7");throw new AssertionError("invalid text path");}
            catch(IOException expected){}
        }
    }
    private static void counters()throws Exception{
        var data=obj("text","sample");
        var defaults=new TaskBudget(new AgentLimits(Map.of()));
        for(var option:AgentLimits.Option.values()){
            check(defaults.limits.get(option)==0,"implicit budget "+option);
            check(option.offered()==(option==AgentLimits.Option.RUNS||option==AgentLimits.Option.MINUTES),"obsolete budget "+option);
        }
        check(new AgentLimits(Map.of("CHARS",7)).get(AgentLimits.Option.CHARS)==7,"non-menu legacy budget");
        check(!defaults.timedOut(Long.MAX_VALUE),"hidden time limit");
        defaults.chargeInput(48001);
        defaults.chargeInput(500000);
        check(defaults.agentState().getLong("charsUsed")==548001,"long text accounting");
        var saved=new AgentLimits(Map.of("MINUTES",20,"RUNS",8,"REPEATS",4,"ERRORS",4,"IMAGES",24,"CHARS",20));
        var bounded=new TaskBudget(saved);
        bounded.chargeInput(200000);
        try{bounded.chargeInput(1);throw new AssertionError("saved input limit");}
        catch(java.io.IOException expected){}
        check(bounded.agentState().getLong("charsUsed")==200000,"denied text charged");
        check(!bounded.timedOut(1199999)&&bounded.timedOut(1200000),"saved duration");
        check(!new TaskBudget(new AgentLimits(Map.of("MINUTES",0))).timedOut(Long.MAX_VALUE),"unlimited duration");
        for(int i=0;i<6;i++){
            check(bounded.externalResult("state",obj("action","state"),data,true)==null,"compile status polling");
            check(bounded.externalResult("log",obj("action","log"),data,true)==null,"compile log polling");
        }
        for(int i=0;i<8;i++){
            check(bounded.canRun(),"early run limit");
            bounded.startedRun();
        }
        check(!bounded.canRun()&&bounded.runsRemaining()==0,"saved runs");
        check(bounded.limits.get(AgentLimits.Option.CHARS)==20&&bounded.limits.get(AgentLimits.Option.IMAGES)==24,
            "saved provider limits");
        for(int i=0;i<24;i++)check(bounded.beginImage(),"early image limit");
        check(!bounded.beginImage()&&bounded.agentState().optInt("imagesUsed")==24
            &&bounded.agentState().optInt("imageLimit")==24&&!bounded.state().has("imageLimit"),"image budget boundary");
        var fresh=new TaskBudget(saved);
        check(fresh.agentState().optInt("imagesUsed")==0&&fresh.beginImage(),"per-task images");
        for(int i=0;i<60;i++)check(defaults.beginImage(),"unlimited images");
        check(AgentLimits.Option.IMAGES.value(AgentLimits.Option.IMAGES.index(48))==48,"long task option");
        var legacy=Map.of("CHARS",16,"IMAGES",6,"RUNS",5,"MINUTES",15,"CLAUDE.CHARS",0,
            "OPENAI.CHARS",32,"GEMINI.IMAGES",12);
        var chat=new AgentLimits(legacy,AgentLimits.manufacturer(null));
        var api=new AgentLimits(legacy,AgentLimits.manufacturer(ApiVendor.OPENAI));
        var gemini=new AgentLimits(legacy,AgentLimits.manufacturer(ApiVendor.GEMINI));
        check(chat.get(AgentLimits.Option.CHARS)==32&&api.get(AgentLimits.Option.CHARS)==32
            &&new AgentLimits(legacy,AgentLimits.manufacturer(ApiVendor.CLAUDE)).get(AgentLimits.Option.CHARS)==0
            &&gemini.get(AgentLimits.Option.CHARS)==16&&gemini.get(AgentLimits.Option.IMAGES)==12
            &&api.get(AgentLimits.Option.IMAGES)==6&&chat.get(AgentLimits.Option.RUNS)==5
            &&gemini.get(AgentLimits.Option.MINUTES)==15,"limits migration or channel leak");
        var ten=new TaskBudget(new AgentLimits(Map.of("STEPS",10,"RUNS",10)));
        for(int i=0;i<10;i++){
            check(ten.beginStep()==null&&ten.canRun(),"configured limit");
            ten.startedRun();
        }
        check(ten.beginStep()!=null&&!ten.canRun()&&ten.state().optInt("runsUsed")==10,"configured ceiling");
        var cmd=obj("action","read","path","main.cpp");
        for(int i=0;i<130;i++){
            check(defaults.beginStep()==null&&defaults.canRun()&&defaults.failed()==null,"hidden limit");
            defaults.startedRun();
            check(defaults.externalResult("read",cmd,data,false)==null,"unlimited repeated query");
        }
        check(defaults.runsRemaining()==null&&defaults.steps()==130,"unlimited count");
        var other=new TaskBudget(saved);
        check(other.runsRemaining()==8&&other.failed()==null&&other.failed()==null,"caller isolation");
        check(other.externalResult("read",cmd,data,false)==null&&other.failed()==null,"success resets errors");
        check(other.externalResult("read",cmd,data,false)==null&&other.externalResult("read",cmd,data,false)==null
            &&other.externalResult("read",cmd,data,false)!=null,"repeat guard");
        other.changed();
        check(other.externalResult("read",cmd,data,false)==null,"changed file");
        check(other.failed()==null&&other.failed()==null&&other.failed()==null&&other.failed()!=null,"error guard");
    }
}
