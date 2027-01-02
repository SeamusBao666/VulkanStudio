package dev.vklab.lab;

import android.content.res.AssetManager;
import android.os.Handler;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;
import static java.util.concurrent.TimeUnit.SECONDS;

/** Exercise the real task port without a server, transport or model account. */
public final class TaskActionChecks {
    private static void check(boolean ok){if(!ok)throw new AssertionError();}
    private static void approval(){
        Object workspace=new Object();
        var none=List.<String>of();
        var request=new Approval.Scope(workspace,"demo","ChatGPT",4,false,false,none,none);
        check(!Approval.MANUAL.covers(request,request));
        check(!Approval.AUTO.covers(null,request));
        check(!Approval.AUTO.covers(request,null));
        check(Approval.AUTO.covers(request,request));
        for(var changed:List.of(
            new Approval.Scope(new Object(),"demo","ChatGPT",4,false,false,none,none),
            new Approval.Scope(workspace,"another","ChatGPT",4,false,false,none,none),
            new Approval.Scope(workspace,"demo","DeepSeek",4,false,false,none,none),
            new Approval.Scope(workspace,"demo","ChatGPT",5,false,false,none,none),
            new Approval.Scope(workspace,"demo","ChatGPT",-1,false,false,none,none)))
            check(!Approval.AUTO.covers(request,changed)&&!Approval.AUTO.covers(changed,request));
        for(var extra:List.of(
            new Approval.Scope(workspace,"demo","ChatGPT",4,true,false,none,none),
            new Approval.Scope(workspace,"demo","ChatGPT",4,false,true,none,none),
            new Approval.Scope(workspace,"demo","ChatGPT",4,false,false,List.of("notes"),none),
            new Approval.Scope(workspace,"demo","ChatGPT",4,false,false,none,List.of("read")))){
            check(!Approval.AUTO.covers(request,extra));
            check(Approval.AUTO.covers(extra,request));
        }
        var api=new Approval.Scope(workspace,"demo","api-one",0,false,false,none,none);
        var replaced=new Approval.Scope(workspace,"demo","api-two",0,false,false,none,none);
        check(!Approval.AUTO.covers(api,replaced)&&!api.toString().contains("api-one"));
    }
    private static void scopeChanges()throws Exception{
        var active=new java.util.concurrent.atomic.AtomicBoolean(true);
        var calls=new AtomicInteger();
        BiConsumer<JSONObject,LocalBridge.Reply> dispatch=(command,pending)->{
            calls.incrementAndGet();
            pending.json(command);
        };
        try(var task=new TaskActions(new Handler(),dispatch,(details,png)->true,active::get,List.of("one","two"))){
            task.configureBrowser(false,false);
            check(task.menu().group("device")&&!task.menu().group("browser"));
            check(task.call("device",obj("op","device_view","target","other").toString()).error());
            String args=obj("op","device_view","target","two").toString();
            var receipt=new JSONObject(task.call("device",args).content());
            check(receipt.getString("action").equals("device_view")&&!receipt.has("op"));
            active.set(false);
            check(task.call("device",args).error()&&!task.menu().group("device"));
            check(task.menu().describe("device_view").has("error")&&calls.get()==1);
        }
        try(var task=new TaskActions(new Handler(),dispatch,(details,png)->true,active::get)){
            task.configureBrowser(false,true);
            String view=obj("op","browser_view").toString();
            check(task.menu().group("browser")&&task.call("browser",view).error());
            active.set(true);
            check(!task.menu().group("device")&&task.call("device",obj("op","device_view").toString()).error());
            check(task.call("browser",obj("op","browser_view","target","one").toString()).error());
            check(new JSONObject(task.call("browser",view).content()).getString("action").equals("device_view"));
            active.set(false);
            check(task.call("browser",view).error()&&calls.get()==2);
        }
    }
    private static void summaries()throws Exception{
        String secret="sk-private_value",source="int privateFunction(){ return 17; }";
        var read=obj("action","read","path","src/main.cpp","line",7);
        var page=obj("text",source,"eof",false);
        String before=page.toString();
        String label=ToolSummary.label(read),outcome=ToolSummary.outcome("read",page);
        check(label.contains("读取")&&label.contains("src/main.cpp")&&label.contains("第 7 行"));
        check(outcome.contains(source.length()+" 字符")&&!outcome.contains(source)&&before.equals(page.toString()));
        var edit=obj("action","edit","path","src/main.cpp","old",secret,"text",source,"then","run");
        String replace=ToolSummary.label(edit);
        check(replace.contains("替换")&&replace.contains("src/main.cpp")&&replace.contains("试跑")&&
            replace.contains(secret.length()+" → "+source.length())&&!replace.contains(secret)&&!replace.contains(source));
        String sample=ToolSummary.label(obj("action","samples","sample","openxr","path","main.cpp"));
        check(sample.contains("示例源码")&&sample.contains("openxr")&&sample.contains("main.cpp"));
        var matches=new JSONArray().put(obj("path","src/main.cpp","line",7,"context",source));
        var find=obj("action","find","text",secret);
        String found=ToolSummary.label(find)+ToolSummary.outcome("find",obj("matches",matches,"next",1));
        check(found.contains("查找")&&found.contains("src/main.cpp")&&found.contains("1 处")&&
                !found.contains(secret)&&!found.contains(source));
        check(ToolSummary.outcome("find",obj("matches",new JSONArray())).contains("0 处"));
        check(ToolSummary.label(obj("action","move","path","a.cc","to","b.cc")).contains("a.cc → b.cc"));
        check(StudioActionSchema.pageLabel("device_text").equals(StudioActionSchema.label("browser_type")));
        check(ToolSummary.label(obj("action","git_add","path","a.cc","revision",secret)).contains("a.cc"));
        for(String path:List.of("https://bad/?key="+secret,"../private.cpp","/data/private.cpp","main.cpp\nspoof",
                "x\u202ef.cpp","src/"+secret+".hpp","src/passwords.cpp","core/api_key.hpp",".env","abc".repeat(35)))
            check(ToolSummary.label(obj("action","read","path",path)).endsWith("已隐藏"));
        for(String op:List.of("unknown","ui_input","device_text","git_commit","web_fetch","web_search","terminal_pipe")){
            var input=obj("action",op,"text",secret,"subject",secret,"query",secret,"target",secret,
                "message",secret,"url","https://test.invalid/?key="+secret);
            check(!ToolSummary.label(input).contains(secret));
            check(!ToolSummary.outcome(op,obj("error",secret,"message",source)).contains(secret));
        }
        check(ToolSummary.outcome("terminal_diff",obj("exitCode",1,"rows",9,"text",source)).equals("9 行 · 退出码 1"));
        var error=obj("status","error","executed",false,"diagnostics",new JSONArray().put(obj("message",source)));
        check(ToolSummary.outcome("build",obj("report",error)).equals("编译失败"));
        check(ToolSummary.outcome("build",obj("startedBuild",true)).equals("已开始编译"));
        check(ToolSummary.outcome("play",obj("started",true)).contains("待核对"));
        check(ToolSummary.outcome("run",obj("result",obj("report",error),"stoppedAfterSample",true)).contains("请求停止"));
        var report=obj("status","error","phase","finished","executed",true,"exitCode",17,"log",secret);
        check(ToolSummary.outcome("execution_status",report).equals("退出码 17"));
        check(ToolSummary.outcome("run",obj("report",report,"log",source)).equals("退出码 17"));
        check(ToolSummary.outcome("execution_status",obj("phase","paused")).equals("已暂停"));
        // Separate histories and late updates must not survive revocation.
        var main=new Handler();
        var paired=new McpTraffic();
        var functions=new McpTraffic();
        var pending=new LocalBridge.Pending(main,paired,()->true);
        String empty=paired.summary();
        paired.track("operate",pending,()->{});
        var summary=new ToolSummary(label,outcome);
        pending.summary(summary);
        check(paired.busy()&&paired.active().contains("main.cpp")&&empty.equals(functions.summary()));
        pending.json(page);
        pending.summary(new ToolSummary(secret,secret));
        pending.observer.accept(true);
        check(!paired.busy()&&paired.summary().contains(outcome)&&!paired.summary().contains(secret));
        functions.record(summary);
        paired.clear();
        pending.observer.accept(false);
        check(empty.equals(paired.summary())&&functions.summary().contains(outcome));
        functions.clear();
        check(empty.equals(functions.summary()));
        // Same tool twice, opposite completion order. The summary never changes the machine payload.
        var waiting=new LinkedBlockingQueue<LocalBridge.Reply>();
        var seen=new ConcurrentHashMap<String,ToolSummary>();
        var pool=Executors.newFixedThreadPool(2);
        try(var task=new TaskActions(main,(c,p)->waiting.add(p),(d,b)->true,()->false,null,LocalContext.Budget.FULL,seen::put)){
            String args=obj("path","studio_input.hpp").toString();
            var first=pool.submit(()->task.forCall("a").call("sdk_read",args));
            var one=waiting.poll(5,SECONDS);check(one!=null);
            var second=pool.submit(()->task.forCall("b").call("sdk_read",args));
            var two=waiting.poll(5,SECONDS);check(two!=null);
            var next=new ToolSummary("读取 SDK","20 字符");
            two.summary(next);two.json(page);
            check(before.equals(second.get(5,SECONDS).content())&&seen.equals(Map.of("b",next)));
            one.summary(summary);one.json(page);
            check(before.equals(first.get(5,SECONDS).content())&&seen.equals(Map.of("a",summary,"b",next)));
        }finally{pool.shutdownNow();}
    }
    private static void runtime()throws Exception{
        var count=new AtomicInteger();
        try(var task=new TaskActions(new Handler(),(command,pending)->{
            check(!command.has("op")&&"execution_status".equals(command.optString("action")));
            pending.json(switch(count.incrementAndGet()){
                case 1 -> obj("phase","finished","operation","run","status","error","executed",true,"exitCode",17);
                case 2 -> obj("phase","finished","operation","build","status","error","executed",false);
                case 3 -> obj("status","error","message","request expired");
                default -> obj("phase","finished","status","error","error","denied");
            });
        })){
            for(String bad:List.of("{}","{\"op\":\"run\"}","{\"op\":\"vr\"}","{\"op\":\"output_image\",\"path\":\"x.png\"}",
                    "{\"op\":\"execution_status\",\"op\":\"stop\"}","{\"op\":\"frame\",\"runId\":\"12345678\"}"))
                check(task.call("runtime",bad).error());
            check(count.get()==0);
            var args=obj("op","execution_status").toString();
            var run=task.call("runtime",args);
            check(!run.error()&&new JSONObject(run.content()).getInt("exitCode")==17);
            var build=task.call("runtime",args);
            check(!build.error()&&new JSONObject(build.content()).getString("status").equals("error"));
            check(task.call("runtime",args).error()&&task.call("runtime",args).error()&&count.get()==4);
        }
    }
    private static void lifecycle()throws Exception{
        var count=new AtomicInteger();
        var queue=new LinkedBlockingQueue<LocalBridge.Reply>();
        var cancelled=new CountDownLatch(1);
        var task=new TaskActions(new Handler(),(command,pending)->{
            check(command.optString("action").equals("sdk_read"));
            count.incrementAndGet();
            pending.onCancel(cancelled::countDown);
            queue.add(pending);
        });
        ExecutorService pool=Executors.newFixedThreadPool(2);
        try(task){
            var remaining=StudioActionSchema.names(false);
            remaining.removeIf(StudioActionSchema::device);
            check(task.call("device_view","{}").error());
            check(task.definitions().size()==19);
            for(var definition:task.definitions()){
                String name=definition.name();
                if(task.menu().group(name)){
                    var properties=new JSONObject(definition.inputSchema()).getJSONObject("properties");
                    var ops=properties.getJSONObject("op").getJSONArray("enum");
                    check(definition.maxParallel()==1&&ops.length()>0);
                    for(int i=0;i<ops.length();i++){
                        String op=ops.getString(i);
                        check(remaining.remove(op));
                        check(task.menu().resolve(name,obj("op",op)).equals(op));
                        var details=task.menu().describe(op);
                        check(name.equals(details.getString("tool"))&&op.equals(details.getString("op")));
                        var schema=StudioActionSchema.tool(op,false).getJSONObject("inputSchema");
                        check(details.getJSONObject("inputSchema").similar(schema));
                        var keys=schema.getJSONObject("properties");
                        for(var it=keys.keys();it.hasNext();){
                            String key=it.next();
                            check(properties.getJSONObject(key).get("type").equals(keys.getJSONObject(key).get("type")));
                        }
                    }
                    continue;
                }
                check(remaining.remove(name));
                var tool=StudioActionSchema.tool(name,false);
                check(definition.description().equals(tool.getString("description")));
                check(new JSONObject(definition.inputSchema()).similar(tool.getJSONObject("inputSchema")));
                check(definition.maxParallel()==(SdkReads.supports(name)?2:1));
            }
            check(remaining.isEmpty());
            var external=ToolMenu.external();
            var allowed=StudioActionSchema.names(true);
            check(external.definitions.size()==15); // Plus the five MCP protocol tools.
            for(String atom:allowed){
                var details=external.describe(atom);
                check(details.getJSONObject("inputSchema").similar(StudioActionSchema.tool(atom,true).getJSONObject("inputSchema")));
                String tool=external.route(atom);
                check(external.resolve(tool,external.group(tool)?obj("op",atom):obj()).equals(atom));
            }
            check(external.describe("web_fetch").has("error")&&!external.group("device")&&!external.group("browser"));
            check(task.menu().describe("device_view").has("error"));
            check(task.menu().describe("git").getJSONObject("actions").length()==1);
            check(task.call("git_status","{}").error());
            for(String invalid:List.of("{}","{\"op\":\"git_status\",\"op\":\"git_init\"}",
                    "{\"op\":\"git_status\",\"action\":\"git_init\"}","{\"op\":\"terminal_pwd\"}",
                    "{\"op\":\"git_status\",\"path\":\"x\"}","{\"op\":\"device_view\"}","{\"op\":{}}"))
                check(task.call("git",invalid).error());
            check(task.call("state","{\"op\":\"git_status\"}").error());
            check(task.call("terminal","{\"op\":\"terminal_grep\"}").error());
            for(String name:List.of("pairing","inspect","operate","screenshot","vr","approve","login","approval"))
                check(task.call(name,"{}").error());
            check(task.call("state",obj("action","write").toString()).error());
            check(task.call("state",obj("autoApprove","true").toString()).error());
            check(task.call("sdk_read","{\"path\":\"a\",\"path\":\"b\"}").error());
            check(task.call("read","{}").error());
            check(count.get()==0);
            String args=obj("path","studio_input.hpp").toString();
            var first=pool.submit(()->task.call("sdk_read",args));
            var one=queue.poll(5,SECONDS);check(one!=null);
            var second=pool.submit(()->task.call("sdk_read",args));
            var two=queue.poll(5,SECONDS);check(two!=null);
            check(first.cancel(true)&&cancelled.await(5,SECONDS));
            check(!one.active()&&two.active());
            one.json(obj("late",true));two.json(obj("second",true));
            var result=second.get(5,SECONDS);
            check(!result.error()&&new JSONObject(result.content()).getBoolean("second"));
            var last=pool.submit(()->task.call("sdk_read",args));
            var pending=queue.poll(5,SECONDS);check(pending!=null);
            task.close();
            try{last.get(5,SECONDS);throw new AssertionError();}
            catch(ExecutionException expected){check(expected.getCause() instanceof CancellationException);}
            check(!pending.active());
            pending.json(obj("late",true));
            try{task.call("sdk_read",args);throw new AssertionError();}
            catch(CancellationException expected){}
            check(count.get()==3);
        }finally{pool.shutdownNow();}
    }

    private static void driver(boolean vision,int rounds,AgentDriver.Engine engine)throws Exception{
        var calls=new AtomicInteger();
        var reported=new AtomicInteger();
        try(var task=new TaskActions(new Handler(),(command,reply)->{
            calls.incrementAndGet();
            try{
                if(command.getString("action").equals("stat")&&command.getString("path").equals("absent.cpp")){
                    reply.error("missing project file");
                    return;
                }
                if(vision&&command.getString("action").equals("frame")){
                    reply.preview(obj("compileMs",39,"imageAttached",true),new android.graphics.Bitmap());
                    return;
                }
                if(command.getString("action").equals("read")&&command.getString("path").equals("main.cpp")){
                    reply.json(obj("text","int main(){return 17;}"));
                    return;
                }
            }catch(Exception ignored){}
            reply.error("superseded action");
        })){
            ModelProvider.Observer observer=new ModelProvider.Observer(){
                public void usage(long input,long cached,long output){
                    check(input==101+reported.getAndIncrement()&&output==10);
                }
            };
            java.util.function.BiConsumer<String,java.util.function.Consumer<String>> feed=(stream,consumer)->{
                try{
                    new ApiReply(vision?ApiVendor.OPENAI:ApiVendor.DEEPSEEK,observer).forward(
                        new ByteArrayInputStream(stream.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                        "text/event-stream",()->{},consumer);
                }catch(Exception failure){throw new IllegalStateException(failure);}
            };
            var probe=Class.forName("dev.vklab.lab.agent.DriverProbe");
            if(rounds>0){
                try{
                    probe.getMethod("ongoing",AgentDriver.Actions.class,java.util.function.BiConsumer.class,int.class,AgentDriver.Engine.class)
                        .invoke(null,task,feed,rounds,engine);
                }catch(java.lang.reflect.InvocationTargetException failure){
                    System.err.println("Progress: "+calls.get()+" tools, "+reported.get()+" requests");
                    throw failure;
                }
                check(calls.get()==rounds&&reported.get()==rounds+1);
            }else{
                probe.getMethod("verify",AgentDriver.Actions.class,java.util.function.BiConsumer.class,boolean.class,AgentDriver.Engine.class)
                    .invoke(null,task,feed,vision,engine);
                check(calls.get()==(vision?4:2)&&reported.get()==3);
            }
        }
    }

    public static void main(String[] args){
        try{run(args);}
        catch(Throwable failure){
            // Provider exceptions may contain the request body. Never log them.
            for(Throwable cause=failure;cause!=null;cause=cause.getCause()){
                System.err.println(cause.getClass().getName());
                for(var frame:cause.getStackTrace())if(frame.getClassName().startsWith("dev.vklab."))
                    System.err.println("  at "+frame.getClassName()+"."+frame.getMethodName()+":"+frame.getLineNumber());
            }
            System.exit(1);
        }
    }
    private static void run(String[] args)throws Exception{
        approval();
        scopeChanges();
        summaries();
        runtime();
        lifecycle();
        if(args.length==0)return;
        var engine=AgentDriver.Engine.valueOf(args[0].toUpperCase(java.util.Locale.ROOT));
        driver(false,0,engine);
        driver(true,0,engine);
        driver(false,80,engine);
        System.out.println("PASS provider port · amendment · screenshot · "+engine);
        var main=new Handler();
        var reads=new SdkReads(main);
        var assets=new AssetManager();
        var searchStarted=new CountDownLatch(1);
        var readFinished=new CountDownLatch(1);
        var draft=new java.util.concurrent.atomic.AtomicReference<>("int main(){return 0;}");
        try(var task=new TaskActions(main,(command,reply)->{
            try{
                String name=command.getString("action");
                if(SdkReads.supports(name)&&reads.accepts(name)){
                    reads.start(command,reply,c->{
                        boolean search=name.equals("sdk_search");
                        if(search)searchStarted.countDown();
                        try{
                            if(!(search?readFinished:searchStarted).await(8,SECONDS))
                                throw new IOException("Expected overlapping SDK lookups");
                        }catch(InterruptedException aborted){throw new IOException("Interrupted");}
                        return SdkHeaders.query(assets,c);
                    },result->{
                        reply.json(result);
                        if(name.equals("sdk_read"))readFinished.countDown();
                    });
                }
                else if(name.equals("state")&&!reads.busy())reply.json(obj("source","task-fixture"));
                else if(name.equals("git_status")&&!reads.busy())reply.json(obj("initialized",false));
                else if(name.equals("git_init")&&!reads.busy())reply.json(obj("initialized",true,"branch","fixture-main"));
                else if(!reads.busy()&&"main.cpp".equals(command.optString("path"))&&name.equals("edit")){
                    draft.set(Project.replaceUnique("main.cpp",draft.get(),command.getString("old"),command.getString("text")));
                    reply.json(obj("changed",true));
                }else if(!reads.busy()&&name.equals("read")&&"main.cpp".equals(command.optString("path"))){
                    reply.json(obj("text",draft.get()));
                }else reply.error("unsupported in this fixture");
            }catch(Exception invalid){reply.error("invalid");}
        })){
            var verify=Class.forName("dev.vklab.lab.agent.TaskProbe").getMethod("verify",AgentDriver.Actions.class,Set.class);
            var enabled=new java.util.TreeSet<String>();
            task.definitions().forEach(d->enabled.add(d.name()));
            System.out.println(verify.invoke(null,task,enabled));
            check(draft.get().equals("int main(){return 17;}"));
        }
        System.exit(0);
    }
}
