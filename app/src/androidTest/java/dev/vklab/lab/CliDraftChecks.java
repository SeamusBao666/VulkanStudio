package dev.vklab.lab;

import android.app.Instrumentation;
import android.content.*;
import android.os.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioAiChecks.check;

/** Offline host contract. Must be launched under the disposable CLI QA applicationId.
 * The driver supplies file maps only. Activity editing, file storage and approval
 * settings are real. This check neither opens a provider nor presses a consent control. */
final class CliDraftChecks {
    private static final String OLD="include/old.h", MOVED="src/new.h", MANUAL="int main(){return 99;}\n";
    private final Instrumentation ins;
    private final StudioActivity a;
    private final Bundle report;
    private final Project original,desired;
    private RuntimePeer peer;

    static void run(Instrumentation ins,Bundle report)throws Exception{fixture(ins,report).exercise();}
    static void runNative(Instrumentation ins,Bundle report)throws Exception{
        var qa=fixture(ins,report);
        qa.await(qa.a::foreground);
        report.putString("nativeStage","pair");
        try(var peer=RuntimeGate.open(qa.a)){
            qa.peer=peer;
            check(peer.uid()!=android.os.Process.myUid(),"shared UID");
            report.putBoolean("nativeConnected",true);
            qa.exercise();
            report.putString("nativeStage","verified");
        }
    }
    private static CliDraftChecks fixture(Instrumentation ins,Bundle report)throws Exception{
        Context c=ins.getTargetContext();
        check("dev.vklab.lab.cliproof".equals(c.getPackageName())&&BuildConfig.CLI_RUNTIME&&
            !new ChatGptAuth(c).signedIn()&&ApiVendor.selected==null&&
            Arrays.stream(ApiVendor.values()).noneMatch(ApiVendor::ready),"requires isolated CLI QA identity");
        var a=(StudioActivity)ins.startActivitySync(new Intent(c,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        return new CliDraftChecks(ins,a,report);
    }
    private CliDraftChecks(Instrumentation ins,StudioActivity a,Bundle report)throws IOException{
        this.ins=ins;this.a=a;this.report=report;
        original=new Project("CliDraft"+SystemClock.elapsedRealtimeNanos(),"cpp",Map.of(
            Project.ENTRY,"int main(){return 17;}\n",OLD,"#pragma once\n#define ANSWER 42\n",
            "obsolete.cpp","int obsolete(){return 1;}\n","notes/private.md","private",
            ".agents/skills/hidden/SKILL.md","private skill"),List.of("empty")).check();
        desired=original.copy();
        desired.files.put(MOVED,desired.files.remove(OLD));
        desired.files.remove("obsolete.cpp");
        desired.files.put("src/answer.cpp","#include \"new.h\"\nint answer(){return ANSWER;}\n");
        desired.files.put(Project.ENTRY,"#include <cstdio>\nint answer();\nint main(){std::printf(\"CLI-%d\\n\",answer());return 0;}\n");
        desired.check();
    }
    private <T>T ui(Callable<T> call)throws Exception{
        var result=new FutureTask<>(call);
        ins.runOnMainSync(result);
        return result.get(10,TimeUnit.SECONDS);
    }
    private void await(Callable<Boolean> condition)throws Exception{
        long end=SystemClock.elapsedRealtime()+45000;
        while(!ui(condition)){
            if(SystemClock.elapsedRealtime()>end)throw new IOException("timeout");
            Thread.sleep(40);
        }
    }
    private static void denied(Callable<?> call)throws Exception{
        try{call.call();throw new AssertionError("unexpected admission");}
        catch(IOException expected){/* Refused without applying. */}
    }
    private boolean matches(Project expected)throws Exception{
        var disk=Project.load(a,"work.json");
        return disk!=null&&disk.name.equals(expected.name)&&disk.sameContents(expected)&&ui(()->a.unchanged(expected));
    }
    private void folderTransitions()throws Exception{
        var draft=new CliDraft(a,UUID.randomUUID().toString());
        var project=original.copy();
        String name="swap.h",nested=name+"/inside/part.cpp";
        project.files.put(nested,"int part(){return 1;}");
        project.check();
        var start=draft.snapshot(project,0);
        var replacement=new LinkedHashMap<>(start.files());
        replacement.put(name,replacement.remove(nested));
        var flat=draft.plan(a,project,0,new EditGuard(),start,replacement,UUID.randomUUID().toString(),0).next();
        check(flat.folders.equals(original.folders)&&flat.files.containsKey(name),"implied folders survived replacement");
        var reverse=draft.plan(a,flat,0,new EditGuard(),draft.snapshot(flat,0),start.files(),UUID.randomUUID().toString(),0);
        check(reverse.next().sameContents(project),"source-to-directory round trip");
        for(String path:List.of(name+"/notes.md",name+"/inside/audio.bin",name+"/empty",name)){
            var protectedTree=project.copy();
            if(path.endsWith(".md"))protectedTree.files.put(path,"private");
            else if(path.endsWith(".bin"))protectedTree.files.put(path,"AQ==");
            else if(path.equals(name)){
                protectedTree=original.copy();
                protectedTree.folders.add(name);
            }else protectedTree.folders.add(path);
            Project live=protectedTree.check();
            var base=draft.snapshot(live,0);
            denied(()->draft.plan(a,live,0,new EditGuard(),base,replacement,UUID.randomUUID().toString(),0));
        }
        report.putBoolean("draftFolderTransitions",true);
    }
    private void exercise()throws Exception{
        report.putString("draftStage","begin");
        await(a::foreground);
        var approval=ui(a::approvalMode);
        check(approval!=Approval.MANUAL,"manual approval requires owner");
        ui(()->{
            check(!a.operator.active()&&!a.getFileStreamPath(original.key()).exists(),"collision");
            folderTransitions();
            a.loadDraft(original.copy());a.persist();
            return true;
        });
        var first=task(Scenario.PUBLISH);
        check(matches(desired)&&ui(a.operator::canUndo),"draft readback");
        check(original.sameContents(Project.load(a,original.key())),"task checkpoint overwritten");
        denied(first.workspace::snapshot);
        report.putBoolean("draftTaskRevoked",true);
        report.putString("draftStage","undo");
        ui(()->{check(a.deviceUi().undo.isEnabled()&&a.deviceUi().undo.performClick(),"undo");return true;});
        ins.waitForIdleSync();
        check(matches(original),"undo all");
        ui(()->{
            var recovered=new CliDraft(a,first.workspace.scope());
            denied(()->recovered.plan(a,a.current(),0,new EditGuard(),first.base,first.files,first.receipt,0));
            check(a.deviceUi().redo.isEnabled()&&a.deviceUi().redo.performClick(),"redo");return true;
        });
        ins.waitForIdleSync();
        check(matches(desired),"redo all");
        report.putBoolean("draftUndoRedo",true);
        report.putString("draftStage","concurrent");
        task(Scenario.STRUCTURAL_ABA);
        check(matches(desired),"structural ABA lost original");
        report.putBoolean("draftStructuralABA",true);
        task(Scenario.TEXT_ABA);
        check(matches(desired),"text ABA lost original");
        report.putBoolean("draftTextABA",true);
        task(Scenario.EDIT);
        Project edited=desired.copy();
        edited.files.put(Project.ENTRY,MANUAL);
        check(ui(()->a.unchanged(edited)&&a.approvalMode()==approval),"concurrent manual edit lost");
        report.putBoolean("draftConflict",true);
        report.putString("draftStage","verified");
    }
    /** Real app-server transport. There is no model endpoint or test approval responder. */
    private final class NativeFiles {
        private final BufferedReader input;
        private final PrintWriter output;
        private final String cwd;
        private int seq;
        NativeFiles(String cwd){
            this.cwd=cwd;
            input=new BufferedReader(new InputStreamReader(peer.stdout(),UTF_8));
            output=new PrintWriter(new OutputStreamWriter(peer.stdin(),UTF_8),true);
        }
        private JSONObject rpc(String method,JSONObject args)throws Exception{
            report.putString("nativeStage",method);
            output.println(obj("id",++seq,"method",method,"params",args));
            for(int i=0;i<150;i++){
                var line=input.readLine();
                if(line==null||line.length()>1_000_000)throw new IOException("runtime closed");
                var frame=new JSONObject(line);
                if(!frame.has("id"))continue;
                if(frame.has("method")){
                    report.putString("nativeCallback",frame.optString("method"));
                    throw new IOException("unanswered runtime callback");
                }
                check(frame.getInt("id")==seq,"correlation");
                if(frame.has("error")){
                    report.putInt("nativeRpcCode",frame.getJSONObject("error").getInt("code"));
                    throw new IOException("native RPC failed");
                }
                return frame.getJSONObject("result");
            }
            throw new IOException("runtime framing");
        }
        private void read(String path,String text)throws Exception{
            var result=rpc("fs/readFile",obj("path",cwd+"/"+path));
            check(Arrays.equals(text.getBytes(UTF_8),Base64.getDecoder().decode(result.getString("dataBase64"))),"native read");
        }
        private void write(String path)throws Exception{
            String value=desired.files.get(path);
            rpc("fs/writeFile",obj("path",cwd+"/"+path,"dataBase64",Base64.getEncoder().encodeToString(value.getBytes(UTF_8))));
            read(path,value);
        }
        Map<String,String> edit()throws Exception{
            var initialized=rpc("initialize",obj("clientInfo",obj("name","vicofun-qa","version","0.1.0"),
                "capabilities",obj("experimentalApi",true)));
            String version=initialized.getString("userAgent").split(" ")[0];
            check(version.endsWith("/0.180.0"),"unexpected app-server");
            report.putString("nativeServer",version);
            output.println(obj("method","initialized"));
            check(cwd.startsWith("/")&&cwd.endsWith("/project")&&!cwd.contains("..")&&
                cwd.contains("/dev.vklab.lab.cliproof.runtime/"),"outside QA workspace");
            read(Project.ENTRY,original.source());
            read(OLD,original.files.get(OLD));
            rpc("fs/createDirectory",obj("path",cwd+"/src","recursive",false));
            // Absolute system binary. Two literal relative operands in this
            // dedicated fixture, no shell interpolation or recursive removal.
            var moved=rpc("command/exec",obj("cwd",cwd,"timeoutMs",6000,
                "command",new JSONArray(List.of("/system/bin/mv",OLD,MOVED)),
                "sandboxPolicy",obj("type","workspaceWrite","writableRoots",new JSONArray().put(cwd),
                    "networkAccess",false,"excludeSlashTmp",true,"excludeTmpdirEnvVar",true)));
            report.putInt("nativeMoveExit",moved.getInt("exitCode"));
            check(moved.getInt("exitCode")==0,"native move");
            read(MOVED,original.files.get(OLD));
            rpc("fs/remove",obj("path",cwd+"/obsolete.cpp","force",false,"recursive",false));
            write("src/answer.cpp");
            write(Project.ENTRY);
            report.putString("nativeStage","snapshot");
            var seen=peer.snapshot();
            check(seen.equals(desired.codeOnly().files),"native tree mismatch");
            report.putBoolean("nativeTree",true);
            return seen;
        }
    }

    private Map<String,String> nativeBatch(AgentDriver.Workspace workspace,AgentDriver.Draft base)throws Exception{
        report.putString("nativeStage","start");
        try(var unused=new java.net.ServerSocket(0,1,java.net.InetAddress.getByName("127.0.0.1"))){
            var cwd=peer.start(workspace.scope(),base.files(),unused.getLocalPort(),UUID.randomUUID().toString(),0,"");
            check(base.files().equals(peer.snapshot()),"incorrect staged files");
            return new NativeFiles(cwd).edit();
        }
    }
    private enum Scenario {PUBLISH,EDIT,TEXT_ABA,STRUCTURAL_ABA}
    private Transfer task(Scenario scenario)throws Exception{
        var driver=new Transfer(scenario);
        var provider=new DriverChecks.Fixture((n,r,urls)->{throw new IOException("unexpected model access");});
        ui(()->{
            var task=a.operator.new ProviderTask(observer->{provider.events=observer;return provider;},
                new ModelProvider.Selection("gpt-5.4-mini","high"),driver);
            String prompt=peer==null||scenario!=Scenario.PUBLISH?"修改当前工程的多个源码文件，只改草稿。":
                "修改当前工程的多个源码文件，只改草稿。重新编译并运行，核对控制台。";
            check(a.operator.beginTask(prompt,
                StudioOperator.sendGrant(a.approvalMode()),task,List.of()),"task rejected");
            return true;
        });
        await(()->!a.operator.active());
        if(driver.failure!=null)throw new AssertionError("draft contract",driver.failure);
        check(driver.finished,"task incomplete");
        return driver;
    }
    private final class Transfer implements AgentDriver {
        final String receipt=UUID.randomUUID().toString();
        final Scenario scenario;
        volatile Throwable failure;
        volatile boolean finished;
        Workspace workspace;
        Draft base;
        Map<String,String> files;
        Transfer(Scenario scenario){this.scenario=scenario;}
        public Engine engine(){return Engine.CODEX;}
        public void close(){}
        public String chat(Transport t,Model m,String g,String q,List<String> i){throw new UnsupportedOperationException();}
        public String run(Host host,Model model,String guide,String text,List<String> images)throws Exception{
            try{
                workspace=host.workspace();base=workspace.snapshot();
                check(workspace.automatic(),"unexpected review");
                check(base.files().equals((scenario==Scenario.PUBLISH?original:desired).codeOnly().files),"private data or stale copy");
                if(scenario!=Scenario.PUBLISH){
                    ui(()->{
                        if(scenario==Scenario.STRUCTURAL_ABA){
                            var middle=desired.copy();
                            middle.files.put("added.h","#pragma once");
                            check(a.modify(middle,Project.ENTRY)&&a.modify(desired.copy(),Project.ENTRY),"structural edits");
                        }else{
                            a.select(Project.ENTRY);
                            a.deviceUi().editor.setText(MANUAL);
                            check(MANUAL.equals(a.current().source()),"typing");
                            if(scenario==Scenario.TEXT_ABA)a.deviceUi().editor.setText(desired.source());
                        }
                        if(scenario!=Scenario.EDIT)check(a.unchanged(desired),"ABA did not restore bytes");
                        return true;
                    });
                    // A late host RPC or steer must not silently rebase onto a manual edit.
                    denied(workspace::snapshot);
                    denied(host::workspace);
                    check(!workspace.automatic(),"stale automatic grant");
                    denied(()->workspace.commit(base,original.codeOnly().files,receipt));
                }else{
                    publish();
                    if(peer!=null){
                        report.putString("nativeStage","run");
                        var result=host.actions().call("run",obj("rebuild",1).toString());
                        check(!result.error(),"host run failure");
                        var data=new JSONObject(result.content());
                        var execution=data.getJSONObject("report");
                        check(!data.getBoolean("autoSaved")&&execution.getInt("exitCode")==0&&
                            data.getString("log").contains("CLI-42"),"console");
                        report.putString("nativeConsole","CLI-42 exit=0");
                        report.putLong("nativeCompileMs",execution.getLong("compileMs"));
                    }
                }
                finished=true;
                return "已核对草稿。";
            }catch(Throwable error){failure=error;throw new IOException("fixture failed",error);}
        }
        private void publish()throws Exception{
            files=peer==null?desired.codeOnly().files:nativeBatch(workspace,base);
            String scope=CliDraft.scope("OPENAI","A","p","c");
            check(scope.equals(CliDraft.scope("OPENAI","A","p","c"))&&
                !scope.equals(CliDraft.scope("OPENAI","B","p","c"))&&
                !scope.equals(CliDraft.scope("OPENAI","A","q","c"))&&
                !scope.equals(CliDraft.scope("OPENAI","A","p","d"))&&
                !scope.equals(CliDraft.scope("CHATGPT","A","p","c")),"scope collision");
            for(String bad:List.of("../escape.h","/absolute.cpp","notes/private.md",".agents/skills/hidden/SKILL.md","media.png","src/broken.h")){
                var invalid=new LinkedHashMap<>(files);invalid.put(bad,bad.equals("src/broken.h")?"\u0000":"data");
                denied(()->workspace.commit(base,invalid,receipt));
            }
            var missing=new LinkedHashMap<>(files);missing.remove(Project.ENTRY);
            denied(()->workspace.commit(base,missing,receipt));
            denied(()->workspace.commit(new Draft("another",base.revision(),base.files()),files,receipt));
            denied(()->workspace.commit(new Draft(base.project(),"stale",base.files()),files,receipt));
            check(matches(original),"partial invalid publication");
            report.putBoolean("draftInvalidBatchBlocked",true);
            ui(()->{
                // Simulate interruption between the durable reservation and the
                // single editor commit. A reservation alone is not a success.
                var pending=new CliDraft(a,workspace.scope());
                Draft point=pending.snapshot(a.current(),0);
                String interrupted=UUID.randomUUID().toString();
                var edit=pending.plan(a,a.current(),0,new EditGuard(),point,files,interrupted,0);
                boolean[] called={false};
                denied(()->{
                    pending.publish(edit,a.current(),0,next->{called[0]=true;throw new IOException("interrupted");});
                    return null;
                });
                check(called[0],"pre-publication failure not exercised");
                var reopened=new CliDraft(a,workspace.scope());
                denied(()->reopened.plan(a,a.current(),0,new EditGuard(),point,files,interrupted,0));
                return true;
            });
            check(matches(original),"reservation reported as committed");
            report.putBoolean("draftIncompleteBlocked",true);
            report.putString("draftStage","publish");
            // A real inotify count, drained by a unique sentinel on the same descriptor.
            var writes=new AtomicInteger();
            var drain=new CountDownLatch(1);
            String marker="cli-write-check-"+UUID.randomUUID();
            var observer=new FileObserver(a.getFilesDir(),FileObserver.MOVED_TO|FileObserver.CLOSE_WRITE){
                @Override public void onEvent(int event,String path){
                    if("work.json".equals(path))writes.incrementAndGet();
                    if(marker.equals(path)&&(event&FileObserver.CLOSE_WRITE)!=0)drain.countDown();
                }
            };
            observer.startWatching();
            try{
                workspace.commit(base,files,receipt); // Deliberately drop the acknowledgement.
                Draft again=workspace.commit(base,files,receipt);
                check(again.files().equals(files)&&!again.revision().equals(base.revision()),"acknowledgement");
                denied(()->workspace.commit(base,original.codeOnly().files,receipt));
                denied(()->workspace.commit(base,files,UUID.randomUUID().toString()));
                ui(()->{
                    var fresh=new CliDraft(a,workspace.scope());
                    check(fresh.plan(a,a.current(),0,new EditGuard(),base,files,receipt,0)==null,"recovery");
                    var other=new CliDraft(a,"other-scope");
                    denied(()->other.plan(a,a.current(),0,new EditGuard(),base,files,receipt,0));
                    return true;
                });
                try(var out=a.openFileOutput(marker,Context.MODE_PRIVATE)){out.write(1);}
                check(drain.await(5,TimeUnit.SECONDS),"inotify");
                report.putInt("draftPublications",writes.get());
                check(writes.get()==1,"repeated publication");
                report.putBoolean("draftReceiptReconciled",true);
            }finally{observer.stopWatching();a.deleteFile(marker);}
        }
    }
}
