package dev.vklab.lab;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;

/** Started only by a visible user action. Does not restart or restore any secret. */
public final class LinkService extends Service {
    private static final String CHANNEL="studio_mcp";
    private static Runnable revoke;
    private static int generation;
    private int owner;
    static void start(Context app,boolean local,Runnable close){
        revoke=close;
        if(app.startForegroundService(new Intent(app,LinkService.class).putExtra("local",local).putExtra("id",++generation))==null)
            throw new IllegalStateException();
    }
    static void stop(Context app){
        revoke=null;
        app.stopService(new Intent(app,LinkService.class));
    }
    @Override public IBinder onBind(Intent in){return null;}

    // Android notifies services for every task rooted in this package. The editor
    // owns the link, including while its Activity is being recreated.
    @Override public void onTaskRemoved(Intent rootIntent){
        if(owner!=generation||revoke==null)return;
        ComponentName root=rootIntent==null?null:rootIntent.getComponent();
        ComponentName editor=new ComponentName(this,StudioActivity.class);
        if(root!=null){
            if(!editor.equals(root))return;
        }else{
            // Some launchers omit the component. Keep the link only if the
            // editor is still present, never merely because a renderer exists.
            try{
                for(var task:getSystemService(ActivityManager.class).getAppTasks()){
                    if(editor.equals(task.getTaskInfo().baseActivity))return;
                }
            }catch(RuntimeException unavailable){ /* Cannot establish ownership. */ }
        }
        revoke.run();
    }
    @Override public int onStartCommand(Intent in,int flags,int id){
        if(revoke==null){stopSelf(id);return START_NOT_STICKY;}
        if(in==null||in.getIntExtra("id",0)!=generation)return START_NOT_STICKY;
        owner=generation;
        if("stop".equals(in.getAction())){revoke.run();return START_NOT_STICKY;}
        try{
            var manager=getSystemService(NotificationManager.class);
            manager.createNotificationChannel(new NotificationChannel(CHANNEL,getString(R.string.mcp_notification_channel),NotificationManager.IMPORTANCE_LOW));
            PendingIntent stop=PendingIntent.getService(this,owner,new Intent(this,LinkService.class)
                .setAction("stop").putExtra("id",owner),PendingIntent.FLAG_IMMUTABLE);
            PendingIntent show=PendingIntent.getActivity(this,0,new Intent(this,StudioActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE);
            var note=new Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_ai_request)
                .setContentTitle(getString(R.string.app_name)+" · "+getString(R.string.mcp_notification_channel))
                .setContentText(getString(R.string.mcp_notification_paused)).setOngoing(true)
                .setContentIntent(show).addAction(new Notification.Action.Builder(null,getString(R.string.ui_disconnect),stop).build())
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE).build();
            startForeground(42,note,in.getBooleanExtra("local",false)?
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE:ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        }catch(RuntimeException e){if(owner==generation&&revoke!=null)revoke.run();}
        return START_NOT_STICKY;
    }
    @Override public void onDestroy(){
        if(owner==generation&&revoke!=null)revoke.run();
        super.onDestroy();
    }
}
