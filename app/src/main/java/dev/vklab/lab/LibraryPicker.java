package dev.vklab.lab;

import android.content.*;
import android.net.Uri;
import android.os.CancellationSignal;
import java.io.*;
import java.util.function.BiConsumer;

/** A one-shot SAF grant belongs to the editor. Only a manually launched file picker
 * survives the foreground transition. No persisted URI, user paths, or Agent lease. */
final class LibraryPicker {
    static final int PICK=73;
    private final StudioActivity a;
    private Project waiting;
    private Uri selected;
    private Thread worker;
    private CancellationSignal signal;

    LibraryPicker(StudioActivity activity){a=activity;}
    void open(Project base){
        waiting=base;selected=null;
        try{a.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_LOCAL_ONLY,true).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),PICK);}
        catch(ActivityNotFoundException e){clear();a.hint(a.getString(R.string.ui_no_file_picker));}
    }
    void receive(Uri uri){
        if(waiting==null)return;
        if(uri==null||!"content".equals(uri.getScheme())){clear();return;}
        selected=uri;
        resume();
    }
    void resume(){
        if(!a.foreground()||selected==null||waiting==null)return;
        var base=waiting;
        var uri=selected;
        clear();
        if(a.operator.active()||AiRequestService.busy()||a.controls.clicking()||!a.unchanged(base)){
            a.hint(a.getString(R.string.lib_changed));return;
        }
        a.libraries.local(base,uri);
    }
    void read(Uri uri,BiConsumer<LibraryArchive,String> done){
        load(token->{
            try(var fd=a.getContentResolver().openAssetFileDescriptor(uri,"r",token)){
                if(fd==null)throw new FileNotFoundException();
                if(fd.getLength()>LibraryArchive.PACKED_LIMIT)throw new IOException("library_too_large");
                try(InputStream in=fd.createInputStream()){return LibraryArchive.read(in);}
            }
        },done);
    }
    interface Local<T>{T read(CancellationSignal token)throws IOException;}
    <T> void load(Local<T> action,BiConsumer<T,String> done){
        CancellationSignal token=signal=new CancellationSignal();
        worker=new Thread(()->{
            T result=null;
            String problem="invalid_zip";
            try{result=action.read(token);}
            catch(IOException invalid){
                // Never surface a provider error containing a private path.
                String code=invalid.getMessage();
                if(code!=null&&code.matches("[a-z_]{1,48}( · [a-zA-Z0-9_./+ -]{1,220})?"))problem=code;
            }catch(RuntimeException invalid){/* missing permission or cancelled provider */}
            T value=result;
            String why=problem;
            a.runOnUiThread(()->{
                if(signal!=token||token.isCanceled())return;
                signal=null;worker=null;
                done.accept(value,why);
            });
        },"Studio-local-library");
        worker.start();
    }
    void cancel(){
        if(worker!=null)worker.interrupt();
        if(signal!=null)signal.cancel();
        worker=null;signal=null;
    }
    void clear(){cancel();waiting=null;selected=null;}
}
