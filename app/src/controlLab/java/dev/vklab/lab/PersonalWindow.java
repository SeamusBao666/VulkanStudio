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

/** User-only tab in the shared window. Never returned to any action, screenshot or JS bridge. */
final class PersonalWindow {
    private static final String PROFILE="StudioPersonal";
    private final StudioActivity a;
    private final WebDock dock;
    private final Profile profile;
    final WebView view;
    String address="";
    String title="";
    int progress;
    private boolean closing;
    private WebChromeClient.CustomViewCallback exitMovie;
    private String tr(String zh,String en){return dock.tr(zh,en);}
    PersonalWindow(StudioActivity activity,WebDock dock){
        a=activity;this.dock=dock;
        view=new WebView(a);
        try{profile=separate(view,PROFILE);setup();}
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
        boolean task=origin(start)!=null;
        String recent=remember?prefs().getString("home",""):"";
        address=task?start:origin(recent)!=null?recent:"";
        title=tr("新标签页","New tab");
        String message=task?tr("点击「前往」在个人空间重新打开任务的起始链接。","Tap Go to open the original link in your own profile."):
            tr("输入网址，或点「前往」回到上次的站点。","Enter a URL or tap Go to return to the previous site.");
        String content="<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>"+
            "<style>body{margin:0;background:#101724;color:#edf3ff;font:16px/1.65 sans-serif}main{max-width:600px;padding:7vw 8vw;margin:auto}b{color:#70e5ca;font-size:13px;letter-spacing:2px}h1{font-size:26px}p{color:#a3b1c6}</style>"+
            "<main><b>VULKAN STUDIO</b><h1>"+tr("个人浏览器","Personal browser")+"</h1>"+message+
            "<p>"+tr("Agent 无法查看或操作个人标签页。网站允许时保留登录状态。点顶部的标签数量切换网页。长按链接，可在新标签页打开。",
                "Only you can use personal tabs. Sites can keep you signed in. Tap the tab count to switch pages. Long press a link to open a new tab.")+"</p></main>";
        view.loadDataWithBaseURL("https://studio.invalid/home",content,"text/html","UTF-8",null);
    }
    private void demo(boolean next){
        title=address=tr("本机演示","Local demo");
        view.loadDataWithBaseURL(BrowserWindow.DEMO,next?BrowserWindow.SECOND:BrowserWindow.PAGE,
            "text/html","UTF-8",null);
    }
    boolean go(String raw){
        if(!raw.contains("://"))raw="https://"+raw;
        String site=origin(raw);
        if(site==null)return false;
        address=site;
        prefs().edit().putString("home",site).apply();
        view.requestFocus();view.loadUrl(raw);return true;
    }
    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    private void setup(){
        WebSettings s=view.getSettings();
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
            @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest req){
                if(!req.isForMainFrame())return !"https".equals(req.getUrl().getScheme());
                String next=req.getUrl().toString();
                if("https://studio.invalid/next".equals(next)){demo(true);return true;}
                return origin(next)==null;
            }
            @Override public void onPageStarted(WebView v,String url,Bitmap icon){
                if(closing)return;
                String site=origin(url);
                if(site!=null){address=site;title=site;}
                else if(url.startsWith("data:")){address="";title=tr("新标签页","New tab");}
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
    }
    void exitVideo(){
        var callback=exitMovie;exitMovie=null;
        if(callback!=null){dock.endVideo(this);callback.onCustomViewHidden();}
    }
    void visible(boolean show){
        if(closing)return;
        if(!show){exitVideo();view.onPause();flush(profile);}
        if(WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO))
            WebViewCompat.setAudioMuted(view,!show);
        if(show)view.onResume();
    }
    void clear(){
        if(WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)){
            prefs().edit().clear().apply();
            if(WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA))
                WebStorageCompat.deleteBrowsingData(profile.getWebStorage(),()->flush(profile));
            else{
                profile.getWebStorage().deleteAllData();
                profile.getCookieManager().removeAllCookies(ignored->flush(profile));
            }
        }
    }
    private static void flush(Profile p){
        if(WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)){
            var store=p.getCookieManager();
            new Thread(store::flush,"Personal-cookie-flush").start();
        }
    }
    void close(){
        if(closing)return;
        closing=true;exitVideo();
        if(view.getParent() instanceof ViewGroup parent)parent.removeView(view);
        view.destroy();flush(profile);
    }
}
