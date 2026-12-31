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
    private final List<Mock> posts=new CopyOnWriteArrayList<>();

    ConversationChecks(StudioAiChecks test){
        this.test=test;
        ctx=test.getTargetContext();
        history=new AiHistory(ctx);
    }
    static void requirePlanFixture(Context context,AiHistory history)throws Exception{
        check(BuildConfig.CHATGPT_PLAN&&"dev.vklab.lab.drivers.lab30".equals(context.getPackageName())&&
            "x86_64".equals(Build.SUPPORTED_ABIS[0])&&"x86_64".equals(System.getProperty("os.arch"))&&
            !context.getSystemService(KeyguardManager.class).isDeviceSecure(),
            "requires the disposable x86_64 plan test AVD without a secure lock");
        var storage=context.getNoBackupFilesDir();
        for(String suffix:List.of("",".bak",".new")){
            for(String name:List.of("chatgpt.session","chatgpt.history-owner"))
                check(!new File(storage,name+suffix).exists(),"existing login record");
            for(var v:ApiVendor.values())check(!v.ready()&&
                !new File(storage,"api-"+v.name()+".sealed"+suffix).exists(),"existing API account");
        }
        var auth=new ChatGptAuth(context);
        check(!auth.signedIn()&&!auth.temporary()&&!auth.kept()&&!ChatGptAuth.authorizing()&&
            !AiRequestService.available()&&ApiVendor.selected==null,"requires a signed-out AVD");
        File[] chats=storage.listFiles((p,n)->n.equals("ai-history")||n.startsWith("ai-history-CHATGPT-"));
        check(chats!=null&&history.list().isEmpty()&&!history.hasReply(),"unavailable conversation store");
        for(var dir:chats){
            String[] files=dir.list();
            check(files!=null&&files.length==0,"requires an empty ChatGPT history");
        }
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
        JSONArray items()throws Exception{return new JSONObject(data.toString("UTF-8")).getJSONArray("input");}
        List<String> messages(String role)throws Exception{
            var messages=new ArrayList<String>();
            var rows=items();
            for(int i=0;i<rows.length();i++){
                var item=rows.getJSONObject(i);
                if(role.equals(item.opt("role"))){
                    var parts=item.getJSONArray("content");
                    for(int n=0;n<parts.length();n++){
                        var part=parts.getJSONObject(n);
                        if(part.has("text"))messages.add(part.getString("text"));
                    }
                }
            }
            return messages;
        }
        JSONObject payload()throws Exception{return new JSONObject(messages("user").get(0));}
        List<JSONObject> results()throws Exception{
            var results=new ArrayList<JSONObject>();
            var rows=items();
            for(int i=0;i<rows.length();i++){
                var item=rows.getJSONObject(i);
                if("function_call_output".equals(item.optString("type"))){
                    check(item.getString("call_id").equals("turn-"+results.size()),"tool call id");
                    results.add(new JSONObject(item.getString("output")));
                }
            }
            return results;
        }
        static String completed(JSONObject command,int step)throws Exception{
            String name=(String)command.remove("action");
            var out="done".equals(name)?
                Protocol.obj("type","message","role","assistant","phase","final_answer","status","completed","content",
                    new JSONArray().put(Protocol.obj("type","output_text","text",command.getString("message")))):
                Protocol.obj("type","function_call","namespace","studio","name",name,"arguments",command.toString(),
                    "id","fc_"+step,"call_id","turn-"+step,"status","completed");
            return "data: "+Protocol.obj("type","response.completed","response",Protocol.obj("status","completed",
                "output",new JSONArray().put(out),"usage",
                Protocol.obj("input_tokens",100,"output_tokens",15,"input_tokens_details",Protocol.obj("cached_tokens",25))))+"\n\n";
        }
        volatile boolean hold;
        public InputStream getInputStream()throws IOException{
            if(url.getPath().equals("/v1/models")){
                return new ByteArrayInputStream("{\"models\":[{\"slug\":\"codex-qa\",\"visibility\":\"list\"}]}".getBytes(UTF_8));
            }
            try{
                var wire=new JSONObject(data.toString("UTF-8"));
                if(wire.has("approval")||wire.has("require_approval")||wire.has("nativeApproval"))throw new IOException("unexpected approval field");
                JSONObject packet=payload();
                int step=results().size();
                if(packet.getString("task").equals("quota after edit")&&step>0){
                    hold=true;
                    gate.await(10,TimeUnit.SECONDS);
                    String failed="data: "+Protocol.obj("type","response.failed","response",Protocol.obj("error",
                        Protocol.obj("code","subscription_sharing_usage_limit_exceeded")))+"\n\n";
                    return new ByteArrayInputStream(failed.getBytes(UTF_8));
                }
                JSONObject command=switch(packet.getString("task")){
                    case "quota after edit" -> Protocol.obj("action","write","path","main.cpp","text","int main(){}\n");
                    case "compile together" -> step==0?
                        Protocol.obj("action","write","path","main.cpp","text","int main(){return 0;}","then","run","capture",0):
                        Protocol.obj("action","done","message","combined");
                    case "在控制台打印一行文字，运行并检查结果" -> switch(step){
                        case 0 -> Protocol.obj("action","write","path","main.cpp","text",
                            "#include <cstdio>\nint main(){puts(\"operator live\");}\n");
                        case 1 -> Protocol.obj("action","run");
                        case 2 -> Protocol.obj("action","done","message",
                            results().get(1)
                                .getString("log").contains("operator live")?"已运行，控制台输出了 operator live。":"missing output");
                        default -> throw new IOException("unexpected step");
                    };
                    case "follow-up" -> Protocol.obj("action","done","message","follow-up verified");
                    case "先问我想要什么颜色" -> step==0?
                        Protocol.obj("action","ask_user","message","想把盒子换成什么颜色？","option1","暖橙色","option2","浅蓝色"):
                        Protocol.obj("action","done","message","已收到你的回答。");
                    case "检查一下刚才的代码" -> {
                        if(messages("user").size()==1){
                            String start="data: "+Protocol.obj("type","response.output_text.delta","delta","正在检查\n主文件")+"\n\n";
                            String rest=completed(Protocol.obj("action","write","path","main.cpp","text","stale"),step);
                            yield Protocol.obj("fixtureStart",start,"fixtureRest",rest);
                        }
                        if(step==0)yield Protocol.obj("action","read","message","已收到补充，检查最新文件。","path","main.cpp");
                        yield Protocol.obj("action","done","message","已保留你的修改");
                    }
                    case "hold" -> {
                        hold=true;
                        gate.await(30,TimeUnit.SECONDS);
                        yield Protocol.obj("action","write","path","main.cpp","text","late write");
                    }
                    default -> throw new IOException("unexpected task");
                };
                if(command.has("fixtureStart")){
                    var first=new ByteArrayInputStream(command.getString("fixtureStart").getBytes(UTF_8));
                    var last=new ByteArrayInputStream(command.getString("fixtureRest").getBytes(UTF_8)){
                        @Override public int read(byte[] bytes,int offset,int len){
                            hold=true;
                            try{gate.await(30,TimeUnit.SECONDS);}catch(InterruptedException ignored){}
                            return super.read(bytes,offset,len);
                        }
                    };
                    return new SequenceInputStream(first,last);
                }
                String stream=completed(command,step);
                return new ByteArrayInputStream(stream.getBytes(UTF_8));
            }catch(Exception e){throw new IOException("fixture",e);}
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
    private boolean contains(String text){
        var views=new ArrayList<android.view.View>();
        ((ChatFeed)field("feed")).view.findViewsWithText(views,text,android.view.View.FIND_VIEWS_WITH_TEXT);
        return !views.isEmpty();
    }
    private void send(String prompt)throws Exception{
        test.runOnMainSync(()->((EditText)field("input")).setText(prompt));
        click("send");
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
        requirePlanFixture(ctx,history);
        URL.setURLStreamHandlerFactory(protocol->!Set.of("http","https").contains(protocol)?null:new URLStreamHandler(){
            protected URLConnection openConnection(URL url)throws IOException{
                if(!Set.of("https://api.openai.com/v1/models","https://api.openai.com/v1/responses")
                        .contains(url.toExternalForm()))throw new IOException("unexpected URL");
                var connection=new Mock(url);
                if(url.getPath().endsWith("/responses"))posts.add(connection);
                return connection;
            }
        });
        launch();
        SpeechChecks.chunks();
        var speech=new SpeechChecks(panel);
        var prefs=a.getPreferences(0);
        boolean auto=prefs.getBoolean(ReplySpeech.AUTO,false);
        boolean remember=history.enabled();
        try{
            prefs.edit().remove(ReplySpeech.AUTO).apply();
            history.enabled(true);
            sessionStorage();
            test.fixtureLogin(ctx,false);
            test.runOnMainSync(()->{
                a.example("ondevice/hello","控制台示例","");
                a.ai();
            });
            screen("compose");
            test.runOnMainSync(()->{
                var history=(TextView)field("historyButton");
                var fresh=(TextView)field("newButton");
                var mic=(TextView)field("voice");
                var primary=(TextView)field("send");
                var speaker=(TextView)field("speaker");
                check(speaker.isShown()&&!speaker.isSelected()&&speaker.getParent()==field("routes")&&
                    speaker.getLeft()>=((TextView)field("approval")).getRight(),"auto-read off at right edge");
                check(history.getParent()==field("head")&&fresh.getParent()==field("head")&&
                    history.getRight()<=fresh.getLeft()&&fresh.getRight()<=((TextView)field("account")).getLeft()&&
                    mic.getParent()==field("footer")&&mic.getRight()<=primary.getLeft(),"history and new by settings, mic and send below");
            });
            var choices=a.getSharedPreferences("agent_driver",0);
            check(panel.manualApproval()&&panel.engine()!=null&&
                panel.engine().name().equals(choices.getString("engine","ADK")),"manual mode and saved or default driver");
            click("exchangeTab");
            check(!((TextView)field("speaker")).isShown(),"speaker visible on sharing tab");
            test.runOnMainSync(()->panel.showAccess(true));
            check(!((TextView)field("speaker")).isShown(),"speaker visible on MCP tab");
            click("builtinTab");
            screen("providers");
            test.press("OpenAI");test.press("ChatGPT 登录");
            check(((TextView)field("speaker")).isShown(),"speaker missing on return to built-in AI");
            click("modePicker");screen("mode");
            test.press(a.getString(R.string.ui_chat_mode));
            check((boolean)field("previewOnly")&&((TextView)field("approval")).isShown(),"preview controls");
            click("modePicker");test.press("Agent · Koog");
            check(panel.engine()==AgentDriver.Engine.KOOG&&("Agent · Koog · "+a.getString(R.string.engine_deprecated))
                .contentEquals(((TextView)field("modePicker")).getContentDescription()),"explicit deprecated Koog selection");
            check(panel.manualApproval(),"manual approval before first Send");
            send("在控制台打印一行文字，运行并检查结果");
            await("draft before run",()->posts.size()>=2);
            screen("manual");
            test.runOnMainSync(()->check(a.current().source().contains("operator live")&&!a.deviceActive(),"run before approval"));
            test.press("确认操作");
            await("foreground task ended",()->!a.operator.active());
            AiRequestService.DISK.submit(()->{}).get();
            check(posts.size()==3,"expected three turns, received "+posts.size());
            check(posts.get(0).results().isEmpty(),"first turn");
            check(posts.get(0).messages("developer").get(0).startsWith(SharePrompt.INTRO),"ChatGPT Agent environment");
            var initial=posts.get(0).payload().getJSONObject("state");
            for(String key:List.of("name","active","running","building","vrAvailable","spatialAvailable"))
                check(initial.has(key),"missing initial state "+key);
            check(posts.get(2).results().get(1).toString().contains("operator live"),"console feedback");
            String id=history.list().get(0).id();
            check("已运行，控制台输出了 operator live。".equals(history.turns(id).getJSONObject(0).getString("assistant")),"history");
            check(new ChatGptAuth(ctx).temporary(),"execution protected client account");
            var ui=(StudioUi)StudioAiChecks.field(a,"ui");
            check(ui.onPage(StudioUi.Page.AI),"chat stays open after run");
            screen("reply");
            test.runOnMainSync(()->speech.replay(((ChatFeed)field("feed")).view));
            click("speaker");
            check(prefs.getBoolean(ReplySpeech.AUTO,false)&&speech.spoken.isEmpty(),"toggle should not speak old messages");
            send("检查一下刚才的代码");
            await("partial SSE",()->{
                if(posts.size()!=4||!posts.get(3).hold)return false;
                return contains("正在检查\n主文件");
            });
            screen("stream");
            check(speech.spoken.isEmpty(),"partial text was spoken");
            screen("stop");
            var status=(TextView)field("status");
            check(status.isShown()&&!status.getText().toString().isBlank()&&
                status.getParent().getParent()==field("footer")&&!((TextView)field("historyButton")).isShown(),
                "live progress in composer footer");
            test.runOnMainSync(()->{
                a.codePage();
                long time=SystemClock.uptimeMillis();
                for(int action:new int[]{android.view.MotionEvent.ACTION_DOWN,android.view.MotionEvent.ACTION_UP}){
                    var touch=android.view.MotionEvent.obtain(time,time,action,32,440,0);
                    a.dispatchTouchEvent(touch);
                    touch.recycle();
                }
                ui.editor.getText().append("\n// human");
                a.samples();
                a.codePage();
                check(a.operator.active(),"navigating and typing cancelled a task");
            });
            test.removeRunTask(a,SpatialContainerActivity.class);
            check(a.operator.active(),"runtime task removal interrupted Agent");
            screen("editor");
            test.runOnMainSync(()->{
                a.ai();
                var input=(EditText)field("input");
                var primary=(TextView)field("send");
                check("停止".contentEquals(primary.getContentDescription())&&!((TextView)field("cancel")).isShown(),"single stop button");
                input.setText("  \n ");
                check("停止".contentEquals(primary.getContentDescription()),"blank follow-up");
                input.setText("补充");
                check("发送补充".contentEquals(primary.getContentDescription()),"follow-up");
                input.setText("");
                check("停止".contentEquals(primary.getContentDescription()),"clear to stop");
                input.setText("改到哪了？保留我写的注释");
                check(((TextView)field("send")).isEnabled(),"composer disabled");
            });
            screen("followup");
            click("send");
            check("停止".contentEquals(((TextView)field("send")).getContentDescription()),"stop after supplement");
            // This response exercises steering. Keep the plan in the foreground until it finishes.
            posts.get(3).gate.countDown();
            await("supplement acknowledged",()->!a.operator.active());
            check(new ChatGptAuth(ctx).signedIn()&&posts.get(4).results().isEmpty(),"login lost or stale batch executed");
            AiRequestService.DISK.submit(()->{}).get();
            check(posts.size()==6&&posts.get(4).messages("user").get(1).contains("保留我写的注释"),
                "supplement missing");
            check(posts.get(5).results().get(0)
                .getString("text").endsWith("// human"),"manual edit not observed");
            test.runOnMainSync(()->check(a.current().source().endsWith("// human"),"stale action executed"));
            screen("supplement");
            check(speech.spoken.equals(List.of("已保留你的修改")),"only speak the final Agent answer");
            send("follow-up");
            await("follow up response",()->!a.operator.active());
            AiRequestService.DISK.submit(()->{}).get();
            check(posts.size()==7&&posts.get(6).payload().getJSONArray("history").getJSONObject(1)
                .getString("user").contains("保留我写的注释"),"context");
            send("hold");
            await("request in flight",()->posts.size()==8&&posts.get(7).hold);
            if(slow)Thread.sleep(3000);
            click("send");
            await("cancelled network",()->posts.get(7).closed&&!a.operator.active());
            test.runOnMainSync(()->check(a.current().source().contains("operator live"),"no late edit"));
            check(history.turns(id).length()==3,"cancelled request not remembered");
            check("发送".contentEquals(((TextView)field("send")).getContentDescription()),"send after stop");
            check(new ChatGptAuth(ctx).signedIn()&&!ChatGptAuth.authorizing()&&!status.isShown(),
                "stopping work must preserve the login");
            click("newButton");
            send("先问我想要什么颜色");
            await("question",a.operator::waiting);
            check(speech.spoken.equals(List.of("已保留你的修改","follow-up verified")),"spoke question or cancellation");
            check(posts.size()==9&&!posts.get(8).payload().has("history"),"new thread reused history");
            screen("ask");
            test.runOnMainSync(()->((EditText)field("input")).setText("改成薄荷绿"));
            click("send");
            await("answer",()->!a.operator.active());
            AiRequestService.DISK.submit(()->{}).get();
            check(posts.size()==10&&posts.get(9).results().get(0).getString("answer").equals("改成薄荷绿"),"free form answer");
            String[] key={""};
            test.runOnMainSync(()->key[0]=a.current().key());
            String nextId=history.selected(key[0]);
            check(!nextId.equals(id)&&history.turns(nextId).getJSONObject(0).getString("user").contains("改成薄荷绿"),
                "answer not saved");
            screen("answered");
            check(speech.spoken.get(2).equals("已收到你的回答。"),"no narration of final answer");
            click("speaker");
            check(speech.complete==null&&!prefs.getBoolean(ReplySpeech.AUTO,true),"disable stops playback");
            report("PASS · auto-read off by default, replay/stop, final Agent answers only, long speech boundaries");
            JSONArray longTurn=AiHistory.recent(new JSONArray().put(Protocol.obj("user","初始"+"🌅".repeat(5000)+"追问",
                "assistant","回复".repeat(5000))),8000);
            check(longTurn.toString().length()<=8000&&longTurn.getJSONObject(0).getString("user").endsWith("追问"),
                "oversized clarification lost");
            var sessions=history.list();
            check(sessions.size()==2&&sessions.get(0).count()==1&&sessions.get(1).count()==3&&
                sessions.get(0).title().equals("先问我想要什么颜色"),"grouped turns and title");
            click("historyButton");
            await("history dialog",()->field("popup") instanceof AlertDialog d&&d.isShowing()&&d.getListView()!=null);
            screen("history");
            test.runOnMainSync(()->((AlertDialog)field("popup")).dismiss());
            var assistant=(Assistant)StudioAiChecks.field(a,"assistant");
            test.runOnMainSync(()->{a.codePage();assistant.resetPage();a.ai();});
            await("restored questions and answers",()->contains("想把盒子换成什么颜色？")&&contains("改成薄荷绿"));
            screen("restored");
            check(!a.operator.active(),"unexpected task");
            click("account");
            screen("settings");
            test.press("记住对话");
            test.press("完成");
            check(!history.enabled(),"history setting did not change");
            send("follow-up");
            await("private response",()->!a.operator.active());
            AiRequestService.DISK.submit(()->{}).get();
            check(posts.size()==11&&!posts.get(10).payload().has("history")&&history.turns(nextId).length()==1,
                "disabled history leaked or saved messages");
            click("account");
            test.press("记住对话");
            test.press("完成");
            check(history.enabled()&&history.list().size()==2,"restored history setting");
            send("compile together");
            test.press("确认操作");
            await("combined edit and compile",()->!a.operator.active());
            AiRequestService.DISK.submit(()->{}).get();
            check(posts.size()==13&&!posts.get(11).payload().getJSONObject("state").has("samples")
                &&posts.get(12).results().get(0)
                    .getJSONObject("report").getInt("exitCode")==0,"combined run and lean state");
            JSONObject combined=history.turns(nextId).getJSONObject(1);
            check(combined.getString("usage").contains("输入 200（缓存 50）")&&combined.has("changes")
                &&combined.getJSONArray("changes").length()==1,"accounting and saved diff");
            click("approval");screen("approval");
            test.press("自动审批");test.press("完成");
            check(!panel.manualApproval(),"auto not selected");
            send("quota after edit");
            await("waiting for quota response",()->posts.size()==15&&posts.get(14).hold);
            test.runOnMainSync(()->{
                var labels=new ArrayList<android.view.View>();
                ((android.view.View)field("entry")).findViewsWithText(labels,a.getString(R.string.ui_usage),android.view.View.FIND_VIEWS_WITH_TEXT);
                check(labels.isEmpty(),"usage hidden while running");
                check(a.operator.add("补充说明"),"quota supplement");
            });
            posts.get(14).gate.countDown();
            await("quota finished",()->!a.operator.active());
            AiRequestService.DISK.submit(()->{}).get();
            check(posts.size()==15&&history.turns(nextId).getJSONObject(2).getBoolean("interrupted"),
                "quota must stop even when steered, with checkpoint");
            test.runOnMainSync(()->check(contains("管理用量")&&contains("继续任务")&&contains("部分统计"),"quota recovery"));
            screen("quota");
            IntentFilter usagePage=new IntentFilter(Intent.ACTION_VIEW);
            usagePage.addDataScheme("https");
            usagePage.addDataAuthority("chatgpt.com",null);
            usagePage.addDataPath("/settings/usage",PatternMatcher.PATTERN_LITERAL);
            var monitor=test.addMonitor(usagePage,new Instrumentation.ActivityResult(Activity.RESULT_CANCELED,null),true);
            try{
                click("account");test.press("用量与额度");
                test.runOnMainSync(()->{
                    var links=new ArrayList<android.view.View>();
                    ((ChatFeed)field("feed")).view.findViewsWithText(links,"管理用量 ↗",android.view.View.FIND_VIEWS_WITH_TEXT);
                    check(links.size()==1&&links.get(0).performClick(),"missing quota link");
                });
                check(monitor.getHits()==2,"usage destination count "+monitor.getHits());
            }finally{test.removeMonitor(monitor);}
            // Hold a separate synthetic turn and allow a late write to race cancellation.
            var beforePause=a.current().copy();
            int previous=posts.size();
            send("hold");
            await("plan request before pause",()->posts.size()==previous+1&&posts.get(previous).hold);
            test.runOnMainSync(panel::onPause);
            await("plan stopped on pause",()->posts.get(previous).closed&&!a.operator.active());
            test.runOnMainSync(panel::onResume);
            test.waitForIdleSync();
            test.runOnMainSync(()->check(posts.size()==previous+1&&!a.operator.active()&&
                new ChatGptAuth(ctx).planGranted()&&a.current().sameContents(beforePause),
                "plan replay, late write or lost login after resume"));
            click("approval");test.press("手动审批");test.press("完成");
            check(panel.manualApproval(),"manual not restored");
            send("在控制台打印一行文字，运行并检查结果");
            test.press("取消操作");
            await("cancel manual",()->!a.operator.active());
            test.runOnMainSync(()->check(!a.deviceActive()&&a.current().source().contains("operator live"),"cancel must retain draft and prevent execution"));
            report("PASS · ChatGPT and mode menus, automatic draft and manual run, combined actions, auto, deny, one-tap stop, steering and plan pause cancellation");
            report("PASS · bounded context, combined run, usage receipt, both usage links, diff, interrupted checkpoint, no quota retry");
            report("PASS · synthetic HTTPS, streamed text, edit/run, concurrent edits, steering, history, cancellation");
        }finally{
            test.runOnMainSync(()->{a.operator.interrupt("test end");a.stop();a.finish();});
            AiRequestService.DISK.submit(()->{history.clear();return true;}).get();
            if(new ChatGptAuth(ctx).signedIn())new ChatGptAuth(ctx).deleteAccount();
            history.enabled(remember);
            prefs.edit().putBoolean(ReplySpeech.AUTO,auto).apply();
        }
    }
}
