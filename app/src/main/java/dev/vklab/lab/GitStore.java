package dev.vklab.lab;

import android.content.Context;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.Executors;
import org.eclipse.jgit.dircache.*;
import org.eclipse.jgit.lib.*;
import org.eclipse.jgit.revwalk.*;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.json.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.eclipse.jgit.lib.Constants.*;

/** A bare repository per named save. The editor is the work tree. Never check out
 * remote paths, run hooks or expose the object store to project import/export. */
final class GitStore implements AutoCloseable {
    static final java.util.concurrent.ExecutorService WORKER=Executors.newSingleThreadExecutor();
    static final String META="project.json";
    final Repository db;
    final Context context;
    record Head(String branch,ObjectId id){}
    record Log(ObjectId id,String subject,String author,long time){}
    record Change(String path,ObjectId before,ObjectId after){
        String kind(){return before==null?"A":after==null?"D":"M";}
    }
    record Status(Head head,String key,String revision,List<Change> changes,int other,String author,String email,String url){
        boolean canCheckout(){
            return changes.stream().allMatch(c->c.before==null&&!c.path.equals(META));
        }
    }
    record Snapshot(Project project,int other){}
    record Blob(ObjectId id,FileMode mode){}
    record Diff(String text,long oldBytes,long newBytes){}
    static File directory(Context c,String key){
        if(!key.matches("saved-[0-9a-f]{64}\\.json"))throw new IllegalArgumentException();
        return new File(new File(c.getNoBackupFilesDir(),"git"),key+".git");
    }
    static boolean exists(Context c,String key){return new File(directory(c,key),HEAD).isFile();}
    static void publish(Context c,String key,File pending)throws IOException{
        File target=directory(c,key);
        if(target.exists())throw new IOException(c.getString(R.string.ui_project_name_already_in_use));
        java.nio.file.Files.move(pending.toPath(),target.toPath());
    }
    // Selection is local to a terminal or one caller's grant. It never writes a shared index.
    static final class Selection {
        private Status reviewed;
        private String revision;
        final Set<String> paths=new LinkedHashSet<>();
        void clear(){paths.clear();reviewed=null;revision=null;}
        String review(Status status){
            if(!status.equals(reviewed)){
                clear();reviewed=status;revision=UUID.randomUUID().toString();
            }
            return revision;
        }
        Status snapshot(){return reviewed;}
        Status reviewed(String token){return token.equals(revision)?reviewed:null;}
    }
    static Set<String> paths(Status status,String path){
        var result=new LinkedHashSet<String>();
        for(Change c:status.changes)if(path.isEmpty()||c.path.equals(path)||c.path.startsWith(path+"/"))
            result.add(c.path);
        if(result.isEmpty())throw new IllegalArgumentException();
        return result;
    }
    private static boolean swept;
    static void cleanup(Context c){
        if(swept)return;
        try{GitJournal.recover(c);}catch(IOException failure){
            android.widget.Toast.makeText(c,"Git 恢复未完成，已保留恢复文件，请先核对存档",android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        swept=true;
        File root=new File(c.getNoBackupFilesDir(),"git");
        if(!root.isDirectory())return;
        File[] abandoned=root.listFiles(f->f.getName().startsWith("pending-"));
        if(abandoned!=null&&abandoned.length>0)WORKER.execute(()->{
            for(File file:abandoned)remove(file);
        });
    }
    static void remove(File dir){
        try{RunFiles.erase(dir.toPath());}catch(IOException ignored){/* Retry on next cold start. */}
    }
    static File temporary(Context c)throws IOException{
        File root=new File(c.getNoBackupFilesDir(),"git");
        Files.createDirectories(root.toPath());
        return Files.createTempDirectory(root.toPath(),"pending-").toFile();
    }
    static GitStore create(Context c,File dir,String branch)throws Exception{
        checkBranch(c,branch);
        Repository repo=new FileRepositoryBuilder().setGitDir(dir).setBare().setInitialBranch(branch).build();
        try{
            repo.create(true);
            StoredConfig cfg=repo.getConfig();
            cfg.setBoolean("http",null,"followRedirects",false);
            cfg.setInt("pack",null,"threads",1);
            cfg.setInt("core",null,"bigFileThreshold",2<<20);
            cfg.save();
            return new GitStore(c,repo);
        }catch(Exception|Error e){repo.close();throw e;}
    }
    static GitStore open(Context c,String key)throws IOException{
        return new GitStore(c,new FileRepositoryBuilder().setGitDir(directory(c,key))
            .setBare().setMustExist(true).build());
    }
    private GitStore(Context c,Repository db){this.context=c;this.db=db;}
    public void close(){db.close();}
    static void checkBranch(Context c,String branch)throws IOException{
        if(branch.length()>180||branch.startsWith("-")||branch.equals(HEAD)||
            !Repository.isValidRefName(R_HEADS+branch)||branch.matches(".*[\\p{Cf}\\p{Cc}].*"))
            throw new IOException(c.getString(R.string.git_bad_branch));
    }
    private IOException stale(){return new IOException(context.getString(R.string.git_changed));}
    Head head()throws IOException{
        String ref=db.getFullBranch();
        if(ref==null||!ref.startsWith(R_HEADS))throw stale();
        return new Head(ref.substring(R_HEADS.length()),db.resolve(HEAD));
    }
    void require(Head expected)throws IOException{
        if(!expected.equals(head()))throw stale();
    }
    private void require(Project local,Status expected)throws IOException{
        require(expected.head);
        if(!expected.key.equals(local.key())||!expected.revision.equals(local.id()))throw stale();
    }
    private String config(String section,String sub,String key){
        return Objects.toString(db.getConfig().getString(section,sub,key),"");
    }
    private static void checkCancel()throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
    }
    // Preserve unmanaged files (e.g. LICENSE and .gitignore) in the Git tree.
    // Never resolve a symlink, submodule or arbitrary byte path to an editor file.
    private Map<String,Blob> tree(ObjectId commit)throws IOException{
        Map<String,Blob> result=new LinkedHashMap<>();
        if(commit==null)return result;
        try(var walk=new RevWalk(db);var files=new TreeWalk(db)){
            files.addTree(walk.parseCommit(commit).getTree());
            int count=0;
            while(files.next()){
                checkCancel();
                if(++count>Project.MAX_FILES+Project.MAX_FOLDERS+1||files.getDepth()>Project.MAX_DEPTH||
                    files.getPathLength()>1024)throw new IOException(context.getString(R.string.git_large));
                if(files.isSubtree()){files.enterSubtree();continue;}
                FileMode mode=files.getFileMode(0);
                String path=UTF_8.newDecoder().decode(ByteBuffer.wrap(files.getRawPath())).toString();
                if((mode!=FileMode.REGULAR_FILE&&mode!=FileMode.EXECUTABLE_FILE)||
                    result.put(path,new Blob(files.getObjectId(0),mode))!=null)
                    throw new IOException(context.getString(R.string.git_file_error));
            }
        }
        return result;
    }
    private String text(Blob blob,int limit)throws IOException{
        if(blob==null)return "";
        ObjectLoader data=db.open(blob.id,OBJ_BLOB);
        if(data.getSize()>limit)throw new IOException(context.getString(R.string.git_large));
        return UTF_8.newDecoder().decode(ByteBuffer.wrap(data.getBytes(limit))).toString();
    }
    private JSONObject metadata(Map<String,Blob> files)throws IOException{
        return files.containsKey(META)?Project.readMetadata(text(files.get(META),Project.SOURCE_LIMIT/2)
            .replaceFirst("^\uFEFF",""),true):new JSONObject();
    }
    // Git trees imply nonempty directories. Store only empty ones, plus window
    // settings and legacy mode. A plain main.cpp repository needs no manifest.
    private static String metadata(Project p){
        Set<String> empty=new TreeSet<>(p.folders);
        for(String path:p.files.keySet())empty.remove(FileExplorer.parent(path));
        for(String path:p.folders)empty.remove(FileExplorer.parent(path));
        if(empty.isEmpty()&&p.mode.equals("cpp")&&p.window.equals(WindowSettings.DEFAULT))return null;
        return p.window.store(Protocol.obj("format","vkstudio","version",1,"mode",p.mode,
            "folders",new JSONArray(empty))).toString()+"\n";
    }
    private static boolean managed(String path,boolean device){
        return Project.deviceFileName(path)||!device&&Project.NATIVE.contains(path);
    }
    Snapshot read(String name,ObjectId commit)throws IOException{
        Map<String,Blob> entries=tree(commit);
        JSONObject metadata=metadata(entries);
        // Let Project.check decide which entries a mode needs. Never invent a missing source file.
        Project p=new Project(name,metadata.optString("mode","cpp"),Map.of(),Project.directories(metadata));
        if(entries.containsKey(Project.ENTRY))p.files.put(Project.ENTRY,"");
        p.window=WindowSettings.from(metadata);
        int remaining=Project.SOURCE_LIMIT,other=0;
        long space=ProjectStorage.available();
        try(var batch=new ProjectStorage.Batch()){
            for(var entry:entries.entrySet()){
                checkCancel();
                String path=entry.getKey();
                if(path.equals(META))continue;
                if(!managed(path,p.onDevice())){other++;continue;}
                Blob blob=entry.getValue();
                if(Project.binaryFile(path)){
                    ObjectLoader data=db.open(blob.id,OBJ_BLOB);
                    if(data.getSize()>space)throw new IOException(context.getString(R.string.git_large));
                    try(InputStream in=data.openStream()){
                        String value=ProjectStorage.read(in,space,batch);
                        if(ProjectStorage.size(value,batch)!=data.getSize())throw new EOFException();
                        space-=data.getSize();
                        p.files.put(path,value);
                    }
                }else{
                    String s=text(blob,remaining);
                    int size=ProjectStorage.sourceBytes(s);
                    if(size<0)throw new IOException(context.getString(R.string.git_file_error));
                    remaining-=size;
                    p.files.put(path,s);
                }
            }
            p.check(batch);
            batch.publish(p);
        }
        return new Snapshot(p,other);
    }
    // A private untracked document must never have to enter history just to
    // permit a checkout. Keep it locally, abort if the incoming tree owns it.
    Project checkout(Project local,Status status,ObjectId id)throws IOException{
        require(local,status);
        if(!status.canCheckout())throw new IOException(context.getString(R.string.git_dirty));
        Project next=read(local.name,id).project;
        for(Change c:status.changes){
            if(next.files.putIfAbsent(c.path,local.files.get(c.path))!=null)
                throw new IOException(context.getString(R.string.git_conflict,c.path));
        }
        return next.check();
    }
    Project restoreFile(Project local,Head from,String path)throws IOException{
        require(from);
        Project old=read(local.name,from.id).project;
        if(!old.files.containsKey(path))throw stale();
        Project next=local.copy();
        next.files.put(path,old.files.get(path));
        return next.check();
    }
    private static String value(Project p,String path){return path.equals(META)?metadata(p):p.files.get(path);}
    // Content-addressed binary objects are immutable. Never cache paths or skip validation on writes.
    private static final Map<String,ObjectId> binaryIds=Collections.synchronizedMap(new WeakHashMap<>());
    private static InputStream cancellable(InputStream stream){
        return new FilterInputStream(stream){
            @Override public int read()throws IOException{checkCancel();return super.read();}
            @Override public int read(byte[] b,int off,int len)throws IOException{
                checkCancel();return super.read(b,off,Math.min(len,65536));
            }
        };
    }
    private static ObjectId blob(ObjectInserter out,String path,String value,boolean write)throws IOException{
        if(value==null)return null;
        if(Project.binaryFile(path)){
            checkCancel();
            ObjectId cached=write?null:binaryIds.get(value);
            if(cached!=null)return cached;
            long size=ProjectStorage.size(value);
            try(InputStream in=cancellable(ProjectStorage.open(value))){
                ObjectId id=write?out.insert(OBJ_BLOB,size,in):out.idFor(OBJ_BLOB,size,in);
                binaryIds.put(value,id);
                return id;
            }
        }
        byte[] data=value.getBytes(UTF_8);
        return write?out.insert(OBJ_BLOB,data):out.idFor(OBJ_BLOB,data);
    }
    Status status(Project p)throws IOException{
        p.check();
        Head current=head();
        Map<String,Blob> base=tree(current.id);
        List<Change> changes=new ArrayList<>();
        int other=0;
        Set<String> paths=new TreeSet<>(p.files.keySet());
        paths.add(META);
        for(String path:base.keySet()){
            if(managed(path,p.onDevice()))paths.add(path);
            else if(!path.equals(META))other++;
        }
        try(var hash=new ObjectInserter.Formatter()){
            for(String path:paths){
                checkCancel();
                ObjectId old=base.containsKey(path)?base.get(path).id:null;
                // Preserve the original manifest byte-for-byte when it represents
                // the same settings, regardless of whitespace, name or folder order.
                if(path.equals(META)&&old!=null){
                    JSONObject data=metadata(base);
                    Project prior=new Project(p.name,data.optString("mode","cpp"),p.files,Project.directories(data));
                    prior.window=WindowSettings.from(data);
                    if(p.folders.containsAll(prior.folders)&&Objects.equals(metadata(prior),metadata(p)))continue;
                }
                ObjectId next=blob(hash,path,value(p,path),false);
                if(!Objects.equals(old,next))changes.add(new Change(path,old,next));
            }
        }
        return new Status(current,p.key(),p.id(),List.copyOf(changes),other,config("user",null,"name"),config("user",null,"email"),
            config("remote","origin","url"));
    }
    private static boolean validField(String s){
        return !s.isBlank()&&s.length()<=160&&!s.matches("(?s).*[\\p{Cc}\\p{Cf}<>].*");
    }
    static void checkIdentity(Context context,String message,String author,String email)throws IOException{
        if(message.isBlank()||message.length()>4096||message.indexOf(0)>=0)
            throw new IOException(context.getString(R.string.git_identity_error));
        checkAuthor(context,author,email);
    }
    static void checkAuthor(Context context,String author,String email)throws IOException{
        if(!validField(author)||!validField(email)||!email.matches("[^\\s@]+@[^\\s@]+"))
            throw new IOException(context.getString(R.string.git_identity_error));
    }
    ObjectId commit(Project p,Status status,Set<String> selected,String message,String author,String email)throws IOException{
        ObjectId id=prepareCommit(p,status,selected,message,author,email);
        identity(author,email);
        checkCancel();
        advance(status.head,id);
        return id;
    }
    void identity(String author,String email)throws IOException{
        checkAuthor(context,author,email);
        StoredConfig cfg=db.getConfig();
        cfg.setString("user",null,"name",author);
        cfg.setString("user",null,"email",email);
        cfg.save();
    }
    ObjectId prepareCommit(Project p,Status status,Set<String> selected,String message,String author,String email)throws IOException{
        require(p,status);
        checkIdentity(context,message,author,email);
        Map<String,Blob> files=tree(status.head.id);
        int count=0;
        ObjectId id;
        PersonIdent who=new PersonIdent(author,email);
        try(var out=db.newObjectInserter()){
            for(Change change:status.changes){
                checkCancel();
                String path=change.path;
                if(!selected.contains(path))continue;
                ObjectId next=blob(out,path,value(p,path),true);
                if(!Objects.equals(next,change.after))throw stale();
                if(next==null)files.remove(path);
                else files.put(path,new Blob(next,files.containsKey(path)?files.get(path).mode:FileMode.REGULAR_FILE));
                count++;
            }
            if(p.files.containsKey(Project.ENTRY)&&!files.containsKey(Project.ENTRY))
                throw new IOException(context.getString(R.string.git_entry));
            if(count==0||count!=selected.size())throw stale();
            DirCache cache=DirCache.newInCore();
            DirCacheBuilder builder=cache.builder();
            for(var f:files.entrySet()){
                DirCacheEntry entry=new DirCacheEntry(f.getKey());
                entry.setFileMode(f.getValue().mode);
                entry.setObjectId(f.getValue().id);
                builder.add(entry);
            }
            builder.finish();
            CommitBuilder commit=new CommitBuilder();
            commit.setTreeId(cache.writeTree(out));
            if(status.head.id!=null)commit.setParentId(status.head.id);
            commit.setAuthor(who);
            commit.setCommitter(who);
            commit.setMessage(message.strip()+"\n");
            id=out.insert(commit);
            out.flush();
        }
        // Partial commits can combine incompatible paths/settings from two revisions.
        if(count<status.changes.size())read(p.name,id);
        checkCancel();
        return id;
    }
    void advance(Head from,ObjectId to)throws IOException{
        require(from);
        RefUpdate update=db.updateRef(R_HEADS+from.branch);
        update.setExpectedOldObjectId(from.id==null?ObjectId.zeroId():from.id);
        update.setNewObjectId(to);
        if(!Set.of(RefUpdate.Result.NEW,RefUpdate.Result.FAST_FORWARD,RefUpdate.Result.NO_CHANGE).contains(update.update()))
            throw new IOException(context.getString(R.string.git_diverged));
    }
    void checkForward(Head from,ObjectId to)throws IOException{
        require(from);
        try(var walk=new RevWalk(db)){
            if(from.id!=null&&!walk.isMergedInto(walk.parseCommit(from.id),walk.parseCommit(to)))
                throw new IOException(context.getString(R.string.git_diverged));
        }
    }
    List<Head> branches()throws IOException{
        List<Head> branches=new ArrayList<>();
        for(Ref ref:db.getRefDatabase().getRefsByPrefix(R_HEADS))
            branches.add(new Head(ref.getName().substring(R_HEADS.length()),ref.getObjectId()));
        return branches;
    }
    void switchTo(Head from,Head to,boolean create)throws IOException{
        require(from);
        checkBranch(context,to.branch);
        String ref=R_HEADS+to.branch;
        if(create){
            if(from.id==null||!from.id.equals(to.id))throw stale();
            RefUpdate branch=db.updateRef(ref);
            branch.setExpectedOldObjectId(ObjectId.zeroId());
            branch.setNewObjectId(from.id);
            if(branch.update()!=RefUpdate.Result.NEW)throw new IOException(context.getString(R.string.git_branch_exists));
        }
        if(to.id==null||!to.id.equals(db.resolve(ref)))throw stale();
        RefUpdate.Result result=db.updateRef(HEAD,true).link(ref);
        if(!Set.of(RefUpdate.Result.NEW,RefUpdate.Result.FORCED,RefUpdate.Result.NO_CHANGE).contains(result))throw stale();
    }
    List<Log> log(ObjectId start,int limit)throws IOException{
        List<Log> lines=new ArrayList<>();
        try(var walk=new RevWalk(db)){
            walk.markStart(walk.parseCommit(start));
            for(RevCommit commit:walk){
                checkCancel();
                var author=commit.getAuthorIdent();
                lines.add(new Log(commit.copy(),StudioActions.clip(commit.getShortMessage(),200),
                    author==null?"":StudioActions.clip(author.getName(),80),1000L*commit.getCommitTime()));
                if(lines.size()==limit)break;
            }
        }
        return lines;
    }
    List<Change> changes(ObjectId previous,ObjectId next)throws IOException{
        Map<String,Blob> old=tree(previous),current=tree(next);
        Set<String> paths=new TreeSet<>(old.keySet());
        paths.addAll(current.keySet());
        List<Change> changes=new ArrayList<>();
        for(String path:paths){
            Blob a=old.get(path),b=current.get(path);
            if(!Objects.equals(a,b))changes.add(new Change(path,a==null?null:a.id,b==null?null:b.id));
        }
        return changes;
    }
    List<Change> changes(ObjectId id)throws IOException{
        try(var walk=new RevWalk(db)){
            RevCommit commit=walk.parseCommit(id);
            return changes(commit.getParentCount()==0?null:commit.getParent(0),id);
        }
    }
    Diff diff(Change change,Project draft)throws IOException{
        String path=change.path;
        long before=change.before==null?0:db.open(change.before,OBJ_BLOB).getSize();
        String local=draft==null?null:value(draft,path);
        long after=change.after==null?0:draft==null?db.open(change.after,OBJ_BLOB).getSize():
            Project.binaryFile(path)?ProjectStorage.size(local):ProjectStorage.sourceBytes(local);
        int limit=512*1024;
        if(Project.binaryFile(path)||!path.equals(META)&&!managed(path,false)||before>limit||after>limit)
            return new Diff(null,before,after);
        String a=change.before==null?"":text(new Blob(change.before,null),limit);
        String b=change.after==null?"":draft!=null?local:text(new Blob(change.after,null),limit);
        var diff=new LineDiff(a,b);
        var result=new StringBuilder();
        for(var edit:diff.edits){
            result.append("@@ -").append(edit.oldStart()+1).append(",").append(edit.oldEnd()-edit.oldStart())
                .append(" +").append(edit.newStart()+1).append(",").append(edit.newEnd()-edit.newStart()).append(" @@\n");
            for(int i=edit.oldStart();i<edit.oldEnd()&&result.length()<64000;i++)
                result.append('-').append(diff.before.display(i,true)).append('\n');
            for(int i=edit.newStart();i<edit.newEnd()&&result.length()<64000;i++)
                result.append('+').append(diff.after.display(i,true)).append('\n');
            if(result.length()>=64000){result.append("…\n");break;}
        }
        return new Diff(result.toString(),before,after);
    }
}
