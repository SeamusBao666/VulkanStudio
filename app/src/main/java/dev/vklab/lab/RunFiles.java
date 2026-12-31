package dev.vklab.lab;

import android.content.Context;
import android.os.*;
import android.system.ErrnoException;
import android.system.Os;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import static android.system.OsConstants.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** A new private Binder capability per run. Never receives a URI or an Android path.
 * No file payloads cross the Binder heap. Only metadata and open descriptors do. */
final class RunFiles extends Binder {
    private static final int OPEN=1, STAT=2, MKDIR=3, LIST=4, REMOVE=5;
    private static final int PERMISSION=12;
    interface PermissionAccess { int query(int capability,boolean request); }
    volatile PermissionAccess permissions;
    interface Scope { String key(); }
    // Runtime directory listings are paged. Size the import/create guard for the device.
    static final int MAX_ENTRIES=(int)Math.min(Integer.MAX_VALUE/4,
            Math.max(8192,Runtime.getRuntime().maxMemory()/4096)), MAX_DEPTH=32;
    final Path run;
    private final Path input, temp, output, picked;
    final RunPicker picker;
    private final boolean authorized;
    private volatile boolean closed;
    private int created;
    private volatile boolean produced;

    // Resolve Android's user-directory aliases once at the trusted app root.
    private static Path directory(File dir){
        try{return dir.getCanonicalFile().toPath();}
        catch(IOException e){return dir.toPath();}
    }
    static Path base(Context c,Scope p){
        return directory(c.getNoBackupFilesDir()).resolve("runtime").resolve(p.key());
    }
    // The UI process owns every run. Snapshot its abandoned scratch directories
    // once, before any run starts. Activity recreation can overlap a live run.
    private static boolean checkedCache;
    static synchronized void recoverCache(Context c){
        if(checkedCache)return;
        checkedCache=true;
        Path root=directory(c.getCacheDir()).resolve("runtime");
        try{
            safe(root);
            File[] stale=root.toFile().listFiles(f->f.getName().matches(
                "[0-9]{8}-[0-9]{6}-[0-9a-f]{8}(-selection|-empty)?"));
            if(stale!=null&&stale.length>0)new Thread(()->{
                for(File entry:stale)try{
                    safe(root);
                    erase(entry.toPath());
                }catch(IOException ignored){} // Retry on the next cold start.
            },"RunFiles-recovery").start();
        }catch(IOException ignored){} // Never follow a substituted cache root.
    }
    static boolean hasInput(Context c,Scope p){
        var list=base(c,p).resolve("input").toFile().list();
        return list!=null&&list.length>0;
    }
    // Only reuse a decision if the full, bounded input tree was read successfully.
    // A large tree or an unreadable/unstable entry always requires a fresh user decision.
    static String inputIdentity(Context c,Scope p){
        Path root=base(c,p).resolve("input");
        try{
            safe(root);
            var digest=java.security.MessageDigest.getInstance("SHA-256");
            var entries=new TreeMap<String,String>();
            int left=1024*1024;
            try(var walk=Files.walk(root,MAX_DEPTH+1)){
                var paths=walk.iterator();
                while(paths.hasNext()){
                    Path path=paths.next();
                    if(path.equals(root))continue;
                    if(entries.size()>=64||root.relativize(path).getNameCount()>MAX_DEPTH)return null;
                    safe(path);
                    String name=root.relativize(path).toString();
                    if(Files.isDirectory(path,NOFOLLOW_LINKS)){entries.put(name,"dir");continue;}
                    if(!Files.isRegularFile(path,NOFOLLOW_LINKS)||Files.size(path)>left)return null;
                    try(var in=Files.newInputStream(path,NOFOLLOW_LINKS)){
                        byte[] bytes=in.readNBytes(left+1);
                        if(bytes.length>left)return null;
                        left-=bytes.length;
                        entries.put(name,HexFormat.of().formatHex(digest.digest(bytes)));
                    }
                }
            }
            if(entries.isEmpty())return null;
            for(var item:entries.entrySet()){
                digest.update(item.getKey().getBytes(UTF_8));
                digest.update((byte)0);
                digest.update(item.getValue().getBytes(UTF_8));
                digest.update((byte)0);
            }
            return HexFormat.of().formatHex(digest.digest());
        }catch(Exception unavailable){return null;}
    }
    RunFiles(Context c,Scope p,boolean authorized){this(c,p,authorized,null);}
    RunFiles(Context c,Scope p,boolean authorized,RunPicker.Launcher launcher){
        this.authorized=authorized;
        Path base=base(c,p);
        String id=LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss",Locale.ROOT))
                +"-"+UUID.randomUUID().toString().substring(0,8);
        run=base.resolve("runs").resolve(id);
        output=run.resolve("output");
        temp=directory(c.getCacheDir()).resolve("runtime").resolve(id);
        picked=temp.resolveSibling(id+"-selection").resolve("picked");
        picker=launcher==null?null:new RunPicker(c.getContentResolver(),picked,launcher);
        input=authorized?base.resolve("input"):temp.resolveSibling(id+"-empty");
    }
    static String name(String part)throws IOException{
        if(part==null||part.isEmpty()||part.equals(".")||part.equals("..")||part.getBytes(UTF_8).length>255||
            part.matches("(?s).*[\\\\/:\\p{Cntrl}\\p{Cf}].*"))throw new IOException("无效路径段 · "+part);
        return part;
    }
    static void safe(Path path)throws IOException{
        if(!path.equals(path.toFile().getCanonicalFile().toPath())||Files.isSymbolicLink(path))
            throw new IOException("不支持链接 · "+path.getFileName());
    }
    static void erase(Path path)throws IOException{
        if(!Files.exists(path,NOFOLLOW_LINKS))return;
        if(Files.isDirectory(path,NOFOLLOW_LINKS)){
            try(var children=Files.newDirectoryStream(path)){
                for(Path child:children)erase(child);
            }
        }
        Files.delete(path);
    }

    // Called only in the service. Marshaling here also works for supplementary Unicode.
    static long request(IBinder remote,int op,byte[] path,int flags,byte[] page){
        Parcel data=Parcel.obtain(), reply=Parcel.obtain();
        try{
            data.writeByteArray(path);
            data.writeInt(flags);
            if(remote==null||!remote.transact(op,data,reply,0))return -EIO;
            long value=reply.readLong();
            if(value<0)return value;
            if(op==OPEN)return reply.readFileDescriptor().detachFd();
            if(op==LIST||op==RunPicker.POLL){
                if(page==null||value>page.length||op==RunPicker.POLL&&value>512)return -EIO;
                System.arraycopy(reply.createByteArray(),0,page,0,(int)value);
            }
            return value;
        }catch(RemoteException|RuntimeException e){return -EIO;}
        finally{data.recycle();reply.recycle();}
    }

    @Override protected synchronized boolean onTransact(int op,Parcel data,Parcel reply,int mode){
        if(op<OPEN||op>PERMISSION||reply==null||(mode&IBinder.FLAG_ONEWAY)!=0)return false;
        try{
            if(closed||data.dataSize()>4112)throw new ErrnoException("request",EACCES);
            String raw=UTF_8.newDecoder().decode(ByteBuffer.wrap(data.createByteArray())).toString();
            int flags=data.readInt();
            data.enforceNoDataAvail();
            handle(op,raw,flags,reply);
        }catch(ErrnoException e){reply.writeLong(-e.errno);}
        catch(IOException|RuntimeException e){reply.writeLong(-EIO);}
        return true;
    }
    private void handle(int op,String raw,int flags,Parcel reply)throws IOException,ErrnoException{
        if(op==PERMISSION){
            if(!raw.equals("request")&&!raw.equals("check"))throw new ErrnoException("permission",EINVAL);
            PermissionAccess access=permissions;
            reply.writeLong(access==null?ENOTSUP:access.query(flags,raw.equals("request")));
            return;
        }
        if(op>=RunPicker.FILE){
            if(picker==null)throw new ErrnoException("manual run required",EACCES);
            if(op==RunPicker.POLL){picker.poll(flags,reply);return;}
            if(op<=RunPicker.FOLDER){reply.writeLong(picker.start(op,raw,null));return;}
        }
        Path root=null, path=null;
        int depth=0;
        for(String part:raw.split("/")){
            if(part.isEmpty()||part.equals("."))continue;
            if(root==null){
                path=root=switch(part){
                    case "input" -> input;
                    case "picked" -> picked;
                    case "output" -> output;
                    case "temp" -> temp;
                    default -> throw new ErrnoException("root",EACCES);
                };
            }else{
                if(++depth>MAX_DEPTH)throw new ErrnoException("depth",ENAMETOOLONG);
                try{path=path.resolve(name(part));}
                catch(IOException e){throw new ErrnoException("path",EINVAL);}
            }
        }
        if(root==null||raw.startsWith("/"))throw new ErrnoException("path",EINVAL);
        boolean write=op==MKDIR||op==REMOVE||op==OPEN&&(flags&(O_ACCMODE|O_CREAT|O_TRUNC|O_APPEND))!=0;
        if(write&&(root==input||root==picked))throw new ErrnoException("input",EROFS);
        if(depth==0&&write)throw new ErrnoException("root",EACCES);
        safe(path);
        if(op==RunPicker.SAVE||op==RunPicker.SAVE_FOLDER){
            if(root!=output)throw new ErrnoException("export only output",EACCES);
            boolean valid=op==RunPicker.SAVE?Files.isRegularFile(path,NOFOLLOW_LINKS):Files.isDirectory(path,NOFOLLOW_LINKS);
            if(!valid)throw new ErrnoException("export type",EINVAL);
            reply.writeLong(picker.start(op,"",path));
            return;
        }
        Files.createDirectories(root);
        if(op==OPEN){
            int allowed=O_ACCMODE|O_CREAT|O_TRUNC|O_EXCL|O_APPEND|O_CLOEXEC|O_NOFOLLOW;
            if((flags&~allowed)!=0||(flags&O_ACCMODE)==O_ACCMODE)throw new ErrnoException("flags",EINVAL);
            if(raw.endsWith("/")||Files.isDirectory(path,NOFOLLOW_LINKS))throw new ErrnoException("open",EISDIR);
            boolean fresh=(flags&O_CREAT)!=0&&!Files.exists(path,NOFOLLOW_LINKS);
            if(fresh&&created>=MAX_ENTRIES)throw new ErrnoException("limit",ENOSPC);
            var fd=Os.open(path.toString(),flags|O_CLOEXEC|O_NOFOLLOW|O_NONBLOCK,0600);
            try{
                if(!S_ISREG(Os.fstat(fd).st_mode))throw new ErrnoException("type",EINVAL);
                if(fresh)created++;
                if(write&&root==output)produced=true;
                reply.writeLong(0);
                reply.writeFileDescriptor(fd);
            }finally{Os.close(fd);}
            return;
        }
        if(op==MKDIR){
            if(created>=MAX_ENTRIES)throw new ErrnoException("limit",ENOSPC);
            Os.mkdir(path.toString(),0700);
            created++;
            if(root==output)produced=true;
            reply.writeLong(0);
            return;
        }
        var st=Os.lstat(path.toString());
        boolean dir=S_ISDIR(st.st_mode);
        if(!dir&&!S_ISREG(st.st_mode))throw new ErrnoException("type",EINVAL);
        if(!dir&&(op==LIST||raw.endsWith("/")))throw new ErrnoException("list",ENOTDIR);
        if(op==STAT){reply.writeLong(dir?Long.MAX_VALUE:st.st_size);return;}
        if(op==REMOVE){
            Os.remove(path.toString());
            reply.writeLong(0);
            return;
        }
        // Page even very wide directories. At most 128 * (255 UTF-8 bytes + type + NUL).
        String[] children=path.toFile().list();
        if(children==null||flags<0||flags>MAX_ENTRIES||children.length>MAX_ENTRIES)throw new ErrnoException("list",EIO);
        Arrays.sort(children);
        var page=new ByteArrayOutputStream();
        for(int i=flags;i<Math.min(children.length,flags+128);i++){
            Path child=path.resolve(name(children[i]));
            safe(child);
            page.write(Files.isDirectory(child,NOFOLLOW_LINKS)?1:0);
            page.write(children[i].getBytes(UTF_8));
            page.write(0);
        }
        reply.writeLong(page.size());
        reply.writeByteArray(page.toByteArray());
    }

    // No capability for a manual launch, a picker, injected input, or an unfinished run.
    private boolean shareable;
    Path outputRoot()throws IOException{
        if(!shareable)throw new IOException("本次运行没有可供查看的完整输出");
        return output;
    }
    boolean finish(boolean success){
        closed=true;
        shareable=success&&produced&&!authorized&&picker==null;
        if(picker!=null)picker.close();
        new Thread(()->{
            synchronized(this){
                try{
                    if(!produced)erase(run);
                    else if(success)Files.createFile(run.resolve("complete"));
                }catch(IOException ignored){} // No marker means possibly incomplete.
                try{
                    if(picker!=null)picker.clean();
                    else erase(picked.getParent());
                    erase(temp);
                    if(!authorized)erase(input);
                }catch(IOException ignored){}
            }
        },"RunFiles-cleanup").start();
        return produced;
    }
}
