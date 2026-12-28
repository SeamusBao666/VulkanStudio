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
    private android.widget.Button stopButton;
    private void indicator(){
        var ui=activity.deviceUi();
        stopButton=new android.widget.Button(activity);
        stopButton.setAllCaps(false);
        stopButton.setTextSize(12);
        stopButton.setTextColor(0xffffffff);
        stopButton.setBackground(ui.round(0xff982d38,16));
        stopButton.setFilterTouchesWhenObscured(true);
        stopButton.setOnClickListener(v->{if(!activity.controls.clicking())stop();});
        activity.controls.protect(stopButton);
        var box=new android.widget.FrameLayout.LayoutParams(ui.dp(156),ui.dp(42),
            android.view.Gravity.END|android.view.Gravity.CENTER_VERTICAL);
        box.setMarginEnd(ui.dp(8));
        ui.root.addView(stopButton,box);
    }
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
        if(stopButton!=null)stopButton.setText(activity.getString(R.string.device_active,value.target()));
        main.postDelayed(()->watch(value),this,500);
    }
    boolean valid(){
        return paired&&open()&&activity.foreground()&&epoch==activity.operator.grantEpoch()&&connection.alive();
    }
    void stop(){
        if(stopButton!=null){activity.deviceUi().root.removeView(stopButton);stopButton=null;}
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
                value.granted();
                claimed=new DeviceExecutor(value);
                indicator();
                stopButton.setText(activity.getString(R.string.device_active,value.target()));
                run.accept(claimed);
                if(!activity.operator.active())stop();
            }));
        dialog=window;
        window.show();
        window.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
    }
}
