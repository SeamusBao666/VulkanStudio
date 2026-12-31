package dev.vklab.lab;

import java.io.*;
import java.util.*;
import java.util.function.*;
import java.util.regex.Pattern;
import org.eclipse.jgit.lib.ObjectId;
import org.json.*;
import static dev.vklab.lab.GitStore.*;
import static dev.vklab.lab.Protocol.obj;

/** One selection per authorized caller. All repository work uses GitStore's queue.
 * Only the foreground editor can publish a prepared change or return private results. */
final class GitActions {
    private final Selection selected=new Selection();
    // A result from Git is data, never authorisation. One review per new source and risky
    // operation in this caller's lease. An actual tree import must survive task/process changes.
    private boolean exposed;
    private final Map<String,String> reviewedRisks=new HashMap<>();
    static void imported(StudioActivity a,Project p){
        a.resetRunConfirmation();
        a.getSharedPreferences("external-source",0).edit().putBoolean(p.key(),true).apply();
    }
    void observe(JSONObject result){
        if(result.optBoolean("untrusted")){
            exposed=true;
            reviewedRisks.clear();
        }
    }
    static boolean incoming(StudioActivity a,Project p){
        return a.getSharedPreferences("external-source",0).getBoolean(p.key(),false);
    }
    boolean needsReview(StudioActivity a,Project p,String operation){
        if(!exposed&&!incoming(a,p))return false;
        return !(p.key()+p.id()).equals(reviewedRisks.get(operation));
    }
    void reviewed(StudioActivity a,Project p,String operation){
        // A UI click, restore, external disclosure or delete never approves another target.
        if(Set.of("run","play","build").contains(operation))reviewedRisks.put(operation,p.key()+p.id());
        if(operation.equals("run")||operation.equals("play"))
            a.getSharedPreferences("external-source",0).edit().remove(p.key()).apply();
    }
    // A queued cancellation still completes once, so AF dispatch and lease cleanup cannot hang.
    private static final class Job {
        private Thread worker;
        private boolean cancelled;
        synchronized void start()throws IOException{
            if(cancelled)throw new InterruptedIOException();
            worker=Thread.currentThread();
        }
        synchronized void cancel(){cancelled=true;if(worker!=null)worker.interrupt();}
        synchronized void ended(){worker=null;}
        synchronized boolean cancelled(){return cancelled;}
    }
    private Job job;
    void cancel(){if(job!=null)job.cancel();}
    void clear(){cancel();selected.clear();}
    String selectionNotice(){
        var files=new TreeSet<>(selected.paths);
        return "\n已选 "+files.size()+" 项\n"+String.join("\n",files.stream().limit(8).toList())+
            (files.size()>8?"\n…":"");
    }
    private interface Result { JSONObject apply()throws Exception; }
    private static final class Refused extends IOException { Refused(String reason){super(reason);} }
    private static final String STALE="工程、分支或授权已变化，请重新 git_status";
    private static final String FAILED="Git 操作未完成，请核对改动、路径和本地分支";
    private static final String DIRTY="先保存工程并提交已跟踪改动。未跟踪路径不得与目标版本冲突";
    private static final Pattern SECRET=Pattern.compile(
        "(?i)(?:[\\p{Cf}]|://|(?<!@)@(?!@)|bearer |password|passwd|api[ _-]?key|token|secret|credential|authorization|private key|gh[pousr]_|github_pat_|sk-[\\w-]{8}|[a-z0-9_+-]{36,}|密钥|密码|令牌)");
    private static boolean visible(String path){
        return !Project.document(path)&&!SECRET.matcher(path).find();
    }
    private static String safe(String text){return SECRET.matcher(text).find()?"[hidden]":text;}
    private static String id(ObjectId id){return id==null?"":id.name();}

    void submit(StudioActivity a,EditGuard guard,JSONObject c,BooleanSupplier valid,BiConsumer<JSONObject,String> done){
        String op=c.optString("action");
        boolean writes=StudioActionSchema.gitWrite(op);
        var draft=a.current().copy();
        boolean dirty=a.unsaved();
        int epoch=a.gitEpoch();
        BooleanSupplier live=()->valid.getAsBoolean()&&a.gitEpoch()==epoch&&a.canUseProjectTools()&&
            (!writes||!a.deviceActive())&&dirty==a.unsaved()&&a.unchanged(draft);
        if(!live.getAsBoolean()){done.accept(null,STALE);return;}
        boolean aggregate=op.equals("git_changes");
        var reviewed=aggregate?selected.snapshot():selected.reviewed(c.optString("revision"));
        if(c.has("revision")&&reviewed==null){done.accept(null,STALE);return;}
        var staged=Set.copyOf(selected.paths);
        cancel();
        Job request=job=new Job();
        WORKER.execute(()->{
            File pending=null;
            Result result;
            try{
                request.start();
                if(op.equals("git_commit")||op.equals("git_init"))draft.prepareStorage();
                boolean exists=GitStore.exists(a,draft.key());
                if(!exists&&op.equals("git_init")){
                    File dir=pending=GitStore.temporary(a);
                    try(var repo=GitStore.create(a,dir,"main")){repo.head();}
                    result=()->{
                        a.publishGit(draft,()->GitStore.publish(a,draft.key(),dir));
                        clear();
                        return obj("initialized",true,"branch","main");
                    };
                }else if(!exists&&op.equals("git_status")){
                    result=()->{clear();return summary(a,draft,null,0);};
                }else if(!exists)throw new Refused("当前工程尚未初始化，请先 git_init");
                else if(op.equals("git_init"))throw new Refused("仓库已存在，请先 git_status");
                else try(var repo=GitStore.open(a,draft.key())){
                    result=prepare(a,guard,c,draft,dirty,staged,reviewed,repo);
                }
            }catch(Exception e){
                String reason=e instanceof Refused?e.getMessage():FAILED;
                result=()->{throw new Refused(reason);};
            }
            request.ended();
            File dir=pending;
            Result prepared=result;
            a.runOnUiThread(()->{
                JSONObject data=null;
                String error=null;
                try{
                    if(job!=request||request.cancelled())throw new Refused(STALE);
                    job=null;
                    // Aggregate diffs carry no caller revision. Compare the task's own selection
                    // before publishing, including transitions from an empty selection.
                    var active=aggregate?selected.snapshot():selected.reviewed(c.optString("revision"));
                    if(!live.getAsBoolean()||(aggregate||reviewed!=null)&&
                            (reviewed!=active||!selected.paths.equals(staged)))throw new Refused(STALE);
                    data=prepared.apply();
                    observe(data);
                }catch(Refused e){error=e.getMessage();}
                catch(EditGuard.Conflict e){error="用户已修改文件，请先读取最新完整内容";}
                catch(Exception e){error=FAILED;}
                finally{if(dir!=null)WORKER.execute(()->GitStore.remove(dir));}
                done.accept(data,error);
            });
        });
    }

    private static JSONObject summary(StudioActivity a,Project p,Status s,int count){
        return obj("initialized",s!=null,"hasCommits",s!=null&&s.head().id()!=null,
            "saved",a.getFileStreamPath(p.key()).isFile(),"draftUnsaved",a.unsaved(),"changeCount",count);
    }
    private JSONObject status(StudioActivity a,Project p,Status s,int offset)throws Exception{
        var changes=s.changes().stream().filter(ch->visible(ch.path())).toList();
        String token=selected.review(s);
        var items=new JSONArray();
        for(var ch:changes.stream().skip(offset).limit(30).toList()){
            items.put(obj("path",ch.path(),"kind",ch.kind(),"selected",selected.paths.contains(ch.path()),
                "restorable",ch.before()!=null&&!META.equals(ch.path())));
        }
        return summary(a,p,s,changes.size()).put("revision",token).put("branch",safe(s.head().branch()))
            .put("head",id(s.head().id())).put("identityConfigured",!s.author().isBlank()&&!s.email().isBlank())
            .put("changes",items).put("selectedCount",selected.paths.size())
            .put("next",offset+items.length()<changes.size()?offset+items.length():null);
    }
    private Result prepare(StudioActivity a,EditGuard guard,JSONObject c,Project draft,boolean dirty,
                           Set<String> staged,Status reviewed,GitStore repo)throws Exception{
        String op=c.getString("action"),path=c.optString("path"),name=c.optString("name");
        int offset=c.optInt("offset");
        Head head=repo.head();
        if(op.equals("git_branches")){
            var list=repo.branches();
            var branches=new JSONArray();
            for(var h:list.stream().skip(offset).limit(30).toList())
                branches.put(obj("name",safe(h.branch()),"head",id(h.id()),"current",h.equals(head)));
            return ()->obj("branches",branches,"next",offset+branches.length()<list.size()?offset+branches.length():null);
        }
        if(op.equals("git_log")){
            var log=head.id()==null?List.<Log>of():repo.log(head.id(),100);
            var commits=new JSONArray();
            for(var entry:log.stream().skip(offset).limit(10).toList())
                commits.put(obj("commit",id(entry.id()),"subject",safe(entry.subject()),"time",entry.time()));
            return ()->obj("commits",commits,"untrusted",true,"next",offset+commits.length()<log.size()?offset+commits.length():null);
        }
        Status s=repo.status(draft);
        if(op.equals("git_status"))return ()->status(a,draft,s,offset);
        if(!s.head().equals(head))throw new Refused(STALE);
        if(!visible(path)||!safe(name).equals(name))throw new Refused(FAILED);
        if(op.equals("git_changes")){
            if(!staged.isEmpty()&&!s.equals(reviewed))throw new Refused(STALE);
            boolean chosen=c.getString("target").equals("staged");
            var matching=s.changes().stream().filter(ch->visible(ch.path())&&
                (path.isEmpty()||path.equals(".")||path.equals(ch.path())||ch.path().startsWith(path+"/"))&&
                (chosen?staged.contains(ch.path()):!staged.contains(ch.path())&&ch.before()!=null)).toList();
            var files=new JSONArray();
            int remaining=5000;
            for(var change:matching.stream().skip(offset).limit(10).toList()){
                if(remaining<=0)break;
                var delta=repo.diff(change,draft);
                String text=delta.text()==null||META.equals(change.path())?"":safe(delta.text());
                int end=Math.min(remaining,text.length());
                if(end<text.length()&&Character.isLowSurrogate(text.charAt(end)))end--;
                files.put(obj("path",change.path(),"kind",change.kind(),"oldBytes",delta.oldBytes(),"newBytes",delta.newBytes(),
                    "text",text.substring(0,end),"more",end<text.length()));
                remaining-=end;
            }
            return ()->obj("staged",chosen,"untrusted",true,"files",files,"total",matching.size(),
                "next",offset+files.length()<matching.size()?offset+files.length():null,"revision",selected.review(s));
        }
        if(op.equals("git_diff")){
            var change=s.changes().stream().filter(ch->ch.path().equals(path)).findFirst().orElseThrow();
            var diff=repo.diff(change,draft);
            String text=diff.text()==null||path.equals(META)?"":safe(diff.text());
            int start=Math.min(offset,text.length()),end=Math.min(text.length(),start+4000);
            if(start<text.length()&&Character.isLowSurrogate(text.charAt(start)))throw new Refused(FAILED);
            if(end<text.length()&&Character.isHighSurrogate(text.charAt(end-1)))end--;
            int stop=end;
            return ()->obj("path",path,"kind",change.kind(),"oldBytes",diff.oldBytes(),"newBytes",diff.newBytes(),
                "untrusted",true,"text",text.substring(start,stop),"next",stop<text.length()?stop:null);
        }
        String revision=c.getString("revision");
        if(!s.equals(reviewed))throw new Refused(STALE);
        switch(op){
            case "git_add","git_unstage" -> {
                var paths=GitStore.paths(s,path.equals(".")?"":path);
                paths.removeIf(p->!visible(p));
                if(paths.isEmpty())throw new Refused(FAILED);
                return ()->{
                    if(op.equals("git_add"))selected.paths.addAll(paths);else selected.paths.removeAll(paths);
                    return obj("selectedCount",selected.paths.size(),"revision",revision);
                };
            }
            case "git_commit" -> {
                if(staged.isEmpty())throw new Refused("先用 git_add 选择改动");
                String subject=c.getString("subject").strip();
                if(subject.isBlank()||subject.codePoints().anyMatch(Character::isISOControl)||!safe(subject).equals(subject))
                    throw new Refused("请用简短、不含敏感信息的单行标题");
                if(s.author().isBlank()||s.email().isBlank())
                    return ()->obj("userRequired",true,"reason","请本人在 Git 面板设置本地提交身份，再查看状态并重新选择");
                ObjectId commit=repo.prepareCommit(draft,s,staged,subject,s.author(),s.email());
                return ()->{
                    try(var current=GitStore.open(a,draft.key())){
                        current.require(head);
                        a.publishGit(draft,()->current.advance(head,commit));
                    }
                    clear();
                    return obj("commit",id(commit),"committed",staged.size());
                };
            }
            case "git_create_branch" -> {
                GitStore.checkBranch(a,name);
                return ()->{
                    try(var current=GitStore.open(a,draft.key())){current.switchTo(head,new Head(name,head.id()),true);}
                    clear();
                    return obj("branch",name,"head",id(head.id()));
                };
            }
            case "git_restore_file","git_switch","git_restore" -> {
                Head target;
                Project next;
                if(op.equals("git_restore_file")){
                    if(META.equals(path))throw new Refused("project.json 是工程设置，请核对窗口、目录设置或从历史恢复整个草稿");
                    if(s.changes().stream().noneMatch(ch->ch.path().equals(path)&&ch.before()!=null))throw new Refused(FAILED);
                    target=head;
                    next=repo.restoreFile(draft,head,path);
                }else{
                    if(dirty||!s.canCheckout())throw new Refused(DIRTY);
                    if(op.equals("git_switch")){
                        target=repo.branches().stream().filter(h->h.branch().equals(name)).findFirst().orElseThrow();
                    }else{
                        var entry=repo.log(head.id(),100).stream().filter(l->id(l.id()).equals(c.optString("commit"))).findFirst().orElseThrow();
                        target=new Head(head.branch(),entry.id());
                    }
                    try{next=repo.checkout(draft,s,target.id());}
                    catch(IOException conflict){throw new Refused(DIRTY);}
                }
                var paths=new HashSet<>(draft.files.keySet());
                paths.addAll(next.files.keySet());
                paths.removeIf(p->Objects.equals(draft.files.get(p),next.files.get(p)));
                if(paths.stream().anyMatch(p->!visible(p))||!draft.documentFolders().equals(next.documentFolders()))
                    throw new Refused("涉及私有文件，请本人在 Git 面板核对");
                return ()->{
                    for(String file:paths)guard.check("write",file,a.activePath());
                    try(var current=GitStore.open(a,draft.key())){
                        current.require(head);
                        if(op.equals("git_switch"))a.applyGit(next,()->current.switchTo(head,target,false),guard);
                        else if(!a.backup()||!a.modify(next,Project.ENTRY,guard))throw new Refused(FAILED);
                    }
                    clear();
                    if(!op.equals("git_switch"))imported(a,next);
                    return obj("source",id(target.id()),"untrusted",true,"changedFiles",paths.size(),"draftUnsaved",a.unsaved());
                };
            }
            default -> throw new Refused(FAILED);
        }
    }
}
