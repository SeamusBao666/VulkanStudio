package dev.vklab.lab;

import android.content.Context;
import android.content.pm.*;
import android.os.*;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.zip.ZipFile;

/** A user-named launcher, pinned by installation identity. Never enumerate applications. */
record DeviceTarget(String name,int uid,String signer,long version,long installed,String source,String launcher,boolean export,String url) {
    static DeviceTarget read(Context context,String name) throws Exception {
        if(!AdbPolicy.packageId(name)||!android.os.Process.myUserHandle().equals(UserHandle.getUserHandleForUid(0))
            ||!context.getSystemService(UserManager.class).isUserForeground())throw new IOException();
        PackageManager pm=context.getPackageManager();
        int flags=PackageManager.GET_SIGNING_CERTIFICATES|PackageManager.GET_PERMISSIONS|PackageManager.GET_ACTIVITIES|
            PackageManager.GET_SERVICES|PackageManager.GET_RECEIVERS|PackageManager.GET_PROVIDERS;
        var p=pm.getPackageInfo(name,PackageManager.PackageInfoFlags.of(flags));
        ApplicationInfo app=p.applicationInfo;
        if(!name.equals(p.packageName)||app==null||!name.equals(app.packageName)||p.sharedUserId!=null||
            app.uid==android.os.Process.myUid()||app.uid<10000||app.uid>19999||!app.enabled||
            (app.flags&(ApplicationInfo.FLAG_DEBUGGABLE|ApplicationInfo.FLAG_ALLOW_BACKUP|ApplicationInfo.FLAG_SYSTEM))!=0||
            app.splitSourceDirs!=null||p.signingInfo==null||p.signingInfo.hasMultipleSigners())throw new IOException();
        var certs=p.signingInfo.getApkContentsSigners();
        if(certs==null||certs.length!=1)throw new IOException();
        // Samsung adds this ungranted permission to an otherwise permission-free APK.
        if(p.requestedPermissions!=null&&p.requestedPermissions.length!=0&&
            !(p.requestedPermissions.length==1&&"com.samsung.android.permission.GET_APP_LIST".equals(p.requestedPermissions[0])
            &&p.requestedPermissionsFlags!=null&&p.requestedPermissionsFlags.length==1
            &&(p.requestedPermissionsFlags[0]&PackageInfo.REQUESTED_PERMISSION_GRANTED)==0))throw new IOException();
        if(p.activities==null||p.providers!=null&&p.providers.length>0||p.receivers!=null&&p.receivers.length>0)
            throw new IOException();
        boolean found=false;
        for(var activity:p.activities)if(activity.exported){
            if(found||!AdbPolicy.ACTIVITY.equals(activity.name)||!activity.enabled||activity.permission!=null||
                !name.equals(activity.packageName)||!name.equals(activity.processName)||activity.targetActivity!=null)
                throw new IOException();
            found=true;
        }
        if(!found||p.services==null)throw new IOException();
        for(var service:p.services)if(service.exported)throw new IOException();
        String signer=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(certs[0].toByteArray()));
        return new DeviceTarget(name,app.uid,signer,p.getLongVersionCode(),p.lastUpdateTime,app.sourceDir,AdbPolicy.ACTIVITY,true,"");
    }

    // Check the runtime layout at selection, then check the same PM identity before each operation.
    static DeviceTarget select(Context context,String name)throws Exception{
        DeviceTarget target=read(context,name);
        try(var apk=new ZipFile(target.source)){
            String lib="lib/"+Build.SUPPORTED_ABIS[0]+"/";
            if(apk.getEntry("assets/studio-window.json")==null||apk.getEntry(lib+"libstudio_user.so")==null||
                apk.getEntry(lib+"libnative_runner.so")==null)throw new IOException();
        }
        return target;
    }

    static DeviceTarget launcher(Context context,String name)throws Exception{
        if(!AdbPolicy.packageId(name)||!android.os.Process.myUserHandle().equals(UserHandle.getUserHandleForUid(0))
                ||!context.getSystemService(UserManager.class).isUserForeground()
                ||name.equals(context.getPackageName())||name.startsWith("dev.vklab.lab.")
                ||name.equals("dev.vklab.lab")||AdbPolicy.sensitive(name))throw new IOException();
        PackageManager pm=context.getPackageManager();
        var p=pm.getPackageInfo(name,PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES));
        var app=p.applicationInfo;
        if(app==null||!app.enabled||app.uid==android.os.Process.myUid()||app.uid<10000||app.uid>19999||
                p.sharedUserId!=null||!name.equals(app.packageName)||p.signingInfo==null||
                pm.checkSignatures(name,"android")==PackageManager.SIGNATURE_MATCH)throw new IOException();
        var certs=p.signingInfo.getApkContentsSigners();
        if(certs==null||certs.length!=1)throw new IOException();
        var intent=new android.content.Intent(android.content.Intent.ACTION_MAIN)
            .addCategory(android.content.Intent.CATEGORY_LAUNCHER).setPackage(name);
        var route=pm.resolveActivity(intent,PackageManager.ResolveInfoFlags.of(0));
        var info=route==null?null:route.activityInfo;
        if(info==null||!info.enabled||!info.exported||info.permission!=null||!name.equals(info.packageName)
                ||!AdbPolicy.safeActivity(info.name)||AdbPolicy.ACTIVITY.equals(info.name)||info.applicationInfo.uid!=app.uid)throw new IOException();
        String signer=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(certs[0].toByteArray()));
        return new DeviceTarget(name,app.uid,signer,p.getLongVersionCode(),p.lastUpdateTime,app.sourceDir,info.name,false,"");
    }
    static DeviceTarget choose(Context context,String name)throws Exception{
        try{return select(context,name);}catch(IOException notExport){return launcher(context,name);}
    }
    DeviceTarget startPage(Context context,String input)throws IOException{
        if(input.isBlank())return this;
        String page=dev.vklab.lab.web.PublicAddress.normalize(input);
        if(export||page==null||!AdbPolicy.publicPage(page))throw new IOException();
        var intent=new android.content.Intent(android.content.Intent.ACTION_VIEW,android.net.Uri.parse(page))
            .addCategory(android.content.Intent.CATEGORY_BROWSABLE).setPackage(name);
        var component=intent.resolveActivity(context.getPackageManager());
        if(component==null||!name.equals(component.getPackageName())||!AdbPolicy.safeActivity(component.getClassName()))
            throw new IOException();
        return new DeviceTarget(name,uid,signer,version,installed,source,launcher,false,page);
    }
    boolean current(Context context){
        try{return equals(export?read(context,name):launcher(context,name).startPage(context,url));}
        catch(Exception|LinkageError denied){return false;}
    }
}
