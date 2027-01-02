package dev.vklab.lab;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.security.MessageDigest;
import java.util.*;
import org.json.JSONObject;

/** Host-owned inventory. No caller-provided packages, paths, links or signer overrides. */
final class RuntimeManager {
    private RuntimeManager(){}
    static final String CATALOG="vicofun-components.json";
    record Entry(String id,String packageName,int versionCode,String versionName,
            String signerSha256,String abi,long size,String sha256,int protocol){}
    // Missing is exactly zero. Unknown, shared-UID or mismatched packages are never "missing".
    record Status(String packageName,long code,String version,int uid,long updated,
            boolean enabled,boolean trusted){}
    static boolean known(String kind){
        return "runtime".equals(kind)||"dsh".equals(kind);
    }
    private static String signer(PackageInfo app)throws Exception{
        var signing=app.signingInfo;
        if(signing==null||signing.hasMultipleSigners()||signing.hasPastSigningCertificates())
            throw new IOException("Ambiguous package identity");
        var certs=signing.getApkContentsSigners();
        if(certs==null||certs.length!=1)throw new IOException("Missing signer");
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(certs[0].toByteArray()));
    }
    static Status installed(Context context,String kind){
        // Old Tools may be inspected for removal only. It is never installable by this host.
        if(!known(kind)&&!"tools".equals(kind))throw new IllegalArgumentException();
        var pm=context.getPackageManager();
        String host=context.getPackageName(),pkg=host+"."+kind;
        int flags=PackageManager.GET_SIGNING_CERTIFICATES|PackageManager.MATCH_DISABLED_COMPONENTS;
        try{
            var local=pm.getPackageInfo(host,flags);
            PackageInfo other;
            try{other=pm.getPackageInfo(pkg,flags);}
            catch(PackageManager.NameNotFoundException absent){return new Status(pkg,0,"",0,0,false,false);}
            var app=other.applicationInfo;
            if(app!=null&&pkg.equals(app.packageName)&&pkg.equals(other.packageName)
                    &&app.uid!=context.getApplicationInfo().uid&&other.lastUpdateTime>0
                    &&other.getLongVersionCode()>0&&other.sharedUserId==null
                    &&Arrays.equals(pm.getPackagesForUid(app.uid),new String[]{pkg})
                    &&signer(local).equals(signer(other))){
                return new Status(pkg,other.getLongVersionCode(),Objects.toString(other.versionName,""),
                        app.uid,other.lastUpdateTime,app.enabled,true);
            }
        }catch(Exception unavailable){/* No action on an uncertain identity. */}
        return new Status(pkg,-1,"",0,0,false,false);
    }
    // This asset is part of the signed host. Never use an index picked alongside the APK.
    static Entry expected(Context context,String kind){
        if(!known(kind))return null;
        try(var in=context.getAssets().open(CATALOG)){
            var ours=context.getPackageManager().getPackageInfo(context.getPackageName(),PackageManager.GET_SIGNING_CERTIFICATES);
            return parse(in.readNBytes(8193),context.getPackageName(),signer(ours),Build.SUPPORTED_ABIS,kind);
        }catch(Exception unavailable){return null;}
    }
    static Entry parse(byte[] input,String host,String signer,String[] abis,String kind)throws IOException{
        try{
            require(input.length>0&&input.length<=8192&&known(kind)&&signer.matches("[a-f0-9]{64}"));
            var json=new JSONObject(new String(input,java.nio.charset.StandardCharsets.UTF_8));
            require(json.length()==3&&number(json,"schema")==1&&host.equals(json.get("hostPackage")));
            var rows=json.getJSONArray("components");
            require(rows.length()>=1&&rows.length()<=2);
            var ids=new HashSet<String>();
            var hashes=new HashSet<String>();
            Entry result=null;
            for(int i=0;i<rows.length();i++){
                var row=rows.getJSONObject(i);
                var id=(String)row.get("id");
                var abi=(String)row.get("abi");
                var version=(String)row.get("versionName");
                var sha=(String)row.get("sha256");
                int code=number(row,"versionCode"),wire=number(row,"protocol"),size=number(row,"size");
                require(row.length()==9&&known(id)&&ids.add(id)&&signer.equals(row.get("signerSha256"))
                        &&(host+"."+id).equals(row.get("packageName"))&&version.matches("[0-9A-Za-z][0-9A-Za-z._+-]{0,63}")
                        &&size<=2_000_000_000&&sha.matches("[a-f0-9]{64}")&&hashes.add(sha)
                        &&("arm64-v8a".equals(abi)||"dsh".equals(id)&&"x86_64".equals(abi))
                        &&wire==("runtime".equals(id)?3:1)&&("dsh".equals(id)?code==2:code>=15));
                if(kind.equals(id)&&Arrays.asList(abis).contains(abi))
                    result=new Entry(id,host+"."+id,code,version,signer,abi,size,sha,wire);
            }
            return result;
        }catch(Exception invalid){throw new IOException("Invalid bundled component inventory",invalid);}
    }
    private static int number(JSONObject row,String key)throws Exception{
        Object value=row.get(key);
        require(value instanceof Integer||value instanceof Long);
        long n=((Number)value).longValue();
        require(n>0&&n<=2_100_000_000L);
        return (int)n;
    }
    private static void require(boolean valid)throws IOException{
        if(!valid)throw new IOException("Invalid component record");
    }
    // Dedicated directory only. Never descend into subdirectories or follow a link.
    static boolean clearCache(File directory){
        try{
            var path=directory.toPath();
            if(Files.notExists(path,LinkOption.NOFOLLOW_LINKS))return true;
            if(!Files.isDirectory(path,LinkOption.NOFOLLOW_LINKS))return false;
            try(var files=Files.newDirectoryStream(path)){
                for(var file:files)if(file.getFileName().toString().matches("vicofun-update-[0-9]+[.]apk")
                        &&Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS))Files.deleteIfExists(file);
            }
            return true;
        }catch(IOException|RuntimeException failed){return false;}
    }
}
