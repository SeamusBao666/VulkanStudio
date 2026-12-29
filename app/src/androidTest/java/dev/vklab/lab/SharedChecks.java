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
    private static void taskRequests(){
        for(String text:java.util.List.of("请勿删除存档 Foo。","请告诉我怎样删除存档 Foo。","在说明里写上删除存档 Foo。",
                "删除存档 FooBar","打开 Foo，再删除存档 Bar","Do not delete project Foo.")){
            check(!new TaskRequest(text).namedRemoval("delete_saved","Foo"),"wrong removal: "+text);
        }
        var request=new TaskRequest("新建工程，导入 earcut，核对后移除源码库 earcut，保存，最后删除存档「Foo Bar」。");
        check(request.namedRemoval("library_remove","earcut")&&request.namedRemoval("delete_saved","Foo Bar")&&
            !request.namedRemoval("delete_saved","Foo")&&request.save(),"exact library and project requests");
        request.replace("把工程 FooBar 改名为 MyDemo。");
        check(request.rename("FooBar","MyDemo",false)&&!request.rename("Foo","MyDemo",false)&&
            !request.rename("FooBar","Demo",false),"rename must bind both names");
        check(new TaskRequest("请将当前工程重命名为「Demo」。").rename("Foo","Demo",true)&&
            new TaskRequest("Please rename project Foo to Demo.").rename("Foo","Demo",false),"explicit rename");
        for(String text:java.util.List.of("查看清除浏览器数据的按钮在哪里","请勿清除浏览器数据。","What does clear browser data mean?"))
            check(!new TaskRequest(text).browser("browser_window","clear",0,0),"unrequested site data loss: "+text);
        request.replace("打开内置浏览器，关闭全部标签，再清除浏览器数据，最后关闭浏览器");
        check(request.browser("browser_tabs","close_all",0,0)&&request.browser("browser_window","clear",0,0)&&
            request.browser("browser_window","close",0,0),"explicit browser cleanup");
        for(String text:java.util.List.of("请勿读取当前网页。","不要查看当前网页。","请不要把当前网页发给模型。","Do not read the current tab."))
            check(!BrowserIntent.current(text)&&BrowserIntent.declinesCurrent(text),"unrequested tab sharing: "+text);
        check(BrowserIntent.current("请看看当前网页")&&BrowserIntent.current("继续滚动这个页面")&&
            BrowserIntent.current("Read this web page"),"requested tab sharing");
        String marks="browser_bookmarks";
        request.replace("浏览器打开 example.org，加入书签，查看书签并新建标签打开，开启声音再静音");
        check(request.browser(marks,"add",0,0)&&request.browser(marks,"list",0,7)&&
            request.browser(marks,"open",7,7)&&!request.browser(marks,"open",8,7),"continue only with the new bookmark");
        request.replace("打开书签 #10");
        check(request.browser(marks,"open",10,0)&&!request.browser(marks,"open",1,0)&&
            !request.browser(marks,"list",0,0),"open only the specified bookmark");
        request.replace("删除书签 #13");
        check(request.browser(marks,"remove",13,0)&&!request.browser(marks,"list",0,0),"removal does not share the list");
        check(!new TaskRequest("编写一个书签管理工具").browser(marks,"list",0,0)&&
            !new TaskRequest("查看书签").browser(marks,"add",0,0)&&
            !new TaskRequest("请加入书签").browser(marks,"list",0,0),"bookmark scope by action");
        check(!new TaskRequest("这个工程可以保存吗？").save()&&new TaskRequest("新建并保存工程，不要删除存档 A").save(),
            "save question and explicit save");
        request.replace("");
        check(!request.rename("Foo","Demo",true),"no carry-over after a workspace switch");
    }
    static void run()throws Exception{
        taskRequests();
        versions();
        window();
        providerStream();
        counters();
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
        var usage=new TaskUsage();
        for(int i=0;i<200;i++){
            usage.request(500000,true);
            usage.step();
            usage.startedRun();
        }
        var summary=usage.agentState();
        check(usage.steps()==400&&summary.getInt("runsUsed")==200,"long task counters");
        check(summary.getLong("charsUsed")==100000000L&&summary.getInt("imagesUsed")==200,"model usage");
        check(summary.length()==4&&usage.state().length()==2,"usage only, no task ceilings");
        check(new TaskUsage().steps()==0,"caller isolation");
        try{
            StudioActions.parse(obj("action","task_limit","target","runs","value",3).toString());
            throw new AssertionError("obsolete task setting accepted");
        }catch(IOException expected){}
    }
}
