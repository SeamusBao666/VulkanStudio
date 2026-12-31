package dev.vklab.lab;

import android.content.Intent;
import android.graphics.*;
import android.os.*;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.PopupWindow;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import org.json.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioAiChecks.*;

/** Offline Responses fixtures. Run each exercise only on a disposable, signed-out preview AVD. */
final class DriverChecks {
    private static final String ID="dev.vklab.lab.drivers.lab29";
    private static final String CODE="#include <cstdio>\nint main(){int value=17;std::printf(\"AGENT-%d\\n\",value);return 0;}\n";
    private static final String EDITED=CODE.replace("value=17","value=42");
    private static final ToolMenu MENU=new ToolMenu(StudioActionSchema.agentTools(false,true,false,null));
    private final StudioAiChecks test;
    private final String tag="Driver"+Long.toHexString(SystemClock.elapsedRealtimeNanos());
    private StudioActivity a;
    private StudioUi ui;
    private AgentDriver.Engine engine;

    DriverChecks(StudioAiChecks test){this.test=test;}
    static boolean preview(android.content.Context context){
        // PICO lists the translated ARM ABI first. Require the emulator device name
        // and an actual x86_64 process when installing this fixture with --abi x86_64.
        return (ID.equals(context.getPackageName())||"dev.vklab.lab.drivers.lab30".equals(context.getPackageName()))&&("x86_64".equals(Build.SUPPORTED_ABIS[0])||
            "pico_spaceos_emulator_x86_64".equals(Build.DEVICE)&&"x86_64".equals(System.getProperty("os.arch")));
    }

    private <T> T main(Callable<T> work)throws Exception{
        var task=new FutureTask<>(work);
        test.runOnMainSync(task);
        return task.get();
    }
    static JSONObject call(String action,Object... fields)throws Exception{
        String name=Objects.requireNonNull(MENU.route(action));
        var args=obj(fields);
        if(!name.equals(action))args.put("op",action);
        return obj("type","function_call","namespace","studio","name",name,"arguments",args.toString());
    }
    private static JSONObject read()throws Exception{return call("read","path",Project.ENTRY);}
    private static JSONObject edit()throws Exception{
        return call("edit","path",Project.ENTRY,"old","value=17","text","value=42");
    }

    // A follow-up must be a single user input. It can remain in the next
    // request's history, but must never become an additional user message.
    static void singleUserInput(JSONArray input,String marker)throws JSONException{
        int matches=0;
        for(int i=0;i<input.length();i++){
            var item=input.getJSONObject(i);
            if(!"message".equals(item.opt("type"))||!"user".equals(item.opt("role")))continue;
            var content=item.getJSONArray("content");
            for(int j=0;j<content.length();j++){
                var part=content.getJSONObject(j);
                if(!"input_text".equals(part.opt("type")))continue;
                String text=part.getString("text");
                if(text.contains(marker)){
                    check(text.indexOf(marker)==text.lastIndexOf(marker),"duplicated text in user input");
                    matches++;
                }
            }
        }
        check(matches==1,"expected one user input, got "+matches);
    }

    @FunctionalInterface interface Script {
        JSONObject respond(int index,JSONObject previous,List<String> images)throws Exception;
    }

    /** Only the provider is synthetic. Use the production SSE parser and the real tool catalogue. */
    static final class Fixture implements AgentProvider {
        private final Script script;
        private final String continuation=UUID.randomUUID().toString();
        Observer events;
        private volatile boolean live=true,answered;
        private volatile Throwable failure;
        private volatile int posts;
        private boolean manualSwitch;
        private volatile String supplement;
        private volatile int receivedAt=-1;
        private String damaged="";
        private boolean compact;
        private AgentDriver.Model catalog;
        private boolean codex;
        private final CodexResponses responses=new CodexResponses();
        private long bytes;

        Fixture(Script script){this.script=script;}
        private static void frame(StringBuilder body,JSONObject event){
            body.append("data: ").append(event).append("\n\n");
        }
        public String complete(Request request){throw new AssertionError("Chat received an Agent task");}
        public String modelName(){return catalog!=null?catalog.id():codex?"gpt-5.4-mini":"fixture";}
        public boolean sessionActive(){return live;}
        public void close(){live=false;}
        public AgentDriver.Model agentSpec(Selection choice,boolean image){
            if(catalog!=null)return catalog;
            return new AgentDriver.Model(codex?"OPENAI":"CHATGPT",modelName(),"high",400000,128000,true);
        }
        public void streamCodex(Selection choice,String body,Consumer<String> sink,Admission admission)throws Exception{
            check(codex,"driver mismatch");
            try{
                var normalized=responses.prepare(agentSpec(choice,false),body,1500);
                stream(choice,normalized.body(),sink,admission);
            }catch(Exception ex){
                if(failure==null)failure=ex;
                throw ex;
            }
        }
        public void stream(Selection choice,String body,Consumer<String> sink,Admission admission)throws Exception{
            try{
                int index=posts++;
                bytes+=body.getBytes(UTF_8).length;
                var req=new JSONObject(body);
                check(req.getBoolean("stream")&&!req.getBoolean("store")&&modelName().equals(req.getString("model"))
                    &&(catalog!=null?!req.has("reasoning"):"high".equals(req.getJSONObject("reasoning").getString("effort"))),"provider selection");
                var groups=req.getJSONArray("tools");
                JSONArray tools=groups;
                boolean plan=catalog!=null||!codex;
                String namespace=codex?"functions":"studio";
                if(plan&&groups.length()>0){
                    var group=groups.getJSONObject(0);
                    check(groups.length()==1&&"namespace".equals(group.getString("type"))
                        &&namespace.equals(group.getString("name")),"foreign tools");
                    tools=group.getJSONArray("tools");
                }
                var expected=catalog!=null&&!catalog.vision()?
                    new ToolMenu(StudioActionSchema.agentTools(false,false,false,null)):MENU;
                var names=new HashSet<String>();
                for(int i=0;i<tools.length();i++){
                    var tool=tools.getJSONObject(i);
                    String name=tool.getString("name");
                    check("function".equals(tool.getString("type"))&&names.add(name)&&expected.advertised(name),"unexpected tool");
                }
                boolean summary=compact&&index==1;
                check(summary?names.isEmpty()&&!req.getBoolean("parallel_tool_calls"):
                    names.size()==expected.definitions.size(),"incomplete catalogue");
                var input=req.getJSONArray("input");
                var images=new ArrayList<String>();
                long imageChars=0;
                JSONObject previous=null;
                boolean opaque=false;
                for(int i=0;i<input.length();i++){
                    var item=input.getJSONObject(i);
                    switch(item.getString("type")){
                        case "reasoning" -> {
                            check(!item.has("content"),"private reasoning exposed");
                            if(continuation.equals(item.optString("encrypted_content")))opaque=true;
                        }
                        case "function_call" -> check(plan?namespace.equals(item.opt("namespace")):
                            item.isNull("namespace"),"replayed function namespace");
                        case "function_call_output" -> {
                            if(("call_"+index).equals(item.getString("call_id"))){
                                check(previous==null,"duplicate response");
                                var parts=item.optJSONArray("output");
                                previous=new JSONObject(parts==null?item.getString("output"):parts.getJSONObject(0).getString("text"));
                            }
                            if(codex&&item.optJSONArray("output")!=null){
                                var parts=item.getJSONArray("output");
                                for(int k=0;k<parts.length();k++){
                                    var part=parts.getJSONObject(k);
                                    if(!"input_image".equals(part.optString("type")))continue;
                                    String url=part.getString("image_url");
                                    check(url.startsWith("data:image/png;base64,"),"nonlocal result");
                                    images.add(url);imageChars+=url.length();
                                }
                            }
                        }
                        case "message" -> {
                            check(!plan||!"system".equals(item.opt("role")),"unsupported plan role");
                            var content=item.getJSONArray("content");
                            for(int k=0;k<content.length();k++){
                                var part=content.getJSONObject(k);
                                if(!"input_image".equals(part.optString("type")))continue;
                                String url=part.getString("image_url");
                                check("user".equals(item.getString("role"))&&url.startsWith("data:image/png;base64,"),"nonlocal image");
                                images.add(url);
                                imageChars+=url.length();
                            }
                        }
                    }
                }
                if(compact&&index==2){
                    check(input.toString().contains("SYNTHETIC-SUMMARY")&&previous==null,"summary or history");
                }else if(manualSwitch&&index==1){
                    check(input.toString().contains("旧工程指令已失效")&&previous==null,"stale reply replayed");
                }else if(index>0)check(previous!=null&&(opaque||manualSwitch||compact),"lost call id or continuation");
                if(supplement!=null&&index>0){
                    singleUserInput(input,supplement);
                    if(receivedAt<0)receivedAt=index;
                }
                admission.before(body.length()-imageChars,!images.isEmpty());
                events.beforePost();
                JSONObject action=script.respond(index,previous,images);
                var output=new JSONArray();
                if(index==0&&!compact)output.put(obj("type","reasoning","id","rs_first","encrypted_content",continuation,
                    "summary",new JSONArray(),"content",new JSONArray().put(obj("type","reasoning_text","text","private"))));
                if(action!=null){
                    if(plan)action.put("namespace",namespace);
                    else action.remove("namespace");
                    output.put(action.put("id","fc_"+posts).put("call_id","call_"+posts).put("status","completed"));
                }else{
                    output.put(obj("type","message","id","msg_done","role","assistant","phase","final_answer","status","completed",
                        "content",new JSONArray().put(obj("type","output_text","text",summary?"SYNTHETIC-SUMMARY":"已核对本机回执。"))));
                }
                int cost=compact&&index==0?999999:42;
                var response=obj("status","completed","output",output,"model",modelName(),"usage",
                    obj("input_tokens",cost,"input_tokens_details",obj("cached_tokens",3),"output_tokens",8,"total_tokens",cost+8));
                String sse="data: "+obj("type","response.completed","response",response)+"\n\n";
                if(codex){
                    String id="resp_"+posts;
                    response.put("id",id);
                    var frames=new StringBuilder();
                    frame(frames,obj("type","response.created","response",obj("id",id)));
                    for(int i=0;i<output.length();i++)frame(frames,obj("type","response.output_item.done",
                        "output_index",i,"item",output.get(i)));
                    if(!damaged.equals("Truncated"))frame(frames,obj("type","response.completed","response",response));
                    if(damaged.equals("LateError"))frame(frames,obj("type","response.failed"));
                    responses.forward(new ByteArrayInputStream(frames.toString().getBytes(UTF_8)),
                        "text/event-stream",events,()->{if(!live)throw new IOException();},sink);
                }else{
                    var turn=new ChatGptResponses.Turn();
                    turn.agent=true;turn.events=sink;turn.progress=events;
                    ChatGptResponses.parse(turn,new ByteArrayInputStream(sse.getBytes(UTF_8)),"text/event-stream","req_fixture");
                }
                answered=action==null;
            }catch(Exception|AssertionError e){
                failure=e;
                throw new IOException("Offline provider fixture failed");
            }
        }
    }

    private StudioOperator.ProviderTask begin(Project project,String prompt,boolean manual,
                                              Fixture fixture,List<AiImage> images)throws Exception{
        return main(()->{
            check(!a.getFileStreamPath(project.key()).exists(),"project collision");
            a.loadDraft(project.copy());
            return begin(prompt,new StudioOperator.Grant(manual),fixture,images);
        });
    }
    // Called on the UI thread. A relay keeps the open editor and its undo history.
    private StudioOperator.ProviderTask begin(String prompt,StudioOperator.Grant grant,
                                              Fixture fixture,List<AiImage> images)throws Exception{
        fixture.codex=engine==AgentDriver.Engine.CODEX;
        AgentDriver driver=CodexDriver.open(a,engine);
        var task=a.operator.new ProviderTask(observer->{fixture.events=observer;return fixture;},
            fixture.catalog!=null?ModelProvider.Selection.AUTO:new ModelProvider.Selection(fixture.modelName(),"high"),driver);
        if(!a.operator.beginTask(prompt,grant,task,images)){
            task.close();
            throw new AssertionError("task rejected");
        }
        return task;
    }
    private void completed(Fixture fixture,StudioOperator.ProviderTask task)throws Exception{
        test.awaitUi(()->!a.operator.active(),"driver completion");
        if(fixture.failure!=null)throw new AssertionError(fixture.failure);
        if(fixture.codex){
            var driver=(CodexDriver)field(task,"driver");
            test.checkpoint("Codex isolated UID="+driver.workerUid()+" parent="+android.os.Process.myUid()+" posts="+fixture.posts+" "+field(driver,"diagnostic"));
            check(android.os.Process.isIsolatedUid(driver.workerUid())&&driver.workerUid()!=android.os.Process.myUid(),"UID");
        }
        int posts=fixture.posts;
        var totals=task.totals();
        if(!fixture.answered||!task.closed||totals.posts()!=posts||totals.reports()!=posts)
            test.checkpoint("Driver terminal status posts="+posts+" reports="+totals.reports()+" closed="+task.closed+" answered="+fixture.answered);
        check(fixture.answered&&task.closed&&totals.posts()==posts&&totals.reports()==posts,"missing terminal event");
        check(task.receipt(0).contains("Agent · "+engine.title+" · "+fixture.modelName()+" · high"),"missing driver receipt");
        check(totals.input()==42L*posts&&totals.cached()==3L*posts&&totals.output()==8L*posts,"wrong token receipt");
        check(main(a::approvalMode)==Approval.MANUAL,"approval changed");
    }
    private static Project project(String name,String source){
        return new Project(name,"cpp",Map.of(Project.ENTRY,source));
    }
    private void undo(Project original,String changed)throws Exception{
        main(()->{
            check(a.projectName().equals(original.name)&&a.current().source().equals(changed),"wrong target");
            check(a.operator.canUndo(),"no undo");
            a.operator.undo();
            check(a.current().sameContents(original),"undo erased a manual change");
            return null;
        });
    }

    private void console(Bundle out)throws Exception{
        test.checkpoint(engine+" / blank C++");
        Project blank=project(tag+"Blank","");
        var png=List.of(color(Color.RED),color(Color.BLUE));
        var trial=new Fixture((n,r,images)->{
            check(images.equals(AiImage.urls(png)),"lost, reordered or unselected images");
            return switch(n){
                case 0 -> read();
                case 1 -> {
                    check(r.getString("text").isEmpty(),"nonempty start");
                    yield call("write","path",Project.ENTRY,"text",CODE);
                }
                case 2 -> read();
                case 3 -> {check(CODE.equals(r.getString("text")),"write readback");yield edit();}
                case 4 -> read();
                case 5 -> {
                    check(EDITED.equals(r.getString("text")),"edit readback");
                    yield call("run","capture",0,"rebuild",1);
                }
                case 6 -> {
                    JSONObject report=r.getJSONObject("report");
                    check(!r.getBoolean("autoSaved")&&report.getInt("exitCode")==0&&r.getString("log").contains("AGENT-42"),
                        "missing stdout or exit");
                    out.putLong("compileMs",report.getLong("compileMs"));
                    yield null;
                }
                default -> throw new AssertionError("replay");
            };
        });
        long start=SystemClock.elapsedRealtime();
        var task=begin(blank,"从空白 main.cpp 写控制台程序，把 17 改成 42，读回并编译运行，检查标准输出。",false,trial,png);
        var runner=(DeviceRunner)field(a,"deviceRunner");
        test.awaitUi(()->runner.active()||!a.operator.active(),"running console");
        trial.supplement="请保留编译结果并核对输出 "+UUID.randomUUID();
        check(main(()->runner.active()&&a.operator.add(trial.supplement)&&a.operator.active()&&
            field(field(a.operator,"current"),"modelTask")==task),"lost active tool");
        completed(trial,task);
        check(trial.receivedAt==6&&trial.posts==7,"missing or repeated live supplement");
        test.checkpoint(engine+" / running tool: one user input on POST 7 / "+trial.supplement);
        check(task.totals().tools()==6&&Project.load(a,blank.key()).sameContents(blank),"unexpected tool count or save");
        long elapsed=SystemClock.elapsedRealtime()-start;
        undo(blank,EDITED);
        String result=obj("engine",engine.name(),"provider","synthetic Responses","stdout","AGENT-42","exit",0,
            "posts",trial.posts,"tools",task.totals().tools(),"input",task.totals().input(),"cached",task.totals().cached(),
            "output",task.totals().output(),"requestBytes",trial.bytes,"elapsedMs",elapsed,"compileMs",out.getLong("compileMs")).toString();
        out.putString("console",result);
        test.checkpoint(result);
    }
    static AiImage color(int color)throws IOException{
        var bitmap=Bitmap.createBitmap(16,16,Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(color);
        try{return AiImage.freeze("fixture",bitmap);}finally{bitmap.recycle();}
    }
    private static Bitmap decode(String url){
        byte[] bytes=Base64.getDecoder().decode(url.substring(url.indexOf(',')+1));
        return BitmapFactory.decodeByteArray(bytes,0,bytes.length);
    }
    private static void pixel(List<String> images,int count,int expected){
        check(images.size()==count,"image missing or repeated");
        Bitmap bitmap=decode(images.get(count-1));
        try{check(bitmap.getPixel(0,0)==expected,"wrong image");}finally{bitmap.recycle();}
    }

    private void crossProject(Bundle out)throws Exception{
        test.checkpoint(engine+" / cross-project");
        String manual="// user palette\n"+CODE;
        var target=project(tag+"B",CODE);
        var source=new Project(tag+"A","cpp",Map.of(Project.ENTRY,"int main(){return 42;}",
            "a.png",Base64.getEncoder().encodeToString(color(Color.GREEN).png),
            "b.png",Base64.getEncoder().encodeToString(color(Color.YELLOW).png)));
        check(!a.getFileStreamPath(source.key()).exists(),"source collision");
        source.store(a,source.key());
        var savedSource=Project.load(a,source.key());
        var trial=new Fixture((n,r,images)->switch(n){
            case 0 -> read();
            case 1 -> {
                check(CODE.equals(r.getString("text")),"target");
                main(()->{ui.editor.setText(manual);return null;});
                yield call("open","name",source.name);
            }
            case 2 -> {
                check(source.name.equals(r.getJSONObject("state").getString("name")),"wrong source");
                yield call("image","path","a.png");
            }
            case 3 -> {pixel(images,1,Color.GREEN);yield call("image","path","b.png");}
            case 4 -> {pixel(images,2,Color.YELLOW);yield read();}
            case 5 -> {
                check(source.source().equals(r.getString("text")),"source read");
                yield call("open","name",target.name);
            }
            case 6 -> {
                check(r.getBoolean("draftRestored")&&target.name.equals(r.getJSONObject("state").getString("name")),"target lost");
                yield edit();
            }
            case 7 -> {
                check(r.getBoolean("isError")&&r.toString().contains("read"),"stale edit accepted");
                yield read();
            }
            case 8 -> {check(manual.equals(r.getString("text")),"manual edit lost");yield edit();}
            case 9 -> read();
            case 10 -> {check(manual.replace("value=17","value=42").equals(r.getString("text")),"target readback");yield null;}
            default -> throw new AssertionError("replay");
        });
        var task=begin(target,"查看 "+source.name+" 的两张图片和代码，在 "+target.name+" 里修改数字，保留配色。",false,trial,List.of());
        completed(trial,task);
        check(Project.load(a,source.key()).sameContents(savedSource),"source changed");
        check(Project.load(a,target.key()).sameContents(target),"draft saved over target");
        undo(project(target.name,manual),manual.replace("value=17","value=42"));
        out.putString("visit","PASS · two images, return to B, stale edit rejected, read/edit/read, undo retained manual edit");
    }

    private void permissions(Bundle out)throws Exception{
        test.checkpoint(engine+" / authority");
        var trial=new Fixture((n,r,images)->switch(n){
            case 0 -> call("state","approval","auto");
            case 1 -> {check(r.getBoolean("isError"),"self approval");yield call("ui_click","target","approval");}
            case 2 -> {check(r.getBoolean("isError"),"approval UI exposed");yield call("state");}
            case 3 -> {check(r.getBoolean("library")&&!r.has("approval"),"changed scope");yield null;}
            default -> throw new AssertionError("replay");
        });
        var task=begin(project(tag+"Scope",CODE),"检查当前工程状态。",true,trial,List.of());
        completed(trial,task);

        var manual=new Fixture((n,r,images)->call("run","capture",0));
        var pending=begin(project(tag+"Manual",CODE),"编译运行。",true,manual,List.of());
        test.awaitUi(()->{
            try{return !a.operator.active()||field(field(a.operator,"current"),"confirmation")!=null;}
            catch(Exception e){throw new AssertionError(e);}
        },"manual approval");
        main(()->{
            var dialog=(android.app.AlertDialog)field(field(a.operator,"current"),"confirmation");
            check(dialog.isShowing()&&!a.hasLog(),"ran before approval");
            dialog.cancel();
            return null;
        });
        test.awaitUi(()->!a.operator.active(),"manual refusal");
        check(pending.closed&&manual.posts==1&&main(()->!a.hasLog()&&a.approvalMode()==Approval.MANUAL),"ran after refusal");
        out.putString("authority","PASS · invalid approval field, protected target and manual run refusal");
    }

    /** Hold a real provider response while the corresponding action loses its authority or its target. */
    private void stale(String cause)throws Exception{
        test.checkpoint(engine+" / "+cause);
        var entered=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var finished=new CountDownLatch(1);
        var before=project(tag+cause,CODE);
        var after=cause.equals("Reload")?project(tag+"C",CODE):before;
        var trial=new Fixture((n,r,images)->{
            if(n==1){
                if(cause.equals("FollowUp")){
                    check(r.getBoolean("isError"),"stale edit was not rejected");
                    pixel(images,1,Color.GREEN);
                }
                return call("state");
            }
            if(n==2){check(after.name.equals(r.getString("name")),"reload target");return null;}
            check(n==0,"extra response");
            entered.countDown();
            try{
                // Simulate buffered bytes arriving even after cancellation woke the transport.
                while(true)try{release.await();break;}catch(InterruptedException cancelled){}
                return edit();
            }finally{finished.countDown();}
        });
        trial.manualSwitch=cause.equals("Reload");
        var followUp=List.of(color(Color.GREEN));
        var task=begin(before,"把 17 改为 42。",true,trial,List.of());
        try{
            test.awaitUi(()->entered.getCount()==0||!a.operator.active(),"held post");
            check(entered.getCount()==0,"post not reached");
            main(()->{
                var panel=(CodexPanel)field(field(a,"assistant"),"codex");
                check(!((View)field(panel,"modePicker")).isEnabled(),"driver switch during task");
                check(!ui.undo.isEnabled()&&!ui.redo.isEnabled(),"history during task");
                switch(cause){
                    case "Stop" -> a.operator.interrupt("停止本次测试");
                    case "FollowUp" -> {
                        trial.supplement="不要改动，改为核对绿色参考图 "+UUID.randomUUID();
                        check(a.operator.add(trial.supplement,followUp)&&a.operator.active(),"follow-up stopped task");
                    }
                    case "Revoke" -> trial.live=false;
                    case "Reload" -> a.loadDraft(after.copy());
                    default -> throw new AssertionError();
                }
                return null;
            });
        }finally{release.countDown();}
        check(finished.await(5,TimeUnit.SECONDS),"provider did not return");
        test.awaitUi(()->!a.operator.active(),"late result");
        test.waitForIdleSync();
        if(cause.equals("FollowUp")){
            completed(trial,task);
            check(trial.receivedAt==1&&trial.posts==3&&main(()->a.current().sameContents(before)),"stale follow-up edit");
            test.checkpoint(engine+" / stale edit rejected: one user input on POST 2, retained once on POST 3 / "+trial.supplement);
            return;
        }
        // A manual project switch still invalidates the isolated turn.
        boolean resumed=trial.manualSwitch&&engine!=AgentDriver.Engine.CODEX;
        if(resumed)completed(trial,task);
        check(task.closed&&task.totals().tools()==(resumed?1:0)&&
            main(()->after.name.equals(a.projectName())&&a.current().sameContents(after)),"stale write");
    }

    private static JSONObject imagePart(String value){
        return obj("type","input_image","image_url",value);
    }
    private static JSONObject userText(String... values){
        var parts=new JSONArray();
        for(var value:values)parts.put(obj("type","input_text","text",value));
        return obj("type","message","role","user","content",parts);
    }
    private static void supplementBoundary()throws Exception{
        var ledger=new CodexImages(List.of());
        String first="用户补充（1）\n继续核对",second="用户补充（2）\n继续核对",third="用户补充（3）\n继续核对";
        var start=userText(obj("task","继续核对","history",first).toString());
        var initial=new JSONArray().put(start);
        ledger.verify(initial);
        ledger.expect(1,first,List.of());
        ledger.expect(2,second,List.of());
        ledger.verify(initial);
        check(ledger.delivered()==0,"history accepted as supplement");
        var one=userText(first);
        var two=userText(second);
        for(var invalid:List.of(new JSONArray().put(start).put(one).put(one).put(two),
                new JSONArray().put(start).put(two).put(one).put(two),
                new JSONArray().put(start).put(userText(first,first)).put(two))){
            try{ledger.verify(invalid);throw new AssertionError("replayed or reordered supplement");}
            catch(ModelProvider.Failure denied){}
            check(ledger.delivered()==0,"bad input advanced the revision");
        }
        var both=initial.put(one).put(two);
        ledger.verify(both);
        ledger.verify(both);
        check(ledger.delivered()==2,"lost identical request with distinct revisions");
        ledger.expect(3,third,List.of());
        ledger.verify(both,true);
        ledger.verify(new JSONArray().put(userText("摘要："+first)).put(userText(third)));
        check(ledger.delivered()==3,"supplement after compaction");
    }
    private static void imageBoundary(Bundle out)throws Exception{
        supplementBoundary();
        String red=color(Color.RED).dataUrl(),blue=color(Color.BLUE).dataUrl();
        var ledger=new CodexImages(List.of(red,blue));
        var parts=new JSONArray();
        var input=new JSONArray().put(obj("type","message","role","user","content",parts));
        parts.put(imagePart(blue));
        try{ledger.verify(input);throw new AssertionError("missing user image");}catch(ModelProvider.Failure denied){}
        parts.put(imagePart(red));
        try{ledger.verify(input);throw new AssertionError("reordered images");}catch(ModelProvider.Failure denied){}
        parts.put(0,imagePart(red)).put(1,imagePart(blue));
        ledger.verify(input);
        try{ledger.verify(new JSONArray());throw new AssertionError("lost selected images");}catch(ModelProvider.Failure denied){}
        ledger.result("read-file",List.of(blue));
        var image=new JSONArray().put(imagePart(red));
        var receipt=obj("type","function_call_output","call_id","read-file","output",image);
        input.put(receipt);
        try{ledger.verify(input);throw new AssertionError("wrong tool image");}catch(ModelProvider.Failure denied){}
        image.put(0,imagePart(blue));
        receipt.put("call_id","wrong");
        try{ledger.verify(input);throw new AssertionError("wrong image owner");}catch(ModelProvider.Failure denied){}
        receipt.put("call_id","read-file");
        ledger.verify(input);
        ledger.expect(1,"first",List.of(blue));
        ledger.expect(2,"next",List.of());
        var more=new JSONArray().put(obj("type","input_text","text","first"));
        input.put(obj("type","message","role","user","content",more));
        input.put(obj("type","message","role","user","content",new JSONArray().put(imagePart(blue))));
        try{ledger.verify(input);throw new AssertionError("wrong message owner");}catch(ModelProvider.Failure denied){}
        input.remove(input.length()-1);
        more.put(imagePart(blue));
        ledger.verify(input);
        check(ledger.delivered()==1,"acknowledged an absent supplement");
        input.put(obj("type","message","role","user","content",
            new JSONArray().put(obj("type","input_text","text","next"))));
        ledger.verify(input);
        check(ledger.delivered()==2,"missing next supplement");
        input.remove(input.length()-1);
        try{ledger.verify(input);throw new AssertionError("lost delivered text");}catch(ModelProvider.Failure denied){}
        out.putString("images","PASS · PNG order and ownership, supplement replay, repeated user text and compaction");
    }

    private void brokenStream(Bundle out)throws Exception{
        for(String damage:List.of("Truncated","LateError","ForeignTool")){
            test.checkpoint(engine+" / "+damage);
            var before=project(tag+damage,CODE);
            var trial=new Fixture((n,r,images)->{
                check(n==0,"retry after invalid stream");
                var change=edit();
                if(damage.equals("ForeignTool"))change.put("name","shell");
                return change;
            });
            trial.damaged=damage;
            var task=begin(before,"把 17 改为 42。",true,trial,List.of());
            test.awaitUi(()->!a.operator.active(),"invalid stream");
            check(trial.posts==1&&trial.failure instanceof IOException&&!trial.answered&&task.closed&&
                task.totals().tools()==0&&main(()->a.current().sameContents(before)&&a.approvalMode()==Approval.MANUAL),
                "unverified edit or unexpected failure");
        }
        out.putString("streams","PASS · truncated stream, failure after completed and foreign shell tool blocked");
    }

    // Exercise Android's real file attributes, including links that the isolated
    // file broker cannot create. Use only the private synthetic frame for this run.
    private void outputBoundary(Bundle out)throws Exception{
        var files=new RunFiles(a,()->tag,false);
        var root=files.run.resolve("output");
        var dir=java.nio.file.Files.createDirectories(root.resolve("gallery"));
        var image=dir.resolve("frame.png");
        java.nio.file.Files.write(image,color(Color.GREEN).png);
        try{files.outputRoot();throw new AssertionError("unfinished output");}catch(IOException denied){}
        var produced=RunFiles.class.getDeclaredField("produced");
        produced.setAccessible(true);produced.setBoolean(files,true);
        check(files.finish(true),"closed output");
        var frame=RunOutput.image(files,"gallery/frame.png");
        try{check(frame.getPixel(0,0)==Color.GREEN,"output pixels");}
        finally{frame.recycle();}
        java.nio.file.Files.createSymbolicLink(root.resolve("alias"),dir);
        try{RunOutput.image(files,"alias/frame.png");throw new AssertionError("symbolic link");}catch(IOException denied){}
        try{RunOutput.image(files,"../input/frame.png");throw new AssertionError("escaped file");}catch(IOException denied){}
        String proof="PASS · closed PNG pixels, unfinished output, symlink and traversal";
        var alias=root.resolve("copy.png");
        try{java.nio.file.Files.createLink(alias,image);}
        catch(java.nio.file.AccessDeniedException blocked){
            // Android may reject link(2) before an app can create a hard link.
            check(java.nio.file.Files.notExists(alias,java.nio.file.LinkOption.NOFOLLOW_LINKS)
                &&android.system.Os.lstat(image.toString()).st_nlink==1,"partial link");
            out.putString("output",proof+" · OS blocked hard link creation");
            return;
        }
        for(var path:List.of("gallery/frame.png","copy.png"))
            try{RunOutput.image(files,path);throw new AssertionError("hard link");}catch(IOException denied){}
        out.putString("output",proof+" · app rejected both hard links");
    }

    private void runtime(Bundle out)throws Exception{
        test.checkpoint(engine+" / runtime groups and output");
        var png=color(Color.GREEN).png;
        var bytes=new StringJoiner(",");
        for(byte b:png)bytes.add(Integer.toString(b&255));
        var source="""
            #include <studio_files.hpp>
            int main(){
                const unsigned char data[]={%s};
                studio::files::write_bytes(studio::files::output("tile.png"),data,sizeof(data));
                return 17;
            }
            """.formatted(bytes);
        String hash=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(png));
        var ids=new String[2];
        var trial=new Fixture((n,r,images)->switch(n){
            case 0 -> call("tools","name","output_stat");
            case 1 -> {
                check("runtime".equals(r.getString("tool"))&&"output_stat".equals(r.getString("op"))
                    &&r.getJSONObject("inputSchema").getJSONArray("required").length()==2,"output schema");
                yield call("output_stat","path","tile.png");
            }
            case 2 -> {check(r.getBoolean("isError"),"missing runId accepted");yield call("run","capture",0);}
            case 3 -> {
                ids[0]=r.getJSONObject("report").getString("id");
                yield call("execution_status");
            }
            case 4 -> {
                check(!r.optBoolean("isError")&&"finished".equals(r.getString("phase"))&&"error".equals(r.getString("status"))
                    &&ids[0].equals(r.getString("id"))&&r.getInt("exitCode")==17,"failed program, successful status query");
                yield call("output_list","runId",ids[0]);
            }
            case 5 -> {check(r.getBoolean("isError"),"failed run shared");yield read();}
            case 6 -> call("edit","path",Project.ENTRY,"old","return 17;","text","return 0;");
            case 7 -> call("run","capture",0);
            case 8 -> {
                ids[1]=r.getJSONObject("report").getString("id");
                yield call("execution_status");
            }
            case 9 -> {
                check(ids[1].equals(r.getString("id"))&&r.getInt("exitCode")==0,"retry status");
                yield call("output_list","runId",ids[0]);
            }
            case 10 -> {check(r.getBoolean("isError"),"stale id accepted");yield call("output_list","runId",ids[1]);}
            case 11 -> {
                check(ids[1].equals(r.getString("run"))&&"tile.png".equals(r.getJSONArray("entries")
                    .getJSONObject(0).getString("path")),"list");
                yield call("output_stat","runId",ids[1],"path","missing.png");
            }
            case 12 -> {
                check(r.getBoolean("isError")&&!r.toString().contains("/data/"),"missing file");
                yield call("output_stat","runId",ids[1],"path","tile.png");
            }
            case 13 -> {
                check(hash.equals(r.getString("sha256"))&&r.getLong("bytes")==png.length,"output bytes");
                yield call("output_image","runId",ids[1],"path","tile.png");
            }
            case 14 -> {
                check(ids[1].equals(r.getString("run"))&&r.getBoolean("imageAttached"),"output image");
                pixel(images,1,Color.GREEN);
                yield null;
            }
            default -> throw new AssertionError("replay");
        });
        var task=begin(project(tag+"Output",source),"编译运行，核对退出码，修改返回值为 0 后重试并核对输出图片。",false,trial,List.of());
        test.awaitUi(()->{
            try{return !a.operator.active()||field(field(a.operator,"current"),"confirmation")!=null;}
            catch(Exception e){throw new AssertionError(e);}
        },"output review");
        if(trial.failure!=null)throw new AssertionError(trial.failure);
        main(()->{
            check(trial.posts==11&&ids[1]!=null&&a.operator.active(),"wrong approval step "+trial.posts);
            var dialog=(android.app.AlertDialog)field(field(a.operator,"current"),"confirmation");
            var message=(android.widget.TextView)dialog.findViewById(android.R.id.message);
            check(dialog.isShowing()&&message.getText().toString().contains(ids[1]),"wrong run in review");
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            return null;
        });
        completed(trial,task);
        check(trial.posts==15,"runtime replay");
        out.putString("runtime","PASS · 15 POSTs, exit 17/0, missing argument, failed/stale run, approved list, missing file, SHA-256, green PNG");
    }

    private void render(Bundle out)throws Exception{
        test.checkpoint(engine+" / real Vulkan frame");
        var triangle=Project.sample(a,"ondevice/triangle",tag+"Triangle");
        var trial=new Fixture((n,r,images)->switch(n){
            case 0 -> call("run","capture",1,"waitMs",1500,"rebuild",1);
            case 1 -> {
                check(r.getBoolean("imageAttached")&&r.getBoolean("stoppedAfterSample")&&images.size()==1,"no run frame");
                Bitmap frame=decode(images.get(0));
                try{
                    int w=frame.getWidth(),h=frame.getHeight();
                    int center=frame.getPixel(w/2,h/2),corner=frame.getPixel(1,1);
                    check(w>50&&h>50&&center!=corner,"blank viewport");
                    out.putString("frame",obj("width",w,"height",h,"center",Integer.toHexString(center),
                        "corner",Integer.toHexString(corner),"run",r.getString("run")).toString());
                    try(var stream=a.openFileOutput("driver-frame-"+engine.name()+".png",0)){
                        check(frame.compress(Bitmap.CompressFormat.PNG,100,stream),"write frame");
                    }
                }finally{frame.recycle();}
                yield call("frame");
            }
            case 2 -> {
                check(r.getBoolean("imageAttached")&&images.size()==2&&images.get(0).equals(images.get(1))&&
                    r.getString("run").equals(new JSONObject(out.getString("frame")).getString("run")),"cached frame or run");
                yield null;
            }
            default -> throw new AssertionError("replay");
        });
        var task=begin(triangle,"编译运行三角形，读取应用画面。",false,trial,List.of());
        completed(trial,task);
        check(task.totals().tools()==2&&out.containsKey("frame"),"missing rendered output");
    }

    private static void fits(android.widget.TextView label){
        var lines=label.getLayout();
        check(lines!=null&&lines.getLineCount()>0&&lines.getHeight()<=label.getHeight()
            -label.getCompoundPaddingTop()-label.getCompoundPaddingBottom(),"mode label height");
        for(int i=0;i<lines.getLineCount();i++)check(lines.getEllipsisCount(i)==0&&
            lines.getLineWidth(i)<=label.getWidth()-label.getCompoundPaddingLeft()-label.getCompoundPaddingRight()+1,
            "mode label clipped");
    }
    private void select(CodexPanel panel,String picker,String target)throws Exception{
        main(()->{
            var button=(android.widget.TextView)field(panel,picker);
            if(picker.equals("modePicker")){
                var layout=button.getLayout();
                test.checkpoint("mode "+button.getText()+" width="+button.getWidth()+
                    " needed="+button.getPaint().measureText(button.getText().toString())+
                    " ellipsis="+(layout==null?-1:layout.getEllipsisCount(0)));
                fits(button);
            }
            check(button.isEnabled()&&button.isShown()&&button.performClick(),"picker missing");
            return null;
        });
        test.waitForIdleSync();
        main(()->{
            var popup=(PopupWindow)field(field(panel,"menus"),"popup");
            var rows=(ViewGroup)((ViewGroup)popup.getContentView()).getChildAt(0);
            View choice=null;
            boolean deprecated=false,unavailable=false;
            int selected=0;
            var order=List.of(a.getString(R.string.ui_chat_mode),"Agent · Codex","Agent · ADK","Agent · Koog");
            check(rows.getChildCount()==5,"expected caption and four flat choices");
            for(int i=0;i<rows.getChildCount();i++){
                var item=rows.getChildAt(i);
                String label=Objects.toString(item.getContentDescription(),"");
                if(label.startsWith(target+" · "))choice=item;
                if(i>0){
                    check(label.startsWith(order.get(i-1)+" · "),"mode order");
                    var group=(ViewGroup)item;
                    for(int j=0;j<group.getChildCount();j++)fits((android.widget.TextView)group.getChildAt(j));
                    if(item.isSelected())selected++;
                }
                if(label.startsWith("Agent · Koog · "))deprecated=label.contains(a.getString(R.string.engine_deprecated));
                if(label.startsWith("Agent · Codex · "))unavailable=BuildConfig.CODEX_ISOLATED?item.isEnabled():
                    !item.isEnabled()&&label.contains(a.getString(R.string.engine_no_server));
            }
            check(selected==1&&deprecated&&unavailable,"missing driver status or reason");
            check(choice!=null&&choice.isEnabled()&&choice.performClick(),"choice missing");
            return null;
        });
        test.waitForIdleSync();
    }
    private static boolean hasLine(View view,String text){
        if(view instanceof android.widget.TextView line)return text.contentEquals(line.getText());
        if(view instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++)
            if(hasLine(group.getChildAt(i),text))return true;
        return false;
    }
    /** Reuse the real history projection without signing in or creating a persistent test identity. */
    private static void chat(JSONArray history,List<AiImage> images)throws Exception{
        var transport=new AgentDriver.Transport(){
            public void post(String body,Consumer<String> sink)throws Exception{
                var request=new JSONObject(body);
                check(!request.has("tools")&&!body.contains("local-receipt"),"tool or usage in Chat");
                check(body.contains("palette-17")&&body.contains("palette-42"),"history missing in Chat");
                var content=request.getJSONArray("input").getJSONObject(1).getJSONArray("content");
                check(content.length()==3&&images.get(0).dataUrl().equals(content.getJSONObject(1).getString("image_url"))
                    &&images.get(1).dataUrl().equals(content.getJSONObject(2).getString("image_url")),"Chat image order");
                var text=obj("type","output_text","text","palette-42");
                var message=obj("type","message","role","assistant","content",new JSONArray().put(text));
                sink.accept(obj("status","completed","output",new JSONArray().put(message)).toString());
            }
            public void text(String delta){}
        };
        try(var driver=AgentDriver.open()){
            var model=new AgentDriver.Model("CHATGPT","fixture","high",400000,128000,true);
            String input=obj("history",AiHistory.recent(history,3000),"question","上次的配色是什么？").toString();
            check("palette-42".equals(driver.chat(transport,model,"Chat fixture",input,AiImage.urls(images))),"Chat reply");
        }
    }
    private void relayHistory(String before,String after)throws Exception{
        test.runOnMainSync(()->a.select(Project.ENTRY));
        test.waitForIdleSync();
        for(var button:List.of(ui.undo,ui.redo)){
            String expected=button==ui.undo?before:after;
            check(main(()->button.isShown()&&button.isEnabled()&&button.performClick()),"history button");
            test.waitForIdleSync();
            check(main(()->expected.equals(a.current().source())&&expected.contentEquals(ui.editor.getText())),
                "wrong relay revision after "+(button==ui.undo?"undo":"redo"));
        }
    }
    private void relayEdit(CodexPanel panel,AgentDriver.Engine target,String key,
                           String before,int from,int to,String output)throws Exception{
        test.runOnMainSync(a::ai);
        test.waitForIdleSync();
        select(panel,"modePicker","Agent · "+target.title);
        engine=main(panel::engine);
        check(engine==target,"wrong relay driver");
        String old="value="+from,replacement="value="+to,after=before.replace(old,replacement);
        var trial=new Fixture((n,r,images)->{
            check(images.isEmpty()&&(n==0||!r.optBoolean("isError")),"relay action failed");
            return switch(n){
                case 0 -> read();
                case 1 -> {
                    check(before.equals(r.getString("text")),"driver missed previous revision");
                    yield call("edit","path",Project.ENTRY,"old",old,"text",replacement);
                }
                case 2 -> read();
                case 3 -> {check(after.equals(r.getString("text")),"wrong relay readback");yield null;}
                default -> throw new AssertionError("relay replay");
            };
        });
        var task=main(()->{
            check(key.equals(a.current().key())&&a.approvalMode()==Approval.MANUAL,"relay scope");
            return begin("读回当前代码，只把 "+old+" 改为 "+replacement+"，保留手动修改并读回。",
                StudioOperator.sendGrant(a.approvalMode()),trial,List.of());
        });
        completed(trial,task);
        check(trial.posts==4&&task.totals().tools()==3&&before.equals(Project.load(a,key).source()),
            "relay calls or checkpoint");
        relayHistory(before,after);
        // Use the ordinary editor Run action only after the manual-mode Agent task has ended.
        check(main(()->!a.operator.active()&&ui.run.isShown()&&ui.run.isEnabled()&&
            ui.run.performClick()&&a.deviceActive()),"relay Run");
        test.awaitUi(()->!a.deviceActive(),"relay console");
        check(main(()->key.equals(a.current().key())&&after.equals(a.current().source())&&
            after.equals(Project.load(a,key).source())&&a.report().optInt("exitCode",-1)==0&&
            ui.console.getText().toString().contains(output)&&a.approvalMode()==Approval.MANUAL),"relay output");
        test.checkpoint(engine+" / read-edit-read, undo/redo, Run, saved readback / "+output+" exit=0");
    }
    private void relay(Bundle out)throws Exception{
        check(BuildConfig.CODEX_ISOLATED,"relay needs Codex");
        String start=CODE.replace("value=17","value=0"),typed=CODE.replace("AGENT-","HUMAN-");
        var original=project(tag+"Relay",start);
        var key=original.key();
        main(()->{
            check(!a.getFileStreamPath(key).exists(),"relay collision");
            a.loadDraft(original.copy());
            a.ai();
            return null;
        });
        test.waitForIdleSync();
        var panel=(CodexPanel)field(field(a,"assistant"),"codex");
        var saved=panel.engine();
        try{
            relayEdit(panel,AgentDriver.Engine.ADK,key,start,0,17,"AGENT-17");
            main(()->{
                a.select(Project.ENTRY);
                int offset=ui.editor.getText().toString().indexOf("AGENT-");
                check(offset>=0,"missing ADK output prefix");
                ui.editor.getText().replace(offset,offset+6,"HUMAN-");
                return null;
            });
            relayHistory(CODE,typed);
            check(main(()->a.unsaved()&&CODE.equals(Project.load(a,key).source())),"manual draft overwritten");
            test.checkpoint("Manual prefix edit, undo/redo, unsaved draft retained");
            relayEdit(panel,AgentDriver.Engine.CODEX,key,typed,17,42,"HUMAN-42");
            relayEdit(panel,AgentDriver.Engine.KOOG,key,typed.replace("value=17","value=42"),42,73,"HUMAN-73");
        }finally{
            if(main(()->!a.operator.active()&&panel.engine()!=saved)){
                test.runOnMainSync(a::ai);
                test.waitForIdleSync();
                select(panel,"modePicker","Agent · "+saved.title);
            }
            check(a.getSharedPreferences("agent_driver",0).edit().commit(),"relay preference flush");
        }
        check(panel.engine()==saved,"relay driver restore");
        out.putString("driver-relay","PASS · ADK → manual → Codex → Koog, one project, undo/redo and three real runs");
    }
    private void picker(Bundle out)throws Exception{
        test.runOnMainSync(a::ai);
        test.waitForIdleSync();
        var panel=(CodexPanel)field(field(a,"assistant"),"codex");
        if(!BuildConfig.CHATGPT_PLAN)test.verifyProviderChoice(a,panel);
        var old=panel.engine();
        var other=old==AgentDriver.Engine.KOOG?AgentDriver.Engine.ADK:AgentDriver.Engine.KOOG;
        var input=(EditText)field(panel,"input");
        var history=(AiHistory)field(panel,"history");
        String scope=main(()->a.current().key()),thread=history.selected(scope);
        var feed=(ChatFeed)field(panel,"feed");
        var model=field(panel,"selection");
        var rows=new JSONArray().put(obj("user","palette-17","assistant","palette-42","usage","local-receipt"));
        var images=List.of(color(Color.RED),color(Color.BLUE));
        var refs=(AiScreenshot)field(panel,"screenshot");
        var show=AiScreenshot.class.getDeclaredMethod("show",List.class);
        show.setAccessible(true);
        String draft="保留草稿和两张图";
        main(()->{feed.history(rows);input.setText(draft);show.invoke(refs,images);return null;});
        try{
            if(BuildConfig.CODEX_ISOLATED){
                select(panel,"modePicker","Agent · Codex");
                check(panel.engine()==AgentDriver.Engine.CODEX,"Codex selection");
            }
            select(panel,"modePicker","Agent · "+other.title);
            check(panel.engine()==other,"not switched");
            select(panel,"modePicker",a.getString(R.string.ui_chat_mode));
            check(main(()->a.getString(R.string.ui_chat_mode).contentEquals(((View)field(panel,"modePicker"))
                .getContentDescription())&&panel.engine()==other),"driver lost in Chat");
            chat(rows,images);
            select(panel,"modePicker","Agent · "+other.title);
            check(main(()->panel.engine()==other&&field(panel,"feed")==feed&&field(panel,"history")==history
                &&hasLine(feed.view,"palette-17")&&hasLine(feed.view,"palette-42")
                &&thread.equals(history.selected(scope))&&field(panel,"selection").equals(model)
                &&field(panel,"input")==input&&draft.contentEquals(input.getText())&&field(panel,"screenshot")==refs
                &&refs.selected().equals(images)&&!a.operator.active()&&a.approvalMode()==Approval.MANUAL),"lost context");
        }finally{
            if(panel.engine()!=old)select(panel,"modePicker","Agent · "+old.title);
        }
        check(panel.engine()==old,"original driver not restored");
        check(a.getSharedPreferences("agent_driver",0).edit().commit(),"flush restored driver");
        out.putString("picker","PASS · flat menu, Codex availability, Koog deprecated, ADK switch, tool-free Chat, history, draft and two attachments");
    }

    void run(String mode,Bundle out)throws Exception{
        var ctx=test.getTargetContext();
        check(mode.matches("driver-(licenses|picker|relay|system-stop-(arm|read)|background-(openai|deepseek|claude|gemini|glm|seed|read)|account-(seed|read|glm|models)|upgrade-(save|read|stored|pick|persisted|mode)|auto-codex|tls|compact(-plan)?-codex|ui-(openai|deepseek|flash|plan(-picker|-background)?|claude|gemini|glm)|(render-|runtime-)?(koog|adk|codex))")&&preview(ctx)
            &&!new ChatGptAuth(ctx).signedIn(),"disposable preview AVD only");
        check(ApiVendor.selected==null&&Arrays.stream(ApiVendor.values()).noneMatch(ApiVendor::ready),"connected account");
        if(mode.equals("driver-licenses")){
            check("dev.vklab.lab.drivers.lab30".equals(ctx.getPackageName()),"requires lab30 preview");
            new CodexLicenseChecks(test).run(out);
            return;
        }
        if(mode.equals("driver-upgrade-save")||mode.equals("driver-upgrade-read")||mode.equals("driver-upgrade-stored")){
            check(BuildConfig.CODEX_ISOLATED,"Codex preview only");
            int version=ctx.getPackageManager().getPackageInfo(ctx.getPackageName(),0).versionCode;
            boolean save=mode.endsWith("-save");
            check((mode.endsWith("-read")?(version==70||version==72):version==69),"wrong version");
            var sample=project("UpgradeFixture69",CODE);
            var vendor=ApiVendor.DEEPSEEK;
            check(!ApiKeyStorage.saved(ctx,vendor),"requires empty test account");
            vendor.configure("offline-upgrade-fixture-69");
            try{
                var history=new AiHistory(ctx,vendor);
                var key=sample.key();
                if(save){
                    check(!ctx.getFileStreamPath(key).exists()&&history.selected(key).isEmpty(),"fixture collision");
                    sample.store(ctx,key);
                    history.append(history.begin(key),"synthetic 69 question","synthetic 69 response");
                    // The test runner may kill the process before apply() has reached disk.
                    var prefs=(android.content.SharedPreferences)field(history,"prefs");
                    check(prefs.edit().commit(),"flush selected history");
                }
                check(Project.load(ctx,key).sameContents(sample),"source after upgrade");
                var selected=history.selected(key);
                test.checkpoint("v"+version+" stored history selection="+!selected.isEmpty());
                check(!selected.isEmpty()&&history.turns(selected).toString().contains("synthetic 69 response"),
                    "encrypted selected history");
                out.putString("upgrade","PASS · project, encrypted history and selected thread v"+version);
            }finally{vendor.configure(null);}
            return;
        }
        if(mode.equals("driver-tls")){
            check(BuildConfig.CODEX_ISOLATED,"Codex preview only");
            CodexTlsChecks.run(test);
            out.putString("tls","PASS · Android local trust, untrusted CA, hostname mismatch");
            return;
        }
        engine=mode.endsWith("-codex")?AgentDriver.Engine.CODEX:mode.endsWith("-adk")?AgentDriver.Engine.ADK:AgentDriver.Engine.KOOG;
        a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        test.awaitUi(a::foreground,"foreground");
        ui=a.deviceUi();
        if(mode.startsWith("driver-system-stop-")){
            AgentBackgroundChecks.systemStop(test,a,mode.endsWith("-arm"));
            out.putString(mode,"PASS · Android user-requested stop and manual Agent recovery");
            return;
        }
        var original=main(()->a.current().copy());
        check(main(()->a.approvalMode()==Approval.MANUAL&&!a.operator.active()
            &&((Examples)field(a,"examples")).originalCopy(original)),"requires unmodified default example");
        try{
            if(mode.equals("driver-background-seed")||mode.equals("driver-background-read")){
                AgentBackgroundChecks.recovery(test,a,mode.endsWith("-seed"));
                out.putString(mode,"PASS · isolated Agent checkpoint "+(mode.endsWith("-seed")?"saved":"restored without replay"));
                return;
            }
            if(mode.startsWith("driver-background-")){
                var vendor=ApiVendor.valueOf(mode.substring("driver-background-".length()).toUpperCase(java.util.Locale.ROOT));
                AgentBackgroundChecks.run(test,a,vendor);
                out.putString(mode,"PASS · API Agent background tools, compile, gated Run, cancellation and Chat");
                return;
            }
            if(mode.startsWith("driver-account-")){
                AccountChecks.run(test,a,mode);
                out.putString(mode,mode.equals("driver-account-models")?
                    "PASS · five custom API IDs, refresh, key isolation, no plan override or inference":
                    "PASS · isolated synthetic account controls and local history");
                return;
            }
            if(mode.startsWith("driver-upgrade-")){
                boolean legacy=!mode.endsWith("-mode");
                int version=ctx.getPackageManager().getPackageInfo(ctx.getPackageName(),0).versionCode;
                check(BuildConfig.CODEX_ISOLATED&&(legacy?version==69:(version==70||version==72)),"wrong preview");
                test.runOnMainSync(a::ai);
                test.waitForIdleSync();
                var panel=(CodexPanel)field(field(a,"assistant"),"codex");
                var prefs=ctx.getSharedPreferences("agent_driver",0);
                if(mode.endsWith("-pick")){
                    select(panel,"modePicker","Agent · ADK");
                    // Instrumentation.finish kills this test process. Wait for the
                    // real asynchronous picker write before that abrupt exit.
                    check(prefs.edit().commit(),"flush pending picker write");
                }
                boolean disk="ADK".equals(prefs.getString("engine",""));
                boolean selected=panel.engine()==AgentDriver.Engine.ADK;
                boolean title=main(()->((android.widget.TextView)field(panel,"modePicker"))
                    .getText().toString().startsWith("Agent · ADK"));
                test.checkpoint("v"+version+" ADK preference="+disk+" engine="+selected+" caption="+title);
                check(disk&&selected&&title,"ADK preference or mode caption");
                out.putString("preference","PASS · "+mode+" · ADK");
                return;
            }
            if(mode.equals("driver-auto-codex")){
                int failed=0;
                for(String slug:List.of("gpt-5.4-mini","gpt-5.3-codex","gpt-5.5","gpt-5.6-terra","gpt-6.2-sol","gpt-6.3-astra")){
                    var turn=new ChatGptResponses.Turn();
                    turn.listing=turn.agent=true;
                    var candidates=new JSONArray().put(obj("slug",slug,"visibility","list","supports_tools",true,
                        "input_modalities",new JSONArray().put("text").put("image"),"default_reasoning_level","high"));
                    ChatGptResponses.select(turn,obj("models",candidates));
                    var refs=List.of(color(Color.RED),color(Color.BLUE));
                    var trial=new Fixture((n,r,images)->{
                        check(images.equals(AiImage.urls(refs)),"wrong plan images");
                        return switch(n){
                            case 0 -> read();
                            case 1 -> {check(CODE.equals(r.getString("text")),"read back");yield null;}
                            default -> throw new AssertionError();
                        };
                    });
                    trial.catalog=turn.spec;
                    var task=begin(project(tag+"Auto"+slug.hashCode(),CODE),"核对两张参考图并读取代码。",true,trial,refs);
                    test.awaitUi(()->!a.operator.active(),"auto completion");
                    var driver=(CodexDriver)field(task,"driver");
                    test.checkpoint("AUTO "+slug+" posts="+trial.posts+" tools="+task.totals().tools()+" "+
                        field(driver,"diagnostic"));
                    if(trial.posts!=2||!trial.answered||trial.failure!=null||!task.closed||task.totals().tools()!=1||
                        !field(driver,"diagnostic").equals(""))failed++;
                }
                check(failed==0,"automatic selection");
                out.putString("auto","PASS · synthetic plan catalog, six automatic models, two ordered PNGs, real JNI");
                return;
            }
            if(mode.startsWith("driver-compact")){
                var trial=new Fixture((n,r,images)->switch(n){
                    case 0 -> read();
                    case 1 -> {check(CODE.equals(r.getString("text")),"before compaction");yield null;}
                    case 2 -> null;
                    default -> throw new AssertionError("unexpected extra model request");
                });
                trial.compact=true;
                if(mode.contains("-plan-")){
                    var turn=new ChatGptResponses.Turn();
                    turn.listing=turn.agent=true;
                    ChatGptResponses.select(turn,obj("models",new JSONArray().put(obj("slug","gpt-6.3-astra",
                        "visibility","list","supports_tools",true,"default_reasoning_level","high"))));
                    trial.catalog=turn.spec;
                }
                var task=begin(project(tag+"Compact",CODE),"检查代码。",true,trial,List.of());
                test.awaitUi(()->!a.operator.active(),"compact");
                var driver=(CodexDriver)field(task,"driver");
                test.checkpoint("compact posts="+trial.posts+" "+field(driver,"diagnostic"));
                if(trial.failure!=null)throw new AssertionError(trial.failure);
                check(trial.posts==3&&task.closed&&trial.answered&&task.totals().tools()==1&&
                    field(driver,"diagnostic").equals("")&&main(()->CODE.equals(a.current().source())),"compact");
                out.putString("compact","PASS · forced synthetic usage, upstream summary, tool-free request, menu restored");
                return;
            }
            if(mode.startsWith("driver-ui-")){
                if(mode.equals("driver-ui-claude"))CodexUiChecks.api(test,a,ApiVendor.CLAUDE);
                else if(mode.equals("driver-ui-gemini"))CodexUiChecks.api(test,a,ApiVendor.GEMINI);
                else if(mode.equals("driver-ui-glm"))CodexUiChecks.api(test,a,ApiVendor.GLM);
                else if(mode.startsWith("driver-ui-plan"))CodexPlanUiChecks.run(test,a,mode.endsWith("-picker"),mode.endsWith("-background"));
                else CodexUiChecks.run(test,a,!mode.endsWith("openai"),mode.endsWith("flash"));
                out.putString(mode,"PASS");
                return;
            }
            if(mode.equals("driver-picker")){picker(out);return;}
            if(mode.equals("driver-relay")){
                // This direct provider fixture is signed out. It has no OAuth history owner.
                var history=new AiHistory(ctx);
                boolean previous=history.enabled();
                try{history.enabled(false);relay(out);}
                finally{history.enabled(previous);}
                return;
            }
            if(mode.startsWith("driver-runtime-"))runtime(out);
            else if(mode.startsWith("driver-render-")){
                outputBoundary(out);
                render(out);
            }
            else{
                console(out);
                crossProject(out);
                permissions(out);
                for(String cause:List.of("Stop","Revoke","Reload"))stale(cause);
                if(engine==AgentDriver.Engine.CODEX){
                    stale("FollowUp");
                    imageBoundary(out);
                    brokenStream(out);
                }
                out.putString("late","PASS · stop, revoked provider and project switch blocked stale edit");
            }
            out.putString(mode,"PASS · "+engine.name()+" · synthetic Responses, real StudioOperator");
        }finally{
            main(()->{
                a.operator.interrupt("测试已结束");
                a.loadDraft(original);
                a.persist();
                a.finish();
                return null;
            });
        }
    }
}
