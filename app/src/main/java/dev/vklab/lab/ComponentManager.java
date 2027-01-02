package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.provider.Settings;
import android.widget.ListView;
import java.util.ArrayList;
import java.util.Arrays;

/** Offline, human-only inventory. No permission request, package mutation or Termux command. */
final class ComponentManager {
    private final StudioActivity a;
    private AlertDialog dialog;
    private boolean returning;

    ComponentManager(StudioActivity a){this.a=a;}
    static boolean enabled(){return BuildConfig.CLI_RUNTIME&&!BuildConfig.PLAY;}
    boolean visible(){return dialog!=null&&dialog.isShowing();}
    void pause(){if(dialog!=null)dialog.dismiss();dialog=null;}
    void resume(){
        if(returning){returning=false;show();}
    }
    private boolean idle(){
        return enabled()&&a.updateIdle()&&(!BuildConfig.CHECK_UPDATES||"idle".equals(a.updates.stage()))&&!LocalModel.busy();
    }
    private enum Kind {RUNTIME,TOOLS,TERMUX,AGY,DSH,MODEL}
    private record Row(Kind kind,String title,int info,String pkg,int uid,long code,long updated){
        Row(Kind kind,String title,int info){this(kind,title,info,null,0,0,0);}
    }
    private static boolean single(PackageInfo app){
        var s=app.signingInfo;
        return s!=null&&!s.hasMultipleSigners()&&!s.hasPastSigningCertificates()
            &&s.getApkContentsSigners()!=null&&s.getApkContentsSigners().length==1
            &&s.getApkContentsSigners()[0]!=null;
    }
    private Row installed(Kind kind){
        var pm=a.getPackageManager();
        boolean term=kind==Kind.TERMUX;
        String name=switch(kind){
            case RUNTIME -> a.getPackageName()+".runtime";
            case TOOLS -> a.getPackageName()+".tools";
            case TERMUX -> TermuxPackage.NAME;
            default -> throw new IllegalArgumentException();
        };
        String title=term?"Termux":kind==Kind.RUNTIME?"Codex CLI · "+a.getString(R.string.runtime_download_title)
            :a.getString(R.string.tools_download_title);
        int info=term?R.string.manage_termux:kind==Kind.RUNTIME?R.string.manage_runtime:R.string.manage_tools;
        int invalid=R.string.manage_untrusted;
        try{
            int flags=PackageManager.GET_SIGNING_CERTIFICATES|PackageManager.MATCH_DISABLED_COMPONENTS;
            var target=pm.getPackageInfo(name,flags);
            var app=target.applicationInfo;
            boolean trusted=app!=null&&app.uid!=a.getApplicationInfo().uid&&name.equals(app.packageName)
                &&name.equals(target.packageName)&&target.lastUpdateTime>0&&target.getLongVersionCode()>0;
            if(term){
                var status=TermuxPackage.inspect(a);
                trusted&=status.updated()==target.lastUpdateTime&&(status.state()==TermuxPackage.State.READY
                    ||status.state()==TermuxPackage.State.DISABLED);
            }else{
                var host=pm.getPackageInfo(a.getPackageName(),flags);
                trusted&=single(host)&&single(target)&&Arrays.equals(host.signingInfo.getApkContentsSigners(),
                    target.signingInfo.getApkContentsSigners());
            }
            if(trusted)return new Row(kind,title+" · "+a.getString(R.string.manage_installed,target.getLongVersionCode()),
                info,name,app.uid,target.getLongVersionCode(),target.lastUpdateTime);
        }catch(PackageManager.NameNotFoundException absent){invalid=R.string.manage_missing;}
        catch(RuntimeException unavailable){/* Keep settings closed if identity is uncertain. */}
        return new Row(kind,title+" · "+a.getString(invalid),invalid);
    }
    private void present(AlertDialog.Builder builder){
        pause();
        var next=StudioUi.privateDialog(builder);
        dialog=next;
        next.setOnDismissListener(d->{if(dialog==next)dialog=null;});
        next.show();
        var decor=next.getWindow().getDecorView();
        a.controls.protect(decor);
        decor.setFilterTouchesWhenObscured(true);
    }
    void show(){
        if(!idle()){if(a.foreground()&&!a.controls.clicking())a.hint(a.getString(R.string.manage_busy));return;}
        var rows=new ArrayList<Row>();
        for(var k:new Kind[]{Kind.RUNTIME,Kind.TOOLS,Kind.TERMUX})rows.add(installed(k));
        rows.add(new Row(Kind.AGY,"Antigravity · Termux",R.string.manage_agy));
        rows.add(new Row(Kind.DSH,"DeepSeek Harness · Termux",R.string.manage_dsh));
        if(BuildConfig.LOCAL_4B){
            int state=LocalModel.ready(a)?R.string.manage_ready:
                LocalModel.hasFile(a)?R.string.local_verify:R.string.manage_missing;
            rows.add(new Row(Kind.MODEL,a.getString(R.string.local_model_title)+" · "+a.getString(state),R.string.manage_model));
        }
        present(new AlertDialog.Builder(a).setTitle(R.string.manage_components)
            .setItems(rows.stream().map(Row::title).toArray(String[]::new),null)
            .setNegativeButton(R.string.ui_close,null));
        var owner=dialog;
        ListView list=owner.getListView();
        list.setFilterTouchesWhenObscured(true);
        list.setOnItemClickListener((p,v,i,id)->{
            if(dialog==owner&&owner.isShowing()&&idle()&&i>=0&&i<rows.size())detail(rows.get(i));
        });
    }
    private String size(Row row){
        // No usage-stats grant. Android's settings own data and cache totals.
        try{
            long bytes;
            if(row.kind()==Kind.MODEL){
                var file=LocalModel.file(a);
                bytes=file.length()+new java.io.File(file.getPath()+".partial").length();
            }else{
                if(row.pkg()==null)return "";
                var app=a.getPackageManager().getApplicationInfo(row.pkg(),PackageManager.MATCH_DISABLED_COMPONENTS);
                if(row.uid()!=app.uid||app.sourceDir==null)return "";
                bytes=new java.io.File(app.sourceDir).length();
                if(app.splitSourceDirs!=null)for(var part:app.splitSourceDirs){
                    long n=new java.io.File(part).length();
                    if(n<=0)return "";
                    bytes+=n;
                }
            }
            if(bytes<=0)return "";
            return a.getString(row.kind()==Kind.MODEL?R.string.manage_bytes_model:R.string.manage_bytes_apk,
                android.text.format.Formatter.formatFileSize(a,bytes))+"\n\n";
        }catch(PackageManager.NameNotFoundException|RuntimeException unavailable){return "";}
    }
    private void detail(Row row){
        var box=new AlertDialog.Builder(a).setTitle(row.title())
            .setMessage(size(row)+a.getString(row.info())+
                (row.kind()==Kind.RUNTIME||row.kind()==Kind.TOOLS?"\n\n"+a.getString(R.string.manage_private):"")+
                (row.pkg()==null?"":"\n\n"+row.pkg()+"\n"+a.getString(R.string.manage_system)))
            .setNegativeButton(R.string.manage_back,null);
        if(row.pkg()!=null)box.setPositiveButton(R.string.manage_details,null);
        present(box);
        var owner=dialog;
        owner.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v->{
            if(dialog==owner&&owner.isShowing()&&idle())show();
        });
        if(row.pkg()!=null)owner.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(dialog!=owner||!owner.isShowing()||!idle())return;
            if(!row.equals(installed(row.kind()))){show();return;}
            var intent=new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.fromParts("package",row.pkg(),null));
            var pm=a.getPackageManager();
            try{
                var target=pm.resolveActivity(intent,PackageManager.MATCH_SYSTEM_ONLY|PackageManager.MATCH_DEFAULT_ONLY);
                if(target==null||target.activityInfo==null||!target.activityInfo.exported){
                    a.hint(a.getString(R.string.manage_no_settings));return;
                }
                intent.setClassName(target.activityInfo.packageName,target.activityInfo.name);
                returning=true;
                a.startActivity(intent);
            }catch(RuntimeException unavailable){
                returning=false;a.hint(a.getString(R.string.manage_no_settings));
            }
        });
    }
}
