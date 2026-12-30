package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.view.*;
import android.view.inspector.WindowInspector;
import android.widget.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONObject;
import static dev.vklab.lab.StudioAiChecks.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Signed-out, isolated emulator only. The application interceptor never proceeds,
 * and FeedbackClient disables DNS whenever a fixture is installed. */
final class FeedbackChecks {
    private static final String ID="VF-1234567890abcdef12345678";
    private static final String FILE="fixture_hidden.hpp";
    private static final String SOURCE="#pragma once\nconstexpr int fixture = 42;\n";
    private static final String PROMPT="请检查这次编辑。\n[redacted]";
    private static final String SUMMARY="Preview a suggestion.\n[redacted]";
    private static final String STEPS="Open the editor.\n[redacted]";
    private final StudioAiChecks test;
    private StudioActivity a;
    private Object panel;
    private AlertDialog dialog;
    private TextView message;
    private final Wire wire=new Wire();
    private final Supplier<FeedbackClient> clients=()->new FeedbackClient(wire);
    private FeedbackChecks(StudioAiChecks test){this.test=test;}

    private enum Result { PLACEHOLDER, LIMITED, BLOCKED, OK }
    private static final class Wire implements Interceptor {
        volatile Result result;
        volatile int health,posts;
        volatile byte[] approved;
        volatile boolean invalid,cancelled;
        final CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1),returned=new CountDownLatch(1);
        private void require(boolean valid)throws IOException{
            if(!valid){invalid=true;throw new IOException("unexpected synthetic request");}
        }
        @Override public Response intercept(Chain chain)throws IOException{
            var request=chain.request();
            Result scenario=result;
            require(scenario!=null&&request.url().isHttps()&&request.url().query()==null
                &&request.header("Authorization")==null&&request.header("Cookie")==null);
            int code=200;
            String text;
            if("/v1/health".equals(request.url().encodedPath())){
                require(request.method().equals("GET")&&request.body()==null);
                health++;
                text=scenario==Result.PLACEHOLDER?"Hello World!":"{\"ready\":true}";
            }else{
                require(request.method().equals("POST")&&"/v1/reports".equals(request.url().encodedPath())
                    &&scenario!=Result.PLACEHOLDER&&request.body()!=null);
                var buffer=new okio.Buffer();
                request.body().writeTo(buffer);
                var sent=buffer.readByteArray();
                String hash=request.header("X-Report-SHA256");
                require(Arrays.equals(approved,sent)&&FeedbackClient.digest(sent).equals(hash));
                posts++;
                if(scenario==Result.BLOCKED){
                    entered.countDown();
                    try{require(release.await(15,TimeUnit.SECONDS));}
                    catch(InterruptedException stopped){Thread.currentThread().interrupt();}
                    finally{cancelled=chain.call().isCanceled();returned.countDown();}
                }
                code=scenario==Result.LIMITED?429:201;
                text=code==429?"{}":"{\"id\":\""+ID+"\",\"sha256\":\""+hash+"\"}";
            }
            return new Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(code).message("fixture").header("Content-Type","application/json")
                .body(ResponseBody.create(text,MediaType.get("application/json"))).build();
        }
    }

    private <T> T main(Callable<T> action)throws Exception{
        var task=new FutureTask<>(action);
        test.runOnMainSync(task);
        return task.get();
    }
    private static ListView options(View root,String title){
        if(root instanceof ListView list){
            int last=list.getCount()-1;
            if(last>=0&&title.equals(list.getItemAtPosition(last)))return list;
        }
        if(root instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++){
            var found=options(group.getChildAt(i),title);
            if(found!=null)return found;
        }
        return null;
    }
    private void open()throws Exception{
        test.checkpoint("feedback menu and private form");
        main(()->{
            var button=a.deviceUi().bridge;
            check(button.isShown()&&button.isEnabled()&&button.performClick(),"options button");
            return null;
        });
        test.waitForIdleSync();
        var list=main(()->{
            for(var view:WindowInspector.getGlobalWindowViews()){
                var found=options(view,a.getString(R.string.feedback_title));
                if(found!=null){found.setSelection(found.getCount()-1);return found;}
            }
            throw new AssertionError("feedback menu entry");
        });
        test.awaitUi(()->list.isShown()&&list.getLastVisiblePosition()==list.getCount()-1,"feedback option visible");
        main(()->{
            int index=list.getCount()-1;
            var row=list.getChildAt(index-list.getFirstVisiblePosition());
            check(row!=null&&row.isShown()&&list.performItemClick(row,index,list.getItemIdAtPosition(index)),"feedback menu click");
            return null;
        });
        test.waitForIdleSync();
        main(()->{
            panel=field(a,"feedback");
            dialog=(AlertDialog)field(panel,"dialog");
            message=(TextView)field(panel,"status");
            var factory=panel.getClass().getDeclaredField("clients");
            factory.setAccessible(true);
            factory.set(panel,clients);
            var window=dialog.getWindow();
            window.setLayout(Math.min(a.deviceUi().dp(340),window.getDecorView().getWidth()),ViewGroup.LayoutParams.WRAP_CONTENT);
            return null;
        });
        test.awaitUi(()->dialog.isShowing()&&dialog.getWindow().getDecorView().hasWindowFocus(),"private feedback window");
    }
    private void privacy()throws Exception{
        for(boolean library:new boolean[]{false,true}){
            var result=a.controls.perform(Protocol.obj("action","ui_list"),new Object(),library);
            check(result.optBoolean("userRequired")&&result.getJSONArray("controls").length()==0,"private dialog exposed");
        }
        var seen=new ArrayList<Rect>();
        for(int id:new int[]{AlertDialog.BUTTON_NEGATIVE,AlertDialog.BUTTON_NEUTRAL,AlertDialog.BUTTON_POSITIVE}){
            var button=dialog.getButton(id);
            if(!button.isShown())continue;
            var bounds=new Rect();
            check(button.getGlobalVisibleRect(bounds)&&bounds.width()>0&&bounds.height()>0,"unreachable dialog action");
            for(Rect previous:seen)check(!Rect.intersects(previous,bounds),"overlapping narrow dialog controls");
            seen.add(bounds);
        }
        check(!seen.isEmpty(),"missing dialog actions");
    }
    private void click(int id)throws Exception{
        main(()->{
            check(field(panel,"clients")==clients,"offline transport required");
            var button=dialog.getButton(id);
            check(button.isShown()&&button.isEnabled()&&button.performClick(),"feedback button "+id);
            return null;
        });
        test.waitForIdleSync();
    }
    private byte[] body()throws Exception{return main(()->(byte[])field(panel,"body"));}
    private void expect(int label)throws Exception{
        test.awaitUi(()->message.isShown()&&a.getString(label).contentEquals(message.getText()),"feedback status "+label);
        check(!wire.invalid,"unexpected fixture exchange");
    }

    private void preview()throws Exception{
        main(()->{
            privacy();
            var form=(ViewGroup)field(panel,"form");
            check(form.getChildAt(0)==field(panel,"description")&&form.getChildAt(1)==field(panel,"steps"),
                "feedback must open directly on the description and optional steps");
            for(String name:List.of("state","source","context","frame"))
                check(!((CheckBox)field(panel,name)).isChecked(),"default attachment "+name);
            ((EditText)field(panel,"description")).setText("Preview a suggestion.\nAuthorization: Bearer hidden");
            ((EditText)field(panel,"steps")).setText("Open the editor.\n/data/local/tmp/hidden");
            return null;
        });
        click(AlertDialog.BUTTON_POSITIVE);
        var minimal=new JSONObject(new String(body(),UTF_8));
        check(main(()->!dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled()),"preview double tap risk");
        check(minimal.getString("nonce").matches("[0-9a-f]{32}")&&minimal.length()==5&&minimal.getString("kind").equals("feedback")&&minimal.getInt("v")==1
            &&SUMMARY.equals(minimal.getString("description"))&&STEPS.equals(minimal.getString("steps")),"text-only preview");
        click(AlertDialog.BUTTON_NEGATIVE);
        main(()->{
            for(String name:List.of("state","source","context"))((CheckBox)field(panel,name)).performClick();
            return null;
        });
        click(AlertDialog.BUTTON_POSITIVE);
        check(body()!=null,"optional preview");
        main(()->{((CheckBox)field(panel,"confirm")).performClick();return null;});
        main(()->{a.deviceUi().editor.getText().append("// later edit\n");return null;});
        click(AlertDialog.BUTTON_POSITIVE);
        expect(R.string.feedback_stale);
        check(body()==null&&wire.health==0&&wire.posts==0,"stale preview sent");
        click(AlertDialog.BUTTON_POSITIVE);
        main(()->{privacy();return null;});
        byte[] approved=body();
        var report=new JSONObject(new String(approved,UTF_8));
        check(main(()->!dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled()),"stale consent");
        main(()->{((CheckBox)field(panel,"confirm")).performClick();return null;});
        check(report.getString("nonce").equals(minimal.getString("nonce"))&&report.length()==8&&report.getInt("v")==1&&"feedback".equals(report.getString("kind"))
            &&SUMMARY.equals(report.getString("description"))&&STEPS.equals(report.getString("steps"))
            &&PROMPT.equals(report.getString("context")),"unexpected preview data");
        var file=report.getJSONObject("source");
        check(file.length()==2&&"project.hpp".equals(file.getString("file"))
            &&(SOURCE+"[redacted]\n// later edit\n").equals(file.getString("text")),"current unsaved file only");
        var state=report.getJSONObject("state");
        String version=state.getString("version");
        check(state.length()==7&&version.matches("[0-9]+[.][0-9]+[.][0-9]+")&&
            BuildConfig.VERSION_NAME.equals(version+"-feedback.1")&&state.getInt("api")==Build.VERSION.SDK_INT
            &&state.getString("abi").equals("x86_64")&&state.getString("code").equals("CX-SSE-112")
            &&Set.of("CHAT","CODEX","KOOG","ADK").contains(state.getString("driver"))
            &&state.getString("model").isEmpty()&&!state.getBoolean("busy"),"safe state only");
        check(wire.health==0&&wire.posts==0,"network before confirmation");
        wire.approved=approved.clone();
    }
    private void submit(Bundle status)throws Exception{
        test.checkpoint("offline health rejection, throttling and cancellation");
        wire.result=Result.PLACEHOLDER;
        click(AlertDialog.BUTTON_POSITIVE);
        expect(R.string.feedback_unavailable);
        check(wire.health==1&&wire.posts==0,"placeholder accepted");
        wire.result=Result.LIMITED;
        click(AlertDialog.BUTTON_POSITIVE);
        expect(R.string.feedback_limited);
        check(wire.health==2&&wire.posts==1&&Arrays.equals(body(),wire.approved),"429 report lost or retried");
        wire.result=Result.BLOCKED;
        click(AlertDialog.BUTTON_POSITIVE);
        check(wire.entered.await(10,TimeUnit.SECONDS),"fixture send missing");
        click(AlertDialog.BUTTON_NEGATIVE);
        wire.release.countDown();
        check(wire.returned.await(10,TimeUnit.SECONDS)&&wire.cancelled,"transport not cancelled");
        expect(R.string.feedback_cancelled);
        check(wire.health==3&&wire.posts==2&&Arrays.equals(body(),wire.approved),"cancelled report lost or retried");
        test.checkpoint("offline success and exact preview bytes");
        main(()->{var consent=(CheckBox)field(panel,"confirm");if(!consent.isChecked())consent.performClick();return null;});
        wire.result=Result.OK;
        click(AlertDialog.BUTTON_POSITIVE);
        test.awaitUi(()->message.isShown()&&message.getText().toString().contains(ID),"feedback receipt");
        check(!wire.invalid&&wire.health==4&&wire.posts==3&&body()==null,"duplicate request or retained body");
        main(()->{
            privacy();
            check(!dialog.getButton(AlertDialog.BUTTON_POSITIVE).isShown()
                &&!dialog.getButton(AlertDialog.BUTTON_NEUTRAL).isShown(),"receipt exposes resend");
            return null;
        });
        click(AlertDialog.BUTTON_NEGATIVE);
        check(main(()->field(a,"feedback")==null),"feedback form retained");
        status.putString("fixture",Base64.getEncoder().encodeToString(wire.approved));
        status.putString("feedback","PASS · private narrow dialog, redacted source and current user message, stale preview, placeholder, 429, stop and local acknowledgement");
    }
    private void exercise(Bundle status)throws Exception{
        var ctx=test.getTargetContext();
        check("dev.vklab.lab.feedback".equals(ctx.getPackageName())&&"x86_64".equals(Build.SUPPORTED_ABIS[0])
            &&Set.of("ranchu","goldfish").contains(Build.HARDWARE),"isolated x86_64 emulator only");
        check(!new ChatGptAuth(ctx).signedIn()&&ApiVendor.selected==null
            &&Arrays.stream(ApiVendor.values()).noneMatch(v->v.ready()||ApiKeyStorage.saved(ctx,v)),"signed-out installation only");
        FeedbackDataChecks.run();
        a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        test.awaitUi(a::foreground,"editor foreground");
        Project original=main(()->{
            check(!a.operator.active()&&!AiRequestService.available()&&a.approvalMode()==Approval.MANUAL
                &&((Examples)field(a,"examples")).originalCopy(a.current()),"untouched test workspace required");
            return a.current().copy();
        });
        var sample=new Project("Fixture"+UUID.randomUUID().toString().substring(0,8),"cpp",
            Map.of(Project.ENTRY,"// hidden second file",FILE,"#pragma once\n"));
        try{
            main(()->{
                check(!a.getFileStreamPath(sample.key()).exists(),"fixture collision");
                a.loadDraft(sample);
                a.select(FILE);
                a.deviceUi().editor.getText().append("constexpr int fixture = 42;\n// password = hidden\n");
                a.ai();
                var feed=(ChatFeed)field(a.feedbackPanel(),"feed");
                feed.user("hidden earlier turn");
                feed.user("请检查这次编辑。\nfixture@example.invalid");
                feed.step("hidden tool details");
                feed.finish("hidden failure [CX-SSE-112]",false,"");
                a.codePage();
                return null;
            });
            test.waitForIdleSync();
            open();
            preview();
            submit(status);
            check(!a.getFileStreamPath(sample.key()).exists(),"fixture became a named save");
        }finally{
            wire.release.countDown();
            main(()->{
                if(dialog!=null&&dialog.isShowing())dialog.dismiss();
                a.loadDraft(original);
                a.persist();
                a.finish();
                return null;
            });
        }
    }
    static void run(StudioAiChecks test,Bundle status)throws Exception{
        new FeedbackChecks(test).exercise(status);
    }
}
