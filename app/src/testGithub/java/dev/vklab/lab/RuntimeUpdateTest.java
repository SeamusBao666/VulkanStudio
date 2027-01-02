package dev.vklab.lab;

import java.io.*;
import java.nio.file.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;
import java.util.function.UnaryOperator;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Synthetic transport. Arguments: signed Host 74, Runtime 15, cache, signer,
 * signed old Tools, Runtime 14, Runtime 14 signer, optionally Runtime 10. */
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
        final String hostSha, runtimeRow;
        final String signer;
        final String update;
        final String hostAsset, component;
        int transfers,indexRequests;
        byte[] index;
        File tools;
        boolean extra,badStream;
        UnaryOperator<String> metadata=x->x;
        Mock(File host,File runtime,String signer)throws IOException{
            this.runtime=runtime; this.signer=signer;
            String sha=hostSha=UpdateApk.digest(host);
            runtimeRow=component("runtime",3,runtime,15,"0.180.0.15",3,signer,"{}");
            update=("""
              {"schema":1,"channel":"stable","versionCode":74,"versionName":"0.19.1","packageName":"%s",
               "signerSha256":"%s","notes":"","apks":[{"assetId":2,"abi":"arm64-v8a","size":%d,"sha256":"%s"}]}""")
               .formatted(PKG,signer,host.length(),sha);
            hostAsset=asset(2,"host.apk",host.length(),sha);
            component=asset(3,NAME,runtime.length(),UpdateApk.digest(runtime));
        }
        public InputStream open(String url)throws IOException{
            var payload=(extra?update.replace("\"schema\":1","\"runtime\":3,\"schema\":1"):update).getBytes(UTF_8);
            if((GithubRelease.ASSETS+"4").equals(url)&&index!=null){
                indexRequests++;
                return new ByteArrayInputStream(index);
            }
            if((GithubRelease.ASSETS+"5").equals(url)&&tools!=null){
                transfers++;
                return new FileInputStream(tools);
            }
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
            index=("{\"schema\":1,\"hostSha256\":\""+hostSha+"\",\"runtimeSupport\":{\"min\":11,\"max\":15,\"protocol\":3},\"components\":["+
                runtimeRow+"]}").getBytes(UTF_8);
            String descriptor=asset(4,"vicofun-components.json",index.length,UpdateApk.sha256(index));
            var saved=metadata;
            metadata=x->saved.apply(x.replace("]}",","+descriptor+"]}"));
            try{
                return new GithubRelease(this).inspect(PKG,signer,ARM)
                    .plan(74,VERSION,ARM,3,new GithubRelease.InstalledRuntime(0,0)).offers().get(0);
            }finally{metadata=saved;}
        }
    }
    // Modify only the in-memory binary manifest after verifying the real signed APK.
    static void checkLease(File apk)throws Exception{
        byte[] bytes;
        try(var zip=new java.util.zip.ZipFile(apk)){
            bytes=zip.getInputStream(zip.getEntry("AndroidManifest.xml")).readAllBytes();
        }
        var xml=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        // The lease is the sole three-attribute start element in this fixture.
        int at=8;
        while(at<bytes.length&&(xml.getShort(at)!=0x102||xml.getShort(at+28)!=3))
            at+=xml.getInt(at+4);
        ok(at<bytes.length);
        int end=at+xml.getInt(at+4);
        ok(xml.getShort(end)==0x103);
        end+=xml.getInt(end+4);
        for(int copies:new int[]{0,2}){
            var altered=ByteBuffer.allocate(bytes.length+(copies-1)*(end-at)).order(ByteOrder.LITTLE_ENDIAN);
            altered.put(bytes,0,at);
            for(int n=0;n<copies;n++)altered.put(bytes,at,end-at);
            altered.put(bytes,end,bytes.length-end).putInt(4,altered.capacity()).flip();
            rejectManifest(altered);
        }
        int attrs=at+16+xml.getShort(at+24);
        for(int n=0;n<3;n++){
            var changed=ByteBuffer.wrap(bytes.clone()).order(ByteOrder.LITTLE_ENDIAN);
            int value=attrs+n*xml.getShort(at+26)+16;
            // Corrupt each of the name, permission and exported values independently.
            changed.putInt(value,xml.get(value-1)==0x12?0:xml.getInt(at+20));
            rejectManifest(changed);
        }
    }
    static void rejectManifest(ByteBuffer xml)throws Exception{
        try{RuntimeUpdate.manifest(xml,PKG+".runtime",3);}
        catch(IOException rejected){passed++;return;}
        throw new AssertionError("accepted invalid lease");
    }
    static String component(String id,int asset,File file,int code,String version,int protocol,
                            String signer,String deps)throws IOException{
        return """
            {"id":"%s","assetId":%d,"packageName":"%s.%s","versionCode":%d,"versionName":"%s",
             "signerSha256":"%s","sha256":"%s","size":%d,"abi":"arm64-v8a","protocol":%d,
             "minHost":74,"maxHost":81,"requires":%s,"distribution":"vicofun-signed"}"""
            .formatted(id,asset,PKG,id,code,version,signer,UpdateApk.digest(file),file.length(),protocol,deps);
    }

    static void components(File host,File runtime,File tools,String signer,File cache)throws Exception{
        var m=new Mock(host,runtime,signer);
        var api=new GithubRelease(m);
        var absent=new GithubRelease.InstalledRuntime(0,0);
        var v13=new GithubRelease.InstalledRuntime(13,3);
        var v14=new GithubRelease.InstalledRuntime(14,3);
        var v15=new GithubRelease.InstalledRuntime(15,3);
        var legacy=api.inspect(PKG,signer,ARM).plan(74,VERSION,ARM,3,absent).offers();
        ok(legacy.isEmpty()); // Unversioned releases cannot guarantee bundled search.
        String runtimeRow=m.runtimeRow;
        String toolRow=component("tools",5,tools,1,"1",1,signer,"{}");
        String toolAsset=asset(5,"VicoFun-Tools-ARM64.apk",tools.length(),UpdateApk.digest(tools));
        String data="{\"schema\":1,\"hostSha256\":\""+UpdateApk.digest(host)+"\",\"runtimeSupport\":{\"min\":11,\"max\":15,\"protocol\":3},\"components\":["+
            toolRow+","+runtimeRow+"]}";
        m.tools=tools;
        m.index=data.getBytes(UTF_8);
        m.metadata=x->x.replace(m.component,m.component+","+toolAsset+","+
            asset(4,"vicofun-components.json",m.index.length,UpdateApk.sha256(m.index)));
        ok(api.check(PKG,73,signer,ARM)!=null&&m.indexRequests==0);
        var release=api.inspect(PKG,signer,ARM);
        ok(release.plan(73,VERSION,ARM,3,absent).step()==GithubRelease.Step.HOST);
        ok(release.plan(74,"other",ARM,3,v13).offers().isEmpty());
        ok(release.plan(74,VERSION,new String[]{"x86_64"},3,v13).offers().isEmpty()&&m.indexRequests==0);
        var rows=release.plan(74,VERSION,ARM,3,v13).offers();
        ok(rows.size()==1&&m.transfers==0&&m.indexRequests==1);
        var engine=rows.get(0);
        ok(engine.packageName.equals(PKG+".runtime")&&engine.offered(13)&&engine.offered(14));
        ok(!engine.offered(15)&&!engine.offered(16)&&!engine.offered(-1));
        // Only the host changes when the current runtime is usable on both versions.
        var hostOnly=release.plan(73,"0.19.0",ARM,3,v13);
        ok(hostOnly.step()==GithubRelease.Step.HOST&&hostOnly.offers().isEmpty());
        var independent=release.plan(74,VERSION,ARM,3,v14);
        ok(independent.step()==GithubRelease.Step.COMPONENTS&&independent.offers().size()==1
            &&independent.offers().get(0).kind==GithubRelease.Component.RUNTIME);
        ok(release.plan(74,VERSION,ARM,3,v15).offers().isEmpty());
        ok(release.plan(74,VERSION,ARM,3,absent).offers().size()==1);
        ok(release.plan(73,VERSION,ARM,3,new GithubRelease.InstalledRuntime(16,3)).step()==GithubRelease.Step.BLOCKED);
        ok(release.plan(73,VERSION,ARM,3,new GithubRelease.InstalledRuntime(13,2)).step()==GithubRelease.Step.BLOCKED);
        String needs=data.replace("\"min\":11","\"min\":14");
        m.index=needs.getBytes(UTF_8); // Host 74 needs 14 but the new runtime needs 74. Neither may go first.
        var blocked=api.inspect(PKG,signer,ARM).plan(73,"0.19.0",ARM,3,v13);
        ok(blocked.step()==GithubRelease.Step.BLOCKED&&blocked.offers().isEmpty());
        m.index=needs.replace("\"minHost\":74","\"minHost\":73").getBytes(UTF_8);
        var retry=api.inspect(PKG,signer,ARM);
        var first=retry.plan(73,"0.19.0",ARM,3,v13);
        ok(first.step()==GithubRelease.Step.RUNTIME_FIRST&&first.offers().size()==1);
        var bridge=first.offers().get(0);
        ok(bridge.kind==GithubRelease.Component.RUNTIME&&bridge.code==15);
        ok(RuntimeUpdate.verify(runtime,bridge,PKG,73,"0.19.0",signer,13,3,ARM,36).code()==15);
        blocked(()->RuntimeUpdate.verify(runtime,bridge,PKG,72,"0.19.0",signer,13,3,ARM,36));
        // Cancel leaves the same step. Re-read the installed state after a successful upgrade or removal.
        ok(retry.plan(73,"0.19.0",ARM,3,v13).step()==GithubRelease.Step.RUNTIME_FIRST);
        ok(retry.plan(73,"0.19.0",ARM,3,v14).step()==GithubRelease.Step.HOST);
        ok(retry.plan(73,"0.19.0",ARM,3,absent).step()==GithubRelease.Step.HOST);
        m.index=data.replace(toolRow,toolRow.replace("\"requires\":{}","\"requires\":{\"runtime\":14}")).getBytes(UTF_8);
        var dependency=api.inspect(PKG,signer,ARM);
        ok(dependency.plan(74,VERSION,ARM,3,v13).offers().size()==1);
        ok(dependency.plan(74,VERSION,ARM,3,v14).offers().get(0).kind==GithubRelease.Component.RUNTIME);
        ok(dependency.plan(74,VERSION,ARM,3,v15).offers().isEmpty());
        ok(m.transfers==0);
        ok(RuntimeUpdate.verify(runtime,engine,PKG,74,VERSION,signer,14,3,ARM,36).code()==15);
        File received=engine.download(cache,null);
        try{
            ok(m.transfers==1&&RuntimeUpdate.verify(received,engine,PKG,74,VERSION,signer,0,3,ARM,36).code()==15);
            blocked(()->RuntimeUpdate.verify(received,engine,PKG,74,VERSION,signer,15,3,ARM,36));
            blocked(()->RuntimeUpdate.verify(received,engine,PKG,74,VERSION,signer,0,3,new String[]{"x86_64"},36));
            blocked(()->RuntimeUpdate.verify(tools,engine,PKG,74,VERSION,signer,0,3,ARM,36));
        }finally{Files.delete(received.toPath());}
        for(String bad:List.of(
            data.replace("vicofun-signed","external"),data.replace("tools","antigravity"),
            data.replace(toolRow,runtimeRow),data.replace(signer,"0".repeat(64)),
            data.replace("\"requires\":{}","\"requires\":{\"runtime\":13}"),data.replace("\"assetId\":5","\"assetId\":3"),
            data.replace(".tools",".runtime"),data.replace("hostSha256","other"),
            data.replace("\"size\":"+tools.length(),"\"size\":2"),
            data.replace(UpdateApk.digest(tools),"f".repeat(64)),data.replace("\"schema\":1","\"schema\":1,\"schema\":1"))){
            m.index=bad.getBytes(UTF_8);
            blocked(()->api.inspect(PKG,signer,ARM).plan(74,VERSION,ARM,3,v13).offers());
        }
        for(String unsupported:List.of(toolRow.replace("\"protocol\":1","\"protocol\":2"),
            toolRow.replace("arm64-v8a","x86_64"),toolRow.replace("\"minHost\":74","\"minHost\":75"),
            toolRow.replace("\"minHost\":74,\"maxHost\":81","\"minHost\":71,\"maxHost\":73"))){
            m.index=data.replace(toolRow,unsupported).getBytes(UTF_8);
            var only=api.inspect(PKG,signer,ARM).plan(74,VERSION,ARM,3,v13).offers();
            ok(only.size()==1&&only.get(0).kind==GithubRelease.Component.RUNTIME);
        }
        m.index=data.replace("\"versionCode\":1,","\"versionCode\":2,").getBytes(UTF_8);
        var changed=api.inspect(PKG,signer,ARM).plan(74,VERSION,ARM,3,v13).offers();
        ok(changed.size()==1&&changed.get(0).kind==GithubRelease.Component.RUNTIME);
        blocked(()->release.plan(74,VERSION,ARM,3,v13).offers()); // previously pinned index changed
        ok(m.transfers==1);
    }
    public static void main(String[] args)throws Exception{
        File host=new File(args[0]),runtime=new File(args[1]),cache=new File(args[2]);
        String signer=args[3];
        var m=new Mock(host,runtime,signer);
        var api=new GithubRelease(m);
        var hostInfo=api.check(PKG,72,signer,ARM);
        UpdateApk.verify(host,hostInfo,PKG,72,signer,ARM,36);
        ok(api.check(PKG,74,signer,ARM)==null);
        var view=api.inspect(PKG,signer,ARM);
        var absent=new GithubRelease.InstalledRuntime(0,0);
        ok(view.plan(72,VERSION,ARM,3,absent).offers().isEmpty());
        ok(view.plan(75,VERSION,ARM,3,absent).offers().isEmpty());
        ok(view.plan(74,"0.19.2",ARM,3,absent).offers().isEmpty());
        ok(view.plan(74,VERSION,new String[]{"x86_64"},3,absent).offers().isEmpty());
        m.metadata=x->x.replace(","+m.component,"");
        blocked(m::offer);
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
            var info=RuntimeUpdate.verify(received,offer,PKG,74,VERSION,signer,0,3,ARM,36);
            ok(info.code()==15&&info.version().equals("0.180.0.15")&&info.packageName().equals(PKG+".runtime"));
            blocked(()->RuntimeUpdate.verify(received,offer,PKG,74,VERSION,signer,15,3,ARM,36));
            blocked(()->RuntimeUpdate.verify(received,offer,PKG,74,VERSION,signer,16,3,ARM,36));
            ok(info.equals(RuntimeUpdate.verify(received,offer,PKG,74,VERSION,signer,10,3,ARM,36)));
            checkLease(received);
            if(args.length>7){
                var v10=new File(args[7]);
                var older=new Mock(host,v10,signer);
                try{
                    RuntimeUpdate.verify(v10,older.offer(),PKG,74,VERSION,signer,0,3,ARM,36);
                    throw new AssertionError("accepted runtime without a lease");
                }catch(IOException expected){ok("Runtime version".equals(expected.getMessage()));}
            }
            blocked(()->RuntimeUpdate.verify(received,offer,PKG,74,VERSION,signer,0,4,ARM,36));
            blocked(()->RuntimeUpdate.verify(received,offer,PKG,74,VERSION,"a".repeat(64),0,3,ARM,36));
            blocked(()->RuntimeUpdate.verify(received,offer,PKG,72,VERSION,signer,0,3,ARM,36));
            blocked(()->RuntimeUpdate.verify(received,offer,"dev.vklab.lab",74,VERSION,signer,0,3,ARM,36));
            var oldRuntime=new File(args[5]);
            var legacyCert=args[6];
            var legacy=new Mock(host,oldRuntime,legacyCert);
            var legacyOffer=legacy.offer();
            try{
                RuntimeUpdate.verify(oldRuntime,legacyOffer,PKG,74,VERSION,legacyCert,0,3,ARM,36);
                throw new AssertionError("accepted helper-incompatible runtime");
            }catch(IOException expected){ok("Runtime version".equals(expected.getMessage()));}
            try(var zip=new java.util.zip.ZipFile(oldRuntime)){blocked(()->RuntimeUpdate.requirePayload(zip));}
            var previous=new File(args[4]);
            var wrongPackage=new Mock(host,previous,signer);
            blocked(()->RuntimeUpdate.verify(previous,wrongPackage.offer(),PKG,74,VERSION,signer,0,3,ARM,36));
            var wrong=new Mock(host,runtime,"c".repeat(64));
            blocked(()->RuntimeUpdate.verify(received,wrong.offer(),PKG,74,VERSION,wrong.signer,0,3,ARM,36));
            blocked(()->RuntimeUpdate.verify(host,offer,PKG,74,VERSION,signer,0,3,ARM,36));
        }finally{ Files.delete(received.toPath()); }
        components(host,runtime,new File(args[4]),signer,cache);
        System.out.println("RuntimeUpdateTest PASS "+passed+" offline checks with QA APKs");
    }
}
