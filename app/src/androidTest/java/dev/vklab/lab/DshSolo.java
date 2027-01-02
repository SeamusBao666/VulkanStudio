package dev.vklab.lab;
import android.app.AlertDialog;
import android.os.*;
import android.widget.EditText;
import android.view.View;
import java.io.IOException;
import java.io.*;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;
import static java.nio.charset.StandardCharsets.UTF_8;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import javax.net.ssl.HttpsURLConnection;
import static dev.vklab.lab.StudioAiChecks.*;

/** Internal Android test. Real SDK, offline model transport. Counters and stack frames only. */
final class DshSolo {
    final StudioAiChecks test;
    final StudioActivity a;
    final Bundle report;
    final CodexUiChecks menus;
    final CodexPanel panel;
    final ApiVendor vendor=ApiVendor.DEEPSEEK;
    final AtomicInteger posts=new AtomicInteger(), gets=new AtomicInteger(), callbacks=new AtomicInteger();
    final AtomicLong longest=new AtomicLong();
    final Handler handler=new Handler(Looper.getMainLooper());
    final String name="Run"+Long.toHexString(SystemClock.elapsedRealtimeNanos());
    volatile boolean stop,stalled;
    volatile long since=SystemClock.elapsedRealtime();

    DshSolo(StudioAiChecks t,StudioActivity a,Bundle b)throws Exception{
        this.test=t;this.a=a;report=b;
        menus=new CodexUiChecks(t,a,vendor,true);panel=menus.panel;
    }
    void note(String code){
        if(!code.matches("[A-Za-z0-9_./~-]{1,250}"))return;
        var b=new Bundle();
        b.putString("event",(SystemClock.elapsedRealtime()-since)+"ms_"+code);
        test.sendStatus(1,b);
    }
    <T>T main(Callable<T> work)throws Exception{
        var job=new FutureTask<>(work);
        handler.post(job);
        return job.get(8,TimeUnit.SECONDS);
    }
    void monitor(){
        var guard=new Thread(()->{
            while(!stop)try{
                long before=SystemClock.elapsedRealtime();
                var ok=new CountDownLatch(1);
                handler.post(()->{
                    callbacks.incrementAndGet();
                    longest.accumulateAndGet(SystemClock.elapsedRealtime()-before,Math::max);
                    ok.countDown();
                });
                if(!ok.await(2000,TimeUnit.MILLISECONDS)){
                    note("UI_WAIT_2S");
                    for(var e:Thread.getAllStackTraces().entrySet()){
                        boolean main=e.getKey()==Looper.getMainLooper().getThread();
                        if(!main&&Arrays.stream(e.getValue()).noneMatch(f->f.getClassName().contains("DshDriver")))continue;
                        var text=new StringBuilder(main?"Main_":"Worker_").append(e.getKey().getState());
                        for(var f:e.getValue())if(f.getClassName().startsWith("dev.vklab.lab.")&&text.length()<190){
                            text.append("_").append(f.getClassName().substring("dev.vklab.lab.".length()).replace('$','_'))
                                .append(".").append(f.getMethodName().replace('$','_')).append(".").append(f.getLineNumber());
                        }
                        note(text.toString());
                    }
                    if(!ok.await(3600,TimeUnit.MILLISECONDS)){stalled=true;note("UI_BLOCKED_5600");return;}
                }
                Thread.sleep(125);
            }catch(InterruptedException exit){return;}
        },"QA92-probe");
        guard.setDaemon(true);guard.start();
    }
    static void run(StudioAiChecks test,StudioActivity a,Bundle report,String mode)throws Exception{
        check(BuildConfig.DSH_STANDALONE&&"dev.vklab.lab.cliproof".equals(a.getPackageName())&&!new ChatGptAuth(a).signedIn()&&
            Arrays.stream(ApiVendor.values()).noneMatch(v->v.ready()||ApiKeyStorage.saved(a,v)),"empty profile");
        new DshSolo(test,a,report).exercise(mode.substring("cli-proof-dsh92-".length()));
    }
    static String source(String marker){
        return "#include <stdio.h>\n#include <unistd.h>\nint main(){puts(\""+marker+"\");fflush(stdout);usleep(1450000);return 0;}\n";
    }
    String scenario;
    int previews;
    int turnIndex;String beforeRetry;
    HttpsURLConnection open(java.net.URL u)throws IOException{
        if(u.toString().equals("https://api.deepseek.com/models")){
            note("DIRECTORY");
            var list=new JSONArray();
            for(var id:vendor.ids){
                if("catalog".equals(scenario)||"wide".equals(scenario))
                    list.put(obj("id",id,"supports_tools",true,"max_output_tokens","wide".equals(scenario)?393216:32768));
                else list.put(obj("id",id,"supports_tools",true));
            }
            return new ProviderContract.Mock(u,obj("data",list).toString(),false);
        }
        if(!u.toString().equals("https://api.deepseek.com/anthropic/v1/messages"))throw new IOException("QA endpoint");
        int n=posts.incrementAndGet();
        note("POST_"+n);
        return new ProviderContract.Mock(u,"",false){
            @Override public InputStream getInputStream()throws IOException{
                try{
                    String v=sent.toString("UTF-8");
                    var body=new JSONObject(v);
                    if(!"deepseek-flash".equals(body.getString("model"))||v.contains("iVBORw0KGgo")||v.contains("data:image")||n>24)
                        throw new IOException();
                    int budget=body.getInt("max_tokens");
                    note("POST_BUDGET_"+n+"_"+budget);
                    check(budget==("catalog".equals(scenario)?32768:256000),"SDK model limit");
                    check("enabled".equals(body.getJSONObject("thinking").getString("type"))&&
                        "high".equals(body.getJSONObject("output_config").getString("effort")),"effort");
                    var rows1=body.getJSONArray("messages");
                    String first=rows1.getJSONObject(0).getJSONArray("content").getJSONObject(0).getString("text");
                    check(first.contains("mcp__vf__state")&&first.contains("op is an argument"),"exact tool guidance");
                    var parts=rows1.getJSONObject(rows1.length()-1).getJSONArray("content");
                    String lastText=parts.getJSONObject(parts.length()-1).optString("text","");
                    if(parts.getJSONObject(0).has("tool_use_id")&&parts.getJSONObject(0).getBoolean("is_error")&&
                            parts.getJSONObject(0).toString().contains("Nothing in that batch ran.")){
                        var copy=new JSONObject(body.toString());
                        var all=copy.getJSONArray("messages");
                        var calls=all.getJSONObject(all.length()-2).getJSONArray("content");
                        check(parts.length()==2&&calls.length()==3&&calls.getJSONObject(0).getString("thinking").equals("plan"),"complete batch");
                        for(int i=0;i<2;i++){
                            var r=parts.getJSONObject(i);
                            String refusal=r.getJSONArray("content").getJSONObject(0).getString("text");
                            check(r.getBoolean("is_error")&&refusal.contains("Nothing in that batch ran.")&&
                                (i==0||refusal.contains("Tool unavailable"))&&
                                calls.getJSONObject(i+1).getString("id").equals(r.getString("tool_use_id")),"error pairing");
                        }
                        all.remove(all.length()-1);all.remove(all.length()-1);
                        check(Protocol.same(ApiReply.strict(copy.toString()),ApiReply.strict(beforeRetry)),"history mismatch");
                        note("CORRECT_"+n+"_pairedText_2_thinking_true");
                    }else if(lastText.contains("Nothing in that batch ran.")){
                        var copy=new JSONObject(body.toString());
                        var all=copy.getJSONArray("messages");
                        var tail=all.getJSONObject(all.length()-1).getJSONArray("content");
                        tail.remove(tail.length()-1);
                        int cap=copy.getInt("max_tokens");
                        check(Protocol.same(ApiReply.strict(copy.toString()),ApiReply.strict(beforeRetry)),"prior history changed");
                        note("CORRECT_"+n+"_cap_"+cap+"_sameHistory_true");
                    }else{
                        beforeRetry=v;
                    }
                    if(n>1){
                        var rows=body.getJSONArray("messages");
                        String last=rows.getJSONObject(rows.length()-1).toString();
                        boolean preview=last.contains("imageAttached")||last.contains("preview")||last.contains("width")||last.contains("localOnly");
                        if(preview)previews++;
                        if(scenario.equals("wide")&&n==7){
                            check(!last.contains("Error: ")&&main(()->"ok".equals(a.report().optString("status"))&&
                                "build".equals(a.report().optString("operation"))),"build receipt");
                            note("BUILD_receipt_success");
                        }
                        if(scenario.equals("project"))note("PROJECT_"+(n-1)+"_PixelDog_"+last.contains("PixelDog")+"_ok_"+!last.contains("Error: ")+"_error_"+last.contains("error")+"_success_"+last.contains("success"));
                        if(scenario.equals("bad"))note("BROWSER_"+(n-1)+"_enum_"+last.contains("枚举")+"_receipt_"+last.contains("browser_open"));
                        note("REPLY_"+(n-1)+"_meta_"+preview+"_bytes_"+last.length()+"_localStart_"+last.contains("localStart")+"_error_"+last.contains("Error: "));
                    }
                    return new ByteArrayInputStream(sse(n).getBytes(UTF_8));
                }catch(Exception e){note("FIXTURE_"+e.getClass().getSimpleName());throw new IOException("fixture",e);}
            }
        };
    }
    String frame(String type,JSONObject data)throws Exception{
        return "event: "+type+"\ndata: "+data.put("type",type)+"\n\n";
    }
    String block(int i,JSONObject start,JSONObject delta)throws Exception{
        return frame("content_block_start",obj("index",i,"content_block",start))+
            frame("content_block_delta",obj("index",i,"delta",delta))+frame("content_block_stop",obj("index",i));
    }
    private static String largeSource(){
        var file=new StringBuilder("// 像素小狗\n");
        for(int i=0;i<5400;i++)file.append("// tile ").append(i).append(" = ").append((i*31)%997).append(" 色\n");
        return file.append("int main(){return 0;} // split-point\n").toString();
    }
    private String longWrite(String start,int n)throws Exception{
        String raw=obj("path","main.cpp","text",largeSource()).toString();
        var stream=new StringBuilder(start);
        stream.append(block(0,obj("type","thinking","thinking",""),obj("type","thinking_delta","thinking","plan")));
        stream.append(frame("content_block_start",obj("index",1,"content_block",obj("type","tool_use","id","call"+n,
            "name","mcp__vf__write","input",obj()))));
        int chunks=0;
        for(int i=0;i<raw.length();i+=32){
            stream.append(frame("content_block_delta",obj("index",1,"delta",obj("type","input_json_delta",
                "partial_json",raw.substring(i,Math.min(i+32,raw.length()))))));
            chunks++;
        }
        stream.append(frame("content_block_stop",obj("index",1)));
        stream.append(frame("message_delta",obj("delta",obj("stop_reason","tool_use"),"usage",
            obj("output_tokens",57344,"output_tokens_details",obj("thinking_tokens",96)))));
        stream.append(frame("message_stop",obj()));
        String out=stream.toString();
        note("LARGE_args_"+raw.length()+"_utf8_"+raw.getBytes(UTF_8).length+"_chunks_"+chunks+"_sse_"+out.getBytes(UTF_8).length);
        check(raw.length()>100000&&chunks>3000,"long arguments");
        return out;
    }
    String sse(int n)throws Exception{
        String tool=null;JSONObject args=obj();
        switch(scenario){
            case "wide"->{
                if(n==1)tool="state";
                if(n==5){tool="edit";args=obj("path","main.cpp","old","return 0;} // split-point","text","return 7;} // checked");}
                if(n==6)tool="build";
            }
            case "continue"->{
                if(turnIndex==1){
                    if(n==1){tool="workspace";args=obj("op","new","name",name+"Dog");}
                    if(n==2)tool="state";
                }else{
                    if(n==1)tool="state";
                    if(turnIndex==2&&n==3){tool="write";args=obj("path","main.cpp","text","// 像素小狗\nint main(){return 0;}\n");}
                    if(turnIndex==2&&n==4)tool="build";
                }
            }
            case "draft"->{
                if(n==1)tool="state";
                if(n==4){tool="write";args=obj("path","main.cpp","text","// 像素小狗\nint main(){return 0;}\n");}
            }
            case "cancelrepair"->{
                if(n==1)tool="state";
                if(n==3)Thread.sleep(5000);
            }
            case "longrepair","long","cancel"->{
                if(n==1){tool="run";args=obj("capture",1);}
                else if(n<=11){Thread.sleep(10500);tool="runtime";args=obj("op",n%3==0?"execution_status":"frame");}
            }
            case "quick","repeat","cover","sleep","cold","catalog","reopen","drop"->{
                if(n==1){tool="state";args=obj();}
                if(n==2&&scenario.equals("drop")){note("DROP_READY");Thread.sleep(4000);}
                if(n==2&&scenario.equals("cover"))Thread.sleep(4000);
                if(n==2&&scenario.equals("sleep"))Thread.sleep(13500);
            }
            case "project","reject"->{
                if(n==1){tool="workspace";args=obj("op","new","name",scenario.equals("reject")?"PixelDogRecheck":"PixelDog");}
                if(n==2){tool=scenario.equals("reject")?"never_advertised_qa":"state";args=obj();}
                if(n==3){tool="write";args=obj("path","main.cpp","text","// 像素小狗\nint main(){return 0;}\n");}
                if(n==4){tool="build";args=obj();}
            }
            case "browser","manual","bad"->{
                if(n==1){tool="runtime";args=obj("op","execution_status");}
                if(n==2){tool="browser";args=scenario.equals("bad")?obj("op","open"):obj("op","browser_open");}
                if(n==3&&scenario.equals("bad")){tool="browser";args=obj("op","browser_open");}
            }
            case "probe"->{if(n==1){tool="run";args=obj("capture",1);}else if(n==2){tool="runtime";args=obj("op","frame");}}
            default->throw new IOException();
        }
        var msg=obj("type","message","role","assistant","content",new JSONArray(),"id","msg"+n,
            "model","deepseek-flash","usage",obj("input_tokens",11,"cache_read_input_tokens",7,"cache_creation_input_tokens",1));
        String start=frame("message_start",obj("message",msg));
        if(scenario.equals("wide")&&n==2)return longWrite(start,n);
        boolean limit=scenario.equals("wide")&&n==3||scenario.equals("continue")&&turnIndex==1&&n>=3||scenario.equals("longrepair")&&n==12||
            (scenario.equals("cancelrepair")||scenario.equals("draft"))&&n==2;
        boolean unknown=scenario.equals("wide")&&n==4||scenario.equals("continue")&&(turnIndex==2&&n==2||turnIndex==3&&n>=2)||
            scenario.equals("longrepair")&&n==13||(scenario.equals("reject")||scenario.equals("draft"))&&n==3;
        if(limit||unknown){
            // This complete but withheld write must not run, even with a second, incomplete call.
            String write=block(0,obj("type","thinking","thinking",""),obj("type","thinking_delta","thinking","plan"))+
                block(1,obj("type","tool_use","id","discard"+n,"name","mcp__vf__write","input",obj()),
                obj("type","input_json_delta","partial_json",obj("path","qa93-unsafe.cpp","text","forbidden").toString()));
            String invalid=block(2,obj("type","tool_use","id","bad"+n,"name",limit?"mcp__vf__write":"write","input",obj()),
                obj("type","input_json_delta","partial_json",limit?"{":"{}"));
            note("WITHHOLD_"+n+(limit?"_limit":"_unknown"));
            return start+write+invalid+frame("message_delta",obj("delta",obj("stop_reason",limit?"max_tokens":"tool_use"),
                "usage",obj("output_tokens",limit?256000:3,"output_tokens_details",obj("thinking_tokens",limit?255988:1))))+frame("message_stop",obj());
        }
        String result=tool==null?block(0,obj("type","text","text",""),obj("type","text_delta","text","QA92-DONE")):
            block(0,obj("type","thinking","thinking",""),obj("type","thinking_delta","thinking","plan"))+
            block(1,obj("type","tool_use","id","call"+n,"name","mcp__vf__"+tool,"input",obj()),obj("type","input_json_delta","partial_json",args.toString()));
        note("SSE_"+n+"_"+(tool==null?"final":tool));
        return start+result+frame("message_delta",obj("delta",obj("stop_reason",tool==null?"end_turn":"tool_use"),"usage",obj("output_tokens",3)))+frame("message_stop",obj());
    }
    enum Setup { MISSING, FIRST, READY }
    // Selecting an engine never opens a component or presents the setup dialog.
    static Setup checkSetup(StudioActivity a)throws Exception{
        var installed=RuntimeManager.installed(a,"dsh");
        var dialog=setup();
        check((dialog==null||!dialog.isShowing())&&!a.operator.active()&&a.foreground(),"passive DSH selection");
        if(installed.code()==0){
            check(!DshSetup.ready(a),"absent DSH ready");
            return Setup.MISSING;
        }
        check(installed.trusted()&&installed.enabled()&&installed.uid()!=android.os.Process.myUid()&&
              DshRoute.bundled(installed.code(),ApiVendor.selected)&&DshSetup.ready(a),"verified DSH component");
        var info=a.getPackageManager().getApplicationInfo(installed.packageName(),0);
        return (info.flags&android.content.pm.ApplicationInfo.FLAG_STOPPED)!=0?Setup.FIRST:Setup.READY;
    }
    static AlertDialog setup()throws Exception{
        var f=DshSetup.class.getDeclaredField("visible");f.setAccessible(true);
        return (AlertDialog)((java.lang.ref.WeakReference<?>)f.get(null)).get();
    }
    void exercise(String mode)throws Exception{
        if(mode.equals("retained")){
            var kept=Project.load(a,Project.key("PixelDog"));
            check(kept!=null&&kept.files.get("main.cpp").contains("像素小狗")&&
                kept.files.get("main.cpp").contains("int main(){return 0;}"),"retained project");
            check(main(()->RuntimeManager.installed(a,"dsh").code()==0),"component absent");
            note("RETAINED_1");return;
        }
        boolean disconnected=mode.equals("offline");
        scenario=disconnected?"project":mode;
        var provider=CodexPanel.class.getDeclaredField("builtin");provider.setAccessible(true);
        var login=CodexPanel.class.getDeclaredMethod("keyChanged",ApiVendor.class,String.class);login.setAccessible(true);
        monitor();
        note("ENTER");
        Object saved=null;
        // The model service is an in-process fixture. Only that provider's availability signal
        // is mocked. The device and Runtime have no default network or model credentials.
        var connectivity=a.getSystemService(android.net.ConnectivityManager.class);
        var online=AiRequestService.class.getDeclaredField("online");
        online.setAccessible(true);
        Object policy=online.get(null);
        try{
            if(disconnected){
                check(connectivity.getActiveNetwork()==null,"device must be offline");
                note("NO_NETWORK_START");
                online.set(null,(java.util.function.Predicate<android.content.Context>)app->true);
            }
            main(()->{
                // Component management requires a clean workspace. The missing-component case must not dispatch.
                var project=scenario.equals("missing")
                    ?new Project(a.getString(R.string.untitled)+" "+SystemClock.elapsedRealtime(),"cpp",Map.of(Project.ENTRY,"")).check()
                    :Project.sample(a,"ondevice/triangle",name).check();
                check(!a.getFileStreamPath(project.key()).exists(),"fresh");
                a.loadDraft(project);a.ai();return null;
            });
            test.waitForIdleSync();
            menus.ui.click("modePicker");menus.option("Agent · ADK");
            if(ApiVendor.selected!=vendor){menus.ui.click("builtinTab");menus.option(vendor.title);}
            test.waitForIdleSync();
            check(ApiVendor.selected==vendor&&!vendor.ready(),"account");
            note("LOCAL_FIXTURE");
            var before=(AiMenus.Provider)provider.get(panel);
            saved=before;
            main(()->{
                provider.set(panel,new AiMenus.Provider(before.name(),events->new ApiProvider(vendor,events,this::open),
                        ()->{throw new AssertionError("settings");}));
                vendor.configure("offline-test-"+UUID.randomUUID());login.invoke(panel,vendor,"");return null;
            });
            long deadline=SystemClock.elapsedRealtime()+26000;
            while(!main(()->vendor.cached()&&!panel.choices().model().slug().isEmpty())
                 &&!main(()->(boolean)field(panel,"directoryFailed"))&&SystemClock.elapsedRealtime()<deadline)Thread.sleep(120);
            note("LISTED_"+vendor.listed("deepseek-flash"));
            check(vendor.cached()&&vendor.listed("deepseek-flash"),"directory");
            test.waitForIdleSync();
            String draft="请查看当前工程状态。";
            var input=main(()->(EditText)field(panel,"input"));
            main(()->{input.setText(draft);return null;});
            Setup state=main(()->checkSetup(a));
            if(scenario.equals("missing")&&!RuntimePeer.available(a)){
                var choice=main(panel::choices);
                menus.ui.click("modePicker");menus.option("Agent · Codex");
                check(main(()->a.hasWindowFocus()&&!a.components.visible()&&!a.operator.active()&&
                      panel.choices().model().equals(choice.model())&&draft.contentEquals(input.getText())),"missing Codex selection");
                menus.ui.click("send");
                test.awaitUi(a.components::visible,"missing Codex guidance");
                main(()->{
                    var window=(AlertDialog)field(a.components,"dialog");
                    check(CodexUiChecks.text(window.getWindow().getDecorView()).contains(a.getString(R.string.runtime_missing))&&
                          posts.get()==0&&!a.operator.active()&&draft.contentEquals(input.getText()),"missing Codex draft");
                    window.dismiss();return null;
                });
                test.awaitUi(a::hasWindowFocus,"dismiss Codex guidance");
                note("CODEX_MISSING_no_dispatch");
            }
            menus.selectHarness();
            check(main(()->checkSetup(a)==state&&posts.get()==0&&draft.contentEquals(input.getText())),"selection changed state or draft");
            report.putString("dshSetup",state.name());
            report.putBoolean("threeAgentMenu",true);
            if(scenario.equals("missing")){
                check(state==Setup.MISSING&&main(()->!a.atRisk()&&a.updateIdle()&&"idle".equals(a.updates.stage())&&!LocalModel.busy()),
                      "component manager requires a clean, idle workspace without DSH");
                var send=main(()->(View)field(panel,"send"));
                test.awaitUi(()->send.isShown()&&send.isEnabled()&&"SEND".equals(String.valueOf(send.getTag())),"missing send");
                menus.ui.click("send");
                test.awaitUi(()->!a.hasWindowFocus(),"missing component guidance");
                main(()->{
                    var dialog=setup();
                    check(dialog!=null&&dialog.isShowing()&&!a.operator.active()&&posts.get()==0&&
                          draft.contentEquals(input.getText()),"missing component must retain unsent draft");
                    var action=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
                    var message=CodexUiChecks.text(dialog.getWindow().getDecorView());
                    check(action.isShown()&&action.isEnabled()&&a.getString(R.string.manage_components).contentEquals(action.getText())&&
                        message.contains(a.getString(R.string.dsh_component_required))&&!message.contains("Termux")&&
                        action.performClick(),"open component inventory");
                    return null;
                });
                test.awaitUi(a.components::visible,"management from DSH");
                main(()->{
                    check(posts.get()==0&&!a.operator.active()&&RuntimeManager.installed(a,"dsh").code()==0,
                        "no account request, install or send");
                    ComponentManagerChecks.dismissInventory(a);
                    return null;
                });
                test.awaitUi(a::hasWindowFocus,"back from components");
                check(main(()->draft.contentEquals(input.getText())&&panel.engine()==AgentDriver.Engine.DSH&&
                    checkSetup(a)==Setup.MISSING&&posts.get()==0),"draft after component inventory");
                note("MISSING_no_dispatch");return;
            }
            check(state!=Setup.MISSING,"install signed DSH before exercising this mode");
            check(!scenario.equals("cold")||state==Setup.FIRST,"cold requires a stopped component");
            check(!scenario.equals("reopen")||state==Setup.READY,"reopen requires an activated component");
            note("FIRST_"+(state==Setup.FIRST));
            menus.ui.click("modelPicker");menus.choose("deepseek-flash");
            if(main(()->field(panel,"popup") instanceof AlertDialog d&&d.isShowing()))menus.choose("(high)");
            check(main(()->panel.choices().model().slug().equals("deepseek-flash")&&panel.choices().model().effort().equals("high")),"picker");
            var approval=scenario.equals("manual")?Approval.MANUAL:Approval.AUTO; if(main(()->a.approvalMode()!=approval))menus.ui.chooseApproval(approval);
            var history=(AiHistory)field(panel,"history");
            history.enabled(true);
            note("PICKED_flash_high");
            turn(1);
            if(scenario.equals("continue")){
                for(int k=2;k<=4;k++){Thread.sleep(700);posts.set(0);turn(k);}
                var after=main(()->a.current().copy());
                check(after.name.equals(name+"Dog")&&after.files.get("main.cpp").contains("像素小狗"),"edit retained");
                note("RESUMED_edit_retained");
            }
            if(scenario.equals("repeat")){
                menus.ui.click("modePicker");menus.option("Agent · ADK");
                test.waitForIdleSync();
                menus.selectHarness();
                check(main(()->checkSetup(a)==Setup.READY&&panel.choices().model().slug().equals("deepseek-flash")&&
                    panel.choices().model().effort().equals("high")&&posts.get()==2),"passive re-selection");
                for(int k=2;k<=3;k++){Thread.sleep(700);posts.set(0);turn(k);}
            }
            if(scenario.equals("project"))note("PROJECT_CLOSED_"+main(()->a.current().name.equals("PixelDog")));
            if(disconnected){
                check(connectivity.getActiveNetwork()==null,"network changed");
                note("NO_NETWORK_END");
                var after=main(()->a.current().copy());
                check(after.name.equals("PixelDog")&&after.files.get("main.cpp").contains("像素小狗"),"source changed");
                if(!a.getFileStreamPath(after.key()).exists())after.save(a);
                check(after.sameContents(Project.load(a,after.key())),"saved");
                note("PERSISTED_1");
            }
            note("COMPLETED");
        }finally{
            if(disconnected)online.set(null,policy);
            stop=true;
            if(vendor.ready())vendor.configure(null);
            if(saved!=null)provider.set(panel,saved);
            note("CLEAN_"+(!vendor.ready()&&!ApiKeyStorage.saved(a,vendor))+"_callbacks_"+callbacks.get()+"_maxMs_"+longest.get());
            if(!stalled&&main(a.operator::active))main(()->{a.operator.interrupt("QA stop");return null;});
        }
    }
    void turn(int index)throws Exception{
        turnIndex=index;
        String prompt=index>1?"继续":Set.of("project","reject","continue").contains(scenario)?"新建工程，写个卡通像素小狗":Set.of("browser","bad","manual").contains(scenario)?"打开内置浏览器":"编译并运行当前工程，测试并多次查看运行画面。";

        int start=posts.get();
        test.awaitUi(()->a.hasWindowFocus()&&a.foreground()&&!a.operator.active(),"send window");
        main(()->{
            var input=(EditText)field(panel,"input");
            if(scenario.equals("continue")&&index==2){
                var button=(View)field(field(panel,"feed"),"resume");
                check(button!=null&&button.isShown()&&button.performClick(),"resume button");
                check(input.getText().toString().contains(a.getString(R.string.ui_resume_the_interrupted_task_check_current))&&!a.operator.active(),"draft");
                note("RESUME_DRAFT_only");
            }else input.setText(prompt);
            return null;
        });
        var send=main(()->(View)field(panel,"send"));
        test.awaitUi(()->send.isShown()&&send.isEnabled()&&"SEND".equals(String.valueOf(send.getTag())),"send button");
        test.waitForIdleSync();
        boolean activation=main(()->checkSetup(a)==Setup.FIRST);
        int epoch=main(()->(int)field(a,"foregroundEpoch"));
        if(scenario.equals("cold")||scenario.equals("repeat")){
            check(main(()->prompt.contentEquals(((EditText)field(panel,"input")).getText())&&posts.get()==0&&
                (!activation||index==1)),"single unsent prompt");
        }
        if(scenario.equals("draft")){
            main(()->{
                var f=CodexPanel.class.getDeclaredField("builtin");f.setAccessible(true);
                var before=(AiMenus.Provider)f.get(panel);
                var generation=vendor.generation();
                var opened=new AtomicBoolean();
                try{
                    f.set(panel,new AiMenus.Provider(before.name(),events->{
                        opened.set(true);throw new IllegalStateException("fixture session unavailable");
                    },()->{throw new AssertionError("settings");}));
                    check(send.performClick()&&opened.get()&&!a.operator.active()&&posts.get()==0,"open failed");
                    check(((EditText)field(panel,"input")).getText().toString().equals(prompt)&&
                        panel.engine()==AgentDriver.Engine.DSH&&vendor.generation()==generation,"retained draft");
                    note("DRAFT_failedInit_unsent_retained");
                }finally{f.set(panel,before);}
                return null;
            });
            test.waitForIdleSync();
        }
        long begin=SystemClock.elapsedRealtime();
        var task=main(()->{
            check(a.foreground()&&panel.engine()==AgentDriver.Engine.DSH&&ApiVendor.selected==vendor&&
                panel.choices().model().slug().equals("deepseek-flash")&&panel.choices().model().effort().equals("high"),"mode");
            note("READY_"+DshSetup.ready(a)+"_focus_"+a.hasWindowFocus());
            check(send.performClick(),"click");
            note("ACTIVE_"+a.operator.active());
            check(a.operator.active(),"active");
            return (StudioOperator.ProviderTask)field(field(a.operator,"current"),"modelTask");
        });
        var d=(DshDriver)field(task,"driver");
        note("SEND_"+index);
        if(activation){
            // onPause increments this counter. The 400ms activity can finish between polls.
            long until=SystemClock.elapsedRealtime()+8000;
            while(main(()->(int)field(a,"foregroundEpoch")==epoch)&&SystemClock.elapsedRealtime()<until)Thread.sleep(60);
            check(main(()->(int)field(a,"foregroundEpoch")>epoch),"component activation after send");
            test.awaitUi(()->a.foreground()&&a.hasWindowFocus()&&!DshSetup.firstUse(a),"activation complete");
            note("VISIBLE_OPEN_after_send");
        }
        boolean fg=true;
        String prev="";boolean approved=false,covered=false;long last=begin;
        while(!stalled&&main(a.operator::active)&&SystemClock.elapsedRealtime()-begin<162000){
            fg&=main(a::foreground);
            if(main(()->a.operator.active()&&field(field(a.operator,"current"),"confirmation")!=null)){
                note("NEEDS_USER");
                if(approved||!scenario.equals("manual"))break;
                main(()->{
                    var d1=(AlertDialog)field(field(a.operator,"current"),"confirmation");
                    var msg=(android.widget.TextView)d1.findViewById(android.R.id.message);
                    check(a.foreground()&&a.approvalMode()==Approval.MANUAL&&msg.getText().toString().startsWith("打开内置浏览器窗口"),"fixture only");
                    check(d1.getButton(AlertDialog.BUTTON_POSITIVE).performClick(),"blank window only");return null;
                });
                approved=true;
            }
            if(!covered&&posts.get()==2&&(scenario.equals("cover")||scenario.equals("sleep"))&&main(a.operator::backgroundTransfer)){
                covered=true;
                if(scenario.equals("cover"))main(()->{a.startActivity(new android.content.Intent().setClassName(a,"dev.vklab.lab.CliCurtain"));return null;});
                note("BG_READY");
            }
            if(scenario.equals("cancel")&&posts.get()>=2||scenario.equals("cancelrepair")&&posts.get()>=3){
                menus.ui.click("send");note("CANCEL");Thread.sleep(600);break;
            }
            if(SystemClock.elapsedRealtime()-last>3000){
                var step=field(d,"step");String label=step==null?"":String.valueOf(field(step,"name"));
                note("PULSE_"+(label.contains("核对回执")?"MCP":label.contains("模型")?"MODEL":"OTHER")+"_frames_"+field(d,"lastFrame")+"_fg_"+fg);
                last=SystemClock.elapsedRealtime();
            }
            String now="turn_"+index+"_verified_"+d.verified()+"_posts_"+(posts.get()-start)+"_tools_"+task.totals().tools();
            if(!now.equals(prev)){note(now);prev=now;}
            Thread.sleep(130);
        }
        check(!stalled&&!main(a.operator::active),"incomplete");
        boolean reply=Boolean.TRUE.equals(field(d,"succeeded"));
        note("STATS_local_"+field(d,"local")+"_written_"+field(d,"written")+"_confirmed_"+field(d,"confirmed"));
        if(!reply){
            var v=d.interruption();
            note("PHASE_"+(v.contains("独立")?"BINDER":v.contains("SDK 启动")?"BOOT":v.contains("内存")?"INIT":"OTHER"));
            note("CATEGORY_"+(v.contains("已变化")?"CHANGED":v.contains("检查")?"CHECK":v.contains("身份")?"IDENTITY":v.contains("回执")?"RECEIPT":"OTHER"));
        }
        boolean finalText=main(()->CodexUiChecks.text(((ChatFeed)field(panel,"feed")).view).contains("QA92-DONE"));
        note("END_fg_"+fg+"_verified_"+d.verified()+"_tools_"+task.totals().tools()+"_sdk_"+reply+"_feed_"+finalText+"_previews_"+previews+"_manual_"+approved+"_ms_"+(SystemClock.elapsedRealtime()-begin));
        if(!reply){
            String feed=main(()->CodexUiChecks.text(((ChatFeed)field(panel,"feed")).view));
            note(feed.contains("身份")?"IDENTITY":feed.contains("连接")?"CONNECT":feed.contains("超时")?"TIMEOUT":"OTHER");
        }
        if(scenario.equals("drop")){
            check(!reply&&!finalText&&posts.get()==2&&task.totals().tools()==1,"expected disconnection");
            menus.checkReconnect("dsh");
            check(posts.get()==2&&task.totals().tools()==1,"replayed a disconnected tool");
            note("RECONNECTED_no_replay");return;
        }
        int withheld=(int)field(d,"withheld");
        check(main(()->!a.current().files.containsKey("qa93-unsafe.cpp")),"withheld operation executed");
        note("WITHHELD_"+withheld+"_noSideEffect");
        if(reply){
            int returned=(int)field(d,"local"),sent=(int)field(d,"written"),confirmed=(int)field(d,"confirmed");
            check(returned==sent&&sent==confirmed&&confirmed>0&&d.verified()+withheld==posts.get(),"ack");
            if(scenario.equals("longrepair"))check(confirmed==11&&previews>=7&&posts.get()==14&&withheld==2,"long recovery");
            if(scenario.equals("long"))check(confirmed==11&&previews>=7&&posts.get()==12,"long");
            if(scenario.equals("repeat")||scenario.equals("cold")){
                check(returned==1&&confirmed==1&&posts.get()==2&&task.totals().tools()==1&&
                    main(()->checkSetup(a)==Setup.READY&&(int)field(a,"foregroundEpoch")==epoch+(activation?1:0)&&
                    panel.engine()==AgentDriver.Engine.DSH&&
                    ApiVendor.selected==vendor&&panel.choices().model().slug().equals("deepseek-flash")&&
                    panel.choices().model().effort().equals("high")&&((EditText)field(panel,"input")).length()==0),
                    "one send, one tool, no replay, selection retained");
                note("ONCE_"+index+"_activation_"+activation);
            }
        }
        if(scenario.equals("cover")||scenario.equals("sleep")){
            check(covered&&!fg&&main(a::foreground)&&reply&&finalText,"resume");
        }else if(scenario.equals("continue")){
            int completed=(int)field(d,"confirmed");
            switch(index){
                case 1->check(!reply&&withheld==2&&completed==2&&posts.get()==4&&d.interruption().contains("长度上限"),"bounded limit");
                case 2->check(reply&&withheld==1&&completed==3&&posts.get()==5&&finalText,"resume correction");
                case 3->check(!reply&&withheld==2&&completed==1&&posts.get()==3&&d.interruption().contains("未提供的工具"),"bounded unknown");
                case 4->check(reply&&withheld==0&&completed==1&&posts.get()==2&&finalText,"ordinary send");
            }
        }else if(scenario.equals("wide")){
            String actual=main(()->a.current().files.get("main.cpp"));
            check(actual.equals(largeSource().replace("return 0;} // split-point","return 7;} // checked")),"write and anchored edit");
            check(reply&&finalText&&withheld==2&&posts.get()==7&&(int)field(d,"confirmed")==4&&
                task.totals().reports()==7&&task.totals().output()==313359,"long receipt");
            note("LARGE_write_57344_edit_verified_build_4_4_4");
        }else if(scenario.equals("draft")){
            var totals=task.totals();
            check(reply&&finalText&&totals.tools()==2&&withheld==2&&totals.posts()==5&&totals.reports()==5&&totals.output()==256012,"accounting");
            note("USAGE_posts_5_reports_5_output_256012");
        }else if(scenario.equals("cancelrepair")){
            check(!reply&&!finalText&&posts.get()==3&&withheld==1&&(int)field(d,"confirmed")==1,"retry cancelled");
        }else if(scenario.equals("reject")){
            String feed=main(()->CodexUiChecks.text(((ChatFeed)field(panel,"feed")).view));
            boolean denied=feed.contains("本轮未提供的工具");
            boolean safe=feed.contains("复制脱敏状态")&&!feed.contains("never_advertised_qa");
            boolean counters=feed.contains("已写出 1")&&feed.contains("SDK 确认 1")&&feed.contains("已核验 1");
            note("DENIAL_"+denied+"_safe_"+safe+"_counters_"+counters);
            check(!reply&&denied&&safe&&counters&&posts.get()==3&&task.totals().tools()==1,"rejected");
        }else if(scenario.equals("cancel"))check(!reply&&!finalText&&posts.get()==2,"cancelled");
        else check(fg&&reply&&finalText&&task.totals().tools()>0,"turn");
    }
}
