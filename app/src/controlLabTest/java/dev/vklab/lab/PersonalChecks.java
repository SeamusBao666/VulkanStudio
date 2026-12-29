package dev.vklab.lab;

import android.os.Bundle;
import android.webkit.WebView;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import static dev.vklab.lab.StudioAiChecks.check;

/** Only a synthetic, non-authentication marker on the reserved .invalid domain. */
final class PersonalChecks {
    private static final String PROBE="https://cookie-probe.invalid/";
    private interface Step{void run()throws Exception;}
    private static void step(StudioAiChecks test,Step action)throws Exception{
        var done=new CompletableFuture<Boolean>();
        test.runOnMainSync(()->{try{action.run();done.complete(true);}catch(Throwable t){done.completeExceptionally(t);}});
        done.get(5,TimeUnit.SECONDS);
    }
    @SuppressWarnings("unchecked") private static <T> T field(Object obj,String name)throws Exception{
        var f=obj.getClass().getDeclaredField(name);f.setAccessible(true);return (T)f.get(obj);
    }
    private static void click(android.view.View v){check(v!=null&&v.isShown()&&v.performClick(),"button did not respond");}
    private static android.view.View control(WebDock dock,int i)throws Exception{
        android.view.View handle=field(dock,"handle");
        return ((android.view.ViewGroup)handle.getParent()).getChildAt(i>=3?i+1:i);
    }
    private static void menu(StudioAiChecks test,StudioActivity a)throws Exception{
        step(test,()->a.deviceUi().bridge.performClick());
        Thread.sleep(340);
        step(test,()->{
            java.util.Map<android.app.AlertDialog,Integer> m=field(a.controls,"dialogs");
            for(var d:m.keySet())if(d.isShowing()&&d.getListView()!=null){
                var list=d.getListView();
                int n=list.getCount()-1;
                if(a.getString(R.string.browser_personal).equals(list.getItemAtPosition(n).toString())){
                    list.performItemClick(list.getAdapter().getView(n,null,list),n,list.getAdapter().getItemId(n));
                    return;
                }
            }
            throw new AssertionError("menu entry");
        });
        Thread.sleep(650);
    }
    private static void demoState(StudioAiChecks test,PersonalWindow tab,boolean initialize)throws Exception{
        var checked=new CompletableFuture<String>();
        step(test,()->{
            // loadDataWithBaseURL has a synthetic base URI and a null history URL.
            check("VicoFun Web Lab".equals(tab.view.getTitle()),"demo only");
            String change=initialize?"document.getElementById('q').value='Demo';document.getElementById('go').click();":"";
            tab.view.evaluateJavascript("(()=>{if(document.baseURI!=='"+BrowserWindow.DEMO+"')return false;"+
                change+"return document.getElementById('result').textContent.trim().replace(/ +/g,' ')==='01 Demo'&&document.getElementById('q').value==='Demo'})()",checked::complete);
        });
        check("true".equals(checked.get(4,TimeUnit.SECONDS)),"tab state");
    }
    private static void holdLink(StudioAiChecks test,WebDock dock,PersonalWindow tab,Bundle out)throws Exception{
        var ready=new CompletableFuture<String>();
        step(test,()->{
            check("VicoFun Web Lab".equals(tab.view.getTitle()),"fixture link");
            tab.view.evaluateJavascript("(()=>{if(document.baseURI!=='"+BrowserWindow.DEMO+"')return false;"+
                "let a=document.querySelector('a');a.href='https://example.org/';"+
                "a.setAttribute('style','position:fixed;left:0;top:0;width:100%;height:80px;z-index:99');return true})()",ready::complete);
        });
        check("true".equals(ready.get(4,TimeUnit.SECONDS)),"link source");
        Thread.sleep(360);
        long down=android.os.SystemClock.uptimeMillis();
        for(int kind:new int[]{0,1}){
            step(test,()->{
                var ev=android.view.MotionEvent.obtain(down,android.os.SystemClock.uptimeMillis(),kind,80,60,0);
                try{tab.view.dispatchTouchEvent(ev);}finally{ev.recycle();}
            });
            if(kind==0)Thread.sleep(android.view.ViewConfiguration.getLongPressTimeout()+650);
        }
        step(test,()->{
            android.app.AlertDialog prompt=field(dock,"sheet");
            check(prompt!=null&&prompt.isShowing(),"long press");
            click(prompt.getButton(android.app.AlertDialog.BUTTON_POSITIVE));
        });
        final PersonalWindow[] target=new PersonalWindow[1];
        Thread.sleep(450);
        step(test,()->{
            java.util.List<PersonalWindow> tabs=field(dock,"tabs");
            target[0]=field(dock,"active");
            check(target[0]!=null&&tabs.size()==3&&target[0]!=tab,"new link tab");
        });
        test.awaitUi(()->"Example Domain".equals(target[0].view.getTitle()),"public example.org");
        step(test,()->{
            check("https://example.org/".equals(target[0].view.getUrl()),"URL");
            out.putString("longPress","PASS real WebView long press to third tab, example.org URL and title");
        });
        Thread.sleep(240);
    }
    private static void panel(StudioAiChecks test,Bundle out)throws Exception{
        var a=(StudioActivity)test.startActivitySync(new android.content.Intent(test.getTargetContext(),StudioActivity.class)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            test.awaitUi(()->a.foreground()&&a.hasWindowFocus(),"editor");
            WebDock dock=(WebDock)a.operator.browser.pages;
            menu(test,a);
            final int[] rect=new int[4];
            final PersonalWindow[] first=new PersonalWindow[1];
            step(test,()->{
                android.app.Dialog shell=field(dock,"shell");
                check(shell!=null&&shell.isShowing(),"shell");
                var decor=shell.getWindow().getDecorView();
                rect[0]=decor.getWidth();rect[1]=decor.getHeight();
                check(rect[0]>a.deviceUi().root.getWidth()*.85,"fullscreen");
                check((shell.getWindow().getAttributes().flags&android.view.WindowManager.LayoutParams.FLAG_SECURE)==0,"ordinary tab allows user screenshots");
                first[0]=field(dock,"active");first[0].home(BrowserWindow.DEMO);
                out.putString("menu","PASS overflow, full window "+rect[0]+"x"+rect[1]);
                click(control(dock,3));
            });
            Thread.sleep(450);
            step(test,()->{
                android.app.Dialog shell=field(dock,"shell");
                var win=shell.getWindow();var decor=win.getDecorView();
                check(decor.getHeight()<rect[1]&&decor.getWidth()<=rect[0],"compact");
                rect[2]=win.getAttributes().x;rect[3]=win.getAttributes().y;
                android.view.View grip=control(dock,0);
                long base=android.os.SystemClock.uptimeMillis();
                for(int kind:new int[]{0,2,1}){
                    var e=android.view.MotionEvent.obtain(base,base+kind*10,kind,kind==0?14:160,kind==0?13:140,0);
                    try{grip.dispatchTouchEvent(e);}finally{e.recycle();}
                }
                out.putString("mini","PASS "+decor.getWidth()+"x"+decor.getHeight());
            });
            Thread.sleep(300);
            step(test,()->{
                android.app.Dialog shell=field(dock,"shell");
                var p=shell.getWindow().getAttributes();
                check(p.x!=rect[2]||p.y!=rect[3],"drag");
                out.putString("drag","PASS moved within Studio");
            });
            test.awaitUi(()->"VicoFun Web Lab".equals(first[0].view.getTitle()),"self-test fixture");
            demoState(test,first[0],true);
            step(test,()->{
                check(!dock.offerLink(first[0],"file:///blocked"),"blocked scheme");
                check(dock.offerLink(first[0],"https://example.org/"),"link menu");
                android.app.AlertDialog prompt=field(dock,"sheet");
                check(prompt.isShowing(),"open in tab dialog");
                prompt.cancel();
                out.putString("link","PASS HTTPS prompt and invalid scheme refusal");
            });
            Thread.sleep(250);
            step(test,()->{
                click(control(dock,2));
            });
            Thread.sleep(350);
            step(test,()->{
                java.util.List<PersonalWindow> tabs=field(dock,"tabs");
                check(tabs.size()==2&&tabs.get(0)==first[0]&&field(dock,"active")==tabs.get(1),"new page");
                click(control(dock,1));
            });
            Thread.sleep(350);
            step(test,()->{
                android.app.AlertDialog list=field(dock,"sheet");
                check(list.isShowing(),"tabs menu");
                android.view.View v=list.findViewById(R.id.browser_tab_list);
                var firstRow=(android.view.ViewGroup)((android.view.ViewGroup)((android.widget.ScrollView)v).getChildAt(0)).getChildAt(0);
                click(firstRow.getChildAt(0));
            });
            Thread.sleep(450);
            step(test,()->{
                check(field(dock,"active")==first[0]&&first[0].view.isShown(),"switch");
                check("VicoFun Web Lab".equals(first[0].view.getTitle()),"previous tab restored");
                out.putString("tabs","PASS create, switch and restore previous document");
                click(control(dock,4));
            });
            Thread.sleep(300);
            step(test,()->check((boolean)field(dock,"strip")&&!(boolean)field(dock,"hidden"),"folded"));
            menu(test,a);
            demoState(test,first[0],false);
            out.putString("state","PASS typed Demo and counter 01 survive switch + fold + restore");
            step(test,()->{
                check(first[0]==field(dock,"active")&&first[0].view.isShown(),"reopen");
                out.putString("restore","PASS fold, menu restore, selected tab retained");
            });
            holdLink(test,dock,first[0],out);
            step(test,()->click(control(dock,1)));
            Thread.sleep(350);
            step(test,()->{
                android.app.AlertDialog list=field(dock,"sheet");
                android.view.View v=list.findViewById(R.id.browser_tab_list);
                var rows=(android.view.ViewGroup)((android.widget.ScrollView)v).getChildAt(0);
                click(((android.view.ViewGroup)rows.getChildAt(2)).getChildAt(1));
                java.util.List<PersonalWindow> tabs=field(dock,"tabs");
                check(tabs.size()==2,"close just one tab");
                click(control(dock,5));
                check(tabs.isEmpty()&&(boolean)field(dock,"hidden"),"close all");
                out.putString("close","PASS close one tab from menu, then close browser");
            });
        }finally{test.runOnMainSync(()->{a.operator.browser.pages.destroy();a.finish();});}
    }
    static void run(StudioAiChecks test,String mode,Bundle out)throws Exception{
        if("browser-launch".equals(mode)){BrowserLaunchChecks.run(test,out);return;}
        if("browser-panel".equals(mode)){panel(test,out);return;}
        var marker=new CompletableFuture<Boolean>();
        out.putInt("process",android.os.Process.myPid());
        test.runOnMainSync(()->{
            WebView view=null;
            try{
                view=new WebView(test.getTargetContext());
                var profile=PersonalWindow.separate(view,"StudioPersistenceCheck");
                var cookies=profile.getCookieManager();
                out.putString("profile","PASS separate profile");
                if("browser-profile".equals(mode)){
                    cookies.setCookie(PROBE,"demo_marker=on; Secure; Max-Age=600; Path=/",ok->{
                        cookies.flush();marker.complete(ok);
                    });
                }else{
                    boolean found="demo_marker=on".equals(cookies.getCookie(PROBE));
                    // Only check the marker on a synthetic origin, never enumerate or log cookies.
                    boolean isolated=android.webkit.CookieManager.getInstance().getCookie(PROBE)==null;
                    out.putString("isolated",isolated?"PASS":"FAIL");
                    cookies.removeAllCookies(ignored->{cookies.flush();marker.complete(found&&isolated);});
                }
            }catch(Throwable e){marker.completeExceptionally(e);}
            finally{if(view!=null)view.destroy();}
        });
        check(marker.get(10,TimeUnit.SECONDS),"persistent marker");
        out.putString(mode,"PASS");
    }
}
