package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.SystemClock;
import android.widget.EditText;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioAiChecks.*;

/**
 * Operator-attended test on a separate application ID. All confirmations (including
 * pairing and every input) are real user actions. No model network or account.
 */
final class LiveDeviceChecks implements ProviderChecks.Reply {
    private final StudioActivity a;
    private volatile int step;
    private volatile String stage="waiting";
    private LiveDeviceChecks(StudioActivity a){this.a=a;}
    public boolean deviceTools(){return true;}

    public String respond(JSONObject result,Bitmap frame)throws Exception{
        if(result.has("error"))throw new AssertionError("device action denied");
        switch(step++){
            case 0:
                stage="view";
                return obj("action","device_view","message","查看独立应用私有屏（本机离线测试）").toString();
            case 1:
                record(frame,CounterProof.BEFORE);
                stage="tap";
                return obj("action","device_tap","deviceFrame",result.getString("deviceFrame"),
                    "x",500,"y",500,"message","已核对 00，点击中心一次").toString();
            case 2:
                check(result.getBoolean("dispatched")&&!result.getBoolean("effectVerified"),"missing dispatch");
                stage="verify";
                return obj("action","device_view","message","核对点击后的私有屏").toString();
            case 3:
                record(frame,CounterProof.AFTER);
                stage="verified";
                return obj("action","done","message","本机无线 ADB 已通过。实际私有屏 00 → 01，仅一次点击。模型响应由本地测试生成。").toString();
            default: throw new AssertionError("unexpected extra request");
        }
    }
    private void record(Bitmap frame,int phase)throws Exception{
        check(CounterProof.matches(frame,phase),"counter pixels");
        try(var out=a.openFileOutput("counter-"+phase+".png",Context.MODE_PRIVATE)){
            check(frame.compress(Bitmap.CompressFormat.PNG,100,out),"counter proof");
        }
    }
    private static void prefill(android.view.View v,String pkg){
        if(v instanceof EditText input&&v.getContext().getString(R.string.device_pair_package).contentEquals(input.getHint())&&input.isEnabled()){
            input.setText(pkg);
        }
        if(v instanceof android.view.ViewGroup group)
            for(int i=0;i<group.getChildCount();i++)prefill(group.getChildAt(i),pkg);
    }
    static String run(StudioAiChecks test)throws Exception{
        var ctx=test.getTargetContext();
        check(ctx.getPackageName().equals("dev.vklab.lab.device.trial"),"isolated install only");
        var target=DeviceTarget.select(ctx,"dev.vklab.counter.touch14");
        check(target.signer().equals("8b38305b025088795f25e96e782734ae2f8a965ae3a46ce4bb982671b55dc9fc")
            &&target.version()==2,"unexpected test app");
        var a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        test.awaitUi(()->a.foreground()&&a.hasWindowFocus(),"editor");
        var script=new LiveDeviceChecks(a);
        var devices=a.operator.devices;
        var done=new AtomicBoolean();
        var started=new AtomicBoolean();
        test.runOnMainSync(()->{
            a.ai();
            a.hint("本机离线验证 · 请与无线调试分屏，再到 AI → 通用设置 → Computer Use");
        });
        long end=SystemClock.elapsedRealtime()+600000;
        Object last=null;
        while(!done.get()&&SystemClock.elapsedRealtime()<end){
            Thread.sleep(250);
            var dialog=(AlertDialog)field(devices,"dialog");
            if(dialog!=null&&dialog!=last&&!devices.open()){
                last=dialog;
                // Fill only the public test package name. Never inspect or interact with credentials.
                test.runOnMainSync(()->{
                    if(!dialog.isShowing()||devices.open())return;
                    prefill(dialog.getWindow().getDecorView(),target.name());
                });
            }
            test.runOnMainSync(()->{
                if(a.isDestroyed()||a.isFinishing()){done.set(true);return;}
                if(started.get()){
                    if(!devices.open())done.set(true);
                    return;
                }
                if(!devices.valid())return;
                boolean selected=false;
                try{
                    var chosen=(DeviceTarget[])field(field(devices,"connection"),"targets");
                    selected=chosen.length==1&&target.equals(chosen[0]);
                }
                catch(Exception ignored){}
                if(!selected||a.approvalMode()!=Approval.MANUAL||!target.current(a)){devices.stop();done.set(true);return;}
                started.set(true);
                devices.authorize(target.name(),"本机离线合成模型（仅测试计数器 00 → 01，留存两张回执，无网络请求）",device->{
                    if(device==null||!target.current(a)||a.approvalMode()!=Approval.MANUAL)return;
                    var task=a.operator.new ProviderTask(observer->new ProviderChecks(script,observer),
                        ModelProvider.Selection.AUTO,AgentDriver.open());
                    if(!a.operator.beginTask("本机合成模型测试 · 查看计数器 00，点击一次，核对 01。",
                        new StudioOperator.Grant(false,true),task,List.of(),device))task.close();
                });
            });
        }
        if(!"verified".equals(script.stage)){
            test.runOnMainSync(devices::stop);
            throw new AssertionError("not verified at "+script.stage);
        }
        Thread.sleep(1500);
        return "PASS · user-paired local wireless ADB, Koog synthetic vision, 00 → single tap → 01";
    }
}
