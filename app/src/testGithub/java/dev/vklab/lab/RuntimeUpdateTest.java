package dev.vklab.lab;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.UnaryOperator;
import static java.nio.charset.StandardCharsets.UTF_8;

/** All metadata/transport synthetic. The two local QA files are signed Android APKs. */
public final class RuntimeUpdateTest {
    static final String PKG="dev.vklab.lab.cliproof", VERSION="0.19.1";
    static final String[] ARM={"arm64-v8a"};
    static final String NAME="VicoFun-Runtime-ARM64.apk";
    static int passed;
    static void ok(boolean value){if(!value)throw new AssertionError();passed++;}
    interface Work{void run()throws IOException;}
    static void blocked(Work f)throws IOException{
        try{f.run();}catch(IOException expected){passed++;return;}
        throw new AssertionError("accepted invalid input");
    }
    static String asset(int id,String name,long size,String sha){
        return "{\"id\":"+id+",\"name\":\""+name+"\",\"state\":\"uploaded\",\"url\":\""
          +GithubRelease.ASSETS+id+"\",\"size\":"+size+",\"digest\":\"sha256:"+sha+"\"}";
    }
    static final class Mock implements GithubRelease.Transport{
        final File runtime;
        final String signer;
        final String update;
        final String hostAsset, component;
        int transfers;
        boolean extra,badStream;
        UnaryOperator<String> metadata=x->x;
        Mock(File host,File runtime,String signer)throws IOException{
            this.runtime=runtime; this.signer=signer;
            String sha=UpdateApk.digest(host);
            update=("""
              {"schema":1,"channel":"stable","versionCode":73,"versionName":"0.19.1","packageName":"%s",
               "signerSha256":"%s","notes":"","apks":[{"assetId":2,"abi":"arm64-v8a","size":%d,"sha256":"%s"}]}""")
               .formatted(PKG,signer,host.length(),sha);
            hostAsset=asset(2,"host.apk",host.length(),sha);
            component=asset(3,NAME,runtime.length(),UpdateApk.digest(runtime));
        }
        public InputStream open(String url)throws IOException{
            var payload=(extra?update.replace("\"schema\":1","\"runtime\":3,\"schema\":1"):update).getBytes(UTF_8);
            if(GithubRelease.LATEST.equals(url)){
                var descriptor=asset(1,"vicofun-update.json",payload.length,UpdateApk.sha256(payload));
                var data="{\"draft\":false,\"prerelease\":false,\"tag_name\":\"v0.19.1\",\"assets\":["+
                    descriptor+","+hostAsset+","+component+"]}";
                return new ByteArrayInputStream(metadata.apply(data).getBytes(UTF_8));
            }
            if((GithubRelease.ASSETS+"1").equals(url))return new ByteArrayInputStream(payload);
            if((GithubRelease.ASSETS+"3").equals(url)){
                transfers++;
                return badStream?new ByteArrayInputStream(new byte[]{1,2,3}):new FileInputStream(runtime);
            }
            throw new AssertionError("unexpected route");
        }
        GithubRelease.RuntimeOffer offer()throws IOException{
            return new GithubRelease(this).inspect(PKG,signer,ARM).runtime(73,VERSION,ARM);
        }
    }
    public static void main(String[] args)throws Exception{
        File host=new File(args[0]),runtime=new File(args[1]),cache=new File(args[2]);
        String signer=args[3];
        var m=new Mock(host,runtime,signer);
        var api=new GithubRelease(m);
        var hostInfo=api.check(PKG,72,signer,ARM);
        UpdateApk.verify(host,hostInfo,PKG,72,signer,ARM,36);
        ok(api.check(PKG,73,signer,ARM)==null);
        var view=api.inspect(PKG,signer,ARM);
        ok(view.runtime(72,VERSION,ARM)==null);
        ok(view.runtime(74,VERSION,ARM)==null);
        ok(view.runtime(73,"0.19.2",ARM)==null);
        ok(view.runtime(73,VERSION,new String[]{"x86_64"})==null);
        m.metadata=x->x.replace(","+m.component,"");
        ok(m.offer()==null);
        m.metadata=x->x.replace(","+m.hostAsset,"");
        blocked(m::offer);
        m.metadata=x->x.replace(m.component,m.component+","+m.component.replace("\"id\":3","\"id\":4"));
        blocked(m::offer);
        m.metadata=x->x.replace(NAME,NAME.toLowerCase(Locale.ROOT));
        blocked(m::offer);
        m.metadata=x->x.replace(GithubRelease.ASSETS+"3","https://example.invalid/");
        blocked(m::offer);
        ok(api.check(PKG,72,signer,ARM)!=null);
        m.metadata=x->x.replace("v0.19.1","runtime-only");
        blocked(m::offer);
        m.metadata=x->x.replace(m.component,m.component.replace("sha256:","sha1:"));
        blocked(m::offer);
        m.metadata=x->x.replace(m.component,m.component.replace("uploaded","new"));
        blocked(m::offer);
        m.metadata=x->x.replace("host.apk",NAME).replace(","+m.component,"");
        blocked(m::offer);
        m.metadata=x->x;
        m.extra=true;
        blocked(m::offer);
        m.extra=false;
        ok(m.transfers==0);
        m.badStream=true;
        blocked(()->m.offer().download(cache,null));
        m.badStream=false;
        var offer=m.offer();
        File received=offer.download(cache,null);
        try{
            ok(m.transfers==2&&received.length()==runtime.length());
            var info=RuntimeUpdate.verify(received,offer,PKG,73,VERSION,signer,0,3,ARM,36);
            ok(info.code()==10&&info.version().equals("0.180.0.10")&&info.packageName().equals(PKG+".runtime"));
            blocked(()->RuntimeUpdate.verify(received,offer,PKG,73,VERSION,signer,11,3,ARM,36));
            blocked(()->RuntimeUpdate.verify(received,offer,PKG,73,VERSION,signer,10,3,ARM,36));
            blocked(()->RuntimeUpdate.verify(received,offer,PKG,73,VERSION,signer,0,4,ARM,36));
            blocked(()->RuntimeUpdate.verify(received,offer,PKG,73,VERSION,"a".repeat(64),0,3,ARM,36));
            blocked(()->RuntimeUpdate.verify(received,offer,PKG,72,VERSION,signer,0,3,ARM,36));
            blocked(()->RuntimeUpdate.verify(received,offer,"dev.vklab.lab",73,VERSION,signer,0,3,ARM,36));
            var oldRuntime=new File(args[5]);
            var legacyCert=args[6];
            var legacy=new Mock(host,oldRuntime,legacyCert);
            var legacyOffer=legacy.offer();
            try{
                RuntimeUpdate.verify(oldRuntime,legacyOffer,PKG,73,VERSION,legacyCert,0,3,ARM,36);
                throw new AssertionError("accepted helper-incompatible runtime");
            }catch(IOException expected){ok("Runtime version".equals(expected.getMessage()));}
            try(var zip=new java.util.zip.ZipFile(oldRuntime)){blocked(()->RuntimeUpdate.requirePayload(zip));}
            var previous=new File(args[4]);
            var wrongPackage=new Mock(host,previous,signer);
            blocked(()->RuntimeUpdate.verify(previous,wrongPackage.offer(),PKG,73,VERSION,signer,0,3,ARM,36));
            var wrong=new Mock(host,runtime,"c".repeat(64));
            blocked(()->RuntimeUpdate.verify(received,wrong.offer(),PKG,73,VERSION,wrong.signer,0,3,ARM,36));
            blocked(()->RuntimeUpdate.verify(host,offer,PKG,73,VERSION,signer,0,3,ARM,36));
        }finally{ Files.delete(received.toPath()); }
        System.out.println("RuntimeUpdateTest PASS "+passed+" offline checks with QA APKs");
    }
}
