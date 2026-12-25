package dev.vklab.lab;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import java.io.*;
import java.util.*;

/** Read only user-selected documents. A failed multi-file import leaves the project unchanged. */
final class AssetImport {
    static final int PICK=3;
    private final StudioActivity a;
    private final FileExplorer tree;
    private record Request(Project project,String folder,String replace){}
    private Request pending;
    AssetImport(StudioActivity activity,FileExplorer explorer){a=activity;tree=explorer;}
    void cancel(){pending=null;}

    void pick(String folder,String replace){
        pending=new Request(a.current(),folder,replace);
        Intent pick=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(replace!=null&&Project.imageFile(replace)?"image/*":
                     replace!=null&&Project.audioFile(replace)?"audio/*":"*/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE,replace==null);
        try{a.startActivityForResult(pick,PICK);}
        catch(ActivityNotFoundException e){cancel();a.hint(a.getString(R.string.ui_no_file_picker));}
    }
    void receive(Intent data){
        Request request=pending;cancel();
        if(data==null||request==null||a.current()!=request.project)return;
        List<Uri> selected=new ArrayList<>();
        ClipData clip=data.getClipData();
        if(clip!=null){
            if(clip.getItemCount()>Project.MAX_FILES){a.hint(a.getString(R.string.ui_project_limit)+a.getResources().getQuantityString(R.plurals.file_count,Project.MAX_FILES,Project.MAX_FILES));return;}
            for(int i=0;i<clip.getItemCount();i++)selected.add(clip.getItemAt(i).getUri());
        }else selected.add(data.getData());
        if(selected.isEmpty()||request.replace!=null&&selected.size()!=1){a.hint(a.getString(R.string.ui_choose_a_file));return;}
        Project snapshot=request.project.copy();
        new Thread(()->{
            try(var batch=new ProjectStorage.Batch()){
                var imported=read(selected,request,batch);
                for(String path:imported.keySet())if(request.replace==null&&snapshot.files.containsKey(path))
                    throw new IOException(a.getString(R.string.ui_file_exists)+path+a.getString(R.string.ui_replace_it_in_file_info));
                snapshot.files.putAll(imported);
                snapshot.check(batch);
                batch.publish(snapshot);
                a.runOnUiThread(()->{
                    if(a.isDestroyed()||a.isFinishing()||request.project!=a.current())return;
                    Project next=a.current().copy();
                    for(var e:imported.entrySet()){
                        if(request.replace==null&&next.files.containsKey(e.getKey())){
                            a.hint(a.getString(R.string.ui_file_exists)+e.getKey()+a.getString(R.string.ui_replace_it_in_file_info));return;
                        }
                    }
                    next.files.putAll(imported);
                    String first=imported.keySet().iterator().next();
                    String error=tree.apply(next,a.activePath(),first,false);
                    if(error!=null)a.hint(error);
                    else a.hint(request.replace!=null?a.getString(R.string.ui_file_replaced):a.getString(R.string.ui_imported)+a.getResources().getQuantityString(R.plurals.file_count,imported.size(),imported.size()));
                });
            }catch(Exception e){a.runOnUiThread(()->a.hint(a.getString(R.string.ui_import_failure_prefix)+e.getMessage()));}
        },"Import-Documents").start();
    }
    private Map<String,String> read(List<Uri> selected,Request request,ProjectStorage.Batch batch)throws IOException{
        ContentResolver resolver=a.getContentResolver();
        Map<String,String> files=new LinkedHashMap<>();
        long remaining=ProjectStorage.available();
        int sourceLeft=Project.SOURCE_LIMIT;
        for(Uri uri:selected){
            if(uri==null||!"content".equals(uri.getScheme()))throw new IOException(a.getString(R.string.ui_local_file_requires_permission));
            String name=null;
            try(Cursor c=resolver.query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){
                if(c!=null&&c.moveToFirst())name=c.getString(0);
            }
            if(name==null||name.isEmpty()||name.contains("/")||name.contains("\\"))
                throw new IOException(a.getString(R.string.ui_choose_a_valid_file_name));
            String path=FileExplorer.join(request.folder,name);
            if(request.replace!=null){
                String before=FileExplorer.ext(request.replace),after=FileExplorer.ext(name);
                if(!before.equals(after)&&!(Project.imageFile(request.replace)&&before.startsWith("jp")
                    &&(after.equals("jpeg")||after.equals("jpg"))))throw new IOException(a.getString(R.string.ui_choose_a_file_of_the_same));
                path=request.replace;
            }
            if(!Project.deviceFileName(path))throw new IOException(a.getString(R.string.ui_unsupported_name_or_format)+name);
            if(files.containsKey(path))throw new IOException(a.getString(R.string.ui_duplicate_file)+name);
            try(InputStream in=resolver.openInputStream(uri)){
                if(in==null)throw new IOException(a.getString(R.string.ui_cannot_read)+name);
                if(Project.binaryFile(path)){
                    String value=ProjectStorage.read(in,remaining,batch);
                    remaining-=ProjectStorage.size(value,batch);
                    files.put(path,value);
                }else{
                    byte[] data=in.readNBytes(sourceLeft+1);
                    if((sourceLeft-=data.length)<0)throw new IOException(a.getString(R.string.ui_source_exceeds_budget,Project.SOURCE_LIMIT>>20,name));
                    files.put(path,Project.text(data));
                }
            }
        }
        return files;
    }
}
