package dev.vklab.lab;

import android.net.*;
import android.os.*;
import android.util.Base64;
import java.io.*;
import java.security.*;
import java.security.spec.MGF1ParameterSpec;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;
import static dev.vklab.lab.StudioAiChecks.check;

/** One use, QA instrumentation only. The public challenge travels over the signed test runner.
 * No vendor secrets in shell arguments, files, logs, result Bundles or the runtime APK. */
final class CliCloudChecks {
    static void receive(StudioAiChecks test,boolean live)throws Exception{
        receive(test,live,ApiVendor.DEEPSEEK);
    }
    static void receive(StudioAiChecks test,boolean live,ApiVendor vendor)throws Exception{
        check(EnumSet.of(ApiVendor.DEEPSEEK,ApiVendor.GLM,ApiVendor.GEMINI).contains(vendor),"vendor");
        var ctx=test.getTargetContext();
        check(BuildConfig.CLI_RUNTIME&&"dev.vklab.lab.cliproof".equals(ctx.getPackageName())
            &&(ctx.getApplicationInfo().flags&android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)==0,"test identity");
        check(!vendor.ready()&&!ApiKeyStorage.saved(ctx,vendor),"QA account");
        ChatGptAuth.protectProcess();
        var gen=KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        var pair=gen.generateKeyPair();
        String socket="vfproof"+UUID.randomUUID().toString().replace("-","");
        try(var incoming=new LocalServerSocket(socket)){
            var publicData=new Bundle();
            publicData.putString("challenge",socket+"."+Base64.encodeToString(pair.getPublic().getEncoded(),Base64.NO_WRAP));
            test.sendStatus(1,publicData);
            new Handler(Looper.getMainLooper()).postDelayed(()->{try{incoming.close();}catch(Exception ignored){}},25000);
            try(var connection=incoming.accept()){
                check(connection.getPeerCredentials().getUid()==2000,"adb");
                connection.setSoTimeout(8000);
                byte[] encrypted=new byte[256];
                new DataInputStream(connection.getInputStream()).readFully(encrypted);
                var cipher=Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
                cipher.init(Cipher.DECRYPT_MODE,pair.getPrivate(),new OAEPParameterSpec("SHA-256","MGF1",MGF1ParameterSpec.SHA256,PSource.PSpecified.DEFAULT));
                byte[] plain=cipher.doFinal(encrypted);
                try{
                    String value=new String(plain,java.nio.charset.StandardCharsets.US_ASCII);
                    check(value.equals("offline-handoff-test")==!live,"handoff");
                    vendor.configure(value);
                }finally{Arrays.fill(plain,(byte)0);}
            }
        }
    }
}
