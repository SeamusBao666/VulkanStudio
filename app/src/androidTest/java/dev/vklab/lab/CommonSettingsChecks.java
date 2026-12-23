package dev.vklab.lab;

import android.app.AlertDialog;
import android.app.UiAutomation;
import android.app.appfunctions.*;
import android.app.appsearch.GenericDocument;
import android.os.CancellationSignal;
import android.os.OutcomeReceiver;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.text.Spanned;
import android.text.style.ImageSpan;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Map;
import static dev.vklab.lab.StudioAiChecks.check;
import static dev.vklab.lab.StudioAiChecks.field;
import static dev.vklab.lab.Protocol.obj;

/** Exercise budgets without changing real grants, approval mode or user preferences. */
final class CommonSettingsChecks {
    private final StudioAiChecks test;
    CommonSettingsChecks(StudioAiChecks test){this.test=test;}

    private void counters(){
        var data=obj("text","sample");
        var defaults=new TaskBudget(new AgentLimits(Map.of()));
        check(!defaults.timedOut(1199999)&&defaults.timedOut(1200000),"default duration");
        check(!new TaskBudget(new AgentLimits(Map.of("MINUTES",0))).timedOut(Long.MAX_VALUE),"unlimited duration");
        for(int i=0;i<6;i++){
            check(defaults.externalResult("state",obj("action","state"),data,true)==null,"compile status polling");
            check(defaults.externalResult("log",obj("action","log"),data,true)==null,"compile log polling");
        }
        for(int i=0;i<8;i++){
            check(defaults.canRun(),"early run limit");
            defaults.startedRun();
        }
        check(!defaults.canRun()&&defaults.runsRemaining()==0,"default runs");
        check(defaults.limits.get(AgentLimits.Option.CHARS)==20&&defaults.limits.get(AgentLimits.Option.IMAGES)==24,
            "provider defaults");
        for(int i=0;i<24;i++)check(defaults.beginImage(),"early image limit");
        check(!defaults.beginImage()&&defaults.agentState().optInt("imagesUsed")==24
            &&defaults.agentState().optInt("imageLimit")==24&&!defaults.state().has("imageLimit"),"image budget boundary");
        var fresh=new TaskBudget(defaults.limits);
        check(fresh.agentState().optInt("imagesUsed")==0&&fresh.beginImage(),"per-task images");
        var unbounded=new TaskBudget(new AgentLimits(Map.of("IMAGES",0)));
        for(int i=0;i<60;i++)check(unbounded.beginImage(),"unlimited images");
        check(AgentLimits.Option.IMAGES.value(AgentLimits.Option.IMAGES.index(48))==48,"long task option");
        var legacy=Map.of("CHARS",16,"IMAGES",6,"RUNS",5,"MINUTES",15,"CLAUDE.CHARS",0,
            "OPENAI.CHARS",32,"GEMINI.IMAGES",12);
        var chat=new AgentLimits(legacy,AgentLimits.manufacturer(null));
        var api=new AgentLimits(legacy,AgentLimits.manufacturer(ApiVendor.OPENAI));
        var gemini=new AgentLimits(legacy,AgentLimits.manufacturer(ApiVendor.GEMINI));
        check(chat.get(AgentLimits.Option.CHARS)==32&&api.get(AgentLimits.Option.CHARS)==32
            &&new AgentLimits(legacy,AgentLimits.manufacturer(ApiVendor.CLAUDE)).get(AgentLimits.Option.CHARS)==0
            &&gemini.get(AgentLimits.Option.CHARS)==16&&gemini.get(AgentLimits.Option.IMAGES)==12
            &&api.get(AgentLimits.Option.IMAGES)==6&&chat.get(AgentLimits.Option.RUNS)==5
            &&gemini.get(AgentLimits.Option.MINUTES)==15,"limits migration or channel leak");
        var ten=new TaskBudget(new AgentLimits(Map.of("STEPS",10,"RUNS",10)));
        for(int i=0;i<10;i++){
            check(ten.beginStep()==null&&ten.canRun(),"configured limit");
            ten.startedRun();
        }
        check(ten.beginStep()!=null&&!ten.canRun()&&ten.state().optInt("runsUsed")==10,"configured ceiling");
        var unlimited=new TaskBudget(new AgentLimits(Map.of("RUNS",0,"STEPS",0,"ERRORS",0,"REPEATS",0)));
        var cmd=obj("action","read","path","main.cpp");
        for(int i=0;i<130;i++){
            check(unlimited.beginStep()==null&&unlimited.canRun()&&unlimited.failed()==null,"hidden limit");
            unlimited.startedRun();
            check(unlimited.externalResult("read",cmd,data,false)==null,"unlimited repeated query");
        }
        check(unlimited.runsRemaining()==null&&unlimited.steps()==130,"unlimited count");
        var other=new TaskBudget(new AgentLimits(Map.of()));
        check(other.runsRemaining()==8&&other.failed()==null&&other.failed()==null,"caller isolation");
        check(other.externalResult("read",cmd,data,false)==null&&other.failed()==null,"success resets errors");
        check(other.externalResult("read",cmd,data,false)==null&&other.externalResult("read",cmd,data,false)==null
            &&other.externalResult("read",cmd,data,false)!=null,"repeat guard");
        other.changed();
        check(other.externalResult("read",cmd,data,false)==null,"changed file");
        check(other.failed()==null&&other.failed()==null&&other.failed()==null&&other.failed()!=null,"error guard");
    }
    // Exercise platform discovery and argument validation only. Neither call can request a grant.
    @android.annotation.TargetApi(36)
    private static void checkTapEndpoint(StudioActivity a)throws Exception{
        check(!a.deviceActive(),"requires an idle editor");
        for(boolean valid:new boolean[]{false,true}){
            var args=new GenericDocument.Builder<>("","","params").setPropertyLong("x",500).setPropertyLong("y",500)
                .setPropertyLong("x2",800).setPropertyLong("y2",valid?400:1001).build();
            var request=new ExecuteAppFunctionRequest.Builder(a.getPackageName(),StudioFunctions.PREFIX+"tap")
                .setParameters(args).build();
            var result=new CompletableFuture<Integer>();
            a.getSystemService(AppFunctionManager.class).executeAppFunction(request,Runnable::run,new CancellationSignal(),
                new OutcomeReceiver<>(){
                    public void onResult(ExecuteAppFunctionResponse response){result.complete(-1);}
                    public void onError(AppFunctionException e){result.complete(e.getErrorCode());}
                });
            int code=result.get(6,TimeUnit.SECONDS);
            check(code==(valid?AppFunctionException.ERROR_DENIED:AppFunctionException.ERROR_INVALID_ARGUMENT),
                "AppFunctions tap rejection "+code);
        }
    }
    private static void fits(TextView button){
        var rect=new Rect();
        check(button.getGlobalVisibleRect(rect)&&rect.width()==button.getWidth()&&rect.height()==button.getHeight()
            &&button.getLineCount()==1&&button.getLayout().getEllipsisCount(0)==0,
            "clipped "+button.getContentDescription());
    }
    void run(Context ctx)throws Exception{
        counters();
        var catalog=StudioActions.catalog(true);
        check(!catalog.getJSONObject("run").getJSONObject("properties").has("x")
            &&StudioActions.catalog(false).getJSONObject("run").getJSONObject("properties").has("x2"),"async run schema");
        var props=catalog.getJSONObject("tap").getJSONObject("properties");
        check(props.has("x2")&&props.has("endY2")&&props.has("durationMs"),"external tap schema");
        for(var invalid:java.util.List.of(obj("x2",2),obj("endX2",0,"endY2",0),obj("x2",-1,"y2",26),
                obj("x2",900,"y2",1001),obj("durationMs",5001))){
            invalid.put("action","tap").put("x",0).put("y",0);
            try{StudioActions.parse(invalid.toString());throw new AssertionError("accepted "+invalid);}
            catch(java.io.IOException expected){}
        }
        check("x86_64".equals(android.os.Build.SUPPORTED_ABIS[0]),"use phone AVD");
        ApiChecks.catalogContracts();
        var a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        var ui=(StudioUi)field(a,"ui");
        var panel=field(field(a,"assistant"),"codex");
        var menus=field(panel,"menus");
        var before=new AgentLimits(a).summary(false);
        var approval=a.approvalMode();
        var auto=test.getUiAutomation();
        try{
            test.awaitUi(()->a.foreground()&&a.hasWindowFocus(),"foreground");
            if(android.os.Build.VERSION.SDK_INT>=36)checkTapEndpoint(a);
            test.runOnMainSync(a::options);
            test.waitForUiFrame();
            var options=auto.getRootInActiveWindow();
            check(options!=null&&!options.findAccessibilityNodeInfosByText("运行前确认").isEmpty()
                &&options.findAccessibilityNodeInfosByText("任务限制").isEmpty(),"redundant overflow entry");
            test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
            test.awaitUi(a::hasWindowFocus,"menu closed");
            test.runOnMainSync(a::ai);
            var tabs=(LinearLayout)field(panel,"routes");
            for(int turn:new int[]{0,1,0}){
                check(auto.setRotation(turn),"rotation");
                test.awaitUi(()->ui.wide==(turn==1)&&ui.tools.getHeight()>0&&!ui.body.isLayoutRequested(),"layout");
                test.uiScreen("general-"+turn);
                test.runOnMainSync(()->{
                    check(tabs.getChildCount()==6,"AI toolbar");
                    for(int i=0;i<6;i++)fits((TextView)tabs.getChildAt(i));
                    if(turn==0)check(ui.tools.getHeight()==ui.dp(48),"bottom navigation height");
                    for(int i=0;i<4;i++){
                        var tab=(TextView)ui.tools.getChildAt(i);
                        fits(tab);
                        check(turn==1?tab.getCompoundDrawables()[1]!=null:
                            tab.getText() instanceof Spanned text&&text.getSpans(0,text.length(),ImageSpan.class).length==1,
                            "wrong navigation layout");
                    }
                    tabs.getChildAt(3).performClick();
                });
                test.uiScreen("limits-"+turn);
                var dialog=(AlertDialog)field(menus,"limitsDialog");
                check(dialog!=null&&dialog.isShowing(),"missing settings");
                if(turn==0){
                    test.press(ctx.getString(R.string.ai_limits_unlimited));
                    test.runOnMainSync(()->{
                        var labels=new java.util.ArrayList<android.view.View>();
                        dialog.getWindow().getDecorView().findViewsWithText(labels,"不限",android.view.View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
                        check(labels.stream().filter(v->v.getContentDescription().toString().contains("　不限")).count()
                            ==5,"unlimited must cover only shared limits");
                    });
                    test.press(ctx.getString(R.string.ai_limits_restore));
                    test.uiScreen("shared-defaults");
                    test.runOnMainSync(()->{
                        var labels=new java.util.ArrayList<android.view.View>();
                        dialog.getWindow().getDecorView().findViewsWithText(labels,"编译运行　8 次",android.view.View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
                        check(labels.size()==1,"run default not restored");
                    });
                }
                test.runOnMainSync(()->dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick());
                test.waitForIdleSync();
                check(before.equals(new AgentLimits(a).summary(false))&&approval==a.approvalMode(),"cancel changed settings");
            }
            test.press("内置 AI");
            test.uiScreen("provider-list");
            test.press("OpenAI");test.uiScreen("openai-access");
            test.press("API Key");
            check(ApiVendor.selected==ApiVendor.OPENAI,"API Key branch");
            test.press("OpenAI API 设置");test.press("输入和附图限制");
            test.uiScreen("provider-limits");
            var perVendor=(AlertDialog)field(menus,"limitsDialog");
            check(perVendor!=null&&perVendor.isShowing(),"provider settings");
            var root=auto.getRootInActiveWindow();
            check(!root.findAccessibilityNodeInfosByText("累计输入文本").isEmpty()
                &&!root.findAccessibilityNodeInfosByText("带图请求次数").isEmpty()
                &&root.findAccessibilityNodeInfosByText("编译运行").isEmpty(),"settings separation");
            test.press("恢复默认");
            test.uiScreen("provider-defaults");
            root=auto.getRootInActiveWindow();
            check(!root.findAccessibilityNodeInfosByText("20 万字符").isEmpty()
                &&!root.findAccessibilityNodeInfosByText("24 次").isEmpty(),"provider defaults UI");
            test.runOnMainSync(()->perVendor.getButton(AlertDialog.BUTTON_NEGATIVE).performClick());
            test.waitForIdleSync();
            test.press("切换至 ChatGPT 登录");
            check(ApiVendor.selected==null,"ChatGPT branch");
            test.press("ChatGPT 设置");test.uiScreen("chatgpt-settings");
            test.press("输入和附图限制");
            var chatLimits=(AlertDialog)field(menus,"limitsDialog");
            check(chatLimits!=null&&chatLimits.isShowing(),"ChatGPT limits");
            test.runOnMainSync(()->chatLimits.getButton(AlertDialog.BUTTON_NEGATIVE).performClick());
            test.press("切换至 OpenAI API Key");
            check(ApiVendor.selected==ApiVendor.OPENAI,"switch to API");
            new ApiChecks(test).catalogPicker((CodexPanel)panel);
            test.press("内置 AI");test.press("OpenAI");test.press("ChatGPT 登录");
            check(ApiVendor.selected==null,"restore ChatGPT");
            var modePicker=(android.view.View)field(panel,"modePicker");
            test.runOnMainSync(()->modePicker.performLongClick());
            test.waitForIdleSync();
            var shortcut=(AlertDialog)field(menus,"limitsDialog");
            check(shortcut!=null&&shortcut.isShowing(),"provider limits shortcut");
            test.runOnMainSync(()->shortcut.getButton(AlertDialog.BUTTON_NEGATIVE).performClick());
            test.waitForIdleSync();
            check(before.equals(new AgentLimits(a).summary(false))&&approval==a.approvalMode(),"settings changed");
            for(int i=0;i<4;i++){
                int index=i;
                test.runOnMainSync(()->ui.tools.getChildAt(index).performClick());
                test.awaitUi(()->ui.onPage(StudioUi.Page.values()[index]),"navigation "+i);
            }
        }finally{
            test.runOnMainSync(a::finish);
            auto.setRotation(UiAutomation.ROTATION_UNFREEZE);
        }
    }
}
