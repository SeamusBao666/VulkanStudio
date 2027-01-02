package dev.vklab.lab;

import android.app.AlertDialog;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.widget.EditText;
import java.io.IOException;
import java.net.Proxy;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.HttpsURLConnection;
import static dev.vklab.lab.StudioAiChecks.*;

/** A single QA-only account and two disposable projects. Only schema names, fixed
 * counters and success bits may leave this process. Never accept an approval here. */
final class ApprovalCloudChecks {
    private final StudioAiChecks test;
    private final StudioActivity a;
    private final Bundle out;
    private final ApiVendor vendor=ApiVendor.DEEPSEEK;
    private final CodexUiChecks menus;
    private final CodexPanel panel;
    private final AtomicInteger gets=new AtomicInteger(),posts=new AtomicInteger();
    private final String tag=Long.toHexString(SystemClock.elapsedRealtimeNanos());
    private final String first="Alpha"+tag,second="Beta"+tag;
    private volatile int limit;
    private ApprovalCloudChecks(StudioAiChecks test,StudioActivity a,Bundle out)throws Exception{
        this.test=test;this.a=a;this.out=out;
        menus=new CodexUiChecks(test,a,vendor,true);panel=menus.panel;
    }
    static void run(StudioAiChecks test,StudioActivity a,Bundle out)throws Exception{
        check(BuildConfig.CLI_CODE_MODE_PROOF&&BuildConfig.VERSION_CODE==79&&RuntimePeer.supportsFlash(a)
            &&"dev.vklab.lab.cliproof".equals(a.getPackageName())&&!AiRequestService.available()&&
            !new ChatGptAuth(a).signedIn()&&a.approvalMode()==Approval.AUTO,"empty authorized auto QA only");
        new ApprovalCloudChecks(test,a,out).exercise();
    }
    private <T>T main(Callable<T> f)throws Exception{
        var t=new FutureTask<>(f);test.runOnMainSync(t);return t.get(8,TimeUnit.SECONDS);
    }
    private static String program(String literal){
        return "#include <stdio.h>\nint main(){puts(\""+literal+"\");return 0;}\n";
    }
    private void prepare(String name,String token)throws Exception{
        var p=new Project(name,"cpp",Map.of(Project.ENTRY,program(token))).check();
        check(!a.getFileStreamPath(p.key()).exists(),"nonempty");
        a.loadDraft(p);check(a.save(),"QA project");
    }
    private HttpsURLConnection open(java.net.URL url)throws IOException{
        String dest=url.toString();
        if("https://api.deepseek.com/models".equals(dest)){
            if(gets.incrementAndGet()!=1)throw new IOException("directory budget");
        }else if("https://api.deepseek.com/responses".equals(dest)){
            if(posts.get()>=limit||posts.get()>=10)throw new IOException("QA budget");
            posts.incrementAndGet();
        }else throw new IOException("QA endpoint");
        var c=(HttpsURLConnection)url.openConnection(Proxy.NO_PROXY);
        c.setInstanceFollowRedirects(false);
        return c;
    }
    private void exercise()throws Exception{
        var factory=CodexPanel.class.getDeclaredField("builtin");factory.setAccessible(true);
        out.putString("stage","unconfigured");
        main(()->{prepare(second,"BOLD");prepare(first,"AOLD");a.ai();return null;});
        test.waitForIdleSync();
        menus.ui.click("modePicker");menus.option("Agent · ADK");
        menus.ui.click("builtinTab");menus.option(vendor.title);
        var original=(AiMenus.Provider)factory.get(panel);
        try{
            CliCloudChecks.receive(test,true);
            out.putString("stage","directory");
            var change=CodexPanel.class.getDeclaredMethod("keyChanged",ApiVendor.class,String.class);
            change.setAccessible(true);
            main(()->{factory.set(panel,new AiMenus.Provider(original.name(),events->new ApiProvider(vendor,events,this::open),
                ()->{throw new AssertionError("settings");}));
                change.invoke(panel,vendor,"");return null;});
            long end=SystemClock.elapsedRealtime()+23000;
            while(SystemClock.elapsedRealtime()<end&&!main(()->vendor.cached()&&!panel.choices().model().slug().isEmpty())
                  &&!main(()->(boolean)field(panel,"directoryFailed")))Thread.sleep(70);
            out.putBoolean("listed",vendor.cached());
            if(!vendor.cached())return;
            var h=(AiHistory)field(panel,"history");
            h.enabled(true);
            try{
                out.putString("stage","pick");
                if(vendor.listed("deepseek-flash")){
                    choose("deepseek-flash");
                    menus.ui.click("modePicker");menus.option("Agent · Codex");
                    if(!turn("flash","deepseek-flash",first,"AOLD","A791",4))return;
                    if(!turn("next","deepseek-flash",second,"","",2))return;
                }
                if(vendor.listed("deepseek-v4-pro")){
                    if(panel.engine()!=AgentDriver.Engine.CODEX){menus.ui.click("modePicker");menus.option("Agent · Codex");}
                    choose("deepseek-v4-pro");
                    if(!turn("pro","deepseek-v4-pro",second,"BOLD","B792",4))return;
                }
                out.putString("stage","complete");
            }finally{h.enabled(false);}
        }finally{
            out.putInt("gets",gets.get());out.putInt("posts",posts.get());
            main(()->{if(a.operator.active())a.operator.interrupt("QA complete");
                vendor.configure(null);factory.set(panel,original);
                out.putBoolean("signedOut",!vendor.ready()&&!ApiKeyStorage.saved(a,vendor));return null;});
        }
    }
    private void choose(String model)throws Exception{
        menus.ui.click("modelPicker");menus.choose(model);
        if(panel.choices().model().slug().equals(model)&&!main(()->field(panel,"popup") instanceof AlertDialog d&&d.isShowing()))return;
        if(main(()->field(panel,"popup") instanceof AlertDialog d&&d.isShowing()))menus.choose("(high)");
        check(panel.choices().model().slug().equals(model),"picker");
    }
    private boolean turn(String prefix,String model,String name,String old,String replacement,int budget)throws Exception{
        out.putString("stage",prefix);
        boolean move=old.isEmpty();
        String text=move?"继续任务，只用 vf 工具 workspace(op=open,name='"+name+"') 打开已经保存的工程 "+name+"，检查返回的工程名后结束。只回复切换结果。":
            "请用 VicoFun 的 vf 工具完成一次小型编译运行测试。当前练习工程 "+name+
            " 的 main.cpp 中 puts 的唯一字符串 "+old+" 替换为 "+replacement+
            "。用 edit(path='main.cpp',old='"+old+"',text='"+replacement+
            "',then='run',capture=0) 一次替换并试跑，核对控制台并只回复实际输出。操作仅限这个源文件，保持草稿。"+
            (prefix.equals("flash")?"请在一个 Code Mode exec 内先 await tools.mcp__vf__workspace({op:'list'}) 再 await tools.mcp__vf__edit，text 返回结果。":"");
        int begin=posts.get();limit=Math.min(begin+budget,10);
        test.waitForIdleSync();
        var task=main(()->{
            check(a.approvalMode()==Approval.AUTO&&panel.engine()==AgentDriver.Engine.CODEX&&
                panel.choices().model().slug().equals(model)&&(!move?a.current().name.equals(name):true),"profile");
            ((EditText)field(panel,"input")).setText(text);
            var v=(View)field(panel,"send");
            check(v.isShown()&&v.isEnabled()&&"SEND".equals(String.valueOf(v.getTag()))&&v.performClick()&&a.operator.active(),"composer");
            return (StudioOperator.ProviderTask)field(field(a.operator,"current"),"modelTask");
        });
        var grant=main(()->field(a.operator,"current"));
        int prompts=0;
        boolean awake=false;
        long end=SystemClock.elapsedRealtime()+52000;
        while(main(a.operator::active)&&SystemClock.elapsedRealtime()<end){
            awake|=main(()->a.deviceUi().root.getKeepScreenOn());
            if(main(()->field(grant,"confirmation")!=null)){prompts++;break;}
            Thread.sleep(80);
        }
        if(main(a.operator::active))main(()->{a.operator.interrupt("QA stopped");return null;});
        test.waitForIdleSync();
        var driver=(CodexDriver)field(task,"driver");
        var session=field(driver,"session");var rpc=field(driver,"channel");
        out.putInt(prefix+"Prompts",prompts);
        out.putBoolean(prefix+"Awake",awake);
        out.putInt(prefix+"Posts",posts.get()-begin);
        out.putInt(prefix+"Tools",task.totals().tools());
        if(session!=null){
            out.putBoolean(prefix+"Resume",field(session,"prior")!=null);
            out.putBoolean(prefix+"Exec",String.valueOf(field(session,"trace")).contains("accepted "));
            out.putBoolean(prefix+"Direct",String.valueOf(field(session,"trace")).contains("direct "));
            out.putBoolean(prefix+"Call","tools/call".equals(field(field(session,"server"),"stage")));
            var route=(Set<?>)field(session,"audit");
            synchronized(route){
                var names=new TreeSet<String>();
                for(var atom:route)if(atom.toString().matches("[a-z_]{1,24}(?:\\.[a-z_]{1,24}){0,2}"))names.add(atom.toString());
                out.putString(prefix+"Routes",String.join("/",names));
            }
        }
        boolean answer=rpc!=null&&!((String)field(rpc,"answer")).isBlank();
        out.putBoolean(prefix+"Final",answer);
        String last=rpc==null?"":String.valueOf(field(rpc,"lastRequest"));
        if(Set.of("mcpServer/elicitation/request","item/fileChange/requestApproval","item/commandExecution/requestApproval").contains(last))
            out.putString(prefix+"Request",last);
        String feed=main(()->CodexUiChecks.text(((ChatFeed)field(panel,"feed")).view));
        var code=java.util.regex.Pattern.compile("CX-[A-Z0-9-]{3,25}").matcher(feed);
        if(code.find())out.putString(prefix+"Code",code.group());
        var http=java.util.regex.Pattern.compile("HTTP ([0-9]{3})").matcher(feed);
        if(http.find())out.putString(prefix+"Http",http.group(1));
        boolean target=main(()->a.current().name.equals(name)&&a.current().source().equals(program(move?"BOLD":replacement)));
        boolean compiled=!move&&main(()->a.deviceUi().console.getText().toString().contains(replacement));
        out.putBoolean(prefix+"Target",target);
        out.putBoolean(prefix+"Compiled",compiled);
        return answer&&prompts==0&&target&&(move||compiled)&&task.totals().tools()>0;
    }
}
