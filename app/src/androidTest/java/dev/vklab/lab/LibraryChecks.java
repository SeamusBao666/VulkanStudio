package dev.vklab.lab;

import android.app.LocaleManager;
import android.os.*;
import android.view.*;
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
        send(start,cancel?MotionEvent.ACTION_CANCEL:MotionEvent.ACTION_UP,q[0],q[1]);
        test.waitForIdleSync();
        Thread.sleep(220);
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
            drag(xr,spatial,true);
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
            for(int i=0;i<2;i++){
                var p=new Project("QA"+i+"-"+UUID.randomUUID(),"cpp",Map.of("main.cpp","int main(){}"));
                check(!a.getFileStreamPath(p.key()).exists(),"fixture collision");
                fixtures.add(p.key());
                p.store(a,p.key());
                Thread.sleep(30);
            }
            test.runOnMainSync(a::projects);
            String top=fixtures.get(1),next=fixtures.get(0);
            point(top);
            check(point(xr)[0]>point(spatial)[0],"shared order");
            drag(top,next,false);
            check(point(top)[1]>point(next)[1],"project order "+prefs.getAll());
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
            filters.commit();
            for(String key:fixtures){ProjectShortcuts.forget(a,key);a.deleteFile(key);}
            test.runOnMainSync(()->a.getSystemService(LocaleManager.class).setApplicationLocales(original));
            test.waitForIdleSync();
        }
    }
}
