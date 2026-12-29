package dev.vklab.lab;

import android.os.Handler;
import android.os.Looper;
import java.io.IOException;

/** Owned by the editor, independent of external apps and ADB. Only the frame
 * validation and gesture implementation are shared with other visual tools. */
final class BrowserAccess {
    final WebPanel pages;
    private final StudioActivity activity;
    private final Handler main=new Handler(Looper.getMainLooper());
    private DeviceControlBackend session;
    private DeviceExecutor viewport;
    private int epoch;

    BrowserAccess(StudioActivity activity){
        this.activity=activity;
        pages=new WebDock(activity,this);
    }
    boolean open(){return session!=null;}
    boolean owns(DeviceControlBackend value){return session!=null&&session==value;}
    boolean granted(DeviceExecutor task){
        return task!=null&&task==viewport&&activity.foreground()&&
            epoch==activity.operator.grantEpoch()&&task.active();
    }
    DeviceExecutor attachPage(DeviceControlBackend value)throws IOException{
        if(!BuildConfig.CONTROL_LAB||open()||activity.controls.clicking()||!activity.foreground()||
           !activity.operator.active()||!"web".equals(value.target())||!value.alive())
            throw new IOException("网页已失效");
        value.granted();
        if(!value.alive())throw new IOException("网页已失效");
        session=value;
        epoch=activity.operator.grantEpoch();
        viewport=new DeviceExecutor(value,StudioActionSchema.WEB_SLOT);
        try{
            pages.starting(viewport);
            main.postDelayed(this::watch,this,500);
            return viewport;
        }catch(RuntimeException|LinkageError bad){
            stop();throw new IOException("网页窗口不可用");
        }
    }
    private void watch(){
        if(!open())return;
        if(!granted(viewport)){stop();return;}
        main.postDelayed(this::watch,this,500);
    }
    boolean release(DeviceExecutor task){
        if(!granted(task)||!task.release())return false;
        disconnect(false);
        return true;
    }
    // A user closing the window may interrupt a page read but keeps the conversation.
    void closeWeb(){
        if(!open())return;
        if(!granted(viewport)||!activity.operator.detachWeb(viewport)){stop();return;}
        disconnect(false);
    }
    void stop(){
        boolean running=open();
        disconnect(true);
        if(running)activity.operator.interrupt("网页操作已失效");
    }
    private void disconnect(boolean reset){
        main.removeCallbacksAndMessages(this);
        var task=viewport;
        var backend=session;
        viewport=null;session=null;
        if(task!=null)task.close();
        // release() detaches the backend before close(), whereas cancellation
        // closes it synchronously through the executor.
        if(backend!=null&&backend.alive())backend.close();
        if(reset)pages.reset();else pages.finished();
    }
}
