package dev.vklab.lab;

import android.app.*;
import android.content.*;
import android.os.*;
import android.widget.*;
import android.text.InputFilter;
import java.io.*;
import java.util.*;
import org.json.*;
import static dev.vklab.lab.Protocol.*;
import static dev.vklab.lab.StudioUi.*;

final class Assistant {
    private final StudioActivity a;
    private final StudioUi ui;
    private final LocalBridge local;
    final CodexPanel codex;
    private final Handler main=new Handler(Looper.getMainLooper());
    private String secret,prompt="",id="";
    private WifiLink wifi;
    private boolean opening,verified,nativeMcp;
    private int epoch;
    private long expires;
    private final Runnable expiry=this::checkExpiry;
    int grantEpoch(){return epoch;}
    private boolean approval(){return nativeMcp||wifi!=null;}
    boolean canRead(){return connected()&&a.foreground()&&(!approval()||verified);}
    String linkStatus(){
        return (nativeMcp?"MCP":"兼容接口")+" · "+(wifi==null?"本机":"Wi-Fi")+" · "+
            (approval()&&!verified?(local.peer()==null?"待配对":"待核对"):a.operator.remote()?"允许执行":"只读")+" · "+until()+" 到期";
    }
    private void checkExpiry(){
        main.removeCallbacks(expiry);
        if(!connected()){
            close();
            if(a.foreground())a.hint("外部连接已到期或关闭");
            return;
        }
        main.postDelayed(expiry,Math.max(1,Math.min(5000,local.remaining())));
    }
    private String until(){
        return java.time.Instant.ofEpochMilli(expires).atZone(java.time.ZoneId.systemDefault())
            .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss"));
    }
    private void paired(){
        if(!connected()){close();return;}
        if(!approval()||local.peer()==null||verified)return;
        secret=null;
        expires=System.currentTimeMillis()+local.remaining();
        ui.indicator.setText("待核对");codex.refreshAccess();
        if(a.foreground())pair();
    }
    private AlertDialog pairing,permission,requestEditor;
    Assistant(StudioActivity a,StudioUi ui,Handler h){
        this.a=a;this.ui=ui;local=new LocalBridge(h,this::control);codex=new CodexPanel(a,ui,this);
    }
    boolean busy(){return codex.busy()||ChatGptAuth.authorizing();}
    android.view.View page(boolean repair){return codex.page(repair);}
    void continueProject(){codex.continueProject();}
    void resumePage(){
        codex.onResume();
        if(secret!=null||wifi!=null||nativeMcp){checkExpiry();paired();codex.refreshAccess();}
    }
    void resetPage(){exportId++;preparing=false;codex.close();}
    void logChanged(){codex.logChanged();}
    void imagePicked(android.net.Uri uri){codex.imagePicked(uri);}
    boolean connected(){return local.port()!=0;}
    void agentOptions(){
        if(opening){a.hint("正在准备连接");return;}
        if(connected()&&canRead())advanced();else connect();
    }
    void paste(){
        ClipData clip=a.getSystemService(ClipboardManager.class).getPrimaryClip();
        CharSequence text=clip==null||clip.getItemCount()==0?null:clip.getItemAt(0).getText();
        a.pasteProject(text==null?null:text.toString());
    }
    private boolean preparing;
    boolean preparing(){return preparing;}
    private int exportId;

    void brief(boolean includeSource,boolean includeLog){
        copyBrief(new AiPackage("",includeSource?a.current().copy():null,includeLog?a.debugText():"",null));
    }
    void copyBrief(AiPackage selection){
        a.hideKeyboard();
        String text;
        try{text=selection.copyText();}
        catch(IOException e){a.hint(e.getMessage());return;}
        if(text==null)offerPackage(selection,"内容过长，未截断或复制");
        else if(copy(text,true))a.hint(selection.image()==null?"已复制，请粘贴到外部 AI":"已复制文字，未复制图片");
        else offerPackage(selection,"无法复制全部内容");
    }
    static Intent textIntent(String text){
        return new Intent(Intent.ACTION_SEND).setType(ShareFormat.TEXT.mime).putExtra(Intent.EXTRA_TEXT,text);
    }
    private void choose(Intent send,ShareFormat format,AiPackage selection){
        Intent chooser=Intent.createChooser(send,format.file()?"分享 AI 创作包 · "+format.title:"分享"+format.title);
        chooser.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS,new ComponentName[]{a.getComponentName()});
        try{a.startActivity(chooser);}
        catch(RuntimeException e){
            if(format.file())a.hint("无法打开分享面板，请先保存创作包");
            else offerPackage(selection,"无法分享"+format.title);
        }
    }
    void external(AiPackage selection,ShareFormat format,boolean save){
        if(preparing){a.hint("正在打包，请稍候");return;}
        if(!a.foreground()||save&&!format.file())return;
        a.hideKeyboard();
        boolean photo=format==ShareFormat.PHOTO;
        if(photo&&selection.image()==null){a.hint("请先添加图片");return;}
        String caption;
        try{caption=format.file()?format.caption():selection.copyText();}
        catch(IOException e){a.hint(e.getMessage());return;}
        if(caption==null){offerPackage(selection,"内容过长，未截断或发送");return;}
        if(format==ShareFormat.TEXT){choose(textIntent(caption),format,selection);return;}
        preparing=true;
        int id=++exportId;
        boolean onAi=ui.onPage(Page.AI);
        String name=photo?"Vulkan-Studio.png":selection.filename(format);
        if(onAi)codex.preparing(true);
        new Thread(()->{
            try{
                var uri=photo
                    ?ShareProvider.create(a,name,AiScreenshot.png(selection.image()))
                    :ShareProvider.create(a,name,out->format.writePackage(selection,out));
                a.runOnUiThread(()->{
                    if(id!=exportId)return;
                    preparing=false;
                    if(onAi)codex.preparing(false);
                    if(!a.foreground()||a.isDestroyed()||onAi&&(!ui.onPage(Page.AI)||!codex.externalMode()))return;
                    if(save)a.savePackage(uri,name,format.mime);
                    else choose(ShareProvider.send(uri,name,format.mime,caption),format,selection);
                });
            }catch(Exception e){
                a.runOnUiThread(()->{
                    if(id!=exportId)return;
                    preparing=false;
                    if(onAi)codex.preparing(false);
                    if(!a.isDestroyed())a.hint("无法生成附件 · "+e.getMessage());
                });
            }
        },"Share-AI").start();
    }
    private void offerPackage(AiPackage selection,String reason){
        codex.share(selection,reason);
    }
    private void advanced(){
        a.menu((wifi==null?"本机":"Wi-Fi")+" · "+until()+" 到期",List.of("写下需求","查看或断开连接","清空当前需求",
            a.operator.remote()?"撤回执行授权":"允许外部 AI 操作","关闭连接"),i->{
            switch(i){
                case 0 -> compose();
                case 1 -> connect();
                case 2 -> {id=prompt="";a.hint("已清空");}
                case 3 -> {
                    if(a.operator.remote())a.operator.interrupt("已撤回执行授权");
                    else if(canRead())a.operator.requestExternal();
                }
                case 4 -> close();
            }
        });
    }
    private void compose(){
        if(!canRead()||requestEditor!=null)return;
        EditText input=new EditText(a);input.setMinLines(3);input.setMaxLines(6);
        input.setTextSize(15);input.setHint("例如，做一个接星星的小游戏，拖动挡板接住星星，每接住一颗得一分。");
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(3000)});input.setText(prompt);
        requestEditor=ui.editDialog("写下需求",input,input,"关闭连接或会话到期时清空本次需求。")
            .setNegativeButton("取消",null)
            .setPositiveButton("交给已连接的智能体",(d,i)->{
                if(requestEditor!=d||!canRead()){a.hint("当前连接不可用，需求未发送");return;}
                String s=input.getText().toString().trim();
                if(s.isEmpty()){a.hint("请先写下需求");return;}
                id=UUID.randomUUID().toString();prompt=s;
                a.pending("C++17");
            }).create();
        requestEditor.setOnDismissListener(d->{if(d==requestEditor)requestEditor=null;});
        ui.showEditor(requestEditor);
    }
    private JSONObject project(){Project p=a.current();return p.needsZip()?p.context(true):p.shareData();}
    private JSONObject request(){
        return obj("requestId",id,"prompt",prompt,"mode","cpp","projectName",a.current().name,
            "language","C++17","api",SharePrompt.DIRECT);
    }
    boolean copy(String s,boolean sensitive){
        if(s==null||s.length()>AiPackage.COPY_LIMIT){a.hint("内容过长，请用「分享」发送工程文件");return false;}
        ClipData clip=ClipData.newPlainText("Vulkan Studio",s);
        if(sensitive){PersistableBundle b=new PersistableBundle();b.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE,true);
            clip.getDescription().setExtras(b);}
        try{a.getSystemService(ClipboardManager.class).setPrimaryClip(clip);return true;}
        catch(RuntimeException e){a.hint("无法写入剪贴板，请用「分享」发送工程文件");return false;}
    }
    private void connect(){
        if(connected()){pair();return;}
        if(busy()||a.operator.active()){a.hint("请先结束当前任务");return;}
        new AlertDialog.Builder(a).setTitle("连接外部 AI")
            .setMessage("Wi-Fi 直连\n同一局域网的电脑可加密配对，无需 USB 或调试。3 分钟内配对一次，核对后允许读取。\n\n本机 / ADB\n只监听 127.0.0.1，持令牌即可读取当前工程、日志和截图。\n\n仅连接可信客户端。会话最长 15 分钟。编辑和运行另行授权，切到后台会撤回执行授权。")
            .setNegativeButton("取消",null).setNeutralButton("本机 / ADB",(d,i)->start(false))
            .setPositiveButton("Wi-Fi 直连",(d,i)->start(true)).show();
    }
    void startMcp(boolean lan){
        if(opening||connected())return;
        new AlertDialog.Builder(a).setTitle(lan?"开启电脑 MCP？":"开启安卓本机 MCP？")
            .setMessage((lan?"限同一 Wi-Fi 私有子网。客户端需校验临时 TLS 证书。":"仅监听 127.0.0.1，限手机上的可信客户端。")+
                "\n\n3 分钟内发起一次连接。确认核对码后才能读取，编辑和运行另行授权。会话总计最长 15 分钟。")
            .setNegativeButton("取消",null).setPositiveButton("开启 MCP",(d,i)->start(lan,true)).show();
    }
    private void start(boolean lan){start(lan,false);}
    private void start(boolean lan,boolean mcp){
        if(!a.foreground()||opening||connected()||a.operator.active()||busy())return;
        if(wifi!=null||secret!=null||nativeMcp)close();
        if(!lan){launch(null,mcp);return;}
        opening=true;
        WifiLink.prepare(a,link->{
            opening=false;
            if(a.isDestroyed()||!a.foreground()||a.operator.active()||busy()){
                if(link!=null)link.close();
                return;
            }
            if(link==null){a.hint("请连接有私有 IPv4 地址的 Wi-Fi，并检查系统密钥库");return;}
            launch(link,mcp);
        });
    }
    private void launch(WifiLink link,boolean mcp){
        epoch++;
        wifi=link;nativeMcp=mcp;
        try{
            if(link!=null){
                LinkService.start(a,this::close);
                secret=mcp?local.startMcp(link.socket,link::sameLan,this::paired):local.startWifi(link.socket,link::sameLan,this::paired);
                link.watch(()->{if(wifi==link)close();});
            }else secret=mcp?local.startMcp(null,null,this::paired):local.start();
            expires=System.currentTimeMillis()+local.remaining();
            ui.debug(true);
            ui.indicator.setText(approval()?"待配对":"本机");codex.refreshAccess();
            ui.indicator.setOnClickListener(v->agentOptions());
            checkExpiry();
            pair();
        }catch(Exception e){close();a.hint("无法开启会话，请检查网络及前台服务权限");}
    }
    private String endpoint(){
        return (wifi==null?"http://127.0.0.1":"https://"+wifi.address.getHostAddress())+":"+local.port()+(nativeMcp?"/mcp":"/v1/");
    }
    private String invitation(){
        if(!connected()||secret==null||local.peer()!=null)return null;
        if(nativeMcp)return obj("transport","streamable-http","url",endpoint(),"bearer",secret,
            "expires",expires/1000,"sha256",wifi==null?null:wifi.fingerprint,"certificateDer",wifi==null?null:wifi.certificateDer,
            "guide","在可信客户端配置 URL 和临时 Bearer，核对 pairing 工具的 6 位码。勿发给模型或写入配置。"+
                (wifi==null?"":"连接前须校验证书摘要。")).toString().replace("\\/","/");
        return "VKS1 "+obj("mode",wifi==null?"loopback":"wifi-tls","host",wifi==null?"127.0.0.1":wifi.address.getHostAddress(),
            "port",local.port(),"expires",expires/1000,"key",secret,"sha256",wifi==null?"":wifi.fingerprint,
            "guide",wifi==null?"仅手机本机或 ADB。python tools/studio_agent.py --pair session，粘贴整行。电脑使用 ADB 时加 --serial 设备序列号":
            "同一 Wi-Fi，运行 python tools/studio_agent.py --pair session，粘贴整行后在手机核对。请勿转发");
    }
    private void pair(){
        if(!a.foreground()||!connected())return;
        if(pairing!=null)pairing.dismiss();
        boolean lan=wifi!=null;
        String peer=local.peer();
        boolean confirm=approval()&&peer!=null&&!verified;
        String endpoint=endpoint();
        String details=peer==null&&nativeMcp?(lan?"电脑端核验临时证书后连接。":"仅本机 Agent 可连接。")+
            "配置 URL 和临时 Bearer，调用 pairing 查看核对码。":peer==null?(lan?"仅同一 Wi-Fi · 一次性配对\n可切到其他应用发送给自己的电脑，回来后核对确认码。":
            "仅限本机 / ADB · 兼容旧版 Bearer 令牌\n"+secret+"\n"):("客户端地址与核对码\n"+peer+"\n\n"+
            (confirm?"请对照客户端显示的 6 位码。确认后允许读取当前工程、需求、日志和截图。":"已核对 · "+(a.operator.remote()?"允许执行":"只读")));
        var panel=ui.box(true,0);
        ui.pad(panel,24,12,24,4);
        var url=ui.label(endpoint,14,MINT,true);
        url.setSingleLine(false);
        panel.addView(url);
        var detail=ui.label(details,15,INK,false);
        detail.setSingleLine(false);detail.setEllipsize(null);
        ui.pad(detail,0,12,0,12);panel.addView(detail);
        var time=ui.label((approval()&&peer==null?"配对":"会话")+"到期 "+until()+" · 后台暂停访问",13,MUTED,false);
        time.setSingleLine(false);
        ui.pad(time,0,0,0,16);panel.addView(time);
        if(peer==null){
            var button=ui.action("复制连接信息",BG,"",v->{
                String data=invitation();
                if(data!=null&&copy(data,true))a.hint("已复制完整连接信息，仅交给可信客户端");
            });
            button.setBackground(ui.touch(MINT,12));
            panel.addView(button,ui.params(-1,48));
            if(nativeMcp){
                var fields=ui.box(false,0);
                fields.addView(ui.action("复制 URL",LILAC,"",v->copy(endpoint,false)),ui.weight(true,1));
                fields.addView(ui.action("复制临时凭证",LILAC,"",v->{
                    if(invitation()!=null)copy(secret,true);
                }),ui.weight(true,1));
                panel.addView(fields,ui.params(-1,44));
            }
            var share=ui.action("系统分享连接信息",LILAC,"",v->{
                String data=invitation();
                if(data!=null)try{a.startActivity(Intent.createChooser(textIntent(data),"仅分享给自己的设备"));}
                catch(RuntimeException e){a.hint("无法打开系统分享");}
            });
            panel.addView(share,ui.params(-1,46));
        }
        var scroll=new ScrollView(a);scroll.addView(panel);
        AlertDialog.Builder dialog=new AlertDialog.Builder(a).setTitle(nativeMcp?(lan?"电脑 MCP":"安卓本机 MCP"):lan?"Wi-Fi 直连":"本机 / ADB")
            .setView(scroll).setNeutralButton("关闭连接",(d,i)->close()).setNegativeButton("收起",null);
        if(confirm)dialog.setPositiveButton("允许读取",(d,i)->{
            if(a.foreground()&&connected()&&peer.equals(local.peer())){
                verified=true;ui.indicator.setText(nativeMcp?R.string.mcp_status:R.string.wifi_status);codex.refreshAccess();a.hint("已授权读取 · 如需编辑请另行允许操作");
            }
        });
        pairing=dialog.show();
    }
    void onPause(){
        codex.onPause();epoch++;
        if(permission!=null)permission.dismiss();
        if(a.operator.remote())a.operator.interrupt("后台已撤回执行授权，配对仍有效");
    }
    void destroy(){resetPage();close();}
    void close(){
        epoch++;main.removeCallbacks(expiry);
        if(a.operator!=null&&a.operator.remote())a.operator.interrupt("外部连接已关闭");
        if(pairing!=null)pairing.dismiss();if(permission!=null)permission.dismiss();
        if(requestEditor!=null){requestEditor.dismiss();requestEditor=null;}
        // A newly paired client must never inherit a previous client's task.
        id=prompt="";
        local.close();secret=null;verified=false;
        if(wifi!=null){wifi.close();wifi=null;LinkService.stop(a);}
        nativeMcp=false;ui.indicator.setOnClickListener(null);ui.debug(false);codex.refreshAccess();
    }
    private void control(String op,JSONObject body,LocalBridge.Reply reply){
        if(!reply.active()){reply.error("会话已撤销");return;}
        if(op.equals("catalog")){reply.json(StudioActions.catalog(true));return;}
        if(!a.foreground()){reply.error("连接保留中，请回到 Studio 前台后重试");return;}
        if(!canRead()){reply.error("请先在 Studio 核对客户端并允许读取");return;}
        if(wifi!=null&&op.equals("import")){reply.error("请先授权并使用 operate 编辑工程");return;}
        if(approval()&&!a.operator.remote()&&op.equals("stop")){
            reply.error("只读连接，请先允许外部 AI 操作");return;
        }
        switch(op){
            case "operate" -> a.operator.external(body.optString("command"),reply);
            case "status" -> reply.json(a.status());
            case "request" -> reply.json(request());
            case "diagnostics" -> reply.json(a.report());
            case "project" -> reply.json(project());
            case "screenshot" -> {
                int started=epoch;
                a.capture(b->{
                    if(!canRead()||started!=epoch||!reply.active()){
                        if(b!=null)b.recycle();
                        reply.error("请回到前台后重新取图");
                    }else if(b==null)reply.error("尚无画面");else reply.png(b);
                });
            }
            case "stop" -> {
                if(permission!=null&&permission.isShowing())permission.cancel();
                a.stopButton();reply.json(a.status());
            }
            case "import" -> {
                if(a.operator.active()){reply.error("外部操作期间请使用 operate");return;}
                try{
                    Project incoming=Project.from(body);
                    if(!incoming.onDevice()){reply.error("仅接受 C++ 工程");return;}
                    if(permission!=null&&permission.isShowing()){reply.error("请先处理上一份导入");return;}
                    permission=new AlertDialog.Builder(a).setTitle("载入 "+incoming.name+"？")
                        .setMessage(String.join(" · ",incoming.files.keySet())+"\n\n请检查源码后手动运行。")
                        .setNegativeButton("取消",null)
                        .setPositiveButton("仅载入",(d,i)->{if(a.foreground()&&local.port()!=0)a.open(incoming);}).show();
                    reply.json(obj("status","pending","message","等待手动导入和运行"));
                }catch(IOException e){reply.error(e.getMessage());}
            }
            default -> reply.error("未知操作");
        }
    }
}
