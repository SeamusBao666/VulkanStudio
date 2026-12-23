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
    private final LinearLayout drawer,rows;
    private final ScrollView scroll;
    private final TextView add,root;
    private final Set<String> expanded=new HashSet<>();
    final AssetImport importer;
    private AudioPreview audio;
    private AlertDialog audioDialog;
    void audio(String target,String path,int ms)throws IOException{
        if(target.equals("close")){closeAudio();return;}
        if(!path.isEmpty()){
            if(!Project.audioFile(path)||!project.files.containsKey(path))throw new IOException("请选择音频资源");
            details(path);
        }
        if(audio==null)throw new IOException("请指定要试听的音频");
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
        TextView fold=ui.action("文件",INK,"left",v->close());
        fold.setContentDescription("收起文件栏");
        fold.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        head.addView(fold,ui.weight(true,1));
        add=button("新建或导入","plus",MINT,v->addMenu(focus));
        head.addView(add,ui.params(40,41));
        head.addView(button("文件操作","more",MUTED,v->actions()),ui.params(36,41));
        drawer.addView(head,ui.params(ui.match,41));
        root=ui.action("",MUTED,"project",v->{focus="";render();});
        root.setTextSize(12);root.setGravity(Gravity.CENTER_VERTICAL);
        root.setOnLongClickListener(v->{addMenu("");return true;});
        drawer.addView(root,ui.params(ui.match,36));
        scroll=new ScrollView(a);
        rows=ui.box(true,TREE);
        scroll.addView(rows,new ScrollView.LayoutParams(ui.match,ui.wrap));
        drawer.addView(scroll,ui.weight(false,1));
        ui.workspace.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            if(r-l!=or-ol||b-t!=ob-ot)resize();
        });
    }

    private ImageView icon(String name,int color,int size){
        ImageView icon=new ImageView(a);
        Glyph drawable=new Glyph(name,color);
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
        Glyph g=new Glyph(name,color);g.setBounds(0,0,ui.dp(19),ui.dp(19));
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
        importer.cancel();rows.removeAllViews();scroll.scrollTo(0,0);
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
    void bind(Project p){
        project=p;
        expanded.retainAll(p.folders);
        if(!p.folders.contains(focus))focus="";
        add.setVisibility(p.onDevice()?View.VISIBLE:View.GONE);
        root.setText(p.name);
        root.setContentDescription("根目录 "+p.name);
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
        scroll.post(()->{
            View item=rows.findViewWithTag(path);
            if(item!=null&&(item.getTop()<scroll.getScrollY()||item.getBottom()>scroll.getScrollY()+scroll.getHeight()))
                scroll.scrollTo(0,Math.max(0,item.getTop()-ui.dp(40)));
        });
    }
    private void render(){
        if(project==null||!open)return;
        root.setText(StudioActivity.mark(project.name,a.unsaved()));
        root.setTextColor(focus.isEmpty()?MINT:MUTED);
        rows.removeAllViews();
        Map<String,List<String>> children=new HashMap<>();
        for(String d:project.folders)children.computeIfAbsent(parent(d),k->new ArrayList<>()).add(d);
        for(String f:project.files.keySet())children.computeIfAbsent(parent(f),k->new ArrayList<>()).add(f);
        branch(children,"",0);
    }
    private void branch(Map<String,List<String>> children,String folder,int depth){
        List<String> paths=children.get(folder);
        if(paths==null){
            TextView empty=ui.label("空文件夹",11,MUTED,false);
            ui.pad(empty,22+depth*8,0,0,0);
            rows.addView(empty,ui.params(ui.match,29));return;
        }
        paths.sort(Comparator.comparing((String f)->!project.folders.contains(f))
            .thenComparing(f->!f.equals(Project.ENTRY)).thenComparing(String.CASE_INSENSITIVE_ORDER));
        for(String path:paths){
            boolean folderRow=project.folders.contains(path);
            boolean current=path.equals(active),selected=folderRow&&path.equals(focus);
            boolean down=expanded.contains(path);
            LinearLayout row=ui.box(false,TREE);
            row.setTag(path);
            row.setBackground(ui.touch(current?0xff263752:selected?0xff1c3438:TREE,0));
            row.setSelected(current||selected);
            ui.pad(row,4+depth*8,0,4,0);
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
            if(folderRow)row.addView(mark(down?"down":"right",MUTED,14),ui.params(14,ui.match));
            else row.addView(new Space(a),ui.params(14,ui.match));
            row.addView(mark(icon,tint,16),ui.params(20,ui.match));
            TextView label=ui.label(a.fileLabel(path,false),12.5f,current?0xffbdd5ff:selected?MINT:INK,current||selected);
            label.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            ui.pad(label,5,0,2,0);row.addView(label,ui.weight(true,1));
            row.setContentDescription((folderRow?(down?"折叠 ":"展开 "):"打开 ")+a.fileLabel(path,true));
            row.setOnClickListener(v->{
                if(folderRow){
                    if(down){expanded.remove(path);focus=parent(path);}else reveal(path);
                    render();
                }else{
                    a.hideKeyboard();a.select(path);
                    if(!Project.binaryFile(path))close();
                }
            });
            row.setOnLongClickListener(v->{options(path,folderRow);return true;});
            if(selected||current){
                TextView opts=button("管理 "+path,"more",MUTED,v->options(path,folderRow));
                ui.pad(opts,3,0,0,0);row.addView(opts,ui.params(25,ui.match));
            }
            rows.addView(row,ui.params(ui.match,39));
            if(folderRow&&down)branch(children,path,depth+1);
        }
    }
    private ImageView mark(String name,int color,int size){
        ImageView v=icon(name,color,size);ui.pad(v,2,0,2,0);return v;
    }
    private void actions(){
        a.controlMenu("文件",List.of("导入完整工程…","分享当前工程…","全部展开","全部折叠","查找与替换","运行文件 · 输入与输出…"),i->{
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
    private void addMenu(String dir){
        if(!project.onDevice())return;
        a.controlMenu(dir.isEmpty()?"添加到根目录":"添加到 "+dir,
            List.of("导入文件…","新建文件夹","新建源文件或着色器"),i->{
                if(i==0)importer.pick(dir,null);
                else create(dir,i==1);
            });
    }
    void options(String path,boolean folder){
        if(!project.onDevice()||path.equals(Project.ENTRY)){
            a.controlMenu(path,List.of("打开","文件信息"),i->{if(i==0)a.select(path);else details(path);});
            return;
        }
        var menu=new ArrayList<String>();
        if(folder)menu.add("在此新建或导入…");
        else menu.add("文件信息");
        menu.add("重命名或移动…");menu.add("删除…");
        a.controlMenu(path,menu,i->{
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
        AlertDialog d=ui.editDialog(title,text,text,"路径从工程根目录开始，用 / 分层")
            .setNegativeButton("取消",null).setPositiveButton("确定",null).create();
        d.setOnShowListener(ignored->d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(target!=project){d.dismiss();return;}
            String error=apply.apply(text.getText().toString().trim());
            if(error!=null)text.setError(error);else d.dismiss();
        }));
        ui.showEditor(d);text.requestFocus();
    }
    private boolean taken(String path){return project.folders.contains(path)||project.files.containsKey(path);}
    private void create(String dir,boolean folder){
        prompt(folder?"新建文件夹":"新建源文件或着色器",join(dir,folder?"assets":"module.cpp"),path->{
            if(taken(path))return "已存在同名条目";
            if(folder?!Project.folderName(path):!Project.deviceFileName(path)||Project.binaryFile(path))
                return folder?"请输入有效目录名":"使用 .cpp、.hpp、.vert 等文件名";
            Project next=a.current().copy();
            if(folder)next.folders.add(path);else next.files.put(path,"");
            return apply(next,folder?active:path,path,folder);
        });
    }
    private void rename(String path,boolean folder){
        prompt("重命名或移动",path,to->{
            if(to.equals(path))return null;
            if(taken(to))return "已存在同名条目";
            if(folder){
                if(!Project.folderName(to)||inside(to,path))return "请选择有效的目标目录";
            }else if(!Project.deviceFileName(to)||Project.binaryFile(path)!=Project.binaryFile(to)
                ||Project.binaryFile(path)&&!ext(path).equals(ext(to)))return "请输入有效路径，资源文件须保留原后缀";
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
            if(error==null)a.hint("已移动，请同步更新源码里的路径和资源名");
            return error;
        });
    }
    private void remove(String path,boolean folder){
        Project target=project;
        String message=folder?"将同时删除其中的文件和子文件夹。":"将从当前工程移除此文件。";
        StudioControls.dialog(a,StudioControls.RISK).setTitle("删除 "+path+"？").setMessage(message)
            .setNegativeButton("取消",null).setPositiveButton("删除",(d,i)->{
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
        if(!a.modify(next,show))return "未能更新工程";
        reveal(folder?item:parent(item));render();scrollTo(item);
        return null;
    }
    void details(String name){
        String source=project.files.get(name);
        if(source==null)return;
        boolean binary=project.onDevice()&&Project.binaryFile(name);
        long size;
        try{size=binary?ProjectStorage.size(source):source.getBytes(UTF_8).length;}
        catch(IOException e){a.hint("无法读取文件");return;}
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
            }catch(IOException e){a.hint("无法读取图片");return;}
            if(bmp!=null){
                ImageView preview=new ImageView(a);preview.setImageBitmap(bmp);
                preview.setAdjustViewBounds(true);preview.setMaxHeight(ui.dp(176));
                preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
                box.addView(preview,ui.params(ui.match,ui.wrap));
                extra="   ·   "+bounds.outWidth+" × "+bounds.outHeight;
            }else extra="\n暂不支持预览";
        }else if(binary)extra="\n按原始字节保存，可在 C++ 中读取。";
        String symbol="studio::"+Project.assetSymbol(name);
        String info=type+"   ·   "+String.format(Locale.ROOT,"%,d",size)+" B"+extra+"\n"+name+
            (binary?"\n\nC++ 资源名\n"+symbol:"");
        TextView body=ui.label(info,14,INK,false);
        body.setSingleLine(false);body.setTextIsSelectable(true);body.setLineSpacing(ui.dp(4),1);
        ui.pad(body,0,10,0,4);box.addView(body);
        ScrollView container=new ScrollView(a);container.addView(box);
        AlertDialog.Builder d=StudioControls.dialog(a,StudioControls.NORMAL).setTitle(a.fileLabel(name,false)).setView(container).setNegativeButton("关闭",null);
        if(binary)d.setPositiveButton("替换文件",(dialog,i)->importer.pick(parent(name),name))
            .setNeutralButton("复制资源名",(dialog,i)->a.getSystemService(ClipboardManager.class)
                .setPrimaryClip(ClipData.newPlainText("C++",symbol)));
        AudioPreview clip=audio;
        if(clip!=null)d.setOnDismissListener(dialog->{if(audio==clip)closeAudio();});
        var dialog=d.show();
        if(clip!=null)audioDialog=dialog;
    }
}
