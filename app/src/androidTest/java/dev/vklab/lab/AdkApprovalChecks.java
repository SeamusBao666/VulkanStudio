package dev.vklab.lab;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.widget.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioAiChecks.*;

/** Signed-out cliproof process only. Each protocol reaches the real ADK and editor.
 * The in-memory connection holds each reply so an unexpected confirmation fails the
 * test before we advance. Only a review for running the generated fixture is answered. */
final class AdkApprovalChecks {
    private static final String PLAN="gpt-6.3-astra";
    private final StudioAiChecks test;
    private final StudioActivity a;
    private final Bundle result;
    private final ApiVendor vendor;
    private final CodexPlanUiChecks plan;
    private final CodexUiChecks menus;
    private final CodexPanel panel;
    private final String model;
    private final List<ProviderContract.Mock> posts;
    private final Queue<String> script=new ConcurrentLinkedQueue<>();
    private final AtomicInteger catalogs=new AtomicInteger();
    private final Project project=new Project("QAAdk"+Long.toHexString(SystemClock.elapsedRealtimeNanos()),"cpp",
        Map.of(Project.ENTRY,"// QA_ADK_SOURCE\n#include <stdio.h>\nint main(){printf(\"VF_%d_ADK\\n\",77);return 0;}\n"));
    private final boolean awake,background;

    static void run(StudioAiChecks test,StudioActivity a,Bundle result,String route)throws Exception{
        check("dev.vklab.lab.cliproof".equals(a.getPackageName())&&!new ChatGptAuth(a).signedIn()
            &&ApiVendor.selected==null&&Arrays.stream(ApiVendor.values()).noneMatch(v->v.ready()||ApiKeyStorage.saved(a,v)),
            "empty QA account required");
        if(route.equals("siwc"))CodexPlanUiChecks.cli(test,a,result,"adk-siwc");
        else new AdkApprovalChecks(test,a,result,ApiVendor.valueOf(route.toUpperCase(Locale.ROOT)),null).exercise();
        check(!new ChatGptAuth(a).signedIn()&&Arrays.stream(ApiVendor.values()).noneMatch(v->v.ready()||ApiKeyStorage.saved(a,v)),
            "unexpected login left");
        result.putBoolean("signedOut",true);
    }
    static void plan(StudioAiChecks test,StudioActivity a,Bundle result,CodexPlanUiChecks fixture)throws Exception{
        new AdkApprovalChecks(test,a,result,null,fixture).exercise();
    }
    private AdkApprovalChecks(StudioAiChecks test,StudioActivity a,Bundle result,ApiVendor vendor,CodexPlanUiChecks plan)throws Exception{
        this.test=test;this.a=a;this.result=result;this.vendor=vendor;this.plan=plan;
        menus=new CodexUiChecks(test,a,vendor==null?ApiVendor.OPENAI:vendor,false);
        panel=menus.panel;
        model=plan==null?vendor.ids.get(0):PLAN;
        posts=plan==null?new CopyOnWriteArrayList<>():plan.posts;
        awake=StudioActivity.keepAwake(a);background=StudioActivity.backgroundTasks(a);
    }
    private <T>T main(Callable<T> work)throws Exception{
        var task=new FutureTask<>(work);test.runOnMainSync(task);return task.get(10,TimeUnit.SECONDS);
    }
    private void unchanged(){
        check(awake==StudioActivity.keepAwake(a)&&background==StudioActivity.backgroundTasks(a),"changed preference");
    }
    private void policy(Approval next)throws Exception{
        if(a.approvalMode()==next)return;
        menus.ui.click("approval");
        var sheet=(Dialog)field(field(panel,"menus"),"sheet");
        var root=sheet.getWindow().getDecorView();
        test.awaitUi(root::hasWindowFocus,"policy focus");
        main(()->{
            var radio=(RadioButton)root.findViewWithTag(next);
            var labels=new ArrayList<View>();
            root.findViewsWithText(labels,a.getString(R.string.ui_done),View.FIND_VIEWS_WITH_TEXT);
            for(var view:labels)if(view instanceof TextView done&&a.getString(R.string.ui_done).contentEquals(done.getText())){
                check(radio.getFilterTouchesWhenObscured()&&done.getFilterTouchesWhenObscured()&&!a.operator.active(),
                    "protected policy picker");
                radio.performClick();
                check(radio.isChecked()&&done.performClick(),"policy selection");
                return null;
            }
            throw new AssertionError("missing Done");
        });
        test.awaitUi(()->!sheet.isShowing()&&a.hasWindowFocus()&&a.approvalMode()==next,"policy applied");
        test.waitForIdleSync();unchanged();
    }
    private ProviderContract.Mock connection(java.net.URL url)throws IOException{
        if(vendor.url(model).equals(url.toString())){
            String response=script.poll();
            if(response==null)throw new IOException("unexpected QA inference");
            var post=new ProviderContract.Mock(url,response,true);
            posts.add(post);return post;
        }
        String path=switch(vendor){
            case OPENAI -> "/v1/models";
            case GEMINI -> "/v1beta/models?pageSize=1000";
            case CLAUDE -> "/v1/models?limit=100";
            case DEEPSEEK -> "/models";
            case GLM -> throw new IOException("unexpected GLM discovery");
        };
        if(!url.toString().equals("https://"+vendor.host+path))throw new IOException("unexpected QA route");
        boolean gem=vendor==ApiVendor.GEMINI;
        var row=gem?obj("name","models/"+model,"supportedGenerationMethods",new JSONArray().put("generateContent"),"supports_tools",true):
            obj("id",model,"supports_tools",true,"input_modalities",vendor==ApiVendor.DEEPSEEK?new JSONArray().put("text"):null);
        return new ProviderContract.Mock(url,obj(gem?"models":"data",new JSONArray().put(row)).toString(),false){
            @Override public int getResponseCode(){
                check("GET".equals(getRequestMethod()),"not a directory GET");
                catalogs.incrementAndGet();return 200;
            }
        };
    }
    private void checkCustom()throws Exception{
        if(vendor==null)return;
        result.putString("stage","custom");
        int before=catalogs.get();
        menus.ui.click("modelPicker");
        var sheet=(AlertDialog)field(panel,"popup");
        var rows=sheet.getListView();
        check(rows.getAdapter().isEnabled(rows.getCount()-1)&&a.getString(R.string.ui_custom_model)
            .equals(rows.getItemAtPosition(rows.getCount()-1)),"custom entry missing");
        result.putBoolean("customEntry",true);
        main(()->{sheet.dismiss();return null;});test.waitForIdleSync();
        if(vendor!=ApiVendor.GLM)return;
        for(String id:List.of("glm-4.7-flash","glm-4.6","glm-qa-next")){
            menus.ui.click("modelPicker");menus.choose(a.getString(R.string.ui_custom_model));
            var form=(AlertDialog)field(panel,"popup");
            var input=ApiChecks.keyField(form.getWindow().getDecorView());
            main(()->{
                var ok=form.getButton(AlertDialog.BUTTON_POSITIVE);
                input.setText("../invalid");ok.performClick();
                check(form.isShowing()&&input.getError()!=null,"invalid ID accepted");
                input.setText(id);ok.performClick();return null;
            });
            test.waitForIdleSync();
            check(!form.isShowing()&&!panel.choices().automatic()&&panel.choices().model().slug().equals(id)
                &&vendor.resolve(panel.choices().model()).equals(id),"GLM ID altered");
            menus.ui.click("modelPicker");menus.choose(a.getString(R.string.ui_auto_prefix)+model);
            menus.ui.click("modelPicker");menus.choose(id);
            check(id.equals(panel.choices().model().slug())&&!panel.choices().automatic()&&
                ((TextView)field(panel,"modelPicker")).getText().toString().contains(id),"GLM choice not retained");
        }
        menus.ui.click("modePicker");menus.option("Agent · Codex");
        check(panel.engine()==AgentDriver.Engine.CODEX&&panel.choices().model().slug().equals("glm-qa-next"),
            "GLM custom ID lost entering Codex");
        menus.ui.click("modelPicker");menus.choose("glm-4.6");
        menus.ui.click("modePicker");menus.option("Agent · ADK");
        check(panel.engine()==AgentDriver.Engine.ADK&&panel.choices().model().slug().equals("glm-4.6"),
            "GLM custom ID lost returning to ADK");
        check(vendor.manualOnly("glm-4.6")&&vendor.codexTrial("glm-4.6")&&vendor.entry("glm-4.6").tools()==null,"GLM unknown metadata changed");
        result.putBoolean("glmTrial",true);
        menus.ui.click("modelPicker");menus.choose(a.getString(R.string.ui_auto_prefix)+model);
        check(catalogs.get()==before&&posts.isEmpty()&&!a.operator.active()&&panel.choices().automatic(),"hidden request");
        result.putBoolean("customReselected",true);
    }
    private void termuxEntry(TermuxPackage.Status status,boolean dsh)throws Exception{
        test.awaitUi(()->!a.hasWindowFocus()&&android.view.inspector.WindowInspector.getGlobalWindowViews()
            .stream().anyMatch(View::hasWindowFocus),"Termux setup shown");
        main(()->{
            for(var root:android.view.inspector.WindowInspector.getGlobalWindowViews()){
                if(!root.hasWindowFocus())continue;
                TextView store=dsh?root.findViewById(android.R.id.button1):root.findViewWithTag("store");
                boolean offersStore=store!=null&&store.isShown()&&store.getText().toString().contains("F-Droid");
                var body=CodexUiChecks.text(root);
                if(status.state()!=TermuxPackage.State.MISSING){
                    check(!offersStore,"unexpected store");
                    if(TermuxPackage.directVersion(status)&&!TermuxRunner.granted(a)){
                        check(body.contains(TermuxPackage.describe(status))&&body.contains(TermuxPackage.access(a)),"shared status");
                        check(TermuxRunner.available(a)&&!TermuxPackage.enabled(a),"fresh service permission");
                        if(dsh)check(root.findViewById(android.R.id.button3)!=null&&!DshSetup.ready(a),"DSH configuration");
                        else{
                            View more=root.findViewWithTag("more"),access=root.findViewWithTag("access");
                            View login=root.findViewWithTag("login"),connect=root.findViewWithTag("connect");
                            check(more!=null&&more.isShown()&&access!=null&&login!=null&&connect!=null&&
                                (access.isShown()?1:0)+(login.isShown()?1:0)+(connect.isShown()?1:0)==1,"single setup action");
                            check(more.performClick()&&access.isShown()&&login.isShown()&&connect.isShown()&&
                                root.findViewWithTag("autoInstall")==null&&root.findViewWithTag("autoLogin")==null&&
                                root.findViewWithTag("autoConnect")==null,"manual path only");
                            var acp=field(panel,"acp");
                            check(field(acp,"link")==null&&field(acp,"ticket")==null&&!TermuxRunner.granted(a),"unexpected dispatch");
                        }
                        result.putBoolean(dsh?"dshNoPermission":"agyNoPermission",true);
                    }
                    return null;
                }
                check(body.contains("Termux")&&body.contains(TermuxPackage.describe(status)),"missing Termux diagnosis");
                check(offersStore&&store.isEnabled(),"install source");
                if(dsh){
                    View neutral=root.findViewById(android.R.id.button3);
                    check(neutral==null||!neutral.isShown(),"unexpected permission setup");
                }else{
                    var acp=field(panel,"acp");
                    View download=root.findViewWithTag("download");
                    check(download!=null&&download.isShown()&&download.isEnabled()&&
                        field(acp,"link")==null&&field(acp,"ticket")==null,"unexpected launch");
                    for(var tag:List.of("access","grant","autoInstall","autoConnect","connect","login"))
                        check(root.findViewWithTag(tag)==null,"unexpected "+tag);
                }
                result.putBoolean(dsh?"dshMissing":"agyMissing",true);
                return null;
            }
            throw new AssertionError("missing Termux dialog");
        });
    }
    private void exercise()throws Exception{
        result.putString("route",plan==null?vendor.name():"SIWC");
        result.putBoolean("awakePreference",awake);
        result.putBoolean("backgroundPreference",background);
        Approval previous=a.approvalMode();
        var oldEngine=panel.engine();
        result.putString("stage","open");
        main(()->{
            check(!a.operator.active()&&!a.getFileStreamPath(project.key()).exists(),"new QA project");
            a.loadDraft(project.copy());a.ai();return null;
        });
        test.waitForIdleSync();
        menus.ui.click("modePicker");menus.option("Agent · ADK");
        menus.ui.click("builtinTab");
        menus.option(plan==null?vendor.title:"OpenAI");
        if(vendor==ApiVendor.OPENAI||plan!=null)menus.option(plan==null?"API Key":a.getString(R.string.ui_chatgpt_sign_in));
        var factory=CodexPanel.class.getDeclaredField("builtin");factory.setAccessible(true);
        var original=(AiMenus.Provider)factory.get(panel);
        var login=CodexPanel.class.getDeclaredMethod("keyChanged",ApiVendor.class,String.class);login.setAccessible(true);
        try{
            result.putString("stage","directory");
            if(vendor!=null)main(()->{
                check(ApiVendor.selected==vendor&&!vendor.ready()&&!ApiKeyStorage.saved(a,vendor),"test account");
                factory.set(panel,new AiMenus.Provider(original.name(),events->new ApiProvider(vendor,events,this::connection),
                    ()->{throw new AssertionError("unexpected settings");}));
                vendor.configure("offline-test-"+UUID.randomUUID());
                login.invoke(panel,vendor,"");
                return null;
            });
            test.awaitUi(()->!panel.choices().model().slug().isEmpty(),"resolved directory");
            test.waitForIdleSync();
            check(model.equals(panel.choices().model().slug())&&panel.engine()==AgentDriver.Engine.ADK&&a.approvalMode()==previous,
                "initial model, policy or engine");
            checkCustom();
            if(vendor==ApiVendor.DEEPSEEK&&BuildConfig.CLI_RUNTIME){
                // Same signed-out test vendor and synthetic catalog as the ADK case.
                // Exercise the actual picker, never grant a system permission.
                result.putString("stage","dsh-user-entry");
                var status=BuildConfig.DSH_STANDALONE?null:main(()->TermuxPackage.inspect(a));
                boolean requested=status!=null&&TermuxRunner.requested(a);
                int count=posts.size();
                menus.selectHarness();
                if(BuildConfig.DSH_STANDALONE){
                    result.putString("dshSetup",main(()->DshSolo.checkSetup(a).name()));
                    result.putBoolean("threeAgentMenu",true);
                }else{
                    test.awaitUi(()->panel.engine()==AgentDriver.Engine.DSH&&!a.hasWindowFocus(),"DSH setup shown");
                    TermuxPackageChecks.run();
                    termuxEntry(status,true);
                    test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
                    test.awaitUi(a::hasWindowFocus,"DSH setup dismissed");
                    test.waitForIdleSync();
                }
                menus.ui.click("modelPicker");menus.choose(model);menus.choose("(high)");
                var selected=panel.choices().model();
                check(model.equals(selected.slug())&&"high".equals(selected.effort())&&
                    posts.size()==count&&!a.operator.active()&&a.approvalMode()==previous,"DSH selection changed");
                if(status!=null&&(status.state()==TermuxPackage.State.MISSING||
                        TermuxPackage.directVersion(status)&&!TermuxRunner.granted(a))){
                    menus.ui.click("modePicker");menus.option("Agent · Antigravity");
                    termuxEntry(status,false);
                    test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
                    test.awaitUi(a::hasWindowFocus,"Antigravity setup dismissed");
                    check(requested==TermuxRunner.requested(a)&&posts.size()==count&&!a.operator.active(),"unexpected request");
                }
                result.putString("dshSelected",selected.slug()+"/"+selected.effort());
                menus.ui.click("modePicker");menus.option("Agent · ADK");
                test.waitForIdleSync();
            }
            if(vendor==ApiVendor.GEMINI)approvalLifecycle();
            if(vendor==ApiVendor.GLM){
                var general=CommonSettingsChecks.general(test,a);
                main(()->{general.dismiss();return null;});
                test.awaitUi(()->a.hasWindowFocus()&&a.approvalMode()==previous,"preferences unchanged");
                result.putBoolean("approvalOnlyInTopBar",true);
            }
            var history=(AiHistory)field(panel,"history");
            boolean was=history.enabled();
            history.enabled(false);
            try{
                policy(Approval.AUTO);
                // The single-window x86_64 test image runs the Host alone. The ARM64
                // suite installs the signed runtime and always exercises mode switching.
                if((vendor==ApiVendor.OPENAI||vendor==ApiVendor.DEEPSEEK||plan!=null)&&
                    (!"x86_64".equals(android.os.Build.SUPPORTED_ABIS[0])||RuntimePeer.available(a))){
                    menus.ui.click("modePicker");menus.option("Agent · Codex");
                    check(panel.engine()==AgentDriver.Engine.CODEX&&a.approvalMode()==Approval.AUTO,"Codex policy");
                    menus.ui.click("modePicker");menus.option("Agent · ADK");
                    check(panel.engine()==AgentDriver.Engine.ADK&&a.approvalMode()==Approval.AUTO&&
                        model.equals(panel.choices().model().slug()),"ADK policy");
                    result.putBoolean("agentSwitch",true);
                }
                unchanged();
                round(false);
                if(vendor==ApiVendor.DEEPSEEK)textBrowser();
                policy(Approval.MANUAL);
                round(true);
                if(vendor==ApiVendor.GEMINI){
                    policy(Approval.AUTO);mixed(false);
                    policy(Approval.MANUAL);mixed(true);
                }
                policy(previous);
                if(oldEngine==AgentDriver.Engine.CODEX&&(vendor==ApiVendor.OPENAI||vendor==ApiVendor.DEEPSEEK||plan!=null)){
                    menus.ui.click("modePicker");menus.option("Agent · Codex");
                }
                int count=plan==null?catalogs.get():plan.catalogs.get();
                result.putInt("catalogs",count);
                check(count==(vendor==ApiVendor.GLM?0:1)&&script.isEmpty()&&(plan==null||plan.unexpected.get()==0),"extra request");
                result.putString("stage","verified");
            }finally{history.enabled(was);}
        }finally{
            for(var post:posts)post.gate.countDown();
            main(()->{
                if(a.operator.active())a.operator.interrupt("QA end");
                if(vendor!=null){
                    var profile=vendor.profile();vendor.configure(null);
                    login.invoke(panel,vendor,profile);factory.set(panel,original);
                }
                return null;
            });
            unchanged();
        }
    }
    private String response(JSONObject command,String done)throws Exception{
        if(plan==null)return ProviderContract.wire(vendor,command==null?done:command.toString(),command!=null);
        String id=UUID.randomUUID().toString();
        var item=command==null?obj("type","message","role","assistant","id","msg_"+id,"status","completed",
            "phase","final_answer","content",new JSONArray().put(obj("type","output_text","text",done))):
            obj("type","function_call","namespace","studio","call_id","call_"+id,"id","fc_"+id,"name",command.remove("action"),
                "arguments",command.toString(),"status","completed");
        var response=obj("id","resp_"+id,"model",PLAN,"status","completed","object","response","store",false,
            "output",new JSONArray().put(item),"usage",obj("input_tokens",42,"output_tokens",8,"total_tokens",50));
        StringBuilder body=new StringBuilder();
        for(var frame:List.of(obj("type","response.created","response",obj("id","resp_"+id)),
            obj("type","response.output_item.done","output_index",0,"item",item),obj("type","response.completed","response",response)))
            body.append("data: ").append(frame).append("\n\n");
        return body.toString();
    }
    // Real ADK transport and FunctionCall/FunctionResponse replay. Use an unsaved edit before
    // switching so the manual case really has a draft warning to review.
    private void approvalLifecycle()throws Exception{
        main(()->{
            var owner=new Object();
            var answers=new AtomicInteger();
            var cancels=new AtomicInteger();
            var old=a.approvals.show(owner,ActionPolicy.Check.REVIEW,new AlertDialog.Builder(a),true,
                "QA","cancel",answers::incrementAndGet,cancels::incrementAndGet);
            a.approvals.dismiss(owner);
            var next=a.approvals.show(owner,ActionPolicy.Check.CONSENT,new AlertDialog.Builder(a),true,
                "QA","cancel",answers::incrementAndGet,cancels::incrementAndGet);
            old.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            check(a.approvals.pending(owner)==next&&next.isShowing()&&answers.get()==0,"stale response reused");
            a.approvals.cancel(owner);a.approvals.cancel(owner);
            check(cancels.get()==1&&answers.get()==0&&a.approvals.pending(owner)==null,"cancel exactly once");
            result.putBoolean("approvalLifecycle",true);return null;
        });
        test.awaitUi(a::hasWindowFocus,"approval focus");
    }
    private void mixed(boolean manual)throws Exception{
        String key=manual?"mixedManual":"mixedAuto";
        String name="Adk"+Long.toHexString(SystemClock.elapsedRealtimeNanos());
        String renamed=name+"Next";
        String output="VF_"+key+"_OK";
        String program="#include <stdio.h>\nint main(){puts(\""+output+"\");return 0;}\n";
        String token="// vf-dirty-"+key;
        String prior=main(()->a.current().source());
        var commands=List.of(obj("action","edit","path",Project.ENTRY,"old",prior,"text",prior+"\n"+token),
            obj("action","workspace","op","new","name",name),obj("action","write","path",Project.ENTRY,"text",program),
            obj("action","run","capture",0),obj("action","workspace","op","rename_project","name",name,"to",renamed),
            obj("action","browser","op","browser_open"));
        int before=posts.size();
        for(var c:commands)script.add(response(c,""));
        script.add(response(null,"QA_FINISHED_"+key));
        result.putString("stage",key+"-send");
        var session=main(()->{
            check(!a.operator.active()&&panel.manualApproval()==manual&&panel.engine()==AgentDriver.Engine.ADK,"mixed ADK");
            ((EditText)field(panel,"input")).setText("先给代码加注释，新建工程，写代码并编译运行，重命名工程为 "+renamed+" 并打开浏览器");
            View send=(View)field(panel,"send");
            check(send.isShown()&&send.isEnabled()&&"SEND".equals(String.valueOf(send.getTag()))&&send.performClick()
                &&a.operator.active(),"mixed user send");
            return field(a.operator,"current");
        });
        var prompts=new ArrayList<String>();
        for(int i=0;i<=commands.size();i++){
            int index=before+i;
            result.putString("stage",key+"-"+i);
            long limit=SystemClock.elapsedRealtime()+24000;
            while(posts.size()<=index&&main(a.operator::active)&&SystemClock.elapsedRealtime()<limit){
                var dialog=main(()->(AlertDialog)field(session,"confirmation"));
                if(dialog!=null){
                    String op=main(()->((JSONObject)field(session,"lastCommand")).optString("action"));
                    prompts.add(op);
                    result.putString(key+"Reviews",prompts.toString());
                    check(manual&&(i==2&&op.equals("new")||i==4&&op.equals("run")||i==5&&op.equals("rename_project")||i==6&&op.equals("browser_open")),
                        "unexpected confirmation "+op);
                    if(i==4){
                        // Drive the activity callbacks without Home, OS UI or another app.
                        main(()->{
                            test.callActivityOnPause(a);
                            try{check(!dialog.isShowing()&&field(session,"confirmation")==null&&!a.deviceActive(),"pause held a grant");}
                            finally{test.callActivityOnResume(a);}
                            return null;
                        });
                        test.awaitUi(()->a.approvals.pending(session)!=null,"new foreground decision");
                    }
                    main(()->{
                        var shown=a.approvals.pending(session);
                        if(op.equals("run")){
                            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                            check(shown!=null&&shown!=dialog&&shown==a.approvals.pending(session)&&!a.deviceActive(),
                                "expired button consumed the renewed request");
                            result.putBoolean("renewedForeground",true);
                        }else check(shown==dialog,"changed request");
                        check(a.foreground()&&field(a.operator,"current")==session&&shown.isShowing()
                            &&shown==field(session,"confirmation")&&shown.getButton(AlertDialog.BUTTON_POSITIVE).performClick(),
                            "answer current manual dialog");return null;
                    });
                }
                Thread.sleep(30);
            }
            check(posts.size()==index+1,"missing mixed response");
            var post=posts.get(index);
            check(post.entered.await(5,TimeUnit.SECONDS),"no model request");
            String wire=post.sent.toString("UTF-8");
            if(i==0)check(wire.contains("browser_open")&&wire.contains("workspace"),"mixed tools");
            else check(wire.contains("functionResponse")&&wire.contains("hidden-signature"),"Gemini replay");
            if(i==1)check(main(()->a.atRisk()&&a.current().source().contains(token)),"unchanged edit");
            if(i==2){
                check(main(()->a.current().name.equals(name)&&a.current().source().isEmpty())&&wire.contains(name),"new draft");
                result.putBoolean(key+"New",true);
            }
            if(i==3)check(main(()->a.current().name.equals(name)&&a.current().source().equals(program)),"write target");
            if(i==4){check(wire.contains(output),"no console output");result.putBoolean(key+"Run",true);}
            if(i==5){check(main(()->a.current().name.equals(renamed)&&a.current().source().equals(program))&&wire.contains(renamed),"rename");result.putBoolean(key+"Rename",true);}
            if(i==6){check(wire.contains("localStart"),"no local browser receipt");result.putBoolean(key+"Browser",true);}
            post.gate.countDown();
        }
        test.awaitUi(()->!a.operator.active(),"mixed completed");
        check(prompts.equals(manual?List.of("new","run","rename_project","browser_open"):List.of()),"wrong approval count");
        result.putString(key+"Reviews",prompts.toString());
        result.putInt(key+"Calls",commands.size());
        main(()->{a.operator.browser.pages.window("close");return null;});
        test.awaitUi(a::hasWindowFocus,"close blank test window");
        test.waitForIdleSync();
    }
    private void textBrowser()throws Exception{
        result.putString("stage","text-browser");
        var choice=panel.choices().model();
        check(model.equals(choice.slug())&&Boolean.FALSE.equals(vendor.entry(model).image())
            &&!vendor.agentSpec(model,choice.effort()).vision(),"expected text-only DeepSeek catalog");
        int before=posts.size();
        var browser=a.operator.browser;
        var dock=(WebDock)browser.pages;
        script.add(response(obj("action","browser","op","browser_open"),""));
        script.add(response(null,"QA_LOCAL_BROWSER"));
        var session=main(()->{
            check(!a.operator.active()&&panel.engine()==AgentDriver.Engine.ADK&&!panel.manualApproval()
                &&!browser.open()&&!a.deviceActive()&&dock.window("status").getInt("tabCount")==0,"empty test browser");
            ((EditText)field(panel,"input")).setText("打开浏览器");
            var send=(View)field(panel,"send");
            check(send.isShown()&&send.isEnabled()&&"SEND".equals(String.valueOf(send.getTag()))&&send.performClick()
                &&a.operator.active(),"browser user send");
            return field(a.operator,"current");
        });
        var task=(StudioOperator.ProviderTask)field(session,"modelTask");
        for(int i=0;i<2;i++){
            int index=before+i;
            test.awaitUi(()->posts.size()>index||!a.operator.active()||a.approvals.pending(session)!=null,"browser request");
            check(posts.size()==index+1&&posts.get(index).entered.await(5,TimeUnit.SECONDS),"unexpected browser review or stop");
            var post=posts.get(index);
            var request=new JSONObject(post.sent.toString("UTF-8"));
            if(i==0){
                var tools=request.getJSONArray("tools");
                String ops="";
                for(int j=0;j<tools.length();j++){
                    var fn=tools.getJSONObject(j).getJSONObject("function");
                    if(fn.getString("name").equals("browser"))ops=fn.getJSONObject("parameters")
                        .getJSONObject("properties").getJSONObject("op").getJSONArray("enum").toString();
                }
                check(ops.contains("browser_open")&&!ops.contains("browser_scroll")&&!ops.contains("browser_key"),"text browser menu");
            }else{
                var messages=request.getJSONArray("messages");
                var reply=messages.getJSONObject(messages.length()-1);
                var receipt=new JSONObject(reply.getString("content"));
                check("tool".equals(reply.getString("role"))&&receipt.getBoolean("opened")&&receipt.getBoolean("localStart")
                    &&!receipt.getBoolean("imageAttached")&&!receipt.has("deviceFrame")&&!receipt.has("controls")
                    &&!receipt.has("url")&&!messages.toString().contains("image_url"),"unexpected page disclosure");
                check(main(()->field(dock,"shell") instanceof Dialog dialog&&dialog.isShowing()
                    &&field(dock,"active") instanceof PersonalWindow tab&&tab.blankTab()&&!browser.open()
                    &&task.surface()==null&&!a.deviceActive()&&a.approvals.pending(session)==null
                    &&a.approvalMode()==Approval.AUTO),"blank window or grant changed");
            }
            post.gate.countDown();
        }
        test.awaitUi(()->!a.operator.active()&&task.closed,"browser finished");
        check(task.totals().tools()==1&&posts.size()==before+2&&main(()->!dock.window("close").getBoolean("visible")
            &&field(dock,"shell")==null&&!browser.open()&&!a.deviceActive()),"close text browser");
        test.awaitUi(a::hasWindowFocus,"browser focus returned");
        result.putBoolean("textBrowser",true);
    }
    private void round(boolean manual)throws Exception{
        String prefix=manual?"manual":"auto";
        int before=posts.size(),number=manual?79:78;
        String marker="VF_"+number+"_ADK",done="QA_RESULT_"+number;
        var commands=List.of(obj("action","workspace","op","list"),obj("action","read","path",Project.ENTRY),
            obj("action","edit","path",Project.ENTRY,"old",","+(number-1)+");","text",","+number+");"),
            obj("action","run","capture",0));
        var frames=new ArrayList<String>();
        for(var cmd:commands)frames.add(response(cmd,done));
        frames.add(response(null,done));
        if(plan==null)script.addAll(frames);else plan.adkReplies(frames.toArray(String[]::new));
        result.putString("stage",prefix+"-send");
        PlanBackgroundChecks.awake(test,a,false,"idle");
        var task=main(()->{
            check(!a.operator.active()&&panel.manualApproval()==manual&&panel.engine()==AgentDriver.Engine.ADK,"ADK mode");
            ((EditText)field(panel,"input")).setText("列出工程文件，读取 main.cpp，把输出数字改为 "+number+"，编译运行并核对输出。");
            var send=(View)field(panel,"send");
            check(send.isShown()&&send.isEnabled()&&"SEND".equals(String.valueOf(send.getTag()))&&send.performClick()
                &&a.operator.active(),"real composer send");
            var t=(StudioOperator.ProviderTask)field(field(a.operator,"current"),"modelTask");
            check(field(t,"driver") instanceof AgentDriver driver&&driver.engine()==AgentDriver.Engine.ADK&&
                (plan==null?field(t,"provider") instanceof ApiProvider:field(t,"provider") instanceof ChatGptProvider),
                "unexpected driver");
            return t;
        });
        var session=main(()->field(a.operator,"current"));
        int prompts=0;
        for(int i=0;i<frames.size();i++){
            int index=before+i;
            result.putString("stage",prefix+"-"+i);
            long limit=SystemClock.elapsedRealtime()+25000;
            while(posts.size()<=index&&main(a.operator::active)&&SystemClock.elapsedRealtime()<limit){
                var dialog=main(()->(AlertDialog)field(session,"confirmation"));
                if(dialog!=null){
                    result.putInt(prefix+"Prompts",++prompts);
                    check(manual&&i==4&&prompts==1,"unexpected or duplicate review");
                    main(()->{
                        var message=(TextView)dialog.findViewById(android.R.id.message);
                        check(dialog.isShowing()&&a.foreground()&&field(a.operator,"current")==session&&
                            field(session,"confirmation")==dialog&&a.current().name.equals(project.name)&&
                            a.current().source().equals(project.source().replace(",77);",","+number+");"))&&
                            message.getText().toString().contains(project.name)&&
                            message.getText().toString().contains(a.getString(R.string.agent_draft_build)),"unrelated dialog");
                        check(dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick(),"manual run");
                        return null;
                    });
                }
                Thread.sleep(30);
            }
            check(posts.size()==index+1,"missing request "+i);
            var post=posts.get(index);
            check(post.entered.await(5,TimeUnit.SECONDS)&&"POST".equals(post.getRequestMethod()),"held request");
            String wire=post.sent.toString("UTF-8");
            String receipt=plan!=null?"function_call_output":vendor==ApiVendor.CLAUDE?"tool_use_id":
                vendor==ApiVendor.GEMINI?"functionResponse":"tool_call_id";
            if(i>0)check(wire.contains(receipt),"missing tool receipt");
            if(i==0){
                PlanBackgroundChecks.awake(test,a,awake,prefix+" held");
                result.putBoolean(prefix+"Awake",main(()->a.deviceUi().root.getKeepScreenOn()));
                check(wire.contains("workspace")&&wire.contains("edit")&&wire.contains("run"),"tools not offered");
            }
            if(i==2)check(wire.contains("QA_ADK_SOURCE"),"wrong file content");
            if(i>0)check(!wire.contains("替换 · main.cpp")&&!wire.contains("读取 · main.cpp")&&
                !wire.contains("编译试跑 · 退出码"),"display summaries leaked to model");
            if(i==4){
                check(wire.contains(marker)&&main(()->a.current().name.equals(project.name)&&
                    a.current().source().equals(project.source().replace(",77);",","+number+");"))),"missing compile output");
                result.putString(prefix+"Output",marker);
            }
            if(!manual&&i==4&&vendor!=null&&background){
                test.awaitUi(a.operator::backgroundTransfer,"authorized service");
                main(()->{a.startActivity(new Intent().setClassName(a,"dev.vklab.lab.CliCurtain"));return null;});
                test.awaitUi(()->!a.foreground(),"covered");
                check(main(a.operator::backgroundTransfer),"background transfer dropped");
                result.putBoolean("covered",true);
            }
            post.gate.countDown();
        }
        test.awaitUi(()->!a.operator.active()&&task.closed&&a.foreground(),"ADK response complete");
        test.waitForIdleSync();
        PlanBackgroundChecks.awake(test,a,false,prefix+" released");unchanged();
        var usage=task.totals();
        check(usage.posts()==5&&usage.tools()==4&&posts.size()==before+5&&prompts==(manual?1:0)&&
            !task.canTransfer()&&main(()->field(session,"confirmation")==null&&
            CodexUiChecks.text(((ChatFeed)field(panel,"feed")).view).contains(done)),"wrong usage, confirmation or answer");
        var feed=main(()->CodexUiChecks.text(((ChatFeed)field(panel,"feed")).view));
        check(feed.contains("读取 · main.cpp · "+project.source().length()+" 字符"),"read summary");
        check(feed.contains("替换 · main.cpp · 5 → 5 字符"),"edit summary");
        check(feed.contains("编译试跑 · 退出码 0"),"run summary");
        check(!feed.contains("QA_ADK_SOURCE")&&!feed.contains("printf("),"source in summaries");
        result.putBoolean(prefix+"ToolSummaries",true);
        result.putInt(prefix+"Prompts",prompts);result.putInt(prefix+"Tools",4);result.putInt(prefix+"Posts",5);
        result.putBoolean(prefix+"Released",true);
    }
}
