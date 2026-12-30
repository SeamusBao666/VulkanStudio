package dev.vklab.lab;

import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.widget.TextView;
import java.util.*;
import java.util.concurrent.FutureTask;
import org.json.JSONObject;
import static dev.vklab.lab.StudioAiChecks.*;
import static dev.vklab.lab.DriverChecks.call;

/** Signed-out lab30 AVD only. Real ADK, Studio actions, receipt, confirmation and editor buttons. */
final class DraftUndoChecks {
    private static final String MAIN=Project.ENTRY,BASE="int main(){return 0;}\n";
    private final StudioAiChecks test;
    private final String tag="Undo"+UUID.randomUUID().toString().substring(0,8);
    private StudioActivity a;
    private StudioUi ui;
    private Project saved;
    DraftUndoChecks(StudioAiChecks test){this.test=test;}

    @FunctionalInterface private interface Work{void run()throws Exception;}
    private void main(Work work)throws Exception{
        var done=new FutureTask<Void>(()->{work.run();return null;});
        test.runOnMainSync(done);
        done.get();
    }
    private static Project text(Project project,String source){
        var next=project.copy();
        next.files.put(MAIN,source);
        return next;
    }
    private void verify(Project expected,String stage)throws Exception{
        main(()->{
            check(a.projectName().equals(expected.name)&&a.current().sameContents(expected),stage+" draft");
            check(expected.files.containsKey(a.activePath())&&expected.files.get(a.activePath()).contentEquals(ui.editor.getText()),
                stage+" visible editor");
            if(saved!=null){
                check(Project.load(a,saved.key()).sameContents(saved),stage+" saved bytes");
                check(a.unsaved()!=expected.sameContents(saved),stage+" dirty state");
            }
            check(a.approvalMode()==Approval.MANUAL,stage+" approval");
        });
    }
    private void load(Project source)throws Exception{
        saved=null;
        main(()->{
            check(!a.getFileStreamPath(source.key()).exists(),"fixture collision");
            a.loadDraft(source.copy());
            a.select(MAIN);
        });
        test.waitForIdleSync();
        verify(source,"opened");
    }
    private void click(TextView button,String stage)throws Exception{
        main(()->check(button.isShown()&&button.isEnabled()&&button.performClick(),stage+" button"));
        test.waitForIdleSync();
    }
    private void save(Project expected)throws Exception{
        main(()->a.select(MAIN));
        test.waitForIdleSync();
        click(ui.save,"save");
        saved=expected.copy();
        verify(expected,"saved");
    }
    private void history(boolean forward,Project expected,String stage)throws Exception{
        test.checkpoint(stage);
        click(forward?ui.redo:ui.undo,stage);
        verify(expected,stage);
    }
    private Project append(Project before,String suffix)throws Exception{
        var next=text(before,before.source()+suffix);
        main(()->{
            a.select(MAIN);
            ui.editor.getText().append(suffix);
        });
        test.waitForIdleSync();
        verify(next,"typed");
        return next;
    }
    private void agent(Project expected,JSONObject... calls)throws Exception{
        var provider=new DriverChecks.Fixture((index,previous,images)->{
            check(images.isEmpty()&&index<=calls.length,"unexpected model request");
            check(index==0||previous!=null&&!previous.optBoolean("isError"),"failed tool call");
            return index==calls.length?null:calls[index];
        });
        main(()->{
            check(a.approvalMode()==Approval.MANUAL&&!a.operator.active(),"editor busy or unexpected approval");
            var task=a.operator.new ProviderTask(observer->{provider.events=observer;return provider;},
                new ModelProvider.Selection(provider.modelName(),"high"),AgentDriver.open(AgentDriver.Engine.ADK));
            if(!a.operator.beginTask("按测试要求修改这个临时 C++ 工程的草稿，保留手写注释。",
                    StudioOperator.sendGrant(a.approvalMode()),task,List.of())){
                task.close();
                throw new AssertionError("ADK fixture not admitted");
            }
        });
        test.awaitUi(()->!a.operator.active(),"ADK edit completed");
        test.waitForIdleSync();
        if(field(provider,"failure") instanceof Throwable failure)throw new AssertionError(failure);
        check(Boolean.TRUE.equals(field(provider,"answered")),"incomplete ADK exchange");
        main(()->check(a.operator.canUndo(),"Agent receipt missing"));
        verify(expected,"Agent");
    }
    private void restore()throws Exception{
        main(a::ai);
        test.waitForIdleSync();
        main(()->{
            var feed=field(field(field(a,"assistant"),"codex"),"feed");
            var restore=(TextView)field(feed,"undo");
            check(restore!=null&&restore.isShown()&&restore.isEnabled()&&restore.performClick(),"restore receipt");
        });
        test.press(a.getString(R.string.ui_restore));
        test.awaitUi(()->a.hasWindowFocus()&&ui.editor.isShown(),"restored editor");
        test.waitForIdleSync();
    }
    private static JSONObject edit()throws Exception{
        return call("edit","path",MAIN,"old","return 0;","text","return 17;");
    }
    private void restoredDraft()throws Exception{
        var original=new Project(tag+"Files","cpp",Map.of(MAIN,BASE,"old.hpp","// move me\n"));
        load(original);
        var before=append(original,"// human\n");
        var moved=before.copy();
        moved.files.put("moved.hpp",moved.files.remove("old.hpp"));
        var added=moved.copy();
        added.files.put("new.hpp","constexpr int value=17;\n");
        var after=text(added,before.source().replace("return 0;","return 17;"));
        // A rename removes the old path without automating destructive approvals.
        agent(after,call("move","path","old.hpp","to","moved.hpp"),
            call("write","path","new.hpp","text",added.files.get("new.hpp")),edit());
        save(after);
        test.checkpoint("saved AI edits, opening restore receipt");
        restore();
        verify(before,"restore");
        history(false,after,"undo receipt restore");
        history(true,before,"redo receipt restore");
        append(before,"// after restore\n");
        history(false,before,"undo later typing");
        main(()->a.select("old.hpp"));
        history(false,after,"undo restore from another tab");
        history(false,added,"undo AI edit");
        history(false,moved,"undo AI creation");
        history(false,before,"undo AI rename");
        history(false,original,"undo initial typing");
        history(true,before,"redo initial typing");
        history(true,moved,"redo AI rename");
        history(true,added,"redo AI creation");
        history(true,after,"redo AI edit");
    }
    private void mixedEdits()throws Exception{
        test.checkpoint("alternating manual and ADK edits");
        var original=new Project(tag+"Mixed","cpp",Map.of(MAIN,BASE));
        load(original);
        var first=append(original,"// A\n");
        var second=text(first,first.source().replace("return 0;","return 17;"));
        agent(second,edit());
        save(second);
        var third=append(second,"// C\n");
        // Simulate a stale receipt after the user has continued editing.
        main(()->{
            check(!a.operator.canUndo(),"stale receipt still valid");
            a.operator.undo();
        });
        verify(third,"conflicting restore refused");
        history(false,second,"undo manual C");
        history(false,first,"undo ADK B");
        history(true,second,"redo ADK B");
        history(true,third,"redo manual C");
        history(false,second,"back to B");
        var branch=append(second,"// D\n");
        main(()->check(!ui.redo.isEnabled(),"old branch available"));
        save(branch);
        history(false,second,"undo new branch after save");
        history(true,branch,"redo new branch after save");
        main(()->check(!ui.redo.isEnabled(),"old branch revived"));

        test.checkpoint("independent project histories");
        // Identical bytes under a different project name must not share any stack.
        var other=new Project(tag+"Other","cpp",Map.of(MAIN,branch.source()));
        load(other);
        main(()->check(!ui.undo.isEnabled()&&!ui.redo.isEnabled(),"foreign history"));
        append(other,"// other\n");
        history(false,other,"undo other project");
        main(()->check(!ui.undo.isEnabled()&&ui.redo.isEnabled(),"foreign undo"));
        saved=branch;
        main(()->{
            a.loadDraft(Project.load(a,branch.key()));
            a.select(MAIN);
            check(ui.undo.isEnabled()&&!ui.redo.isEnabled(),"foreign redo");
        });
        verify(branch,"return to saved branch");
        history(false,second,"undo in reopened project");
        history(true,branch,"redo in reopened project");
    }

    private void backupConflict()throws Exception{
        test.checkpoint("same-project backup and off-tab edit conflict");
        String path="extra.hpp";
        var original=new Project(tag+"Backup","cpp",Map.of(MAIN,BASE,path,"// original\n"));
        var edited=original.copy();
        edited.files.put(path,"// original\n// manual\n");
        load(original);
        main(()->{
            check(a.backup(),"create temporary backup");
            a.select(path);
            ui.editor.getText().append("// manual\n");
            a.select(MAIN);
            var actions=new StudioActions(a,ui,(DeviceRunner)field(a,"deviceRunner"),true);
            actions.edits.modified(path);
            var restore=Protocol.obj("action","restore");
            actions.execute(Protocol.obj("action","read","path",path,"limit",3));
            try{
                actions.execute(restore);
                throw new AssertionError("restore accepted partial read");
            }catch(EditGuard.Conflict expected){
                check(edited.sameContents(a.current()),"conflicting restore changed draft");
                check(original.sameContents(Project.load(a,"before.json")),"conflicting restore consumed backup");
            }
            actions.execute(Protocol.obj("action","read","path",path));
            actions.execute(restore);
            check(edited.sameContents(Project.load(a,"before.json")),"restore did not preserve manual edit");
        });
        test.waitForIdleSync();
        verify(original,"same-project restore");
        history(false,edited,"undo backup restore");
        history(false,original,"undo off-tab manual edit");
        history(true,edited,"redo off-tab manual edit");
        history(true,original,"redo backup restore");
    }

    void run(Bundle status)throws Exception{
        var ctx=test.getTargetContext();
        check("dev.vklab.lab.drivers.lab30".equals(ctx.getPackageName())&&DriverChecks.preview(ctx)
            &&(Build.HARDWARE.equals("ranchu")||Build.HARDWARE.equals("goldfish")||Build.DEVICE.equals("pico_spaceos_emulator_x86_64"))
            &&!new ChatGptAuth(ctx).signedIn()&&ApiVendor.selected==null
            &&Arrays.stream(ApiVendor.values()).noneMatch(v->v.ready()||ApiKeyStorage.saved(ctx,v)),"signed-out preview AVD only");
        a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        test.awaitUi(a::foreground,"editor foreground");
        ui=a.deviceUi();
        var sample=new FutureTask<Project>(()->{
            var project=a.current().copy();
            check(a.approvalMode()==Approval.MANUAL&&!a.operator.active()&&((Examples)field(a,"examples")).originalCopy(project),
                "requires unmodified default example");
            return project;
        });
        test.runOnMainSync(sample);
        Project original=sample.get();
        try{
            restoredDraft();
            mixedEdits();
            backupConflict();
            status.putString("draft-undo","PASS · ADK, save, restore, manual undo/redo, off-tab backup conflict, branching, projects and named save readback");
        }finally{
            main(()->{
                a.operator.interrupt("测试已结束");
                a.loadDraft(original);
                a.persist();
                a.finish();
            });
        }
    }
}
