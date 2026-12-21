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
    private final CodexPanel codex;
    private String secret,prompt="",id="";
    private AlertDialog pairing,permission;
    Assistant(StudioActivity a,StudioUi ui,Handler h){
        this.a=a;this.ui=ui;local=new LocalBridge(h,this::control);codex=new CodexPanel(a,ui,this);
    }
    boolean busy(){return codex.busy()||ChatGptAuth.authorizing();}
    android.view.View page(boolean repair){return codex.page(repair);}
    void continueProject(){codex.continueProject();}
    void resumePage(){codex.onResume();}
    void resetPage(){exportId++;preparing=false;codex.close();}
    void logChanged(){codex.logChanged();}
    void imagePicked(android.net.Uri uri){codex.imagePicked(uri);}
    boolean connected(){return local.port()!=0;}
    void externalOptions(){
        a.menu("外部 AI",List.of("改用 JSON 创作包…","复制 ZIP 引导语","仅分享工程文件",
            connected()?"管理本机智能体连接":"连接本机智能体…"),i->{
                switch(i){
                    case 0 -> new AlertDialog.Builder(a).setTitle("JSON 创作包")
                        .setMessage("适合不接收 ZIP 的应用。包含需求、规范和已勾选的内容。图片、模型会转为 Base64，文件可能更大。")
                        .setPositiveButton("分享 JSON",(d,j)->codex.export(Output.SHARE_JSON))
                        .setNeutralButton("保存 JSON",(d,j)->codex.export(Output.SAVE_JSON))
                        .setNegativeButton("取消",null).show();
                    case 1 -> {if(copy(AiPackage.CAPTION,false))a.hint("已复制，请与 ZIP 一起发给 AI");}
                    case 2 -> a.share(a.current().copy(),true);
                    case 3 -> {if(connected())advanced();else connect();}
                }
            });
    }
    void paste(){
        ClipData clip=a.getSystemService(ClipboardManager.class).getPrimaryClip();
        CharSequence text=clip==null||clip.getItemCount()==0?null:clip.getItemAt(0).getText();
        a.pasteProject(text==null?null:text.toString());
    }
    enum Output { QUICK, SHARE, SAVE, SHARE_JSON, SAVE_JSON }
    private boolean preparing;
    boolean preparing(){return preparing;}
    private int exportId;

    void brief(boolean includeSource,boolean includeLog){
        external(new AiPackage("",includeSource?a.current().copy():null,includeLog?a.debugText():"",null),Output.QUICK);
    }
    void external(AiPackage selection,Output output){
        if(preparing){a.hint("正在打包，请稍候");return;}
        a.hideKeyboard();
        boolean json=output==Output.SHARE_JSON||output==Output.SAVE_JSON;
        boolean photo=output==Output.QUICK;
        String caption;
        if(output==Output.QUICK){
            try{caption=selection.copyText();}
            catch(IOException e){a.hint(e.getMessage());return;}
            if(caption==null){offerPackage(selection,"内容过长，未截断或复制");return;}
            if(selection.image()==null){
                if(copy(caption,true))a.hint("已复制，请粘贴到外部 AI。返回的文件可分享到 Vulkan Studio");
                else offerPackage(selection,"无法复制全部内容");
                return;
            }
        }else caption=json?AiPackage.JSON_CAPTION:AiPackage.CAPTION;
        preparing=true;
        int id=++exportId;
        boolean onAi=ui.onPage(Page.AI);
        String name=photo?"Vulkan-Studio.png":selection.filename(json);
        String mime=photo?"image/png":json?"application/json":"application/zip";
        if(onAi)codex.preparing(true);
        new Thread(()->{
            try{
                var uri=photo
                    ?ShareProvider.create(a,name,AiScreenshot.png(selection.image()))
                    :ShareProvider.create(a,name,json?selection::writeJson:selection::write);
                a.runOnUiThread(()->{
                    if(id!=exportId)return;
                    preparing=false;
                    if(onAi)codex.preparing(false);
                    if(!a.foreground()||a.isDestroyed()||onAi&&(!ui.onPage(Page.AI)||!codex.externalMode()))return;
                    if(output==Output.SAVE||output==Output.SAVE_JSON){a.savePackage(uri,name,mime);return;}
                    Intent send=ShareProvider.send(uri,name,mime,caption);
                    Intent chooser=Intent.createChooser(send,photo?"分享截图和需求":"分享 AI 创作包");
                    chooser.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS,new ComponentName[]{a.getComponentName()});
                    try{a.startActivity(chooser);}
                    catch(RuntimeException e){
                        if(!photo)a.hint("无法打开分享面板，请先保存创作包");
                        else offerPackage(selection,"无法同时分享截图和文字");
                    }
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
        new AlertDialog.Builder(a).setTitle(reason)
            .setMessage("把需求、开发规范和本次所选内容放进一个 ZIP。若目标应用不接收 ZIP，可先保存，再从对话中添加附件。")
            .setPositiveButton("分享创作包",(d,i)->external(selection,Output.SHARE))
            .setNeutralButton("保存 ZIP",(d,i)->external(selection,Output.SAVE))
            .setNegativeButton("取消",null).show();
    }
    private void advanced(){
        a.menu("本机智能体",List.of("写下需求","查看或断开连接","清空当前需求"),i->{
            switch(i){
                case 0 -> compose();
                case 1 -> connect();
                case 2 -> {id=prompt="";a.hint("已清空");}
            }
        });
    }
    private void compose(){
        LinearLayout panel=ui.box(true,StudioUi.PANEL);
        ui.pad(panel,20,6,20,8);
        EditText input=new EditText(a);input.setMinLines(3);input.setMaxLines(6);
        input.setTextSize(15);input.setHint("例如，做一个接星星的小游戏，拖动挡板接住星星，每接住一颗得一分。");
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(3000)});input.setText(prompt);
        panel.addView(input);
        new AlertDialog.Builder(a).setTitle("写下需求").setView(panel)
            .setNegativeButton("取消",null)
            .setPositiveButton("交给已连接的智能体",(d,i)->{
                String s=input.getText().toString().trim();
                if(s.isEmpty()){a.hint("请先写下需求");return;}
                id=UUID.randomUUID().toString();prompt=s;
                if(local.port()==0)connect();else a.pending("C++17");
            }).show();
    }
    private JSONObject project(){return a.current().json();}
    private JSONObject request(){
        return obj("requestId",id,"prompt",prompt,"mode","cpp","projectName",a.current().name,
            "language","C++17","api",SharePrompt.RULES);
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
        if(local.port()!=0){pair();return;}
        new AlertDialog.Builder(a).setTitle("连接本机智能体？")
            .setMessage("只监听 127.0.0.1。令牌持有者能读取本次需求、工程、诊断和预览，提交待确认的工程。编译与运行需要你手动操作。仅授权可信客户端。退到后台即断开。")
            .setNegativeButton("取消",null).setPositiveButton("开启会话",(d,i)->{
                if(!a.foreground())return;
                try{secret=local.start();ui.debug(true);pair();}
                catch(Exception e){a.hint(e.getMessage());}
            }).show();
    }
    private void pair(){
        pairing=new AlertDialog.Builder(a).setTitle("本机会话")
            .setMessage("http://127.0.0.1:"+local.port()+"/v1/\n\nBearer 令牌\n"+secret+
                "\n\n仅交给受信任的客户端。保持应用在前台。")
            .setNeutralButton("关闭连接",(d,i)->close()).setPositiveButton("复制令牌",(d,i)->copy(secret,true))
            .setNegativeButton("收起",null).show();
    }
    void onPause(){codex.onPause();close();}
    void destroy(){resetPage();close();}
    void close(){
        if(pairing!=null)pairing.dismiss();if(permission!=null)permission.dismiss();
        local.close();secret=null;ui.debug(false);
    }
    private void control(String op,JSONObject body,LocalBridge.Reply reply){
        if(!a.foreground()||!reply.active()){reply.error("会话已撤销");return;}
        switch(op){
            case "status" -> reply.json(a.status());
            case "request" -> reply.json(request());
            case "diagnostics" -> reply.json(a.report());
            case "project" -> reply.json(project());
            case "screenshot" -> a.capture(b->{if(b==null)reply.error("尚无画面");else reply.png(b);});
            case "stop" -> {
                if(permission!=null&&permission.isShowing())permission.cancel();
                a.stopButton();reply.json(a.status());
            }
            case "import" -> {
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
