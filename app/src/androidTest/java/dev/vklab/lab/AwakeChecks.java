package dev.vklab.lab;

import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import java.nio.file.Files;
import java.util.UUID;
import static dev.vklab.lab.StudioAiChecks.*;

/** Only the dedicated disposable test app, signed out, with an untouched sample. */
final class AwakeChecks {
    static void run(StudioAiChecks test,Context ctx)throws Exception{
        boolean xr="Android XR SDK built for x86_64".equals(Build.MODEL)
            &&"gms_sdk_xr64_x86_64".equals(Build.PRODUCT)&&"ranchu".equals(Build.HARDWARE);
        check(ctx.getPackageName().equals("dev.vklab.lab.drivers.lab30")&&"x86_64".equals(Build.SUPPORTED_ABIS[0])
            &&(Build.MODEL.contains("sdk_gphone")||xr)&&!new ChatGptAuth(ctx).signedIn()&&!ChatGptAuth.authorizing(),
            "signed-out test AVD required");
        for(var v:ApiVendor.values())check(!ApiKeyStorage.saved(ctx,v)&&!v.ready(),"empty test account slots required");
        var a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        test.awaitUi(()->a.foreground()&&a.hasWindowFocus(),"editor");
        var old=a.current().copy();
        check(!a.operator.active()&&!a.deviceActive()&&!((Assistant)field(a,"assistant")).connected()
            &&((Examples)field(a,"examples")).originalCopy(old),"idle example required");
        var prefs=ctx.getSharedPreferences("studio_settings",0);
        var prior=prefs.getAll();
        check((prior.containsKey("background_tasks")||StudioActivity.backgroundTasks(a))&&
            (prior.containsKey("keep_awake")||StudioActivity.keepAwake(a)),"switch defaults");
        var demo=Project.sample(ctx,"ondevice/glb","Awake-"+UUID.randomUUID().toString().substring(0,8)).check();
        var base=RunFiles.base(a,demo);
        check(!Files.exists(base)&&!a.getFileStreamPath(demo.key()).exists()&&!GitActions.incoming(a,demo),"test collision");
        var ui=a.deviceUi();
        var runner=(DeviceRunner)field(a,"deviceRunner");
        try{
            test.runOnMainSync(()->{a.loadDraft(demo);a.ai();});
            CommonSettingsChecks.awake(test,a,false);
            CommonSettingsChecks.background(test,a,false);
            CommonSettingsChecks.background(test,a,true);
            check(!prefs.getBoolean("keep_awake",true)&&!StudioActivity.keepAwake(a),"previous off lost");
            CommonSettingsChecks.awake(test,a,true);
            check(!ui.root.getKeepScreenOn(),"idle editor");
            test.awaitUi(()->ui.run.isShown()&&ui.run.isEnabled(),"Run");
            test.tapView(ui.run);
            test.awaitUi(()->runner.running()&&runner.hasFrame()&&ui.canvas.isShown(),"manual preview");
            check(!ui.root.getKeepScreenOn(),"manual run held the screen");
            if(xr){
                enterVr(test,ui,runner);
                xrFlag(test,a,false);
                test.runOnMainSync(ui.stop::performClick);
            }else test.tapView(ui.stop);
            test.awaitUi(()->!runner.active()&&!runner.inXr()&&a.hasWindowFocus()&&!ui.root.getKeepScreenOn(),"manual stop");
            test.checkpoint(xr?"PASS manual GLB + XR without screen hold":"PASS manual GLB without screen hold");

            // Real ADK actions and local GLB. Only the provider is a fixture.
            // Keep the Agent pending on ask_user while the same work changes surfaces.
            test.runOnMainSync(()->{a.ai();startAgent(a);});
            if(a.approvalMode()==Approval.MANUAL){
                test.awaitUi(()->!a.hasWindowFocus()&&a.operator.chatting()&&ui.root.getKeepScreenOn(),"awake during approval");
                test.press("确认操作");
            }
            test.awaitUi(()->a.operator.waiting()&&runner.running()&&runner.hasFrame()&&ui.root.getKeepScreenOn(),
                "ADK play and question");
            CommonSettingsChecks.awake(test,a,false);
            test.awaitUi(()->a.operator.waiting()&&!ui.root.getKeepScreenOn(),"disabled during Agent");
            CommonSettingsChecks.awake(test,a,true);
            test.awaitUi(()->a.operator.waiting()&&ui.root.getKeepScreenOn(),"enabled during Agent");
            test.tapView(ui.run);
            test.awaitUi(()->runner.paused()&&ui.root.getKeepScreenOn(),"work paused, Agent active");
            test.tapView(ui.run);
            test.awaitUi(()->!runner.paused()&&ui.root.getKeepScreenOn(),"work resumed");
            if(xr){
                enterVr(test,ui,runner);
                xrFlag(test,a,true);
                test.runOnMainSync(ui.run::performClick);
                test.awaitUi(()->runner.paused()&&a.operator.waiting(),"VR pause while waiting");
                xrFlag(test,a,true);
                test.runOnMainSync(ui.run::performClick);
                test.awaitUi(()->!runner.paused(),"VR resume");
                xrFlag(test,a,true);
                test.runOnMainSync(ui.stop::performClick);
            }else{
                PlanBackgroundChecks.shell(test,"input keyevent KEYCODE_HOME");
                test.awaitUi(()->!a.foreground()&&!ui.root.getKeepScreenOn()&&runner.paused()&&a.operator.waiting(),"Home");
                PlanBackgroundChecks.shell(test,"am start -W -n "+a.getPackageName()+"/"+StudioActivity.class.getName());
                test.awaitUi(()->a.hasWindowFocus()&&runner.paused()&&ui.root.getKeepScreenOn()&&a.operator.waiting(),
                    "Agent resumed, work stays paused");
                test.tapView(ui.stop);
            }
            test.awaitUi(()->!runner.active()&&!runner.inXr()&&a.hasWindowFocus()&&ui.root.getKeepScreenOn()
                &&a.operator.waiting(),"Stop work preserves Agent screen hold");
            test.runOnMainSync(a::codePage);
            test.waitForUiFrame();
            check(ui.onPage(StudioUi.Page.CODE)&&ui.root.getKeepScreenOn(),"Agent screen hold on Code");
            test.runOnMainSync(a::ai);
            test.runOnMainSync(()->check(!a.updateIdle(),"waiting Agent cannot install an update"));
            var stop=(android.view.View)field(a.feedbackPanel(),"send");
            test.awaitUi(()->a.hasWindowFocus()&&stop.isShown()&&stop.isEnabled()&&"STOP".equals(String.valueOf(stop.getTag())),
                "AI Stop button");
            test.waitForUiFrame();
            test.tapView(stop);
            test.awaitUi(()->!a.operator.active()&&!ui.root.getKeepScreenOn(),"Agent Stop releases display");
            test.checkpoint("PASS ADK play, ask_user, settings, pause, "+(xr?"XR":"Home")+
                ", work Stop and Code while Agent stays active, AI Stop released display");
        }finally{
            test.runOnMainSync(()->{
                a.operator.interrupt("结束常亮测试");
                a.stop();
                var edit=prefs.edit();
                for(String key:new String[]{"background_tasks","keep_awake"}){
                    if(prior.get(key) instanceof Boolean value)edit.putBoolean(key,value);
                    else edit.remove(key);
                }
                edit.apply();
                a.loadDraft(old);a.persist();a.finish();
            });
            if(Files.exists(base))RunFiles.erase(base);
            a.deleteFile(demo.key());
        }
    }
    private static void startAgent(StudioActivity a){
        var provider=new DriverChecks.Fixture((n,result,images)->switch(n){
            case 0 -> DriverChecks.call("play");
            case 1 -> {
                check(result.optBoolean("started"),"GLB did not start");
                yield DriverChecks.call("ask_user","message","要继续调试吗？");
            }
            default -> throw new AssertionError("unexpected follow-up");
        });
        var task=a.operator.new ProviderTask(observer->{provider.events=observer;return provider;},
            new ModelProvider.Selection(provider.modelName(),"high"),CodexDriver.open(a,AgentDriver.Engine.ADK));
        if(!a.operator.beginTask("运行当前工程并保持运行，再询问我是否继续调试。",StudioOperator.sendGrant(a.approvalMode()),
                task,java.util.List.of())){
            task.close();
            throw new AssertionError("ADK task rejected");
        }
    }
    private static void enterVr(StudioAiChecks test,StudioUi ui,DeviceRunner runner)throws Exception{
        test.awaitUi(()->ui.xrAvailable&&ui.vr.isShown()&&ui.vr.isEnabled(),"XR entry");
        test.tapView(ui.vr);
        test.awaitUi(()->runner.vrReady()&&!ui.root.getKeepScreenOn(),"VR takes over");
    }
    private static void xrFlag(StudioAiChecks test,StudioActivity a,boolean expected)throws Exception{
        // Inspect only this fixture's own XR window. Do not log window dumps.
        String window=a.getPackageName()+"/"+XrRunActivity.class.getName();
        boolean seen=false;
        for(int i=0;i<20;i++){
            try(var stream=new ParcelFileDescriptor.AutoCloseInputStream(
                    test.getUiAutomation().executeShellCommand("dumpsys window -a "+window))){
                String info=new String(stream.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
                if(info.contains(window)&&info.contains("mAttrs=")){
                    seen=true;
                    if(info.contains("KEEP_SCREEN_ON")==expected)return;
                }
            }
            Thread.sleep(150);
        }
        throw new AssertionError(seen?"XR KEEP_SCREEN_ON expected "+expected:"XR window not found");
    }
}
