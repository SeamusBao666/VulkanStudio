package dev.vklab.lab;

import android.content.Context;
import android.content.pm.*;
import android.os.*;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.zip.ZipFile;

/** An explicitly named, independently installed Studio export. Never enumerate applications. */
record DeviceTarget(String name,int uid,String signer,long version,long installed,String source) {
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
        return new DeviceTarget(name,app.uid,signer,p.getLongVersionCode(),p.lastUpdateTime,app.sourceDir);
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

    boolean current(Context context){
        try{return equals(read(context,name));}
        catch(Exception|LinkageError denied){return false;}
    }
}
