package dev.vklab.lab;

import android.app.Activity;
import android.content.Intent;
import android.os.*;

/** One VR window, independent of the lifetime of the flat program. All transitions run on main. */
abstract class XrVisit {
    private final Activity host;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final Messenger inbox=new Messenger(new Handler(Looper.getMainLooper(),this::receive));
    private final IBinder.DeathRecipient death=()->handler.post(this::disconnected);
    private final Runnable timeout;
    private Messenger activity;
    private String attachedRun;
    private boolean closed;
    boolean cancelling;
    private long readyAt,hostCpuAtReady;

    private final boolean editorControls;
    XrVisit(Activity host,boolean editorControls){
        this.editorControls=editorControls;
        this.host=host;
        timeout=()->finish(host.getString(R.string.ui_vr_window_unavailable),false);
    }
    abstract void onReady();
    abstract void onClosed(String issue,boolean disconnected);
    final boolean ready(){return activity!=null;}
    final void open(){
        Intent i=new Intent(host,XrRunActivity.class).setAction(Intent.ACTION_MAIN)
            .addCategory(XrRunActivity.HMD).putExtra("editor",inbox).putExtra("editorControls",editorControls);
        handler.postDelayed(timeout,120000);
        try{host.startActivity(i);}
        catch(RuntimeException e){finish(host.getString(R.string.ui_cannot_open_vr_window)+e.getMessage(),false);}
    }
    private boolean awake;
    final void requestAwake(boolean enabled){
        if(!editorControls||!ready()||cancelling||awake==enabled)return;
        awake=enabled;
        try{activity.send(Message.obtain(null,XrRunActivity.AWAKE,enabled?1:0,0));}
        catch(RemoteException e){disconnected();}
    }
    final void attach(String runId){
        if(!ready()||cancelling||runId.equals(attachedRun))return;
        Message m=Message.obtain(null,XrRunActivity.ATTACH);
        m.getData().putString("runId",runId);
        try{activity.send(m);attachedRun=runId;}
        catch(RemoteException e){disconnected();}
    }
    final void leave(){
        if(closed||cancelling)return;
        cancelling=true;
        if(!ready()){finish(null,false);return;}
        try{activity.send(Message.obtain(null,XrRunActivity.LEAVE));}
        catch(RemoteException e){disconnected();}
    }
    private boolean receive(Message m){
        if(m.sendingUid!=android.os.Process.myUid()||m.replyTo==null)return true;
        if(m.what==XrRunActivity.READY){
            // A cancelled launch can resume late. Its private inbox cannot affect a newer visit.
            if(closed){
                try{m.replyTo.send(Message.obtain(null,XrRunActivity.LEAVE));}catch(RemoteException ignored){}
                return true;
            }
            if(ready())return true;
            handler.removeCallbacks(timeout);
            activity=m.replyTo;
            try{activity.getBinder().linkToDeath(death,0);}
            catch(RemoteException e){disconnected();return true;}
            readyAt=SystemClock.elapsedRealtime();
            hostCpuAtReady=android.os.Process.getElapsedCpuTime();
            onReady();
        }else if(m.what==XrRunActivity.CLOSED&&!closed){
            if(readyAt!=0&&m.getData().containsKey("graphicsCpuMs")){
                android.util.Log.i("VS","[XR] windowMs="+(SystemClock.elapsedRealtime()-readyAt)
                    +" editorCpuMs="+(android.os.Process.getElapsedCpuTime()-hostCpuAtReady)
                    +" graphicsCpuMs="+m.getData().getLong("graphicsCpuMs"));
            }
            finish(m.getData().getString("error"),false);
        }
        return true;
    }
    private void disconnected(){finish(null,true);}
    private void finish(String issue,boolean disconnected){
        if(closed)return;
        closed=true;
        handler.removeCallbacks(timeout);
        if(activity!=null){
            try{activity.getBinder().unlinkToDeath(death,0);}
            catch(RuntimeException ignored){}
            activity=null;
        }
        onClosed(issue,disconnected);
    }
}
