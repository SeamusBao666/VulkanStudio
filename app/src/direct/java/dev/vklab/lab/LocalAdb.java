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
    private final DeviceTarget target;
    private final AdbClient client;
    private final PrivateScreen screen=new PrivateScreen();
    private final AtomicBoolean closed=new AtomicBoolean();
    private volatile long expires;
    private volatile boolean launched;

    LocalAdb(StudioActivity activity,DeviceTarget target){
        this.activity=activity;
        this.target=target;
        client=new AdbClient(new AdbPolicy(target.name(),target.uid()));
        client.restrict(()->available()&&target.current(activity)&&(!launched||screen.id()>0));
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
    @Override public boolean alive(){return available()&&client.alive();}
    @Override public Bitmap view()throws Exception{
        client.check();
        if(!launched){
            screen.open(activity,this::close);
            launched=true;
            client.launch(screen.id());
            Thread.sleep(500);
        }
        int id=screen.id();
        client.verifyWindow(id);
        Bitmap frame=screen.stable();
        client.verifyWindow(id);
        return frame;
    }
    @Override public void send(Input action,Bitmap expected)throws Exception{
        if(!launched)throw new IOException();
        client.send(screen.id(),action,()->{
            if(!expected.sameAs(screen.stable()))throw new Changed();
        });
    }
    @Override public void close(){
        if(!closed.compareAndSet(false,true))return;
        client.cancel();
        new Thread(()->{
            try{screen.close();}finally{client.dispose();}
        },"Studio-disconnect").start();
    }
}
