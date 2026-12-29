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
    private volatile boolean desktop;
    private static final class Tab {
        final int number;
        String entry;
        BrowserWindow window;
        BrowserWindow.Page live;
        boolean navigate,continuing,reload;
        int history;
        boolean borrowed,desktop;
        Tab(int number,String entry){this.number=number;this.entry=entry;}
        void close(){if(window!=null)window.close();window=null;}
    }
    private final java.util.LinkedHashMap<Integer,Tab> tabs=new java.util.LinkedHashMap<>();
    private final java.util.Set<String> origins=new java.util.HashSet<>();
    private Tab current;
    private int next;
    private final java.util.function.Supplier<BrowserWindow.Page> factory;
    synchronized BrowserWindow visibleWindow(BrowserWindow.Page live){
        return permitted()&&current!=null&&current.live==live?current.window:null;
    }
    synchronized BrowserWindow.Page selectedPage(){return current==null?null:current.live;}
    synchronized boolean contains(BrowserWindow.Page live){
        return live!=null&&tabs.values().stream().anyMatch(t->t.live==live);
    }
    synchronized void unshare(BrowserWindow.Page live){
        tabs.values().removeIf(t->t!=current&&t.live==live&&t.window==null);
    }
    // Called only from the UI at an idle tool boundary. Release every private screen
    // before returning the WebViews, including the ones in background tabs.
    synchronized void takeOver(){
        for(var t:tabs.values()){
            if(t.window!=null){t.close();t.continuing=true;t.navigate=false;}
        }
    }
    synchronized WebPanel.Plan currentPlan(String site,BrowserWindow.Page live,Runnable recheck)throws IOException{
        if(!alive()||factory==null||live==null||current!=null)throw new IOException("请先结束当前网页任务");
        String review=resources(context.getString(R.string.browser_current,site),site)+modeLabel(live.desktop());
        return new WebPanel.Plan(this,review,()->{
            synchronized(this){
                if(current!=null||!alive())throw new IllegalStateException("标签已变化");
                recheck.run();
                current=new Tab(++next,site);
                current.live=live;current.borrowed=current.continuing=true;
                desktop=current.desktop=live.desktop();
                tabs.put(next,current);origins.add(origin(site));page=site;
            }
        });
    }
    private static String origin(String url){return android.net.Uri.parse(url).getHost();}
    private String summary(String entry) {
        return resources(context.getString(R.string.browser_review,
            BrowserWindow.DEMO.equals(entry)?context.getString(R.string.browser_demo):entry),entry);
    }
    private String resources(String summary,String entry){
        if(factory!=null)return summary;
        var hosts=dev.vklab.lab.web.BrowserTransport.staticHosts(entry);
        if(!hosts.isEmpty())summary+="\n"+context.getString(
            dev.vklab.lab.web.BrowserTransport.mobileClient(entry)?R.string.browser_mobile_resources:R.string.browser_static,
            String.join(", ",hosts));
        return summary;
    }
    private String modeLabel(boolean pc){
        return pc?" · "+context.getString(R.string.browser_desktop):"";
    }
    WebPanel.Plan plan(String input,boolean create)throws IOException{return plan(input,create,"");}
    synchronized WebPanel.Plan plan(String input,boolean create,String layout)throws IOException{
        if(!alive())throw new IOException("网页任务已结束");
        boolean demo=BrowserWindow.DEMO.equals(input);
        boolean pc=!demo&&switch(layout){
            case "" -> !create&&current!=null&&current.desktop;
            case "mobile" -> false;
            case "desktop" -> true;
            default -> throw new IOException("不支持的网页模式");
        };
        String entry=demo?input:BrowserIntent.normalize(input,pc);
        if(entry==null||!demo&&!entry.equals(BrowserIntent.destination(entry,pc)))
            throw new IOException("请使用单个不含个人信息的公开 HTTPS 地址");
        String review=origins.contains(origin(entry))?"":summary(entry)+modeLabel(pc);
        return new WebPanel.Plan(this,review,()->bind(entry,create,pc));
    }
    synchronized WebPanel.Plan saved(String url,boolean desktop)throws IOException{
        if(!alive()||factory==null||AdbPolicy.sensitive(url))throw new IOException("书签不可用");
        if(!dev.vklab.lab.web.BrowserTransport.publicResult(url))
            return plan(url,true,desktop?"desktop":"mobile");
        String review=origins.contains(origin(url))?"":summary("https://"+origin(url)+"/")+modeLabel(desktop);
        return new WebPanel.Plan(this,review,()->bind(url,true,desktop));
    }
    private synchronized void bind(String entry,boolean create,boolean pc){
        if(!alive())throw new IllegalStateException("网页任务已失效");
        if(current==null||create){
            current=new Tab(++next,entry);
            if(factory!=null)current.live=factory.get();
            tabs.put(next,current);
        }else{
            if(current.desktop!=pc||!origin(entry).equals(origin(current.entry)))current.close();
            current.continuing=false;
            current.navigate=current.window!=null;
            current.entry=entry;
        }
        desktop=current.desktop=pc;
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
                if(selected.live!=null)selected.live.discard();
                if(current==selected)current=tabs.isEmpty()?null:tabs.values().iterator().next();
            }else throw new IOException("标签操作无效");
            page=current==null?null:current.entry;
            desktop=current!=null&&current.desktop;
        }
        var items=new org.json.JSONArray();
        for(var item:tabs.values())items.put(Protocol.obj("tab",item.number,"start",item.entry,"active",current==item,"layout",item.desktop?"desktop":"mobile"));
        return Protocol.obj("tabs",items,"activeTab",current==null?0:current.number,"layout",desktop?"desktop":"mobile");
    }
    BrowserSession(Context context,BooleanSupplier foreground){
        this(context,foreground,null);
    }
    BrowserSession(Context context,BooleanSupplier foreground,java.util.function.Supplier<BrowserWindow.Page> factory){
        this.context=context;this.foreground=foreground;this.factory=factory;
        expires=SystemClock.elapsedRealtime()+AdbPolicy.READY_MS;
    }
    @Override public Proposal propose(String prompt)throws Exception{
        if(!alive()||granted||page!=null)throw new IOException();
        String entry=BrowserIntent.destination(prompt);
        if(entry==null)throw new Refusal(R.string.browser_bad_url);
        var plan=plan(entry,true,BrowserIntent.layout(prompt));
        return new Proposal(plan.review(),List.of("web"),plan.bind());
    }
    @Override public String publicStart(){return page==null?"":page;}
    @Override public PrivateViewport viewport(){return desktop?PrivateViewport.DESKTOP:BrowserWindow.viewport(page);}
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
    synchronized void requestHistory(String direction)throws IOException{
        if(!permitted()||current==null)throw new IOException("请先打开网页");
        current.history=direction.equals("back")?-1:1;
    }
    synchronized void requestReload()throws IOException{
        if(!permitted()||current==null)throw new IOException("请先打开网页");
        current.reload=true;
    }
    @Override public Bitmap view()throws Exception{
        BrowserWindow w;
        String go;
        boolean reload;
        int history;
        synchronized(this){
            if(!permitted()||current==null)throw new IOException("请先打开公开网页");
            if(current.window==null)current.window=new BrowserWindow(context,page,this::permitted,current.live,current.continuing,desktop);
            w=current.window;
            go=current.navigate?current.entry:null;
            current.navigate=false;
            reload=current.reload;current.reload=false;
            history=current.history;current.history=0;
        }
        if(history!=0)return w.history(history);
        if(reload)return w.refresh();
        if(go!=null)w.navigate(go);
        return w.view();
    }
    @Override public synchronized void describeFrame(org.json.JSONObject details)throws org.json.JSONException{
        if(permitted()&&current!=null&&current.window!=null)current.window.describeFrame(details);
    }
    @Override public synchronized void describeInput(Input action,org.json.JSONObject details)throws org.json.JSONException{
        if(permitted()&&current!=null&&current.window!=null)current.window.describeInput(action,details);
    }
    @Override public void send(Input action,Bitmap expected)throws Exception{
        BrowserWindow w;
        synchronized(this){w=current==null?null:current.window;}
        if(!permitted()||w==null)throw new IOException();
        w.send(action,expected);
    }
    private void reset(){
        granted=false;page=null;desktop=false;
        for(var t:tabs.values())t.close();
        tabs.clear();origins.clear();current=null;
    }
    @Override public synchronized boolean releaseTask(){
        if(!permitted())return false;
        reset();expires=SystemClock.elapsedRealtime()+AdbPolicy.READY_MS;return alive();
    }
    @Override public synchronized void close(){closed=true;reset();}
}
