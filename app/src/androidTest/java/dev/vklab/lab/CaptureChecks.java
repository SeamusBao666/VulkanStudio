package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.view.Window;
import android.view.WindowManager;
import java.util.*;
import static dev.vklab.lab.StudioAiChecks.*;

/** Disposable AVD only. Exercise the real feed callbacks without a provider, pairing or execution grant. */
final class CaptureChecks {
    static boolean protectedWindow(Window window){
        return (window.getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)!=0;
    }
    // Test-only colours make a one-frame leak detectable in a recording without
    // trying to OCR credentials. No real account or submission is involved.
    static final int SAFE=0xff00f733,PRIVATE=0xfff100af;
    static void pixels(StudioAiChecks test,String stage,boolean visible)throws Exception{
        test.waitForUiFrame();
        Thread.sleep(370);
        var shot=test.getUiAutomation().takeScreenshot();
        check(shot!=null,"missing AVD screenshot");
        int green=0,pink=0;
        try{
            for(int y=0;y<shot.getHeight();y+=4)for(int x=0;x<shot.getWidth();x+=4){
                int c=shot.getPixel(x,y),r=c>>16&255,g=c>>8&255,b=c&255;
                if(r<35&&g>205&&b<90)green++;
                if(r>200&&g<35&&b>135&&b<210)pink++;
            }
        }finally{shot.recycle();}
        test.checkpoint(stage+" visible="+green+" sensitive="+pink);
        check(pink<10&&(!visible||green>30),"unexpected capture "+stage);
    }
    private static void feedback(StudioAiChecks test,StudioActivity a)throws Exception{
        FeedbackChecks.openMenu(test,a);
        var panel=field(a,"feedback");
        var dialog=(AlertDialog)field(panel,"dialog");
        var input=(android.widget.EditText)field(panel,"description");
        test.awaitUi(()->input.isShown()&&input.hasWindowFocus(),"empty feedback");
        test.runOnMainSync(()->input.setBackgroundColor(SAFE));
        check(!protectedWindow(dialog.getWindow()),"empty form locked");
        pixels(test,"empty",true);
        test.runOnMainSync(()->{
            input.setText("Synthetic draft");
            check(protectedWindow(dialog.getWindow()),"unprotected first edit");
            input.setBackgroundColor(PRIVATE);
        });
        pixels(test,"typed",false);
        test.runOnMainSync(()->{
            input.setText("");
            input.setText("Synthetic replacement");
        });
        pixels(test,"re-entered",false);
        check(protectedWindow(dialog.getWindow()),"late clear unlocked new draft");
        test.runOnMainSync(()->{
            input.setText("");
            input.setBackgroundColor(SAFE);
        });
        test.awaitUi(()->!protectedWindow(dialog.getWindow()),"cleared form release");
        pixels(test,"cleared",true);
        test.runOnMainSync(dialog::cancel);
        test.awaitUi(a::hasWindowFocus,"feedback closed");
    }
    static void run(StudioAiChecks test,Context ctx)throws Exception{
        boolean xr="Android XR SDK built for x86_64".equals(Build.MODEL)
            &&"gms_sdk_xr64_x86_64".equals(Build.PRODUCT)&&"ranchu".equals(Build.HARDWARE);
        check(ctx.getPackageName().equals("dev.vklab.lab.drivers.lab30")&&"x86_64".equals(Build.SUPPORTED_ABIS[0])
            &&(Build.MODEL.contains("sdk_gphone")||xr)&&!new ChatGptAuth(ctx).signedIn(),"isolated AVD only");
        for(var v:ApiVendor.values())check(!ApiKeyStorage.saved(ctx,v)&&!v.ready(),"empty AVD accounts required");
        var a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        var assistant=(Assistant)field(a,"assistant");
        var panel=(OperatorPanel)field(a.operator,"panel");
        var feed=assistant.codex;
        var old=new Project[1];
        var demo=new Project("Capture "+UUID.randomUUID().toString().substring(0,8),"cpp",
            Map.of("main.cpp","int main(){return 0;}\n")).check();
        try{
            test.awaitUi(a::hasWindowFocus,"activity");
            check(!assistant.connected()&&!a.operator.active()&&!assistant.busy(),"idle fixture");
            test.runOnMainSync(()->{
                old[0]=a.current().copy();
                a.loadDraft(demo);
            });
            test.uiScreen("capture-code");
            feedback(test,a);
            WebCaptureChecks.run(test,a);
            test.awaitUi(a::hasWindowFocus,"browser closed");
            check(!protectedWindow(a.getWindow()),"editor locked");
            test.runOnMainSync(()->{
                a.ai();
                feed.started("Summarize this C++ project.",List.of());
                feed.tool("demo","read_file",AgentDriver.Phase.STARTED);
                feed.running("Agent · reading main.cpp");
            });
            test.uiScreen("capture-agent");
            check(!protectedWindow(a.getWindow()),"Agent locked");
            test.runOnMainSync(()->{
                feed.tool("demo","read_file",AgentDriver.Phase.COMPLETED);
                feed.partial("This project has a single entry point.");
            });
            test.uiScreen("capture-reply");
            test.runOnMainSync(()->panel.authorize(Approval.MANUAL,
                ignored->{throw new AssertionError("unexpected authorization");}));
            var dialog=(AlertDialog)field(panel,"dialog");
            test.awaitUi(()->dialog.isShowing()&&dialog.getWindow().getDecorView().hasWindowFocus(),"grant");
            check(!protectedWindow(dialog.getWindow())&&!protectedWindow(a.getWindow())&&
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).getFilterTouchesWhenObscured(),"ordinary grant scope");
            test.uiScreen("capture-explanation");
            test.runOnMainSync(dialog::cancel);
            test.awaitUi(a::hasWindowFocus,"dismiss");
            check(!protectedWindow(a.getWindow())&&!a.operator.active(),"editor remains unlocked");
            test.runOnMainSync(()->feed.reply("main.cpp returns 0."));
            test.uiScreen("capture-resumed");
        }finally{
            test.runOnMainSync(()->{
                if(old[0]!=null){a.loadDraft(old[0]);a.persist();}
                a.finish();
            });
        }
    }
}
