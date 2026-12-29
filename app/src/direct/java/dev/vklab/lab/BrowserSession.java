package dev.vklab.lab;

import android.app.KeyguardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.os.PowerManager;
import android.os.SystemClock;
import java.io.IOException;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Public tabs are scoped to one foreground Agent task and its reviewed origins. */
final class BrowserSession implements DeviceControlBackend {
    private final Context context;
    private final BooleanSupplier foreground;
    private volatile long expires;
    private volatile boolean closed,granted;
    private volatile String page;
    private static final class Tab {
        final int number;
        String entry;
        BrowserWindow window;
        boolean navigate;
        Tab(int number,String entry){this.number=number;this.entry=entry;}
        void close(){if(window!=null)window.close();window=null;}
    }
    private final java.util.LinkedHashMap<Integer,Tab> tabs=new java.util.LinkedHashMap<>();
    private final java.util.Set<String> origins=new java.util.HashSet<>();
    private Tab current;
    private int next;
    private static String origin(String url){return android.net.Uri.parse(url).getHost();}
    private String summary(String entry) {
        var hosts=dev.vklab.lab.web.BrowserTransport.staticHosts(entry);
        String summary=context.getString(R.string.browser_review,
            BrowserWindow.DEMO.equals(entry)?context.getString(R.string.browser_demo):entry);
        if(!hosts.isEmpty())summary+="\n"+context.getString(R.string.browser_static,String.join(", ",hosts));
        return summary;
    }
    synchronized WebPanel.Plan plan(String input,boolean create)throws IOException{
        if(!alive())throw new IOException("网页任务已结束");
        String entry=BrowserWindow.DEMO.equals(input)?input:BrowserIntent.normalize(input);
        if(entry==null||!BrowserWindow.DEMO.equals(entry)&&!entry.equals(BrowserIntent.destination(entry)))
            throw new IOException("请使用单个不含个人信息的公开 HTTPS 地址");
        String review=origins.contains(origin(entry))?"":summary(entry);
        return new WebPanel.Plan(this,review,()->bind(entry,create));
    }
    private synchronized void bind(String entry,boolean create){
        if(!alive())throw new IllegalStateException("网页任务已失效");
        if(current==null||create){
            current=new Tab(++next,entry);
            tabs.put(next,current);
        }else{
            if(!origin(entry).equals(origin(current.entry)))current.close();
            current.navigate=current.window!=null;
            current.entry=entry;
        }
        origins.add(origin(entry));
        page=entry;
    }
    synchronized org.json.JSONObject tabs(String op,int number)throws IOException{
        if(!permitted())throw new IOException("网页任务已结束");
        if(!op.equals("list")){
            var selected=tabs.get(number);
            if(selected==null)throw new IOException("未知公开标签，请先列出标签");
            if(op.equals("switch"))current=selected;
            else if(op.equals("close")){
                tabs.remove(number);selected.close();
                if(current==selected)current=tabs.isEmpty()?null:tabs.values().iterator().next();
            }else throw new IOException("标签操作无效");
            page=current==null?null:current.entry;
        }
        var items=new org.json.JSONArray();
        for(var item:tabs.values())items.put(Protocol.obj("tab",item.number,"start",item.entry,"active",current==item));
        return Protocol.obj("tabs",items,"activeTab",current==null?0:current.number);
    }
    BrowserSession(Context context,BooleanSupplier foreground){
        this.context=context;this.foreground=foreground;
        expires=SystemClock.elapsedRealtime()+AdbPolicy.READY_MS;
    }
    @Override public Proposal propose(String prompt)throws Exception{
        if(!alive()||granted||page!=null)throw new IOException();
        String entry=BrowserIntent.destination(prompt);
        if(entry==null)throw new Refusal(R.string.browser_bad_url);
        return new Proposal(summary(entry),List.of("web"),()->bind(entry,true));
    }
    @Override public String publicStart(){return page==null?"":page;}
    @Override public String target(){return "web";}
    @Override public void select(int index)throws IOException{if(index!=0)throw new IOException();}
    @Override public void granted(){
        if(page==null||!alive()){close();return;}
        expires=SystemClock.elapsedRealtime()+AdbPolicy.TASK_MS;
        granted=true;
    }
    @Override public boolean alive(){
        return BuildConfig.CONTROL_LAB&&!closed&&SystemClock.elapsedRealtime()<expires&&foreground.getAsBoolean()
            &&context.getSystemService(PowerManager.class).isInteractive()
            &&!context.getSystemService(KeyguardManager.class).isDeviceLocked();
    }
    private boolean permitted(){return granted&&alive();}
    @Override public Bitmap view()throws Exception{
        BrowserWindow w;
        String go;
        synchronized(this){
            if(!permitted()||current==null)throw new IOException("请先打开公开网页");
            if(current.window==null)current.window=new BrowserWindow(context,page,this::permitted);
            w=current.window;
            go=current.navigate?current.entry:null;
            current.navigate=false;
        }
        if(go!=null)w.navigate(go);
        return w.view();
    }
    @Override public void send(Input action,Bitmap expected)throws Exception{
        BrowserWindow w;
        synchronized(this){w=current==null?null:current.window;}
        if(!permitted()||w==null)throw new IOException();
        w.send(action,expected);
    }
    private void reset(){
        granted=false;page=null;
        for(var t:tabs.values())t.close();
        tabs.clear();origins.clear();current=null;
    }
    @Override public synchronized boolean releaseTask(){
        if(!permitted())return false;
        reset();expires=SystemClock.elapsedRealtime()+AdbPolicy.READY_MS;return alive();
    }
    @Override public synchronized void close(){closed=true;reset();}
}
