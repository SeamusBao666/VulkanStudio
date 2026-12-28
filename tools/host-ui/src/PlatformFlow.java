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
        activity=Robolectric.buildActivity(StudioActivity.class).setup();
        a=activity.get();a.loadDraft(new Project("FunctionTrial","cpp",Map.of("main.cpp",BEFORE)));
        controller=Robolectric.buildService(StudioFunctions.class).create();service=controller.get();
        idle();assertEquals(Approval.MANUAL,a.approvalMode());
    }
    @After public void close(){
        if(controller!=null)controller.destroy();
        if(activity!=null)activity.pause().stop().destroy();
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
    private AlertDialog pending(){return ReflectionHelpers.getStaticField(StudioFunctions.class,"pending");}
    private void consent(boolean yes){
        AlertDialog d=pending();assertNotNull(d);assertTrue(d.isShowing());
        var button=d.getButton(yes?AlertDialog.BUTTON_POSITIVE:AlertDialog.BUTTON_NEGATIVE);
        if(yes)assertTrue(button.getFilterTouchesWhenObscured());
        button.performClick();idle();
    }
    private CompletableFuture<JSONObject> call(String caller,String op,CancellationSignal signal,String... fields){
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
        idle();return result;
    }
    private JSONObject invoke(String op,Boolean allow,String... fields)throws Exception{
        var reply=call("dev.example.first",op,new CancellationSignal(),fields);
        if(allow!=null)consent(allow);else assertNull(pending());
        return reply.get(2,TimeUnit.SECONDS);
    }
    @Test public void serviceApprovalAndRevocation()throws Exception{
        var baseline=a.functionCall(Protocol.obj("action","state"),a.current().copy(),this,false,new EditGuard(),
            new TaskBudget(new AgentLimits(a)));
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
