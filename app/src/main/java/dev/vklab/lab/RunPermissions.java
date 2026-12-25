package dev.vklab.lab;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import java.util.Arrays;
import java.util.Set;
import java.util.HashSet;
import java.util.function.BooleanSupplier;
import static android.system.OsConstants.*;

/** Per-run, nonblocking checks. Only the system dialog can grant access. */
final class RunPermissions implements RunFiles.PermissionAccess {
    static final String ANDROID_HAND="android.permission.HAND_TRACKING",PICO_HAND="com.picovr.permission.HAND_TRACKING";
    private static int next=0x2000; // main thread only, distinguish results from earlier runs
    private final Activity host;
    private final boolean manual;
    private final BooleanSupplier canPrompt;
    private final Set<String> declared=new HashSet<>();
    private final Handler main=new Handler(Looper.getMainLooper());
    private volatile int pending,attempted;
    private int code;

    RunPermissions(Activity host,boolean manual,BooleanSupplier canPrompt){
        this.host=host;
        this.manual=manual;
        this.canPrompt=canPrompt;
        try{
            var pm=host.getPackageManager();
            var info=pm.getPackageInfo(host.getPackageName(),PackageManager.GET_PERMISSIONS);
            if(info.requestedPermissions!=null)declared.addAll(Arrays.asList(info.requestedPermissions));
            for(String hand:new String[]{ANDROID_HAND,PICO_HAND}){
                try{pm.getPermissionInfo(hand,0);}
                catch(PackageManager.NameNotFoundException unavailable){declared.remove(hand);}
            }
        }catch(PackageManager.NameNotFoundException ignored){}
    }
    boolean pending(){return pending!=0;}
    boolean result(int request){
        if(request==0||request!=code)return false;
        code=0;
        pending=0;
        return true;
    }
    @Override public synchronized int query(int id,boolean request){
        String name=switch(id){
            case 1 -> android.Manifest.permission.RECORD_AUDIO;
            case 2 -> android.Manifest.permission.CAMERA;
            case 4 -> ANDROID_HAND;
            case 8 -> PICO_HAND;
            default -> null;
        };
        if(name==null)return EINVAL;
        if(request&&!manual)return EPERM;
        if(!declared.contains(name))return ENOTSUP;
        if(host.checkSelfPermission(name)==PackageManager.PERMISSION_GRANTED)return 0;
        if(pending==id)return EINPROGRESS;
        if(!request||(attempted&id)!=0)return EACCES;
        if(pending!=0)return EBUSY;
        pending=id;
        main.post(()->{
            if(!canPrompt.getAsBoolean()||!host.hasWindowFocus()){pending=0;return;}
            if(next>=0x4000)next=0x2000;
            code=next++;
            try{host.requestPermissions(new String[]{name},code);attempted|=id;}
            catch(RuntimeException e){code=0;pending=0;}
        });
        return EINPROGRESS;
    }
}
