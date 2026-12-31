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
    boolean transferring(){return transfer!=null||pending!=null;}
    private boolean idle(){
        if(a.controls.clicking()||!a.foreground())return false;
        if(a.deviceActive()||transfer!=null||pending!=null){
            a.hint(a.getString(R.string.ui_wait_for_the_run_or_transfer));return false;
        }
        return true;
    }
    private void menu(String title,List<String> labels,IntConsumer onSelect){
        new AlertDialog.Builder(a).setTitle(title).setItems(labels.toArray(String[]::new),
            (d,i)->{if(idle())onSelect.accept(i);}).setNegativeButton(a.getString(R.string.ui_close),null).show();
    }
    void show(){
        if(!idle())return;
        var project=a.current();
        Path base=RunFiles.base(a,project);
        var choices=new ArrayList<>(List.of(a.getString(R.string.ui_import_file_into_input),a.getString(R.string.ui_import_folder_into_input),
                a.getString(R.string.ui_input_view_or_remove_copies),a.getString(R.string.ui_output_save_share_or_delete),a.getString(R.string.ui_open_in_system_file_manager)));
        if(base.equals(lastBase))choices.add(a.getString(R.string.ui_locate_last_export));
        menu(a.getString(R.string.ui_file_io_title)+project.name,choices,i->{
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
                    dirs.add(input);labels.add(a.getString(R.string.ui_input_copies));
                }
                if(Files.isDirectory(runs,NOFOLLOW_LINKS))try(var paths=Files.list(runs)){
                    for(Path run:paths.sorted(Comparator.reverseOrder()).toList()){
                        Path path=run.resolve("output");
                        if(!Files.isDirectory(path,NOFOLLOW_LINKS))continue;
                        RunFiles.safe(path);
                        dirs.add(path);labels.add(a.getString(R.string.ui_output)+run.getFileName());
                    }
                }
            }catch(IOException error){a.runOnUiThread(()->a.hint(a.getString(R.string.ui_cannot_read_folder)));return;}
            a.runOnUiThread(()->{
                if(!idle()||!base.equals(RunFiles.base(a,a.current())))return;
                if(dirs.isEmpty()){a.hint(a.getString(R.string.ui_this_project_has_no_input_or));return;}
                menu(a.getString(R.string.ui_system_files_read_only),labels,i->openFolder(dirs.get(i),labels.get(i)));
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
        catch(RuntimeException missing){a.hint(a.getString(R.string.ui_no_system_file_manager_available));}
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
            labels.add(a.getString(R.string.ui_open_file_manager_action));
            actions.add(()->openFolder(dir,run?a.getString(R.string.ui_output)+dir.getParent().getFileName():top?a.getString(R.string.ui_input_copies):dir.getFileName().toString()));
        }
        if(!top){
            labels.add(a.getString(R.string.ui_up));
            actions.add(()->browse(base,run?root:dir.getParent(),input));
            if(!input)exports(base,dir,run?dir.getParent().getFileName().toString():dir.getFileName().toString(),labels,actions);
            if(run||input&&dir.getParent().equals(root)){
                labels.add(input?a.getString(R.string.ui_remove_input_copy):a.getString(R.string.ui_delete_this_output));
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
                    labels.add(name+(Files.isRegularFile(child.resolve("complete"),NOFOLLOW_LINKS)?"":a.getString(R.string.ui_possibly_incomplete)));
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
                        if(input&&top){choices.add(a.getString(R.string.ui_remove_input_action));ops.add(()->remove(child));}
                        if(!input)exports(base,child,name,choices,ops);
                        choices.add(a.getString(R.string.ui_back_to_folder));ops.add(()->browse(base,dir,input));
                        menu(label,choices,i->ops.get(i).run());
                    });
                }
            }
        }catch(Exception e){a.runOnUiThread(()->a.hint(a.getString(R.string.ui_read_failed)+e.getMessage()));return;}
        a.runOnUiThread(()->{
            if(a.isFinishing()||a.isDestroyed()||!idle()||!base.equals(RunFiles.base(a,a.current())))return;
            if(labels.isEmpty()){a.hint(input?a.getString(R.string.ui_no_input_files_yet):a.getString(R.string.ui_no_output_yet));return;}
            menu(top?input?a.getString(R.string.ui_input_authorized_runs_only):a.getString(R.string.ui_output_newest_first):dir.getFileName().toString(),labels,i->actions.get(i).run());
        });
    }
    private void remove(Path path){
        new AlertDialog.Builder(a).setTitle(a.getString(R.string.ui_delete_the_in_app_copy)).setMessage(path.getFileName()+a.getString(R.string.ui_nexternal_files_will_stay_intact))
            .setNegativeButton(a.getString(R.string.ui_cancel),null).setPositiveButton(a.getString(R.string.ui_delete),(d,i)->{
                if(idle())work(a.getString(R.string.ui_deleting),io->{RunFiles.safe(path);RunFiles.erase(path);return null;},a.getString(R.string.ui_deleted_status),"");
            }).show();
    }
    private void exports(Path base,Path source,String name,List<String> labels,List<Runnable> actions){
        boolean tree=Files.isDirectory(source,NOFOLLOW_LINKS);
        labels.add(tree?a.getString(R.string.ui_save_folder_to):a.getString(R.string.ui_save_file_to));
        actions.add(()->pick(new Selection(base,source,name,tree)));
        labels.add(tree?a.getString(R.string.ui_share_folder_as_zip):a.getString(R.string.ui_share_file));
        actions.add(()->{
            String file=name+(tree?".zip":"");
            String mime=RunDocuments.mime(file);
            work(a.getString(R.string.ui_preparing_to_share),io->{
                Uri uri=ShareProvider.create(a,file,out->io.share(source,out));
                return Intent.createChooser(ShareProvider.send(uri,file,mime,null),a.getString(R.string.ui_share)+file);
            },"",a.getString(R.string.ui_share_failed));
        });
    }
    private void pick(Selection selection){
        Intent intent=RunDocuments.picker(selection.tree,false,selection.source==null?"*/*":RunDocuments.mime(selection.name),
                selection.source==null?null:selection.name);
        RunDirectory.clear(a);
        pending=selection;
        try{a.startActivityForResult(intent,PICK);}
        catch(ActivityNotFoundException e){pending=null;a.hint(a.getString(R.string.ui_no_system_file_picker));}
    }
    void receive(Uri uri){
        var item=pending;
        pending=null;
        if(uri==null||item==null)return;
        if(!"content".equals(uri.getScheme())||!RunFiles.base(a,a.current()).equals(item.base)||a.deviceActive()){
            a.hint(a.getString(R.string.ui_invalid_selection_or_project_changed));return;
        }
        boolean read=item.source==null;
        work(read?a.getString(R.string.ui_importing_copy):a.getString(R.string.ui_saving),io->{
            if(read)io.importOne(item.base,uri,item.tree);
            else if(item.tree)io.saveTree(item.source,uri,item.name);
            else io.save(item.source,uri);
            if(!read&&!io.cancelled)a.runOnUiThread(()->saved(item.base,uri));
            return null;
        },read?a.getString(R.string.ui_imported_allow_access_on_manual_run):a.getString(R.string.ui_saved)+item.name,
            read?a.getString(R.string.ui_import_failed):a.getString(R.string.ui_incomplete_some_files_may_have_been));
    }
    private interface Job {Intent run(RunDocuments io)throws Exception;}
    private void work(String title,Job job,String message,String failure){
        a.resetRunConfirmation();
        var io=transfer=new RunDocuments(a.getContentResolver());
        var dialog=new AlertDialog.Builder(a).setTitle(title).setCancelable(false);
        if(!failure.isEmpty())dialog.setNegativeButton(a.getString(R.string.ui_cancel),(d,i)->io.cancelled=true);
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
                    catch(ActivityNotFoundException e){a.hint(a.getString(R.string.ui_no_sharing_app_available));}
            });
        },"Runtime-documents").start();
    }
}
