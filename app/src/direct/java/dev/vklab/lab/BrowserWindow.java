package dev.vklab.lab;

import android.app.Presentation;
import android.content.Context;
import android.graphics.Bitmap;
import android.hardware.display.DisplayManager;
import android.os.*;
import android.view.*;
import android.webkit.*;
import dev.vklab.lab.web.BrowserTransport;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import static dev.vklab.lab.DeviceControlBackend.*;

/** One task, one private Presentation. No system input, external intents or JS-to-native bridge. */
final class BrowserWindow implements AutoCloseable {
    static final String DEMO="https://studio.invalid/demo";
    static final String PAGE="""
        <!doctype html><meta charset=utf-8><meta name=viewport content="width=device-width,initial-scale=1">
        <title>Studio Web Lab</title>
        <style>*{box-sizing:border-box}body{background:#102037;color:white;margin:0;font:22px sans-serif}
        main{padding:32px}b{color:#62ebce;font-size:18px;letter-spacing:2px}h1{font-size:32px;margin:20px 0}
        input,button,a{font:24px sans-serif;position:absolute;left:32px;top:148px;height:64px;width:420px;
        border:0;border-radius:12px;padding:14px;background:white;color:#102037}
        button{left:468px;width:210px;background:#62ebce}output{position:absolute;left:32px;top:242px}
        a{top:334px;background:#28476b;color:white;text-decoration:none;width:646px}
        footer{margin-top:510px;background:#164b50;padding:40px;height:520px}</style>
        <main><b>VULKAN STUDIO  /  WEB LAB</b><h1>网页自测 · Browser demo</h1>
        <input autocomplete=off placeholder="输入公开文字 / Type here" id=q>
        <button id=go>计数 +1</button><output id=result>00</output>
        <a href="/next">打开第二页 · Next page →</a></main>
        <footer>已滚动到下方 · Scroll verified</footer>
        <script>let n=0;document.getElementById('go').onclick=()=>{document.getElementById('result').textContent=
        String(++n).padStart(2,'0')+'  '+document.getElementById('q').value;document.body.style.background='#173d49'}</script>
        """;
    static final String SECOND="""
        <!doctype html><meta charset=utf-8><meta name=viewport content="width=device-width,initial-scale=1">
        <title>Second page</title><body style="background:#302b56;color:white;font:28px sans-serif;padding:32px">
        <h2>第二页 · Page 2</h2>使用返回键回到自测页 · Go back to the first page.</body>
        """;
    private static final String POLICY="default-src 'self'; script-src 'self' 'unsafe-inline'; "+
        "style-src 'self' 'unsafe-inline'; img-src 'self' data:; object-src 'none'; base-uri 'none'; "+
        "frame-src 'none'; worker-src 'none'; form-action 'self'; media-src 'none'; connect-src 'self'";
    private static final String CLEAN="""
        (() => {
          if(!document.body || document.querySelector('input[type=password],input[type=file],input[autocomplete*="cc-"],input[autocomplete="one-time-code"],input[autocomplete*="password"],iframe,object,embed'))return false;
          return !/(登录|登入|支付|验证码|付款|身份验证|sign in|log in|verify your|enter password|checkout)/i.test(document.title);
        })()
        """;
    private static final String EDITOR="""
        const e=document.activeElement;
        if(!e||!(e instanceof HTMLTextAreaElement||e instanceof HTMLInputElement&&['text','search'].includes(e.type))||
           e.disabled||e.readOnly||e.getClientRects().length===0||
           !['','off','on'].includes(e.autocomplete)||
           /pass|token|otp|card|user|phone|account|secret|email|auth|verification|密码|验证码|账号|手机/i.test(
             [e.id,e.name,e.placeholder,e.getAttribute('aria-label')].join(' ')))return false;
        """;
    private final Context context;
    private final String start;
    private final BrowserTransport transport;
    private final BooleanSupplier allowed;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final PrivateScreen screen=new PrivateScreen();
    private volatile boolean closed,failed;
    private Presentation surface;
    private WebView web;
    private boolean loading=true;
    private int id=-1;
    private volatile int navigation;
    private int seenNavigation;
    BrowserWindow(Context context,String start,BooleanSupplier allowed){
        this.context=context;this.start=start;this.allowed=allowed;
        transport=DEMO.equals(start)?null:new BrowserTransport(start);
    }
    private void guard()throws IOException{
        if(closed||Thread.currentThread().isInterrupted()||!allowed.getAsBoolean())throw new IOException();
        if(failed)throw new Refusal(R.string.browser_load_failed);
    }
    private boolean accepts(String url){
        return url!=null&&url.length()<=2048&&!closed&&(transport==null?
            DEMO.equals(url)||"https://studio.invalid/next".equals(url):transport.allows(url));
    }
    private <T> T ui(Callable<T> body)throws Exception{
        guard();
        FutureTask<T> task=new FutureTask<>(()->{guard();return body.call();});
        handler.post(task);
        try{return task.get(5,TimeUnit.SECONDS);}
        catch(ExecutionException e){if(e.getCause() instanceof Exception cause)throw cause;throw e;}
        finally{task.cancel(false);}
    }
    private WebResourceResponse response(WebResourceRequest req){
        boolean main=req.isForMainFrame();
        String url=req.getUrl().toString();
        try{
            guard();
            if(!"GET".equals(req.getMethod())||!accepts(url)&&(main||transport==null||!transport.allowsStatic(url)))
                throw new IOException();
            String type,encoding,policy=null;
            byte[] data;
            if(transport==null){
                if(!main)throw new IOException();
                data=(DEMO.equals(url)?PAGE:SECOND).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                type="text/html";encoding="UTF-8";
            }else{
                var r=transport.read(url,main);
                type=r.getType();encoding=r.getEncoding();data=r.getContent();policy=r.getPolicy();
            }
            guard();
            String local=transport==null?POLICY:transport.contentPolicy();
            return new WebResourceResponse(type,encoding,200,"OK",Map.of(
                "Cache-Control","no-store","Referrer-Policy","no-referrer","X-Content-Type-Options","nosniff",
                "Content-Security-Policy",policy==null?local:local+", "+policy),
                new ByteArrayInputStream(data));
        }catch(Exception blocked){
            if(main)failed=true;
            return new WebResourceResponse("text/plain","UTF-8",403,"Blocked",Map.of(),
                new ByteArrayInputStream(new byte[0]));
        }
    }
    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    private void create()throws Exception{
        screen.open(context,()->failed=true);
        id=screen.id();
        if(id<=0)throw new Refusal(R.string.device_display_failed);
        var display=context.getSystemService(DisplayManager.class).getDisplay(id);
        surface=new Presentation(context,display,android.R.style.Theme_Material_NoActionBar_Fullscreen);
        web=new WebView(surface.getContext());
        var s=web.getSettings();
        s.setAllowFileAccess(false);s.setAllowContentAccess(false);
        s.setBlockNetworkLoads(true); // Only our explicit, bounded HTTPS transport can serve resources.
        s.setJavaScriptEnabled(true);s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setSupportMultipleWindows(true);s.setDomStorageEnabled(false);s.setGeolocationEnabled(false);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setMediaPlaybackRequiresUserGesture(true);
        if(transport!=null){s.setUseWideViewPort(true);s.setLoadWithOverviewMode(true);}
        CookieManager.getInstance().setAcceptThirdPartyCookies(web,false);
        web.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        web.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        web.setSaveEnabled(false);web.setOnLongClickListener(v->true);
        web.setDownloadListener((url,ua,cd,mime,size)->failed=true);
        web.setWebChromeClient(new WebChromeClient(){
            @Override public boolean onShowFileChooser(WebView v,ValueCallback<android.net.Uri[]> cb,FileChooserParams p){
                cb.onReceiveValue(null);return true;
            }
            @Override public void onPermissionRequest(PermissionRequest p){p.deny();}
            @Override public boolean onJsAlert(WebView w,String u,String m,JsResult r){r.cancel();return true;}
            @Override public boolean onJsConfirm(WebView w,String u,String m,JsResult r){r.cancel();return true;}
            @Override public boolean onJsPrompt(WebView w,String u,String m,String d,JsPromptResult r){r.cancel();return true;}
            @Override public boolean onJsBeforeUnload(WebView w,String u,String m,JsResult r){r.cancel();return true;}
        });
        web.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest r){
                return !r.isForMainFrame()||!accepts(r.getUrl().toString());
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest r){return response(r);}
            @Override public void onPageStarted(WebView v,String url,Bitmap icon){
                loading=true;navigation++;
                if(!accepts(url)){failed=true;v.stopLoading();}
            }
            @Override public void onPageFinished(WebView v,String url){
                if(v!=web||!accepts(url)||!url.equals(v.getUrl()))return;
                v.evaluateJavascript("(()=>{let s=document.createElement('style');s.textContent='*{caret-color:transparent!important}';document.head.appendChild(s)})()",null);
                v.postVisualStateCallback(navigation,new WebView.VisualStateCallback(){
                    @Override public void onComplete(long n){if(n==navigation)loading=false;}
                });
            }
            @Override public void onReceivedError(WebView v,WebResourceRequest r,WebResourceError error){
                if(r.isForMainFrame())failed=true;
            }
            @Override public boolean onRenderProcessGone(WebView v,RenderProcessGoneDetail detail){
                failed=true;close();return true;
            }
        });
        surface.setContentView(web,new ViewGroup.LayoutParams(-1,-1));
        surface.show();
        guard();web.loadUrl(start);
    }
    private void attached()throws IOException{
        guard();
        if(id<=0||screen.id()!=id||surface==null||!surface.isShowing()||web==null||!web.isShown()
            ||web.getDisplay()==null||web.getDisplay().getDisplayId()!=id||web.getWidth()!=WIDTH
            ||web.getHeight()!=HEIGHT||loading||!accepts(web.getUrl()))throw new Changed();
    }
    private String script(String expression)throws Exception{return script(expression,false);}
    private String script(String expression,boolean action)throws Exception{
        CompletableFuture<String> reply=new CompletableFuture<>();
        ui(()->{if(action)current();else attached();web.evaluateJavascript(expression,reply::complete);return null;});
        return reply.get(3,TimeUnit.SECONDS);
    }
    private void safe()throws Exception{
        if(!"true".equals(script(CLEAN)))throw new Refusal(R.string.device_protected);
    }
    // ImageReader can report an unchanged compositing buffer before the document is painted.
    static boolean uniform(Bitmap image){
        int first=image.getPixel(0,0);
        for(int y=0;y<image.getHeight();y+=3)for(int x=0;x<image.getWidth();x+=3)
            if(image.getPixel(x,y)!=first)return false;
        return true;
    }
    void navigate(String next)throws Exception{
        ui(()->{
            if(web==null||!accepts(next))throw new IOException("请重新核对站点");
            loading=true;navigation++;web.loadUrl(next);return null;
        });
    }
    Bitmap view()throws Exception{
        if(id<0)ui(()->{create();return null;});
        long deadline=SystemClock.elapsedRealtime()+19500;
        while(ui(()->loading)){
            if(SystemClock.elapsedRealtime()>deadline)throw new Refusal(R.string.browser_load_failed);
            Thread.sleep(80);
        }
        Thread.sleep(170);
        int revision=navigation;
        safe();
        Bitmap image=screen.stable();
        for(int retry=0;uniform(image);retry++){
            if(retry>=6||SystemClock.elapsedRealtime()>deadline)throw new Refusal(R.string.browser_blank);
            ui(()->{attached();web.invalidate();return null;});
            Thread.sleep(125L+retry*55L);
            if(revision!=navigation)throw new Changed();
            safe();image=screen.stable();
        }
        safe();
        if(revision!=navigation)throw new Changed();
        seenNavigation=revision;
        return image;
    }
    private void current()throws IOException{
        attached();if(navigation!=seenNavigation)throw new Changed();
    }
    private void point(long when,int kind,float x,float y)throws IOException{
        current();
        MotionEvent e=MotionEvent.obtain(when,SystemClock.uptimeMillis(),kind,x,y,0);
        e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try{web.dispatchTouchEvent(e);}finally{e.recycle();}
    }
    private void swipe(int x,int y,int toX,int toY,int ms)throws Exception{
        int steps=Math.max(1,ms/20);
        long when=ui(()->{long now=SystemClock.uptimeMillis();point(now,MotionEvent.ACTION_DOWN,x,y);return now;});
        for(int i=1;i<=steps;i++){
            Thread.sleep(ms/steps);
            float part=(float)i/steps;
            ui(()->{point(when,part==1?MotionEvent.ACTION_UP:MotionEvent.ACTION_MOVE,
                    x+(toX-x)*part,y+(toY-y)*part);return null;});
        }
    }
    void send(Input action,Bitmap expected)throws Exception{
        safe();
        if(!expected.sameAs(screen.stable()))throw new Changed();
        ui(()->{current();return null;});
        if(action instanceof Tap t)swipe(t.x(),t.y(),t.x(),t.y(),70);
        else if(action instanceof Swipe s)swipe(s.x(),s.y(),s.endX(),s.endY(),s.durationMs());
        else if(action instanceof Text t){
            if(!StudioActionSchema.webInput(t.value())||!"true".equals(script("(()=>{"+EDITOR+
                "return document.execCommand('insertText',false,"+org.json.JSONObject.quote(t.value())+")})()",true)))
                throw new Refusal(R.string.device_private_editor);
        }else if(action instanceof Key k){
            if(!"true".equals(script("(()=>{if(!/^(INPUT|TEXTAREA)$/.test(document.activeElement.tagName))return true;"+EDITOR+
                    "return true})()")))throw new Refusal(R.string.device_private_editor);
            ui(()->{
                current();
                switch(k.value()){
                    case "back"->{if(web.canGoBack())web.goBack();}
                    case "forward"->{if(web.canGoForward())web.goForward();}
                    case "page_down"->web.pageDown(false);
                    case "page_up"->web.pageUp(false);
                    case "zoom_in"->web.zoomIn();
                    case "zoom_out"->web.zoomOut();
                    default->{
                        int code=AdbPolicy.keyCode(k.value());
                        web.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,code));
                        web.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,code));
                    }
                }
                return null;
            });
        }
        Thread.sleep(260);guard();
    }
    @Override public void close(){
        closed=true;
        if(transport!=null)transport.close();
        handler.post(()->{
            try{
                if(surface!=null)surface.dismiss();
                if(web!=null){
                    if(web.getParent() instanceof ViewGroup parent)parent.removeView(web);
                    web.destroy();web=null;
                }
            }finally{screen.close();}
        });
    }
}
