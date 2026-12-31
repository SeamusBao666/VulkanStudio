package dev.vklab.lab;

import android.app.KeyguardManager;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.View;
import android.widget.EditText;
import java.io.IOException;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioAiChecks.*;

/** Offline disposable AVD. The Android lifecycle, drivers, project tools, and compiler are real. */
final class AgentBackgroundChecks {
    private static final String BEFORE="int main(){return 1701;}",AFTER="int main(){return 4201;}";
    private record Reply(String body,boolean hold,int status){
        Reply(String body,boolean hold){this(body,hold,200);}
    }
    private enum End { OFF, STOP, TIMEOUT }
    private final Queue<Reply> replies=new ConcurrentLinkedQueue<>();
    private final List<ProviderContract.Mock> posts=new CopyOnWriteArrayList<>();
    private record Upload(long at,boolean interactive,boolean foreground){}
    private final Map<ProviderContract.Mock,Upload> sentAt=new ConcurrentHashMap<>();
    private final AtomicInteger unexpected=new AtomicInteger();
    private final StudioAiChecks test;
    private final StudioActivity a;
    private final ApiVendor vendor;
    private final CodexUiChecks menus;
    private final ApiChecks ui;
    private final CodexPanel panel;
    private long taskStarted;
    private String taskPrompt;

    private static void requireFixture(StudioActivity a){
        check(DriverChecks.preview(a)&&"dev.vklab.lab.drivers.lab30".equals(a.getPackageName())
            &&"x86_64".equals(android.os.Build.SUPPORTED_ABIS[0])&&!a.getSystemService(KeyguardManager.class).isDeviceSecure()
            &&!new ChatGptAuth(a).signedIn()&&!ChatGptAuth.authorizing()&&ApiVendor.selected==null
            &&Arrays.stream(ApiVendor.values()).noneMatch(v->v.ready()||ApiKeyStorage.saved(a,v))
            &&StudioActivity.backgroundTasks(a),"requires signed-out disposable preview with default background option");
    }
    static void run(StudioAiChecks test,StudioActivity a,ApiVendor vendor)throws Exception{
        requireFixture(a);
        new AgentBackgroundChecks(test,a,vendor).exercise();
    }
    static void recovery(StudioAiChecks test,StudioActivity a,boolean seed)throws Exception{
        requireFixture(a);
        new AgentBackgroundChecks(test,a,ApiVendor.OPENAI).checkpoint(seed,false);
    }

    // The host uses Android's documented "cmd activity stop-app" only after READY.
    // No app-side simulated cancellation, checkpoint injection or credential persistence.
    static void systemStop(StudioAiChecks test,StudioActivity a,boolean arm)throws Exception{
        requireFixture(a);
        check(android.os.Build.VERSION.SDK_INT==36&&"sdk_gphone64_x86_64".equals(android.os.Build.PRODUCT),
            "ordinary API 36 test AVD required");
        var checks=new AgentBackgroundChecks(test,a,ApiVendor.OPENAI);
        var marker=a.getSharedPreferences("avd_system_stop",0);
        var choices=a.getSharedPreferences("agent_driver",0);
        var examples=(Examples)field(a,"examples");
        var initial=checks.main(()->a.current().copy());
        var fixture=stopProject();
        check(checks.main(()->a.approvalMode()==Approval.MANUAL&&!a.operator.active()&&!a.deviceActive()),
            "idle manual test editor required");
        if(arm){
            check(!marker.contains("pid")&&checks.main(()->examples.originalCopy(initial))&&
                Project.sample(a,"ondevice/glb",initial.name).sameContents(initial),"original GLB example required");
            check(marker.edit().putInt("pid",android.os.Process.myPid()).putLong("start",System.currentTimeMillis())
                .putString("sample",initial.name).putString("engine",choices.getString("engine",null))
                .putInt("chat",choices.contains("chat")?(choices.getBoolean("chat",false)?1:0):-1).commit(),"stop marker");
        }else{
            int pid=marker.getInt("pid",-1);
            long start=marker.getLong("start",0);
            check(pid>0&&pid!=android.os.Process.myPid()&&start>0&&marker.contains("sample"),"no armed process");
            var exits=a.getSystemService(android.app.ActivityManager.class).getHistoricalProcessExitReasons(a.getPackageName(),pid,8);
            var exit=exits.stream().filter(e->e.getPid()==pid&&e.getTimestamp()>=start&&
                a.getPackageName().equals(e.getProcessName())).findFirst().orElseThrow();
            test.checkpoint("previous pid="+pid+" exit="+exit.getReason()+" at="+exit.getTimestamp()+
                " reopened pid="+android.os.Process.myPid());
            check(exit.getReason()==android.app.ApplicationExitInfo.REASON_USER_REQUESTED,"system Stop not recorded");
            check(fixture.name.equals(initial.name)&&fixture.sameContents(initial)&&fixture.id().equals(initial.id())&&
                !AiRequestService.available(),"unexpected work or job on launch");
        }
        try{
            checks.checkpoint(arm,true);
            check(!arm,"arm process survived Stop");
        }finally{
            // This first runs after restart. A successful system Stop has no finally callback.
            var original=Project.sample(a,"ondevice/glb",marker.getString("sample",""));
            checks.main(()->{a.loadDraft(original);a.persist();a.finish();return null;});
            var restore=choices.edit().putString("engine",marker.getString("engine",null));
            int chat=marker.getInt("chat",-1);
            if(chat<0)restore.remove("chat");else restore.putBoolean("chat",chat==1);
            check(restore.commit()&&marker.edit().clear().commit(),"restore test preferences");
        }
    }
    private static Project stopProject(){
        return new Project("OfflineSystemStopFixture","cpp",Map.of(Project.ENTRY,BEFORE));
    }
    private AgentBackgroundChecks(StudioAiChecks test,StudioActivity a,ApiVendor vendor)throws Exception{
        this.test=test;this.a=a;this.vendor=vendor;
        menus=new CodexUiChecks(test,a,vendor,false);
        ui=menus.ui;panel=menus.panel;
        String endpoint=vendor.url(menus.model);
        // Do not delegate any HTTP(S) URL to a system connection, including retries and catalogue requests.
        URL.setURLStreamHandlerFactory(protocol->!Set.of("http","https").contains(protocol)?null:
            new URLStreamHandler(){
                @Override protected URLConnection openConnection(URL url)throws IOException{
                    var reply=endpoint.equals(url.toString())?replies.poll():null;
                    if(reply==null){unexpected.incrementAndGet();throw new IOException("unexpected offline request");}
                    var post=new ProviderContract.Mock(url,reply.body(),reply.hold()){
                        @Override public int getResponseCode(){
                            // ApiProvider has written the entire POST, including the preceding tool result.
                            if(sent.size()>0)sentAt.putIfAbsent(this,new Upload(SystemClock.elapsedRealtime(),
                                a.getSystemService(PowerManager.class).isInteractive(),a.foreground()));
                            return super.getResponseCode();
                        }
                    };
                    post.status=reply.status();
                    posts.add(post);return post;
                }
            });
    }
    private <T>T main(Callable<T> work)throws Exception{
        var call=new FutureTask<>(work);
        test.runOnMainSync(call);
        return call.get();
    }
    private String feed()throws Exception{
        return main(()->CodexUiChecks.text(((ChatFeed)field(panel,"feed")).view));
    }
    private void tool(boolean hold,Object...args)throws Exception{
        replies.add(new Reply(ProviderContract.wire(vendor,obj(args).toString(),true),hold));
    }
    private void receipt(int first,int count,String label)throws Exception{
        test.waitForIdleSync();
        check(replies.isEmpty()&&posts.size()==first+count&&unexpected.get()==0&&ApiVendor.selected==vendor&&
            vendor.ready()&&!ApiKeyStorage.saved(a,vendor),label+" duplicate, route change or missing request");
        for(int i=first;i<posts.size();i++)check("POST".equals(posts.get(i).getRequestMethod())&&
            !posts.get(i).sent.toString("UTF-8").contains(ProviderContract.KEY),label+" unexpected method or unsafe body");
    }
    private void durations(Locale locale,String... expected){
        var config=new android.content.res.Configuration(a.getResources().getConfiguration());
        config.setLocale(locale);
        var context=a.createConfigurationContext(config);
        long[] ms={0,59_000,59_999,60_000,3_599_000,3_599_999,3_600_000,3_723_456,90_061_000};
        check(ms.length==expected.length,"duration fixtures");
        for(int i=0;i<ms.length;i++){
            String label=context.getString(R.string.ai_task_elapsed,AiTransfer.duration(context,ms[i]));
            check(label.equals(expected[i]),locale+" "+ms[i]+" ms: "+label);
        }
    }
    // Match this turn only. The closing timestamp must fall between the last
    // observed active session and the observed completion, including time away.
    private void elapsedReceipt(StudioOperator.ProviderTask task,long activeAt,String label)throws Exception{
        long latest=(SystemClock.elapsedRealtime()-taskStarted)/1000;
        String text=feed();
        int prompt=text.lastIndexOf(taskPrompt);
        check(prompt>=0,label+" prompt missing");
        for(long s=(activeAt-taskStarted)/1000;s<=latest;s++){
            String elapsed=a.getString(R.string.ai_task_elapsed,AiTransfer.duration(a,s*1000));
            if(text.indexOf(elapsed+"\n"+task.stats(),prompt)>=0){
                test.checkpoint("PASS "+label+" receipt "+elapsed);
                return;
            }
        }
        throw new AssertionError(label+" missing or incorrect total elapsed time");
    }
    private void enter(AgentDriver.Engine engine)throws Exception{
        ui.click("modePicker");menus.option("Agent · "+engine.title);
        check(panel.engine()==engine,"wrong driver");
    }
    private StudioOperator.ProviderTask start(String prompt,boolean chat)throws Exception{
        return main(()->{
            var send=(View)field(panel,"send");
            ((EditText)field(panel,"input")).setText(prompt);
            check(send.isShown()&&send.isEnabled()&&"SEND".equals(String.valueOf(send.getTag()))&&
                send.performClick()&&a.operator.active()!=chat,"send state");
            if(chat)return null;
            var session=field(a.operator,"current");
            taskStarted=(long)field(session,"startTime");
            taskPrompt=prompt;
            var task=(StudioOperator.ProviderTask)field(session,"modelTask");
            check(((AgentDriver)field(task,"driver")).engine()==panel.engine(),"driver changed");
            return task;
        });
    }
    private ProviderContract.Mock held(int first,StudioOperator.ProviderTask task)throws Exception{
        test.awaitUi(()->posts.size()>first||unexpected.get()!=0||task!=null&&task.closed,"held API POST");
        check(posts.size()==first+1&&posts.get(first).entered.await(10,TimeUnit.SECONDS),"missing held POST");
        if(task==null)test.awaitUi(AiRequestService::backgroundReady,"Chat foreground service");
        else if(StudioActivity.backgroundTasks(a)){
            var transfer=(AiRequestService.AgentTransfer)field(task,"transfer");
            test.awaitUi(()->transfer!=null&&transfer.ready(),"Android foreground service");
        }
        return posts.get(first);
    }
    private void awake(boolean expected,String phase){
        PlanBackgroundChecks.awake(test,a,expected,phase);
    }
    private void away(boolean sleep)throws Exception{
        PlanBackgroundChecks.shell(test,sleep?"input keyevent KEYCODE_SLEEP":"input keyevent KEYCODE_HOME");
        test.awaitUi(()->!a.foreground()&&(!sleep||!a.getSystemService(PowerManager.class).isInteractive()),"away");
        awake(false,sleep?"screen off":"Home");
    }
    private void back(boolean sleep)throws Exception{
        if(sleep)PlanBackgroundChecks.shell(test,"input keyevent KEYCODE_WAKEUP");
        PlanBackgroundChecks.shell(test,"am start -W -n "+a.getPackageName()+"/"+StudioActivity.class.getName());
        test.awaitUi(a::foreground,"return to foreground");
        test.waitForIdleSync();
    }
    private void compile(boolean sleep)throws Exception{
        int first=posts.size();
        awake(false,"idle before compile");
        String done="BUILT-"+UUID.randomUUID();
        tool(true,"action","read","path",Project.ENTRY);
        tool(false,"action","edit","path",Project.ENTRY,"old","return 1701;","text","return 4201;");
        tool(false,"action","read","path",Project.ENTRY);
        tool(false,"action","build");
        replies.add(new Reply(ProviderContract.wire(vendor,done,false),false));
        var task=start("读取 main.cpp，把返回值改为 4201，再读取核对并编译当前工程。",false);
        var post=held(first,task);
        String label=vendor.title+" "+panel.engine().title+(sleep?" screen-off":" Home");
        awake(true,label+" before leaving");
        try{
            away(sleep);
            long awayAt=SystemClock.elapsedRealtime();
            check(!task.closed&&post.gate.getCount()==1,label+" interrupted stream");
            post.gate.countDown();
            test.awaitUi(()->task.closed&&!a.operator.active(),label+" offline compilation");
            var totals=task.totals();
            test.checkpoint(label+" posts="+totals.posts()+" tools="+totals.tools()+" reports="+totals.reports());
            check(totals.posts()==5&&totals.tools()==4&&totals.reports()==5&&posts.size()==first+5,
                label+" unexpected driver loop");
            check(posts.get(first+1).sent.toString("UTF-8").contains(BEFORE)&&
                posts.get(first+3).sent.toString("UTF-8").contains(AFTER)&&
                posts.get(first+4).sent.toString("UTF-8").contains("compileMs"),label+" tool results missing");
            check(main(()->!a.foreground()&&!a.deviceActive()&&AFTER.equals(a.current().source())&&
                "ok".equals(a.report().optString("status"))&&"build".equals(a.report().optString("operation"))&&
                !a.report().optBoolean("executed",true)&&(!sleep||!a.getSystemService(PowerManager.class).isInteractive())),
                label+" compile-only result before return");
            long completed=SystemClock.elapsedRealtime();
            long previous=awayAt;
            String[] steps={"read","edit","readBack","build"};
            test.checkpoint(label+" elapsedMs firstPost="+sentAt.get(post).at()+" away="+awayAt);
            for(int i=0;i<steps.length;i++){
                var upload=sentAt.get(posts.get(first+1+i));
                check(upload!=null&&upload.at()>=previous&&upload.at()<=completed&&!upload.foreground()
                    &&(!sleep||!upload.interactive()),label+" result submitted outside background interval");
                test.checkpoint(steps[i]+"ResultPost="+upload.at()+" interactive="+upload.interactive()+" foreground=false");
                previous=upload.at();
            }
            elapsedReceipt(task,previous,label);
            test.checkpoint(label+" elapsedMs completed="+completed);
        }finally{
            test.checkpoint(label+" elapsedMs "+(sleep?"wakeKey":"return")+"="+SystemClock.elapsedRealtime());
            back(sleep);
        }
        awake(false,label+" complete");
        receipt(first,5,label);
        String text=feed();
        check(text.contains(done)&&text.indexOf(done)==text.lastIndexOf(done),label+" missing or duplicate final answer");
        test.checkpoint("PASS "+label+" read/edit/read/build returned once, no launch");
    }
    private static android.app.AlertDialog confirmation(Object session){
        try{return (android.app.AlertDialog)field(session,"confirmation");}
        catch(Exception problem){throw new AssertionError(problem);}
    }
    private void waitRun()throws Exception{
        int first=posts.size();
        tool(true,"action","run","capture",0,"rebuild",1);
        var task=start("运行当前工程。",false);
        var post=held(first,task);
        var active=field(a.operator,"current");
        try{
            away(false);post.gate.countDown();
            test.awaitUi(()->task.totals().reports()==1||task.closed,"run request received");
            Thread.sleep(500);
            check(main(()->!a.foreground()&&!task.closed&&!a.deviceActive()&&field(active,"confirmation")==null)
                &&posts.size()==first+1,"background run or prompt");
        }finally{back(false);}
        test.awaitUi(()->confirmation(active)!=null&&confirmation(active).isShowing(),"foreground Run decision");
        awake(true,"awaiting Run approval");
        var old=confirmation(active);
        try{
            away(false);
            test.awaitUi(()->!old.isShowing(),"old Run dialog dismissed");
            check(!a.deviceActive()&&!task.closed&&posts.size()==first+1,"Run executed or lost when hidden");
        }finally{back(false);}
        test.awaitUi(()->confirmation(active)!=null&&confirmation(active)!=old&&confirmation(active).isShowing(),
            "fresh Run confirmation after returning twice");
        awake(true,"renewed Run approval");
        check(!a.deviceActive(),"Run started before confirmation");
        test.press("取消操作");
        test.awaitUi(()->task.closed&&!a.operator.active(),"cancel foreground Run");
        check(!a.deviceActive(),"declined Run launched");
        awake(false,"approval declined");
        receipt(first,1,"manual Run");
        test.checkpoint("PASS manual Run waited for foreground, fresh dialog after Home, declined");
    }
    private void question()throws Exception{
        int first=posts.size();
        String answer="ANSWER-"+UUID.randomUUID(),done="FINISH-"+UUID.randomUUID();
        tool(true,"action","ask_user","message","请输入核对标记。");
        replies.add(new Reply(ProviderContract.wire(vendor,done,false),true));
        var task=start("向我询问核对标记。",false);
        held(first,task).gate.countDown();
        test.awaitUi(()->a.operator.waiting()||task.closed,"question");
        check(!task.closed&&!task.canTransfer(),"question kept a foreground service");
        awake(true,"waiting for user");
        try{
            away(false);
            check(posts.size()==first+1&&main(a.operator::waiting),"question submitted without user");
        }finally{back(false);}
        awake(true,"question after Home");
        main(()->{
            var send=(View)field(panel,"send");
            ((EditText)field(panel,"input")).setText(answer);
            check(a.operator.waiting()&&"FOLLOW_UP".equals(String.valueOf(send.getTag()))&&send.performClick(),
                "question reply unavailable");
            return null;
        });
        var next=held(first+1,task);
        check(next.sent.toString("UTF-8").contains(answer),"answer absent from continuation");
        try{
            away(false);
            next.gate.countDown();
            test.awaitUi(()->task.closed&&!a.operator.active(),"background answer");
            check(!a.foreground()&&task.totals().tools()==1,"question did not finish while away");
        }finally{back(false);}
        awake(false,"answered and complete");
        receipt(first,2,"question");
        check(feed().contains(done),"answer lost");
        test.checkpoint("PASS ask_user released service, waited through Home, resumed once after answer");
    }
    private void interrupt(End end)throws Exception{
        if(end==End.OFF)CommonSettingsChecks.background(test,a,false);
        try{
            int first=posts.size();
            tool(true,"action","edit","path",Project.ENTRY,"old","return 4201;","text","return 7;");
            var task=start("编辑 main.cpp，把返回值改为 7。",false);
            var post=held(first,task);
            awake(true,end+" pending");
            long activeAt=SystemClock.elapsedRealtime();
            try{
                away(false);
                if(end==End.TIMEOUT){
                    var transfer=(AiRequestService.AgentTransfer)field(task,"transfer");
                    // Exercise the service callback, without altering system time limits.
                    test.runOnMainSync(()->transfer.owner.onTimeout(transfer.startId,
                        android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC));
                }
                if(end==End.STOP)check(!task.closed&&post.gate.getCount()==1,"stream closed before explicit Stop");
                else{
                    check(post.gate.await(5,TimeUnit.SECONDS),end+" stream stayed open");
                    test.awaitUi(()->task.closed&&!a.operator.active(),end+" interrupted");
                }
            }finally{back(false);}
            awake(end==End.STOP,end+" on return");
            if(end==End.STOP){
                check("STOP".equals(String.valueOf(((View)field(panel,"send")).getTag())),"Stop missing");
                activeAt=SystemClock.elapsedRealtime();
                ui.click("send");
            }
            check(post.gate.await(5,TimeUnit.SECONDS),end+" transfer not closed");
            test.awaitUi(()->task.closed&&!a.operator.active(),end+" cleanup");
            awake(false,end+" closed");
            receipt(first,1,end.name());
            elapsedReceipt(task,activeAt,end.name());
            check(task.totals().tools()==0&&main(()->AFTER.equals(a.current().source())),end+" late edit");
            test.checkpoint("PASS "+end+" held edit discarded without retry");
        }finally{
            if(end==End.OFF)CommonSettingsChecks.background(test,a,true);
        }
    }
    private void chat()throws Exception{
        ui.click("modePicker");test.press(a.getString(R.string.ui_chat_mode));
        int first=posts.size();
        String answer="CHAT-"+UUID.randomUUID();
        replies.add(new Reply(ProviderContract.wire(vendor,obj("action","answer","message",answer).toString(),false),true));
        start("一句话回答。",true);
        var post=held(first,null);
        awake(true,"Chat pending");
        if(vendor==ApiVendor.OPENAI){
            try{away(false);}
            finally{back(false);}
            check(AiRequestService.busy()&&posts.size()==first+1,"Chat not held through Home");
            awake(true,"Chat still active on return");
        }
        try{
            away(false);
            check(post.gate.getCount()==1&&AiRequestService.busy(),"Chat request closed on Home");
            post.gate.countDown();
            test.awaitUi(()->!AiRequestService.busy(),"Chat reply on Home");
            check(!a.foreground(),"Chat returned early");
        }finally{back(false);}
        test.awaitUi(()->!AiRequestService.available(),"Chat receipt consumed");
        awake(false,"Chat completed");
        receipt(first,1,"Chat");
        var chat=new org.json.JSONObject(post.sent.toString("UTF-8"));
        check(!chat.has("tools"),"Chat tool scope");
        if(vendor==ApiVendor.GLM)check(menus.model.equals(chat.getString("model"))&&!chat.has("reasoning_effort")
            &&!chat.has("response_format"),"GLM Chat model or format");
        nextQuestion(answer);
        test.checkpoint("PASS "+vendor.title+" Chat finished offscreen, displayed once");
    }
    private void nextQuestion(String answer)throws Exception{
        test.waitForUiFrame();
        main(()->{
            // The final Chat answer sits below the transcript. Agent answers live inside it.
            String text=CodexUiChecks.text((View)field(panel,"body"));
            check(answer.equals(field(panel,"lastSummary"))&&field(panel,"send")==null&&text.contains(answer)
                &&text.indexOf(answer)==text.lastIndexOf(answer),"missing or repeated Chat reply");
            var footer=(android.view.ViewGroup)field(panel,"footer");
            var next=footer.getChildAt(footer.getChildCount()-1);
            check(next.isShown()&&next.performClick(),"ask more");
            return null;
        });
        test.waitForIdleSync();
    }
    // As in PreviewChecks, override this process's signal only. No OS network or lock settings change.
    private void offline(boolean chat)throws Exception{
        var network=AiRequestService.class.getDeclaredField("online");
        network.setAccessible(true);
        var original=network.get(null);
        var online=new java.util.concurrent.atomic.AtomicBoolean();
        if(chat)CommonSettingsChecks.background(test,a,false);
        network.set(null,(java.util.function.Predicate<android.content.Context>)ignored->online.get());
        try{
            String answer="RESUME-"+UUID.randomUUID();
            String text=chat?obj("action","answer","message",answer).toString():answer;
            int first=posts.size();
            replies.add(new Reply(ProviderContract.wire(vendor,text,false),false));
            var task=start("测试等待后回复。",chat);
            test.awaitUi(()->chat?AiRequestService.status()!=null&&AiRequestService.status().title().contains("等待联网"):
                task.stage==ModelProvider.Stage.OFFLINE&&task.canTransfer(),"offline before first POST");
            check(posts.size()==first,"submitted while offline");
            awake(true,"offline before POST");
            try{
                CommonSettingsChecks.awake(test,a,false);
                awake(false,"disabled during offline task");
                check(StudioActivity.backgroundTasks(a)!=chat,"display toggle changed background permission");
            }finally{CommonSettingsChecks.awake(test,a,true);}
            awake(true,"enabled during offline task");
            try{
                away(false);
                online.set(true);
                if(chat){
                    Thread.sleep(1450);
                    check(!a.foreground()&&AiRequestService.busy()&&posts.size()==first,"Chat sent without permission");
                }else{
                    test.awaitUi(()->task.closed&&!a.operator.active(),"connection recovered offscreen");
                    check(!a.foreground()&&task.totals().posts()==1&&task.totals().reports()==1,"offline retry count");
                }
            }finally{back(false);}
            if(chat)test.awaitUi(()->!AiRequestService.available(),"Chat submitted after foreground");
            awake(false,"offline task finished");
            receipt(first,1,"resume");
            if(chat)nextQuestion(answer);
            else check(feed().contains(answer),"resumed reply missing");
            test.checkpoint(chat?"PASS offline Chat held with global off, one POST after return":
                "PASS Agent resumed from pre-submit offline wait in background, one POST");
        }finally{
            network.set(null,original);
            if(chat)CommonSettingsChecks.background(test,a,true);
        }
    }
    private void quota()throws Exception{
        int first=posts.size();
        replies.add(new Reply("{}",false,429));
        var task=start("测试限额。",false);
        test.awaitUi(()->task.closed&&!a.operator.active(),"provider limit");
        awake(false,"quota failure");
        receipt(first,1,"quota");
        elapsedReceipt(task,sentAt.get(posts.get(first)).at(),"quota");
        var failure=(ModelProvider.Failure)field(task,"failure");
        check(failure!=null&&failure.reason==ModelProvider.Reason.QUOTA&&task.totals().tools()==0&&
            task.totals().reports()==0&&task.totals().posts()==1,"provider limit hidden or repeated");
        test.checkpoint("PASS quota stopped with one POST and no reported usage");
    }
    private void glmResume(AiHistory history,String code,ModelProvider.Reason expected,String old,String value)throws Exception{
        int first=posts.size();
        String source="int main(){return "+value+";}",prompt="把 main.cpp 返回值改为 "+value+"，然后读回核对。";
        String hidden="mock-"+UUID.randomUUID(),done="RESUMED-"+code;
        tool(false,"action","read","path",Project.ENTRY);
        tool(false,"action","edit","path",Project.ENTRY,"old","return "+old+";","text","return "+value+";");
        replies.add(new Reply(obj("error",obj("code",code,"message",hidden)).toString(),false,429));
        var task=start(prompt,false);
        test.awaitUi(()->task.closed&&!a.operator.active(),"GLM "+code);
        receipt(first,3,code);
        elapsedReceipt(task,sentAt.get(posts.get(first+2)).at(),code);
        var failure=(ModelProvider.Failure)field(task,"failure");
        var totals=task.totals();
        String message=feed(),hint=a.getString(expected==ModelProvider.Reason.RATE_LIMIT?R.string.glm_rate_limit:R.string.glm_busy);
        check(failure!=null&&failure.reason==expected&&totals.posts()==3&&totals.tools()==2&&totals.reports()==2
            &&main(()->source.equals(a.current().source()))&&message.contains("GLM "+code)&&message.contains(hint)
            &&!message.contains(hidden),"GLM edit or interruption "+code);
        String id=history.selected(main(()->a.current().key()));
        var rows=AiRequestService.DISK.submit(()->history.turns(id)).get();
        var interrupted=rows.getJSONObject(rows.length()-1);
        check(!history.hasReply()&&interrupted.getBoolean("interrupted")&&prompt.equals(interrupted.getString("user"))
            &&interrupted.getString("usage").contains(a.getString(R.string.ai_usage_partial))
            &&interrupted.getJSONArray("changes").getJSONObject(0).getString("preview").contains(source)
            &&!rows.toString().contains(hidden),"GLM interrupted history "+code);
        String resume=a.getString(R.string.ui_resume_the_interrupted_task_check_current);
        main(()->{
            var button=(View)field(field(panel,"feed"),"resume");
            var input=(EditText)field(panel,"input");
            check(button!=null&&button.isShown()&&button.performClick()&&resume.contentEquals(input.getText())
                &&!a.operator.active()&&posts.size()==first+3,"GLM resume must only prepare a draft");
            return null;
        });
        // No successful run belongs to the resumed task. Report the runtime error, then read the current file.
        tool(false,"action","runtime","op","output_stat","runId","00000000","path","missing.png");
        tool(false,"action","read","path",Project.ENTRY);
        replies.add(new Reply(ProviderContract.wire(vendor,done,false),false));
        var resumed=start(resume,false);
        test.awaitUi(()->resumed.closed&&!a.operator.active(),"GLM manual resume "+code);
        receipt(first+3,3,"manual resume "+code);
        for(int i=first;i<first+6;i++){
            String body=posts.get(i).sent.toString("UTF-8");
            check(menus.model.equals(new org.json.JSONObject(body).getString("model"))&&!body.contains(hidden),
                "GLM model fallback or private error replay");
        }
        String context=posts.get(first+3).sent.toString("UTF-8"),error=posts.get(first+4).sent.toString("UTF-8");
        check(context.contains(prompt)&&context.contains("interrupted")&&context.contains("changed")
            &&error.contains("isError")&&error.contains("本任务无匹配的已完成运行")
            &&posts.get(first+5).sent.toString("UTF-8").contains(source),"GLM context or runtime recovery "+code);
        var saved=AiRequestService.DISK.submit(()->history.turns(id)).get();
        var last=saved.getJSONObject(saved.length()-1);
        check(saved.length()==rows.length()+1&&!last.has("changes")&&!last.optBoolean("interrupted")&&!history.hasReply()
            &&done.equals(last.getString("assistant"))&&feed().contains(done)&&resumed.totals().tools()==2
            &&resumed.totals().reports()==3&&main(()->source.equals(a.current().source())),"GLM replay or lost draft "+code);
        test.checkpoint("PASS GLM "+code+" edit kept, manual resume, stale output error, read back once, same model");
    }
    // Separate instrumentation invocations. Save a real encrypted checkpoint, then reopen
    // its synthetic account in the next process. Never terminate an app or persist a key.
    private void checkpoint(boolean seed,boolean system)throws Exception{
        var previous=panel.engine();
        var source=system?stopProject():new Project("OfflineResumeFixture","cpp",Map.of(Project.ENTRY,BEFORE));
        String prompt="检查当前工程并说明剩余步骤。";
        main(()->{
            // checkpointForAgent creates a named save before the first model request.
            // Recovery must use exactly that fixture, never a replacement draft.
            Project saved=Project.load(a,source.key());
            if(saved!=null){
                check(source.name.equals(saved.name)&&source.sameContents(saved)&&source.id().equals(saved.id()),
                    "fixture project name collision");
            }else check(seed&&!a.getFileStreamPath(source.key()).exists(),"missing or unreadable fixture project");
            if(!system||seed)a.loadDraft(saved==null?source:saved);
            a.ai();return null;
        });
        test.waitForIdleSync();
        try{
            ui.click("builtinTab");menus.option(vendor.title);menus.option("API Key");
            ui.click("modelPicker");menus.choose(menus.model);menus.choose("("+menus.effort+")");
            enter(AgentDriver.Engine.ADK);
            ui.click("account");
            var dialog=(android.app.AlertDialog)field(panel,"popup");
            ui.loginFixture(dialog,ApiChecks.keyField(dialog.getWindow().getDecorView()),ProviderContract.KEY+(system?"system-stop":"agent-recovery"));
            var history=(AiHistory)field(panel,"history");
            check(history.enabled()&&history.list().isEmpty(),"expected disposable checkpoint owner");
            if(seed){
                check(!history.hasReply()&&!AiRequestService.available(),"unexpected prior checkpoint");
                tool(!system,"action","read","path",Project.ENTRY);
                if(system)tool(true,"action","edit","path",Project.ENTRY,"old","return 1701;","text","return 4201;");
                var task=start(prompt,false);
                var post=held(system?1:0,task);
                var data=AiRequestService.DISK.submit(history::loadReply).get();
                check(data.optBoolean("agent")&&data.getString("checkpoint").equals("Agent · "+panel.engine().title)
                    &&data.getString("prompt").equals(prompt)&&data.getString("scope").equals(source.key())
                    &&data.getString("revision").equals(source.id())
                    &&!data.has("project")&&!data.toString().contains(ProviderContract.KEY),"Agent checkpoint missing or unsafe");
                if(system){
                    away(false);
                    receipt(0,2,"system Stop");
                    check(main(()->!a.foreground()&&a.operator.chatting()&&task.canTransfer()&&!task.closed)&&
                        post.gate.getCount()==1&&task.totals().tools()==1&&task.totals().posts()==2&&
                        post.sent.toString("UTF-8").contains(BEFORE)&&source.sameContents(Project.load(a,source.key()))&&
                        source.sameContents(Project.load(a,"work.json")),"expected encrypted, held edit on Home");
                    test.checkpoint("VF_SYSTEM_STOP_READY pid="+android.os.Process.myPid()+" at="+System.currentTimeMillis()+
                        " posts=2 tools=1 pendingEdit=true");
                    post.gate.await(17,TimeUnit.SECONDS);
                    throw new AssertionError("missing host system Stop");
                }
                ui.click("send");
                test.awaitUi(()->task.closed&&!a.operator.active(),"finish held seed");
                check(post.gate.await(5,TimeUnit.SECONDS)&&task.totals().tools()==0,"seed tool escaped Stop");
                receipt(0,1,"seed");
                // Clean Stop discards the checkpoint. Reinstate only the exact saved record
                // to model process loss before the cleanup, leaving no worker running.
                AiRequestService.DISK.submit(()->{history.saveReply(data);return null;}).get();
                check(history.hasReply(),"missing persisted checkpoint");
            }else{
                var progress=(android.widget.TextView)field(panel,"progress");
                var input=(EditText)field(panel,"input");
                test.awaitUi(()->progress.isShown()&&progress.getText().toString().contains("未自动重发")
                    &&prompt.contentEquals(input.getText()),"recovered Agent warning and draft");
                test.waitForUiFrame();
                AiRequestService.DISK.submit(()->{}).get();
                check(main(()->!panel.choices().preview()&&panel.engine()==AgentDriver.Engine.ADK&&
                    ((View)field(panel,"send")).isShown()&&!a.operator.active()&&!AiRequestService.available()&&
                    a.current().sameContents(source))&&!history.hasReply(),"replayed, changed mode or retained checkpoint");
                away(false);
                back(false);
                receipt(0,0,"recovery");
                check(main(()->prompt.contentEquals(input.getText())&&!panel.choices().preview()&&!a.operator.active()),
                    "recovered draft changed on return");
                if(system){
                    check(source.sameContents(Project.load(a,source.key()))&&source.sameContents(Project.load(a,"work.json"))
                        &&main(()->a.current().sameContents(source)&&!a.deviceActive())&&history.list().isEmpty(),
                        "system Stop replayed a write");
                    test.checkpoint("PASS system Stop with REASON_USER_REQUESTED, saved source and work intact, no replay");
                }
                AiRequestService.DISK.submit(()->{history.clear();return null;}).get();
                check(!history.hasReply()&&history.list().isEmpty(),"checkpoint cleanup");
            }
            if(previous!=panel.engine())enter(previous);
            test.checkpoint(seed?"PASS persisted a real Agent checkpoint, one held POST and no tool":
                "PASS restored Agent warning and draft, zero POSTs after relaunch and Home");
        }finally{
            main(()->{a.operator.interrupt("测试结束");vendor.configure(null);ApiVendor.selected=null;return null;});
        }
    }
    private void exercise()throws Exception{
        durations(Locale.SIMPLIFIED_CHINESE,"总用时 0 秒","总用时 59 秒","总用时 59 秒","总用时 1 分 00 秒",
            "总用时 59 分 59 秒","总用时 59 分 59 秒","总用时 1 小时 00 分 00 秒","总用时 1 小时 02 分 03 秒","总用时 25 小时 01 分 01 秒");
        durations(Locale.US,"Elapsed 0 s","Elapsed 59 s","Elapsed 59 s","Elapsed 1 min 00 s",
            "Elapsed 59 min 59 s","Elapsed 59 min 59 s","Elapsed 1 h 00 min 00 s","Elapsed 1 h 02 min 03 s","Elapsed 25 h 01 min 01 s");
        test.checkpoint("PASS 18 localized duration cases, including minute, hour and day boundaries");
        var previous=panel.engine();
        var source=new Project("Off"+Long.toHexString(SystemClock.elapsedRealtimeNanos()),"cpp",Map.of(Project.ENTRY,BEFORE));
        main(()->{
            check(a.approvalMode()==Approval.MANUAL&&!a.operator.active()&&!a.getFileStreamPath(source.key()).exists(),
                "manual mode and new project required");
            a.loadDraft(source);a.ai();return null;
        });
        test.waitForIdleSync();
        try{
            ui.click("builtinTab");menus.option(vendor.title);
            if(vendor==ApiVendor.OPENAI)menus.option("API Key");
            ui.click("modelPicker");menus.choose(menus.model);
            if(vendor==ApiVendor.GEMINI)menus.choose(a.getString(R.string.ui_provider_default));
            if(vendor==ApiVendor.OPENAI||vendor==ApiVendor.DEEPSEEK)menus.choose("("+menus.effort+")");
            if(vendor==ApiVendor.GLM){
                // The resume exercise owns an isolated synthetic history, never a prior UI fixture's account.
                ui.click("account");
                var dialog=(android.app.AlertDialog)field(panel,"popup");
                ui.loginFixture(dialog,ApiChecks.keyField(dialog.getWindow().getDecorView()),ProviderContract.KEY+UUID.randomUUID());
            }else ui.enterKey();
            check(ApiVendor.selected==vendor&&vendor.ready()&&unexpected.get()==0&&
                menus.model.equals(((ModelProvider.Selection)field(panel,"selection")).slug()),"synthetic API not selected");
            var history=(AiHistory)field(panel,"history");
            boolean enabled=history.enabled();
            history.enabled(false);
            try{
                enter(vendor==ApiVendor.GEMINI||vendor==ApiVendor.DEEPSEEK?AgentDriver.Engine.KOOG:AgentDriver.Engine.ADK);
                ui.chooseApproval(Approval.AUTO);
                try{
                    compile(vendor==ApiVendor.CLAUDE||vendor==ApiVendor.DEEPSEEK);
                    interrupt(End.STOP);
                    if(vendor==ApiVendor.GLM){
                        check(history.list().isEmpty()&&!history.hasReply()&&history.selected(source.key()).isEmpty(),
                            "GLM resume requires an empty synthetic account");
                        history.enabled(true);
                        try{
                            glmResume(history,"1302",ModelProvider.Reason.RATE_LIMIT,"4201","4302");
                            glmResume(history,"1305",ModelProvider.Reason.OVERLOADED,"4302","4305");
                            AiRequestService.DISK.submit(()->{history.clear();return null;}).get();
                        }finally{history.enabled(false);}
                    }
                    if(vendor==ApiVendor.OPENAI){
                        interrupt(End.TIMEOUT);
                        interrupt(End.OFF);
                        offline(false);
                        quota();
                    }
                }finally{ui.chooseApproval(Approval.MANUAL);}
                waitRun();
                if(vendor==ApiVendor.OPENAI||vendor==ApiVendor.GLM)question();
                chat();
                if(vendor==ApiVendor.OPENAI)offline(true);
            }finally{history.enabled(enabled);}
            if(previous==AgentDriver.Engine.CODEX&&vendor!=ApiVendor.OPENAI&&vendor!=ApiVendor.DEEPSEEK){
                ui.click("builtinTab");menus.option(ApiVendor.DEEPSEEK.title);
            }
            enter(previous);
            check(a.getSharedPreferences("agent_driver",0).edit().commit(),"restore driver");
        }finally{
            main(()->{a.operator.interrupt("测试结束");vendor.configure(null);ApiVendor.selected=null;return null;});
        }
    }
}
