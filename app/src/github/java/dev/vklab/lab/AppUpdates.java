package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.format.Formatter;
import android.widget.ProgressBar;
import java.io.*;
import java.nio.file.Files;
import java.util.concurrent.*;
import java.util.function.Supplier;

/** One foreground owner. Public metadata may be checked automatically. Every transfer
 * and install requires a separate local action outside StudioControls. */
final class AppUpdates {
    record Identity(String name,long code,String sha){}
    private final StudioActivity host;
    private static final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Runnable automatic=()->startCheck(false);
    Supplier<GithubRelease> source;
    Supplier<Identity> identity=this::installed;
    private String stage="idle",result="none";
    private boolean manual,settings;
    private AlertDialog dialog;
    private GithubRelease client;
    private Future<?> job;
    private GithubRelease.Info pending;
    private File verified;
    private volatile int attempt;

    AppUpdates(StudioActivity owner){
        host=owner;
        source=()->UpdateSource.create(host);
    }
    String stage(){return stage;}
    String result(){return result;}
    boolean installing(){return "staging".equals(stage);}
    private File cache(){return new File(host.getCacheDir(),"github-updates");}
    private boolean visible(){return host.foreground()&&!host.isFinishing()&&!host.isDestroyed();}
    private Identity installed(){
        try{
            String name=host.getPackageName();
            var app=host.getPackageManager().getPackageInfo(name,PackageManager.GET_SIGNING_CERTIFICATES);
            var signing=app.signingInfo;
            if(signing==null||signing.hasMultipleSigners()||signing.hasPastSigningCertificates()
                    ||signing.getApkContentsSigners().length!=1||app.getLongVersionCode()<=0)
                throw new IllegalStateException("Unsupported signing identity");
            return new Identity(name,app.getLongVersionCode(),
                    UpdateApk.sha256(signing.getApkContentsSigners()[0].toByteArray()));
        }catch(PackageManager.NameNotFoundException error){throw new IllegalStateException(error);}
    }

    void resume(){
        if(!BuildConfig.CHECK_UPDATES)return;
        if(settings){
            settings=false;
            if(verified!=null&&ApkInstaller.available(host)){if(ready())confirm();}
            else finish("cancelled");
            return;
        }
        main.postDelayed(automatic,2000);
    }
    void pause(){
        main.removeCallbacks(automatic);
        if(!settings||host.isFinishing()||host.isChangingConfigurations())finish("cancelled");
    }
    private void dismiss(){
        if(dialog!=null){dialog.dismiss();dialog=null;}
    }
    private void finish(String outcome){
        ++attempt;
        dismiss();
        if(client!=null)client.cancel();
        if(job!=null)job.cancel(true);
        if(verified!=null)verified.delete();
        verified=null;pending=null;client=null;job=null;
        if(!stage.equals("idle"))result=outcome;
        stage="idle";
    }
    private AlertDialog.Builder prompt(){
        dismiss();
        return new AlertDialog.Builder(host).setTitle(R.string.update_check)
            .setNegativeButton(R.string.ui_cancel,(d,i)->finish("cancelled"))
            .setOnCancelListener(d->finish("cancelled"));
    }
    private void fail(int message){
        finish("failed");
        if(!visible()||!manual)return;
        stage="failed";
        dialog=prompt().setMessage(message)
            .setPositiveButton(R.string.update_retry,(d,i)->{finish("failed");startCheck(true);}).show();
    }
    private boolean ready(){
        if(host.updateIdle())return true;
        finish("busy");
        if(visible())host.hint(host.getString(R.string.update_busy));
        return false;
    }

    void startCheck(boolean requested){
        if(!BuildConfig.CHECK_UPDATES||!visible())return;
        if(!host.updateIdle()){
            if(requested)host.hint(host.getString(R.string.update_busy));
            return;
        }
        if(requested)main.removeCallbacks(automatic);
        if("checking".equals(stage)&&requested&&!manual){
            manual=true;
            dialog=prompt().setMessage(R.string.update_checking).show();
            return;
        }
        if(!"idle".equals(stage))return;
        manual=requested;
        stage="checking";
        if(manual)dialog=prompt().setMessage(R.string.update_checking).show();
        int key=++attempt;
        GithubRelease api=client=source.get();
        job=worker.submit(()->{
            File dir=cache();
            if(!Files.isSymbolicLink(dir.toPath())){
                File[] stale=dir.listFiles((d,n)->n.startsWith("vicofun-update-")&&n.endsWith(".apk"));
                if(stale!=null)for(File file:stale)file.delete();
            }
            var prefs=host.getSharedPreferences("github-update",0);
            long now=System.currentTimeMillis();
            if(!requested&&!UpdateSchedule.due(now,prefs.getLong("next",0))){
                main.post(()->{
                    if(key!=attempt)return;
                    boolean retry=manual;
                    finish(result);
                    if(retry)startCheck(true);
                });
                return;
            }
            try{
                var local=identity.get();
                GithubRelease.Info candidate;
                boolean missing;
                try{
                    candidate=api.check(local.name,local.code,local.sha,Build.SUPPORTED_ABIS);
                    missing=false;
                }catch(GithubRelease.NoRelease none){
                    candidate=null;
                    missing=true;
                }
                var info=candidate;
                boolean unpublished=missing;
                if(key!=attempt)return;
                prefs.edit().putInt("failures",0).putLong("next",now+UpdateSchedule.DAY).apply();
                main.post(()->{
                    if(key!=attempt)return;
                    if(unpublished){
                        finish("unpublished");
                        if(manual&&visible())host.hint(host.getString(R.string.update_unpublished));
                    }else checked(info);
                });
            }catch(Exception error){
                if(key!=attempt)return;
                int failures=Math.min(8,prefs.getInt("failures",0)+1);
                prefs.edit().putInt("failures",failures).putLong("next",now+UpdateSchedule.backoff(failures)).apply();
                main.post(()->{if(key==attempt)fail(R.string.update_check_failed);});
            }
        });
    }
    private void checked(GithubRelease.Info info){
        if(!visible()){finish("cancelled");return;}
        if(info==null){
            finish("current");
            if(manual)host.hint(host.getString(R.string.update_current));
            return;
        }
        if(!host.updateIdle()||!manual&&!host.hasWindowFocus()){
            finish("available");
            return;
        }
        manual=true;
        stage="offer";result="available";pending=info;
        dialog=prompt().setTitle(host.getString(R.string.update_version,info.version()))
            .setMessage(host.getString(R.string.update_info,Formatter.formatFileSize(host,info.size()),info.notes()))
            .setPositiveButton(R.string.update_download,(d,i)->download()).show();
    }

    private void download(){
        if(!ready())return;
        stage="downloading";
        var bar=new ProgressBar(host,null,android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        dialog=prompt().setMessage(R.string.update_downloading).setView(bar).show();
        int key=attempt;
        var api=client;
        var info=pending;
        job=worker.submit(()->{
            File file=null;
            try{
                file=api.download(info,cache(),(done,total)->main.post(()->{
                    if(key!=attempt)return;
                    bar.setProgress((int)(100*done/total));
                    if(done==total)dialog.setMessage(host.getString(R.string.update_verifying));
                }));
                var local=identity.get();
                UpdateApk.verify(file,info,local.name,local.code,local.sha,Build.SUPPORTED_ABIS,Build.VERSION.SDK_INT);
                File checked=file;
                main.post(()->{
                    if(key!=attempt){checked.delete();return;}
                    verified=checked;
                    if(ready())confirm();
                });
            }catch(Exception error){
                if(file!=null)file.delete();
                main.post(()->{if(key==attempt)fail(R.string.update_download_failed);});
            }
        });
    }
    private void confirm(){
        stage="verified";
        boolean allowed=ApkInstaller.available(host);
        dialog=prompt().setTitle(host.getString(R.string.update_version,pending.version()))
            .setMessage(allowed?R.string.update_install:R.string.update_permission)
            .setPositiveButton(allowed?R.string.apk_install:R.string.update_settings,(d,i)->{
                if(!ready())return;
                if(allowed){stageInstall();return;}
                try{
                    settings=true;
                    host.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:"+host.getPackageName())));
                }catch(RuntimeException error){settings=false;fail(R.string.apk_install_unavailable);}
            }).show();
    }
    private void stageInstall(){
        stage="staging";
        dialog=prompt().setMessage(R.string.update_staging).show();
        int key=attempt;
        var info=pending;
        File file=verified;
        job=worker.submit(()->{
            try{
                var local=identity.get();
                if(!local.name.equals(info.packageName())||!local.sha.equals(info.signerSha256())
                        ||local.code>=info.code()||!ApkInstaller.available(host))throw new IOException();
                int id=ApkInstaller.stage(host,file,local.name,()->key!=attempt,info.sha256());
                main.post(()->{
                    if(key!=attempt||!ready()){ApkInstaller.abandon(host,id);return;}
                    try{
                        ApkInstaller.submit(host,id,true);
                        finish("submitted");
                    }catch(Exception error){fail(R.string.apk_install_unavailable);}
                });
            }catch(Exception error){
                main.post(()->{if(key==attempt)fail(R.string.apk_install_unavailable);});
            }
        });
    }
}
