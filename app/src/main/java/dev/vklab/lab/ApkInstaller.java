package dev.vklab.lab;

import android.app.PendingIntent;
import android.content.*;
import android.content.pm.PackageInstaller;
import android.widget.Toast;
import java.io.*;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Only the direct distribution declares this private receiver. Android owns the staged bytes
 * and the final confirmation. No external file paths, URI grant or saved APK are needed. */
public final class ApkInstaller extends BroadcastReceiver {
    private record Request(int session,WeakReference<StudioActivity> owner,PendingIntent callback,boolean update){}
    private static final Map<String,Request> requests=new HashMap<>(); // main thread

    static boolean available(Context context){
        return !BuildConfig.PLAY&&context.getPackageManager().canRequestPackageInstalls();
    }
    static void abandon(Context context,int id){
        try{context.getPackageManager().getPackageInstaller().abandonSession(id);}
        catch(RuntimeException ignored){} // The system may have finalized it already.
    }

    // Worker thread, no commit. Closing a session does not abandon its staged content.
    static int stage(Context context,File apk,String packageName,BooleanSupplier cancelled)throws IOException{
        return stage(context,apk,packageName,cancelled,null);
    }
    static int stage(Context context,File apk,String packageName,BooleanSupplier cancelled,String sha)throws IOException{
        if(BuildConfig.PLAY)throw new IOException("Direct installation unavailable");
        java.security.MessageDigest digest;
        try{digest=sha==null?null:java.security.MessageDigest.getInstance("SHA-256");}
        catch(java.security.NoSuchAlgorithmException e){throw new IOException(e);}
        var installer=context.getPackageManager().getPackageInstaller();
        var params=new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(packageName);
        params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED);
        long size=apk.length();
        params.setSize(size);
        int id=installer.createSession(params);
        boolean complete=false;
        try{
            try(var session=installer.openSession(id);
                var input=new FileInputStream(apk);
                var out=session.openWrite("base.apk",0,size)){
                byte[] buffer=new byte[131072];
                long copied=0;
                for(int n;(n=input.read(buffer))>=0;){
                    if(cancelled.getAsBoolean())throw new InterruptedIOException();
                    if(digest!=null)digest.update(buffer,0,n);
                    out.write(buffer,0,n);
                    copied+=n;
                }
                if(size<=0||copied!=size)throw new IOException("Incomplete APK");
                if(digest!=null&&!HexFormat.of().formatHex(digest.digest()).equals(sha))
                    throw new IOException("Staged APK changed");
                session.fsync(out);
            }
            complete=true;
            return id;
        }finally{if(!complete)abandon(context,id);}
    }

    static void submit(StudioActivity owner,int id)throws IOException{
        submit(owner,id,false);
    }
    static void submit(StudioActivity owner,int id,boolean update)throws IOException{
        boolean submitted=false;
        String token=UUID.randomUUID().toString();
        try{
            if(!owner.foreground()||!available(owner)||update&&!owner.updateIdle())throw new IOException(owner.getString(R.string.apk_install_unavailable));
            // The installer fills the status extras. Restrict the mutable PendingIntent to this
            // receiver and to a single request. It may deliver both pending and terminal events.
            var result=PendingIntent.getBroadcast(owner,id,new Intent(owner,ApkInstaller.class).setAction(token),
                    PendingIntent.FLAG_MUTABLE|PendingIntent.FLAG_CANCEL_CURRENT);
            requests.put(token,new Request(id,new WeakReference<>(owner),result,update));
            try(var session=owner.getPackageManager().getPackageInstaller().openSession(id)){
                session.commit(result.getIntentSender());
                submitted=true;
            }
        }finally{
            if(!submitted){forget(token);abandon(owner,id);}
        }
    }
    private static void forget(String token){
        Request request=requests.remove(token);
        if(request!=null)request.callback.cancel();
    }

    @Override public void onReceive(Context context,Intent intent){
        int status=intent.getIntExtra(PackageInstaller.EXTRA_STATUS,PackageInstaller.STATUS_FAILURE);
        int id=intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID,-1);
        String token=intent.getAction();
        var request=requests.get(token);
        if(request==null||id>=0&&id!=request.session){
            // No foreground owner survived process death. Never reopen a stale confirmation.
            if(request==null&&status==PackageInstaller.STATUS_PENDING_USER_ACTION&&id>=0)abandon(context,id);
            return;
        }
        String message;
        if(status==PackageInstaller.STATUS_PENDING_USER_ACTION){
            var owner=request.owner.get();
            Intent prompt=intent.getParcelableExtra(Intent.EXTRA_INTENT,Intent.class);
            if(owner!=null&&owner.foreground()&&!owner.isFinishing()&&prompt!=null
                    &&(!request.update||owner.updateIdle()&&available(owner))){
                try{owner.startActivity(prompt);return;}
                catch(ActivityNotFoundException|SecurityException ignored){}
            }
            abandon(context,request.session);
            message=context.getString(R.string.apk_install_unavailable);
        }else if(status==PackageInstaller.STATUS_SUCCESS)message=context.getString(R.string.apk_install_success);
        else if(status==PackageInstaller.STATUS_FAILURE_ABORTED)message=context.getString(R.string.apk_install_cancelled);
        else message=context.getString(R.string.apk_install_failed,status,
                Objects.toString(intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE),""));
        forget(token);
        Toast.makeText(context,message,Toast.LENGTH_LONG).show();
    }
}
