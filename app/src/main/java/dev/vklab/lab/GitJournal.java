package dev.vklab.lab;

import android.content.Context;
import java.io.*;
import java.nio.file.*;
import java.util.UUID;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardCopyOption.*;

/** One writer (editor main thread). Git HEAD is the commit point for both project manifests.
 * Blobs are immutable. Keep the old manifests until the new ref is observable after a restart. */
final class GitJournal {
    private static File root(Context c){return new File(c.getNoBackupFilesDir(),"git");}
    private static String reference(Context c,String key)throws IOException{
        if(!GitStore.exists(c,key))return "absent";
        try(var repo=GitStore.open(c,key)){
            var h=repo.head();
            return h.branch()+"\n"+(h.id()==null?"":h.id().name());
        }
    }
    private static void backup(File dir,File file)throws IOException{
        if(file.exists())Files.copy(file.toPath(),new File(dir,file.getName()).toPath());
    }
    private static void restore(File dir,File file)throws IOException{
        Path copy=new File(dir,file.getName()).toPath();
        if(!Files.exists(copy)){Files.deleteIfExists(file.toPath());return;}
        Path temp=file.toPath().resolveSibling(file.getName()+".recover");
        Files.copy(copy,temp,REPLACE_EXISTING);
        Files.move(temp,file.toPath(),ATOMIC_MOVE,REPLACE_EXISTING);
    }
    static void begin(Context c,String key)throws IOException{
        GitStore.directory(c,key); // Validate before touching any path.
        File active=ProjectStorage.gitRecovery(c);
        if(active.exists())throw new IOException("上次 Git 保存尚未恢复，请重启后核对");
        File pending=GitStore.temporary(c);
        backup(pending,c.getFileStreamPath("work.json"));
        backup(pending,c.getFileStreamPath(key));
        Files.write(pending.toPath().resolve("key"),key.getBytes(UTF_8));
        Files.write(pending.toPath().resolve("head"),reference(c,key).getBytes(UTF_8));
        Files.move(pending.toPath(),active.toPath(),ATOMIC_MOVE);
    }
    private static void retire(File dir)throws IOException{
        File done=new File(dir.getParentFile(),"pending-"+UUID.randomUUID());
        Files.move(dir.toPath(),done.toPath(),ATOMIC_MOVE);
        GitStore.WORKER.execute(()->GitStore.remove(done));
    }
    static void recover(Context c)throws IOException{
        File dir=ProjectStorage.gitRecovery(c);
        if(dir.exists()){
            String key=new String(Files.readAllBytes(dir.toPath().resolve("key")),UTF_8);
            if(reference(c,key).equals(new String(Files.readAllBytes(dir.toPath().resolve("head")),UTF_8))){
                restore(dir,c.getFileStreamPath(key));
                restore(dir,c.getFileStreamPath("work.json"));
            }
            retire(dir);
        }
        File[] detached=root(c).listFiles(f->f.getName().matches("deleting-saved-[a-f0-9]{64}[.]json"));
        if(detached!=null)for(File file:detached){
            String key=file.getName().substring("deleting-".length());
            File repo=GitStore.directory(c,key);
            if(!c.getFileStreamPath(key).exists())retire(file);
            else if(!repo.exists())Files.move(file.toPath(),repo.toPath(),ATOMIC_MOVE);
            else throw new IOException("存在两份 Git 仓库，已保留，请核对");
        }
    }
    static void publish(Context c,Project project,StudioActivity.GitUpdate change)throws Exception{
        begin(c,project.key());
        try{
            project.save(c);
            change.publish();
        }catch(Exception failure){
            try{recover(c);}catch(IOException error){failure.addSuppressed(error);}
            throw failure;
        }
        retire(ProjectStorage.gitRecovery(c));
    }
    static void delete(Context c,String key)throws IOException{
        File repo=GitStore.directory(c,key);
        File detached=new File(root(c),"deleting-"+key);
        if(detached.exists())throw new IOException("仓库等待恢复");
        Files.move(repo.toPath(),detached.toPath(),ATOMIC_MOVE);
        try{Files.delete(c.getFileStreamPath(key).toPath());}
        catch(IOException failed){
            Files.move(detached.toPath(),repo.toPath(),ATOMIC_MOVE);
            throw failed;
        }
        retire(detached);
    }
}
