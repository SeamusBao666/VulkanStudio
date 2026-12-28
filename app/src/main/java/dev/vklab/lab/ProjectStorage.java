package dev.vklab.lab;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import org.json.JSONObject;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Immutable app-private objects. Only local manifests can resolve @ + SHA-256.
 * Small values stay inline in the editor for compatibility with old JSON projects.
 */
final class ProjectStorage {
    static final int INLINE=8*1024;
    // A directory full of small assets must not turn into an unbounded Base64 heap.
    static final long INLINE_BUDGET=Runtime.getRuntime().maxMemory()/32;
    private static File root;
    private static final Map<String,String> textIds=Collections.synchronizedMap(new WeakHashMap<>());
    // Weak keys keep snapshots cheap without pinning every project opened this session.
    private static final Map<String,String> hashes=Collections.synchronizedMap(new WeakHashMap<>());
    static String textHash(String text){
        String cached=hashes.get(text);
        if(cached!=null)return cached;
        String hash=Protocol.hash(text);
        hashes.put(text,hash);
        return hash;
    }
    static String objectId(String value,boolean binary)throws IOException{
        if(!binary)return "@"+textHash(value);
        if(reference(value))return value;
        return "@"+HexFormat.of().formatHex(digest().digest(decode(value)));
    }
    private static final Map<String,Integer> sizes=Collections.synchronizedMap(new WeakHashMap<>());

    static int sourceBytes(String text){
        Integer cached=sizes.get(text);
        if(cached!=null)return cached;
        int length=text.getBytes(UTF_8).length;
        if(text.indexOf(0)>=0||!UTF_8.newEncoder().canEncode(text))return -1;
        sizes.put(text,length);
        return length;
    }

    // ShareProvider starts before StudioActivity restores the previous manifests.
    static File gitRecovery(Context c){return new File(c.getNoBackupFilesDir(),"git/editor-publish");}
    static synchronized void init(Context c){
        if(root!=null)return;
        root=new File(c.getFilesDir(),"project-objects");
        if(!root.isDirectory())return;
        // Once per process, before any imports. An encrypted pending AI result can also pin objects.
        if(gitRecovery(c).exists()||new File(c.getNoBackupFilesDir(),"ai-history/pending").exists())return;
        File[] entries=root.listFiles();
        if(entries==null)return;
        long stale=System.currentTimeMillis()-86400000L;
        Set<String> unused=new HashSet<>();
        for(File f:entries)if(f.lastModified()<stale)unused.add(f.getName());
        if(unused.isEmpty())return;
        try{
            for(String name:c.fileList()){
                if(!name.matches("(work|before|saved-[0-9a-f]{64})[.]json"))continue;
                JSONObject manifest=new JSONObject(new String(Files.readAllBytes(c.getFileStreamPath(name).toPath()),UTF_8));
                JSONObject objects=manifest.optJSONObject("objects");
                if(objects!=null)for(Iterator<String> it=objects.keys();it.hasNext();)
                    unused.remove(objects.getString(it.next()).substring(1));
            }
            for(String name:unused)Files.deleteIfExists(new File(root,name).toPath());
        }catch(Exception ignored){/* Leave unverified objects untouched. */}
    }
    static boolean reference(String s){return s.startsWith("@");}
    private static Path path(String ref)throws IOException{
        if(!ref.matches("@[0-9a-f]{64}"))throw new IOException("本地文件索引无效");
        return new File(root,ref.substring(1)).toPath();
    }
    static byte[] decode(String value)throws IOException{
        try{return Base64.getDecoder().decode(value);}
        catch(IllegalArgumentException e){throw new IOException("无效的资源 Base64");}
    }
    // Untrusted imports only publish objects after the entire project passes validation.
    // Each batch owns its own temporary files, even for identical concurrent imports.
    static final class Batch implements AutoCloseable {
        private final Map<String,Path> staged=new HashMap<>();
        private long inlineLeft=INLINE_BUDGET;
        void publish(Project project)throws IOException{
            // Never retain the prompt's screenshot or other non-project attachments.
            Set<String> needed=new HashSet<>();
            for(var e:project.files.entrySet())if(Project.binaryFile(e.getKey()))needed.add(e.getValue());
            for(var entry:staged.entrySet()){
                if(!needed.contains(entry.getKey()))continue;
                Path target=path(entry.getKey());
                if(!Files.exists(target))Files.move(entry.getValue(),target,StandardCopyOption.ATOMIC_MOVE);
            }
        }
        @Override public void close(){
            for(Path tmp:staged.values())try{Files.deleteIfExists(tmp);}catch(IOException ignored){}
        }
    }
    private static Path object(String ref,Batch batch)throws IOException{
        Path tmp=batch==null?null:batch.staged.get(ref);
        return tmp!=null?tmp:path(ref);
    }
    static InputStream open(String value)throws IOException{return open(value,null);}
    // MediaPlayer duplicates the descriptor. Only inline clips need to be materialized.
    static FileInputStream openDescriptor(String value)throws IOException{
        return new FileInputStream(path(put(value,true)).toFile());
    }
    private static InputStream open(String value,Batch batch)throws IOException{
        return reference(value)?new FileInputStream(object(value,batch).toFile()):new ByteArrayInputStream(decode(value));
    }
    static long size(String value)throws IOException{return size(value,null);}
    static long size(String value,Batch batch)throws IOException{
        return reference(value)?Files.size(object(value,batch)):decode(value).length;
    }
    static long available()throws IOException{
        return RunDocuments.available(root.getParentFile().toPath());
    }
    private static MessageDigest digest(){
        try{return MessageDigest.getInstance("SHA-256");}
        catch(NoSuchAlgorithmException e){throw new AssertionError(e);}
    }
    // Never close the caller's stream, which may be positioned on a ZIP entry.
    static String read(InputStream in,long budget,Batch batch)throws IOException{
        return read(in,budget,batch,batch==null?INLINE:batch.inlineLeft);
    }
    private static String read(InputStream in,long budget,Batch batch,long inlineLeft)throws IOException{
        byte[] first=in.readNBytes((int)Math.min(INLINE,budget)+1);
        if(first.length>budget)throw new IOException("资源超出可用存储空间");
        if(first.length<=INLINE&&first.length<=inlineLeft){
            if(batch!=null)batch.inlineLeft-=first.length;
            return Base64.getEncoder().encodeToString(first);
        }
        Files.createDirectories(root.toPath());
        Path tmp=Files.createTempFile(root.toPath(),"import-", ".tmp");
        boolean staged=false;
        try{
            MessageDigest md=digest();
            try(OutputStream out=new DigestOutputStream(Files.newOutputStream(tmp),md)){
                out.write(first);
                if(first.length>INLINE){
                    long left=budget-first.length;
                    byte[] chunk=new byte[128*1024];
                    for(int n;(n=in.read(chunk))!=-1;){
                        if((left-=n)<0)throw new IOException("资源超出可用存储空间");
                        out.write(chunk,0,n);
                    }
                }
            }
            String ref="@"+HexFormat.of().formatHex(md.digest());
            if(!Files.exists(path(ref))){
                if(batch==null)Files.move(tmp,path(ref),StandardCopyOption.ATOMIC_MOVE);
                else staged=batch.staged.putIfAbsent(ref,tmp)==null;
            }
            return ref;
        }finally{if(!staged)Files.deleteIfExists(tmp);}
    }
    static String put(String value,boolean binary)throws IOException{
        if(binary&&reference(value))return value;
        String ref=binary?null:textIds.get(value);
        if(ref!=null)return ref;
        byte[] bytes=binary?decode(value):value.getBytes(UTF_8);
        ref=binary?"@"+HexFormat.of().formatHex(digest().digest(bytes)):"@"+textHash(value);
        Path target=path(ref);
        if(!Files.exists(target)){
            Files.createDirectories(root.toPath());
            Path tmp=Files.createTempFile(root.toPath(),"save-", ".tmp");
            try{
                Files.write(tmp,bytes);
                Files.move(tmp,target,StandardCopyOption.ATOMIC_MOVE);
            }finally{Files.deleteIfExists(tmp);}
        }
        if(!binary)textIds.put(value,ref);
        return ref;
    }
    // Keep the representation stable in project order across imports and local reloads.
    static String normalize(String value,long size,long inlineLeft,Batch batch)throws IOException{
        boolean mapped=size>INLINE||size>inlineLeft;
        if(mapped==reference(value))return value;
        try(InputStream in=open(value,batch)){
            if(!mapped)return Base64.getEncoder().encodeToString(in.readNBytes((int)size));
            return read(in,batch==null?Long.MAX_VALUE:available(),batch,0);
        }
    }
    static String getText(String ref)throws IOException{
        Path object=path(ref);
        String text=new String(Files.readAllBytes(object),UTF_8);
        if(!ref.equals("@"+textHash(text)))throw new IOException("工程文本损坏");
        textIds.put(text,ref);
        return text;
    }
    static BitmapFactory.Options bounds(String name,String value)throws IOException{return bounds(name,value,null);}
    static BitmapFactory.Options bounds(String name,String value,Batch batch)throws IOException{
        try(InputStream in=open(value,batch)){return bounds(name,in);}
    }
    static BitmapFactory.Options bounds(String name,InputStream in)throws IOException{
        BitmapFactory.Options opts=new BitmapFactory.Options();
        opts.inJustDecodeBounds=true;
        BitmapFactory.decodeStream(in,null,opts);
        String expected=name.toLowerCase(Locale.ROOT).endsWith(".png")?"image/png":"image/jpeg";
        if(!expected.equals(opts.outMimeType)||opts.outWidth<1||opts.outHeight<1)
            throw new IOException("图片无效或后缀不符 · "+name);
        return opts;
    }
    static Bitmap thumbnail(String value,BitmapFactory.Options info,int edge)throws IOException{
        try(InputStream in=open(value)){return thumbnail(in,info,edge);}
    }
    static Bitmap thumbnail(InputStream in,BitmapFactory.Options info,int edge){
        BitmapFactory.Options scaled=new BitmapFactory.Options();
        scaled.inSampleSize=1;
        while(Math.max(info.outWidth,info.outHeight)/scaled.inSampleSize>edge)scaled.inSampleSize*=2;
        return BitmapFactory.decodeStream(in,null,scaled);
    }
}
