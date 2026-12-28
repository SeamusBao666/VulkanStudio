package dev.vklab.lab;

import android.app.ActivityManager;
import android.app.AlertDialog;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.content.*;
import android.os.*;
import java.nio.charset.StandardCharsets;
import static dev.vklab.lab.DeviceControlBackend.*;
import static dev.vklab.lab.StudioAiChecks.*;

/** Neither test pairs, sends input, or captures the system display. */
final class DirectDeviceChecks {
    // Trial package only. Exercise the display backend with a window owned entirely by this app.
    static String display(StudioAiChecks test)throws Exception{
        var ctx=test.getTargetContext();
        check(ctx.getPackageName().equals("dev.vklab.lab.device.trial"),"standalone trial required");
        var a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        var window=new android.app.Presentation[1];
        try(var screen=new PrivateScreen()){
            test.awaitUi(()->a.foreground()&&a.hasWindowFocus(),"editor");
            check(!a.operator.devices.open()&&!a.operator.active()&&a.approvalMode()==Approval.MANUAL,"unexpected session");
            screen.open(a,()->{});
            int id=screen.id();
            check(id>0,"private display");
            var owned=a.getSystemService(android.hardware.display.DisplayManager.class).getDisplay(id);
            test.runOnMainSync(()->{
                var w=new android.app.Presentation(a,owned);
                window[0]=w;
                w.setContentView(new android.view.View(w.getContext()){
                    @Override protected void onDraw(android.graphics.Canvas canvas){
                        canvas.drawColor(android.graphics.Color.BLUE);
                        if(w.isShowing())postInvalidateOnAnimation();
                    }
                });
                w.show();
            });
            try{
                test.awaitUi(()->window[0].isShowing()&&window[0].getDisplay().getDisplayId()==id,"private window");
                var frame=screen.stable();
                check(frame.getWidth()==WIDTH&&frame.getHeight()==HEIGHT&&
                    frame.getPixel(WIDTH/2,HEIGHT/2)==android.graphics.Color.BLUE,"test pattern");
                return "PASS · trial, private display "+id+", "+WIDTH+"x"+HEIGHT+", blue center, no pairing or input";
            }finally{test.runOnMainSync(window[0]::dismiss);}
        }finally{test.runOnMainSync(a::finish);}
    }
    private static void rejects(Runnable test){
        try{test.run();throw new AssertionError("accepted unsafe input");}
        catch(IllegalArgumentException expected){}
    }
    static void run(StudioAiChecks test)throws Exception{
        check("x86_64".equals(Build.SUPPORTED_ABIS[0]),"dedicated AVD required");
        var ctx=test.getTargetContext();
        String name="dev.vklab.counter.touch14";
        var target=DeviceTarget.select(ctx,name);
        check(target.signer().equals("8b38305b025088795f25e96e782734ae2f8a965ae3a46ce4bb982671b55dc9fc")
            &&target.version()==2&&target.current(ctx),"unexpected fixture");
        var policy=new AdbPolicy(name,target.uid());
        rejects(()->new AdbPolicy("a.b;id",target.uid()));
        rejects(()->AdbPolicy.command(0,new Tap(1,1)));
        rejects(()->AdbPolicy.command(1,new Tap(WIDTH,1)));
        rejects(()->AdbPolicy.command(1,new Swipe(0,1,2,3,1001)));
        rejects(()->AdbPolicy.command(1,new Text("a;id")));
        check(AdbPolicy.command(4,new Text("Hi42")).endsWith("-d 4 text Hi42"),"text destination");
        check(AdbPolicy.command(3,new Swipe(1,2,3,4,200)).endsWith("-d 3 swipe 1 2 3 4 200"),"swipe");
        String receipt="TASK "+target.uid()+":"+name+" id=12 userId=0 displayId=3(type=VIRTUAL)\n"+
            "  ACTIVITY "+name+"/"+AdbPolicy.ACTIVITY+" 3fd pid=900 userId=0 uid="+target.uid()+
            " displayId=3(type=VIRTUAL)\n    mResumed=true mStopped=false mFinished=false\n    mHasWindowFocus=true";
        byte[] valid=receipt.getBytes(StandardCharsets.US_ASCII);
        check(AdbPolicy.Window.parse(valid,3,policy).focused&&AdbPolicy.Window.parse(valid,2,policy)==null&&
            AdbPolicy.Window.parse(valid,3,new AdbPolicy(name,10000+(target.uid()+1)%10000))==null&&
            AdbPolicy.Window.parse((receipt+"\nextra").getBytes(StandardCharsets.US_ASCII),3,policy)==null,"window scope");
        var a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        test.awaitUi(()->a.foreground()&&a.hasWindowFocus(),"editor");
        try(var screen=new PrivateScreen()){
            screen.open(a,()->{});
            check(screen.id()>0,"private display");
            var intent=new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setClassName(name,AdbPolicy.ACTIVITY).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            check(!a.getSystemService(ActivityManager.class).isActivityStartAllowedOnDisplay(a,screen.id(),intent),
                "unexpected permission to launch an unrelated UID on a private display");
        }
        try{
            var panel=field(field(a,"assistant"),"codex");
            test.runOnMainSync(a::ai);
            var tabs=(LinearLayout)field(panel,"routes");
            test.runOnMainSync(()->tabs.getChildAt(3).performClick());
            test.press("Computer Use");
            var dialog=(AlertDialog)field(a.operator.devices,"dialog");
            check(dialog!=null&&dialog.isShowing()&&(dialog.getWindow().getAttributes().flags&
                WindowManager.LayoutParams.FLAG_SECURE)==0,"blanket screen restriction");
            test.runOnMainSync(()->{
                var root=dialog.getWindow().getDecorView();
                var edits=new java.util.ArrayList<android.view.View>();
                root.addFocusables(edits,android.view.View.FOCUS_FORWARD,android.view.View.FOCUSABLES_ALL);
                for(var v:edits)if(v instanceof android.widget.EditText input&&
                        a.getString(R.string.device_pair_package).contentEquals(input.getHint()))input.setText(name);
            });
            test.press(a.getString(R.string.device_pair_check));
            test.awaitUi(()->(dialog.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)!=0,
                "waiting for secure form");
            check(dialog.isShowing()&&(dialog.getWindow().getAttributes().flags&
                WindowManager.LayoutParams.FLAG_SECURE)!=0,"unprotected pairing form");
            test.runOnMainSync(()->{
                try{
                    check(a.controls.perform(Protocol.obj("action","ui_list"),new Object(),true)
                        .optBoolean("userRequired"),"pairing exposed to UI tools");
                }catch(Exception failed){throw new AssertionError(failed);}
                dialog.cancel();
            });
            check(!a.operator.devices.open()&&a.approvalMode()==Approval.MANUAL,"unexpected pairing");
        }finally{test.runOnMainSync(a::finish);}
    }
}
