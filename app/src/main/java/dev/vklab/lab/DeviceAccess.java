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
    private boolean resolving;
    private int proposing;
    private android.widget.Button stopButton;
    private android.widget.LinearLayout badge;
    private void indicator(){
        var ui=activity.deviceUi();
        badge=ui.box(false,0);
        activity.controls.protect(badge);
        stopButton=badgeButton(0xff982d38);
        stopButton.setOnClickListener(v->{if(stopButton==v&&!activity.controls.clicking())stop();});
        badge.addView(stopButton,ui.params(156,44));
        var box=new android.widget.FrameLayout.LayoutParams(-2,ui.dp(44),
            android.view.Gravity.END|android.view.Gravity.CENTER_VERTICAL);
        box.setMarginEnd(ui.dp(8));
        ui.root.addView(badge,box);
        badgeLabel();
    }
    private android.widget.Button badgeButton(int color){
        var ui=activity.deviceUi();
        var button=new android.widget.Button(activity);
        button.setAllCaps(false);
        button.setTextSize(12);
        button.setTextColor(0xffffffff);
        button.setBackground(ui.round(color,16));
        button.setPadding(ui.dp(4),0,ui.dp(4),0);
        button.setFilterTouchesWhenObscured(true);
        activity.controls.protect(button);
        return button;
    }
    private void badgeLabel(){
        if(stopButton==null)return;
        stopButton.setText(activity.getString(R.string.device_active,connection.target()));
    }
    private int epoch;

    DeviceAccess(StudioActivity activity){this.activity=activity;}
    boolean open(){return connection!=null;}
    boolean granted(DeviceExecutor device){return paired&&device!=null&&device==claimed&&valid();}
    boolean owns(DeviceControlBackend value){return connection==value;}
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
        if(!valid()){
            stop();
            activity.hint(activity.getString(R.string.device_pair_expired));
            return;
        }
        badgeLabel();
        main.postDelayed(()->watch(value),this,500);
    }
    boolean valid(){
        return paired&&open()&&activity.foreground()&&epoch==activity.operator.grantEpoch()&&connection.alive();
    }
    private void hideIndicator(){
        if(badge!=null)activity.deviceUi().root.removeView(badge);
        badge=null;stopButton=null;
    }
    boolean release(DeviceExecutor task){
        if(!granted(task)||!task.release())return false;
        claimed=null;
        hideIndicator();
        activity.hint(activity.getString(R.string.device_pair_idle));
        return true;
    }
    void stop(){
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
        if(dialog!=null&&!dialog.isShowing())dialog=null;
        if(resolving||dialog!=null)return;
        if(open()&&!valid()){stop();activity.hint(activity.getString(R.string.device_pair_expired));return;}
        if(claimed!=null){stop();return;}
        if(!open()){run.accept(null);return;}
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
