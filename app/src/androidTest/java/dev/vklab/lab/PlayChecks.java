package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import static dev.vklab.lab.StudioAiChecks.*;

/** Disposable phone AVD only. No account, user approvals, external requests or report submissions. */
final class PlayChecks {
    private static View find(View root,String label){
        if(root instanceof TextView t && label.contentEquals(t.getText()))return t;
        if(root instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++){
            View match=find(group.getChildAt(i),label);
            if(match!=null)return match;
        }
        return null;
    }

    static void run(StudioAiChecks test,Context ctx)throws Exception{
        check(BuildConfig.PLAY && BuildConfig.DEBUG && BuildConfig.PLAY_ORIGIN.isEmpty(),"use -PplayPreview");
        check(android.os.Build.MODEL.contains("sdk_gphone")&&android.os.Build.SUPPORTED_ABIS[0].equals("x86_64"),"use disposable phone AVD");
        check(new AiHistory(ctx).list().isEmpty()&&!new ChatGptAuth(ctx).signedIn(),"use a fresh AVD");
        for(String lang:new String[]{"en","zh"})
            check(Project.asset(ctx,"play/privacy-"+lang+".txt").contains("{{CONTACT}}"),"policy "+lang);
        var a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        var ui=(StudioUi)field(a,"ui");
        var runner=(DeviceRunner)field(a,"deviceRunner");
        test.awaitUi(()->a.foreground()&&a.hasWindowFocus(),"editor");
        String lang=a.getResources().getBoolean(R.bool.english_ui)?"en":"zh";
        try{
            test.runOnMainSync(a::about);
            test.awaitUi(()->a.controls.focusedWindow()!=null&&find(a.controls.focusedWindow(),a.getString(R.string.play_privacy))!=null,"privacy in About");
            test.runOnMainSync(()->find(a.controls.focusedWindow(),a.getString(R.string.play_privacy)).performClick());
            test.awaitUi(()->a.controls.focusedWindow()!=null&&find(a.controls.focusedWindow(),a.getString(R.string.play_privacy))!=null,"policy dialog");
            test.uiScreen("privacy-"+lang);
            for(int i=0;i<2;i++){
                test.awaitUi(()->a.controls.focusedWindow()!=null&&find(a.controls.focusedWindow(),a.getString(R.string.ui_close))!=null,"close dialog");
                test.runOnMainSync(()->find(a.controls.focusedWindow(),a.getString(R.string.ui_close)).performClick());
                test.waitForIdleSync();
            }
            test.awaitUi(a::hasWindowFocus,"close About");
            var dialog=new AlertDialog[1];
            test.runOnMainSync(()->{
                var thread=new ChatFeed(a,ui,new android.widget.ScrollView(a),null,new ReplySpeech(a,ui));
                thread.user("user input");
                check(find(thread.view,a.getString(R.string.play_report))==null,"no report on user message");
                thread.reply("sample response");
                check(find(thread.view,a.getString(R.string.play_report))!=null,"report on reply");
                dialog[0]=PlayPrivacy.report(a,"sample response");
            });
            test.awaitUi(()->dialog[0]!=null&&dialog[0].getWindow().getDecorView().hasWindowFocus(),"report form");
            test.runOnMainSync(()->{
                var root=dialog[0].getWindow().getDecorView();
                check(a.controls.focusedWindow()==null,"private report form");
                check(find(root,"sample response")==null,"no implicit excerpt");
                check(!dialog[0].getButton(AlertDialog.BUTTON_POSITIVE).isEnabled(),"no preview upload");
                find(root,a.getString(R.string.play_report_copy)).performClick();
                check(find(root,"sample response") instanceof EditText,"reviewable excerpt");
                dialog[0].dismiss();
            });
            Bitmap icon=Bitmap.createBitmap(512,512,Bitmap.Config.ARGB_8888);
            var logo=a.getDrawable(R.drawable.ic_studio);
            logo.setBounds(0,0,512,512);
            logo.draw(new Canvas(icon));
            try(var out=new FileOutputStream(new File(ctx.getCacheDir(),"store-icon.png"))){
                check(icon.compress(Bitmap.CompressFormat.PNG,100,out),"icon");
            }
            icon.recycle();
            test.runOnMainSync(a::samples);
            test.uiScreen("samples-"+lang);
            Project console=Project.sample(ctx,"ondevice/hello","Hello World").check();
            check(Project.read(console.archive()).id().equals(console.id()),"ZIP round trip");
            var results=new ArrayBlockingQueue<JSONObject>(1);
            test.runOnMainSync(()->{a.loadDraft(console);a.codePage();runner.start(console,"",results::offer);});
            var result=results.poll(120,TimeUnit.SECONDS);
            check(result!=null&&result.optInt("exitCode",-1)==0,"console "+result);
            test.waitLog(ui,"Hello World");
            test.uiScreen("console-"+lang);
            for(String stem:new String[]{"glb","gltf"}){
                Project sample=Project.sample(ctx,"ondevice/"+stem,stem.equals("glb")?"Dawn":"Balloon").check();
                check(Project.read(sample.archive()).id().equals(sample.id()),"ZIP "+stem);
                test.runOnMainSync(()->{a.loadDraft(sample);a.codePage();runner.start(sample,"",r->{});});
                test.awaitUi(()->runner.running()||!runner.active(),"launch "+stem);
                check(runner.running(),ui.console.getText().toString());
                test.runOnMainSync(()->ui.setConsolePage(false));
                Thread.sleep(1500);
                check(runner.running(),"early exit "+stem);
                var frames=new ArrayBlockingQueue<Bitmap>(1);
                test.runOnMainSync(()->runner.snapshot(240,frames::offer));
                var first=frames.poll(5,TimeUnit.SECONDS);
                check(first!=null,"Vulkan frame "+stem);
                test.uiScreen(stem+"-"+lang);
                if(stem.equals("glb")){
                    test.runOnMainSync(()->runner.snapshot(240,frames::offer));
                    var next=frames.poll(5,TimeUnit.SECONDS);
                    check(next!=null&&!first.sameAs(next),"animated GLB viewport");
                    next.recycle();
                }
                first.recycle();
                test.runOnMainSync(runner::stop);
                test.awaitUi(()->!runner.active(),"stop "+stem);
            }
        }finally{test.runOnMainSync(()->{runner.stop();a.finish();});}
    }
}
