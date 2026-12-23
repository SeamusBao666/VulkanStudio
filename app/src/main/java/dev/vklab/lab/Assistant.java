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
    private final McpSession session;
    private final LocalBridge local;
    final CodexPanel codex;
    private boolean opening,expiredNotice;
    private String cutoff(){
        return new java.text.SimpleDateFormat("MM-dd HH:mm:ss z",Locale.getDefault()).format(new Date(local.expires()*1000));
    }
    private void showExpiry(){
        if(expiredNotice&&inForeground()){expiredNotice=false;a.hint("MCP 邀请已过期，请重新开启并发送新邀请");}
    }
    private int epoch;
    int grantEpoch(){return epoch;}
    boolean canRead(){return connected()&&a.foreground()&&session.verified;}
    String traffic(){return session.traffic.summary();}
    private final Runnable resetIndicator=this::restoreIndicator;
    private void restoreIndicator(){
        if(session.owner==this&&session.verified&&connected()&&!session.traffic.busy())
            ui.indicator.setText(session.route!=null?R.string.mcp_status:R.string.wifi_status);
    }
    void trafficChanged(){
        if(!connected())return;
        codex.updateTraffic();
        if(session.verified){
            ui.indicator.removeCallbacks(resetIndicator);
            ui.indicator.setText(session.traffic.active());
            if(!session.traffic.busy())ui.indicator.postDelayed(resetIndicator,3500);
        }
    }
    String linkStatus(){
        boolean waiting=local.peer()==null;
        return (session.route==null?"兼容接口":session.route.title)+" · "+
            (waiting?"首次连接截止 "+cutoff():!session.verified?"待核对":a.operator.remote()?"已连接 · 可操作":"已连接 · 只读");
    }
    void paired(){
        if(!connected()){close();return;}
        if(local.peer()==null||session.verified)return;
        AdbInvitation.revoke(session);
        session.secret=null;clearInvitation();
        ui.indicator.setText("待核对");codex.refreshAccess();
        if(a.foreground())pair();
    }
    private AlertDialog pairing,permission,requestEditor;
    Assistant(StudioActivity a,StudioUi ui){
        this.a=a;this.ui=ui;
        session=McpSession.attach(a,this);
        local=session.bridge;
        codex=new CodexPanel(a,ui,this);
    }
    boolean busy(){return codex.busy()||ChatGptAuth.authorizing();}
    android.view.View page(boolean repair){return codex.page(repair);}
    void continueProject(){codex.continueProject();}
    void resumePage(){
        showExpiry();
        if(session.restoring){
            session.restoring=false;
            if(connected()){
                if(!Objects.equals(session.project,a.current().key()))session.verified=false;
                showLink();
                if(local.peer()==null)pair();
            }
        }
        codex.onResume();
        if(session.secret==null)clearInvitation();
        if(connected()||session.secret!=null||session.wifi!=null||session.route!=null||session.verified){paired();codex.refreshAccess();}
    }
    void resetPage(){exportId++;preparing=false;codex.close();}
    void logChanged(){codex.logChanged();}
    void imagePicked(android.net.Uri uri){codex.imagePicked(uri);}
    boolean connected(){return local.port()!=0;}
    void agentOptions(){
        if(opening){a.hint("正在准备连接");return;}
        if(connected()){a.ai();codex.showAccess(true);}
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
    boolean hasRequest(){return !session.prompt.isEmpty();}
    void clearRequest(){
        if(!canRead())return;
        session.requestId=session.prompt="";
        codex.refreshAccess();a.hint("已清空当前需求");
    }
    void changeExecution(boolean revoke){
        if(!canRead()||revoke!=a.operator.remote())return;
        if(revoke)a.operator.interrupt("已撤回执行授权");
        else a.operator.requestExternal();
        codex.refreshAccess();
    }
    void compose(){
        if(!canRead()||requestEditor!=null)return;
        EditText input=new EditText(a);input.setMinLines(3);input.setMaxLines(6);
        input.setTextSize(15);input.setHint("例如，做一个接星星的小游戏，拖动挡板接住星星，每接住一颗得一分。");
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(3000)});input.setText(session.prompt);
        requestEditor=ui.editDialog("写下需求",input,input,"断开连接时清空本次需求。")
            .setNegativeButton("取消",null)
            .setPositiveButton("交给已连接的智能体",(d,i)->{
                if(requestEditor!=d||!canRead()){a.hint("当前连接不可用，需求未发送");return;}
                String s=input.getText().toString().trim();
                if(s.isEmpty()){a.hint("请先写下需求");return;}
                session.requestId=UUID.randomUUID().toString();session.prompt=s;
                codex.refreshAccess();
                a.pending("C++17");
            }).create();
        requestEditor.setOnDismissListener(d->{if(d==requestEditor)requestEditor=null;});
        ui.showPrivateEditor(requestEditor);
    }
    private JSONObject project(){Project p=a.current();return p.needsZip()?p.context(true):p.shareData();}
    private JSONObject request(){
        return obj("requestId",session.requestId,"prompt",session.prompt,"mode","cpp","projectName",a.current().name,
            "language","C++17","api",SharePrompt.DIRECT,"state",a.status());
    }
    // A random marker lets us remove only our own invitation. Never read the user's clipboard text.
    private static final String CLIP_ID="dev.vklab.lab.invitation";
    private ClipData sensitiveClip(String value,String marker){
        var data=ClipData.newPlainText("Vulkan Studio",value);
        var extras=new PersistableBundle();
        extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE,true);
        if(marker!=null)extras.putString(CLIP_ID,marker);
        data.getDescription().setExtras(extras);
        return data;
    }
    private boolean copyInvitation(String text){
        String marker=UUID.randomUUID().toString();
        try{
            a.getSystemService(ClipboardManager.class).setPrimaryClip(sensitiveClip(text,marker));
            session.copiedId=marker;
            return true;
        }catch(RuntimeException e){a.hint("无法复制连接信息");return false;}
    }
    void windowFocused(){if(session.secret==null)clearInvitation();}
    private void clearInvitation(){
        if(session.copiedId==null||!a.foreground())return;
        try{
            var manager=a.getSystemService(ClipboardManager.class);
            var description=manager.getPrimaryClipDescription();
            if(description==null)return; // Clipboard access can be deferred until the window has focus.
            var extras=description.getExtras();
            if(extras!=null&&session.copiedId.equals(extras.getString(CLIP_ID)))manager.clearPrimaryClip();
            session.copiedId=null;
        }catch(RuntimeException ignored){}
    }
    private Intent shareInvitation(String text){
        var intent=textIntent(text);
        intent.setClipData(sensitiveClip(text,null));
        return Intent.createChooser(intent,"含一次性凭证，仅分享给自己的设备")
            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS,new ComponentName[]{a.getComponentName()});
    }
    boolean copy(String s,boolean sensitive){
        if(s==null||s.length()>AiPackage.COPY_LIMIT){a.hint("内容过长，请用「分享」发送工程文件");return false;}
        ClipData clip=sensitive?sensitiveClip(s,null):ClipData.newPlainText("Vulkan Studio",s);
        try{a.getSystemService(ClipboardManager.class).setPrimaryClip(clip);return true;}
        catch(RuntimeException e){a.hint("无法写入剪贴板，请用「分享」发送工程文件");return false;}
    }
    void startMcp(McpRoute target){
        if(opening||connected())return;
        new AlertDialog.Builder(a).setTitle(target.title)
            .setMessage(target.guide+"\n\n邀请生成后 10 分钟内仅可配对一次。复制、分享或切换应用不会续期。连上后不限时，空闲保持连接。断开后需重新分享。核对时可选「允许读取并操作」或「仅读取」。")
            .setNegativeButton("取消",null)
            .setPositiveButton("开启 MCP",(d,i)->start(target.lan,target)).show();
    }
    private void start(boolean lan,McpRoute target){
        if(android.os.Build.VERSION.SDK_INT>=36)StudioFunctions.revoke();
        if(!a.foreground()||opening||connected()||a.operator.active()||busy())return;
        if(session.wifi!=null||session.secret!=null||session.route!=null)close();
        if(!lan){launch(null,target);return;}
        opening=true;
        int started=epoch;
        WifiLink.prepare(a.getApplicationContext(),link->{
            opening=false;
            if(started!=epoch||!inForeground()||a.operator.active()||busy()){
                if(link!=null)link.close();
                return;
            }
            if(link==null){a.hint("请连接有私有 IPv4 地址的 Wi-Fi，并检查系统密钥库");return;}
            launch(link,target);
        });
    }
    private void launch(WifiLink link,McpRoute target){
        epoch++;
        try{
            session.start(link,target);
            showLink();
            pair();
        }catch(Exception e){close();a.hint("无法开启会话，请检查网络及前台服务权限");}
    }
    private void showLink(){
        ui.debug(true);
        if(session.verified)ui.indicator.setText(session.route!=null?R.string.mcp_status:R.string.wifi_status);
        else ui.indicator.setText(local.peer()==null?"待配对":"待核对");
        ui.indicator.setOnClickListener(v->agentOptions());
        codex.refreshAccess();
    }
    private String endpoint(){
        return (session.wifi==null?"http://127.0.0.1":"https://"+session.wifi.address.getHostAddress())+":"+local.port()+(session.route!=null?"/mcp":"/v1/");
    }
    String adbInvitation(){
        return session.route==McpRoute.ADB&&a.foreground()?invitation():null;
    }
    private String invitation(){
        if(!connected()||session.secret==null||local.peer()!=null)return null;
        if(session.route!=null)return obj("route",session.route.id,"transport","streamable-http","url",endpoint()+"/"+local.pairId(),
            "expires",local.expires(),"sha256",session.wifi==null?null:session.wifi.fingerprint,"certificateDer",session.wifi==null?null:session.wifi.certificateDer,
            "guide","首次连接截止 "+cutoff()+"。"+session.route.instructions(local.port())).toString().replace("\\/","/");
        return "VKS1 "+obj("mode",session.wifi==null?"loopback-pair":"wifi-tls","host",session.wifi==null?"127.0.0.1":session.wifi.address.getHostAddress(),
            "port",local.port(),"expires",local.expires(),"key",session.secret,"sha256",session.wifi==null?"":session.wifi.fingerprint,
            "guide",session.wifi==null?"仅手机本机或 ADB。python tools/studio_agent.py --pair session，粘贴整行。电脑使用 ADB 时加 --serial 设备序列号":
            "同一 Wi-Fi，运行 python tools/studio_agent.py --pair session，粘贴整行后在手机核对。请勿转发");
    }
    void pair(){
        if(!a.foreground()||!connected())return;
        if(pairing!=null)pairing.dismiss();
        boolean lan=session.wifi!=null;
        String peer=local.peer();
        boolean confirm=peer!=null&&!session.verified;
        if(confirm&&session.route!=null){
            confirmClient(peer);
            return;
        }
        String endpoint=endpoint();
        String details=peer==null?(session.route!=null?session.route.guide:
            "旧版 VKS1 邀请，仅用于兼容工具。核对六位码后才能读取。"):("客户端地址与核对码\n"+peer+"\n\n"+
            (confirm?"请对照客户端显示的 6 位码。确认后允许读取当前工程、需求、日志和截图。":"已核对 · "+(a.operator.remote()?"允许执行":"只读")));
        var panel=ui.box(true,0);
        ui.pad(panel,24,12,24,4);
        var url=ui.label(session.route==null?endpoint:"监听地址 · "+endpoint.substring(0,endpoint.length()-4),14,MINT,true);
        url.setSingleLine(false);
        panel.addView(url);
        var detail=ui.label(details,15,INK,false);
        detail.setSingleLine(false);detail.setEllipsize(null);
        ui.pad(detail,0,12,0,12);panel.addView(detail);
        var time=ui.label(peer==null?"首次连接截止 "+cutoff()+" · 仅限配对一次\n含地址与一次性凭证，仅发给自己的可信设备。接收应用可能留存副本。":
            "切到后台保留连接，暂停工程访问\n断开后原邀请失效，重连需新邀请。",13,MUTED,false);
        time.setSingleLine(false);
        ui.pad(time,0,0,0,16);panel.addView(time);
        if(peer==null){
            var share=ui.action("分享连接信息",BG,"share",v->{
                String data=invitation();
                if(data!=null)try{a.startActivity(shareInvitation(data));}
                catch(RuntimeException e){a.hint("无法打开系统分享");}
            });
            share.setBackground(ui.touch(MINT,12));
            panel.addView(share,ui.params(-1,48));
            var copy=ui.action("复制连接信息",MINT,"",v->{
                String data=invitation();
                if(data!=null&&copyInvitation(data))a.hint("已复制完整邀请，请粘贴到可信客户端的连接设置");
            });
            panel.addView(copy,ui.params(-1,46));
        }
        var scroll=new ScrollView(a);scroll.addView(panel);
        AlertDialog.Builder dialog=new AlertDialog.Builder(a).setTitle(session.route!=null?session.route.title:lan?"旧版 Wi-Fi":"旧版本机 / ADB")
            .setView(scroll).setNeutralButton("关闭连接",(d,i)->close()).setNegativeButton("收起",null);
        if(confirm)dialog.setPositiveButton("允许读取",(d,i)->{
            if(pairing==d&&inForeground()&&connected()&&peer.equals(local.peer())){
                clearInvitation();
                session.verified=true;ui.indicator.setText(session.route!=null?R.string.mcp_status:R.string.wifi_status);codex.refreshAccess();a.hint("已授权读取 · 如需编辑请另行允许操作");
            }
        });
        pairing=dialog.create();
        pairing.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        pairing.show();
        if(confirm)pairing.getWindow().getDecorView().post(this::windowFocused);
    }
    private void confirmClient(String peer){
        int opened=epoch;
        Approval mode=a.approvalMode();
        Project project=a.current().copy();
        var panel=ui.box(true,0);ui.pad(panel,22,10,22,6);
        var code=ui.label(peer,18,MINT,true);
        code.setSingleLine(false);code.setEllipsize(null);panel.addView(code);
        var detail=ui.label("请核对客户端的 6 位码。两种授权都可读取「"+project.name+"」的源码、需求、日志和截图。"+
            "\n\n允许操作后，客户端可连续发出指令。\n本轮限制 · "+new AgentLimits(a).summary(true)+"。\n"+OperatorPanel.scope(mode)+
            "\n切到后台保留连接，暂停读取并撤回执行权限。",14,INK,false);
        detail.setSingleLine(false);detail.setEllipsize(null);ui.pad(detail,0,10,0,8);panel.addView(detail);
        var warning=ui.label(OperatorPanel.WARNING,13,0xffffbb94,false);
        warning.setSingleLine(false);warning.setEllipsize(null);panel.addView(warning);
        var library=OperatorPanel.library(a,panel);
        var scroll=new ScrollView(a);scroll.addView(panel);
        DialogInterface.OnClickListener accept=(d,button)->{
            if(pairing!=d||!pairing.isShowing()||!inForeground()||session.owner!=this||!connected()||
                !peer.equals(local.peer())||session.verified)return;
            if(opened!=epoch||mode!=a.approvalMode()||!a.unchanged(project)){
                a.hint("工程或权限已变化，请重新核对");pair();return;
            }
            boolean execute=button==AlertDialog.BUTTON_POSITIVE;
            session.verified=true;
            if(execute&&!a.operator.startExternal(new StudioOperator.Grant(library.isChecked(),mode==Approval.MANUAL))){
                session.verified=false;pair();return;
            }
            clearInvitation();ui.indicator.setText(R.string.mcp_status);
            if(!execute)agentOptions();
            codex.refreshAccess();
        };
        pairing=new AlertDialog.Builder(a).setTitle(session.route.title+" · 核对连接")
            .setView(scroll).setNeutralButton("关闭连接",(d,i)->{if(pairing==d)close();})
            .setNegativeButton("仅读取",accept).setPositiveButton("允许读取并操作",accept).create();
        pairing.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        pairing.show();
        for(int id:new int[]{AlertDialog.BUTTON_NEGATIVE,AlertDialog.BUTTON_POSITIVE})
            pairing.getButton(id).setFilterTouchesWhenObscured(true);
        pairing.getWindow().getDecorView().post(this::windowFocused);
    }
    void onPause(){
        codex.onPause();epoch++;
        if(permission!=null){permission.dismiss();permission=null;}
        if(a.operator.remote())a.operator.interrupt(session.waitMessage());
    }
    void destroy(){
        resetPage();
        if(a.isFinishing()||!connected()){close();return;}
        // Only the transport survives an Android UI recreation, never a View or a write grant.
        session.project=a.current().key();
        session.owner=null;
        dismissLinkDialogs();
    }
    private void dismissLinkDialogs(){
        if(pairing!=null){pairing.dismiss();pairing=null;}
        if(permission!=null){permission.dismiss();permission=null;}
        if(requestEditor!=null){requestEditor.dismiss();requestEditor=null;}
    }
    void close(){
        epoch++;
        if(a.operator!=null&&a.operator.remote())a.operator.interrupt("外部连接已关闭");
        dismissLinkDialogs();
        if(session.owner!=this)return;
        expiredNotice|=local.expired();
        ui.indicator.removeCallbacks(resetIndicator);
        session.stop();showExpiry();
        clearInvitation();
        ui.indicator.setOnClickListener(null);ui.debug(false);codex.refreshAccess();
    }
    boolean inForeground(){return a.foreground()&&!a.isFinishing()&&!a.isDestroyed();}
    boolean executing(){return a.operator.remote();}
    void control(String op,JSONObject body,LocalBridge.Reply reply){
        if(!reply.active()){reply.error("会话已撤销");return;}
        if(!inForeground()){reply.error(session.waitMessage());return;}
        if(!canRead()){reply.error("请先在 Studio 核对客户端并允许读取");return;}
        if(session.wifi!=null&&op.equals("import")){reply.error("请先授权并使用 operate 编辑工程");return;}
        if(!a.operator.remote()&&op.equals("stop")){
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
                    Project approved=a.current().copy();
                    permission=new AlertDialog.Builder(a).setTitle("载入 "+incoming.name+"？")
                        .setMessage(String.join(" · ",incoming.files.keySet())+"\n\n"+(a.atRisk()?a.draftNotice()+"\n":"")+"请检查源码后手动运行。")
                        .setNegativeButton("取消",null)
                        .setPositiveButton("仅载入",(d,i)->{if(permission==d&&canRead()&&a.unchanged(approved))a.open(incoming);else a.hint("工程已变化，未载入");}).show();
                    reply.json(obj("status","pending","message","等待手动导入和运行"));
                }catch(IOException e){reply.error(e.getMessage());}
            }
            default -> reply.error("未知操作");
        }
    }
}
