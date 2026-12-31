package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.view.*;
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
    static void openMenu(StudioAiChecks test,StudioActivity a)throws Exception{
        test.awaitUi(()->a.hasWindowFocus()&&a.deviceUi().bridge.isShown(),"feedback entry");
        test.waitForUiFrame();
        test.tapView(a.deviceUi().bridge);
        View[] target={null};
        test.awaitUi(()->{
            var menu=a.controls.focusedWindow();
            if(menu==null||a.hasWindowFocus()||!menu.hasWindowFocus())return false;
            var views=new ArrayList<View>();
            var title=a.getString(R.string.feedback_title);
            menu.findViewsWithText(views,title,View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
            for(var view:views)if(title.contentEquals(view.getContentDescription())&&view.isClickable()&&view.isEnabled()){
                if(view.getWidth()==0)return false;
                var rect=new Rect();
                if(!view.getLocalVisibleRect(rect)||rect.height()!=view.getHeight()){
                    view.requestRectangleOnScreen(new Rect(0,0,view.getWidth(),view.getHeight()),true);
                    return false;
                }
                target[0]=view;return true;
            }
            return false;
        },"feedback card");
        test.tapView(target[0]);
        test.waitForUiFrame();
    }
    private void open(boolean narrow)throws Exception{
        test.checkpoint("feedback card and private form");
        openMenu(test,a);
        main(()->{
            panel=field(a,"feedback");
            dialog=(AlertDialog)field(panel,"dialog");
            message=(TextView)field(panel,"status");
            var factory=panel.getClass().getDeclaredField("clients");
            factory.setAccessible(true);
            factory.set(panel,clients);
            var window=dialog.getWindow();
            if(narrow)window.setLayout(Math.min(a.deviceUi().dp(340),window.getDecorView().getWidth()),ViewGroup.LayoutParams.WRAP_CONTENT);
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
        test.awaitUi(()->message.isShown()&&message.getText().toString().contains(ID)
            &&!CaptureChecks.protectedWindow(dialog.getWindow()),"receipt still protected");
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
    private void tap(View view)throws Exception{
        // The preview changes both the dialog height and its button row. Wait for
        // their actual screen positions to settle before dispatching a touch.
        int[] last={Integer.MIN_VALUE,Integer.MIN_VALUE,0};
        test.awaitUi(()->{
            int[] xy=new int[2];
            view.getLocationOnScreen(xy);
            boolean visible=view.isShown()&&view.isEnabled()&&view.hasWindowFocus()&&!view.isLayoutRequested()
                &&view.getGlobalVisibleRect(new Rect());
            last[2]=visible&&last[0]==xy[0]&&last[1]==xy[1]?last[2]+1:0;
            last[0]=xy[0];last[1]=xy[1];
            return last[2]>=3;
        },"stable feedback touch target");
        test.tapView(view);
        test.waitForUiFrame();
    }
    private boolean keyboard(EditText input){
        var insets=input.getRootWindowInsets();
        return insets!=null&&insets.isVisible(WindowInsets.Type.ime());
    }
    private void typed(EditText input,String expected,String stage)throws Exception{
        // Input events can finish dispatch before the IME updates the editable.
        for(int n=0;n<40;n++){
            if(main(()->expected.contentEquals(input.getText())))return;
            Thread.sleep(50);
        }
        test.checkpoint(main(()->stage+" length="+input.length()+" focus="+input.hasFocus()
            +" active="+keyboard(input)+" type="+input.getInputType()+" windowFocus="+input.hasWindowFocus()
            +" secondField="+((EditText)field(panel,"steps")).length()));
        throw new AssertionError(stage);
    }
    private String type(EditText input,String name,String keys)throws Exception{
        tap(input);
        test.awaitUi(()->input.hasFocus()&&input.hasWindowFocus(),"feedback field focus");
        int flags=dialog.getWindow().getAttributes().flags;
        boolean blocked=(flags&(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM|
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE))!=0;
        test.checkpoint(name+" focus=true blockedIME="+blocked+" secure="+
            ((flags&WindowManager.LayoutParams.FLAG_SECURE)!=0)+" dp="+a.getResources().getConfiguration().screenWidthDp);
        check(!blocked&&CaptureChecks.protectedWindow(dialog.getWindow())==name.equals("steps"),"IME or privacy flags");
        int[] stable={0,-1};
        test.awaitUi(()->{
            var height=input.getRootView().getHeight();
            stable[0]=keyboard(input)&&height==stable[1]?stable[0]+1:0;
            stable[1]=height;
            return stable[0]>=3&&input.isShown()&&input.isFocusableInTouchMode()&&input.isEnabled()
            &&input.onCheckIsTextEditor()&&(input.getInputType()&android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE)!=0
            &&a.getSystemService(android.view.inputmethod.InputMethodManager.class).isActive(input);
        },"active soft keyboard");
        test.checkpoint(main(()->name+" windowFocus="+input.hasWindowFocus()+" active="+input.hasFocus()
            +" insets="+input.getRootWindowInsets().getInsets(WindowInsets.Type.ime()).bottom));
        // Gboard may compose the hardware keys as Pinyin. Commit the candidate before
        // comparing the exact text, then use an unambiguous digit to test deletion.
        test.sendStringSync(keys);
        test.sendKeyDownUpSync(KeyEvent.KEYCODE_SPACE);
        for(int n=0;n<50&&main(()->input.length()==0);n++)Thread.sleep(50);
        test.waitForIdleSync();
        String word=main(()->input.getText().toString());
        test.checkpoint(name+" committed length="+word.length());
        check(word.codePoints().anyMatch(Character::isLetter),"IME did not commit text");
        check(CaptureChecks.protectedWindow(dialog.getWindow()),"feedback draft not protected");
        test.checkpoint(name+" letters committed, CJK="+word.codePoints().anyMatch(c->Character.UnicodeScript.of(c)==Character.UnicodeScript.HAN));
        test.sendStringSync("7");
        typed(input,word+"7","first");
        test.sendKeyDownUpSync(KeyEvent.KEYCODE_DEL);
        typed(input,word,"delete");
        test.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER);
        typed(input,word+"\n","newline");
        test.sendStringSync("42");
        String expected=word+"\n42";
        typed(input,expected,"second");
        test.waitForIdleSync();
        test.checkpoint(main(()->name+" length="+input.length()+" match="+expected.contentEquals(input.getText())
            +" lines="+input.getLineCount()+" keyboard="+keyboard(input)+" visible="+input.getGlobalVisibleRect(new Rect())));
        check(main(()->expected.contentEquals(input.getText())&&input.getLineCount()>=2&&keyboard(input)
            &&input.getGlobalVisibleRect(new Rect())),"multiline keyboard input");
        // A composing keyboard may consume Back itself. Ask Android to hide this
        // window's IME, and wait for the inset animation before tapping Preview.
        main(()->{input.getWindowInsetsController().hide(WindowInsets.Type.ime());return null;});
        test.awaitUi(()->dialog.isShowing()&&!keyboard(input)&&expected.contentEquals(input.getText()),"retained after keyboard hide");
        test.waitForIdleSync();
        test.checkpoint(name+" soft IME active, typed, deleted, newline, hide and retain");
        return expected;
    }
    static void ime(StudioAiChecks test,Bundle status)throws Exception{
        new FeedbackChecks(test).ime(status);
    }
    private void ime(Bundle status)throws Exception{
        var ctx=test.getTargetContext();
        check(Set.of("dev.vklab.lab.drivers.lab30","dev.vklab.lab.feedback").contains(ctx.getPackageName())
            &&"x86_64".equals(Build.SUPPORTED_ABIS[0])&&Set.of("ranchu","goldfish").contains(Build.HARDWARE)
            &&!new ChatGptAuth(ctx).signedIn()&&Arrays.stream(ApiVendor.values()).noneMatch(v->v.ready()||ApiKeyStorage.saved(ctx,v)),
            "signed-out test AVD only");
        a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            test.awaitUi(()->a.foreground()&&a.hasWindowFocus(),"foreground");
            open(false);
            var description=(EditText)field(panel,"description");
            var steps=(EditText)field(panel,"steps");
            main(()->{
                privacy();
                for(String name:List.of("state","source","context","frame"))
                    check(!((CheckBox)field(panel,name)).isChecked(),"attachment not off");
                return null;
            });
            var text=type(description,"description","nihao");
            tap(dialog.getButton(AlertDialog.BUTTON_POSITIVE));
            check(new JSONObject(new String(body(),UTF_8)).getString("steps").isEmpty(),"optional steps");
            tap(dialog.getButton(AlertDialog.BUTTON_NEGATIVE));
            test.awaitUi(()->steps.isAttachedToWindow()&&steps.isShown(),"returned from preview");
            test.checkpoint("back from optional-steps preview");
            var how=type(steps,"steps","ceshi");
            tap(dialog.getButton(AlertDialog.BUTTON_POSITIVE));
            check(CaptureChecks.protectedWindow(dialog.getWindow()),"feedback preview not protected");
            var report=new JSONObject(new String(body(),UTF_8));
            check(report.length()==5&&text.equals(report.getString("description"))
                &&how.equals(report.getString("steps")),"preview");
            check(!((CheckBox)field(panel,"confirm")).isChecked()&&!dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled()
                &&wire.health==0&&wire.posts==0,"unconfirmed");
            status.putString("feedback-ime","PASS · both editors, optional steps, preview text, no consent or requests");
        }finally{
            main(()->{if(dialog!=null)dialog.dismiss();a.finish();return null;});
        }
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
        var approval=main(()->a.approvalMode());
        Project original=main(()->{
            check(!a.operator.active()&&!AiRequestService.available()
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
            open(true);
            preview();
            submit(status);
            check(main(()->a.approvalMode()==approval),"feedback changed the approval setting");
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
