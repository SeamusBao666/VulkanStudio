package dev.vklab.lab;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.IBinder;
import java.io.IOException;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.concurrent.*;

/** One foreground handshake per user request at most. This gate never sends a task. */
public final class RuntimeGate extends Activity {
    private record Pending(BooleanSupplier active,Supplier<Intent> entry,boolean returnsEndpoint,
                           CompletableFuture<IBinder> reply){}
    private static final ConcurrentMap<String,Pending> launches=new ConcurrentHashMap<>();
    private static final ConcurrentMap<String,RuntimeManager.Status> failures=new ConcurrentHashMap<>();
    private String ticket;
    interface Bind<T> { T open(IBinder token,boolean direct)throws Exception; }
    static void lost(Context a,String kind){
        if(!BuildConfig.DSH_STANDALONE)return;
        var state=RuntimeManager.installed(a,kind);
        if(state.trusted()&&state.enabled())failures.put(kind,state);
    }
    static boolean failed(Context a,String kind){
        var prior=failures.get(kind);
        if(prior==null)return false;
        if(prior.equals(RuntimeManager.installed(a,kind)))return true;
        failures.remove(kind,prior);
        return false;
    }
    static RuntimePeer open(Activity editor)throws Exception{return open(editor,()->true);}
    static RuntimePeer open(Activity editor,BooleanSupplier active)throws Exception{
        return open(editor,"runtime",active,()->RuntimePeer.canBind(editor),
            ()->RuntimePeer.available(editor)?RuntimePeer.intent(editor):null,
            (token,direct)->new RuntimePeer(editor,token));
    }
    static <T extends AutoCloseable> T open(Activity editor,String kind,BooleanSupplier active,
            BooleanSupplier ready,Supplier<Intent> entry,Bind<T> bind)throws Exception{
        try{
            boolean direct=ready.getAsBoolean();
            while(true){
                var token=handoff(editor,active,entry,direct,"runtime".equals(kind));
                try{
                    T lease=bind.open(token,direct);
                    if(!active.getAsBoolean()||Thread.currentThread().isInterrupted()){
                        lease.close();
                        throw new InterruptedException();
                    }
                    failures.remove(kind);
                    return lease;
                }catch(RuntimePeer.NeedsForeground blocked){
                    // Retry only a rejected bind or deadline, before requesting any endpoint or job.
                    if(!direct)throw blocked;
                    direct=false;
                }
            }
        }catch(Exception blocked){
            if(active.getAsBoolean()&&!Thread.currentThread().isInterrupted()&&
               !(blocked instanceof InterruptedException)&&!(blocked instanceof CancellationException))lost(editor,kind);
            throw blocked;
        }
    }
    private static IBinder handoff(Activity editor,BooleanSupplier active,Supplier<Intent> entry,
                                    boolean direct,boolean endpoint)throws Exception{
        if(!active.getAsBoolean()||Thread.currentThread().isInterrupted())throw new InterruptedException();
        String key=UUID.randomUUID().toString();
        var reply=new CompletableFuture<IBinder>();
        launches.put(key,new Pending(active,entry,endpoint,reply));
        try{
            editor.runOnUiThread(()->{
                if(!launches.containsKey(key))return;
                try{
                    if(!active.getAsBoolean()||editor.isFinishing()||editor.isDestroyed()||
                       editor instanceof StudioActivity a&&!a.foreground())throw new IOException();
                    if(direct)reply.complete(null);
                    else editor.startActivity(new Intent(editor,RuntimeGate.class).putExtra("link",key));
                }catch(Exception e){reply.completeExceptionally(new IOException("Unavailable"));}
            });
            var token=reply.get(30,TimeUnit.SECONDS);
            if(!active.getAsBoolean()||Thread.currentThread().isInterrupted())throw new InterruptedException();
            return token;
        }finally{launches.remove(key);}
    }
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        ticket=getIntent().getStringExtra("link");
        var p=ticket==null?null:launches.get(ticket);
        if(p==null||!p.active.getAsBoolean()){finish();return;}
        if(state==null)try{
            Intent entry=p.entry.get();
            if(entry==null)throw new IOException();
            startActivityForResult(entry,1);
        }catch(Exception e){finish();}
    }
    @Override protected void onActivityResult(int request,int code,Intent data){
        super.onActivityResult(request,code,data);
        var p=ticket==null?null:launches.get(ticket);
        if(p!=null&&request==1&&p.active.getAsBoolean()){
            // DSH Open only clears the stopped state. Its signed service must still bind.
            if(!p.returnsEndpoint)p.reply.complete(null);
            else if(code==RESULT_OK&&data!=null&&data.getExtras()!=null){
                IBinder binder=data.getExtras().getBinder("endpoint");
                if(binder!=null)p.reply.complete(binder);
            }
        }
        finish();
    }
    @Override protected void onDestroy(){
        if(ticket!=null&&!isChangingConfigurations()){
            var pending=launches.get(ticket);
            if(pending!=null)pending.reply.completeExceptionally(new IOException("Disconnected"));
        }
        super.onDestroy();
    }
}
