package dev.vklab.lab;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

/** A rename changes the project identity, never the contents of its named revision.
 * Prepare both manifests first. An interrupted transaction rolls back until the
 * old name is retired. Afterwards only the idempotent catalog updates remain. */
final class ProjectRename {
    private static final String JOURNAL="project-rename";
    private static final String BASE="rename-base.tmp", DRAFT="rename-work.tmp";
    private static Path file(StudioActivity a,String name){return a.getFileStreamPath(name).toPath();}
    private static List<Path> dirs(StudioActivity a,String key){
        return List.of(GitStore.directory(a,key).toPath(),RunFiles.base(a,()->key));
    }
    private static boolean exists(Path p){return Files.exists(p,NOFOLLOW_LINKS);}
    private static void checkMove(Path source,Path target)throws IOException{
        if(Files.isSymbolicLink(source.getParent()))throw new IOException("工程目录冲突");
        if(!exists(source))return;
        if(exists(target)||!Files.isDirectory(source,NOFOLLOW_LINKS))throw new IOException("工程目录冲突");
    }
    private static void move(Path source,Path target)throws IOException{
        checkMove(source,target);
        if(exists(source))Files.move(source,target);
    }
    static Project rename(StudioActivity a,String old,String name,Project draft)throws IOException{
        String key=Project.key(old),next=Project.key(name);
        var journal=a.getSharedPreferences(JOURNAL,0);
        if(journal.contains("old"))throw new IOException(a.getString(R.string.rename_recovery));
        if(!name.equals(name.strip())||name.isBlank()||next.equals(key))throw new IOException(a.getString(R.string.rename_new_name));
        var saved=Project.load(a,key);
        if(saved==null&&(draft==null||exists(file(a,key)))||saved!=null&&!saved.name.equals(old))
            throw new IOException(a.getString(R.string.ui_cannot_read_project_current_work_kept));
        Project baseline=saved==null?null:saved.renamed(name).check();
        Project renamed=draft==null?null:draft.renamed(name).check();
        var sources=dirs(a,key);var targets=dirs(a,next);
        if(exists(file(a,next))||targets.stream().anyMatch(ProjectRename::exists)||name.equals(a.projectName()))
            throw new IOException(a.getString(R.string.ui_project_name_already_in_use));
        for(int i=0;i<sources.size();i++)checkMove(sources.get(i),targets.get(i));
        if(baseline!=null){
            baseline.store(a,BASE);
            var order=new LibraryOrder(a,LibraryOrder.PROJECTS);
            order.rename(order.arrange(LibraryOrder.projectFiles(a)),key,key);
        }
        if(renamed!=null){
            draft.store(a,"work.json");
            renamed.store(a,DRAFT);
        }
        if(!journal.edit().clear().putString("old",old).putString("new",name).putBoolean("active",draft!=null)
                .putBoolean("saved",saved!=null).commit())throw new IOException(a.getString(R.string.rename_recovery));
        try{
            if(baseline!=null)Files.move(file(a,BASE),file(a,next));
            for(int i=0;i<sources.size();i++)move(sources.get(i),targets.get(i));
            if(renamed!=null)Files.move(file(a,DRAFT),file(a,"work.json"),ATOMIC_MOVE,REPLACE_EXISTING);
            if(baseline!=null)Files.delete(file(a,key));
        }catch(IOException e){
            recover(a);
            throw e;
        }
        // The identity has committed. The caller must rebind the editor even if a
        // catalog update fails, or the next autosave would restore the old name.
        try{recover(a);}
        catch(IOException pending){a.hint(a.getString(R.string.rename_pending));}
        return baseline;
    }
    static void recover(StudioActivity a)throws IOException{
        var journal=a.getSharedPreferences(JOURNAL,0);
        if(!journal.contains("old"))return;
        String old=journal.getString("old",""),name=journal.getString("new","");
        String key=Project.key(old),next=Project.key(name);
        boolean named=journal.getBoolean("saved",false),active=journal.getBoolean("active",false);
        Project work=active?Project.load(a,"work.json"):null;
        if(old.isBlank()||name.isBlank()||key.equals(next)||!named&&!active)
            throw new IOException(a.getString(R.string.rename_recovery));
        boolean finalized=journal.getBoolean("committed",false);
        boolean committed=finalized||(named?!exists(file(a,key)):work!=null&&work.name.equals(name));
        if(!committed){
            // Preflight the whole rollback before touching either directory or
            // work.json. A conflicting save or unrelated draft belongs to its owner.
            if(active&&(work==null||!work.name.equals(old)&&!work.name.equals(name)))
                throw new IOException(a.getString(R.string.rename_recovery));
            boolean published=exists(file(a,next));
            var origin=named?Project.load(a,key):null;
            var written=published?Project.load(a,next):null;
            if(named&&(origin==null||!origin.name.equals(old))||published&&
                    (!named||written==null||!written.name.equals(name)||!origin.sameContents(written)))
                throw new IOException(a.getString(R.string.rename_recovery));
            var sources=dirs(a,key);var targets=dirs(a,next);
            for(int i=0;i<sources.size();i++)checkMove(targets.get(i),sources.get(i));
            for(int i=0;i<sources.size();i++)move(targets.get(i),sources.get(i));
            if(work!=null&&work.name.equals(name))work.renamed(old).store(a,"work.json");
            if(published)Files.delete(file(a,next));
        }else{
            var target=named?Project.load(a,next):null;
            if(named&&(target==null||!target.name.equals(name)))throw new IOException(a.getString(R.string.rename_recovery));
            var risk=a.getSharedPreferences("external-source",0);
            if(!finalized&&risk.getBoolean(key,false)&&!risk.edit().putBoolean(next,true).remove(key).commit())
                throw new IOException(a.getString(R.string.rename_recovery));
            // The user may switch drafts or reuse the old name before a retry.
            if(!finalized&&!journal.edit().putBoolean("committed",true).commit())
                throw new IOException(a.getString(R.string.rename_recovery));
            if(named){
                Tags.renameProject(a,key,next);
                ProjectShortcuts.rename(a,key,target);
            }
        }
        Files.deleteIfExists(file(a,BASE));Files.deleteIfExists(file(a,DRAFT));
        if(!journal.edit().clear().commit())throw new IOException(a.getString(R.string.rename_recovery));
    }
}
