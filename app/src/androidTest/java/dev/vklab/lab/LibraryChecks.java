package dev.vklab.lab;

import android.app.LocaleManager;
import android.os.*;
import android.view.*;
import android.widget.EditText;
import android.widget.TextView;
import java.nio.file.Files;
import java.util.*;
import static dev.vklab.lab.StudioAiChecks.check;

/** Real pointer sequences in the editor. Never press a runtime permission or approval control. */
final class LibraryChecks {
    private final StudioAiChecks test;
    private final RuntimeChecks runtime;
    private final StudioActivity a;
    private final StudioUi ui;
    LibraryChecks(RuntimeChecks r){runtime=r;test=r.test;a=r.a;ui=r.ui;}
    private View find(String id){return ui.root.findViewWithTag(id);}
    private int[] point(String id)throws Exception{
        int[] p=new int[2];
        test.awaitUi(()->find(id)!=null&&find(id).getWidth()>0,id);
        test.runOnMainSync(()->{
            View view=find(id);
            view.getLocationOnScreen(p);
            p[0]+=view.getWidth()/2;p[1]+=view.getHeight()/2;
        });
        return p;
    }
    private void send(long start,int action,int x,int y){
        var e=MotionEvent.obtain(start,SystemClock.uptimeMillis(),action,x,y,0);
        e.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
        test.sendPointerSync(e);
        e.recycle();
    }
    private void drag(String one,String two,boolean cancel)throws Exception{
        test.waitForIdleSync();
        Thread.sleep(260);
        int[] p=point(one),q=point(two);
        long start=SystemClock.uptimeMillis();
        send(start,MotionEvent.ACTION_DOWN,p[0],p[1]);
        Thread.sleep(ViewConfiguration.getLongPressTimeout()+200);
        for(int i=1;i<=8;i++){
            send(start,MotionEvent.ACTION_MOVE,p[0]+(q[0]-p[0])*i/8,p[1]+(q[1]-p[1])*i/8);
            Thread.sleep(28);
        }
        try{
            if(cancel)test.uiScreen("tag-drag");
        }finally{
            send(start,cancel?MotionEvent.ACTION_CANCEL:MotionEvent.ACTION_UP,q[0],q[1]);
        }
        test.waitForIdleSync();
        Thread.sleep(220);
    }
    private void checkTagPreview(int[] center){
        var image=android.graphics.BitmapFactory.decodeFile(new java.io.File(a.getCacheDir(),"editor-tag-drag.png").getPath());
        // Sample inside the moving chip, away from the insertion bar and the original label.
        int ink=0;
        for(int y=center[1]-ui.dp(7);y<center[1]+ui.dp(7);y++)
            for(int x=center[0]-ui.dp(20);x<center[0]+ui.dp(20);x++)
                if(android.graphics.Color.green(image.getPixel(x,y))>120)ink++;
        image.recycle();
        check(ink>ui.dp(8),"dragged tag has no visible caption ("+ink+" pixels)");
    }
    private void search(String query){
        test.runOnMainSync(()->((EditText)find("project-search")).setText(query));
        test.waitForIdleSync();
    }
    private void rank(String key,String expected)throws Exception{
        test.awaitUi(()->{
            var row=(ViewGroup)find(key);
            if(row==null)return false;
            var name=(ViewGroup)row.getChildAt(0);
            return expected.contentEquals(((TextView)name.getChildAt(0)).getText());
        },"project rank "+expected);
    }
    private void checkKeyboard(String key,String image)throws Exception{
        if(a.getResources().getConfiguration().keyboard!=android.content.res.Configuration.KEYBOARD_NOKEYS&&
            android.provider.Settings.Secure.getInt(a.getContentResolver(),"show_ime_with_hard_keyboard",0)!=1)return;
        int[] at=point("project-search");
        long start=SystemClock.uptimeMillis();
        send(start,MotionEvent.ACTION_DOWN,at[0],at[1]);
        send(start,MotionEvent.ACTION_UP,at[0],at[1]);
        test.awaitUi(()->ui.ime,"project search keyboard");
        test.sendStringSync("110");
        rank(key,"110");
        test.uiScreen(image);
        test.awaitUi(()->{
            var bounds=new android.graphics.Rect();
            View match=find(key);
            return match!=null&&match.getGlobalVisibleRect(bounds)&&bounds.height()>=ui.dp(40);
        },"project above keyboard");
        test.runOnMainSync(a::hideKeyboard);
        test.awaitUi(()->!ui.ime,"keyboard dismissed");
        rank(key,"110");
        search("");
        runtime.report(image+" OK");
    }
    private void checkSearchAccess()throws Exception{
        // Inspect control visibility in isolation. No actual operator session or approval.
        boolean[] visible={false,false};
        test.runOnMainSync(()->{
            try{
                for(int pass=0;pass<2;pass++){
                    var entries=a.controls.perform(Protocol.obj("action","ui_list"),this,pass==1).getJSONArray("controls");
                    for(int i=0;i<entries.length();i++){
                        var entry=entries.getJSONObject(i);
                        if(a.getString(R.string.project_search).equals(entry.optString("label"))&&
                            "ui_input".equals(entry.optString("action")))visible[pass]=true;
                    }
                }
            }catch(Exception e){runtime.report(e.toString());}
            finally{a.controls.clear();}
        });
        check(!visible[0]&&visible[1],"project search requires library access");
    }
    private void checkSearch(List<String> fixtures)throws Exception{
        String top=fixtures.get(0),next=fixtures.get(1),third=fixtures.get(2);
        rank(top,"01");rank(next,"02");
        test.uiScreen("projects-zh");
        checkSearchAccess();
        String tail=fixtures.get(109);
        test.runOnMainSync(()->{
            var list=(android.widget.ListView)find(top).getParent();
            list.setSelection(list.getHeaderViewsCount()+109);
        });
        rank(tail,"110");
        String name=Project.load(a,tail).name;
        test.awaitUi(()->{
            var row=(ViewGroup)find(tail);
            for(int i=0;i<3;i++)if(!row.getChildAt(i).getContentDescription().toString().endsWith(name))return false;
            return true;
        },"recycled project name, tags and actions");
        test.runOnMainSync(()->((android.widget.ListView)find(tail).getParent()).setSelection(0));
        rank(top,"01");
        drag(top,next,false);
        rank(next,"01");rank(top,"02");
        search("星图");
        rank(next,"01");rank(third,"03");
        test.awaitUi(()->find(top)==null,"name filter");
        test.uiScreen("projects-search");
        test.runOnMainSync(()->find("OpenXR").performClick());
        test.awaitUi(()->find(third)==null&&find(next)!=null,"tag and text together");
        test.runOnMainSync(()->find("OpenXR").performClick());
        rank(third,"03");
        drag(next,third,false);
        rank(third,"01");rank(next,"03");
        search("");
        rank(top,"02");rank(next,"03");rank(third,"01");
        search("#gltf");
        rank(third,"01");
        test.awaitUi(()->find(next)==null,"search by tag");
        search("  vUlKaN lAb 110 ");
        rank(fixtures.get(109),"110");
        search("No matches "+UUID.randomUUID());
        test.awaitUi(()->find(fixtures.get(109))==null,"empty results");
        test.press(a.getString(R.string.project_search_clear));
        rank(third,"01");rank(top,"02");
        search("星图");
        drag(third,next,false);
        search("");
        rank(next,"01");rank(top,"02");rank(third,"03");
        checkKeyboard(fixtures.get(109),"projects-keyboard");
        runtime.report("110 saves, live numbering, name/tag search, filtered reorder and clear OK");
    }
    private void locale(String tag,boolean english)throws Exception{
        test.runOnMainSync(()->a.getSystemService(LocaleManager.class).setApplicationLocales(LocaleList.forLanguageTags(tag)));
        test.awaitUi(()->a.getResources().getBoolean(R.bool.english_ui)==english&&
            (english?"Projects":"工程").contentEquals(ui.tools.getChildAt(0).getContentDescription()),"app language");
    }
    private void checkSaveWarning()throws Exception{
        test.waitForIdleSync();
        boolean[] protectedSave={false};
        test.runOnMainSync(()->{
            try{
                var entries=a.controls.perform(Protocol.obj("action","ui_list"),this,false).getJSONArray("controls");
                for(int i=0;i<entries.length();i++){
                    var entry=entries.getJSONObject(i);
                    if(a.getString(R.string.ui_save).equals(entry.optString("label"))&&a.controls.warning(entry)!=null)
                        protectedSave[0]=true;
                }
            }catch(Exception e){runtime.report(e.toString());}
            finally{a.controls.clear();}
        });
        check(protectedSave[0],"missing overwrite warning");
    }
    private void checkDraft(String key,android.content.Intent other)throws Exception{
        Project[] old=new Project[1];
        var draft=Project.load(a,key);
        draft.files.put("main.cpp","int main(){return 23;} // unsaved");
        var self=ProjectShortcuts.build(a,draft).getIntent();
        try{
            test.runOnMainSync(()->{old[0]=a.current().copy();a.loadDraft(draft.copy());});
            test.waitForIdleSync();
            check(a.atRisk(),"fixture has no unsaved changes");
            checkSaveWarning();
            locale("en",true);
            checkSaveWarning();
            test.runOnMainSync(()->{a.onNewIntent(self);a.onNewIntent(other);});
            test.waitForIdleSync();
            var dialogs=(Map<?,?>)StudioAiChecks.field(a.controls,"dialogs");
            android.app.AlertDialog[] guard={null};
            test.runOnMainSync(()->{
                for(var d:dialogs.keySet())if(d instanceof android.app.AlertDialog alert&&alert.isShowing())guard[0]=alert;
            });
            check(guard[0]!=null,"shortcut did not protect restored draft");
            for(int id:new int[]{-1,-2,-3})check(guard[0].getButton(id).isShown(),"missing draft choice");
            test.uiScreen("shortcut-draft");
            test.runOnMainSync(guard[0]::cancel);
            check(a.current().id().equals(draft.id())&&a.atRisk()&&!runtime.runner.active(),"cancel lost draft");
            check(Project.load(a,key).source().equals("int main(){}"),"saved file changed");
            runtime.report("same project, draft cancellation and bilingual overwrite warnings OK");
        }finally{
            test.runOnMainSync(()->a.loadDraft(old[0]));
        }
    }
    void renameRecovery()throws Exception{
        var task=new java.util.concurrent.FutureTask<Void>(()->{
            var current=a.current().copy();
            var journal=a.getSharedPreferences("project-rename",0);
            String suffix=UUID.randomUUID().toString().substring(0,12);
            var old=new Project("Old"+suffix,"cpp",Map.of(Project.ENTRY,"int main(){}"));
            var next=old.renamed("New"+suffix);
            var draft=next.copy();
            draft.files.put(Project.ENTRY,"int main(){return 42;}");
            var git=GitStore.directory(a,next.key()).toPath();
            var previousGit=GitStore.directory(a,old.key()).toPath();
            var files=RunFiles.base(a,next);
            var previousFiles=RunFiles.base(a,old);
            var blocked=a.getFileStreamPath("rename-base.tmp").toPath();
            check(journal.getAll().isEmpty(),"pending rename");
            for(var path:List.of(git,previousGit,files,previousFiles,blocked,a.getFileStreamPath("rename-work.tmp").toPath(),
                    a.getFileStreamPath(old.key()).toPath(),a.getFileStreamPath(next.key()).toPath()))
                check(Files.notExists(path,java.nio.file.LinkOption.NOFOLLOW_LINKS),"rename fixture collision");
            try{
                // Model an interruption after work.json moved but before the old save retired.
                old.store(a,old.key());
                draft.store(a,next.key(),"work.json");
                Files.createDirectories(git);
                Files.createDirectories(files);
                Files.write(files.resolve("result"),"42".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                check(journal.edit().putString("old",old.name).putString("new",next.name)
                    .putBoolean("active",true).putBoolean("saved",true).commit(),"rename fixture");
                StudioAiChecks.invalid("mismatched save",()->ProjectRename.recover(a));
                check(Files.exists(git)&&Files.exists(files)&&Project.load(a,"work.json").name.equals(next.name),
                    "conflicting manifest changed project data");
                next.store(a,next.key());
                Files.createDirectories(previousFiles);
                StudioAiChecks.invalid("occupied runtime",()->ProjectRename.recover(a));
                check(Files.exists(git)&&Files.exists(files)&&journal.contains("old"),"partial directory rollback");
                Files.delete(previousFiles);
                ProjectRename.recover(a);
                var restored=Project.load(a,"work.json");
                check(restored.name.equals(old.name)&&restored.sameContents(draft)&&Project.load(a,old.key()).sameContents(old)
                    &&!a.getFileStreamPath(next.key()).exists()&&Files.exists(previousGit)
                    &&new String(Files.readAllBytes(previousFiles.resolve("result")),java.nio.charset.StandardCharsets.UTF_8).equals("42"),"rename rollback");

                // For an unsaved project the draft is the commit point. Force a
                // post-commit cleanup failure, then persist and switch before retry.
                check(a.deleteFile(old.key()),"remove test save");
                a.loadDraft(restored);
                Files.createDirectory(blocked);
                Files.createFile(blocked.resolve("hold"));
                check(a.renameProject(old.name,next.name,false)&&a.projectName().equals(next.name),"rebind after commit");
                a.persist();
                check(Project.load(a,"work.json").name.equals(next.name)&&journal.contains("old"),"stale autosave");
                Files.delete(blocked.resolve("hold"));
                a.loadDraft(current);a.persist();
                ProjectRename.recover(a);
                check(!journal.contains("old")&&Project.load(a,"work.json").name.equals(current.name)
                    &&Files.exists(git)&&new String(Files.readAllBytes(files.resolve("result")),java.nio.charset.StandardCharsets.UTF_8).equals("42"),"committed retry");
            }finally{
                a.loadDraft(current);a.persist();
                journal.edit().clear().commit();
                a.deleteFile(old.key());a.deleteFile(next.key());
                for(var path:List.of(blocked.resolve("hold"),blocked,files.resolve("result"),
                        previousFiles.resolve("result"),files,previousFiles,git,previousGit))Files.deleteIfExists(path);
            }
            return null;
        });
        test.runOnMainSync(task);
        task.get();
        runtime.report("rename conflict, rollback, committed draft and deferred cleanup OK");
    }
    void run()throws Exception{
        var original=a.getSystemService(LocaleManager.class).getApplicationLocales();
        var prefs=a.getSharedPreferences("library-order",0);
        var tags=a.getSharedPreferences("studio-tags",0);
        var saved=prefs.getAll();
        var fixtures=new ArrayList<String>();
        var selected=new HashMap<String,Set<String>>();
        for(String key:List.of("filter:projects","filter:examples"))
            selected.put(key,tags.getStringSet(key,null));
        String draft=ui.editor.getText().toString();
        try{
            for(String key:List.of("tags","examples","projects"))new LibraryOrder(a,key).reset();
            tags.edit().remove("filter:examples").remove("filter:projects").apply();
            locale("en",true);
            test.runOnMainSync(a::samples);
            test.uiScreen("library-en");
            String xr="OpenXR",spatial="PICO Spatial";
            String first="ondevice/glb",second="ondevice/spatial_ui";
            check(point(xr)[0]<point(spatial)[0],"default tags");
            int[] destination=point(spatial);
            drag(xr,spatial,true);
            checkTagPreview(destination);
            check(!prefs.contains("tags"),"cancel changed order");
            drag(xr,spatial,false);
            check(point(xr)[0]>point(spatial)[0],"tag order "+prefs.getAll());
            check(tags.getStringSet("filter:examples",Set.of()).isEmpty(),"drag selected a filter");
            runtime.report("chip drag and cancel OK");
            check(new org.json.JSONArray(prefs.getString("tags","[]")).getString(1).equals(xr),"incorrect destination");
            drag(first,second,false);
            check(point(first)[1]>point(second)[1],"sample order "+prefs.getAll());
            test.runOnMainSync(a::codePage);
            test.runOnMainSync(a::samples);
            test.waitForIdleSync();
            check(point(first)[1]>point(second)[1],"order lost on page change");
            test.runOnMainSync(()->ui.bridge.performClick());
            test.press("Language");
            test.uiScreen("language");
            test.press("简体中文");
            test.awaitUi(()->"工程".contentEquals(ui.tools.getChildAt(0).getContentDescription()),"menu language");
            test.uiScreen("library-zh");
            check(point(first)[1]>point(second)[1],"order lost on locale change");
            runtime.report("sample order and navigation OK");
            String batch=" · "+UUID.randomUUID().toString().substring(0,6).replace('1','z');
            long newest=System.currentTimeMillis()+110000;
            for(int i=0;i<110;i++){
                String name=switch(i){
                    case 0 -> "极光 Aurora";
                    case 1 -> "星图 · 月球轨道";
                    case 2 -> "星图 · 星际飞船";
                    default -> "Vulkan Lab "+(i+1);
                };
                var p=new Project(name+batch,"cpp",Map.of("main.cpp","int main(){}"));
                var file=a.getFileStreamPath(p.key());
                check(!file.exists(),"fixture collision");
                fixtures.add(p.key());
                p.store(a,p.key());
                check(file.setLastModified(newest-i*1000L),"fixture order");
            }
            String top=fixtures.get(0),next=fixtures.get(1);
            tags.edit().putStringSet("item:"+next,Set.of(xr))
                .putStringSet("item:"+fixtures.get(2),Set.of("glTF")).apply();
            test.runOnMainSync(a::projects);
            check(point(xr)[0]>point(spatial)[0],"shared order");
            checkSearch(fixtures);
            check(Project.load(a,top)!=null&&Project.load(a,next)!=null,"missing saved project");
            locale("en",true);
            test.uiScreen("projects-en");
            check(point(top)[1]>point(next)[1],"lost saved order");
            var order=new LibraryOrder(a,LibraryOrder.PROJECTS);
            var keys=List.of("A","B","C","D");
            order.move(keys,List.of("A","C"),"A","C");
            check(order.arrange(keys).equals(List.of("C","B","A","D")),"filtered slots");
            test.runOnMainSync(a::ai);
            test.uiScreen("ai-en");
            locale("zh-Hans",false);
            locale("en",true);
            var automation=test.getUiAutomation();
            try{
                check(automation.setRotation(1),"rotate");
                test.awaitUi(()->ui.wide,"wide");
                test.runOnMainSync(a::projects);
                checkKeyboard(fixtures.get(109),"projects-wide-keyboard");
                search("Vulkan Lab 110");
                rank(fixtures.get(109),"110");
                test.uiScreen("projects-wide");
                test.runOnMainSync(a::samples);
                test.uiScreen("library-wide");
                drag(second,first,false);
                check(point(first)[1]<point(second)[1],"landscape drag");
            }finally{automation.setRotation(-2);}
            test.awaitUi(()->!ui.wide,"portrait");
            test.runOnMainSync(a::codePage);
            check(ui.editor.getText().toString().equals(draft),"draft changed");
            var probe=new Project("LocaleProbe","cpp",Map.of("main.cpp","""
                #include <unistd.h>
                #include <android/native_window.h>
                extern "C" int studio_main(ANativeWindow*){
                    for(int i=0;i<1000;i++)usleep(16000);
                    return 0;
                }
                """)).check();
            test.runOnMainSync(()->{
                ui.showProject(probe,0);
                runtime.runner.start(probe,"",false,false,ignored->{});
            });
            test.awaitUi(()->runtime.runner.running()||!runtime.runner.active(),"graphics run");
            var token=runtime.runner.runToken();
            check(token!=null,ui.console.getText().toString());
            locale("zh-Hans",false);
            check(runtime.runner.runToken()==token&&runtime.runner.running(),"run lost during locale change");
            check(ui.editor.getText().toString().equals(draft),"buffer lost");
            test.runOnMainSync(runtime.runner::stop);
            runtime.report("running graphics process survived language change");
            var info=ProjectShortcuts.build(a,Project.load(a,top));
            var launch=info.getIntent();
            check(top.equals(ProjectShortcuts.resolve(a,launch).key()),"shortcut resolution");
            check(info.getId().equals(ProjectShortcuts.build(a,Project.load(a,top)).getId()),"duplicate shortcut");
            check(ProjectShortcuts.resolve(a,new android.content.Intent(launch).putExtra("id","project-"+next))==null,"unissued ID");
            checkDraft(next,launch);
            ProjectShortcuts.forget(a,top);
            check(ProjectShortcuts.resolve(a,launch)==null,"stale shortcut");
            runtime.report("saved projects, filtered slots and shortcut IDs OK, launcher pin supported="+
                a.getSystemService(android.content.pm.ShortcutManager.class).isRequestPinShortcutSupported());
        }finally{
            test.runOnMainSync(a::codePage);
            var restore=prefs.edit();
            for(String key:List.of("tags","examples","projects"))restore.putString(key,(String)saved.get(key));
            restore.commit();
            var filters=tags.edit();
            selected.forEach(filters::putStringSet);
            for(String key:fixtures)filters.remove("item:"+key);
            filters.commit();
            for(String key:fixtures){ProjectShortcuts.forget(a,key);a.deleteFile(key);}
            test.runOnMainSync(()->a.getSystemService(LocaleManager.class).setApplicationLocales(original));
            test.waitForIdleSync();
        }
    }
}
