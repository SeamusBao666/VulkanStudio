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
    // A paired, unclaimed ADB connection has no model grant. Keep its original idle
    // deadline while an explicitly requested built-in page owns the task.
    private DeviceControlBackend idleAdb;
    private void dropIdle(){
        if(idleAdb!=null){idleAdb.close();idleAdb=null;}
    }
    boolean canAttachPage(){return claimed==null&&idleAdb==null&&(!open()||valid()&&!webActive());}
    private String target;
    private AlertDialog dialog;
    private DeviceExecutor claimed;
    private boolean paired;
    private boolean resolving;
    private int proposing;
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

    final WebPanel pages;
    DeviceAccess(StudioActivity activity){
        this.activity=activity;
        pages=new WebDock(activity,this);
    }
    void preview(DeviceExecutor task,android.graphics.Bitmap frame){
        if(granted(task)&&StudioActionSchema.browser(task.slots())&&frame!=null)
            pages.observed(task,frame);
    }
    boolean open(){return connection!=null;}
    boolean webActive(){return open()&&"web".equals(connection.target());}
    boolean granted(DeviceExecutor device){return paired&&device!=null&&device==claimed&&valid();}
    boolean owns(DeviceControlBackend value){return connection==value;}
    void stopBadge(boolean visible){
        if(stopButton!=null)stopButton.setVisibility(visible?android.view.View.VISIBLE:android.view.View.GONE);
    }
    void show(){
        if(!activity.foreground()||activity.controls.clicking()||resolving||dialog!=null&&dialog.isShowing())return;
        if(open()){stop();activity.hint(activity.getString(R.string.device_pair_stopped));return;}
        if(activity.operator.active()){activity.hint(activity.getString(R.string.device_pair_before));return;}
        DeviceSetup.open(activity,this);
    }
    void monitor(AlertDialog window){dialog=window;}
    void unmonitor(AlertDialog window){if(dialog==window)dialog=null;}
    void begin(DeviceControlBackend value,String name){
        connection=value;
        target=name;
        main.postDelayed(()->{
            if(owns(value)){stop();activity.hint(activity.getString(R.string.device_pair_timeout));}
        },this,20000);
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
        if(idleAdb!=null&&!idleAdb.alive())dropIdle();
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
    private void hideIndicator(){
        if(stopButton!=null){activity.deviceUi().root.removeView(stopButton);stopButton=null;}
    }
    boolean release(DeviceExecutor task){
        if(!granted(task)||!task.release())return false;
        claimed=null;
        pages.finished();
        hideIndicator();
        if("web".equals(connection.target())){
            var finished=connection;
            paired=false;connection=null;target=null;
            main.removeCallbacksAndMessages(this);
            finished.close();
            if(idleAdb!=null&&idleAdb.alive()){
                connection=idleAdb;idleAdb=null;target=connection.target();
                ready(connection);
            }else dropIdle();
        }else activity.hint(activity.getString(R.string.device_pair_idle));
        return true;
    }
    void stop(){
        dropIdle();
        pages.reset();
        hideIndicator();
        resolving=false;
        proposing++;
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
    void authorize(String prompt,String recipient,Consumer<DeviceExecutor> run){
        pages.beforeTask();
        if(dialog!=null&&!dialog.isShowing())dialog=null;
        if(resolving||dialog!=null)return;
        if(open()&&!valid()){stop();activity.hint(activity.getString(R.string.device_pair_expired));return;}
        if(claimed!=null){stop();return;}
        if(!open()||BuildConfig.CONTROL_LAB&&pages.explicit(prompt)){run.accept(null);return;}
        if(!BuildConfig.CONTROL_LAB){confirm(recipient,run,null,connection);return;}
        var value=connection;
        int token=++proposing;
        resolving=true;
        new Thread(()->{
            try{
                var proposal=value.propose(prompt);
                main.post(()->{
                    if(!currentProposal(value,token))return;
                    confirm(recipient,run,proposal,value);
                });
            }catch(Exception|LinkageError failure){
                main.post(()->{
                    if(!currentProposal(value,token))return;
                    int reason=failure instanceof DeviceControlBackend.Refusal r?r.reason:R.string.device_pair_invalid;
                    var notice=StudioUi.privateDialog(new AlertDialog.Builder(activity)
                        .setTitle(R.string.device_unresolved).setMessage(reason)
                        .setPositiveButton(android.R.string.ok,null));
                    dialog=notice;
                    notice.setOnDismissListener(d->{if(dialog==d)dialog=null;});
                    notice.show();
                });
            }
        },"Studio-local-targets").start();
    }
    private boolean currentProposal(DeviceControlBackend value,int token){
        if(proposing!=token)return false;
        resolving=false;
        return activity.foreground()&&!activity.operator.active()&&claimed==null&&dialog==null&&owns(value)&&valid();
    }
    // Only called from the confirmed public-page action of the current built-in Agent.
    DeviceExecutor attachPage(DeviceControlBackend value)throws java.io.IOException{
        if(!BuildConfig.CONTROL_LAB||!activity.foreground()||!canAttachPage()||activity.controls.clicking()||
           !activity.operator.active()||!"web".equals(value.target())||!value.alive())throw new java.io.IOException("网页授权已失效");
        idleAdb=connection;
        begin(value,"web");
        ready(value);
        value.granted();
        if(!valid()){stop();throw new java.io.IOException("网页授权已失效");}
        claimed=new DeviceExecutor(value,StudioActionSchema.WEB_SLOT);
        indicator();
        stopButton.setText(activity.getString(R.string.device_active,"web"));
        return claimed;
    }
    private void confirm(String recipient,Consumer<DeviceExecutor> run,DeviceControlBackend.Proposal proposal,
                         DeviceControlBackend value){
        var window=StudioUi.privateDialog(new AlertDialog.Builder(activity).setTitle(R.string.device_task_title)
            .setMessage(activity.getString(R.string.device_task_note,proposal==null?target:proposal.summary(),recipient,
                activity.getString(activity.approvalMode()==Approval.MANUAL?R.string.ui_manual:R.string.ui_approval_auto_short)))
            .setNegativeButton(R.string.device_task_cancel,(d,i)->stop()).setOnCancelListener(d->stop())
            .setPositiveButton(R.string.device_task_allow,(d,i)->{
                if(dialog!=d||activity.controls.clicking()||!activity.foreground()||activity.operator.active()||
                        claimed!=null||!owns(value)||!valid()){
                    activity.hint(activity.getString(R.string.device_pair_expired));return;
                }
                dialog=null;
                if(proposal!=null)proposal.bind().run();
                value.granted();
                claimed=proposal==null?new DeviceExecutor(value):new DeviceExecutor(value,proposal.slots());
                indicator();
                stopButton.setText(activity.getString(R.string.device_active,value.target()));
                run.accept(claimed);
                if(!activity.operator.active())stop();
            }));
        dialog=window;
        window.setOnDismissListener(d->{
            unmonitor(window);
        });
        window.show();
        window.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
    }
}
