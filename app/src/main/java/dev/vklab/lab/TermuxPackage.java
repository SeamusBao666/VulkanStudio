package dev.vklab.lab;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

/** Current Android package identity only. Inspection never enters the terminal's private storage. */
final class TermuxPackage {
    private TermuxPackage(){}
    static final String NAME="com.termux", STORE="https://f-droid.org/packages/com.termux/";
    // Pin the APK certificate, not the repository key, installer's identity or signing history.
    // https://github.com/termux/termux-app/blob/master/termux-shared/src/main/java/com/termux/shared/termux/TermuxConstants.java
    private static final String FDROID="228fb2cfe90831c1499ec3ccaf61e96e8e1ce70766b9474672ce427334d41c42";
    private static final String DEBUG="b6da01480eefd5fbf2cd3771b8d1021ec791304bdd6c4bf41d3faabad48ee5e1";
    private static final String GOOGLE="738f0a30a04d3c8a1be304af18d0779bcf3ea88fb60808f657a3521861c2ebf9";
    private static final List<String> PLUGINS=List.of("api","boot","float","styling","tasker","widget");

    enum State { MISSING, READY, DISABLED, CONFLICT, GITHUB, PLAY, UNVERIFIED, UNSUPPORTED }
    // A reinstall or update invalidates a previous snapshot even if the version name did not change.
    record Status(State state,String version,long updated){}
    record Installed(String digest,String version,long updated,boolean enabled,boolean suspended,boolean launcher){}

    // This is the direct command integration we tested, not a minimum Termux version.
    static final String DIRECT_VERSION="0.118.3";
    static boolean directVersion(Status status){
        return status.state()==State.READY&&DIRECT_VERSION.equals(status.version());
    }
    static String describe(Status status){
        String version=status.version().isEmpty()?"":" "+status.version();
        String identity="Termux"+version+" · ";
        return switch(status.state()){
            case READY -> identity+"F-Droid 签名"+(directVersion(status)?" · 两个 Agent 共用":
                "。直接调用仅验证过 "+DIRECT_VERSION+"，请保留当前安装。Antigravity 可手动连接，DSH 需要直接调用。");
            case MISSING -> "未检测到 Termux。两家共用一份 F-Droid 版。直接调用已验证 "+DIRECT_VERSION+"。首次打开后请等初始化完成。";
            case DISABLED -> identity+"已停用、暂停或没有启动入口，请先检查系统设置。";
            case GITHUB -> identity+"GitHub 公开测试签名，无法核实发布者。仅接受 F-Droid 签名，请保留数据，不要覆盖安装。";
            case PLAY -> identity+"Google Play 版。此入口仅核验 F-Droid 签名，不要覆盖现有渠道。";
            case CONFLICT -> identity+"共享身份的插件签名不一致。请先核对来源并备份数据，不要覆盖。";
            case UNSUPPORTED -> "本机 Termux 组件需要 Android ARM64。";
            default -> identity+"无法核实 F-Droid 签名。请核对来源并保留原数据。";
        };
    }
    static boolean enabled(Context a){
        return TermuxRunner.granted(a)&&a.getSharedPreferences("agent_driver",0).getBoolean("termux_direct",false);
    }
    static void enable(android.app.Activity a){
        a.getSharedPreferences("agent_driver",0).edit().putBoolean("termux_direct",true).apply();
        if(!TermuxRunner.granted(a))TermuxRunner.request(a);
    }
    static String access(Context a){
        return "Android 命令权限"+(TermuxRunner.granted(a)?"已授予":"未授予")+" · "+
            (enabled(a)?"直接调用已启用":"直接调用未启用")+"。外部调用配置需在 Termux 中确认。";
    }

    static Status classify(boolean arm64,Installed app,List<String> sharedSigners){
        if(!arm64)return new Status(State.UNSUPPORTED,"",0);
        String expected=app==null?FDROID:app.digest();
        String version=app!=null&&app.version()!=null&&app.version().matches("[0-9A-Za-z._+-]{1,64}")?app.version():"";
        long updated=app==null?0:app.updated();
        // A plugin can retain the shared user after removal of the main package.
        for(String cert:sharedSigners){
            if(cert==null||cert.isEmpty()||!cert.equals(expected))return new Status(State.CONFLICT,version,updated);
        }
        if(app==null)return new Status(State.MISSING,"",0);
        State state;
        if(DEBUG.equals(expected))state=State.GITHUB;
        else if(GOOGLE.equals(expected))state=State.PLAY;
        else if(!FDROID.equals(expected))state=State.UNVERIFIED;
        else if(!app.enabled()||app.suspended()||!app.launcher())state=State.DISABLED;
        else state=State.READY;
        return new Status(state,version,updated);
    }

    static String digest(byte[]... signers)throws NoSuchAlgorithmException{
        if(signers==null||signers.length!=1||signers[0]==null||signers[0].length==0)return "";
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(signers[0]));
    }
    private static String current(PackageInfo info)throws NoSuchAlgorithmException{
        var signing=info.signingInfo;
        if(signing==null||signing.hasMultipleSigners())return "";
        var signers=signing.getApkContentsSigners();
        if(signers==null||signers.length!=1||signers[0]==null)return "";
        return digest(signers[0].toByteArray());
    }
    private static PackageInfo find(PackageManager pm,String name){
        try{
            var flags=PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES|
                PackageManager.MATCH_DISABLED_COMPONENTS);
            var info=pm.getPackageInfo(name,flags);
            if(info==null||!name.equals(info.packageName)||info.applicationInfo==null||
                !name.equals(info.applicationInfo.packageName))throw new IllegalStateException();
            return info;
        }catch(PackageManager.NameNotFoundException absent){return null;}
    }
    static Status inspect(Context context){
        try{
            if(!Arrays.asList(Build.SUPPORTED_64_BIT_ABIS).contains("arm64-v8a"))
                return classify(false,null,List.of());
            var pm=context.getPackageManager();
            var main=find(pm,NAME);
            var shared=new ArrayList<String>();
            for(String suffix:PLUGINS){
                var plugin=find(pm,NAME+"."+suffix);
                if(plugin!=null&&(NAME.equals(plugin.sharedUserId)||
                    main!=null&&plugin.applicationInfo.uid==main.applicationInfo.uid))shared.add(current(plugin));
            }
            if(main==null)return classify(true,null,shared);
            var app=main.applicationInfo;
            var launch=pm.getLaunchIntentForPackage(NAME);
            var entry=launch==null?null:launch.resolveActivityInfo(pm,0);
            boolean available=entry!=null&&NAME.equals(entry.packageName)&&entry.enabled&&entry.exported&&
                entry.applicationInfo!=null&&entry.applicationInfo.uid==app.uid;
            return classify(true,new Installed(current(main),main.versionName,main.lastUpdateTime,
                app.enabled,(app.flags&ApplicationInfo.FLAG_SUSPENDED)!=0,available),shared);
        }catch(RuntimeException|NoSuchAlgorithmException unavailable){
            return new Status(State.UNVERIFIED,"",0);
        }
    }
}
