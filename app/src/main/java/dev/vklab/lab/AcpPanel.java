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
        void configure(StudioActivity a,TermuxPackage.Status expected){
            var entry=launcher(a);
            if(entry==null||!TermuxPackage.NAME.equals(entry.getPackageName())||expected.state()!=READY||
                !expected.equals(inspect(a))||!TermuxRunner.available(a))throw new IllegalStateException();
            copy(a,CONFIG);
            open(a,Intent.makeMainActivity(entry).setPackage(TermuxPackage.NAME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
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
    private boolean preparing,previous,resumeWizard,access,installing;
    private TermuxRunner.Ticket ticket;
    private long generation;
    boolean selected;

    AcpPanel(StudioActivity editor,StudioUi ui,Runnable refresh){
        a=editor;this.ui=ui;changed=refresh;
        if(BuildConfig.CLI_RUNTIME&&!BuildConfig.PLAY){
            var prefs=a.getSharedPreferences("agent_driver",0);
            previous=prefs.getBoolean("agy_paired",false);
            selected=prefs.getBoolean("agy_selected",false)&&!prefs.getBoolean("chat",false);
            if(selected)notice="应用已重启。请重新连接，已有安装将再次核对。未恢复旧任务或配对码。";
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
        generation++;
        if(ticket!=null){ticket.close();ticket=null;}
        installing=access=false;
        var old=link;link=null;bound=null;phase=null;preparing=false;resumeWizard=false;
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
        if((visible||phase!=null||preparing||installing||access||resumeWizard)&&allowed()){resumeWizard=false;show();}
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
                boolean pin=phase==AcpLink.Phase.PIN&&!pending.direct;
                if(pin){
                    line(box,"命令已复制  ·  2 分钟内输入配对码",14,INK,false);
                    var code=line(box,pending.pin.substring(0,5)+"  "+pending.pin.substring(5),27,MINT,true);
                    code.setGravity(Gravity.CENTER);code.setFontFeatureSettings("tnum");
                    line(box,"在 Termux 长按粘贴并回车。完成版本检查后，输入上方 10 位数字并回车，立即切回 VicoFun。数字不会回显。",14,INK,false);
                    line(box,"连接不会安装或登录。若找不到 CLI，请取消并选「安装与登录」。不要分享命令或配对码。",13,MUTED,false);
                    action(box,"launch","打开 Termux",true,()->launch(status));
                    action(box,"copy","重新复制命令",false,()->copy(pending));
                    details(box,pending.command(a));
                }else{
                    line(box,progress(),16,INK,true);
                    line(box,"请留在 VicoFun，保持 Termux 会话开启。取消将使本次配对失效。",13,MUTED,false);
                    if(!pending.direct)action(box,"launch","返回 Termux",true,()->launch(status));
                }
                action(box,"cancel","取消连接",false,()->cancel(pending));
                builder.setOnCancelListener(d->{if(dialog==d)cancel(pending);});
            }else if(installing){
                line(box,"正在等待 Termux 安装或核验已有 CLI。收到退出状态后会显示结果。",15,INK,false);
                line(box,"关闭只停止等待。若中途退出，稍后可再次点安装来核对已有文件。",13,MUTED,false);
            }else if(access){
                access(box,status);
            }else if(preparing){
                line(box,"第一步 · 安装与登录命令已复制",16,INK,true);
                line(box,"打开 Termux，等初始化完成，长按粘贴并回车。缺少 CLI 时输入 y 确认下载。首次登录时，在另一条 Google 登录提示输入 y，按原厂提示完成授权。回车会跳过登录。",14,INK,false);
                line(box,"整个过程在 Termux 内完成，无需配对。看到 [READY] 后回到这里点「连接」。进度与错误请看终端，按 Ctrl+C 可停止。",13,MUTED,false);
                action(box,"launch","打开 Termux",true,()->launch(status));
                action(box,"connect","连接 · 复制新的配对命令",false,()->pair(status));
                action(box,"copy","重新复制安装与登录命令",false,()->prepare(status));
                details(box,AgySetup.prepare());
            }else{
                line(box,"Google 官方 CLI "+AgySetup.VERSION,16,INK,true);
                line(box,"首次使用依次安装、登录、连接。核验通过的已有文件可复用，缺少时从 Google 下载约 90 MB。",14,INK,false);
                line(box,"只在原厂登录。任务和选中内容会发给 Google，额度和费用取决于本人账号。",13,MUTED,false);
                boolean supported="0.118.3".equals(status.version());
                boolean direct=supported&&enabled();
                if(direct){
                    action(box,"autoConnect","直接连接",true,()->pair(status,true));
                    action(box,"autoLogin","打开 Termux 登录 Google",false,()->run(status,TermuxRunner.Mode.LOGIN));
                    action(box,"autoInstall","安装或核验 · 缺少时下载约 90 MB",false,()->run(status,TermuxRunner.Mode.INSTALL));
                }
                if(supported)action(box,"access",direct?"管理 Termux 授权":"设置一次授权 · 以后免粘贴和配对码",!direct,()->{
                    release();bound=status;access=true;notice="";show();
                });
                else line(box,"直接调用当前仅核验过 Termux 0.118.3。请保留原安装，使用手动方式。",13,MUTED,false);
                line(box,"手动方式 · 无需外部命令权限",13,MUTED,true);
                if(previous)action(box,"connect","手动连接",false,()->pair(status));
                action(box,"login","手动安装与登录",false,()->prepare(status));
                if(!previous)action(box,"connect","已登录，手动连接",false,()->pair(status));
                line(box,"\n安装与连接分别复制命令。使用独立目录 ~/.vf-acp，原厂工作区信任和工具权限仍需本人决定。",12,MUTED,false);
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
        if(!pairing){
            action(box,"close","关闭",false,()->{if(preparing||access||installing)release();dismiss();});
            if(preparing||access||installing)builder.setOnCancelListener(d->{if(dialog==d)release();});
        }
        present(builder);
    }
    private boolean enabled(){
        return TermuxRunner.granted(a)&&a.getSharedPreferences("agent_driver",0).getBoolean("termux_direct",false);
    }
    private static final String CONFIG="mkdir -p ~/.termux && printf '\\nallow-external-apps=true\\n' >> ~/.termux/termux.properties && termux-reload-settings";
    private void access(LinearLayout box,TermuxPackage.Status status){
        line(box,"一次授权 · 可选",17,INK,true);
        line(box,"Android 会授予 VicoFun 以 Termux 身份运行任意命令的权限，可访问终端文件和账号。开启外部调用后，其他获此权限的应用也能执行命令。只授权可信应用。",14,0xffffc481,true);
        line(box,"本向导只在你点击时发送固定命令，不向 Agent 开放此权限。无需手输配对码。请关闭 Termux 详细日志，避免短期连接凭据出现在调试信息里。",13,INK,false);
        line(box,"1. 首次打开 Termux，等初始化完成。确认要开启后，复制并亲自粘贴执行以下配置一次。已有设置可跳过。",14,INK,false);
        line(box,CONFIG,12,MUTED,false);
        action(box,"config","复制配置并打开 Termux",false,()->{
            if(!status.equals(platform.inspect(a))){invalidate();show();return;}
            try{platform.configure(a,status);}
            catch(RuntimeException e){notice="未能复制。请手动核对 Termux 配置。";show();}
        });
        line(box,"2. 在 Android 授予 VicoFun 运行 Termux 命令的权限。可随时在系统应用权限中撤销，并在 Termux 把 allow-external-apps 改回 false 后重新加载设置。",14,INK,false);
        boolean granted=TermuxRunner.granted(a);
        if(granted||!TermuxRunner.requested(a)){
            action(box,"grant",granted?"已授权 · 启用直接操作":"我了解风险，申请系统授权",true,()->{
                if(!status.equals(platform.inspect(a))){invalidate();show();return;}
                a.getSharedPreferences("agent_driver",0).edit().putBoolean("termux_direct",true).apply();
                release();notice="";
                if(granted){show();return;}
                try{resumeWizard=true;TermuxRunner.request(a);}
                catch(RuntimeException denied){notice="无法申请权限。请在系统设置中检查，或使用手动方式。";show();}
            });
        }
        action(box,"permissions","系统应用权限设置",false,()->open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+a.getPackageName()))));
        action(box,"manual","仅使用手动方式",false,()->{
            a.getSharedPreferences("agent_driver",0).edit().remove("termux_direct").apply();
            release();notice="直接操作已停用。系统授权需在应用权限中另行撤销。";show();
        });
        action(box,"back","返回",false,()->{release();notice="";show();});
    }
    private void run(TermuxPackage.Status status,TermuxRunner.Mode mode){
        if(!enabled()||!status.equals(platform.inspect(a))||status.state()!=READY){show();return;}
        release();bound=status;notice="";
        installing=mode==TermuxRunner.Mode.INSTALL;
        if(!installing)notice="请在 Termux 完成 Google 登录。若浏览器未打开，请从终端打开官方链接，授权码仅交给原厂 CLI。完成后回到这里点「直接连接」。";
        dispatch(mode);show();
    }
    private String result(TermuxRunner.Result r){
        String help="请核对 Termux 外部调用配置和系统权限，或改用手动方式。";
        if(r.state()==TermuxRunner.State.TIMEOUT)return "未收到安装回执。"+help;
        if(r.state()!=TermuxRunner.State.EXIT)return "无法启动终端命令。"+help;
        return switch(r.exitCode()){
            case 21 -> "Google 下载失败，请检查连接。";
            case 22 -> "请检查 Termux 存储空间与目录权限。";
            case 23 -> "专用目录中已有其他文件，请先备份。";
            case 24 -> "下载或文件校验失败。未启动 CLI。";
            case 25 -> "未找到匹配的 CLI。请先安装或核验。";
            case 26 -> "Termux 工具缺失，请使用手动安装查看具体提示。";
            case 27 -> "该终端没有原生 ARM64 环境。";
            default -> "Termux 提前退出（exit="+r.exitCode()+"）。"+help;
        };
    }
    private void dispatch(TermuxRunner.Mode mode){
        long id=generation;
        ticket=TermuxRunner.start(a,mode,link,r->{
            if(id!=generation||a.isDestroyed()||!selected)return;
            if(bound==null||!bound.equals(platform.inspect(a))){invalidate();show();return;}
            if(r.state()==TermuxRunner.State.LOGIN_SENT){
                resumeWizard=true;
                if(allowed())launch(bound);
                return;
            }
            if(mode==TermuxRunner.Mode.CONNECT&&link!=null&&link.pipe!=null)return;
            boolean ok=mode==TermuxRunner.Mode.INSTALL&&r.state()==TermuxRunner.State.EXIT&&r.exitCode()==0;
            release();notice=ok?"已核验 Google agy "+AgySetup.VERSION+"。首次使用请先登录，再直接连接。":result(r);
            changed.run();if(allowed())show();else resumeWizard=true;
        });
    }
    private void details(LinearLayout box,String text){
        var view=line(box,text,11,MUTED,false);view.setVisibility(View.GONE);
        action(box,"details","查看或收起命令",false,()->view.setVisibility(view.isShown()?View.GONE:View.VISIBLE));
    }
    private String problem(TermuxPackage.State state){
        return switch(state){
            case MISSING -> "先安装 Termux。完成初始化后回到这里。";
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
    private void prepare(TermuxPackage.Status status){
        if(status.state()!=READY||!status.equals(platform.inspect(a))){show();return;}
        release();notice="";
        try{
            platform.copy(a,AgySetup.prepare());
            bound=status;preparing=true;
        }catch(RuntimeException error){notice="复制失败，请检查剪贴板权限后重试。";}
        show();
    }
    private boolean copy(AcpLink candidate){
        if(candidate!=link||bound==null||!bound.equals(platform.inspect(a))){invalidate();show();return false;}
        try{platform.copy(a,candidate.command(a));return true;}
        catch(RuntimeException error){release();notice="复制失败，请检查剪贴板权限后重试。";show();return false;}
    }
    private String progress(){
        return switch(phase){
            case PIN -> link.direct?"已请求 Termux，正在检查安装与本机身份。":"等待配对码";
            case PROOF -> "已接收配对信息，正在核对本机连接。";
            case START -> "正在启动官方 CLI 并核对身份。";
            case DISCOVERY -> "正在读取可用型号。";
        };
    }
    private String lastStep(){
        return switch(phase){
            case PIN -> link.direct?"Termux 启动":"配对码";
            case PROOF -> "终端回执";
            case START -> "启动原厂 CLI";
            case DISCOVERY -> "认证与型号";
        };
    }
    private String error(Exception e){
        if("AUTH".equals(link.reason())){
            previous=false;return "需要 Google 授权。CLI 已启动，但原厂拒绝新建会话（-32000）。请完成 Google 登录后再连接，无需重新安装。";
        }
        if("CLI".equals(link.reason()))return "CLI 在「"+lastStep()+"」阶段先退出。请查看原厂提示。";
        if("TIMEOUT".equals(link.reason())&&link.direct&&phase==AcpLink.Phase.PIN)return "Termux 未响应。请核对外部命令设置和权限，或使用手动连接。";
        if(e instanceof SocketTimeoutException||"TIMEOUT".equals(link.reason()))return phase==AcpLink.Phase.PIN?"配对码已过期，请重新连接。":"等待超时（"+lastStep()+"）。请检查终端并使用新命令重试。";
        if(e instanceof AcpClient.RpcError rpc)return "原厂拒绝请求（"+lastStep()+"，RPC "+rpc.code+"）。请核对账号与服务状态。";
        if(e instanceof AcpLink.SetupError issue)return switch(issue.reason){
            case "PIN" -> "配对码不正确，已作废。请使用新命令和新配对码。";
            case "VERSION" -> "官方版本或身份不匹配，请核对 Termux 中的 CLI。";
            default -> "连接步骤不匹配（"+lastStep()+"）。请复制新命令。";
        };
        String detail=switch(String.valueOf(e.getMessage())){
            case "ACP_JSON","ACP_SESSION","ACP_FRAME","ACP_REPLY","ACP_CAPABILITIES","ACP_FIELD","ACP_SIZE",
                "ACP_VERSION","ACP_MODEL_DUPLICATE","ACP_RESULT","ACP_ERROR","ACP_PROTOCOL" -> e.getMessage();
            default -> "";
        };
        return "连接已中断（"+lastStep()+"）。"+detail+" 请检查 Termux 中的最后提示，再重新连接。任务不会自动重发。";
    }
    private void failed(AcpLink candidate,String message){
        boolean display=phase!=null||dialog!=null&&dialog.isShowing()||!a.foreground();
        release();dismiss();
        long id=generation;
        var reason=candidate.reason();
        notice=message+(reason==null?"":" ["+candidate.stage+"/"+reason+"]");
        changed.run();
        if(display){if(allowed())show();else resumeWizard=true;}
        else a.hint(notice);
        candidate.reported(rc->a.runOnUiThread(()->{
            if(generation!=id||a.isDestroyed()||!selected||rc<0)return;
            notice+=" · CLI exit="+rc;
            if(allowed()&&dialog!=null&&dialog.isShowing())show();
        }));
    }
    private void pair(TermuxPackage.Status status){pair(status,false);}
    private void pair(TermuxPackage.Status status,boolean direct){
        if(direct&&!enabled()){show();return;}
        if(status.state()!=READY||!status.equals(platform.inspect(a))){show();return;}
        release();notice="";
        final AcpLink candidate;
        try{candidate=new AcpLink(direct);}catch(IOException e){notice="无法打开本机连接，稍后重试。";show();return;}
        link=candidate;bound=status;phase=AcpLink.Phase.PIN;
        candidate.disconnected=()->a.runOnUiThread(()->{
            if(link!=candidate||phase!=null||a.isDestroyed())return;
            failed(candidate,candidate.client!=null&&candidate.client.modelChanged()?"型号或配置已变更，任务已停止。请重连核对。":
                "连接已断开。请重新连接，未自动重发。");
        });
        if(!direct&&!copy(candidate))return;
        if(direct)dispatch(TermuxRunner.Mode.CONNECT);
        show();changed.run();
        new Thread(()->{
            try{
                candidate.connect(next->a.runOnUiThread(()->{
                    if(link==candidate&&phase!=null&&!candidate.closed){phase=candidate.stage;if(allowed())show();}
                }));
                if(!candidate.ready())throw new EOFException();
            }catch(Exception failure){
                candidate.close();
                a.runOnUiThread(()->{
                    if(link==candidate&&!a.isDestroyed()){
                        phase=candidate.stage;
                        failed(candidate,error(failure));
                    }
                });
                return;
            }
            a.runOnUiThread(()->{
                if(link!=candidate||a.isDestroyed()||!selected){candidate.close();return;}
                if(!current()){if(link==candidate)failed(candidate,"CLI 在建立会话时断开。请重新连接。");return;}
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
