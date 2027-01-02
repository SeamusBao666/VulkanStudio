package dev.vklab.lab;

import java.io.*;
import android.content.pm.PackageManager;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Only the separate check-updates test variant. No platform network transport or APK bytes. */
final class UpdateSource {
    private static String asset(int id,String name,long size,String sha){
        return "{\"id\":"+id+",\"name\":\""+name+"\",\"state\":\"uploaded\",\"url\":\""+
            GithubRelease.ASSETS+id+"\",\"size\":"+size+",\"digest\":\"sha256:"+sha+"\"}";
    }
    private static String component(String id,int asset,long size,String digest,int code,String version,
                                    int protocol,String requires,String pkg,String signer){
        return String.format(java.util.Locale.ROOT,"""
            {"id":"%s","assetId":%d,"packageName":"%s.%s","versionCode":%d,"versionName":"%s",
             "signerSha256":"%s","sha256":"%s","size":%d,"abi":"arm64-v8a","protocol":%d,
             "minHost":74,"maxHost":2100000000,"distribution":"vicofun-signed","requires":%s}""",
            id,asset,pkg,id,code,version,signer,digest,size,protocol,requires);
    }
    static GithubRelease create(StudioActivity host){
        if(!"dev.vklab.lab.cliproof".equals(host.getPackageName()))throw new IllegalStateException();
        return new GithubRelease(url->{
            try{
                var self=host.getPackageManager().getPackageInfo(host.getPackageName(),PackageManager.GET_SIGNING_CERTIFICATES);
                var signer=UpdateApk.sha256(self.signingInfo.getApkContentsSigners()[0].toByteArray());
                var file=new File(self.applicationInfo.sourceDir);
                String sha=UpdateApk.digest(file);
                String descriptor="{\"schema\":1,\"channel\":\"stable\",\"versionCode\":"+self.getLongVersionCode()+
                    ",\"versionName\":\""+self.versionName+"\",\"packageName\":\""+self.packageName+
                    "\",\"signerSha256\":\""+signer+"\",\"notes\":\"\",\"apks\":[{\"assetId\":2,"+
                    "\"abi\":\"arm64-v8a\",\"size\":"+file.length()+",\"sha256\":\""+sha+"\"}]}";
                byte[] bytes=descriptor.getBytes(UTF_8);
                String runtime="a".repeat(64),dsh="b".repeat(64);
                byte[] index=("{\"schema\":1,\"hostSha256\":\""+sha+"\",\"runtimeSupport\":{\"min\":11,\"max\":99,\"protocol\":3},\"components\":["+
                    component("runtime",3,158100000,runtime,15,"0.180.0.15",3,"{}",self.packageName,signer)+","+
                    component("dsh",5,68093298,dsh,2,"0.4.0-rc.2.2",1,"{}",self.packageName,signer)+"]}").getBytes(UTF_8);
                if(GithubRelease.LATEST.equals(url)){
                    String json="{\"draft\":false,\"prerelease\":false,\"tag_name\":\"v"+self.versionName+"\",\"assets\":["+
                        asset(1,"vicofun-update.json",bytes.length,UpdateApk.sha256(bytes))+","+
                        asset(2,"host.apk",file.length(),sha)+","+
                        asset(3,"VicoFun-Runtime-ARM64.apk",158100000,runtime)+","+
                        asset(4,"vicofun-components.json",index.length,UpdateApk.sha256(index))+","+
                        asset(5,"VicoFun-DSH-ARM64.apk",68093298,dsh)+"]}";
                    return new ByteArrayInputStream(json.getBytes(UTF_8));
                }
                if((GithubRelease.ASSETS+"1").equals(url))return new ByteArrayInputStream(bytes);
                if((GithubRelease.ASSETS+"4").equals(url))return new ByteArrayInputStream(index);
                throw new IOException("No APK data in local menu test");
            }catch(PackageManager.NameNotFoundException e){throw new IOException(e);}
        });
    }
}
