package dev.vklab.lab;

import android.app.*;
import android.content.Intent;
import android.os.Bundle;
import android.view.WindowManager;
import android.widget.TextView;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static dev.vklab.lab.StudioAiChecks.check;
import static dev.vklab.lab.Protocol.obj;

/** Simulated provider, no key, no wireless pairing. Only Cancel is used in the actual review dialog. */
final class BrowserLaunchChecks {
    static <T> T ui(Instrumentation test,Callable<T> action)throws Exception{
        var step=new FutureTask<>(action);test.runOnMainSync(step);return step.get();
    }
    private static Object field(Object obj,String name)throws Exception{
        var f=obj.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(obj);
    }
    private static String fixture(Instrumentation test,android.webkit.WebView view,String code)throws Exception{
        var result=new CompletableFuture<String>();
        ui(test,()->{
            check(BrowserWindow.DEMO.equals(view.getUrl()),"local demo only");
            view.evaluateJavascript(code,result::complete);
            return null;
        });
        return result.get(4,TimeUnit.SECONDS);
    }
    private static boolean secure(Dialog dialog){
        return (dialog.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)!=0;
    }
    private static void miniInput(Instrumentation test,StudioActivity a,WebDock dock,String kind,Bundle out)throws Exception{
        var input=ui(test,()->{
            var shell=(Dialog)field(dock,"shell");
            check(!secure(shell)&&shell.isShowing(),"ordinary "+kind+" page is capturable");
            var resize=(TextView)field(dock,"resize");
            if(!(boolean)field(dock,"small"))check(resize.performClick(),"minimize");
            check((shell.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)!=0,"mini keyboard");
            return (android.widget.EditText)field(((Assistant)field(a,"assistant")).codex,"input");
        });
        for(int i=0;i<50&&!ui(test,a::hasWindowFocus);i++)Thread.sleep(50);
        ui(test,()->{
            check(input.isShown()&&input.hasWindowFocus()&&input.isEnabled()&&input.requestFocus(),"AI input focus "+kind);
            return null;
        });
        Thread.sleep(180);
        // Match liveInput: commit to the focused editor via its actual IME connection.
        // Synthetic hardware keystrokes may instead stay in the system keyboard's composition buffer.
        ui(test,()->{
            check(input.hasWindowFocus()&&input.isFocused()&&a.getCurrentFocus()==input,"retained input focus "+kind);
            var connection=input.onCreateInputConnection(new android.view.inputmethod.EditorInfo());
            check(connection!=null&&connection.commitText("mini",1),"composer IME "+kind);
            return null;
        });
        test.waitForIdleSync();
        ui(test,()->{
            boolean typed=input.getText().toString().contains("mini");
            boolean visible=((Dialog)field(dock,"shell")).isShowing()&&(boolean)field(dock,"small")&&!(boolean)field(dock,"hidden");
            out.putString("mini"+kind,"committed="+typed+" visible="+visible+" focused="+input.isFocused());
            check(typed,"AI input text "+kind);
            check(visible,"mini window visible "+kind);
            input.setText("");input.clearFocus();
            check(((TextView)field(dock,"resize")).performClick(),"restore");
            return null;
        });
        // Only the bundled, offline demo in this target window. Do not capture any
        // other app, the display, a personal account or system UI.
        var copied=new CompletableFuture<Integer>();
        var pixels=android.graphics.Bitmap.createBitmap(180,320,android.graphics.Bitmap.Config.ARGB_8888);
        Thread.sleep(240);
        ui(test,()->{
            var window=((Dialog)field(dock,"shell")).getWindow();
            android.view.PixelCopy.request(window,pixels,copied::complete,new android.os.Handler(a.getMainLooper()));
            return null;
        });
        check(copied.get(4,TimeUnit.SECONDS)==android.view.PixelCopy.SUCCESS&&!BrowserWindow.uniform(pixels),"page pixels "+kind);
        pixels.recycle();
        out.putString("focus"+kind,"PASS IME connection committed into Agent with "+kind+" mini window visible, ordinary page capturable");
    }
    private static void followUp(Instrumentation test,StudioActivity a,Bundle out)throws Exception{
        var dock=(WebDock)a.operator.browser.pages;
        class Script implements ProviderChecks.Reply{
            volatile int step;
            volatile boolean staleImage,received;
            public boolean browserOnly(){return true;}
            public boolean simulateDeepSeek(){return true;}
            public String respond(org.json.JSONObject result,android.graphics.Bitmap image){
                switch(step++){
                    case 0:return obj("action","browser_open","url",BrowserWindow.DEMO).toString();
                    case 1:return obj("action","browser_view").toString();
                    case 2:
                        staleImage=image!=null;
                        return obj("action","browser_view").toString();
                    default:
                        received=image!=null&&result.has("deviceFrame");
                        return obj("action","done","message","Checked").toString();
                }
            }
        }
        var script=new Script();
        ui(test,()->{
            dock.plan(BrowserWindow.DEMO,true).bind().run();
            ProviderChecks.begin(a,"网页自测",new StudioOperator.Grant(false),script,null);
            return null;
        });
        boolean sent=false;
        for(int i=0;i<500&&!sent;i++){
            sent=ui(test,()->{
                var session=field(a.operator,"current");
                if(session==null||script.step!=2||field(session,"worker")==null)return false;
                return a.operator.add("请重新查看");
            });
            if(!sent)Thread.sleep(25);
        }
        for(int i=0;i<150&&ui(test,a.operator::active);i++)Thread.sleep(100);
        check(sent&&script.step==4&&!script.staleImage&&script.received&&!ui(test,a.operator::active),
            "follow-up while viewing "+sent+" "+script.step+" "+script.staleImage+" "+script.received);
        out.putString("follow","PASS follow-up during public view, previous image withheld and new view received");
    }
    static void toolbar(Instrumentation test,StudioActivity a,Bundle out)throws Exception{
        var dock=(WebDock)a.operator.browser.pages;
        class Script implements ProviderChecks.Reply{
            volatile int step;
            public boolean simulateDeepSeek(){return true;}
            public String respond(org.json.JSONObject r,android.graphics.Bitmap image)throws Exception{
                check(!r.has("error"),"toolbar "+step);
                switch(step++){
                    case 0:return obj("action","browser_open").toString();
                    case 1:return obj("action","browser_window","target","small").toString();
                    case 2:
                        check("small".equals(r.getString("mode")),"mini");
                        return obj("action","browser_window","target","strip").toString();
                    case 3:
                        check("strip".equals(r.getString("mode")),"strip");
                        return obj("action","browser_window","target","move","x",860,"y",135).toString();
                    case 4:
                        check(r.getInt("x")==860&&r.getInt("y")==135&&"strip".equals(r.getString("mode")),"move");
                        return obj("action","browser_window","target","fullscreen").toString();
                    case 5:
                        check("fullscreen".equals(r.getString("mode")),"full");
                        return obj("action","browser_tabs","target","new").toString();
                    case 6:
                        check(r.getJSONArray("tabs").length()==2,"new");
                        return obj("action","browser_navigate","url",BrowserWindow.DEMO).toString();
                    case 7:
                        check(image!=null,"go");
                        var links=r.getJSONArray("controls");
                        for(int i=0;i<links.length();i++){
                            var link=links.getJSONObject(i);
                            if(link.getString("role").equals("link"))
                                return obj("action","browser_click","deviceFrame",r.getString("deviceFrame"),"ref",link.getInt("ref")).toString();
                        }
                        throw new AssertionError("missing visible demo link");
                    case 8:
                        check(r.getBoolean("dispatched"),"tap");
                        return obj("action","browser_view").toString();
                    case 9:
                        check(image!=null,"view");
                        return obj("action","browser_window","target","back").toString();
                    case 10:
                        check(image!=null,"back");
                        return obj("action","browser_window","target","forward").toString();
                    case 11:
                        check(image!=null,"forward");
                        return obj("action","browser_tabs","target","list").toString();
                    case 12:
                        check(r.getJSONArray("tabs").length()==2,"tabs");
                        return obj("action","browser_tabs","target","close","tab",r.getInt("activeTab")).toString();
                    case 13:return obj("action","browser_window","target","status").toString();
                    case 14:
                        check(r.getInt("tabCount")==1,"closed one");
                        return obj("action","browser_open","url","https://example.org/").toString();
                    case 15:
                        check(image!=null,"reopen after close");
                        return obj("action","browser_window","target","desktop").toString();
                    case 16:
                        check(image!=null&&image.getWidth()==1280&&"desktop".equals(r.getString("layout")),"desktop");
                        return obj("action","browser_window","target","mobile").toString();
                    case 17:
                        check(image!=null&&image.getWidth()==480&&"mobile".equals(r.getString("layout")),"mobile");
                        return obj("action","browser_tabs","target","close","tab",r.getInt("activeTab")).toString();
                    case 18:return obj("action","view","target","terminal").toString();
                    case 19:
                        check(r.getBoolean("terminalVisible"),"terminal");
                        return obj("action","terminal_command","text","pwd").toString();
                    case 20:
                        check(r.has("cwd"),"pwd");
                        return obj("action","view","target","console").toString();
                    default:
                        check(!r.optBoolean("isError"),"output");
                        return obj("action","done","message","Checked").toString();
                }
            }
        }
        var script=new Script();
        ui(test,()->{
            ProviderChecks.begin(a,"操作内置浏览器，试试窗口、标签和前进后退",new StudioOperator.Grant(false),script,null);
            return null;
        });
        for(int i=0;i<420&&ui(test,a.operator::active);i++)Thread.sleep(100);
        ui(test,()->{
            check(script.step==22&&!a.operator.active(),"toolbar step "+script.step);
            check(((List<?>)field(dock,"tabs")).size()==1,"one blank tab left");
            check(((TextView)field(dock,"end")).performClick(),"close browser");
            return null;
        });
        out.putString("toolbar","PASS blank, mini, strip, move, full, new, navigate, click by ref, view, back, forward, list, close tab, status, reopen, desktop, mobile, editor terminal, pwd, output");
    }
    static void closeAndReopen(Instrumentation test,StudioActivity a,Bundle out,boolean loading)throws Exception{
        var dock=(WebDock)a.operator.browser.pages;
        var ready=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        class Script implements ProviderChecks.Reply{
            volatile int step;
            volatile boolean reopened;
            String oldFrame;
            public boolean simulateDeepSeek(){return true;}
            public String respond(org.json.JSONObject r,android.graphics.Bitmap image)throws Exception{
                int at=step++;
                if(at==0)return obj("action","browser_open","url",BrowserWindow.DEMO).toString();
                if(at==1&&!loading){
                    oldFrame=r.getString("deviceFrame");
                    ready.countDown();
                    check(release.await(15,TimeUnit.SECONDS),"closing");
                    return obj("action","done","message","Stale answer").toString();
                }
                if(at==(loading?1:2))return obj("action","browser_open","url",BrowserWindow.DEMO).toString();
                reopened=image!=null&&!r.getString("deviceFrame").equals(oldFrame);
                return obj("action","done","message","Checked").toString();
            }
        }
        var script=new Script();
        try{
            ui(test,()->{
                ProviderChecks.begin(a,"打开内置浏览器，按需重新打开网页",new StudioOperator.Grant(false),script,null);
                return null;
            });
            if(!loading)check(ready.await(18,TimeUnit.SECONDS),"waiting for provider");
            boolean closed=false;
            for(int i=0;i<400&&!closed;i++){
                closed=ui(test,()->{
                    var button=(TextView)field(dock,"end");
                    if(button==null||field(dock,"owner")==null)return false;
                    if(loading&&field(field(a.operator,"current"),"worker")==null)return false;
                    if(!loading){
                        var hand=(TextView)field(dock,"hand");
                        check(hand.performClick()&&dock.paused(),"pause first");
                    }
                    check(button.performClick()&&!dock.paused()&&field(dock,"shell")==null,"close window");
                    check(a.operator.active()&&!a.operator.browser.open(),"task survives");
                    return true;
                });
                if(!closed)Thread.sleep(20);
            }
            check(closed,"visible close");
            release.countDown();
            for(int i=0;i<220&&ui(test,a.operator::active);i++)Thread.sleep(100);
            out.putInt(loading?"loadSteps":"closeSteps",script.step);
            ui(test,()->{
                check(script.reopened&&!a.operator.active()&&field(dock,"active")!=null,"fresh tab");
                check(((TextView)field(dock,"end")).performClick(),"close final");
                return null;
            });
            out.putString(loading?"closeLoad":"closePaused","PASS closed window only, same Agent reopened page with fresh frame");
        }finally{release.countDown();}
    }
    static void bookmarks(Instrumentation test,StudioActivity a,Bundle out)throws Exception{
        var dock=(WebDock)a.operator.browser.pages;
        class Script implements ProviderChecks.Reply{
            volatile int step;
            int saved;
            public boolean simulateDeepSeek(){return true;}
            public String respond(org.json.JSONObject r,android.graphics.Bitmap image)throws Exception{
                check(!r.has("error"),"bookmark step "+step);
                switch(step++){
                    case 0:return obj("action","browser_open","url","https://example.org/").toString();
                    case 1:
                        check(image!=null&&r.has("controls"),"visible controls");
                        return obj("action","browser_bookmarks","target","add").toString();
                    case 2:
                        saved=r.getInt("bookmark");
                        return obj("action","browser_bookmarks","target","list").toString();
                    case 3:
                        check(r.getJSONArray("bookmarks").getJSONObject(0).getInt("bookmark")==saved,"list");
                        return obj("action","browser_bookmarks","target","open","bookmark",saved).toString();
                    case 4:
                        check(image!=null&&r.getJSONArray("tabs").length()==2,"open bookmark in new tab");
                        return obj("action","browser_window","target","status").toString();
                    case 5:
                        check(!r.getBoolean("soundEnabled"),"new tab muted");
                        if(!r.getBoolean("soundSupported")){step=8;return obj("action","done","message","Checked").toString();}
                        return obj("action","browser_window","target","unmute").toString();
                    case 6:
                        check(r.getBoolean("soundEnabled"),"unmuted");
                        return obj("action","browser_window","target","mute").toString();
                    default:
                        check(!r.getBoolean("soundEnabled"),"muted");
                        return obj("action","done","message","Checked").toString();
                }
            }
        }
        var script=new Script();
        ui(test,()->{
            ProviderChecks.begin(a,"浏览器打开 example.org，加入书签，查看书签并新建标签打开，开启声音再静音",new StudioOperator.Grant(false),script,null);
            return null;
        });
        for(int i=0;i<400&&ui(test,a.operator::active);i++)Thread.sleep(100);
        out.putInt("bookmarkStep",script.step);
        check(script.step==8&&!ui(test,a.operator::active),"bookmark actions");
        ui(test,()->{
            check(dock.bookmarks("add",0,0).getInt("bookmark")==script.saved,"dedup");
            check(((TextView)field(dock,"end")).performClick(),"close browser");
            check(field(dock,"shell")==null&&field(dock,"preview")==null&&field(dock,"frame")==null&&
                ((List<?>)field(dock,"tabs")).isEmpty(),"release browser");
            check(dock.bookmarks("list",0,0).getInt("total")==1,"keep bookmarks");
            return null;
        });
        var removed=new AtomicInteger();
        ui(test,()->{
            ProviderChecks.begin(a,"删除书签 #"+script.saved,new StudioOperator.Grant(false),new ProviderChecks.Reply(){
                public boolean simulateDeepSeek(){return true;}
                public String respond(org.json.JSONObject r,android.graphics.Bitmap image){
                    if(removed.getAndIncrement()==0)return obj("action","browser_bookmarks","target","remove","bookmark",script.saved).toString();
                    return obj("action","done","message","Verified").toString();
                }
            },null);
            return null;
        });
        for(int i=0;i<160&&ui(test,a.operator::active);i++)Thread.sleep(100);
        check(removed.get()==2&&ui(test,()->dock.bookmarks("list",0,0).getInt("total")==0),"remove by exact id");
        out.putString("bookmarks","PASS Koog add/list/open in new tab, dedup, close and release, keep, remove by requested id and verify empty");
    }
    static void clearReview(Instrumentation test,StudioActivity a,Bundle out)throws Exception{
        var dock=(WebDock)a.operator.browser.pages;
        var before=ui(test,()->{dock.blank();return field(dock,"active");});
        class Script implements ProviderChecks.Reply{
            volatile int step;
            public boolean simulateDeepSeek(){return true;}
            public String respond(org.json.JSONObject r,android.graphics.Bitmap image){
                step++;
                return obj("action","browser_window","target","clear").toString();
            }
        }
        var script=new Script();
        ui(test,()->{
            ProviderChecks.begin(a,"清除内置浏览器数据",new StudioOperator.Grant(true),script,null);return null;
        });
        AlertDialog approval=null;
        for(int i=0;i<120&&approval==null;i++){
            approval=ui(test,()->{
                var task=field(a.operator,"current");
                return task==null?null:(AlertDialog)field(task,"confirmation");
            });
            if(approval==null)Thread.sleep(100);
        }
        var review=approval;
        ui(test,()->{
            check(review!=null&&review.isShowing()&&script.step==1,"clear waiting for user");
            check(a.controls.focusedWindow()==null,"no approval control");
            review.cancel();
            check(field(dock,"active")==before,"cancel retains tab");
            ((TextView)field(dock,"end")).performClick();
            return null;
        });
        out.putString("clear","PASS manual clear requests human approval, no synthetic target, cancellation retained original tab");
    }
    private static void mixedReview(Instrumentation test,StudioActivity a,Bundle out)throws Exception{
        var dock=(WebDock)a.operator.browser.pages;
        class Script implements ProviderChecks.Reply{
            volatile int step;
            public boolean simulateDeepSeek(){return true;}
            public String respond(org.json.JSONObject result,android.graphics.Bitmap image)throws Exception{
                switch(step++){
                    case 0:return obj("action","browser_open","url",BrowserWindow.DEMO).toString();
                    case 1:return obj("action","browser_click","deviceFrame",result.getString("deviceFrame"),"x",789,"y",375).toString();
                    case 2:return obj("action","browser_view").toString();
                    case 3:return obj("action","browser_reload").toString();
                    case 4:
                        check(image!=null&&result.has("deviceFrame")&&result.getBoolean("reloaded"),"verified refresh");
                        return obj("action","browser_navigate","url",BrowserWindow.DEMO).toString();
                    case 5:return obj("action","browser_tabs","target","switch","tab",1).toString();
                    case 6:return obj("action","browser_open","url","https://example.org/").toString();
                    default:
                        check(image!=null&&result.has("deviceFrame"),"new site image");
                        return obj("action","done","message","Checked").toString();
                }
            }
        }
        var script=new Script();
        ui(test,()->{
            ProviderChecks.begin(a,"检查工程状态",new StudioOperator.Grant(false),script,null);
            return null;
        });
        for(int i=0;i<320&&ui(test,a.operator::active);i++)Thread.sleep(100);
        ui(test,()->{
            check(script.step==8&&!a.operator.active()&&!a.operator.devices.open(),"auto approval step "+script.step);
            check(((List<?>)field(dock,"tabs")).size()==2,"both public tabs present");
            check(((TextView)field(dock,"end")).performClick()&&((List<?>)field(dock,"tabs")).isEmpty()&&
                (boolean)field(dock,"hidden")&&field(dock,"active")==null,"close whole browser");
            return null;
        });
        out.putString("auto","PASS mixed task open, click, view, verified reload, navigate, switch, public new site without dialog, close clears tabs");
    }
    private static void localTap(Instrumentation test,SharedPageView surface,float x,float y)throws Exception{
        ui(test,()->{
            check(surface.isShown()&&surface.getDrawable()!=null,"live viewer");
            var bounds=surface.getDrawable().getBounds();
            float[] point={x*bounds.width(),y*bounds.height()};
            surface.getImageMatrix().mapPoints(point);
            long now=android.os.SystemClock.uptimeMillis();
            for(int kind:new int[]{0,1}){
                var e=android.view.MotionEvent.obtain(now,now+kind*70,kind,point[0],point[1],0);
                e.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
                try{check(surface.dispatchTouchEvent(e),"live touch "+kind);}finally{e.recycle();}
            }
            return null;
        });
        Thread.sleep(520);
    }
    private static void liveInput(Instrumentation test,StudioActivity a,WebDock dock,PersonalWindow tab,Bundle out)throws Exception{
        var surface=(SharedPageView)field(dock,"preview");
        var access=a.operator.devices;
        ui(test,()->{
            var fold=(TextView)field(dock,"fold");
            var resize=(TextView)field(dock,"resize");
            var handle=(TextView)field(dock,"handle");
            check(fold.performClick()&&(boolean)field(dock,"strip")&&!(boolean)field(dock,"hidden")&&
                a.operator.browser.open()&&!access.open()&&!dock.paused()&&field(access,"badge")==null,"fold into browser, no duplicate controls");
            check(((TextView)field(dock,"hand")).getParent()==handle.getParent()&&
                ((TextView)field(dock,"hand")).isShown()&&!surface.isShown()&&
                ((android.view.ViewGroup)field(dock,"agentBar")).getChildCount()==1,"only pause in strip");
            var dialog=(Dialog)field(dock,"shell");
            var lp=dialog.getWindow().getAttributes();
            int top=lp.y;
            long time=android.os.SystemClock.uptimeMillis();
            for(int action:new int[]{0,2,1}){
                var e=android.view.MotionEvent.obtain(time,time+action*10,action,20,action==0?20:150,0);
                try{handle.dispatchTouchEvent(e);}finally{e.recycle();}
            }
            check(top!=dialog.getWindow().getAttributes().y,"drag collapsed strip");
            check(fold.performClick()&&!(boolean)field(dock,"strip")&&(boolean)field(dock,"small"),"strip to mini");
            check(fold.performClick()&&resize.performClick()&&!(boolean)field(dock,"small")&&
                field(dock,"shared")==tab&&a.operator.browser.open()&&!access.open()&&!dock.paused(),"strip to full");
            return null;
        });
        Thread.sleep(480);
        localTap(test,surface,.265f,.373f);
        check(fixture(test,tab.view,"document.activeElement.id").contains("q"),"human focus on live tab");
        ui(test,()->{
            var input=surface.onCreateInputConnection(new android.view.inputmethod.EditorInfo());
            check(input!=null&&input.commitText("shared",1),"human IME");
            return null;
        });
        Thread.sleep(450);
        check(fixture(test,tab.view,"document.getElementById('q').value").contains("shared"),"same live field");
        localTap(test,surface,.786f,.380f);
        check(fixture(test,tab.view,"document.getElementById('result').textContent").contains("01  shared"),"human click");
        ui(test,()->{
            check(a.operator.browser.open()&&!access.open()&&!dock.paused()&&dock.interactive()!=null,"human did not pause Agent");
            var owner=(DeviceExecutor)field(dock,"owner");
            check(field(owner,"frame")==null,"old frame invalidated");
            dock.window("hide");a.options();
            return null;
        });
        Thread.sleep(340);
        ui(test,()->{
            var dialogs=(java.util.Map<?,?>)field(a.controls,"dialogs");
            for(var key:dialogs.keySet())if(key instanceof android.app.AlertDialog dlg&&dlg.isShowing()&&dlg.getListView()!=null){
                var list=dlg.getListView();
                int i=list.getCount()-1;
                if(i>=0&&a.getString(R.string.browser_personal).equals(list.getItemAtPosition(i).toString())){
                    list.performItemClick(list.getAdapter().getView(i,null,list),i,list.getAdapter().getItemId(i));
                    return null;
                }
            }
            throw new AssertionError("browser menu entry during AI");
        });
        Thread.sleep(340);
        ui(test,()->{
            check(!(boolean)field(dock,"hidden")&&!(boolean)field(dock,"strip")&&!dock.paused()&&field(dock,"shared")==tab,"menu restore");
            return null;
        });
        out.putString("liveInput","PASS drag strip, expand mini or full, menu restore, human touch and IME on private WebView during provider call, old frame invalidated");
    }
    private static void handoff(Instrumentation test,StudioActivity a,Bundle out)throws Exception{
        var dock=(WebDock)a.operator.browser.pages;
        var ready=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var seenAgain=new CountDownLatch(1);
        var finish=new CountDownLatch(1);
        class Script implements ProviderChecks.Reply{
            volatile int step;
            String first;
            android.graphics.Bitmap before;
            public boolean browserOnly(){return true;}
            public boolean simulateDeepSeek(){return true;}
            public String respond(org.json.JSONObject previous,android.graphics.Bitmap frame)throws Exception{
                switch(step++){
                    case 0:return obj("action","browser_navigate","url",BrowserWindow.DEMO).toString();
                    case 1:
                        out.putString("initial","keys="+previous.names()+" image="+(frame!=null));
                        first=previous.getString("deviceFrame");
                        before=frame;
                        ready.countDown();
                        check(release.await(30,TimeUnit.SECONDS),"interaction timeout");
                        return obj("action","done","message","Superseded reply").toString();
                    case 2:return obj("action","browser_view").toString();
                    case 3:
                        check(frame!=null&&before!=null&&!frame.sameAs(before)&&
                            !first.equals(previous.getString("deviceFrame")),"new page and frame");
                        seenAgain.countDown();
                        check(finish.await(30,TimeUnit.SECONDS),"return timeout");
                        return obj("action","done","message","Superseded reply").toString();
                    case 4:return obj("action","browser_view").toString();
                    case 5:
                        check(frame!=null&&previous.has("deviceFrame"),"must return to the public tab");
                        return obj("action","done","message","Checked").toString();
                    default:throw new AssertionError("extra request");
                }
            }
        }
        var script=new Script();
        try{
            ui(test,()->{
                // Seed only the packaged studio.invalid page in this offline fixture.
                // There is no Internet transport, real provider or approval dialog for the fixture.
                var demo=dock.plan(BrowserWindow.DEMO,true);
                demo.bind().run();
                ProviderChecks.begin(a,"网页自测",new StudioOperator.Grant(false),script,null);
                return null;
            });
            for(int i=0;i<240&&!ready.await(100,TimeUnit.MILLISECONDS)&&ui(test,a.operator::active);i++){
                if(i==50)ui(test,()->{
                    var session=field(a.operator,"current");
                    out.putString("waiting","step="+script.step+" confirmation="+(session!=null&&field(session,"confirmation")!=null)+
                        " open="+a.operator.devices.open()+" owner="+(field(dock,"owner")!=null));
                    return null;
                });
            }
            check(ready.getCount()==0,"first page step="+script.step);
            var group=(BrowserSession)field(dock,"publicPages");
            var tab=(PersonalWindow)group.selectedPage();
            var original=tab.view;
            liveInput(test,a,dock,tab,out);
            ui(test,()->{
                check(original==field(field(field(group,"current"),"window"),"web"),"shared identity");
                var hand=(TextView)field(dock,"hand");
                check(hand.isShown()&&hand.performClick(),"take");
                check(dock.paused()&&field(dock,"active")==tab&&((List<?>)field(dock,"tabs")).size()==1,"live takeover");
                check(hand.getText().equals(dock.tr("继续 AI","Resume AI")),"visible handback");
                check(original.getParent()==field(dock,"content"),"original mounted in dialog");
                return null;
            });
            release.countDown();
            miniInput(test,a,dock,"Shared",out);
            Thread.sleep(500);
            check(script.step==2&&ui(test,a.operator::active),"in-flight completion must wait");
            String count=fixture(test,original,"document.getElementById('go').click();document.getElementById('result').textContent");
            check(count.contains("02"),"same page counter");
            ui(test,()->{
                var hand=(TextView)field(dock,"hand");
                check(hand.isShown()&&hand.performClick()&&!dock.paused(),"hand back");
                return null;
            });
            check(seenAgain.await(15,TimeUnit.SECONDS),"agent re-observation step="+script.step);
            check(fixture(test,original,"document.getElementById('result').textContent").contains("02"),"no reload on resume");
            out.putString("shared","PASS identical WebView in dialog and private display, retained 02, stale reply held and fresh frame on resume");
            ui(test,()->{
                var hand=(TextView)field(dock,"hand");
                check(hand.performClick()&&dock.paused()&&tab==field(dock,"active"),"second takeover");
                var nav=(android.view.ViewGroup)field(dock,"nav");
                check(nav.getChildAt(2).performClick(),"reload shared tab");
                return null;
            });
            Thread.sleep(1100);
            check(fixture(test,original,"document.getElementById('result').textContent").contains("00"),"reload counter");
            ui(test,()->{
                var hand=(TextView)field(dock,"hand");
                var head=(android.view.ViewGroup)((android.view.View)field(dock,"handle")).getParent();
                check(((android.view.View)field(dock,"fold")).performClick()&&dock.paused()&&(boolean)field(dock,"strip"),"fold while paused");
                dock.openPersonal();
                check(dock.paused()&&hand.isShown()&&tab==field(dock,"active"),"same view after reload and show");
                check(head.getChildAt(2).performClick()&&field(dock,"active")!=tab,"second tab");
                check(hand.isShown()&&hand.getText().equals(dock.tr("继续 AI","Resume AI")),"return button");
                return null;
            });
            miniInput(test,a,dock,"Other",out);
            ui(test,()->{
                var other=(PersonalWindow)field(dock,"active");
                var shell=(Dialog)field(dock,"shell");
                check(PersonalWindow.password(android.text.InputType.TYPE_CLASS_TEXT|
                    android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD),"password editor");
                other.sensitive=true;dock.changed(other);
                check(secure(shell)&&!group.contains(other),"sensitive other tab stays outside grant");
                return null;
            });
            finish.countDown();
            Thread.sleep(450);
            ui(test,()->{
                var hand=(TextView)field(dock,"hand");
                check(hand.performClick()&&field(dock,"active")==null&&!dock.paused(),"other tab handback");
                return null;
            });
            for(int i=0;i<60&&ui(test,()->secure((Dialog)field(dock,"shell")));i++)Thread.sleep(50);
            check(ui(test,()->!secure((Dialog)field(dock,"shell"))),"returned after a safe frame");
            for(int i=0;i<160&&ui(test,a.operator::active);i++)Thread.sleep(100);
            check(script.step==6&&!ui(test,a.operator::active)&&!dock.paused(),"completed after handback "+script.step);
            ui(test,()->{
                check(!a.operator.devices.open()&&field(dock,"active")==tab&&original==tab.view&&
                    original.getParent()==field(dock,"content")&&((List<?>)field(dock,"tabs")).size()==2,
                    "task revoked but same tab retained");
                check(!dock.currentPlan().review().isEmpty(),"new review needed");
                tab.sensitive=true;
                try{dock.currentPlan();throw new AssertionError("sensitive sharing");}
                catch(java.io.IOException expected){}
                tab.sensitive=false;
                return null;
            });
            out.putString("retained","PASS reload, collapse, other tab isolation, completed task retains original WebView, fresh review, sensitive refusal");
            continuity(test,a,dock,tab,out);
            currentReview(test,a,tab,out);
            ui(test,()->{dock.destroy();return null;});
        }finally{release.countDown();finish.countDown();}
    }
    private static void continuity(Instrumentation test,StudioActivity a,WebDock dock,PersonalWindow tab,Bundle out)throws Exception{
        class Script implements ProviderChecks.Reply{
            volatile int step;
            volatile boolean received;
            public boolean simulateDeepSeek(){return true;}
            public String respond(org.json.JSONObject previous,android.graphics.Bitmap frame){
                if(step++==0)return obj("action","browser_view").toString();
                received=frame!=null&&previous.has("deviceFrame");
                return obj("action","done","message","Checked").toString();
            }
        }
        var script=new Script();
        var original=tab.view;
        ui(test,()->{
            check(((TextView)field(dock,"fold")).performClick()&&(boolean)field(dock,"strip"),"strip before next task");
            dock.beforeTask();
            ProviderChecks.begin(a,"继续往下看",new StudioOperator.Grant(false),script,null);
            return null;
        });
        for(int i=0;i<180&&ui(test,a.operator::active);i++)Thread.sleep(100);
        ui(test,()->{
            check(!a.operator.active()&&script.step==2&&script.received,"next task browser_view "+script.step);
            check(!(boolean)field(dock,"hidden")&&(boolean)field(dock,"strip")&&
                field(dock,"active")==tab&&tab.view==original&&((List<?>)field(dock,"tabs")).size()==2,"same folded tab");
            check(!dock.continuing("other recipient"),"different recipient");
            var receiver=(String)field(dock,"lastReceiver");
            check(receiver!=null&&dock.continuing(receiver),"same recipient and selected conversation");
            dock.forgetContinuation();
            check(!dock.continuing(receiver),"new account or conversation revokes continuation");
            // The fallback after closing the last shared tab is an ordinary personal
            // tab. An idle dock must never turn it into a shared page.
            dock.remember(receiver);
            check(!dock.continuing(receiver),"unshared fallback must not inherit the old grant");
            return null;
        });
        out.putString("continuity","PASS new task browser_view without new tab, kept strip and WebView, fresh frame");
    }
    private static void currentReview(Instrumentation test,StudioActivity a,PersonalWindow tab,Bundle out)throws Exception{
        var dock=(WebDock)a.operator.browser.pages;
        class Script implements ProviderChecks.Reply{
            volatile int step;
            public boolean simulateDeepSeek(){return true;}
            public String respond(org.json.JSONObject previous,android.graphics.Bitmap frame){
                step++;
                return obj("action","browser_open","target","current").toString();
            }
        }
        var script=new Script();
        ui(test,()->{
            dock.beforeTask();
            ProviderChecks.begin(a,"看看当前网页",new StudioOperator.Grant(true),script,null);
            return null;
        });
        for(int i=0;i<140&&ui(test,()->{
            var session=field(a.operator,"current");
            return session!=null&&field(session,"confirmation")==null;
        });i++)Thread.sleep(100);
        ui(test,()->{
            var session=field(a.operator,"current");
            check(session!=null&&script.step==1&&!a.operator.devices.open(),"no access before current review");
            var dialog=(AlertDialog)field(session,"confirmation");
            String text=((TextView)dialog.findViewById(android.R.id.message)).getText().toString();
            check(secure(dialog)&&text.contains("studio.invalid")&&text.contains("deepseek-flash"),"current review");
            dialog.cancel();
            check(!a.operator.devices.open()&&field(dock,"active")==tab,"decline retains tab");
            return null;
        });
        out.putString("current","PASS browser_open current via Koog, exact origin and recipient, cancel kept original tab");
    }
    private static void controlsPaging(Instrumentation test,StudioActivity a,Bundle out)throws Exception{
        var clicked=new AtomicInteger();
        var dialog=ui(test,()->{
            var grid=new android.widget.GridLayout(a);
            grid.setColumnCount(10);
            for(int i=0;i<96;i++){
                int n=i;
                var item=new TextView(a);
                item.setText("Item "+i);
                item.setOnClickListener(v->clicked.set(n));
                grid.addView(item,new android.view.ViewGroup.LayoutParams(46,42));
            }
            return StudioControls.dialog(a,StudioControls.NORMAL).setView(grid).show();
        });
        try{
            for(int n=0;n<100&&!ui(test,()->dialog.getWindow().getDecorView().hasWindowFocus()&&dialog.getWindow().getDecorView().isLaidOut());n++)Thread.sleep(50);
            test.waitForIdleSync();
            ui(test,()->{
                Object caller=new Object();
                var first=a.controls.perform(obj("action","ui_list"),caller,false);
                var items=first.getJSONArray("controls");
                check(items.length()==80&&first.getInt("next")==80,"first page");
                String stale=items.getJSONObject(1).getString("target");
                var tail=a.controls.perform(obj("action","ui_list","offset",80),caller,false);
                var rest=tail.getJSONArray("controls");
                check(rest.length()==16&&tail.getInt("remaining")==0,"last page");
                try{
                    a.controls.perform(obj("action","ui_click","target",stale),caller,false);
                    throw new AssertionError("stale page accepted");
                }catch(java.io.IOException expected){check(clicked.get()==0,"no stale click");}
                rest=a.controls.perform(obj("action","ui_list","offset",80),caller,false).getJSONArray("controls");
                a.controls.perform(obj("action","ui_click","target",rest.getJSONObject(15).getString("target")),caller,false);
                check(clicked.get()==95,"last control");
                return null;
            });
        }finally{ui(test,()->{a.controls.clear();dialog.dismiss();return null;});}
        out.putString("controls","PASS 96 buttons, two pages, stale target rejected, clicked button 96");
    }
    private static void editorControls(Instrumentation test,StudioActivity a,Bundle out)throws Exception{
        var editor=(StudioUi)field(a,"ui");
        ui(test,()->{
            a.ai();
            var codex=((Assistant)field(a,"assistant")).codex;
            TextView status=(TextView)field(codex,"attachmentSummary");
            TextView plus=(TextView)field(codex,"attach");
            check(!status.isClickable()&&!status.isLongClickable()&&!status.hasOnClickListeners()&&
                !status.performClick()&&plus.isClickable()&&plus.hasOnClickListeners(),"status and plus");
            a.codePage();
            editor.setConsolePage(false);
            return null;
        });
        Thread.sleep(400);
        ui(test,()->{
            check(editor.consoleTab.performClick()&&editor.consolePage&&!editor.commandsVisible()&&
                field(editor,"consoleMenu")==null,"first tap shows program output");
            check(editor.consoleTab.performClick(),"second tap opens choices");
            return null;
        });
        Thread.sleep(300);
        ui(test,()->{
            var menu=(android.widget.PopupMenu)field(editor,"consoleMenu");
            check(menu!=null&&menu.getMenu().performIdentifierAction(2,0)&&editor.commandsVisible(),"choose terminal");
            menu.dismiss();
            return null;
        });
        Thread.sleep(300);
        ui(test,()->{
            editor.setConsolePage(false);
            check(editor.consoleTab.performClick()&&editor.consolePage&&editor.commandsVisible()&&
                field(editor,"consoleMenu")==null,"one tap restores terminal");
            editor.endConsoleSession();editor.setConsolePage(false);
            return null;
        });
        out.putString("editor","PASS inert status + attachment button, direct output and terminal restore, second tap switches");
    }
    private static void research(Instrumentation test,StudioActivity a,Bundle out)throws Exception{
        var send=StudioOperator.sendGrant(Approval.MANUAL);
        check(send.manual()&&!StudioOperator.sendGrant(Approval.AUTO).manual(),"send preserves approval mode");
        var client=a.webClient;
        var attempted=new AtomicInteger();
        String url="https://docs.vulkan.org/guide/latest/queues.html";
        class Script implements ProviderChecks.Reply {
            volatile int step;
            public boolean simulateDeepSeek(){return true;}
            public String respond(org.json.JSONObject reply,android.graphics.Bitmap frame){
                if(reply.optBoolean("isError"))reply=Protocol.decode(reply.optString("message"));
                switch(step++){
                    case 0: return obj("action","tools","name","network").toString();
                    case 1:
                        var routes=reply.optJSONObject("actions");
                        check(routes!=null&&routes.has("web_search")&&routes.has("web_fetch")&&routes.has("browser")&&
                            routes.optJSONObject("workspace").has("library_import"),"network operations");
                        return obj("action","projects").toString();
                    case 2:
                        check(reply.has("projects"),"library access");
                        return obj("action","web_search","query","private/project.cpp").toString();
                    case 3:
                        check("unsafe_query".equals(reply.optString("error")),"no private path search");
                        return obj("action","web_search","query","Vulkan 官方 文档").toString();
                    case 4:
                        check("unavailable".equals(reply.optString("error"))&&attempted.get()==1,"automatic search");
                        return obj("action","web_fetch","url",url).toString();
                    case 5:
                        check("unavailable".equals(reply.optString("error"))&&attempted.get()==2,"automatic read");
                        return obj("action","web_fetch","url","https://example.org/").toString();
                    default:
                        check("url_out_of_scope".equals(reply.optString("error")),"no invented sources");
                        return obj("action","done","message","Checked.").toString();
                }
            }
        }
        var script=new Script();
        try{
            ui(test,()->{
                // Stop at the real network boundary, without sending any request.
                a.webClient=()->{attempted.incrementAndGet();throw new IllegalStateException();};
                ProviderChecks.begin(a,"列出工程，查 Vulkan 文档，阅读 "+url,send,script,null);
                return null;
            });
            for(int i=0;i<240&&ui(test,a.operator::active);i++)Thread.sleep(100);
            check(script.step==7&&attempted.get()==2&&!ui(test,a.operator::active),"research script "+script.step);
            out.putString("research","PASS Koog tools(network) + projects + Exa + direct fetch without dialogs, blocked private path and unrelated URL (offline)");
        }finally{ui(test,()->{a.webClient=client;return null;});}
    }
    static void run(Instrumentation test,Bundle out)throws Exception{
        var a=(StudioActivity)test.startActivitySync(new Intent(test.getTargetContext(),StudioActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        var access=a.operator.devices;
        try{
            Thread.sleep(800);
            editorControls(test,a,out);
            controlsPaging(test,a,out);
            research(test,a,out);
            handoff(test,a,out);
            mixedReview(test,a,out);
            toolbar(test,a,out);
            closeAndReopen(test,a,out,false);
            bookmarks(test,a,out);
            clearReview(test,a,out);
            followUp(test,a,out);
            var calls=new AtomicInteger();
            for(String prompt:List.of("打开随便一个视频网站","打开内置浏览器","打开 B 站","打开 main.cpp"))
                ui(test,()->{a.operator.routeTask(prompt,"fixture",device->{if(device==null)calls.incrementAndGet();});return null;});
            check(calls.get()==4&&!access.open(),"no address prompt or pairing");
            out.putString("entry","PASS no setup / manual address prompt");
            class Script implements ProviderChecks.Reply {
                final boolean empty;
                volatile int step;
                Script(boolean empty){this.empty=empty;}
                public boolean simulateDeepSeek(){return true;}
                public String respond(org.json.JSONObject result,android.graphics.Bitmap img){
                    if(step++==0)return empty?obj("action","browser_open").toString():
                        obj("action","browser_open","url","https://www.bilibili.com/").toString();
                    check(empty&&result.optBoolean("opened")&&!result.optBoolean("imageAttached")&&img==null,"blank receipt");
                    return obj("action","done","message","Opened.").toString();
                }
            }
            // Keep an unclaimed synthetic ADB connection idle. It cannot control anything.
            class Idle implements DeviceControlBackend {
                boolean live=true;
                public boolean alive(){return live;}
                public void close(){live=false;}
                public android.graphics.Bitmap view(){throw new AssertionError("unexpected ADB view");}
                public void send(Input input,android.graphics.Bitmap frame){throw new AssertionError("unexpected ADB input");}
            }
            var idle=new Idle();
            ui(test,()->{
                access.begin(idle,"primary");access.ready(idle);
                a.operator.routeTask("打开内置浏览器","fixture",device->{if(device==null)calls.incrementAndGet();});
                a.operator.routeTask("请用 Exa 查 Vulkan","fixture",device->{if(device==null)calls.incrementAndGet();});
                a.operator.routeTask("用 web_fetch 读原文","fixture",device->{if(device==null)calls.incrementAndGet();});
                a.operator.routeTask("打开浏览器","fixture",device->{if(device==null)calls.incrementAndGet();});
                a.operator.routeTask("打开 B 站","fixture",device->{if(device==null)calls.incrementAndGet();});
                a.operator.routeTask("收藏当前网页","fixture",device->{if(device==null)calls.incrementAndGet();});
                check(!a.operator.browser.pages.explicit("打开外置浏览器")&&!a.operator.browser.pages.explicit("通过 ADB 打开浏览器"),"external stays external");
                check(calls.get()==10&&access.owns(idle)&&access.valid(),"built-in routing");
                return null;
            });
            closeAndReopen(test,a,out,true);
            ui(test,()->{
                check(access.owns(idle)&&access.valid()&&!a.operator.browser.open(),"idle ADB unchanged");
                access.stop();
                return null;
            });
            check(!idle.live,"idle disconnect");
            out.putString("routing","PASS ordinary browser, website and bookmark use internal tools, close during load and reopen preserve idle synthetic ADB");
            var empty=new Script(true);
            ui(test,()->{ProviderChecks.begin(a,"打开浏览器",new StudioOperator.Grant(true),empty,null);return null;});
            for(int i=0;i<300&&ui(test,a.operator::active);i++)Thread.sleep(100);
            ui(test,()->{
                var dialog=(Dialog)field(a.operator.browser.pages,"shell");
                check(empty.step==2&&!a.operator.active()&&dialog!=null&&dialog.isShowing()&&
                    !((List<?>)field(a.operator.browser.pages,"tabs")).isEmpty()&&!access.open(),"real visible window");
                a.operator.browser.pages.beforeTask();
                return null;
            });
            out.putString("blank","PASS simulated deepseek-flash -> Koog -> browser_open, actual visible window, no image");
            var mixed=new Script(true){
                @Override public String respond(org.json.JSONObject result,android.graphics.Bitmap image){
                    if(step==0){step++;return obj("action","browser","op","browser_open").toString();}
                    return super.respond(result,image);
                }
            };
            ui(test,()->{ProviderChecks.begin(a,"检查工程状态",new StudioOperator.Grant(true),mixed,null);return null;});
            for(int i=0;i<300&&ui(test,a.operator::active);i++)Thread.sleep(100);
            ui(test,()->{
                var dialog=(Dialog)field(a.operator.browser.pages,"shell");
                check(mixed.step==2&&!a.operator.active()&&dialog!=null&&dialog.isShowing()&&!access.open(),"grouped browser");
                a.operator.browser.pages.beforeTask();
                return null;
            });
            out.putString("mixed","PASS general Koog task -> browser(op=browser_open) -> visible window");
            var video=new Script(false);
            ui(test,()->{ProviderChecks.begin(a,"打开随便一个视频网站",new StudioOperator.Grant(true),video,null);return null;});
            AlertDialog question=null;
            for(int i=0;i<180&&question==null;i++){
                question=ui(test,()->{
                    var session=field(a.operator,"current");
                    return session==null?null:(AlertDialog)field(session,"confirmation");
                });
                if(question==null)Thread.sleep(100);
            }
            final AlertDialog confirm=question;
            ui(test,()->{
                check(confirm!=null&&confirm.isShowing()&&video.step==1&&!access.open(),"proposal before access");
                check((confirm.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)!=0,"review protected");
                TextView view=confirm.findViewById(android.R.id.message);
                String msg=view.getText().toString();
                check(msg.contains("m.bilibili.com")&&msg.contains("deepseek-flash")&&msg.toLowerCase(java.util.Locale.ROOT).contains("cookie")&&!msg.contains("i0.hdslb.com"),"target and recipient");
                confirm.cancel();return null;
            });
            test.waitForIdleSync();
            check(!access.open()&&!a.operator.active()&&video.step==1,"cancelled before page");
            out.putString("choice","PASS model-proposed Bilibili, verified receipt, cancel, no granted access");
            var next=new Script(false);
            ui(test,()->{ProviderChecks.begin(a,"打开 B 站",new StudioOperator.Grant(true),next,null);return null;});
            for(int i=0;i<180&&!ui(test,()->{
                var session=field(a.operator,"current");
                return session!=null&&field(session,"confirmation")!=null;
            });i++)Thread.sleep(100);
            ui(test,()->{
                check(next.step==1&&a.operator.active()&&field(field(a.operator,"current"),"confirmation")!=null,"review");
                a.operator.leaveForeground();
                check(!access.open()&&!a.operator.active(),"stale review");
                return null;
            });
            out.putString("stale","PASS leave foreground while awaiting initial review");
        }finally{test.runOnMainSync(()->{a.operator.interrupt("test");access.stop();a.finish();});}
    }
}
