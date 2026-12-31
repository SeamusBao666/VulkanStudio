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
final class PreviewChecks {
    private final StudioAiChecks test;
    private final Context ctx;
    private final AiHistory history;
    private StudioActivity a;
    private CodexPanel panel;
    private volatile boolean connected=true;
    private final List<Mock> posts=new CopyOnWriteArrayList<>();

    PreviewChecks(StudioAiChecks test){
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
        check((boolean)field("previewOnly"),"preview mode lost");
        click("send");
        await("send "+question,()->posts.size()==count+1&&posts.get(count).data.size()>0);
        return posts.get(count);
    }
    private void pausePlan()throws Exception{
        int previous=posts.size();
        var original=a.current().copy();
        var held=send("qa-preview on pause");
        await("plan stream in progress",()->AiRequestService.status()!=null&&
            AiRequestService.status().note().contains("6 个字符"));
        test.runOnMainSync(panel::onPause);
        await("disconnect held plan stream",()->held.closed&&!AiRequestService.busy());
        AiRequestService.DISK.submit(()->{}).get();
        test.runOnMainSync(panel::onResume);
        test.waitForIdleSync();
        AiRequestService.DISK.submit(()->{}).get();
        test.runOnMainSync(()->check(!AiRequestService.available()&&posts.size()==previous+1&&
            new ChatGptAuth(ctx).planGranted()&&field("draft")==null&&a.current().sameContents(original),
            "replayed or applied canceled plan turn, or lost the login"));
        check(!history.hasReply()&&history.list().isEmpty(),"canceled plan left a pending reply or history");
        report("PASS · plan pause closes the stream, resume preserves login without replay or preview");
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
    private boolean transcript(String text){
        var feed=(ChatFeed)field("feed");
        if(feed==null||!feed.view.isShown())return false;
        var matches=new java.util.ArrayList<android.view.View>();
        feed.view.findViewsWithText(matches,text,android.view.View.FIND_VIEWS_WITH_TEXT);
        return matches.stream().anyMatch(v->v.isShown()&&v.getGlobalVisibleRect(new android.graphics.Rect()));
    }
    private void screen(String name)throws Exception{
        test.waitForIdleSync();
        Thread.sleep(260);
        var image=test.getUiAutomation().takeScreenshot();
        try(var out=new FileOutputStream(new File(ctx.getCacheDir(),"preview-"+name+".png"))){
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
        var speech=new SpeechChecks(panel);
        click("speaker");
        Mock previous=send("previous project question");
        test.runOnMainSync(()->{
            a.example("ondevice/hello","Other QA","");
            a.ai();
            check(((EditText)field("input")).length()==0,"foreign prompt copied to editor");
        });
        previous.gate.countDown();
        answer();
        check(speech.spoken.isEmpty(),"previous project reply was spoken");
        test.press("当前工程提问");
        Mock preview=send("qa-preview");
        // Account selection persists across projects. Only the selected text conversation
        // may follow the user. Never attach the old project's code, state or deleted chats.
        var payload=preview.payload();
        var rows=payload.getJSONArray("历史问答");
        check(rows.length()==2&&rows.getJSONObject(0).getString("user").equals("retained")
            &&rows.getJSONObject(1).getString("user").equals("previous project question")
            &&rows.getJSONObject(0).length()==2&&rows.getJSONObject(1).length()==2
            &&!payload.getString("工程上下文").contains("发送时的工程与运行时状态")
            &&!payload.toString().contains("local-question-751"),"wrong cross-project conversation scope");
        var ui=(StudioUi)StudioAiChecks.field(a,"ui");
        test.runOnMainSync(()->{
            a.codePage();
            ui.editor.append("\n// changed since submit");
            a.ai();
        });
        preview.gate.countDown();
        await("visible preview",()->field("draft")!=null&&field("send")==null);
        check(speech.spoken.equals(List.of("test preview")),"missing preview narration");
        check(!((TextView)field("modelPicker")).isEnabled(),"model query enabled while reviewing");
        test.press("继续修改");
        click("cancel");
        check(field("send")==null&&speech.spoken.size()==1&&speech.complete==null,"returning to preview replayed an old answer");
        test.press("继续修改");
        click("speaker");
        check(((TextView)field("modelPicker")).isEnabled(),"model query not restored");
        Mock followup=send("qa-preview again");
        check(followup.payload().getString("工程上下文").contains("int main(){return 0;}"),"missing preview source");
        followup.gate.countDown();
        await("second preview",()->field("draft")!=null&&field("send")==null);
        test.press("应用到编辑器");
        // Full projects and patches share the editor's import review dialog.
        await("stale full-project warning",()->{
            try{
                var review=(AlertDialog)StudioAiChecks.field(a,"importDialog");
                if(review==null||!review.isShowing())return false;
                TextView message=review.findViewById(android.R.id.message);
                return message!=null&&message.getText().toString().contains(a.getString(R.string.ai_full_stale));
            }catch(Exception e){throw new AssertionError(e);}
        });
        test.press(a.getString(R.string.ui_cancel));
        test.runOnMainSync(()->check(a.current().source().contains("changed since submit"),"overwrote local edit"));
        report("PASS · cross-project prompt isolation, preview follow-up preserves the original revision and confirmation");
    }
    void run(boolean slow,boolean foregroundOnly)throws Exception{
        ConversationChecks.requirePlanFixture(ctx,history);
        URL.setURLStreamHandlerFactory(protocol->!Set.of("http","https").contains(protocol)?null:new URLStreamHandler(){
            protected URLConnection openConnection(URL url)throws IOException{
                if(!Set.of("https://api.openai.com/v1/models","https://api.openai.com/v1/responses")
                        .contains(url.toExternalForm()))throw new IOException("unexpected URL");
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
        boolean auto=prefs.getBoolean(ReplySpeech.AUTO,false);
        boolean external=prefs.getBoolean("external-ai",false);
        boolean remember=history.enabled();
        var choices=a.getSharedPreferences("agent_driver",0);
        Object previousMode=choices.getAll().get("chat");
        Project[] restore=new Project[1];
        test.runOnMainSync(()->{
            Project before=a.current().copy();
            var examples=new Examples(a,a.deviceUi());
            examples.restore(before);
            if(examples.originalCopy(before))restore[0]=before;
            else{
                // Only the earlier test fixture can be migrated back to a catalog copy.
                check(before.name.startsWith("QA chat"+a.getString(R.string.copy_suffix))
                    &&Project.sample(a,"ondevice/hello",before.name).sameContents(before),"expected unmodified test project");
                restore[0]=examples.firstCopy();
            }
        });
        try{
            prefs.edit().putBoolean("external-ai",false).putBoolean(ReplySpeech.AUTO,false).apply();
            history.enabled(true);
            test.fixtureLogin(ctx,false);
            test.runOnMainSync(()->{
                a.example("ondevice/hello","QA chat","");
                a.ai();
            });
            click("modePicker");
            test.press(a.getString(R.string.ui_chat_mode));
            if(foregroundOnly){
                pausePlan();
                PlanBackgroundChecks.setting(test,a,panel,false,true);
                var before=a.current().copy();
                int previous=posts.size();
                var reply=send("qa-preview");
                var request=new JSONObject(reply.data.toString("UTF-8"));
                check(!request.has("tools")&&!a.operator.active()&&request.getBoolean("stream")
                    &&!request.has("background"),"invalid Chat transfer");
                await("Chat partial stream",()->AiRequestService.status()!=null&&
                    AiRequestService.status().note().contains("6 个字符"));
                PlanBackgroundChecks.awake(test,a,true,"plan Chat in flight");
                try{
                    PlanBackgroundChecks.shell(test,"input keyevent KEYCODE_HOME");
                    await("Chat Home",()->!a.foreground());
                    PlanBackgroundChecks.awake(test,a,false,"plan Chat on Home");
                    check(!reply.closed&&AiRequestService.busy(),"Home canceled opted-in Chat");
                    reply.gate.countDown();
                    await("Chat complete on Home",()->reply.closed&&!AiRequestService.busy()&&AiRequestService.available());
                    check(!a.foreground()&&history.hasReply()&&posts.size()==previous+1,"missing or replayed Chat reply");
                }finally{
                    PlanBackgroundChecks.shell(test,"am start -W -n "+a.getPackageName()+"/"+StudioActivity.class.getName());
                }
                await("manual preview",()->a.foreground()&&field("draft")!=null&&field("send")==null);
                test.runOnMainSync(()->check(a.current().sameContents(before)&&
                    ((Project)field("draft")).source().equals("int main(){return 0;}"),"draft was applied without confirmation"));
                check(posts.size()==previous+1&&ApiVendor.selected==null,"Chat replayed or switched provider on return");
                PlanBackgroundChecks.awake(test,a,false,"plan Chat preview");
                report("PASS · opted-in Chat awake only while visible, finished on Home, one SSE POST, manual preview, editor unchanged");
                return;
            }
            check((boolean)field("previewOnly")&&((TextView)field("approval")).isShown(),"chat keeps global approval");
            screen("compose");
            var speech=new SpeechChecks(panel);
            check(((TextView)field("attach")).isShown()&&!((CheckBox)field("code")).isShown(),"chat attachment entry");
            click("attach");
            screen("attachments");
            test.press("当前代码");test.press("完成");
            check(((CheckBox)field("code")).isChecked()&&((TextView)field("attachmentSummary")).isShown(),"chat code attachment");
            connected=false;
            test.runOnMainSync(()->((EditText)field("input")).setText("local-question-751"));
            click("send");
            await("offline queue",()->((TextView)field("status")).getText().toString().contains("等待联网"));
            check(posts.isEmpty(),"sent offline");
            screen("offline");
            connected=true;
            await("one upload",()->posts.size()==1&&posts.get(0).data.size()>0);
            Mock first=posts.get(0);
            var line=(TextView)field("status");
            await("partial text",()->String.valueOf(line.getContentDescription()).contains("6 个字符"));
            String amount=Mock.HEAD.getBytes(UTF_8).length+" B";
            screen("progress");
            check(line.isShown()&&line.getText().toString().contains(amount)&&line.getLineCount()==1&&
                line.getLayout().getEllipsisCount(0)==0&&line.getTooltipText().toString().contains("6 个字符"),"compact transfer");
            connected=false;
            await("preserve original socket",()->line.getText().toString().contains("断网")&&
                String.valueOf(line.getContentDescription()).contains("原连接"));
            check(!first.closed&&posts.size()==1,"network change canceled or duplicated POST");
            screen("network-loss");
            connected=true;
            report("PASS · offline wait, single submit, exact bytes and text count, live stream kept on signal loss");
            // Match actual serialized code rather than a localized section heading.
            String attached=JSONObject.quote(Project.sample(ctx,"ondevice/hello","QA chat").source());
            check(first.payload().getString("工程上下文").contains(attached),"missing explicitly selected source");
            check(new JSONObject(first.data.toString("UTF-8")).getString("instructions").startsWith(SharePrompt.PREVIEW)
                &&first.payload().getString("工程上下文").contains("spatialAvailable"),"ChatGPT preview environment");
            check(!first.payload().has("历史问答"),"fresh chat");
            String[] scope={""};
            test.runOnMainSync(()->scope[0]=a.current().key());
            String id=history.selected(scope[0]);
            test.removeRunTask(a,SpatialContainerActivity.class);
            check(!first.closed&&AiRequestService.busy(),"runtime task removal canceled chat");
            // Keep the plan in the foreground. The API transport has separate lifecycle tests.
            if(slow)Thread.sleep(93000);
            check(!first.closed&&AiRequestService.busy()&&a.foreground(),"foreground request lost");
            screen("waiting");
            check(posts.size()==1,"duplicate POST while waiting");
            first.gate.countDown();
            answer();
            screen("answer");
            check(speech.spoken.isEmpty(),"spoke while auto-read disabled");
            check(history.turns(id).length()==1,"lost history");
            byte[] record=java.nio.file.Files.readAllBytes(new File(ctx.getNoBackupFilesDir(),"ai-history-CHATGPT-"+new ChatGptAuth(ctx).historyOwner()+"/"+id).toPath());
            check(!new String(record,UTF_8).contains("local-question-751"),"plaintext history");
            report("PASS · one foreground plan request, encrypted history");
            next();
            click("speaker");
            Mock second=send("second question");
            check(!second.payload().getString("工程上下文").contains(attached),"unselected source sent again");
            check(!second.payload().getString("工程上下文").contains("spatialAvailable")
                &&new JSONObject(second.data.toString("UTF-8")).getString("instructions").startsWith(SharePrompt.PREVIEW),"static context only");
            var rows=second.payload().getJSONArray("历史问答");
            check(rows.length()==1&&rows.getJSONObject(0).length()==2&&rows.getJSONObject(0).getString("user").equals("local-question-751")&&
                rows.getJSONObject(0).getString("assistant").equals("local-answer-912"),"context");
            second.gate.countDown();
            answer();
            check(speech.spoken.equals(List.of("local-answer-912")),"exactly one complete chat answer");
            test.runOnMainSync(()->SpeechChecks.buttons((LinearLayout)field("body"),true).get(0).performClick());
            check(speech.complete==null,"could not stop chat narration");
            next();
            Mock third=send("third question");
            JSONObject payload=third.payload();
            rows=payload.getJSONArray("历史问答");
            check(rows.length()==2&&rows.getJSONObject(0).getString("user").equals("local-question-751")&&
                rows.getJSONObject(1).getString("user").equals("second question")&&
                rows.getJSONObject(1).getString("assistant").equals("local-answer-912")&&
                !payload.getString("工程上下文").contains(attached),"repeated follow-up order");
            third.gate.countDown();
            answer();
            await("previous questions above answer",()->transcript("second question")&&transcript("third question"));
            check(AiHistory.recent(rows,rows.getJSONObject(1).toString().length()+1).toString()
                .equals(new JSONArray().put(rows.getJSONObject(1)).toString()),"keep the newest complete pair");
            var longAnswer=new JSONObject().put("user","recent").put("assistant","x".repeat(40000));
            rows.put(longAnswer);
            var limited=AiHistory.recent(rows,32000);
            check(limited.length()==1&&limited.toString().length()<=32002&&
                limited.getJSONObject(0).getString("user").equals("recent")&&
                limited.getJSONObject(0).getString("assistant").contains("（已截短）")&&
                longAnswer.getString("assistant").length()==40000&&AiHistory.recent(rows,0).length()==0,
                "only shorten the copy sent to the model");
            report("PASS · two ordered pairs on third turn, newest first when fitting budget, long replies clipped only in request");
            history.enabled(false);
            next();
            Mock off=send("no-history");
            check(!off.payload().has("历史问答"),"sent disabled history");
            off.gate.countDown();
            answer();
            check(history.turns(id).length()==3&&!history.hasReply(),"saved disabled history");
            history.enabled(true);
            click("newButton");
            Mock canceled=send("cancel");
            check(!canceled.payload().has("历史问答"),"new chat inherited history");
            check("取消".contentEquals(((TextView)field("send")).getContentDescription())&&
                !((TextView)field("cancel")).isShown(),"one preview cancel control");
            click("send");
            await("explicit disconnect",()->canceled.closed&&!AiRequestService.busy());
            check(history.list().size()==1,"canceled turn saved");
            click("historyButton");
            await("history list",()->field("popup") instanceof AlertDialog d&&d.isShowing()&&d.getListView()!=null);
            screen("history");
            speech.spoken.clear();
            test.runOnMainSync(()->{
                var list=((AlertDialog)field("popup")).getListView();
                list.performItemClick(list.getChildAt(0),0,list.getItemIdAtPosition(0));
            });
            await("history detail",()->field("popup") instanceof AlertDialog d&&d.isShowing()&&d.getListView()==null);
            test.runOnMainSync(()->speech.switchReplies(((AlertDialog)field("popup")).getWindow().getDecorView()));
            report("PASS · retained speaker setting, chat completion, silent history, switching and stopping replay");
            dialog("继续对话",AlertDialog.BUTTON_POSITIVE);
            click("speaker");
            await("selection",()->history.selected(scope[0]).equals(id));
            await("chat history on screen",()->transcript("third question")&&transcript("local-answer-912"));
            screen("continued");
            test.runOnMainSync(()->((EditText)field("input")).setText("unsent"));
            click("historyButton");
            await("reopen history",()->field("popup") instanceof AlertDialog d&&d.isShowing()&&d.getListView()!=null);
            test.runOnMainSync(()->{
                var list=((AlertDialog)field("popup")).getListView();
                list.performItemClick(list.getChildAt(0),0,list.getItemIdAtPosition(0));
            });
            dialog("继续对话",AlertDialog.BUTTON_POSITIVE);
            await("continue same thread",()->transcript("third question")&&"unsent".contentEquals(((EditText)field("input")).getText()));
            click("modePicker");test.press("Agent · Koog");
            await("agent transcript and draft",()->transcript("third question")&&
                "unsent".contentEquals(((EditText)field("input")).getText()));
            click("modePicker");test.press(a.getString(R.string.ui_chat_mode));
            await("chat transcript and draft",()->transcript("third question")&&
                "unsent".contentEquals(((EditText)field("input")).getText()));
            Mock resumed=send("resume this history");
            check(resumed.payload().getJSONArray("历史问答").getJSONObject(2).getString("user").equals("third question"),"resumed wrong thread");
            resumed.gate.countDown();answer();
            click("newButton");
            await("empty chat",()->((ChatFeed)field("feed")).empty()&&!transcript("third question"));
            report("PASS · visible history in chat and Agent, reselect preserves input, resumed context and new conversation");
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
            click("send");
            await("final disconnect",()->clean.closed&&!panel.busy());
            check(posts.size()==7,"unexpected POST");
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
            click("send");
            connected=true;
            AiRequestService.DISK.submit(()->true).get();
            check(!history.hasReply()&&posts.size()==7,"offline cancellation");
            Mock lost=send("recover interrupted question");
            await("partial data before loss",()->AiRequestService.status().note().contains("6 个字符"));
            // Hide the reply viewer without leaving the foreground. A real pause cancels the
            // plan request, whereas a network cut should retain the interruption checkpoint.
            test.runOnMainSync(a::codePage);
            check(a.foreground()&&!lost.closed,"leaving the AI page canceled the stream");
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
            test.runOnMainSync(a::ai);
            await("show saved interruption",()->((TextView)field("progress")).getText().toString().contains("未自动重发"));
            screen("interrupted");
            boolean[] shown={false};
            test.runOnMainSync(()->{
                var warning=(TextView)field("progress");
                android.graphics.Rect visible=new android.graphics.Rect();
                shown[0]=warning.getLocalVisibleRect(visible)&&visible.height()==warning.getHeight();
            });
            check(shown[0],"interruption obscured");
            check(posts.size()==8&&"recover interrupted question".contentEquals(((EditText)field("input")).getText()),"restored prompt or replay");
            report("PASS · cancel offline, cut stream, restore local status and question after simulated sign-in, no POST replay");
            workspaceChecks();
        }finally{
            network.set(null,real);
            test.runOnMainSync(AiRequestService::cancel);
            AiRequestService.DISK.submit(()->{history.clear();return true;}).get();
            if(new ChatGptAuth(ctx).signedIn())new ChatGptAuth(ctx).deleteAccount();
            prefs.edit().putBoolean("external-ai",external).putBoolean(ReplySpeech.AUTO,auto).apply();
            history.enabled(remember);
            test.runOnMainSync(()->{
                a.loadDraft(restore[0]);
                a.persist();
                a.finish();
            });
            var mode=choices.edit();
            if(previousMode instanceof Boolean chat)mode.putBoolean("chat",chat);else mode.remove("chat");
            check(mode.commit(),"restore mode");
        }
    }
}
