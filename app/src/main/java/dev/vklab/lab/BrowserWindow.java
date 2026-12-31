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
        <title>VicoFun Web Lab</title>
        <style>*{box-sizing:border-box}body{background:#102037;color:white;margin:0;font:22px sans-serif}
        main{padding:32px}b{color:#62ebce;font-size:18px;letter-spacing:2px}h1{font-size:32px;margin:20px 0}
        input,button,a{font:24px sans-serif;position:absolute;left:32px;top:148px;height:64px;width:420px;
        border:0;border-radius:12px;padding:14px;background:white;color:#102037}
        button{left:468px;width:210px;background:#62ebce}output{position:absolute;left:32px;top:242px}
        a{top:334px;background:#28476b;color:white;text-decoration:none;width:646px}
        footer{margin-top:510px;background:#164b50;padding:40px;height:520px}</style>
        <main><b>VicoFun  /  WEB LAB</b><h1>网页自测 · Browser demo</h1>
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
          if(!document.body)return false;
          if(document.querySelector('input[type=password],input[autocomplete*="cc-" i],input[autocomplete~="one-time-code" i],input[autocomplete*="password" i],input[name="otp" i],input[name="api_key" i],input[name="apikey" i],input[name="access_token" i]')||
             /(登录|登入|支付|验证码|付款|身份验证|sign in|log in|verify your|enter password|checkout)/i.test(document.title))return 'private';
          if(document.querySelector('input[type=file],object,embed'))return false;
          // Hidden bookkeeping frames cannot receive a pointer. Keep rejecting offscreen,
          // transparent, focused and otherwise interactive frames before capture and input.
          for (const frame of document.querySelectorAll('iframe')) {
            if(document.activeElement===frame || getComputedStyle(frame).display!=='none' ||
               frame.getClientRects().length!==0)return false;
          }
          return true;
        })()
        """;
    // Native lazy loading may start after onPageFinished. Ignore offscreen images and
    // stop waiting on slow sites. Never send the page's DOM to the model.
    private static final String LOAD_STATE="""
        (()=>{
          const v=visualViewport, visible=e=>{
            const r=e.getBoundingClientRect(),x=r.x-v.offsetLeft,y=r.y-v.offsetTop;
            return r.width>=8&&r.height>=8&&x+r.width>0&&y+r.height>0&&x<v.width&&y<v.height&&
              (!e.checkVisibility||e.checkVisibility({checkOpacity:true,checkVisibilityCSS:true}));
          };
          let loaded=0,pending=0,failed=0,placeholders=0;
          for(let i=0;i<Math.min(document.images.length,1000);i++){
            const img=document.images[i];
            if(!visible(img))continue;
            if(!img.complete||!img.currentSrc)pending++;
            else if(img.naturalWidth>0)loaded++;else failed++;
          }
          const nodes=document.querySelectorAll('[aria-busy="true"],[class*="skeleton" i]');
          for(let i=0;i<Math.min(nodes.length,200);i++)if(visible(nodes[i]))placeholders++;
          return [document.readyState==='complete',loaded,pending,failed,placeholders,
            performance.getEntriesByType('resource').length,document.documentElement.scrollHeight,
            Math.round(v.pageLeft),Math.round(v.pageTop),v.scale];
        })()
        """;
    private boolean settled;
    private org.json.JSONArray state;
    private void awaitContent(long deadline,int revision)throws Exception{
        state=null;settled=false;
        if(transport==null)return;
        long until=Math.min(deadline,SystemClock.elapsedRealtime()+5200);
        String last="";
        long since=0;
        do{
            String sample=script(LOAD_STATE);
            if(revision!=navigation)throw new Changed();
            var values=new org.json.JSONArray(sample);
            if(values.length()!=10)throw new Changed();
            state=values;
            long now=SystemClock.elapsedRealtime();
            if(!sample.equals(last)){since=now;last=sample;}
            if(values.getBoolean(0)&&values.getInt(2)==0&&values.getInt(4)==0&&now-since>=600){
                settled=true;break;
            }
            Thread.sleep(145);
        }while(SystemClock.elapsedRealtime()<until);
        var drawn=new CompletableFuture<Boolean>();
        ui(()->{
            attached();
            web.postVisualStateCallback(revision,new WebView.VisualStateCallback(){
                @Override public void onComplete(long n){drawn.complete(n==navigation);}
            });
            web.invalidate();return null;
        });
        if(!drawn.get(2,TimeUnit.SECONDS))throw new Changed();
        Thread.sleep(90);
        safe();
    }
    void describeFrame(org.json.JSONObject result)throws org.json.JSONException{
        var items=new org.json.JSONArray();
        for(var control:controls)items.put(control.info());
        result.put("controls",items).put("document",seenNavigation).put("editableFocused",editable);
        if(reloaded)result.put("reloaded",true);
        if(state!=null)result.put("documentComplete",state.getBoolean(0)).put("contentSettled",settled)
            .put("loadedImages",state.getInt(1)).put("pendingImages",state.getInt(2))
            .put("failedImages",state.getInt(3)).put("placeholders",state.getInt(4));
    }
    private static boolean sameRegion(int x,int y,Bitmap before,Bitmap after){
        int w=before.getWidth(),h=before.getHeight();
        if(w!=after.getWidth()||h!=after.getHeight()||x<0||x>=w||y<0||y>=h)return false;
        int left=Math.max(0,x-40),top=Math.max(0,y-28),width=Math.min(w,x+41)-left,height=Math.min(h,y+29)-top;
        int[] old=new int[width*height],now=new int[width*height];
        before.getPixels(old,0,width,left,top,width,height);
        after.getPixels(now,0,width,left,top,width,height);
        return Arrays.equals(old,now);
    }
    private static final String EDITOR="""
        const e=document.activeElement;
        if(!e||!(e instanceof HTMLTextAreaElement||e instanceof HTMLInputElement&&['text','search'].includes(e.type))||
           e.disabled||e.readOnly||e.getClientRects().length===0||
           !['','off','on'].includes(e.autocomplete)||
           /pass|token|otp|card|user|phone|account|secret|email|auth|verification|密码|验证码|账号|手机/i.test(
             [e.id,e.name,e.placeholder,e.getAttribute('aria-label')].join(' ')))return false;
        """;
    // Tie keyboard input to the visible focused editor in the actual shared frame.
    // The focus check returns only a boolean. Ignore animation
    // elsewhere, but not a replacement input, blur, edit or viewport change.
    private static final String FOCUSED=EDITOR+"""
        const r=e.getBoundingClientRect(),v=visualViewport;
        if(!document.hasFocus()||r.width<4||r.height<4||
           r.right<=v.offsetLeft||r.bottom<=v.offsetTop||r.x>=v.offsetLeft+v.width||r.y>=v.offsetTop+v.height||
           e.checkVisibility&&!e.checkVisibility({checkOpacity:true,checkVisibilityCSS:true}))return false;
        const x=(Math.max(r.left,v.offsetLeft)+Math.min(r.right,v.offsetLeft+v.width))/2;
        const y=(Math.max(r.top,v.offsetTop)+Math.min(r.bottom,v.offsetTop+v.height))/2;
        if(document.elementFromPoint(x,y)!==e)return false;
        """;
    private final String mark="vs"+UUID.randomUUID().toString().replace("-","");
    private List<BrowserElements.Control> controls=List.of();
    private final String elementKey=mark+"Elements";
    private boolean editable,verified;
    private volatile String submitted;
    private boolean editorFrame(boolean capture)throws Exception{
        String check=capture?
            "const a=e.selectionStart,b=e.selectionEnd;"+
            "e[k]?.unset?.();const m={ok:true,a,b};e[k]=m;"+
            "const unset=()=>{m.ok=false;e.removeEventListener('input',unset);e.removeEventListener('blur',unset)};"+
            "m.unset=unset;e.addEventListener('blur',unset);e.addEventListener('input',unset);return true;":
            "const m=e[k];return !!m&&m.ok&&m.a===e.selectionStart&&m.b===e.selectionEnd;";
        return "true".equals(script("(()=>{"+FOCUSED+"const k='"+mark+"';"+check+"})()",!capture));
    }
    private boolean verifyText(String text)throws Exception{
        String check="(()=>{"+FOCUSED+"const m=e['"+mark+"'],t="+org.json.JSONObject.quote(text)+
            ";return !!m&&e.value.slice(m.a,m.a+t.length)===t&&e.selectionStart>=m.a+t.length})()";
        for(int i=0;i<7;i++){
            if("true".equals(script(check,true)))return true;
            Thread.sleep(55);
        }
        return false;
    }
    void describeInput(Input action,org.json.JSONObject result)throws org.json.JSONException{
        if(action instanceof Text)result.put("textVerified",verified).put("effectVerified",verified);
    }
    // Only a user-approved task can borrow this tab. The activity owns its lifetime.
    interface Page {
        boolean desktop();
        WebView borrow(boolean continuing)throws IOException;
        void returned(boolean failed);
        void privateContent();
        void discard();
    }
    private final Page page;
    private final boolean continuing,desktop,shared;
    private int historyFloor,historyCeiling;
    private final Context context;
    private final String start;
    private final BrowserTransport transport;
    private final BooleanSupplier allowed;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final PrivateScreen screen;
    private final PrivateViewport viewport;
    static PrivateViewport viewport(String url){return DEMO.equals(url)?PrivateViewport.STANDARD:PrivateViewport.MOBILE;}
    private volatile boolean closed,failed;
    private Presentation surface;
    private WebView web;
    private android.widget.FrameLayout host;
    private int webWidth,webHeight;
    private boolean loading=true,rendererGone,reloaded;
    private int id=-1;
    private volatile int navigation;
    private int seenNavigation,seenTouch,seenTop;
    private volatile int touchRevision;
    private volatile boolean touching;
    private long agentDown;
    private float lastX,lastY;
    BrowserWindow(Context context,String start,BooleanSupplier allowed){
        this(context,start,allowed,null,false,false);
    }
    BrowserWindow(Context context,String start,BooleanSupplier allowed,Page page,boolean continuing,boolean desktop){
        shared=page!=null&&!DEMO.equals(start);
        this.page=page;this.continuing=continuing;this.desktop=desktop;
        this.context=context;this.start=start;this.allowed=allowed;
        viewport=desktop?PrivateViewport.DESKTOP:viewport(start);
        screen=new PrivateScreen(viewport);
        transport=DEMO.equals(start)?null:new BrowserTransport(start,desktop);
    }
    private void guard()throws IOException{
        if(closed||Thread.currentThread().isInterrupted()||!allowed.getAsBoolean())throw new IOException();
        if(failed)throw new Refusal(R.string.browser_load_failed);
    }
    private boolean accepts(String url){
        return url!=null&&url.length()<=2048&&!closed&&(transport==null?
            DEMO.equals(url)||"https://studio.invalid/next".equals(url):transport.allows(url)||shared&&transport.resultPage(url,submitted));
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
            var headers=new java.util.HashMap<>(Map.of(
                "Cache-Control","no-store","Referrer-Policy","no-referrer","X-Content-Type-Options","nosniff",
                "Content-Security-Policy",policy==null?local:local+", "+policy));
            if(!main&&transport!=null&&transport.allowsStatic(url)&&
               (type.equals("application/javascript")||type.equals("text/javascript")))
                headers.put("Access-Control-Allow-Origin","https://"+android.net.Uri.parse(start).getHost());
            return new WebResourceResponse(type,encoding,200,"OK",headers,new ByteArrayInputStream(data));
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
        web=page==null?new WebView(surface.getContext()):page.borrow(continuing);
        if(continuing&&!accepts(web.getUrl()))throw new Refusal(R.string.device_protected);
        // Android's overlay scrollbars fade independently of page content. They otherwise
        // invalidate an unchanged, already-shared frame just before the next gesture.
        web.setVerticalScrollBarEnabled(false);
        web.setHorizontalScrollBarEnabled(false);
        var s=web.getSettings();
        // A shared tab retains the user's WebView profile, network stack, cache, zoom
        // and page settings. The isolated test transport never handles its requests.
        var ordinary=web.getWebViewClient();
        if(!shared){
            s.setAllowFileAccess(false);s.setAllowContentAccess(false);
            s.setBlockNetworkLoads(true);
            s.setJavaScriptEnabled(true);s.setJavaScriptCanOpenWindowsAutomatically(false);
            s.setSupportMultipleWindows(false);s.setDomStorageEnabled(page!=null);s.setGeolocationEnabled(false);
            s.setCacheMode(WebSettings.LOAD_NO_CACHE);s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
            s.setMediaPlaybackRequiresUserGesture(true);
            if(transport!=null){s.setUseWideViewPort(true);s.setLoadWithOverviewMode(true);}
            if(page==null)CookieManager.getInstance().setAcceptThirdPartyCookies(web,false);
            s.setBuiltInZoomControls(false);
        }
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
                if(!r.isForMainFrame())return !shared||ordinary.shouldOverrideUrlLoading(v,r);
                String url=r.getUrl().toString();
                if(accepts(url))return false;
                if(!closed&&transport!=null&&r.hasGesture()&&!r.isRedirect()&&"GET".equals(r.getMethod())){
                    String clean=transport.navigation(url);
                    if(clean!=null&&accepts(clean)&&allowed.getAsBoolean()){
                        // The gesture can return before WebView sends onPageStarted.
                        // Do not hand the previous document back to a fast model.
                        loading=true;
                        v.loadUrl(clean);
                    }
                }
                return true;
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest r){
                if(!shared)return response(r);
                if(r.isForMainFrame()&&!accepts(r.getUrl().toString()))
                    return new WebResourceResponse("text/plain","UTF-8",403,"Blocked",Map.of(),new ByteArrayInputStream(new byte[0]));
                return ordinary.shouldInterceptRequest(v,r);
            }
            @Override public void onPageStarted(WebView v,String url,Bitmap icon){
                loading=true;navigation++;
                if(!accepts(url)){failed=true;v.stopLoading();}
            }
            @Override public void onPageFinished(WebView v,String url){
                if(closed||v!=web||!accepts(url)||!url.equals(v.getUrl()))return;
                applyStyle(v);
                v.postVisualStateCallback(navigation,new WebView.VisualStateCallback(){
                    @Override public void onComplete(long n){if(n==navigation)loading=false;}
                });
            }
            @Override public void onReceivedError(WebView v,WebResourceRequest r,WebResourceError error){
                if(r.isForMainFrame())failed=true;
            }
            @Override public boolean onRenderProcessGone(WebView v,RenderProcessGoneDetail detail){
                rendererGone=failed=true;close();return true;
            }
        });
        // A persistent WebView retains the activity's density when moved between displays.
        // Lay it out in those pixels, fitting the verified display exactly. Android inverts
        // the same view transform for input dispatched to the host.
        float ratio=page==null?1f:web.getResources().getDisplayMetrics().density*160f/viewport.dpi;
        webWidth=Math.max(1,Math.round(viewport.width*ratio));
        webHeight=Math.max(1,Math.round(viewport.height*ratio));
        web.setPivotX(0);web.setPivotY(0);
        web.setScaleX((float)viewport.width/webWidth);
        web.setScaleY((float)viewport.height/webHeight);
        host=new android.widget.FrameLayout(surface.getContext());
        host.addView(web,new android.widget.FrameLayout.LayoutParams(webWidth,webHeight,Gravity.TOP|Gravity.LEFT));
        surface.setContentView(host,new ViewGroup.LayoutParams(-1,-1));
        surface.show();
        guard();
        if(continuing){
            applyStyle(web);
            historyFloor=historyCeiling=web.copyBackForwardList().getCurrentIndex();
            web.postVisualStateCallback(navigation,new WebView.VisualStateCallback(){
                @Override public void onComplete(long n){if(!closed&&n==navigation)loading=false;}
            });
            web.invalidate();
        }else{
            if(transport!=null&&desktop!=BrowserTransport.DESKTOP_AGENT.equals(s.getUserAgentString()))
                s.setUserAgentString(desktop?BrowserTransport.DESKTOP_AGENT:null);
            if(page==null)web.loadUrl(start);
            else{
                // A tab moved from the editor still has the previous viewport until layout.
                // Start the new navigation only once Chromium has applied the destination size.
                // A continuing document keeps its user-selected zoom.
                var target=web;
                host.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener(){
                    @Override public boolean onPreDraw(){
                        host.getViewTreeObserver().removeOnPreDrawListener(this);
                        if(closed||failed||target!=web)return true;
                        if(target.getWidth()!=webWidth||target.getHeight()!=webHeight){failed=true;return true;}
                        target.postVisualStateCallback(navigation,new WebView.VisualStateCallback(){
                            @Override public void onComplete(long n){
                                if(closed||failed||target!=web||!allowed.getAsBoolean())return;
                                if(n!=navigation||target.getParent()!=host){failed=true;return;}
                                target.loadUrl(start);
                            }
                        });
                        target.invalidate();
                        return true;
                    }
                });
            }
        }
    }
    private void applyStyle(WebView v){
        if(shared)return;
        String css=transport==null?"":transport.fallbackCss();
        v.evaluateJavascript("(()=>{function style(id,css){if(!css||document.getElementById(id))return;"+
            "let s=document.createElement('style');s.id=id;s.textContent=css;document.head.appendChild(s)}"+
            "style('studio-frame-style','*{caret-color:transparent!important}');style('studio-page-fallback',"+
            org.json.JSONObject.quote(css)+")})()",null);
    }
    private void attached()throws IOException{
        guard();
        if(id<=0||screen.id()!=id||surface==null||!surface.isShowing()||web==null||!web.isShown()
            ||web.getDisplay()==null||web.getDisplay().getDisplayId()!=id||web.getParent()!=host
            ||host.getWidth()!=viewport.width||host.getHeight()!=viewport.height
            ||web.getWidth()!=webWidth||web.getHeight()!=webHeight||loading||!accepts(web.getUrl()))throw new Changed();
    }
    private String script(String expression)throws Exception{return script(expression,false);}
    private String script(String expression,boolean action)throws Exception{
        CompletableFuture<String> reply=new CompletableFuture<>();
        ui(()->{if(action)current();else attached();web.evaluateJavascript(expression,reply::complete);return null;});
        return reply.get(3,TimeUnit.SECONDS);
    }
    private boolean publicFrame(String result,int revision){
        if(closed||failed||navigation!=revision||loading||web==null||!allowed.getAsBoolean())return false;
        String url=web.getUrl();
        if("\"private\"".equals(result)||PersonalWindow.privateUrl(url)){
            if(page!=null)page.privateContent();
            return false;
        }
        return "true".equals(result)&&accepts(url);
    }
    private void safe()throws Exception{
        int revision=navigation;
        String result=script(CLEAN);
        if(!ui(()->publicFrame(result,revision)))throw new Refusal(R.string.device_protected);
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
    Bitmap history(int offset)throws Exception{
        if(id<0)view();
        safe();
        ui(()->{
            attached();
            if(touching||!canVisit(offset))throw new IOException("当前标签没有可访问的历史页面");
            web.goBackOrForward(offset);return null;
        });
        Thread.sleep(350);
        return view();
    }
    Bitmap refresh()throws Exception{
        // Reattach an existing tab without navigating it. No image leaves this call
        // before WebView has started and visually committed a new document.
        if(id<0)view();
        safe();
        int previous=navigation;
        reload();
        Bitmap result=view();
        if(seenNavigation==previous)throw new Changed();
        reloaded=true;
        return result;
    }
    void reload()throws Exception{
        ui(()->{
            attached();
            if(touching)throw new Changed();
            loading=true;
            web.reload();
            return null;
        });
    }
    Bitmap view()throws Exception{
        reloaded=false;
        if(id<0)ui(()->{create();return null;});
        long deadline=SystemClock.elapsedRealtime()+19500;
        do{
            while(ui(()->loading||web.getProgress()<100)){
                if(SystemClock.elapsedRealtime()>deadline)throw new Refusal(R.string.browser_load_failed);
                Thread.sleep(80);
            }
            Thread.sleep(170);
        }while(ui(()->loading||web.getProgress()<100));
        int revision=navigation,touch=touchRevision;
        if(touching)throw new Changed();
        safe();
        awaitContent(deadline,revision);
        int top=ui(()->web.getScrollY());
        editable=editorFrame(true);
        controls=BrowserElements.read(script(BrowserElements.query(elementKey,true)));
        Bitmap image=transport==null?screen.stable():screen.webFrame();
        for(int retry=0;uniform(image);retry++){
            if(retry>=6||SystemClock.elapsedRealtime()>deadline)throw new Refusal(R.string.browser_blank);
            ui(()->{attached();web.invalidate();return null;});
            Thread.sleep(125L+retry*55L);
            if(revision!=navigation)throw new Changed();
            safe();image=transport==null?screen.stable():screen.webFrame();
        }
        safe();
        if(revision!=navigation)throw new Changed();
        if(touching||touchRevision!=touch)throw new Changed();
        seenTop=top;
        if(transport!=null&&top!=ui(()->web.getScrollY()))throw new Changed();
        if(touching||touchRevision!=touch||revision!=navigation)throw new Changed();
        seenTouch=touch;seenNavigation=revision;
        if(editable&&!editorFrame(false))throw new Changed();
        return image;
    }
    private void current()throws IOException{
        attached();if(navigation!=seenNavigation||seenTouch!=touchRevision||touching)throw new Changed();
    }
    boolean preview(java.util.function.Consumer<Bitmap> done){
        // The local viewer also samples between Agent captures. Never paint unchecked
        // pixels from a transient credential page or a previous navigation.
        if(closed||failed||!allowed.getAsBoolean())return false;
        int revision=navigation;
        return screen.preview(image->handler.post(()->{
            if(image==null||closed||failed||navigation!=revision||loading||web==null||!allowed.getAsBoolean()){
                done.accept(null);return;
            }
            web.evaluateJavascript(CLEAN,result->done.accept(publicFrame(result,revision)?image:null));
        }));
    }
    // UI thread only. Local touch goes straight to this WebView on its own
    // presentation, never to Android's input service or to another display.
    boolean local(MotionEvent event){
        if(Looper.myLooper()!=handler.getLooper())return false;
        int kind=event.getActionMasked();
        if(kind!=MotionEvent.ACTION_DOWN&&!touching)return false;
        try{
            guard();attached();
            if(kind==MotionEvent.ACTION_DOWN){
                touchRevision++;
                touching=true;
                if(agentDown!=0){
                    var cancel=MotionEvent.obtain(agentDown,SystemClock.uptimeMillis(),MotionEvent.ACTION_CANCEL,lastX,lastY,0);
                    try{host.dispatchTouchEvent(cancel);}finally{cancel.recycle();agentDown=0;}
                }
            }
            host.dispatchTouchEvent(event);
            return true;
        }catch(IOException changed){touching=false;return false;}
        finally{
            if(kind==MotionEvent.ACTION_UP||kind==MotionEvent.ACTION_CANCEL)touching=false;
        }
    }
    int document(){return navigation;}
    void editor(java.util.function.Consumer<Boolean> ready){
        if(closed||web==null)return;
        int revision=touchRevision,doc=navigation;
        web.evaluateJavascript("(()=>{"+EDITOR+"return true})()",result->{
            if(!closed&&touchRevision==revision&&doc==navigation)ready.accept("true".equals(result));
        });
    }
    android.view.inputmethod.InputConnection keyboard(android.view.inputmethod.EditorInfo info){
        try{
            guard();attached();
            var input=web.onCreateInputConnection(info);
            if((info.inputType&android.text.InputType.TYPE_MASK_CLASS)!=android.text.InputType.TYPE_CLASS_TEXT||
                (info.inputType&android.text.InputType.TYPE_MASK_VARIATION)!=0&&
                (info.inputType&android.text.InputType.TYPE_MASK_VARIATION)!=android.text.InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT)
                return null;
            return input;
        }catch(IOException changed){return null;}
    }
    void editing(){touchRevision++;}
    private void point(long when,int kind,float x,float y)throws IOException{
        current();
        agentDown=kind==MotionEvent.ACTION_UP?0:when;lastX=x;lastY=y;
        MotionEvent e=MotionEvent.obtain(when,SystemClock.uptimeMillis(),kind,x,y,0);
        e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try{host.dispatchTouchEvent(e);}finally{e.recycle();}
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
    private BrowserElements.Control control(int ref)throws Exception{
        if(ref<1||ref>controls.size())throw new Changed();
        var was=controls.get(ref-1);
        var now=BrowserElements.read(script(BrowserElements.query(elementKey,false),true));
        if(ref>now.size()||!was.equals(now.get(ref-1))||seenTop!=ui(()->web.getScrollY()))throw new Changed();
        return was;
    }
    private void focus(int ref)throws Exception{
        var field=control(ref);
        if(!field.editor())throw new NoEditor();
        if(!field.focused()){
            int x=field.x()*viewport.width/1000,y=field.y()*viewport.height/1000;
            swipe(x,y,x,y,70);
            Thread.sleep(250);
        }
        safe();
        if(!"true".equals(script("(()=>{"+FOCUSED+"if(window['"+elementKey+"']?.get(e)!=="+ref+
            ")return false;e.select();return true})()",true)))throw new NoEditor();
        editable=editorFrame(true);
        seenTop=ui(()->web.getScrollY());
        if(!editable||!"true".equals(script("window['"+elementKey+"']?.get(document.activeElement)==="+ref,true)))throw new Changed();
    }
    // Android pages receive a context-menu gesture through the normal touch path.
    void send(Input action,Bitmap expected)throws Exception{
        safe();
        verified=false;
        if(action instanceof Tap t&&t.ref()>0){
            var element=control(t.ref());
            int x=element.x()*viewport.width/1000,y=element.y()*viewport.height/1000;
            swipe(x,y,x,y,t.secondary()?800:70);
            afterInput(false);
            return;
        }
        if(action instanceof Text t&&t.ref()>0)focus(t.ref());
        boolean typing=action instanceof Text;
        boolean keyboard=typing||editable&&action instanceof Key k&&
            Set.of("enter","space","delete","delete_forward","left","right","line_start","line_end").contains(k.value());
        if(typing&&!editable)throw new NoEditor();
        if(keyboard&&(!editorFrame(false)||seenTop!=ui(()->web.getScrollY())))throw new Changed();
        Bitmap actual=keyboard?expected:transport!=null?screen.webFrame():screen.stable();
        if(!expected.sameAs(actual)){
            // Animated banners elsewhere do not move a verified touch target.
            boolean unchanged=shared&&(action instanceof Tap t&&sameRegion(t.x(),t.y(),expected,actual)||
                action instanceof Swipe s&&sameRegion(s.x(),s.y(),expected,actual)||
                action instanceof Key k&&java.util.Set.of("back","forward","page_down","page_up","zoom_in","zoom_out").contains(k.value()));
            if(!unchanged||seenTop!=ui(()->web.getScrollY()))throw new Changed();
            safe();
        }
        ui(()->{current();return null;});
        if(action instanceof Tap t)swipe(t.x(),t.y(),t.x(),t.y(),t.secondary()?800:70);
        else if(action instanceof Swipe s)swipe(s.x(),s.y(),s.endX(),s.endY(),s.durationMs());
        else if(action instanceof Text t){
            if(!StudioActionSchema.webInput(t.value())||!editorFrame(false))
                throw new Refusal(R.string.device_private_editor);
            boolean inserted=ui(()->{
                current();
                var input=keyboard(new android.view.inputmethod.EditorInfo());
                return input!=null&&input.commitText(t.value(),1);
            });
            // Some private presentations don't offer an IME connection. Insert only
            // into the currently focused, rechecked editor, never by selector.
            if(!inserted){
                if(!editorFrame(false))throw new Changed();
                if(!"true".equals(script("(()=>{"+FOCUSED+"if(!e['"+mark+"']?.ok)return false;"+
                    "return document.execCommand('insertText',false,"+org.json.JSONObject.quote(t.value())+")})()",true)))
                    throw new Refusal(R.string.device_private_editor);
            }
            // Never retry an already dispatched edit if the site itself moved focus.
            try{verified=verifyText(t.value());}catch(Changed race){guard();}
            submitted=verified?t.value():null;
        }else if(action instanceof Key k){
            if(!"true".equals(script("(()=>{if(!/^(INPUT|TEXTAREA)$/.test(document.activeElement.tagName))return true;"+EDITOR+
                    "return true})()")))throw new Refusal(R.string.device_private_editor);
            ui(()->{
                current();
                switch(k.value()){
                    case "back"->{if(canVisit(-1))web.goBack();}
                    case "forward"->{if(canVisit(1))web.goForward();}
                    case "page_down"->web.pageDown(false);
                    case "page_up"->web.pageUp(false);
                    case "zoom_in"->web.zoomIn();
                    case "zoom_out"->web.zoomOut();
                    default->{
                        int code=BrowserPolicy.keyCode(k.value());
                        web.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,code));
                        web.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,code));
                    }
                }
                return null;
            });
        }
        afterInput(typing);
    }
    private void afterInput(boolean typing)throws Exception{
        Thread.sleep(260);guard();
        if(shared&&!typing){
            // Input has already been sent, so a racing navigation must not be
            // reported as an unsent click. The next view verifies its effect.
            try{
                long until=SystemClock.elapsedRealtime()+7000;
                while(ui(()->loading||web.getProgress()<100)&&SystemClock.elapsedRealtime()<until)Thread.sleep(100);
                if(SystemClock.elapsedRealtime()<until)awaitContent(until,navigation);
            }catch(Exception changed){guard();}
        }
    }
    private boolean canVisit(int offset){
        var history=web.copyBackForwardList();
        // A shared tab can revisit only public history on the same reviewed origin.
        historyCeiling=Math.max(historyCeiling,history.getCurrentIndex());
        int at=history.getCurrentIndex()+offset;
        if(at<0||at>=history.getSize()||page==null&&(at<historyFloor||at>historyCeiling))return false;
        var item=history.getItemAtIndex(at);
        return item!=null&&accepts(item.getUrl());
    }
    @Override public synchronized void close(){
        if(closed)return;
        closed=true;submitted=null;controls=List.of();
        if(transport!=null)transport.close();
        Runnable release=()->{
            try{
                if(surface!=null)surface.dismiss();
                if(web!=null){
                    if(web.getParent() instanceof ViewGroup parent)parent.removeView(web);
                    web.setScaleX(1f);web.setScaleY(1f);
                    if(page==null)web.destroy();
                    else{
                        if(!rendererGone)web.evaluateJavascript("(()=>{delete window['"+elementKey+"'];"+
                            "const e=document.activeElement;if(e){e['"+mark+"']?.unset?.();delete e['"+mark+"']}})()",null);
                        page.returned(rendererGone);
                    }
                    web=null;
                }
            }finally{screen.close();}
        };
        if(Looper.myLooper()==handler.getLooper())release.run();else handler.post(release);
    }
}
