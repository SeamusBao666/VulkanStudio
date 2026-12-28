package dev.vklab.lab;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import org.json.JSONObject;
import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import javax.crypto.KeyGenerator;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Disposable, per-project build outputs. All access is serialized by LocalClang.
 * Never deserialize a cache file as a path, or accept an ELF based on a timestamp.
 * The index is authenticated separately from APK signing and project storage. */
final class BuildCache {
    private static final String ALIAS="studio.compiler.index.v1";
    private static SecretKey indexKey;
    private final Path root;
    private final String namespace;
    private final Runnable check;
    private JSONObject old=new JSONObject();
    private final JSONObject next=new JSONObject();
    private boolean enabled,portable=true;
    private static Mac mac()throws GeneralSecurityException,IOException{
        if(indexKey==null){
            var ks=KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            indexKey=(SecretKey)ks.getKey(ALIAS,null);
            if(indexKey==null){
                var gen=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256,"AndroidKeyStore");
                gen.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_SIGN|KeyProperties.PURPOSE_VERIFY)
                    .setDigests(KeyProperties.DIGEST_SHA256).build());
                indexKey=gen.generateKey();
            }
        }
        Mac m=Mac.getInstance("HmacSHA256");
        m.init(indexKey);
        return m;
    }
    private byte[] tag(byte[] data)throws Exception{
        var m=mac();
        m.update(namespace.getBytes(UTF_8));
        return m.doFinal(MessageDigest.getInstance("SHA-256").digest(data));
    }
    static String environment(Context c)throws Exception{
        var info=c.getPackageManager().getPackageInfo(c.getPackageName(),0);
        try(var in=c.getAssets().open("sdk.version")){
            return Protocol.hash("clang-v2-c17:"+info.lastUpdateTime+":"+info.getLongVersionCode()+":"+
                    c.getApplicationInfo().sourceDir+":"+new String(in.readAllBytes(),UTF_8));
        }
    }
    BuildCache(Context c,String environment,String name,String abi,boolean force,Runnable check){
        this.check=check;
        String id=Protocol.hash(name)+"-"+abi;
        namespace=environment+":"+id;
        root=c.getCacheDir().toPath().resolve("build-"+id);
        try{
            if(!Files.exists(root,NOFOLLOW_LINKS))Files.createDirectory(root);
            if(!Files.isDirectory(root,NOFOLLOW_LINKS))return;
            enabled=true;
            Path index=root.resolve("index");
            if(force||!Files.isRegularFile(index,NOFOLLOW_LINKS))return;
            long size=Files.size(index);
            if(size<=32||size>Runtime.getRuntime().maxMemory()/16)return;
            try(var in=Files.newInputStream(index,NOFOLLOW_LINKS)){
                byte[] saved=in.readNBytes(32),data=in.readNBytes((int)size-32);
                if(MessageDigest.isEqual(saved,tag(data)))old=new JSONObject(new String(data,UTF_8));
            }
        }catch(Exception ignored){old=new JSONObject();}
    }
    private static String digest(Path file,Runnable check)throws Exception{
        if(!Files.isRegularFile(file,NOFOLLOW_LINKS))throw new IOException("Invalid build output");
        var hash=MessageDigest.getInstance("SHA-256");
        try(var in=Files.newInputStream(file,NOFOLLOW_LINKS)){
            byte[] bytes=new byte[65536];
            for(int n;(n=in.read(bytes))!=-1;){check.run();hash.update(bytes,0,n);}
        }
        return HexFormat.of().formatHex(hash.digest());
    }
    static String digestOrEmpty(Path file,Runnable check)throws Exception{
        return Files.notExists(file,NOFOLLOW_LINKS)?"":digest(file,check);
    }
    private boolean valid(Path path,String expected)throws Exception{
        return !expected.isEmpty()&&Files.isRegularFile(path,NOFOLLOW_LINKS)&&expected.equals(digest(path,check));
    }
    boolean localHit(Path work,String revision)throws Exception{
        if(!revision.equals(old.optString("revision"))||!Files.isDirectory(work,NOFOLLOW_LINKS))return false;
        try{
            return valid(work.resolve("libstudio_user.so"),old.getString("elf"))&&
                old.getString("pack").equals(digestOrEmpty(work.resolve(NativeAssets.PACK),check));
        }catch(IOException e){return false;}
    }
    String elf(){return old.optString("elf");}
    boolean exportHit(Path elf,String revision,String pack)throws Exception{
        if(!revision.equals(old.optString("revision"))||!pack.equals(old.optString("pack")))return false;
        return restore("program",elf,elf());
    }
    // Cache entries never share a writable inode with the compiler or a running program.
    private boolean restore(String id,Path destination,String expected)throws Exception{
        Path source=root.resolve(id);
        if(!Files.isRegularFile(source,NOFOLLOW_LINKS))return false;
        try{
            Files.copy(source,destination,NOFOLLOW_LINKS);
            if(valid(destination,expected))return true;
        }catch(IOException ignored){}
        Files.deleteIfExists(destination);
        return false;
    }
    private void publish(String id,Path source)throws IOException{
        Path tmp=Files.createTempFile(root,"new-",".tmp");
        try{
            Files.copy(source,tmp,StandardCopyOption.REPLACE_EXISTING,NOFOLLOW_LINKS);
            Files.move(tmp,root.resolve(id),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{Files.deleteIfExists(tmp);}
    }
    private static String unit(String file){return "u-"+Protocol.hash(file);}
    boolean reuse(String file,String layout,Map<String,String> hashes,Path dest)throws Exception{
        if(!layout.equals(old.optString("layout")))return false;
        String id=unit(file);
        var record=old.optJSONObject(id);
        if(record==null)return false;
        String deps=record.getString("deps");
        if(!record.getString("inputs").equals(inputDigest(deps,hashes)))return false;
        if(!restore(id,dest,record.getString("digest")))return false;
        next.put(id,record);
        return true;
    }
    // Keep one digest per unit instead of a JSON object full of repeated header hashes.
    // Validated project paths cannot contain newlines. Each input hash has fixed width.
    private static String inputDigest(String paths,Map<String,String> hashes)throws Exception{
        var md=MessageDigest.getInstance("SHA-256");
        for(String path:paths.split("\n")){
            String hash=hashes.get(path);
            if(hash==null)return "";
            md.update(hash.getBytes(UTF_8));
        }
        return HexFormat.of().formatHex(md.digest());
    }
    // Clang -MD records the resolved transitive includes, including generated headers.
    // Only the versioned SDK is implicit. Untracked or ambiguous dependencies opt out.
    void remember(String file,Path object,Path depfile,Path sources,Path headers,Path sdk,Map<String,String> hashes){
        if(!enabled)return;
        try{
            String line=new String(Files.readAllBytes(depfile),UTF_8).replace("\\\n"," ").trim();
            if(!line.startsWith("unit:"))throw new IOException();
            var deps=new LinkedHashSet<String>();
            String names=line.substring(5).replace("\\ ","\u0001").trim();
            for(String token:names.split("\\s+")){
                Path path=sources.resolve(token.replace('\u0001',' ')).normalize();
                if(path.startsWith(sdk))continue;
                String key=path.startsWith(sources)?sources.relativize(path).toString():
                           path.startsWith(headers)?"@"+headers.relativize(path):null;
                if(key==null||!hashes.containsKey(key))throw new IOException();
                deps.add(key);
            }
            if(!deps.contains(file))throw new IOException();
            String paths=String.join("\n",deps);
            String id=unit(file);
            publish(id,object);
            next.put(id,Protocol.obj("deps",paths,"inputs",inputDigest(paths,hashes),"digest",digest(object,check)));
        }catch(CancellationException e){throw e;}
        catch(Exception e){portable=false;}
    }
    byte[] shader(String file,String key){
        String id="s-"+Protocol.hash(file);
        var record=old.optJSONObject(id);
        if(record==null||!key.equals(record.optString("source")))return null;
        try{
            Path p=root.resolve(id);
            if(!Files.isRegularFile(p,NOFOLLOW_LINKS))return null;
            long size=record.optLong("size",-1);
            if(size<=0||size!=Files.size(p)||size>=Integer.MAX_VALUE)return null;
            byte[] bytes;
            try(var in=Files.newInputStream(p,NOFOLLOW_LINKS)){bytes=in.readNBytes((int)size);}
            String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            if(!hash.equals(record.getString("digest")))return null;
            next.put(id,record);
            return bytes;
        }catch(CancellationException e){throw e;}
        catch(Exception e){return null;}
    }
    void shader(String file,String key,Path binary){
        if(!enabled)return;
        try{
            String id="s-"+Protocol.hash(file);
            publish(id,binary);
            next.put(id,Protocol.obj("source",key,"size",Files.size(binary),"digest",digest(binary,check)));
        }catch(CancellationException e){throw e;}
        catch(Exception ignored){}
    }
    void commit(String revision,String layout,Path program,String elf,String pack){
        if(!enabled)return;
        try{
            next.put("layout",layout);
            if(portable){
                next.put("revision",revision).put("elf",elf).put("pack",pack);
                publish("program",program);
            }
            byte[] data=next.toString().getBytes(UTF_8);
            Path tmp=Files.createTempFile(root,"state-",".tmp");
            try{
                try(var out=Files.newOutputStream(tmp)){out.write(tag(data));out.write(data);}
                Files.move(tmp,root.resolve("index"),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            }finally{Files.deleteIfExists(tmp);}
            try(var files=Files.newDirectoryStream(root)){
                for(Path p:files){
                    String name=p.getFileName().toString();
                    if((name.startsWith("u-")||name.startsWith("s-"))&&!next.has(name))Files.deleteIfExists(p);
                }
            }
        }catch(Exception ignored){/* Cache eviction, low space or unavailable keystore: rebuild next time. */}
    }
}
