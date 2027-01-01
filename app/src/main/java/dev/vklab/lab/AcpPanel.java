package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.*;
import android.view.WindowManager;
import java.io.IOException;
import java.util.*;

/** One foreground user pairing. No API key, saved login, account history, or automatic reconnect. */
final class AcpPanel implements AutoCloseable {
    private final StudioActivity a;
    private final Runnable changed;
    private AlertDialog dialog;
    private AcpLink link;
    boolean selected;
    private String initial="";
    AcpPanel(StudioActivity editor,Runnable refresh){a=editor;changed=refresh;}
    boolean ready(){return link!=null&&link.ready();}
    String label(){
        if(!ready())return modelChanged()?"型号已变更，请重连":"连接官方 CLI";
        return link.chosen.isEmpty()?"CLI 默认（未声明型号）":link.chosen;
    }
    private boolean modelChanged(){return link!=null&&link.client!=null&&link.client.modelChanged();}
    AcpDriver task(){return new AcpDriver(link);}
    boolean acceptsImages(){return ready()&&link.client.supportsImages();}
    private boolean allowed(){
        return a.foreground()&&!a.isDestroyed()&&!a.controls.clicking()&&!a.operator.active()&&BuildConfig.CLI_RUNTIME;
    }
    private void present(AlertDialog.Builder builder){
        dialog=builder.create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
        a.controls.protect(dialog.getWindow().getDecorView());
    }
    void show(){
        if(!allowed())return;
        if(ready()){
            var ids=new ArrayList<String>();
            ids.add(initial);
            for(var id:link.session.models())if(!ids.contains(id))ids.add(id);
            String[] labels=ids.toArray(new String[0]);
            labels[0]=initial.isEmpty()?"CLI 默认（未声明型号）":"默认 · "+initial;
            var active=link;
            present(new AlertDialog.Builder(a).setTitle("Antigravity · ACP 1.6.7")
                .setSingleChoiceItems(labels,ids.indexOf(link.chosen),(d,i)->{
                    if(allowed()&&active==link&&ready()){link.chosen=ids.get(i);d.dismiss();changed.run();}
                }).setNegativeButton("关闭",null)
                .setNeutralButton("断开连接",(d,i)->{if(allowed()){close();changed.run();}}));
            return;
        }
        present(new AlertDialog.Builder(a).setTitle(modelChanged()?"型号或配置已变更，任务已停止":"连接 Antigravity")
            .setMessage("在本机 Termux 的 Bash 中使用 Google 官方 Android ARM64 agy 1.6.7。首次先复制登录命令，在终端执行并由本人授权。登录完成后回到这里，复制连接命令并在终端输入一次性配对码。\n\n仅连接你信任的终端。CLI 使用独立目录，可能保留会话。任务和选中的内容会发送给 Google。编辑器不接收登录凭据。\n\n原厂权限独立生效。若工具被拦截，请本人在 CLI 的权限设置核对 vf 服务器。编辑器不会代批终端操作。")
            .setNegativeButton("取消",null)
            .setNeutralButton("复制登录命令",(d,i)->{if(allowed())copy(AcpLink.LOGIN);})
            .setPositiveButton("复制连接命令",(d,i)->{if(allowed())pair();}));
    }
    private void copy(String text){
        a.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("VicoFun ACP",text));
    }
    private void pair(){
        final AcpLink candidate;
        try{candidate=new AcpLink();}catch(IOException e){a.hint("无法建立本机连接");return;}
        link=candidate;
        candidate.disconnected=()->a.runOnUiThread(()->{
            if(link==candidate&&!a.isDestroyed()&&selected)changed.run();
        });
        copy(candidate.command(a));
        present(new AlertDialog.Builder(a).setTitle("配对码 · "+candidate.pin)
            .setMessage("请在两分钟内将命令粘贴到本机 Bash，并在终端输入上面的数字。不要转发配对码。")
            .setNegativeButton("取消",(d,i)->candidate.close()).setOnCancelListener(d->candidate.close()));
        var waiting=dialog;
        new Thread(()->{
            try{candidate.connect();}
            catch(Exception e){
                candidate.close();
                String message=e instanceof AcpClient.RpcError error&&error.code==-32000?
                    "官方 CLI 要求授权。请先在终端完成登录。":"连接失败或超时。请检查终端中的版本、沙盒和登录状态。";
                a.runOnUiThread(()->{if(link==candidate&&waiting.isShowing()){waiting.dismiss();a.hint(message);changed.run();}});
                return;
            }
            a.runOnUiThread(()->{
                if(link!=candidate||a.isDestroyed()||!waiting.isShowing()){candidate.close();return;}
                waiting.dismiss();
                initial=candidate.chosen;
                changed.run();
            });
        },"ACP-Pair").start();
    }
    public void close(){
        if(dialog!=null)dialog.dismiss();
        var last=link;
        link=null;dialog=null;selected=false;initial="";
        if(last!=null)last.close();
    }
}
