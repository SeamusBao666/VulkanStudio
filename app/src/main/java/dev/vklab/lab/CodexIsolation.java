package dev.vklab.lab;

import android.app.Service;
import android.content.Intent;
import android.os.*;
import android.os.Process;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import java.util.concurrent.atomic.AtomicBoolean;

/** One anonymous stdio + Responses pipe set per disposable, permissionless UID.
 * No URI, credential, user directory, network handle or arbitrary argument crosses Binder. */
public final class CodexIsolation extends Service {
    static final String DESCRIPTOR="dev.vklab.lab.CodexIsolation";
    static final int RUN=IBinder.FIRST_CALL_TRANSACTION;
    private final AtomicBoolean used=new AtomicBoolean();

    private static native int start(int stdin,int stdout,int request,int response);

    private static boolean blocked(int family){
        try{
            var fd=Os.socket(family,OsConstants.SOCK_STREAM,0);
            Os.close(fd);
            return false;
        }catch(ErrnoException ex){
            return ex.errno==OsConstants.EACCES||ex.errno==OsConstants.EPERM;
        }
    }
    private boolean sealed(){
        if(!Process.isIsolated()||!blocked(OsConstants.AF_INET)||!blocked(OsConstants.AF_INET6))return false;
        // The parent uses this very directory. Verify the mount/SELinux boundary
        // from inside the worker before loading any third-party code.
        String path=getApplicationInfo().dataDir;
        if(path==null||path.isEmpty())return false;
        try{
            var fd=Os.open(path+"/files",OsConstants.O_RDONLY,0);
            Os.close(fd);
            return false;
        }catch(ErrnoException e){
            return e.errno==OsConstants.EACCES||e.errno==OsConstants.EPERM||e.errno==OsConstants.ENOENT;
        }
    }
    private static void stop(){
        if(Process.isIsolated())Process.killProcess(Process.myPid());
    }
    @Override public IBinder onBind(Intent intent){
        if(!BuildConfig.CODEX_ISOLATED||!Process.isIsolated())return null;
        return new Binder(){
            @Override protected boolean onTransact(int code,Parcel data,Parcel result,int flags)throws RemoteException{
                if(code!=RUN)return super.onTransact(code,data,result,flags);
                data.enforceInterface(DESCRIPTOR);
                if(result==null||!used.compareAndSet(false,true)||!sealed())return false;
                var fds=new ParcelFileDescriptor[4];
                for(int i=0;i<4;i++){
                    fds[i]=data.readTypedObject(ParcelFileDescriptor.CREATOR);
                    if(fds[i]==null)return false;
                }
                data.enforceNoDataAvail();
                try{System.loadLibrary("codex_app_server");}
                catch(LinkageError bad){return false;}
                new Thread(null,()->{
                    try{
                        int status=start(fds[0].detachFd(),fds[1].detachFd(),fds[2].detachFd(),fds[3].detachFd());
                        if(status!=0)android.util.Log.w("StudioIsolation","App Server stopped ("+status+")");
                    }
                    finally{stop();}
                },"Codex-isolated",8L<<20).start();
                result.writeNoException();
                result.writeInt(Process.myUid());
                return true;
            }
        };
    }
    @Override public boolean onUnbind(Intent intent){stop();return false;}
    @Override public void onDestroy(){stop();super.onDestroy();}
}
