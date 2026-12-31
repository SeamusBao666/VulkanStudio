package dev.vklab.lab;

import android.content.*;
import android.graphics.Bitmap;
import android.net.Uri;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import androidx.webkit.*;
import dev.vklab.lab.web.PublicAddress;
import static dev.vklab.lab.StudioUi.*;

/** One Studio browser tab. Only an explicitly selected tab may move to a task display. */
final class PersonalWindow implements BrowserWindow.Page {
    private static final String PROFILE="StudioPersonal";
    private final StudioActivity a;
    private final WebDock dock;
    private final Profile profile;
    final WebView view;
    String address="";
    String title="";
    int progress;
    private boolean closing,loaned,homePage;
    private boolean sound,selected;
    private Boolean appliedMute;
    private static int liveTabs;
    static boolean supportsSound(){return WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO);}
    boolean sound(){return sound;}
    void sound(boolean enable){sound=enable;audioSelected(selected);}
    void audioSelected(boolean foregroundTab){
        selected=foregroundTab;
        boolean mute=!foregroundTab||!sound;
        if(!closing&&(appliedMute==null||appliedMute!=mute)&&supportsSound()){
            WebViewCompat.setAudioMuted(view,mute);appliedMute=mute;
        }
    }
    private long document;
    long document(){return document;}
    String shareable(){
        if(closing||loaned||sensitive||exitMovie!=null||view.getProgress()!=100)return null;
        String url=view.getUrl();
        if(BrowserWindow.DEMO.equals(url)||"https://studio.invalid/next".equals(url))return BrowserWindow.DEMO;
        if(url==null||privateUrl(url)||PublicAddress.normalize(url)==null&&!dev.vklab.lab.web.BrowserTransport.publicResult(url))return null;
        return origin(url);
    }
    @Override public boolean desktop(){
        return dev.vklab.lab.web.BrowserTransport.DESKTOP_AGENT.equals(view.getSettings().getUserAgentString());
    }
    @Override public WebView borrow(boolean continuing)throws java.io.IOException{
        if(closing||loaned||continuing&&shareable()==null)throw new java.io.IOException("标签未就绪或包含敏感页面");
        if(view.getParent() instanceof ViewGroup parent)parent.removeView(view);
        loaned=true;homePage=false;
        view.onResume();
        return view;
    }
    @Override public void returned(boolean rendererGone){
        if(!loaned||closing)return;
        loaned=false;
        if(rendererGone){dock.crashed(this);return;}
        if(view.getSettings().getBlockNetworkLoads()&&view.getProgress()<100)view.stopLoading();
        view.evaluateJavascript("document.querySelector('style#studio-frame-style')?.remove()",null);
        setup();
        String url=view.getUrl();
        String site=origin(url);
        if(privateUrl(url))pendingSensitive=sensitive=true;
        address=site!=null?site:BrowserWindow.DEMO.equals(url)?url:"";
        title=address.isEmpty()?tr("标签页","Tab"):address;
        progress=view.getProgress();document++;
        visible(false);
    }
    @Override public void discard(){dock.discard(this);}
    @Override public void privateContent(){
        if(!loaned||closing)return;
        pendingSensitive=sensitive=true;
    }

    boolean sensitive;
    private boolean pendingSensitive;
    static boolean privateUrl(String url){
        if(url==null||!url.startsWith("https://"))return false;
        if(url.length()>8192)return true;
        String decoded=Uri.decode(url).replace('\r',' ').replace('\n',' ');
        return BrowserPolicy.sensitive(decoded)||decoded.matches(
            "(?i).*(?:api[-_]?keys?|access[-_]?(?:key|token)|secret|oauth|passport[.]|[?&#](?:auth|token|session|code|key|otp|signature)=).*");
    }
    static boolean password(int type){
        int field=type&(android.text.InputType.TYPE_MASK_CLASS|android.text.InputType.TYPE_MASK_VARIATION);
        return switch(field){
            case android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD,
                 android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                 android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
                 android.text.InputType.TYPE_CLASS_NUMBER|android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD -> true;
            default -> false;
        };
    }
    private WebChromeClient.CustomViewCallback exitMovie;
    private String tr(String zh,String en){return dock.tr(zh,en);}
    PersonalWindow(StudioActivity activity,WebDock dock){
        a=activity;this.dock=dock;
        view=new WebView(a){
            @Override public android.view.inputmethod.InputConnection onCreateInputConnection(android.view.inputmethod.EditorInfo info){
                var connection=super.onCreateInputConnection(info);
                // Only inspect the editor type. No JavaScript, form values or page text.
                if(!closing&&connection!=null&&password(info.inputType)){
                    pendingSensitive=sensitive=true;
                    dock.changed(PersonalWindow.this);
                }
                return connection;
            }
        };
        try{profile=separate(view,PROFILE);audioSelected(false);setup();liveTabs++;}
        catch(RuntimeException|LinkageError e){view.destroy();throw e;}
    }
    static Profile separate(WebView view,String name){
        if(WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)){
            WebViewCompat.setProfile(view,name);
            Profile p=WebViewCompat.getProfile(view);
            if(!name.equals(p.getName())||Profile.DEFAULT_PROFILE_NAME.equals(p.getName()))throw new IllegalStateException();
            return p;
        }
        throw new UnsupportedOperationException();
    }
    static String origin(String value){
        if(value==null||!value.startsWith("https://")||value.length()>8192)return null;
        try{
            Uri u=Uri.parse(value);
            String authority=u.getEncodedAuthority();
            if(authority==null||!authority.matches("[A-Za-z0-9.-]+(?::443)?")||
               u.getUserInfo()!=null||value.contains("\\")||value.matches("(?s).*[\\p{Cc}\\p{Cf}].*"))return null;
            return PublicAddress.normalize("https://"+authority+"/");
        }catch(RuntimeException malformed){return null;}
    }
    private SharedPreferences prefs(){return a.getSharedPreferences("personal-browser",Context.MODE_PRIVATE);}
    void home(String start){home(start,true);}
    void home(String start,boolean remember){
        if(BrowserWindow.DEMO.equals(start)){demo(false);return;}
        homePage=true;
        String recent=remember?prefs().getString("home",""):"";
        String site=origin(recent);
        address=site!=null?site:"";
        title=tr("新标签页","New tab");
        String message=tr("输入网址，或点「前往」回到上次的站点。","Enter a URL or tap Go to return to the previous site.");
        String content="<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>"+
            "<style>body{margin:0;background:#101724;color:#edf3ff;font:16px/1.65 sans-serif}main{max-width:600px;padding:7vw 8vw;margin:auto}b{color:#70e5ca;font-size:13px;letter-spacing:2px}h1{font-size:26px}p{color:#a3b1c6}</style>"+
            "<main><b>VicoFun</b><h1>"+tr("浏览器","Browser")+"</h1>"+message+
            "<p>"+tr("标签和登录状态由浏览器保留。在对话中说「看看当前网页」，确认后 AI 就能接着操作。登录和验证请自己完成。",
                "Ask the Agent to look at the current tab. After confirmation it can continue on this page. Complete sign-in and verification yourself.")+"</p></main>";
        view.loadDataWithBaseURL("https://studio.invalid/home",content,"text/html","UTF-8",null);
    }
    private void demo(boolean next){
        title=address=tr("本机演示","Local demo");
        view.loadDataWithBaseURL(BrowserWindow.DEMO,next?BrowserWindow.SECOND:BrowserWindow.PAGE,
            "text/html","UTF-8",null);
    }
    boolean blankTab(){return homePage&&!closing&&!loaned&&!sensitive;}
    boolean canSwitchLayout(){
        return shareable()!=null&&!view.getUrl().startsWith("https://studio.invalid/");
    }
    void switchLayout(){
        if(!canSwitchLayout())return;
        String url=view.getUrl();
        boolean pc=!desktop();
        String home=BrowserIntent.normalize(url,pc);
        if(home==null)return;
        view.getSettings().setUserAgentString(pc?dev.vklab.lab.web.BrowserTransport.DESKTOP_AGENT:null);
        if(!home.equals(url)&&url.matches("https://(?:(?:www|m)\\.)?bilibili\\.com/?"))go(home);
        else view.reload();
    }
    boolean go(String raw){
        if(!raw.contains("://"))raw="https://"+raw;
        String site=origin(raw);
        if(site==null)return false;
        homePage=false;
        address=site;
        prefs().edit().putString("home",site).apply();
        view.requestFocus();view.loadUrl(raw);return true;
    }
    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    private void setup(){
        WebSettings s=view.getSettings();
        s.setSupportMultipleWindows(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        view.setHorizontalScrollBarEnabled(true);view.setVerticalScrollBarEnabled(true);
        s.setAllowFileAccess(false);s.setAllowContentAccess(false);
        s.setJavaScriptEnabled(true);s.setDomStorageEnabled(true);
        s.setGeolocationEnabled(false);s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setSupportZoom(true);s.setBuiltInZoomControls(true);s.setDisplayZoomControls(false);
        s.setUseWideViewPort(true);s.setLoadWithOverviewMode(true);
        view.setSaveEnabled(false);
        view.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        view.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        view.setBackgroundColor(BG);view.setFilterTouchesWhenObscured(true);
        view.setOnLongClickListener(v->{
            var hit=view.getHitTestResult();
            if(hit==null||hit.getType()!=WebView.HitTestResult.SRC_ANCHOR_TYPE&&
                    hit.getType()!=WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE)return false;
            return !closing&&dock.offerLink(this,hit.getExtra());
        });
        view.setDownloadListener((url,ua,cd,mime,size)->a.hint(tr("此窗口不下载文件","Downloads unavailable")));
        view.setWebViewClient(new WebViewClient(){
            @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest req){
                String url=req.getUrl().toString();
                if(!req.isForMainFrame()||!(BrowserWindow.DEMO.equals(url)||"https://studio.invalid/next".equals(url)))return null;
                String html=BrowserWindow.DEMO.equals(url)?BrowserWindow.PAGE:BrowserWindow.SECOND;
                return new WebResourceResponse("text/html","UTF-8",
                    new java.io.ByteArrayInputStream(html.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            }
            @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest req){
                if(!req.isForMainFrame())return !"https".equals(req.getUrl().getScheme());
                String next=req.getUrl().toString();
                if("https://studio.invalid/next".equals(next)){demo(true);return true;}
                return origin(next)==null;
            }
            @Override public void onPageStarted(WebView v,String url,Bitmap icon){
                if(closing)return;
                document++;
                String site=origin(url);
                pendingSensitive=privateUrl(url);
                sensitive|=pendingSensitive;
                if(site!=null){address=site;title=site;}
                else if(url.startsWith("data:")){address="";title=tr("新标签页","New tab");}
                dock.changed(PersonalWindow.this);
            }
            @Override public void doUpdateVisitedHistory(WebView v,String url,boolean reload){
                // Same-document navigation may reveal a form without onPageStarted.
                // Dropping a fragment alone is not proof that the form went away.
                if(!closing&&privateUrl(url)&&url.equals(v.getUrl())){
                    pendingSensitive=sensitive=true;
                    dock.changed(PersonalWindow.this);
                }
            }
            @Override public void onPageCommitVisible(WebView v,String url){
                if(closing||url==null||!url.equals(v.getUrl()))return;
                // Don't clear the flag until the previous document has left the window.
                sensitive=pendingSensitive||privateUrl(url);
                dock.changed(PersonalWindow.this);
            }
            @Override public void onPageFinished(WebView v,String url){
                if(closing)return;
                String site=origin(url);
                if(site!=null)address=site;
                flush(profile);dock.changed(PersonalWindow.this);
            }
            @Override public boolean onRenderProcessGone(WebView v,RenderProcessGoneDetail detail){
                if(!closing)dock.crashed(PersonalWindow.this);
                return true;
            }
        });
        view.setWebChromeClient(new WebChromeClient(){
            @Override public boolean onJsAlert(WebView v,String url,String message,JsResult result){
                return dock.pageDialog(PersonalWindow.this,url,message,null,result,true);
            }
            @Override public boolean onJsConfirm(WebView v,String url,String message,JsResult result){
                return dock.pageDialog(PersonalWindow.this,url,message,null,result,false);
            }
            @Override public boolean onJsPrompt(WebView v,String url,String message,String initial,JsPromptResult result){
                return dock.pageDialog(PersonalWindow.this,url,message,initial,result,false);
            }
            @Override public boolean onJsBeforeUnload(WebView v,String url,String message,JsResult result){
                return dock.pageDialog(PersonalWindow.this,url,message,null,result,false);
            }
            @Override public void onReceivedTitle(WebView v,String name){
                if(!closing&&name!=null&&!name.isBlank()&&!name.startsWith("data:")&&!name.contains("://"))
                    title=name.substring(0,Math.min(64,name.length())).replaceAll("[\\p{Cc}\\p{Cf}]","");
            }
            @Override public void onProgressChanged(WebView v,int percent){
                if(!closing){progress=percent;dock.changed(PersonalWindow.this);}
            }
            @Override public void onPermissionRequest(PermissionRequest req){req.deny();}
            @Override public boolean onShowFileChooser(WebView w,ValueCallback<Uri[]> cb,FileChooserParams p){
                cb.onReceiveValue(null);return true;
            }
            @Override public void onShowCustomView(View v,CustomViewCallback cb){
                if(closing||exitMovie!=null||!dock.video(PersonalWindow.this,v)){cb.onCustomViewHidden();return;}
                exitMovie=cb;
            }
            @Override public void onHideCustomView(){exitVideo();}
        });
        // Restore normal navigation only after installing the interactive clients.
        s.setBlockNetworkLoads(false);
    }
    void exitVideo(){
        var callback=exitMovie;exitMovie=null;
        if(callback!=null){dock.endVideo(this);callback.onCustomViewHidden();}
    }
    void visible(boolean show){
        if(closing||loaned)return;
        if(!show){exitVideo();view.onPause();flush(profile);}
        audioSelected(show);
        if(show)view.onResume();
    }
    void clear(){clear(()->{});}
    void clear(Runnable done){
        if(WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)){
            prefs().edit().clear().apply();
            if(WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA))
                WebStorageCompat.deleteBrowsingData(profile.getWebStorage(),()->{flush(profile);done.run();});
            else{
                profile.getWebStorage().deleteAllData();
                profile.getCookieManager().removeAllCookies(ignored->{flush(profile);done.run();});
            }
        }else throw new IllegalStateException("WebView does not support isolated profiles");
    }
    // Flush the shared profile once per burst of tab changes, without retaining an Activity.
    private static final android.os.Handler main=new android.os.Handler(android.os.Looper.getMainLooper());
    private static Runnable pending;
    private static void flush(Profile p){
        if(!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE))return;
        if(pending!=null)main.removeCallbacks(pending);
        var cookies=p.getCookieManager();
        pending=()->{
            pending=null;
            new Thread(cookies::flush,"Personal-cookie-flush").start();
        };
        main.postDelayed(pending,liveTabs==0?0:300);
    }
    void close(){
        if(closing)return;
        audioSelected(false);closing=true;exitVideo();
        if(view.getParent() instanceof ViewGroup parent)parent.removeView(view);
        view.stopLoading();view.onPause();
        view.setWebChromeClient(null);view.setWebViewClient(null);
        view.setDownloadListener(null);view.setOnLongClickListener(null);
        // Only drop the resource cache when the final tab is gone. Keep cookies and site storage.
        if(--liveTabs==0)view.clearCache(true);
        view.destroy();flush(profile);
    }
}
