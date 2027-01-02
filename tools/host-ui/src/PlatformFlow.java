package dev.vklab.lab;

import android.app.*;
import android.app.appfunctions.*;
import android.app.appsearch.GenericDocument;
import android.os.*;
import java.util.*;
import java.util.concurrent.*;
import java.time.Duration;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import static org.robolectric.Shadows.shadowOf;
import static org.junit.Assert.*;
import static android.app.appfunctions.AppFunctionException.*;

/** Exercise the Android 16 service entry and the actual permission dialogs. Synthetic callers
 * test Studio scope isolation, not OS-level caller authentication or platform registration. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=36,qualifiers="zh-rCN-w411dp-h915dp")
public class PlatformFlow {
    private static final String BEFORE="int main(){return 17;}";
    private static final String AFTER="int main(){return 42;}";
    private StudioActivity a;
    private StudioFunctions service;
    private org.robolectric.android.controller.ActivityController<StudioActivity> activity;
    private org.robolectric.android.controller.ServiceController<StudioFunctions> controller;
    private void idle(){shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(40));}
    @Before public void start(){
        System.setProperty("robolectric.createActivityContexts","true");
        ProjectStorage.init(org.robolectric.RuntimeEnvironment.getApplication());
        // Existing manual-review scenarios model an explicit local preference.
        org.robolectric.RuntimeEnvironment.getApplication().getSharedPreferences("agent_driver",0)
            .edit().putString("approval",Approval.MANUAL.name()).apply();
        activity=Robolectric.buildActivity(StudioActivity.class).setup();
        a=activity.get();a.loadDraft(new Project("FunctionTrial","cpp",Map.of("main.cpp",BEFORE)));
        controller=Robolectric.buildService(StudioFunctions.class).create();service=controller.get();
        idle();assertEquals(Approval.MANUAL,a.approvalMode());
    }
    @After public void close(){
        if(controller!=null)controller.destroy();
        if(activity!=null)activity.pause().stop().destroy();
    }
    private FeedbackPanel feedbackPreview(boolean includeMessage){
        var panel=new FeedbackPanel(a,()->ReflectionHelpers.setField(a,"feedback",null));
        ReflectionHelpers.setField(a,"feedback",panel);
        panel.open();idle();
        AlertDialog dialog=ReflectionHelpers.getField(panel,"dialog");
        android.view.ViewGroup form=ReflectionHelpers.getField(panel,"form");
        android.widget.EditText description=ReflectionHelpers.getField(panel,"description");
        assertSame(description,form.getChildAt(0));
        for(int i=0;i<form.getChildCount();i++){
            var view=form.getChildAt(i);
            assertFalse(view instanceof android.widget.RadioGroup||view instanceof android.widget.RadioButton);
            if(view instanceof android.widget.CheckBox option)assertFalse(option.isChecked());
        }
        android.widget.CheckBox source=ReflectionHelpers.getField(panel,"source");
        android.widget.CheckBox context=ReflectionHelpers.getField(panel,"context");
        description.setText("Export locally\npassword: fixture");
        source.setChecked(true);
        context.setChecked(includeMessage);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();idle();
        assertNotNull(ReflectionHelpers.getField(panel,"body"));
        return panel;
    }
    private int feedbackPicker(FeedbackPanel panel){
        AlertDialog dialog=ReflectionHelpers.getField(panel,"dialog");
        var export=dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        assertTrue(export.isEnabled());
        assertTrue(export.performClick());idle();
        var pick=shadowOf(a).getNextStartedActivityForResult();
        assertTrue(FeedbackPanel.handles(pick.requestCode));
        assertEquals(android.content.Intent.ACTION_CREATE_DOCUMENT,pick.intent.getAction());
        assertEquals("application/json",pick.intent.getType());
        return pick.requestCode;
    }
    @Test public void uiFeedbackExportOnlyReviewedBytes()throws Exception{
        // Never launch a real document provider. Only the synthetic output stream
        // is registered, with no remote transport or system authorization.
        var panel=feedbackPreview(false);
        AlertDialog dialog=ReflectionHelpers.getField(panel,"dialog");
        android.widget.TextView status=ReflectionHelpers.getField(panel,"status");
        byte[] reviewed=ReflectionHelpers.getField(panel,"body");
        assertNotNull(reviewed);
        var visible=new JSONObject(new String(reviewed,java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(6,visible.length());
        assertEquals("feedback",visible.getString("kind"));
        assertEquals("",visible.getString("steps"));
        assertEquals("Export locally\n[redacted]",visible.getString("description"));
        assertEquals(BEFORE,visible.getJSONObject("source").getString("text"));
        var export=dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        var dest=android.net.Uri.parse("content://fixture.invalid/local-report");
        var bytes=new java.io.ByteArrayOutputStream();
        shadowOf(a.getContentResolver()).registerOutputStream(dest,bytes);
        for(int attempt=0;attempt<3;attempt++){
            int request=feedbackPicker(panel);
            activity.pause();
            if(attempt==0)a.onActivityResult(request,Activity.RESULT_CANCELED,null);
            else{
                var result=new android.content.Intent().setData(dest);
                if(attempt==2)result.addFlags(android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                a.onActivityResult(request,Activity.RESULT_OK,result);
                // A duplicate result must not discard a destination accepted before resume.
                if(attempt==2)a.onActivityResult(request,Activity.RESULT_CANCELED,null);
            }
            idle();assertEquals(0,bytes.size());
            activity.resume();idle();
            for(int n=0;n<200&&!export.isEnabled();n++){idle();Thread.sleep(5);}
            assertTrue(export.isEnabled());
            if(attempt<2)assertEquals(0,bytes.size());
        }
        assertArrayEquals(reviewed,bytes.toByteArray());
        assertEquals(a.getString(R.string.feedback_saved),status.getText().toString());
        assertFalse(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
        assertNull(ReflectionHelpers.getField(panel,"active"));
        panel.close();idle();
    }
    @Test public void uiFeedbackExportRejectsLatePickerAndReplacedProject(){
        var dest=android.net.Uri.parse("content://fixture.invalid/stale");
        var bytes=new java.io.ByteArrayOutputStream();
        shadowOf(a.getContentResolver()).registerOutputStream(dest,bytes);
        var result=new android.content.Intent().setData(dest)
            .addFlags(android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        var old=feedbackPreview(false);
        int previous=feedbackPicker(old);
        old.close();idle();
        var panel=feedbackPreview(false);
        int request=feedbackPicker(panel);
        assertNotEquals(previous,request);
        activity.pause();
        a.onActivityResult(previous,Activity.RESULT_OK,result);
        Object waiting=ReflectionHelpers.getField(panel,"saving");
        assertNotNull(waiting);
        assertNull(ReflectionHelpers.getField(waiting,"destination"));
        a.onActivityResult(request,Activity.RESULT_OK,result);
        assertEquals(dest,ReflectionHelpers.getField(waiting,"destination"));
        // Identical source and project names still refer to a different workspace.
        var before=a.current();
        a.loadDraft(before.copy());
        assertNotSame(before,a.current());
        activity.resume();idle();
        android.widget.TextView status=ReflectionHelpers.getField(panel,"status");
        assertEquals(a.getString(R.string.feedback_stale),status.getText().toString());
        assertNull(ReflectionHelpers.getField(panel,"saving"));
        assertNull(ReflectionHelpers.getField(panel,"body"));
        assertNull(ReflectionHelpers.getField(panel,"active"));
        assertEquals(0,bytes.size());
        panel.close();idle();
    }
    @Test public void uiFeedbackExportRejectsIdenticalTextFromAnotherMessage(){
        a.ai();idle();
        ChatFeed feed=ReflectionHelpers.getField(a.feedbackPanel(),"feed");
        feed.user("same text");
        var panel=feedbackPreview(true);
        int request=feedbackPicker(panel);
        var dest=android.net.Uri.parse("content://fixture.invalid/changed-message");
        var bytes=new java.io.ByteArrayOutputStream();
        shadowOf(a.getContentResolver()).registerOutputStream(dest,bytes);
        var result=new android.content.Intent().setData(dest)
            .addFlags(android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        activity.pause();
        feed.user("same text");
        a.onActivityResult(request,Activity.RESULT_OK,result);
        activity.resume();idle();
        android.widget.TextView status=ReflectionHelpers.getField(panel,"status");
        assertEquals(a.getString(R.string.feedback_stale),status.getText().toString());
        assertNull(ReflectionHelpers.getField(panel,"body"));
        assertEquals(0,bytes.size());
        panel.close();idle();
    }
    private void restartProjectStorage(){
        // Robolectric can reuse statics across test application directories.
        ReflectionHelpers.setStaticField(ProjectStorage.class,"root",null);
        ProjectStorage.init(a);
    }
    @Test public void pendingChatAssetsSurviveStartupCleanup()throws Exception{
        // Keep the existing test process's root paired with its cached text IDs.
        java.io.File original=ReflectionHelpers.getStaticField(ProjectStorage.class,"root");
        try{
            restartProjectStorage();
            checkPendingChatAssets();
        }finally{ReflectionHelpers.setStaticField(ProjectStorage.class,"root",original);}
    }
    private void checkPendingChatAssets()throws Exception{
        // The encrypted pending slot contains the project JSON, not a second copy
        // of its large objects. Use an opaque marker, without a real account.
        byte[] data=new byte[ProjectStorage.INLINE+1];
        new Random(41).nextBytes(data);
        var answer=Protocol.obj("action","project","name","Pending","mode","cpp",
            "files",Protocol.obj("main.cpp",BEFORE,"mesh.bin",Base64.getEncoder().encodeToString(data)));
        var saved=Project.chatReply(answer.toString(),null).project().json();
        String ref=saved.getJSONObject("files").getString("mesh.bin");
        assertTrue(ProjectStorage.reference(ref));
        var object=new java.io.File(a.getFilesDir(),"project-objects/"+ref.substring(1));
        assertTrue(object.setLastModified(System.currentTimeMillis()-TimeUnit.DAYS.toMillis(2)));
        for(String name:List.of("ai-history","ai-history-OPENAI-"+Protocol.hash("fixture-profile"))){
            var slot=new java.io.File(a.getNoBackupFilesDir(),name+"/pending");
            java.nio.file.Files.createDirectories(slot.getParentFile().toPath());
            assertTrue(slot.createNewFile());
            restartProjectStorage();
            assertTrue("pending reply lost its asset in "+name,object.isFile());
            var restored=Project.local(saved);
            try(var in=ProjectStorage.open(restored.files.get("mesh.bin"))){
                assertArrayEquals(data,in.readAllBytes());
            }
            assertTrue(slot.delete());
        }
        restartProjectStorage();
        assertFalse("empty history directories must not block collection",object.exists());
    }
    @Test public void pinSavedProjectAndRejectDeletedShortcut()throws Exception{
        var launcher=a.getSystemService(android.content.pm.ShortcutManager.class);
        shadowOf(launcher).setIsRequestPinShortcutSupported(true);
        var project=a.current().copy();
        var key=project.key();
        project.store(a,key);
        ProjectShortcuts.pin(a,key);
        for(int i=0;i<500&&launcher.getPinnedShortcuts().isEmpty();i++){idle();Thread.sleep(8);}
        var shortcuts=launcher.getPinnedShortcuts();
        assertEquals(1,shortcuts.size());
        var intent=shortcuts.get(0).getIntent();
        assertTrue(project.sameContents(ProjectShortcuts.resolve(a,intent)));
        ProjectShortcuts.forget(a,key);
        assertNull(ProjectShortcuts.resolve(a,intent));
    }
    private AlertDialog pending(){return a.approvals.pending(StudioFunctions.class);}
    @Test public void consentOwnerAndOldCallbacks(){
        Object owner=new Object(),other=new Object();
        var decisions=new ArrayList<String>();
        Runnable approved=()->{assertNull(a.approvals.pending(owner));decisions.add("yes");};
        Runnable refused=()->{assertNull(a.approvals.pending(owner));decisions.add("no");};
        var old=a.approvals.show(owner,ActionPolicy.Check.REVIEW,new AlertDialog.Builder(a),
            true,"Yes","No",approved,refused);
        assertNull(a.approvals.pending(other));
        a.approvals.cancel(other);
        assertSame(old,a.approvals.pending(owner));
        a.approvals.dismiss(owner);
        var fresh=a.approvals.show(owner,ActionPolicy.Check.CONSENT,new AlertDialog.Builder(a),
            true,"Yes","No",approved,refused);
        old.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        idle();
        assertSame(fresh,a.approvals.pending(owner));
        assertTrue(decisions.isEmpty());
        fresh.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        a.approvals.cancel(owner);
        idle();
        assertEquals(List.of("yes"),decisions);
        a.approvals.show(owner,ActionPolicy.Check.CONSENT,new AlertDialog.Builder(a),
            true,"Yes","No",approved,refused);
        a.approvals.cancelAll();
        idle();
        assertEquals(List.of("yes","no"),decisions);
    }
    private void consent(boolean yes){
        AlertDialog d=pending();assertNotNull(d);assertTrue(d.isShowing());
        var button=d.getButton(yes?AlertDialog.BUTTON_POSITIVE:AlertDialog.BUTTON_NEGATIVE);
        if(yes)assertTrue(button.getFilterTouchesWhenObscured());
        button.performClick();idle();
    }
    private CompletableFuture<JSONObject> queue(String caller,String op,CancellationSignal signal,String... fields){
        var params=new GenericDocument.Builder<>("","","params");
        for(int i=0;i<fields.length;i+=2)params.setPropertyString(fields[i],fields[i+1]);
        var request=new ExecuteAppFunctionRequest.Builder(a.getPackageName(),StudioFunctions.PREFIX+op)
            .setParameters(params.build()).build();
        var result=new CompletableFuture<JSONObject>();
        service.onExecuteFunction(request,caller,null,signal,new OutcomeReceiver<>(){
            public void onResult(ExecuteAppFunctionResponse reply){
                try{result.complete(new JSONObject(reply.getResultDocument().getPropertyString(
                    ExecuteAppFunctionResponse.PROPERTY_RETURN_VALUE)));}
                catch(Exception bad){result.completeExceptionally(bad);}
            }
            public void onError(AppFunctionException failure){result.complete(Protocol.obj("error",failure.getErrorCode()));}
        });
        return result;
    }
    private CompletableFuture<JSONObject> call(String caller,String op,CancellationSignal signal,String... fields){
        var result=queue(caller,op,signal,fields);
        idle();return result;
    }
    private JSONObject invoke(String op,Boolean allow,String... fields)throws Exception{
        var reply=call("dev.example.first",op,new CancellationSignal(),fields);
        if(allow!=null)consent(allow);else assertNull(pending());
        return reply.get(2,TimeUnit.SECONDS);
    }
    // Seed only the disposable in-memory service. No system or dialog approval.
    private static void syntheticScope(String name)throws Exception{syntheticScope("dev.example.first",name);}
    private static void syntheticScope(String caller,String name)throws Exception{
        var ctor=Class.forName(StudioFunctions.class.getName()+"$Scope").getDeclaredConstructor(String.class,String.class);
        ctor.setAccessible(true);
        Set<Object> allowed=ReflectionHelpers.getStaticField(StudioFunctions.class,"allowed");
        assertTrue(allowed.add(ctor.newInstance(caller,StudioFunctions.PREFIX+name)));
    }
    private static int checkboxes(android.view.View node){
        int count=node instanceof android.widget.CheckBox?1:0;
        if(node instanceof android.view.ViewGroup group)
            for(int i=0;i<group.getChildCount();i++)count+=checkboxes(group.getChildAt(i));
        return count;
    }
    private String searchTarget(JSONObject screen)throws Exception{
        var controls=screen.getJSONArray("controls");
        for(int i=0;i<controls.length();i++){
            var item=controls.getJSONObject(i);
            if("ui_input".equals(item.getString("action"))&&a.getString(R.string.project_search).equals(item.getString("label")))
                return item.getString("target");
        }
        throw new AssertionError("No project search in "+screen);
    }
    private JSONObject openSaved(String caller,String name)throws Exception{
        a.projects();activity.windowFocusChanged(true);idle();
        var root=a.getWindow().getDecorView();
        for(int i=0;i<120&&root.findViewWithTag(Project.key(name))==null;i++){idle();Thread.sleep(8);}
        var page=call(caller,"ui",new CancellationSignal(),"action","ui_list").get(2,TimeUnit.SECONDS);
        if(!caller.equals("dev.example.first"))assertFalse(page.has("returnProject"));
        var rows=page.getJSONArray("controls");
        String label=a.getString(R.string.ui_open_project_prefix)+name;
        for(int i=0;i<rows.length();i++){
            var row=rows.getJSONObject(i);
            if(label.equals(row.getString("label"))&&"ui_click".equals(row.getString("action"))){
                var result=call(caller,"ui",new CancellationSignal(),"action","ui_click","target",row.getString("target"));
                assertNull(pending());
                return result.get(2,TimeUnit.SECONDS);
            }
        }
        throw new AssertionError("Missing "+label+" in "+page);
    }
    @Test public void uiDraftRoundTripAndCallerIsolation()throws Exception{
        String owner="dev.example.first",other="dev.example.second";
        String target=a.projectName(),manual="// hand edit\n"+BEFORE;
        var reference=new Project("ReferenceA","cpp",Map.of(Project.ENTRY,AFTER));
        reference.store(a,reference.key());assertTrue(a.save());
        syntheticScope("ui");syntheticScope(other,"ui");syntheticScope("readFile");
        assertEquals(BEFORE,invoke("readFile",null,"path",Project.ENTRY).getString("text"));
        StudioUi ui=ReflectionHelpers.getField(a,"ui");
        ui.editor.setText(manual);a.setInput("B input");assertTrue(a.atRisk());
        var opened=openSaved(owner,reference.name);
        assertTrue(opened.getBoolean("projectChanged"));assertEquals(target,opened.getString("returnProject"));
        assertEquals(reference.name,a.projectName());assertEquals("",a.standardInput());
        assertEquals(ERROR_DENIED,invoke("readFile",false,"path",Project.ENTRY).getInt("error"));
        syntheticScope("readFile");
        assertEquals(AFTER,invoke("readFile",null,"path",Project.ENTRY).getString("text"));
        assertEquals(ERROR_DENIED,openSaved(other,target).getInt("error"));
        assertEquals(reference.name,a.projectName());assertEquals(manual,Project.load(a,"before.json").source());
        var restored=openSaved(owner,target);
        assertTrue(restored.getBoolean("projectChanged"));assertFalse(restored.has("returnProject"));
        assertEquals(target,a.projectName());assertEquals(manual,a.current().source());
        assertEquals("B input",a.standardInput());assertTrue(a.unsaved());
        syntheticScope("edit");syntheticScope("readFile");
        String[] edit={"path",Project.ENTRY,"old","17","text","42"};
        assertEquals(ERROR_DENIED,invoke("edit",null,edit).getInt("error"));
        assertEquals(manual,invoke("readFile",null,"path",Project.ENTRY).getString("text"));
        assertTrue(invoke("edit",null,edit).getBoolean("ok"));
        assertEquals("// hand edit\n"+AFTER,Project.load(a,"work.json").source());
        assertEquals(BEFORE,Project.load(a,Project.key(target)).source());
        assertEquals(AFTER,Project.load(a,reference.key()).source());
        // B -> A -> B retains the previous local edit. Only the next undo
        // removes it, after the external write was undone independently.
        assertTrue(ui.undo.isEnabled()&&ui.undo.performClick());idle();
        assertEquals(manual,a.current().source());
        assertTrue(ui.undo.isEnabled()&&ui.undo.performClick());idle();
        assertEquals(BEFORE,a.current().source());
        assertTrue(ui.redo.isEnabled()&&ui.redo.performClick());idle();
        assertEquals(manual,a.current().source());
        assertTrue(ui.redo.isEnabled()&&ui.redo.performClick());idle();
        assertEquals("// hand edit\n"+AFTER,a.current().source());
        assertEquals("B input",a.standardInput());
        assertEquals(AFTER,Project.load(a,reference.key()).source());
        assertEquals(Approval.MANUAL,a.approvalMode());
    }
    @Test public void uiDraftConflictAndRevocation()throws Exception{
        String owner="dev.example.first",target=a.projectName();
        var reference=new Project("ReferenceA","cpp",Map.of(Project.ENTRY,AFTER));
        reference.store(a,reference.key());assertTrue(a.save());
        StudioUi ui=ReflectionHelpers.getField(a,"ui");
        String manual="// pending\n"+BEFORE;
        ui.editor.setText(manual);
        syntheticScope("ui");
        assertEquals(target,openSaved(owner,reference.name).getString("returnProject"));
        a.setInput("reference input");
        assertEquals(ERROR_DENIED,openSaved(owner,target).getInt("error"));
        assertEquals("reference input",a.standardInput());
        a.setInput("");
        var changed=new Project(target,"cpp",Map.of(Project.ENTRY,"int main(){return 23;}"));
        changed.store(a,changed.key());
        assertEquals(ERROR_DENIED,openSaved(owner,target).getInt("error"));
        assertEquals(reference.name,a.projectName());assertEquals(changed.source(),Project.load(a,changed.key()).source());
        syntheticScope("edit");
        assertTrue(invoke("edit",null,"path",Project.ENTRY,"old","42","text","41").getBoolean("ok"));
        assertTrue(invoke("edit",null,"path",Project.ENTRY,"old","41","text","40").getBoolean("ok"));
        assertTrue(Project.load(a,"work.json").source().contains("return 40"));
        assertEquals(manual,Project.load(a,"before.json").source());
        activity.pause().resume();idle();
        assertFalse(StudioFunctions.keepTaskBackup(a));
        assertEquals(manual,Project.load(a,"before.json").source());
        assertEquals(ERROR_DENIED,invoke("ui",false,"action","ui_list").getInt("error"));
    }
    @Test public void uiWorkspaceScopeAndTargetRefresh()throws Exception{
        var denied=call("dev.example.first","ui",new CancellationSignal(),"action","ui_list");
        assertNotNull(pending());
        // Only the optional grouped read consent remains.
        assertEquals(1,checkboxes(pending().getWindow().getDecorView()));
        pending().cancel();idle();assertEquals(ERROR_DENIED,denied.get().getInt("error"));
        syntheticScope("ui");syntheticScope("readFile");
        assertEquals(BEFORE,invoke("readFile",null,"path","main.cpp").getString("text"));
        a.projects();activity.windowFocusChanged(true);idle();
        var first=invoke("ui",null,"action","ui_list");
        String old=searchTarget(first);
        var queued=queue("dev.example.first","ui",new CancellationSignal(),"action","ui_input","target",old,"text","stale");
        a.loadDraft(new Project("NextTrial","cpp",Map.of("main.cpp",AFTER)));
        a.projects();activity.windowFocusChanged(true);idle();
        assertEquals(ERROR_DENIED,queued.get(2,TimeUnit.SECONDS).getInt("error"));
        assertEquals(ERROR_DENIED,invoke("ui",null,"action","ui_input","target",old,"text","stale").getInt("error"));
        assertEquals(ERROR_DENIED,invoke("readFile",false,"path","main.cpp").getInt("error"));
        var other=call("dev.example.second","ui",new CancellationSignal(),"action","ui_list");
        consent(false);assertEquals(ERROR_DENIED,other.get().getInt("error"));
        activity.windowFocusChanged(true);idle();
        var next=invoke("ui",null,"action","ui_list");
        String fresh=searchTarget(next);assertNotEquals(old,fresh);
        assertTrue(next.getJSONObject("taskBudget").getInt("stepsUsed")>first.getJSONObject("taskBudget").getInt("stepsUsed"));
        assertTrue(invoke("ui",null,"action","ui_input","target",fresh,"text","lookup").getBoolean("inputApplied"));
        assertEquals(AFTER,a.current().source());
        activity.pause().resume();idle();
        assertEquals(ERROR_DENIED,invoke("ui",false,"action","ui_list").getInt("error"));
        assertEquals(Approval.MANUAL,a.approvalMode());
    }
    @Test public void oldTaskPreferencesCannotEndAnAuthorizedSession()throws Exception{
        var prefs=a.getSharedPreferences("agent-limits",0);
        prefs.edit().putInt("STEPS",1).putInt("REPEATS",1).putInt("MINUTES",1).putInt("RUNS",1).apply();
        try{
            assertEquals(1,invoke("state",true).getJSONObject("taskBudget").getLong("stepsUsed"));
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(65));
            for(int step=2;step<=4;step++){
                var counts=invoke("state",null).getJSONObject("taskBudget");
                assertEquals(step,counts.getLong("stepsUsed"));
                assertEquals(2,counts.length());
            }
            activity.pause().resume();idle();
            assertEquals(ERROR_DENIED,invoke("state",false).getInt("error"));
        }finally{prefs.edit().clear().apply();}
    }
    @Test public void serviceApprovalAndRevocation()throws Exception{
        var baseline=a.functionCall(Protocol.obj("action","state"),a.current().copy(),this,false,new EditGuard(),
            new TaskUsage());
        assertEquals("main.cpp",baseline.getString("active"));
        var state=invoke("state",true);
        assertTrue(state.toString(),state.has("active"));
        assertTrue(invoke("state",null).has("active"));
        var other=call("dev.example.second","state",new CancellationSignal());consent(false);
        assertEquals(ERROR_DENIED,other.get().getInt("error"));
        for(String field:List.of("caller","approval","login","input","library","then","capture","grant","auto"))
            assertEquals(ERROR_INVALID_ARGUMENT,invoke("run",null,field,"auto").getInt("error"));
        assertEquals(ERROR_INVALID_ARGUMENT,invoke("ui",null,"action","run").getInt("error"));
        assertEquals(ERROR_FUNCTION_NOT_FOUND,invoke("approve",null).getInt("error"));
        assertEquals(ERROR_DENIED,invoke("run",false).getInt("error"));
        assertEquals(ERROR_DENIED,invoke("build",false).getInt("error"));
        assertEquals(Approval.MANUAL,a.approvalMode());assertFalse(a.deviceActive());assertFalse(a.getFileStreamPath(a.current().key()).exists());
        var signal=new CancellationSignal();
        var waiting=call("dev.example.first","run",signal);assertNotNull(pending());signal.cancel();idle();
        assertEquals(ERROR_CANCELLED,waiting.get().getInt("error"));
        var late=call("dev.example.first","build",new CancellationSignal());
        StudioUi ui=ReflectionHelpers.getField(a,"ui");
        ui.editor.setText("int main(){return 18;}");idle();consent(true);
        assertEquals(ERROR_DENIED,late.get().getInt("error"));assertFalse(a.deviceActive());
        activity.pause();idle();
        assertEquals(ERROR_DENIED,invoke("state",null).getInt("error"));
        activity.resume();idle();
        assertEquals(ERROR_DENIED,invoke("state",false).getInt("error"));
        assertFalse(a.deviceActive());
    }
    @Test public void draftReadSaveAndCompile()throws Exception{
        HostBuild.configure(a);
        assertEquals(BEFORE,invoke("readFile",true,"path","main.cpp").getString("text"));
        assertTrue(invoke("edit",true,"path","main.cpp","old","17","text","42").getBoolean("ok"));
        assertEquals(AFTER,invoke("readFile",null,"path","main.cpp").getString("text"));
        assertFalse(a.getFileStreamPath(a.current().key()).exists());assertFalse(a.deviceActive());
        var ticket=invoke("build",true);
        assertTrue(ticket.toString(),ticket.optBoolean("startedBuild"));
        assertEquals(AFTER,Project.load(a,a.current().key()).source());
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(45);
        while(a.deviceActive()&&System.nanoTime()<end){idle();Thread.sleep(12);}
        assertFalse(a.deviceActive());HostBuild.check(a);
        var status=invoke("status",true);
        assertEquals(ticket.getString("id"),status.getString("id"));
        assertEquals("ok",status.getString("status"));assertFalse(status.getBoolean("executed"));assertFalse(status.has("exitCode"));
        assertFalse(status.has("log"));assertFalse(status.has("diagnostics"));assertFalse(status.toString().contains(AFTER));
        assertEquals(1,status.getJSONObject("taskBudget").getInt("runsUsed"));
        HostBuild.bothTargets(a,Project.load(a,a.current().key()));
        assertEquals(ERROR_DENIED,invoke("run",false).getInt("error"));
        assertEquals(ERROR_DENIED,invoke("build",false).getInt("error"));
    }
}
