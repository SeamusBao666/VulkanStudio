package dev.vklab.lab;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import java.io.*;
import java.util.concurrent.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** One foreground handoff to the authorized ADB shell. Never exposes a paired session. */
public final class AdbInvitation extends ContentProvider {
    // Accessed only on the main thread. A closed or inactive offer is never restored by this provider.
    private static McpSession owner;
    static void offer(McpSession assistant){owner=assistant;}
    static void revoke(McpSession assistant){if(owner==assistant)owner=null;}

    @Override public boolean onCreate(){return true;}
    @Override public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException{
        if(Binder.getCallingUid()!=android.os.Process.SHELL_UID||!"r".equals(mode)||
            !uri.toString().equals("content://"+getContext().getPackageName()+".adb/invitation"))
            throw new SecurityException("ADB only");
        FutureTask<String> read=new FutureTask<>(()->{
            String value=owner==null||owner.owner==null?null:owner.owner.adbInvitation();
            if(value!=null)owner=null;
            return value;
        });
        new Handler(Looper.getMainLooper()).post(read);
        String value;
        try{value=read.get(3,TimeUnit.SECONDS);}
        catch(Exception e){read.cancel(false);throw new FileNotFoundException("VicoFun busy");}
        if(value==null)throw new FileNotFoundException("Open an ADB invitation first");
        return openPipeHelper(uri,"application/json",null,value,(pipe,u,t,o,text)->{
            try(var stream=new ParcelFileDescriptor.AutoCloseOutputStream(pipe)){stream.write(text.getBytes(UTF_8));}
            catch(IOException ignored){}
        });
    }
    @Override public String getType(Uri uri){return null;}
    @Override public Cursor query(Uri uri,String[] columns,String where,String[] args,String order){return null;}
    @Override public Uri insert(Uri uri,ContentValues values){throw new UnsupportedOperationException();}
    @Override public int update(Uri uri,ContentValues values,String where,String[] args){throw new UnsupportedOperationException();}
    @Override public int delete(Uri uri,String where,String[] args){throw new UnsupportedOperationException();}
}
