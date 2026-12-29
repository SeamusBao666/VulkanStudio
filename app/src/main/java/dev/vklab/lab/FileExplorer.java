package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.*;
import android.graphics.*;
import android.text.InputType;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import java.io.IOException;
import java.util.*;
import java.util.function.Function;
import static dev.vklab.lab.StudioUi.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Local project tree. Neither the editor nor its undo buffer is used for binary resources. */
final class FileExplorer {
    private static final int TREE=0xff121925;
    private final StudioActivity a;
    private final StudioUi ui;
    final FrameLayout panel;
    private final LinearLayout drawer;
    private final ListView scroll;
    private record Row(String path,int depth){}
    private final ArrayList<Row> visibleRows=new ArrayList<>();
    private final BaseAdapter adapter=new BaseAdapter(){
        public int getCount(){return visibleRows.size();}
        public Row getItem(int position){return visibleRows.get(position);}
        public long getItemId(int position){return position;}
        public int getViewTypeCount(){return 3;}
        // A protected row must never be recycled as a public control or vice versa.
        public int getItemViewType(int position){
            String path=getItem(position).path();
            return path==null?2:privatePath(path)?1:0;
        }
        public View getView(int position,View recycled,ViewGroup parent){
            Row item=getItem(position);
            if(item.path()==null){
                TextView empty=recycled instanceof TextView t?t:ui.label(a.getString(R.string.ui_empty_folder),11,MUTED,false);
                ui.pad(empty,22+item.depth()*8,0,0,0);
                empty.setLayoutParams(new AbsListView.LayoutParams(ui.match,ui.dp(29)));
                return empty;
            }
            var row=recycled instanceof TreeRow r?r:new TreeRow();
            row.bind(item);
            return row;
        }
    };
    private final TextView add,root;
    private final Set<String> expanded=new HashSet<>();
    final AssetImport importer;
    private AudioPreview audio;
    private AlertDialog audioDialog;
    org.json.JSONObject audioStatus(){
        return audio==null?Protocol.obj("state","closed"):audio.status();
    }
    void audio(String target,String path,int ms)throws IOException{
        if(target.equals("close")){closeAudio();return;}
        if(!path.isEmpty()){
            if(!Project.audioFile(path)||!project.files.containsKey(path))throw new IOException(a.getString(R.string.ui_select_an_audio_asset));
            details(path);
        }
        if(audio==null)throw new IOException(a.getString(R.string.ui_choose_audio_to_preview));
        audio.control(target,ms);
    }
    void tree(boolean expand){
        if(expand)expanded.addAll(project.folders);
        else{expanded.clear();focus="";}
        render();
    }
    void pauseAudio(){if(audio!=null)audio.pause();}
    void closeAudio(){
        if(audio!=null){audio.close();audio=null;}
        if(audioDialog!=null){audioDialog.dismiss();audioDialog=null;}
    }
    private Project project;
    private String focus="",active=Project.ENTRY;
    private boolean open;

    FileExplorer(StudioActivity activity,StudioUi views){
        a=activity;ui=views;
        importer=new AssetImport(a,this);
        // Overlay the editor without changing its text layout, cursor or scroll position.
        panel=new FrameLayout(a);
        panel.setBackgroundColor(0x66000000);
        panel.setOnClickListener(v->close());
        panel.setVisibility(View.GONE);
        drawer=ui.box(true,TREE);
        drawer.setClickable(true);
        drawer.setElevation(ui.dp(8));
        panel.addView(drawer,new FrameLayout.LayoutParams(ui.dp(300),ui.match,Gravity.START|Gravity.BOTTOM));
        LinearLayout head=ui.box(false,0xff192233);
        TextView fold=ui.action(a.getString(R.string.ui_file_tree),INK,"left",v->close());
        fold.setContentDescription(a.getString(R.string.ui_close_files));
        fold.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        head.addView(fold,ui.weight(true,1));
        add=button(a.getString(R.string.ui_new_or_import),"plus",MINT,v->addMenu(focus));
        head.addView(add,ui.params(40,41));
        head.addView(button(a.getString(R.string.ui_file_actions),"more",MUTED,v->actions()),ui.params(36,41));
        drawer.addView(head,ui.params(ui.match,41));
        root=ui.action("",MUTED,"project",v->{focus="";render();});
        root.setTextSize(12);root.setGravity(Gravity.CENTER_VERTICAL);
        root.setOnLongClickListener(v->{addMenu("");return true;});
        drawer.addView(root,ui.params(ui.match,36));
        scroll=new ListView(a);
        scroll.setDivider(null);
        scroll.setDividerHeight(0);
        scroll.setSelector(android.R.color.transparent);
        scroll.setAdapter(adapter);
        drawer.addView(scroll,ui.weight(false,1));
        ui.workspace.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            if(r-l!=or-ol||b-t!=ob-ot)resize();
        });
    }

    private ImageView icon(String name,int color,int size){
        ImageView icon=new ImageView(a);
        StudioGlyph drawable=new StudioGlyph(name,color);
        int side=ui.dp(size);
        drawable.setBounds(0,0,side,side);
        icon.setImageDrawable(drawable);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int inset=Math.max(0,(36-size)/2);
        ui.pad(icon,inset,0,inset,0);
        return icon;
    }
    private TextView button(String label,String name,int color,View.OnClickListener action){
        TextView t=ui.action(label,color,"",action);
        t.setText("");t.setTooltipText(label);
        StudioGlyph g=new StudioGlyph(name,color);g.setBounds(0,0,ui.dp(19),ui.dp(19));
        t.setCompoundDrawables(g,null,null,null);
        ui.pad(t,name.equals("plus")?10:8,0,0,0);
        return t;
    }
    static String leaf(String path){return path.substring(path.lastIndexOf('/')+1);}
    static String parent(String path){int i=path.lastIndexOf('/');return i<0?"":path.substring(0,i);}
    static String join(String folder,String leaf){return folder.isEmpty()?leaf:folder+"/"+leaf;}
    static String ext(String path){return path.substring(path.lastIndexOf('.')+1).toLowerCase(Locale.ROOT);}
    private static boolean inside(String path,String dir){return path.startsWith(dir+"/");}
    private void reveal(String folder){
        focus=folder;
        for(String f=folder;!f.isEmpty();f=parent(f))expanded.add(f);
    }
    boolean visible(){return open;}
    void toggle(){
        if(open){close();return;}
        open=true;
        panel.setVisibility(View.VISIBLE);
        drawer.animate().cancel();
        drawer.setTranslationX(-ui.dp(40));
        drawer.setTranslationY(ui.dp(24));
        drawer.setAlpha(0f);
        drawer.animate().translationX(0).translationY(0).alpha(1).setDuration(160).start();
        reveal(parent(active));resize();render();
        scrollTo(active);
    }
    void close(){
        open=false;
        panel.setVisibility(View.GONE);
    }
    void reset(){
        close();expanded.clear();focus="";active=Project.ENTRY;
        importer.cancel();visibleRows.clear();adapter.notifyDataSetChanged();scroll.setSelection(0);
    }
    void resize(){
        if(!open)return;
        int w=ui.workspace.getWidth(),h=ui.workspace.getHeight();
        var params=(FrameLayout.LayoutParams)drawer.getLayoutParams();
        int width=Math.min(ui.dp(320),Math.round(w*.82f));
        int margin=h>ui.dp(220)?ui.dp(41):0;
        if(width>0&&(params.width!=width||params.topMargin!=margin)){
            params.width=width;params.topMargin=margin;
            drawer.setLayoutParams(params);
        }
    }
    private Set<String> privateFolders=Set.of();
    private boolean privatePath(String path){return Project.document(path)||privateFolders.contains(path);}
    void bind(Project p){
        project=p;
        privateFolders=p.documentFolders();
        expanded.retainAll(p.folders);
        if(!p.folders.contains(focus))focus="";
        add.setVisibility(p.onDevice()?View.VISIBLE:View.GONE);
        root.setText(p.name);
        root.setContentDescription(a.getString(R.string.ui_root)+p.name);
    }
    void updateChanges(){
        if(open)render();
    }
    void highlight(String file){
        active=file;
        if(open){reveal(parent(active));render();scrollTo(active);}
    }
    void showFolder(String path){
        if(!open)toggle();
        reveal(path);render();scrollTo(path);
    }
    private void scrollTo(String path){
        for(int i=0;i<visibleRows.size();i++){
            if(!path.equals(visibleRows.get(i).path()))continue;
            int position=i;
            scroll.post(()->{
                if(!open||position>=visibleRows.size()||!path.equals(visibleRows.get(position).path()))return;
                View item=scroll.getChildAt(position-scroll.getFirstVisiblePosition());
                if(item==null||item.getTop()<0||item.getBottom()>scroll.getHeight())
                    scroll.setSelectionFromTop(position,ui.dp(39));
            });
            break;
        }
    }
    private void render(){
        if(project==null||!open)return;
        root.setText(StudioActivity.mark(project.name,a.unsaved()));
        root.setTextColor(focus.isEmpty()?MINT:MUTED);
        visibleRows.clear();
        Map<String,List<String>> children=new HashMap<>();
        for(String d:project.folders)children.computeIfAbsent(parent(d),k->new ArrayList<>()).add(d);
        for(String f:project.files.keySet())children.computeIfAbsent(parent(f),k->new ArrayList<>()).add(f);
        branch(children,"",0);
        adapter.notifyDataSetChanged();
    }
    private void branch(Map<String,List<String>> children,String folder,int depth){
        List<String> paths=children.get(folder);
        if(paths==null){visibleRows.add(new Row(null,depth));return;}
        paths.sort(Comparator.comparing((String f)->!project.folders.contains(f))
            .thenComparing(f->!f.equals(Project.ENTRY)).thenComparing(String.CASE_INSENSITIVE_ORDER));
        for(String path:paths){
            visibleRows.add(new Row(path,depth));
            if(project.folders.contains(path)&&expanded.contains(path))branch(children,path,depth+1);
        }
    }
    private final class TreeRow extends LinearLayout{
        private final ImageView arrow,glyph;
        private final TextView label,opts;
        TreeRow(){
            super(a);
            setLayoutParams(new AbsListView.LayoutParams(ui.match,ui.dp(39)));
            arrow=mark("right",MUTED,14);
            glyph=mark("code",INK,16);
            addView(arrow,ui.params(14,ui.match));
            addView(glyph,ui.params(20,ui.match));
            label=ui.label("",12.5f,INK,false);
            label.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            ui.pad(label,5,0,2,0);
            addView(label,ui.weight(true,1));
            opts=button(a.getString(R.string.ui_manage),"more",MUTED,v->manage());
            ui.pad(opts,3,0,0,0);
            addView(opts,ui.params(25,ui.match));
            setOnClickListener(v->{
                String path=(String)getTag();
                if(project.folders.contains(path)){
                    if(expanded.remove(path))focus=parent(path);else reveal(path);
                    render();
                }else{
                    a.hideKeyboard();a.select(path);
                    if(!Project.binaryFile(path)){
                        close();
                        if(!a.controls.clicking()&&!a.operator.active()&&a.changedFile(path)&&
                                a.operator.preview().has(path)&&path.equals(a.activePath()))a.showFileDiff(false);
                    }
                }
            });
            setOnLongClickListener(v->{manage();return true;});
        }
        private void manage(){
            String path=(String)getTag();
            options(path,project.folders.contains(path));
        }
        void bind(Row item){
            String path=item.path();
            boolean folderRow=project.folders.contains(path);
            boolean current=path.equals(active),selected=folderRow&&path.equals(focus);
            boolean down=expanded.contains(path);
            // A recycled control may have the same truncated label as a different path.
            if(getTag()!=null&&!path.equals(getTag()))a.controls.clear();
            setTag(path);
            if(privatePath(path))a.controls.protect(this);
            setBackground(ui.touch(current?0xff263752:selected?0xff1c3438:TREE,0));
            ui.pad(this,4+item.depth()*8,0,4,0);
            String icon=folderRow?"project":Project.modelFile(path)?"model":Project.imageFile(path)?"pic":
                Project.audioFile(path)?"audio":path.matches(".*[.](vert|comp|frag)")?"samples":"code";
            int tint=switch(icon){
                case "project"->0xffffce80;
                case "pic"->MINT;
                case "audio"->0xffffac79;
                case "model"->0xffe2a6f8;
                case "samples"->LILAC;
                default->0xff7ebdff;
            };
            arrow.setVisibility(folderRow?VISIBLE:INVISIBLE);
            if(folderRow)arrow.setImageDrawable(new StudioGlyph(down?"down":"right",MUTED));
            glyph.setImageDrawable(new StudioGlyph(icon,tint));
            label.setText(a.fileLabel(path,false));
            label.setTextColor(current?0xffbdd5ff:selected?MINT:INK);
            label.setTypeface(Typeface.DEFAULT,current||selected?Typeface.BOLD:Typeface.NORMAL);
            setContentDescription((folderRow?(down?a.getString(R.string.ui_collapse):a.getString(R.string.ui_expand)):a.getString(R.string.ui_open_project_prefix))+a.fileLabel(path,true));
            opts.setVisibility(selected||current?VISIBLE:GONE);
            opts.setContentDescription(a.getString(R.string.ui_manage)+path);
            opts.setTooltipText(opts.getContentDescription());
        }
    }
    private ImageView mark(String name,int color,int size){
        ImageView v=icon(name,color,size);ui.pad(v,2,0,2,0);return v;
    }
    private void actions(){
        a.controlMenu(a.getString(R.string.ui_file_tree),List.of(a.getString(R.string.ui_import_project),a.getString(R.string.ui_share_current_project),a.getString(R.string.ui_expand_all),a.getString(R.string.ui_collapse_all),a.getString(R.string.ui_find_and_replace),a.getString(R.string.ui_file_io_menu)),i->{
            switch(i){
                case 0 -> a.pick();
                case 1 -> a.share(a.current().copy(),true);
                case 2 -> tree(true);
                case 3 -> tree(false);
                case 4 -> {close();a.findText();}
                case 5 -> a.runFiles.show();
            }
        });
    }
    private void fileMenu(String path,String title,List<String> items,java.util.function.Consumer<Integer> action){
        if(privatePath(path))a.menu(title,items,action);
        else a.controlMenu(title,items,action);
    }
    private void addMenu(String dir){
        if(!project.onDevice())return;
        fileMenu(dir,dir.isEmpty()?a.getString(R.string.ui_add_to_root):a.getString(R.string.ui_add_to)+dir,
            List.of(a.getString(R.string.ui_import_files),a.getString(R.string.ui_new_folder),a.getString(R.string.ui_new_source_file_or_shader),a.getString(R.string.skill_document),a.getString(R.string.skill_create),a.getString(R.string.skill_manage)),i->{
                if(i==0)importer.pick(dir,null);
                else if(i==4)a.skillPanel.create();
                else if(i==5)a.skillPanel.manage();
                else create(dir,i==1,i==3);
            });
    }
    void options(String path,boolean folder){
        if(!project.onDevice()||path.equals(Project.ENTRY)){
            a.controlMenu(path,List.of(a.getString(R.string.ui_open_action),a.getString(R.string.ui_file_info)),i->{if(i==0)a.select(path);else details(path);});
            return;
        }
        var menu=new ArrayList<String>();
        if(folder)menu.add(a.getString(R.string.ui_new_or_import_here));
        else menu.add(a.getString(R.string.ui_file_info));
        menu.add(a.getString(R.string.ui_rename_or_move));menu.add(a.getString(R.string.ui_delete_action));
        fileMenu(path,path,menu,i->{
            switch(i){
                case 0 -> {if(folder)addMenu(path);else details(path);}
                case 1 -> rename(path,folder);
                case 2 -> remove(path,folder);
            }
        });
    }
    private void prompt(String title,String initial,Function<String,String> apply){
        Project target=project;
        EditText text=new EditText(a);
        text.setSingleLine();text.setTextSize(15);
        text.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS|
                          InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        text.setText(initial);text.setSelection(initial.lastIndexOf('/')+1,initial.length());
        AlertDialog d=ui.editDialog(title,text,text,a.getString(R.string.ui_use_to_separate_folders_from_the))
            .setNegativeButton(a.getString(R.string.ui_cancel),null).setPositiveButton(a.getString(R.string.ui_ok),null).create();
        d.setOnShowListener(ignored->d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(target!=project){d.dismiss();return;}
            String error=apply.apply(text.getText().toString().trim());
            if(error!=null)text.setError(error);else d.dismiss();
        }));
        if(privatePath(initial))ui.showPrivateEditor(d);else ui.showEditor(d);
        text.requestFocus();
    }
    private boolean taken(String path){return project.folders.contains(path)||project.files.containsKey(path);}
    private void create(String dir,boolean folder,boolean document){
        prompt(document?a.getString(R.string.skill_document):folder?a.getString(R.string.ui_new_folder):a.getString(R.string.ui_new_source_file_or_shader),join(dir,folder?"assets":document?"README.md":"module.cpp"),path->{
            if(taken(path))return a.getString(R.string.ui_name_already_in_use);
            if(folder?!Project.folderName(path):!Project.deviceFileName(path)||Project.binaryFile(path))
                return folder?a.getString(R.string.ui_enter_a_valid_folder_name):a.getString(R.string.ui_use_a_file_extension_such_as);
            Project next=a.current().copy();
            if(folder)next.folders.add(path);else next.files.put(path,"");
            return apply(next,folder?active:path,path,folder);
        });
    }
    private void rename(String path,boolean folder){
        prompt(a.getString(R.string.ui_rename_move_title),path,to->{
            if(to.equals(path))return null;
            if(taken(to))return a.getString(R.string.ui_name_already_in_use);
            if(folder){
                if(!Project.folderName(to)||inside(to,path))return a.getString(R.string.ui_select_a_valid_destination);
            }else if(!Project.deviceFileName(to)||Project.binaryFile(path)!=Project.binaryFile(to)
                ||Project.binaryFile(path)&&!ext(path).equals(ext(to)))return a.getString(R.string.ui_enter_a_valid_path_keep_the);
            Project next=a.current().copy();
            if(folder){
                next.folders.remove(path);next.folders.add(to);
                for(String d:project.folders)if(inside(d,path)){
                    next.folders.remove(d);next.folders.add(to+d.substring(path.length()));
                }
            }
            for(String f:project.files.keySet())if(folder?inside(f,path):f.equals(path))
                next.files.put(to+f.substring(path.length()),next.files.remove(f));
            String show=(folder?inside(active,path):active.equals(path))?to+active.substring(path.length()):active;
            String error=apply(next,show,to,folder);
            if(error==null)a.hint(a.getString(R.string.ui_moved_update_paths_and_asset_names));
            return error;
        });
    }
    private void remove(String path,boolean folder){
        Project target=project;
        String message=folder?a.getString(R.string.ui_this_deletes_all_nested_files_and):a.getString(R.string.ui_remove_this_file_from_the_current);
        var builder=privatePath(path)?new AlertDialog.Builder(a):StudioControls.dialog(a,StudioControls.RISK);
        builder.setTitle(a.getString(R.string.ui_delete_file_prefix)+path+"？").setMessage(message)
            .setNegativeButton(a.getString(R.string.ui_cancel),null).setPositiveButton(a.getString(R.string.ui_delete),(d,i)->{
                if(target!=project)return;
                Project next=a.current().copy();
                if(folder)next.folders.removeIf(f->f.equals(path)||inside(f,path));
                next.files.keySet().removeIf(f->folder?inside(f,path):f.equals(path));
                a.modify(next,next.files.containsKey(active)?active:Project.ENTRY);
                reveal(parent(path));render();
            }).show();
    }
    String apply(Project next,String show,String item,boolean folder){
        try{next.check();}catch(IOException e){return e.getMessage();}
        if(!a.modify(next,show))return a.getString(R.string.ui_cannot_update_project);
        reveal(folder?item:parent(item));render();scrollTo(item);
        return null;
    }
    void details(String name){
        String source=project.files.get(name);
        if(source==null)return;
        boolean binary=project.onDevice()&&Project.binaryFile(name);
        long size;
        try{size=binary?ProjectStorage.size(source):source.getBytes(UTF_8).length;}
        catch(IOException e){a.hint(a.getString(R.string.ui_cannot_read_file));return;}
        String type=ext(name).toUpperCase(Locale.ROOT);
        String extra="";
        LinearLayout box=ui.box(true,PANEL);ui.pad(box,20,10,20,6);
        closeAudio();
        if(binary&&Project.audioFile(name))audio=new AudioPreview(a,ui,box,source);
        if(binary&&Project.imageFile(name)){
            BitmapFactory.Options bounds;
            Bitmap bmp;
            try{
                bounds=ProjectStorage.bounds(name,source);
                bmp=ProjectStorage.thumbnail(source,bounds,ui.dp(448));
            }catch(IOException e){a.hint(a.getString(R.string.ui_cannot_read_image));return;}
            if(bmp!=null){
                ImageView preview=new ImageView(a);preview.setImageBitmap(bmp);
                preview.setAdjustViewBounds(true);preview.setMaxHeight(ui.dp(176));
                preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
                box.addView(preview,ui.params(ui.match,ui.wrap));
                extra="   ·   "+bounds.outWidth+" × "+bounds.outHeight;
            }else extra=a.getString(R.string.ui_preview_unavailable);
        }else if(binary)extra=a.getString(R.string.ui_stored_as_raw_bytes);
        boolean library=Project.sharedLibrary(name);
        if(library){
            extra=" · Android "+name.split("/")[3];
            try{extra+="\nSHA-256 "+ProjectStorage.objectId(source,true).substring(1);}
            catch(IOException invalid){extra+=" · "+a.getString(R.string.ui_cannot_read_file);}
        }
        boolean runtimeAsset=binary&&!Project.document(name)&&!library;
        String symbol="studio::"+Project.assetSymbol(name);
        String info=type+"   ·   "+String.format(Locale.ROOT,"%,d",size)+" B"+extra+"\n"+name+
            (runtimeAsset?a.getString(R.string.ui_cpp_asset_name)+symbol:"");
        TextView body=ui.label(info,14,INK,false);
        body.setSingleLine(false);body.setTextIsSelectable(true);body.setLineSpacing(ui.dp(4),1);
        ui.pad(body,0,10,0,4);box.addView(body);
        ScrollView container=new ScrollView(a);container.addView(box);
        var d=privatePath(name)?new AlertDialog.Builder(a):StudioControls.dialog(a,StudioControls.NORMAL);
        d.setTitle(a.fileLabel(name,false)).setView(container).setNegativeButton(a.getString(R.string.ui_close),null);
        if(binary&&!library)d.setPositiveButton(a.getString(R.string.ui_replace_file),(dialog,i)->importer.pick(parent(name),name));
        if(runtimeAsset)d.setNeutralButton(a.getString(R.string.ui_copy_asset_name),(dialog,i)->a.getSystemService(ClipboardManager.class)
                .setPrimaryClip(ClipData.newPlainText("C++",symbol)));
        AudioPreview clip=audio;
        if(clip!=null)d.setOnDismissListener(dialog->{if(audio==clip)closeAudio();});
        var dialog=d.show();
        if(clip!=null)audioDialog=dialog;
    }
}
