package dev.vklab.lab;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;

/** Started only by a visible user action. Does not restart or restore any secret. */
public final class LinkService extends Service {
    private static final String CHANNEL="studio_wifi";
    private static Runnable revoke;
    private static int generation;
    private int owner;
    static void start(Context app,Runnable close){
        revoke=close;
        if(app.startForegroundService(new Intent(app,LinkService.class).putExtra("id",++generation))==null)
            throw new IllegalStateException();
    }
    static void stop(Context app){
        revoke=null;
        app.stopService(new Intent(app,LinkService.class));
    }
    @Override public IBinder onBind(Intent in){return null;}
    @Override public int onStartCommand(Intent in,int flags,int id){
        if(revoke==null){stopSelf();return START_NOT_STICKY;}
        if(in==null||in.getIntExtra("id",0)!=generation)return START_NOT_STICKY;
        owner=generation;
        if("stop".equals(in.getAction())){revoke.run();return START_NOT_STICKY;}
        try{
            var manager=getSystemService(NotificationManager.class);
            manager.createNotificationChannel(new NotificationChannel(CHANNEL,"Wi-Fi 连接",NotificationManager.IMPORTANCE_LOW));
            PendingIntent stop=PendingIntent.getService(this,owner,new Intent(this,LinkService.class)
                .setAction("stop").putExtra("id",owner),PendingIntent.FLAG_IMMUTABLE);
            PendingIntent show=PendingIntent.getActivity(this,0,new Intent(this,StudioActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE);
            var note=new Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_ai_request)
                .setContentTitle("Vulkan Studio · Wi-Fi 会话")
                .setContentText("最长 15 分钟，回到前台才能操作工程").setOngoing(true)
                .setContentIntent(show).addAction(new Notification.Action.Builder(null,"关闭连接",stop).build())
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE).build();
            startForeground(42,note,ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        }catch(RuntimeException e){revoke.run();}
        return START_NOT_STICKY;
    }
    @Override public void onDestroy(){
        if(owner==generation&&revoke!=null)revoke.run();
        super.onDestroy();
    }
}
