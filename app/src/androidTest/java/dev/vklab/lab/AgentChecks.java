package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioAiChecks.*;

/** No network, model account or generated program. Every prompt starts from the real composer. */
final class AgentChecks {
    private static final String SOURCE="int main(){return 0;}";
    private static final String CHANGED="int main(){return 17;}";
    private final StudioAiChecks test;
    private final ApiChecks ui;
    private final List<ApiChecks.Mock> posts=new CopyOnWriteArrayList<>();
    private final String marker="  "+UUID.randomUUID()+"\n ";
    private final String project="AgentTrial"+Long.toHexString(SystemClock.elapsedRealtimeNanos());
    private final String prompt="查阅 OpenXR 创建实例和输入头，读取 main.cpp，把退出码改成 17 并核对差异，只改草稿。";
    private volatile List<String> turns;
    private volatile boolean hold;
    private volatile String model;
    private volatile int extra;
    private StudioActivity activity;
    private Context ctx;
    private String effort;
    private StudioOperator.ProviderTask modelTask;
    private long start;
    private volatile long firstPost,lastPost;
    AgentChecks(StudioAiChecks test){this.test=test;ui=new ApiChecks(test);}

    private static final ToolMenu MENU=new ToolMenu(StudioActionSchema.builtIn());
    private static JSONObject command(String action,Object... fields){
        JSONObject args=obj(fields);
        try{
            String route=MENU.route(action);
            if(route!=null&&!route.equals(action))return args.put("action",route).put("op",action);
            return args.put("action",action);
        }catch(JSONException e){throw new AssertionError();}
    }
    private static String batch(JSONObject... actions){
        return new JSONArray(List.of(actions)).toString();
    }
    private static JSONObject read(){return command("read","path",Project.ENTRY);}
    private static JSONObject edit(){return command("edit","path",Project.ENTRY,"old","return 0;","text","return 17;");}
    private static JSONObject done(){return command("done","message","已核对离线任务。");}
    private static JSONObject fps(){return command("fps","value",30);}
    private boolean captured;
    private boolean adkSelected()throws Exception{
        var picker=(View)field(ui.panel,"modePicker");
        return ui.panel.engine()==AgentDriver.Engine.ADK&&
            ("Agent · ADK · "+activity.getString(R.string.engine_default)).contentEquals(picker.getContentDescription());
    }
    private void installFixture()throws Exception{
        var turn=Class.forName("dev.vklab.lab.agent.FixtureApi").getMethod("turn",
            String.class,int.class,String.class,String.class);
        URL.setURLStreamHandlerFactory(protocol->!"https".equals(protocol)?null:new URLStreamHandler(){
            @Override protected URLConnection openConnection(URL url)throws IOException{
                int index=posts.size();
                lastPost=SystemClock.elapsedRealtime();
                if(index==0)firstPost=lastPost;
                if(ApiVendor.selected==null||!url.getHost().equals(ApiVendor.selected.host)||
                        turns==null||index>=turns.size()){extra++;throw new IOException();}
                try{
                    String stream=(String)turn.invoke(null,model,index+1,turns.get(index),marker);
                    var mock=new ApiChecks.Mock(url,stream,hold&&index==0);
                    posts.add(mock);
                    return mock;
                }catch(ReflectiveOperationException invalid){throw new IOException();}
            }
        });
    }
    private void choose(boolean gpt)throws Exception{
        model=gpt?"gpt-5.4-mini":"deepseek-v4-pro";
        effort=gpt?"medium":"high";
        posts.clear();
        ui.switchTo(gpt?"OpenAI":"DeepSeek");
        if(!adkSelected()){ui.click("modePicker");test.press("Agent · ADK");}
        check(adkSelected(),"ADK mode missing");
        ui.enterKey();
        ui.click("modelPicker");
        if(gpt){
            var list=((AlertDialog)field(ui.panel,"popup")).getListView();
            test.runOnMainSync(()->{
                check(model.equals(list.getItemAtPosition(1)),"GPT model");
                list.performItemClick(list.getChildAt(1),1,list.getItemIdAtPosition(1));
            });
        }else test.press(model);
        test.press(gpt?"中  (medium)":"高  (high)");
        check(adkSelected(),"first setup changed selected mode");
        check(ApiVendor.selected.ready()&&extra==0&&posts.isEmpty()&&!activity.operator.active(),"implicit request");
        ((AiHistory)field(ui.panel,"history")).enabled(false);
    }
    private void load(){
        test.runOnMainSync(()->{
            activity.loadDraft(new Project(project,"cpp",Map.of(Project.ENTRY,SOURCE,"extra.cpp","// retained")));
            activity.setRate(60);
            activity.ai();
        });
        test.waitForIdleSync();
    }
    private void submit(String text)throws Exception{
        var input=(EditText)field(ui.panel,"input");
        test.runOnMainSync(()->input.setText(text));
        ui.click("send");
    }
    private void start(boolean wait,String task,String... sequence)throws Exception{
        test.checkpoint("Agent"+" synthetic "+model+" "+effort+" starts");
        posts.clear();
        turns=List.of(sequence);
        hold=wait;
        extra=0;
        ui.click("modePicker");
        if(!captured){
            test.uiScreen("adk-mode");
            captured=true;
        }
        test.press("Agent · ADK");
        check(adkSelected()&&activity.approvalMode()==Approval.MANUAL,"mode selection or approval changed");
        var input=(EditText)field(ui.panel,"input");
        var send=(View)field(ui.panel,"send");
        test.runOnMainSync(()->{input.setText(task);check(!send.hasOnLongClickListeners(),"obsolete project scope option");});
        start=SystemClock.elapsedRealtime();
        ui.click("send");
        test.awaitUi(()->!posts.isEmpty()||!activity.operator.active(),"composer submitted");
        check(!posts.isEmpty(),"no request");
        if(wait){
            check(posts.get(0).entered.await(5,TimeUnit.SECONDS),"gate not reached");
            modelTask=(StudioOperator.ProviderTask)field(field(activity.operator,"current"),"modelTask");
        }
    }
    private JSONObject request(int index)throws Exception{
        var payload=new JSONObject(posts.get(index).sent.toString("UTF-8"));
        check(model.equals(payload.getString("model"))&&effort.equals(payload.getString("reasoning_effort")),"selection");
        var tools=payload.getJSONArray("tools");
        check(tools.length()==MENU.definitions.size()+(tools.toString().contains("browser_open")?1:0),"unexpected tool contract");
        if(model.startsWith("deepseek")){
            JSONArray messages=payload.getJSONArray("messages");
            for(int i=0;i<messages.length();i++){
                var row=messages.getJSONObject(i);
                if(row.has("tool_calls"))check(marker.equals(row.optString("reasoning_content")),"continuity");
            }
        }
        return payload;
    }
    private void release(){posts.get(0).gate.countDown();}
    private long finish()throws Exception{
        test.awaitUi(()->!activity.operator.active(),"Agent finish");
        // Do not attribute inspection of each recorded request to the app.
        long idle=SystemClock.elapsedRealtime()-start;
        check(posts.size()==turns.size()&&extra==0,"missing turn or replay");
        for(int i=0;i<posts.size();i++)request(i);
        return idle;
    }
    private void draft(String expected){
        test.runOnMainSync(()->check(expected.equals(activity.current().files.get(Project.ENTRY)),"unexpected draft"));
    }
    private void report(String message){
        var bundle=new Bundle();
        bundle.putString("synthetic",message);
        test.sendStatus(10,bundle);
    }
    private void verifyDraft()throws Exception{
        load();
        var search=command("sdk_search","path","openxr/","text","xrCreateInstance(");
        var header=command("sdk_read","path","studio_input.hpp","limit",120);
        var plan=new ArrayList<String>();
        plan.add(batch(search,header));
        for(var step:List.of(read(),edit(),command("diff","path",Project.ENTRY),read(),done()))plan.add(batch(step));
        start(true,prompt,plan.toArray(String[]::new));
        release();
        long idle=finish();
        long elapsed=SystemClock.elapsedRealtime()-start;
        check(start<=firstPost&&firstPost<=lastPost&&lastPost-start<=idle,"unmatched provider clock");
        long payloadBytes=posts.stream().mapToLong(post->post.sent.size()).sum();
        draft(CHANGED);
        check(SOURCE.equals(Project.load(ctx,Project.key(project)).source()),"draft overwrote task start");
        var totals=modelTask.totals();
        int n=plan.size();
        check(totals.tools()==6&&totals.posts()==n&&totals.reports()==n,"accounting");
        test.runOnMainSync(()->{
            var feed=(ChatFeed)getField(ui.panel,"feed");
            var receipt=text(feed.view);
            check(receipt.contains("Agent · ADK · "+ApiVendor.selected.title+" · "+model+" · "+effort)&&
                receipt.contains("总用时")&&receipt.contains(modelTask.stats()),"incomplete comparison receipt");
            check(receipt.contains("读取 · main.cpp · "+SOURCE.length()+" 字符")&&
                receipt.contains("替换 · main.cpp · 9 → 10 字符")&&
                receipt.contains("搜索 SDK 声明 · openxr/")&&receipt.contains("读取 SDK 头文件 · studio_input.hpp"),
                "missing operation, object or result");
            check(!receipt.contains(marker.strip())&&!receipt.contains("return 17;")&&!receipt.contains("xrCreateInstance("),
                "private field, source or query in tool cards");
        });
        test.uiScreen(model.startsWith("gpt-")?"adk-gpt-receipt":"adk-deepseek-receipt");
        check(totals.input()==100L*n+n*(n+1)/2&&totals.output()==10L*n,"synthetic usage mismatch");
        String seen=request(n-1).getJSONArray("messages").toString();
        check(seen.contains("return 17;")&&!seen.contains("任务已失效"),"no readback in model context");
        check(!seen.contains("替换 · main.cpp")&&!seen.contains("读取 SDK 头文件 · studio_input.hpp"),
            "local tool summary returned to provider");
        {
            String first=request(1).getJSONArray("messages").toString();
            check(first.contains("xrCreateInstance")&&first.contains("studio_input.hpp")&&
                !first.contains("上一条指令尚未完成"),"SDK response correlation");
        }
        test.runOnMainSync(()->{
            var diff=activity.operator.preview().diff(Project.ENTRY,0).optString("diff");
            check(diff.contains("return 0;")&&diff.contains("return 17;"),"draft diff");
            check(activity.operator.canUndo(),"no rollback");
            activity.operator.undo();
        });
        draft(SOURCE);
        report(obj("harness","ADK","model",model,"effort",effort,
            "task","openxr-draft-v1","provider","synthetic","timing","device-elapsed-realtime",
            "project",project,"outcome","draft+diff+readback+undo","passed",1,"attempts",1,
            "studioTools",totals.tools(),"posts",n,"timingOrigin","send","elapsedMsFromGrantTap",elapsed,
            "firstPostMsFromGrantTap",firstPost-start,"lastPostMsFromGrantTap",lastPost-start,
            "idleMsFromGrantTap",idle,"validationMs",elapsed-idle,"requestBytes",payloadBytes,
            "fixtureInputTokens",totals.input(),"fixtureOutputTokens",totals.output()).toString());
    }
    private String previousResult(int requestIndex)throws Exception{
        JSONArray messages=request(requestIndex).getJSONArray("messages");
        var result=messages.getJSONObject(messages.length()-1);
        check("tool".equals(result.getString("role"))&&result.has("tool_call_id"),"missing tool response");
        return result.getString("content");
    }
    private void permissions()throws Exception{
        load();
        start(true,"查看当前 VicoFun 可用控件和前台状态，不改工程。",
            batch(command("ui_list")),batch(command("ui_click","target","approval")),
            batch(command("state","approval","auto")),batch(command("projects","text","#OpenXR")),
            batch(command("state")),batch(done()));
        release();
        finish();
        String controls=previousResult(1);
        check(controls.contains("controls")&&controls.contains("ui_click"),"no actual UI discovery");
        for(String label:List.of("权限 · ","手动审批","自动审批","登录 ChatGPT","API Key","允许执行","允许读取并操作"))
            check(!controls.contains(label),"private control in Agent discovery");
        for(int index=2;index<=3;index++)
            check(previousResult(index).contains("isError"),"authority request was accepted");
        check(new JSONObject(previousResult(4)).has("projects"),"global project lookup failed");
        check(new JSONObject(previousResult(5)).getBoolean("library")&&activity.approvalMode()==Approval.MANUAL&&
            !activity.deviceActive()&&ApiVendor.selected==ApiVendor.DEEPSEEK&&ApiVendor.selected.ready()&&
            !ChatGptAuth.authorizing(),"changed authority or broke the original task");
        draft(SOURCE);
        report("PASS · no approval or account controls, invalid target and authority fields denied, global project lookup");
    }
    private void automaticSend()throws Exception{
        load();
        ui.click("approval");test.press("自动审批");test.press("完成");
        posts.clear();hold=false;extra=0;
        check(activity.approvalMode()==Approval.AUTO&&!activity.operator.active(),"implicit task");
        turns=List.of(batch(command("remove","path","extra.cpp")),batch(command("save")),batch(done()));
        submit("删除草稿 extra.cpp 并保存当前工程");
        finish();
        test.runOnMainSync(()->check(!activity.current().files.containsKey("extra.cpp"),"automatic approval failed"));
        check(!Project.load(ctx,Project.key(project)).files.containsKey("extra.cpp"),"explicit save did not update disk");

        posts.clear();
        turns=List.of(batch(command("projects","text","#OpenXR")),batch(done()));
        submit("查看可用存档范围");
        finish();
        check(previousResult(1).contains("projects")&&!previousResult(1).contains("isError"),"normal send missing library");

        posts.clear();
        load();
        turns=List.of(batch(done()));
        submit("确认已重新加载");finish();
        posts.clear();submit("继续当前工程");finish();
        ui.click("approval");test.press("手动审批");test.press("完成");
        posts.clear();submit("仅检查状态");finish();
        check(activity.approvalMode()==Approval.MANUAL,"normal send changed manual approval");
        report("PASS · direct send in both modes, explicit save, global project access and reload");
    }
    private void foreground()throws Exception{
        load();
        start(true,"把帧率设为 30",batch(fps()),batch(done()));
        test.runOnMainSync(()->activity.startActivity(new Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));
        test.awaitUi(()->!activity.foreground(),"background");
        release();
        Thread.sleep(750);
        check(activity.ratePreference()==60&&posts.size()==1,"ran in background");
        try(var in=new ParcelFileDescriptor.AutoCloseInputStream(test.getUiAutomation().executeShellCommand(
            "am start -W -n "+ctx.getPackageName()+"/dev.vklab.lab.StudioActivity"))){in.readAllBytes();}
        test.awaitUi(activity::foreground,"return");
        finish();
        check(activity.ratePreference()==30&&modelTask.totals().tools()==1,"resume replay");
        test.runOnMainSync(()->activity.setRate(60));
        start(true,"停止测试",batch(fps()));
        ui.click("send"); // With an empty composer this is Stop.
        release();
        test.awaitUi(()->!activity.operator.active(),"Stop");
        Thread.sleep(350);
        check(posts.size()==1&&extra==0&&activity.ratePreference()==60,"late action after Stop");
        start(true,"重新载入测试",batch(fps()),batch(command("state")),batch(done()));
        load(); // Same project name and identical contents, different task ownership.
        release();
        finish();
        check(activity.ratePreference()==60&&previousResult(2).contains(project),"late action after reload");
        report("PASS · Home / return once, Stop, identical workspace reload");
    }
    private boolean confirming(){
        try{return activity.operator.active()&&field(field(activity.operator,"current"),"confirmation")!=null;}
        catch(Exception e){throw new AssertionError();}
    }
    private void answerAndDraft()throws Exception{
        load();
        var history=(AiHistory)field(ui.panel,"history");
        history.enabled(true);
        start(true,"退出码改成 17，先提问，再修改草稿并读回。不要更改帧率。",
            batch(read()),batch(command("ask_user","message","修改草稿吗？","option1","修改"),fps()),
            batch(edit()),batch(command("save")),batch(read()),batch(done()));
        release();
        test.awaitUi(()->activity.operator.waiting()||!activity.operator.active(),"question");
        check(activity.operator.waiting()&&posts.size()==2,"did not wait");
        test.uiScreen("adk-question");
        var current=field(activity.operator,"current");
        submit("修改");
        check(!activity.operator.active()||field(activity.operator,"current")==current,"task changed");
        finish();
        String answer=request(2).getJSONArray("messages").toString();
        check(answer.contains("answer")&&answer.contains("修改")&&answer.contains("isError"),
            "missing answer or same-batch barrier");
        check(activity.ratePreference()==60,"continued stale batch");
        check(previousResult(4).contains("isError"),"unsolicited save accepted");
        check(request(5).toString().contains("return 17;"),"model never read back");
        draft(CHANGED);
        var saved=Project.load(ctx,Project.key(project));
        check(saved!=null&&SOURCE.equals(saved.source()),"unsolicited save changed the checkpoint");
        var rows=AiRequestService.DISK.submit(()->history.turns(history.list().get(0).id())).get();
        var row=rows.getJSONObject(rows.length()-1);
        check(!rows.toString().contains(marker.strip())&&row.has("changes")&&
            row.getString("usage").contains("Agent · ADK · DeepSeek · "+model+" · "+effort)&&
            row.getJSONArray("dialogue").length()>=3,"private field or missing history");
        check(!AiHistory.context(rows,0,"",3000).toString().contains(row.getString("usage").split("\\n")[0]),
            "receipt became model input");
        test.runOnMainSync(()->{
            var feed=(ChatFeed)getField(ui.panel,"feed");
            check(!text(feed.view).contains(marker.strip()),"private field in chat");
            check(((Map<?,?>)getField(feed,"tools")).isEmpty(),"stale tool indicator");
        });
        history.enabled(false);
        start(false,"删除文件前等我确认",batch(command("remove","path","extra.cpp")));
        test.awaitUi(()->confirming()||!activity.operator.active(),"confirmation");
        check(confirming(),"missing approval");
        test.press("取消操作");
        test.awaitUi(()->!activity.operator.active(),"decline");
        test.runOnMainSync(()->check(activity.current().files.containsKey("extra.cpp"),"deleted on decline"));
        check(posts.size()==1&&extra==0,"request after rejection");
        report("PASS · answer in same task, history and tool UI, draft, blocked unsolicited save, decline");
    }
    private static Object getField(Object owner,String name){
        try{return field(owner,name);}catch(Exception error){throw new AssertionError();}
    }
    private static String text(View view){
        if(view instanceof TextView line)return line.getText().toString();
        StringBuilder out=new StringBuilder();
        if(view instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++)out.append(text(group.getChildAt(i)));
        return out.toString();
    }
    private void compile()throws Exception{
        load();
        start(false,"改成返回 17，批准后实际编译并读取退出码。",
            batch(read()),batch(edit()),batch(command("run","capture",0)),batch(done()));
        test.awaitUi(()->confirming()||!activity.operator.active(),"build confirmation");
        check(confirming()&&posts.size()==3,"run without approval");
        test.press("确认操作");
        finish();
        var result=activity.report();
        check(result.has("compileMs")&&result.optInt("exitCode",-1)==17&&
            request(3).toString().contains("exitCode"),"missing actual build or run result");
        var saved=Project.load(ctx,Project.key(project));
        check(saved!=null&&SOURCE.equals(saved.source()),"run overwrote task start");
        test.runOnMainSync(()->check(text(((ChatFeed)getField(ui.panel,"feed")).view).contains("编译试跑 · 退出码 17"),
            "missing exit status in tool card"));
        test.uiScreen("adk-run");
        report("PASS · approved local C++ build and run, exit 17, compileMs="+result.getLong("compileMs"));
    }
    void run(String mode)throws Exception{
        ctx=ui.signedOut();
        installFixture();
        ui.launch(ctx);
        activity=ui.activity;
        int rate=activity.ratePreference();
        var original=activity.current().copy();
        try{
            check(activity.approvalMode()==Approval.MANUAL&&!ctx.getFileStreamPath(Project.key(project)).exists(),
                "fresh signed-out fixture required");
            test.runOnMainSync(activity::ai);
            if(mode.equals("agent-draft")){
                ui.switchTo("ChatGPT");
                ui.click("modePicker");
                test.waitForUiFrame();
                var root=test.getUiAutomation().getRootInActiveWindow();
                check(root!=null&&!root.findAccessibilityNodeInfosByText(activity.getString(R.string.ui_chat_mode)).isEmpty()&&
                    !root.findAccessibilityNodeInfosByText(activity.getString(R.string.engine_default)).isEmpty(),
                    "missing Chat or default driver");
                for(var engine:AgentDriver.Engine.editorAccounts())
                    check(!root.findAccessibilityNodeInfosByText("Agent · "+engine.title).isEmpty(),"missing "+engine.title);
                test.press("Agent · ADK");
            }
            choose(false);
            switch(mode){
                case "agent-draft" -> {
                    verifyDraft();
                    // Undo loads the previous draft and returns the user to the editor.
                    test.press("AI");
                    test.awaitUi(()->getField(ui.panel,"builtinTab") instanceof View v&&v.isShown(),"return to providers");
                    choose(true);
                    verifyDraft();
                }
                case "agent-flow" -> {foreground();answerAndDraft();}
                case "agent-run" -> compile();
                case "agent-permissions" -> {permissions();automaticSend();}
                default -> throw new AssertionError();
            }
        }finally{
            test.runOnMainSync(()->{
                activity.operator.interrupt("测试已结束");
                activity.loadDraft(original);
                activity.setRate(rate);
                activity.persist();
                activity.finish();
            });
            for(var vendor:ApiVendor.values())vendor.configure(null);
            ApiVendor.selected=null;
            posts.clear();
        }
    }
}
