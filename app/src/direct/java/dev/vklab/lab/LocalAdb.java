package dev.vklab.lab;

import android.app.KeyguardManager;
import android.os.*;
import android.graphics.Bitmap;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

/** Pairing and input use the same loopback TLS connection. Never reconnect a lost grant. */
final class LocalAdb implements DeviceControlBackend {
    private final StudioActivity activity;
    private final DeviceTarget[] targets;
    private final AdbClient client=new AdbClient();
    private volatile PrivateScreen screen;
    private final AtomicBoolean closed=new AtomicBoolean();
    private volatile long expires;
    private volatile int index;
    private AdbControl control;

    LocalAdb(StudioActivity activity,DeviceTarget... targets){
        if(targets.length<1||targets.length>2)throw new IllegalArgumentException();
        this.activity=activity;
        this.targets=targets.clone();
        client.restrict(()->available()&&targets[index].current(activity)&&(screen==null||screen.id()>0));
    }
    @Override public String target(){return index==0?"primary":"secondary";}
    @Override public void select(int next)throws Exception{
        if(next<0||next>=targets.length||!alive())throw new IOException();
        if(index==next)return;
        PrivateScreen old=screen;
        screen=null;
        if(old!=null)old.close();
        control=null;
        index=next;
        client.check();
    }

    void pair(int pairing,int connect,byte[] pin)throws Exception{
        try{
            expires=SystemClock.elapsedRealtime()+20000;
            client.verify(pairing,connect,pin);
            client.check();
            expires=SystemClock.elapsedRealtime()+AdbPolicy.READY_MS;
        }finally{Arrays.fill(pin,(byte)0);}
    }
    private boolean available(){
        return !closed.get()&&activity.foreground()&&SystemClock.elapsedRealtime()<expires&&
            activity.getSystemService(PowerManager.class).isInteractive()&&
            !activity.getSystemService(KeyguardManager.class).isDeviceLocked();
    }
    @Override public void granted(){expires=SystemClock.elapsedRealtime()+AdbPolicy.TASK_MS;}
    @Override public boolean alive(){return available()&&client.alive();}
    @Override public Bitmap view()throws Exception{
        client.check();
        PrivateScreen active=screen;
        if(active==null){
            PrivateScreen created=new PrivateScreen();
            screen=active=created;
            if(closed.get()){created.close();throw new IOException();}
            created.open(activity,()->{if(screen==created)close();});
            control=client.control(new AdbPolicy(targets[index]));
            control.launch(active.id());
            Thread.sleep(600);
        }
        Bitmap image=control.view(active);
        client.check();
        return image;
    }
    @Override public void send(Input action,Bitmap expected)throws Exception{
        client.check();
        if(screen==null||control==null)throw new IOException();
        control.send(screen,action,expected);
    }
    @Override public void close(){
        if(!closed.compareAndSet(false,true))return;
        client.cancel();
        PrivateScreen active=screen;
        new Thread(()->{
            try{if(active!=null)active.close();}finally{client.dispose();}
        },"Studio-disconnect").start();
    }
}
