package dev.vklab.lab;

import android.app.appfunctions.*;
import android.content.*;
import android.os.*;
import java.io.*;
import java.net.*;
import java.util.concurrent.*;
import org.json.*;
import static dev.vklab.lab.StudioAiChecks.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Test APK only. Never run against a user device. */
final class LinkChecks {
    private final StudioAiChecks test;
    private StudioActivity a;
    private Assistant assistant;
    LinkChecks(StudioAiChecks test)throws Exception{
        this.test=test;
        Context ctx=test.getTargetContext();
        boolean target=java.util.Set.of("dev.vklab.lab","dev.vklab.lab.spatial").contains(ctx.getPackageName())||
            test.gitBoundaries&&"dev.vklab.lab.atoms.preview".equals(ctx.getPackageName())||
            "dev.vklab.lab.review.dec28".equals(ctx.getPackageName())&&Build.MODEL.startsWith("sdk_gphone");
        if("dev.vklab.lab.drivers.lab30".equals(ctx.getPackageName())){
            target=java.util.Set.of("ranchu","goldfish").contains(Build.HARDWARE)&&
                !ChatGptAuth.authorizing()&&java.util.Arrays.stream(ApiVendor.values()).noneMatch(v->v.ready()||ApiKeyStorage.saved(ctx,v));
        }
        check(target&&"x86_64".equals(Build.SUPPORTED_ABIS[0])&&
            (Build.FINGERPRINT.contains("generic")||Build.MODEL.contains("sdk_gphone")||Build.PRODUCT.equals("gms_sdk_xr64_x86_64")),"AVD only");
        check(!new ChatGptAuth(ctx).signedIn(),"requires signed out");
        a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        test.waitForIdleSync();
        assistant=(Assistant)field(a,"assistant");
    }

    void boundaries()throws Exception{new BoundaryChecks(test,a).run();}
    // No pairing or grants. Verify the actual editor gate and cancel both platform requests.
    void gitBoundaries()throws Exception{
        try(var driver=AgentDriver.open()){
            check(a.approvalMode()==Approval.MANUAL&&!assistant.connected(),"requires fresh, signed-out AVD");
            test.awaitUi(a::hasWindowFocus,"editor");
            for(String op:java.util.List.of("git_status","git_init","git_log","git_branches","open_git","web_fetch","web_search","library_import")){
                var reply=new LocalBridge.Pending(new Handler(Looper.getMainLooper()),this,()->true);
                try{
                    var command=Protocol.obj("command",Protocol.obj("action",op).toString());
                    check(reply.post(assistant::control,"operate",command),"MCP command");
                    var result=reply.resolve(reply.value.get(5,TimeUnit.SECONDS),false);
                    check(result.code==422&&!a.gitVisible(),"unpaired MCP accepted "+op);
                }finally{reply.finish();}
            }
            var manager=a.getSystemService(AppFunctionManager.class);
            for(String name:java.util.List.of("gitStatus","gitInit","gitBranches","gitLog","openGit")){
                var request=new ExecuteAppFunctionRequest.Builder(a.getPackageName(),StudioFunctions.PREFIX+name).build();
                var signal=new CancellationSignal();
                var result=new CompletableFuture<Integer>();
                manager.executeAppFunction(request,Runnable::run,signal,new OutcomeReceiver<>(){
                    public void onResult(ExecuteAppFunctionResponse r){result.complete(0);}
                    public void onError(AppFunctionException e){result.complete(e.getErrorCode());}
                });
                test.awaitUi(()->!a.hasWindowFocus()||result.isDone(),"function confirmation");
                check(!result.isDone()&&!a.gitVisible(),"Git function before consent");
                test.runOnMainSync(()->{
                    var consent=a.approvals.pending(StudioFunctions.class);
                    check(consent!=null,"missing AppFunctions consent");
                    check(CaptureChecks.protectedWindow(consent.getWindow())&&!CaptureChecks.protectedWindow(a.getWindow()),"scoped platform grant");
                });
                signal.cancel();
                test.awaitUi(a::hasWindowFocus,"function dismissed on cancel");
                check(!a.gitVisible()&&a.approvalMode()==Approval.MANUAL&&result.getNow(-1)!=0,"canceled Git function");
            }
            WebProjectChecks.boundaries(test,a);
        }finally{test.runOnMainSync(a::finish);}
    }
    void functions()throws Exception{
        // Use the same top bar as the external MCP client. The stored mode
        // may be AUTO on a fresh image or after an earlier caller.
        test.runOnMainSync(a::ai);
        test.waitForIdleSync();
        choose(Approval.MANUAL);
        test.runOnMainSync(a::codePage);
        test.waitForIdleSync();
        check(a.approvalMode()==Approval.MANUAL,"AppFunctions manual baseline");
        check(StudioFunctions.guide(a.getPackageName()).startsWith(SharePrompt.INTRO),"AppFunctions guide");
        var manager=a.getSystemService(AppFunctionManager.class);
        check(manager!=null,"no AppFunctionManager");
        var request=new ExecuteAppFunctionRequest.Builder(a.getPackageName(),StudioFunctions.STATE).build();
        for(int step=0;step<3;step++){
            CompletableFuture<String> result=new CompletableFuture<>();
            CancellationSignal signal=new CancellationSignal();
            manager.executeAppFunction(request,Runnable::run,signal,new OutcomeReceiver<>(){
                public void onResult(ExecuteAppFunctionResponse r){
                    result.complete(r.getResultDocument().getPropertyString(ExecuteAppFunctionResponse.PROPERTY_RETURN_VALUE));
                }
                public void onError(AppFunctionException e){result.complete("error "+e.getErrorCode());}
            });
            Thread.sleep(500);
            check(!result.isDone(),"function before consent "+result.getNow(""));
            if(step==2){
                test.uiScreen("function");
                test.press("允许本次前台");
                var state=new JSONObject(result.get(5,TimeUnit.SECONDS));
                check(state.getString("environment").equals(SharePrompt.INTRO)&&state.has("spatialAvailable")&&state.has("vrAvailable"),"AppFunctions environment");
                test.checkpoint("AppFunctionManager state returned after foreground consent");
                check(state.has("name")&&state.has("active")&&!state.has("source")&&!state.getBoolean("runAllowed"),"unsafe state");
            }else if(step==1){
                test.press("拒绝");
                check(result.get(5,TimeUnit.SECONDS).equals("error "+AppFunctionException.ERROR_DENIED),"denial");
            }else{
                signal.cancel();
                test.waitForIdleSync();
                Thread.sleep(400);
                test.awaitUi(()->{
                    var window=test.getUiAutomation().getRootInActiveWindow();
                    return window!=null&&window.findAccessibilityNodeInfosByText("允许本次前台").isEmpty();
                },"cancel");
            }
        }
        test.runOnMainSync(()->{a.example("ondevice/triangle","测试工程","");a.ai();});
        test.press("外置 AI");test.press("AppFunctions");
        test.uiScreen("functions-page");
        test.press("复制接口说明");
        var list=invoke("listFiles",null,true,true);
        test.removeRunTask(a,SpatialContainerActivity.class);
        check(invoke("state",null,false).has("active"),"grouped state");
        check(invoke("diagnostics",null,false).has("log"),"grouped diagnostics");
        check(list.getJSONArray("paths").toString().contains("main.cpp"),"list");
        var file=new android.app.appsearch.GenericDocument.Builder<>("","","params").setPropertyString("path","main.cpp").build();
        String source=invoke("readFile",file,false).getString("text");
        check(!source.isEmpty(),"empty source");
        var edit=new android.app.appsearch.GenericDocument.Builder<>("","","params").setPropertyString("path","main.cpp")
            .setPropertyString("old",source.substring(0,Math.min(600,source.length())))
            .setPropertyString("text","// function edit\n"+source.substring(0,Math.min(600,source.length()))).build();
        check(invoke("edit",edit,true).getBoolean("ok"),"edit");
        check(invoke("readFile",file,false).getString("text").startsWith("// function edit"),"missing edit");
        var editor=((StudioUi)field(a,"ui")).editor;
        test.runOnMainSync(()->{
            check(Project.ENTRY.equals(a.activePath()),"unexpected edit target");
            editor.getText().append("\n// user revision B");
        });
        // Group consent for project reads cannot grant sample access. Reading an
        // example's main.cpp must never acknowledge this project's manual edit.
        var catalog=invoke("samples",null,true);
        check(catalog.has("openxr")&&catalog.has("hello"),"missing packaged examples");
        var example=new android.app.appsearch.GenericDocument.Builder<>("","","params")
            .setPropertyString("sample","hello").setPropertyString("path","main.cpp").setPropertyLong("limit",37).build();
        var reference=invoke("samples",example,false);
        check(reference.getString("text").equals(Project.sample(a,"ondevice/hello","Hello").source().substring(0,37)),
            "wrong sample source");
        test.runOnMainSync(()->{
            String summary=a.operator.functionTraffic.summary();
            check(summary.contains("hello")&&summary.contains("main.cpp")&&summary.contains("37 字符")&&
                !summary.contains("#include")&&!summary.contains("function edit"),"unsafe or missing sample summary");
        });
        check(invoke("edit",edit,false).optInt("error")==AppFunctionException.ERROR_DENIED,"stale edit accepted");
        check(invoke("readFile",file,false).getString("text").startsWith("// function edit"),"reread after manual edit");
        check(invoke("edit",edit,false).getBoolean("ok"),"unique replacement after reread");
        test.runOnMainSync(()->{
            String draft=a.current().files.get(Project.ENTRY);
            check(draft.startsWith("// function edit\n// function edit")&&draft.endsWith("// user revision B"),"manual suffix lost");
        });
        test.checkpoint("AppFunctionManager denied stale edit, allowed reread and preserved the manual change");
        check(invoke("diagnostics",null,false).has("log"),"diagnostics");
        check(invoke("state",file,false).optInt("error")==AppFunctionException.ERROR_INVALID_ARGUMENT,"wrong parameter");
        choose(Approval.AUTO);
        check(invoke("state",null,true).getString("approval").equals("自动审批"),"global auto");
        test.runOnMainSync(()->check(!a.operator.functionTraffic.summary().contains("hello"),"stale platform summary"));
        check(invoke("samples",null,true).has("hello"),"new sample consent");
        check(invoke("state",null,false).has("active"),"reuse state grant");
        var invalid=new android.app.appsearch.GenericDocument.Builder<>("","","params").setPropertyString("action","run").build();
        check(invoke("ui",invalid,false).optInt("error")==AppFunctionException.ERROR_INVALID_ARGUMENT,"ui allowlist");
        for(String forbidden:java.util.List.of("approval","grant","caller","login")){
            var extra=new android.app.appsearch.GenericDocument.Builder<>("","","params")
                .setPropertyString("action","ui_list").setPropertyString(forbidden,"auto").build();
            check(invoke("ui",extra,false).optInt("error")==AppFunctionException.ERROR_INVALID_ARGUMENT,
                "accepted extra authority field "+forbidden);
        }
        JSONObject screen=functionUi(null,true);
        check(!screen.toString().contains("权限 · "),"approval leaked");
        String stale=target(screen,"更多选项");
        test.runOnMainSync(()->a.setRate(a.ratePreference()==60?30:60));
        check(rejectedClick(stale),"stale form target executed");
        functionUi(target(functionUi(null,false),"更多选项"),false);
        check(rejectedClick(stale),"target replay");
        check(!functionUi(null,false).toString().contains("运行前确认"),"obsolete run policy");
        functionUi(target(functionUi(null,false),"关于 VicoFun"),false);
        functionUi(target(functionUi(null,false),"关闭"),false);
        functionUi(target(functionUi(null,false),"AI"),false);
        check(!functionUi(null,false).toString().contains("任务上限")&&a.approvalMode()==Approval.AUTO,"AppFunctions scope");
        functionWriteReviews();
        test.runOnMainSync(a::ai);
        test.waitForIdleSync();
        choose(Approval.MANUAL);
        check(invoke("state",null,true).getString("approval").equals("手动审批"),"manual restored");
        functionExecution();
        test.runOnMainSync(a::finish);
    }
    // Android's real manager, called by Studio's own instrumentation UID. This does
    // not claim authorization for a second installed assistant or for Gemini.
    private static android.app.appsearch.GenericDocument change(String path,String old,String text){
        return new android.app.appsearch.GenericDocument.Builder<>("","","params")
            .setPropertyString("path",path).setPropertyString("old",old).setPropertyString("text",text).build();
    }
    private void functionWriteReviews()throws Exception{
        String name="Review-"+java.util.UUID.randomUUID().toString().substring(0,8);
        String doc="README.md",skill=ProjectSkills.path("qa");
        var draft=new Project(name,"cpp",java.util.Map.of(Project.ENTRY,"int main(){return 17;}",
            doc,"release notes",skill,ProjectSkills.template("qa","example")+"QA-MARK")).check();
        check(!a.getFileStreamPath(draft.key()).exists()&&!GitStore.directory(a,draft.key()).exists(),"fresh fixture only");
        test.runOnMainSync(()->{a.loadDraft(draft);a.codePage();});
        test.waitForIdleSync();
        try{
            check(a.approvalMode()==Approval.AUTO,"auto review baseline");
            check(invoke("gitInit",null,true).getBoolean("initialized"),"local fixture Git");
            var notes=change(doc,"notes","details");
            check(invoke("edit",notes,false).optInt("error")==AppFunctionException.ERROR_DENIED,"private document");
            // Synthetic document choices for this disposable project only.
            var select=new FutureTask<Void>(()->{
                var p=a.current();
                for(String id:java.util.List.of(doc,"qa"))
                    a.skills.select(p,ProjectSkills.item(p,id),ProjectSkills.Use.EXTERNAL,true);
                return null;
            });
            test.runOnMainSync(select);select.get();
            check(invoke("edit",notes,"允许一次",false,null).getBoolean("ok"),"one-shot document");
            // The document review must not have issued a reusable foreground edit grant.
            check(invoke("edit",change(Project.ENTRY,"17","18"),true).getBoolean("ok"),"first ordinary consent");
            check(invoke("edit",change(Project.ENTRY,"18","19"),false).getBoolean("ok"),"reuse foreground edit");
            var reference=change(skill,"QA-MARK","REWRITTEN");
            check(invoke("edit",reference,"允许一次",false,()->a.skills.revoke(ProjectSkills.Use.EXTERNAL))
                .optInt("error")==AppFunctionException.ERROR_DENIED,"revoked pending Skill edit");
            check(invoke("gitLog",null,true).getBoolean("untrusted"),"external history");
            var risky=change(Project.ENTRY,"19","20");
            check(invoke("edit",risky,"拒绝",false,null).optInt("error")==AppFunctionException.ERROR_DENIED,
                "Git exposure must override an existing edit grant");
            check(invoke("edit",risky,"允许一次",false,null).getBoolean("ok"),"reviewed Git edit");
            test.runOnMainSync(()->{
                var p=a.current();
                check(p.source().contains("return 20;")&&p.files.get(doc).equals("release details")&&
                    p.files.get(skill).endsWith("QA-MARK"),"wrong document, stale or duplicate edit");
            });
            test.checkpoint("AppFunctionManager one-shot README, reusable edit, revoked Skill and untrusted Git review");
        }finally{
            a.deleteFile(draft.key());
            GitStore.remove(GitStore.directory(a,draft.key()));
        }
    }
    private void functionExecution()throws Exception{
        String name="Function-"+java.util.UUID.randomUUID().toString().substring(0,8);
        String source="#include <cstdio>\nint main(){puts(\"PLATFORM-17\");return 0;}";
        var base=new Project(name,"cpp",java.util.Map.of("main.cpp",source));
        test.runOnMainSync(()->a.loadDraft(base));
        var change=new android.app.appsearch.GenericDocument.Builder<>("","","params")
            .setPropertyString("path","main.cpp").setPropertyString("old","PLATFORM-17").setPropertyString("text","PLATFORM-42").build();
        check(invoke("edit",change,true).getBoolean("ok"),"platform edit");
        check(!a.getFileStreamPath(base.key()).exists(),"draft was saved by edit");
        var first=invoke("build",null,true);
        check(first.getBoolean("startedBuild"),"build receipt");
        test.awaitUi(()->!a.deviceActive(),"function build");
        var built=invoke("status",null,true);
        check(built.getString("id").equals(first.getString("id"))&&built.getString("status").equals("ok")&&
            !built.getBoolean("executed")&&!built.has("exitCode")&&!built.has("log"),"build was treated as a run");
        check(Project.load(a,base.key()).source().equals(source.replace("PLATFORM-17","PLATFORM-42")),"saved source readback");
        var second=invoke("run",null,true);
        check(second.getBoolean("startedBuild")&&!second.getString("id").equals(first.getString("id")),"run receipt");
        test.awaitUi(()->!a.deviceActive(),"function run");
        var ran=invoke("status",null,false);
        check(ran.getString("id").equals(second.getString("id"))&&ran.getBoolean("executed")&&ran.getInt("exitCode")==0,
            "missing console exit");
        check(invoke("diagnostics",null,true).getString("log").contains("PLATFORM-42"),"missing console output");
        test.checkpoint("AppFunctionManager draft → save → compile only → run → PLATFORM-42");
    }
    private String target(JSONObject screen,String label)throws Exception{
        var controls=screen.getJSONArray("controls");
        for(int i=0;i<controls.length();i++){
            var item=controls.getJSONObject(i);
            if("ui_click".equals(item.getString("action"))&&
                (label.equals("AI")?label.equals(item.getString("label")):item.getString("label").startsWith(label)))return item.getString("target");
        }
        throw new AssertionError("missing "+label+" in "+screen);
    }
    private boolean rejectedClick(String target)throws Exception{
        var args=new android.app.appsearch.GenericDocument.Builder<>("","","params")
            .setPropertyString("action","ui_click").setPropertyString("target",target).build();
        return invoke("ui",args,false).optInt("error")==AppFunctionException.ERROR_DENIED;
    }
    private JSONObject functionUi(String target,boolean approve)throws Exception{
        test.waitForIdleSync();Thread.sleep(250);
        var args=new android.app.appsearch.GenericDocument.Builder<>("","","params")
            .setPropertyString("action",target==null?"ui_list":"ui_click");
        if(target!=null)args.setPropertyString("target",target);
        var response=invoke("ui",args.build(),approve);
        check(!response.has("error"),"function UI "+response);
        return response;
    }
    private JSONObject invoke(String name,android.app.appsearch.GenericDocument args,boolean approve)throws Exception{
        return invoke(name,args,approve,false);
    }
    private JSONObject invoke(String name,android.app.appsearch.GenericDocument args,boolean approve,boolean group)throws Exception{
        String button=(name.equals("build")||name.equals("run"))&&a.approvalMode()==Approval.MANUAL?
            "允许一次":"允许本次前台";
        return invoke(name,args,approve?button:null,group,null);
    }
    private JSONObject invoke(String name,android.app.appsearch.GenericDocument args,String answer,
                              boolean group,Runnable whilePending)throws Exception{
        var request=new ExecuteAppFunctionRequest.Builder(a.getPackageName(),StudioFunctions.PREFIX+name);
        if(args!=null)request.setParameters(args);
        var future=new CompletableFuture<String>();
        a.getSystemService(AppFunctionManager.class).executeAppFunction(request.build(),Runnable::run,new CancellationSignal(),
            new OutcomeReceiver<>(){
                public void onResult(ExecuteAppFunctionResponse result){
                    future.complete(result.getResultDocument().getPropertyString(ExecuteAppFunctionResponse.PROPERTY_RETURN_VALUE));
                }
                public void onError(AppFunctionException e){future.complete(Protocol.obj("error",e.getErrorCode()).toString());}
            });
        if(group)test.press("同时允许读取本工程状态、文件列表、源码和日志");
        if(whilePending!=null){
            test.awaitUi(()->a.approvals.pending(StudioFunctions.class)!=null||future.isDone(),"pending platform edit");
            check(!future.isDone(),"review was skipped");
            test.runOnMainSync(whilePending);
        }
        if(answer!=null)test.press(answer);
        var response=new JSONObject(future.get(6,TimeUnit.SECONDS));
        check(response.has("error")||SharePrompt.INTRO.equals(response.optString("environment")),"no AppFunctions intro for "+name);
        return response;
    }
    private void home()throws Exception{
        test.runOnMainSync(()->a.startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));
        test.awaitUi(()->!a.foreground(),"home");
        Thread.sleep(400);
        check(assistant.connected()&&!a.operator.remote(),"lost session or retained execution");
    }
    private void back()throws Exception{back(true);}
    private void back(boolean connected)throws Exception{
        try(var in=new ParcelFileDescriptor.AutoCloseInputStream(test.getUiAutomation().executeShellCommand(
            "am start -W -n "+a.getPackageName()+"/dev.vklab.lab.StudioActivity"))){in.readAllBytes();}
        test.awaitUi(()->a.foreground()&&assistant.connected()==connected,"return");
        test.waitForIdleSync();
    }
    private static void pump(Socket from,Socket to){
        try{
            from.getInputStream().transferTo(to.getOutputStream());
            to.shutdownOutput();
        }catch(IOException ignored){}
    }
    // This AVD has outbound NAT only. Join two TCP sockets without terminating TLS.
    private static void relay(int hostPort,WifiLink link)throws IOException{
        Socket host=new Socket("10.0.2.2",hostPort);
        Socket phone=new Socket(link.address,link.socket.getLocalPort());
        new Thread(()->{
            try(host;phone){
                host.setSoTimeout(90000);phone.setSoTimeout(90000);
                new Thread(()->pump(host,phone)).start();
                pump(phone,host);
            }catch(IOException ignored){}
        }).start();
    }
    private Approval requested=Approval.AUTO;
    private void choose(Approval mode)throws Exception{
        if(a.approvalMode()==mode)return;
        test.tapView((android.view.View)field(assistant.codex,"approval"));
        test.press(mode.title);
        var sheet=(android.app.Dialog)field(field(assistant.codex,"menus"),"sheet");
        var buttons=new java.util.ArrayList<android.view.View>();
        test.runOnMainSync(()->{
            sheet.getWindow().getDecorView().findViewsWithText(buttons,a.getString(R.string.ui_done),android.view.View.FIND_VIEWS_WITH_TEXT);
            var done=buttons.stream().filter(android.view.View::isClickable).findFirst().orElseThrow();
            done.requestRectangleOnScreen(new android.graphics.Rect(0,0,done.getWidth(),done.getHeight()),true);
        });
        test.press(a.getString(R.string.ui_done));
        test.awaitUi(()->a.approvalMode()==mode&&a.hasWindowFocus(),"local approval selection");
    }
    // The isolated test process consumes its own transient invitation. Do not read or write the system clipboard.
    private String invitation()throws Exception{
        var method=Assistant.class.getDeclaredMethod("invitation");
        method.setAccessible(true);
        var task=new FutureTask<>(()->(String)method.invoke(assistant));
        test.runOnMainSync(task);
        return task.get();
    }
    private void started()throws Exception{
        test.awaitUi(()->assistant.canRead()&&a.operator.remote(),"previously authorized route ready");
        var dialog=(android.app.Dialog)field(assistant,"pairing");
        check((dialog==null||!dialog.isShowing())&&invitation()==null&&a.approvalMode()==requested,
            "second prompt, reusable invitation or changed approval");
    }
    private String open(String mode)throws Exception{
        test.runOnMainSync(a::ai);
        test.waitForIdleSync();
        choose(requested);
        test.tapView((android.view.View)field(assistant.codex,"externalTab"));
        test.press("MCP");
        var target=switch(mode){
            case "local" -> McpRoute.LOCAL;
            case "adb","usb" -> McpRoute.ADB;
            case "phone" -> McpRoute.PHONE;
            default -> McpRoute.PC;
        };
        boolean compat=mode.equals("adb")||mode.equals("legacy");
        if(compat){
            // Only the signed instrumentation fixture exercises the old transport.
            var start=Assistant.class.getDeclaredMethod("start",boolean.class,McpRoute.class);
            start.setAccessible(true);
            test.runOnMainSync(()->{
                try{start.invoke(assistant,target.lan,null);}catch(Exception e){throw new AssertionError(e);}
            });
        }else{
            test.press(target.title);
            var root=test.getUiAutomation().getRootInActiveWindow();
            check(root!=null&&root.findAccessibilityNodeInfosByText("旧版工具").isEmpty(),"obsolete transport visible");
            var start=(android.app.AlertDialog)field(assistant,"pairing");
            check(start!=null&&start.isShowing()&&!assistant.connected()&&!a.operator.remote(),"listener before user start");
            var button=start.getButton(android.app.AlertDialog.BUTTON_POSITIVE);
            check(a.getString(R.string.ui_start_mcp).contentEquals(button.getText())&&
                !start.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).isShown(),"unexpected start choices");
            test.awaitUi(button::hasWindowFocus,"start prompt focus");
            check(button.getFilterTouchesWhenObscured()&&!CaptureChecks.protectedWindow(start.getWindow()),
                "MCP notice must remain capturable with obscured touches blocked");
            test.tapView(button);
        }
        test.awaitUi(assistant::connected,"wifi start");
        var window=((android.app.Dialog)field(assistant,"pairing")).getWindow();
        check(CaptureChecks.protectedWindow(window)==(target.lan||compat),"unexpected invitation protection");
        var recipient=new ComponentName("fixture.test","fixture.test.Receiver");
        var send=assistant.directedInvitation(recipient,"offline fixture");
        check(Intent.ACTION_SEND.equals(send.getAction())&&recipient.equals(send.getComponent())&&
            "text/plain".equals(send.getType())&&"offline fixture".equals(send.getStringExtra(Intent.EXTRA_TEXT))&&
            send.getClipData().getDescription().getExtras().getBoolean(ClipDescription.EXTRA_IS_SENSITIVE),
            "invitation must only go to the selected receiver");
        String data=invitation();
        check(data!=null&&!a.operator.remote()&&!assistant.canRead(),"grant before authenticated peer");
        var invite=new JSONObject(compat?data.substring(5):data);
        var allowed=compat?java.util.Set.of("mode","host","port","expires","key","sha256","guide"):
            java.util.Set.of("route","transport","url","expires","sha256","certificateDer","guide");
        for(var keys=invite.keys();keys.hasNext();)check(allowed.contains(keys.next()),"unexpected invitation field");
        long left=invite.getLong("expires")-System.currentTimeMillis()/1000;
        check(left>550&&left<=600,"invitation deadline");
        if(!compat){
            check(target.id.equals(invite.getString("route"))&&invite.getString("url").contains("/mcp/")&&
                invite.has("certificateDer")==target.lan&&!invite.has("bearer"),"native route");
            check(invite.getString("guide").contains("adb forward")== (target==McpRoute.ADB),"ADB setup");
        }
        check(!data.contains("first client only"),"private request in invitation");
        return data;
    }

    // ADB reverse carries the test invitation to the desktop test process without dumping it to a log.
    void adb(int port,boolean auto)throws Exception{
        check(Build.MODEL.contains("sdk_gphone")&&port>1024,"emulator only");
        try(Socket control=new Socket("127.0.0.1",port)){
            control.setSoTimeout(240000);
            var out=new PrintWriter(control.getOutputStream(),true,UTF_8);
            var in=new BufferedReader(new InputStreamReader(control.getInputStream(),UTF_8));
            String invite=open(auto?"usb":"adb");
            out.println(auto?"ready":invite);
            for(;;){
                String op=in.readLine();
                if(auto&&op!=null&&op.startsWith("actions:")){
                    check(op.equals("actions:"+String.join(",",StudioActionSchema.names(true))),"Codex saw a different action set");
                }else if("read".equals(op)&&!auto)test.press("允许读取");
                else if("combined".equals(op)&&auto)started();
                else if("grant".equals(op)&&!auto){
                    test.press("允许外部 AI 操作");test.press("允许执行");
                    test.awaitUi(a.operator::remote,"legacy ADB grant");
                }else if("watching".equals(op)){
                    var current=field(field(assistant,"local"),"current");
                    check((boolean)field(current,"watching"),"missing disconnect stream");
                }else if("closed".equals(op)){
                    test.awaitUi(()->!assistant.connected()&&!a.operator.remote(),"client disconnect");
                    out.println("ok");return;
                }else throw new IOException("unexpected test command");
                out.println("ok");
            }
        }finally{test.runOnMainSync(()->{assistant.close();a.finish();});}
    }
    void wifi(int port,boolean nativeMcp,boolean phone)throws Exception{
        check(Build.MODEL.contains("sdk_gphone")&&port>1024,"emulator only");
        try(Socket control=new Socket("10.0.2.2",port)){
            control.setSoTimeout(60000);
            var commands=new BufferedReader(new InputStreamReader(control.getInputStream(),UTF_8));
            var out=new PrintWriter(control.getOutputStream(),true,UTF_8);
            String invitation=open(phone?"phone":nativeMcp?"pc":"legacy");
            WifiLink link=(WifiLink)field(field(assistant,"session"),"wifi");
            check(link.address.getHostAddress().startsWith("10.0.2."),"only emulator wifi");
            targets();
            home();
            out.println(invitation);
            while(true){
                String line=commands.readLine();
                if(line==null)throw new EOFException();
                switch(line){
                    case "tcp" -> {relay(port,link);continue;}
                    case "back" -> back();
                    case "read" -> {check(!nativeMcp&&!phone,"legacy only");test.press("允许读取");}
                    case "combined" -> {check(nativeMcp||phone,"native route");started();}
                    case "grant" -> {
                        check(!nativeMcp&&!phone,"native routes need a fresh start");
                        test.press("允许外部 AI 操作");test.press("允许执行");
                        test.awaitUi(a.operator::remote,"execute");
                    }
                    case "home" -> home();
                    case "close" -> {
                        test.runOnMainSync(assistant::agentOptions);
                        test.press("关闭连接");
                        check(link.socket.isClosed()&&!assistant.connected(),"manual close");
                    }
                    case "new" -> {
                        out.println(open("legacy"));
                        link=(WifiLink)field(field(assistant,"session"),"wifi");
                        continue;
                    }
                    case "disconnected" -> {
                        test.awaitUi(()->fieldClosed(),"client cleanup");
                        check(!assistant.connected()&&link.socket.isClosed(),"adapter not closed");
                    }
                    case "deleted" -> {
                        test.awaitUi(()->fieldClosed(),"DELETE cleanup");
                        check(!assistant.connected()&&link.socket.isClosed(),"MCP not closed");
                        out.println("ok");return;
                    }
                    case "cancelOffer" -> test.runOnMainSync(assistant::close);
                    case "finish" -> {
                        test.awaitUi(()->fieldClosed(),"offer cleanup");
                        check(link.socket.isClosed(),"listener after manual cancellation");
                        out.println("ok");return;
                    }
                    default -> throw new IOException("bad test step");
                }
                out.println("ok");
            }
        }finally{
            test.runOnMainSync(()->{assistant.close();a.finish();});
        }
    }
    // Raw on-device client, independent of PC transport, CLI and ADB socket forwarding.
    private String path,session="",previousPath,previousSession;
    private int mcpPort,seq;
    private JSONObject rpc(String method,JSONObject params,int expected)throws Exception{
        Object id=method.startsWith("notifications/")?null:++seq;
        JSONObject response=post(method,params,expected,id,12000);
        return id==null||expected!=200?response:response.getJSONObject("result");
    }
    private JSONObject post(String method,JSONObject params,int expected,Object id,int timeout)throws Exception{
        JSONObject message=Protocol.obj("jsonrpc","2.0","method",method,"params",params);
        if(id!=null)message.put("id",id);
        byte[] payload=message.toString().getBytes(UTF_8);
        try(Socket client=new Socket("127.0.0.1",mcpPort)){
            client.setSoTimeout(timeout);
            // A rejected old path may close before a separately sent body reaches the server.
            var out=new DataOutputStream(new BufferedOutputStream(client.getOutputStream()));
            out.writeBytes("POST "+path+" HTTP/1.1\r\nHost: 127.0.0.1:"+mcpPort+"\r\nContent-Type: application/json\r\n"+
                "Accept: application/json, text/event-stream\r\n"+
                (session.isEmpty()?"":"Mcp-Session-Id: "+session+"\r\nMCP-Protocol-Version: 2025-11-25\r\n")+
                "Content-Length: "+payload.length+"\r\n\r\n");
            out.write(payload);out.flush();
            var in=new BufferedReader(new InputStreamReader(client.getInputStream(),UTF_8));
            check(in.readLine().startsWith("HTTP/1.1 "+expected+" "),"wrong HTTP status "+method);
            String row;
            while(!(row=in.readLine()).isEmpty()){
                if(method.equals("initialize")&&row.startsWith("Mcp-Session-Id: "))session=row.substring(row.indexOf(' ')+1);
            }
            if(expected==202)check(in.read()==-1,"unexpected JSON-RPC response after cancellation/notification");
            if(id==null||expected!=200)return new JSONObject();
            var envelope=new JSONObject(in.readLine());
            check("2.0".equals(envelope.opt("jsonrpc"))&&id.equals(envelope.opt("id"))&&
                !envelope.has("error")&&envelope.has("result"),"wrong JSON-RPC envelope #"+id);
            return envelope;
        }catch(IOException failure){
            throw new IOException(method+" #"+id+" expected "+expected+" at "+
                new Throwable().getStackTrace()[1]+": "+failure.getClass().getSimpleName(),failure);
        }
    }
    // Hold a real APK query after reading its data. Even an uncooperative, interrupted
    // worker can finish late. Keep the wait bounded and always release it in close().
    private final class HeldRead implements AutoCloseable {
        final CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1),interrupted=new CountDownLatch(1);
        final SdkReads.Reader original=a.operator.sdkReader;
        final FutureTask<JSONObject> response;
        HeldRead(Object id,JSONObject command)throws Exception{this(id,command,200);}
        HeldRead(Object id,JSONObject command,int expected)throws Exception{
            String action=command.getString("action");
            test.runOnMainSync(()->a.operator.sdkReader=c->{
                JSONObject value=original.query(c);
                if(action.equals(c.optString("action"))&&entered.getCount()!=0){
                    entered.countDown();
                    long end=SystemClock.elapsedRealtime()+155000;
                    while(release.getCount()!=0){
                        long left=end-SystemClock.elapsedRealtime();
                        if(left<=0)throw new IOException("test gate timeout");
                        try{release.await(left,TimeUnit.MILLISECONDS);}
                        catch(InterruptedException cancel){interrupted.countDown();}
                    }
                }
                return value;
            });
            var params=Protocol.obj("name","operate","arguments",Protocol.obj("command",command));
            response=new FutureTask<>(()->post("tools/call",params,expected,id,150000));
            new Thread(response,"Studio-Test-POST").start();
        }
        void await()throws Exception{
            check(entered.await(15,TimeUnit.SECONDS)&&!response.isDone(),"SDK worker not held");
        }
        JSONObject finish()throws Exception{
            release.countDown();
            var result=response.get(12,TimeUnit.SECONDS).getJSONObject("result");
            check(!result.getBoolean("isError"),"unexpected SDK error");
            return new JSONObject(result.getJSONArray("content").getJSONObject(0).getString("text"));
        }
        void cancelled(int seconds)throws Exception{
            var result=response.get(seconds,TimeUnit.SECONDS).getJSONObject("result");
            check(result.getBoolean("isError")&&interrupted.await(8,TimeUnit.SECONDS),"live SDK request after cancellation");
        }
        public void close(){
            release.countDown();
            test.runOnMainSync(()->a.operator.sdkReader=original);
        }
    }
    private void parallelSdk(JSONObject header,int before)throws Exception{
        String first="sdk-"+(++seq);
        int second=++seq;
        var search=Protocol.obj("action","sdk_search","path","openxr/","text","xrCreateInstance(");
        var read=Protocol.obj("action","sdk_read","path",header.getString("path"),"line",header.getInt("line"));
        try(var one=new HeldRead(first,search)){
            one.await();
            try(var two=new HeldRead(second,read)){
                two.await();
                check(call("operate",search,true).toString().contains("尚未完成"),"third SDK request admitted");
                JSONObject b=two.finish();
                check(!one.response.isDone()&&b.getString("path").equals(header.getString("path"))&&
                    b.getString("text").startsWith("XRAPI_ATTR XrResult XRAPI_CALL xrCreateInstance(")&&
                    b.getJSONObject("taskBudget").getInt("stepsUsed")==before+2,"read did not overtake search");
            }
            for(var exclusive:java.util.List.of(Protocol.obj("action","read","path","main.cpp"),
                    Protocol.obj("action","write","path","main.cpp","text","not applied"),
                    Protocol.obj("action","sdk_list"),Protocol.obj("action","run"),Protocol.obj("action","ui_list")))
                check(call("operate",exclusive,true).toString().contains("尚未完成"),"non-SDK command overlapped");
            JSONObject a=one.finish();
            check(a.getJSONArray("matches").getJSONObject(0).toString().equals(header.toString())&&
                a.getJSONObject("taskBudget").getInt("stepsUsed")==before+2,"misrouted SDK search or charged rejection");
        }
        var report=new Bundle();
        report.putString("sdk","PASS · two HTTP POSTs, independent string/integer IDs, read first, exclusive commands blocked");
        test.sendStatus(9,report);
    }
    private JSONObject call(String tool,JSONObject command,boolean error)throws Exception{
        var result=rpc("tools/call",Protocol.obj("name",tool,"arguments",
            command==null?new JSONObject():Protocol.obj("command",command)),200);
        check(result.getBoolean("isError")==error,"unexpected result "+tool+" "+command+" expected error="+error+
            (result.optBoolean("isError")?result.optJSONArray("content"):""));
        if(error)return result;
        return new JSONObject(result.getJSONArray("content").getJSONObject(0).getString("text"));
    }
    private JSONObject inspect(JSONObject args)throws Exception{
        var result=rpc("tools/call",Protocol.obj("name","inspect","arguments",args),200);
        return new JSONObject(result.getJSONArray("content").getJSONObject(0).getString("text"));
    }
    private void lifecycle(String state,boolean read,boolean execute)throws Exception{
        var result=rpc("tools/call",Protocol.obj("name","pairing","arguments",new JSONObject()),200);
        String text=result.getJSONArray("content").getJSONObject(0).getString("text");
        check(!text.contains("原生 C++17 开发环境")&&text.matches("(?s)^核对码 [0-9]{6}.*")&&text.contains("无需核对"),
            "pairing should describe compatibility without requiring a code");
        var info=new JSONObject(text.substring(text.lastIndexOf("\n")+1));
        check(info.toString().equals(result.getJSONObject("structuredContent").toString()),"pairing state mismatch");
        check(!result.getBoolean("isError")&&info.getBoolean("connected")&&state.equals(info.getString("state"))&&
            info.getBoolean("canRead")==read&&info.getBoolean("canExecute")==execute&&
            info.getBoolean("projectChanged")==a.operator.needsExternalState()&&info.length()==6,
            "incorrect connection state "+info.optString("state"));
        if(state.equals("read_only"))check(info.getString("next").equals("restart_to_execute"),"no automatic elevation");
    }
    private void recreate()throws Exception{
        var old=a;
        var monitor=test.addMonitor(StudioActivity.class.getName(),null,false);
        try{
            test.runOnMainSync(old::recreate);
            a=(StudioActivity)test.waitForMonitorWithTimeout(monitor,12000);
            check(a!=null&&a!=old,"activity replacement");
            test.awaitUi(a::foreground,"restored foreground");
            assistant=(Assistant)field(a,"assistant");
        }finally{
            test.removeMonitor(monitor);
            if(a==null)a=old;
        }
    }
    private void pairLocal(boolean inBackground)throws Exception{
        session="";
        var invitation=new JSONObject(open("local"));
        URI uri=URI.create(invitation.getString("url"));
        check(uri.getHost().equals("127.0.0.1")&&uri.getPath().matches("/mcp/[A-Za-z0-9_-]{43}")&&uri.getRawQuery()==null,"local endpoint");
        mcpPort=uri.getPort();path=uri.getPath();
        if(inBackground)home();
        var init=Protocol.obj("protocolVersion","2025-11-25","capabilities",new JSONObject(),
            "clientInfo",Protocol.obj("name","android-agent","version","1"));
        if(previousPath!=null){
            String fresh=path;
            path=previousPath;
            check(!fresh.equals(path),"reused invitation path");
            rpc("initialize",init,401);
            path=fresh;
        }
        var hello=rpc("initialize",init,200);
        var server=hello.getJSONObject("serverInfo");
        check("vulkan-studio".equals(server.getString("name"))&&"VicoFun".equals(server.getString("title")),
            "MCP stable identifier and display title");
        String intro=hello.getString("instructions");
        test.checkpoint("MCP initialized");
        check(intro.contains(SharePrompt.ENVIRONMENT)&&intro.contains("actions")&&intro.contains("schema")&&
            intro.contains("C++17")&&intro.contains("request")&&intro.contains("operate"),"MCP guide missing");
        // Match the desktop introduction bound and separately bound the wrapper around the shared SDK guide.
        check(intro.length()<440&&intro.length()-SharePrompt.ENVIRONMENT.length()<=120,"MCP guide length "+intro.length());
        for(String marker:java.util.List.of("轮询 state","first client only","main.cpp","projectName","vkstudio"))
            check(!intro.contains(marker),"private or obsolete MCP introduction");
        check(!session.isEmpty()&&!session.equals(previousSession),"reused session id");
        if(previousSession!=null){
            String fresh=session;
            session=previousSession;
            rpc("ping",new JSONObject(),404);
            session=fresh;
            String currentPath=path;
            path=previousPath;
            rpc("ping",new JSONObject(),401);
            path=currentPath;
        }
        previousPath=path;previousSession=session;
        rpc("initialize",init,409);
        rpc("notifications/initialized",new JSONObject(),202);
        var tools=rpc("tools/list",new JSONObject(),200).getJSONArray("tools");
        var menu=ToolMenu.external();
        var expectedTools=new java.util.HashSet<>(java.util.List.of("pairing","inspect","operate","screenshot","stop"));
        menu.definitions.forEach(d->expectedTools.add(d.name()));
        check(tools.length()==expectedTools.size()&&!tools.toString().contains("oneOf"),"atomic discovery");
        var names=new java.util.HashSet<String>();
        for(int i=0;i<tools.length();i++){
            var tool=tools.getJSONObject(i);
            String name=tool.getString("name");
            check(names.add(name),"duplicate tool");
            if(menu.group(name)){
                var ops=tool.getJSONObject("inputSchema").getJSONObject("properties").getJSONObject("op").getJSONArray("enum");
                for(int j=0;j<ops.length();j++)check(name.equals(menu.route(ops.getString(j))),"misrouted operation");
            }
            String action=name;
            if(!name.equals("stop")&&StudioActionSchema.available(action,true)){
                var expected=StudioActionSchema.tool(action,true).put("name",name);
                check(expected.toString().equals(tool.toString()),"stale tool projection "+name);
            }
            if(StudioActionSchema.parallel(name)){
                var schema=tool.getJSONObject("inputSchema");
                check(!schema.getJSONObject("properties").has("action")&&schema.getJSONArray("required").length()==1&&
                    tool.getJSONObject("annotations").getBoolean("readOnlyHint"),"invalid SDK shortcut");
            }
        }
        check(names.equals(expectedTools),"missing or unexpected tools");
        if(inBackground){
            var compat=new McpServer("2025-11-25","000000",Protocol.obj("name","vulkan-studio-desktop","version","1.0"));
            McpServer.Calls fixture=(op,args)->new LocalBridge.Result(200,false,StudioActions.catalog(true).toString().getBytes(UTF_8));
            compat.handle(Protocol.obj("method","notifications/initialized"),fixture);
            var legacy=compat.handle(Protocol.obj("method","tools/list","id",1),fixture).getJSONObject("result").getJSONArray("tools");
            int full=legacy.toString().getBytes(UTF_8).length,compact=tools.toString().getBytes(UTF_8).length;
            check(legacy.length()==8&&legacy.toString().contains("oneOf")&&compact>0,"legacy comparison");
            var stats=new Bundle();
            stats.putString("discovery","PASS · "+legacy.length()+" tools "+full+" bytes -> "+tools.length()+" tools "+compact+
                " bytes, "+StudioActions.catalog(true).length()+" commands");
            test.sendStatus(9,stats);
        }
        var actions=inspect(Protocol.obj("topic","actions")).getJSONObject("actions");
        check(actions.has("ui_click")&&actions.has("edit")&&!actions.has("delete_saved")&&!actions.has("ask_user"),"action index");
        check(actions.has("sdk_list")&&actions.has("sdk_search")&&actions.has("sdk_read"),"SDK header actions");
        test.checkpoint("MCP actions and SDK queries discovered");
        check(inspect(Protocol.obj("topic","schema","action","edit")).getJSONArray("required").length()==4,"single schema");
        if(inBackground){lifecycle("background",false,false);call("status",null,true);back();}
        started();
        lifecycle("ready",true,true);
        call("status",null,false);
        check(inspect(Protocol.obj("topic","status")).has("status"),"compact read alias");
        test.checkpoint("single phone start, authenticated session ready without another prompt, "+requested.name());
    }
    private android.app.AlertDialog composeRequest()throws Exception{
        test.press("写下需求");
        return (android.app.AlertDialog)field(assistant,"requestEditor");
    }
    private void postRequest()throws Exception{
        var editor=composeRequest();
        test.runOnMainSync(()->{
            var fields=new java.util.ArrayList<android.view.View>();
            editor.getWindow().getDecorView().addFocusables(fields,android.view.View.FOCUS_FORWARD);
            var input=(android.widget.EditText)fields.stream().filter(v->v instanceof android.widget.EditText).findFirst().orElseThrow();
            input.setText("first client only");
            editor.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
        });
        test.waitForIdleSync();
    }
    private void emptyRequest()throws Exception{
        JSONObject request=call("request",null,false);
        check(request.getString("requestId").isEmpty()&&request.getString("prompt").isEmpty(),"previous session request");
    }
    private JSONObject screen()throws Exception{
        test.waitForIdleSync();Thread.sleep(200);
        return call("operate",Protocol.obj("action","ui_list"),false);
    }
    private JSONObject click(String label)throws Exception{
        if(label.equals("更多选项"))test.awaitUi(a::hasWindowFocus,"editor regained focus before options");
        var command=Protocol.obj("action","ui_click","target",target(screen(),label));
        check(call("operate",command,false).has("performed"),"missing action");
        return command;
    }
    private BufferedReader eventStream(Socket stream)throws Exception{
        var out=new DataOutputStream(stream.getOutputStream());
        out.writeBytes("GET "+path+" HTTP/1.1\r\nHost: 127.0.0.1:"+mcpPort+"\r\n"+
            "Accept: text/event-stream\r\nMcp-Session-Id: "+session+"\r\n\r\n");
        var in=new BufferedReader(new InputStreamReader(stream.getInputStream(),UTF_8));
        check(in.readLine().startsWith("HTTP/1.1 200 "),"stream handshake");
        while(!in.readLine().isEmpty()){}
        check(in.readLine().startsWith(":"),"missing keepalive");
        return in;
    }
    // Dedicated slow test. Keep the real event stream open, without RPCs, beyond two minutes.
    String backgroundIdle()throws Exception{
        try{
            pairLocal(false);
            try(Socket stream=new Socket("127.0.0.1",mcpPort)){
                stream.setSoTimeout(25_000);
                var in=eventStream(stream);
                String original=session;
                home();
                long start=SystemClock.elapsedRealtime();
                int beats=0;
                while(SystemClock.elapsedRealtime()-start<125_000){
                    String line=in.readLine();
                    check(line!=null,"background stream closed");
                    if(line.startsWith(":"))beats++;
                }
                long seconds=(SystemClock.elapsedRealtime()-start)/1000;
                lifecycle("background",false,false);
                check(beats>0&&!a.foreground()&&!a.operator.remote(),"idle background grant or missing keepalive");
                call("status",null,true);
                back();
                lifecycle("read_only",true,false);
                call("status",null,false);
                call("operate",Protocol.obj("action","state"),true);
                check(original.equals(session),"session changed");
                return "PASS · "+seconds+"s idle on Home, "+beats+" SSE keepalives, background read denied, same session read on return, execute revoked";
            }
        }finally{test.runOnMainSync(()->{assistant.close();a.finish();});}
    }
    private void targets()throws Exception{
        var parent=(android.app.AlertDialog)field(assistant,"pairing");
        test.awaitUi(()->parent.isShowing()&&parent.getWindow().getDecorView().hasWindowFocus(),"invitation focus");
        test.press(a.getString(R.string.ui_share_connection));
        var chooser=(android.app.AlertDialog)field(assistant,"inviteTargets");
        check(chooser!=null,"no local text receiver");
        test.awaitUi(()->chooser.isShowing()&&chooser.getListView().hasWindowFocus(),"local recipient picker");
        check(a.foreground()&&assistant.connected()&&chooser.getListView().getFilterTouchesWhenObscured()
            &&!CaptureChecks.protectedWindow(chooser.getWindow()),"unexpected share preview or protection");
        test.tapView(chooser.getButton(android.app.AlertDialog.BUTTON_NEGATIVE));
        test.awaitUi(()->!chooser.isShowing()&&parent.getWindow().getDecorView().hasWindowFocus()
            &&a.foreground()&&assistant.connected(),"return from recipient picker");
        test.checkpoint("Local recipient list cancelled without sending the invitation");
    }
    private void invitationExpiry()throws Exception{
        var unused=new JSONObject(open("local"));
        targets();
        long expires=unused.getLong("expires");
        Thread.sleep(1100);
        check(new JSONObject(invitation()).getLong("expires")==expires,"reading renewed invite");
        test.press(a.getString(R.string.ui_hide));
        var bridge=(LocalBridge)field(assistant,"local");
        check(bridge.expires()==expires,"hidden invitation renewed");
        home();
        Object old=field(bridge,"current");
        Runnable oldChange=(Runnable)field(old,"paired");
        // Simulate crossing the deadline while the Android UI is backgrounded.
        var deadline=old.getClass().getDeclaredField("deadline");deadline.setAccessible(true);
        deadline.setLong(old,SystemClock.elapsedRealtime()-1);
        var timer=old.getClass().getDeclaredMethod("expireIfDue");timer.setAccessible(true);
        timer.invoke(old);
        test.awaitUi(()->!assistant.connected(),"expired listener");
        back(false);
        check(field(bridge,"current")==null,"expired transport still present");
        previousPath=URI.create(unused.getString("url")).getPath();
        pairLocal(true);
        timer.invoke(old);test.runOnMainSync(oldChange);
        check(assistant.connected(),"old callback closed fresh session");
        Bundle status=new Bundle();
        status.putString("expiry","PASS · ten minutes, fixed deadline, simulated background expiry, stale path and callback");
        test.sendStatus(9,status);
    }
    void tasks()throws Exception{
        try{
            test.runOnMainSync(()->a.example("ondevice/triangle","MCP viewport",""));
            URI uri=URI.create(new JSONObject(open("usb")).getString("url"));
            mcpPort=uri.getPort();path=uri.getPath();
            rpc("initialize",Protocol.obj("protocolVersion","2025-11-25","capabilities",new JSONObject(),
                "clientInfo",Protocol.obj("name","task-test","version","1")),200);
            rpc("notifications/initialized",new JSONObject(),202);
            started();
            lifecycle("ready",true,true);
            try(Socket stream=new Socket("127.0.0.1",mcpPort)){
                stream.setSoTimeout(18000);
                var in=eventStream(stream);
                var original=session;
                var runner=(DeviceRunner)field(a,"deviceRunner");
                call("operate",Protocol.obj("action","run"),false);
                test.awaitUi(()->runner.running()&&runner.hasFrame(),"MCP Vulkan preview");
                for(var root:java.util.List.of(SpatialContainerActivity.class,XrRunActivity.class)){
                    test.removeRunTask(a,root);
                    lifecycle("ready",true,true);
                    call("operate",Protocol.obj("action","state"),false);
                }
                test.runOnMainSync(a::stop);
                test.awaitUi(()->!runner.active(),"Vulkan stopped");
                test.runOnMainSync(()->a.example("ondevice/hello","Other",""));
                recheckWorkspace(a.projectName());
                call("operate",Protocol.obj("action","done","message","checked"),false);
                lifecycle("read_only",true,false);
                if(((StudioUi)field(a,"ui")).xrAvailable){
                    test.runOnMainSync(()->{
                        runner.enterXr();
                        check(!runner.inXr()&&!runner.active()&&a.foreground(),"no VR visit while idle");
                    });
                }
                String line;
                do{line=in.readLine();}while("".equals(line));
                check(line!=null&&line.startsWith(":")&&original.equals(session),"MCP stream changed");
                call("status",null,false);
                test.runOnMainSync(a::finishAndRemoveTask);
                test.awaitUi(()->a.isDestroyed()&&!assistant.connected(),"editor removal left MCP alive");
                while(in.readLine()!=null){} // server must close this socket
            }
        }finally{test.runOnMainSync(()->{if(!a.isDestroyed()){assistant.close();a.finish();}});}
    }
    // The Kotlin MCP client is in the instrumentation APK only. Studio owns the
    // invitation, consent and execution. Never export the invitation.
    String kotlinClient()throws Exception{
        try{
            var method=Class.forName("dev.vklab.lab.agent.McpProbe")
                .getMethod("verify",String.class,Runnable.class,java.util.Set.class);
            var endpoint=new JSONObject(open("local")).getString("url");
            test.checkpoint("Studio invitation ready for Kotlin client");
            Runnable verify=()->{
                try{started();test.checkpoint("Kotlin client ready from the initial Studio grant");}
                catch(Exception failure){throw new AssertionError("fixture start failed");}
            };
            return (String)method.invoke(null,endpoint,verify,StudioActionSchema.names(true));
        }catch(java.lang.reflect.InvocationTargetException e){
            throw new AssertionError("Kotlin MCP probe",e.getCause());
        }finally{test.runOnMainSync(()->{assistant.close();a.finish();});}
    }
    private void stopExecution()throws Exception{
        test.press(a.getString(R.string.ui_stop_task_button));
        test.press(a.getString(R.string.ui_stop_task));
        test.awaitUi(()->!a.operator.remote()&&assistant.connected()&&assistant.canRead(),"stop execution");
    }
    private void disconnect()throws Exception{
        test.runOnMainSync(assistant::agentOptions);
        test.press(a.getString(R.string.ui_disconnect));
        test.awaitUi(()->!assistant.connected()&&!a.operator.remote(),"connection shutdown");
    }
    private void restart()throws Exception{
        if(assistant.connected())disconnect();
        pairLocal(false);
    }
    private void projectTags()throws Exception{
        // Use an existing label and restore this sample. No global rename or deletion.
        String key="ondevice/triangle",label="OpenXR";
        var item=Protocol.obj("action","tag","target","list","sample","triangle");
        var original=call("operate",item,false);
        var prefs=a.getSharedPreferences("studio-tags",0);
        var before=java.util.Set.copyOf(prefs.getStringSet("item:"+key,java.util.Set.of()));
        check(prefs.getStringSet("catalog",java.util.Set.of()).contains(label)&&!before.contains(label),
            "needs disposable sample without the label");
        check(!original.getString("tags").contains(label),"unexpected initial label");
        var ui=(StudioUi)field(a,"ui");
        try{
            call("operate",item.put("target","add").put("text",label),false);
            check(Tags.reader(a).apply(key).contains(label),"project panel cannot see assigned label");
            item.remove("text");
            check(call("operate",item.put("target","list"),false).getString("tags").contains(label),"tag readback");
            call("operate",item.put("target","remove").put("text",label),false);
            check(before.equals(prefs.getStringSet("item:"+key,java.util.Set.of())),"did not restore sample");
            check(prefs.getStringSet("catalog",java.util.Set.of()).contains(label),"global label was deleted");
        }finally{
            if(prefs.getStringSet("item:"+key,java.util.Set.of()).contains(label))
                test.runOnMainSync(()->{
                    try{new Tags(a,ui,"projects").operate(key,"remove",label,"");}
                    catch(IOException failure){throw new AssertionError(failure);}
                });
        }
        test.checkpoint("Execution includes global tag management, panel and MCP agree");
    }
    private void recheckWorkspace(String expected)throws Exception{
        lifecycle("ready",true,true);
        emptyRequest();
        call("operate",Protocol.obj("action","projects"),true);
        call("operate",Protocol.obj("action","read","path","main.cpp"),true);
        var state=call("operate",Protocol.obj("action","state"),false);
        check(expected.equals(state.getString("name"))&&state.getBoolean("library")&&state.getBoolean("projectChanged"),
            "target not revalidated");
        lifecycle("ready",true,true);
        check(call("operate",Protocol.obj("action","projects"),false).has("projects"),"global project scope");
    }
    private void noProjectGrant()throws Exception{
        test.awaitUi(()->!assistant.connected()&&!a.operator.remote()&&!assistant.canRead(),"read-only session closed on workspace change");
    }
    private void packagedReferences()throws Exception{
        // Compare every page with the editable copy. Include shared headers, shaders,
        // the export manifest and the Gradle-assembled renderer combinations.
        var actions=new StudioActions(a,(StudioUi)field(a,"ui"),null,false);
        int checked=0;
        var compared=new java.util.TreeSet<String>();
        for(var item:Examples.catalog(a)){
            String id=item.stem().substring("ondevice/".length());
            if(!java.util.Set.of("openxr","spatial","spatial_ui","spatial_xr","glb").contains(id))continue;
            check(compared.add(id),"duplicate example");
            var copy=Project.sample(a,item.stem(),"Reference");
            var query=Protocol.obj("action","samples","sample",id);
            var paths=actions.sampleSources(query).getJSONArray("paths");
            var expected=new java.util.LinkedHashSet<String>();
            for(String file:copy.files.keySet())if(!Project.document(file)&&!Project.binaryFile(file))expected.add(file);
            check(paths.length()==expected.size(),id+" source list");
            for(int n=0;n<paths.length();n++){
                String path=paths.getString(n);
                check(expected.remove(path),id+" unexpected path");
                String source=copy.files.get(path);
                for(int start=0;;){
                    var page=actions.sampleSources(query.put("path",path).put("offset",start).put("limit",8000));
                    int end=page.getInt("next");
                    check(page.getInt("offset")==start&&page.getString("text").equals(source.substring(start,end))&&
                        page.getBoolean("eof")== (end==source.length()),id+" page mismatch");
                    if(page.getBoolean("eof"))break;
                    check(end>start,id+" stalled page");
                    start=end;
                }
                checked++;
            }
        }
        check(compared.containsAll(java.util.Set.of("openxr","glb")),"missing XR samples");
        if(java.util.Arrays.asList(a.getAssets().list("ondevice")).contains("spatial"))
            check(compared.containsAll(java.util.Set.of("spatial","spatial_ui","spatial_xr")),"missing Spatial samples");
        test.checkpoint("Compared "+checked+" packaged sources against editable copies "+compared);
    }
    void workspaceGrant()throws Exception{
        packagedReferences();
        Project[] saved={null};
        try{
            test.runOnMainSync(()->{
                saved[0]=a.current().copy();
                // Begin in a pristine blank workspace, so new does not discard a user's draft.
                a.loadDraft(new Project("Untitled "+System.nanoTime(),"cpp",java.util.Map.of("main.cpp","")));
            });
            pairLocal(false);
            String original=session;
            postRequest();
            check(call("operate",Protocol.obj("action","projects"),false).has("projects"),"initial project access");
            check(call("operate",Protocol.obj("action","tag","target","list","sample","triangle"),false).has("tags"),"initial tag access");
            projectTags();
            // The user allowed this task to create a new project. No second handshake.
            String name="McpScope"+Long.toHexString(System.nanoTime());
            call("operate",Protocol.obj("action","new","name",name),false);
            lifecycle("ready",true,true);
            check(name.equals(call("operate",Protocol.obj("action","state"),false).getString("name")),"authorized switch lost");
            test.checkpoint("Authorized project switch kept MCP grant");
            // Start without a named save. A reference must not consume the only
            // backup, expose a private draft or acknowledge a manual revision.
            var editor=((StudioUi)field(a,"ui")).editor;
            test.runOnMainSync(()->{editor.getText().append("// private unsaved");a.setInput("original input");});
            var query=Protocol.obj("action","samples","sample","openxr","path","main.cpp","limit",17);
            var page=call("operate",query,false);
            check(page.getInt("next")==17&&!page.toString().contains("private unsaved"),"MCP reference");
            test.runOnMainSync(()->{
                String summary=assistant.traffic();
                check(summary.contains("openxr")&&summary.contains("main.cpp")&&summary.contains("17 字符")&&
                    !summary.contains("private unsaved")&&!summary.contains("#include"),"MCP tool summary");
            });
            call("operate",Protocol.obj("action","samples","sample",name,"path","main.cpp"),true);
            call("operate",Protocol.obj("action","write","path","main.cpp","text","bad"),true);
            call("operate",Protocol.obj("action","new","name",name),true);
            call("operate",Protocol.obj("action","sample","sample","input","name",name),true);
            var copy=call("operate",Protocol.obj("action","sample","sample","input","name",name+"Ref"),false);
            check(name.equals(copy.getJSONObject("state").getString("returnProject")),"missing draft return");
            check(call("operate",Protocol.obj("action","read","path","main.cpp"),false).getString("text").contains("scanf"),
                "MCP wrong example");
            var back=call("operate",Protocol.obj("action","open","name",name),false);
            check(back.getBoolean("draftRestored")&&!a.getFileStreamPath(Project.key(name)).exists()&&
                !a.getFileStreamPath(Project.key(name+"Ref")).exists(),"MCP implicitly saved");
            test.runOnMainSync(()->check(a.current().source().equals("// private unsaved")&&
                a.standardInput().equals("original input"),"MCP lost draft"));
            call("operate",Protocol.obj("action","write","path","main.cpp","text","bad"),true);
            test.checkpoint("MCP read packaged source and returned from named input copy with original unsaved draft, stdin and guard");
            // A manually imported project can have exactly the same name as the previous draft.
            test.runOnMainSync(()->a.loadDraft(new Project(name,"cpp",java.util.Map.of("main.cpp","// scope-private"))));
            recheckWorkspace(name);
            check(inspect(Protocol.obj("topic","project")).toString().contains("scope-private"),"replacement missing");
            test.checkpoint("Same-name replacement blocked stale commands and cleared the request");
            test.runOnMainSync(()->a.loadDraft(new Project(name+"B","cpp",java.util.Map.of("main.cpp","// scope-private B"))));
            recheckWorkspace(name+"B");
            check(session.equals(original),"manual switch replaced the MCP session");
            call("operate",Protocol.obj("action","done","message","checked"),false);
            lifecycle("read_only",true,false);
            call("operate",Protocol.obj("action","state"),true);
            call("operate",Protocol.obj("action","projects"),true);
            call("operate",query,true);
            call("operate",Protocol.obj("action","tag","target","list","sample","triangle"),true);
            test.runOnMainSync(()->a.loadDraft(new Project(name+"C","cpp",java.util.Map.of("main.cpp","// scope-private C"))));
            noProjectGrant();
            test.checkpoint("read-only session closed on project change, no automatic elevation");
        }finally{
            test.runOnMainSync(()->{
                assistant.close();
                if(saved[0]!=null){a.loadDraft(saved[0]);a.persist();}
                a.finish();
            });
        }
    }
    private void sdkChecks()throws Exception{
        check(call("operate",Protocol.obj("action","sdk_list","path","openxr/"),false).getInt("total")>=3,"MCP header list");
        var header=call("operate",Protocol.obj("action","sdk_search","path","openxr/","text","xrCreateInstance("),false)
            .getJSONArray("matches").getJSONObject(0);
        var page=call("operate",Protocol.obj("action","sdk_read","path",header.getString("path"),"line",header.getInt("line")),false);
        check(page.getString("text").startsWith("XRAPI_ATTR XrResult XRAPI_CALL xrCreateInstance("),"MCP header read");
        parallelSdk(header,page.getJSONObject("taskBudget").getInt("stepsUsed"));
    }
    // Separate long exercise: use the actual 120 s operate timeout without shortening production deadlines.
    void sdkLifecycle()throws Exception{
        var ui=(StudioUi)field(a,"ui");
        Project[] saved={null};
        try{
            test.runOnMainSync(()->{
                saved[0]=a.current().copy();
                a.loadDraft(new Project("SDK checks","cpp",java.util.Map.of("main.cpp","int main(){return 0;}\n")));
            });
            pairLocal(false);
            var query=Protocol.obj("action","sdk_read","path","studio_input.hpp","limit",80);
            var direct=Protocol.obj("name","sdk_read","arguments",Protocol.obj("path","studio_input.hpp","limit",80));
            var granted=rpc("tools/call",direct,200);
            check(!granted.getBoolean("isError")&&granted.getJSONObject("structuredContent").getJSONObject("taskBudget")
                .getInt("stepsUsed")==1,"shortcut lost usage counters");
            direct.getJSONObject("arguments").put("action","write");
            check(rpc("tools/call",direct,200).getBoolean("isError"),"shortcut action override");
            sdkChecks();
            int number=++seq;
            try(var held=new HeldRead(Integer.toString(number),query,202)){
                held.await();
                rpc("notifications/cancelled",Protocol.obj("requestId",number),202);
                check(!held.response.isDone(),"numeric ID cancelled a string request");
                rpc("notifications/cancelled",Protocol.obj("requestId",Integer.toString(number)),202);
                held.response.get(12,TimeUnit.SECONDS);
                check(held.interrupted.await(8,TimeUnit.SECONDS),"SDK work still live after client cancellation");
                test.checkpoint("Typed cancellation interrupted SDK reader");
                lifecycle("ready",true,true);
            }
            var read=Protocol.obj("action","read","path","main.cpp");
            call("operate",read,false);
            try(var held=new HeldRead(++seq,query)){
                held.await();
                test.runOnMainSync(()->{a.codePage();a.select("main.cpp");ui.editor.getText().append("// user revision B");});
                call("operate",read,true);
                call("stop",null,false);
                held.cancelled(12);
                lifecycle("ready",true,true);
            }
            check(call("operate",Protocol.obj("action","write","path","main.cpp","text","lost"),true)
                .toString().contains("用户已修改"),"SDK completion cleared manual protection");
                test.checkpoint("Manual edit protected after late SDK result");
            check(call("operate",read,false).getString("text").endsWith("// user revision B"),"manual edit lost");
            var diff=Protocol.obj("action","diff","path","main.cpp");
            var summary=Protocol.obj("action","diff");
            var edit=Protocol.obj("action","edit","path","main.cpp","old","return 0","text","return 1");
            call("operate",edit,false);
            var preview=call("operate",diff,false).getString("diff");
            check(preview.contains("return 0")&&preview.contains("return 1"),"draft diff missing");
            call("operate",Protocol.obj("action","tree","target","expand"),false);
            call("operate",Protocol.obj("action","tree","target","collapse"),false);
            try(var held=new HeldRead(++seq,query)){
                held.await();
                test.runOnMainSync(()->a.loadDraft(a.current().copy()));
                held.cancelled(12);
                lifecycle("ready",true,true);
            }
            call("operate",summary,true);
            call("operate",Protocol.obj("action","state"),false);
            check(call("operate",summary,false).getString("changes").isEmpty(),"reload retained external diff");
            test.checkpoint("Same-project reload cleared task diff");
            edit.put("old","return 1").put("text","return 2");
            call("operate",edit,false);
            check(call("operate",diff,false).getString("diff").contains("return 2"),"second draft diff");
            test.runOnMainSync(assistant::agentOptions);
            try(var held=new HeldRead(++seq,query)){
                held.await();
                stopExecution();
                held.cancelled(12);
                lifecycle("read_only",true,false);
                check(call("operate",query,true).getBoolean("isError"),"read-only SDK denied");
                restart();
                check(call("operate",query,false).getJSONObject("taskBudget").getInt("stepsUsed")==1,"new grant reused old work");
                check(call("operate",summary,false).getString("changes").isEmpty(),"new grant reused old diff");
                test.checkpoint("New grant received a fresh counters and diff");
            }
            try(var held=new HeldRead(++seq,query)){
                held.await();home();
                held.cancelled(12);
                lifecycle("background",false,false);
                back();lifecycle("read_only",true,false);
                test.checkpoint("Home and return revoked execution");
            }
            restart();
            try(var held=new HeldRead(++seq,query)){
                held.await();
                check(call("operate",query,false).getJSONObject("taskBudget").getInt("stepsUsed")==2,"lost sibling request");
                held.cancelled(140);
                test.checkpoint("SDK timeout cancelled pending work");
                lifecycle("ready",true,true);
                check(call("operate",read,false).getJSONObject("taskBudget").getInt("stepsUsed")==3,"timeout lost grant or counters");
            }
            check(call("operate",query,false).has("text"),"stale SDK callback interfered with new request");
            call("operate",Protocol.obj("action","done","message","test complete"),false);
            lifecycle("read_only",true,false);
        }finally{
            test.runOnMainSync(()->{
                assistant.close();
                if(saved[0]!=null){a.loadDraft(saved[0]);a.persist();}
                a.finish();
            });
        }
    }
    void mcp()throws Exception{
        var before=a.current().copy();
        var prior=a.approvalMode();
        var priorRate=a.ratePreference();
        var fixture=new Project("McpOffline"+Long.toHexString(System.nanoTime()),"cpp",
            java.util.Map.of("main.cpp","int main(){return 17;}"));
        check(!a.getFileStreamPath(fixture.key()).exists(),"test fixture collision");
        try{
            test.runOnMainSync(()->a.loadDraft(fixture));
            test.runOnMainSync(a::ai);
            test.waitForIdleSync();
            test.tapView((android.view.View)field(assistant.codex,"externalTab"));
            test.press("MCP");
            test.press(McpRoute.LOCAL.title);
            var refused=(android.app.AlertDialog)field(assistant,"pairing");
            test.awaitUi(()->refused.isShowing()&&refused.getWindow().getDecorView().hasWindowFocus(),"start dialog");
            check(!assistant.connected()&&!assistant.canRead()&&!a.operator.remote(),"route already open");
            test.tapView(refused.getButton(android.app.AlertDialog.BUTTON_NEGATIVE));
            test.awaitUi(()->a.hasWindowFocus()&&!refused.isShowing(),"cancel route");
            check(!assistant.connected()&&!a.operator.remote(),"cancelled invitation listener");
            test.checkpoint("cancelled start created no grant or listener");

            invitationExpiry();
            var surface=test.getUiAutomation().getRootInActiveWindow();
            check(surface!=null&&surface.findAccessibilityNodeInfosByText(a.getString(R.string.ui_allow_external_ai_control)).isEmpty()&&
                surface.findAccessibilityNodeInfosByText(a.getString(R.string.ui_revoke_execution)).isEmpty(),"obsolete secondary grant");
            for(String label:java.util.List.of("写下需求","清空当前需求","查看连接","关闭连接"))
                check(!surface.findAccessibilityNodeInfosByText(label).isEmpty(),"missing direct "+label);
            check(surface.findAccessibilityNodeInfosByText("管理连接").isEmpty(),"nested controls");
            postRequest();test.press("清空当前需求");emptyRequest();
            postRequest();
            var request=inspect(Protocol.obj("topic","request"));
            String api=request.getString("api");
            var snapshot=request.getJSONObject("state");
            check(api.startsWith(SharePrompt.INTRO)&&snapshot.has("active")&&snapshot.has("running")&&
                snapshot.has("vrAvailable")&&snapshot.has("spatialAvailable"),"MCP authorized environment");
            check(api.contains("studio_main")&&api.contains("vr_frame_presented")&&
                !api.contains("请交付完整工程文件")&&!api.contains("JSON 序列化器")&&!api.contains("不要使用游戏框架"),"MCP development guidance");
            check(request.getString("prompt").equals("first client only")&&!request.getString("requestId").isEmpty(),"request");
            lifecycle("ready",true,true);
            sdkChecks();
            var state=call("operate",Protocol.obj("action","state"),false);
            check(state.getBoolean("library"),"execution missing global project access");
            check(call("operate",Protocol.obj("action","projects","text","#OpenXR"),false).has("projects"),"project lookup");
            var defaults=state.getJSONObject("windowDefaults");
            var display=defaults.getString("display");
            var mode=display.equals("normal")?"edge":"normal";
            var change=Protocol.obj("action","window","target","display","old",display,"text",mode);
            check(call("operate",change,false).getBoolean("changed"),"window default not updated");
            call("operate",change,true);
            check(call("operate",Protocol.obj("action","state"),false)
                .getJSONObject("windowDefaults").getString("display").equals(mode),"stale window default edit");
            change.put("old",mode).put("text",display);
            check(call("operate",change,false).getJSONObject("windowDefaults").toString().equals(defaults.toString()),"window restore");
            var old=click("更多选项");
            call("operate",old,true);
            check(!screen().toString().contains("运行前确认"),"obsolete run policy");
            click(a.getString(R.string.build_force_run));
            var gate=screen();
            check(gate.optBoolean("userRequired")&&gate.getJSONArray("controls").length()==0&&!a.deviceActive(),
                "force run accepted without human review");
            test.press(a.getString(R.string.ui_cancel));
            test.awaitUi(a::hasWindowFocus,"force run declined");
            test.checkpoint("force run is available, MCP cannot accept the run confirmation");
            click("AI");
            check(!screen().toString().contains("任务上限"),"retired task setting");
            test.runOnMainSync(a::rates);click("30 FPS");
            check(a.ratePreference()==30,"rate not applied");
            test.runOnMainSync(a::ai);
            check(!screen().toString().contains("权限 · "),"protected control");
            requested=Approval.MANUAL;
            choose(requested);
            check(!a.operator.remote()&&assistant.connected(),"stale approval or lost pairing");
            lifecycle("read_only",true,false);
            call("operate",Protocol.obj("action","state"),true);
            restart();
            call("operate",Protocol.obj("action","fps","value",60),false);
            check(a.ratePreference()==60,"low-risk step was blocked");
            var manual=CompletableFuture.supplyAsync(()->{
                try{return call("operate",Protocol.obj("action","run"),true);}
                catch(Exception e){throw new CompletionException(e);}
            });
            test.awaitUi(()->!a.hasWindowFocus()||manual.isDone()||a.deviceActive(),"manual action confirmation");
            check(!manual.isDone()&&!a.deviceActive(),"manual run bypass");
            test.press("取消操作");manual.get(6,TimeUnit.SECONDS);
            check(!a.deviceActive()&&!a.operator.remote(),"cancelled operation ran");
            lifecycle("read_only",true,false);
            call("operate",Protocol.obj("action","state"),true);
            test.checkpoint("manual mode allowed ordinary operations, Run required separate confirmation, declined before launch");
            requested=Approval.AUTO;
            restart();
            postRequest();
            String currentRequest=call("request",null,false).getString("requestId");
            check(!currentRequest.isEmpty()&&!currentRequest.equals(request.getString("requestId")),"old request restored");
            call("operate",Protocol.obj("action","edit","path","main.cpp","old","return 17","text","/* mcp */ return 42"),false);
            check(call("operate",Protocol.obj("action","read","path","main.cpp"),false).getString("text").contains("/* mcp */"),"readback");
            lifecycle("ready",true,true);
            test.runOnMainSync(a::codePage);
            click("运行");
            var trust=screen();
            check(trust.optBoolean("userRequired")&&trust.getJSONArray("controls").length()==0,
                "an automated click could accept a trust decision");
            test.press("取消");
            check(!a.deviceActive()&&a.operator.remote(),"unconfirmed run or lost session");
            Object sessionOwner=field(a.operator,"current");
            test.runOnMainSync(()->{
                check(a.operator.allowUiRun(sessionOwner),"live UI grant");
                a.codePage();
            });
            check(!screen().toString().contains("撤销"),"UI editor undo exposed");
            home();
            lifecycle("background",false,false);
            check(call("status",null,true).toString().contains("STUDIO_BACKGROUND"),"no pause signal");
            check(call("operate",Protocol.obj("action","edit","path","main.cpp","old","/* mcp */","text","bad"),true)
                .toString().contains("STUDIO_BACKGROUND"),"background edit not blocked");
            back();
            lifecycle("read_only",true,false);
            recreate();
            lifecycle("read_only",true,false);
            check(!assistant.codex.manualApproval()&&assistant.connected(),"lost settings or pairing on recreate");
            call("status",null,false);call("operate",Protocol.obj("action","state"),true);
            check(call("request",null,false).getString("requestId").equals(currentRequest),"lost on Home");
            call("operate",Protocol.obj("action","edit","path","main.cpp","old","/* mcp */","text","bad"),true);
            check(a.current().source().contains("/* mcp */ return 42"),"background or read-only edit");
            test.checkpoint("Home suspended reads, return and recreation remained read-only, no write replay");
            disconnect();
            pairLocal(false);emptyRequest();
            postRequest();
            var pending=composeRequest();
            var local=field(assistant,"local");
            check(!assistant.linkStatus().contains("到期"),"connection expiry");
            try(Socket stream=new Socket("127.0.0.1",mcpPort)){
                stream.setSoTimeout(5000);
                eventStream(stream);
                call("status",null,false);
            }
            test.awaitUi(()->!assistant.connected()&&!pending.isShowing(),"client exit cleanup");
            pairLocal(false);emptyRequest();
            test.runOnMainSync(assistant::close);
            previousPath=URI.create(new JSONObject(open("local")).getString("url")).getPath();
            test.press("关闭连接");
            test.awaitUi(()->{
                try{return field(local,"current")==null;}catch(Exception e){throw new AssertionError(e);}
            },"unclaimed invitation cancellation");
            pairLocal(false);emptyRequest();
            stopExecution();
            lifecycle("read_only",true,false);
            call("operate",Protocol.obj("action","state"),true);
            disconnect();
            test.checkpoint("stop revoked execution, disconnect closed listener");
        }finally{
            test.runOnMainSync(()->{assistant.close();a.loadDraft(before);a.setRate(priorRate);a.persist();a.ai();});
            try{test.waitForIdleSync();choose(prior);}finally{test.runOnMainSync(a::finish);}
        }
    }
    boolean fieldClosed(){
        try{return field(field(assistant,"session"),"wifi")==null;}catch(Exception e){throw new AssertionError(e);}
    }
}
