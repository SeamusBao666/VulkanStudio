package dev.vklab.lab;

import java.io.IOException;
import java.util.*;

/** One grant's view of edits by a person or another caller. No file contents are retained.
 * All mutations occur on the main thread. A read can acknowledge only its original revision. */
final class EditGuard {
    static final class Conflict extends IOException {
        Conflict(String path){super("用户已修改 "+path+"，请先 read 最新文件，再用 edit 局部修改");}
    }
    static final class Revision {
        private boolean sampled;
        private int through;
    }
    private final Map<String,Revision> changed=new LinkedHashMap<>();
    Set<String> paths(){return Collections.unmodifiableSet(changed.keySet());}
    void clear(){changed.clear();}
    void modified(String path){changed.put(path,new Revision());}
    Revision revision(String path){return changed.get(path);}

    static Set<String> differences(Project before,Project after){
        Set<String> paths=new LinkedHashSet<>(before.files.keySet());
        paths.addAll(after.files.keySet());
        paths.removeIf(path->Project.document(path)||Objects.equals(before.files.get(path),after.files.get(path)));
        return paths;
    }

    // Full replacement / deletion requires a full read of this version. A non-empty
    // page permits only a unique local replacement. Do not join pages across an edit.
    void read(String path,Revision version,int start,int end,int length){
        if(version==null||revision(path)!=version||start<0||end<start||end>length)return;
        if(start<end)version.sampled=true;
        if(start<=version.through)version.through=Math.max(version.through,end);
        if(version.through==length)changed.remove(path);
    }
    void edited(String path){
        if(!changed.containsKey(path))return;
        Revision updated=new Revision();
        updated.sampled=true;
        changed.put(path,updated);
    }

    void check(String op,String path,String active)throws Conflict{
        if(op.equals("undo")||op.equals("redo")){
            if(changed.containsKey(active))throw new Conflict(active);
            return;
        }
        if(!Set.of("edit","write","remove","move").contains(op))return;
        Revision version=revision(path);
        if(op.equals("edit")&&version!=null&&version.sampled)return;
        if(version!=null||changed.keySet().stream().anyMatch(p->p.startsWith(path+"/")))throw new Conflict(path);
    }
}
