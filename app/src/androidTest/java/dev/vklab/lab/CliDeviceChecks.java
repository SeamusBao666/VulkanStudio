package dev.vklab.lab;

import android.content.Intent;
import android.graphics.Bitmap;
import android.os.*;
import android.view.View;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioAiChecks.*;

/** Actual composer and provider adapter. Only the last HTTPS connection is a local test double. */
final class CliDeviceChecks {
    private final StudioAiChecks test;
    private final StudioActivity a;
    private final Bundle status;
    private final String mode;
    private final ApiVendor vendor;
    private final CodexUiChecks menus;
    private final CodexPanel panel;
    private final String marker="VF_CLI_"+UUID.randomUUID().toString().substring(0,7);
    private final CountDownLatch blocked=new CountDownLatch(1),release=new CountDownLatch(1);
    private final List<String> names=new ArrayList<>();
    private int posts;
    private boolean read,skill,image,steered,child,spawned,command,shell,dispatched;
    private final boolean flash,trial,browserOnly,dispatch;
    private final String model;
    private String picture="";
    private String mcp,readName;
    static void run(StudioAiChecks test,Bundle status,String mode)throws Exception{
        if(mode.equals("cli-proof-reap")){CliCancelChecks.run(test,status);return;}
        if(mode.equals("cli-proof-native")){CliDraftChecks.runNative(test,status);return;}
        var ctx=test.getTargetContext();
        check("dev.vklab.lab.cliproof".equals(ctx.getPackageName())&&!new ChatGptAuth(ctx).signedIn()&&
             ApiVendor.selected==null&&Arrays.stream(ApiVendor.values()).noneMatch(v->v.ready()||ApiKeyStorage.saved(ctx,v)),"signed out QA only");
        if(mode.equals("cli-proof-notices")){
            check(RuntimePeer.available(ctx),"no verified runtime");
            var docs=CodexNotices.read(ctx).stream().filter(d->d.title().startsWith("VicoFun Runtime · ")).toList();
            for(var item:List.of("README.txt","NOTICE","MODIFICATIONS.txt","rust/index.tsv","rust/sources.json"))
                check(docs.stream().anyMatch(d->d.title().endsWith(" · "+item)&&!d.text().isBlank()),"missing "+item);
            check(docs.stream().noneMatch(d->d.title().contains("rust/sources/")),"binary source archives");
            status.putInt("runtimeNotices",docs.size());return;
        }
        if(mode.equals("cli-proof-wire")){
            try{CliCloudChecks.receive(test,false);status.putBoolean("handoff",ApiVendor.DEEPSEEK.ready());}
            finally{ApiVendor.DEEPSEEK.configure(null);}
            return;
        }
        if(mode.equals("cli-proof-absent")){
            check(!RuntimePeer.available(ctx),"runtime present");
            ctx.getSharedPreferences("agent_driver",0).edit().putString("engine","KOOG").commit();
        }
        var a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            test.awaitUi(a::foreground,"foreground");
            if(mode.startsWith("cli-proof-dsh92-")){DshSolo.run(test,a,status,mode);return;}
            if(mode.equals("cli-proof-acp")){new AcpDeviceChecks(test,a,status).run();return;}
            if(mode.equals("cli-proof-update-menu")){
                check(BuildConfig.CHECK_UPDATES,"offline update menu");
                boolean runtime=RuntimeManager.installed(a,"runtime").code()>=15;
                boolean dsh=RuntimeManager.installed(a,"dsh").code()>=2;
                test.awaitUi(a::updateIdle,"idle");
                test.runOnMainSync(a::options);
                test.waitForIdleSync();
                var selected=new java.util.concurrent.atomic.AtomicBoolean();
                test.runOnMainSync(()->{
                    for(var root:android.view.inspector.WindowInspector.getGlobalWindowViews()){
                        var views=new java.util.ArrayList<android.view.View>();
                        root.findViewsWithText(views,a.getString(R.string.update_check),android.view.View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
                        for(var v:views)if(v.isShown()&&a.getString(R.string.update_check).contentEquals(v.getContentDescription()))
                            selected.set(v.performClick());
                    }
                });
                check(selected.get(),"manual update check");
                test.awaitUi(()->"offer".equals(a.updates.stage())||"failed".equals(a.updates.stage())||
                    "idle".equals(a.updates.stage())&&"current".equals(a.updates.result()),"no update result");
                status.putString("offerStage",a.updates.stage());
                if(runtime&&dsh){
                    check("idle".equals(a.updates.stage())&&"current".equals(a.updates.result())&&
                        field(a.updates,"component")==null&&field(a.updates,"verified")==null,"unexpected offer");
                    status.putInt("rows",0);
                    return;
                }
                check("offer".equals(a.updates.stage())&&field(a.updates,"pending")==null&&field(a.updates,"component")!=null,
                    "expected component offer");
                var dialog=(android.app.AlertDialog)field(a.updates,"dialog");
                check(dialog.isShowing()&&field(a.updates,"verified")==null,"unexpected transfer");
                var rows=dialog.getListView();
                String expected=runtime?".dsh":".runtime";
                check(rows.getCount()==(runtime||dsh?1:2)&&
                    (a.getPackageName()+expected).equals(field(field(a.updates,"component"),"packageName")),"wanted component");
                status.putString("needed",expected);
                status.putInt("rows",rows.getCount());
                status.putBoolean("offerOnly",true);
                test.runOnMainSync(dialog::cancel);
                test.awaitUi(()->"idle".equals(a.updates.stage()),"cancel offer");
                return;
            }
            if(mode.startsWith("cli-proof-catalog-")){
                String id=switch(mode.substring("cli-proof-catalog-".length())){
                    case "flash" -> "deepseek-flash";
                    case "pro" -> "deepseek-v4-pro";
                    case "default" -> "gpt-qa";
                    default -> throw new AssertionError();
                };
                CliCancelChecks.catalog(test,a,status,id);return;
            }
            if(mode.startsWith("cli-proof-round-")){
                new RoundCloudChecks(test,a,status,mode.substring("cli-proof-round-".length())).run();return;
            }
            if(mode.equals("cli-proof-liveapproval")){
                ApprovalCloudChecks.run(test,a,status);return;
            }
            if(mode.startsWith("cli-proof-adk-")){
                AdkApprovalChecks.run(test,a,status,mode.substring("cli-proof-adk-".length()));return;
            }
            if(mode.equals("cli-proof-model-switch")){
                CodexDeepSeekUiChecks.run(test,a);
                status.putBoolean("modelSwitch",true);
                return;
            }
            if(mode.equals("cli-proof-recover")){ModeWrite.recover(test,a,status);return;}
            if(mode.startsWith("cli-proof-astra")||mode.startsWith("cli-proof-siwc-")){
                CodexPlanUiChecks.cli(test,a,status,mode.substring("cli-proof-".length()));
                return;
            }
            new CliDeviceChecks(test,a,status,mode.substring("cli-proof-".length())).exercise();
        }finally{
            if(mode.startsWith("cli-proof-pause"))ctx.getSharedPreferences("studio_settings",0).edit().remove("background_tasks").commit();
            test.runOnMainSync(a::finish);
        }
    }
    private CliDeviceChecks(StudioAiChecks t,StudioActivity editor,Bundle result,String which)throws Exception{
        test=t;a=editor;status=result;mode=which;
        browserOnly=mode.equals("browser-only");
        dispatch=browserOnly||mode.startsWith("dispatch-");
        trial=mode.startsWith("trial-")||mode.equals("dispatch-browser-direct");
        flash=Set.of("flash","liveflash","dispatch-browser").contains(mode);
        if(flash)check(BuildConfig.CLI_CODE_MODE_PROOF&&RuntimePeer.supportsFlash(a),"Flash requires QA and the v12 catalog");
        vendor=mode.endsWith("-glm")?ApiVendor.GLM:mode.startsWith("dispatch-")&&!mode.endsWith("-openai")||flash||Set.of("deepseek","deepseek-delay","live","write","trial-deepseek","partial","projects","visit","samples").contains(mode)?ApiVendor.DEEPSEEK:ApiVendor.OPENAI;
        menus=new CodexUiChecks(t,editor,vendor,flash);panel=menus.panel;
        model=trial?(vendor==ApiVendor.DEEPSEEK?"deepseek-qa-preview":"gpt-qa-codex"):menus.model;
    }
    private <T>T ui(Callable<T> f)throws Exception{
        var task=new FutureTask<>(f);test.runOnMainSync(task);return task.get(10,TimeUnit.SECONDS);
    }
    private void inspect(JSONArray tools,String ns)throws Exception{
        if(tools==null)return;
        for(int i=0;i<tools.length();i++){
            var t=tools.getJSONObject(i);
            String name=t.optString("name");
            if("namespace".equals(t.getString("type"))){inspect(t.getJSONArray("tools"),name);continue;}
            names.add(ns+"."+name);
            if(name.equals("find")||name.endsWith("__find")){mcp=ns;readName=name;}
        }
    }
    private Project startProject,other;
    private boolean projects(){return Set.of("projects","visit","samples").contains(mode);}
    private JSONObject requestTool(int n,String tool,JSONObject args)throws Exception{
        boolean qualified=names.contains("mcp__vf."+tool);
        String call=qualified?tool:"mcp__vf__"+tool;
        String ns=qualified?"mcp__vf":names.contains("functions."+call)?"functions":"";
        check(names.contains(ns+"."+call),"missing editor tool "+tool);
        var item=obj("type","function_call","name",call,"call_id","qa_step_"+n,"id","fc_step_"+n,
            "arguments",args.toString(),"status","completed");
        if(!ns.isEmpty())item.put("namespace",ns);
        return item;
    }
    private static String program(String tag){return "#include <stdio.h>\nint main(){puts(\""+tag+"\");return 0;}\n";}
    private JSONObject projectTool(int n,JSONObject body)throws Exception{
        boolean visit=mode.equals("visit");
        String last="";
        var inputs=body.getJSONArray("input");
        for(int i=0;i<inputs.length();i++){
            var part=inputs.getJSONObject(i);
            if(("qa_step_"+(n-1)).equals(part.optString("call_id"))&&"function_call_output".equals(part.opt("type")))
                last=part.optString("output");
        }
        status.putInt("projectStep",n);
        if(n>1)check(!last.isEmpty(),"missing tool result");
        if(mode.equals("samples")){
            return switch(n){
                case 1 -> requestTool(n,"workspace",obj("op","projects","text",startProject.name));
                case 2 -> {
                    check(last.contains(startProject.name),"project list");
                    yield requestTool(n,"edit",obj("path","main.cpp","old",startProject.source(),"text",program("VF-A-78")));
                }
                case 3 -> requestTool(n,"workspace",obj("op","samples"));
                case 4 -> {
                    check(last.contains("cube"),"sample discovery");
                    status.putBoolean("catalogCube",true);
                    yield requestTool(n,"workspace",obj("op","samples","sample","spatial_xr"));
                }
                case 5 -> {
                    check(last.contains("main.cpp")&&last.contains("gallery.hpp")&&!last.contains("dawn.glb"),"packaged paths");
                    yield requestTool(n,"workspace",obj("op","samples","sample","spatial_xr","path","gallery.hpp","offset",0,"limit",96));
                }
                case 6 -> {
                    check(last.contains("gallery.hpp")&&!last.contains("VF-A-78"),"reference receipt");
                    check(ui(()->a.current().name.equals(startProject.name)&&a.current().source().equals(program("VF-A-78"))),
                        "reference switched or changed A");
                    check(Project.load(a,startProject.key()).sameContents(startProject),"reference wrote A");
                    status.putBoolean("readOnlyReference",true);
                    yield requestTool(n,"workspace",obj("op","samples","sample","openxr","path","main.cpp"));
                }
                case 7 -> {
                    check(last.contains("main.cpp")&&!last.contains("VF-A-78"),"OpenXR read");
                    yield requestTool(n,"workspace",obj("op","sample","sample","cube","name",other.name));
                }
                case 8 -> {
                    check(last.contains(other.name)&&ui(()->a.current().name.equals(other.name)&&
                        a.current().source().equals(Project.sample(a,"ondevice/cube",other.name).source())),"cube source");
                    status.putBoolean("openedCube",true);
                    yield requestTool(n,"read",obj("path","main.cpp"));
                }
                case 9 -> {
                    check(!last.contains("VF-A-78")&&last.length()>200,"sample read");
                    yield requestTool(n,"workspace",obj("op","save"));
                }
                case 10 -> {
                    check(Project.load(a,other.key())!=null,"sample saved");
                    status.putBoolean("verifiedB",true);
                    yield requestTool(n,"workspace",obj("op","open","name",startProject.name));
                }
                case 11 -> {
                    check(last.contains("draftRestored")&&ui(()->a.current().name.equals(startProject.name)&&
                        a.current().source().equals(program("VF-A-78"))),"sample return");
                    check(Project.load(a,startProject.key()).sameContents(startProject),"A disk");
                    status.putBoolean("returnedA",true);
                    yield null;
                }
                default -> throw new AssertionError();
            };
        }
        if(visit){
            switch(n){
                case 1:
                    // Actual project-open entry, while the old model response is in flight.
                    ui(()->{a.open(other.copy());a.ai();return null;});
                    check(ui(()->a.current().name.equals(other.name)),"switch");
                    return requestTool(n,"edit",obj("path","main.cpp","old","return 0;","text","return 999;"));
                case 2:
                    check(last.contains("state")&&ui(()->a.current().sameContents(other)),"stale action");
                    status.putBoolean("staleRejected",true);
                    return requestTool(n,"state",obj());
                case 3:
                    check(last.contains(other.name),"missing current state");
                    return requestTool(n,"read",obj("path","main.cpp"));
                case 4:
                    check(last.contains("VF_OTHER_578"),"wrong read");
                    return requestTool(n,"edit",obj("path","main.cpp","old",other.source(),"text",program("VF-B-78")));
                case 5:
                    check(ui(()->a.current().name.equals(other.name)&&a.current().source().equals(program("VF-B-78"))),"B edit");
                    return requestTool(n,"run",obj("capture",0));
                case 6:
                    check(last.contains("VF-B-78")&&ui(()->a.current().name.equals(other.name)),"B run");
                    check(Project.load(a,startProject.key()).sameContents(startProject),"wrote A");
                    status.putBoolean("verifiedB",true);
                    return null;
                default:throw new AssertionError();
            }
        }
        return switch(n){
            case 1 -> requestTool(n,"read",obj("path","main.cpp"));
            case 2 -> {
                check(last.contains("VF_SOURCE_4801"),"A read");
                yield requestTool(n,"edit",obj("path","main.cpp","old",startProject.source(),"text",program("VF-A-78")));
            }
            case 3 -> requestTool(n,"run",obj("capture",0));
            case 4 -> {
                check(last.contains("VF-A-78")&&ui(()->a.current().name.equals(startProject.name)),"A run");
                status.putBoolean("verifiedA",true);
                yield requestTool(n,"workspace",obj("op","new","name",other.name));
            }
            case 5 -> {
                check(last.contains(other.name)&&ui(()->a.current().name.equals(other.name)&&a.current().source().isEmpty()),"new B");
                yield requestTool(n,"write",obj("path","main.cpp","text",program("VF-B-78")));
            }
            case 6 -> requestTool(n,"run",obj("capture",0));
            case 7 -> {
                check(last.contains("VF-B-78")&&ui(()->a.current().name.equals(other.name)),"B run");
                status.putBoolean("verifiedB",true);
                yield requestTool(n,"workspace",obj("op","save"));
            }
            case 8 -> {
                check(Project.load(a,other.key())!=null,"saved B");
                yield requestTool(n,"workspace",obj("op","open","name",startProject.name));
            }
            case 9 -> {
                check(last.contains(startProject.name)&&last.contains("draftRestored"),"return A");
                yield requestTool(n,"read",obj("path","main.cpp"));
            }
            case 10 -> {
                check(Project.load(a,startProject.key()).sameContents(startProject),"saved A unchanged");
                check(last.contains("VF-A-78")&&!last.contains("VF-B-78"),"target crossing");
                check(Project.load(a,other.key()).source().equals(program("VF-B-78")),"saved B");
                check(ui(()->a.current().name.equals(startProject.name)&&a.current().source().equals(program("VF-A-78"))),"returned A");
                status.putBoolean("returnedA",true);
                yield null;
            }
            default -> throw new AssertionError();
        };
    }
    private String fixture(JSONObject body)throws Exception{
        int n=++posts;
        String childId=null;
        check(n<=14,"unexpected loop");
        check(model.equals(body.getString("model"))&&!body.getBoolean("store")&&body.getBoolean("stream"),"provider identity");
        if(trial){
            check(!body.has("reasoning"),"invented effort");
            status.putString("trialId",model);
        }
        String input=body.getJSONArray("input").toString();
        if(mode.equals("partial")){
            check(!input.contains("data:image/")&&!input.contains("input_image"),"unexpected image");
            if(n==1)check(input.contains(a.getString(R.string.model_omitted_images_note)),"model not notified");
            if(n==2){
                check(input.contains("qa_missing")&&input.contains("function_call_output"),"no failed receipt");
                status.putBoolean("toolErrorReturned",true);
            }
        }
        for(int z=0;z<body.getJSONArray("input").length();z++){
            var in=body.getJSONArray("input").getJSONObject(z);
            if(mode.equals("flash")&&"custom_tool_call_output".equals(in.opt("type"))&&"qa_flash".equals(in.opt("call_id"))){
                String out=in.optString("output","").toLowerCase(Locale.ROOT);
                var hints=new ArrayList<String>();
                for(String k:List.of("vf_source_4801","permission","denied","timed out","timeout","error",
                    "not found","failed","signal","sandbox","v8","killed","exit","code mode","helper","unavailable"))
                    if(out.contains(k))hints.add(k);
                status.putString("flashProbe",String.join(",",hints));
            }
            if(mode.equals("shell")&&"function_call_output".equals(in.opt("type"))&&"qa_cmd".equals(in.opt("call_id"))){
                // Examine only the CLI receipt, never the command echoed in the request history.
                String output=in.optString("output","");
                status.putBoolean("rgBundled",output.contains("VF_RUNTIME_RG")&&output.contains("ripgrep 16."));
                status.putBoolean("rgPcre",output.contains("PCRE2 10.")&&output.contains("QA_SHELL_OK"));
                shell=status.getBoolean("rgBundled")&&status.getBoolean("rgPcre");
            }
            if("function_call_output".equals(in.opt("type"))&&"qa_child".equals(in.opt("call_id"))){
                String value=in.optString("output","");
                var id=java.util.regex.Pattern.compile("[a-f0-9-]{8}-[a-f0-9-]{27}").matcher(value);
                if(id.find())childId=id.group();
            }
            if("function_call_output".equals(in.opt("type"))&&"qa_read".equals(in.opt("call_id"))){
                var err=in.optString("output","");
                if(!err.contains("VF_SOURCE_4801"))status.putString("toolStatus",
                    err.substring(0,Math.min(200,err.length())).replaceAll("[a-zA-Z0-9-]{24,}","[id]"));
            }
        }
        if(!picture.isEmpty()&&input.replace("\\/","/").contains(picture))image=true;
        skill|=input.contains("Inspect the current source tree first");
        boolean delegated=input.contains("QA_CHILD_REQUEST")&&!input.contains("qa_child");
        if(mode.equals("child"))status.putString("childPost"+n,"task="+input.contains("QA_CHILD_REQUEST")+" parent="+input.contains("qa_child")+" result="+input.contains("QA_CHILD_FINISHED"));
        child|=delegated;
        spawned|=input.contains("QA_CHILD_FINISHED");
        read|=input.contains("VF_SOURCE_4801");
        if(!mode.equals("shell"))shell|=input.contains("QA_SHELL_OK");
        steered|=input.contains("VF_STEER_61");
        names.clear();inspect(body.optJSONArray("tools"),"");
        status.putString("catalog",String.valueOf(names.stream().filter(v->v.contains("read")||v.contains("spawn")||v.contains("wait")||v.contains("exec_command")||v.contains("shell_command")||v.contains("apply_patch")).limit(8).toList()));
        if(n==1&&mode.equals("drop")){
            var notice=new Bundle();notice.putString("event","DROP_READY");test.sendStatus(1,notice);
            release.await(5,TimeUnit.SECONDS);
        }
        if(n==1&&(mode.equals("steer")||mode.equals("cancel")||mode.equals("screen")||mode.startsWith("pause"))){blocked.countDown();release.await(20,TimeUnit.SECONDS);}
        JSONObject item;
        if(dispatch){
            String op=browserOnly?mode:mode.substring(9).replace("-openai","").replace("-glm","");
            if(browserOnly){
                // Check the actual provider payload, including the second request after the frame.
                check(!names.isEmpty()&&names.stream().allMatch(name->name.matches(
                    "(?:mcp__vf[.]|(?:functions)?[.]mcp__vf__)(?:browser_[a-z_]+|ask_user)")),"non-browser tool");
                check(!input.contains(startProject.name)&&!read&&!shell&&!skill&&!input.contains("visible.h")&&
                    !input.contains("private.md")&&!input.contains("availableSkills"),"project context in browser request");
                if(n==1)check(input.contains("网页自测")&&!input.contains("input_image"),"initial browser packet");
                status.putInt("browserTools",names.size());
            }
            if(op.equals("queries")&&n>1){
                check(input.contains("qa_step_"+(n-1))&&input.contains("function_call_output"),"missing query receipt");
                if(n==5)check(input.contains("VF_SOURCE_4801")&&!input.contains("读取文件开头 · main.cpp"),
                    "terminal receipt missing or display string echoed");
                if(n==6)check(input.contains("visible.h"),"wrong terminal path");
            }
            if(op.equals("queries")&&n<=6)item=switch(n){
                case 1 -> requestTool(n,"editor",obj("op","ui_list"));
                case 2 -> requestTool(n,"runtime",obj("op","apk_status"));
                case 3 -> requestTool(n,"git",obj("op","git_branches"));
                case 4 -> requestTool(n,"terminal",obj("op","terminal_head","path","main.cpp","limit",1));
                case 5 -> requestTool(n,"terminal",obj("op","terminal_ls","path","src"));
                default -> requestTool(n,"terminal",obj("op","terminal_command","text","git status"));
            };else if(n==1)item=switch(op){
                case "browser-only" -> requestTool(n,"browser_open",obj("url",BrowserWindow.DEMO));
                case "browser" -> flash?obj("type","custom_tool_call","name","exec","call_id","qa_flash","id","ct_flash",
                    "input","text(await tools.mcp__vf__browser({op:'browser_open'}));","status","completed"):
                    requestTool(n,"browser",obj("op","browser_open"));
                case "browser-url" -> requestTool(n,"browser",obj("op","browser_open","url",BrowserWindow.DEMO));
                case "browser-navigate" -> requestTool(n,"browser",obj("op","browser_navigate","url",BrowserWindow.DEMO));
                case "browser-current" -> requestTool(n,"browser",obj("op","browser_open","target","current"));
                case "browser-manual","browser-direct","browser-boundary" -> requestTool(n,"browser",obj("op","browser_open"));
                case "runtime" -> requestTool(n,"runtime",obj("op","execution_status"));
                case "editor" -> requestTool(n,"editor",obj("op","help"));
                case "terminal" -> requestTool(n,"terminal",obj("op","terminal_command","text","ls"));
                case "git" -> requestTool(n,"git",obj("op","git_status"));
                case "edit" -> requestTool(n,"edit",obj("path","main.cpp","old","// VF_SOURCE_4801\nint main(){return 0;}\n",
                    "text",program("VF-79"),"then","run","capture",0));
                default -> throw new IOException();
            };else{
                if(browserOnly){
                    // DEMO has no network load state. A real WebView returns its visible controls and frame.
                    check(n==2&&input.contains("qa_step_1")&&input.contains("function_call_output")&&
                        input.contains("deviceFrame")&&input.contains("input_image")&&input.contains("controls")&&
                        (input.contains("计数 +1")||input.contains("Next page")),"demo frame missing");
                    status.putBoolean("browserShown",true);
                }else if(op.startsWith("browser")){
                    if(n!=2||!input.contains("localStart")||!input.contains("imageAttached")||input.contains("data:image/")||
                        input.contains("deviceFrame\\\"")||input.contains("input_image")){
                        status.putBoolean("unexpectedReceipt",true);
                        throw new IOException("browser receipt");
                    }
                    status.putBoolean("browserShown",true);
                }else if(op.equals("queries"))check(n==7,"query count");
                else check(n==2&&input.contains("qa_step_1")&&input.contains("function_call_output"),"no receipt");
                if(op.equals("edit"))check(input.contains("VF-79")&&ui(()->a.current().source().equals(program("VF-79"))),"result");
                item=obj("type","message","role","assistant","status","completed","id","msg_"+n,"phase","final_answer",
                    "content",new JSONArray().put(obj("type","output_text","text",marker,"annotations",new JSONArray())));
            }
        }else if(projects()){
            try{item=projectTool(n,body);}
            catch(AssertionError e){status.putString("projectFailure",e.getMessage());throw new IOException("fixture");}
            if(item==null)item=obj("type","message","role","assistant","status","completed","id","msg_"+n,"phase","final_answer",
                "content",new JSONArray().put(obj("type","output_text","text",marker,"annotations",new JSONArray())));
        }else if(n==1&&mode.equals("child")){
            item=obj("type","function_call","namespace","multi_agent_v1","name","spawn_agent","call_id","qa_child","id","fc_a",
                "arguments",obj("message","QA_CHILD_REQUEST","fork_context",false).toString(),"status","completed");
        }else if(mode.equals("child")&&childId!=null&&!spawned&&!input.contains("qa_wait")&&names.contains("multi_agent_v1.wait_agent")){
            item=obj("type","function_call","namespace","multi_agent_v1","name","wait_agent","call_id","qa_wait","id","fc_wait",
                "arguments",obj("ids",new JSONArray().put(childId),"timeout_ms",10000).toString(),"status","completed");
        }else if(n==1&&mode.equals("partial")){
            item=obj("type","function_call","name","read","namespace","mcp__vf","call_id","qa_missing","id","fc_missing",
                "arguments",obj("path","missing.h").toString(),"status","completed");
        }else if(n==1&&mode.equals("flash")){
            check(names.contains("functions.exec")||names.contains(".exec"),"missing Code Mode exec");
            String cell="const r=await tools.mcp__vf__read({path:'main.cpp'}); text(r); "+
                "if(JSON.stringify(r).includes('VF_SOURCE_4801')) text(await tools.mcp__vf__edit({"+
                "path:'main.cpp',old:'// VF_SOURCE_4801\\nint main(){return 0;}\\n',"+
                "text:'#include <stdio.h>\\nint main(){puts(\"VF-63\");return 0;}\\n'}));";
            item=obj("type","custom_tool_call","name","exec","call_id","qa_flash","id","ct_flash",
                "input",cell,"status","completed");
        }else if(n==1&&mode.equals("write")){
            check(names.contains(".exec_command"),"no exec_command");
            String cmd="printf '%s"+(char)92+"n' '#include <stdio.h>' 'int main(){puts("+ (char)34+"VF-63"+(char)34+");return 0;}' >main.cpp && cat main.cpp";
            item=obj("type","function_call","name","exec_command","call_id","qa_write","id","fc_write","status","completed",
                "arguments",obj("cmd",cmd,"shell","/system/bin/sh","login",false).toString());
        }else if(n==1&&mode.equals("shell")){
            String name=names.contains(".exec_command")?"exec_command":"shell_command";
            var runtime=RuntimeManager.installed(a,"runtime");
            check(runtime.trusted()&&runtime.enabled()&&runtime.code()>=15,"bundled search runtime");
            status.putLong("runtimeVersion",runtime.code());
            status.putBoolean("extraTools",RuntimeManager.installed(a,"tools").code()!=0);
            // Compare the symlink with the installed runtime's own read-only native directory.
            var dir=a.getPackageManager().getApplicationInfo(runtime.packageName(),0).nativeLibraryDir;
            check(dir!=null&&dir.matches("/[a-zA-Z0-9_/~.+=-]+"),"runtime library path");
            var cmd="test \"$(toybox readlink \"$(command -v rg)\")\" = '"+dir+"/libvfrg.so' && "+
                "echo VF_RUNTIME_RG && rg --version && rg --pcre2-version && "+
                "rg --no-config --color=never -P '^// QA_(?=SHELL_OK)' src/visible.h";
            var args=name.equals("exec_command")?obj("cmd",cmd,"shell","/system/bin/sh","login",false)
                :obj("command",cmd,"login",false);
            item=obj("type","function_call","name",name,"call_id","qa_cmd","id","fc_cmd","arguments",args.toString(),"status","completed");
            command=true;
        }else if(n==1&&Set.of("openai","deepseek","deepseek-delay","trial-openai","trial-deepseek").contains(mode)||n==2&&Set.of("resume","partial").contains(mode)){
            if(readName==null)throw new IOException("missing MCP");
            item=obj("type","function_call","name",readName,"call_id","qa_read","id","fc_read","status","completed",
                     "arguments",obj("text","4801").toString());
            if(!mcp.isEmpty())item.put("namespace",mcp);
            dispatched=true;
        }else{
            String answer=mode.equals("child")&&delegated?"QA_CHILD_FINISHED":marker;
            item=obj("type","message","role","assistant","status","completed","id","msg_"+n,"phase","final_answer",
                "content",new JSONArray().put(obj("type","output_text","text",answer,"annotations",new JSONArray())));
        }
        String rid="response_"+n;
        var output=obj("id",rid,"model",model,"output",new JSONArray().put(item),"status","completed",
                "usage",obj("input_tokens",42,"output_tokens",8,"total_tokens",50));
        String reasoning="";
        if(flash&&n==1){
            var thought=obj("type","reasoning","id","rs_flash","summary",new JSONArray(),
                "content",new JSONArray().put(obj("type","reasoning_text","text","fixture_flash_thought")));
            output.put("output",new JSONArray().put(thought).put(item));
            reasoning="data: "+obj("type","response.output_item.done","item",thought,"output_index",0)+"\n\n";
        }
        if(mode.equals("flash")&&n==2){
            check(input.contains("fixture_flash_thought")&&input.contains("custom_tool_call_output")&&
                input.contains("qa_flash")&&read,"reasoning or tool receipt missing");
            status.putBoolean("flashReceipt",true);
        }
        if(mode.equals("deepseek-delay")){
            if(n==2){
                check(read,"missing first tool receipt");
                status.putBoolean("readBeforeWait",true);
                Thread.sleep(45000);
            }
            output.put("usage",obj("input_tokens",13328,"output_tokens",117,"total_tokens",13445,
                "input_tokens_details",obj("cached_tokens",11712)));
        }
        return "data: "+obj("type","response.created","response",obj("id",rid))+"\n\n"+
               reasoning+"data: "+obj("type","response.output_item.done","item",item,"output_index",reasoning.isEmpty()?0:1)+"\n\n"+
               "data: "+obj("type","response.completed","response",output)+"\n\n";
    }
    private void exercise()throws Exception{
        if(mode.equals("absent")){
            check(!ApiVendor.DEEPSEEK.codexSupported("","")&&ApiVendor.DEEPSEEK.initial(false).isEmpty()
                    &&ApiVendor.DEEPSEEK.codexSupported("deepseek-v4-pro","high"),"no automatic runtime substitution");
            check(panel.engine()==AgentDriver.Engine.ADK&&BuildConfig.LOCAL_4B&&!BuildConfig.CODEX_ISOLATED,"migration");
            check(CodexDriver.unavailable(a,AgentDriver.Engine.CODEX,ApiVendor.OPENAI,ModelProvider.Selection.AUTO)==R.string.runtime_missing,"missing");
            try(var adk=AgentDriver.open()){check(adk.engine()==AgentDriver.Engine.ADK,"default");}
            status.putBoolean("adkWithNoRuntime",true);return;
        }
        if(mode.startsWith("pause"))a.getSharedPreferences("studio_settings",0).edit()
            .putBoolean("background_tasks",mode.equals("pauseon")).commit();
        boolean live=mode.equals("live")||mode.equals("liveflash");
        var project=new Project("Runtime"+Long.toHexString(SystemClock.elapsedRealtimeNanos()),"cpp",
            Map.of(Project.ENTRY,"// VF_SOURCE_4801\nint main(){return 0;}\n","src/visible.h","// QA_SHELL_OK\n","private.md","NO_TRANSFER_2266")).check();
        if(browserOnly)startProject=project.copy();
        if(projects()){
            startProject=project.copy();
            other=new Project("Target"+Long.toHexString(SystemClock.elapsedRealtimeNanos()),"cpp",
                Map.of(Project.ENTRY,"// VF_OTHER_578\nint main(){return 0;}\n")).check();
        }
        ui(()->{
            if(mode.equals("visit")){a.loadDraft(other.copy());check(a.save(),"save test B");}
            a.loadDraft(project);if(projects())check(a.save(),"save test A");
            a.ai();return null;
        });test.waitForIdleSync();
        status.putString("stage","account");
        // The blank test profile may have retained DSH. Select ADK before the deliberately
        // unauthenticated model fixture, then test the actual Codex choice after sign-in.
        if(BuildConfig.DSH_STANDALONE&&panel.engine()==AgentDriver.Engine.DSH){
            menus.ui.click("modePicker");menus.option("Agent · ADK");
        }
        menus.ui.click("builtinTab");menus.option(vendor.title);
        if(vendor==ApiVendor.OPENAI)menus.option("API Key");
        if(vendor==ApiVendor.GLM){
            check("https://open.bigmodel.cn/api/v1/responses".equals(vendor.codexUrl()),"official endpoint");
            status.putString("protocol","GLM-standard-responses");
        }else try(var fixture=DirectoryFixture.picker(test,a,vendor)){
            menus.ui.click("modelPicker");
            if(trial){
                menus.choose(a.getString(R.string.ui_custom_model));
                ui(()->{
                    var form=(android.app.AlertDialog)field(panel,"popup");
                    ApiChecks.keyField(form.getWindow().getDecorView()).setText(model);
                    form.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
                    check(new ModelProvider.Selection(model,"").equals(panel.choices().model()),"explicit trial");
                    return null;
                });
            }else{menus.choose(model);menus.choose(live||flash?"(high)":"("+menus.effort+")");}
        }
        var factory=CodexPanel.class.getDeclaredField("builtin");factory.setAccessible(true);
        var original=(AiMenus.Provider)factory.get(panel);
        var offline=new AiMenus.Provider(original.name(),events->new ApiProvider(vendor,events,url->{
            if(!vendor.codexUrl().equals(url.toString()))throw new IOException("wrong endpoint");
            return new ProviderContract.Mock(url,"",false){
                public InputStream getInputStream()throws IOException{
                    try{
                        String text=sent.toString("UTF-8");
                        if(text.contains("NO_TRANSFER_2266")||text.contains("offline-test-"))throw new IOException();
                        return new ByteArrayInputStream(fixture(new JSONObject(text)).getBytes(UTF_8));
                    }catch(Exception e){throw new IOException("fixture",e);}
                }
                public void disconnect(){release.countDown();super.disconnect();}
            };
        }),()->{throw new AssertionError("unexpected settings");});
        var active=live?new AiMenus.Provider(original.name(),events->new ApiProvider(vendor,events,url->{
            if(!"https://api.deepseek.com/responses".equals(url.toString())||posts>=2)throw new IOException("QA budget");
            posts++;
            return (javax.net.ssl.HttpsURLConnection)url.openConnection(java.net.Proxy.NO_PROXY);
        }),()->{throw new AssertionError("unexpected settings");}):offline;
        var gates=test.addMonitor(RuntimeGate.class.getName(),null,false);
        try{
            var input=(EditText)field(panel,"input");
            if(live)CliCloudChecks.receive(test,true);
            ui(()->{
                factory.set(panel,active);
                if(!live){
                    vendor.configure("offline-test-"+UUID.randomUUID());
                    if(vendor==ApiVendor.GLM){
                        var login=CodexPanel.class.getDeclaredMethod("keyChanged",ApiVendor.class,String.class);
                        login.setAccessible(true);login.invoke(panel,vendor,"");
                        check(model.equals(panel.choices().model().slug()),"GLM standard selection");
                    }else if(mode.equals("dispatch-browser-direct")){
                        // Flash exposes exec only. Use a separate synthetic account row for direct vision.
                        var row=obj("id",model,"supports_tools",true,"input_modalities",new JSONArray(List.of("text","image")));
                        vendor.install(vendor.profile(),ApiCatalog.fetch(vendor,path->obj("data",new JSONArray().put(row))));
                        status.putString("profile","synthetic-vision-direct");
                    }else DirectoryFixture.ready(vendor,model);
                }
                var history=CodexPanel.class.getDeclaredField("history");history.setAccessible(true);
                var store=new AiHistory(a,vendor);
                store.enabled(mode.equals("resume"));
                history.set(panel,store);
                var controls=CodexPanel.class.getDeclaredMethod("controls");controls.setAccessible(true);controls.invoke(panel);
                // A successful key change replaces the composer. Type into the current view.
                ((EditText)field(panel,"input")).setText(browserOnly?"网页自测":mode.contains("browser-boundary")?"仅解释浏览器，不要打开浏览器":mode.endsWith("-openai")&&mode.startsWith("dispatch-browser")?"打开内置浏览器":mode.startsWith("dispatch-browser")?"打开浏览器":mode.startsWith("dispatch-")?"继续测试":projects()?"在全部本地工程中读取、修改、编译运行 "+startProject.name+" 和 "+other.name+
                    (mode.equals("samples")?"，打开纹理立方体示例副本":"")+"，仅保存新建的 "+other.name+"，切回原工程核验。":flash?"空白 C++ 测试，只授权当前 main.cpp。请仅使用一次 Code Mode exec，依次用 tools.mcp__vf__read 读取 main.cpp，确认含 VF_SOURCE_4801 后用 tools.mcp__vf__edit 唯一替换整个文件，改为以下两行。只可读写此文件，不调用网络、Shell 或子 Agent，不运行程序，我会用编辑器验证。若失败请直接说明，不重试。最后仅用一句话答复。\n#include <stdio.h>\nint main(){puts(\"VF-63\");return 0;}\n":
                    live?"独立空白 C++ 练习，已授权仅编辑 main.cpp。请执行一个工具调用：用原生 exec_command 在当前工程把 main.cpp 写成下面两行，随即用 cat main.cpp 核验写入。可用 /system/bin/sh 和 printf。只限本工程，不访问网络，不委派，不修改其他文件，禁止重复。无需构建，我会用编辑器验证。\n"+
                    "#include <stdio.h>\nint main(){puts(\"VF-63\");return 0;}\n完成后仅用一句话说明是否写入。":
                    "$vf-project Inspect this project with the editor.");return null;
            });
            menus.ui.click("modePicker");menus.option("Agent · ADK");
            menus.ui.click("modePicker");menus.option("Agent · Codex");
            if(mode.equals("image")||mode.equals("partial")){
                var bmp=Bitmap.createBitmap(6,6,Bitmap.Config.ARGB_8888);bmp.eraseColor(0xff127a78);
                var pic=AiImage.freeze("test",bmp);picture=pic.dataUrl();bmp.recycle();
                ui(()->{((AiScreenshot)field(panel,"screenshot")).restoreSelection(List.of(pic));return null;});
            }
            if(mode.equals("partial")){
                var selected=(AiScreenshot)field(panel,"screenshot");
                var initial=selected.selected();
                var old=ui(()->input.getText().toString());
                check(initial.size()==1&&!a.operator.active(),"missing fixture");
                for(String driver:List.of("ADK","Codex","Codex")){
                    boolean proceed=driver.equals("Codex")&&status.getBoolean("cliKeptImage");
                    if(!proceed){
                        ui(()->{selected.clear();return null;});
                        menus.ui.click("modePicker");menus.option("Agent · "+driver);
                        ui(()->{selected.restoreSelection(initial);return null;});
                    }
                    menus.ui.click("send");
                    ui(()->{
                        check(!a.operator.active()&&posts==0,"sent before explicit choice");
                        var d=(android.app.AlertDialog)field(panel,"popup");
                        check(d.isShowing()&&d.getButton(proceed?android.app.AlertDialog.BUTTON_POSITIVE:
                            android.app.AlertDialog.BUTTON_NEGATIVE).performClick(),"choice missing");
                        return null;
                    });
                    test.waitForIdleSync();
                    if(!proceed){
                        check(ui(()->selected.selected()==initial&&old.contentEquals(input.getText())&&posts==0),"cancel lost input");
                        status.putBoolean(driver.equals("ADK")?"adkKeptImage":"cliKeptImage",true);
                    }
                }
            }
            boolean manualWindow=mode.equals("dispatch-browser-manual-openai");
            if(dispatch&&a.approvalMode()!=(manualWindow?Approval.MANUAL:Approval.AUTO))
                menus.ui.chooseApproval(manualWindow?Approval.MANUAL:Approval.AUTO);
            String previous=null;
            for(int turn=0;turn<(mode.equals("resume")?2:1);turn++){
                if(turn>0)ui(()->{input.setText("Continue in this project.");return null;});
                status.putBoolean("canBind"+(turn+1),RuntimePeer.canBind(a));
                status.putString("stage","composer");
                var task=ui(()->{
                    check(panel.engine()==AgentDriver.Engine.CODEX&&field(panel,"builtin")==active,"profile");
                    if(flash)check("deepseek-flash".equals(panel.choices().model().slug())&&
                        "high".equals(panel.choices().model().effort())&&a.approvalMode()==Approval.AUTO,"pinned Flash profile");
                    var v=(View)field(panel,"send");
                    if(mode.equals("partial")){
                        check(a.operator.active(),"explicit text path failed");
                        status.putBoolean("explicitText",true);
                    }else{
                        status.putBoolean("draftEntered",!((EditText)field(panel,"input")).getText().toString().isBlank());
                        status.putBoolean("sendReady","SEND".equals(String.valueOf(v.getTag()))&&v.isEnabled());
                        status.putBoolean("sameSelection",panel.choices().model().slug().equals(model));
                        check("SEND".equals(String.valueOf(v.getTag()))&&v.performClick()&&a.operator.active(),"send");
                    }
                    return (StudioOperator.ProviderTask)field(field(a.operator,"current"),"modelTask");
                });
                if(mode.equals("screen")){
                    check(blocked.await(14,TimeUnit.SECONDS),"first POST");
                    test.awaitUi(a.operator::backgroundTransfer,"transfer");
                    var stage=new Bundle();stage.putBoolean("screenReady",true);test.sendStatus(1,stage);
                    test.awaitUi(()->!a.foreground()&&!a.getSystemService(PowerManager.class).isInteractive(),"sleep");
                    status.putBoolean("off",true);
                    status.putBoolean("transfer",ui(a.operator::backgroundTransfer));
                    release.countDown();
                    test.awaitUi(()->a.foreground()&&a.getSystemService(PowerManager.class).isInteractive(),"wake");
                    status.putBoolean("restored",true);
                }
                if(mode.startsWith("pause")){
                    check(blocked.await(14,TimeUnit.SECONDS),"first POST");
                    boolean enabled=mode.equals("pauseon");
                    if(enabled)test.awaitUi(a.operator::backgroundTransfer,"transfer");
                    ui(()->{a.startActivity(new Intent().setClassName(a,"dev.vklab.lab.CliCurtain"));return null;});
                    test.awaitUi(()->!a.foreground(),"covered");
                    Thread.sleep(500);
                    status.putBoolean("covered",true);
                    status.putBoolean("transfer",ui(a.operator::backgroundTransfer));
                    check(ui(a.operator::backgroundTransfer)==enabled,"unexpected authorization");
                    release.countDown();
                    test.awaitUi(a::foreground,"uncovered");
                    status.putBoolean("restored",true);
                }
                if(mode.equals("steer")||mode.equals("cancel")){
                    check(blocked.await(14,TimeUnit.SECONDS),"first POST");
                    if(mode.equals("steer"))ui(()->{input.setText("VF_STEER_61");return null;});
                    menus.ui.click("send");Thread.sleep(400);release.countDown();
                }
                var grant=field(a.operator,"current");
                for(int wait=0;wait<(live?920:300)&&ui(()->a.operator.active());wait++){
                    if(grant!=null&&ui(()->field(grant,"confirmation")!=null)){
                        status.putBoolean("needsUser",true);
                        if(dispatch)ui(()->{
                            var dialog=(android.app.AlertDialog)field(grant,"confirmation");
                            String msg=String.valueOf(((android.widget.TextView)dialog.findViewById(android.R.id.message)).getText());
                            status.putString("popupSource",msg.contains("本次仅要求打开窗口")||msg.contains("打开网页 ")?"unexpected-navigation":
                                msg.contains("本标签")||msg.contains("Visible tab")?"tab-consent":msg.startsWith("打开内置浏览器窗口")?"local-browser":msg.startsWith("Codex · 需要本人核对原厂请求")?"vf-elicitation":
                                msg.startsWith("核对后写入工程文件")?"host-edit":msg.startsWith("Codex · Shell")?"shell":"other");
                            return null;
                        });
                        if(manualWindow){
                            // A signed-out fixture approving only its own blank local window.
                            ui(()->{
                                var dialog=(android.app.AlertDialog)field(grant,"confirmation");
                                check(!status.getBoolean("manualLocalConfirmed")&&a.foreground()&&
                                    a.approvalMode()==Approval.MANUAL&&dialog.isShowing()&&
                                    "local-browser".equals(status.getString("popupSource"))&&
                                    !a.operator.browser.open()&&!a.deviceActive(),"one local confirmation");
                                check(dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick(),"confirm local window");
                                status.putBoolean("manualLocalConfirmed",true);
                                return null;
                            });
                            continue;
                        }
                        ui(()->{a.operator.interrupt("人在环审批未代答");return null;});
                        break;
                    }
                    Thread.sleep(100);
                }
                test.awaitUi(()->!a.operator.active(),"turn");
                status.putInt("gate"+(turn+1),gates.getHits());
                if(mode.equals("drop")){
                    menus.checkReconnect("runtime");
                    check(posts==1&&ui(()->a.current().sameContents(project)),"replayed or changed project");
                    status.putString("stage","reconnected-no-replay");return;
                }
                var driver=(CodexDriver)field(task,"driver");
                String feed=ui(()->CodexUiChecks.text(((ChatFeed)field(panel,"feed")).view));
                status.putInt("posts",posts);status.putInt("tools",task.totals().tools());
                status.putInt("worker",driver.workerUid());
                status.putBoolean("readback",read);status.putBoolean("skill",skill);
                status.putBoolean("image",image);status.putBoolean("steer",steered);
                status.putBoolean("child",child);status.putBoolean("returned",spawned);status.putBoolean("shell",shell);
                var fail=java.util.regex.Pattern.compile("CX-[A-Z0-9_-]+").matcher(feed);
                if(fail.find())status.putString("code",fail.group());
                var session=field(driver,"session");
                if(session!=null){
                    status.putBoolean("bound",field(session,"id")!=null);
                    status.putString("mcp",(String)field(field(session,"server"),"stage"));
                    var rpc=field(driver,"channel");
                    if(rpc!=null)for(String key:List.of("lastEvent","mainEvent","lastRequest","rpcStatus"))
                        status.putString(key,String.valueOf(field(rpc,key)));
                }
                if(dispatch){
                    status.putString("policy",a.approvalMode().name());
                    status.putString("trace",String.valueOf(field(session,"trace")));
                    status.putString("formShape",String.valueOf(field(field(driver,"channel"),"formShape")));
                    boolean popup=status.getBoolean("needsUser");
                    if(browserOnly){
                        check(!popup&&status.getBoolean("browserShown")&&((CliSession)session).browserOnly(),"browser path");
                        check(ui(()->a.current().name.equals(startProject.name)&&a.current().sameContents(startProject)),
                            "browser altered project");
                        status.putBoolean("browserIsolated",true);
                    }
                    check(a.approvalMode()==(manualWindow?Approval.MANUAL:Approval.AUTO),"approval mode");
                    if(manualWindow)check(popup&&status.getBoolean("manualLocalConfirmed"),"manual local window");
                    if(manualWindow||mode.matches("dispatch-browser(-current|-url|-navigate)?-openai")&&!popup){
                        check(status.getBoolean("browserShown")&&ui(()->!a.operator.browser.open()&&!a.deviceActive()&&
                            a.operator.browser.pages.window("status").getBoolean("visible")),"local window only");
                        status.putBoolean("noPageGrant",true);
                    }
                    if(popup&&!manualWindow){
                        check(mode.contains("browser-boundary")||BuildConfig.VERSION_CODE==79&&mode.startsWith("dispatch-browser")||
                            BuildConfig.VERSION_CODE==78,"unexpected review");
                        status.putString("stage","reproduced");
                    }else{
                        if(mode.equals("dispatch-queries")){
                            check(feed.contains("读取文件开头 · main.cpp")&&feed.contains("列出工程目录 · src")&&
                                !feed.contains("VF_SOURCE_4801"),"terminal summary missing or leaked source");
                            status.putBoolean("terminalSummaries",true);
                        }
                        int expected=mode.equals("dispatch-queries")?6:1;
                        check(!mode.contains("browser-boundary")&&posts==expected+1&&task.totals().tools()==expected&&feed.contains(marker),
                            "unverified operation");
                        check(status.getString("trace").split("linked consumed",-1).length==expected+1,"unbound or repeated call");
                        status.putString("stage","verified");
                    }
                    return;
                }
                if(mode.equals("deepseek-delay")){
                    var t=task.totals();
                    status.putLong("input",t.input());status.putLong("output",t.output());status.putLong("cached",t.cached());
                    check(posts==2&&t.tools()==1&&t.input()==26656&&t.output()==234&&t.cached()==23424&&
                        status.getBoolean("readBeforeWait")&&feed.contains(marker),"second reply after read");
                }
                if(flash){
                    var trace=session==null?"":String.valueOf(field(session,"trace"));
                    status.putBoolean("codeMode",trace.contains("accepted"));
                    status.putBoolean("twoMcp",trace.split("linked consumed",-1).length==3);
                    if(!live)check(status.getBoolean("codeMode")&&status.getBoolean("twoMcp")&&
                        status.getBoolean("flashReceipt")&&!feed.contains("fixture_flash_thought"),"Flash trace");
                }
                if(live||mode.equals("write")||flash){
                    status.putInt("providerPosts",task.totals().posts());
                    var channel=field(driver,"channel");
                    status.putBoolean("finalText",channel!=null&&!((String)field(channel,"answer")).isBlank());
                    var fault=field(driver,"failure");
                    if(fault!=null)status.putString("providerStatus",fault.getClass().getSimpleName());
                    var http=java.util.regex.Pattern.compile("HTTP ([0-9]{3})").matcher(feed);
                    if(http.find())status.putString("http",http.group(1));
                    boolean edited=ui(()->a.current().files.get(Project.ENTRY).contains("VF-63")&&!a.current().sameContents(project));
                    status.putBoolean("edited",edited);
                    status.putBoolean("echoLiteral",feed.lastIndexOf("VF-63")>feed.indexOf("VF-63")||feed.lastIndexOf("VF-STOP")>feed.indexOf("VF-STOP"));
                    if(edited){
                        String written=ui(()->a.current().files.get(Project.ENTRY));
                        if(written.replaceAll("\\s","").equals("#include<stdio.h>intmain(){puts(\"VF-63\");return0;}")){
                            var controls=a.deviceUi();
                            if(ui(()->controls.run.isEnabled()&&controls.run.performClick())){
                                test.awaitUi(()->!a.deviceActive()&&controls.console.getText().toString().contains("VF-63"),"compiled output");
                                status.putBoolean("verifiedRun",true);
                            }
                        }
                        var tabs=a.deviceUi();
                        status.putBoolean("console",ui(()->tabs.consolePage));
                        status.putBoolean("canUndo",ui(()->a.canEditHistory(false)));
                        status.putBoolean("undoControl",ui(()->tabs.undo.isEnabled()));
                        if(ui(()->tabs.consolePage||tabs.diff.active()))check(ui(tabs.code::performClick),"return to code");
                        test.awaitUi(()->tabs.undo.isEnabled(),"undo available");
                        check(ui(tabs.undo::performClick),"undo");
                        test.awaitUi(()->a.current().sameContents(project),"restored");
                        status.putBoolean("undone",true);
                        check(ui(()->tabs.redo.isEnabled()&&tabs.redo.performClick()),"redo");
                        test.awaitUi(()->written.equals(a.current().files.get(Project.ENTRY)),"reapplied");
                        status.putBoolean("redone",true);
                    }
                    if(!live)check(edited&&status.getBoolean("verifiedRun")&&status.getBoolean("redone")&&posts==2,"offline edit-run-undo-redo");
                    status.putString("stage",live?"observed":"verified");
                    return;
                }
                if(mode.equals("cancel")||mode.equals("pauseoff")){
                    check(posts==1&&!feed.contains(marker),"cancelled turn");status.putBoolean("stopped",true);return;
                }
                check(posts>turn&&feed.contains(marker)&&task.totals().posts()>0,"no final message");
                if(projects()){
                    check(status.getBoolean("verifiedB")&&status.getBoolean(mode.equals("visit")?"staleRejected":"returnedA"),"project receipt");
                    check(!status.getBoolean("needsUser"),"extra approval");
                    status.putString("stage","verified");
                    return;
                }
                check(ui(()->a.current().sameContents(project)),"unexpected edits");
                if(mode.equals("resume")){
                    String thread=(String)field(session,"id");
                    if(turn>0){
                        check(thread!=null&&thread.equals(previous)&&thread.equals(field(session,"prior")),"wrong thread");
                        status.putBoolean("resumed",true);
                    }
                    previous=thread;
                }
            }
            check(!dispatched||read,"readback");
            if(mode.equals("partial"))check(posts==3&&read&&dispatched&&status.getBoolean("toolErrorReturned"),"failed tool recovery");
            if(trial)check(posts==2&&dispatched&&read&&model.equals(status.getString("trialId")),"trial receipt");
            if(mode.equals("child"))check(child&&spawned,"missing child request or result");
            if(mode.equals("image"))check(image,"missing image");
            if(mode.equals("steer"))check(steered,"missing steer");
            if(command)check(shell&&posts==2,"missing bundled rg/PCRE2 receipt");
            status.putString("stage","verified");
        }finally{test.removeMonitor(gates);release.countDown();ui(()->{vendor.configure(null);factory.set(panel,original);status.putBoolean("signedOut",!vendor.ready()&&!ApiKeyStorage.saved(a,vendor));return null;});}
    }
}
