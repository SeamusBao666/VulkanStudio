package dev.vklab.lab;

import android.app.AlertDialog;
import android.view.View;
import android.widget.*;
import java.io.File;
import java.util.*;
import static dev.vklab.lab.StudioUi.*;

/** Sharing a named save never switches or backs up the editor's current workspace. */
final class ProjectPanel {
    private final StudioActivity a;
    private final StudioUi ui;

    ProjectPanel(StudioActivity host,StudioUi ui){
        a=host;
        this.ui=ui;
    }
    private TextView button(String text,String icon,int color,Runnable action){
        return ui.action(text,color,icon,v->action.run());
    }
    private void addAction(LinearLayout row,TextView button,int background){
        button.setBackground(ui.touch(background,9));
        var slot=ui.weight(true,1);
        if(row.getChildCount()>0)slot.setMarginStart(ui.dp(6));
        row.addView(button,slot);
    }
    private String describe(Project p){
        return (p.onDevice()?"C++17":"旧版源码")+"  ·  "+p.files.size()+" 个文件";
    }

    View page(){
        LinearLayout page=ui.box(true,PANEL);
        ui.pad(page,12,0,12,0);
        LinearLayout head=ui.box(false,PANEL);
        TextView title=ui.label("我的工程",18,INK,true);
        ui.pad(title,5,0,0,0);
        head.addView(title,ui.weight(true,1));
        head.addView(button("导入","",LILAC,a::pick),ui.params(49,44));
        TextView create=button("＋ 新建","",0xff0e2a26,a::newProject);
        create.setBackground(ui.touch(MINT,9));
        head.addView(create,ui.params(79,35));
        page.addView(head,ui.params(ui.match,48));

        ScrollView scroll=new ScrollView(a);
        LinearLayout content=ui.box(true,PANEL);
        ui.pad(content,0,2,0,10);
        scroll.addView(content,new ScrollView.LayoutParams(ui.match,ui.wrap));
        page.addView(scroll,ui.weight(false,1));
        SavedList saved=new SavedList();
        Project active=a.current().copy();
        LinearLayout current=ui.box(true,0);
        current.setBackground(ui.round(0xff202e40,12));
        ui.pad(current,10,6,10,6);
        LinearLayout meta=ui.box(false,0);
        meta.addView(saved.state,ui.weight(true,1));
        meta.addView(ui.label(describe(active),12,MUTED,false),ui.params(ui.wrap,22));
        current.addView(meta,ui.params(ui.match,22));
        current.addView(saved.editingName,ui.params(ui.match,27));
        LinearLayout actions=ui.box(false,0);
        addAction(actions,button("保存","save",INK,()->{a.save();saved.refresh();}),0xff344762);
        addAction(actions,button("另存为","",INK,()->a.named(null)),0xff344762);
        addAction(actions,button("分享","share",MINT,()->a.share(active,true)),0xff23454b);
        addAction(actions,saved.discard,0xff49323f);
        current.addView(actions,ui.params(ui.match,40));
        content.addView(current,ui.params(ui.match,ui.wrap));
        LinearLayout section=ui.box(false,PANEL);
        ui.pad(section,5,4,0,0);
        section.addView(ui.label("本地工程",13,LILAC,true),ui.weight(true,1));
        if(a.getFileStreamPath("before.json").isFile()){
            TextView restore=button("恢复上一个工程","",MUTED,a::restoreWorkspace);
            restore.setTextSize(12);
            a.controls.library(restore);
            section.addView(restore,ui.params(134,38));
        }
        content.addView(section,ui.params(ui.match,42));
        a.controls.library(saved.rows);
        a.controls.library(saved.discard);
        saved.tags.mount(content,saved::display);
        content.addView(saved.rows,ui.params(ui.match,ui.wrap));
        // Use the available width to keep the saved projects in sight on short screens.
        ScrollView column=new ScrollView(a);
        LinearLayout left=ui.box(true,PANEL);
        column.addView(left);
        ui.pad(left,0,0,12,0);
        page.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            boolean side=r-l>=ui.dp(640)&&(ui.wide||b-t<ui.dp(350));
            if(side==(column.getParent()==page))return;
            if(side){
                page.removeView(head);
                content.removeView(current);
                page.setOrientation(LinearLayout.HORIZONTAL);
                page.addView(column,0,ui.params(302,ui.match));
                left.addView(head,ui.params(ui.match,48));
                left.addView(current,ui.params(ui.match,ui.wrap));
            }else{
                left.removeAllViews();
                page.removeView(column);
                page.setOrientation(LinearLayout.VERTICAL);
                page.addView(head,0,ui.params(ui.match,48));
                content.addView(current,0,ui.params(ui.match,ui.wrap));
            }
            scroll.setLayoutParams(ui.weight(side,1));
            page.post(page::requestLayout);
        });
        page.addOnAttachStateChangeListener(saved);
        return page;
    }

    // Keep only metadata between taps. A single saved file can contain several MiB of assets.
    private record Saved(String key,String name,String description){}
    private final class SavedList implements View.OnAttachStateChangeListener {
        final TextView state=ui.label("正在编辑",12,MINT,true);
        final TextView editingName=ui.label("",16,INK,true);
        final TextView discard=button("丢弃","",RED,this::confirmDiscard);
        final LinearLayout rows=ui.box(true,PANEL);
        final Tags tags=new Tags(a,ui,"projects");
        List<Saved> items;
        Thread reader;

        @Override public void onViewAttachedToWindow(View view){refresh();}
        @Override public void onViewDetachedFromWindow(View view){
            if(reader!=null)reader.interrupt();
            reader=null;
        }
        void refresh(){
            editingName.setText(StudioActivity.mark(a.current().name,a.unsaved()));
            discard.setVisibility(a.unsaved()?View.VISIBLE:View.GONE);
            if(reader!=null)reader.interrupt();
            if(items==null)display();
            reader=new Thread(()->{
                Thread self=Thread.currentThread();
                File[] files=a.getFilesDir().listFiles(f->f.getName().matches("saved-[a-f0-9]{64}\\.json"));
                List<Saved> result=new ArrayList<>();
                if(files!=null){
                    Arrays.sort(files,Comparator.comparingLong(File::lastModified).reversed());
                    for(File file:files){
                        if(self.isInterrupted())return;
                        Project p=Project.load(a,file.getName());
                        if(p!=null)result.add(new Saved(file.getName(),p.name,describe(p)));
                    }
                }
                rows.post(()->{
                    if(reader!=self||!rows.isAttachedToWindow())return;
                    reader=null;
                    items=result;
                    display();
                });
            },"Studio-Projects");
            reader.start();
        }
        void display(){
            rows.removeAllViews();
            if(items!=null)for(Saved saved:items)if(tags.matches(saved.key))addProject(saved);
            if(rows.getChildCount()==0){
                String text=items==null?"正在读取工程…":items.isEmpty()?"保存后的工程会列在这里":"没有匹配工程，点「全部」清除筛选";
                TextView empty=ui.label(text,13,MUTED,false);
                ui.pad(empty,5,0,0,5);
                rows.addView(empty,ui.params(ui.match,39));
            }
        }
        void use(Saved item,boolean share){
            Project p=Project.load(a,item.key);
            if(p==null){a.hint("无法读取工程 · "+item.name);refresh();return;}
            if(share)a.share(p,false);else a.openSaved(p);
        }
        void options(View anchor,Saved item){
            a.controlMenu(item.name,List.of("分享工程文件","删除工程…"),StudioControls.LIBRARY,i->{
                if(i==0)use(item,true);else confirmDelete(item);
            });
        }
        void confirmDiscard(){
            if(!a.unsaved())return;
            Project draft=a.current(),snapshot=draft.copy();
            String effect=a.getFileStreamPath(draft.key()).isFile()?
                "将恢复上次保存的版本，本地存档不会被删除。":
                "将恢复上一个工程。没有备份时，会打开空白工程。";
            AlertDialog dialog=StudioControls.dialog(a,StudioControls.RISK|StudioControls.LIBRARY).setTitle("丢弃当前更改？")
                .setMessage("「* "+draft.name+"」\n\n"+effect+"丢弃的内容无法找回。")
                .setNegativeButton("取消",null)
                .setPositiveButton("丢弃",(d,i)->{
                    if(rows.isAttachedToWindow()&&a.current()==draft&&a.unchanged(snapshot))a.discardDraft();
                    else a.hint("工程已变化，未丢弃更改");
                }).show();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(RED);
        }
        void confirmDelete(Saved item){
            boolean current=a.current().key().equals(item.key);
            String effect="将删除本地存档和该工程的标签关联，无法撤销。";
            if(current)effect+="\n\n编辑区的内容会保留为草稿，可再次保存或点「丢弃」。";
            AlertDialog dialog=StudioControls.dialog(a,StudioControls.RISK|StudioControls.LIBRARY).setTitle("删除本地工程？")
                .setMessage("「"+item.name+"」\n\n"+effect)
                .setNegativeButton("取消",null)
                .setPositiveButton("删除",(d,i)->{
                    if(!rows.isAttachedToWindow())return;
                    if(a.deleteSaved(item.key)){
                        items.remove(item);
                        display();
                        a.hint(current?"已删除存档，编辑内容已保留":"已删除 · "+item.name);
                    }else a.hint("删除失败，正在刷新列表");
                    refresh();
                }).show();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(RED);
        }
        void addProject(Saved item){
            LinearLayout row=ui.box(false,PANEL);
            LinearLayout name=ui.box(true,PANEL);
            ui.pad(name,5,5,6,5);
            name.setBackground(ui.touch(PANEL,9));
            name.addView(ui.label(item.name,15,INK,true),ui.params(ui.match,25));
            String labels=tags.display(item.key);
            name.addView(ui.label(labels.isEmpty()?item.description:labels,12,MUTED,false),ui.params(ui.match,21));
            name.setOnClickListener(v->use(item,false));
            name.setContentDescription("打开 "+item.name);
            row.addView(name,ui.weight(true,1));
            row.addView(tags.button(item.key,item.name),ui.params(52,46));
            TextView more=ui.action("工程操作",INK,"more",v->options(v,item));
            more.setContentDescription("分享或删除 "+item.name);
            more.setTooltipText("分享或删除");
            row.addView(more,ui.params(44,46));
            rows.addView(row,ui.params(ui.match,56));
        }
    }
}
