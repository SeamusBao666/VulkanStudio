package dev.vklab.lab;

import android.app.AlertDialog;
import android.widget.*;
import java.io.File;
import java.util.*;
import static dev.vklab.lab.StudioUi.*;

/** Sharing a named save never switches or backs up the editor's current workspace. */
final class ProjectPanel {
    private final StudioActivity a;
    private final StudioUi ui;
    private final AlertDialog dialog;
    private final LinearLayout panel;
    ProjectPanel(StudioActivity host,StudioUi ui){
        a=host;
        this.ui=ui;
        panel=ui.box(true,PANEL);
        ui.pad(panel,15,13,15,10);
        ScrollView scroll=new ScrollView(a);
        scroll.addView(panel);
        dialog=new AlertDialog.Builder(a).setView(scroll).create();
    }
    private TextView button(String text,String icon,int color,Runnable action){
        return ui.action(text,color,icon,v->{dialog.dismiss();action.run();});
    }
    private String describe(Project p){
        String type=p.onDevice()?"C++17":"旧版源码";
        return type+"  ·  "+p.files.size()+" 个文件";
    }
    void show(){
        Project active=a.current().copy();
        LinearLayout head=ui.box(false,PANEL);
        TextView title=ui.label("我的工程",20,INK,true);
        ui.pad(title,6,0,0,0);
        head.addView(title,ui.weight(true,1));
        head.addView(button("导入","",LILAC,a::pick),ui.params(62,44));
        TextView create=button("＋ 新建","",0xff0e2a26,a::newProject);
        create.setBackground(ui.touch(MINT,10));
        head.addView(create,ui.params(79,37));
        panel.addView(head,ui.params(ui.match,48));
        panel.addView(new Space(a),ui.params(1,9));

        LinearLayout current=ui.box(true,0);
        current.setBackground(ui.round(0xff202e40,13));
        ui.pad(current,12,10,12,8);
        current.addView(ui.label("正在编辑",12,MINT,true),ui.params(ui.match,22));
        current.addView(ui.label(active.name,17,INK,true),ui.params(ui.match,30));
        current.addView(ui.label(describe(active),12,MUTED,false),ui.params(ui.match,23));
        LinearLayout actions=ui.box(false,0);
        actions.addView(button("保存","save",INK,a::save),ui.weight(true,1));
        actions.addView(button("另存为","",LILAC,()->a.named(null)),ui.weight(true,1));
        TextView share=button("分享","share",MINT,()->a.share(active,true));
        share.setBackground(ui.touch(0xff23454b,10));
        actions.addView(share,ui.weight(true,1));
        current.addView(new Space(a),ui.params(1,5));
        current.addView(actions,ui.params(ui.match,40));
        panel.addView(current,ui.params(ui.match,ui.wrap));
        TextView section=ui.label("本地工程",13,LILAC,true);
        ui.pad(section,6,7,0,0);
        panel.addView(section,ui.params(ui.match,43));
        File[] files=a.getFilesDir().listFiles(f->f.getName().matches("saved-[a-f0-9]{64}\\.json"));
        List<Project> savedItems=new ArrayList<>();
        if(files!=null){
            Arrays.sort(files,Comparator.comparingLong(File::lastModified).reversed());
            for(File file:files){
                Project saved=Project.load(a,file.getName());
                if(saved==null)continue;
                savedItems.add(saved);
            }
        }
        Tags tags=new Tags(a,ui,"projects");
        LinearLayout rows=ui.box(true,PANEL);
        Runnable reload=()->{
            rows.removeAllViews();
            for(Project saved:savedItems)if(tags.matches(saved.key()))addProject(saved,rows,tags);
            if(rows.getChildCount()==0){
                TextView empty=ui.label(savedItems.isEmpty()?"保存后的工程会列在这里":"没有匹配工程，点「全部」清除筛选",13,MUTED,false);
                ui.pad(empty,6,0,0,5);rows.addView(empty,ui.params(ui.match,35));
            }
        };
        tags.mount(panel,reload);panel.addView(rows,ui.params(ui.match,ui.wrap));reload.run();
        if(a.getFileStreamPath("before.json").isFile())
            panel.addView(button("恢复上一个工作区","",MUTED,a::restoreWorkspace),ui.params(ui.match,46));
        dialog.show();
        dialog.getWindow().setBackgroundDrawable(ui.round(PANEL,18));
        dialog.getWindow().setLayout(Math.min(ui.dp(460),ui.root.getWidth()-ui.dp(28)),ui.wrap);
    }
    private void addProject(Project saved,LinearLayout rows,Tags tags){
        LinearLayout row=ui.box(false,PANEL);
        LinearLayout name=ui.box(true,PANEL);
        ui.pad(name,7,6,6,6);
        name.setBackground(ui.touch(PANEL,9));
        name.addView(ui.label(saved.name,15,INK,true),ui.params(ui.match,26));
        name.addView(ui.label(tags.display(saved.key()).isEmpty()?describe(saved):tags.display(saved.key()),12,MUTED,false),ui.params(ui.match,21));
        name.setOnClickListener(v->{dialog.dismiss();a.open(saved);});
        name.setOnLongClickListener(v->{tags.edit(saved.key(),saved.name);return true;});
        name.setContentDescription("打开 "+saved.name);
        row.addView(name,ui.weight(true,1));
        TextView share=button("分享","share",LILAC,()->a.share(saved,false));
        share.setContentDescription("分享 "+saved.name);
        row.addView(tags.button(saved.key(),saved.name),ui.params(52,46));
        row.addView(share,ui.params(69,46));
        rows.addView(row,ui.params(ui.match,60));
    }
}
