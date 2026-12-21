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
        catch(ActivityNotFoundException e){cancel();a.hint("未找到文件选择器");}
    }
    void receive(Intent data){
        Request request=pending;cancel();
        if(data==null||request==null||a.current()!=request.project)return;
        List<Uri> selected=new ArrayList<>();
        ClipData clip=data.getClipData();
        if(clip!=null){
            if(clip.getItemCount()>Project.MAX_FILES){a.hint("工程最多 "+Project.MAX_FILES+" 个文件");return;}
            for(int i=0;i<clip.getItemCount();i++)selected.add(clip.getItemAt(i).getUri());
        }else selected.add(data.getData());
        if(selected.isEmpty()||request.replace!=null&&selected.size()!=1){a.hint("请选择一个文件");return;}
        Project snapshot=request.project.copy();
        new Thread(()->{
            try(var batch=new ProjectStorage.Batch()){
                var imported=read(selected,request,batch);
                for(String path:imported.keySet())if(request.replace==null&&snapshot.files.containsKey(path))
                    throw new IOException("已存在同名文件 · "+path+"，可在文件信息中替换资源");
                snapshot.files.putAll(imported);
                snapshot.check(batch);
                batch.publish(snapshot);
                a.runOnUiThread(()->{
                    if(a.isDestroyed()||a.isFinishing()||request.project!=a.current())return;
                    Project next=a.current().copy();
                    for(var e:imported.entrySet()){
                        if(request.replace==null&&next.files.containsKey(e.getKey())){
                            a.hint("已存在同名文件 · "+e.getKey()+"，可在文件信息中替换资源");return;
                        }
                    }
                    next.files.putAll(imported);
                    String first=imported.keySet().iterator().next();
                    String error=tree.apply(next,a.activePath(),first,false);
                    if(error!=null)a.hint(error);
                    else a.hint(request.replace!=null?"文件已替换":"已导入 "+imported.size()+" 个文件");
                });
            }catch(Exception e){a.runOnUiThread(()->a.hint("导入失败 · "+e.getMessage()));}
        },"Import-Documents").start();
    }
    private Map<String,String> read(List<Uri> selected,Request request,ProjectStorage.Batch batch)throws IOException{
        ContentResolver resolver=a.getContentResolver();
        Map<String,String> files=new LinkedHashMap<>();
        long remaining=ProjectStorage.available();
        int sourceLeft=Protocol.LIMIT;
        for(Uri uri:selected){
            if(uri==null||!"content".equals(uri.getScheme()))throw new IOException("需要授权的本地文件");
            String name=null;
            try(Cursor c=resolver.query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){
                if(c!=null&&c.moveToFirst())name=c.getString(0);
            }
            if(name==null||name.isEmpty()||name.contains("/")||name.contains("\\"))
                throw new IOException("请选择有效的文件名");
            String path=FileExplorer.join(request.folder,name);
            if(request.replace!=null){
                String before=FileExplorer.ext(request.replace),after=FileExplorer.ext(name);
                if(!before.equals(after)&&!(Project.imageFile(request.replace)&&before.startsWith("jp")
                    &&(after.equals("jpeg")||after.equals("jpg"))))throw new IOException("请选择同格式文件");
                path=request.replace;
            }
            if(!Project.deviceFileName(path))throw new IOException("文件名或格式不支持 · "+name);
            if(files.containsKey(path))throw new IOException("选择了同名文件 · "+name);
            try(InputStream in=resolver.openInputStream(uri)){
                if(in==null)throw new IOException("无法读取 "+name);
                if(Project.binaryFile(path)){
                    String value=ProjectStorage.read(in,remaining,batch);
                    remaining-=ProjectStorage.size(value,batch);
                    files.put(path,value);
                }else{
                    byte[] data=in.readNBytes(sourceLeft+1);
                    if((sourceLeft-=data.length)<0)throw new IOException("源码超过 16 MiB · "+name);
                    files.put(path,Project.text(data));
                }
            }
        }
        return files;
    }
}
