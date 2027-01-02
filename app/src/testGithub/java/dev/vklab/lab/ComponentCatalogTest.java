package dev.vklab.lab;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** JVM only. Host inventory + one real signed APK, no device, login, network or install. */
public final class ComponentCatalogTest {
    private static int checks;
    private static void check(boolean ok){if(!ok)throw new AssertionError("check "+(checks+1));checks++;}
    interface Test{void run()throws IOException;}
    static void denied(Test action){
        try{action.run();throw new AssertionError("unexpected acceptance "+(checks+1));}
        catch(IOException correct){checks++;}
    }
    static GithubRelease offline(){return new GithubRelease(url->{throw new AssertionError("network");});}

    public static void main(String[] args)throws Exception{
        var manifest=Files.readAllBytes(Path.of(args[0]));
        String host=args[1],signer=args[2],kind=args[3],abi=args[4];
        File apk=new File(args[5]);
        Path temp=Files.createTempDirectory(Path.of(args[6]),"components-");
        String[] abis={abi}, wrong={abi.equals("x86_64")?"arm64-v8a":"x86_64"};
        var row=RuntimeManager.parse(manifest,host,signer,abis,kind);
        check(row!=null&&row.packageName().equals(host+"."+kind)&&row.abi().equals(abi));
        check(row.size()==apk.length()&&row.sha256().equals(UpdateApk.digest(apk)));
        check(RuntimeManager.parse(manifest,host,signer,wrong,kind)==null);
        denied(()->RuntimeManager.parse(manifest,host+".wrong",signer,abis,kind));
        denied(()->RuntimeManager.parse(manifest,host,"0".repeat(64),abis,kind));
        denied(()->RuntimeManager.parse(manifest,host,signer,abis,"../external"));
        denied(()->RuntimeManager.parse(new byte[9000],host,signer,abis,kind));
        String json=new String(manifest,UTF_8);
        for(String changed:List.of(json.replace(row.packageName(),host+".other"),
                json.replace(row.sha256(),"invalid"),json.replace("\"protocol\"","\"unknown\""),
                json.replace("\"components\"","\"source\":\"untrusted\",\"components\""))){
            check(!json.equals(changed));
            denied(()->RuntimeManager.parse(changed.getBytes(UTF_8),host,signer,abis,kind));
        }
        var api=offline();
        var type=GithubRelease.Component.valueOf(kind.toUpperCase(Locale.ROOT));
        var local=new GithubRelease.Info(96,"test",host,signer,abi,"",null,0,null);
        denied(()->api.new RuntimeOffer(local,GithubRelease.Component.LEGACY_TOOLS,1,"1",1,
            row.size(),row.sha256(),()->null));
        denied(()->api.new RuntimeOffer(local,GithubRelease.Component.RUNTIME,14,"0.180.0.14",3,
            row.size(),row.sha256(),()->null));
        var offer=api.new RuntimeOffer(local,type,row.versionCode(),row.versionName(),row.protocol(),
            row.size(),row.sha256(),()->new FileInputStream(apk));
        check(offer.local()&&offer.url==null&&offer.offered(0)&&offer.offered(row.versionCode()-1));
        check(!offer.offered(row.versionCode())&&!offer.offered(row.versionCode()+1)&&!offer.offered(-1));
        long[] last={0};
        var copy=offer.download(temp.toFile(),(done,total)->{
            if(total!=row.size()||done<last[0]||done>total)throw new AssertionError();
            last[0]=done;
        });
        check(last[0]==row.size());
        var verified=RuntimeUpdate.verify(copy,offer,host,96,"test",signer,0,3,abis,36);
        check(verified.packageName().equals(row.packageName())&&verified.code()==row.versionCode()
            &&verified.version().equals(row.versionName())&&verified.sha().equals(row.sha256()));
        denied(()->RuntimeUpdate.verify(copy,offer,host,96,"test",signer,0,3,wrong,36));
        denied(()->RuntimeUpdate.verify(copy,offer,host,96,"test",signer,row.versionCode(),3,abis,36));
        denied(()->RuntimeUpdate.verify(copy,offer,host,96,"test","0".repeat(64),0,3,abis,36));
        var fake=new GithubRelease.Info(96,"test",host,"0".repeat(64),abi,"",null,0,null);
        var badSigner=api.new RuntimeOffer(fake,type,row.versionCode(),row.versionName(),row.protocol(),
            row.size(),row.sha256(),()->null);
        denied(()->RuntimeUpdate.verify(copy,badSigner,host,96,"test",fake.signerSha256(),0,3,abis,36));
        try(var file=new RandomAccessFile(copy,"rw")){file.write(0);}
        denied(()->RuntimeUpdate.verify(copy,offer,host,96,"test",signer,0,3,abis,36));
        var keep=Files.writeString(temp.resolve("keep.apk"),"user-owned");
        var dir=Files.createDirectory(temp.resolve("vicofun-update-1.apk"));
        check(RuntimeManager.clearCache(temp.toFile())&&!copy.exists()&&Files.isDirectory(dir)
            &&Files.readString(keep).equals("user-owned"));
        Files.delete(keep);Files.delete(dir);
        byte[] sample="TEST".getBytes(UTF_8);
        String sha=UpdateApk.sha256(sample);
        for(byte[] wrongBytes:new byte[][]{{1},{1,2,3,4},{1,2,3,4,5}}){
            var broken=api.new RuntimeOffer(local,type,row.versionCode(),"test",row.protocol(),sample.length,sha,
                ()->new ByteArrayInputStream(wrongBytes));
            denied(()->broken.download(temp.toFile(),null));
        }
        var cancelled=offline();
        var abort=cancelled.new RuntimeOffer(local,type,row.versionCode(),"test",row.protocol(),sample.length,sha,
            ()->new ByteArrayInputStream(sample){
                public synchronized int read(byte[] bytes,int start,int count){
                    cancelled.cancel();
                    return super.read(bytes,start,count);
                }
            });
        denied(()->abort.download(temp.toFile(),null));
        denied(()->abort.download(temp.toFile(),null));
        try(var files=Files.list(temp)){check(files.findAny().isEmpty());}
        Files.delete(temp);
        System.out.println("PASS "+checks+" component checks: "+kind+" v"+row.versionCode()+" "+abi);
    }
}
