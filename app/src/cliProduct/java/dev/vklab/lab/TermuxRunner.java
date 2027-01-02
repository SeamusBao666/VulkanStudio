package dev.vklab.lab;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/** Optional, user-initiated Termux transport. No caller-supplied programs or arguments. */
public final class TermuxRunner {
    private TermuxRunner(){}
    enum Mode { INSTALL, LOGIN, CONNECT, CHECK }
    enum State { EXIT, ERROR, TIMEOUT, LOGIN_SENT, PERMISSION_REQUIRED, UNAVAILABLE }
    record Result(State state,int exitCode){
        Result(State state){this(state,-1);}
    }
    private static final String PERMISSION="com.termux.permission.RUN_COMMAND";
    private static final String ACTION="com.termux.RUN_COMMAND";
    private static final ComponentName SERVICE=new ComponentName(TermuxPackage.NAME,"com.termux.app.RunCommandService");
    private static final String ENV="/data/data/com.termux/files/usr/bin/env";
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private static final Map<String,Ticket> pending=new HashMap<>(); // main thread only
    private static final long INSTALL_MS=420_000; // 300 s transfer plus unpack and verification

    static boolean granted(Context context){
        return context.checkSelfPermission(PERMISSION)==PackageManager.PERMISSION_GRANTED;
    }
    static boolean requested(Context context){
        return context.getSharedPreferences("termux_runner",0).getBoolean("requested",false);
    }
    static boolean available(Activity activity){
        if(activity.isFinishing()||activity.isDestroyed())return false;
        if(activity instanceof StudioActivity editor&&
            (!editor.foreground()||editor.controls.clicking()||editor.operator.active()))return false;
        var status=TermuxPackage.inspect(activity);
        if(!TermuxPackage.directVersion(status))return false;
        try{
            var pm=activity.getPackageManager();
            var service=pm.getServiceInfo(SERVICE,0);
            return service.enabled&&service.exported&&PERMISSION.equals(service.permission)&&
                TermuxPackage.NAME.equals(pm.getPermissionInfo(PERMISSION,0).packageName);
        }catch(PackageManager.NameNotFoundException|RuntimeException missing){return false;}
    }

    /** Separate consent button only. Granting the permission never dispatches a command. */
    static void request(Activity activity){
        if(granted(activity)||requested(activity))return;
        if(!available(activity))throw new IllegalStateException();
        activity.requestPermissions(new String[]{PERMISSION},0x5187);
        activity.getSharedPreferences("termux_runner",0).edit().putBoolean("requested",true).apply();
    }

    /** Call on the UI thread from an explicit user action. Even local failures arrive asynchronously. */
    static Ticket start(Activity activity,Mode mode,AcpLink link,Consumer<Result> done){
        return launch(activity,mode,link,done,false);
    }

    static Ticket startDsh(Activity activity,Mode mode,AcpLink link,Consumer<Result> done){
        return launch(activity,mode,link,done,true);
    }

    // Only fixed product adapters may construct a command. No raw shell, env,
    // script path, vendor endpoint or command builder comes from an agent.
    private static Ticket launch(Activity activity,Mode mode,AcpLink link,Consumer<Result> done,boolean dsh){
        var ticket=new Ticket(done);
        try{
            if(mode==null||dsh&&(mode==Mode.LOGIN||mode==Mode.CHECK)||(mode==Mode.CONNECT)!=(link!=null)||!available(activity))
                return ticket.post(State.UNAVAILABLE);
            if(!granted(activity))return ticket.post(State.PERMISSION_REQUIRED);
            if(!TermuxPackage.enabled(activity))
                return ticket.post(State.PERMISSION_REQUIRED);
            var args=dsh?DshSetup.direct(mode,link,activity):AgySetup.direct(mode,link,activity);
            if(args==null||args.length<2||!"-i".equals(args[0]))return ticket.post(State.ERROR);
            var intent=new Intent(ACTION).setComponent(SERVICE)
                .putExtra(ACTION+"_PATH",ENV).putExtra(ACTION+"_ARGUMENTS",args)
                .putExtra(ACTION+"_BACKGROUND",mode!=Mode.LOGIN);
            if(mode==Mode.LOGIN){
                // PTY results include the terminal transcript. Never request a login result.
                intent.putExtra(ACTION+"_SESSION_ACTION","0");
            }else{
                // TermuxTask appends a newline. Even with task logging off the upstream service
                // may include stdin in verbose diagnostics. Only send a short-lived nonce.
                String input="";
                ticket.progress=TermuxProgress.open();
                if(ticket.progress!=null){
                    input=ticket.progress.token+"\n";
                    // env -i, a decimal loopback port, and only the built-in fixed argv.
                    var env=new String[args.length+1];
                    env[0]=args[0];env[1]="VF_STATUS_PORT="+ticket.progress.port();
                    System.arraycopy(args,1,env,2,args.length-1);
                    intent.putExtra(ACTION+"_ARGUMENTS",env);
                }
                if(mode==Mode.CONNECT){
                    String secret=link.autoSecret();
                    if(secret==null||!secret.matches("[0-9a-fA-F]{32}"))return ticket.post(State.ERROR);
                    input+=secret;
                }
                if(!input.isEmpty())intent.putExtra(ACTION+"_STDIN",input.stripTrailing());
                intent.putExtra(ACTION+"_BACKGROUND_CUSTOM_LOG_LEVEL","0");
                intent.putExtra(ACTION+"_PENDING_INTENT",ticket.register(activity,mode));
            }
            if(!SERVICE.equals(activity.startForegroundService(intent)))return ticket.post(State.ERROR);
            if(mode==Mode.LOGIN)return ticket.post(State.LOGIN_SENT);
            return ticket;
        }catch(Exception failed){
            return ticket.post(State.ERROR);
        }
    }

    /** A receipt is valid only for its original in-memory operation. Closing a ticket revokes
     * the callback. The owner closes AcpLink separately to stop an active stdio session. */
    static final class Ticket implements AutoCloseable {
        private final long began=SystemClock.elapsedRealtime();
        private TermuxProgress progress;
        String label(){
            long seconds=Math.max(0,(SystemClock.elapsedRealtime()-began)/1000);
            String current=progress==null?null:progress.step;
            if(current==null)current=seconds<12?"已请求 Termux，等待脚本启动":"尚未收到启动状态，请检查初始化和外部调用设置";
            return current+" · "+seconds+" 秒";
        }
        private Consumer<Result> done;
        private String action;
        private PendingIntent receipt;
        private volatile boolean cancelled;
        private long expires;
        private final Runnable timeout=()->finish(new Result(State.TIMEOUT));

        private Ticket(Consumer<Result> done){this.done=done;}
        private PendingIntent register(Context context,Mode mode){
            UUID id=UUID.randomUUID();
            action=context.getPackageName()+".termux."+id;
            // The sender must fill in "result". Fix the private receiver and a unique action.
            receipt=PendingIntent.getBroadcast(context,id.hashCode(),
                new Intent(context,Receiver.class).setAction(action),
                PendingIntent.FLAG_MUTABLE|PendingIntent.FLAG_ONE_SHOT);
            pending.put(action,this);
            // CONNECT completes only when the CLI exits. AcpLink owns its handshake deadline.
            if(mode==Mode.INSTALL||mode==Mode.CHECK){
                long limit=mode==Mode.CHECK?45_000:INSTALL_MS;
                expires=SystemClock.elapsedRealtime()+limit;
                MAIN.postDelayed(timeout,limit);
            }
            return receipt;
        }
        private Ticket post(State state){
            MAIN.post(()->finish(new Result(state)));
            return this;
        }
        private void finish(Result result){
            var callback=done;
            done=null;
            if(receipt!=null){
                pending.remove(action);
                MAIN.removeCallbacks(timeout);
                receipt.cancel();
                receipt=null;
            }
            if(progress!=null)progress.close();
            if(!cancelled&&callback!=null)callback.accept(result);
        }
        @Override public void close(){
            cancelled=true;
            if(Looper.myLooper()==Looper.getMainLooper())finish(null);
            else MAIN.post(()->finish(null));
        }
    }

    public static final class Receiver extends BroadcastReceiver {
        @Override public void onReceive(Context context,Intent intent){
            var ticket=pending.get(intent.getAction());
            if(ticket==null||ticket.cancelled)return;
            if(ticket.expires!=0&&SystemClock.elapsedRealtime()>=ticket.expires){
                ticket.finish(new Result(State.TIMEOUT));
                return;
            }
            Result result=new Result(State.ERROR);
            try{
                var bundle=intent.getBundleExtra("result");
                if(bundle!=null&&bundle.getInt("err",0)==Activity.RESULT_OK){
                    int exit=bundle.getInt("exitCode",Integer.MIN_VALUE);
                    if(exit!=Integer.MIN_VALUE)result=new Result(State.EXIT,exit);
                }
            }catch(RuntimeException malformed){} // No terminal output, exception or error text crosses into the UI.
            ticket.finish(result);
        }
    }
}
