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
        if(next==Approval.MANUAL&&vendor==ApiVendor.DEEPSEEK){
            var general=CommonSettingsChecks.general(test,a);
            var entry=general.getWindow().getDecorView().findViewWithTag(R.string.ui_approval_mode);
            main(()->{check(entry.performClick(),"general policy entry");return null;});
            result.putBoolean("generalApproval",true);
        }else menus.ui.click("approval");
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
            obj("id",model,"supports_tools",true);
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
            menus.ui.click("modelPicker");menus.choose(vendor.manualOnly(id)?id+" · "+a.getString(R.string.model_trial):id);
            check(id.equals(panel.choices().model().slug())&&!panel.choices().automatic()&&
                ((TextView)field(panel,"modelPicker")).getText().toString().contains(id),"GLM choice not retained");
        }
        menus.ui.click("modePicker");menus.option("Agent · Codex");
        check(panel.engine()==AgentDriver.Engine.CODEX&&panel.choices().model().slug().equals("glm-qa-next"),
            "GLM custom ID lost entering Codex");
        menus.ui.click("modelPicker");menus.choose("glm-4.6 · "+a.getString(R.string.model_trial));
        menus.ui.click("modePicker");menus.option("Agent · ADK");
        check(panel.engine()==AgentDriver.Engine.ADK&&panel.choices().model().slug().equals("glm-4.6"),
            "GLM custom ID lost returning to ADK");
        result.putBoolean("glmTrial",true);
        menus.ui.click("modelPicker");menus.choose(a.getString(R.string.ui_auto_prefix)+model);
        check(catalogs.get()==before&&posts.isEmpty()&&!a.operator.active()&&panel.choices().automatic(),"hidden request");
        result.putBoolean("customReselected",true);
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
            var history=(AiHistory)field(panel,"history");
            boolean was=history.enabled();
            history.enabled(false);
            try{
                policy(Approval.AUTO);
                if(vendor==ApiVendor.OPENAI||vendor==ApiVendor.DEEPSEEK||plan!=null){
                    menus.ui.click("modePicker");menus.option("Agent · Codex");
                    check(panel.engine()==AgentDriver.Engine.CODEX&&a.approvalMode()==Approval.AUTO,"Codex policy");
                    menus.ui.click("modePicker");menus.option("Agent · ADK");
                    check(panel.engine()==AgentDriver.Engine.ADK&&a.approvalMode()==Approval.AUTO&&
                        model.equals(panel.choices().model().slug()),"ADK policy");
                    result.putBoolean("agentSwitch",true);
                }
                unchanged();
                round(false);
                policy(Approval.MANUAL);
                round(true);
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
        result.putInt(prefix+"Prompts",prompts);result.putInt(prefix+"Tools",4);result.putInt(prefix+"Posts",5);
        result.putBoolean(prefix+"Released",true);
    }
}
