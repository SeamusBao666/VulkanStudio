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
    void agentOptions(){
        if(connected())advanced();else connect();
    }
    void paste(){
        ClipData clip=a.getSystemService(ClipboardManager.class).getPrimaryClip();
        CharSequence text=clip==null||clip.getItemCount()==0?null:clip.getItemAt(0).getText();
        a.pasteProject(text==null?null:text.toString());
    }
    enum Format {
        ZIP("ZIP","application/zip"),JSON("JSON","application/json"),
        TEXT("纯文本","text/plain"),PHOTO("图文","image/png");
        final String title,mime;
        Format(String title,String mime){this.title=title;this.mime=mime;}
        boolean file(){return this==ZIP||this==JSON;}
        String caption(){return this==JSON?AiPackage.JSON_CAPTION:AiPackage.CAPTION;}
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
        return new Intent(Intent.ACTION_SEND).setType(Format.TEXT.mime).putExtra(Intent.EXTRA_TEXT,text);
    }
    private void choose(Intent send,Format format,AiPackage selection){
        Intent chooser=Intent.createChooser(send,"分享"+format.title);
        chooser.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS,new ComponentName[]{a.getComponentName()});
        try{a.startActivity(chooser);}
        catch(RuntimeException e){
            if(format.file())a.hint("无法打开分享面板，请先保存创作包");
            else offerPackage(selection,"无法分享"+format.title);
        }
    }
    void external(AiPackage selection,Format format,boolean save){
        if(preparing){a.hint("正在打包，请稍候");return;}
        if(!a.foreground()||save&&!format.file())return;
        a.hideKeyboard();
        boolean json=format==Format.JSON,photo=format==Format.PHOTO;
        if(photo&&selection.image()==null){a.hint("请先添加图片");return;}
        String caption;
        try{caption=format.file()?format.caption():selection.copyText();}
        catch(IOException e){a.hint(e.getMessage());return;}
        if(caption==null){offerPackage(selection,"内容过长，未截断或发送");return;}
        if(format==Format.TEXT){choose(textIntent(caption),format,selection);return;}
        preparing=true;
        int id=++exportId;
        boolean onAi=ui.onPage(Page.AI);
        String name=photo?"Vulkan-Studio.png":selection.filename(json);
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
        a.menu("本机智能体",List.of("写下需求","查看或断开连接","清空当前需求"),i->{
            switch(i){
                case 0 -> compose();
                case 1 -> connect();
                case 2 -> {id=prompt="";a.hint("已清空");}
            }
        });
    }
    private void compose(){
        EditText input=new EditText(a);input.setMinLines(3);input.setMaxLines(6);
        input.setTextSize(15);input.setHint("例如，做一个接星星的小游戏，拖动挡板接住星星，每接住一颗得一分。");
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(3000)});input.setText(prompt);
        ui.showEditor(ui.editDialog("写下需求",input,input,"")
            .setNegativeButton("取消",null)
            .setPositiveButton("交给已连接的智能体",(d,i)->{
                String s=input.getText().toString().trim();
                if(s.isEmpty()){a.hint("请先写下需求");return;}
                id=UUID.randomUUID().toString();prompt=s;
                if(local.port()==0)connect();else a.pending("C++17");
            }).create());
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
