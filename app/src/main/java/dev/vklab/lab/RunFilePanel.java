package dev.vklab.lab;

import android.app.*;
import android.content.*;
import android.net.Uri;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.IntConsumer;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Local-only UI. Its dialogs are deliberately outside the operator's control tree. */
final class RunFilePanel {
    static final int PICK=44, LOCATE=45;
    private Path lastBase;
    private Uri lastDocument;
    void saved(Path base,Uri uri){
        lastBase=base;
        lastDocument=uri;
    }
    private final StudioActivity a;
    private record Selection(Path base,Path source,String name,boolean tree){}
    private Selection pending;
    private RunDocuments transfer;
    RunFilePanel(StudioActivity a){this.a=a;}
    void cancel(){
        RunDirectory.clear(a);
        pending=null;
        if(transfer!=null)transfer.cancelled=true;
    }
    private boolean idle(){
        if(a.controls.clicking()||!a.foreground())return false;
        if(a.deviceActive()||transfer!=null||pending!=null){
            a.hint("请先结束运行或文件传输");return false;
        }
        return true;
    }
    private void menu(String title,List<String> labels,IntConsumer onSelect){
        new AlertDialog.Builder(a).setTitle(title).setItems(labels.toArray(String[]::new),
            (d,i)->{if(idle())onSelect.accept(i);}).setNegativeButton("关闭",null).show();
    }
    void show(){
        if(!idle())return;
        var project=a.current();
        Path base=RunFiles.base(a,project);
        var choices=new ArrayList<>(List.of("导入单文件到输入…","导入整目录到输入…",
                "输入 · 查看或移除副本","输出 · 保存、分享或清理","在系统文件管理中打开…"));
        if(base.equals(lastBase))choices.add("定位上次保存的位置…");
        menu("文件输入输出 · "+project.name,choices,i->{
            if(i<2)pick(new Selection(base,null,null,i==1));
            else if(i<4)browse(base,base.resolve(i==2?"input":"runs"),i==2);
            else if(i==4)locations(base);
            else locate(lastDocument,false);
        });
    }
    private void locations(Path base){
        new Thread(()->{
            var dirs=new ArrayList<Path>();
            var labels=new ArrayList<String>();
            Path input=base.resolve("input"),runs=base.resolve("runs");
            try{
                RunFiles.safe(input);RunFiles.safe(runs);
                if(Files.isDirectory(input,NOFOLLOW_LINKS)){
                    dirs.add(input);labels.add("输入副本");
                }
                if(Files.isDirectory(runs,NOFOLLOW_LINKS))try(var paths=Files.list(runs)){
                    for(Path run:paths.sorted(Comparator.reverseOrder()).toList()){
                        Path path=run.resolve("output");
                        if(!Files.isDirectory(path,NOFOLLOW_LINKS))continue;
                        RunFiles.safe(path);
                        dirs.add(path);labels.add("输出 · "+run.getFileName());
                    }
                }
            }catch(IOException error){a.runOnUiThread(()->a.hint("无法读取目录"));return;}
            a.runOnUiThread(()->{
                if(!idle()||!base.equals(RunFiles.base(a,a.current())))return;
                if(dirs.isEmpty()){a.hint("当前工程还没有输入或输出");return;}
                menu("系统文件管理 · 只读浏览",labels,i->openFolder(dirs.get(i),labels.get(i)));
            });
        },"Studio-Locations").start();
    }
    private void openFolder(Path folder,String label){
        locate(RunDirectory.show(a,folder,label),true);
    }
    void locate(Uri uri,boolean directory){
        if(uri==null)return;
        if(directory){
            var view=new Intent(Intent.ACTION_VIEW).setDataAndType(uri,android.provider.DocumentsContract.Document.MIME_TYPE_DIR);
            for(var app:a.getPackageManager().queryIntentActivities(view,android.content.pm.PackageManager.MATCH_SYSTEM_ONLY)){
                String pkg=app.activityInfo.packageName;
                if(a.getPackageManager().checkPermission("android.permission.MANAGE_DOCUMENTS",pkg)!=android.content.pm.PackageManager.PERMISSION_GRANTED)continue;
                try{a.startActivity(view.setPackage(pkg));return;}
                catch(RuntimeException ignored){}
            }
        }
        // Android also accepts a document as the initial location and shows its parent.
        try{a.startActivityForResult(RunDocuments.picker(false,false,"*/*",null)
            .putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI,uri),LOCATE);}
        catch(RuntimeException missing){a.hint("此设备没有可用的系统文件管理器");}
    }
    private void browse(Path base,Path dir,boolean input){
        new Thread(()->list(base,dir,input),"Runtime-list").start();
    }
    private void list(Path base,Path dir,boolean input){
        Path root=base.resolve(input?"input":"runs");
        boolean top=root.equals(dir);
        boolean run=!input&&!top&&dir.getParent().getParent().equals(root);
        var rows=new ArrayList<Path>();
        var labels=new ArrayList<String>();
        var actions=new ArrayList<Runnable>();
        if(!top||(input&&Files.isDirectory(dir,NOFOLLOW_LINKS))){
            labels.add("在系统文件管理中打开");
            actions.add(()->openFolder(dir,run?"输出 · "+dir.getParent().getFileName():top?"输入副本":dir.getFileName().toString()));
        }
        if(!top){
            labels.add("‹  上一级");
            actions.add(()->browse(base,run?root:dir.getParent(),input));
            if(!input)exports(base,dir,run?dir.getParent().getFileName().toString():dir.getFileName().toString(),labels,actions);
            if(run||input&&dir.getParent().equals(root)){
                labels.add(input?"移除这份输入副本…":"删除本次输出…");
                actions.add(()->remove(run?dir.getParent():dir));
            }
        }
        try{
            RunFiles.safe(dir);
            if(Files.exists(dir,NOFOLLOW_LINKS))try(var children=Files.newDirectoryStream(dir)){
                for(Path child:children)rows.add(child);
            }
            rows.sort(top&&!input?Comparator.reverseOrder():Comparator.naturalOrder());
            for(Path child:rows){
                RunFiles.safe(child);
                String name=RunFiles.name(child.getFileName().toString());
                if(top&&!input){
                    Path output=child.resolve("output");
                    if(!Files.isDirectory(output,NOFOLLOW_LINKS))continue;
                    labels.add(name+(Files.isRegularFile(child.resolve("complete"),NOFOLLOW_LINKS)?"":" · 可能不完整"));
                    actions.add(()->browse(base,output,false));
                }else if(Files.isDirectory(child,NOFOLLOW_LINKS)){
                    labels.add(name+"/");
                    actions.add(()->browse(base,child,input));
                }else{
                    String label=name+"    "+child.toFile().length()+" B";
                    labels.add(label);
                    actions.add(()->{
                        var choices=new ArrayList<String>();
                        var ops=new ArrayList<Runnable>();
                        if(input&&top){choices.add("移除输入副本…");ops.add(()->remove(child));}
                        if(!input)exports(base,child,name,choices,ops);
                        choices.add("返回目录");ops.add(()->browse(base,dir,input));
                        menu(label,choices,i->ops.get(i).run());
                    });
                }
            }
        }catch(Exception e){a.runOnUiThread(()->a.hint("读取失败 · "+e.getMessage()));return;}
        a.runOnUiThread(()->{
            if(a.isFinishing()||a.isDestroyed()||!idle()||!base.equals(RunFiles.base(a,a.current())))return;
            if(labels.isEmpty()){a.hint(input?"还没有导入输入文件":"还没有输出");return;}
            menu(top?input?"输入 · 仅授权运行可读":"输出 · 最新在前":dir.getFileName().toString(),labels,i->actions.get(i).run());
        });
    }
    private void remove(Path path){
        new AlertDialog.Builder(a).setTitle("删除应用内副本？").setMessage(path.getFileName()+"\n不会删除外部文件。")
            .setNegativeButton("取消",null).setPositiveButton("删除",(d,i)->{
                if(idle())work("正在删除",io->{RunFiles.safe(path);RunFiles.erase(path);return null;},"已删除","");
            }).show();
    }
    private void exports(Path base,Path source,String name,List<String> labels,List<Runnable> actions){
        boolean tree=Files.isDirectory(source,NOFOLLOW_LINKS);
        labels.add(tree?"保存整个目录到…":"保存文件到…");
        actions.add(()->pick(new Selection(base,source,name,tree)));
        labels.add(tree?"分享整个目录为 ZIP…":"分享文件…");
        actions.add(()->{
            String file=name+(tree?".zip":"");
            String mime=RunDocuments.mime(file);
            work("正在准备分享",io->{
                Uri uri=ShareProvider.create(a,file,out->io.share(source,out));
                return Intent.createChooser(ShareProvider.send(uri,file,mime,null),"分享 "+file);
            },"","分享失败");
        });
    }
    private void pick(Selection selection){
        Intent intent=RunDocuments.picker(selection.tree,false,selection.source==null?"*/*":RunDocuments.mime(selection.name),
                selection.source==null?null:selection.name);
        RunDirectory.clear(a);
        pending=selection;
        try{a.startActivityForResult(intent,PICK);}
        catch(ActivityNotFoundException e){pending=null;a.hint("未找到系统文件选择器");}
    }
    void receive(Uri uri){
        var item=pending;
        pending=null;
        if(uri==null||item==null)return;
        if(!"content".equals(uri.getScheme())||!RunFiles.base(a,a.current()).equals(item.base)||a.deviceActive()){
            a.hint("选择无效或工程状态已变化");return;
        }
        boolean read=item.source==null;
        work(read?"正在导入副本":"正在保存",io->{
            if(read)io.importOne(item.base,uri,item.tree);
            else if(item.tree)io.saveTree(item.source,uri,item.name);
            else io.save(item.source,uri);
            if(!read&&!io.cancelled)a.runOnUiThread(()->saved(item.base,uri));
            return null;
        },read?"已导入 · 手动运行时可授权读取":"已保存 · "+item.name,
            read?"未导入":"未完成，目标可能有部分文件");
    }
    private interface Job {Intent run(RunDocuments io)throws Exception;}
    private void work(String title,Job job,String message,String failure){
        var io=transfer=new RunDocuments(a.getContentResolver());
        var dialog=new AlertDialog.Builder(a).setTitle(title).setCancelable(false);
        if(!failure.isEmpty())dialog.setNegativeButton("取消",(d,i)->io.cancelled=true);
        var visible=dialog.show();
        new Thread(()->{
            Intent share=null;
            String status=message;
            try{share=job.run(io);}
            catch(Exception e){status=failure+" · "+e.getMessage();}
            Intent result=share;
            String text=status;
            a.runOnUiThread(()->{
                transfer=null;
                if(a.isDestroyed()||a.isFinishing())return;
                visible.dismiss();
                if(result==null)a.hint(text);
                else if(a.foreground()&&!io.cancelled)try{a.startActivity(result);}
                    catch(ActivityNotFoundException e){a.hint("没有可用的分享应用");}
            });
        },"Runtime-documents").start();
    }
}
