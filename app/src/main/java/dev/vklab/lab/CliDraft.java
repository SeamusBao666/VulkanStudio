package dev.vklab.lab;

import android.content.Context;
import android.util.AtomicFile;
import java.io.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static dev.vklab.lab.Protocol.hash;

/**
 * Main-thread lease on one editor task. Only editable source crosses the boundary.
 * A receipt identifies an already published result. It never grants a second write.
 */
final class CliDraft {
    private static final String STALE="工程、账号或指令已变化，未覆盖当前草稿。请重新核对。";
    private final String scope;
    private final AtomicFile journal;
    private AgentDriver.Draft issued;
    private Project source;
    private int version;
    private Set<String> reviewed=Set.of();
    private int reviewedEpoch;

    CliDraft(Context context,String scope){
        this.scope=scope;
        // There is exactly one active work.json slot. Keep only opaque hashes,
        // not account identifiers, file paths, model text or a second copy of the draft.
        journal=new AtomicFile(new File(context.getNoBackupFilesDir(),"editor-cli-receipt"));
    }

    static String scope(String provider,String profile,String project,String conversation){
        String owner=profile.isEmpty()||conversation.isEmpty()?UUID.randomUUID().toString():profile;
        return hash("editor-cli-v1\n"+provider+"\n"+owner+"\n"+project+"\n"+conversation);
    }
    String scope(){return scope;}

    private static boolean shared(String path){
        return !Project.document(path)&&!Project.binaryFile(path)&&Project.deviceFileName(path);
    }
    private static Map<String,String> sources(Project live){
        var files=new LinkedHashMap<>(live.files);
        files.keySet().removeIf(path->!shared(path));
        return Collections.unmodifiableMap(files);
    }
    void clearReview(){reviewed=Set.of();}
    void invalidate(){
        issued=null;source=null;clearReview();
    }
    private boolean current(Project live,int turn){
        return source!=null&&version==turn&&source.name.equals(live.name)&&source.sameContents(live);
    }
    boolean matches(AgentDriver.Draft target,Project live,int turn){
        return issued==target&&current(live,turn);
    }
    AgentDriver.Draft snapshot(Project live,int turn)throws IOException{
        if(!live.onDevice())throw new IOException("需要可编辑的 C++ 工程");
        if(!current(live,turn)){
            invalidate();
            source=live.copy();
            version=turn;
            issued=new AgentDriver.Draft(live.key(),hash(scope+UUID.randomUUID()),sources(live));
        }
        return issued;
    }
    void review(Project live,int turn,Set<String> paths,int epoch)throws IOException{
        if(!current(live,turn))throw new IOException(STALE);
        reviewed=Set.copyOf(paths);reviewedEpoch=epoch;
    }
    private static String fingerprint(Map<String,String> files){
        var data=new StringBuilder();
        new TreeMap<>(files).forEach((key,text)->data.append(key.length()).append(':').append(key)
            .append(ProjectStorage.textHash(text)));
        return hash(data.toString());
    }
    private String previous()throws IOException{
        try{return new String(journal.readFully(),UTF_8);}
        catch(FileNotFoundException none){if(journal.getBaseFile().exists())throw none;return "";}
    }
    private void reserve(String marker)throws IOException{
        FileOutputStream out=journal.startWrite();
        try{out.write(marker.getBytes(UTF_8));journal.finishWrite(out);}
        catch(IOException failure){journal.failWrite(out);throw failure;}
        if(!marker.equals(previous()))throw new IOException("无法记录草稿回执，未提交");
    }
    record Change(Project next,Set<String> paths,String marker,boolean approved){
        String warning()throws IOException{
            var line=new StringBuilder("将以下改动一起写入当前工程草稿，可一次撤销。\n");
            for(String path:paths){
                if(line.length()>32000)throw new IOException("审核内容过长，请分批核对");
                line.append(next.files.containsKey(path)?"写入 ":"删除 ").append(path).append('\n');
            }
            return line.toString();
        }
    }
    // Validate the entire immutable batch before any stateful action. Omitted source
    // files are deletions. Folders, binary data and documents stay in the editor.
    Change plan(Context context,Project live,int turn,EditGuard guard,AgentDriver.Draft base,
                Map<String,String> files,String receipt,int epoch)throws IOException{
        // A user decision applies only to the next result, including malformed
        // or stale results. No later command can consume an abandoned approval.
        Set<String> approvedPaths=reviewed;
        reviewed=Set.of();
        if(base==null||receipt==null||receipt.isBlank()||receipt.length()>512||
                !live.key().equals(base.project())||!live.onDevice()||
                files.size()>Project.MAX_FILES||!files.containsKey(Project.ENTRY))throw new IOException(STALE);
        long total=0;
        for(var e:files.entrySet()){
            String path=e.getKey(),value=e.getValue();
            if(path==null||value==null||!shared(path))throw new IOException("草稿含未授权文件");
            int bytes=ProjectStorage.sourceBytes(value);
            if(bytes<0||(total+=bytes)>Project.SOURCE_LIMIT)throw new IOException("工程文本无效或过大");
        }
        String token=hash(scope+"\n"+receipt);
        String batch=hash(token+base.revision()+fingerprint(base.files())+fingerprint(files));
        String last=previous();
        if(last.startsWith(token)){
            // A crash after reserving but before work.json was replaced is not success.
            // Never re-execute from a stale receipt, even after a manual undo.
            if(!last.equals(token+batch+live.id())||!sources(live).equals(files))throw new IOException(STALE);
            Project disk=Project.load(context,"work.json");
            if(disk==null||!live.name.equals(disk.name)||!live.sameContents(disk))throw new IOException(STALE);
            return null;
        }
        if(!current(live,turn)||!issued.equals(base))throw new IOException(STALE);
        if(base.files().equals(files))return null;
        var next=live.copy();
        next.files.keySet().removeIf(path->shared(path)&&!files.containsKey(path));
        // check() materializes parent folders. A source can replace an old directory
        // only where the removed sources implied it. Kept files and explicit empty
        // subfolders still reconstruct their own parents and reject a collision.
        for(String old:base.files().keySet()){
            if(files.containsKey(old))continue;
            boolean replaced=false;
            for(int i=old.indexOf('/');i>=0;i=old.indexOf('/',i+1)){
                String dir=old.substring(0,i);
                replaced|=files.containsKey(dir);
                if(replaced)next.folders.remove(dir);
            }
        }
        files.forEach((path,value)->{
            if(!value.equals(next.files.get(path)))next.files.put(path,value);
        });
        next.check();
        var paths=EditGuard.differences(live,next);
        for(String path:paths)guard.check(files.containsKey(path)?"write":"remove",path,Project.ENTRY);
        boolean approved=!approvedPaths.isEmpty();
        if(approved&&(reviewedEpoch!=epoch||!approvedPaths.equals(paths)))
            throw new IOException("文件范围或操作授权已变化，请重新核对");
        return new Change(next,Set.copyOf(paths),token+batch+next.id(),approved);
    }

    @FunctionalInterface interface Publisher {void publish(Project candidate)throws IOException;}
    void publish(Change change,Project live,int turn,Publisher writer)throws IOException{
        if(!current(live,turn))throw new IOException(STALE);
        reserve(change.marker());
        invalidate();
        writer.publish(change.next());
    }
}
