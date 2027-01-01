package dev.vklab.lab;

import android.system.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.*;
import java.util.*;
import static dev.vklab.lab.RuntimeWire.require;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Only authorized text from the editor can enter a workspace. Never follow a project link. */
final class WorkspaceFiles {
    final Path cwd,home;
    final boolean resumed;
    private final Path root,base,saved;
    private final StructStat rootId,baseId;

    static Path privateRoot(File privateDir)throws IOException{
        var origin=privateDir.toPath().toAbsolutePath();
        require(Files.isDirectory(origin,NOFOLLOW_LINKS));
        var dir=origin.toRealPath();
        require(dir.equals(origin.getParent().toRealPath().resolve(origin.getFileName())));
        return dir;
    }

    private static String digest(String scope)throws NoSuchAlgorithmException{
        var encoded=new StringBuilder();
        for(byte b:MessageDigest.getInstance("SHA-256").digest(scope.getBytes(UTF_8)))
            encoded.append(String.format(Locale.ROOT,"%02x",b&255));
        return encoded.toString();
    }

    private static StructStat directory(Path dir)throws IOException{
        try{
            var info=Os.lstat(dir.toString());
            require(OsConstants.S_ISDIR(info.st_mode)&&info.st_uid==android.os.Process.myUid()
                &&dir.equals(dir.toRealPath()));
            return info;
        }catch(ErrnoException e){throw new IOException("Missing runtime directory");}
    }
    private static void same(Path dir,StructStat expected)throws IOException{
        var now=directory(dir);
        require(now.st_dev==expected.st_dev&&now.st_ino==expected.st_ino);
    }

    WorkspaceFiles(File privateDir,String scope,Map<String,String> source)throws Exception{
        require(scope!=null&&scope.length()>=16&&scope.length()<=256);
        root=privateRoot(privateDir).resolve("vf-runtime-1");
        if(Files.notExists(root,NOFOLLOW_LINKS))Files.createDirectory(root);
        rootId=directory(root);
        // The editor's random nonce never reaches the engine. Only a successful KEEP moves a
        // filtered home to the separate saved slot, after the last process has exited.
        base=root.resolve("scope-"+digest(scope));
        saved=root.resolve("saved-"+digest("keep-v2\n"+scope));
        home=base.resolve("home");
        cwd=base.resolve("project");
        try(var old=Files.newDirectoryStream(root)){
            for(Path path:old){
                require(path.getFileName().toString().matches("(scope|saved)-[0-9a-f]{64}"));
                if(!path.equals(saved))discard(path);
            }
        }
        resumed=Files.isDirectory(saved,NOFOLLOW_LINKS);
        if(!resumed)require(Files.notExists(saved,NOFOLLOW_LINKS));
        Files.createDirectory(base);
        baseId=directory(base);
        try{
            if(resumed){
                directory(saved);
                Files.move(saved,home,StandardCopyOption.ATOMIC_MOVE);
                trimHome();
            }else Files.createDirectory(home);
            // The editor supplies a fresh authoritative tree on every launch.
            stage(cwd,source);
        }catch(IOException|RuntimeException failure){
            discard(base);
            throw failure;
        }
    }

    /** Only called after process reaping, or on startup before any process is launched. */
    private void trimHome()throws IOException{
        directory(home);
        try(var children=Files.newDirectoryStream(home)){
            for(Path path:children){
                String key=path.getFileName().toString();
                if(key.equals("sessions")&&Files.isDirectory(path,NOFOLLOW_LINKS))checkStore(path);
                else if(!(key.matches("state_[0-9]+\\.sqlite(-shm|-wal)?")&&regular(path)))discard(path);
            }
        }
    }

    void finish(boolean keep)throws IOException{
        same(root,rootId);
        same(base,baseId);
        if(!keep){discard(base);return;}
        boolean moved=false;
        try{
            // Remove all staged source, scratch and partial replacements before sealing a session.
            try(var contents=Files.newDirectoryStream(base)){
                for(Path path:contents)if(!path.equals(home))discard(path);
            }
            trimHome();
            require(Files.notExists(saved,NOFOLLOW_LINKS));
            Files.move(home,saved,StandardCopyOption.ATOMIC_MOVE);
            moved=true;
            Files.delete(base);
        }catch(IOException|RuntimeException failure){
            if(moved)discard(saved);
            discard(base);
            throw failure;
        }
    }

    private static void checkStore(Path folder)throws IOException{
        Files.walkFileTree(folder,new SimpleFileVisitor<>(){
            @Override public FileVisitResult visitFile(Path path,BasicFileAttributes attrs)throws IOException{
                require(attrs.isRegularFile()&&regular(path));
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static boolean regular(Path path)throws IOException{
        try{
            var st=Os.lstat(path.toString());
            return OsConstants.S_ISREG(st.st_mode)&&st.st_nlink==1;
        }catch(ErrnoException e){throw new IOException("Unreadable entry");}
    }

    private void discard(Path path)throws IOException{
        same(root,rootId);
        require(path.equals(path.normalize())&&path.startsWith(root)&&!path.equals(root)
            &&(path.getParent().equals(root)||path.startsWith(base)));
        directory(path.getParent());
        if(Files.notExists(path,NOFOLLOW_LINKS))return;
        // Default walkFileTree does not traverse links. Only unlink entries in our verified slot.
        Files.walkFileTree(path,new SimpleFileVisitor<>(){
            @Override public FileVisitResult visitFile(Path file,BasicFileAttributes attrs)throws IOException{
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path dir,IOException error)throws IOException{
                if(error!=null)throw error;
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void stage(Path root,Map<String,String> source)throws IOException{
        Files.createDirectory(root);
        for(var item:source.entrySet()){
            RuntimeWire.name(item.getKey());
            var file=root.resolve(item.getKey());
            Files.createDirectories(file.getParent());
            require(root.toRealPath().equals(root)&&file.getParent().toRealPath().equals(file.getParent()));
            Files.write(file,item.getValue().getBytes(UTF_8),StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE);
        }
    }

    private static byte[] read(Path path,int limit)throws IOException{
        try{
            require(regular(path)&&path.equals(path.toRealPath()));
            var fd=Os.open(path.toString(),OsConstants.O_RDONLY|OsConstants.O_CLOEXEC|OsConstants.O_NOFOLLOW|OsConstants.O_NONBLOCK,0);
            try(var input=new FileInputStream(fd)){
                var st=Os.fstat(fd);
                require(OsConstants.S_ISREG(st.st_mode)&&st.st_nlink==1&&st.st_size>=0&&st.st_size<=limit);
                byte[] body=new byte[(int)st.st_size];
                new DataInputStream(input).readFully(body);
                var check=Os.lstat(path.toString());
                require(input.read()==-1&&check.st_dev==st.st_dev&&check.st_ino==st.st_ino&&
                        check.st_size==st.st_size&&check.st_nlink==1&&path.equals(path.toRealPath()));
                return body;
            }finally{if(fd.valid())Os.close(fd);}
        }catch(ErrnoException error){throw new IOException("Unreadable source");}
    }

    private static Map<String,String> collect(Path root)throws IOException{
        var files=new LinkedHashMap<String,String>();
        require(Files.isDirectory(root,NOFOLLOW_LINKS)&&root.toRealPath().equals(root));
        Files.walkFileTree(root,new SimpleFileVisitor<>(){
            int remaining=RuntimeWire.LIMIT,entries=0;
            @Override public FileVisitResult preVisitDirectory(Path path,BasicFileAttributes attrs)throws IOException{
                require(++entries<=RuntimeWire.COUNT*2);
                // Validate the directory as a parent, reserving one of the 33 segments for a
                // leaf. A directory such as docs.md is legal. Only the file may be a document.
                if(!path.equals(root))RuntimeWire.name(root.relativize(path)+"/x");
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path path,BasicFileAttributes attrs)throws IOException{
                require(++entries<=RuntimeWire.COUNT*2&&attrs.isRegularFile()&&files.size()<RuntimeWire.COUNT);
                String key=root.relativize(path).toString();
                RuntimeWire.name(key);
                byte[] bytes=read(path,remaining);
                remaining-=bytes.length;
                String value=UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                require(value.indexOf('\0')<0&&files.put(key,value)==null);
                return FileVisitResult.CONTINUE;
            }
        });
        return files;
    }

    Map<String,String> snapshot()throws IOException{return collect(cwd);}

    /** Never overwrite native changes seen after the host took its snapshot. */
    void replace(Map<String,String> expected,Map<String,String> next)throws IOException{
        require(expected.equals(snapshot()));
        if(expected.equals(next))return;
        Path stage=base.resolve("incoming"),before=base.resolve("outgoing");
        stage(stage,next);
        require(next.equals(collect(stage)));
        Files.move(cwd,before,StandardCopyOption.ATOMIC_MOVE);
        try{
            require(expected.equals(collect(before)));
            Files.move(stage,cwd,StandardCopyOption.ATOMIC_MOVE);
        }catch(IOException error){
            if(Files.notExists(cwd,NOFOLLOW_LINKS))Files.move(before,cwd,StandardCopyOption.ATOMIC_MOVE);
            throw error;
        }
        discard(before);
    }
}
