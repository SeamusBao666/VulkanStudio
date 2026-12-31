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
                // A cancelled worker must stop at a traversal boundary even for cached binaries.
                GitStore.WORKER.submit(()->{
                    Thread.currentThread().interrupt();
                    try{repo.status(p);throw new AssertionError("ignored cancellation");}
                    catch(InterruptedIOException expected){return true;}
                    finally{Thread.interrupted();}
                }).get(10,TimeUnit.SECONDS);
                check(repo.status(p).changes().size()==4,"worker reusable after interrupt");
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
    // A short landscape ListView only instantiates the first checkbox. Count rows in the
    // adapter and actually scroll to each desired path before clicking it.
    private static boolean threeChanges(Set<AlertDialog> dialogs){
        return views(dialogs,ListView.class).stream().anyMatch(list->
            list.getCount()-list.getHeaderViewsCount()==3&&!views(dialogs,CheckBox.class).isEmpty());
    }
    private static void chooseFile(StudioAiChecks test,Set<AlertDialog> dialogs,String path)throws Exception{
        test.runOnMainSync(()->{
            var list=views(dialogs,ListView.class).get(0);
            for(int i=list.getHeaderViewsCount();i<list.getCount();i++){
                if(list.getItemAtPosition(i) instanceof GitStore.Change c&&c.path().equals(path)){
                    list.setSelection(i);return;
                }
            }
            throw new AssertionError("missing change "+path);
        });
        test.awaitUi(()->views(dialogs,CheckBox.class).stream().anyMatch(b->path.contentEquals(b.getContentDescription())),path);
        test.runOnMainSync(()->views(dialogs,CheckBox.class).stream()
            .filter(b->path.contentEquals(b.getContentDescription())).findFirst().orElseThrow().performClick());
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
            test.awaitUi(()->threeChanges(dialogs),"commit list");
            test.press(a.getString(R.string.git_identity));
            test.awaitUi(()->views(dialogs,EditText.class).size()==2,"local identity form");
            test.runOnMainSync(()->check(dialogs.stream().anyMatch(d->d.isShowing()&&d.getWindow().getDecorView().hasWindowFocus()&&
                CaptureChecks.protectedWindow(d.getWindow()))&&!CaptureChecks.protectedWindow(a.getWindow()),"identity window only"));
            test.press(a.getString(R.string.ui_cancel));
            test.awaitUi(()->threeChanges(dialogs),"return to git");
            test.runOnMainSync(()->{
                check(a.controls.focusedWindow()==null,"private Git UI");
                check(!a.acceptsFunction(),"no cross-app actions behind Git");
                check(!a.deleteSaved(demo.key()),"no implicit Git deletion");
            });
            chooseFile(test,dialogs,"lib/value.hpp");
            chooseFile(test,dialogs,"main.cpp");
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
            var token=new Object[2];
            for(int i=0;i<2;i++){
                int k=i;
                test.runOnMainSync(()->{
                    runner.start(saved,"",result::offer);
                    token[k]=runner.runToken();
                    check(runner.ownsReport(token[k])&&(k==0||!runner.ownsReport(token[0])),"running report token");
                });
                var completed=result.poll(60,TimeUnit.SECONDS);
                check(completed!=null&&completed.optInt("exitCode",-1)==0,"second run");
                test.runOnMainSync(()->check(runner.ownsReport(token[k])&&(k==0||!runner.ownsReport(token[0])),"finished report token"));
            }
            test.runOnMainSync(runner::reset);
            atoms(test,a);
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
    // Exercise the same async executor as Agent, MCP and AppFunctions, without a
    // grant or account. Only disposable local projects may enter this fixture.
    private static void atoms(StudioAiChecks test,StudioActivity a)throws Exception{
        var sample=new Project("Atoms "+UUID.randomUUID().toString().substring(0,8),"cpp",
            Map.of("main.cpp","int main(){return 0;}\n","data/blob.bin","YWJjZA==","notes.md","private fixture")).check();
        var actions=new StudioActions(a,(StudioUi)field(a,"ui"),(DeviceRunner)field(a,"deviceRunner"),false);
        var git=actions.git;
        var edits=actions.edits;
        class Calls {
            boolean revoke,cancel;
            org.json.JSONObject request(String op,Object... args)throws Exception{
                var c=Protocol.obj(args).put("action","git_"+op);
                var command=StudioActions.parse(c.toString());
                var result=new CompletableFuture<org.json.JSONObject>();
                test.runOnMainSync(()->{
                    try{
                        String warning=actions.confirmation(command);
                        check((warning==null)==Set.of("status","branches","log","diff","changes").contains(op),"manual review");
                        if(op.equals("commit"))check(warning.contains(Project.ENTRY),"review selected paths");
                    }catch(IOException e){throw new AssertionError(e);}
                    boolean[] current={true};
                    git.submit(a,edits,command,()->current[0],(reply,error)->
                        result.complete(error==null?reply:Protocol.obj("failure",error)));
                    if(revoke)current[0]=false;
                    if(cancel)git.cancel();
                });
                var reply=result.get(10,TimeUnit.SECONDS);
                for(String secret:List.of("notes.md","private fixture","studio@example.invalid","Local Author","YWJjZA=="))
                    check(!reply.toString().contains(secret),"git disclosure");
                return reply;
            }
            org.json.JSONObject call(String op,Object... args)throws Exception{
                var reply=request(op,args);
                check(!reply.has("failure"),op+" "+reply.optString("failure"));
                return reply;
            }
            void refused(String op,Object... args)throws Exception{
                check(request(op,args).has("failure"),"should refuse "+op);
            }
            String revision()throws Exception{return call("status").getString("revision");}
            void modify(String path,String text){
                test.runOnMainSync(()->{
                    var changed=a.current().copy();changed.files.put(path,text);
                    check(a.modify(changed,Project.ENTRY),"fixture edit");
                });
            }
        }
        var calls=new Calls();
        try{
            test.runOnMainSync(()->a.loadDraft(sample));
            check(!calls.call("status").getBoolean("initialized"),"fresh project");
            calls.cancel=true;calls.refused("init");calls.cancel=false;
            check(!GitStore.exists(a,sample.key()),"cancelled before publication");
            calls.revoke=true;calls.refused("init");calls.revoke=false;
            check(!GitStore.exists(a,sample.key()),"revoked before publication");
            calls.call("init");calls.refused("init");
            String rev=calls.revision();
            check(calls.call("status").getInt("changeCount")==2,"private paths");
            calls.refused("diff","path","notes.md");
            check(calls.call("diff","path","data/blob.bin").getLong("newBytes")==4,"binary diff");
            check(calls.call("diff","path",Project.ENTRY).getString("text").contains("return 0"),"text diff");
            check(calls.call("add","revision",rev,"path",".").getInt("selectedCount")==2,"add");
            check(calls.call("unstage","revision",rev,"path","data").getInt("selectedCount")==1,"unstage");
            {
                var diff=calls.call("changes","target","staged");
                check(diff.getInt("total")==1&&diff.getJSONArray("files").getJSONObject(0)
                    .getString("text").contains("return 0"),"selected diff without revision");
                check(calls.call("changes","target","staged","path","data").getInt("total")==0,"excluded paths");
                calls.revoke=true;calls.refused("changes","target","staged");calls.revoke=false;
            }
            check(calls.call("commit","revision",rev,"subject","First").getBoolean("userRequired"),"needs local author");
            try(var repo=GitStore.open(a,sample.key())){repo.identity("Local Author","studio@example.invalid");}
            calls.refused("commit","revision",rev,"subject","stale identity");
            rev=calls.revision();
            calls.call("add","revision",rev,"path","main.cpp");
            calls.revoke=true;calls.refused("commit","revision",rev,"subject","Cancelled");calls.revoke=false;
            check(!calls.call("status").getBoolean("hasCommits"),"no revoked commit");
            String first=calls.call("commit","revision",rev,"subject","First").getString("commit");
            calls.refused("create_branch","revision",rev,"name","stale");
            calls.call("create_branch","revision",calls.revision(),"name","topic");
            check(calls.call("branches").getJSONArray("branches").length()==2,"branches");
            rev=calls.revision();
            calls.modify(Project.ENTRY,"int main(){return 7;}\n");
            calls.refused("add","revision",rev,"path",".");
            rev=calls.revision();
            calls.refused("switch","revision",rev,"name","main");
            calls.call("add","revision",rev,"path",Project.ENTRY);
            calls.call("commit","revision",rev,"subject","Second");
            check(calls.call("log").getJSONArray("commits").length()==2,"history");
            calls.modify(Project.ENTRY,"int main(){return 9;}\n");
            edits.modified(Project.ENTRY);
            calls.refused("restore_file","revision",calls.revision(),"path",Project.ENTRY);
            edits.clear();
            calls.call("restore_file","revision",calls.revision(),"path",Project.ENTRY);
            check(Project.load(a,"before.json").source().contains("return 9"),"restore backup");
            calls.call("switch","revision",calls.revision(),"name","main");
            check(Project.load(a,sample.key()).sameContents(sample),"keep untracked binary and private document");
            calls.call("switch","revision",calls.revision(),"name","topic");
            calls.call("restore","revision",calls.revision(),"commit",first);
            test.runOnMainSync(()->check(a.unsaved()&&a.current().sameContents(sample),"restored draft only"));
            check(Project.load(a,sample.key()).source().contains("return 7"),"saved contents untouched");
            var changed=sample.copy();changed.window=new WindowSettings(1,2,true,false);
            test.runOnMainSync(()->check(a.modify(changed,Project.ENTRY),"edit window"));
            var status=calls.call("status");
            var items=status.getJSONArray("changes");
            boolean found=false;
            for(int i=0;i<items.length();i++){
                var entry=items.getJSONObject(i);
                if(entry.getString("path").equals(GitStore.META))found=!entry.getBoolean("restorable");
            }
            check(found,"metadata restore flag");
            check(calls.request("restore_file","revision",status.getString("revision"),"path",GitStore.META)
                .getString("failure").contains("工程设置"),"metadata restore hint");
            test.runOnMainSync(()->check(a.current().sameContents(changed),"rejected restore changed draft"));
        }finally{
            a.deleteFile(sample.key());
            GitStore.remove(GitStore.directory(a,sample.key()));
        }
    }
    @SuppressWarnings("unchecked")
    static void terminal(StudioAiChecks test,Context ctx)throws Exception{
        check(android.os.Build.MODEL.contains("sdk_gphone"),"phone AVD only");
        for(String line:List.of("tool --token=fixture","tool --api-key fixture","tool --password fixture",
                "OPENAI_API_KEY=fixture tool","GLM_API_KEY=fixture tool","ZHIPUAI_API_KEY=fixture tool","tool -H 'Authorization: Bearer fixture'"))
            check(StudioTerminal.credentialArgument(line),"explicit secret echoed");
        for(String line:List.of("cat tokens.cpp","git diff","echo 'token and password'","tool --tokenizer demo"))
            check(!StudioTerminal.credentialArgument(line),"ordinary command suppressed");
        check(StudioTerminal.words("git commit -m \"two words\"").equals(List.of("git","commit","-m","two words")),"quoted words");
        for(String line:List.of("ls | cat","build;run","cd 'broken","pwd\nrun","ls > x","$(ls)","x".repeat(4097))){
            try{StudioTerminal.words(line);throw new AssertionError("unsupported syntax");}
            catch(IllegalArgumentException expected){}
        }
        var a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        var ui=(StudioUi)field(a,"ui");
        var panel=(GitPanel)field(a,"git");
        var dialogs=(Set<AlertDialog>)field(panel,"dialogs");
        var runner=(DeviceRunner)field(a,"deviceRunner");
        var text=(TextView)field(ui.commands,"transcript");
        var input=ui.commands.input;
        var old=new Project[1];
        var demo=new Project("CLI "+UUID.randomUUID().toString().substring(0,8),"cpp",Map.of(
            "main.cpp","#include <cstdio>\n#include \"lib/value.hpp\"\nint main(){puts(VALUE);}\n",
            "lib/value.hpp","#define VALUE \"cli round trip\"\n","notes.md","local-only-note")).check();
        class Session {
            void ready()throws Exception{test.awaitUi(()->a.hasWindowFocus()&&!a.gitVisible(),"ready");}
            void inputReady(boolean keyboard)throws Exception{
                int[] stable={0,-1};
                test.awaitUi(()->{
                    var insets=input.getRootWindowInsets();
                    boolean ready=input.isShown()&&input.hasFocus()&&input.hasWindowFocus()&&
                        insets!=null&&insets.isVisible(WindowInsets.Type.ime())==keyboard&&ui.ime==keyboard&&
                        (keyboard||!input.isInTouchMode());
                    int height=ui.commands.root.getHeight();
                    stable[0]=ready&&height>0&&stable[1]==height?stable[0]+1:0;
                    stable[1]=height;
                    return stable[0]>=3;
                },keyboard?"soft keyboard ready":"hardware input");
            }
            android.graphics.Rect bounds(View target){
                var bounds=new android.graphics.Rect();
                test.runOnMainSync(()->{
                    var pos=new int[2];
                    target.getLocationOnScreen(pos);
                    bounds.set(pos[0],pos[1],pos[0]+target.getWidth(),pos[1]+target.getHeight());
                });
                return bounds;
            }
            void touch(long down,int action,int x,int y){
                var event=MotionEvent.obtain(down,android.os.SystemClock.uptimeMillis(),action,x,y,0);
                event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                try{test.sendPointerSync(event);}finally{event.recycle();}
            }
            void tap(View target){
                var bounds=bounds(target);
                long now=android.os.SystemClock.uptimeMillis();
                touch(now,MotionEvent.ACTION_DOWN,bounds.centerX(),bounds.centerY());
                touch(now,MotionEvent.ACTION_UP,bounds.centerX(),bounds.centerY());
            }
            int drag(ScrollView scroll)throws Exception{
                test.awaitUi(()->scroll.isShown()&&!scroll.isLayoutRequested()&&scroll.getHeight()>100,"touchable scrollback");
                var bounds=bounds(scroll);
                int x=bounds.centerX(),step=bounds.height()/16,y=bounds.centerY()+4*step;
                long now=android.os.SystemClock.uptimeMillis();
                touch(now,MotionEvent.ACTION_DOWN,x,y);
                for(int i=1;i<=8;i++){
                    Thread.sleep(24);
                    touch(now,MotionEvent.ACTION_MOVE,x,y-i*step);
                }
                // VelocityTracker uses MOVE samples. Pausing before UP alone
                // leaves the previous velocity active and flings to the end.
                Thread.sleep(150);
                touch(now,MotionEvent.ACTION_MOVE,x,y-8*step+1);
                Thread.sleep(50);
                touch(now,MotionEvent.ACTION_UP,x,y-8*step+1);
                int[] last={-1,0};
                test.awaitUi(()->{
                    int current=scroll.getScrollY();
                    if(last[0]<0)test.checkpoint("drag release y="+current+" height="+scroll.getHeight());
                    last[1]=current==last[0]?last[1]+1:0;
                    last[0]=current;
                    return last[1]>=2;
                },"dragged command scrollback");
                test.checkpoint("drag stopped y="+last[0]);
                test.runOnMainSync(()->check(last[0]>75&&scroll.canScrollVertically(1),"dragged within transcript"));
                return last[0];
            }
            void show(boolean command)throws Exception{
                ready();
                boolean entering=!ui.consolePage;
                tap(ui.consoleTab);
                test.awaitUi(()->ui.consolePage&&!a.hasWindowFocus(),"one tap opens console and menu");
                test.waitForUiFrame();
                String title=a.getString(command?R.string.cli_title:R.string.cli_output);
                var target=new TextView[1];
                test.awaitUi(()->{
                    for(View root:android.view.inspector.WindowInspector.getGlobalWindowViews()){
                        if(!root.hasWindowFocus()||root==a.getWindow().getDecorView())continue;
                        var items=new ArrayList<TextView>();
                        find(root,TextView.class,items);
                        for(var item:items)if(item.isShown()&&title.contentEquals(item.getText())&&item.getWidth()>0){
                            target[0]=item;return true;
                        }
                    }
                    return false;
                },"visible menu row");
                if(entering)test.uiScreen("cli-menu");
                else if(ui.root.getWidth()>ui.root.getHeight())test.uiScreen("cli-wide-menu");
                tap(target[0]);
                test.awaitUi(()->a.hasWindowFocus()&&ui.consolePage&&ui.commandsVisible()==command,"selected console");
            }
            void send(String line)throws Exception{
                ready();
                test.runOnMainSync(()->{
                    check(ui.commandsVisible()&&ui.commands.submit.isShown(),"visible terminal");
                    input.setText(line);ui.commands.submit.performClick();
                    check(input.length()==0,"consumed");
                });
            }
            void expect(String result)throws Exception{
                ready();
                var match=new boolean[1];
                test.runOnMainSync(()->match[0]=text.getText().toString().contains(result));
                if(!match[0])test.uiScreen("cli-failure");
                check(match[0],"command output");
            }
        }
        var cli=new Session();
        try{
            cli.ready();
            test.runOnMainSync(()->old[0]=a.current().copy());
            TerminalToolChecks.run(test,a,new android.os.Bundle());
            test.runOnMainSync(()->{a.loadDraft(demo);a.setInput("test stdin");});
            cli.show(false);
            test.runOnMainSync(()->check(ui.consoleTab.isShown()&&ui.stdin.isShown(),"console"));
            test.uiScreen("cli-output");
            cli.show(true);
            test.runOnMainSync(()->{
                check(a.controls.focusedWindow()==null&&!a.acceptsFunction()&&!ui.stdin.isShown(),"private surface");
                check(!a.canUseProjectTools(),"web review over console");
                var failures=new ArrayList<String>();
                a.libraries.choose("earcut",()->true,(ready,error)->failures.add(error));
                check(failures.equals(List.of("revoked")),"source review over console");
                input.setText("ls");
                input.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_GO);
            });
            cli.expect("lib/");
            cli.send("cat --token=synthetic-terminal-only");
            cli.expect("❯ …");
            check(!text.getText().toString().contains("synthetic-terminal-only")&&
                !field(ui.commands,"history").toString().contains("synthetic-terminal-only"),"secret remained in scrollback or recall");
            cli.send("cd lib");cli.send("cat value.hpp");cli.expect("cli round trip");
            test.uiScreen("cli-browse");
            boolean touch=input.isInTouchMode();
            try{
                cli.inputReady(true);
                test.runOnMainSync(()->input.getWindowInsetsController().hide(WindowInsets.Type.ime()));
                test.setInTouchMode(false);
                test.runOnMainSync(input::requestFocus);
                cli.inputReady(false);
                test.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP);
                test.awaitUi(()->"cat value.hpp".contentEquals(input.getText()),"history");
                test.runOnMainSync(()->{
                    input.setText("pwd");
                    input.setSelection(input.length());
                });
                test.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER);
                test.awaitUi(()->input.length()==0,"enter");
                cli.expect("❯ pwd");
            }finally{
                // A keyboard navigation event otherwise shifts the next ListView past its non-selectable header.
                test.setInTouchMode(touch);
            }
            cli.send("cd ../../");cli.expect(a.getString(R.string.cli_invalid));
            cli.send("cd ..");cli.send("cat notes.md");cli.expect("local-only-note");
            test.runOnMainSync(()->{
                check("test stdin".equals(a.standardInput()),"stdin isolation");
                check(!ui.console.getText().toString().contains("local-only-note")&&!a.debugText().contains("local-only-note"),"log isolation");
            });
            cli.send("clear");
            cli.send("git init");test.press(a.getString(R.string.git_init));
            cli.expect(a.getString(R.string.cli_initialized));
            cli.send("git add .");cli.expect(a.getString(R.string.cli_selected,3));
            cli.send("git restore --staged notes.md");cli.expect(a.getString(R.string.cli_selected,2));
            cli.send("git diff --staged");cli.expect("+int main()");
            cli.send("git status");cli.expect("?? notes.md");
            test.uiScreen("cli");
            cli.send("git commit -m \"CLI snapshot\"");
            test.awaitUi(()->views(dialogs,EditText.class).size()==3,"commit form");
            test.runOnMainSync(()->{
                var fields=views(dialogs,EditText.class);
                check("CLI snapshot".contentEquals(fields.get(0).getText()),"prefilled message");
                fields.get(1).setText("Studio Test");fields.get(2).setText("studio@example.invalid");
            });
            test.press(a.getString(R.string.git_save_commit));
            cli.send("git log --oneline");cli.expect("CLI snapshot");
            try(var repo=GitStore.open(ctx,demo.key())){
                check(repo.read(demo.name,repo.head().id()).project().sameContents(demo.codeOnly()),"partial tree");
            }
            cli.send("clear");
            cli.send("git push --force");cli.expect(a.getString(R.string.cli_invalid));
            cli.send("git push");
            test.awaitUi(()->views(dialogs,EditText.class).size()==3,"private remote form");
            test.runOnMainSync(()->{
                var dialog=dialogs.stream().filter(AlertDialog::isShowing).findFirst().orElseThrow();
                check(CaptureChecks.protectedWindow(dialog.getWindow()),"protected form");
                views(dialogs,EditText.class).get(0).setText("https://example.invalid/user/repo.git");
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            });
            test.awaitUi(()->views(dialogs,EditText.class).isEmpty()&&!views(dialogs,Button.class).isEmpty(),"push confirmation");
            test.runOnMainSync(()->{
                var dialog=dialogs.stream().filter(AlertDialog::isShowing).findFirst().orElseThrow();
                check(CaptureChecks.protectedWindow(dialog.getWindow()),"protected target");
            });
            test.press(a.getString(R.string.ui_cancel));
            cli.send("git clone https://example.invalid/test-credential");cli.ready();
            test.runOnMainSync(()->check(!text.getText().toString().contains("test-credential"),"do not echo"));
            cli.send("git switch -c local/demo");
            test.press(a.getString(R.string.git_new_branch));
            cli.send("git branch");cli.expect("* local/demo");
            cli.send("git add notes.md");cli.expect(a.getString(R.string.cli_selected,1));
            cli.send("exit");
            test.runOnMainSync(()->{
                check(!ui.commandsVisible()&&ui.consolePage&&text.length()==0&&ui.stdin.isShown(),"output restored");
            });
            cli.show(true);
            cli.send("git commit");cli.expect(a.getString(R.string.cli_add_first));
            cli.send("git switch main");test.press(a.getString(R.string.git_switch));
            cli.ready();
            test.runOnMainSync(()->{
                check(!ui.commandsVisible()&&a.current().sameContents(demo),"branch reload preserved draft");
            });
            cli.show(true);
            cli.send("open lib/value.hpp");
            test.runOnMainSync(()->{
                check("lib/value.hpp".equals(a.activePath())&&!ui.consolePage,"open header");
            });
            cli.show(true);
            cli.send("build");
            test.awaitUi(()->"finished".equals(a.executionStatus().optString("phase")),"compile");
            test.runOnMainSync(()->{
                var result=a.executionStatus();
                check("ok".equals(result.optString("status"))&&"build".equals(result.optString("operation"))
                    &&!result.optBoolean("executed")&&ui.consolePage&&!ui.commandsVisible(),"compile only");
            });
            cli.show(true);
            cli.send("run");
            test.press(a.getString(R.string.ui_cancel));
            cli.ready();
            test.runOnMainSync(()->check(!a.deviceActive()&&!ui.commandsVisible()&&
                "build".equals(a.executionStatus().optString("operation")),"cancelled manual run"));
            var assets=new Project("Assets "+UUID.randomUUID().toString().substring(0,8),"cpp",
                Map.of("main.cpp","int main(){}","data/blob.bin","YWJjZA==")).check();
            test.runOnMainSync(()->a.loadDraft(assets));
            cli.show(true);
            cli.send("cat data/blob.bin");cli.expect("4 B");
            test.runOnMainSync(()->{
                check(!text.getText().toString().contains("YWJjZA=="),"binary preview");
                input.setText("pwd");
            });
            var scroll=(ScrollView)field(ui.commands,"scroll");
            class ScrollProbe {
                void record(String step){
                    test.runOnMainSync(()->{
                        try{
                            var state=new android.os.Bundle();
                            state.putString("terminal",step+" draft="+("pwd".contentEquals(input.getText()))+
                                " commandY="+scroll.getScrollY()+" savedY="+field(ui.commands,"retainedScroll")+
                                " outputY="+ui.terminal.getScrollY()+" ime="+ui.ime);
                            test.sendStatus(1,state);
                        }catch(Exception e){throw new AssertionError(e);}
                    });
                }
            }
            var probe=new ScrollProbe();
            cli.inputReady(true);
            test.runOnMainSync(()->ui.commands.write("scroll test\n".repeat(120)));
            test.awaitUi(()->scroll.getScrollY()>100&&!scroll.canScrollVertically(1),"command output laid out");
            probe.record("prompt");
            test.runOnMainSync(()->scroll.scrollTo(0,75));
            test.awaitUi(()->ui.ime&&scroll.getScrollY()==75,"scrollback with keyboard");
            probe.record("before");
            cli.show(false);
            test.awaitUi(()->!ui.ime,"page chooser dismissed keyboard");
            probe.record("hidden");
            test.runOnMainSync(()->{
                check(ui.stdin.isShown()&&text.length()>0,"back to program output");
                ui.note("output\n".repeat(120),StudioUi.INK);
            });
            test.awaitUi(()->ui.terminal.getScrollY()>100,"output scroll");
            test.runOnMainSync(()->ui.terminal.scrollTo(0,85));
            cli.show(true);
            test.awaitUi(()->"pwd".contentEquals(input.getText())&&scroll.getScrollY()==75,"command draft and scroll");
            probe.record("restored");
            int dragged=cli.drag(scroll);
            probe.record("dragged");
            cli.show(false);
            test.awaitUi(()->ui.terminal.getScrollY()==85,"program scroll");
            cli.show(true);
            test.awaitUi(()->scroll.getScrollY()==dragged&&"pwd".contentEquals(input.getText()),"dragged scroll restored");
            probe.record("drag restored");
            cli.show(false);
            var automation=test.getUiAutomation();
            int rotation=a.getDisplay().getRotation();
            try{
                check(automation.setRotation(android.app.UiAutomation.ROTATION_FREEZE_90),"landscape");
                test.awaitUi(()->ui.root.getWidth()>ui.root.getHeight(),"landscape console");
                cli.show(true);
                test.uiScreen("cli-wide");
                cli.show(false);
                test.runOnMainSync(()->check(ui.stdin.isShown()&&"pwd".contentEquals(input.getText()),"landscape toggle"));
            }finally{
                automation.setRotation(rotation);
                automation.setRotation(android.app.UiAutomation.ROTATION_UNFREEZE);
            }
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
    // VK_SUBOPTIMAL_KHR is a successful present with a surface mismatch. Record it separately.
    private static final java.util.regex.Pattern PRESENT=java.util.regex.Pattern.compile("vkQueuePresentKHR=(0|1000001003)(?![0-9])");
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
                }while(result.isEmpty()&&!PRESENT.matcher(log[0]).find()&&android.os.SystemClock.uptimeMillis()<deadline);
                boolean built=log[0].contains("LLD exit=0")||log[0].contains(a.getString(R.string.build_reused));
                boolean ran=restored.graphics()?PRESENT.matcher(log[0]).find():
                    result.peek()!=null&&result.peek().optInt("exitCode",-1)==0;
                if(id.equals("input"))ran&=log[0].contains("42");
                var info=new android.os.Bundle();
                var present=PRESENT.matcher(log[0]);
                info.putString("example",id+" · Git + ZIP · build="+built+" run="+ran+
                    (restored.graphics()&&present.find()?" present="+present.group(1):""));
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
            String previous="https://example.invalid/earlier.git";
            clone.db.getConfig().setString("remote","origin","url",previous);
            clone.db.getConfig().save();
            var pull=new GitRemote(ctx,url,false);
            ObjectId id=pull.fetch(clone,"main","","");
            check(previous.equals(clone.db.getConfig().getString("remote","origin","url")),"fetch before confirmation rewrote URL");
            check(id.equals(head.id()),"clone hash");
            clone.advance(clone.head(),id);
            pull.remember(clone);
            check(url.equals(clone.db.getConfig().getString("remote","origin","url")),"confirmed URL not remembered");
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
