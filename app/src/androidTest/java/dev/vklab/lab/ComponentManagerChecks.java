package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.inspector.WindowInspector;
import java.util.ArrayList;
import java.util.concurrent.FutureTask;
import static dev.vklab.lab.StudioAiChecks.check;

/** Real menu and detail cards only. Do not open Android Settings or modify a package. */
final class ComponentManagerChecks {
    private static AlertDialog current(StudioActivity a)throws Exception{
        var f=ComponentManager.class.getDeclaredField("dialog");
        f.setAccessible(true);
        var d=(AlertDialog)f.get(a.components);
        check(d!=null&&d.isShowing()&&d.getWindow().getDecorView().getFilterTouchesWhenObscured(),"protected components");
        return d;
    }
    static void run(StudioAiChecks test,Bundle status)throws Exception{
        var ctx=test.getTargetContext();
        check(ComponentManager.enabled()&&!new ChatGptAuth(ctx).signedIn()&&ApiVendor.selected==null&&
            java.util.Arrays.stream(ApiVendor.values()).noneMatch(v->v.ready()||ApiKeyStorage.saved(ctx,v)),"signed out QA only");
        var a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            test.awaitUi(()->a.updateIdle()&&a.hasWindowFocus()&&(!BuildConfig.CHECK_UPDATES||"idle".equals(a.updates.stage())),"idle");
            test.runOnMainSync(a::options);
            test.waitForIdleSync();
            var verify=new FutureTask<Void>(()->{
                var hits=new ArrayList<View>();
                String label=a.getString(R.string.manage_components);
                for(var root:WindowInspector.getGlobalWindowViews())
                    root.findViewsWithText(hits,label,View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
                var entry=hits.stream().filter(v->v.isShown()&&label.contentEquals(v.getContentDescription())).findFirst().orElseThrow();
                check(entry.getFilterTouchesWhenObscured()&&entry.performClick(),"components menu");
                int count=BuildConfig.LOCAL_4B?6:5;
                for(int i=0;i<count;i++){
                    var list=current(a).getListView();
                    check(list.getCount()==count&&list.getFilterTouchesWhenObscured(),"component rows");
                    check(list.performItemClick(list.getChildAt(i-list.getFirstVisiblePosition()),i,list.getItemIdAtPosition(i)),"detail");
                    var detail=current(a);
                    var positive=detail.getButton(AlertDialog.BUTTON_POSITIVE);
                    boolean link=positive!=null&&positive.getVisibility()==View.VISIBLE&&positive.isEnabled()
                        &&positive.isClickable()&&positive.hasOnClickListeners();
                    if(i<3)status.putBoolean(switch(i){case 0->"runtimeLink";case 1->"toolsLink";default->"termuxLink";},link);
                    if(i==0&&RuntimePeer.available(a))check(link,"Runtime details disabled");
                    if(i==1&&NativeTools.installed(a,a.getPackageName())!=null)check(link,"Tools details disabled");
                    if(i>=3)check(!link,"instructions must not launch apps");
                    if(i==2){
                        var state=TermuxPackage.inspect(a).state();
                        check(link==(state==TermuxPackage.State.READY||state==TermuxPackage.State.DISABLED),"Termux trust");
                    }
                    check(detail.getButton(AlertDialog.BUTTON_NEGATIVE).performClick(),"back");
                }
                check((!BuildConfig.CHECK_UPDATES||"idle".equals(a.updates.stage()))&&current(a).getListView().getCount()==count,"offline list");
                current(a).dismiss();
                status.putInt("componentRows",count);
                status.putBoolean("componentsOffline",true);
                return null;
            });
            test.runOnMainSync(verify);
            verify.get();
        }finally{test.runOnMainSync(a::finish);}
    }
}
