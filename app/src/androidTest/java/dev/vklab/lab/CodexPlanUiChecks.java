package dev.vklab.lab;

import android.app.AlertDialog;
import android.os.Build;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.lang.reflect.Field;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioAiChecks.*;

/** A separate, signed-out test process. No sign-in, token exchange, provider
 * account, network connection, real project, or automatic approval. */
final class CodexPlanUiChecks {
    private static final String MODEL="gpt-6.3-astra",SOURCE="int main(){return 31415;}";
    private static final String DONE="已核对返回值 31415",CALL="call_offline_read";
    private static final String CATALOG="https://api.openai.com/v1/models";
    private static final String RESPONSES="https://api.openai.com/v1/responses";
    private static final String MARKER="private-fixture-"+UUID.randomUUID();
    private final StudioAiChecks test;
    private final StudioActivity a;
    private final CodexPanel panel;
    private final ApiChecks ui;
    private final Project source=new Project("PlanUi"+Long.toHexString(android.os.SystemClock.elapsedRealtimeNanos()),
        "cpp",Map.of(Project.ENTRY,SOURCE));
    private record Reply(String mime,String body,boolean hold){}
    private final Queue<Reply> replies=new ConcurrentLinkedQueue<>();
    private final List<ProviderContract.Mock> posts=new CopyOnWriteArrayList<>();
    private final AtomicInteger catalogs=new AtomicInteger(),unexpected=new AtomicInteger();

    private CodexPlanUiChecks(StudioAiChecks test,StudioActivity a)throws Exception{
        this.test=test;this.a=a;
        ui=new ApiChecks(test);
        ui.activity=a;
        ui.panel=panel=(CodexPanel)field(field(a,"assistant"),"codex");
    }
    private <T>T main(Callable<T> work)throws Exception{
        var task=new FutureTask<>(work);
        test.runOnMainSync(task);
        return task.get();
    }
    private static Field authField(String name)throws Exception{
        var f=ChatGptAuth.class.getDeclaredField(name);f.setAccessible(true);return f;
    }
    private static boolean emptyStore(StudioActivity a){
        for(String suffix:List.of("",".bak",".new"))
            if(new File(a.getNoBackupFilesDir(),"chatgpt.session"+suffix).exists())return false;
        return true;
    }
    static void run(StudioAiChecks test,StudioActivity a)throws Exception{
        var auth=new ChatGptAuth(a);
        check(BuildConfig.CODEX_ISOLATED&&DriverChecks.preview(a)&&"dev.vklab.lab.drivers.lab30".equals(a.getPackageName())
            &&"x86_64".equals(Build.SUPPORTED_ABIS[0])&&"x86_64".equals(System.getProperty("os.arch"))
            &&emptyStore(a)&&!auth.signedIn()&&!auth.kept()&&!auth.temporary()&&!ChatGptAuth.authorizing()
            &&!AiRequestService.available()&&ApiVendor.selected==null
            &&Arrays.stream(ApiVendor.values()).noneMatch(v->v.ready()||ApiKeyStorage.saved(a,v)),
            "requires empty signed-out lab30 x86_64 emulator");
        var fixture=new CodexPlanUiChecks(test,a);
        fixture.intercept();
        var memory=authField("memoryRecord");
        var lock=authField("STORE").get(null);
        var write=ChatGptAuth.class.getDeclaredMethod("write",JSONObject.class);
        write.setAccessible(true);
        var history=new AiHistory(a);
        boolean remember=history.enabled();
        // Use the normal scope validation and in-process storage branch only.
        // No refresh capability and no account record may exist on disk.
        synchronized(lock){
            check(memory.get(null)==null&&!auth.signedIn()&&!auth.kept()&&emptyStore(a),"unexpected session");
            memory.set(null,"{}");
        }
        try{
            synchronized(lock){
                write.invoke(auth,obj("subject","synthetic-plan-ui","scope","chatgpt.tokens.use.direct",
                    "access","not-a-token-offline","expires",System.currentTimeMillis()/1000+600));
                check(auth.temporary()&&auth.planGranted()&&emptyStore(a),"synthetic plan not memory-only");
            }
            history.enabled(false);
            fixture.exercise();
        }finally{
            try{
                test.runOnMainSync(()->a.operator.interrupt("测试结束"));
                history.enabled(remember);
            }finally{
                synchronized(lock){
                    memory.set(null,null);
                    authField("flags").setInt(null,0);
                    authField("masked").set(null,null);
                }
            }
            check(emptyStore(a)&&!auth.signedIn()&&!auth.temporary(),"fixture left a session");
        }
    }
    private void intercept()throws Exception{
        var model=obj("slug",MODEL,"display_name",MODEL,"visibility","list","supports_tools",true,
            "input_modalities",new JSONArray().put("text").put("image"),"default_reasoning_level","high");
        String catalog=obj("models",new JSONArray().put(model)).toString();
        // Only this instrumentation process lives for the duration of this exercise.
        // Never delegate http(s), including failed requests, to a platform handler.
        URL.setURLStreamHandlerFactory(protocol->!Set.of("http","https").contains(protocol)?null:new URLStreamHandler(){
            @Override protected URLConnection openConnection(URL url)throws IOException{
                if(CATALOG.equals(url.toExternalForm()))return new ProviderContract.Mock(url,catalog,false){
                    @Override public int getResponseCode(){
                        if(!"GET".equals(getRequestMethod()))unexpected.incrementAndGet();
                        catalogs.incrementAndGet();
                        return 200;
                    }
                };
                if(RESPONSES.equals(url.toExternalForm())){
                    var reply=replies.poll();
                    if(reply!=null){
                        var post=new ProviderContract.Mock(url,reply.body(),reply.hold()){
                            @Override public String getContentType(){return reply.mime();}
                            @Override public String getHeaderField(String key){
                                return "Content-Type".equalsIgnoreCase(key)?reply.mime():null;
                            }
                        };
                        posts.add(post);
                        return post;
                    }
                }
                unexpected.incrementAndGet();
                throw new IOException("unexpected synthetic request");
            }
        });
        check(new URL(CATALOG).openConnection() instanceof ProviderContract.Mock,"offline transport unavailable");
    }
    private void option(String label)throws Exception{
        main(()->{
            var window=(PopupWindow)field(field(panel,"menus"),"popup");
            var rows=(ViewGroup)((ViewGroup)window.getContentView()).getChildAt(0);
            for(int i=0;i<rows.getChildCount();i++){
                var row=rows.getChildAt(i);
                if(Objects.toString(row.getContentDescription(),"").startsWith(label+" · ")){
                    check(row.isEnabled()&&row.performClick(),"disabled plan option");
                    return null;
                }
            }
            throw new AssertionError("missing plan option");
        });
        test.waitForIdleSync();
    }
    private void select()throws Exception{
        main(()->{
            check(a.approvalMode()==Approval.MANUAL&&!a.operator.active()&&!a.getFileStreamPath(source.key()).exists(),
                "manual mode and fresh project required");
            a.loadDraft(source.copy());a.ai();return null;
        });
        test.waitForIdleSync();
        ui.click("builtinTab");option("OpenAI");option(a.getString(R.string.ui_chatgpt_sign_in));
        ui.click("modePicker");option("Agent · Codex");
        ui.click("modelPicker");
        test.awaitUi(()->{
            try{return field(panel,"popup") instanceof AlertDialog d&&d.isShowing()&&d.getListView()!=null;}
            catch(Exception error){throw new AssertionError(error);}
        },"ChatGPT model picker");
        main(()->{
            var rows=((AlertDialog)field(panel,"popup")).getListView();
            check(rows.getCount()==2&&a.getString(R.string.ui_auto_select).equals(rows.getItemAtPosition(0).toString())
                &&MODEL.equals(rows.getItemAtPosition(1).toString())&&rows.performItemClick(rows.getChildAt(0),0,
                rows.getItemIdAtPosition(0)),"automatic selection");
            return null;
        });
        test.waitForIdleSync();
        check(catalogs.get()==1&&posts.isEmpty(),"unexpected requests during selection");
    }
    private StudioOperator.ProviderTask send(Reply... script)throws Exception{
        check(replies.isEmpty()&&unexpected.get()==0,"leftover request");
        replies.addAll(Arrays.asList(script));
        return main(()->{
            var input=(EditText)field(panel,"input");
            input.setText(posts.isEmpty()?"发送测试消息":"读取当前 main.cpp，核对返回值。");
            var send=(View)field(panel,"send");
            check(panel.engine()==AgentDriver.Engine.CODEX&&ApiVendor.selected==null&&panel.manualApproval()
                &&ModelProvider.Selection.AUTO.equals(field(panel,"selection"))&&!a.operator.active()
                &&send.isShown()&&send.isEnabled()&&"SEND".equals(send.getTag().toString()),"send state");
            check(send.performClick()&&a.operator.active(),"plan send ignored");
            var task=(StudioOperator.ProviderTask)field(field(a.operator,"current"),"modelTask");
            check(field(task,"provider") instanceof ChatGptProvider&&field(task,"driver") instanceof CodexDriver,
                "wrong provider or driver");
            return task;
        });
    }
    private static String text(View view){
        if(view instanceof TextView value)return value.getText().toString();
        var result=new StringBuilder();
        if(view instanceof ViewGroup rows)for(int n=0;n<rows.getChildCount();n++)result.append(text(rows.getChildAt(n)));
        return result.toString();
    }
    private String feed()throws Exception{return main(()->text(((ChatFeed)field(panel,"feed")).view));}
    private void finish(StudioOperator.ProviderTask task,int expected,int count,String label)throws Exception{
        test.awaitUi(()->!a.operator.active(),"plan "+label);
        test.waitForIdleSync();
        var usage=task.totals();
        var driver=(CodexDriver)field(task,"driver");
        test.checkpoint("Plan "+label+" uid="+driver.workerUid()+" posts="+usage.posts()+" calls="+usage.tools());
        check(task.closed&&android.os.Process.isIsolatedUid(driver.workerUid())&&usage.posts()==count
            &&posts.size()==expected&&replies.isEmpty()&&unexpected.get()==0,"wrong request count or worker");
        check(main(()->a.current().sameContents(source)&&a.approvalMode()==Approval.MANUAL&&
            ModelProvider.Selection.AUTO.equals(field(panel,"selection"))&&panel.engine()==AgentDriver.Engine.CODEX),
            "late edit or changed settings");
        var visible=feed();
        check(!visible.contains(MARKER)&&!visible.contains("not-a-token-offline"),"private fixture text leaked");
    }
    private static JSONObject response(String id,JSONArray output){
        return obj("id",id,"object","response","model",MODEL,"output",output,"status","completed","store",false,
            "usage",obj("input_tokens",42,"output_tokens",8,"total_tokens",50));
    }
    private static JSONObject call(boolean write){
        return obj("type","function_call","call_id",CALL,"id","fc_fixture","name",write?"edit":"read",
            "arguments",(write?obj("path",Project.ENTRY,"old","return 31415;","text","return 7;"):
                obj("path",Project.ENTRY)).toString(),"status","completed");
    }
    private static String frame(JSONObject value){
        return "event: "+value.optString("type")+"\r\ndata: "+value+"\r\n\r\n";
    }
    private static String stream(JSONObject response)throws Exception{
        var body=new StringBuilder("\uFEFF\r\n\r\n: keepalive\r\nid: plan\r\nretry: 1500\r\n");
        body.append(frame(obj("type","response.created","response",obj("id",response.getString("id")))));
        var output=response.getJSONArray("output");
        for(int i=0;i<output.length();i++)body.append(frame(obj("type","response.output_item.done",
            "output_index",i,"item",output.get(i))));
        return body.append(frame(obj("type","response.completed","response",response))).toString();
    }
    private void reject(String mime,String body,String code)throws Exception{
        int prior=posts.size(),catalog=catalogs.get();
        String old=feed();
        var task=send(new Reply(mime,body,false));
        finish(task,prior+1,1,code);
        var visible=feed();
        check(task.totals().tools()==0&&task.totals().reports()==0&&catalogs.get()==catalog+1&&
            visible.contains(code)&&(!old.contains(code)||visible.lastIndexOf(code)>old.lastIndexOf(code)),
            "missing "+code+" or incomplete response executed");
    }
    private void exercise()throws Exception{
        var old=panel.engine();
        select();
        int version=a.getPackageManager().getPackageInfo(a.getPackageName(),0).versionCode;
        var hello=response("resp_hello",new JSONArray().put(obj("type","message","role","assistant",
            "id","msg_hello","phase","final_answer","status","completed",
            "content",new JSONArray().put(obj("type","output_text","text","已收到测试消息")))));
        var first=send(new Reply("text/plain; charset=utf-8",stream(hello),false));
        finish(first,1,1,"v"+version+" greeting");
        check(posts.get(0).sent.toString("UTF-8").contains("发送测试消息")&&first.totals().tools()==0,"greeting input");
        if(version==68){
            check(first.totals().reports()==0&&feed().contains("CX-SSE-101"),"baseline did not reproduce");
            test.checkpoint("PASS v68 reproduced CX-SSE-101 on a valid text/plain SSE greeting");
            restore(old);
            return;
        }
        check(version>=69&&first.totals().reports()==1&&feed().contains("已收到测试消息")&&
            !feed().contains("CX-SSE-101"),"greeting failed");
        var malicious=response("resp_edit",new JSONArray().put(call(true)));
        var stopped=send(new Reply("text/plain",stream(malicious),true));
        test.awaitUi(()->posts.size()>1||!a.operator.active(),"held plan post");
        check(posts.size()==2&&posts.get(1).entered.await(10,TimeUnit.SECONDS),"held post missing");
        ui.click("send");
        check(posts.get(1).gate.await(5,TimeUnit.SECONDS),"stop did not cancel request");
        finish(stopped,2,1,"stop");
        check(stopped.totals().tools()==0,"late tool after stop");
        var paused=send(new Reply("text/plain",stream(malicious),true));
        test.awaitUi(()->posts.size()>2||!a.operator.active(),"held plan on pause");
        check(posts.size()==3&&posts.get(2).entered.await(10,TimeUnit.SECONDS),"missing post before pause");
        test.runOnMainSync(panel::onPause);
        check(posts.get(2).gate.await(5,TimeUnit.SECONDS),"pause did not cancel plan request");
        finish(paused,3,1,"background cancellation");
        test.runOnMainSync(panel::onResume);
        check(paused.totals().tools()==0&&posts.size()==3,"late tool or automatic retry after pause");
        reject("text/html","<!doctype html><html>"+MARKER+"</html>","CX-BODY-102");
        reject("application/json",malicious.toString(),"CX-BODY-103");
        reject("application/json",obj("error",obj("message",MARKER)).toString(),"CX-BODY-104");
        reject(null,"","CX-BODY-101");
        reject("text/plain","unrecognized-"+MARKER,"CX-BODY-105");
        var error=obj("code","subscription_sharing_usage_unavailable","message",MARKER);
        reject(null,frame(obj("type","response.failed","response",obj("status","failed","error",error))),"CX-SSE-106");
        check(feed().contains("暂时无法确认 ChatGPT 账户或用量"),"plan error mapping");
        var read=response("resp_read",new JSONArray().put(obj("type","reasoning","id","rs_1","summary",new JSONArray(),
            "encrypted_content",MARKER)).put(call(false).put("namespace","functions")));
        read.getJSONObject("usage").remove("total_tokens");
        var done=response("resp_done",new JSONArray().put(obj("type","message","role","assistant","id","msg_1",
            "phase","final_answer","status","completed","content",new JSONArray().put(obj("type","output_text","text",DONE)))));
        int prior=posts.size(),catalog=catalogs.get();
        var task=send(new Reply("text/plain; charset=utf-8",stream(read),false),new Reply(null,stream(done),false));
        finish(task,prior+2,2,"plain + missing MIME");
        var usage=task.totals();
        check(catalogs.get()==catalog+1&&usage.tools()==1&&usage.reports()==2&&usage.input()==84&&usage.output()==16,
            "plan accounting");
        for(int i=prior;i<posts.size();i++){
            var post=posts.get(i);
            var body=new JSONObject(post.sent.toString("UTF-8"));
            var groups=body.getJSONArray("tools");
            var group=groups.getJSONObject(0);
            check("POST".equals(post.getRequestMethod())&&MODEL.equals(body.getString("model"))&&body.getBoolean("stream")
                &&!body.getBoolean("store")&&!body.has("client_metadata")&&!body.has("reasoning")
                &&groups.length()==1&&"namespace".equals(group.opt("type"))&&"functions".equals(group.opt("name"))
                &&group.getJSONArray("tools").length()>0,"public plan request");
        }
        var items=new JSONObject(posts.get(prior+1).sent.toString("UTF-8")).getJSONArray("input");
        int continuations=0,calls=0,results=0;
        for(int i=0;i<items.length();i++){
            var item=items.getJSONObject(i);
            if("reasoning".equals(item.opt("type"))&&MARKER.equals(item.opt("encrypted_content")))continuations++;
            if("function_call".equals(item.opt("type"))){
                check("functions".equals(item.opt("namespace"))&&CALL.equals(item.opt("call_id")),"plan call namespace");
                calls++;
            }
            if("function_call_output".equals(item.opt("type"))){
                var parts=item.optJSONArray("output");
                var result=new JSONObject(parts==null?item.getString("output"):parts.getJSONObject(0).getString("text"));
                check(CALL.equals(item.getString("call_id"))&&SOURCE.equals(result.getString("text")),"wrong readback");
                results++;
            }
        }
        String visible=feed();
        check(calls==1&&results==1&&continuations==1&&visible.contains(DONE)&&visible.contains("Agent · Codex · ChatGPT · "+MODEL),
            "missing tool output, continuation or receipt");
        restore(old);
        // Expire only the synthetic, memory-only session. No OAuth or account UI is involved.
        main(()->{
            var editor=(EditText)field(panel,"input");
            editor.setText("private draft");
            ((CompoundButton)field(panel,"code")).setChecked(true);
            var oldFeed=field(panel,"feed");
            var oldAttachments=field(panel,"screenshot");
            panel.onPause();
            var auth=new ChatGptAuth(a);
            check(auth.temporary()&&emptyStore(a)&&auth.deleteAccount(),"fixture cleanup");
            panel.onResume();
            check(field(panel,"input")!=editor&&((EditText)field(panel,"input")).length()==0
                &&!((CompoundButton)field(panel,"code")).isChecked()
                &&field(panel,"feed")!=oldFeed&&field(panel,"screenshot")!=oldAttachments
                &&field(panel,"draft")==null&&field(panel,"retry")==null,"stale session UI");
            return null;
        });
        test.checkpoint("PASS synthetic plan UI, native worker, cancellation, rejected non-streams, public Responses, read, receipt and session reset");
    }
    private void restore(AgentDriver.Engine old)throws Exception{
        if(old!=panel.engine()){ui.click("modePicker");option("Agent · "+old.title);}
        check(a.getSharedPreferences("agent_driver",0).edit().commit(),"flush restored driver");
    }
}
