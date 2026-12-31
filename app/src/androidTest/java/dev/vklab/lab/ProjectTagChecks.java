package dev.vklab.lab;

import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.view.*;
import android.view.inspector.WindowInspector;
import android.widget.*;
import java.util.*;
import java.util.function.Predicate;
import static dev.vklab.lab.StudioAiChecks.check;

/** Two separate instrumentations. Only touch generated fixtures on the isolated phone AVD. */
final class ProjectTagChecks {
    private static final Set<String> BUILTINS=Set.of("OpenXR","PICO Spatial","小游戏","Vulkan 教程","glTF","音频");
    private final StudioAiChecks test;
    private final StudioActivity a;
    private final StudioUi ui;
    private final SharedPreferences tags;
    private final Project first,second;
    private final String drop,keep;
    private final Set<String> before;

    private ProjectTagChecks(StudioAiChecks test,StudioActivity a,String id,Set<String> before){
        this.test=test;this.a=a;this.before=Set.copyOf(before);
        ui=a.deviceUi();tags=a.getSharedPreferences("studio-tags",0);
        first=new Project("one"+id,"cpp",Map.of(Project.ENTRY,"int main(){return 11;}"));
        second=new Project("two"+id,"cpp",Map.of(Project.ENTRY,"int main(){return 22;}"));
        drop="drop"+id;keep="keep"+id;
    }
    static void run(StudioAiChecks test,Bundle result,boolean read)throws Exception{
        var ctx=test.getTargetContext();
        check("dev.vklab.lab.drivers.lab30".equals(ctx.getPackageName())&&"x86_64".equals(Build.SUPPORTED_ABIS[0])&&
            Set.of("ranchu","goldfish").contains(Build.HARDWARE)&&!new ChatGptAuth(ctx).signedIn()&&!ChatGptAuth.authorizing()&&
            Arrays.stream(ApiVendor.values()).noneMatch(v->v.ready()||ApiKeyStorage.saved(ctx,v)),"signed-out phone AVD only");
        var marker=ctx.getSharedPreferences("test-project-tag-fixture",0);
        int pid=android.os.Process.myPid();
        check(read==marker.contains("id")&&marker.getInt("pid",-1)!=pid,"run in separate app processes");
        String id=read?marker.getString("id",""):UUID.randomUUID().toString().substring(0,8);
        check(id.matches("[a-f0-9]{8}"),"fixture ID");
        var a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        test.awaitUi(()->a.foreground()&&a.hasWindowFocus(),"editor foreground");
        try{
            test.tapView(a.deviceUi().tools.getChildAt(StudioUi.Page.PROJECTS.ordinal()));
            test.awaitUi(()->a.deviceUi().root.findViewWithTag("project-search")!=null,"project list");
            var tags=ctx.getSharedPreferences("studio-tags",0);
            var before=read?marker.getStringSet("baseline",Set.of()):tags.getStringSet("catalog",Set.of());
            check(BUILTINS.containsAll(before)&&before.contains("OpenXR")&&
                tags.getStringSet("filter:projects",Set.of()).isEmpty()&&tags.getStringSet("filter:examples",Set.of()).isEmpty(),
                "requires default tag catalog and filters");
            var c=new ProjectTagChecks(test,a,id,before);
            if(read){
                c.remaining();
                c.editor(c.second);
                check(c.choice(c.keep).isChecked()&&c.dialog().findViewWithTag(c.drop)==null,"editor after restart");
                c.close(R.string.ui_cancel);
                c.examples();
                c.cleanup();
                check(marker.edit().clear().commit(),"fixture marker cleanup");
            }else{
                for(var p:List.of(c.first,c.second))check(!a.getFileStreamPath(p.key()).exists()&&
                    !a.getFileStreamPath(p.key()+".tmp").exists()&&!tags.contains("item:"+p.key())&&
                    !a.current().key().equals(p.key()),"project collision");
                boolean seeded=false;
                try{
                    c.exercise();
                    seeded=marker.edit().putString("id",id).putStringSet("baseline",c.before).putInt("pid",pid).commit();
                    check(seeded,"fixture marker");
                }finally{if(!seeded)c.cleanup();}
            }
            result.putString(read?"project-tags-read":"project-tags","PASS · "+(read?"persisted after restart":"create, bind, cancel, delete")+
                ", examples isolated, built-ins and unrelated tag retained, pid="+pid+" dp="+a.getResources().getConfiguration().screenWidthDp);
        }finally{test.runOnMainSync(a::finish);}
    }
    private Set<String> values(String key){return tags.getStringSet(key,Set.of());}
    private void cleanup(){
        var catalog=new HashSet<>(values("catalog"));catalog.remove(drop);catalog.remove(keep);
        check(catalog.equals(before),"unrelated catalog change");
        var edit=tags.edit().putStringSet("catalog",catalog);
        for(var p:List.of(first,second)){
            var saved=Project.load(a,p.key());
            if(saved!=null&&saved.name.equals(p.name)&&saved.sameContents(p)){
                edit.remove("item:"+p.key());
                check(a.deleteFile(p.key()),"fixture cleanup");
            }
        }
        check(edit.commit(),"tag cleanup");
    }
    private static View find(View root,Predicate<View> match){
        if(root==null||!root.isShown())return null;
        if(match.test(root))return root;
        if(root instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++){
            var v=find(group.getChildAt(i),match);
            if(v!=null)return v;
        }
        return null;
    }
    private View dialog(){
        for(var root:WindowInspector.getGlobalWindowViews())
            if(root.hasWindowFocus()&&root!=a.getWindow().getDecorView())return root;
        return null;
    }
    private View control(Predicate<View> match,String label)throws Exception{
        View[] found={null};
        test.awaitUi(()->(found[0]=find(dialog(),match))!=null&&found[0].getWidth()>0,label);
        return found[0];
    }
    private void tap(View target)throws Exception{
        test.runOnMainSync(()->target.requestRectangleOnScreen(new Rect(0,0,target.getWidth(),target.getHeight()),true));
        test.waitForUiFrame();
        test.awaitUi(()->{
            var rect=new Rect();
            return target.isShown()&&target.getGlobalVisibleRect(rect)&&rect.height()==target.getHeight();
        },"visible tag control");
        test.tapView(target);
        test.waitForUiFrame();
    }
    private void button(int id)throws Exception{
        tap(control(v->v instanceof TextView t&&t.isClickable()&&a.getString(id).contentEquals(t.getText()),"tag button "+id));
    }
    private void close(int id)throws Exception{
        button(id);
        test.awaitUi(a::hasWindowFocus,"editor dismissed");
    }
    private CheckBox choice(String name)throws Exception{
        return (CheckBox)control(v->v instanceof CheckBox&&name.equals(v.getTag()),"tag checkbox");
    }
    private void editor(Project p)throws Exception{
        if(!ui.onPage(StudioUi.Page.PROJECTS))test.tapView(ui.tools.getChildAt(StudioUi.Page.PROJECTS.ordinal()));
        test.awaitUi(()->ui.root.findViewWithTag("project-search")!=null,"project search");
        test.runOnMainSync(()->((EditText)ui.root.findViewWithTag("project-search")).setText(p.name));
        test.waitForUiFrame();
        View[] tag={null};
        test.awaitUi(()->{
            var row=(ViewGroup)ui.root.findViewWithTag(p.key());
            if(row==null||row.getWidth()==0)return false;
            tag[0]=row.getChildAt(1);
            return (a.getString(R.string.ui_edit_tags_for)+p.name).contentEquals(tag[0].getContentDescription());
        },"project tag editor entry");
        tap(tag[0]);
        choice("OpenXR");
        test.runOnMainSync(()->{
            for(String builtin:before)check(find(dialog(),removal(builtin))==null,"built-in delete control");
        });
    }
    private Predicate<View> removal(String name){
        String label=a.getString(R.string.ui_delete_tag)+" #"+name;
        return v->v.getContentDescription()!=null&&label.contentEquals(v.getContentDescription());
    }
    private void create(String name)throws Exception{
        var field=(EditText)control(v->v instanceof EditText,"custom label field");
        test.runOnMainSync(()->field.setText(name));
        button(R.string.ui_add);
        check(choice(name).isChecked(),"created tag not selected");
        close(R.string.ui_save);
    }
    private void examples()throws Exception{
        test.tapView(ui.tools.getChildAt(StudioUi.Page.SAMPLES.ordinal()));
        View[] edit={null};
        String prefix=a.getString(R.string.ui_edit_tags_for);
        test.awaitUi(()->ui.onPage(StudioUi.Page.SAMPLES)&&ui.root.findViewWithTag("OpenXR")!=null&&
            (edit[0]=find(ui.root,v->v.isClickable()&&v.getContentDescription()!=null&&
                v.getContentDescription().toString().startsWith(prefix)&&v.getGlobalVisibleRect(new Rect())))!=null,"example tag editor entry");
        check(ui.root.findViewWithTag(drop)==null&&ui.root.findViewWithTag(keep)==null,"project tag in sample filters");
        tap(edit[0]);
        choice("OpenXR");
        test.runOnMainSync(()->{
            var root=dialog();
            check(root.findViewWithTag(drop)==null&&root.findViewWithTag(keep)==null&&
                find(root,v->v instanceof EditText)==null,"custom tag in example editor");
        });
        close(R.string.ui_cancel);
    }
    private void remaining(){
        var expected=new HashSet<>(before);expected.add(keep);
        check(values("catalog").equals(expected)&&values("item:"+first.key()).equals(Set.of("OpenXR"))&&
            values("item:"+second.key()).equals(Set.of(keep)),"unrelated tags changed or deleted association retained");
        for(var p:List.of(first,second)){
            var saved=Project.load(a,p.key());
            check(saved!=null&&saved.name.equals(p.name)&&p.sameContents(saved),"tag action modified project");
        }
    }
    private void exercise()throws Exception{
        first.store(a,first.key());second.store(a,second.key());
        test.runOnMainSync(a::projects);
        editor(first);
        tap(choice("OpenXR"));
        create(drop);
        editor(second);
        tap(choice(drop));
        create(keep);
        check(ui.root.findViewWithTag(drop)!=null&&ui.root.findViewWithTag(keep)!=null,"missing project filters");
        examples();
        test.checkpoint("two UI-created tags, project filters and editor only, no sample creation input");
        editor(first);
        var window=choice(drop).getRootView();
        for(boolean confirm:new boolean[]{false,true}){
            check(values("item:"+first.key()).equals(Set.of("OpenXR",drop))&&
                values("item:"+second.key()).equals(Set.of(keep,drop)),"cancel or bind changed associations");
            tap(control(removal(drop),"custom delete control"));
            test.awaitUi(()->dialog()!=null&&dialog()!=window,"separate deletion confirmation");
            button(confirm?R.string.ui_delete:R.string.ui_cancel);
            test.awaitUi(()->dialog()==window,"return to tag editor");
        }
        check(window.findViewWithTag(drop)==null&&choice("OpenXR").isChecked(),"stale deleted row or unchecked built-in");
        close(R.string.ui_cancel);
        remaining();
        test.checkpoint("delete cancelled then confirmed, both links removed, other tag, built-ins and files intact");
    }
}
