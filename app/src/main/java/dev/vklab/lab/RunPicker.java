package dev.vklab.lab;

import android.content.*;
import android.net.Uri;
import android.os.*;
import android.system.ErrnoException;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import static android.system.OsConstants.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** One foreground run, one outstanding SAF request. No URI crosses the project boundary. */
final class RunPicker {
    static final int FILE=6, FILES=7, FOLDER=8, SAVE=9, SAVE_FOLDER=10, POLL=11;
    interface Launcher {
        boolean open(Intent intent);
        default void saved(Uri uri){}
    }
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ContentResolver resolver;
    private final Launcher launcher;
    private final Path picked;
    private final Object disk=new Object();
    private int ticket,operation,error;
    private Path source;
    private byte[] result;
    private boolean closed,waiting;
    private RunDocuments transfer;

    RunPicker(ContentResolver resolver,Path picked,Launcher launcher){
        this.resolver=resolver;
        this.picked=picked;
        this.launcher=launcher;
    }
    synchronized int start(int op,String mime,Path output)throws ErrnoException{
        if(closed)throw new ErrnoException("closed",EACCES);
        if(operation!=0)throw new ErrnoException("picker",EBUSY);
        if((op==FILE||op==FILES)&&!mime.matches("(\\*|[a-zA-Z0-9.+_-]{1,80})/(\\*|[a-zA-Z0-9.+_-]{1,120})"))
            throw new ErrnoException("mime",EINVAL);
        int id=++ticket;
        operation=op;
        source=output;
        error=EAGAIN;
        waiting=true;
        main.post(()->launch(id,mime));
        return id;
    }
    private void launch(int id,String mime){
        synchronized(this){if(closed||ticket!=id||!waiting)return;}
        String name=source==null?null:source.getFileName().toString();
        try{
            Intent intent=RunDocuments.picker(operation==FOLDER||operation==SAVE_FOLDER,operation==FILES,
                name==null?mime:RunDocuments.mime(name),name);
            if(!launcher.open(intent))finish(EACCES,null);
        }catch(ActivityNotFoundException e){finish(ENOSYS,null);}
        catch(RuntimeException e){finish(EIO,null);}
    }
    // Called only after the Activity matched the current task and request code.
    synchronized void receive(Intent data){
        if(closed||!waiting)return;
        waiting=false;
        if(data==null){finish(ECANCELED,null);return;}
        var uris=new ArrayList<Uri>();
        try{
            ClipData clip=data.getClipData();
            if(clip!=null){
                if(clip.getItemCount()>RunFiles.MAX_ENTRIES){finish(E2BIG,null);return;}
                for(int i=0;i<clip.getItemCount();i++)uris.add(clip.getItemAt(i).getUri());
            }else uris.add(data.getData());
            if(uris.isEmpty()||(operation!=FILES&&uris.size()!=1)){finish(EINVAL,null);return;}
            for(Uri uri:uris)if(uri==null||!"content".equals(uri.getScheme())||uri.getAuthority()==null){
                finish(EINVAL,null);return;
            }
        }catch(RuntimeException malformed){finish(EINVAL,null);return;}
        var io=transfer=new RunDocuments(resolver);
        new Thread(()->{
            synchronized(disk){
                if(io.cancelled)return;
                try{
                    Path selected=null;
                    if(operation==SAVE)io.save(source,uris.get(0));
                    else if(operation==SAVE_FOLDER)io.saveTree(source,uris.get(0),source.getFileName().toString());
                    else selected=io.pick(picked.resolve(Integer.toString(ticket)),uris,operation==FOLDER,operation==FILES);
                    if(selected==null&&!io.cancelled)main.post(()->launcher.saved(uris.get(0)));
                    finish(0,selected);
                }catch(FileAlreadyExistsException conflict){finish(EEXIST,null);}
                catch(SecurityException denied){finish(EACCES,null);}
                catch(IOException|RuntimeException failure){finish(io.cancelled?ECANCELED:EIO,null);}
            }
        },"Studio-Document").start();
    }
    private synchronized void finish(int status,Path selected){
        waiting=false;
        transfer=null;
        error=status;
        result=selected==null?new byte[0]:("picked/"+picked.relativize(selected)).getBytes(UTF_8);
    }
    synchronized void poll(int id,Parcel reply)throws ErrnoException{
        if(closed||operation==0||ticket!=id)throw new ErrnoException("ticket",EINVAL);
        if(error==EAGAIN)throw new ErrnoException("pending",EAGAIN);
        operation=0;
        source=null;
        if(error!=0)throw new ErrnoException("document",error);
        reply.writeLong(result.length);
        reply.writeByteArray(result);
    }
    synchronized void close(){
        closed=true;
        if(transfer!=null)transfer.cancelled=true;
    }
    // Cleanup runs off the UI thread, after a provider write or read has unwound.
    void clean()throws IOException{
        synchronized(disk){RunFiles.erase(picked.getParent());}
    }
}
