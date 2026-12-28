package dev.vklab.lab;

import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import java.util.function.Consumer;

/** Main-thread ownership of a single temporary pairing. Pairing alone grants no model access. */
final class DeviceAccess {
    private final StudioActivity activity;
    private final Handler main=new Handler(Looper.getMainLooper());
    private DeviceControlBackend connection;
    private String target;
    private AlertDialog dialog;
    private DeviceExecutor claimed;
    private boolean paired;
    private int epoch;

    DeviceAccess(StudioActivity activity){this.activity=activity;}
    boolean open(){return connection!=null;}
    boolean granted(DeviceExecutor device){return paired&&device!=null&&device==claimed&&valid();}
    boolean owns(DeviceControlBackend value){return connection==value;}
    void show(){
        if(!activity.foreground()||activity.controls.clicking())return;
        if(open()){stop();activity.hint(activity.getString(R.string.device_pair_stopped));return;}
        if(activity.operator.active()){activity.hint(activity.getString(R.string.device_pair_before));return;}
        DeviceSetup.open(activity,this);
    }
    void monitor(AlertDialog window){dialog=window;}
    void begin(DeviceControlBackend value,String name){
        connection=value;
        target=name;
        main.postDelayed(()->{if(owns(value))stop();},this,20000);
    }
    void ready(DeviceControlBackend value){
        if(!owns(value))return;
        main.removeCallbacksAndMessages(this);
        paired=true;
        epoch=activity.operator.grantEpoch();
        dialog=null;
        watch(value);
    }
    private void watch(DeviceControlBackend value){
        if(!owns(value))return;
        if(!valid()){
            stop();
            activity.hint(activity.getString(R.string.device_pair_expired));
            return;
        }
        main.postDelayed(()->watch(value),this,500);
    }
    boolean valid(){
        return paired&&open()&&activity.foreground()&&epoch==activity.operator.grantEpoch()&&connection.alive();
    }
    void stop(){
        DeviceExecutor task=claimed;
        claimed=null;
        paired=false;
        main.removeCallbacksAndMessages(this);
        var value=connection;
        connection=null;
        if(task!=null)task.close();
        else if(value!=null)value.close();
        target=null;
        var window=dialog;
        dialog=null;
        if(window!=null)window.dismiss();
        if(task!=null)activity.operator.interrupt("设备控制已停止");
    }
    void authorize(String recipient,Consumer<DeviceExecutor> run){
        if(!open()){run.accept(null);return;}
        if(!valid()||claimed!=null){stop();return;}
        var value=connection;
        var window=StudioUi.privateDialog(new AlertDialog.Builder(activity).setTitle(R.string.device_task_title)
            .setMessage(activity.getString(R.string.device_task_note,target,recipient,
                activity.getString(activity.approvalMode()==Approval.MANUAL?R.string.ui_manual:R.string.ui_approval_auto_short)))
            .setNegativeButton(R.string.device_task_cancel,(d,i)->stop()).setOnCancelListener(d->stop())
            .setPositiveButton(R.string.device_task_allow,(d,i)->{
                if(dialog!=d||activity.controls.clicking()||!owns(value)||!valid()||claimed!=null){stop();return;}
                dialog=null;
                claimed=new DeviceExecutor(value);
                run.accept(claimed);
                if(!activity.operator.active())stop();
            }));
        dialog=window;
        window.show();
        window.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
    }
}
