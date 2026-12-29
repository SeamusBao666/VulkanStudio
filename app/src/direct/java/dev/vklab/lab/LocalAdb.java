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
    private volatile DeviceTarget[] targets;
    private volatile boolean pairing,authorized;
    private final AdbClient client=new AdbClient();
    private volatile PrivateScreen screen;
    private final AtomicBoolean closed=new AtomicBoolean();
    private volatile long expires;
    private volatile int index;
    private AdbControl control;

    LocalAdb(StudioActivity activity,DeviceTarget... targets){
        if((targets.length==0&&!BuildConfig.CONTROL_LAB)||targets.length>2)throw new IllegalArgumentException();
        this.activity=activity;
        this.targets=targets.clone();
        client.restrict(this::allowed);
    }
    private boolean allowed(){
        if(!available())return false;
        var list=targets;
        int i=index;
        var active=screen;
        if(pairing&&list.length==0)return BuildConfig.CONTROL_LAB&&active==null;
        return (pairing||authorized)&&i>=0&&i<list.length&&list[i].current(activity)&&
            (active==null||active.id()>0)&&list==targets&&i==index&&screen==active&&available();
    }
    @Override public Proposal propose(String prompt)throws Exception{
        if(!BuildConfig.CONTROL_LAB||!alive()||authorized||targets.length!=0)throw new IOException();
        var pm=activity.getPackageManager();
        var intent=new android.content.Intent(android.content.Intent.ACTION_MAIN)
            .addCategory(android.content.Intent.CATEGORY_LAUNCHER);
        var apps=new java.util.ArrayList<ControlRequest.App>();
        // Match launcher labels locally. Neither the list nor unmatched labels leave this method.
        for(var route:pm.queryIntentActivities(intent,android.content.pm.PackageManager.ResolveInfoFlags.of(0))){
            var info=route.activityInfo;
            if(info==null||!info.exported||!info.enabled||info.applicationInfo==null)continue;
            try{
                apps.add(new ControlRequest.App(info.packageName,route.loadLabel(pm).toString().strip()));
            }catch(RuntimeException ignored){/* Unreadable labels are not candidates. */}
        }
        ControlRequest.Request request;
        try{request=ControlRequest.match(prompt,apps);}
        catch(IllegalArgumentException ambiguous){throw new Refusal(R.string.device_ambiguous);}
        if(request.names().isEmpty())throw new Refusal(R.string.device_no_match);
        var matched=new java.util.LinkedHashMap<String,DeviceTarget>();
        for(String name:request.names()){
            boolean auto=name.equals(ControlRequest.DEFAULT);
            String pkg=auto?DeviceTarget.defaultBrowser(pm):name;
            var app=DeviceTarget.choose(activity,pkg);
            String page=name.equals(request.browser())?request.page():"";
            if(auto&&page.isEmpty())page="https://example.org/";
            try{app=app.startPage(activity,page);}
            catch(IOException badPage){throw new Refusal(R.string.device_bad_page);}
            if(!matched.containsKey(pkg)||!page.isEmpty())matched.put(pkg,app);
        }
        var list=matched.values().toArray(new DeviceTarget[0]);
        var slots=new java.util.ArrayList<String>();
        var summary=new java.util.StringJoiner("\n\n");
        for(var t:list){
            String slot=ControlRequest.slot(slots.size());
            slots.add(slot);
            String kind=activity.getString(t.browser()!=null?R.string.device_platform_browser:
                t.export()?R.string.device_export:R.string.device_launcher);
            summary.add(slot+" · "+t.name()+" · v"+t.version()+"\n"+kind+
                (t.url().isEmpty()?"":"\n"+t.url())+"\nSHA-256 "+t.signer());
        }
        return new Proposal(summary.toString(),java.util.List.copyOf(slots),()->targets=list);
    }
    @Override public String target(){return ControlRequest.slot(index);}
    @Override public void select(int next)throws Exception{
        if(!authorized||next<0||next>=targets.length||!alive())throw new IOException();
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
            this.pairing=true;
            expires=SystemClock.elapsedRealtime()+20000;
            client.verify(pairing,connect,pin);
            client.check();
            expires=SystemClock.elapsedRealtime()+AdbPolicy.ADB_READY_MS;
        }finally{this.pairing=false;Arrays.fill(pin,(byte)0);}
    }
    private boolean available(){
        return !closed.get()&&activity.foreground()&&SystemClock.elapsedRealtime()<expires&&
            activity.getSystemService(PowerManager.class).isInteractive()&&
            !activity.getSystemService(KeyguardManager.class).isDeviceLocked();
    }
    @Override public void granted(){
        if(targets.length==0||!alive()){close();return;}
        expires=SystemClock.elapsedRealtime()+AdbPolicy.TASK_MS;
        authorized=true;
    }
    @Override public boolean releaseTask(){
        if(!BuildConfig.CONTROL_LAB||!authorized||!alive())return false;
        authorized=false;
        var old=screen;
        screen=null;
        control=null;
        targets=new DeviceTarget[0];
        index=0;
        expires=SystemClock.elapsedRealtime()+AdbPolicy.ADB_READY_MS;
        if(old!=null)old.close();
        return alive();
    }
    @Override public boolean alive(){return available()&&client.alive();}
    @Override public Bitmap view()throws Exception{
        if(!authorized)throw new IOException();
        client.check();
        PrivateScreen active=screen;
        if(active==null){
            PrivateScreen created=new PrivateScreen();
            screen=active=created;
            if(closed.get()){created.close();throw new IOException();}
            try{created.open(activity,()->{if(screen==created)close();});}
            catch(Exception unavailable){throw new Refusal(R.string.device_display_failed);}
            control=client.control(new AdbPolicy(targets[index]));
            control.launch(active.id());
            Thread.sleep(600);
        }
        Bitmap image=control.view(active);
        client.check();
        return image;
    }
    @Override public void send(Input action,Bitmap expected)throws Exception{
        if(!authorized)throw new IOException();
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
