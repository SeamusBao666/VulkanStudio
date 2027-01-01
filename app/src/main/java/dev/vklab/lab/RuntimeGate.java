package dev.vklab.lab;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.IBinder;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.*;

/** Visible, foreground-only handoff. No service start, install or permission decision here. */
public final class RuntimeGate extends Activity {
    private static final ConcurrentMap<String,CompletableFuture<IBinder>> launches=new ConcurrentHashMap<>();
    private String ticket;
    static RuntimePeer open(Activity editor)throws Exception{
        String key=UUID.randomUUID().toString();
        var reply=new CompletableFuture<IBinder>();
        launches.put(key,reply);
        try{
            editor.runOnUiThread(()->{
                if(!launches.containsKey(key))return;
                try{
                    if(editor.isFinishing()||editor.isDestroyed()||!RuntimePeer.available(editor)||
                       editor instanceof StudioActivity a&&!a.foreground())throw new IOException();
                    editor.startActivity(new Intent(editor,RuntimeGate.class).putExtra("link",key));
                }catch(Exception e){reply.completeExceptionally(new IOException("Unavailable"));}
            });
            return new RuntimePeer(editor,reply.get(30,TimeUnit.SECONDS));
        }finally{launches.remove(key);}
    }
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        ticket=getIntent().getStringExtra("link");
        if(ticket==null||!launches.containsKey(ticket)){finish();return;}
        if(state==null)try{
            if(!RuntimePeer.available(this))throw new IOException();
            startActivityForResult(RuntimePeer.intent(this),1);
        }catch(Exception e){finish();}
    }
    @Override protected void onActivityResult(int request,int code,Intent data){
        super.onActivityResult(request,code,data);
        var pending=launches.get(ticket);
        if(pending!=null&&request==1&&code==RESULT_OK&&data!=null&&data.getExtras()!=null){
            IBinder binder=data.getExtras().getBinder("endpoint");
            if(binder!=null)pending.complete(binder);
        }
        finish();
    }
    @Override protected void onDestroy(){
        if(ticket!=null&&!isChangingConfigurations()){
            var pending=launches.get(ticket);
            if(pending!=null)pending.completeExceptionally(new IOException("Disconnected"));
        }
        super.onDestroy();
    }
}
