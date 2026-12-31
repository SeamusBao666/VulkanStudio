package dev.vklab.lab;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.*;
import android.os.Process;
import android.view.WindowManager;
import android.window.OnBackInvokedDispatcher;
import android.widget.Button;
import android.widget.FrameLayout;
import android.view.Gravity;

/** One visit, independent of Run/Stop. No project or callbacks is a valid visit. */
public final class XrRunActivity extends Activity {
    static final int READY=20, LEAVE=21, CLOSED=22, ATTACH=23, AWAKE=24;
    static final String HMD = "org.khronos.openxr.intent.category.IMMERSIVE_HMD";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Messenger inbox = new Messenger(new Handler(Looper.getMainLooper(),m->{
        if(m.sendingUid!=Process.myUid())return true;
        if(m.what==LEAVE)leave();
        if(m.what==AWAKE&&this.editorControls){
            awake=m.arg1!=0;
            updateAwake();
        }
        if(m.what==ATTACH)attachProject(m.getData().getString("runId"));
        return true;
    }));
    private final IBinder.DeathRecipient disconnected=()->main.post(this::leave);
    private Messenger editor;
    private static boolean workerBusy;
    private boolean ready,leaving,dispatching;
    private boolean editorControls,resumed,awake;
    private void updateAwake(){
        if(!editorControls)return;
        int flag=WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
        if(awake&&resumed&&!leaving&&!isFinishing())getWindow().addFlags(flag);
        else getWindow().clearFlags(flag);
    }
    private long cpuAtReady;
    private String closeError;
    private static native void prepareVisit();
    private static native void requestExit();
    private native void visit();

    static boolean available(Context context) {
        var pm = context.getPackageManager();
        return pm.resolveContentProvider("org.khronos.openxr.system_runtime_broker",0)!=null
            || pm.resolveContentProvider("org.khronos.openxr.runtime_broker",0)!=null
            || !pm.queryIntentServices(new Intent("org.khronos.openxr.OpenXRRuntimeService"),0).isEmpty();
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if(state!=null || !Application.getProcessName().equals(getPackageName()+":graphics")){
            finish();return;
        }
        editor=getIntent().getParcelableExtra("editor",Messenger.class);
        if(editor==null){finish();return;}
        try{editor.getBinder().linkToDeath(disconnected,0);}
        catch(RemoteException e){finish();return;}
        editorControls=getIntent().getBooleanExtra("editorControls",false);
        if(!editorControls)getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
            OnBackInvokedDispatcher.PRIORITY_DEFAULT,this::leave);
        if(!editorControls)return;
        var root=new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        var back=new Button(this);
        back.setText(R.string.xr_leave);
        back.setOnClickListener(v->leave());
        root.addView(back,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        setContentView(root);
    }
    @Override protected void onResume(){
        super.onResume();
        resumed=true;
        updateAwake();
        if(ready || isFinishing() || editor==null)return;
        ready=true;
        cpuAtReady=Process.getElapsedCpuTime();
        if(!post(READY,null)){finish();return;}
        android.util.Log.i("VS","[XR] VR window ready");
    }
    @Override protected void onPause(){
        resumed=false;
        updateAwake();
        super.onPause();
    }
    private void attachProject(String id){
        if(!ready||leaving||isFinishing()||dispatching||!NativeRunService.loaded(id))return;
        if(workerBusy){close("上一次 VR 回调还未结束，请检查 stop_requested()。");return;}
        dispatching=true;
        android.util.Log.i("VS","[XR] Project attached to VR window");
        workerBusy=true;
        prepareVisit();
        new Thread(()->{
            String error=null;
            try{visit();}
            catch(RuntimeException|LinkageError e){error=e.toString();}
            String result=error;
            main.post(()->{
                dispatching=false;
                workerBusy=false;
                if(!isDestroyed())close(result);
            });
        },"Studio-VR-events").start();
    }
    private void leave(){
        if(leaving||isFinishing())return;
        leaving=true;
        updateAwake();
        if(!dispatching){close(null);return;}
        requestExit();
        // Bad project code must not trap the wearer or kill the 2D program.
        main.postDelayed(()->close("VR 回调未返回，已关闭窗口。请检查 stop_requested()。"),2000);
    }
    private void close(String error){
        if(isFinishing()||isDestroyed())return;
        main.removeCallbacksAndMessages(null);
        // finish() is asynchronous. The editor can still receive onStop or
        // lose its Surface during this transition, even on a very short visit.
        // Keep the visit alive until Android has actually removed this window.
        leaving=true;
        updateAwake();
        closeError=error;
        finish();
    }
    @Override protected void onStop(){
        if(!isFinishing())leave();
        super.onStop();
    }
    @Override protected void onDestroy(){
        if(dispatching)requestExit();
        if(editor!=null){
            try{editor.getBinder().unlinkToDeath(disconnected,0);}
            catch(java.util.NoSuchElementException ignored){}
            post(CLOSED,closeError);
        }
        android.util.Log.i("VS","[XR] Activity destroyed");
        super.onDestroy();
    }
    private boolean post(int what,String error){
        Message m=Message.obtain(null,what);
        m.replyTo=inbox;
        if(ready&&what==CLOSED)m.getData().putLong("graphicsCpuMs",Process.getElapsedCpuTime()-cpuAtReady);
        if(error!=null)m.getData().putString("error",error);
        try{editor.send(m);return true;}catch(RemoteException ignored){return false;}
    }
}
