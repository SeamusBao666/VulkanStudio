package dev.vklab.lab;

import android.app.*;
import android.content.Intent;
import android.os.Bundle;
import android.view.WindowManager;
import android.widget.TextView;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static dev.vklab.lab.StudioAiChecks.check;
import static dev.vklab.lab.Protocol.obj;

/** Simulated provider, no key, no wireless pairing. Only Cancel is used in the actual review dialog. */
final class BrowserLaunchChecks {
    static <T> T ui(Instrumentation test,Callable<T> action)throws Exception{
        var step=new FutureTask<>(action);test.runOnMainSync(step);return step.get();
    }
    private static Object field(Object obj,String name)throws Exception{
        var f=obj.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(obj);
    }
    static void run(Instrumentation test,Bundle out)throws Exception{
        var a=(StudioActivity)test.startActivitySync(new Intent(test.getTargetContext(),StudioActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        var access=a.operator.devices;
        try{
            Thread.sleep(800);
            var calls=new AtomicInteger();
            for(String prompt:List.of("打开随便一个视频网站","打开内置浏览器","打开 B 站","打开 main.cpp"))
                ui(test,()->{access.authorize(prompt,"fixture",device->{if(device==null)calls.incrementAndGet();});return null;});
            check(calls.get()==4&&!access.open(),"no address prompt or pairing");
            out.putString("entry","PASS no setup / manual address prompt");
            class Script implements ProviderChecks.Reply {
                final boolean empty;
                volatile int step;
                Script(boolean empty){this.empty=empty;}
                public boolean browserOnly(){return true;}
                public boolean simulateDeepSeek(){return true;}
                public String respond(org.json.JSONObject result,android.graphics.Bitmap img){
                    if(step++==0)return empty?obj("action","browser_open").toString():
                        obj("action","browser_open","url","https://www.bilibili.com/").toString();
                    check(empty&&result.optBoolean("opened")&&!result.optBoolean("imageAttached")&&img==null,"blank receipt");
                    return obj("action","done","message","Opened.").toString();
                }
            }
            // Keep an unclaimed synthetic ADB connection idle. It cannot control anything.
            class Idle implements DeviceControlBackend {
                boolean live=true;
                public boolean alive(){return live;}
                public void close(){live=false;}
                public android.graphics.Bitmap view(){throw new AssertionError("unexpected ADB view");}
                public void send(Input input,android.graphics.Bitmap frame){throw new AssertionError("unexpected ADB input");}
            }
            var idle=new Idle();
            ui(test,()->{
                access.begin(idle,"primary");access.ready(idle);
                access.authorize("打开内置浏览器","fixture",device->{if(device==null)calls.incrementAndGet();});
                check(calls.get()==5&&access.owns(idle)&&access.valid(),"explicit built-in routing");
                access.stop();
                return null;
            });
            check(!idle.live,"idle disconnect");
            out.putString("routing","PASS explicit built-in request leaves unclaimed synthetic ADB idle");
            var empty=new Script(true);
            ui(test,()->{ProviderChecks.begin(a,"打开浏览器",new StudioOperator.Grant(false,true),empty,null);return null;});
            for(int i=0;i<300&&ui(test,a.operator::active);i++)Thread.sleep(100);
            ui(test,()->{
                var dialog=(Dialog)field(access.pages,"shell");
                check(empty.step==2&&!a.operator.active()&&dialog!=null&&dialog.isShowing()&&
                    ((List<?>)field(access.pages,"tabs")).size()==1&&!access.open(),"real visible window");
                access.pages.beforeTask();
                return null;
            });
            out.putString("blank","PASS simulated deepseek-flash -> Koog -> browser_open, actual visible window, no image");
            var mixed=new Script(true){
                @Override public boolean browserOnly(){return false;}
                @Override public String respond(org.json.JSONObject result,android.graphics.Bitmap image){
                    if(step==0){step++;return obj("action","browser","op","browser_open").toString();}
                    return super.respond(result,image);
                }
            };
            ui(test,()->{ProviderChecks.begin(a,"检查工程状态",new StudioOperator.Grant(false,true),mixed,null);return null;});
            for(int i=0;i<300&&ui(test,a.operator::active);i++)Thread.sleep(100);
            ui(test,()->{
                var dialog=(Dialog)field(access.pages,"shell");
                check(mixed.step==2&&!a.operator.active()&&dialog!=null&&dialog.isShowing()&&!access.open(),"grouped browser");
                access.pages.beforeTask();
                return null;
            });
            out.putString("mixed","PASS general Koog task -> browser(op=browser_open) -> visible window");
            var video=new Script(false);
            ui(test,()->{ProviderChecks.begin(a,"打开随便一个视频网站",new StudioOperator.Grant(false,true),video,null);return null;});
            AlertDialog question=null;
            for(int i=0;i<180&&question==null;i++){
                question=ui(test,()->{
                    var session=field(a.operator,"current");
                    return session==null?null:(AlertDialog)field(session,"confirmation");
                });
                if(question==null)Thread.sleep(100);
            }
            final AlertDialog confirm=question;
            ui(test,()->{
                check(confirm!=null&&confirm.isShowing()&&video.step==1&&!access.open(),"proposal before access");
                check((confirm.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)!=0,"review protected");
                TextView view=confirm.findViewById(android.R.id.message);
                String msg=view.getText().toString();
                check(msg.contains("www.bilibili.com")&&msg.contains("deepseek-flash")&&msg.contains("i0.hdslb.com"),"target and recipient");
                confirm.cancel();return null;
            });
            test.waitForIdleSync();
            check(!access.open()&&!a.operator.active()&&video.step==1,"cancelled before page");
            out.putString("choice","PASS model-proposed Bilibili, verified receipt, cancel, no granted access");
            var next=new Script(false);
            ui(test,()->{ProviderChecks.begin(a,"打开 B 站",new StudioOperator.Grant(false,true),next,null);return null;});
            for(int i=0;i<180&&!ui(test,()->{
                var session=field(a.operator,"current");
                return session!=null&&field(session,"confirmation")!=null;
            });i++)Thread.sleep(100);
            ui(test,()->{
                check(next.step==1&&a.operator.active()&&field(field(a.operator,"current"),"confirmation")!=null,"review");
                a.operator.leaveForeground();
                check(!access.open()&&!a.operator.active(),"stale review");
                return null;
            });
            out.putString("stale","PASS leave foreground while awaiting initial review");
        }finally{test.runOnMainSync(()->{a.operator.interrupt("test");access.stop();a.finish();});}
    }
}
