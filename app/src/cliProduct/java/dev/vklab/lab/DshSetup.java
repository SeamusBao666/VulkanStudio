package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;
import java.io.IOException;
import java.lang.ref.WeakReference;
import android.widget.TextView;
import java.net.Socket;
import java.util.concurrent.atomic.AtomicBoolean;

/** DSH uses the existing Termux permission and direct-launch preference.
 * A separate local consent binds this profile to the inspected Termux installation.
 * Setup never launches a prompt. Sending never installs or requests permission. */
final class DshSetup {
    private DshSetup(){}
    private static final String GRANT="dsh_sdk_040_rc2";
    private static final String PI_GRANT="dsh_pi_040_rc2_47a3ceb09639";
    private static String grant(){return ApiVendor.selected==ApiVendor.DEEPSEEK?GRANT:PI_GRANT;}
    private static TermuxRunner.Ticket installing; // UI thread only

    static String[] direct(TermuxRunner.Mode mode,AcpLink link,Context context){
        if(mode==null||mode==TermuxRunner.Mode.LOGIN||mode==TermuxRunner.Mode.CHECK||(mode==TermuxRunner.Mode.CONNECT)!=(link!=null))
            throw new IllegalArgumentException();
        return DshCommand.direct(mode==TermuxRunner.Mode.INSTALL,link,context);
    }
    private static boolean idle(StudioActivity a){
        return BuildConfig.CLI_RUNTIME&&!BuildConfig.PLAY&&!a.isFinishing()&&!a.isDestroyed()&&
            a.foreground()&&!a.controls.clicking()&&!a.operator.active()&&ApiVendor.selected!=null;
    }
    private static boolean enabled(StudioActivity a){
        return TermuxPackage.enabled(a);
    }
    static boolean ready(StudioActivity a){
        if(BuildConfig.DSH_STANDALONE){
            if(!idle(a))return false;
            var peer=DshPeer.inspect(a);
            return peer!=null&&peer.supports(ApiVendor.selected)&&!DshPeer.firstUse(a);
        }
        if(installing!=null||!idle(a)||!enabled(a)||!TermuxRunner.available(a))return false;
        var status=TermuxPackage.inspect(a);
        return status.state()==TermuxPackage.State.READY&&status.updated()>0&&
            a.getSharedPreferences("agent_driver",0).getLong(grant(),-1)==status.updated();
    }
    private static void visit(StudioActivity a,Intent intent){
        if(!idle(a))return;
        try{a.startActivity(intent);}
        catch(RuntimeException denied){a.hint(a.getString(R.string.dsh_failed));}
    }
    private static WeakReference<StudioActivity> owner=new WeakReference<>(null);
    private static WeakReference<AlertDialog> visible=new WeakReference<>(null);
    private static boolean returning;
    private static String notice="";
    private static TermuxPackage.Status noticeFor;
    private static final String WAITING="dsh_install_waiting";
    private static final String HELP="请打开现有 Termux 完成初始化，并核对 allow-external-apps 和系统权限。";
    static void resume(StudioActivity a){
        if(BuildConfig.DSH_STANDALONE)return;
        if(!idle(a))return;
        var old=visible.get();
        if(owner.get()==a&&old!=null&&old.isShowing()&&!returning)return;
        if(returning||installing!=null||a.getSharedPreferences("agent_driver",0).getBoolean(WAITING,false))show(a);
    }
    private static void settings(StudioActivity a,TermuxPackage.Status status){
        if(!idle(a)||!status.equals(TermuxPackage.inspect(a)))return;
        try{
            new AcpPanel.Platform().configure(a,status);
            returning=true;
        }catch(RuntimeException failure){a.hint(a.getString(R.string.dsh_failed));}
    }
    private static void standalone(StudioActivity a,boolean recover){
        if(!idle(a))return;
        var peer=DshPeer.inspect(a);
        var dialog=new AlertDialog.Builder(a).setTitle("DeepSeek Harness · 本机组件");
        if(peer==null){
            dialog.setMessage("请核对本机 DSH 组件的安装、签名和版本。").setPositiveButton("确定",null);
        }else if(!peer.supports(ApiVendor.selected)){
            dialog.setMessage(R.string.dsh_other_account).setPositiveButton("确定",null);
        }else{
            boolean first=DshPeer.firstUse(a);
            String usage=ApiVendor.selected.title+" API · 仅文本和工程工具。每次发送启动独立会话，长回复、思考和纠正请求可能增加 API 费用。";
            if(first||recover){
                dialog.setMessage((recover?"系统未能启动 DSH 服务。":"首次使用或系统停止组件后，需要先打开一次。")+
                    "打开后自动返回，草稿保留。请核对后再点发送。\n\n"+usage)
                    .setPositiveButton(first?"首次打开组件":"重新打开组件",(d,w)->DshPeer.open(a))
                    .setNegativeButton("取消",null);
            }else{
                dialog.setMessage("已核验独立组件。若升级后启动失败，请重新打开组件，再回到编辑器发送。\n\n"+usage)
                    .setPositiveButton("确定",null)
                    .setNeutralButton("重新打开组件",(d,w)->DshPeer.open(a));
            }
        }
        var window=StudioUi.privateDialog(dialog);
        visible=new WeakReference<>(window);
        window.show();
        a.controls.protect(window.getWindow().getDecorView());
    }
    static void show(StudioActivity a){
        if(BuildConfig.DSH_STANDALONE){standalone(a,false);return;}
        if(!idle(a))return;
        returning=false;
        var previous=visible.get();
        if(previous!=null&&previous.isShowing())previous.dismiss();
        owner=new WeakReference<>(a);
        var status=TermuxPackage.inspect(a);
        var vendor=ApiVendor.selected;
        var profile=grant();
        var prefs=a.getSharedPreferences("agent_driver",0);
        if(noticeFor!=null&&!noticeFor.equals(status))notice="";
        noticeFor=status;
        if(installing==null&&prefs.getBoolean(WAITING,false)){
            prefs.edit().remove(WAITING).apply();
            notice="应用已重启，旧安装回执已失效。下载可能仍在继续，请稍后重新核验。";
        }
        String intro=TermuxPackage.describe(status)+"\n\n";
        if(!notice.isEmpty())intro+=notice+"\n\n";
        var dialog=new AlertDialog.Builder(a).setTitle(R.string.dsh_setup).setNegativeButton(android.R.string.cancel,null);
        var task=installing;
        if(task!=null){
            dialog.setMessage(waitText(task)).setPositiveButton("停止等待",(d,w)->{
                if(!idle(a)||task!=installing)return;
                task.close();installing=null;
                prefs.edit().remove(WAITING).apply();
                notice="已停止等待回执。Termux 中的安装可能仍在继续，请稍后重新核验。";show(a);
            }).setNegativeButton("收起",null);
        }else if(!TermuxRunner.available(a)){
            if(TermuxPackage.directVersion(status))intro+="命令服务不可用，请先打开已有 Termux 完成初始化并检查服务。";
            dialog.setMessage(intro);
            if(status.state()==TermuxPackage.State.MISSING)
                dialog.setPositiveButton("F-Droid",(d,w)->visit(a,new Intent(Intent.ACTION_VIEW,Uri.parse(TermuxPackage.STORE))));
            else if(status.state()==TermuxPackage.State.DISABLED)
                dialog.setPositiveButton("Termux 设置",(d,w)->visit(a,new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+TermuxPackage.NAME))));
        }else if(!enabled(a)){
            dialog.setMessage(intro+TermuxPackage.access(a)+"\n\n"+a.getString(R.string.dsh_grant))
                .setNeutralButton(R.string.dsh_copy_setup,(d,w)->settings(a,status));
            if(TermuxRunner.granted(a)||!TermuxRunner.requested(a))
                dialog.setPositiveButton(R.string.dsh_consent,(d,w)->{
                    if(!idle(a)||!status.equals(TermuxPackage.inspect(a)))return;
                    try{
                        returning=true;TermuxPackage.enable(a);
                        if(enabled(a))show(a);
                    }catch(RuntimeException problem){returning=false;notice=HELP;show(a);}
                });
            else dialog.setPositiveButton(R.string.dsh_permissions,(d,w)->{
                returning=true;
                visit(a,new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+a.getPackageName())));
            });
        }else{
            boolean verified=ready(a);
            String reuse=verified?"已核验，关闭后即可发送。每次启动只做本地完整性检查，无需重复安装。":
                "首次安装需本人确认。完成后请重新发送，不会自动重发。";
            dialog.setMessage(intro+reuse+"\n后台命令不打开终端窗口。若切到 Termux 才恢复，请检查其任务通知和电池后台限制，或尝试分屏。\n"+
                TermuxPackage.access(a)+"\n\n"+a.getString(profile.equals(GRANT)?R.string.dsh_size:R.string.dsh_pi_size)+"\n\n"+a.getString(R.string.dsh_privacy));
            android.content.DialogInterface.OnClickListener install=(d,w)->{
                    if(!idle(a)||vendor!=ApiVendor.selected||!enabled(a)||installing!=null||!status.equals(TermuxPackage.inspect(a)))return;
                    prefs.edit().remove(profile).putBoolean(WAITING,true).apply();
                    notice="";
                    var app=a.getApplicationContext();
                    installing=TermuxRunner.startDsh(a,TermuxRunner.Mode.INSTALL,null,r->installed(app,status,profile,r));
                    show(a);
                };
            if(verified)dialog.setPositiveButton("使用已有组件",null)
                .setNeutralButton("管理组件",(d,w)->manage(a,status)).setNegativeButton("重新核验",install);
            else dialog.setPositiveButton(R.string.dsh_install,install)
                .setNeutralButton(R.string.dsh_copy_setup,(d,w)->settings(a,status));
        }
        var window=StudioUi.privateDialog(dialog);
        visible=new WeakReference<>(window);
        window.show();
        a.controls.protect(window.getWindow().getDecorView());
        if(task!=null){
            TextView message=window.findViewById(android.R.id.message);
            if(message!=null)AcpPanel.follow(message,()->task==installing?waitText(task):null);
        }
    }
    private static void manage(StudioActivity a,TermuxPackage.Status status){
        if(!idle(a))return;
        var window=StudioUi.privateDialog(new AlertDialog.Builder(a).setTitle(R.string.dsh_setup)
            .setMessage(TermuxPackage.access(a)+"\n"+a.getString(R.string.dsh_grant))
            .setPositiveButton(R.string.dsh_copy_setup,(d,w)->settings(a,status))
            .setNeutralButton(R.string.dsh_disable,(d,w)->{
                if(!idle(a))return;
                a.getSharedPreferences("agent_driver",0).edit().remove(GRANT).remove(PI_GRANT).apply();
                notice=a.getString(R.string.dsh_disabled);show(a);
            }).setNegativeButton(android.R.string.cancel,null));
        window.show();
        a.controls.protect(window.getWindow().getDecorView());
    }
    private static String waitText(TermuxRunner.Ticket task){
        return task.label()+"\n\n后台命令不显示终端窗口。已有组件会复用。实际取决于网络。安装回执上限 7 分钟。收起后可重新选择 DSH 查看进度。停止等待不能终止已派发的下载。";
    }
    private static String error(Context app,TermuxRunner.Result r){
        if(r.state()==TermuxRunner.State.TIMEOUT)return app.getString(R.string.dsh_timeout);
        if(r.state()==TermuxRunner.State.PERMISSION_REQUIRED)return "未获得运行命令的许可。"+HELP;
        if(r.state()!=TermuxRunner.State.EXIT)return "Termux 无法启动或未接受命令。"+HELP;
        return switch(r.exitCode()){
            case 21 -> app.getString(R.string.dsh_network);
            case 22 -> "请检查 Termux 存储空间与目录权限。";
            case 23,24 -> app.getString(R.string.dsh_cache);
            case 25,28 -> app.getString(R.string.dsh_node);
            case 26 -> "缺少 Termux 安装工具。"+HELP;
            case 27 -> "该终端没有原生 ARM64 环境。";
            case 75 -> "SDK 未及时收到本机启动信息，未重发任务。";
            default -> app.getString(R.string.dsh_failed);
        }+"（exit="+r.exitCode()+"）";
    }
    private static void installed(Context app,TermuxPackage.Status status,String profile,TermuxRunner.Result r){
        installing=null;
        boolean ok=r.state()==TermuxRunner.State.EXIT&&r.exitCode()==0;
        boolean same=TermuxPackage.enabled(app)&&status.equals(TermuxPackage.inspect(app));
        var prefs=app.getSharedPreferences("agent_driver",0).edit().remove(WAITING);
        if(ok&&same)prefs.putLong(profile,status.updated());
        prefs.apply();
        notice=!same?"Termux 或授权已变化，旧回执已失效。":ok?app.getString(R.string.dsh_installed):error(app,r);
        var a=owner.get();
        var window=visible.get();
        if(a!=null&&idle(a)&&window!=null&&window.isShowing()){show(a);return;}
        if(window!=null&&window.isShowing())window.dismiss();
        if(a!=null&&idle(a))a.hint(notice);else returning=true;
    }

    static AgentDriver open(Context context){
        if(BuildConfig.DSH_STANDALONE){
            if(!(context instanceof StudioActivity editor)||!ready(editor))throw new IllegalStateException();
            try{return new DshDriver(new DshPeer(editor));}
            catch(RuntimeException blocked){
                // No SDK task was admitted. Only an explicit user action may open the signed Activity.
                standalone(editor,true);
                throw blocked;
            }
        }
        if(!(context instanceof StudioActivity a)||!ready(a))throw new IllegalStateException();
        try{
            var link=new AcpLink(true);
            var app=a.getApplicationContext();
            var issue=new java.util.concurrent.atomic.AtomicReference<String>();
            var ticket=TermuxRunner.startDsh(a,TermuxRunner.Mode.CONNECT,link,result->{
                if(result.state()!=TermuxRunner.State.EXIT||result.exitCode()!=0){
                    issue.compareAndSet(null,error(app,result));
                    link.close();
                }
            });
            // The command has already been sent. Accept its one-use proof immediately,
            // rather than spending that deadline preparing provider history.
            var connected=new java.util.concurrent.FutureTask<Socket>(link::pairing);
            new Thread(connected,"DSH-Pair").start();
            return new DshDriver(new DshDriver.Link(){
                final AtomicBoolean closed=new AtomicBoolean();
                public Socket pair()throws Exception{return connected.get();}
                public String stage(){
                    String error=failure();
                    if(error!=null)return error;
                    return switch(link.stage){
                        case PIN -> ticket.label()+" · 握手上限 20 秒";
                        case PROOF -> "核对本机身份";
                        default -> "Termux 已连接，正在准备请求";
                    };
                }
                public String failure(){
                    if(issue.get()!=null)return issue.get();
                    if("TIMEOUT".equals(link.reason()))return "Termux 未在 20 秒内完成连接。"+HELP;
                    if("PIN".equals(link.reason())||"PROTOCOL".equals(link.reason()))return "本机连接核验失败，请重新发送。";
                    return null;
                }
                public void close(){
                    if(closed.compareAndSet(false,true)){ticket.close();link.close();connected.cancel(true);}
                }
            });
        }catch(IOException problem){throw new IllegalStateException();}
    }
}
