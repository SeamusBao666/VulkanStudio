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
    record Reply(String message,Project project,String model,String scope,String revision,Exception error,Transcript transcript){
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
    private static Predicate<Context> online=app->app.getSystemService(ConnectivityManager.class).getActiveNetwork()!=null;
    private final Runnable update=this::updateStatus;
    private static final class Job {
        final int id=++serial;
        final Request input;
        final AiTransfer transfer;
        final StudioAi ai;
        final AiHistory history;
        private String checkpoint="";
        AiRequestService owner;
        int startId;
        volatile boolean saving;
        Job(Context app,Request input){
            this.input=input;
            history=new AiHistory(app,ApiVendor.selected);
            transfer=new AiTransfer(()->online.test(app));
            ai=new StudioAi(input.provider(),transfer);
        }

        // Called only by DISK. Writes are ordered with completion, cancellation and deletion.
        void remember(){
            if(input.conversation().isEmpty())return;
            String state=transfer.checkpoint();
            if(state.equals(checkpoint))return;
            try{
                history.saveReply(obj("checkpoint",state,"at",System.currentTimeMillis(),
                    "prompt",input.prompt(),"scope",input.scope(),"revision",input.revision()));
                checkpoint=state;
            }catch(Exception ignored){ /* A local status write must not interrupt a live request. */ }
        }
    }

    static boolean busy(){return active!=null||restoring;}
    static boolean available(){return busy()||ready!=null;}
    static Request request(){return active==null?null:active.input;}
    static AiTransfer.Status status(){return active==null?null:active.transfer.status();}
    static boolean saving(){return active!=null&&active.saving;}

    static Reply take(AiHistory history){
        Reply result=ready;
        ready=null;
        if(result!=null){
            if(ApiVendor.selected==null)checkedDisk=true;
            DISK.execute(history::forgetReply);
        }
        return result;
    }

    static void restore(Context context){
        if(available())return;
        ApiVendor vendor=ApiVendor.selected;
        if(vendor==null){
            if(!BuildConfig.CHATGPT_PLAN)return;
            var auth=new ChatGptAuth(context);
            if(checkedDisk||!auth.signedIn()||auth.locked())return;
            checkedDisk=true;
        }else if(!vendor.ready())return;
        AiHistory history=new AiHistory(context,vendor);
        if(!history.hasReply())return;
        restoring=true;
        DISK.execute(()->{
            Reply result;
            try{
                JSONObject data=history.loadReply();
                if(data.has("checkpoint")){
                    var at=java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,java.text.DateFormat.SHORT);
                    String info="上次连接已中断 · "+at.format(new java.util.Date(data.getLong("at")))+
                        "\n最后记录："+data.getString("checkpoint")+
                        "\n无法查询原任务，未自动重发。重新发送可能重复消耗额度，请重新核对附件。";
                    result=new Reply(data.getString("prompt"),null,"",data.getString("scope"),
                        data.getString("revision"),new IOException(info));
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

    static boolean send(Context context,Request request){
        if(available())return false;
        Job job=active=new Job(context.getApplicationContext(),request);
        try{
            if(context.startForegroundService(new Intent(context,AiRequestService.class)
                .putExtra("turn",job.id))!=null)return true;
        }catch(RuntimeException unavailable){ /* No POST was attempted. */ }
        active=null;
        return false;
    }

    static void cancel(){
        Job job=active;
        if(job==null||job.saving)return;
        job.transfer.cancel();
        job.ai.cancel();
        if(!job.input.conversation().isEmpty())DISK.execute(job.history::forgetReply);
        finish(job,null);
    }

    private static void finish(Job job,Reply reply){
        if(active!=job)return;
        job.ai.cancel();
        active=null;
        ready=reply;
        if(job.owner!=null){
            MAIN.removeCallbacks(job.owner.update);
            job.owner.stopForeground(STOP_FOREGROUND_REMOVE);
            job.owner.stopSelf(job.startId);
        }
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
            .setSmallIcon(R.drawable.ic_ai_request).setContentTitle(progress==null?getString(R.string.app_name):progress.title())
            .setOnlyAlertOnce(true).setContentText(progress==null?getString(R.string.ai_notification_progress):progress.detail()).setContentIntent(open).setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE).build();
    }

    @Override public int onStartCommand(Intent intent,int flags,int startId){
        Job job=active;
        try{
            startForeground(41,notification(),ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        }catch(RuntimeException denied){
            if(job!=null)finish(job,Reply.failure(new IOException("系统未允许启动后台传输，请回到前台重试。")));
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        if(job==null||intent==null||intent.getIntExtra("turn",-1)!=job.id){
            if(job==null)stopSelf(startId);
        }else if(job.owner==null){
            job.owner=this;
            job.startId=startId;
            AiHistory history=job.history;
            MAIN.postDelayed(update,5000);
            DISK.execute(()->{
                if(active!=job)return;
                try{
                    JSONArray rows=history.turns(job.input.conversation());
                    job.remember();
                    new Thread(()->generate(job,rows,history),"StudioAI").start();
                }catch(Exception e){
                    MAIN.post(()->finish(job,Reply.failure(new IOException("读取对话失败。请新建对话或关闭记录后发送。"))));
                }
            });
        }
        return START_NOT_STICKY;
    }

    private void generate(Job job,JSONArray rows,AiHistory history){
        Request input=job.input;
        try{
            if(input.code())input.source().check();
            var selection=new AiPackage(input.prompt(),input.source(),input.log(),input.images());
            if(active!=job)return;
            job.transfer.awaitNetwork();
            job.transfer.stage(Stage.AUTH);
            Project.Incoming answer=job.ai.ask(selection,input.source(),input.state(),input.choice(),rows,input.selectedSkills());
            // A question about a pending draft can yield just an answer. Keep the draft and its
            // original binding. For a chain of edits compare the whole candidate to the editor.
            Project project=answer.project()==null?input.draft():answer.project();
            boolean bound=answer.patch()||answer.project()==null&&input.draftBound();
            Reply result=new Reply(answer.message(),project,job.ai.modelName()+" · 思考 "+CodexPanel.level(this,input.choice().effort()),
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
        if(job.input.conversation().isEmpty()){finish(job,result);return;}
        job.saving=true;
        job.transfer.stage(Stage.SAVING);
        DISK.execute(()->{
            try{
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

    private void interrupted(String reason){
        Job job=active;
        if(job!=null&&job.owner==this&&!job.saving){
            job.transfer.cancel();
            job.ai.cancel();
            finish(job,new Reply(job.input.prompt(),null,"",job.input.scope(),job.input.revision(),
                new IOException(reason+"，未自动重发。")));
        }
    }
    @Override public void onTimeout(int startId,int type){
        interrupted("系统后台传输时间已用完");
        stopSelf();
    }
    @Override public void onDestroy(){
        interrupted("系统停止了后台传输");
        super.onDestroy();
    }
}
