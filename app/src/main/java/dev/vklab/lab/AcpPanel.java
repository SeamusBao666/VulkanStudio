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
        boolean serviceAvailable(StudioActivity a){return TermuxRunner.available(a);}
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
    private boolean preparing,previous,resumeWizard,access,installing,checking;
    private TermuxRunner.Ticket ticket;
    private long generation;
    boolean selected;

    AcpPanel(StudioActivity editor,StudioUi ui,Runnable refresh){
        a=editor;this.ui=ui;changed=refresh;
        if(BuildConfig.CLI_RUNTIME&&!BuildConfig.DSH_STANDALONE&&!BuildConfig.PLAY){
            var prefs=a.getSharedPreferences("agent_driver",0);
            previous=prefs.getBoolean("agy_paired",false);
            selected=prefs.getBoolean("agy_selected",false)&&!prefs.getBoolean("chat",false);
            if(selected)notice="应用已重启。请重新连接，已有安装将再次核对。未恢复旧任务或配对码。";
        }
    }
    // Preserve only the user's explicit driver preference. Neither a PIN,
    // a session ID, an account nor an authorization survives a restart.
    void select(){
        if(!BuildConfig.CLI_RUNTIME||BuildConfig.DSH_STANDALONE||BuildConfig.PLAY)return;
        selected=true;
        a.getSharedPreferences("agent_driver",0).edit().putBoolean("agy_selected",true).putBoolean("chat",false).apply();
    }
    void deselect(){
        close();
        a.getSharedPreferences("agent_driver",0).edit().remove("agy_selected").apply();
    }
    void resetPage(){
        if(!ready()){
            if(phase!=null)notice="界面已重建，旧配对已失效。请重新连接。";
            if(installing)notice="界面已重建，旧回执已失效。请等待原命令完成后再核验。";
            dismiss();release();
        }
    }
    boolean ready(){return link!=null&&link.ready();}
    String label(){
        if(ready())link.syncCatalog();
        if(ready())return link.chosen.isEmpty()?"CLI 默认（未声明型号）":link.chosen;
        if(phase!=null)return "正在连接";
        return notice.isEmpty()?"连接官方 CLI":"检查连接";
    }
    AcpDriver task(){link.sealCatalog();return new AcpDriver(link);}
    boolean acceptsImages(){return ready()&&link.client.supportsImages();}
    boolean current(){
        if(!ready())return false;
        if(bound!=null&&bound.equals(platform.inspect(a)))return true;
        invalidate();return false;
    }
    private boolean allowed(){
        return BuildConfig.CLI_RUNTIME&&!BuildConfig.DSH_STANDALONE&&!BuildConfig.PLAY&&selected&&a.foreground()&&
            !a.isDestroyed()&&!a.isFinishing()&&!a.controls.clicking()&&!a.operator.active();
    }
    private void dismiss(){
        var old=dialog;dialog=null;
        if(old!=null)old.dismiss();
    }
    private void release(){
        generation++;
        if(ticket!=null){ticket.close();ticket=null;}
        checking=installing=access=false;
        var old=link;link=null;bound=null;phase=null;preparing=false;resumeWizard=false;
        if(old!=null)old.close();
    }
    private void invalidate(){
        release();dismiss();notice="Termux 已更改，请重新检查安装和连接。";changed.run();
    }
    void onResume(){
        if(!selected||!BuildConfig.CLI_RUNTIME||BuildConfig.DSH_STANDALONE||BuildConfig.PLAY)return;
        boolean visible=dialog!=null&&dialog.isShowing();
        if(bound!=null&&!bound.equals(platform.inspect(a)))invalidate();
        if(link!=null&&phase!=null)phase=link.stage;
        if(resumeWizard&&bound==null&&TermuxRunner.requested(a)&&!TermuxRunner.granted(a)&&notice.isEmpty()){
            notice="Android 尚未授权。请在设置中检查 VicoFun 的运行 Termux 命令权限。";
        }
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
            link.syncCatalog();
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
                        link.choose(ids.get(i));d.dismiss();changed.run();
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
    // Navigation hints only. Opening the login activity does not establish an account or a grant.
    private static final String CHECKED="agy_checked_"+AgySetup.VERSION;
    private TermuxPackage.Status connectNext,configured;
    private boolean manualOnly;
    private void needLogin(){
        previous=false;connectNext=null;
        var prefs=a.getSharedPreferences("agent_driver",0).edit().remove("agy_paired");
        if(bound!=null)prefs.putLong(CHECKED,bound.updated());
        prefs.apply();
    }
    private void signedIn(){
        previous=true;connectNext=null;
        if(bound!=null)a.getSharedPreferences("agent_driver",0).edit().putLong(CHECKED,bound.updated()).apply();
    }
    private void connect(TermuxPackage.Status status,boolean direct){
        connectNext=status;
        if(!direct&&!enabled())manualOnly=true;
        pair(status,direct);
    }
    private LinearLayout more(LinearLayout box){
        var extra=ui.box(true,PANEL);
        extra.setVisibility(View.GONE);
        String title="更多操作 / 手动方式";
        action(box,"more",title,false,()->{
            boolean expand=extra.getVisibility()==View.GONE;
            extra.setVisibility(expand?View.VISIBLE:View.GONE);
            ((TextView)box.findViewWithTag("more")).setText(expand?"收起更多操作":title);
        });
        box.addView(extra,ui.params(-1,-2));
        return extra;
    }
    enum Step { ACCESS, INSTALL, LOGIN, CONNECT, MANUAL_LOGIN, MANUAL_CONNECT }
    static Step next(boolean supported,boolean direct,boolean manual,boolean verified,boolean reconnect){
        if(!supported||!direct&&(manual||reconnect))return reconnect?Step.MANUAL_CONNECT:Step.MANUAL_LOGIN;
        if(!direct)return Step.ACCESS;
        return reconnect?Step.CONNECT:verified?Step.LOGIN:Step.INSTALL;
    }
    private void offer(LinearLayout box,TermuxPackage.Status status,Step step,boolean primary){
        switch(step){
            case ACCESS -> action(box,"access",enabled()?"管理 Termux 授权":"设置直接操作 · 免粘贴和配对码",primary,()->{
                release();bound=status;access=true;notice="";show();
            });
            case INSTALL -> action(box,"autoInstall","安装或核验 · 缺少时下载约 90 MB",primary,()->run(status,TermuxRunner.Mode.INSTALL));
            case LOGIN -> action(box,"autoLogin","打开 Termux 登录 Google",primary,()->run(status,TermuxRunner.Mode.CHECK));
            case CONNECT -> action(box,"autoConnect",primary?"直接连接":"已登录，直接连接",primary,()->connect(status,true));
            case MANUAL_LOGIN -> action(box,"login","手动安装与登录",primary,()->prepare(status));
            case MANUAL_CONNECT -> action(box,"connect","手动连接 · 复制配对命令",primary,()->connect(status,false));
        }
    }
    private void choices(LinearLayout box,TermuxPackage.Status status){
        boolean supported=TermuxPackage.directVersion(status)&&platform.serviceAvailable(a);
        boolean direct=supported&&enabled();
        boolean manual=manualOnly||TermuxRunner.requested(a)&&!TermuxRunner.granted(a);
        boolean verified=a.getSharedPreferences("agent_driver",0).getLong(CHECKED,-1)==status.updated();
        var step=next(supported,direct,manual,verified,previous||status.equals(connectNext));
        if(supported)line(box,TermuxPackage.access(a),13,MUTED,false);
        else if(TermuxPackage.directVersion(status))line(box,"命令服务不可用。请先打开 Termux 完成初始化，或使用手动方式。",13,MUTED,false);
        line(box,switch(step){
            case ACCESS -> "首次使用可开启直接操作，也可在更多操作中选择手动方式。";
            case INSTALL -> "先核验 Google 官方 CLI "+AgySetup.VERSION+"。已有文件会复用，缺少时才下载。";
            case LOGIN -> "CLI 已核验。请本人在 Termux 完成 Google 登录，已有登录可从更多操作直接连接。";
            case CONNECT -> "连接会核对账号与可用型号，不下载文件。";
            case MANUAL_LOGIN -> "复制安装与登录命令，在 Termux 中执行。缺少 CLI 时需确认下载约 90 MB。";
            case MANUAL_CONNECT -> "已完成登录后，复制配对命令到 Termux 连接。";
        },15,INK,true);
        line(box,"仅在原厂登录。任务与选中内容会发给 Google，额度和费用取决于本人账号。",13,MUTED,false);
        offer(box,status,step,true);
        var extra=more(box);
        if(direct)for(var item:List.of(Step.CONNECT,Step.LOGIN,Step.INSTALL))if(item!=step)offer(extra,status,item,false);
        if(supported&&step!=Step.ACCESS)offer(extra,status,Step.ACCESS,false);
        line(extra,"手动方式无需外部命令权限。使用独立目录 ~/.vf-acp，工作区信任与工具权限由本人决定。",13,MUTED,false);
        if(step!=Step.MANUAL_CONNECT)offer(extra,status,Step.MANUAL_CONNECT,false);
        if(step!=Step.MANUAL_LOGIN)offer(extra,status,Step.MANUAL_LOGIN,false);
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
            line(box,TermuxPackage.describe(status),14,MINT,true);
            if(pairing){
                boolean pin=phase==AcpLink.Phase.PIN&&!pending.direct;
                if(pin){
                    line(box,"命令已复制  ·  2 分钟内输入配对码",14,INK,false);
                    var code=line(box,pending.pin.substring(0,5)+"  "+pending.pin.substring(5),27,MINT,true);
                    code.setGravity(Gravity.CENTER);code.setFontFeatureSettings("tnum");
                    line(box,"在 Termux 长按粘贴并回车。完成版本检查后，输入上方 10 位数字并回车，立即切回 VicoFun。数字不会回显。",14,INK,false);
                    line(box,"连接不会安装或登录。若找不到 CLI，请取消并选「手动安装与登录」。不要分享命令或配对码。",13,MUTED,false);
                    action(box,"launch","打开 Termux",true,()->launch(status));
                    var extra=more(box);
                    action(extra,"copy","重新复制命令",false,()->copy(pending));
                    details(extra,pending.command(a));
                }else{
                    var label=line(box,progress(),16,INK,true);
                    if(pending.direct)follow(label,()->phase==null||pending!=link?null:progress());
                    line(box,"请留在 VicoFun，保持 Termux 会话开启。取消将使本次配对失效。",13,MUTED,false);
                    if(!pending.direct)action(box,"launch","返回 Termux",true,()->launch(status));
                }
                action(box,"cancel","取消连接",false,()->cancel(pending));
                builder.setOnCancelListener(d->{if(dialog==d)cancel(pending);});
            }else if(installing){
                var task=ticket;
                var text=line(box,task.label(),15,INK,true);
                follow(text,()->installing&&task==ticket?task.label():null);
                line(box,checking?"登录前只检查本机 CLI，不下载。等待上限 45 秒。":"优先复用本机 CLI，缺失才下载约 90 MB。后台安装不打开终端窗口，不需要悬浮窗权限。安装回执最多等待 7 分钟。",14,INK,false);
                line(box,"停止等待不会终止已派发的命令。若没有进度，确认 Termux 已完成初始化、外部调用已开启。",13,MUTED,false);
            }else if(ticket!=null){
                line(box,"正在请求 Termux 打开 Google 登录。",14,INK,false);
            }else if(access){
                access(box,status);
            }else if(preparing){
                line(box,"第一步 · 安装与登录命令已复制",16,INK,true);
                line(box,"打开 Termux，等初始化完成，长按粘贴并回车。缺少 CLI 时输入 y 确认下载。首次登录时，在另一条 Google 登录提示输入 y，按原厂提示完成授权。回车会跳过登录。",14,INK,false);
                line(box,"整个过程在 Termux 内完成，无需配对。看到 [READY] 后回到这里点「连接」。进度与错误请看终端，按 Ctrl+C 可停止。",13,MUTED,false);
                action(box,"launch","打开 Termux",true,()->launch(status));
                action(box,"connect","已完成登录，复制配对命令",false,()->connect(status,false));
                var extra=more(box);
                action(extra,"copy","重新复制安装与登录命令",false,()->prepare(status));
                details(extra,AgySetup.prepare());
            }else{
                choices(box,status);
            }
        }else{
            line(box,TermuxPackage.describe(status),15,INK,false);
            if(status.state()==MISSING){
                line(box,"浏览器将打开 F-Droid 官方下载。请本人确认安装，首次打开 Termux 等初始化完成，再回到这里。直接下载不提供更新提醒。",14,INK,false);
                action(box,"download","下载 F-Droid 版 Termux 0.118.3 · 108 MiB",true,()->{
                    if(!status.equals(platform.inspect(a))){show();return;}
                    open(new Intent(Intent.ACTION_VIEW,Uri.parse("https://f-droid.org/repo/com.termux_1002.apk"))
                        .addCategory(Intent.CATEGORY_BROWSABLE));
                });
                action(box,"store","前往 F-Droid 官网",false,()->{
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
            action(box,"close",installing?"停止等待":"关闭",false,()->{if(installing){stopWaiting();return;}if(preparing||access)release();dismiss();});
            if(preparing||access||installing)builder.setOnCancelListener(d->{if(dialog==d){if(installing)stopWaiting();else release();}});
        }
        present(builder);
    }
    private void stopWaiting(){
        notice=checking?"已停止等待，未启动登录。":"已停止等待安装回执，Termux 中的下载可能仍在继续。稍后可再次核验。";release();show();
    }
    private boolean enabled(){
        return TermuxPackage.enabled(a);
    }
    private static final String CONFIG="mkdir -p ~/.termux && printf '\\nallow-external-apps=true\\n' >> ~/.termux/termux.properties && termux-reload-settings";
    private void access(LinearLayout box,TermuxPackage.Status status){
        line(box,"一次授权 · 两家共用",17,INK,true);
        line(box,TermuxPackage.access(a),13,MUTED,false);
        line(box,"Android 会授予 VicoFun 以 Termux 身份运行任意命令的权限，可访问终端文件和账号。开启外部调用后，其他获此权限的应用也能执行命令。只授权可信应用。",14,0xffffc481,true);
        line(box,"本向导只在你点击时发送固定命令，不向 Agent 开放此权限。无需手输配对码。请关闭 Termux 详细日志，避免短期连接凭据出现在调试信息里。",13,INK,false);
        boolean direct=enabled(),granted=TermuxRunner.granted(a),first=!direct&&!status.equals(configured);
        line(box,first?"首次打开 Termux 后等初始化完成，再亲自粘贴执行配置一次。已配置可直接继续授权。":
            "已配置过无需重复粘贴。无法直连时，请检查 Termux 中的 allow-external-apps 设置。",14,INK,false);
        line(box,CONFIG,12,MUTED,false);
        action(box,"config",first?"复制配置并打开 Termux":"重新复制配置并打开 Termux",first,()->{
            if(!status.equals(platform.inspect(a))){invalidate();show();return;}
            try{platform.configure(a,status);configured=status;}
            catch(RuntimeException e){notice="未能复制。请手动核对 Termux 配置。";show();}
        });
        line(box,"可随时在 Android 应用权限中撤销授权，并在 Termux 把 allow-external-apps 改回 false 后重新加载设置。",14,INK,false);
        boolean settingsOnly=!granted&&TermuxRunner.requested(a);
        if(!direct&&!settingsOnly){
            action(box,"grant",granted?"已授权 · 启用直接操作":"我已配置并了解风险，申请系统授权",!first,()->{
                if(!status.equals(platform.inspect(a))){invalidate();show();return;}
                release();notice="";
                try{
                    resumeWizard=!granted;manualOnly=false;TermuxPackage.enable(a);
                    if(granted)show();
                }
                catch(RuntimeException denied){notice="无法申请权限。请在系统设置中检查，或使用手动方式。";show();}
            });
        }
        if(settingsOnly)line(box,"已申请过运行 Termux 命令权限。若要开启，请在系统设置中手动授权。",14,INK,false);
        action(box,"permissions","系统应用权限设置",settingsOnly&&!first,()->open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+a.getPackageName()))));
        action(box,"manual","仅使用手动方式",false,()->{
            a.getSharedPreferences("agent_driver",0).edit().remove("termux_direct").apply();
            manualOnly=true;release();notice="已选择手动方式。已有系统授权需在应用权限中另行撤销。";show();
        });
        action(box,"back","返回",direct,()->{release();notice="";show();});
    }
    private void run(TermuxPackage.Status status,TermuxRunner.Mode mode){
        if(!enabled()||!status.equals(platform.inspect(a))||status.state()!=READY){show();return;}
        release();bound=status;notice="";
        checking=mode==TermuxRunner.Mode.CHECK;
        installing=checking||mode==TermuxRunner.Mode.INSTALL;
        dispatch(mode);show();
    }
    private String result(TermuxRunner.Result r){
        String help="请打开 Termux 完成初始化，核对 allow-external-apps 和 Android 权限，或改用手动方式。";
        if(r.state()==TermuxRunner.State.TIMEOUT)return "未收到命令回执。"+help;
        if(r.state()!=TermuxRunner.State.EXIT)return "无法启动终端命令。"+help;
        return switch(r.exitCode()){
            case 21 -> "Google 下载失败，请检查连接。";
            case 22 -> "请检查 Termux 存储空间与目录权限。";
            case 23 -> "专用目录中已有其他文件，请先备份。";
            case 24 -> "下载或文件校验失败。未启动 CLI。";
            case 25 -> "未找到已核验的 agy "+AgySetup.VERSION+"。请先点「安装或核验」，成功后再登录。";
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
                ticket=null;connectNext=bound;resumeWizard=true;
                notice="已请求登录。请本人在 Termux 完成 Google 登录，再点「直接连接」。若未打开，可从通知进入登录会话，或在更多操作中重试。授权码仅交给原厂 CLI。";
                if(allowed()){show();launch(bound);}
                return;
            }
            if(mode==TermuxRunner.Mode.CONNECT&&link!=null&&link.pipe!=null)return;
            boolean ok=installing&&r.state()==TermuxRunner.State.EXIT&&r.exitCode()==0;
            var prefs=a.getSharedPreferences("agent_driver",0).edit();
            if(ok&&enabled())prefs.putLong(CHECKED,bound.updated()).apply();
            else if(r.exitCode()==24||r.exitCode()==25){
                previous=false;connectNext=null;
                prefs.remove(CHECKED).remove("agy_paired").apply();
            }
            if(ok&&checking){
                if(allowed()&&enabled())run(bound,TermuxRunner.Mode.LOGIN);
                else {release();notice="CLI 已核验。请回到前台，再点「打开 Termux 登录 Google」。";resumeWizard=true;}
                return;
            }
            release();notice=ok?"已核验 Google agy "+AgySetup.VERSION+"。":result(r);
            changed.run();if(allowed())show();else resumeWizard=true;
        });
    }
    private void details(LinearLayout box,String text){
        var view=line(box,text,11,MUTED,false);view.setVisibility(View.GONE);
        action(box,"details","查看或收起命令",false,()->view.setVisibility(view.isShown()?View.GONE:View.VISIBLE));
    }
    static void follow(TextView view,java.util.function.Supplier<String> label){
        view.post(new Runnable(){
            public void run(){
                if(!view.isAttachedToWindow())return;
                String next=label.get();
                if(next==null)return;
                view.setText(next);
                view.postDelayed(this,1000);
            }
        });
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
            case PIN -> link.direct&&ticket!=null?ticket.label()+" · 握手上限 20 秒":"等待配对码";
            case PROOF -> "已接收配对信息，正在核对本机连接。";
            case START -> "正在启动官方 CLI 并核对身份 · 等待响应上限 45 秒";
            case DISCOVERY -> "正在核对 Google 认证与可用型号 · 等待响应上限 45 秒";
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
            needLogin();return "需要 Google 授权。CLI 已启动，但原厂拒绝新建会话（-32000）。请完成 Google 登录后再连接，无需重新安装。";
        }
        if("MODEL".equals(link.reason())||e instanceof AcpClient.ModelChanged)return modelError(link);
        if("CLI".equals(link.reason()))return "先收到 CLI 退出回执，未完成「"+lastStep()+"」。退出码不代表已认证。请核对 Termux 任务状态。";
        if("EOF".equals(link.reason()))return "在「"+lastStep()+"」收到数据流结束，缺少完整答复。请检查 Termux 任务是否仍在运行。";
        if("LOST".equals(link.reason()))return "在「"+lastStep()+"」丢失终端回执，无法确认 CLI 退出原因。请检查 Termux 任务状态。";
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
    private String modelError(AcpLink candidate){
        var error=candidate.client==null?null:candidate.client.failure();
        String field=error instanceof AcpClient.ModelChanged changed?switch(changed.field){
            case CURRENT -> "当前型号前后不一致";
            case ACK -> "所选型号未获原厂确认";
            case REMOVED -> "目录已不含所选型号";
        }:"型号或配置不一致";
        return "原厂会话的"+field+"。VicoFun 已主动断开，未换型或重发。请核对 CLI 的型号设置，无需重装。";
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
            if(rc==0&&("MODEL".equals(reason)||"AUTH".equals(reason)||"PROTOCOL".equals(reason)))
                notice+="（宿主关闭后收到退出回执）";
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
        candidate.catalogChanged=()->a.runOnUiThread(()->{
            if(link!=candidate||phase!=null||!candidate.ready()||a.isDestroyed()||a.operator.active())return;
            candidate.syncCatalog();changed.run();
            if(allowed()&&dialog!=null&&dialog.isShowing())show();
        });
        candidate.disconnected=()->a.runOnUiThread(()->{
            if(link!=candidate||phase!=null||a.isDestroyed())return;
            failed(candidate,candidate.client!=null&&candidate.client.modelChanged()?modelError(candidate):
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
                if(!current()){if(link==candidate)failed(candidate,error(new EOFException()));return;}
                dismiss();phase=null;signedIn();notice="";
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
