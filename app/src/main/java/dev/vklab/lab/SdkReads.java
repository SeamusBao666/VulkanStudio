package dev.vklab.lab;

import android.os.Handler;
import org.json.JSONObject;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import static dev.vklab.lab.Protocol.obj;

/** Only immutable APK header queries may overlap. All admission and completion runs on main.
 * Keep two of LocalBridge's four workers free for the event stream and control requests. */
final class SdkReads {
    private static final int LIMIT=StudioActionSchema.SDK_CONCURRENCY;
    private static final ThreadPoolExecutor workers=new ThreadPoolExecutor(LIMIT,LIMIT,30,TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(LIMIT),job->new Thread(job,"Studio-SDK"));
    static {workers.allowCoreThreadTimeOut(true);}
    interface Reader { JSONObject query(JSONObject command)throws IOException; }
    private final Handler main;
    private final Map<LocalBridge.Reply,FutureTask<Void>> pending=new IdentityHashMap<>();
    SdkReads(Handler main){this.main=main;}

    static boolean supports(String op){return StudioActionSchema.parallel(op);}
    boolean busy(){return !pending.isEmpty();}
    boolean accepts(String op){return !busy()||supports(op)&&pending.size()<LIMIT;}

    void start(JSONObject command,LocalBridge.Reply reply,Reader reader,Consumer<JSONObject> complete){
        var work=new FutureTask<Void>(()->{
            JSONObject result;
            try{result=reader.query(command);}
            catch(Exception failure){
                String why=failure instanceof IOException?Objects.toString(failure.getMessage(),"读取失败"):"读取失败";
                result=obj("status","error","error",StudioActions.clip(why,300));
            }
            JSONObject value=result;
            main.post(()->{
                if(pending.remove(reply)!=null&&reply.active())complete.accept(value);
            });
            return null;
        });
        pending.put(reply,work);
        reply.onCancel(()->cancel(reply));
        try{workers.execute(work);}
        catch(RejectedExecutionException full){
            cancel(reply);
            reply.error("SDK 查询繁忙，请稍后重试");
        }
    }
    private void cancel(LocalBridge.Reply reply){
        var work=pending.remove(reply);
        if(work!=null){work.cancel(true);workers.remove(work);}
    }
    void cancelAll(String reason){
        for(var reply:List.copyOf(pending.keySet())){
            cancel(reply);
            if(reply.active())reply.error(reason);
        }
    }
}
