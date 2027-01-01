package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import java.io.*;
import java.net.Socket;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static dev.vklab.lab.StudioAiChecks.*;
import static dev.vklab.lab.TermuxPackage.State;

/** Real wizard and loopback. No external activity, account, clipboard or package changes. */
final class AcpWizardChecks {
    private final StudioAiChecks test;
    private final StudioActivity a;
    private final Bundle report;
    private final CodexUiChecks menus;
    private AcpPanel panel;
    private final Fake platform=new Fake();

    AcpWizardChecks(StudioAiChecks test,StudioActivity a,Bundle report,CodexUiChecks menus){
        this.test=test;this.a=a;this.report=report;this.menus=menus;
    }
    private final class Fake extends AcpPanel.Platform {
        TermuxPackage.Status status=new TermuxPackage.Status(State.MISSING,"",0);
        int reads,copies,stores,opens;
        boolean login;
        @Override TermuxPackage.Status inspect(StudioActivity a){reads++;return status;}
        @Override void copy(StudioActivity a,String text){
            check(text.contains(AcpLink.SHA)&&text.contains(AgySetup.ARCHIVE)&&text.contains(AgySetup.URL)&&
                text.contains("mv -nT")&&text.contains("--progress-bar")&&text.contains("trap finish EXIT")&&
                text.contains("step DOWNLOAD")&&text.contains("fail ACK")&&text.contains("--sandbox")&&text.contains("--login")==login&&!text.contains(link().pin),"wizard command");
            copies++;
        }
        @Override android.content.ComponentName launcher(StudioActivity a){
            return new android.content.ComponentName(TermuxPackage.NAME,"com.termux.app.TermuxActivity");
        }
        @Override void open(StudioActivity a,Intent intent){
            if(Intent.ACTION_VIEW.equals(intent.getAction())){
                check(intent.hasCategory(Intent.CATEGORY_BROWSABLE)&&TermuxPackage.STORE.equals(intent.getDataString()),"store destination");
                stores++;
            }else{
                check(Intent.ACTION_MAIN.equals(intent.getAction())&&intent.hasCategory(Intent.CATEGORY_LAUNCHER)&&
                    launcher(a).equals(intent.getComponent())&&TermuxPackage.NAME.equals(intent.getPackage())&&intent.getExtras()==null,"terminal destination");
                opens++;
            }
        }
    }
    private <T>T ui(Callable<T> work)throws Exception{
        var call=new FutureTask<>(work);test.runOnMainSync(call);return call.get();
    }
    private Object value(String name){
        try{return field(panel,name);}catch(Exception failure){throw new AssertionError(failure);}
    }
    private AcpLink link(){return (AcpLink)value("link");}
    private View root(){
        var dialog=(AlertDialog)value("dialog");
        return dialog==null||!dialog.isShowing()?null:dialog.getWindow().getDecorView();
    }
    private View button(String tag){var view=root();return view==null?null:view.findViewWithTag(tag);}
    private void click(String tag)throws Exception{
        report.putString("step","wizard "+tag);
        test.waitForIdleSync();
        ui(()->{
            var v=button(tag);
            check(value("platform")==platform&&platform.reads>0&&v!=null&&v.isShown()&&v.isEnabled()&&v.performClick(),
                "wizard click "+tag);
            return null;
        });
    }
    private void refresh(State state,long time)throws Exception{
        ui(()->{
            platform.status=new TermuxPackage.Status(state,time==0?"":"0.119",time);
            panel.onResume();return null;
        });
        test.waitForIdleSync();
    }
    private AcpLink start(boolean login)throws Exception{
        int count=platform.copies;
        platform.login=login;
        click(login?"login":"connect");
        var next=ui(this::link);
        check(next!=null&&!next.closed&&platform.copies==count+1&&!next.ready(),"pending pair");
        return next;
    }
    private void ended(AcpLink previous,String tag)throws Exception{
        test.awaitUi(()->previous.closed&&link()==null&&button(tag)!=null,"wizard reset "+tag);
        check(previous.listener.isClosed()&&!panel.ready(),"stale listener");
    }
    private void peer(String expected,String... phases)throws Exception{
        var current=start(true);
        try(var socket=new Socket("127.0.0.1",current.listener.getLocalPort())){
            socket.setSoTimeout(5000);
            var in=new BufferedReader(new InputStreamReader(socket.getInputStream(),US_ASCII));
            var out=new PrintWriter(new OutputStreamWriter(socket.getOutputStream(),US_ASCII),true);
            if(phases.length==0)out.println("VF82 000000000X");
            else{
                out.println("VF82 "+current.pin);
                var challenge=in.readLine();
                check(challenge!=null&&challenge.matches("[0-9a-f]{32}"),"local challenge");
            }
            for(String phase:phases){
                out.println(phase);
                if(!phase.startsWith("ERROR "))check("OK".equals(in.readLine()),"setup phase "+phase);
            }
        }
        ended(current,"connect");
        check(ui(()->CodexUiChecks.text(root()).contains(expected)),"wrong recovery message "+expected);
    }
    // The editor can be backgrounded throughout PIN entry and confirmation.
    // Losing the terminal after its download request must replace any earlier
    // MISSING prompt on return, even if Android had removed the old window.
    private void pausedDownload()throws Exception{
        var current=start(false);
        try(var socket=new Socket("127.0.0.1",current.listener.getLocalPort())){
            socket.setSoTimeout(5000);
            var in=new BufferedReader(new InputStreamReader(socket.getInputStream(),US_ASCII));
            var out=new PrintWriter(new OutputStreamWriter(socket.getOutputStream(),US_ASCII),true);
            ui(()->{test.callActivityOnPause(a);return null;});
            try{
                ui(()->{((AlertDialog)value("dialog")).dismiss();return null;});
                out.println("VF82 "+current.pin);
                var challenge=in.readLine();
                check(challenge!=null&&challenge.matches("[0-9a-f]{32}"),"background challenge");
                for(String step:new String[]{"MISSING","DOWNLOAD"}){
                    out.println(step);
                    check("OK".equals(in.readLine()),"missing background ACK");
                }
                socket.shutdownOutput();
                test.awaitUi(()->current.closed&&link()==null&&root()==null,"terminal loss while away");
            }finally{ui(()->{test.callActivityOnResume(a);return null;});}
        }
        ended(current,"connect");
        check(ui(()->CodexUiChecks.text(root()).contains("连接已中断（下载与校验）")),"stale download state");
        report.putBoolean("wizardBackgroundLoss",true);
    }
    AcpLink run()throws Exception{
        TermuxPackageChecks.run();
        panel=(AcpPanel)field(menus.panel,"acp");
        menus.ui.click("modePicker");menus.option("Agent · Antigravity");
        test.waitForIdleSync();
        ui(()->{
            check(button("store")!=null&&CodexUiChecks.text(root()).contains("前往 F-Droid")&&link()==null,
                "requires empty Termux fixture");
            var f=AcpPanel.class.getDeclaredField("platform");f.setAccessible(true);f.set(panel,platform);
            return null;
        });
        report.putBoolean("wizardMissing",true);
        ui(()->{
            var restored=new AcpPanel(a,(StudioUi)field(a,"ui"),()->{});
            check(restored.selected&&!restored.ready()&&field(restored,"link")==null,"unsafe restart");
            restored.close();return null;
        });
        report.putBoolean("wizardRestart",true);
        refresh(State.MISSING,0);
        click("store");
        check(platform.stores==1&&platform.copies==0,"installer entry");
        refresh(State.CONFLICT,1);
        check(ui(()->root()!=null&&button("login")==null&&button("connect")==null&&link()==null),"mixed signing");
        refresh(State.READY,2);
        var cancelled=start(true);
        check(platform.opens==0,"unexpected external launch");
        click("copy");
        check(platform.copies==2&&ui(this::link)==cancelled,"copy replaced pending request");
        click("launch");
        check(platform.opens==1,"launch trusted terminal");
        ui(()->{test.callActivityOnPause(a);test.callActivityOnResume(a);return null;});
        check(ui(this::link)==cancelled&&platform.copies==2,"unchanged foreground return");
        click("cancel");ended(cancelled,"connect");
        report.putBoolean("wizardCancel",true);

        var updated=start(false);
        refresh(State.READY,3);ended(updated,"connect");
        var deleted=start(false);
        refresh(State.MISSING,0);ended(deleted,"store");
        refresh(State.READY,4);
        report.putBoolean("wizardPackageChanges",true);
        peer("配对码不正确");
        peer("未同意下载","MISSING","ERROR DECLINED");
        peer("等待下载确认超时","MISSING","ERROR INPUT");
        peer("连接已中断（等待安装确认）","MISSING");
        peer("终端未收到有效响应","MISSING","DOWNLOAD","ERROR ACK");
        peer("Google 下载失败","OTHER","DOWNLOAD","ERROR NETWORK");
        pausedDownload();
        peer("官方版本或摘要不匹配","FOUND","ERROR VERSION");
        peer("Google 登录未完成","OTHER","DOWNLOAD","VERIFIED","LOGIN","ERROR LOGIN");
        peer("连接已中断","FOUND","VERIFIED","LOGIN","START");
        report.putBoolean("wizardRecovery",true);
        check(platform.stores==1&&platform.opens==1,"implicit install or launch");
        return start(false);
    }
}
