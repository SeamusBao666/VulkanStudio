package dev.vklab.lab;

import android.content.Context;
import android.os.CancellationSignal;
import android.util.AtomicFile;
import java.io.*;
import java.util.Arrays;
import java.util.function.Consumer;
import static java.nio.charset.StandardCharsets.US_ASCII;

/** One biometric/device-credential protected record per provider on this installation.
 * No unattended decryption by native programs that share the graphics UID. */
final class ApiKeyStorage {
    private final StudioActivity activity;
    private CancellationSignal pending;
    ApiKeyStorage(StudioActivity a){activity=a;}
    private static AtomicFile file(Context a,ApiVendor vendor){
        return new AtomicFile(new File(a.getNoBackupFilesDir(),"api-"+vendor.name()+".sealed"));
    }
    static boolean saved(Context a,ApiVendor vendor){
        return vendor!=null&&file(a,vendor).getBaseFile().isFile();
    }
    private static String alias(ApiVendor vendor,int slot){
        return "dev.vklab.lab.api.v1."+vendor.name()+"."+slot;
    }
    private static byte[] record(AtomicFile file)throws IOException{
        try(var stream=file.openRead()){
            byte[] data=stream.readNBytes(1025);
            if(data.length<102||data.length>1024||data[0]!=2||(data[1]!=0&&data[1]!=1))throw new IOException();
            return data;
        }
    }
    private static void write(AtomicFile file,byte[] bytes)throws IOException{
        var stream=file.startWrite();
        try{
            stream.write(bytes);
            stream.getFD().sync();
            file.finishWrite(stream);
        }catch(IOException failure){file.failWrite(stream);throw failure;}
        if(!Arrays.equals(record(file),bytes))throw new IOException();
    }
    private static void forget(AtomicFile file,ApiVendor vendor)throws IOException{
        file.delete();
        if(file.getBaseFile().exists())throw new IOException();
        for(int slot=0;slot<2;slot++)SessionLock.forget(alias(vendor,slot));
    }
    boolean busy(){return pending!=null;}
    void cancel(){if(pending!=null){pending.cancel();pending=null;}}
    // null value + keep means unlock, null without keep means remove.
    void update(ApiVendor vendor,String value,boolean keep,java.util.function.BooleanSupplier valid,Consumer<String> result){
        if(busy()||!valid.getAsBoolean())return;
        var file=file(activity,vendor);
        try{
            if(value!=null){
                if(!keep||vendor.ready()||saved(activity,vendor))throw new IOException();
                ApiVendor.validate(value);
            }
            if(!keep){
                forget(file,vendor);
                vendor.configure(null);result.accept(null);return;
            }
            boolean unlocking=value==null;
            byte[] old=saved(activity,vendor)?record(file):null;
            if(unlocking&&old==null)throw new IOException();
            ChatGptAuth.protectProcess();
            // Honor either slot of an older record. Enrolling a new key requires prior removal.
            int slot=unlocking?old[1]:0;
            var signal=pending=new CancellationSignal();
            String title=activity.getString(unlocking?R.string.api_unlock:R.string.api_save_title,vendor.title);
            SessionLock.authenticate(activity,unlocking?old:null,signal,alias(vendor,slot),title,lock->{
                if(pending!=signal)return;
                pending=null;
                if(signal.isCanceled()||!valid.getAsBoolean())return;
                if(lock==null){result.accept(activity.getString(R.string.api_verify_failed));return;}
                byte[] plain=null;
                try{
                    if(unlocking){
                        if(!Arrays.equals(old,record(file)))throw new IOException();
                        plain=lock.open(old);
                        vendor.configure(new String(plain,US_ASCII));
                    }else{
                        if(saved(activity,vendor)||vendor.ready())throw new IOException();
                        plain=value.getBytes(US_ASCII);
                        write(file,lock.seal(plain,slot));
                        vendor.configure(value);
                        SessionLock.forget(alias(vendor,1-slot));
                    }
                }catch(Exception|LinkageError failure){result.accept(activity.getString(R.string.api_storage_failed));return;}
                finally{if(plain!=null)Arrays.fill(plain,(byte)0);}
                result.accept(null);
            });
        }catch(Exception|LinkageError failure){
            pending=null;
            result.accept(activity.getString(R.string.api_storage_failed));
        }
    }
}
