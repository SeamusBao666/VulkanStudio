package dev.vklab.lab;

import android.app.*;
import android.content.*;
import android.os.*;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.security.cert.Certificate;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import javax.net.ssl.HttpsURLConnection;
import org.json.*;
import static dev.vklab.lab.StudioAiChecks.check;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Disposable offline AVD only. All HTTPS is intercepted in this instrumentation process. */
final class ConversationChecks {
    private final StudioAiChecks test;
    private final Context ctx;
    private final AiHistory history;
    private StudioActivity a;
    private CodexPanel panel;
    private volatile boolean connected=true;
    private final List<Mock> posts=new CopyOnWriteArrayList<>();

    ConversationChecks(StudioAiChecks test){
        this.test=test;
        ctx=test.getTargetContext();
        history=new AiHistory(ctx);
    }
    private static final class Mock extends HttpsURLConnection {
        final ByteArrayOutputStream data=new ByteArrayOutputStream();
        final CountDownLatch gate=new CountDownLatch(1);
        volatile boolean closed;
        Mock(URL url){super(url);}
        public void connect(){}
        public boolean usingProxy(){return false;}
        public void disconnect(){closed=true;gate.countDown();}
        public String getCipherSuite(){return "test";}
        public Certificate[] getLocalCertificates(){return null;}
        public Certificate[] getServerCertificates(){return null;}
        public OutputStream getOutputStream(){return data;}
        public int getResponseCode(){return 200;}
        public String getContentType(){return "text/event-stream";}
        JSONObject payload()throws Exception{
            return new JSONObject(new JSONObject(data.toString("UTF-8")).getJSONArray("input")
                .getJSONObject(0).getString("content"));
        }
        volatile boolean cut;
        static final String HEAD=": ping\n\ndata: {\"type\":\"response.in_progress\"}\n\n"+
            "data: {\"type\":\"response.output_text.delta\",\"delta\":\"local-\"}\n\n";
        public InputStream getInputStream()throws IOException{
            if(url.getPath().equals("/v1/models")){
                return new ByteArrayInputStream("{\"models\":[{\"slug\":\"codex-qa\",\"visibility\":\"list\"}]}".getBytes(UTF_8));
            }
            String end="data: {\"type\":\"response.output_text.delta\",\"delta\":\"answer-912\"}\n\n"+
                "data: {\"type\":\"response.completed\"}\n\n";
            if(data.toString("UTF-8").contains("qa-preview")){
                var source=Protocol.obj("path","main.cpp","source","int main(){return 0;}");
                var project=Protocol.obj("action","cpp","message","test preview","files",new JSONArray().put(source));
                var text=Protocol.obj("type","output_text","text",project.toString());
                var item=Protocol.obj("type","message","content",new JSONArray().put(text));
                var response=Protocol.obj("status","completed","output",new JSONArray().put(item));
                end="data: "+Protocol.obj("type","response.completed","response",response)+"\n\n";
            }
            var tail=new ByteArrayInputStream(end.getBytes(UTF_8));
            return new SequenceInputStream(new ByteArrayInputStream(HEAD.getBytes(UTF_8)),new InputStream(){
                private void waitForReply()throws IOException{
                    try{
                        if(!gate.await(240,TimeUnit.SECONDS)||closed||cut)throw new IOException("fixture offline");
                    }catch(InterruptedException e){throw new IOException(e);}
                }
                @Override public int read()throws IOException{waitForReply();return tail.read();}
                @Override public int read(byte[] b,int start,int len)throws IOException{
                    waitForReply();
                    return tail.read(b,start,len);
                }
            });
        }
    }
    private void await(String label,BooleanSupplier condition)throws Exception{
        boolean[] ok={false};
        for(int n=0;n<150;n++){
            test.runOnMainSync(()->ok[0]=condition.getAsBoolean());
            if(ok[0])return;
            Thread.sleep(80);
        }
        throw new AssertionError(label);
    }
    private void shell(String command)throws Exception{
        try(var in=new ParcelFileDescriptor.AutoCloseInputStream(test.getUiAutomation().executeShellCommand(command))){
            in.readAllBytes();
        }
    }
    private Object field(String name){
        try{return StudioAiChecks.field(panel,name);}
        catch(Exception e){throw new AssertionError(e);}
    }
    private void launch()throws Exception{
        a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        test.waitForIdleSync();
        panel=(CodexPanel)StudioAiChecks.field(StudioAiChecks.field(a,"assistant"),"codex");
    }
    private void click(String name){
        test.runOnMainSync(()->((TextView)field(name)).performClick());
    }
    private Mock send(String question)throws Exception{
        int count=posts.size();
        test.runOnMainSync(()->((EditText)field("input")).setText(question));
        click("send");
        await("send "+question,()->posts.size()==count+1&&posts.get(count).data.size()>0);
        return posts.get(count);
    }
    private void answer()throws Exception{
        await("visible answer",()->"local-answer-912".equals(field("lastSummary"))&&field("send")==null);
    }
    private void next(){
        test.runOnMainSync(()->{
            LinearLayout footer=(LinearLayout)field("footer");
            footer.getChildAt(footer.getChildCount()-1).performClick();
        });
    }
    private void screen(String name)throws Exception{
        test.waitForIdleSync();
        Thread.sleep(260);
        var image=test.getUiAutomation().takeScreenshot();
        try(var out=new FileOutputStream(new File(ctx.getCacheDir(),"chat-"+name+".png"))){
            image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);
        }
        image.recycle();
    }
    private void report(String text){
        Bundle b=new Bundle();b.putString("conversation",text);test.sendStatus(6,b);
    }
    private void dialog(String title,int button)throws Exception{
        await(title,()->field("popup") instanceof AlertDialog d&&d.isShowing()&&d.getButton(button)!=null&&
            d.getButton(button).getText().toString().equals(title));
        test.runOnMainSync(()->((AlertDialog)field("popup")).getButton(button).performClick());
        test.waitForIdleSync();
    }

    private void workspaceChecks()throws Exception{
        Mock previous=send("previous project question");
        test.runOnMainSync(()->{
            a.example("ondevice/hello","Other QA","");
            a.ai();
            check(((EditText)field("input")).length()==0,"foreign prompt copied to editor");
        });
        previous.gate.countDown();
        answer();
        test.press("当前工程提问");
        Mock preview=send("qa-preview");
        check(!preview.payload().has("历史问答"),"foreign history attached");
        var ui=(StudioUi)StudioAiChecks.field(a,"ui");
        test.runOnMainSync(()->{
            a.codePage();
            ui.editor.append("\n// changed since submit");
            a.ai();
        });
        preview.gate.countDown();
        await("visible preview",()->field("draft")!=null&&field("send")==null);
        test.press("继续修改");
        Mock followup=send("qa-preview again");
        check(followup.payload().getString("工程上下文").contains("int main(){return 0;}"),"missing preview source");
        followup.gate.countDown();
        await("second preview",()->field("draft")!=null&&field("send")==null);
        test.press("应用到编辑器");
        dialog("取消",AlertDialog.BUTTON_NEGATIVE);
        test.runOnMainSync(()->check(a.current().source().contains("changed since submit"),"overwrote local edit"));
        report("PASS · cross-project prompt isolation, preview follow-up preserves the original revision and confirmation");
    }
    // No secure lock on this AVD. Exercise the storage format with throwaway data and
    // a local test key, independently of the system prompt and production Keystore alias.
    private void sessionStorage()throws Exception{
        check(ctx.checkSelfPermission(android.Manifest.permission.USE_BIOMETRIC)
            ==android.content.pm.PackageManager.PERMISSION_GRANTED,"system authentication permission");
        var auth=new ChatGptAuth(ctx);
        test.fixtureLogin(ctx,false);
        boolean[] accepted={true};
        test.runOnMainSync(()->auth.authenticate(a,ok->accepted[0]=ok));
        check(!accepted[0]&&!auth.kept()&&auth.prepareForExecution()&&auth.temporary(),"no-lock fallback");
        var key=javax.crypto.KeyGenerator.getInstance("AES").generateKey();
        var wrap=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
        wrap.init(javax.crypto.Cipher.ENCRYPT_MODE,key);
        var finish=SessionLock.class.getDeclaredMethod("finish",javax.crypto.Cipher.class,byte[].class);
        finish.setAccessible(true);
        var activate=ChatGptAuth.class.getDeclaredMethod("activate",SessionLock.class,byte[].class);
        activate.setAccessible(true);
        activate.invoke(auth,finish.invoke(null,wrap,null),null);
        check(auth.kept()&&!auth.temporary()&&auth.prepareForExecution(),"protected execution");
        var write=ChatGptAuth.class.getDeclaredMethod("write",JSONObject.class);
        write.setAccessible(true);
        write.invoke(auth,new JSONObject().put("subject","qa-only").put("access","test-rotated-protected")
            .put("scope","chatgpt.tokens.use.direct").put("expires",System.currentTimeMillis()/1000+600));
        byte[] data=java.nio.file.Files.readAllBytes(new File(ctx.getNoBackupFilesDir(),"chatgpt.session").toPath());
        check(data[0]==2&&!new String(data,UTF_8).contains("test-rotated-protected"),"protected storage");
        for(String name:List.of("sessionLock","memoryRecord","masked","flags")){
            var f=ChatGptAuth.class.getDeclaredField(name);
            f.setAccessible(true);f.set(null,name.equals("flags")?-1:null);
        }
        check(auth.locked()&&!auth.planGranted()&&auth.prepareForExecution(),"requires local unlock");
        try{auth.accessToken();throw new AssertionError("access while locked");}catch(IOException expected){}
        var unwrap=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
        unwrap.init(javax.crypto.Cipher.DECRYPT_MODE,key,new javax.crypto.spec.GCMParameterSpec(128,data,2,12));
        activate.invoke(auth,finish.invoke(null,unwrap,data),data);
        check(!auth.locked()&&auth.planGranted()&&"test-rotated-protected".equals(auth.accessToken()),"restore after rotation");
        auth.deleteAccount();
        check(!auth.signedIn()&&!auth.kept(),"remove protected record");
        report("PASS · no secure lock fallback, simulated storage/rotation/locked restart/restore/logout, no real prompt");
    }
    void run(boolean slow)throws Exception{
        check(!ctx.getSystemService(KeyguardManager.class).isDeviceSecure()&&
            "x86_64".equals(Build.SUPPORTED_ABIS[0])&&history.list().isEmpty()&&!history.hasReply()&&
            !new ChatGptAuth(ctx).signedIn(),"needs unsigned empty offline test AVD");
        URL.setURLStreamHandlerFactory(protocol->!"https".equals(protocol)?null:new URLStreamHandler(){
            protected URLConnection openConnection(URL url)throws IOException{
                if(!"api.openai.com".equals(url.getHost())||
                    !List.of("/v1/models","/v1/responses").contains(url.getPath()))throw new IOException("unexpected URL");
                var connection=new Mock(url);
                if(url.getPath().endsWith("/responses"))posts.add(connection);
                return connection;
            }
        });
        var network=AiRequestService.class.getDeclaredField("online");
        network.setAccessible(true);
        Object real=network.get(null);
        network.set(null,(java.util.function.Predicate<Context>)ignored->connected);
        launch();
        var prefs=a.getPreferences(0);
        boolean external=prefs.getBoolean("external-ai",false);
        boolean remember=history.enabled();
        try{
            prefs.edit().putBoolean("external-ai",false).apply();
            history.enabled(true);
            sessionStorage();
            test.fixtureLogin(ctx,false);
            test.runOnMainSync(()->{
                a.example("ondevice/hello","QA chat","");
                a.ai();
            });
            screen("compose");
            click("code");
            connected=false;
            test.runOnMainSync(()->((EditText)field("input")).setText("local-question-751"));
            click("send");
            await("offline queue",()->((TextView)field("transferTitle")).getText().toString().contains("等待联网"));
            check(posts.isEmpty(),"sent offline");
            screen("offline");
            connected=true;
            await("one upload",()->posts.size()==1&&posts.get(0).data.size()>0);
            Mock first=posts.get(0);
            await("partial text",()->((TextView)field("transferNote")).getText().toString().contains("6 个字符"));
            String amount=Mock.HEAD.getBytes(UTF_8).length+" B";
            check(((TextView)field("transferDetail")).getText().toString().contains(amount),"body bytes");
            screen("progress");
            connected=false;
            await("preserve original socket",()->((TextView)field("transferNote")).getText().toString().contains("原连接"));
            check(!first.closed&&posts.size()==1,"network change canceled or duplicated POST");
            screen("network-loss");
            connected=true;
            report("PASS · offline wait, single submit, exact bytes and text count, live stream kept on signal loss");
            check(first.payload().getString("工程上下文").contains("\n当前工程\n"),"missing explicitly selected source");
            check(!first.payload().has("历史问答"),"fresh chat");
            String[] scope={""};
            test.runOnMainSync(()->scope[0]=a.current().key());
            String id=history.selected(scope[0]);
            shell("input keyevent KEYCODE_HOME");
            await("Home",()->!a.foreground());
            shell("input keyevent KEYCODE_SLEEP");
            await("screen off",()->!ctx.getSystemService(PowerManager.class).isInteractive());
            report("Home + screen off, waiting for local response");
            Thread.sleep(slow?93000:1100);
            check(!first.closed&&AiRequestService.busy(),"screen off canceled turn");
            shell("input keyevent KEYCODE_WAKEUP");
            shell("wm dismiss-keyguard");
            test.runOnMainSync(a::finishAndRemoveTask);
            await("task removed",a::isDestroyed);
            report("task removed, foreground transfer still running");
            Thread.sleep(slow?93000:1000);
            check(!first.closed&&AiRequestService.busy(),"task removal canceled turn");
            launch();
            await("reattach",()->panel.busy()&&"local-question-751".contentEquals(((EditText)field("input")).getText()));
            screen("waiting");
            check(((TextView)field("policy")).getText().toString().contains("工程代码"),"reattached attachment summary");
            check(posts.size()==1,"duplicate POST after relaunch");
            shell("input keyevent KEYCODE_HOME");
            await("Home again",()->!a.foreground());
            first.gate.countDown();
            await("background completion",()->!AiRequestService.busy()&&history.hasReply());
            test.runOnMainSync(()->a.startActivity(new Intent(a,StudioActivity.class)));
            answer();
            screen("answer");
            check(history.turns(id).length()==1,"lost history");
            byte[] record=java.nio.file.Files.readAllBytes(new File(ctx.getNoBackupFilesDir(),"ai-history/"+id).toPath());
            check(!new String(record,UTF_8).contains("local-question-751"),"plaintext history");
            report("PASS · locked, removed task, relaunched without resend, background completion, encrypted history");
            next();
            Mock second=send("second question");
            check(!second.payload().getString("工程上下文").contains("\n当前工程\n"),"unselected source sent again");
            var rows=second.payload().getJSONArray("历史问答");
            check(rows.length()==1&&rows.getJSONObject(0).length()==2&&rows.getJSONObject(0).getString("user").equals("local-question-751")&&
                rows.getJSONObject(0).getString("assistant").equals("local-answer-912"),"context");
            second.gate.countDown();
            answer();
            next();
            Mock third=send("third question");
            JSONObject payload=third.payload();
            rows=payload.getJSONArray("历史问答");
            check(rows.length()==2&&rows.getJSONObject(0).getString("user").equals("local-question-751")&&
                rows.getJSONObject(1).getString("user").equals("second question")&&
                rows.getJSONObject(1).getString("assistant").equals("local-answer-912")&&
                !payload.getString("工程上下文").contains("\n当前工程\n"),"repeated follow-up order");
            third.gate.countDown();
            answer();
            check(AiHistory.recent(rows,rows.getJSONObject(1).toString().length()+1).toString()
                .equals(new JSONArray().put(rows.getJSONObject(1)).toString()),"keep the newest complete pair");
            var longAnswer=new JSONObject().put("user","recent").put("assistant","x".repeat(40000));
            rows.put(longAnswer);
            var limited=AiHistory.recent(rows,32000);
            check(limited.length()==1&&limited.toString().length()<=32002&&
                limited.getJSONObject(0).getString("user").equals("recent")&&
                limited.getJSONObject(0).getString("assistant").endsWith("（已截短）")&&
                longAnswer.getString("assistant").length()==40000&&AiHistory.recent(rows,0).length()==0,
                "only shorten the copy sent to the model");
            report("PASS · two ordered pairs on third turn, newest first when fitting budget, long replies clipped only in request");
            click("remember");
            next();
            Mock off=send("no-history");
            check(!off.payload().has("历史问答"),"sent disabled history");
            off.gate.countDown();
            answer();
            check(history.turns(id).length()==3&&!history.hasReply(),"saved disabled history");
            click("remember");
            click("newButton");
            Mock canceled=send("cancel");
            check(!canceled.payload().has("历史问答"),"new chat inherited history");
            click("cancel");
            await("explicit disconnect",()->canceled.closed&&!AiRequestService.busy());
            check(history.list().size()==1,"canceled turn saved");
            click("historyButton");
            await("history list",()->field("popup") instanceof AlertDialog d&&d.isShowing()&&d.getListView()!=null);
            screen("history");
            test.runOnMainSync(()->{
                var list=((AlertDialog)field("popup")).getListView();
                list.performItemClick(list.getChildAt(0),0,list.getItemIdAtPosition(0));
            });
            dialog("继续对话",AlertDialog.BUTTON_POSITIVE);
            await("selection",()->history.selected(scope[0]).equals(id));
            click("historyButton");
            dialog("清空全部历史",AlertDialog.BUTTON_NEUTRAL);
            dialog("取消",AlertDialog.BUTTON_NEGATIVE);
            check(history.list().size()==1,"cancel clear");
            click("historyButton");
            dialog("清空全部历史",AlertDialog.BUTTON_NEUTRAL);
            dialog("确认清空",AlertDialog.BUTTON_POSITIVE);
            await("clear",()->!panel.busy());
            check(history.list().isEmpty()&&history.selected(scope[0]).isEmpty()&&
                new ChatGptAuth(ctx).signedIn(),"clear history only");
            Mock clean=send("clean");
            check(!clean.payload().has("历史问答"),"sent deleted history");
            click("cancel");
            await("final disconnect",()->clean.closed&&!panel.busy());
            check(posts.size()==6,"unexpected POST");
            report("PASS · carry only text after attaching source, opt out, new thread, explicit cancellation, clear cancel/confirm, no stale context");
            String old=history.begin(scope[0]);
            history.append(old,"removed","one");
            history.select(scope[0],"");
            String other=history.begin(scope[0]);
            history.append(other,"retained","two");
            history.delete(old);
            check(history.list().size()==1&&history.turns(old).length()==0&&history.turns(other).length()==1&&
                history.selected(scope[0]).equals(other),"single conversation deletion");
            report("PASS · deleting one conversation preserves another");
            AiRequestService.DISK.submit(()->true).get();
            check(!history.hasReply(),"cancel left a pending transfer");
            connected=false;
            click("send");
            await("offline before cancellation",()->AiRequestService.busy()&&AiRequestService.status().title().contains("等待联网"));
            click("cancel");
            connected=true;
            AiRequestService.DISK.submit(()->true).get();
            check(!history.hasReply()&&posts.size()==6,"offline cancellation");
            Mock lost=send("recover interrupted question");
            await("partial data before loss",()->AiRequestService.status().note().contains("6 个字符"));
            shell("input keyevent KEYCODE_HOME");
            await("background before cut",()->!a.foreground());
            lost.cut=true;
            lost.gate.countDown();
            await("wait for terminal failure",()->!AiRequestService.busy());
            AiRequestService.DISK.submit(()->true).get();
            var snapshot=history.loadReply();
            check(snapshot.getString("checkpoint").contains(amount)&&!snapshot.toString().contains("local-")&&
                !snapshot.has("project")&&history.turns(other).length()==1,"no partial result in saved work");
            test.runOnMainSync(a::finishAndRemoveTask);
            await("remove for recovery",a::isDestroyed);
            // Simulate losing all in-memory job/reply state and signing into the same synthetic account.
            for(String key:List.of("ready","checkedDisk")){
                var f=AiRequestService.class.getDeclaredField(key);
                f.setAccessible(true);f.set(null,key.equals("ready")?null:false);
            }
            new ChatGptAuth(ctx).deleteAccount();
            test.fixtureLogin(ctx,false);
            launch();
            await("show saved interruption",()->((TextView)field("progress")).getText().toString().contains("未自动重发"));
            screen("interrupted");
            boolean[] shown={false};
            test.runOnMainSync(()->{
                var warning=(TextView)field("progress");
                android.graphics.Rect visible=new android.graphics.Rect();
                shown[0]=warning.getLocalVisibleRect(visible)&&visible.height()==warning.getHeight();
            });
            check(shown[0],"interruption obscured");
            check(posts.size()==7&&"recover interrupted question".contentEquals(((EditText)field("input")).getText()),"restored prompt or replay");
            report("PASS · cancel offline, cut stream, restore local status and question after simulated sign-in, no POST replay");
            workspaceChecks();
        }finally{
            network.set(null,real);
            shell("input keyevent KEYCODE_WAKEUP");
            shell("wm dismiss-keyguard");
            test.runOnMainSync(AiRequestService::cancel);
            AiRequestService.DISK.submit(()->{history.clear();return true;}).get();
            if(new ChatGptAuth(ctx).signedIn())new ChatGptAuth(ctx).deleteAccount();
            prefs.edit().putBoolean("external-ai",external).apply();
            history.enabled(remember);
        }
    }
}
