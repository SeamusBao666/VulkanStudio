package dev.vklab.lab;

import android.app.Dialog;
import android.content.Intent;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.widget.RadioButton;
import android.widget.TextView;
import java.io.IOException;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioAiChecks.*;

/** Three independent instrumentation processes, only on the signed-out disposable phone build. */
final class ApprovalChecks {
    private static View option(View root,Object tag,String label){
        if(tag!=null&&root.getTag()==tag&&root instanceof RadioButton)return root;
        if(label!=null&&root instanceof TextView text&&label.contentEquals(text.getText()))return root;
        if(root instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++){
            View item=option(group.getChildAt(i),tag,label);
            if(item!=null)return item;
        }
        return null;
    }

    static void run(StudioAiChecks test,String step)throws Exception{
        var ctx=test.getTargetContext();
        boolean xr="Android XR SDK built for x86_64".equals(Build.MODEL)
            &&"gms_sdk_xr64_x86_64".equals(Build.PRODUCT)&&"ranchu".equals(Build.HARDWARE);
        check(ctx.getPackageName().equals("dev.vklab.lab.drivers.lab30")&&"x86_64".equals(Build.SUPPORTED_ABIS[0])
            &&(Build.MODEL.contains("sdk_gphone")||xr)&&!new ChatGptAuth(ctx).signedIn(),"isolated phone or XR emulator only");
        for(var v:ApiVendor.values())check(!ApiKeyStorage.saved(ctx,v)&&!v.ready(),"requires empty test account");
        var before=switch(step){
            case "approval-default","approval-auto" -> Approval.AUTO;
            case "approval-manual" -> Approval.MANUAL;
            default -> throw new AssertionError("unknown approval step");
        };
        var after=before==Approval.AUTO?Approval.MANUAL:Approval.AUTO;
        var prefs=ctx.getSharedPreferences("agent_driver",0);
        check(step.equals("approval-default")?!prefs.contains("approval"):before.name().equals(prefs.getString("approval","")),
            "unexpected stored choice before launch");
        var a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            test.awaitUi(a::foreground,"foreground");
            var assistant=(Assistant)field(a,"assistant");
            check(a.approvalMode()==before&&!assistant.connected()&&!a.operator.active(),"unexpected initial mode or grant");
            test.runOnMainSync(a::ai);
            test.waitForIdleSync();
            var tab=(TextView)field(assistant.codex,"approval");
            test.awaitUi(()->tab.isShown()&&tab.hasWindowFocus(),"visible approval button");
            test.runOnMainSync(()->{
                check(tab.getFilterTouchesWhenObscured()&&a.getString(before==Approval.AUTO?
                    R.string.ai_approval_auto:R.string.ai_approval_manual).contentEquals(tab.getText()),"wrong approval label");
                var owner=new Object();
                try{
                    var list=a.controls.perform(obj("action","ui_list"),owner,true);
                    check(list.getJSONArray("controls").length()>0&&!list.toString().contains(tab.getContentDescription()),
                        "approval exposed to tools");
                    try{
                        a.controls.perform(obj("action","ui_click","target","approval"),owner,true);
                        throw new AssertionError("AI changed approval");
                    }catch(IOException denied){ /* A guessed target must fail. */ }
                }catch(Exception failure){throw new AssertionError(failure);}
                check(a.approvalMode()==before&&tab.performClick(),"approval access");
            });
            test.waitForIdleSync();
            var sheet=(Dialog)field(field(assistant.codex,"menus"),"sheet");
            var root=sheet.getWindow().getDecorView();
            test.awaitUi(root::hasWindowFocus,"approval sheet");
            check((sheet.getWindow().getAttributes().flags&android.view.WindowManager.LayoutParams.FLAG_SECURE)==0&&
                root.getImportantForContentCapture()==View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS,
                "approval sheet capture policy");
            test.runOnMainSync(()->{
                try{
                    var list=a.controls.perform(obj("action","ui_list"),new Object(),true);
                    check(list.optBoolean("userRequired")&&list.getJSONArray("controls").length()==0,"unprotected dialog");
                }catch(Exception failure){throw new AssertionError(failure);}
                var selected=(RadioButton)option(root,before,null);
                var choose=(RadioButton)option(root,after,null);
                var done=option(root,null,a.getString(R.string.ui_done));
                check(selected.isChecked()&&!choose.isChecked()&&choose.getFilterTouchesWhenObscured()
                    &&done.getFilterTouchesWhenObscured(),"radio default or touch protection");
                choose.performClick();
                check(choose.isChecked()&&before==a.approvalMode(),"choice applied before confirmation");
                done.performClick();
            });
            test.waitForIdleSync();
            check(!sheet.isShowing()&&a.approvalMode()==after&&!a.operator.active()&&!assistant.connected(),
                "choice failed or created a grant");
            check(after.name().equals(prefs.getString("approval",""))&&prefs.edit().commit(),"persist approval");
            test.checkpoint(step+" pid="+android.os.Process.myPid()+" "+before+" to "+after+
                ", UI tools denied, no grant, dp="+a.getResources().getConfiguration().screenWidthDp);
        }finally{test.runOnMainSync(a::finish);}
    }
}
