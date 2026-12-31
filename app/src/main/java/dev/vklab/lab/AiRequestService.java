package dev.vklab.lab;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import java.util.List;
import android.os.*;
import java.io.IOException;
import java.util.concurrent.*;
import java.util.function.Predicate;
import android.net.ConnectivityManager;
import dev.vklab.lab.ModelProvider.Stage;
import org.json.*;
import dev.vklab.lab.ModelProvider.Selection;
import static dev.vklab.lab.Protocol.obj;

/** One explicitly submitted turn in the host process. No credentials, source or chat in intents. */
public final class AiRequestService extends Service {
    private static final String CHANNEL="ai_transfer";
    static final String OPEN="dev.vklab.lab.SHOW_REPLY";
    static final ExecutorService DISK=Executors.newSingleThreadExecutor(r->new Thread(r,"Studio-History"));
    private static final Handler MAIN=new Handler(Looper.getMainLooper());

    record Request(String prompt,Project source,String state,String log,List<AiImage> images,ModelProvider.Factory provider,
                   Selection choice,String modelTitle,String scope,String revision,String conversation,JSONArray selectedSkills,
                   Object workspace,Project draft,boolean draftBound){
        Request{images=List.copyOf(images);}
        boolean code(){return source!=null;}
    }
    record Transcript(String prompt,JSONArray previous,List<AiImage> images,Object workspace,JSONArray edits,boolean bound){}
    record Reply(String message,Project project,String model,String scope,String revision,Exception error,Transcript transcript,boolean agent){
        Reply(String message,Project project,String model,String scope,String revision,Exception error,Transcript transcript){
            this(message,project,model,scope,revision,error,transcript,false);
        }
        Reply(String message,Project project,String model,String scope,String revision,Exception error){
            this(message,project,model,scope,revision,error,null);
        }
        static Reply failure(Exception e){return new Reply("",null,"","","",e);}
    }
    // Ownership changes only on main. Workers can see cancellation before opening the connection.
    private static volatile Job active;
    private static boolean restoring,checkedDisk;
    private static Reply ready;
    private static int serial;
    private static volatile Predicate<Context> online=app->app.getSystemService(ConnectivityManager.class).getActiveNetwork()!=null;
    static boolean online(Context app){
        try{return online.test(app);}
        catch(RuntimeException unavailable){return true;} // The provider still checks actual connectivity.
    }
    private final Runnable update=this::updateStatus;
    private static final class Job {
        final ApiVendor vendor=ApiVendor.selected;
        final boolean local=LocalProfile.active();
        final ChatGptAuth auth;
        final long session;
        final Context app;
        final Request input;
        final AiTransfer transfer;
        final StudioAi ai;
        final AiHistory history;
        private String checkpoint="";
        AiRequestService owner;
        // A Chat turn can outlive the page or the Activity that sent it.
        java.lang.ref.WeakReference<StudioActivity> editor;
        int startId,serviceId;
        boolean foreground;
        volatile boolean saving;
        Job(Context app,Request input){
            this.app=app;
            this.input=input;
            auth=vendor==null&&!local?new ChatGptAuth(app):null;
            session=local?LocalProfile.epoch():vendor==null?auth.planSession():vendor.generation();
            var store=new AiHistory(app,vendor);
            if(!input.conversation().isEmpty())try{store=store.scoped();}catch(IOException unavailable){
                // Do not create a history slot for a different login.
                throw new IllegalStateException("账号已变化，请重新登录。");
            }
            history=store;
            transfer=new AiTransfer(()->local||online(app),local);
            ai=new StudioAi(input.provider(),transfer);
        }
        boolean sameSession(){
            if(local!=LocalProfile.active())return false;
            if(local)return session==LocalProfile.epoch()&&LocalModel.ready(app);
            return session>=0&&(vendor==null?session==auth.planSession():vendor.ready()&&session==vendor.generation());
        }
        boolean authorized(){return ApiVendor.selected==vendor&&sameSession();}
        boolean allowed(){
            return StudioActivity.backgroundTasks(app)&&authorized()&&
                (local||vendor!=null||Boolean.TRUE.equals(auth.backgroundChoice()));
        }
        void release(){
            serviceId=0; // A queued onStartCommand must not attach to a later grant.
            if(owner==null)return;
            MAIN.removeCallbacks(owner.update);
            owner.stopForeground(STOP_FOREGROUND_REMOVE);
            owner.stopSelf(startId);
            owner=null;
        }

        // Called only by DISK. Writes are ordered with completion, cancellation and deletion.
        void remember(){
            if(input.conversation().isEmpty()||!sameSession())return;
            String state=transfer.checkpoint();
            if(state.equals(checkpoint))return;
            try{
                history.saveReply(obj("checkpoint",state,"at",System.currentTimeMillis(),
                    "prompt",input.prompt(),"scope",input.scope(),"revision",input.revision()));
                checkpoint=state;
            }catch(Exception ignored){ /* A local status write must not interrupt a live request. */ }
        }
    }

    // An Agent owns its driver and stream. This service only keeps that same task
    // visible to Android. It must never enqueue a Chat turn or restart a driver.
    private static volatile AgentTransfer agent;
    static final class AgentTransfer {
        final int id=++serial;
        final Runnable interrupted;
        volatile AiRequestService owner;
        int startId;
        AgentTransfer(Runnable interrupted){this.interrupted=interrupted;}
        boolean ready(){return agent==this&&owner!=null;}
        void close(){
            if(agent!=this)return;
            agent=null;
            if(owner!=null){
                owner.stopForeground(STOP_FOREGROUND_REMOVE);
                owner.stopSelf(startId);
                owner=null;
            }
        }
    }
    static AgentTransfer supportAgent(Context context,Runnable interrupted){
        if(available()||agent!=null||!StudioActivity.backgroundTasks(context)||
            !(context instanceof StudioActivity a)||!a.foreground())return null;
        var transfer=agent=new AgentTransfer(interrupted);
        try{
            if(context.startForegroundService(new Intent(context,AiRequestService.class)
                .putExtra("turn",transfer.id))!=null)return transfer;
        }catch(RuntimeException denied){ /* Foreground-only execution remains available. */ }
        agent=null;
        return null;
    }
    private void agentInterrupted(){
        var transfer=agent;
        if(transfer==null)return;
        transfer.close();
        transfer.interrupted.run();
    }

    static boolean busy(){return active!=null||restoring;}
    static boolean available(){return busy()||ready!=null;}
    static Request request(){Job job=active;return job==null?null:job.input;}
    static AiTransfer.Status status(){Job job=active;return job==null?null:job.transfer.status(job.app);}
    static boolean saving(){Job job=active;return job!=null&&job.saving;}

    static void planChanged(){checkedDisk=false;}

    static Reply take(AiHistory history){
        Reply result=ready;
        ready=null;
        if(result!=null){
            if(ApiVendor.selected==null)checkedDisk=true;
            try{DISK.execute(history.scoped()::forgetReply);}
            catch(IOException locked){ /* Never delete another account's pending reply. */ }
        }
        return result;
    }

    static void restore(Context context){
        if(available()||agent!=null||context instanceof StudioActivity a&&a.operator!=null&&a.operator.chatting())return;
        ApiVendor vendor=ApiVendor.selected;
        boolean local=LocalProfile.active();
        if(local){
            if(checkedDisk||!LocalModel.ready(context))return;
            checkedDisk=true;
        }else if(vendor==null){
            if(!BuildConfig.CHATGPT_PLAN)return;
            var auth=new ChatGptAuth(context);
            if(checkedDisk||!auth.signedIn()||auth.locked())return;
            checkedDisk=true;
        }else if(!vendor.ready())return;
        AiHistory history;
        try{history=new AiHistory(context,vendor).scoped();}
        catch(IOException locked){checkedDisk=false;return;}
        if(!history.hasReply())return;
        restoring=true;
        DISK.execute(()->{
            // A completed Agent may already have queued cleanup on this same executor.
            if(!history.hasReply()){MAIN.post(()->restoring=false);return;}
            Reply result;
            try{
                JSONObject data=history.loadReply();
                if(data.has("checkpoint")){
                    var at=java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,java.text.DateFormat.SHORT);
                    boolean wasAgent=data.optBoolean("agent",false);
                    String info=(local?"上次本地任务未完成，可能被系统终止 · ":"上次连接已中断 · ")+at.format(new java.util.Date(data.getLong("at")))+
                        "\n最后记录："+data.getString("checkpoint")+
                        (wasAgent||local?"\n未自动重发或重复执行工具。请先核对已完成的操作和工程修改，再描述剩余任务。":
                            "\n无法查询原任务，未自动重发。重新发送可能重复消耗额度，请重新核对附件。");
                    result=new Reply(data.getString("prompt"),null,"",data.getString("scope"),
                        data.getString("revision"),new IOException(info),null,wasAgent);
                }else{
                    Project p=data.has("project")?Project.local(data.getJSONObject("project")):null;
                    JSONArray previous=new JSONArray();
                    // The pending result can survive a process restart, even if appending its turn failed.
                    try{
                        JSONArray saved=history.turns(data.optString("conversation"));
                        int end=Math.min(saved.length(),data.optInt("previous"));
                        for(int i=0;i<end;i++)previous.put(saved.get(i));
                    }catch(Exception ignored){} // Still recover the answer if history is unavailable.
                    result=new Reply(data.getString("message"),p,data.getString("model"),
                        data.getString("scope"),data.getString("revision"),null,new Transcript(data.optString("prompt"),
                            previous,List.of(),null,null,data.optBoolean("bound",true)));
                }
            }catch(Exception e){
                result=Reply.failure(new IOException("无法读取上次回复，未重新发送。"));
            }
            Reply reply=result;
            MAIN.post(()->{restoring=false;ready=reply;});
        });
    }

    static boolean send(StudioActivity a,Request request){
        if(!a.foreground()||available()||agent!=null)return false;
        Job job;
        try{job=new Job(a.getApplicationContext(),request);}
        catch(IllegalStateException unavailable){return false;}
        if(!job.authorized()){job.ai.cancel();return false;}
        active=job;
        backgroundChanged(a);
        // Schedule exactly once. Service starts and activity recreation only change eligibility.
        DISK.execute(()->{
            if(active!=job)return;
            try{
                JSONArray rows=job.history.turns(job.input.conversation());
                job.remember();
                new Thread(()->generate(job,rows,job.history),"StudioAI").start();
            }catch(Exception e){
                MAIN.post(()->finish(job,Reply.failure(new IOException("读取对话失败。请新建对话或关闭记录后发送。"))));
            }
        });
        return true;
    }

    static boolean backgroundReady(){return active!=null&&active.owner!=null;}

    static void backgroundChanged(StudioActivity a){
        if(!a.foreground()){paused();return;}
        Job job=active;
        if(job==null)return;
        job.editor=new java.lang.ref.WeakReference<>(a);
        a.chatActivityChanged();
        if(job.saving)return;
        job.foreground=true;
        if(!job.authorized()){interrupt(job,"当前账号授权已更改");return;}
        if(!job.allowed())job.release();
        else if(job.serviceId==0){
            job.serviceId=++serial;
            try{
                if(a.startForegroundService(new Intent(a,AiRequestService.class)
                    .putExtra("turn",job.serviceId))==null)job.serviceId=0;
            }catch(RuntimeException denied){job.serviceId=0;}
        }
        // A fast Home while Android is still creating the service must not race the first POST.
        if(job.serviceId!=0&&job.owner==null)job.transfer.pause();
        else job.transfer.resume();
    }

    static void paused(){
        Job job=active;
        if(job==null||job.saving)return;
        job.foreground=false;
        if(!job.allowed())job.release();
        if(job.owner==null&&!job.transfer.pause())interrupt(job,"当前请求无法在后台继续");
    }

    private static void interrupt(Job job,String reason){
        job.transfer.cancel();
        if(!job.input.conversation().isEmpty())DISK.execute(job::remember);
        finish(job,new Reply(job.input.prompt(),null,"",job.input.scope(),job.input.revision(),
            new IOException(reason+"，未自动重发。"+(!job.local&&job.transfer.submissionStarted()?"再次发送可能重复消耗额度。":""))));
    }

    static void cancel(){
        Job job=active;
        if(job==null||job.saving)return;
        job.transfer.cancel();
        if(!job.input.conversation().isEmpty())DISK.execute(()->{
            if(job.sameSession())job.history.forgetReply();
        });
        finish(job,null);
    }

    private static void finish(Job job,Reply reply){
        if(active!=job)return;
        job.ai.cancel();
        active=null;
        var editor=job.editor==null?null:job.editor.get();
        if(editor!=null&&!editor.isDestroyed())editor.chatActivityChanged();
        // A refresh may invalidate the account between a worker finishing and this callback.
        ready=reply!=null&&!job.authorized()?Reply.failure(new IOException(job.local?"本地模型或任务已更改，请重新确认。":"当前账号授权已更改，请重新确认登录。")):reply;
        job.release();
    }

    @Override public IBinder onBind(Intent intent){return null;}

    private void updateStatus(){
        Job job=active;
        if(job==null||job.owner!=this||job.saving)return;
        if(!job.input.conversation().isEmpty())DISK.execute(()->{
            if(active==job&&!job.saving)job.remember();
        });
        var manager=getSystemService(NotificationManager.class);
        try{
            if(manager.areNotificationsEnabled())manager.notify(41,notification());
        }catch(RuntimeException ignored){ /* The transfer is independent of notification visibility. */ }
        MAIN.postDelayed(update,5000);
    }

    private Notification notification(){
        NotificationManager manager=getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL,getString(R.string.ai_notification_channel),NotificationManager.IMPORTANCE_LOW));
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,StudioActivity.class).setAction(OPEN),
            PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        var progress=status();
        return new Notification.Builder(this,CHANNEL)
            .setSubText(progress==null?null:getString(R.string.ai_notification_progress))
            .setSmallIcon(R.drawable.ic_ai_request).setContentTitle(progress==null?getString(R.string.app_name):progress.title())
            .setOnlyAlertOnce(true).setContentText(progress==null?getString(R.string.ai_notification_progress):progress.detail()).setContentIntent(open).setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE).build();
    }

    @Override public int onStartCommand(Intent intent,int flags,int startId){
        Job job=active;
        int id=intent==null?-1:intent.getIntExtra("turn",-1);
        boolean chat=job!=null&&job.serviceId!=0&&job.serviceId==id;
        boolean task=agent!=null&&agent.id==id;
        // Even a superseded startForegroundService intent must meet Android's promotion deadline.
        try{
            startForeground(41,notification(),ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        }catch(RuntimeException denied){
            if(task)agentInterrupted();
            if(chat){
                job.serviceId=0;
                if(job.foreground)job.transfer.resume();
                else paused();
            }
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        if(!chat&&!task){
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        if(task){
            agent.startId=startId;
            agent.owner=this;
        }else{
            job.startId=startId;
            job.owner=this;
            if(!job.allowed()){
                job.release();
                if(!job.authorized())interrupt(job,"当前账号授权已更改");
                else if(job.foreground)job.transfer.resume();
                else paused();
            }else{
                job.transfer.resume();
                MAIN.postDelayed(update,5000);
            }
        }
        return START_NOT_STICKY;
    }

    private static void generate(Job job,JSONArray rows,AiHistory history){
        Request input=job.input;
        try{
            if(input.code())input.source().check();
            var selection=new AiPackage(input.prompt(),input.source(),input.log(),input.images());
            if(active!=job)return;
            job.transfer.prepare();
            Project.Incoming answer=job.ai.ask(selection,input.source(),input.state(),input.choice(),rows,input.selectedSkills());
            // A question about a pending draft can yield just an answer. Keep the draft and its
            // original binding. For a chain of edits compare the whole candidate to the editor.
            Project project=answer.project()==null?input.draft():answer.project();
            boolean bound=answer.patch()||answer.project()==null&&input.draftBound();
            Reply result=new Reply(answer.message(),project,job.local?job.ai.modelName():
                job.ai.modelName()+" · 思考 "+CodexPanel.level(job.app,input.choice().effort()),
                input.scope(),input.revision(),null,new Transcript(input.prompt(),rows,input.images(),input.workspace(),
                    input.draft()==null?answer.edits():null,bound));
            MAIN.post(()->complete(job,result,history));
        }catch(Exception e){
            MAIN.post(()->{
                if(active!=job)return;
                if(!input.conversation().isEmpty())DISK.execute(job::remember);
                Exception failure=e;
                if(e instanceof ModelProvider.Failure f&&job.transfer.submissionStarted()&&f.reason==ModelProvider.Reason.INTERRUPTED){
                    failure=new IOException(f.getMessage()+"\n最后记录："+job.transfer.checkpoint()+
                        "\n未自动重发。再次发送会创建新任务。");
                }
                finish(job,new Reply(input.prompt(),null,"",input.scope(),input.revision(),failure));
            });
        }
    }

    private static void complete(Job job,Reply result,AiHistory history){
        if(active!=job)return;
        if(!job.authorized()){finish(job,Reply.failure(new IOException("当前账号授权已更改")));return;}
        if(job.input.conversation().isEmpty()){finish(job,result);return;}
        job.saving=true;
        job.transfer.stage(Stage.SAVING);
        DISK.execute(()->{
            try{
                if(!job.sameSession()){
                    MAIN.post(()->finish(job,Reply.failure(new IOException("当前账号授权已更改"))));
                    return;
                }
                history.saveReply(obj("message",result.message(),"model",result.model(),"scope",result.scope(),
                    "prompt",job.input.prompt(),"conversation",job.input.conversation(),"previous",result.transcript().previous().length(),
                    "revision",result.revision(),"bound",result.transcript().bound(),"project",result.project()==null?null:result.project().json()));
                history.append(job.input.conversation(),job.input.prompt(),result.message());
                MAIN.post(()->finish(job,result));
            }catch(Exception e){
                MAIN.post(()->finish(job,new Reply(result.message(),result.project(),
                    result.model()+" · 本机记录未完整保存",result.scope(),result.revision(),null,result.transcript())));
            }
        });
    }

    private void interrupted(int startId,String reason){
        if(agent!=null&&agent.owner==this&&(startId==0||agent.startId==startId))agentInterrupted();
        Job job=active;
        if(job==null||job.owner!=this||startId!=0&&job.startId!=startId)return;
        job.release();
        if(!job.saving&&!job.foreground&&!job.transfer.pause())interrupt(job,reason);
    }
    @Override public void onTimeout(int startId,int type){
        interrupted(startId,"系统后台传输时间已用完");
        stopSelf(startId);
    }
    @Override public void onDestroy(){
        interrupted(0,"系统停止了后台传输");
        super.onDestroy();
    }
}
