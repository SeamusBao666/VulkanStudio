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
                if(GithubRelease.LATEST.equals(url)){
                    String json="{\"draft\":false,\"prerelease\":false,\"tag_name\":\"v"+self.versionName+"\",\"assets\":["+
                        asset(1,"vicofun-update.json",bytes.length,UpdateApk.sha256(bytes))+","+
                        asset(2,"host.apk",file.length(),sha)+","+
                        asset(3,"VicoFun-Runtime-ARM64.apk",150099052,"a".repeat(64))+"]}";
                    return new ByteArrayInputStream(json.getBytes(UTF_8));
                }
                if((GithubRelease.ASSETS+"1").equals(url))return new ByteArrayInputStream(bytes);
                throw new IOException("No APK data in local menu test");
            }catch(PackageManager.NameNotFoundException e){throw new IOException(e);}
        });
    }
}
