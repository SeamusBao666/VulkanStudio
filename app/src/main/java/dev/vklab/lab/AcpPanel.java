package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.*;
import android.net.Uri;
import android.os.PersistableBundle;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.net.SocketTimeoutException;
import java.util.*;
import static dev.vklab.lab.StudioUi.*;
import static dev.vklab.lab.TermuxPackage.State.*;

/** User-owned Termux handoff. Package metadata is observable, private CLI state is not. */
final class AcpPanel implements AutoCloseable {
    static class Platform {
        TermuxPackage.Status inspect(StudioActivity a){return TermuxPackage.inspect(a);}
        void copy(StudioActivity a,String text){
            var clip=ClipData.newPlainText("VicoFun ACP",text);
            var extras=new PersistableBundle();
            extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE,true);
            clip.getDescription().setExtras(extras);
            a.getSystemService(ClipboardManager.class).setPrimaryClip(clip);
        }
        ComponentName launcher(StudioActivity a){
            var launch=a.getPackageManager().getLaunchIntentForPackage(TermuxPackage.NAME);
            return launch==null?null:launch.getComponent();
        }
        void open(StudioActivity a,Intent intent){a.startActivity(intent);}
    }
    private final Platform platform=new Platform();
    private final StudioActivity a;
    private final StudioUi ui;
    private final Runnable changed;
    private AlertDialog dialog;
    private AcpLink link;
    private TermuxPackage.Status bound;
    private AcpLink.Phase phase;
    private String notice="";
    private boolean login,previous,resumeWizard;
    boolean selected;

    AcpPanel(StudioActivity editor,StudioUi ui,Runnable refresh){
        a=editor;this.ui=ui;changed=refresh;
        if(BuildConfig.CLI_RUNTIME&&!BuildConfig.PLAY){
            var prefs=a.getSharedPreferences("agent_driver",0);
            previous=prefs.getBoolean("agy_paired",false);
            selected=prefs.getBoolean("agy_selected",false)&&!prefs.getBoolean("chat",false);
            if(selected)notice="应用已重启。请重新复制命令，已有安装将再次核对。未恢复旧任务或配对码。";
        }
    }
    // Preserve only the user's explicit driver preference. Neither a PIN,
    // a session ID, an account nor an authorization survives a restart.
    void select(){
        selected=true;
        a.getSharedPreferences("agent_driver",0).edit().putBoolean("agy_selected",true).putBoolean("chat",false).apply();
    }
    void deselect(){
        close();
        a.getSharedPreferences("agent_driver",0).edit().remove("agy_selected").apply();
    }
    void resetPage(){
        if(!ready()){
            if(phase!=null)notice="界面已重建，旧配对已失效。请复制新命令重新连接。";
            dismiss();release();
        }
    }
    boolean ready(){return link!=null&&link.ready();}
    String label(){
        if(ready())return link.chosen.isEmpty()?"CLI 默认（未声明型号）":link.chosen;
        if(phase!=null)return "正在连接";
        return notice.isEmpty()?"连接官方 CLI":"检查连接";
    }
    AcpDriver task(){return new AcpDriver(link);}
    boolean acceptsImages(){return ready()&&link.client.supportsImages();}
    boolean current(){
        if(!ready())return false;
        if(bound!=null&&bound.equals(platform.inspect(a)))return true;
        invalidate();return false;
    }
    private boolean allowed(){
        return BuildConfig.CLI_RUNTIME&&!BuildConfig.PLAY&&selected&&a.foreground()&&
            !a.isDestroyed()&&!a.isFinishing()&&!a.controls.clicking()&&!a.operator.active();
    }
    private void dismiss(){
        var old=dialog;dialog=null;
        if(old!=null)old.dismiss();
    }
    private void release(){
        var old=link;link=null;bound=null;phase=null;resumeWizard=false;
        if(old!=null)old.close();
    }
    private void invalidate(){
        release();dismiss();notice="Termux 已更改，请重新检查安装和连接。";changed.run();
    }
    void onResume(){
        if(!selected||!BuildConfig.CLI_RUNTIME||BuildConfig.PLAY)return;
        boolean visible=dialog!=null&&dialog.isShowing();
        if(bound!=null&&!bound.equals(platform.inspect(a)))invalidate();
        if(link!=null&&phase!=null)phase=link.stage;
        if((visible||phase!=null||resumeWizard)&&allowed()){resumeWizard=false;show();}
    }
    private void present(AlertDialog.Builder builder){
        dismiss();
        var now=StudioUi.privateDialog(builder);
        dialog=now;
        now.setCanceledOnTouchOutside(false);
        now.setOnDismissListener(d->{if(dialog==d)dialog=null;});
        now.show();
        a.controls.protect(now.getWindow().getDecorView());
    }
    void show(){
        if(!allowed())return;
        if(current()){
            var ids=new ArrayList<String>();
            var initial=link.initialModel;
            ids.add(initial);
            for(var id:link.session.models())if(!ids.contains(id))ids.add(id);
            String[] labels=ids.toArray(new String[0]);
            labels[0]=initial.isEmpty()?"CLI 默认（未声明型号）":"默认 · "+initial;
            var active=link;
            present(new AlertDialog.Builder(a).setTitle("Antigravity · 已连接 "+AgySetup.VERSION)
                .setSingleChoiceItems(labels,ids.indexOf(link.chosen),(d,i)->{
                    if(allowed()&&d==dialog&&active==link&&current()){
                        link.chosen=ids.get(i);d.dismiss();changed.run();
                    }
                }).setNegativeButton("关闭",null)
                .setNeutralButton("断开连接",(d,i)->{
                    if(allowed()&&active==link){release();notice="已断开，终端登录仍由本人管理。";changed.run();}
                }));
            return;
        }
        wizard(platform.inspect(a));
    }
    private TextView line(LinearLayout box,String body,int size,int color,boolean bold){
        var text=ui.label(body,size,color,bold);
        text.setSingleLine(false);text.setEllipsize(null);text.setLineSpacing(ui.dp(2),1);
        var params=ui.params(-1,-2);params.bottomMargin=ui.dp(8);
        box.addView(text,params);return text;
    }
    private void action(LinearLayout box,String tag,String title,boolean primary,Runnable task){
        var button=ui.action(title,primary?0xff082c2a:INK,"",v->{
            if(allowed()&&dialog!=null&&dialog.isShowing()&&v.isAttachedToWindow()&&
                v.getRootView()==dialog.getWindow().getDecorView())task.run();
        });
        button.setTag(tag);button.setTextSize(15);button.setSingleLine(false);button.setFilterTouchesWhenObscured(true);
        button.setBackground(ui.touch(primary?MINT:LINE,12));
        button.setMinimumHeight(ui.dp(46));ui.pad(button,9,9,9,9);
        var params=ui.params(-1,-2);params.topMargin=ui.dp(7);box.addView(button,params);
    }
    private void wizard(TermuxPackage.Status status){
        var box=ui.box(true,PANEL);ui.pad(box,20,20,20,14);
        var scroll=new ScrollView(a);scroll.addView(box);
        var builder=new AlertDialog.Builder(a).setView(scroll);
        var pending=link;
        boolean pairing=pending!=null&&phase!=null;
        line(box,"Antigravity",21,INK,true);
        if(!notice.isEmpty())line(box,notice,14,0xffffc481,true);
        if(status.state()==READY){
            line(box,"✓  Termux  "+status.version()+"  ·  F-Droid 签名",14,MINT,true);
            if(pairing){
                boolean pin=phase==AcpLink.Phase.PIN;
                if(pin){
                    line(box,"命令已复制  ·  2 分钟内输入配对码",14,INK,false);
                    var code=line(box,pending.pin.substring(0,5)+"  "+pending.pin.substring(5),27,MINT,true);
                    code.setGravity(Gravity.CENTER);code.setFontFeatureSettings("tnum");
                    line(box,"打开 Termux，等初始化完成。长按粘贴，按回车，再输入上方 10 位数字，不含空格。输入时不会显示数字。",14,INK,false);
                    line(box,"终端询问下载时，输入 y 再回车同意，直接回车拒绝。若终端在等应用响应，先回到这里再切回 Termux。勿分享配对码。",13,MUTED,false);
                    action(box,"launch","打开 Termux",true,()->launch(status));
                    action(box,"copy","重新复制命令",false,()->copy(pending));
                    details(box,pending.command(a,login));
                }else{
                    line(box,progress(),16,INK,true);
                    line(box,"请保持终端会话开启。取消将关闭本机连接，已开始的下载或 Google 登录可在终端按 Ctrl+C 停止。",13,MUTED,false);
                    action(box,"launch","返回 Termux",true,()->launch(status));
                }
                action(box,"cancel","取消连接",false,()->cancel(pending));
                builder.setOnCancelListener(d->{if(dialog==d)cancel(pending);});
            }else{
                line(box,"待检查  ·  Google 官方 CLI "+AgySetup.VERSION,16,INK,true);
                line(box,"在 Termux 粘贴一条命令即可检查。已有匹配版本会直接复用。缺少或版本不符时，由你确认从 Google 下载约 90 MB，原安装保留。",14,INK,false);
                line(box,"首次使用请在终端完成 Google 登录。任务和选中内容会发给 Google，额度和费用取决于本人账号。",13,MUTED,false);
                if(previous)action(box,"connect","直接连接",true,()->pair(status,false));
                action(box,"login",previous?"重新登录并连接":"首次登录并连接",!previous,()->pair(status,true));
                if(!previous)action(box,"connect","已登录，直接连接",false,()->pair(status,false));
                line(box,"\n点击后复制命令并显示配对码。使用独立目录 ~/.vf-acp，原厂工作区信任和工具权限仍需本人决定。",12,MUTED,false);
            }
        }else{
            line(box,problem(status.state()),15,INK,false);
            if(status.state()==MISSING){
                line(box,"在 F-Droid 的 Termux 页面找到最新适用的 APK。按 Android 提示亲自确认安装，然后回到这里。无需安装 F-Droid 客户端。",14,MUTED,false);
                action(box,"store","前往 F-Droid",true,()->{
                    if(!status.equals(platform.inspect(a))){show();return;}
                    open(new Intent(Intent.ACTION_VIEW,Uri.parse(TermuxPackage.STORE)).addCategory(Intent.CATEGORY_BROWSABLE));
                });
            }else if(status.state()==DISABLED){
                action(box,"settings","打开应用设置",true,()->open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:"+TermuxPackage.NAME))));
            }
            if(status.state()!=UNSUPPORTED)action(box,"recheck","重新检查",false,()->{notice="";show();});
        }
        if(!pairing)action(box,"close","关闭",false,this::dismiss);
        present(builder);
    }
    private void details(LinearLayout box,String text){
        var view=line(box,text,11,MUTED,false);view.setVisibility(View.GONE);
        action(box,"details","查看或收起命令",false,()->view.setVisibility(view.isShown()?View.GONE:View.VISIBLE));
    }
    private String problem(TermuxPackage.State state){
        return switch(state){
            case MISSING -> "先安装 Termux。只有 Antigravity 需要它。";
            case DISABLED -> "Termux 已停用、暂停或没有可启动的入口，请先在系统中检查。";
            case GITHUB -> "已装 Termux 使用公开的 GitHub 测试签名，无法验证发布者。请保留原数据，不要直接覆盖安装。此向导只连接 F-Droid 签名版。";
            case PLAY -> "已装的是独立的 Google Play 版本。此向导只验证 F-Droid 版本，不会覆盖或更换现有渠道。";
            case CONFLICT -> "Termux 和共享身份的插件签名不一致。请先核对各插件的安装来源并备份数据，不要直接覆盖。";
            case UNSUPPORTED -> "此版 Google CLI 需要 Android ARM64。";
            default -> "未能核验 Termux 的 F-Droid 签名，已停止连接。请核对安装来源，保留原数据。";
        };
    }
    private void open(Intent intent){
        try{platform.open(a,intent);}
        catch(RuntimeException unavailable){notice="无法打开。请在本机访问 "+TermuxPackage.STORE+" 或手动打开已有应用。";show();}
    }
    private void launch(TermuxPackage.Status status){
        // Launcher filters need not include CATEGORY_DEFAULT. Use the explicit,
        // package-manager-resolved component, with no extras or command intent.
        ComponentName entry;
        try{entry=platform.launcher(a);}catch(RuntimeException unavailable){entry=null;}
        if(entry==null||!TermuxPackage.NAME.equals(entry.getPackageName())||
            !status.equals(bound)||!status.equals(platform.inspect(a))){invalidate();show();return;}
        open(Intent.makeMainActivity(entry).setPackage(TermuxPackage.NAME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }
    private void cancel(AcpLink candidate){
        if(link!=candidate)return;
        release();notice="已取消连接，原配对码失效。";changed.run();show();
    }
    private boolean copy(AcpLink candidate){
        if(candidate!=link||bound==null||!bound.equals(platform.inspect(a))){invalidate();show();return false;}
        try{platform.copy(a,candidate.command(a,login));return true;}
        catch(RuntimeException error){release();notice="复制失败，请检查剪贴板权限后重试。";show();return false;}
    }
    private String progress(){
        return switch(phase){
            case MISSING -> "已配对，等待 Termux 确认下载。若已输入 y 和回车，请切回终端查看进度。";
            case OTHER -> "已有版本不匹配，等待 Termux 确认并行安装。原文件会保留。";
            case DOWNLOAD -> "已同意安装，正在复查本机缓存。缺少时从 Google 下载并验证，具体进度见 Termux。";
            case FOUND -> "正在核对已装的官方 CLI。";
            case VERIFIED -> "✓  官方版本和摘要已核对。";
            case LOGIN -> "请在 Termux 按提示完成 Google 登录，然后回到这里。";
            default -> "正在连接官方 CLI 并读取可用型号。";
        };
    }
    private String lastStep(){
        return switch(phase){
            case PIN -> "配对与终端检查";
            case MISSING,OTHER -> "等待安装确认";
            case DOWNLOAD -> "下载与校验";
            case FOUND,VERIFIED -> "已装版本检查";
            case LOGIN -> "Google 登录";
            case START -> "启动原厂 CLI";
        };
    }
    private String error(Exception e){
        if(e instanceof AcpClient.RpcError rpc&&rpc.code==-32000){
            previous=false;return "需要 Google 授权。请选择登录并连接，按终端提示完成登录。";
        }
        if(e instanceof SocketTimeoutException)return phase==AcpLink.Phase.PIN?"配对码已过期，请重新连接。":"等待超时（"+lastStep()+"）。请检查终端和网络，使用新命令重试。";
        if(e instanceof AcpLink.SetupError issue)return switch(issue.reason){
            case "PIN" -> "配对码不正确，已作废。请使用新命令和新配对码。";
            case "LINK","ACK","WAIT" -> "终端未收到有效响应（"+lastStep()+"）。请在两个应用间切换确认状态，然后重新连接。";
            case "INPUT" -> "等待下载确认超时。请重新连接，按提示输入 y 再回车。";
            case "INTERRUPTED" -> "终端操作已中断（"+lastStep()+"）。需要继续时请重新连接。";
            case "SETUP" -> "终端操作失败（"+lastStep()+"）。请核对 Termux 中的步骤和错误，再重新连接。";
            case "ABI" -> "终端环境不是 Android ARM64。";
            case "HOME" -> "无法安全使用 ~/.vf-acp，请检查目录和权限。";
            case "CACHE" -> "专用目录里的 agy 文件未通过验证。请先备份并移走该文件，原文件不会被覆盖。";
            case "TOOLS" -> "Termux 工具不全。请在终端检查 curl、tar、gzip 和 coreutils。";
            case "DECLINED" -> "未同意下载，已取消。";
            case "MODE" -> "未能在 Termux 专用目录设置执行权限，请检查终端提示。";
            case "STORAGE" -> "无法写入专用目录。请检查可用空间和目录权限。";
            case "NETWORK" -> "Google 下载失败。请检查网络和存储空间，稍后重试。";
            case "ARCHIVE","BINARY","VERSION" -> "官方版本或摘要不匹配，已停止。请核对 1.6.7 和终端提示。";
            case "LOGIN" -> "Google 登录未完成。请在终端核对账号授权。";
            default -> "连接步骤不匹配，请复制新命令。";
        };
        return "连接已中断（"+lastStep()+"）。请检查 Termux 中的最后提示，重新复制命令。已有安装会复查，任务不会自动重发。";
    }
    private void pair(TermuxPackage.Status status,boolean signIn){
        if(status.state()!=READY||!status.equals(platform.inspect(a))){show();return;}
        release();notice="";
        final AcpLink candidate;
        try{candidate=new AcpLink();}catch(IOException e){notice="无法打开本机连接，稍后重试。";show();return;}
        link=candidate;bound=status;login=signIn;phase=AcpLink.Phase.PIN;
        candidate.disconnected=()->a.runOnUiThread(()->{
            if(link!=candidate||phase!=null||a.isDestroyed())return;
            notice=candidate.client!=null&&candidate.client.modelChanged()?"型号或配置已变更，任务已停止。请重连核对。":
                "连接已断开。请重新连接，未自动重发。";
            boolean visible=dialog!=null&&dialog.isShowing();
            release();dismiss();changed.run();if(visible)show();
        });
        if(!copy(candidate))return;
        show();changed.run();
        new Thread(()->{
            try{
                candidate.connect(signIn,next->a.runOnUiThread(()->{
                    if(link==candidate&&phase!=null&&!candidate.closed){phase=candidate.stage;if(allowed())show();}
                }));
                if(!candidate.ready())throw new EOFException();
            }catch(Exception failure){
                candidate.close();
                a.runOnUiThread(()->{
                    if(link==candidate&&!a.isDestroyed()){
                        phase=candidate.stage;
                        notice=error(failure);release();changed.run();
                        if(allowed())show();else resumeWizard=true;
                    }
                });
                return;
            }
            a.runOnUiThread(()->{
                if(link!=candidate||a.isDestroyed()||!selected){candidate.close();return;}
                if(!current()){if(link==candidate)cancel(candidate);return;}
                dismiss();phase=null;previous=true;notice="";
                a.getSharedPreferences("agent_driver",0).edit().putBoolean("agy_paired",true).apply();
                changed.run();
                if(a.foreground())a.hint("Antigravity 已连接 · "+label());
            });
        },"ACP-Pair").start();
    }
    public void close(){
        dismiss();release();selected=false;notice="";
    }
}
