package dev.vklab.lab;

import android.app.AlertDialog;
import android.os.*;
import android.view.View;
import android.widget.EditText;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.HttpsURLConnection;
import org.json.*;
import static dev.vklab.lab.StudioAiChecks.*;

/** Disposable QA only. Pin the destination and requested model before transmission.
 * Never output command values, credentials, providers' text, error bodies or dialogs. */
final class RoundCloudChecks {
    private final StudioAiChecks test;
    private final StudioActivity a;
    private final Bundle out;
    private final ApiVendor vendor;
    private final String model;
    private final boolean codex;
    private final CodexUiChecks menus;
    private final CodexPanel panel;
    private final AtomicInteger gets=new AtomicInteger(),posts=new AtomicInteger();
    private final String tag="R"+Long.toHexString(SystemClock.elapsedRealtimeNanos());
    private final List<String> wire=new CopyOnWriteArrayList<>();
    private static final String DIRECTORY="https://generativelanguage.googleapis.com/v1beta/models?pageSize=1000";
    private final Audit directory=new Audit();
    private volatile Audit turn;
    private volatile int ceiling;
    private volatile long generation;
    private AiMenus.Provider pinned;
    private static final class Audit {
        final List<String> statuses=new CopyOnWriteArrayList<>();
        volatile int sent,glm;
        volatile boolean region;
        volatile String issue="none";
        IOException reject(String why){issue=why;return new IOException();}
        IOException transport(IOException ex){
            issue=ex instanceof SocketTimeoutException?"timeout":ex instanceof UnknownHostException?"dns":
                ex instanceof javax.net.ssl.SSLException?"tls":ex instanceof ConnectException?"connect":"io";
            return new IOException();
        }
        void error(byte[] bytes,boolean listing){
            if(bytes.length>8192)return;
            try{
                var error=ApiReply.strict(new String(bytes,java.nio.charset.StandardCharsets.UTF_8)).getJSONObject("error");
                if(listing){
                    var message=error.optString("message").toLowerCase(Locale.ROOT);
                    region=message.contains("user location is not supported")||message.contains("unsupported region")
                        ||message.contains("not available in your region");
                }else{
                    String code=error.optString("code");
                    if(Set.of("1302","1305","1308","1113").contains(code))glm=Integer.parseInt(code);
                }
            }catch(Exception ignored){} // No payload, exception text or unrecognized business code leaves the transport.
        }
        void report(Bundle out,String prefix){
            out.putString(prefix+"Http",statuses.isEmpty()?"0":statuses.get(statuses.size()-1));
            out.putString(prefix+"Codes",String.join(",",statuses));
            out.putString(prefix+"Issue",issue);
            if(prefix.equals("get"))out.putBoolean("getRegion",region);
            else{
                out.putInt(prefix+"Sent",sent);
                out.putInt(prefix+"Glm",glm);
            }
        }
    }
    RoundCloudChecks(StudioAiChecks test,StudioActivity a,Bundle out,String route)throws Exception{
        this.test=test;this.a=a;this.out=out;
        model=switch(route){
            case "gemini" -> "gemini-3.1-flash-lite";
            case "glm","glmcli" -> "glm-4.7-flash";
            case "vision" -> "glm-4.6v-flash";
            default -> throw new IOException();
        };
        vendor=route.equals("gemini")?ApiVendor.GEMINI:ApiVendor.GLM;
        codex=route.equals("glmcli");
        menus=new CodexUiChecks(test,a,vendor,codex);panel=menus.panel;
    }
    private <T>T ui(Callable<T> action)throws Exception{
        var future=new FutureTask<T>(action);test.runOnMainSync(future);return future.get(10,TimeUnit.SECONDS);
    }
    private static String shape(String name,JSONObject args){
        if(!Set.of("workspace","browser","browser_open","browser_view","browser_window","write","read","edit","run","state","editor","terminal","help","build","ask_user","rename_project","new").contains(name))return "other";
        var keys=new TreeSet<String>();
        if(args!=null)for(String k:List.of("op","name","to","url","target","layout","then","capture","old","text","path","offset"))
            if(args.has(k))keys.add(k);
        String sub=args==null?"":args.optString("op");
        if(!Set.of("new","rename_project","browser_open","browser_window","browser_view","browser_navigate","ui_click","ui_list","list","open").contains(sub))sub="";
        return name+(sub.isEmpty()?"":"."+sub)+"("+String.join(",",keys)+")";
    }
    private void verifyBody(byte[] data)throws Exception{
        try{
            JSONObject document=ApiReply.strict(new String(data,java.nio.charset.StandardCharsets.UTF_8));
            if(vendor!=ApiVendor.GEMINI){
                if(!model.equals(document.getString("model")))throw new IOException();
                return;
            }
            if(document.has("model")&&!model.equals(document.optString("model")))throw new IOException();
            var replay=new ArrayList<String>();
            JSONArray messages=document.getJSONArray("contents");
            for(int j=0;j<messages.length();j++){
                JSONArray parts=messages.getJSONObject(j).optJSONArray("parts");
                if(parts!=null)for(int i=0;i<parts.length();i++){
                    var fn=parts.getJSONObject(i).optJSONObject("functionCall");
                    if(fn!=null)replay.add(shape(fn.optString("name"),fn.optJSONObject("args")));
                }
            }
            if(replay.size()>=wire.size()){wire.clear();wire.addAll(replay);}
        }catch(JSONException invalid){throw new IOException();}
    }
    // The only connection factory. Never open a caller-supplied handler or allow a second directory page.
    private HttpsURLConnection open(URL u)throws IOException{
        String dest=u.toExternalForm();
        boolean listing=vendor==ApiVendor.GEMINI&&DIRECTORY.equals(dest);
        Audit audit=turn;
        Audit log=listing||audit==null?directory:audit;
        String endpoint=vendor==ApiVendor.GEMINI?
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.1-flash-lite:streamGenerateContent?alt=sse":
            codex?"https://open.bigmodel.cn/api/v1/responses":"https://open.bigmodel.cn/api/paas/v4/chat/completions";
        if(vendor!=ApiVendor.selected||vendor.generation()!=generation)throw log.reject("session");
        if(listing){
            if(turn!=null||!gets.compareAndSet(0,1))throw log.reject("repeat");
        }else{
            if(!endpoint.equals(dest)||!endpoint.equals(codex?vendor.codexUrl():vendor.url(model)))throw log.reject(dest.startsWith(DIRECTORY+"&pageToken=")?"pagination":"endpoint");
            if(turn!=log||posts.get()>=ceiling)throw log.reject("limit");
        }
        var c=(HttpsURLConnection)new URL(listing?DIRECTORY:endpoint).openConnection(Proxy.NO_PROXY);
        c.setInstanceFollowRedirects(false);c.setUseCaches(false);
        c.setConnectTimeout(listing?10000:12000);c.setReadTimeout(listing?15000:45000);
        return new HttpsURLConnection(u){
            private boolean written,responded;
            private BufferedInputStream error;
            public String getCipherSuite(){return c.getCipherSuite();}
            public java.security.cert.Certificate[] getLocalCertificates(){return c.getLocalCertificates();}
            public java.security.cert.Certificate[] getServerCertificates()throws javax.net.ssl.SSLPeerUnverifiedException{return c.getServerCertificates();}
            public void connect()throws IOException{throw log.reject("method");}
            public void disconnect(){c.disconnect();}
            public boolean usingProxy(){return false;}
            public void setRequestProperty(String k,String v){c.setRequestProperty(k,v);}
            public void setRequestMethod(String method)throws ProtocolException{
                if(!(listing?"GET":"POST").equals(method)){log.issue="method";throw new ProtocolException();}
                c.setRequestMethod(method);
            }
            public int getResponseCode()throws IOException{
                if(responded||!listing&&!written)throw log.reject("method");
                responded=true;
                int status;
                try{status=c.getResponseCode();}catch(IOException ex){throw log.transport(ex);}
                log.statuses.add(status>=100&&status<=599?Integer.toString(status):"0");
                if(status>=400&&(listing||vendor==ApiVendor.GLM)){
                    // Peek at most 8 KiB and preserve the provider's own error handling.
                    InputStream source=c.getErrorStream();
                    if(source!=null){
                        error=new BufferedInputStream(source,8193);
                        error.mark(8193);
                        try{log.error(error.readNBytes(8193),listing);error.reset();}
                        catch(IOException ignored){log.issue="error_read";}
                    }
                }
                return status;
            }
            public String getContentType(){return responded?c.getContentType():null;}
            public InputStream getErrorStream(){return error;}
            public InputStream getInputStream()throws IOException{
                if(!responded)throw log.reject("method");
                try{return c.getInputStream();}catch(IOException ex){throw log.transport(ex);}
            }
            public OutputStream getOutputStream()throws IOException{
                if(listing||written||!"POST".equals(c.getRequestMethod()))throw log.reject("method");
                return new ByteArrayOutputStream(){
                    private boolean sent;
                    @Override public void close()throws IOException{
                        if(sent)return;
                        sent=true;
                        try{verifyBody(toByteArray());}catch(Exception ignored){throw log.reject("body");}
                        if(vendor!=ApiVendor.selected||vendor.generation()!=generation)throw log.reject("session");
                        int n=posts.get();
                        if(turn!=log||n>=ceiling||!posts.compareAndSet(n,n+1))throw log.reject("limit");
                        c.setDoOutput(true);c.setFixedLengthStreamingMode(size());
                        try(var stream=c.getOutputStream()){writeTo(stream);}
                        catch(IOException ex){throw log.transport(ex);}
                        written=true;log.sent++;
                    }
                };
            }
        };
    }
    void run()throws Exception{
        check(BuildConfig.CLI_CODE_MODE_PROOF&&BuildConfig.VERSION_CODE==81&&"dev.vklab.lab.cliproof".equals(a.getPackageName())
            &&!AiRequestService.available()&&a.approvalMode()==Approval.AUTO&&(!codex||RuntimePeer.supportsFlash(a)),"isolated QA");
        var factory=CodexPanel.class.getDeclaredField("builtin");factory.setAccessible(true);
        ui(()->{
            var project=new Project(tag,"cpp",Map.of(Project.ENTRY,"#include <stdio.h>\nint main(){puts(\"BEFORE\");return 0;}\n")).check();
            check(!a.getFileStreamPath(project.key()).exists(),"new only");a.loadDraft(project);a.ai();return null;
        });
        test.waitForIdleSync();menus.ui.click("modePicker");menus.option("Agent · ADK");
        menus.ui.click("builtinTab");menus.option(vendor.title);
        var original=(AiMenus.Provider)factory.get(panel);
        AiHistory history=null;boolean old=false;
        out.putBoolean("ok",false);
        out.putString("stage","handoff");
        try{
            CliCloudChecks.receive(test,true,vendor);
            generation=vendor.generation();
            out.putString("stage","directory");
            var login=CodexPanel.class.getDeclaredMethod("keyChanged",ApiVendor.class,String.class);login.setAccessible(true);
            ui(()->{
                pinned=new AiMenus.Provider(original.name(),ev->new ApiProvider(vendor,ev,this::open),()->{throw new AssertionError();});
                factory.set(panel,pinned);
                login.invoke(panel,vendor,"");return null;
            });
            long deadline=SystemClock.elapsedRealtime()+30000;
            while(SystemClock.elapsedRealtime()<deadline&&ui(()->field(panel,"listingAccount")!=null))Thread.sleep(75);
            boolean pending=ui(()->field(panel,"listingAccount")!=null);
            boolean failed=ui(()->(boolean)field(panel,"directoryFailed"));
            var catalog=vendor.directorySnapshot();
            out.putBoolean("getPending",pending);
            out.putBoolean("getFailed",failed);
            out.putBoolean("getCached",catalog!=null);
            out.putInt("getCount",catalog==null?0:catalog.advertised().size());
            out.putBoolean("listed",vendor.listed(model));
            if(pending||failed||!vendor.listed(model)||vendor==ApiVendor.GEMINI&&
                (!directory.statuses.equals(List.of("200"))||!"none".equals(directory.issue)))return;
            out.putString("stage","choose");
            history=(AiHistory)field(panel,"history");old=history.enabled();
            history.enabled(true);
            if(!panel.choices().model().slug().equals(model)){
                menus.ui.click("modelPicker");menus.choose(model);
                if(ui(()->field(panel,"popup") instanceof AlertDialog d&&d.isShowing()))menus.choose(vendor==ApiVendor.GEMINI?"(minimal)":"(high)");
            }
            if(codex){menus.ui.click("modePicker");menus.option("Agent · Codex");}
            check(panel.choices().model().slug().equals(model),"pinned");
            boolean browser=vendor==ApiVendor.GEMINI;
            String next=tag+"Next";
            String request=browser?"请重命名工程为 "+next+" 并打开浏览器。只操作本地窗口，保持空白，完成后简短回复。":
                "读取 main.cpp，用 edit(path='main.cpp',old='BEFORE',text='VF81PASS',then='run',capture=0) 修改这一个字符串并编译运行。只回复控制台输出。";
            boolean ok=turn("one",request,browser?5:4,browser?next:tag,browser,false);
            if(ok&&browser){
                ui(()->{a.operator.browser.pages.window("close");return null;});
                test.awaitUi(a::hasWindowFocus,"close blank QA");
                ok=turn("two","打开浏览器",3,next,true,true);
            }else if(ok&&codex){
                ok=turn("two","继续，在同一工程用 read(path='main.cpp') 核对上一轮替换结果，回复实际看到的输出字符串。",2,tag,false,true);
            }
            out.putBoolean("ok",ok);
            out.putString("stage","complete");
        }finally{
            ceiling=0;turn=null;
            if(history!=null)history.enabled(old);
            out.putInt("gets",gets.get());out.putInt("posts",posts.get());
            directory.report(out,"get");
            ui(()->{if(a.operator.active())a.operator.interrupt("QA end");
                vendor.configure(null);factory.set(panel,original);
                out.putBoolean("signedOut",!vendor.ready()&&!ApiKeyStorage.saved(a,vendor));return null;});
        }
    }
    private boolean turn(String key,String prompt,int budget,String name,boolean browser,boolean next)throws Exception{
        out.putString("stage",key);wire.clear();
        int start=posts.get();ceiling=start+budget;
        Audit log=new Audit();turn=log;
        View[] anchor=new View[1]; // Workspace changes may clear feedbackMessage while the task runs.
        Object session=ui(()->{
            check(field(panel,"builtin")==pinned&&ApiVendor.selected==vendor&&vendor.generation()==generation
                &&a.approvalMode()==Approval.AUTO&&model.equals(panel.choices().model().slug())
                &&panel.engine()==(codex?AgentDriver.Engine.CODEX:AgentDriver.Engine.ADK),"pinned route");
            ((EditText)field(panel,"input")).setText(prompt);
            var send=(View)field(panel,"send");
            check(send.isShown()&&"SEND".equals(String.valueOf(send.getTag()))&&send.performClick()&&a.operator.active(),"send");
            anchor[0]=(View)((ChatFeed)field(panel,"feed")).feedbackMessage();
            return field(a.operator,"current");
        });
        var task=(StudioOperator.ProviderTask)field(session,"modelTask");
        var host=field(session,"host");
        Set<Object> seen=Collections.newSetFromMap(new IdentityHashMap<>());
        var trace=new ArrayList<String>();
        boolean[] read={false};
        long deadline=SystemClock.elapsedRealtime()+95000;
        boolean review=false,active;
        do{
            int phase=ui(()->{
                if(field(session,"lastCommand") instanceof JSONObject cmd&&seen.add(cmd)&&trace.size()<12){
                    String op=cmd.optString("action");
                    if(op.equals("read")&&"main.cpp".equals(cmd.optString("path")))read[0]=true;
                    trace.add(shape(op,cmd)+"."+(a.current().name.equals(tag)?"origin":"changed")+".v"+field(session,"revision"));
                }
                if(field(session,"confirmation")!=null)return 2;
                return a.operator.active()?1:0;
            });
            review=phase==2;active=phase!=0;
            if(active&&!review)Thread.sleep(40);
        }while(active&&!review&&SystemClock.elapsedRealtime()<deadline);
        ceiling=0;turn=null;
        out.putBoolean(key+"Review",review);
        out.putString(key+"Actions",String.join("/",trace));
        out.putString(key+"Replay",String.join("/",wire));
        out.putBoolean(key+"Window",ui(()->(boolean)field(host,"windowOpened")));
        out.putBoolean(key+"Page",ui(()->(boolean)field(host,"sawPage")));
        if(active)ui(()->{if(a.operator.active())a.operator.interrupt("QA stopped");return null;});
        test.waitForIdleSync();
        var stats=task.totals();
        out.putInt(key+"Tools",stats.tools());out.putInt(key+"Posts",posts.get()-start);
        out.putLong(key+"In",stats.input());out.putLong(key+"Out",stats.output());
        if(field(task,"failure") instanceof ModelProvider.Failure error)out.putString(key+"Reason",error.reason.name());
        log.report(out,key);
        // Only the last assistant bubble after this turn's user bubble counts. Never inspect prior turns.
        int reply=ui(()->{
            var feed=(ChatFeed)field(panel,"feed");
            var live=(android.view.ViewGroup)field(feed,"live");
            int user=live.indexOfChild(anchor[0]);
            if(user<0)return 0;
            for(int i=live.getChildCount()-1;i>user;i--){
                if(!(live.getChildAt(i) instanceof android.widget.TextView line))continue;
                if(line.getCurrentTextColor()==StudioUi.RED)return 0;
                if(line.getCurrentTextColor()==StudioUi.INK)return line.getText().toString().contains("VF81PASS")?2:1;
            }
            return 0;
        });
        boolean target=ui(()->a.current().name.equals(name));
        boolean edited=ui(()->a.current().source().contains("VF81PASS"));
        boolean compiled=ui(()->a.deviceUi().console.getText().toString().contains("VF81PASS"));
        out.putBoolean(key+"Target",target);out.putBoolean(key+"Edit",edited);out.putBoolean(key+"Console",compiled);
        out.putBoolean(key+"Answer",reply==2);
        out.putBoolean(key+"Reply",reply!=0);
        out.putBoolean(key+"Read",read[0]);
        if(codex&&field(field(task,"driver"),"session") instanceof CliSession cli)
            out.putBoolean(key+"Resume",field(cli,"prior")!=null);
        boolean delivered=log.sent>0&&log.sent==posts.get()-start&&log.sent==log.statuses.size()
            &&log.statuses.stream().allMatch("200"::equals)&&"none".equals(log.issue);
        boolean ok=!active&&field(task,"failure")==null&&delivered&&reply!=0&&stats.tools()>0&&target&&
            (browser?out.getBoolean(key+"Window")&&!out.getBoolean(key+"Page"):
                next?read[0]&&reply==2&&out.getBoolean(key+"Resume"):edited&&compiled);
        out.putBoolean(key+"OK",ok);return ok;
    }
}
