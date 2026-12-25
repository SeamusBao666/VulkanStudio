package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.*;
import android.provider.MediaStore;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;

import static dev.vklab.lab.StudioAiChecks.check;
import static dev.vklab.lab.StudioAiChecks.field;

/** No permission grant, installer commit or automated system confirmation. */
final class DeliveryChecks {
    static void run(StudioAiChecks test,Context ctx)throws Exception{
        Path cache=ctx.getCacheDir().getCanonicalFile().toPath();
        Path work=Files.createTempDirectory(cache,"delivery-test-");
        String abi=LocalClang.targetAbi();
        Path old=cache.resolve("dev.example.blank-1-"+abi+".apk"),apk=cache.resolve("dev.example.blank-2-"+abi+".apk");
        try{
            projectSave(ctx,work);
            replace(ctx,work,old,apk);
            if(!BuildConfig.PLAY){
                stage(ctx,work,apk);
                choices(test,ctx,apk,abi);
            }
        }finally{RunFiles.erase(work);}
    }

    private static void projectSave(Context ctx,Path work)throws Exception{
        var isolated=new ContextWrapper(ctx){
            @Override public File getFileStreamPath(String name){return work.resolve(name).toFile();}
        };
        var first=new Project("New project","cpp",Map.of(Project.ENTRY,"int main(){}","inc/user.hpp","#pragma once"));
        first.checkSaveTarget(isolated,null);
        first.save(isolated);
        check(Project.load(isolated,first.key()).sameContents(first),"new project was not saved");

        var change=first.copy();
        change.files.put(Project.ENTRY,"#error unfinished");
        change.files.put("inc/user.hpp","constexpr int answer=42;");
        change.folders.add("empty");
        change.window=new WindowSettings(WindowSettings.LANDSCAPE,WindowSettings.IMMERSIVE,true,true);
        change.checkSaveTarget(isolated,first);
        change.save(isolated);
        check(Project.load(isolated,change.key()).sameContents(change),"full project update");
        check(Arrays.equals(Files.readAllBytes(work.resolve("work.json")),Files.readAllBytes(work.resolve(change.key()))),"different revisions");
        try{first.checkSaveTarget(isolated,first);throw new AssertionError("stale save");}
        catch(IOException expected){}
        Files.createDirectory(work.resolve("work.json.tmp"));
        try{first.save(isolated);throw new AssertionError("failed save accepted");}
        catch(IOException expected){}
        check(Project.load(isolated,first.key()).sameContents(change),"failed save overwrote previous revision");
    }

    private static void replace(Context ctx,Path work,Path old,Path apk)throws Exception{
        var resolver=ctx.getContentResolver();
        var values=new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME,"check-"+UUID.randomUUID()+".apk");
        values.put(MediaStore.MediaColumns.MIME_TYPE,ApkExport.MIME);
        values.put(MediaStore.MediaColumns.IS_PENDING,1);
        var target=resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values);
        if(target==null)throw new IOException("test document");
        try{
            Path recovery=work.resolve("recovery.apk");
            new RunDocuments(resolver).save(old,target);
            var stale=ApkReplacement.prepare(resolver,target,work,()->false);
            var current=ApkReplacement.prepare(resolver,target,work,()->false);
            current.replace(resolver,apk,recovery);
            ApkReplacement.verify(resolver,target,apk);
            check(!Files.exists(recovery),"backup not cleaned");
            try{stale.replace(resolver,old,recovery);throw new AssertionError("stale replacement");}
            catch(IOException expected){}
            ApkReplacement.verify(resolver,target,apk);
            var failed=ApkReplacement.prepare(resolver,target,work,()->false);
            try{failed.replace(resolver,work.resolve("missing"),recovery);throw new AssertionError("invalid input");}
            catch(IOException expected){}
            ApkReplacement.verify(resolver,target,apk);
            check(!Files.exists(recovery),"rollback failed");
        }finally{resolver.delete(target,null,null);}
    }

    static void stage(Context ctx,Path work,Path apk)throws Exception{
        Path copy=Files.copy(apk,work.resolve("install.apk"));
        String id="dev.example.blank";
        var installer=ctx.getPackageManager().getPackageInstaller();
        int session=ApkInstaller.stage(ctx,copy.toFile(),id,()->false);
        try{
            Files.delete(copy);
            try(var staged=installer.openSession(session);var in=staged.openRead("base.apk")){
                check(Arrays.equals(in.readAllBytes(),Files.readAllBytes(apk)),"staged APK bytes");
            }
        }finally{ApkInstaller.abandon(ctx,session);}
        try{ApkInstaller.stage(ctx,apk.toFile(),id,()->true);throw new AssertionError("cancelled stage");}
        catch(InterruptedIOException expected){}
    }

    private static <T> T find(View v,Class<T> type){
        if(type.isInstance(v))return type.cast(v);
        if(v instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++){
            T found=find(group.getChildAt(i),type);
            if(found!=null)return found;
        }
        return null;
    }
    // Detached fixture, without the signing dialog, key inventory or system permission requests.
    private static void manifestForm(StudioActivity a,Project snapshot)throws IOException{
        var scroll=ApkExportPanel.formScroll(a);
        var box=new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(box);
        var panel=new ApkManifestPanel(a,snapshot,box);
        int exact=View.MeasureSpec.EXACTLY;
        scroll.measure(View.MeasureSpec.makeMeasureSpec(840,exact),View.MeasureSpec.makeMeasureSpec(540,exact));
        scroll.layout(0,0,840,540);
        check(scroll.isVerticalScrollBarEnabled()&&!scroll.isScrollbarFadingEnabled()
                &&scroll.canScrollVertically(1)&&scroll.getScrollY()==0,"APK scrollbar visible on open");
        var image=android.graphics.Bitmap.createBitmap(840,540,android.graphics.Bitmap.Config.ARGB_8888);
        try{
            scroll.draw(new android.graphics.Canvas(image));
            int colored=0;
            for(int y=0;y<540;y++)if(image.getPixel(840-scroll.getScrollBarSize()/2,y)==0xff32ad9a)colored++;
            check(colored>4&&colored<540,"visible scrollbar thumb "+colored);
        }finally{image.recycle();}
        var hand=find(box,CheckBox.class);
        check(hand!=null&&!hand.isChecked(),"no implicit permission in blank project");
        hand.setChecked(true);
        panel.commit();
        check(a.unchanged(snapshot)&&ApkManifest.from(snapshot).permissions.equals(Set.of(RunPermissions.ANDROID_HAND)),
                "APK declaration saved with other edits");
        check(!a.getFileStreamPath(snapshot.key()).exists(),"applying a declaration must not trigger a build or save");
    }

    // Exercise the actual editor widgets and the pre-build save, including a failing translation unit.
    private static void editorSaves(StudioAiChecks test,StudioActivity a)throws Exception{
        var ui=(StudioUi)field(a,"ui");
        var runner=(DeviceRunner)field(a,"deviceRunner");
        var original=new Project[1];
        var source=new Project("Save "+UUID.randomUUID().toString().substring(0,8),"cpp",
            Map.of(Project.ENTRY,"int main(){}","value.hpp","constexpr int v=0;"));
        check(!a.getFileStreamPath(source.key()).exists(),"test project name in use");
        var results=new java.util.concurrent.ArrayBlockingQueue<org.json.JSONObject>(1);
        try{
            test.runOnMainSync(()->{
                original[0]=a.current().copy();
                a.loadDraft(source);
                ui.editor.setText("#error SAVE_CHECK");
                a.select("value.hpp");
                ui.editor.setText("constexpr int v=1;");
                var snapshot=a.current().copy();
                try{manifestForm(a,snapshot);a.saveForBuild(snapshot);}catch(IOException e){throw new AssertionError(e);}
                check(!a.unsaved()&&Project.load(a,source.key()).sameContents(snapshot),"save all before build");
                runner.start(snapshot,"",results::offer);
            });
            var result=results.poll(30,java.util.concurrent.TimeUnit.SECONDS);
            check(result!=null&&"error".equals(result.optString("status"))&&result.toString().contains("SAVE_CHECK"),
                "expected compiler diagnostic "+result);
            var reopened=Project.load(a,source.key());
            check(reopened.source().equals("#error SAVE_CHECK")&&reopened.files.get("value.hpp").endsWith("v=1;"),
                "failed compile lost edits");
            test.runOnMainSync(()->{
                a.loadDraft(reopened);
                ui.editor.setText("int main(){return 2;}");
                check(ui.save.performClick()&&!a.unsaved()&&Project.load(a,source.key()).source().contains("return 2"),
                    "code toolbar save");
                a.select("value.hpp");
                ui.editor.setText("constexpr int v=3;");
                a.projects();
            });
            var buttons=new ArrayList<View>();
            test.awaitUi(()->{
                buttons.clear();
                ui.root.findViewsWithText(buttons,a.getString(R.string.ui_save),View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
                buttons.removeIf(v->!v.isShown()||!a.getString(R.string.ui_save).contentEquals(v.getContentDescription()));
                return buttons.size()==1;
            },"project save button");
            test.runOnMainSync(()->{
                check(buttons.get(0).performClick()&&!a.unsaved(),"project panel save");
                var saved=Project.load(a,source.key());
                check(saved.source().contains("return 2")&&saved.files.get("value.hpp").endsWith("v=3;"),"project readback");
            });
            test.runOnMainSync(()->{
                a.select("main.cpp");
                ui.editor.setText("#include <unistd.h>\nint main(){for(;;)usleep(10000);}");
                runner.start(a.current().copy(),"",results::offer);
            });
            test.awaitUi(runner::running,"preview before export");
            test.runOnMainSync(()->{
                var snapshot=a.current().copy();
                var stale=snapshot.copy();
                stale.files.put("value.hpp","#error stale");
                try{a.apkExport.prepareBuild(stale);throw new AssertionError("stale snapshot");}
                catch(IOException expected){check(runner.running(),"rejected export stopped preview");}
                try{a.apkExport.prepareBuild(snapshot);}catch(IOException e){throw new AssertionError(e);}
                check(!runner.active()&&Project.load(a,snapshot.key()).sameContents(snapshot),"export must save then stop");
            });
        }finally{
            test.runOnMainSync(()->{
                runner.reset();
                if(original[0]!=null){a.loadDraft(original[0]);a.persist();}
                a.deleteFile(source.key());
            });
        }
    }
    private static void choices(StudioAiChecks test,Context ctx,Path apk,String abi)throws Exception{
        var a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        var panel=a.apkExport;
        try{
            test.awaitUi(a::hasWindowFocus,"foreground");
            editorSaves(test,a);
            test.runOnMainSync(()->panel.offer(apk.toFile(),"dev.example.blank",List.of(abi)));
            var first=(AlertDialog)field(panel,"progress");
            check(first!=null,"APK dialog missing");
            test.runOnMainSync(()->first.getButton(AlertDialog.BUTTON_NEUTRAL).performClick());
            var progressField=ApkExportPanel.class.getDeclaredField("progress");
            progressField.setAccessible(true);
            test.awaitUi(()->{
                try{
                    var current=(AlertDialog)progressField.get(panel);
                    if(current==null||current==first||!current.isShowing())return false;
                    TextView text=current.findViewById(android.R.id.text1);
                    return text!=null&&text.getText().toString().contains("dev.example.blank");
                }catch(IllegalAccessException e){throw new AssertionError(e);}
            },"signed manifest preview");
            var preview=(AlertDialog)field(panel,"progress");
            test.runOnMainSync(preview::cancel);
            test.waitForIdleSync();
            var dialog=(AlertDialog)field(panel,"progress");
            check(dialog!=null&&dialog!=preview&&dialog.getListView()!=null&&field(panel,"pending").equals(apk.toFile()),"preview lost APK");
            test.awaitUi(()->dialog.getListView().getChildCount()==3,"APK choices");
            test.runOnMainSync(()->{
                ListView list=dialog.getListView();
                list.performItemClick(list.getChildAt(2),2,2);
            });
            test.awaitUi(()->!dialog.isShowing(),"open install options");
            var options=(AlertDialog)field(panel,"progress");
            test.awaitUi(options::isShowing,"install choices");
            test.runOnMainSync(()->{
                View root=options.getWindow().getDecorView();
                var clean=find(root,CheckBox.class);
                var group=find(root,RadioGroup.class);
                check(clean.isChecked()&&group.getVisibility()==View.GONE,"default cleanup");
                clean.performClick();
                check(group.getVisibility()==View.VISIBLE&&group.getChildCount()==2&&
                    group.getCheckedRadioButtonId()==group.getChildAt(0).getId(),"save options default to new");
                ((RadioButton)group.getChildAt(1)).performClick();
                check(group.getCheckedRadioButtonId()==group.getChildAt(1).getId(),"replace option");
                clean.performClick();
                check(group.getVisibility()==View.GONE,"cleanup restored");
                options.cancel();
            });
            test.awaitUi(()->!options.isShowing(),"cancel options");
            var returned=(AlertDialog)field(panel,"progress");
            check(returned!=null&&returned!=options&&field(panel,"pending").equals(apk.toFile()),"cancel lost APK");
        }finally{test.runOnMainSync(()->{panel.cancel();a.finish();});}
    }
}
