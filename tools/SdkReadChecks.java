package dev.vklab.lab;

import android.content.res.AssetManager;
import android.os.Handler;
import java.util.List;
import java.util.concurrent.*;
import org.json.JSONObject;
import static dev.vklab.lab.Protocol.obj;
import static java.util.concurrent.TimeUnit.SECONDS;

/** Host check using the debug build's actual header ZIP. The device test also covers grants and HTTP. */
public final class SdkReadChecks {
    private static final Handler ui=new Handler();
    private static final SdkReads reads=new SdkReads(ui);
    private static final AssetManager assets=new AssetManager();
    private static final class Request implements LocalBridge.Reply {
        final CompletableFuture<JSONObject> result=new CompletableFuture<>();
        Runnable timeout;
        public boolean active(){return !result.isDone();}
        public void onCancel(Runnable cancel){timeout=cancel;}
        public void error(String message){json(obj("error",message));}
        public void json(JSONObject value){check(result.complete(value));}
        public void png(android.graphics.Bitmap bitmap){throw new AssertionError();}
    }
    private static void check(boolean ok){if(!ok)throw new AssertionError();}
    private static void onMain(Runnable f)throws Exception{
        var task=new FutureTask<Void>(f,null);
        ui.post(task);task.get(5,SECONDS);
    }
    public static void main(String[] args)throws Exception{
        var search=obj("action","sdk_search","path","openxr/","text","xrCreateInstance(");
        var hit=SdkHeaders.query(assets,search).getJSONArray("matches").getJSONObject(0);
        var unicode=obj("action","sdk_search","path","studio_input.hpp","text","🚀".repeat(160));
        check(SdkHeaders.query(assets,StudioActionSchema.parse(unicode.toString())).getJSONArray("matches").length()==0);
        var read=obj("action","sdk_read","path",hit.getString("path"),"line",hit.getInt("line"));
        var first=new Request();
        var second=new Request();
        var entered=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        onMain(()->reads.start(search,first,c->{
            JSONObject value=SdkHeaders.query(assets,c);
            entered.countDown();
            try{check(release.await(10,SECONDS));}catch(InterruptedException e){throw new AssertionError(e);}
            return value;
        },first::json));
        check(entered.await(5,SECONDS));
        onMain(()->{
            for(String op:List.of("read","sdk_list","write","run","ui_list","done",""))check(!reads.accepts(op));
            check(reads.accepts("sdk_search")&&reads.accepts("sdk_read"));
            reads.start(read,second,c->SdkHeaders.query(assets,c),second::json);
            check(!reads.accepts("sdk_search"));
        });
        check(second.result.get(5,SECONDS).getString("text").startsWith("XRAPI_ATTR XrResult XRAPI_CALL xrCreateInstance("));
        check(!first.result.isDone());
        release.countDown();
        check(first.result.get(5,SECONDS).getJSONArray("matches").getJSONObject(0).similar(hit));
        var late=new java.util.concurrent.atomic.AtomicInteger();
        for(int i=0;i<20;i++){
            boolean revoke=i%2==0;
            var request=new Request();
            var started=new CountDownLatch(1);
            var interrupted=new CountDownLatch(1);
            onMain(()->reads.start(read,request,c->{
                started.countDown();
                try{new CountDownLatch(1).await(5,SECONDS);}
                catch(InterruptedException e){interrupted.countDown();}
                return SdkHeaders.query(assets,c);
            },ignored->late.incrementAndGet()));
            check(started.await(5,SECONDS));
            onMain(()->{
                if(revoke)reads.cancelAll("revoked");
                else{request.result.cancel(false);request.timeout.run();}
                check(!reads.busy());
            });
            check(interrupted.await(5,SECONDS));
            check(request.result.isCancelled()!=revoke);
        }
        onMain(()->check(late.get()==0&&!reads.busy()));
    }
}
