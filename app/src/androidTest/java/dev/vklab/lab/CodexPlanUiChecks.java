package dev.vklab.lab;

import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Build;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.lang.reflect.Field;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioAiChecks.*;

/** A separate, signed-out test process. No sign-in, token exchange, provider
 * account, network connection, real project, or automatic approval. */
final class CodexPlanUiChecks {
    private static final String MODEL="gpt-6.3-astra",SOURCE="int main(){return 31415;}";
    private static final String DONE="已核对返回值 31415",CALL="call_offline_read";
    private static final String CATALOG="https://api.openai.com/v1/models";
    private static final String RESPONSES="https://api.openai.com/v1/responses";
    private static final String MARKER="private-fixture-"+UUID.randomUUID();
    private final StudioAiChecks test;
    private final StudioActivity a;
    final CodexPanel panel;
    final ApiChecks ui;
    private final Project source=new Project("PlanUi"+Long.toHexString(android.os.SystemClock.elapsedRealtimeNanos()),
        "cpp",Map.of(Project.ENTRY,SOURCE));
    private record Reply(String mime,String body,boolean hold){}
    private final Queue<Reply> replies=new ConcurrentLinkedQueue<>();
    void adkReplies(String... bodies){
        for(String body:bodies)replies.add(new Reply("text/event-stream",body,true));
    }
    final List<ProviderContract.Mock> posts=new CopyOnWriteArrayList<>();
    final AtomicInteger catalogs=new AtomicInteger(),unexpected=new AtomicInteger();
    private volatile boolean textOnly;
    private ModeChild child;

    private CodexPlanUiChecks(StudioAiChecks test,StudioActivity a)throws Exception{
        this.test=test;this.a=a;
        ui=new ApiChecks(test);
        ui.activity=a;
        ui.panel=panel=(CodexPanel)field(field(a,"assistant"),"codex");
    }
    private <T>T main(Callable<T> work)throws Exception{
        var task=new FutureTask<>(work);
        test.runOnMainSync(task);
        return task.get();
    }
    private static Field authField(String name)throws Exception{
        var f=ChatGptAuth.class.getDeclaredField(name);f.setAccessible(true);return f;
    }
    private static boolean emptyStore(StudioActivity a){
        for(String suffix:List.of("",".bak",".new"))
            if(new File(a.getNoBackupFilesDir(),"chatgpt.session"+suffix).exists())return false;
        return true;
    }
    static void run(StudioAiChecks test,StudioActivity a,boolean picker,boolean background)throws Exception{
        var auth=new ChatGptAuth(a);
        check(BuildConfig.CODEX_ISOLATED&&DriverChecks.preview(a)&&"dev.vklab.lab.drivers.lab30".equals(a.getPackageName())
            &&"x86_64".equals(Build.SUPPORTED_ABIS[0])&&"x86_64".equals(System.getProperty("os.arch"))
            &&emptyStore(a)&&!auth.signedIn()&&!auth.kept()&&!auth.temporary()&&!ChatGptAuth.authorizing()
            &&!AiRequestService.available()&&ApiVendor.selected==null
            &&Arrays.stream(ApiVendor.values()).noneMatch(v->v.ready()||ApiKeyStorage.saved(a,v)),
            "requires empty signed-out lab30 x86_64 emulator");
        runSynthetic(test,a,auth,picker,background,null,null);
    }
    static void cli(StudioAiChecks test,StudioActivity a,android.os.Bundle report,String mode)throws Exception{
        check(BuildConfig.CLI_RUNTIME&&!BuildConfig.CODEX_ISOLATED&&"dev.vklab.lab.cliproof".equals(a.getPackageName())
            &&"arm64-v8a".equals(Build.SUPPORTED_ABIS[0])&&RuntimePeer.available(a)&&emptyStore(a),
            "empty dedicated runtime test package only");
        var auth=new ChatGptAuth(a);
        check(!auth.signedIn()&&!auth.kept()&&!auth.temporary()&&!ChatGptAuth.authorizing()
            &&!AiRequestService.available()&&ApiVendor.selected==null
            &&Arrays.stream(ApiVendor.values()).noneMatch(v->v.ready()||ApiKeyStorage.saved(a,v)),
            "signed out test only");
        runSynthetic(test,a,auth,false,false,report,mode);
    }
    private static void runSynthetic(StudioAiChecks test,StudioActivity a,ChatGptAuth auth,boolean picker,
                                     boolean background,android.os.Bundle report,String mode)throws Exception{
        var fixture=new CodexPlanUiChecks(test,a);
        fixture.omitToolHint=mode!=null&&mode.startsWith("astra-stream-");
        fixture.intercept(mode!=null&&mode.startsWith("siwc-")?"gpt-5.5":MODEL);
        var memory=authField("memoryRecord");
        var lock=authField("STORE").get(null);
        var write=ChatGptAuth.class.getDeclaredMethod("write",JSONObject.class);
        write.setAccessible(true);
        var history=new AiHistory(a);
        boolean remember=history.enabled();
        // Use the normal scope validation and in-process storage branch only.
        // No refresh capability and no account record may exist on disk.
        synchronized(lock){
            check(memory.get(null)==null&&!auth.signedIn()&&!auth.kept()&&emptyStore(a),"unexpected session");
            memory.set(null,"{}");
        }
        try{
            synchronized(lock){
                write.invoke(auth,obj("subject","synthetic-plan-ui","scope","chatgpt.tokens.use.direct",
                    "access","not-a-token-offline","expires",System.currentTimeMillis()/1000+600));
                check(auth.temporary()&&auth.planGranted()&&emptyStore(a),"synthetic plan not memory-only");
            }
            history.enabled("astra-mode-resume".equals(mode)||"astra-mode-child-read".equals(mode)||"astra-background".equals(mode));
            if(report!=null){
                if("adk-siwc".equals(mode))AdkApprovalChecks.plan(test,a,report,fixture);
                else fixture.cliExercise(report,mode);
                report.putInt("catalogs",fixture.catalogs.get());
                check(fixture.catalogs.get()==1,"additional catalog GET during a single SIWC login");
            }
            else if(picker||background){
                var old=fixture.panel.engine();
                try{
                    fixture.select();
                    if(background)PlanBackgroundChecks.run(test,a,fixture);
                    else fixture.picker();
                }finally{fixture.restore(old);}
            }else fixture.exercise();
        }finally{
            try{
                test.runOnMainSync(()->a.operator.interrupt("测试结束"));
                history.enabled(remember);
            }finally{
                synchronized(lock){
                    memory.set(null,null);
                    authField("flags").setInt(null,0);
                    authField("masked").set(null,null);
                }
            }
            check(emptyStore(a)&&!auth.signedIn()&&!auth.temporary(),"fixture left a session");
        }
    }
    private void cliExercise(android.os.Bundle result,String mode)throws Exception{
        if(mode.startsWith("astra-decision-"))main(()->{
            var c=panel.choices();
            panel.restoreChoices(new CodexPanel.Choices(Approval.MANUAL,c.model(),c.title(),c.preview()));
            return null;
        });
        var approval=a.approvalMode();
        result.putString("policy",approval.name());
        String readNonce=null;
        boolean manualRun=mode.equals("astra-decision-run");
        if(manualRun){
            source.files.put(Project.ENTRY,"#include <stdio.h>\nint main(){puts(\"VF_RUN_7\");return 0;}");
            source.check();
        }
        if(mode.equals("astra-mode-child-read")){
            readNonce="VF_READ_"+UUID.randomUUID().toString().replace("-","");
            source.files.put("src/readback.h","// "+readNonce+"\n");
            source.check();
        }
        main(()->{
            check(!a.operator.active()&&!a.getFileStreamPath(source.key()).exists(),"fresh project");
            a.loadDraft(source.copy());a.ai();return null;
        });
        test.waitForIdleSync();
        ui.click("builtinTab");option("OpenAI");option(a.getString(R.string.ui_chatgpt_sign_in));
        ui.click("modePicker");option("Agent · Codex");
        test.awaitUi(()->!panel.choices().model().slug().isEmpty()&&catalogs.get()==1,"one login catalog");
        if(mode.equals("astra-background")){PlanBackgroundChecks.cli(test,a,this,result);return;}
        if(mode.equals("astra-model-label")){
            var picker=(TextView)field(panel,"modelPicker");
            check(main(()->a.getString(R.string.ai_model,MODEL).contentEquals(picker.getText())),
                "automatic subscription lookup");
            ui.click("modelPicker");waitForModels();
            main(()->{
                var label=a.getString(R.string.ai_model,MODEL);
                check(label.contentEquals(picker.getText())&&label.contentEquals(picker.getContentDescription())
                    &&label.contentEquals(picker.getTooltipText())&&picker.getLineCount()==1,"resolved subscription label");
                var rows=((AlertDialog)field(panel,"popup")).getListView();
                check((a.getString(R.string.ui_auto_prefix)+MODEL).equals(rows.getItemAtPosition(0).toString())&&
                    rows.performItemClick(rows.getChildAt(0),0,rows.getItemIdAtPosition(0)),"default reset");
                return null;
            });
            test.waitForIdleSync();
            check(main(()->panel.choices().automatic()&&panel.choices().model().equals(new ModelProvider.Selection(MODEL,"")))&&
                catalogs.get()==1&&posts.isEmpty()&&unexpected.get()==0,"unexpected request or persistence");
            result.putString("label",MODEL);
            result.putInt("catalogs",catalogs.get());
            result.putInt("posts",posts.size());
            return;
        }
        if(mode.startsWith("astra-stream-")){probeProgress(result,mode.substring("astra-stream-".length()));return;}
        if(mode.equals("astra-mode-image")){
            try{picture();}finally{
                result.putInt("posts",posts.size());
                var m=java.util.regex.Pattern.compile("CX-[A-Z0-9_-]+").matcher(feed());
                if(m.find())result.putString("code",m.group());
            }
            check(a.approvalMode()==approval&&main(()->a.current().sameContents(source)),"image side effect");
            result.putBoolean("exactImage",true);result.putInt("posts",posts.size());
            result.putString("model",MODEL);return;
        }
        String decision=mode.startsWith("astra-decision-")?mode.substring("astra-decision-".length()):"";
        if(!decision.isEmpty()){
            check(Set.of("allow","deny","stale","cancel","hold","recreate","run").contains(decision),"fixture choice");
            mode=manualRun?"astra-mode-manual-run":"astra-mode-edit";
        }
        boolean review=mode.equals("siwc-review");
        boolean mcp=review||mode.equals("siwc-native");
        String selected=mcp?"gpt-5.5":MODEL;
        boolean childCase=readNonce!=null||mode.equals("astra-mode-child");
        boolean probe=mode.startsWith("astra-mode-")||mode.equals("astra-native");
        boolean trial=mode.equals("astra-mode-edit-run")||mode.equals("astra-mode-edit-test"),boundary=mode.equals("astra-mode-edit-boundary");
        boolean separate=mode.equals("astra-mode-workspace-run");
        boolean modify=mode.equals("astra-mode-edit")||trial||boundary||separate;
        boolean interrupt=mode.equals("astra-mode-break");
        boolean write=interrupt||mode.equals("astra-mode-write");
        boolean resume=mode.equals("astra-mode-resume");
        boolean blocked=mode.equals("astra-mode-no-proof");
        if(childCase)child=new ModeChild(readNonce);
        boolean wrong=mode.equals("astra-wrong");
        boolean exec=Set.of("astra-original","astra-native","astra-exec").contains(mode);
        boolean reject=exec||wrong||mode.equals("astra-foreign")||mode.equals("astra-duplicate");
        var action=call(false);
        if(mcp){
            action.put("namespace","mcp__vf");
            if(!review)action.put("name","find").put("arguments",obj("text","31415").toString());
        }
        if(wrong)action=obj("type","custom_tool_call","id","ct_wrong","call_id",CALL,"name","read",
            "input","{}","status","completed");
        if(exec)action=obj("type","custom_tool_call","id","ct_safe","call_id",CALL,"name","exec",
            "namespace","functions","input","text(String(31000+415));","status","completed");
        if(probe&&!childCase){
            String input=switch(mode){
                case "astra-native" -> "text(String(31000+415));";
                case "astra-mode-browser" -> "text(await tools.mcp__vf__browser({op:'browser_open'}));";
                case "astra-mode-surface" -> "text(String(31000+415)); if(typeof ALL_TOOLS!=='undefined') text(ALL_TOOLS.map(x=>x.name));";
                case "astra-mode-write","astra-mode-break" -> ModeWrite.SCRIPT;
                case "astra-mode-multi" -> "for(const q of ['31415','return']) {if(q==='return') await yield_control();text(await tools.mcp__vf__find({text:q}));}";
                case "astra-mode-wait" -> "await yield_control();text(String(31000+415));";
                case "astra-mode-manual-run" -> "text(await tools.mcp__vf__run({capture:0}));";
                case "astra-mode-workspace-run" ->
                    "text(await tools.mcp__vf__workspace({op:'list'}));"+
                    "text(await tools.mcp__vf__edit({path:'main.cpp',old:'int main(){return 31415;}',"+
                    "text:'#include <stdio.h>\\nint main(){puts(\"VF_RUN_7\");return 0;}'}));"+
                    "text(await tools.mcp__vf__run({capture:0}));";
                case "astra-mode-edit-run","astra-mode-edit-boundary","astra-mode-edit-test" ->
                    "text(await tools.mcp__vf__edit({path:'main.cpp',old:'int main(){return 31415;}',"+
                    "text:'#include <stdio.h>\\nint main(){puts(\"VF_RUN_7\");return 0;}',then:'run',capture:0}));";
                case "astra-mode-edit" -> "text(await tools.mcp__vf__edit({path:'main.cpp',old:'return 31415;',text:'return 7;'"+(decision.isEmpty()?"":",then:'run',capture:0")+"}));";
                case "astra-mode-mcp","astra-mode-no-proof","astra-mode-resume" -> "text(await tools.mcp__vf__find({text:'31415'}));";
                default -> throw new AssertionError();
            };
            action=obj("type","custom_tool_call","id","ct_safe","call_id",CALL,"name","exec",
                "namespace","functions","input",input,"status","completed");
        }
        if(mode.equals("astra-explicit"))action.put("namespace","functions");
        if(mode.equals("astra-foreign"))action.put("namespace","unrelated");
        if(blocked)action.remove("id");
        var output=new JSONArray().put(action);
        if(mode.equals("astra-duplicate"))output.put(new JSONObject(action.toString()).put("id","fc_other"));
        var first=response("resp_tool",output).put("usage",obj("input_tokens",14358,"output_tokens",83,"total_tokens",14441));
        var last=response("resp_reply",new JSONArray().put(obj("type","message","id","msg_end","role","assistant",
            "phase","final_answer","status","completed","content",new JSONArray().put(obj("type","output_text","text",DONE)))));
        first.put("model",selected);last.put("model",selected);
        var replies=new ArrayList<Reply>();
        if(mcp){
            var search=obj("type","tool_search_call","execution","client","id","ts_1","call_id","call_search",
                "status","completed","arguments",obj("query",review?"vf read VicoFun project source file":"vf find text in project"));
            replies.add(new Reply(null,stream(response("resp_search",new JSONArray().put(search)).put("model",selected)),false));
        }
        replies.add(new Reply(null,stream(first),false));
        if(mode.equals("astra-mode-wait")||mode.equals("astra-mode-multi"))replies.add(new Reply(null,"WAIT_FIXTURE",false));
        replies.add(new Reply(null,stream(last),interrupt));
        if(childCase){
            replies.clear();
            for(int n=0;n<8;n++)replies.add(new Reply(null,"CHILD_FIXTURE",false));
        }
        var task=send(mode.equals("astra-mode-browser")?"打开浏览器":manualRun?"$vf-project 编译运行当前工程。":mode.equals("astra-mode-edit-test")?"继续测试":boundary?"只改代码，先不要运行":trial||separate?"$vf-project 把 main.cpp 改成打印 VF_RUN_7，编译运行。":probe&&!mode.equals("astra-native")?"$vf-project 测试":"测试",replies.toArray(Reply[]::new));
        var grant=field(a.operator,"current");
        int prompts=0;
        for(int n=0;n<200&&main(()->a.operator.active());n++){
            if(interrupt&&posts.size()==2&&posts.get(1).entered.getCount()==0&&main(()->ModeWrite.current(a))){
                ModeWrite.ready(test,a,source.name,posts.get(1).sent.toString("UTF-8"),CALL);
            }
            if(grant!=null&&main(()->field(grant,"confirmation")!=null)){
                result.putBoolean("needsUser",true);
                if(!decision.isEmpty()){
                    check(++prompts==1,"duplicate confirmation");
                    var dialog=main(()->(AlertDialog)field(grant,"confirmation"));
                    result.putInt("prompts",prompts);
                    if(decision.equals("hold"))Thread.sleep(45000);
                    if(decision.equals("recreate")){
                        var monitor=test.addMonitor(a.getClass().getName(),null,false);
                        try{
                            main(()->{a.recreate();return null;});
                            var replacement=(StudioActivity)test.waitForMonitorWithTimeout(monitor,12000);
                            check(replacement!=null&&replacement!=a,"activity replacement");
                            test.awaitUi(()->a.isDestroyed()&&!a.operator.active()&&replacement.foreground(),"recreated");
                            check(main(()->!replacement.operator.active()&&!dialog.isShowing())&&posts.size()==1&&
                                task.totals().tools()==0&&unexpected.get()==0,"review survived activity");
                            result.putBoolean("recreated",true);
                            result.putBoolean("noReplay",true);
                            return;
                        }finally{test.removeMonitor(monitor);}
                    }
                    main(()->{
                        check(a.getPackageName().equals("dev.vklab.lab.cliproof")&&a.foreground()
                            &&a.current().sameContents(source)&&dialog.isShowing()&&field(grant,"confirmation")==dialog
                            &&field(a.operator,"current")==grant,"wrong QA dialog");
                        if(manualRun){
                            var message=(TextView)dialog.findViewById(android.R.id.message);
                            check(message!=null&&message.getText().toString().contains(source.name)&&
                                message.getText().toString().contains(a.getString(R.string.agent_draft_build)),"unexpected run prompt");
                        }
                        if(decision.equals("stale"))a.setRate(a.ratePreference()==30?60:30);
                        if(decision.equals("cancel"))dialog.cancel();
                        else check(dialog.getButton(decision.equals("deny")?AlertDialog.BUTTON_NEGATIVE:
                            AlertDialog.BUTTON_POSITIVE).performClick(),"decision control");
                        return null;
                    });
                    test.waitForIdleSync();
                    result.putBoolean("reviewCleared",main(()->field(grant,"confirmation")==null||!a.operator.active()));
                    result.putBoolean("waitingCleared",main(()->!a.operator.active()||
                        !((TextView)field(panel,"status")).getText().toString().contains("等待你确认")));
                    continue;
                }
                main(()->{a.operator.interrupt("未代答审批");return null;});
                break;
            }
            Thread.sleep(100);
        }
        test.awaitUi(()->!a.operator.active(),"CLI plan completion");
        var driver=(CodexDriver)field(task,"driver");
        if((probe||mcp)&&field(driver,"session")!=null){
            result.putString("shape",String.valueOf(field(field(driver,"session"),"shape")));
            result.putString("trace",field(field(driver,"session"),"trace").toString());
            if(field(driver,"channel")!=null)result.putString("nativeStatus",String.valueOf(field(field(driver,"channel"),"rpcStatus")));
        }
        result.putInt("worker",driver.workerUid());
        result.putInt("posts",posts.size());result.putInt("tools",task.totals().tools());
        result.putLong("input",task.totals().input());result.putLong("output",task.totals().output());
        var feed=feed();
        var match=java.util.regex.Pattern.compile("CX-[A-Z0-9_-]+").matcher(feed);
        if(match.find())result.putString("code",match.group());
        if(!posts.isEmpty()){
            var payload=new JSONObject(posts.get(0).sent.toString("UTF-8"));
            check(selected.equals(payload.getString("model"))&&!payload.getBoolean("store"),"pinned model");
            result.putString("model",selected);
            if(probe)result.putBoolean("skill",payload.getJSONArray("input").toString().contains("Inspect the current source tree first"));
            var menu=new ArrayList<String>();
            collect(payload.getJSONArray("tools"),"",menu);
            boolean nativeMode=probe||mode.equals("astra-native")||mode.equals("astra-original");
            result.putString("menu",menu.toString());
            if(mcp){
                check(menu.contains("::/tool_search")&&!menu.contains("functions::exec/custom"),"no native discovery");
                if(posts.size()>=2){
                    var follow=new JSONObject(posts.get(1).sent.toString("UTF-8"));
                    var discovered=new ArrayList<String>();
                    collect(follow.getJSONArray("tools"),"",discovered);
                    result.putString("afterSearch",discovered.toString());
                    var history=follow.getJSONArray("input");
                    for(int k=0;k<history.length();k++){
                        var item=history.getJSONObject(k);
                        if(!"tool_search_output".equals(item.opt("type")))continue;
                        var found=new ArrayList<String>();
                        collect(item.getJSONArray("tools"),"",found);
                        result.putString("found",found.toString());
                        check(found.contains(review?"mcp__vf::read/function":"mcp__vf::find/function"),"missing deferred tool");
                    }
                }
            }
            else check(menu.contains("functions::exec/custom")==nativeMode&&
                menu.contains("functions::read/function")!=nativeMode,"unexpected app-server tool surface");
        }
        check(approval==a.approvalMode()&&(modify||write||main(()->a.current().sameContents(source)))&&unexpected.get()==0&&
            driver.workerUid()>0&&driver.workerUid()!=android.os.Process.myUid(),"unexpected state");
        if(childCase){
            child.verify(result);
            check(feed.contains(DONE),"no final answer");
            if(readNonce!=null){
                this.replies.clear();
                int before=posts.size();
                var original=field(driver,"session");
                String thread=(String)field(original,"id");
                var next=send("Confirm the result.",new Reply(null,stream(last.put("id","resp_after_child")),false));
                test.awaitUi(()->!a.operator.active(),"resume after delegation");
                var again=field(field(next,"driver"),"session");
                boolean same=thread!=null&&thread.equals(field(again,"prior"))&&thread.equals(field(again,"id"));
                result.putBoolean("childResume",same);
                result.putInt("afterChildPosts",posts.size()-before);
                result.putString("afterChildShape",String.valueOf(field(again,"shape")));
                var m=java.util.regex.Pattern.compile("CX-[A-Z0-9_-]+").matcher(feed());
                if(m.find())result.putString("afterChildCode",m.group());
                check(same&&posts.size()==before+1&&next.totals().tools()==0&&next.totals().reports()==1&&
                    main(()->a.current().sameContents(source))&&unexpected.get()==0,"resume after child");
            }
            return;
        }
        if(write){
            if(result.getBoolean("needsUser")){
                result.putBoolean("unchanged",main(()->a.current().sameContents(source)));
                check(result.getBoolean("unchanged"),"unapproved write");
                return;
            }
            check(!interrupt&&posts.size()==2&&feed.contains(DONE),"write reply");
            ModeWrite.receipt(posts.get(1).sent.toString("UTF-8"),CALL);
            result.putBoolean("sourceReceipt",true);
            check(main(()->ModeWrite.current(a)),"no new source");
            var tabs=a.deviceUi();
            check(main(()->tabs.run.isEnabled()&&tabs.run.performClick()),"compile and run");
            test.awaitUi(()->!a.deviceActive()&&tabs.console.getText().toString().contains("VF_MODE_731"),"output");
            result.putBoolean("compiledRun",true);
            if(main(()->tabs.consolePage||tabs.diff.active()))check(main(tabs.code::performClick),"code");
            test.awaitUi(()->tabs.undo.isEnabled(),"undo enabled");
            check(main(tabs.undo::performClick),"undo");
            test.awaitUi(()->a.current().sameContents(source),"restored original");
            result.putBoolean("undone",true);
            check(main(()->tabs.redo.isEnabled()&&tabs.redo.performClick()),"redo");
            test.awaitUi(()->ModeWrite.current(a),"reapplied");
            result.putBoolean("redone",true);return;
        }
        if(manualRun||separate){
            var trace=result.getString("trace","");
            int expected=manualRun?1:3;
            check(prompts==(manualRun?1:0)&&result.getBoolean("needsUser")==manualRun&&
                approval==(manualRun?Approval.MANUAL:Approval.AUTO)&&!trace.contains("declined")&&
                task.totals().tools()==expected&&
                trace.split("linked consumed",-1).length==expected+1&&trace.contains("turnDone"),
                "one shared decision per actual operation");
            if(manualRun)check(result.getBoolean("waitingCleared")&&result.getBoolean("reviewCleared"),"run decision cleared");
            check(posts.size()==2&&feed.contains(DONE)&&posts.get(1).sent.toString("UTF-8").contains("VF_RUN_7")&&
                main(()->a.deviceUi().console.getText().toString().contains("VF_RUN_7")&&
                    a.current().files.get(Project.ENTRY).contains("VF_RUN_7")),"separate run and final answer");
            result.putInt("prompts",prompts);
            result.putBoolean("compiledRun",true);
            return;
        }
        if(modify){
            if(boundary){
                check(result.getBoolean("needsUser")&&posts.size()==1&&main(()->a.current().sameContents(source)),
                    "compound edit without run intent");
                result.putBoolean("unchanged",true);return;
            }
            if(trial){
                check(approval==Approval.AUTO&&!result.getBoolean("needsUser")&&feed.contains(DONE)&&posts.size()==2,
                    "one explicit edit and run");
                var trace=result.getString("trace","");
                check(trace.contains("consumed")&&trace.contains("itemDone")&&trace.contains("turnDone"),"run events");
                check(posts.get(1).sent.toString("UTF-8").contains("VF_RUN_7")&&
                    main(()->a.deviceUi().console.getText().toString().contains("VF_RUN_7")),"actual program output");
                result.putBoolean("compiledRun",true);return;
            }
            if(!decision.isEmpty()){
                check(prompts==1&&result.getBoolean("reviewCleared")&&result.getBoolean("waitingCleared"),"approval state");
                if(Set.of("allow","hold").contains(decision)){
                    check(posts.size()==2&&feed.contains(DONE)&&result.getString("trace","").contains(
                        "requestNumber acceptedNumber resolvedNumber request linked consumed itemDone finalMessage turnDone"),
                        "missing or out-of-order approval result");
                }else{
                    check(posts.size()==1&&main(()->a.current().sameContents(source)),"unexpected effect");
                    result.putBoolean("unchanged",true);
                    return;
                }
            }
            if(decision.isEmpty())check(approval==Approval.AUTO&&!result.getBoolean("needsUser")&&
                posts.size()==2&&feed.contains(DONE),"one automatic edit without duplicate review");
            var tabs=a.deviceUi();
            check(task.totals().tools()==1&&main(()->a.current().files.get(Project.ENTRY).contains("return 7;")),"edit");
            result.putBoolean("changed",true);
            test.awaitUi(()->tabs.undo.isEnabled(),"undo");
            check(main(tabs.undo::performClick),"undo");
            test.awaitUi(()->a.current().sameContents(source),"edit restored");
            check(main(tabs.redo::performClick),"redo");
            test.awaitUi(()->a.current().files.get(Project.ENTRY).contains("return 7;"),"edit reapplied");
            result.putBoolean("undoRedo",true);return;
        }
        if(mode.equals("astra-mode-browser")){
            if(BuildConfig.VERSION_CODE==79&&result.getBoolean("needsUser"))return;
            check(!result.getBoolean("needsUser")&&posts.size()==2&&task.totals().tools()==1&&feed.contains(DONE),"browser completion");
            String receipt=new JSONObject(posts.get(1).sent.toString("UTF-8")).getJSONArray("input").toString();
            check(receipt.contains("localStart")&&receipt.contains("imageAttached")&&!receipt.contains("data:image/"),"browser receipt");
            result.putBoolean("browserShown",true);return;
        }
        if(blocked){
            check(posts.size()==1&&task.totals().tools()==0&&feed.contains("CX-SSE-112"),"missing exec identity");return;
        }
        if(probe){
            check(posts.size()>=2,"missing native reply");
            var body=new JSONObject(posts.get(1).sent.toString("UTF-8"));
            var history=body.getJSONArray("input");
            int count=0;
            for(int i=0;i<history.length();i++){
                var entry=history.getJSONObject(i);
                if(!"custom_tool_call_output".equals(entry.opt("type"))||!CALL.equals(entry.opt("call_id")))continue;
                String value=entry.optString("output","");
                count++;
                result.putInt("outputSize",value.length());
                result.putBoolean("value",value.contains("31415"));
                result.putBoolean("helperMissing",value.contains("code-mode-host")||value.contains("libcodexmodehost0"));
                result.putBoolean("linker",value.contains("CANNOT LINK")||value.contains("libssl")||value.contains("libcrypto"));
                result.putBoolean("error",value.contains("No matching action")||value.contains("Error:"));
                result.putBoolean("source",value.contains("return 31415;"));
                result.putBoolean("path",value.contains("main.cpp"));
                result.putBoolean("cell",value.contains("cell ID"));
                var known=new TreeSet<String>();
                for(String token:List.of("tools","No matching action","mcp__vf","vf__find","vf.find","find","exec_command",
                    "spawn_agent","wait_agent","command","is not a function","not defined","Permission denied",
                    "no such file","unavailable","failed to start","failed to spawn","transport","closed","exited","timeout",
                    "not found","script","stdin","unsupported","disabled","connection","SIG","file descriptor","pipe"))
                    if(value.toLowerCase(Locale.ROOT).contains(token.toLowerCase(Locale.ROOT)))known.add(token);
                result.putString("observed",known.toString());
            }
            result.putInt("receipts",count);
            if(mode.equals("astra-mode-mcp")||resume)check(task.totals().tools()==1&&result.getString("trace","").contains("consumed")&&
                "mcpToolCall.completed".equals(result.getString("nativeStatus"))&&!result.getBoolean("error"),"MCP count");
            if(mode.equals("astra-mode-wait")||mode.equals("astra-mode-multi")){
                boolean finished=false;
                if(posts.size()==3){
                    var next=new JSONObject(posts.get(2).sent.toString("UTF-8")).getJSONArray("input");
                    for(int n=0;n<next.length();n++){
                        var item=next.getJSONObject(n);
                        if("function_call_output".equals(item.opt("type"))&&"qa_wait".equals(item.opt("call_id")))
                            finished=item.optString("output","").contains("31415");
                    }
                }
                if(mode.equals("astra-mode-multi")){
                    var trace=result.getString("trace","");
                    check(task.totals().tools()==2&&trace.split("linked consumed",-1).length==3,"two unique MCP calls");
                    result.putBoolean("twoLinked",true);
                }
                result.putBoolean("waitResult",finished);
                check(finished&&result.getBoolean("cell")&&feed.contains(DONE),"wait");
            }else check(count==1&&result.getBoolean("value")&&feed.contains(DONE),"unverified native result");
            if(resume){
                var session=field(driver,"session");
                String thread=(String)field(session,"id");
                result.putBoolean("remember",Boolean.TRUE.equals(field(session,"remember")));
                var again=action.put("call_id","qa_next").put("id","ct_next");
                var next=send("Continue in this project.",new Reply(null,stream(response("resp_more",new JSONArray().put(again))),false),
                    new Reply(null,stream(last.put("id","resp_end")),false));
                test.awaitUi(()->!a.operator.active(),"resume");
                var resumed=field(field(next,"driver"),"session");
                boolean same=thread!=null&&thread.equals(field(resumed,"prior"))&&thread.equals(field(resumed,"id"));
                result.putBoolean("resumed",same);
                result.putBoolean("scope",Objects.equals(field(session,"scope"),field(resumed,"scope")));
                result.putBoolean("root",Objects.equals(field(session,"root"),field(resumed,"root")));
                result.putString("secondTrace",field(resumed,"trace").toString());
                result.putInt("secondTools",next.totals().tools());
                result.putInt("totalPosts",posts.size());
                check(same&&result.getBoolean("scope")&&result.getBoolean("root")&&next.totals().tools()==1&&posts.size()==4&&
                    main(()->a.current().sameContents(source))&&unexpected.get()==0,"resume binding");
            }
            return;
        }
        if(review)check(approval==Approval.AUTO&&!result.getBoolean("needsUser"),"no extra prompt for project read");
        if(reject){
            check(posts.size()==1&&task.totals().tools()==0&&feed.contains(mode.equals("astra-native")?"CX-SSE-116":"CX-SSE-112"),"must reject");
            result.putBoolean("blocked",true);return;
        }
        check(posts.size()==(mcp?3:2)&&feed.contains(DONE),"tool not accepted");
        var next=new JSONObject(posts.get(posts.size()-1).sent.toString("UTF-8")).getJSONArray("input");
        int receipts=0;
        for(int i=0;i<next.length();i++){
            var item=next.getJSONObject(i);
            if("function_call_output".equals(item.opt("type"))&&CALL.equals(item.opt("call_id"))){
                var parts=item.optJSONArray("output");
                if(mcp){
                    check(item.optString("output","").contains("31415"),"missing source in MCP result");
                    receipts++;continue;
                }
                var value=new JSONObject(parts==null?item.getString("output"):parts.getJSONObject(0).getString("text"));
                check(SOURCE.equals(value.getString("text")),"not actual source");
                receipts++;
            }
        }
        check(receipts==1&&task.totals().tools()==1,"receipt count");
        result.putInt("verifiedReceipts",receipts);
    }
    private static void collect(JSONArray list,String ns,List<String> out)throws Exception{
        for(int i=0;i<list.length();i++){
            var tool=list.getJSONObject(i);
            var name=tool.optString("name","");
            if(name.equals("wait")&&tool.optJSONObject("parameters")!=null)
                out.add("wait="+tool.getJSONObject("parameters").getJSONObject("properties").names());
            if(name.equals("exec")&&tool.optJSONObject("format")!=null)out.add("format="+tool.optJSONObject("format").optString("type","?"));
            if("namespace".equals(tool.getString("type")))collect(tool.getJSONArray("tools"),name,out);
            else if(out.size()<60&&name.matches("[a-zA-Z0-9_._-]{0,96}")&&ns.matches("[a-zA-Z0-9_._-]{0,96}"))
                out.add(ns+"::"+name+"/"+tool.getString("type"));
        }
    }
    // Script only synthetic HTTPS. Keep the normal provider, app-server, button and progress timer.
    private boolean omitToolHint;
    private StreamProbe streamProbe;
    private static final class StreamProbe {
        final String mode;
        final CountDownLatch reading=new CountDownLatch(1),release=new CountDownLatch(1);
        StreamProbe(String mode){this.mode=mode;}
        InputStream open()throws IOException{
            try{
                if(mode.equals("empty"))return new ByteArrayInputStream(new byte[0]);
                var thought=obj("type","reasoning","id","rs_wait","summary",new JSONArray());
                var message=obj("type","message","role","assistant","id","msg_wait","phase","final_answer",
                    "status","completed","content",new JSONArray().put(obj("type","output_text","text",mode.equals("blank")?" ":"QA_DELAY_OK")));
                var output=new JSONArray().put(thought);
                if(!mode.equals("reasoning"))output.put(message);
                var response=response("resp_delay",output);
                if(mode.equals("native")){
                    var action=obj("type","custom_tool_call","id","ct_wait","call_id","call_delay","name","exec",
                        "namespace","functions","input","// @exec: {\"yield_time_ms\": 15000}\nawait new Promise(ok=>setTimeout(ok,8000));text(String(31000+415));","status","completed");
                    var nativeFrame=response("resp_delay",new JSONArray().put(thought).put(action))
                        .put("usage",obj("input_tokens",14106,"output_tokens",96,"total_tokens",14202));
                    return new ByteArrayInputStream(stream(nativeFrame).getBytes("UTF-8"));
                }
                String head=frame(obj("type","response.created","response",obj("id","resp_delay")))+
                    frame(obj("type","response.queued"))+frame(obj("type","response.in_progress"))+
                    frame(obj("type","response.output_item.added","output_index",0,"item",thought))+
                    frame(obj("type","response.reasoning_summary_text.delta","delta",MARKER));
                String tail=frame(obj("type","response.output_item.done","output_index",0,"item",thought));
                if(output.length()>1)tail+=frame(obj("type","response.output_text.delta","delta",mode.equals("blank")?" ":"QA_DELAY_OK"))+
                    frame(obj("type","response.output_item.done","output_index",1,"item",message));
                tail+=frame(obj("type","response.completed","response",response))+"data: [DONE]\n\n";
                if(mode.equals("extra"))tail+=frame(obj("type","response.in_progress"));
                boolean late=mode.equals("eof");
                byte[] prefix=(late?head+tail+": keepalive\n\n":head).getBytes("UTF-8");
                byte[] suffix=(late?"":tail).getBytes("UTF-8");
                return new InputStream(){
                    int position;
                    public int read()throws IOException{
                        byte[] one=new byte[1];
                        return read(one,0,1)<0?-1:one[0]&255;
                    }
                    public int read(byte[] b,int start,int length)throws IOException{
                        boolean first=position<prefix.length;
                        int offset=first?position:position-prefix.length;
                        if(!first&&offset==0){
                            reading.countDown();
                            if(mode.equals("timeout"))throw new SocketTimeoutException();
                            try{if(!release.await(125,TimeUnit.SECONDS))throw new IOException();}
                            catch(InterruptedException stopped){throw new InterruptedIOException();}
                        }
                        byte[] bytes=first?prefix:suffix;
                        if(offset>=bytes.length)return -1;
                        int n=Math.min(length,bytes.length-offset);System.arraycopy(bytes,offset,b,start,n);position+=n;
                        return n;
                    }
                };
            }catch(Exception e){throw new IOException(e);}
        }
    }
    private void probeProgress(android.os.Bundle result,String mode)throws Exception{
        check(Set.of("slow","fast","stop","eof","empty","reasoning","blank","timeout","native","extra").contains(mode),"test mode");
        var gate=streamProbe=new StreamProbe(mode);
        var script=new ArrayList<Reply>();
        script.add(new Reply("text/event-stream","STREAM_FIXTURE",false));
        if(mode.equals("native"))script.add(new Reply(null,pictureReply("after_native","QA_DELAY_OK").body(),false));
        var task=send("测试",script.toArray(Reply[]::new));
        if(mode.equals("native")){
            test.awaitUi(()->task.totals().reports()==1||!a.operator.active(),"first receipt");
            Thread.sleep(1900);
            result.putLong("firstOutput",task.totals().output());
            result.putLong("firstInput",task.totals().input());
            result.putInt("firstTools",task.totals().tools());
            result.putInt("firstPosts",posts.size());
            result.putString("progressLabel",main(()->((TextView)field(panel,"status")).getText().toString()));
            var rpc=field(field(task,"driver"),"channel");
            result.putString("lastEvent",String.valueOf(field(rpc,"lastEvent")));
            result.putString("nativeStatus",String.valueOf(field(rpc,"rpcStatus")));
            result.putString("trace",field(field(field(task,"driver"),"session"),"trace").toString());
        }
        try{
            if(Set.of("slow","fast","stop","eof").contains(mode)){
                check(gate.reading.await(25,TimeUnit.SECONDS),"provider started");
                Thread.sleep(mode.equals("slow")?98100:1650);
                String label=main(()->((TextView)field(panel,"status")).getText().toString());
                String during=feed();
                check(!during.contains(MARKER)&&a.operator.active(),"progress state");
                result.putString("progressLabel",label);
                result.putString("stage",String.valueOf(field(task,"stage")));
                result.putBoolean("partial",during.contains("QA_DELAY_OK"));
                if(mode.equals("stop")){
                    long t=android.os.SystemClock.elapsedRealtime();
                    ui.click("send");
                    test.awaitUi(()->!a.operator.active(),"stop");
                    result.putLong("stopMs",android.os.SystemClock.elapsedRealtime()-t);
                }
            }
        }finally{gate.release.countDown();}
        if(mode.equals("slow")){
            var driver=field(task,"driver");
            for(int i=0;i<15&&main(()->a.operator.active());i++)Thread.sleep(1000);
            boolean stalled=main(()->a.operator.active());
            result.putBoolean("delayedAfterRelease",stalled);
            result.putLong("afterOutput",task.totals().output());
            result.putInt("afterPosts",posts.size());
            result.putString("afterLabel",main(()->((TextView)field(panel,"status")).getText().toString()));
            result.putString("lastEvent",String.valueOf(field(field(driver,"channel"),"lastEvent")));
            if(stalled){
                long t=android.os.SystemClock.elapsedRealtime();
                ui.click("send");
                test.awaitUi(()->!a.operator.active(),"stop after delay");
                result.putLong("stopMs",android.os.SystemClock.elapsedRealtime()-t);
            }
        }
        test.awaitUi(()->!a.operator.active(),"stream result");
        test.waitForIdleSync();
        var driver=(CodexDriver)field(task,"driver");
        String visible=feed();
        var faults=java.util.regex.Pattern.compile("CX-[A-Z]+-[0-9]+").matcher(visible);
        result.putString("code",faults.find()?faults.group():"none");
        result.putBoolean("timeout",visible.contains("超时"));
        result.putBoolean("answer",visible.contains("QA_DELAY_OK"));
        if(posts.size()==2){
            var input=new JSONObject(posts.get(1).sent.toString("UTF-8")).getJSONArray("input");
            for(int i=0;i<input.length();i++){
                var item=input.getJSONObject(i);
                if("call_delay".equals(item.opt("call_id"))&&"custom_tool_call_output".equals(item.opt("type")))
                    result.putBoolean("execConfirmed",item.optString("output").contains("31415"));
            }
        }
        result.putBoolean("toolHintUnknown",visible.contains("tools unknown"));
        result.putBoolean("privateHidden",!visible.contains(MARKER));
        result.putInt("worker",driver.workerUid());
        result.putInt("posts",posts.size());
        result.putInt("tools",task.totals().tools());
        result.putInt("readMs",posts.get(0).getReadTimeout());
        result.putInt("connectMs",posts.get(0).getConnectTimeout());
        var expected=switch(mode){
            case "timeout" -> "CX-SSE-117";
            case "blank","reasoning" -> "CX-SSE-115";
            case "empty" -> "CX-BODY-101";
            case "extra" -> "CX-SSE-107";
            default -> "none";
        };
        check(expected.equals(result.getString("code"))&&result.getBoolean("answer")==
            Set.of("fast","slow","native","eof").contains(mode)&&!result.getBoolean("partial"),"reply disposition");
        if(mode.equals("native"))check(result.getBoolean("execConfirmed")&&result.getInt("firstPosts")==1&&
            result.getInt("firstTools")==0&&result.getLong("firstInput")==14106&&result.getLong("firstOutput")==96,
            "Code Mode action receipt");
        check(task.closed&&driver.workerUid()==a.getPackageManager().getApplicationInfo(a.getPackageName()+".runtime",0).uid&&
            unexpected.get()==0&&posts.size()==(mode.equals("native")?2:1)&&task.totals().tools()==0&&!visible.contains(MARKER)&&
            main(()->a.current().sameContents(source)),"clean stream result");
    }

    private void intercept(String selected)throws Exception{
        var model=obj("slug",selected,"display_name",selected,"visibility","list","supports_tools",true,
            "input_modalities",new JSONArray().put("text").put("image"),"default_reasoning_level","high");
        if(omitToolHint)model.remove("supports_tools");
        String catalog=obj("models",new JSONArray().put(model)).toString();
        String textCatalog=obj("models",new JSONArray().put(obj("slug",selected,"visibility","list",
            "supports_tools",true,"input_modalities",new JSONArray().put("text")))).toString();
        // Only this instrumentation process lives for the duration of this exercise.
        // Never delegate http(s), including failed requests, to a platform handler.
        URL.setURLStreamHandlerFactory(protocol->!Set.of("http","https").contains(protocol)?null:new URLStreamHandler(){
            @Override protected URLConnection openConnection(URL url)throws IOException{
                if(CATALOG.equals(url.toExternalForm()))return new ProviderContract.Mock(url,textOnly?textCatalog:catalog,false){
                    @Override public int getResponseCode(){
                        if(!"GET".equals(getRequestMethod()))unexpected.incrementAndGet();
                        catalogs.incrementAndGet();
                        return 200;
                    }
                };
                if(RESPONSES.equals(url.toExternalForm())){
                    var reply=replies.poll();
                    if(reply!=null){
                        var post=new ProviderContract.Mock(url,reply.body(),reply.hold()){
                            @Override public void disconnect(){if(streamProbe!=null)streamProbe.release.countDown();super.disconnect();}
                            @Override public InputStream getInputStream()throws IOException{
                                if("STREAM_FIXTURE".equals(reply.body()))return streamProbe.open();
                                if("CHILD_FIXTURE".equals(reply.body())){
                                    try{return new ByteArrayInputStream(child.respond(sent.toString("UTF-8")));}
                                    catch(Exception e){throw new IOException("Child protocol");}
                                }
                                if(!"WAIT_FIXTURE".equals(reply.body()))return super.getInputStream();
                                try{
                                    var request=new JSONObject(sent.toString("UTF-8"));
                                    var match=java.util.regex.Pattern.compile("cell ID\\s+([a-zA-Z0-9_-]+)").matcher(request.getJSONArray("input").toString());
                                    if(!match.find())throw new IOException();
                                    var action=obj("type","function_call","name","wait","namespace","functions","id","fc_wait",
                                        "call_id","qa_wait","arguments",obj("cell_id",match.group(1),"yield_time_ms",1000).toString(),"status","completed");
                                    String event=stream(response("resp_wait",new JSONArray().put(action)));
                                    return new ByteArrayInputStream(event.getBytes("UTF-8"));
                                }catch(Exception ex){throw new IOException("No valid wait feedback");}
                            }
                            @Override public String getContentType(){return reply.mime();}
                            @Override public String getHeaderField(String key){
                                return "Content-Type".equalsIgnoreCase(key)?reply.mime():null;
                            }
                        };
                        posts.add(post);
                        return post;
                    }
                }
                unexpected.incrementAndGet();
                throw new IOException("unexpected synthetic request");
            }
        });
        check(new URL(CATALOG).openConnection() instanceof ProviderContract.Mock,"offline transport unavailable");
    }
    void option(String label)throws Exception{
        main(()->{
            var window=(PopupWindow)field(field(panel,"menus"),"popup");
            var rows=(ViewGroup)((ViewGroup)window.getContentView()).getChildAt(0);
            for(int i=0;i<rows.getChildCount();i++){
                var row=rows.getChildAt(i);
                if(Objects.toString(row.getContentDescription(),"").startsWith(label+" · ")){
                    check(row.isEnabled()&&row.performClick(),"disabled plan option");
                    return null;
                }
            }
            throw new AssertionError("missing plan option");
        });
        test.waitForIdleSync();
    }
    private void select()throws Exception{
        main(()->{
            check(a.approvalMode()==Approval.MANUAL&&!a.operator.active()&&!a.getFileStreamPath(source.key()).exists(),
                "manual mode and fresh project required");
            a.loadDraft(source.copy());a.ai();return null;
        });
        test.waitForIdleSync();
        ui.click("builtinTab");option("OpenAI");option(a.getString(R.string.ui_chatgpt_sign_in));
        ui.click("modePicker");option("Agent · Codex");
        var usagePage=new android.content.IntentFilter(android.content.Intent.ACTION_VIEW);
        usagePage.addDataScheme("https");
        usagePage.addDataAuthority("chatgpt.com",null);
        usagePage.addDataPath("/settings/usage",android.os.PatternMatcher.PATTERN_LITERAL);
        var monitor=test.addMonitor(usagePage,new android.app.Instrumentation.ActivityResult(android.app.Activity.RESULT_CANCELED,null),true);
        try{
            ui.click("modelPicker");
            waitForModels();
            main(()->{
                var picker=(TextView)field(panel,"modelPicker");
                var head=(View)field(panel,"head");
                var layout=picker.getLayout();
                var model=a.getString(R.string.ai_model,MODEL);
                check(model.contentEquals(picker.getText())&&model.contentEquals(picker.getContentDescription())
                    &&model.contentEquals(picker.getTooltipText()),"unexpected model label");
                check(layout!=null&&layout.getLineCount()==1&&layout.getEllipsisCount(0)==0
                    &&picker.getHeight()==head.getHeight()&&layout.getHeight()<=picker.getHeight(),"clipped model");
                test.checkpoint("Plan picker "+picker.getWidth()+"x"+picker.getHeight()+" screenDp="+
                    a.getResources().getConfiguration().screenWidthDp+" lines="+layout.getLineCount());
                var usage=((AlertDialog)field(panel,"popup")).getButton(AlertDialog.BUTTON_POSITIVE);
                test.checkpoint("usage link "+usage.getWidth()+"x"+usage.getHeight()+" lines="+usage.getLineCount()
                    +" ellipsis="+usage.getLayout().getEllipsisCount(0)+" textWidth="+usage.getPaint().measureText(usage.getLayout().getText().toString()));
                check(usage.isShown()&&a.getString(R.string.plan_active_usage).contentEquals(usage.getText())&&
                    usage.getFilterTouchesWhenObscured()&&usage.performClick(),"missing plan usage");
                return null;
            });
            test.waitForIdleSync();
            check(monitor.getHits()==1,"usage destination");
        }finally{test.removeMonitor(monitor);}
        ui.click("modelPicker");
        waitForModels();
        selectAuto();
    }
    private void waitForModels()throws Exception{
        test.awaitUi(()->{
            try{return field(panel,"popup") instanceof AlertDialog d&&d.isShowing()&&d.getListView()!=null;}
            catch(Exception error){throw new AssertionError(error);}
        },"ChatGPT model picker");
    }
    private void selectAuto()throws Exception{
        main(()->{
            var rows=((AlertDialog)field(panel,"popup")).getListView();
            check(rows.getCount()==2&&(a.getString(R.string.ui_auto_prefix)+MODEL).equals(rows.getItemAtPosition(0).toString())
                &&MODEL.equals(rows.getItemAtPosition(1).toString())&&rows.performItemClick(rows.getChildAt(0),0,
                rows.getItemIdAtPosition(0)),"automatic selection");
            return null;
        });
        test.waitForIdleSync();
        check(catalogs.get()==1&&posts.isEmpty(),"unexpected requests during selection");
    }
    StudioOperator.ProviderTask sendHeld(String prompt,String answer)throws Exception{
        return send(prompt,pictureReply("held",answer));
    }
    StudioOperator.ProviderTask sendHeldRead(String prompt,String answer)throws Exception{
        String scope=panel.engine()==AgentDriver.Engine.CODEX?"functions":"studio";
        var read=response("resp_background_read",new JSONArray().put(call(false).put("namespace",scope)));
        var done=pictureReply("background_done",answer);
        return send(prompt,new Reply("text/event-stream",stream(read),true),new Reply(done.mime(),done.body(),false));
    }
    private StudioOperator.ProviderTask send(Reply... script)throws Exception{
        return send(posts.isEmpty()?"发送测试消息":"读取当前 main.cpp，核对返回值。",script);
    }
    private StudioOperator.ProviderTask send(String prompt,Reply... script)throws Exception{
        return sendDraft(main(()->panel.choices().model()),prompt,script);
    }
    private StudioOperator.ProviderTask sendDraft(ModelProvider.Selection expected,String prompt,Reply... script)throws Exception{
        check(replies.isEmpty()&&unexpected.get()==0,"leftover request");
        replies.addAll(Arrays.asList(script));
        return main(()->{
            var input=(EditText)field(panel,"input");
            if(prompt!=null)input.setText(prompt);
            var send=(View)field(panel,"send");
            check(ApiVendor.selected==null&&(panel.manualApproval()||BuildConfig.CLI_RUNTIME&&"dev.vklab.lab.cliproof".equals(a.getPackageName()))
                &&!expected.slug().isEmpty()&&expected.equals(field(panel,"selection"))&&!a.operator.active()
                &&send.isShown()&&send.isEnabled()&&"SEND".equals(send.getTag().toString()),"send state");
            check(send.performClick()&&a.operator.active(),"plan send ignored");
            var task=(StudioOperator.ProviderTask)field(field(a.operator,"current"),"modelTask");
            check(field(task,"provider") instanceof ChatGptProvider&&field(task,"driver") instanceof AgentDriver driver
                &&driver.engine()==panel.engine(),
                "wrong provider or driver");
            return task;
        });
    }
    private static String text(View view){
        if(view instanceof TextView value)return value.getText().toString();
        var result=new StringBuilder();
        if(view instanceof ViewGroup rows)for(int n=0;n<rows.getChildCount();n++)result.append(text(rows.getChildAt(n)));
        return result.toString();
    }
    String feed()throws Exception{return main(()->text(((ChatFeed)field(panel,"feed")).view));}
    private void finish(StudioOperator.ProviderTask task,int expected,int count,String label)throws Exception{
        test.awaitUi(()->!a.operator.active(),"plan "+label);
        test.waitForIdleSync();
        var usage=task.totals();
        var driver=(CodexDriver)field(task,"driver");
        test.checkpoint("Plan "+label+" uid="+driver.workerUid()+" posts="+usage.posts()+" calls="+usage.tools());
        boolean verified=BuildConfig.CLI_RUNTIME?
            driver.workerUid()!=android.os.Process.myUid()&&
            driver.workerUid()==a.getPackageManager().getApplicationInfo(a.getPackageName()+".runtime",0).uid:
            android.os.Process.isIsolatedUid(driver.workerUid());
        check(task.closed&&verified&&usage.posts()==count
            &&posts.size()==expected&&replies.isEmpty()&&unexpected.get()==0,"wrong request count or worker");
        check(main(()->a.current().sameContents(source)&&(BuildConfig.CLI_RUNTIME||a.approvalMode()==Approval.MANUAL)&&
            task.selection.equals(field(panel,"selection"))&&panel.engine()==AgentDriver.Engine.CODEX),
            "late edit or changed settings");
        var visible=feed();
        check(!visible.contains(MARKER)&&!visible.contains("not-a-token-offline"),"private fixture text leaked");
    }
    private static JSONObject response(String id,JSONArray output){
        return obj("id",id,"object","response","model",MODEL,"output",output,"status","completed","store",false,
            "usage",obj("input_tokens",42,"output_tokens",8,"total_tokens",50));
    }
    private static JSONObject call(boolean write){
        return obj("type","function_call","call_id",CALL,"id","fc_fixture","name",write?"edit":"read",
            "arguments",(write?obj("path",Project.ENTRY,"old","return 31415;","text","return 7;"):
                obj("path",Project.ENTRY)).toString(),"status","completed");
    }
    private static String frame(JSONObject value){
        return "event: "+value.optString("type")+"\r\ndata: "+value+"\r\n\r\n";
    }
    private static String stream(JSONObject response)throws Exception{
        var body=new StringBuilder("\uFEFF\r\n\r\n: keepalive\r\nid: plan\r\nretry: 1500\r\n");
        body.append(frame(obj("type","response.created","response",obj("id",response.getString("id")))));
        var output=response.getJSONArray("output");
        for(int i=0;i<output.length();i++)body.append(frame(obj("type","response.output_item.done",
            "output_index",i,"item",output.get(i))));
        return body.append(frame(obj("type","response.completed","response",response))).toString();
    }
    private void reject(String mime,String body,String code)throws Exception{
        int prior=posts.size(),catalog=catalogs.get();
        String old=feed();
        var task=send(new Reply(mime,body,false));
        finish(task,prior+1,1,code);
        var visible=feed();
        check(task.totals().tools()==0&&task.totals().reports()==0&&catalogs.get()==catalog&&
            visible.contains(code)&&(!old.contains(code)||visible.lastIndexOf(code)>old.lastIndexOf(code)),
            "missing "+code+" or incomplete response executed");
    }
    private static AiImage reference()throws IOException{
        var bitmap=Bitmap.createBitmap(720,1280,Bitmap.Config.ARGB_8888);
        try{
            // Keep a screen-sized, nontrivial PNG without reading any device pixels.
            var noise=new Random(31415);
            int[] row=new int[bitmap.getWidth()];
            for(int y=0;y<bitmap.getHeight();y++){
                for(int x=0;x<row.length;x++)row[x]=Color.rgb(20,48,145+noise.nextInt(16));
                bitmap.setPixels(row,0,row.length,0,y,row.length,1);
            }
            var canvas=new Canvas(bitmap);
            var paint=new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setColor(Color.RED);canvas.drawCircle(360,320,200,paint);
            paint.setColor(Color.YELLOW);canvas.drawRect(160,760,560,1160,paint);
            return AiImage.freeze("fixture",bitmap);
        }finally{bitmap.recycle();}
    }
    private void attach(AiImage image)throws Exception{
        var show=AiScreenshot.class.getDeclaredMethod("show",List.class);
        show.setAccessible(true);
        main(()->{
            var refs=(AiScreenshot)field(panel,"screenshot");
            show.invoke(refs,List.of(image));
            check(refs.selected().equals(List.of(image))&&((CompoundButton)field(panel,"picture")).isChecked(),
                "missing selected screenshot");
            return null;
        });
        test.waitForIdleSync();
    }
    private static Reply pictureReply(String id,String answer)throws Exception{
        var done=response("resp_"+id,new JSONArray().put(obj("type","message","role","assistant",
            "id","msg_"+id,"phase","final_answer","status","completed",
            "content",new JSONArray().put(obj("type","output_text","text",answer)))));
        return new Reply("text/event-stream",stream(done),true);
    }
    private ProviderContract.Mock picturePost(int index,List<String> prompts,List<AiImage> images)throws Exception{
        test.awaitUi(()->posts.size()>index||!a.operator.active(),"picture plan request");
        check(posts.size()==index+1,"missing picture POST "+index);
        var post=posts.get(index);
        check(post.entered.await(10,TimeUnit.SECONDS),"incomplete picture POST");
        // Only release the synthetic SSE after checking what the provider actually received.
        var body=new JSONObject(post.sent.toString("UTF-8"));
        check("POST".equals(post.getRequestMethod())&&MODEL.equals(body.getString("model"))&&
            body.getBoolean("stream")&&!body.getBoolean("store"),"picture plan route");
        var items=body.getJSONArray("input");
        int count=0,text=0;
        for(int i=0;i<items.length();i++){
            var item=items.getJSONObject(i);
            var parts=item.optJSONArray("content");
            if(parts==null)continue;
            for(int j=0;j<parts.length();j++){
                var part=parts.getJSONObject(j);
                boolean user="user".equals(item.optString("role"));
                if(user&&"input_text".equals(part.optString("type"))&&text<prompts.size()
                    &&part.optString("text").contains(prompts.get(text)))text++;
                if(!"input_image".equals(part.optString("type")))continue;
                check(user&&count<images.size()&&images.get(count).dataUrl().equals(part.getString("image_url")),
                    "substituted, reordered or non-user image");
                count++;
            }
        }
        check(text==prompts.size()&&count==images.size(),"missing prompt or selected PNG");
        return post;
    }
    // This optional AVD case selects only the two images it publishes. No access
    // to existing photos or provider credentials is needed.
    private boolean documentClick(android.view.accessibility.AccessibilityNodeInfo root,String name){
        for(var node:root.findAccessibilityNodeInfosByText(name)){
            if(!node.isVisibleToUser()||(!name.contentEquals(Objects.toString(node.getText(),""))&&
                !name.contentEquals(Objects.toString(node.getContentDescription(),""))))continue;
            for(var v=node;v!=null;v=v.getParent())if(v.isClickable()&&v.isEnabled()&&
                v.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)){
                test.checkpoint("DocumentsUI selected "+name);
                return true;
            }
        }
        return false;
    }
    private void pickFile(String name)throws Exception{
        boolean drawer=false,downloads=false;
        for(int n=0;n<150;n++){
            var root=test.getUiAutomation().getRootInActiveWindow();
            if(root!=null&&Set.of("com.android.documentsui","com.google.android.documentsui")
                .contains(String.valueOf(root.getPackageName()))){
                if(documentClick(root,name))return;
                if(n>4&&!drawer)
                    drawer=documentClick(root,"Show roots")||documentClick(root,"显示根目录");
                else if(drawer&&!downloads)
                    downloads=documentClick(root,"Downloads")||documentClick(root,"下载内容");
                else if(n%10==0)
                    documentClick(root,"List view");
            }
            Thread.sleep(200);
        }
        throw new AssertionError("missing synthetic image "+name+" in DocumentsUI");
    }

    private void picker()throws Exception{
        var resolver=a.getContentResolver();
        var refs=(AiScreenshot)field(panel,"screenshot");
        var expected=new ArrayList<AiImage>();
        for(int i=0;i<2;i++){
            var name="vf"+UUID.randomUUID().toString().substring(0,6)+".png";
            var bitmap=Bitmap.createBitmap(160,160,Bitmap.Config.ARGB_8888);
            bitmap.eraseColor(Color.WHITE);
            var canvas=new Canvas(bitmap);
            var paint=new Paint();
            paint.setColor(i==0?Color.RED:Color.BLUE);
            if(i==0)canvas.drawCircle(80,80,55,paint);
            else canvas.drawRect(25,25,135,135,paint);
            paint.setColor(Color.BLACK);
            canvas.drawRect(i==0?12:140,10,i==0?20:148,18,paint);
            var image=AiImage.freeze("synthetic",bitmap);
            bitmap.recycle();
            expected.add(image);
            var values=new android.content.ContentValues();
            values.put("_display_name",name);
            values.put("mime_type","image/png");
            values.put("is_pending",1);
            var uri=Objects.requireNonNull(resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,values));
            try{
                try(var out=resolver.openOutputStream(uri)){out.write(image.png);}
                values.clear();values.put("is_pending",0);
                check(resolver.update(uri,values,null,null)==1,"publish synthetic file");
                try(var in=resolver.openInputStream(uri)){check(Arrays.equals(image.png,in.readAllBytes()),"URI readback");}
                test.checkpoint("Published "+name+" in Downloads");
                if(i==0){
                    ui.click("picture");
                    test.press(a.getString(R.string.ui_choose_image_action));
                }else test.press(a.getString(R.string.ui_choose_image));
                pickFile(name);
                test.awaitUi(()->a.foreground()&&!refs.preparing(),"system picker result");
                var selected=main(refs::selected);
                check(selected.size()==i+1&&Arrays.equals(image.png,selected.get(i).png),"picker changed bytes or order");
                test.checkpoint("content URI readback and selected PNG "+(i+1)+" "+image.png.length+" bytes sha256="+
                    HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(image.png)));
            }finally{resolver.delete(uri,null,null);}
        }
        String prompt="请按顺序说出两张图的颜色、形状和角落细节。";
        String answer="合成回执：红圆、左上黑点；蓝方、右上黑点。";
        int prior=posts.size();
        check(prior==0,"picker sent a request");
        var task=send(prompt,pictureReply("picker",answer));
        picturePost(prior,List.of(prompt),expected).gate.countDown();
        finish(task,prior+1,1,"DocumentsUI first turn");
        check(feed().contains(answer)&&task.totals().tools()==0,"missing synthetic answer");
        test.checkpoint("PASS two ordered user input_image values on first POST after source removal, synthetic response");
    }

    private void picture()throws Exception{
        var image=reference();
        attach(image);
        String prompt="请描述附图中上下两个图形的颜色和形状。";
        String answer="合成识图回答：上方是红色圆形，下方是黄色正方形。";
        int prior=posts.size();
        var task=send(prompt,pictureReply("picture",answer));
        picturePost(prior,List.of(prompt),List.of(image)).gate.countDown();
        finish(task,prior+1,1,"text + PNG");
        check(task.totals().tools()==0&&task.totals().reports()==1&&feed().contains(answer),"missing synthetic picture reply");
        test.checkpoint("PASS synthetic picture reply, exact user PNG "+image.width+"x"+image.height+" bytes="+image.png.length);
    }
    private static AiImage swatch(int color)throws IOException{
        var bitmap=Bitmap.createBitmap(256,256,Bitmap.Config.ARGB_8888);
        try{bitmap.eraseColor(color);return AiImage.freeze("fixture",bitmap);}
        finally{bitmap.recycle();}
    }
    private void retained(String prompt,AiImage image)throws Exception{
        check(main(()->!a.operator.active()&&a.current().sameContents(source)&&panel.manualApproval()&&
            prompt.contentEquals(((EditText)field(panel,"input")).getText())&&
            ((AiScreenshot)field(panel,"screenshot")).selected().equals(List.of(image))&&
            ((CompoundButton)field(panel,"picture")).isChecked()),"lost draft or selected PNG");
    }
    private void refreshModels()throws Exception{
        int count=catalogs.get();
        ui.click("modelPicker");
        var old=main(()->(AlertDialog)field(panel,"popup"));
        main(()->{check(old.isShowing()&&old.getButton(AlertDialog.BUTTON_NEUTRAL).performClick(),"manual refresh");return null;});
        test.awaitUi(()->{
            try{return field(panel,"popup") instanceof AlertDialog d&&d!=old&&d.isShowing();}
            catch(Exception error){throw new AssertionError(error);}
        },"manual directory refresh");
        test.waitForIdleSync();
        check(catalogs.get()==count+1,"unexpected refresh count");
    }
    private void noVision(String prompt,AiImage image)throws Exception{
        int prior=posts.size(),catalog=catalogs.get();
        attach(image);
        textOnly=true;
        try{
            refreshModels();
            main(()->{((AlertDialog)field(panel,"popup")).dismiss();return null;});
            test.waitForIdleSync();
            var blocked=send(prompt);
            test.awaitUi(()->!a.operator.active(),"text-only plan rejection");
            test.waitForIdleSync();
            String visible=feed();
            check(visible.contains("所选模型不可用或不支持截图，请重选或取消附图")||
                visible.contains(a.getString(R.string.ai_images_no_vision)),"missing NO_VISION explanation");
            check(blocked.closed&&blocked.totals().posts()==0&&blocked.totals().tools()==0&&catalogs.get()==catalog+1
                &&posts.size()==prior&&unexpected.get()==0&&main(()->MODEL.equals(panel.choices().model().slug())),
                "text-only catalog caused a POST or fallback");
            retained(prompt,image);
        }finally{textOnly=false;}
        refreshModels();
        waitForModels();
        main(()->{
            var rows=((AlertDialog)field(panel,"popup")).getListView();
            check(rows.getCount()==2&&MODEL.equals(rows.getItemAtPosition(1).toString())&&
                rows.performItemClick(rows.getChildAt(1),1,rows.getItemIdAtPosition(1)),"select vision model");
            return null;
        });
        test.waitForIdleSync();
        var selected=(TextView)field(panel,"modelPicker");
        check(a.getString(R.string.ai_model,MODEL).contentEquals(selected.getText())&&selected.getLineCount()==1
            &&selected.getLayout().getEllipsisCount(0)==0,"selected model not visible");
        test.checkpoint("Selected "+selected.getText()+" lines="+selected.getLineCount()+" ellipsis=0");
        retained(prompt,image);
        check(posts.size()==prior&&unexpected.get()==0,"automatic retry after model change");
        test.checkpoint("PASS synthetic NO_VISION, zero POST, draft and PNG retained through model selection");
    }
    private void followUp()throws Exception{
        var first=swatch(Color.GREEN);
        var second=swatch(Color.MAGENTA);
        String prompt="请判断第一张色块的颜色。",more="补充第二张色块，请按顺序比较两张图。"+UUID.randomUUID();
        String extra="同时标明先后顺序。"+UUID.randomUUID();
        String answer="合成对比回答：第一张是绿色，第二张是品红色。";
        noVision(prompt,first);
        int prior=posts.size();
        // Send the retained composer contents as-is. No text or attachment is reinserted.
        var task=sendDraft(new ModelProvider.Selection(MODEL,""),null,pictureReply("first","第一张是绿色。"),
            pictureReply("both",answer));
        var held=picturePost(prior,List.of(prompt),List.of(first));
        check(main(()->a.operator.selectedImagesAllowed()&&((EditText)field(panel,"input")).length()==0&&
            ((AiScreenshot)field(panel,"screenshot")).selected().isEmpty()),"original PNG scope or composer");
        var driver=(CodexDriver)field(task,"driver");
        var channel=field(driver,"channel");
        var turn=field(channel,"turn");
        attach(second);
        main(()->{
            var send=(View)field(panel,"send");
            var input=(EditText)field(panel,"input");
            var refs=(AiScreenshot)field(panel,"screenshot");
            check(input.length()==0&&send.isShown()&&send.isEnabled()&&"FOLLOW_UP".equals(send.getTag().toString())
                &&send.performClick()&&a.operator.active()&&field(field(a.operator,"current"),"modelTask")==task&&
                refs.selected().equals(List.of(second))&&held.gate.getCount()==1,"image-only click stopped or sent task");
            input.setText(more);
            check(send.isEnabled()&&"FOLLOW_UP".equals(send.getTag().toString())&&send.performClick()&&
                a.operator.active()&&field(field(a.operator,"current"),"modelTask")==task&&input.length()==0&&
                refs.selected().isEmpty()&&held.gate.getCount()==1,"supplement did not stay in active task");
            input.setText(extra);
            check(send.performClick()&&input.length()==0&&a.operator.active()&&held.gate.getCount()==1,
                "consecutive supplement interrupted task");
            return null;
        });
        // The composer reserved the request id before accepting the supplement.
        var pending=(Set<?>)field(channel,"steering");
        test.awaitUi(()->pending.isEmpty()||!a.operator.active(),"turn/steer acknowledgement");
        check(main(a.operator::active)&&held.gate.getCount()==1&&posts.size()==prior+1,"original POST was cancelled");
        held.gate.countDown();
        var last=picturePost(prior+1,List.of(prompt,more,extra),List.of(first,second));
        var input=new JSONObject(last.sent.toString("UTF-8")).getJSONArray("input");
        DriverChecks.singleUserInput(input,more);
        DriverChecks.singleUserInput(input,extra);
        check(turn.equals(field(channel,"turn"))&&driver.delivered()==2,"wrong turn or revision");
        String late="最后再核对一次。"+UUID.randomUUID();
        atCompletion(driver,channel,last,late);
        finish(task,prior+2,2,"picture follow-up");
        check(task.totals().tools()==0&&feed().contains(answer),"missing synthetic comparison reply");
        test.checkpoint("PASS same turn, ordered PNGs, one user input each / "+more+" / "+extra);
        check(main(()->late.contentEquals(((EditText)field(panel,"input")).getText())),
            "completion discarded the late draft");
        // Only a new, explicit tap may send a draft rejected by the completed turn.
        var next=sendDraft(task.selection,null,pictureReply("late","已核对新的要求。"));
        var post=picturePost(prior+2,List.of(late),List.of());
        DriverChecks.singleUserInput(new JSONObject(post.sent.toString("UTF-8")).getJSONArray("input"),late);
        post.gate.countDown();
        finish(next,prior+3,1,"explicit send after completion");
        check(next!=task&&next.totals().tools()==0&&feed().contains("已核对新的要求。"),"late request lost");
        test.checkpoint("PASS turn/completed kept draft, explicit send once on next task / "+late);
    }

    private void atCompletion(CodexDriver driver,Object channel,ProviderContract.Mock post,String late)throws Exception{
        // Delay only the worker's synchronized close, after turn/completed and before
        // the completion callback reaches the composer. No RPC state is modified.
        var closed=(java.util.concurrent.atomic.AtomicBoolean)field(channel,"closed");
        synchronized(driver){
            post.gate.countDown();
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
            while(!closed.get()&&System.nanoTime()<deadline)Thread.sleep(10);
            check(closed.get()&&Boolean.FALSE.equals(field(channel,"active")),"missing turn/completed");
            var tap=new FutureTask<Boolean>(()->{
                var editor=(EditText)field(panel,"input");
                var send=(View)field(panel,"send");
                editor.setText(late);
                return a.operator.active()&&send.isShown()&&send.isEnabled()&&
                    "FOLLOW_UP".equals(send.getTag().toString())&&send.performClick()&&
                    late.contentEquals(editor.getText())&&a.operator.active();
            });
            a.runOnUiThread(tap);
            check(tap.get(3,TimeUnit.SECONDS),"late follow-up interrupted or lost draft");
        }
    }
    private void exercise()throws Exception{
        var old=panel.engine();
        select();
        int version=a.getPackageManager().getPackageInfo(a.getPackageName(),0).versionCode;
        var hello=response("resp_hello",new JSONArray().put(obj("type","message","role","assistant",
            "id","msg_hello","phase","final_answer","status","completed",
            "content",new JSONArray().put(obj("type","output_text","text","已收到测试消息")))));
        var first=send(new Reply("text/plain; charset=utf-8",stream(hello),false));
        finish(first,1,1,"v"+version+" greeting");
        check(posts.get(0).sent.toString("UTF-8").contains("发送测试消息")&&first.totals().tools()==0,"greeting input");
        if(version==68){
            check(first.totals().reports()==0&&feed().contains("CX-SSE-101"),"baseline did not reproduce");
            test.checkpoint("PASS v68 reproduced CX-SSE-101 on a valid text/plain SSE greeting");
            restore(old);
            return;
        }
        check(version>=69&&first.totals().reports()==1&&feed().contains("已收到测试消息")&&
            !feed().contains("CX-SSE-101"),"greeting failed");
        var malicious=response("resp_edit",new JSONArray().put(call(true)));
        var stopped=send(new Reply("text/plain",stream(malicious),true));
        test.awaitUi(()->posts.size()>1||!a.operator.active(),"held plan post");
        check(posts.size()==2&&posts.get(1).entered.await(10,TimeUnit.SECONDS),"held post missing");
        check(main(()->"STOP".equals(((View)field(panel,"send")).getTag().toString())),"missing explicit Stop");
        ui.click("send");
        check(posts.get(1).gate.await(5,TimeUnit.SECONDS),"stop did not cancel request");
        finish(stopped,2,1,"stop");
        check(stopped.totals().tools()==0,"late tool after stop");
        var paused=send(new Reply("text/plain",stream(malicious),true));
        test.awaitUi(()->posts.size()>2||!a.operator.active(),"held plan on pause");
        check(posts.size()==3&&posts.get(2).entered.await(10,TimeUnit.SECONDS),"missing post before pause");
        try{
            PlanBackgroundChecks.shell(test,"input keyevent KEYCODE_HOME");
            test.awaitUi(()->!a.foreground(),"Home without plan consent");
            check(posts.get(2).gate.await(5,TimeUnit.SECONDS),"background request without consent");
            test.awaitUi(()->paused.closed&&!a.operator.active(),"foreground-only request stopped");
        }finally{
            PlanBackgroundChecks.shell(test,"am start -W -n "+a.getPackageName()+"/"+StudioActivity.class.getName());
            test.awaitUi(a::foreground,"return after cancellation");
        }
        finish(paused,3,1,"background cancellation");
        check(paused.totals().tools()==0&&posts.size()==3,"late tool or automatic retry after pause");
        reject("text/html","<!doctype html><html>"+MARKER+"</html>","CX-BODY-102");
        reject("application/json",malicious.toString(),"CX-BODY-103");
        reject("application/json",obj("error",obj("message",MARKER)).toString(),"CX-BODY-104");
        reject(null,"","CX-BODY-101");
        reject("text/plain","unrecognized-"+MARKER,"CX-BODY-105");
        var error=obj("code","subscription_sharing_usage_unavailable","message",MARKER);
        reject(null,frame(obj("type","response.failed","response",obj("status","failed","error",error))),"CX-SSE-106");
        check(feed().contains("暂时无法确认 ChatGPT 账户或用量"),"plan error mapping");
        var read=response("resp_read",new JSONArray().put(obj("type","reasoning","id","rs_1","summary",new JSONArray(),
            "encrypted_content",MARKER)).put(call(false).put("namespace","functions")));
        read.getJSONObject("usage").remove("total_tokens");
        var done=response("resp_done",new JSONArray().put(obj("type","message","role","assistant","id","msg_1",
            "phase","final_answer","status","completed","content",new JSONArray().put(obj("type","output_text","text",DONE)))));
        int prior=posts.size(),catalog=catalogs.get();
        PlanBackgroundChecks.setting(test,a,panel,false,true);
        var task=send(new Reply("text/plain; charset=utf-8",stream(read),true),new Reply(null,stream(done),false));
        test.awaitUi(()->posts.size()>prior,"held read request");
        var held=posts.get(prior);
        check(held.entered.await(10,TimeUnit.SECONDS),"read request not in flight");
        var transfer=(AiRequestService.AgentTransfer)field(task,"transfer");
        test.awaitUi(()->transfer!=null&&transfer.owner!=null,"plan foreground service");
        try{
            PlanBackgroundChecks.shell(test,"input keyevent KEYCODE_HOME");
            test.awaitUi(()->!a.foreground(),"tool boundary Home");
            held.gate.countDown();
            test.awaitUi(()->task.closed&&!a.operator.active(),"background read and continuation");
            check(!a.foreground()&&posts.size()==prior+2&&task.totals().tools()==1,"background read missing or repeated");
        }finally{
            PlanBackgroundChecks.shell(test,"am start -W -n "+a.getPackageName()+"/"+StudioActivity.class.getName());
            test.awaitUi(a::foreground,"return after read");
        }
        finish(task,prior+2,2,"plain + missing MIME");
        PlanBackgroundChecks.setting(test,a,panel,true,true);
        test.checkpoint("one read and one continuation completed before return from Home");
        var usage=task.totals();
        check(catalogs.get()==catalog&&usage.tools()==1&&usage.reports()==2&&usage.input()==84&&usage.output()==16,
            "plan accounting");
        for(int i=prior;i<posts.size();i++){
            var post=posts.get(i);
            var body=new JSONObject(post.sent.toString("UTF-8"));
            var groups=body.getJSONArray("tools");
            var group=groups.getJSONObject(0);
            check("POST".equals(post.getRequestMethod())&&MODEL.equals(body.getString("model"))&&body.getBoolean("stream")
                &&!body.getBoolean("store")&&!body.has("client_metadata")&&!body.has("reasoning")
                &&groups.length()==1&&"namespace".equals(group.opt("type"))&&"functions".equals(group.opt("name"))
                &&group.getJSONArray("tools").length()>0,"public plan request");
        }
        var items=new JSONObject(posts.get(prior+1).sent.toString("UTF-8")).getJSONArray("input");
        int continuations=0,calls=0,results=0;
        for(int i=0;i<items.length();i++){
            var item=items.getJSONObject(i);
            if("reasoning".equals(item.opt("type"))&&MARKER.equals(item.opt("encrypted_content")))continuations++;
            if("function_call".equals(item.opt("type"))){
                check("functions".equals(item.opt("namespace"))&&CALL.equals(item.opt("call_id")),"plan call namespace");
                calls++;
            }
            if("function_call_output".equals(item.opt("type"))){
                var parts=item.optJSONArray("output");
                var result=new JSONObject(parts==null?item.getString("output"):parts.getJSONObject(0).getString("text"));
                check(CALL.equals(item.getString("call_id"))&&SOURCE.equals(result.getString("text")),"wrong readback");
                results++;
            }
        }
        String visible=feed();
        check(calls==1&&results==1&&continuations==1&&visible.contains(DONE)&&visible.contains("Agent · Codex · ChatGPT · "+MODEL),
            "missing tool output, continuation or receipt");
        picture();
        followUp();
        restore(old);
        // Expire only the synthetic, memory-only session. No OAuth or account UI is involved.
        main(()->{
            var editor=(EditText)field(panel,"input");
            editor.setText("private draft");
            ((CompoundButton)field(panel,"code")).setChecked(true);
            var oldFeed=field(panel,"feed");
            var oldAttachments=field(panel,"screenshot");
            panel.onPause();
            var auth=new ChatGptAuth(a);
            check(auth.temporary()&&emptyStore(a)&&auth.deleteAccount(),"fixture cleanup");
            panel.onResume();
            check(field(panel,"input")!=editor&&((EditText)field(panel,"input")).length()==0
                &&!((CompoundButton)field(panel,"code")).isChecked()
                &&field(panel,"feed")!=oldFeed&&field(panel,"screenshot")!=oldAttachments
                &&field(panel,"draft")==null&&field(panel,"retry")==null,"stale session UI");
            return null;
        });
        test.checkpoint("PASS synthetic plan UI, native worker, cancellation, rejected non-streams, public Responses, read, receipt and session reset");
    }
    private void restore(AgentDriver.Engine old)throws Exception{
        if(old!=panel.engine()){ui.click("modePicker");option("Agent · "+old.title);}
        check(a.getSharedPreferences("agent_driver",0).edit().commit(),"flush restored driver");
    }
}
