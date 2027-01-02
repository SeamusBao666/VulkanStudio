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
import java.util.ArrayList;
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
    private String requestedKind;
    private android.os.CancellationSignal picker;
    private AlertDialog dialog;
    private GithubRelease client;
    private Future<?> job;
    private GithubRelease.Info pending;
    private GithubRelease.RuntimeOffer component;
    private GithubRelease.InstalledRuntime pair;
    private RuntimeUpdate.Checked accepted;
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
    private File componentCache(){return new File(host.getCacheDir(),"vicofun-components");}
    boolean clearComponents(){
        return "idle".equals(stage)&&host.updateIdle()&&RuntimeManager.clearCache(componentCache());
    }
    void cancelComponent(){
        if(requestedKind!=null||component!=null)finish("cancelled");
    }
    private boolean beginComponent(String kind){
        if(!BuildConfig.CLI_RUNTIME||BuildConfig.PLAY||!RuntimeManager.known(kind)||!visible())return false;
        if(!"idle".equals(stage)||!host.updateIdle()||host.components.visible()){
            if(!host.controls.clicking())host.hint(host.getString(R.string.update_busy));
            return false;
        }
        main.removeCallbacks(automatic);
        requestedKind=kind;
        manual=true;
        return true;
    }
    // Query only the existing stable-release channel. No fallback from a picked file.
    void component(String kind){
        if(!beginComponent(kind))return;
        if(!BuildConfig.CHECK_UPDATES){
            requestedKind=null;result="unpublished";
            host.hint(host.getString(R.string.update_unpublished));
            return;
        }
        startCheck(true);
    }
    void component(String kind,Uri uri){
        if(!beginComponent(kind))return;
        stage="checking";
        int key=++attempt;
        var signal=picker=new android.os.CancellationSignal();
        if(uri==null||!"content".equals(uri.getScheme())||uri.getAuthority()==null){
            fail(R.string.update_download_failed);return;
        }
        dialog=prompt().setMessage(R.string.update_verifying).show();
        var api=client=new GithubRelease();
        job=worker.submit(()->{
            try{
                var local=identity.get();
                var row=RuntimeManager.expected(host,kind);
                if(row==null||!local.sha.equals(row.signerSha256()))throw new IOException();
                var type=GithubRelease.Component.valueOf(kind.toUpperCase(java.util.Locale.ROOT));
                var info=new GithubRelease.Info(Math.toIntExact(local.code),BuildConfig.VERSION_NAME,
                        local.name,local.sha,row.abi(),"",null,0,null);
                var asset=api.new RuntimeOffer(info,type,row.versionCode(),row.versionName(),row.protocol(),
                    row.size(),row.sha256(),()->{
                        signal.throwIfCanceled();
                        var fd=host.getContentResolver().openFileDescriptor(uri,"r",signal);
                        if(fd==null)throw new IOException();
                        return new android.os.ParcelFileDescriptor.AutoCloseInputStream(fd);
                    });
                var before=type==GithubRelease.Component.DSH?null:runtime(local);
                long installed=componentCode(local,asset);
                main.post(()->{
                    if(key!=attempt||!ready())return;
                    if(installed<0){
                        finish("current");host.hint(host.getString(R.string.components_current));return;
                    }
                    pair=before;component=asset;
                    download();
                });
            }catch(Exception error){
                main.post(()->{if(key==attempt)fail(R.string.update_download_failed);});
            }
        });
    }
    private boolean visible(){return host.foreground()&&!host.isFinishing()&&!host.isDestroyed();}
    private Identity installed(){
        try{
            String name=host.getPackageName();
            var app=host.getPackageManager().getPackageInfo(name,PackageManager.GET_SIGNING_CERTIFICATES);
            return identify(name,app);
        }catch(PackageManager.NameNotFoundException error){throw new IllegalStateException(error);}
    }

    private static Identity identify(String name,android.content.pm.PackageInfo app){
        var signing=app.signingInfo;
        if(signing==null||signing.hasMultipleSigners()||signing.hasPastSigningCertificates()
                ||signing.getApkContentsSigners().length!=1||app.getLongVersionCode()<=0)
            throw new IllegalStateException("Unsupported signing identity");
        return new Identity(name,app.getLongVersionCode(),
                UpdateApk.sha256(signing.getApkContentsSigners()[0].toByteArray()));
    }

    // Workers only. Never treat a different signer or a shared UID as an absent package.
    private long installedCode(Identity local,String name)throws IOException{
        try{
            var app=host.getPackageManager().getPackageInfo(name,PackageManager.GET_SIGNING_CERTIFICATES);
            var existing=identify(name,app);
            if(!name.equals(app.packageName)||!existing.sha.equals(local.sha)||app.applicationInfo==null||
                    !name.equals(app.applicationInfo.packageName)||app.sharedUserId!=null||
                    app.applicationInfo.uid==host.getApplicationInfo().uid||
                    !java.util.Arrays.equals(host.getPackageManager().getPackagesForUid(app.applicationInfo.uid),
                        new String[]{name}))throw new IOException();
            return existing.code;
        }catch(PackageManager.NameNotFoundException absent){return 0;}
    }

    private GithubRelease.InstalledRuntime runtime(Identity local)throws IOException{
        String pkg=local.name+GithubRelease.Component.RUNTIME.suffix;
        long code=installedCode(local,pkg);
        int protocol=0;
        if(code>0)try{
            var name=new android.content.ComponentName(pkg,"dev.vklab.lab.OpenRuntime");
            var entry=host.getPackageManager().getActivityInfo(name,PackageManager.GET_META_DATA);
            if(entry.metaData!=null)protocol=entry.metaData.getInt("runtimeProtocol");
        }catch(PackageManager.NameNotFoundException missing){/* unknown protocol cannot attest compatibility */}
        return new GithubRelease.InstalledRuntime(code,protocol);
    }
    private void samePair(Identity local,GithubRelease.InstalledRuntime expected,
                          GithubRelease.RuntimeOffer asset)throws IOException{
        if(asset!=null&&asset.kind==GithubRelease.Component.DSH)return;
        if(BuildConfig.CLI_RUNTIME&&(expected==null||!expected.equals(runtime(local))))throw new IOException();
    }

    private long componentCode(Identity local,GithubRelease.RuntimeOffer asset)throws IOException{
        if(!local.name.equals(asset.host.packageName())||!local.sha.equals(asset.host.signerSha256())||
                local.code!=asset.localCode||!BuildConfig.VERSION_NAME.equals(asset.localVersion))throw new IOException();
        long installed=installedCode(local,asset.packageName);
        long runtime=asset.minRuntime==0||!RuntimePeer.available(host)?0:
            installedCode(local,local.name+GithubRelease.Component.RUNTIME.suffix);
        return asset.offered(installed,runtime)?installed:-1;
    }

    void resume(){
        if(settings){
            settings=false;
            if(verified!=null&&ApkInstaller.available(host)){if(ready())confirm();}
            else finish("cancelled");
            return;
        }
        if(BuildConfig.CHECK_UPDATES&&"idle".equals(stage))main.postDelayed(automatic,2000);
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
        if(picker!=null)picker.cancel();
        picker=null;requestedKind=null;settings=false;
        if(client!=null)client.cancel();
        if(job!=null)job.cancel(true);
        if(verified!=null)verified.delete();
        verified=null;pending=null;component=null;pair=null;accepted=null;client=null;job=null;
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
        String kind=requestedKind;
        boolean picked=picker!=null;
        finish("failed");
        if(!visible()||!manual)return;
        if(picked){
            host.hint(host.getString(message==R.string.update_download_failed?R.string.component_file_invalid:message));return;
        }
        stage="failed";
        dialog=prompt().setMessage(message)
            .setPositiveButton(R.string.update_retry,(d,i)->{
                finish("failed");
                if(kind==null)startCheck(true);else component(kind);
            }).show();
    }
    private boolean ready(){
        if(host.updateIdle())return true;
        finish("busy");
        if(visible())host.hint(host.getString(R.string.update_busy));
        return false;
    }

    void startCheck(boolean requested){
        if(!BuildConfig.CHECK_UPDATES||!visible()||host.components.visible())return;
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
                GithubRelease.Release release;
                try{release=api.inspect(local.name,local.sha,Build.SUPPORTED_ABIS);}
                catch(GithubRelease.NoRelease none){release=null;}
                var snapshot=release;
                if(key!=attempt)return;
                prefs.edit().putInt("failures",0).putLong("next",now+UpdateSchedule.DAY).apply();
                main.post(()->{
                    if(key!=attempt)return;
                    if(snapshot==null){
                        finish("unpublished");
                        if(manual&&visible())host.hint(host.getString(R.string.update_unpublished));
                    }else if(BuildConfig.CLI_RUNTIME&&(manual||snapshot.host().code()>local.code))checkComponent(snapshot,local);
                    else if(snapshot.host().code()>local.code)checked(snapshot.host());
                    else checked(null);
                });
            }catch(Exception error){
                if(key!=attempt)return;
                int failures=Math.min(8,prefs.getInt("failures",0)+1);
                prefs.edit().putInt("failures",failures).putLong("next",now+UpdateSchedule.backoff(failures)).apply();
                main.post(()->{if(key==attempt)fail(R.string.update_check_failed);});
            }
        });
    }
    private String title(GithubRelease.RuntimeOffer asset){
        if(asset.kind==GithubRelease.Component.DSH)return host.getString(R.string.dsh_setup);
        return host.getString(asset.kind==GithubRelease.Component.TOOLS?
            R.string.tools_download_title:R.string.runtime_download_title);
    }

    // No APK transfer on discovery or row selection. The host and the dependency are
    // rechecked on the worker at download, after verification and before installation.
    private void checkComponent(GithubRelease.Release snapshot,Identity local){
        if(!ready())return;
        int key=attempt;
        String filter=requestedKind;
        job=worker.submit(()->{
            try{
                var offers=new ArrayList<GithubRelease.RuntimeOffer>();
                var labels=new ArrayList<String>();
                var installedRuntime=runtime(local);
                var plan=snapshot.plan(local.code,BuildConfig.VERSION_NAME,Build.SUPPORTED_ABIS,RuntimeWire.VERSION,installedRuntime);
                for(var asset:plan.offers()){
                    if(filter!=null&&!asset.kind.suffix.equals("."+filter))continue;
                    long installed=componentCode(local,asset);
                    if(installed<0)continue;
                    offers.add(asset);
                    labels.add(host.getString(installed==0?R.string.component_optional:R.string.component_upgrade,
                        title(asset),asset.version==null?"":asset.version,Formatter.formatFileSize(host,asset.size)));
                }
                main.post(()->{
                    if(key!=attempt)return;
                    if(!ready())return;
                    pair=installedRuntime;
                    if(filter!=null&&offers.isEmpty()){
                        finish("current");host.hint(host.getString(R.string.components_current));return;
                    }
                    if(plan.step()==GithubRelease.Step.HOST){checked(snapshot.host());return;}
                    if(!manual){finish("available");return;}
                    boolean first=plan.step()==GithubRelease.Step.RUNTIME_FIRST;
                    if(plan.step()==GithubRelease.Step.BLOCKED||first&&offers.isEmpty()){
                        finish("incompatible");
                        host.hint(host.getString(R.string.components_incompatible));
                        return;
                    }
                    if(offers.isEmpty()){
                        finish("current");
                        host.hint(host.getString(R.string.components_current));
                        return;
                    }
                    component=offers.get(0);
                    stage="offer";result="available";
                    var note=new android.widget.TextView(host);
                    note.setText(first?R.string.components_first:R.string.components_delivery);
                    int pad=(int)(host.getResources().getDisplayMetrics().density*18);
                    note.setPadding(pad,pad/2,pad,pad/2);
                    dialog=prompt().setTitle(first?R.string.update_check:R.string.components_title)
                        .setSingleChoiceItems(labels.toArray(new String[0]),0,(d,i)->component=offers.get(i))
                        .setView(note)
                        .setPositiveButton(R.string.update_download,(d,i)->download()).show();
                });
            }catch(Exception error){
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
        dialog=prompt().setMessage(picker!=null?R.string.update_verifying:R.string.update_downloading).setView(bar).show();
        int key=attempt;
        var api=client;
        var info=pending;
        var asset=component;
        var expected=pair;
        job=worker.submit(()->{
            File file=null;
            try{
                GithubRelease.Progress progress=(done,total)->main.post(()->{
                    if(key!=attempt)return;
                    bar.setProgress((int)(100*done/total));
                    if(done==total)dialog.setMessage(host.getString(R.string.update_verifying));
                });
                var before=identity.get();
                samePair(before,expected,asset);
                if(asset!=null&&componentCode(before,asset)<0)throw new IOException();
                if(asset!=null&&!RuntimeManager.clearCache(componentCache()))throw new IOException();
                file=asset==null?api.download(info,cache(),progress):asset.download(componentCache(),progress);
                var local=identity.get();
                samePair(local,expected,asset);
                var checkedRuntime=asset==null?null:RuntimeUpdate.verify(file,asset,local.name,local.code,
                    BuildConfig.VERSION_NAME,local.sha,componentCode(local,asset),RuntimeWire.VERSION,
                    Build.SUPPORTED_ABIS,Build.VERSION.SDK_INT);
                if(asset==null)UpdateApk.verify(file,info,local.name,local.code,local.sha,Build.SUPPORTED_ABIS,Build.VERSION.SDK_INT);
                File checked=file;
                main.post(()->{
                    if(key!=attempt){checked.delete();return;}
                    verified=checked;accepted=checkedRuntime;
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
        String title=accepted==null?host.getString(R.string.update_version,pending.version()):
            title(component)+" "+accepted.version();
        dialog=prompt().setTitle(title)
            .setMessage(!allowed?R.string.update_permission:accepted==null?R.string.update_install:R.string.runtime_install_confirm)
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
        var asset=component;
        var expected=pair;
        var runtime=accepted;
        File file=verified;
        job=worker.submit(()->{
            try{
                var local=identity.get();
                samePair(local,expected,asset);
                if(!ApkInstaller.available(host))throw new IOException();
                if(asset==null){
                    if(!local.name.equals(info.packageName())||!local.sha.equals(info.signerSha256())
                        ||local.code>=info.code())throw new IOException();
                }else{
                    long installed=componentCode(local,asset);
                    if(runtime==null||!runtime.packageName().equals(asset.packageName)||!runtime.sha().equals(asset.sha)
                        ||installed<0||installed>=runtime.code())throw new IOException();
                }
                int id=ApkInstaller.stage(host,file,asset==null?local.name:runtime.packageName(),()->key!=attempt,
                    asset==null?info.sha256():runtime.sha());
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
