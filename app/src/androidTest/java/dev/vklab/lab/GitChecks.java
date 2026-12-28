package dev.vklab.lab;

import android.content.Context;
import android.content.Intent;
import android.app.AlertDialog;
import android.view.*;
import android.widget.*;
import java.util.concurrent.*;
import java.io.*;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.util.*;
import javax.net.ssl.*;
import org.eclipse.jgit.lib.*;
import org.eclipse.jgit.transport.RemoteRefUpdate;
import static dev.vklab.lab.StudioAiChecks.check;
import static dev.vklab.lab.StudioAiChecks.invalid;
import static dev.vklab.lab.StudioAiChecks.field;

final class GitChecks {
    private static ObjectId commit(GitStore repo,Project p,String message,Set<String> paths)throws Exception{
        return repo.commit(p,repo.status(p),paths,message,"Test Author","test@example.invalid");
    }
    static void run(Context ctx,String cert)throws Exception{
        ProjectStorage.init(ctx);
        for(String url:List.of("file:///tmp/x","http://example.org/p","ssh://example.org/p","https://user:secret@example.org/p",
                "https://example.org/p?token=x","https://example.org/../p","https://example.org/p#fragment","https://example.org/"))
            invalid(url,()->GitRemote.validate(ctx,url));
        for(String branch:List.of("","-f","HEAD","topic..x","../evil","a/b.lock","a:refs/heads/main"))
            invalid(branch,()->GitStore.checkBranch(ctx,branch));
        File dir=GitStore.temporary(ctx);
        byte[] data=new byte[32768];
        new Random(20).nextBytes(data);
        Project p=new Project("Git test","cpp",Map.of("main.cpp","int main(){return 0;}\r\n",
            "说明.md","private","模型/mesh.bin",Base64.getEncoder().encodeToString(data)),List.of("empty/folder"));
        p.window=new WindowSettings(1,2,true,false);
        p.check();
        GitStore.Head first,second;
        try{
            try(GitStore repo=GitStore.create(ctx,dir,"main")){
                check(repo.status(p).changes().size()==4,"initial files");
                invalid("missing main",()->repo.commit(p,repo.status(p),Set.of("说明.md"),"partial","X","x@y"));
                var id=commit(repo,p,"First",Set.of("main.cpp","模型/mesh.bin","project.json"));
                first=repo.head();
                check(first.id().equals(id)&&repo.status(p).changes().size()==1,"partial commit");
                Project initial=repo.read(p.name,id).project();
                check(initial.sameContents(p.codeOnly()),"initial tree and empty folder");
                try(var in=ProjectStorage.open(initial.files.get("模型/mesh.bin"))){
                    check(Arrays.equals(data,in.readAllBytes()),"binary bytes");
                }
                check(Project.read(initial.archive()).sameContents(initial),"Git tree -> ZIP -> Project");
                check(repo.checkout(p,repo.status(p),id).sameContents(p),"keep private untracked notes");
                var reviewed=repo.status(p);
                var later=p.copy();
                later.files.put("local/cache.bin",Base64.getEncoder().encodeToString(data));
                invalid("stale checkout",()->repo.checkout(later,reviewed,id));
                invalid("stale commit",()->repo.commit(later,reviewed,Set.of("说明.md"),"stale","X","x@y"));
                invalid("other project",()->repo.checkout(p.renamed("other"),reviewed,id));
                var preserved=repo.checkout(later,repo.status(later),id);
                check(Project.read(preserved.archive()).sameContents(later),"untracked nested binary and private document");
                check(!Project.read(preserved.codeOnly().archive()).files.containsKey("说明.md"),"private share excluded");
                p.files.put("main.cpp","int main(){return 1;}\n");
                p.files.remove("模型/mesh.bin");
                var state=repo.status(p);
                check(state.changes().size()==4,"M D A + newly empty folder");
                invalid("dirty checkout",()->repo.checkout(p,state,id));
                check(repo.restoreFile(p,first,"main.cpp").source().equals(initial.source()),"single file");
                check(repo.restoreFile(p,first,"模型/mesh.bin").files.containsKey("模型/mesh.bin"),"restore deletion");
                check(repo.diff(state.changes().get(0),p).text().contains("+int main(){return 1;}"),"draft diff");
                commit(repo,p,"Second",Set.of("main.cpp","说明.md","模型/mesh.bin","project.json"));
                second=repo.head();
                check(repo.status(p).changes().isEmpty(),"clean");
                check(repo.log(second.id(),100).size()==2&&repo.changes(second.id()).size()==4,"history");
                check(repo.read(p.name,second.id()).project().sameContents(p),"restored");
                invalid("stale head",()->repo.advance(first,second.id()));
                invalid("rewind",()->repo.advance(second,first.id()));
                repo.switchTo(second,new GitStore.Head("topic/mobile",second.id()),true);
                check(repo.head().branch().equals("topic/mobile"),"new branch");
                Project changed=p.copy();
                changed.files.put("extra.hpp","#pragma once\n");
                commit(repo,changed,"Topic",Set.of("extra.hpp"));
                var topic=repo.head();
                repo.switchTo(topic,second,false);
                check(repo.head().equals(second)&&repo.branches().size()==2,"switch");
                invalid("untracked overlap",()->repo.checkout(changed,repo.status(changed),topic.id()));
                repo.checkForward(second,topic.id());
                repo.advance(second,topic.id());
                check(repo.status(changed).changes().isEmpty(),"fast-forward");
                if(cert!=null)network(ctx,repo,changed,cert);
            }
            try(var db=new org.eclipse.jgit.storage.file.FileRepositoryBuilder().setGitDir(dir).setMustExist(true).build()){
                check(db.getBranch().equals("main")&&db.resolve("main~1").equals(second.id()),"reopen");
            }
        }finally{GitStore.remove(dir);}
    }
    private static <T extends View> void find(View view,Class<T> type,List<T> found){
        if(type.isInstance(view))found.add(type.cast(view));
        if(view instanceof ViewGroup group)
            for(int i=0;i<group.getChildCount();i++)find(group.getChildAt(i),type,found);
    }
    private static <T extends View> List<T> views(Set<AlertDialog> dialogs,Class<T> type){
        List<T> found=new ArrayList<>();
        for(AlertDialog dialog:dialogs)if(dialog.isShowing()&&dialog.getWindow().getDecorView().hasWindowFocus())
            find(dialog.getWindow().getDecorView(),type,found);
        return found;
    }
    @SuppressWarnings("unchecked")
    static void editor(StudioAiChecks test,Context ctx)throws Exception{
        check(android.os.Build.MODEL.contains("sdk_gphone"),"phone AVD only");
        var a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        var ui=(StudioUi)field(a,"ui");
        var panel=(GitPanel)field(a,"git");
        var dialogs=(Set<AlertDialog>)field(panel,"dialogs");
        var runner=(DeviceRunner)field(a,"deviceRunner");
        var old=new Project[1];
        var demo=new Project("Git "+UUID.randomUUID().toString().substring(0,8),"cpp",Map.of(
            "main.cpp","#include <cstdio>\n#include \"lib/value.hpp\"\nint main(){puts(VALUE);}\n",
            "lib/value.hpp","#define VALUE \"git round trip\"\n","notes.md","local only")).check();
        try{
            test.awaitUi(a::hasWindowFocus,"editor");
            test.runOnMainSync(()->{
                old[0]=a.current().copy();
                a.loadDraft(demo);
                ui.bridge.performClick();
            });
            test.awaitUi(()->a.controls.focusedWindow()!=null&&!a.hasWindowFocus(),"more menu");
            test.uiScreen("git-menu");
            test.runOnMainSync(()->{
                List<ListView> menus=new ArrayList<>();
                find(a.controls.focusedWindow(),ListView.class,menus);
                var menu=menus.get(0);
                for(int i=0;i<menu.getCount();i++)if(a.getString(R.string.git_title).equals(menu.getItemAtPosition(i))){
                    menu.performItemClick(menu.getChildAt(i),i,menu.getItemIdAtPosition(i));
                    return;
                }
                throw new AssertionError("missing Git");
            });
            test.press(a.getString(R.string.git_init));
            test.awaitUi(()->views(dialogs,CheckBox.class).size()==3,"commit list");
            test.runOnMainSync(()->{
                check(a.controls.focusedWindow()==null,"private Git UI");
                check(!a.acceptsFunction(),"no cross-app actions behind Git");
                check(!a.deleteSaved(demo.key()),"no implicit Git deletion");
                for(CheckBox box:views(dialogs,CheckBox.class))
                    if(!"notes.md".contentEquals(box.getContentDescription()))box.performClick();
            });
            test.uiScreen("git");
            test.press(a.getString(R.string.git_commit,2));
            test.awaitUi(()->views(dialogs,EditText.class).size()==3,"commit form");
            test.runOnMainSync(()->{
                var fields=views(dialogs,EditText.class);
                fields.get(0).setText("Add C++ program");
                fields.get(1).setText("Studio Test");
                fields.get(2).setText("studio@example.invalid");
            });
            test.press(a.getString(R.string.git_save_commit));
            test.awaitUi(()->views(dialogs,CheckBox.class).size()==1,"partial commit");
            test.runOnMainSync(()->{
                panel.close();
                try{
                    var actions=new StudioActions(a,ui,runner,false);
                    var status=actions.execute(Protocol.obj("action","git_status"));
                    check(status.length()==4&&status.getBoolean("initialized")&&status.getBoolean("hasCommits")
                        &&status.getBoolean("saved")&&!status.getBoolean("draftUnsaved"),"private Git summary");
                    check(actions.state().getBoolean("git"),"editor state");
                    check(actions.execute(Protocol.obj("action","open_git")).getBoolean("userRequired"),"handoff");
                }catch(Exception e){throw new AssertionError(e);}
            });
            test.awaitUi(()->views(dialogs,CheckBox.class).size()==1,"handoff to private Git UI");
            test.runOnMainSync(()->check(a.controls.focusedWindow()==null,"handoff exposed Git controls"));
            Project recovered;
            try(var repo=GitStore.open(ctx,demo.key())){
                var main=repo.head();
                recovered=repo.read(demo.name,main.id()).project();
                check(recovered.sameContents(demo.codeOnly()),"selected code");
                check(Project.read(recovered.archive()).sameContents(recovered),"nested header ZIP round trip");
                repo.switchTo(main,new GitStore.Head("topic",main.id()),true);
                var moved=recovered.copy();
                moved.files.put("lib/moved.hpp",moved.files.remove("lib/value.hpp"));
                moved.files.put(Project.ENTRY,moved.source().replace("value.hpp","moved.hpp"));
                commit(repo,moved,"Rename header",Set.of("lib/value.hpp","lib/moved.hpp",Project.ENTRY));
                repo.switchTo(repo.head(),main,false);
            }
            test.press(a.getString(R.string.git_branch));
            test.awaitUi(()->views(dialogs,ListView.class).stream().anyMatch(list->list.getCount()==3),"branches");
            test.runOnMainSync(()->{
                var list=views(dialogs,ListView.class).get(0);
                for(int i=0;i<list.getCount();i++)if(list.getItemAtPosition(i).toString().contains("topic")){
                    list.performItemClick(list.getChildAt(i),i,list.getItemIdAtPosition(i));return;
                }
                throw new AssertionError("missing topic");
            });
            test.press(a.getString(R.string.git_switch));
            test.awaitUi(()->!a.gitVisible()&&a.current().files.containsKey("lib/moved.hpp"),"branch loaded");
            var saved=Project.load(ctx,demo.key());
            check(saved!=null&&"local only".equals(saved.files.get("notes.md"))&&!saved.files.containsKey("lib/value.hpp"),
                "switch preserved untracked document and renamed tracked file");
            try(var repo=GitStore.open(ctx,demo.key())){
                var changes=repo.status(saved).changes();
                check(repo.head().branch().equals("topic")&&changes.size()==1&&changes.get(0).path().equals("notes.md"),
                    "untracked document stayed out of history");
            }
            var result=new ArrayBlockingQueue<org.json.JSONObject>(1);
            test.runOnMainSync(()->{
                check(a.current().sameContents(saved)&&!a.unsaved(),"editor and named save");
                runner.start(saved,"",result::offer);
            });
            var exit=result.poll(60,TimeUnit.SECONDS);
            check(exit!=null&&exit.optInt("exitCode",-1)==0,"run recovered code "+exit);
            test.awaitUi(()->ui.console.getText().toString().contains("git round trip"),"recovered stdout");
        }finally{
            test.runOnMainSync(()->{
                runner.reset();panel.close();
                if(old[0]!=null){a.loadDraft(old[0]);a.persist();}
                a.finish();
            });
            ctx.deleteFile(demo.key());
            GitStore.remove(GitStore.directory(ctx,demo.key()));
        }
    }
    static Project roundTrip(Context ctx,Project source)throws Exception{
        File dir=GitStore.temporary(ctx);
        try(var repo=GitStore.create(ctx,dir,"main")){
            var paths=new HashSet<String>();
            for(var c:repo.status(source).changes())paths.add(c.path());
            var head=commit(repo,source,"Snapshot",paths);
            Project snapshot=repo.read(source.name,head).project();
            check(source.sameContents(snapshot)&&repo.status(snapshot).changes().isEmpty(),"Git round trip");
            return snapshot;
        }finally{GitStore.remove(dir);}
    }
    // Exercise only packaged examples in a disposable phone AVD. No account, permission or remote.
    static int catalog(StudioAiChecks test,Context ctx)throws Exception{
        check(android.os.Build.MODEL.contains("sdk_gphone"),"phone AVD only");
        var a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        var ui=(StudioUi)field(a,"ui");
        var runner=(DeviceRunner)field(a,"deviceRunner");
        test.awaitUi(a::hasWindowFocus,"editor");
        var old=new Project[1];
        test.runOnMainSync(()->old[0]=a.current().copy());
        int passed=0;
        try{
            for(String row:Project.asset(ctx,"examples.tsv").strip().split("\n")){
                String[] columns=row.split("\t");
                String id=columns[1];
                Project source=Project.sample(ctx,"ondevice/"+id,columns[0]).check();
                Project restored=Project.read(roundTrip(ctx,source).archive());
                check(source.sameContents(restored),"ZIP round trip "+id);
                var result=new ArrayBlockingQueue<org.json.JSONObject>(1);
                test.runOnMainSync(()->{
                    a.loadDraft(restored);
                    // stdin is a run parameter, never part of the Git or ZIP snapshot.
                    if(id.equals("input"))a.setInput("15 27\n");
                    runner.start(restored,a.standardInput(),result::offer);
                });
                long deadline=android.os.SystemClock.uptimeMillis()+60000;
                String[] log={""};
                do{
                    Thread.sleep(150);
                    test.runOnMainSync(()->log[0]=ui.console.getText().toString());
                }while(result.isEmpty()&&!log[0].contains("vkQueuePresentKHR=0")&&android.os.SystemClock.uptimeMillis()<deadline);
                boolean built=log[0].contains("LLD exit=0")||log[0].contains(a.getString(R.string.build_reused));
                boolean ran=restored.graphics()?log[0].contains("vkQueuePresentKHR=0"):
                    result.peek()!=null&&result.peek().optInt("exitCode",-1)==0;
                if(id.equals("input"))ran&=log[0].contains("42");
                var info=new android.os.Bundle();
                info.putString("example",id+" · Git + ZIP · build="+built+" run="+ran);
                test.sendStatus(1,info);
                check(built&&ran,"run "+id);
                test.runOnMainSync(runner::reset);
                passed++;
            }
            return passed;
        }finally{
            test.runOnMainSync(()->{runner.reset();a.loadDraft(old[0]);a.persist();a.finish();});
        }
    }
    // Only for an isolated test process with an ephemeral loopback server.
    private static void network(Context ctx,GitStore repo,Project p,String cert)throws Exception{
        String url="https://localhost:19443/synthetic.git";
        KeyStore trust=KeyStore.getInstance(KeyStore.getDefaultType());
        trust.load(null);
        trust.setCertificateEntry("fixture",CertificateFactory.getInstance("X.509")
            .generateCertificate(new ByteArrayInputStream(Base64.getDecoder().decode(cert))));
        var manager=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        manager.init(trust);
        var tls=SSLContext.getInstance("TLS");
        tls.init(null,manager.getTrustManagers(),null);
        var original=HttpsURLConnection.getDefaultSSLSocketFactory();
        File copy=GitStore.temporary(ctx);
        try(GitStore clone=GitStore.create(ctx,copy,"main")){
            var head=repo.head();
            invalid("unknown test CA",()->new GitRemote(ctx,url,true).push(repo,head,"test","synthetic"));
            HttpsURLConnection.setDefaultSSLSocketFactory(tls.getSocketFactory());
            invalid("wrong credential",()->new GitRemote(ctx,url,true).push(repo,head,"test","wrong"));
            check(new GitRemote(ctx,url,true).push(repo,head,"test","synthetic")==RemoteRefUpdate.Status.OK,"push");
            ObjectId id=new GitRemote(ctx,url,false).fetch(clone,"main","","");
            check(id.equals(head.id()),"clone hash");
            clone.advance(clone.head(),id);
            check(clone.read("copy",id).project().sameContents(p),"clone data");
            Project next=p.copy();
            next.files.put("extra.hpp","// desktop edit\n");
            commit(clone,next,"Remote",Set.of("extra.hpp"));
            new GitRemote(ctx,url,true).push(clone,clone.head(),"test","synthetic");
            invalid("push would rewind",()->new GitRemote(ctx,url,true).push(repo,head,"test","synthetic"));
            ObjectId remote=new GitRemote(ctx,url,false).fetch(repo,"main","","");
            repo.checkForward(head,remote);
            check(repo.read(p.name,remote).project().sameContents(next),"fetch update");
            check(!repo.db.getConfig().toText().contains("test:synthetic")&&
                !repo.db.getConfig().toText().contains("Basic "),"credentials");
            File desktop=GitStore.temporary(ctx);
            try(GitStore pc=GitStore.create(ctx,desktop,"desktop")){
                ObjectId imported=new GitRemote(ctx,url,false).fetch(pc,"desktop","","");
                pc.advance(pc.head(),imported);
                var snapshot=pc.read("on phone",imported);
                check(snapshot.other()==2&&pc.status(snapshot.project()).changes().isEmpty(),"desktop manifest");
                snapshot.project().files.put("main.cpp","int main(){return 7;}\n");
                commit(pc,snapshot.project(),"Mobile",Set.of("main.cpp"));
                new GitRemote(ctx,url,true).push(pc,pc.head(),"test","synthetic");
            }finally{GitStore.remove(desktop);}
        }finally{
            HttpsURLConnection.setDefaultSSLSocketFactory(original);
            GitStore.remove(copy);
        }
    }
}
