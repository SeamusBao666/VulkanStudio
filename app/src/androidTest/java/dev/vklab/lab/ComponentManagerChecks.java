package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.inspector.WindowInspector;
import android.widget.ListView;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import static dev.vklab.lab.StudioAiChecks.check;

/** Offline inventory and optional signed QA import. Stop before system settings or installation. */
final class ComponentManagerChecks {
    private static final List<String> PACKAGES=List.of("runtime","dsh","tools");
    private static int visiblePackages(StudioActivity a){
        var legacy=RuntimeManager.installed(a,"tools");
        return legacy.trusted()&&legacy.code()==1?3:2;
    }

    private static <T>T main(StudioAiChecks test,Callable<T> task)throws Exception{
        var job=new FutureTask<>(task);
        test.runOnMainSync(job);
        return job.get();
    }
    private static AlertDialog current(StudioActivity a)throws Exception{
        var d=(AlertDialog)StudioAiChecks.field(a.components,"dialog");
        check(d!=null&&d.isShowing()&&d.getWindow().getDecorView().getFilterTouchesWhenObscured(),"protected components");
        return d;
    }
    private static ListView inventory(StudioActivity a)throws Exception{
        var list=current(a).getListView();
        int packages=visiblePackages(a),count=packages+(BuildConfig.LOCAL_4B?2:1);
        check(list!=null&&list.getCount()==count&&list.getOnItemClickListener()!=null,"component inventory");
        check(CodexUiChecks.text(current(a).getWindow().getDecorView()).contains(a.getString(R.string.component_retention)),
              "component retention notice");
        for(int i=0;i<count;i++){
            String title=list.getItemAtPosition(i).toString();
            String expected=i<packages?switch(PACKAGES.get(i)){
                case "runtime" -> a.getString(R.string.runtime_download_title);
                case "dsh" -> AgentDriver.Engine.DSH.title;
                default -> a.getString(R.string.tools_download_title);
            }:a.getString(i==count-1?R.string.component_cache:R.string.local_model_title);
            check(title.contains(expected),"row identity "+i);
            check(!title.isBlank()&&!title.contains("Termux")&&!title.contains("Antigravity")&&
                  !title.contains("OpenCode"),"inactive route");
        }
        return list;
    }
    static void dismissInventory(StudioActivity a)throws Exception{
        inventory(a);
        current(a).dismiss();
    }
    private static void inspectActions(StudioActivity a,AlertDialog dialog,String kind,Bundle status)throws Exception{
        var installed=RuntimeManager.installed(a,kind);
        boolean legacy="tools".equals(kind);
        var expected=legacy?null:RuntimeManager.expected(a,kind);
        if(legacy)check(installed.trusted()&&installed.code()==1&&!RuntimeManager.known(kind),"cleanup-only legacy tool");
        var actions=dialog.getListView();
        String body=CodexUiChecks.text(dialog.getWindow().getDecorView());
        check(body.contains(installed.packageName()),kind+" package identity");
        var required=new ArrayList<String>();
        boolean install=!legacy&&(installed.code()==0||installed.trusted()&&expected!=null&&installed.code()<expected.versionCode());
        if(install){
            check(body.contains(a.getString(R.string.component_source)),kind+" source disclosure");
            if(expected!=null)required.add(a.getString(R.string.component_local,
                android.text.format.Formatter.formatFileSize(a,expected.size())));
            if(BuildConfig.CHECK_UPDATES)required.add(a.getString(R.string.component_download));
        }
        if(installed.trusted()){
            if("dsh".equals(kind)&&installed.enabled()&&
                (a.getPackageManager().getApplicationInfo(installed.packageName(),0).flags&
                 android.content.pm.ApplicationInfo.FLAG_STOPPED)!=0)required.add(a.getString(R.string.component_open));
            required.add(a.getString(R.string.component_details));
            required.add(a.getString(R.string.component_notice_export));
        }else if(installed.code()<0)check(body.contains(a.getString(R.string.component_mismatch)),kind+" untrusted");
        check(actions!=null&&actions.getCount()==required.size()&&actions.getOnItemClickListener()!=null,kind+" actions");
        for(int i=0;i<required.size();i++){
            check(required.get(i).equals(actions.getItemAtPosition(i))&&actions.getAdapter().isEnabled(i),
                  kind+" action "+i);
        }
        status.putLong(kind+"Version",installed.code());
        status.putInt(kind+"Actions",required.size());
        status.putBoolean(kind+"Link",installed.trusted());
    }
    private static void localDsh(StudioAiChecks test,StudioActivity a,Bundle status)throws Exception{
        if(a.getExternalFilesDir(null)==null)return;
        var source=a.getExternalFilesDir(null).toPath().resolve("cli-proof-dsh-v2.apk");
        if(!"dev.vklab.lab.cliproof".equals(a.getPackageName())||
                RuntimeManager.installed(a,"dsh").code()!=0||!Files.isRegularFile(source,java.nio.file.LinkOption.NOFOLLOW_LINKS))return;
        var entry=RuntimeManager.expected(a,"dsh");
        check(entry!=null&&entry.versionCode()==2&&Files.size(source)==entry.size(),"DSH fixture inventory");
        // Same-process content URI only. No file picker, external grant or system confirmation.
        var outbox=Files.createDirectories(a.getCacheDir().toPath().resolve("outbox"));
        var key=java.util.UUID.randomUUID()+"-cli-proof.apk";
        var copy=outbox.resolve(key);
        var uri=new android.net.Uri.Builder().scheme("content").authority(a.getPackageName()+".share").appendPath(key).build();
        try{
            Files.copy(source,copy);
            test.runOnMainSync(()->a.updates.component("dsh",uri));
            test.awaitUi(()->List.of("verified","failed","idle").contains(a.updates.stage()),"local DSH verification");
            test.waitForIdleSync();
            var staged=main(test,()->{
                check("verified".equals(a.updates.stage()),"DSH verify: "+a.updates.result());
                var file=(java.io.File)StudioAiChecks.field(a.updates,"verified");
                var dialog=(AlertDialog)StudioAiChecks.field(a.updates,"dialog");
                check(file!=null&&file.isFile()&&file.length()==entry.size()&&dialog.isShowing(),"verified private copy");
                check(dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick(),"cancel before Android handoff");
                return file;
            });
            test.awaitUi(()->"idle".equals(a.updates.stage())&&"cancelled".equals(a.updates.result()),"cancelled");
            check(!staged.exists()&&Files.size(source)==entry.size()&&Files.size(copy)==entry.size()
                &&RuntimeManager.installed(a,"dsh").code()==0,"clean transient copy only");
            status.putLong("componentVerifiedBytes",entry.size());
            status.putBoolean("componentCancelledClean",true);
        }finally{
            test.runOnMainSync(a.updates::cancelComponent);
            Files.deleteIfExists(copy);
        }
    }
    static void run(StudioAiChecks test,Bundle status)throws Exception{
        var ctx=test.getTargetContext();
        check(ComponentManager.enabled()&&BuildConfig.DSH_STANDALONE&&!new ChatGptAuth(ctx).signedIn()&&
              ApiVendor.selected==null&&Arrays.stream(ApiVendor.values()).noneMatch(v->v.ready()||ApiKeyStorage.saved(ctx,v)),
              "signed out standalone QA only");
        var before=PACKAGES.stream().map(kind->RuntimeManager.installed(ctx,kind)).toList();
        var a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            test.awaitUi(()->a.updateIdle()&&a.hasWindowFocus()&&(!BuildConfig.CHECK_UPDATES||"idle".equals(a.updates.stage())),"idle");
            test.runOnMainSync(a::options);
            test.waitForIdleSync();
            int count=main(test,()->{
                var hits=new ArrayList<View>();
                String label=a.getString(R.string.manage_components);
                for(var root:WindowInspector.getGlobalWindowViews())
                    root.findViewsWithText(hits,label,View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
                var entry=hits.stream().filter(v->v.isShown()&&label.contentEquals(v.getContentDescription())).findFirst().orElseThrow();
                check(entry.getFilterTouchesWhenObscured()&&entry.performClick(),"components menu");
                return inventory(a).getCount();
            });
            for(int index=0;index<count;index++){
                int i=index;
                test.waitForIdleSync();
                var list=main(test,()->{
                    var view=inventory(a);
                    view.setSelection(i);
                    return view;
                });
                test.awaitUi(()->list.isShown()&&list.getChildAt(i-list.getFirstVisiblePosition())!=null,"visible row");
                main(test,()->{
                    var row=list.getChildAt(i-list.getFirstVisiblePosition());
                    check(row!=null&&list.performItemClick(row,i,list.getItemIdAtPosition(i)),"open detail");
                    return null;
                });
                test.waitForIdleSync();
                main(test,()->{
                    var detail=current(a);
                    check(detail.getListView()!=list,"detail must replace list");
                    if(i<visiblePackages(a))inspectActions(a,detail,PACKAGES.get(i),status);
                    else{
                        var body=CodexUiChecks.text(detail.getWindow().getDecorView());
                        check(body.contains(a.getString(i==count-1?R.string.component_cache_confirm:R.string.manage_model)),
                              "confirmation or model guidance");
                    }
                    var back=detail.getButton(AlertDialog.BUTTON_NEGATIVE);
                    check(back.isShown()&&back.isEnabled()&&back.performClick(),"return without dispatch");
                    return null;
                });
            }
            test.waitForIdleSync();
            main(test,()->{
                check((!BuildConfig.CHECK_UPDATES||"idle".equals(a.updates.stage()))&&!a.operator.active(),"offline list");
                check(!a.components.visible(),"cache cancelled without action");
                return null;
            });
            localDsh(test,a,status);
            check(before.equals(PACKAGES.stream().map(kind->RuntimeManager.installed(ctx,kind)).toList()),"inventory mutated components");
            status.putBoolean("legacyToolsVisible",visiblePackages(a)==3);
            status.putInt("componentRows",count);
            status.putBoolean("componentsOffline",true);
        }finally{test.runOnMainSync(a::finish);}
    }
}
