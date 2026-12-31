package dev.vklab.lab;

import android.content.Intent;
import android.os.Build;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Map;
import java.util.UUID;
import static java.nio.charset.StandardCharsets.UTF_8;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioAiChecks.*;

/** Physical Run path on the isolated phone build. No picker, network or runtime permission request. */
final class ManualRunChecks {
    private final StudioAiChecks test;
    private final StudioActivity a;
    private final StudioUi ui;
    private ManualRunChecks(StudioAiChecks test,StudioActivity a){
        this.test=test;this.a=a;ui=a.deviceUi();
    }
    static void run(StudioAiChecks test)throws Exception{
        var ctx=test.getTargetContext();
        var auth=new ChatGptAuth(ctx);
        check(ctx.getPackageName().equals("dev.vklab.lab.drivers.lab30")&&BuildConfig.CHATGPT_PLAN
            &&"x86_64".equals(Build.SUPPORTED_ABIS[0])&&Build.MODEL.contains("sdk_gphone")
            &&!auth.signedIn()&&!ChatGptAuth.authorizing(),"signed-out isolated phone build required");
        for(var v:ApiVendor.values())check(!ApiKeyStorage.saved(ctx,v)&&!v.ready(),"empty API slots required");
        var a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        test.awaitUi(a::foreground,"foreground");
        var old=a.current().copy();
        check(!a.operator.active()&&!a.deviceActive()&&!((Assistant)field(a,"assistant")).connected()
            &&((Examples)field(a,"examples")).originalCopy(old),"unmodified example required");
        var fixture=new Project("RunReview-"+UUID.randomUUID().toString().substring(0,8),"cpp",Map.of("main.cpp","""
            #include <stdio.h>
            #include <studio_files.hpp>
            int main(){
                namespace f=studio::files;
                auto file=f::input("review.txt");
                int fd=f::open_fd(file);
                if(fd<0){ puts("LOCAL-RUN"); return 0; }
                close(fd);
                printf("INPUT-%s\\n",f::read_text(file).c_str());
                return 0;
            }
            """)).check();
        var base=RunFiles.base(a,fixture);
        check(!Files.exists(base)&&!a.getFileStreamPath(fixture.key()).exists()
            &&!GitActions.incoming(a,fixture),"test project collision");
        try{
            new ManualRunChecks(test,a).exercise(fixture,auth);
        }finally{
            test.runOnMainSync(()->{a.stop();a.loadDraft(old);a.persist();a.finish();});
            if(auth.signedIn())auth.deleteAccount();
            a.getSharedPreferences("external-source",0).edit().remove(fixture.key()).apply();
            if(Files.exists(base))RunFiles.erase(base);
            a.deleteFile(fixture.key());
        }
    }
    private void clickRun()throws Exception{
        test.awaitUi(()->a.foreground()&&a.hasWindowFocus()&&!a.deviceActive()&&ui.run.isShown()&&ui.run.isEnabled(),
            "editor Run button");
        test.runOnMainSync(()->{
            a.clearLog();
            check(ui.run.performClick(),"editor Run rejected");
        });
    }
    private void completed(String marker)throws Exception{
        test.awaitUi(()->!a.deviceActive()&&a.report().has("exitCode"),"terminal result "+marker);
        check(a.report().optInt("exitCode",-1)==0&&ui.console.getText().toString().contains(marker),
            "unexpected console output for "+marker);
    }
    private android.view.accessibility.AccessibilityNodeInfo dialog(int message)throws Exception{
        String expected=a.getString(message);
        for(int i=0;i<60;i++){
            var root=test.getUiAutomation().getRootInActiveWindow();
            if(root!=null&&a.getPackageName().contentEquals(root.getPackageName())
                    &&!root.findAccessibilityNodeInfosByText(expected).isEmpty())return root;
            Thread.sleep(50);
        }
        throw new AssertionError("Missing app review dialog "+message);
    }
    private void review(boolean input,boolean allow)throws Exception{
        clickRun();
        test.awaitUi(()->!a.hasWindowFocus()&&!a.deviceActive(),"trust dialog before launch");
        test.waitForIdleSync();
        var root=dialog(R.string.ui_manual_source_review);
        if(input)check(!root.findAccessibilityNodeInfosByText(a.getString(R.string.ui_run_with_access_to_input_copies)).isEmpty(),
            "input review not combined");
        test.runOnMainSync(()->{
            var owner=new Object();
            try{
                var choices=a.controls.perform(obj("action","ui_list"),owner,true);
                check(choices.optBoolean("userRequired")&&choices.getJSONArray("controls").length()==0,"trust exposed");
                try{
                    a.controls.perform(obj("action","ui_click","target","button1"),owner,true);
                    throw new AssertionError("tool could approve Run");
                }catch(IOException denied){ /* protected target */ }
            }catch(Exception failure){throw new AssertionError(failure);}
        });
        test.press(a.getString(allow?(input?R.string.ui_trust_and_read:R.string.ui_trust_and_run):R.string.ui_cancel));
        if(!allow){
            test.awaitUi(a::hasWindowFocus,"denial dismissed dialog");
            check(!a.deviceActive()&&!a.report().has("exitCode"),"ran after refusal");
        }
    }
    private void discoveredGraphics()throws Exception{
        // Link a valid window entry through a macro so the initial layout is console-only.
        var source="""
            #include <android/native_window.h>
            #define WINDOW_ENTRY studio_main
            extern "C" int WINDOW_ENTRY(ANativeWindow*){return 0;}
            int main(){return 0;}
            """;
        var next=new Project("EntryReview-"+UUID.randomUUID().toString().substring(0,8),"cpp",
            Map.of("main.cpp",source)).check();
        var base=RunFiles.base(a,next);
        check(!next.graphics()&&!Files.exists(base)&&!a.getFileStreamPath(next.key()).exists(),"entry fixture");
        try{
            test.runOnMainSync(()->{a.loadDraft(next);a.codePage();});
            clickRun();
            test.awaitUi(()->!a.hasWindowFocus()&&a.deviceActive(),"compiled entry isolation review");
            test.waitForIdleSync();
            dialog(R.string.ui_graphics_spatial_or_vr_entry_point);
            test.press(a.getString(R.string.ui_cancel));
            test.awaitUi(()->!a.deviceActive()&&a.hasWindowFocus(),"entry denied");
            var report=a.report();
            check("stopped".equals(report.optString("status"))&&!report.optBoolean("executed",true)
                &&report.isNull("exitCode"),"new entry started without permission");
            var permissions=new RunPermissions(a,false,()->true);
            for(int id:new int[]{1,2,4,8})
                check(permissions.query(id,true)==android.system.OsConstants.EPERM&&!permissions.pending(),
                    "non-manual run requested a system grant");
            test.checkpoint("Actual ELF window discovery required approval, denial stopped before execution, no automatic media or hand grants");
        }finally{
            test.runOnMainSync(a::stop);
            if(Files.exists(base))RunFiles.erase(base);
            a.deleteFile(next.key());
        }
    }
    private void exercise(Project p,ChatGptAuth auth)throws Exception{
        test.runOnMainSync(()->{a.loadDraft(p);a.codePage();});
        clickRun();completed("LOCAL-RUN");
        test.fixtureLogin(a,false);
        check(!auth.temporary(),"fixture already temporary");
        clickRun();completed("LOCAL-RUN");
        check(auth.signedIn()&&auth.temporary()&&!new java.io.File(a.getNoBackupFilesDir(),"chatgpt.session").exists(),
            "temporary login not protected before Run");
        test.checkpoint("Run button, local and signed-in, two zero exits, temporary login off disk");
        check(auth.deleteAccount(),"clear synthetic session");
        test.runOnMainSync(()->GitActions.imported(a,p));
        review(false,false);
        var file=Files.createDirectories(RunFiles.base(a,p).resolve("input")).resolve("review.txt");
        Files.write(file,"one".getBytes(UTF_8));
        review(true,false);
        review(true,true);completed("INPUT-one");
        clickRun();completed("INPUT-one");
        test.checkpoint("Git source and input reviewed together, refusal blocked, repeat reused same scope");
        Files.write(file,"two".getBytes(UTF_8));
        review(true,true);completed("INPUT-two");
        PlanBackgroundChecks.shell(test,"input keyevent KEYCODE_HOME");
        test.awaitUi(()->!a.foreground(),"Home");
        PlanBackgroundChecks.shell(test,"am start -W -n "+a.getPackageName()+"/"+StudioActivity.class.getName());
        test.awaitUi(a::foreground,"back to editor");
        review(true,false);
        review(true,true);completed("INPUT-two");
        test.runOnMainSync(()->ui.editor.getText().append("\n// changed after review"));
        review(true,false);
        test.checkpoint("Equal-length input replacement, Home, denial and source edit required fresh review, tools denied");
        discoveredGraphics();
    }
}
