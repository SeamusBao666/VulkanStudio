package dev.vklab.lab;

import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.view.View;
import android.os.SystemClock;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import static dev.vklab.lab.StudioAiChecks.*;

/** Signed-out emulator only. Calls use synthetic in-memory HTTPS. */
final class PlanBackgroundChecks {
    private enum Scenario { DEFAULT_OFF, GLOBAL_OFF, COMPLETE, PICKER, SLEEP, OTHER_APP, STOP, REVOKE }
    private final StudioAiChecks test;
    private final StudioActivity a;
    private final CodexPlanUiChecks plan;

    private PlanBackgroundChecks(StudioAiChecks test,StudioActivity a,CodexPlanUiChecks plan){
        this.test=test;this.a=a;this.plan=plan;
    }
    static void run(StudioAiChecks test,StudioActivity a,CodexPlanUiChecks plan)throws Exception{
        check(StudioActivity.backgroundTasks(a)&&!a.getSystemService(android.app.KeyguardManager.class).isDeviceSecure(),
            "requires disposable emulator with default background option and no screen credential");
        var checks=new PlanBackgroundChecks(test,a,plan);
        for(var engine:AgentDriver.Engine.values()){
            if(plan.panel.engine()!=engine){
                plan.ui.click("modePicker");
                plan.option("Agent · "+engine.title);
            }
            test.waitForIdleSync();
            var model=(android.widget.TextView)field(plan.panel,"modelPicker");
            var mode=(android.widget.TextView)field(plan.panel,"modePicker");
            String auto=a.getString(R.string.ai_model,"gpt-6.3-astra");
            check(auto.contentEquals(model.getText())&&model.getLineCount()==1
                &&model.getLayout().getEllipsisCount(0)==0&&mode.getLayout().getEllipsisCount(0)==0
                &&mode.getText().toString().contains(engine.title),"model or engine clipped");
            test.checkpoint("Shortcuts "+mode.getText()+" | "+model.getText()+" "+model.getWidth()+"x"+model.getHeight());
            checks.setting(false,false);
            checks.exercise(engine,Scenario.DEFAULT_OFF);
            if(engine==AgentDriver.Engine.values()[0])checks.optIn();
            else checks.setting(false,true);
            checks.setting(true,false);
            if(engine==AgentDriver.Engine.CODEX){
                CommonSettingsChecks.background(test,a,false);
                try{
                    check(!plan.panel.planBackground()&&!StudioActivity.backgroundTasks(a),"single switch did not revoke");
                    checks.exercise(engine,Scenario.GLOBAL_OFF);
                }finally{CommonSettingsChecks.background(test,a,true);}
                checks.setting(true,false);
            }
            checks.exercise(engine,Scenario.COMPLETE);
            checks.exercise(engine,engine==AgentDriver.Engine.CODEX?Scenario.PICKER:
                engine==AgentDriver.Engine.ADK?Scenario.SLEEP:Scenario.OTHER_APP);
            checks.exercise(engine,Scenario.STOP);
            checks.exercise(engine,Scenario.REVOKE);
            checks.setting(false,false);
        }
        CommonSettingsChecks.background(test,a,true);
    }
    private void optIn()throws Exception{
        var prefs=a.getSharedPreferences("studio_settings",0);
        boolean had=prefs.contains("plan_welcome_seen"),seen=prefs.getBoolean("plan_welcome_seen",false);
        prefs.edit().remove("plan_welcome_seen").apply();
        try{firstLogin();}
        finally{
            if(had)prefs.edit().putBoolean("plan_welcome_seen",seen).apply();
            else prefs.edit().remove("plan_welcome_seen").apply();
        }
    }
    private void firstLogin()throws Exception{
        var panel=plan.panel;
        var show=CodexPanel.class.getDeclaredField("showWelcome");show.setAccessible(true);
        var welcome=CodexPanel.class.getDeclaredMethod("welcome");welcome.setAccessible(true);
        test.runOnMainSync(()->{
            try{show.setBoolean(panel,true);welcome.invoke(panel);}
            catch(Exception e){throw new AssertionError(e);}
        });
        var dialog=(android.app.AlertDialog)field(panel,"popup");
        check(dialog!=null&&dialog.isShowing(),"one first-use notice required");
        {
            var yes=dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE);
            test.awaitUi(()->yes.hasWindowFocus()&&yes.isShown(),"first welcome ready");
            check(!panel.planBackground()&&yes.getFilterTouchesWhenObscured()
                &&a.getString(R.string.ui_got_it).contentEquals(yes.getText())
                &&!dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).isShown(),"informational welcome only");
            test.waitForUiFrame();test.tapView(yes);
            test.awaitUi(()->!dialog.isShowing()&&a.hasWindowFocus(),"welcome closed");
        }
        test.runOnMainSync(()->{
            try{show.setBoolean(panel,true);welcome.invoke(panel);}
            catch(Exception e){throw new AssertionError(e);}
        });
        test.waitForIdleSync();
        check(!panel.planBackground()&&a.hasWindowFocus(),"returning sign-in must not ask or grant");
        setting(false,true);
        test.checkpoint("welcome does not grant, no repeated prompt, explicit permission only in General");
    }
    private void setting(boolean expected,boolean change)throws Exception{
        setting(test,a,plan.panel,expected,change);
    }
    static void setting(StudioAiChecks test,StudioActivity a,CodexPanel panel,boolean expected,boolean change)throws Exception{
        boolean target=change?!expected:expected;
        check(panel.planBackground()==expected,"unexpected login state");
        CommonSettingsChecks.background(test,a,target);
        check(panel.planBackground()==target&&(!target||StudioActivity.backgroundTasks(a)),"single plan control");
    }
    static void cli(StudioAiChecks test,StudioActivity a,CodexPlanUiChecks plan,android.os.Bundle result)throws Exception{
        check(BuildConfig.CLI_RUNTIME&&BuildConfig.CLI_CODE_MODE_PROOF&&"dev.vklab.lab.cliproof".equals(a.getPackageName())
            &&((ChatGptAuth)field(plan.panel,"auth")).temporary(),"offline signed-out fixture required");
        var prefs=a.getSharedPreferences("studio_settings",0);
        boolean had=prefs.contains("background_tasks"),initial=StudioActivity.backgroundTasks(a);
        long login=plan.panel.backgroundSession();
        check(login>=0&&!plan.panel.planBackground(),"unexpected initial plan consent");
        result.putBoolean("newLoginUnchanged",true);
        try{
            for(boolean allow:new boolean[]{true,false}){
                var routes=(android.widget.LinearLayout)field(a.feedbackPanel(),"routes");
                var entry=routes.getChildAt(3);
                test.awaitUi(()->entry.hasWindowFocus()&&entry.isShown()&&a.foreground(),"General entry");
                test.runOnMainSync(()->check(entry.getFilterTouchesWhenObscured()&&entry.performClick(),"General"));
                var dialog=(android.app.AlertDialog)field(a,"general");
                var toggle=(android.widget.CheckBox)dialog.getWindow().getDecorView().findViewWithTag(R.string.settings_background_tasks);
                test.awaitUi(()->toggle.isShown()&&toggle.hasWindowFocus(),"protected settings");
                test.runOnMainSync(()->{
                    var body=(android.widget.LinearLayout)toggle.getParent();
                    var approval=body.findViewWithTag(R.string.ui_approval_mode);
                    var awake=body.findViewWithTag(R.string.settings_keep_awake);
                    check(body.getChildCount()==5&&approval!=null&&approval.getFilterTouchesWhenObscured()&&
                        awake instanceof android.widget.CheckBox&&awake.getFilterTouchesWhenObscured()&&
                        toggle.getFilterTouchesWhenObscured()&&toggle.isChecked()!=allow
                        &&a.getString(R.string.plan_background_notice).contentEquals(((android.widget.TextView)body.getChildAt(1)).getText()),
                        "one switch plus disclosure");
                    check(toggle.performClick()&&toggle.isChecked()==allow&&StudioActivity.backgroundTasks(a)==allow&&
                        plan.panel.planBackground()==allow&&plan.panel.backgroundSession()==login,"effective plan choice");
                    dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
                });
                test.awaitUi(()->!dialog.isShowing()&&a.hasWindowFocus(),"General closed");
                String answer="PLAN_"+UUID.randomUUID();
                int count=plan.posts.size();
                var task=plan.sendHeld("Offline background continuation "+count,answer);
                test.awaitUi(()->plan.posts.size()>count||!a.operator.active(),"plan request");
                check(plan.posts.size()==count+1,"plan POST");
                var post=plan.posts.get(count);
                check(post.entered.await(10,TimeUnit.SECONDS),"stream");
                if(allow)test.awaitUi(a.operator::backgroundTransfer,"active data-sync service");
                check(task.canTransfer()==allow,"service state");
                try{
                    test.runOnMainSync(()->a.startActivity(new android.content.Intent().setClassName(a,"dev.vklab.lab.CliCurtain")));
                    test.awaitUi(()->!a.foreground(),"covered");
                    if(allow){
                        check(!task.closed&&task.canTransfer(),"cancelled authorized transfer");
                        post.gate.countDown();
                    }else check(post.gate.await(5,TimeUnit.SECONDS),"foreground-only transfer not cancelled");
                    test.awaitUi(()->!a.operator.active()&&task.closed,"completion");
                }finally{post.gate.countDown();}
                test.awaitUi(a::foreground,"return to Studio");
                check(plan.feed().contains(answer)==allow&&plan.posts.size()==count+1&&plan.unexpected.get()==0
                    &&!task.canTransfer()&&plan.panel.backgroundSession()==login&&plan.panel.planBackground()==allow,
                    "reply, account or transfer changed");
                if(allow){
                    var history=new AiHistory(a);
                    var scope=a.current().key();
                    check(AiRequestService.DISK.submit(()->history.turns(history.selected(scope)).toString().contains(answer))
                        .get(10,TimeUnit.SECONDS),"restored account history");
                    result.putBoolean("historyReadback",true);
                }
                result.putBoolean(allow?"planContinued":"planStopped",true);
            }
            result.putInt("posts",plan.posts.size());
            result.putBoolean("singleToggle",true);
        }finally{
            if(had)prefs.edit().putBoolean("background_tasks",initial).commit();
            else prefs.edit().remove("background_tasks").commit();
        }
    }
    static void shell(StudioAiChecks test,String command)throws Exception{
        try(var stream=new ParcelFileDescriptor.AutoCloseInputStream(test.getUiAutomation().executeShellCommand(command))){
            stream.readAllBytes();
        }
    }
    static void awake(StudioAiChecks test,StudioActivity a,boolean expected,String phase){
        boolean[] value={false};
        test.runOnMainSync(()->{
            value[0]=a.deviceUi().root.getKeepScreenOn();
            if(expected)check(!a.updateIdle(),"active AI must block installation "+phase);
        });
        if(value[0]!=expected)test.checkpoint("Wrong keepScreenOn at "+phase+" expected="+expected);
        check(value[0]==expected,"keepScreenOn "+phase);
    }
    private void exercise(AgentDriver.Engine engine,Scenario scenario)throws Exception{
        int index=plan.posts.size();
        boolean sleep=scenario==Scenario.SLEEP;
        boolean read=scenario==Scenario.COMPLETE||sleep;
        String label=engine.title+" "+scenario,answer="RESULT-"+UUID.randomUUID();
        String prompt=(read?"读取当前 main.cpp，核对返回值。":"请求简短回复 ")+UUID.randomUUID();
        awake(test,a,false,label+" idle");
        var task=read?plan.sendHeldRead(prompt,answer):plan.sendHeld(prompt,answer);
        test.awaitUi(()->plan.posts.size()>index||!a.operator.active(),label+" request");
        check(plan.posts.size()==index+1&&field(task,"provider") instanceof ChatGptProvider
            &&((AgentDriver)field(task,"driver")).engine()==engine,label+" wrong route");
        var post=plan.posts.get(index);
        check(post.entered.await(10,TimeUnit.SECONDS),label+" stream not ready");
        var body=new JSONObject(post.sent.toString("UTF-8"));
        check(body.getBoolean("stream")&&!body.getBoolean("store")&&!body.has("background")
            &&body.getJSONArray("input").toString().contains(prompt),label+" invalid Responses request");
        awake(test,a,true,label+" in-flight");
        boolean disallowed=scenario==Scenario.DEFAULT_OFF||scenario==Scenario.GLOBAL_OFF;
        if(!disallowed){
            var transfer=(AiRequestService.AgentTransfer)field(task,"transfer");
            test.awaitUi(()->transfer!=null&&transfer.owner!=null,"Android foreground service");
        }
        boolean complete=scenario==Scenario.COMPLETE||scenario==Scenario.PICKER||
            scenario==Scenario.SLEEP||scenario==Scenario.OTHER_APP;
        try{
            if(scenario==Scenario.PICKER){
                plan.ui.click("attach");
                test.press(a.getString(R.string.ui_choose_image));
            }else if(scenario==Scenario.SLEEP)shell(test,"input keyevent KEYCODE_SLEEP");
            else if(scenario==Scenario.OTHER_APP){
                shell(test,"am start -W -a android.settings.SETTINGS");
                if("gms_sdk_xr64_x86_64".equals(android.os.Build.PRODUCT)){
                    // The XR emulator can show Settings alongside a still-resumed Studio.
                    // Only Home establishes an unambiguous background transition in that case.
                    test.waitForUiFrame();
                    boolean companion=a.foreground();
                    if(companion)shell(test,"input keyevent KEYCODE_HOME");
                    test.checkpoint(companion?"XR Settings alongside Studio, then Home":"XR Settings paused Studio directly");
                }
            }else shell(test,"input keyevent KEYCODE_HOME");
            test.awaitUi(()->!a.foreground(),label+" away");
            if(scenario==Scenario.PICKER)test.awaitUi(()->{
                var root=test.getUiAutomation().getRootInActiveWindow();
                return root!=null&&String.valueOf(root.getPackageName()).endsWith(".documentsui");
            },"DocumentsUI");
            var power=a.getSystemService(PowerManager.class);
            if(sleep)test.awaitUi(()->!power.isInteractive(),label+" screen off");
            awake(test,a,false,label+" hidden");
            long awayAt=SystemClock.elapsedRealtime();
            if(disallowed){
                check(post.gate.await(5,TimeUnit.SECONDS),label+" missing cancellation");
                test.awaitUi(()->task.closed&&!a.operator.active(),label+" closed on Home");
            }else{
                check(!task.closed&&post.gate.getCount()==1,label+" Home cancelled transfer");
                if(complete){
                    post.gate.countDown();
                    if(sleep){
                        test.awaitUi(()->plan.posts.size()>index+1||task.closed,label+" follow-up POST");
                        check(plan.posts.size()==index+2&&plan.posts.get(index+1).entered.await(10,TimeUnit.SECONDS)
                            &&!power.isInteractive()&&!a.foreground(),"follow-up not observed before wake");
                        test.checkpoint(label+" elapsedMs screenOff="+awayAt+" readResultPostObserved="+
                            SystemClock.elapsedRealtime()+" interactive=false");
                    }
                    test.awaitUi(()->task.closed&&!a.operator.active(),label+" completion while away");
                    check(!a.foreground()&&task.totals().reports()==(read?2:1),label+" missing background reply");
                    if(read){
                        var next=new JSONObject(plan.posts.get(index+1).sent.toString("UTF-8"));
                        check(!next.has("background")&&next.getBoolean("stream")&&!next.getBoolean("store")
                            &&next.getJSONArray("input").toString().contains("return 31415;"),label+" missing readback");
                    }
                }
            }
            if(sleep){
                check(!power.isInteractive()&&!a.foreground(),"screen woke before completion");
                test.checkpoint(label+" elapsedMs complete="+SystemClock.elapsedRealtime()+" interactive=false");
            }
        }finally{
            if(sleep){
                test.checkpoint(label+" elapsedMs wakeKey="+SystemClock.elapsedRealtime());
                shell(test,"input keyevent KEYCODE_WAKEUP");
            }
            if(scenario==Scenario.PICKER)shell(test,"input keyevent KEYCODE_BACK");
            shell(test,"am start -W -n "+a.getPackageName()+"/"+StudioActivity.class.getName());
            test.awaitUi(a::foreground,label+" return");
            test.waitForIdleSync();
        }
        awake(test,a,scenario==Scenario.STOP||scenario==Scenario.REVOKE,label+" return");
        if(scenario==Scenario.STOP){
            var send=(View)field(plan.panel,"send");
            check(send.isShown()&&send.isEnabled()&&"STOP".equals(String.valueOf(send.getTag())),label+" Stop");
            plan.ui.click("send");
        }else if(scenario==Scenario.REVOKE){
            setting(true,true);
            check(!task.canTransfer(),"revoked service stayed active");
            try{
                shell(test,"input keyevent KEYCODE_HOME");
                test.awaitUi(()->!a.foreground()&&task.closed,"off after in-flight revoke");
            }finally{
                shell(test,"am start -W -n "+a.getPackageName()+"/"+StudioActivity.class.getName());
                test.awaitUi(a::foreground,"return after revoke");
            }
        }
        check(post.gate.await(5,TimeUnit.SECONDS),label+" transfer not closed");
        test.awaitUi(()->task.closed&&!a.operator.active(),label+" cleanup");
        test.waitForIdleSync();
        awake(test,a,false,label+" finished");
        String feed=plan.feed();
        check(complete?feed.contains(answer)&&feed.indexOf(answer)==feed.lastIndexOf(answer)
            &&feed.contains("Agent · "+engine.title+" · ChatGPT"):!feed.contains(answer),label+" reply count or attribution");
        int count=read?2:1;
        check(task.totals().posts()==count&&task.totals().tools()==(read?1:0)&&plan.posts.size()==index+count
            &&plan.unexpected.get()==0&&plan.panel.engine()==engine&&ApiVendor.selected==null
            &&plan.panel.manualApproval(),label+" duplicate request, tool or route change");
        test.checkpoint("PASS "+label+" / return, plan POSTs="+count+" tools="+task.totals().tools()+" replies="+(complete?1:0));
    }
}
