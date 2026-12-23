package dev.vklab.lab;

import android.app.AlertDialog;
import android.view.View;
import android.widget.*;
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
        return (p.onDevice()?"C++17":a.getString(R.string.ui_legacy_source))+"  ·  "+a.getResources().getQuantityString(R.plurals.file_count,p.files.size(),p.files.size());
    }

    View page(){
        LinearLayout page=ui.box(true,PANEL);
        ui.pad(page,12,0,12,0);
        LinearLayout head=ui.box(false,PANEL);
        TextView title=ui.label(a.getString(R.string.ui_my_projects),18,INK,true);
        ui.pad(title,5,0,0,0);
        head.addView(title,ui.weight(true,1));
        head.addView(button(a.getString(R.string.ui_import_project_action),"",LILAC,a::pick),ui.params(49,44));
        TextView create=button(a.getString(R.string.ui_new),"",0xff0e2a26,a::newProject);
        create.setBackground(ui.touch(MINT,9));
        head.addView(create,ui.params(79,35));
        page.addView(head,ui.params(ui.match,48));

        ScrollView scroll=new ScrollView(a);
        LinearLayout content=ui.box(true,PANEL);
        ui.pad(content,0,2,0,10);
        scroll.addView(content,new ScrollView.LayoutParams(ui.match,ui.wrap));
        SavedList saved=new SavedList();
        DragSort drag=saved.drag=new DragSort(ui,scroll,saved.rows,saved.order);
        drag.reload=saved::display;
        page.addView(drag,ui.weight(false,1));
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
        var save=button(a.getString(R.string.ui_save),"save",INK,()->{a.save();saved.refresh();});
        a.controls.saveButton(save);
        addAction(actions,save,0xff344762);
        addAction(actions,button(a.getString(R.string.ui_save_as),"",INK,()->a.named(null)),0xff344762);
        addAction(actions,button(a.getString(R.string.ui_share_button),"share",MINT,()->a.share(active,true)),0xff23454b);
        addAction(actions,saved.discard,0xff49323f);
        current.addView(actions,ui.params(ui.match,40));
        content.addView(current,ui.params(ui.match,ui.wrap));
        LinearLayout section=ui.box(false,PANEL);
        ui.pad(section,5,4,0,0);
        section.addView(ui.label(a.getString(R.string.ui_saved_projects),13,LILAC,true),ui.weight(true,1));
        if(a.getFileStreamPath("before.json").isFile()){
            TextView restore=button(a.getString(R.string.ui_restore_previous),"",MUTED,a::restoreWorkspace);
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
            drag.setLayoutParams(ui.weight(side,1));
            page.post(page::requestLayout);
        });
        page.addOnAttachStateChangeListener(saved);
        return page;
    }

    // Keep only metadata between taps. A single saved file can contain several MiB of assets.
    private record Saved(String key,String name,String description){}
    private final class SavedList implements View.OnAttachStateChangeListener {
        final TextView state=ui.label(a.getString(R.string.ui_current_edit),12,MINT,true);
        final TextView editingName=ui.label("",16,INK,true);
        final TextView discard=button(a.getString(R.string.ui_discard),"",RED,this::confirmDiscard);
        final LinearLayout rows=ui.box(true,PANEL);
        final Tags tags=new Tags(a,ui,"projects");
        final LibraryOrder order=new LibraryOrder(a,LibraryOrder.PROJECTS);
        DragSort drag;
        Map<String,Saved> items;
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
                var result=new LinkedHashMap<String,Saved>();
                for(String key:LibraryOrder.projectFiles(a)){
                    if(self.isInterrupted())return;
                    Project p=Project.load(a,key);
                    if(p!=null)result.put(key,new Saved(key,p.name,describe(p)));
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
            if(items!=null){
                var keys=order.arrange(items.keySet());
                var visible=new ArrayList<>(keys);
                visible.removeIf(key->!tags.matches(key));
                drag.items(keys,visible);
                for(String key:visible)addProject(items.get(key));
            }
            if(rows.getChildCount()==0){
                String text=items==null?a.getString(R.string.ui_loading_projects):items.isEmpty()?a.getString(R.string.ui_saved_projects_will_appear_here):a.getString(R.string.ui_no_matches_tap_all_to_clear);
                TextView empty=ui.label(text,13,MUTED,false);
                ui.pad(empty,5,0,0,5);
                rows.addView(empty,ui.params(ui.match,39));
            }
        }
        void use(Saved item,boolean share){
            Project p=Project.load(a,item.key);
            if(p==null){a.hint(a.getString(R.string.ui_cannot_read_project)+item.name);refresh();return;}
            if(share)a.share(p,false);else a.openSaved(p);
        }
        void options(View anchor,Saved item){
            a.controlMenu(item.name,List.of(a.getString(R.string.ui_share_project),a.getString(R.string.pin_project),
                a.getString(R.string.ui_delete_project)),StudioControls.LIBRARY,i->{
                if(i==0)use(item,true);
                else if(i==1)ProjectShortcuts.pin(a,item.key);
                else confirmDelete(item);
            });
        }
        void confirmDiscard(){
            if(!a.unsaved())return;
            Project draft=a.current(),snapshot=draft.copy();
            String effect=a.getFileStreamPath(draft.key()).isFile()?
                a.getString(R.string.ui_revert_to_the_saved_version_the):
                a.getString(R.string.ui_restore_the_previous_project_or_open);
            AlertDialog dialog=StudioControls.dialog(a,StudioControls.RISK|StudioControls.LIBRARY).setTitle(a.getString(R.string.ui_discard_changes))
                .setMessage("「* "+draft.name+"」\n\n"+effect+a.getString(R.string.ui_discarded_changes_cannot_be_recovered))
                .setNegativeButton(a.getString(R.string.ui_cancel),null)
                .setPositiveButton(a.getString(R.string.ui_discard),(d,i)->{
                    if(rows.isAttachedToWindow()&&a.current()==draft&&a.unchanged(snapshot))a.discardDraft();
                    else a.hint(a.getString(R.string.ui_project_changed_draft_kept));
                }).show();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(RED);
        }
        void confirmDelete(Saved item){
            boolean current=a.current().key().equals(item.key);
            String effect=a.getString(R.string.ui_permanently_delete_the_local_save_and);
            if(current)effect+=a.getString(R.string.ui_draft_retained);
            AlertDialog dialog=StudioControls.dialog(a,StudioControls.RISK|StudioControls.LIBRARY).setTitle(a.getString(R.string.ui_delete_saved_project))
                .setMessage("「"+item.name+"」\n\n"+effect)
                .setNegativeButton(a.getString(R.string.ui_cancel),null)
                .setPositiveButton(a.getString(R.string.ui_delete),(d,i)->{
                    if(!rows.isAttachedToWindow())return;
                    if(a.deleteSaved(item.key)){
                        items.remove(item);
                        display();
                        a.hint(current?a.getString(R.string.ui_save_deleted_draft_kept):a.getString(R.string.ui_deleted)+item.name);
                    }else a.hint(a.getString(R.string.ui_delete_failed_refreshing));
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
            name.setContentDescription(a.getString(R.string.ui_open_project_prefix)+item.name);
            drag.bind(row,name,item.key,item.name,null);
            row.addView(name,ui.weight(true,1));
            row.addView(tags.button(item.key,item.name),ui.params(52,46));
            TextView more=ui.action(a.getString(R.string.ui_project_actions),INK,"more",v->options(v,item));
            more.setContentDescription(a.getString(R.string.ui_project_action_label)+item.name);
            more.setTooltipText(a.getString(R.string.ui_project_action_hint));
            row.addView(more,ui.params(44,46));
            rows.addView(row,ui.params(ui.match,56));
        }
    }
}
