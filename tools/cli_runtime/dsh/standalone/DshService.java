package dev.vklab.lab.cliproof.dsh;

import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.*;
import android.os.Process;
import android.system.Os;
import android.system.OsConstants;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.*;

/** QA only. One signed caller, one worker, no project, executable, arguments or directory from IPC. */
public final class DshService extends Service {
    private static final String HOST="dev.vklab.lab.cliproof", DESCRIPTOR=HOST+".dsh.v1";
    /** Visible first use only. No task, URL, bootstrap or credential is accepted by this Activity. */
    public static final class Open extends android.app.Activity{
        @Override protected void onCreate(Bundle state){
            super.onCreate(state);
            if(!HOST.equals(getCallingPackage())||getPackageManager().checkSignatures(HOST,getPackageName())!=PackageManager.SIGNATURE_MATCH){
                finish();return;
            }
            var label=new android.widget.TextView(this);
            label.setGravity(android.view.Gravity.CENTER);
            label.setTextSize(19);
            label.setText("VicoFun · 已打开本机 DSH 组件");
            setContentView(label);
            label.postDelayed(this::finish,400);
        }
    }
    private static final Object lock=new Object();
    private static Task current;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private void auth() throws Exception {
        int uid=Binder.getCallingUid();
        var pm=getPackageManager();
        if(uid==Process.myUid()||checkCallingPermission(HOST+".dsh.BIND")!=PackageManager.PERMISSION_GRANTED||
            pm.getApplicationInfo(HOST,0).uid!=uid||pm.checkSignatures(uid,Process.myUid())!=PackageManager.SIGNATURE_MATCH||
            !Arrays.equals(pm.getPackagesForUid(uid),new String[]{HOST}))throw new SecurityException();
    }
    private final Binder endpoint=new Binder(){
        @Override protected boolean onTransact(int code,Parcel in,Parcel reply,int flags)throws RemoteException{
            if(code!=FIRST_CALL_TRANSACTION)return super.onTransact(code,in,reply,flags);
            try{
                auth();
                in.enforceInterface(DESCRIPTOR);
                IBinder owner=in.readStrongBinder();
                if(owner==null)throw new SecurityException();
                {
                    var fd=ParcelFileDescriptor.CREATOR.createFromParcel(in);
                    boolean accepted=false;
                    try{
                        in.enforceNoDataAvail();
                        synchronized(lock){
                            if(current!=null)throw new IllegalStateException();
                            var task=new Task(owner,fd);
                            owner.linkToDeath(task,0);
                            current=task;
                            try{worker.execute(task);accepted=true;}
                            catch(RuntimeException failed){current=null;owner.unlinkToDeath(task,0);throw failed;}
                        }
                    }finally{if(!accepted)fd.close();}
                }
                reply.writeNoException();reply.writeInt(Process.myUid());return true;
            }catch(Exception denied){throw new SecurityException("DSH task unavailable");}
        }
    };
    @Override public IBinder onBind(Intent intent){return endpoint;}
    private void end(){
        Task active;
        synchronized(lock){active=current;}
        if(active!=null&&active.service==this)active.stop();
    }
    @Override public boolean onUnbind(Intent intent){end();return false;}
    @Override public void onDestroy(){end();worker.shutdown();super.onDestroy();}

    private static void purge(Path root)throws IOException{
        if(!Files.exists(root,LinkOption.NOFOLLOW_LINKS))return;
        if(Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS))try(var list=Files.newDirectoryStream(root)){
            for(Path entry:list)purge(entry);
        }
        Files.deleteIfExists(root);
    }
    private static File installed(File dir,String name)throws IOException{
        var path=new File(dir,name);
        if(!path.isFile()||path.canWrite()||!path.canRead()||!path.canExecute()||
           !path.getCanonicalFile().equals(new File(dir.getCanonicalFile(),name)))throw new IOException();
        return path;
    }
    private final class Task implements Runnable,IBinder.DeathRecipient {
        final DshService service=DshService.this;
        final IBinder owner;
        final ParcelFileDescriptor fd;
        final AtomicBoolean cancelled=new AtomicBoolean();
        volatile java.lang.Process child;
        Task(IBinder owner,ParcelFileDescriptor fd){this.owner=owner;this.fd=fd;}
        @Override public void binderDied(){stop();}
        void stop(){
            if(!cancelled.compareAndSet(false,true))return;
            try{Os.shutdown(fd.getFileDescriptor(),OsConstants.SHUT_RDWR);}catch(Exception ignored){}
            var p=child;
            if(p!=null&&p.isAlive())p.destroy();
        }
        void active()throws InterruptedIOException{if(cancelled.get())throw new InterruptedIOException();}
        Path prepare(Path root)throws IOException{
            var sdk=root.resolve("sdk-0.4.0-rc2-0b7a19539e6c");
            if(Files.isDirectory(sdk,LinkOption.NOFOLLOW_LINKS))return sdk;
            Path stage=root.resolve("extracting");
            purge(stage);
            Files.createDirectory(stage);
            // APK signature covers the locked ZIP. Extract into fresh private storage, no native library.
            int files=0;long total=0;
            try(var zip=new ZipInputStream(new BufferedInputStream(getAssets().open("sdk.zip")))){
                ZipEntry item;
                byte[] buf=new byte[65536];
                while((item=zip.getNextEntry())!=null){
                    active();
                    Path file=stage.resolve(item.getName()).normalize();
                    if(!file.startsWith(stage)||item.isDirectory()||++files>6107)throw new IOException();
                    Files.createDirectories(file.getParent());
                    try(var dest=Files.newOutputStream(file,StandardOpenOption.CREATE_NEW)){
                        int n;
                        while((n=zip.read(buf))!=-1){
                            if((total+=n)>48507386)throw new IOException();
                            dest.write(buf,0,n);
                        }
                    }
                    if(!file.toFile().setReadOnly())throw new IOException();
                }
            }
            if(total!=48507386||files!=6107)throw new IOException();
            return Files.move(stage,sdk,StandardCopyOption.ATOMIC_MOVE);
        }
        private void pump(InputStream from,OutputStream to){
            byte[] b=new byte[32768];
            try{for(int n;(n=from.read(b))!=-1;){to.write(b,0,n);to.flush();}}
            catch(IOException ignored){}
        }
        @Override public void run(){
            Path cwd=null;
            int phase=1;
            try{
                active();
                // Grant only canonical paths. Android may expose the user root through a symlink.
                var root=getNoBackupFilesDir().toPath().toRealPath().resolve("runtime");
                Files.createDirectories(root);
                var sdk=prepare(root);
                phase=2;
                var tasks=root.resolve("tasks");
                purge(tasks);Files.createDirectory(tasks);
                cwd=Files.createTempDirectory(tasks,"task-");
                Path home=Files.createDirectory(cwd.resolve("home"));
                Os.chmod(home.toString(),0700);
                Files.write(home.resolve("package.json"),"{\"private\":true,\"type\":\"module\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8),StandardOpenOption.CREATE_NEW);
                Path script=cwd.resolve("sdk.mjs");
                try(var src=getAssets().open("sdk.mjs")){Files.copy(src,script);}
                if(!script.toFile().setReadOnly())throw new IOException();
                File dir=new File(getApplicationInfo().nativeLibraryDir);
                var supervisor=installed(dir,"libvfrun.so");
                var engine=installed(dir,"libvfnode.so");
                phase=3;
                var builder=new ProcessBuilder(supervisor.toString(),Integer.toString(Process.myPid()),engine.toString(),
                    "--no-addons","--permission","--allow-fs-read="+cwd,"--allow-fs-read="+sdk,
                    "--allow-fs-write="+home,script.toString(),sdk.toString()).directory(cwd.toFile());
                var env=builder.environment();env.clear();
                env.put("LD_LIBRARY_PATH",dir.toString());
                env.put("HOME",cwd.toString());env.put("DSH_HOME",home.toString());env.put("TMPDIR",home.toString());
                env.put("VF_BOOT",Integer.toString(Process.myPid()));
                env.put("NODE_NO_WARNINGS","1");env.put("LANG","C.UTF-8");

                active();
                builder.redirectError(new File("/dev/null"));
                child=builder.start();
                active();
                phase=4;
                var fromHost=new ParcelFileDescriptor.AutoCloseInputStream(fd);
                var toHost=new ParcelFileDescriptor.AutoCloseOutputStream(fd);
                var upstream=new Thread(()->{pump(fromHost,child.getOutputStream());stop();},"DSH-stdin");
                upstream.start();
                pump(child.getInputStream(),toHost);
                if(!child.waitFor(2,TimeUnit.SECONDS))child.destroy();
                if(!cancelled.get()&&child.waitFor(1,TimeUnit.SECONDS)&&child.exitValue()!=0)
                    android.util.Log.w("VFDSH","worker exit="+child.exitValue());
                stop();
                upstream.join(500);
            }catch(Exception failed){
                if(!cancelled.get())android.util.Log.w("VFDSH","stage="+phase+" "+failed.getClass().getSimpleName());
            }finally{
                stop();
                if(child!=null&&child.isAlive()){
                    child.destroy();
                    try{child.waitFor(2,TimeUnit.SECONDS);}catch(InterruptedException ignored){}
                }
                try{fd.close();}catch(Exception ignored){}
                try{owner.unlinkToDeath(this,0);}catch(Exception ignored){}
                try{if(cwd!=null)purge(cwd);}catch(Exception ignored){}
                synchronized(lock){if(current==this)current=null;}
            }
        }
    }
}
