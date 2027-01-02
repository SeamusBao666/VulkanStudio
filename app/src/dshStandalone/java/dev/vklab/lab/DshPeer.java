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

/** No shell, path, task data or credentials in the service Intent. */
final class DshPeer implements DshDriver.Link {
    static final String PKG=BuildConfig.APPLICATION_ID+".dsh";
    private static final String PERMISSION=PKG+".BIND", WIRE=PKG+".v1";
    private static final ComponentName SERVICE=new ComponentName(PKG,PKG+".DshService");
    record Binding(int uid,long version,long installedAt){
        boolean supports(ApiVendor vendor){return DshRoute.bundled(version,vendor);}
    }
    static Binding inspect(Context a){
        if(!BuildConfig.DSH_STANDALONE || !a.getPackageName().equals(BuildConfig.APPLICATION_ID))return null;
        try{
            var pm=a.getPackageManager();
            var svc=pm.getServiceInfo(SERVICE,0);
            var permission=pm.getPermissionInfo(PERMISSION,0);
            var info=pm.getPackageInfo(PKG,PackageManager.GET_SIGNING_CERTIFICATES);
            var ours=pm.getPackageInfo(a.getPackageName(),PackageManager.GET_SIGNING_CERTIFICATES);
            if(info.signingInfo==null||ours.signingInfo==null)return null;
            var current=info.signingInfo.getApkContentsSigners();
            var expected=ours.signingInfo.getApkContentsSigners();
            if(current==null||expected==null||current.length!=1||!java.util.Arrays.equals(current,expected))return null;
            long version=info.getLongVersionCode();
            int uid=svc.applicationInfo.uid;
            if(uid==Process.myUid()||!svc.enabled||!svc.exported||!svc.applicationInfo.enabled||
               !PERMISSION.equals(svc.permission)||!PKG.equals(permission.packageName)||
               permission.getProtection()!=PermissionInfo.PROTECTION_SIGNATURE||
               a.checkSelfPermission(PERMISSION)!=PackageManager.PERMISSION_GRANTED||
               !DshRoute.bundled(version,ApiVendor.DEEPSEEK)||
               pm.checkSignatures(a.getPackageName(),PKG)!=PackageManager.SIGNATURE_MATCH||
               !java.util.Arrays.equals(pm.getPackagesForUid(uid),new String[]{PKG}))return null;
            return new Binding(uid,version,info.lastUpdateTime);
        }catch(Exception unavailable){return null;}
    }
    static boolean firstUse(Context app){
        try{return (app.getPackageManager().getApplicationInfo(PKG,0).flags & ApplicationInfo.FLAG_STOPPED)!=0;}
        catch(PackageManager.NameNotFoundException missing){return false;}
    }
    private final StudioActivity editor;
    private static Intent entry(Context a,Binding expected){
        if(!expected.equals(inspect(a)))return null;
        var name=new ComponentName(PKG,PKG+".DshService$Open");
        try{
            var info=a.getPackageManager().getActivityInfo(name,0);
            if(!info.enabled||!info.exported||!PERMISSION.equals(info.permission)||
                info.applicationInfo.uid!=expected.uid())return null;
            return new Intent().setComponent(name);
        }catch(PackageManager.NameNotFoundException missing){return null;}
    }
    // The lease cannot send a task. A late callback belongs only to its original bind.
    static final class Lease implements AutoCloseable,ServiceConnection{
        final Context app;
        final CompletableFuture<IBinder> reply=new CompletableFuture<>();
        final CompletableFuture<Void> disconnected=new CompletableFuture<>();
        IBinder binder;
        Lease(Context app,Binding expected,boolean direct)throws Exception{
            this.app=app;
            if(!expected.equals(inspect(app)))throw new IOException();
            try{
                if(firstUse(app)||!app.bindService(new Intent().setComponent(SERVICE),this,Context.BIND_AUTO_CREATE)){
                    if(direct)throw new RuntimePeer.NeedsForeground();
                    throw new IOException();
                }
                try{binder=reply.get(direct?3:12,TimeUnit.SECONDS);}
                catch(TimeoutException timeout){
                    if(direct)throw new RuntimePeer.NeedsForeground();
                    throw timeout;
                }
                if(binder==null||!binder.isBinderAlive()||!expected.equals(inspect(app)))throw new IOException();
            }catch(Exception e){close();throw e;}
        }
        public void onServiceConnected(ComponentName name,IBinder b){reply.complete(SERVICE.equals(name)?b:null);}
        private void detach(){
            // A package replacement invalidates even a previously delivered binder.
            // Never let a later onServiceConnected callback inherit an in-flight task.
            reply.complete(null);
            disconnected.complete(null);
        }
        public void onServiceDisconnected(ComponentName name){detach();}
        public void onBindingDied(ComponentName name){detach();}
        public void onNullBinding(ComponentName name){detach();}
        public void close(){
            try{app.unbindService(this);}catch(RuntimeException ignored){}
        }
    }
    static Lease connect(StudioActivity a,Binding expected,java.util.function.BooleanSupplier active)throws Exception{
        if(expected==null)throw new IOException();
        return RuntimeGate.open(a,"dsh",active,()->!firstUse(a),()->entry(a,expected),
            (ignored,direct)->new Lease(a.getApplicationContext(),expected,direct));
    }
    private final Context app;
    private final Binding peer;
    private final ApiVendor account;
    private final long generation;
    private boolean current(){
        return ApiVendor.selected==account&&account.generation()==generation&&peer.equals(inspect(app));
    }
    @Override public boolean supports(DshRoute route){
        return route.name().equals(account.name())&&peer.supports(account)&&current();
    }
    private final Binder owner=new Binder();
    private Lease lease;
    private final AtomicBoolean closed=new AtomicBoolean();
    private volatile Channel channel;
    private volatile String reason;
    private volatile IBinder remote;
    private final IBinder.DeathRecipient death=this::lost;
    DshPeer(StudioActivity a){
        editor=a;
        app=a.getApplicationContext();
        account=ApiVendor.selected;
        peer=inspect(app);
        if(peer==null||!peer.supports(account)||!account.ready()||!a.foreground()||a.controls.clicking()||a.operator.active())
            throw new IllegalStateException();
        generation=account.generation();
    }
    private void lost(){
        if(closed.get())return;
        RuntimeGate.lost(app,"dsh");
        reason="独立 DSH 服务连接中断，未重发。";
        close();
    }
    public String failure(){return reason;}
    public String stage(){return "连接本机独立 DSH 服务";}
    private void check()throws IOException{
        if(closed.get()||!current())throw new IOException();
    }
    public Socket pair()throws Exception{
        IBinder b;
        try{
            var bound=connect(editor,peer,()->!closed.get()&&current());
            synchronized(this){
                if(closed.get()){bound.close();throw new IOException();}
                lease=bound;
            }
            bound.disconnected.thenRun(this::lost);
            check();
            b=bound.binder;
            remote=b;
            b.linkToDeath(death,0);
        }catch(Exception unavailable){
            if(!closed.get()&&current()){
                reason=app.getString(R.string.component_disconnected);
                RuntimeGate.lost(app,"dsh");
            }
            throw unavailable;
        }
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
            if(reply.readInt()!=peer.uid())throw new IOException();
            check();return local;
        }catch(Exception failure){
            reason="独立组件未接受任务，未重发。";
            try{ends[0].close();}catch(IOException ignored){}
            throw failure;
        }finally{reply.recycle();data.recycle();}
    }
    public void close(){
        if(!closed.compareAndSet(false,true))return;

        var c=channel;
        if(c!=null)c.close();
        var b=remote;
        if(b!=null)try{b.unlinkToDeath(death,0);}catch(RuntimeException ignored){}
        synchronized(this){if(lease!=null)try{lease.close();}catch(Exception ignored){}}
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
