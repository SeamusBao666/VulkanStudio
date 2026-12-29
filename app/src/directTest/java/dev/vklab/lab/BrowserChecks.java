package dev.vklab.lab;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Bundle;
import org.json.JSONObject;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import static dev.vklab.lab.StudioAiChecks.check;

/** Fixed public + packaged pages, no user data, no editor or model. Test APK only. */
final class BrowserChecks {
    private static final List<String> WEB=List.of("web");
    private static final String DEMO_TITLE="VicoFun Web Lab";
    private final Bundle results;
    private final DeviceExecutor executor;
    private final BrowserWindow win;
    private final AtomicBoolean live=new AtomicBoolean(true);
    private String frame;
    private BrowserChecks(Context ctx,Bundle results,String url){
        this.results=results;
        win=new BrowserWindow(ctx,url,live::get);
        executor=new DeviceExecutor(new DeviceControlBackend(){
            public String target(){return "web";}
            public PrivateViewport viewport(){return BrowserWindow.viewport(url);}
            public Bitmap view()throws Exception{return win.view();}
            public void send(Input i,Bitmap expected)throws Exception{win.send(i,expected);}
            public boolean alive(){return live.get();}
            public void close(){live.set(false);win.close();}
        },WEB);
    }
    private String js(String key)throws Exception{
        var evaluate=BrowserWindow.class.getDeclaredMethod("script",String.class);
        evaluate.setAccessible(true);
        return (String)evaluate.invoke(win,key);
    }
    private Bitmap see(String step)throws Exception{
        results.putString("stage",step);
        DeviceExecutor.Result r=executor.execute(StudioActionSchema.parse("{}","device_view",WEB));
        Bitmap image=r.image();
        frame=r.details().getString("deviceFrame");
        check(executor.shared(frame)&&image.getWidth()==r.details().getInt("width")&&
            image.getHeight()==r.details().getInt("height"),"owned frame");
        return image;
    }
    private void act(String action,JSONObject data)throws Exception{
        results.putString("stage",action);
        data.put("deviceFrame",frame);
        var c=StudioActionSchema.parse(data.toString(),action,WEB);
        check(executor.execute(c).details().getBoolean("dispatched"),action);
        try{executor.execute(c);throw new AssertionError("frame replay");}
        catch(DeviceControlBackend.Changed expected){/* must view again */}
    }
    private void demo()throws Exception{
        Bitmap start=see("demo open");
        check(JSONObject.quote(DEMO_TITLE).equals(js("document.title")),"demo title");
        results.putString("open","PASS WebView 720x480");
        js("(()=>{let f=document.createElement('iframe');f.id='guard';f.style.display='none';document.body.appendChild(f)})()");
        see("non-rendered frame");
        js("document.getElementById('guard').style.cssText='position:absolute;left:0;top:0;width:30px;height:30px;opacity:0'");
        try{win.view();throw new AssertionError("transparent frame admitted");}
        catch(DeviceControlBackend.Refusal expected){check(expected.reason==R.string.device_protected,"frame guard");}
        js("document.getElementById('guard').remove();document.getElementById('q').type='password'");
        try{win.view();throw new AssertionError("password admitted");}
        catch(DeviceControlBackend.Refusal expected){check(expected.reason==R.string.device_protected,"input guard");}
        js("document.getElementById('q').type='text'");
        see("guard removed");
        results.putString("guards","PASS display:none frame, blocked transparent frame and password");
        js("window.contextCount=0;window.beginTouch=0;window.holdMs=0;"+
            "document.addEventListener('touchstart',e=>{window.beginTouch=e.timeStamp});"+
            "document.addEventListener('touchend',e=>{window.holdMs=e.timeStamp-window.beginTouch});"+
            "document.addEventListener('contextmenu',e=>{e.preventDefault();window.contextCount++});true");
        act("device_tap",Protocol.obj("x",420,"y",760,"target","right"));
        see("secondary button");
        results.putString("right","Android long press ms="+js("Math.round(window.holdMs)")+" contextmenu="+js("window.contextCount"));
        check("true".equals(js("window.holdMs>=700"))&&JSONObject.quote(DEMO_TITLE).equals(js("document.title")),
            "long press avoids primary link");
        act("device_tap",Protocol.obj("x",265,"y",373));
        see("editor focus");
        check("\"q\"".equals(js("document.activeElement.id")),"field focus");
        String words="Hello 你好 "+"Vulkan ".repeat(20)+"“シェーダー”";
        act("device_text",Protocol.obj("text",words));
        see("verify input");
        check(org.json.JSONObject.quote(words).equals(js("document.getElementById('q').value")),"text");
        results.putString("type","PASS extended search input, Latin, Chinese, Japanese and quotes, DOM readback");
        act("device_tap",Protocol.obj("x",786,"y",380));
        Bitmap changed=see("verify count");
        check(!start.sameAs(changed)&&org.json.JSONObject.quote("01  "+words).equals(js("document.getElementById('result').textContent")),"count");
        results.putString("tap","PASS 00 to 01, DOM and pixels");
        // Only the bundled, network-free fixture can emit an image. No system screenshot.
        var image=new java.io.ByteArrayOutputStream();
        check(changed.compress(Bitmap.CompressFormat.PNG,100,image),"demo png");
        if(image.size()<180000)results.putString("demoPng",
            android.util.Base64.encodeToString(image.toByteArray(),android.util.Base64.NO_WRAP));
        act("device_tap",Protocol.obj("x",420,"y",760));
        Bitmap second=see("second page");
        check(!changed.sameAs(second)&&"\"Second page\"".equals(js("document.title")),"link");
        act("device_key",Protocol.obj("target","back"));
        Bitmap back=see("back");
        check(!second.sameAs(back)&&JSONObject.quote(DEMO_TITLE).equals(js("document.title")),"back");
        results.putString("navigation","PASS link and back");
        act("device_swipe",Protocol.obj("x",968,"y",891,"endX",966,"endY",200,"durationMs",550));
        Thread.sleep(850);
        Bitmap scroll=see("scroll");
        check(!back.sameAs(scroll)&&"true".equals(js("scrollY>100")),"scroll");
        results.putString("scroll","PASS DOM and pixels");
        executor.close();
        try{see("revocation");throw new AssertionError("not revoked");}catch(java.io.IOException good){}
        results.putString("stale","PASS duplicate frames and revocation rejected");
    }
    private void publicPage()throws Exception{
        Bitmap image=see("https example.org");
        String title=js("document.title.includes('Example Domain')");
        String body=js("document.body.innerText.includes('documentation examples')");
        results.putString("document","expected title="+title+", body="+body);
        results.putString("stage","title or body");
        check("true".equals(title)&&"true".equals(body),"public title");
        results.putString("stage","blank public page");
        int color=image.getPixel(0,0),diff=0;
        check(image.getWidth()==480&&image.getHeight()==864,"portrait");
        for(int x=0;x<image.getWidth();x+=3)for(int y=0;y<image.getHeight();y+=3)if(image.getPixel(x,y)!=color)diff++;
        results.putInt("nonuniform",diff);
        check(diff>120,"blank public page");
        results.putString("public","PASS https://example.org/ title, text and nonblank pixels");
    }
    static void run(Context ctx,Bundle out)throws Exception{
        // Exercise pre-grant selection and refusal without authorizing a model.
        BrowserSession pending=new BrowserSession(ctx,()->true);
        try{
            check(pending.propose("网页自测，输入你好").slots().equals(WEB),"demo scope");
            for(String prompt:List.of("打开 B 站","打开哔哩哔哩","打开 www.bilibili.com","访问 https://m.bilibili.com/","Open Bilibili")){
                var scope=pending.propose(prompt);
                check(BrowserIntent.requested(prompt)&&scope.summary().contains("https://m.bilibili.com/")&&
                    scope.summary().contains("i0.hdslb.com")&&scope.slots().equals(WEB),"Bilibili address review");
            }
            check(BrowserIntent.requested("打开内置浏览器")&&BrowserIntent.destination("打开内置浏览器")==null,
                "address entry");
            check("https://www.bilibili.com/".equals(BrowserIntent.destination("用 PC 网页打开 B 站"))&&
                "https://www.bilibili.com/".equals(BrowserIntent.destination("用电脑版打开哔哩哔哩"))&&
                "https://m.bilibili.com/".equals(BrowserIntent.destination("用手机版打开 B 站")),"layout selection");
            check("https://www.baidu.com/".equals(BrowserIntent.destination("帮我打开百度")),"Baidu");
            check("https://example.org/".equals(BrowserIntent.destination("打开 example.org")),"bare host");
            for(String p:List.of("打开 main.cpp","搜索 B站 新闻","开发一个能打开 B 站的网页","不要打开百度","读一下 https://example.org/ 的文档"))
                check(!BrowserIntent.requested(p),"ordinary prompt");
            Bitmap blank=Bitmap.createBitmap(720,480,Bitmap.Config.ARGB_8888);
            blank.eraseColor(0xff000000);check(BrowserWindow.uniform(blank),"black");
            blank.eraseColor(0xffffffff);check(BrowserWindow.uniform(blank),"white");
            blank.setPixel(60,60,0xff000000);check(!BrowserWindow.uniform(blank),"content");blank.recycle();
            out.putString("intents","PASS named and bare sites, mobile home, manual target, normal tasks, blank detector");
            check(pending.propose("打开 https://example.org/ 并读出标题").slots().equals(WEB),"public scope");
            for(String blocked:List.of("打开应用","https://localhost/","https://127.0.0.1/",
                    "https://example.org/login","https://example.org/?token=123","https://example.org/ https://example.com/")){
                try{pending.propose(blocked);throw new AssertionError("unexpected scope");}
                catch(DeviceControlBackend.Refusal ok){}
            }
            try{pending.view();throw new AssertionError("unexpected view");}catch(java.io.IOException ok){}
            try(var net=new dev.vklab.lab.web.BrowserTransport("https://example.org/")){
                check(net.allows("https://example.org/p")&&!net.allows("https://example.com/")&&
                    !net.allows("https://example.org/password")&&!net.allows("file:///x"),"network scope");
            }
            out.putString("scope","PASS proposals, no view before grant, origin, sensitive pages");
        }finally{pending.close();}
        for(String url:List.of(BrowserWindow.DEMO,"https://example.org/")){
            String key=BrowserWindow.DEMO.equals(url)?"demo":"https";
            BrowserChecks t=new BrowserChecks(ctx,out,url);
            try{
                if(key.equals("demo"))t.demo();else t.publicPage();
                out.putString(key,"PASS");
            }catch(Throwable problem){
                Throwable cause=problem;
                while(cause.getCause()!=null)cause=cause.getCause();
                var line=cause.getStackTrace()[0];
                for(var frame:cause.getStackTrace())if(BrowserChecks.class.getName().equals(frame.getClassName())){
                    out.putString(key+"Check",frame.getMethodName()+" @"+frame.getLineNumber());break;
                }
                if(cause instanceof DeviceControlBackend.Refusal refusal)
                    out.putString(key+"Reason",ctx.getResources().getResourceEntryName(refusal.reason));
                out.putString(key,"FAIL "+out.getString("stage")+" "+cause.getClass().getSimpleName()+
                    " @"+line.getFileName()+":"+line.getLineNumber());
            }finally{t.executor.close();}
        }
        out.remove("stage");
        check("PASS".equals(out.getString("demo"))&&"PASS".equals(out.getString("https")),"browser checks");
    }
}
