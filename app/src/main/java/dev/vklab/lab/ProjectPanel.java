package dev.vklab.lab;

import android.app.AlertDialog;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ImageSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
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
    private void addAction(LinearLayout row,TextView button,String icon,int background){
        // Center the icon and label together, including when Discard is hidden.
        var glyph=new StudioGlyph(icon,button.getCurrentTextColor());
        glyph.setBounds(0,0,ui.dp(16),ui.dp(16));
        var label=new SpannableString("\uFFFC\u2009"+button.getText());
        label.setSpan(new ImageSpan(glyph,ImageSpan.ALIGN_CENTER),0,1,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        button.setText(label);
        button.setIncludeFontPadding(false);
        button.setBackground(ui.touch(background,9));
        button.setHorizontallyScrolling(false);
        button.setAutoSizeTextTypeUniformWithConfiguration(ui.dp(10),ui.dp(13),1,android.util.TypedValue.COMPLEX_UNIT_PX);
        // Reserve proportionally more room for the longer localized names.
        var slot=ui.weight(true,android.text.Layout.getDesiredWidth(label,button.getPaint()));
        if(row.getChildCount()>0)slot.setMarginStart(ui.dp(3));
        row.addView(button,slot);
    }
    private RadioGroup choices(LinearLayout body,int title,int selected,int... labels){
        body.addView(ui.label(a.getString(title),14,MINT,true),ui.params(ui.match,36));
        var group=new RadioGroup(a);
        for(int i=0;i<labels.length;i++){
            var item=new RadioButton(a);
            item.setId(View.generateViewId());
            item.setText(labels[i]);
            item.setTextColor(INK);
            item.setMinHeight(ui.dp(44));
            group.addView(item);
            if(i==selected)group.check(item.getId());
        }
        body.addView(group);
        return group;
    }
    private int selection(RadioGroup group){
        return group.indexOfChild(group.findViewById(group.getCheckedRadioButtonId()));
    }
    private CheckBox toggle(LinearLayout body,int label,boolean checked){
        var item=new CheckBox(a);
        item.setText(label);
        item.setTextColor(INK);
        item.setChecked(checked);
        item.setMinHeight(ui.dp(44));
        body.addView(item);
        return item;
    }
    private void windowSettings(){
        Project target=a.current();
        var initial=target.window;
        var scroll=new ScrollView(a);
        var body=ui.box(true,0);
        ui.pad(body,22,10,18,12);
        scroll.addView(body);
        var help=ui.label(a.getString(R.string.window_help),13,MUTED,false);
        help.setSingleLine(false);
        help.setEllipsize(null);
        body.addView(help);
        var dir=choices(body,R.string.window_orientation,initial.orientation(),R.string.window_system,
            R.string.window_sensor,R.string.window_landscape,R.string.window_portrait,R.string.window_locked);
        var mode=choices(body,R.string.window_display,initial.display(),R.string.window_normal,
            R.string.window_edge,R.string.window_immersive);
        var safe=toggle(body,R.string.window_cutout,initial.avoidCutout());
        var awake=toggle(body,R.string.window_awake,initial.keepScreenOn());
        StudioControls.dialog(a,StudioControls.NORMAL).setTitle(a.getString(R.string.window_title)).setView(scroll)
            .setNegativeButton(a.getString(R.string.ui_cancel),null)
            .setPositiveButton(a.getString(R.string.ui_apply),(d,i)->{
                if(target.window.equals(initial))a.configureWindow(target,new WindowSettings(selection(dir),
                    selection(mode),safe.isChecked(),awake.isChecked()));
            }).show();
    }
    private String describe(boolean onDevice,int count){
        return (onDevice?"C++17":a.getString(R.string.ui_legacy_source))+"  ·  "+
            a.getResources().getQuantityString(R.plurals.file_count,count,count);
    }

    View page(){
        LinearLayout page=ui.box(true,PANEL);
        ui.pad(page,12,0,12,0);
        page.setFocusableInTouchMode(true);
        page.setDescendantFocusability(ViewGroup.FOCUS_BEFORE_DESCENDANTS);
        SavedList saved=new SavedList();
        LinearLayout head=ui.box(false,PANEL);
        head.addView(saved.searchBar(),new LinearLayout.LayoutParams(0,ui.dp(38),1));
        head.addView(button(a.getString(R.string.ui_import_project_action),"",LILAC,a::pick),ui.params(60,44));
        TextView create=button(a.getString(R.string.ui_new),"",0xff0e2a26,a::newProject);
        create.setBackground(ui.touch(MINT,9));
        head.addView(create,ui.params(79,35));
        page.addView(head,ui.params(ui.match,48));

        LinearLayout cover=ui.box(true,PANEL);
        LinearLayout content=ui.box(true,PANEL);
        page.addView(saved.drag,ui.weight(false,1));
        Project active=a.current().copy();
        LinearLayout current=ui.box(true,0);
        current.setBackground(ui.round(0xff202e40,12));
        ui.pad(current,10,6,10,6);
        LinearLayout meta=ui.box(false,0);
        meta.addView(saved.state,new LinearLayout.LayoutParams(ui.wrap,ui.match,1));
        if(active.onDevice()){
            var settings=button(a.getString(R.string.window_settings),"",MINT,this::windowSettings);
            settings.setTextSize(13);
            meta.addView(settings,ui.params(56,32));
            var libraries=button(a.getString(R.string.lib_button),"",MINT,a.libraries::show);
            libraries.setTextSize(13);
            libraries.setSingleLine(false);libraries.setMaxLines(2);libraries.setIncludeFontPadding(false);
            a.controls.protect(libraries);
            meta.addView(libraries,new LinearLayout.LayoutParams(ui.dp(72),ui.dp(32),1));
            var apk=button("APK","",MINT,a.apkExport::show);
            apk.setTextSize(13);
            apk.setContentDescription(a.getString(R.string.apk_export));
            apk.setTooltipText(a.getString(R.string.apk_export));
            a.controls.protect(apk);
            meta.addView(apk,ui.params(44,32));
            var skills=button("Skills","",MINT,a.skillPanel::manage);
            skills.setTextSize(13);
            a.controls.protect(skills);
            meta.addView(skills,ui.params(48,32));
        }
        current.addView(meta,ui.params(ui.match,34));
        var nameRow=ui.box(false,0);
        nameRow.addView(saved.editingName,ui.weight(true,1));
        nameRow.addView(ui.label(describe(active.onDevice(),active.files.size()),12,MUTED,false),ui.params(ui.wrap,22));
        current.addView(nameRow,ui.params(ui.match,42));
        LinearLayout actions=ui.box(false,0);
        var save=button(a.getString(R.string.ui_save),"",INK,()->{a.save();saved.refresh();});
        a.controls.saveButton(save);
        addAction(actions,save,"save",0xff344762);
        addAction(actions,button(a.getString(R.string.ui_save_as),"",INK,()->a.named(null)),"copy",0xff344762);
        var rename=button(a.getString(R.string.ui_rename),"",INK,()->a.renameDialog(active.name));
        rename.setContentDescription(a.getString(R.string.rename_project));
        a.controls.library(rename);
        addAction(actions,rename,"compose",0xff344762);
        addAction(actions,button(a.getString(R.string.ui_share_button),"",MINT,()->a.share(active,true)),"share",0xff23454b);
        addAction(actions,saved.discard,"discard",0xff49323f);
        current.addView(actions,ui.params(ui.match,40));
        cover.addView(current,ui.params(ui.match,ui.wrap));
        LinearLayout section=ui.box(false,PANEL);
        ui.pad(section,5,4,0,0);
        section.addView(saved.heading,ui.weight(true,1));
        if(a.getFileStreamPath("before.json").isFile()){
            TextView restore=button(a.getString(R.string.ui_restore_previous),"",MUTED,a::restoreWorkspace);
            restore.setTextSize(12);
            a.controls.library(restore);
            section.addView(restore,ui.params(134,38));
        }
        content.addView(section,ui.params(ui.match,42));
        a.controls.library(saved.discard);
        saved.tags.mount(content,saved::display);
        saved.rows.setDividerHeight(0);
        saved.rows.addHeaderView(cover,null,false);
        saved.rows.addHeaderView(content,null,false);
        saved.rows.setAdapter(saved);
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
                cover.removeView(current);
                page.setOrientation(LinearLayout.HORIZONTAL);
                page.addView(column,0,ui.params(302,ui.match));
                left.addView(head,ui.params(ui.match,48));
                left.addView(current,ui.params(ui.match,ui.wrap));
            }else{
                left.removeAllViews();
                page.removeView(column);
                page.setOrientation(LinearLayout.VERTICAL);
                page.addView(head,0,ui.params(ui.match,48));
                cover.addView(current,0,ui.params(ui.match,ui.wrap));
            }
            saved.drag.setLayoutParams(ui.weight(side,1));
            page.post(page::requestLayout);
        });
        page.addOnAttachStateChangeListener(saved);
        return page;
    }

    // Keep only metadata between taps. A single saved file can contain several MiB of assets.
    private record Saved(String key,String name,String description){}
    private record Ranked(Saved saved,int number,String labels,String search){}
    private final class SavedList extends BaseAdapter implements View.OnAttachStateChangeListener {
        final TextView state=ui.label(a.getString(R.string.ui_current_edit),12,MINT,true);
        final TextView editingName=ui.label("",16,INK,true);
        final TextView discard=button(a.getString(R.string.ui_discard),"",RED,this::confirmDiscard);
        final TextView heading=ui.label(a.getString(R.string.ui_saved_projects),13,LILAC,true);
        final EditText filter=ui.librarySearch(R.string.project_search);
        final ListView rows=new ListView(a);
        final Tags tags=new Tags(a,ui,"projects");
        final LibraryOrder order=new LibraryOrder(a,LibraryOrder.PROJECTS);
        final DragSort drag=new DragSort(ui,rows,rows,order);
        final List<Ranked> tagged=new ArrayList<>(),results=new ArrayList<>();
        List<String> keys=List.of();
        Map<String,Saved> items;
        Thread reader;

        SavedList(){
            drag.reload=this::display;
            rows.setOnScrollListener(new AbsListView.OnScrollListener(){
                public void onScrollStateChanged(AbsListView view,int state){
                    if(state==SCROLL_STATE_TOUCH_SCROLL&&filter.hasFocus())a.hideKeyboard();
                }
                public void onScroll(AbsListView view,int first,int visible,int total){}
            });
        }
        View searchBar(){
            LinearLayout bar=ui.box(false,BG);
            bar.setBackground(ui.round(BG,9));
            a.controls.library(bar);
            filter.setTag("project-search");
            var icon=new StudioGlyph("search",MUTED);
            icon.setBounds(0,0,ui.dp(16),ui.dp(16));
            filter.setCompoundDrawables(icon,null,null,null);
            filter.setCompoundDrawablePadding(ui.dp(6));
            filter.setBackground(null);
            ui.pad(filter,9,0,3,0);
            bar.addView(filter,ui.weight(true,1));
            var clear=button("×","",MUTED,()->filter.setText(""));
            clear.setTextSize(20);
            clear.setContentDescription(a.getString(R.string.project_search_clear));
            clear.setVisibility(View.GONE);
            bar.addView(clear,ui.params(36,ui.match));
            filter.addTextChangedListener(new TextWatcher(){
                public void beforeTextChanged(CharSequence s,int start,int count,int after){}
                public void onTextChanged(CharSequence s,int start,int before,int count){}
                public void afterTextChanged(Editable e){
                    clear.setVisibility(e.length()==0?View.GONE:View.VISIBLE);
                    applyFilter();
                    // Skip the current draft card to show matches above the keyboard.
                    rows.setSelection(e.toString().isBlank()?0:rows.getHeight()<ui.dp(145)?2:1);
                }
            });
            return bar;
        }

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
                    Project.Summary p=Project.summary(a,key);
                    if(p!=null)result.put(key,new Saved(key,p.name(),describe(p.onDevice(),p.fileCount())));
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
            keys=items==null?List.of():order.arrange(items.keySet());
            tagged.clear();
            for(int i=0;i<keys.size();i++){
                String key=keys.get(i);
                if(!tags.matches(key))continue;
                Saved saved=items.get(key);
                String labels=tags.display(key);
                tagged.add(new Ranked(saved,i+1,labels,LibraryOrder.searchKey(saved.name,labels)));
            }
            applyFilter();
        }
        private void applyFilter(){
            String query=LibraryOrder.query(filter.getText().toString());
            results.clear();
            var visible=new ArrayList<String>();
            for(Ranked row:tagged)if(row.search.contains(query)){
                results.add(row);
                visible.add(row.saved.key);
            }
            drag.items(keys,visible);
            String count=results.size()==keys.size()?String.valueOf(keys.size()):results.size()+"/"+keys.size();
            heading.setText(items==null?a.getString(R.string.ui_saved_projects):a.getString(R.string.saved_project_count,count));
            notifyDataSetChanged();
        }
        @Override public int getCount(){return Math.max(1,results.size());}
        @Override public Ranked getItem(int i){return results.isEmpty()?null:results.get(i);}
        @Override public long getItemId(int i){return i;}
        @Override public boolean areAllItemsEnabled(){return false;}
        @Override public boolean isEnabled(int i){return !results.isEmpty();}
        @Override public View getView(int i,View recycled,ViewGroup parent){
            Ranked row=getItem(i);
            if(row!=null){
                ProjectRow view=recycled instanceof ProjectRow existing?existing:new ProjectRow();
                view.bind(row);
                return view;
            }
            int message=items==null?R.string.ui_loading_projects:items.isEmpty()?R.string.ui_saved_projects_will_appear_here:
                filter.getText().toString().isBlank()?R.string.ui_no_matches_tap_all_to_clear:R.string.project_no_matches;
            TextView empty=ui.label(a.getString(message),13,MUTED,false);
            ui.pad(empty,5,8,0,8);
            empty.setSingleLine(false);
            a.controls.library(empty);
            return empty;
        }
        void use(Saved item,boolean share){
            Project p=Project.load(a,item.key);
            if(p==null){a.hint(a.getString(R.string.ui_cannot_read_project)+item.name);refresh();return;}
            if(share)a.share(p,false);else a.openSaved(p,true);
        }
        void options(Saved item){
            a.controlMenu(item.name,List.of(a.getString(R.string.ui_share_project),a.getString(R.string.pin_project),
                a.getString(R.string.rename_project),a.getString(R.string.ui_save_as),a.getString(R.string.ui_delete_project)),StudioControls.LIBRARY,i->{
                if(i==0)use(item,true);
                else if(i==1)ProjectShortcuts.pin(a,item.key);
                else if(i==2)a.renameDialog(item.name);
                else if(i==3){
                    if(!rows.isAttachedToWindow())return;
                    Project saved=Project.load(a,item.key);
                    if(saved==null||!saved.name.equals(item.name)||!saved.key().equals(item.key)){
                        a.hint(a.getString(R.string.ui_cannot_read_project)+item.name);refresh();return;
                    }
                    a.saveAsSaved(saved,this::refresh);
                }else confirmDelete(item);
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
            if(a.controls.clicking()){a.controls.reject("删除存档请用 delete_saved 并核对存档名");return;}
            boolean current=a.current().key().equals(item.key);
            String effect=a.getString(R.string.ui_permanently_delete_the_local_save_and);
            if(current)effect+=a.getString(R.string.ui_draft_retained);
            boolean git=GitStore.exists(a,item.key);
            if(git)effect+="\n\n"+a.getString(R.string.git_delete);
            AlertDialog.Builder confirm=new AlertDialog.Builder(a);
            AlertDialog dialog=confirm.setTitle(a.getString(R.string.ui_delete_saved_project))
                .setMessage("「"+item.name+"」\n\n"+effect)
                .setNegativeButton(a.getString(R.string.ui_cancel),null)
                .setPositiveButton(a.getString(R.string.ui_delete),(d,i)->{
                    if(!rows.isAttachedToWindow())return;
                    if(a.deleteSaved(item.key,git)){
                        items.remove(item.key);
                        display();
                        a.hint(current?a.getString(R.string.ui_save_deleted_draft_kept):a.getString(R.string.ui_deleted)+item.name);
                    }else a.hint(a.getString(R.string.ui_delete_failed_refreshing));
                    refresh();
                }).show();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(RED);
        }
        private final class ProjectRow extends LinearLayout {
            final LinearLayout name=ui.box(false,PANEL);
            final TextView number=ui.label("",12,LILAC,true);
            final TextView title=ui.label("",15,INK,true);
            final TextView description=ui.label("",12,MUTED,false);
            final TextView tag,more;
            ProjectRow(){
                super(a);
                setGravity(Gravity.CENTER_VERTICAL);
                setLayoutParams(new AbsListView.LayoutParams(ui.match,ui.dp(56)));
                a.controls.library(this);
                name.setBackground(ui.touch(PANEL,9));
                number.setGravity(Gravity.CENTER);
                number.setTypeface(Typeface.MONOSPACE);
                name.addView(number,ui.params(ui.wrap,ui.match));
                var lines=ui.box(true,0);
                ui.pad(lines,5,5,6,5);
                lines.addView(title,ui.params(ui.match,25));
                lines.addView(description,ui.params(ui.match,21));
                name.addView(lines,ui.weight(true,1));
                addView(name,ui.weight(true,1));
                tag=tags.button();
                addView(tag,ui.params(52,46));
                more=ui.action(a.getString(R.string.ui_project_actions),INK,"more",null);
                more.setTooltipText(a.getString(R.string.ui_project_action_hint));
                addView(more,ui.params(44,46));
            }
            void bind(Ranked ranked){
                Saved item=ranked.saved;
                number.setMinWidth(ui.dp(Math.max(32,10+8*String.valueOf(keys.size()).length())));
                number.setText(String.format(Locale.ROOT,"%02d",ranked.number));
                title.setText(item.name);
                description.setText(ranked.labels.isEmpty()?item.description:ranked.labels);
                name.setOnClickListener(v->use(item,false));
                name.setContentDescription(a.getString(R.string.ui_open_project_prefix)+item.name);
                drag.bind(this,name,item.key,item.name,null);
                tags.bindButton(tag,item.key,item.name);
                more.setOnClickListener(v->options(item));
                more.setContentDescription(a.getString(R.string.ui_project_action_label)+item.name);
            }
        }
    }
}
