package dev.vklab.lab;

import android.content.*;
import android.content.pm.*;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.system.*;
import java.io.*;
import java.net.Socket;
import java.net.SocketException;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Internal QA product adapter. No shell, path, task data or credentials in the service Intent. */
final class DshPeer implements DshDriver.Link {
    static final String PKG="dev.vklab.lab.cliproof.dsh";
    private static final String PERMISSION=PKG+".BIND", WIRE=PKG+".v1";
    private static final ComponentName SERVICE=new ComponentName(PKG,PKG+".DshService");
    static int verify(Context a){
        if(!BuildConfig.DSH_STANDALONE || !a.getPackageName().equals("dev.vklab.lab.cliproof"))return -1;
        try{
            var pm=a.getPackageManager();
            var svc=pm.getServiceInfo(SERVICE,0);
            var permission=pm.getPermissionInfo(PERMISSION,0);
            int uid=svc.applicationInfo.uid;
            if(uid==Process.myUid()||!svc.enabled||!svc.exported||!svc.applicationInfo.enabled||
               !PERMISSION.equals(svc.permission)||!PKG.equals(permission.packageName)||
               permission.getProtection()!=PermissionInfo.PROTECTION_SIGNATURE||
               a.checkSelfPermission(PERMISSION)!=PackageManager.PERMISSION_GRANTED||
               pm.getPackageInfo(PKG,0).getLongVersionCode()!=1||
               pm.checkSignatures(a.getPackageName(),PKG)!=PackageManager.SIGNATURE_MATCH||
               !java.util.Arrays.equals(pm.getPackagesForUid(uid),new String[]{PKG}))return -1;
            return uid;
        }catch(Exception unavailable){return -1;}
    }
    static boolean firstUse(Context app){
        try{return (app.getPackageManager().getApplicationInfo(PKG,0).flags & ApplicationInfo.FLAG_STOPPED)!=0;}
        catch(PackageManager.NameNotFoundException missing){return false;}
    }
    static void open(StudioActivity a){
        if(verify(a)<0||!a.foreground()||a.controls.clicking()||a.operator.active())return;
        var entry=new ComponentName(PKG,PKG+".DshService$Open");
        try{a.startActivityForResult(new Intent().setComponent(entry),0x5292);}
        catch(RuntimeException blocked){a.hint("系统未能打开独立组件");}
    }
    private final Context app;
    private final int uid;
    private final Binder owner=new Binder();
    private final CompletableFuture<IBinder> connected=new CompletableFuture<>();
    private final AtomicBoolean closed=new AtomicBoolean();
    private volatile Channel channel;
    private volatile String reason;
    private volatile IBinder remote;
    private final IBinder.DeathRecipient death=this::lost;
    private final ServiceConnection lease=new ServiceConnection(){
        public void onServiceConnected(ComponentName name,IBinder b){
            if(!SERVICE.equals(name)||b==null||uid!=verify(app)){lost();return;}
            connected.complete(b);
        }
        public void onServiceDisconnected(ComponentName name){lost();}
        public void onBindingDied(ComponentName name){lost();}
        public void onNullBinding(ComponentName name){lost();}
    };
    DshPeer(StudioActivity a){
        app=a.getApplicationContext();
        uid=verify(app);
        if(uid<0||!a.foreground()||a.controls.clicking()||a.operator.active())
            throw new IllegalStateException();
        if(!app.bindService(new Intent().setComponent(SERVICE),lease,Context.BIND_AUTO_CREATE)){
            try{app.unbindService(lease);}catch(RuntimeException ignored){}
            throw new IllegalStateException();
        }
    }
    private void lost(){
        if(closed.get())return;
        reason="独立 DSH 服务连接中断，未重发。";
        close();
    }
    public String failure(){return reason;}
    public String stage(){return "连接本机独立 DSH 服务";}
    private void check()throws IOException{
        if(closed.get()||uid!=verify(app))throw new IOException();
    }
    public Socket pair()throws Exception{
        IBinder b;
        try{b=connected.get(12,TimeUnit.SECONDS);}
        catch(TimeoutException unavailable){
            reason="未能连接本机 DSH 服务。请在 Agent 菜单点 DeepSeek Harness → 重新打开组件，再核对后发送。";
            throw unavailable;
        }
        check();
        remote=b;b.linkToDeath(death,0);
        if(closed.get()){
            try{b.unlinkToDeath(death,0);}catch(RuntimeException ignored){}
            throw new IOException();
        }
        check();
        var ends=ParcelFileDescriptor.createSocketPair();
        var data=Parcel.obtain();var reply=Parcel.obtain();
        try(var other=ends[1]){
            var local=new Channel(ends[0]);
            channel=local;
            check();
            data.writeInterfaceToken(WIRE);data.writeStrongBinder(owner);
            other.writeToParcel(data,0);
            if(!b.transact(IBinder.FIRST_CALL_TRANSACTION,data,reply,0))throw new IOException();
            reply.readException();
            if(reply.readInt()!=uid)throw new IOException();
            check();return local;
        }catch(Exception failure){
            reason="独立组件未接受任务，未重发。";
            try{ends[0].close();}catch(IOException ignored){}
            throw failure;
        }finally{reply.recycle();data.recycle();}
    }
    public void close(){
        if(!closed.compareAndSet(false,true))return;
        connected.cancel(false);
        var c=channel;
        if(c!=null)c.close();
        var b=remote;
        if(b!=null)try{b.unlinkToDeath(death,0);}catch(RuntimeException ignored){}
        try{app.unbindService(lease);}catch(RuntimeException ignored){}
    }
    // Preserve the SDK's byte stream and finite read deadlines over a private AF_UNIX pair.
    private static final class Channel extends Socket{
        private final ParcelFileDescriptor fd;
        private final InputStream in;
        private final OutputStream out;
        private final AtomicBoolean done=new AtomicBoolean();
        Channel(ParcelFileDescriptor p){
            fd=p;
            in=new ParcelFileDescriptor.AutoCloseInputStream(p);
            out=new ParcelFileDescriptor.AutoCloseOutputStream(p);
        }
        @Override public InputStream getInputStream(){return in;}
        @Override public OutputStream getOutputStream(){return out;}
        @Override public void setSoTimeout(int timeout)throws SocketException{
            try{Os.setsockoptTimeval(fd.getFileDescriptor(),OsConstants.SOL_SOCKET,
                OsConstants.SO_RCVTIMEO,StructTimeval.fromMillis(timeout));}
            catch(ErrnoException e){throw new SocketException("DSH read deadline");}
        }
        @Override public void close(){
            if(!done.compareAndSet(false,true))return;
            try{Os.shutdown(fd.getFileDescriptor(),OsConstants.SHUT_RDWR);}catch(Exception ignored){}
            try{fd.close();}catch(IOException ignored){}
        }
    }
}
