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
        int reads,copies,stores,downloads,opens;
        boolean service;
        @Override boolean serviceAvailable(StudioActivity a){return service;}
        boolean login;
        @Override TermuxPackage.Status inspect(StudioActivity a){reads++;return status;}
        @Override void copy(StudioActivity a,String text){
            check(text.contains(AgySetup.SHA)&&text.contains("trap finish EXIT"),"integrity checks");
            if(login){
                check(link()==null&&text.contains(AgySetup.ARCHIVE)&&text.contains(AgySetup.URL)&&
                    text.contains("mv -nT")&&text.contains("--progress-bar")&&text.contains("--login")&&
                    !text.contains("/dev/tcp")&&!text.contains("PIN")&&!text.contains(">&3"),"offline preparation");
            }else{
                check(!text.contains("curl")&&!text.contains("--login")&&!text.contains(AgySetup.URL)&&
                    text.contains("OK START")&&text.contains("--sandbox")&&!text.contains(link().pin),"pair only");
            }
            copies++;
        }
        @Override android.content.ComponentName launcher(StudioActivity a){
            return new android.content.ComponentName(TermuxPackage.NAME,"com.termux.app.TermuxActivity");
        }
        @Override void open(StudioActivity a,Intent intent){
            if(Intent.ACTION_VIEW.equals(intent.getAction())){
                check(intent.hasCategory(Intent.CATEGORY_BROWSABLE)&&intent.getExtras()==null&&
                    status.state()==State.MISSING,"download without explicit browser action");
                if(TermuxPackage.STORE.equals(intent.getDataString()))stores++;
                else{
                    check("https://f-droid.org/repo/com.termux_1002.apk".equals(intent.getDataString()),"official download");
                    downloads++;
                }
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
    private void reveal(String tag)throws Exception{
        if(ui(()->button(tag)!=null&&!button(tag).isShown()))click("more");
        check(ui(()->button(tag)!=null&&button(tag).isShown()),"missing wizard action "+tag);
    }
    private void refresh(State state,long time)throws Exception{
        ui(()->{
            platform.status=new TermuxPackage.Status(state,time==0?"":"0.118.3",time);
            panel.onResume();return null;
        });
        test.waitForIdleSync();
    }
    private AcpLink start()throws Exception{
        int count=platform.copies;
        platform.login=false;
        reveal("connect");
        click("connect");
        var next=ui(this::link);
        check(next!=null&&!next.closed&&platform.copies==count+1&&!next.ready(),"pending pair");
        return next;
    }
    private void ended(AcpLink previous,String tag)throws Exception{
        test.awaitUi(()->previous.closed&&link()==null&&button(tag)!=null,"wizard reset "+tag);
        check(previous.listener.isClosed()&&!panel.ready(),"stale listener");
    }
    private void peer(String expected,String... phases)throws Exception{
        var current=start();
        try(var socket=new Socket("127.0.0.1",current.listener.getLocalPort())){
            socket.setSoTimeout(5000);
            var in=new BufferedReader(new InputStreamReader(socket.getInputStream(),US_ASCII));
            var out=new PrintWriter(new OutputStreamWriter(socket.getOutputStream(),US_ASCII),true);
            String challenge=null;
            if(phases.length==0)out.println("VF87 000000000X");
            else{
                out.println("VF87 "+current.pin);
                challenge=in.readLine();
                check(challenge!=null&&challenge.matches("[0-9a-f]{32}"),"local challenge");
            }
            for(String phase:phases){
                if(phase.equals("START")||phase.equals("BAD")){
                    try(var ctl=new Socket("127.0.0.1",current.listener.getLocalPort())){
                        ctl.setSoTimeout(5000);
                        var report=new PrintWriter(new OutputStreamWriter(ctl.getOutputStream(),US_ASCII),true);
                        report.println("REPORT "+(phase.equals("START")?challenge:"bad"));
                        out.println("START");
                        if(phase.equals("START")){
                            check("OK START".equals(in.readLine()),"setup phase");
                            report.println("EXIT 37");
                            check("END CLI".equals(new BufferedReader(new InputStreamReader(ctl.getInputStream(),US_ASCII)).readLine()),"cli exit");
                        }else check(in.readLine()==null,"untrusted reporter");
                    }
                }else out.println(phase);
            }
        }
        ended(current,"connect");
        check(ui(()->CodexUiChecks.text(root()).contains(expected)),"wrong recovery message "+expected);
    }
    // A long interactive installation never opens a listener or needs the
    // editor to survive. A later short exchange fails closed on socket loss.
    private void pausedPair()throws Exception{
        var current=start();
        try(var socket=new Socket("127.0.0.1",current.listener.getLocalPort())){
            socket.setSoTimeout(5000);
            var in=new BufferedReader(new InputStreamReader(socket.getInputStream(),US_ASCII));
            var out=new PrintWriter(new OutputStreamWriter(socket.getOutputStream(),US_ASCII),true);
            ui(()->{test.callActivityOnPause(a);return null;});
            try{
                ui(()->{((AlertDialog)value("dialog")).dismiss();return null;});
                out.println("VF87 "+current.pin);
                var challenge=in.readLine();
                check(challenge!=null&&challenge.matches("[0-9a-f]{32}"),"background challenge");
                socket.shutdownOutput();
                test.awaitUi(()->current.closed&&link()==null&&root()==null,"terminal loss while away");
            }finally{ui(()->{test.callActivityOnResume(a);return null;});}
        }
        ended(current,"connect");
        check(ui(()->CodexUiChecks.text(root()).contains("「终端回执」收到数据流结束")&&
            CodexUiChecks.text(root()).contains("[PROOF/EOF]")),"stale pairing state");
        report.putBoolean("wizardBackgroundLoss",true);
    }
    // Exercise the raw transport used by the optional SDK. No external service
    // or permission is involved. A final reply must survive a faster EXIT frame.
    private void directTransport()throws Exception{
        try(var active=new AcpLink(true)){
            int port=active.port();
            String nonce=active.autoSecret();
            check(nonce.matches("[0-9a-f]{32}"),"direct nonce");
            var open=new FutureTask<>(active::pairing);
            new Thread(open,"QA-Transport").start();
            try(var data=new Socket("127.0.0.1",port);var ctl=new Socket("127.0.0.1",port)){
                data.setSoTimeout(4000);ctl.setSoTimeout(4000);
                var in=new BufferedReader(new InputStreamReader(data.getInputStream(),US_ASCII));
                var out=new PrintWriter(new OutputStreamWriter(data.getOutputStream(),US_ASCII),true);
                var send=new PrintWriter(new OutputStreamWriter(ctl.getOutputStream(),US_ASCII),true);
                out.println("VF87 "+nonce);
                var challenge=in.readLine();
                check(challenge!=null&&TermuxPackage.digest(challenge.getBytes(US_ASCII)).equals(active.proof()),"direct challenge");
                send.println("REPORT "+challenge);
                out.println("START");
                check("OK START".equals(in.readLine()),"direct start");
                var paired=open.get(4,java.util.concurrent.TimeUnit.SECONDS);
                paired.setSoTimeout(4000);
                check(active.listener.isClosed()&&active.client==null,"no implicit ACP");
                out.println("last-reply");
                send.println("EXIT 0");
                check("END CLI".equals(new BufferedReader(new InputStreamReader(ctl.getInputStream(),US_ASCII)).readLine()),
                    "direct exit");
                check("last-reply".equals(new BufferedReader(new InputStreamReader(paired.getInputStream(),US_ASCII)).readLine())
                    &&active.exitCode==0,"preserve final data");
            }
        }
        report.putBoolean("verifiedRawTransport",true);
    }
    AcpLink run()throws Exception{
        TermuxPackageChecks.run();
        check(AcpPanel.next(true,false,false,false,false)==AcpPanel.Step.ACCESS&&
            AcpPanel.next(true,true,false,false,false)==AcpPanel.Step.INSTALL&&
            AcpPanel.next(true,true,false,true,false)==AcpPanel.Step.LOGIN&&
            AcpPanel.next(true,true,false,true,true)==AcpPanel.Step.CONNECT&&
            AcpPanel.next(true,true,false,false,true)==AcpPanel.Step.CONNECT&&
            AcpPanel.next(true,false,true,false,false)==AcpPanel.Step.MANUAL_LOGIN&&
            AcpPanel.next(false,false,false,false,true)==AcpPanel.Step.MANUAL_CONNECT,"guided next step");
        directTransport();
        panel=(AcpPanel)field(menus.panel,"acp");
        menus.ui.click("modePicker");menus.option("Agent · Antigravity");
        test.waitForIdleSync();
        ui(()->{
            var actual=TermuxPackage.inspect(a);
            if(actual.state()==State.MISSING){
                check(button("store")!=null&&button("download")!=null&&CodexUiChecks.text(root()).contains("前往 F-Droid")&&link()==null,
                    "store for absent Termux");
                report.putBoolean("wizardMissing",true);
            }else{
                check(TermuxPackage.directVersion(actual)&&!TermuxRunner.granted(a)&&!TermuxRunner.requested(a)&&
                    button("store")==null&&button("download")==null&&button("access")!=null&&link()==null,"existing clean Termux");
                report.putBoolean("wizardUnprivileged",true);
            }
            var f=AcpPanel.class.getDeclaredField("platform");f.setAccessible(true);f.set(panel,platform);
            return null;
        });
        ui(()->{
            var restored=new AcpPanel(a,(StudioUi)field(a,"ui"),()->{});
            check(restored.selected&&!restored.ready()&&field(restored,"link")==null,"unsafe restart");
            restored.close();return null;
        });
        report.putBoolean("wizardRestart",true);
        refresh(State.MISSING,0);
        check(platform.downloads==0&&platform.stores==0,"automatic download");
        click("download");
        click("store");
        check(platform.downloads==1&&platform.stores==1&&platform.copies==0,"installer entry");
        refresh(State.CONFLICT,1);
        check(ui(()->root()!=null&&button("download")==null&&button("store")==null&&
            button("login")==null&&button("connect")==null&&link()==null),"mixed signing");
        refresh(State.READY,2);
        check(ui(()->button("access")==null&&button("login")!=null&&button("autoConnect")==null&&
            CodexUiChecks.text(root()).contains("命令服务不可用")),"service unavailable keeps manual path");
        platform.service=true;
        refresh(State.READY,2);
        check(ui(()->button("more").isShown()&&!button("login").isShown()&&
            button("connect").isShown()!=button("access").isShown()),"collapsed setup");
        click("more");
        check(ui(()->button("login").isShown()&&button("connect").isShown()&&button("access").isShown()
            &&platform.copies==0&&link()==null&&value("ticket")==null),"more did not dispatch");
        click("access");
        check(ui(()->button("config")!=null&&button("grant")!=null&&button("manual")!=null&&
            CodexUiChecks.text(root()).contains("任意命令")&&link()==null&&platform.copies==0),"explicit external consent");
        click("manual");
        check(!TermuxRunner.granted(a)&&!TermuxRunner.requested(a)&&ui(()->button("autoConnect")==null),"manual fallback");
        report.putBoolean("wizardExplicitConsent",true);
        platform.login=true;
        reveal("login");
        click("login");
        check(ui(()->link()==null&&button("launch")!=null&&button("connect")!=null&&!button("copy").isShown()),"setup without ticket");
        reveal("copy");
        click("copy");
        ui(()->{test.callActivityOnPause(a);test.callActivityOnResume(a);return null;});
        check(ui(()->link()==null&&button("connect")!=null&&platform.copies==2),"setup survives return");
        report.putBoolean("wizardOfflineSetup",true);
        var cancelled=start();
        check(platform.opens==0,"unexpected external launch");
        reveal("copy");
        click("copy");
        check(platform.copies==4&&ui(this::link)==cancelled,"copy replaced pending request");
        click("launch");
        check(platform.opens==1,"launch trusted terminal");
        ui(()->{test.callActivityOnPause(a);test.callActivityOnResume(a);return null;});
        check(ui(this::link)==cancelled&&platform.copies==4,"unchanged foreground return");
        click("cancel");ended(cancelled,"connect");
        report.putBoolean("wizardCancel",true);

        var updated=start();
        refresh(State.READY,3);ended(updated,"connect");
        var deleted=start();
        refresh(State.MISSING,0);ended(deleted,"store");
        refresh(State.READY,4);
        report.putBoolean("wizardPackageChanges",true);
        peer("配对码不正确");
        peer("连接步骤不匹配","DOWNLOAD");
        pausedPair();
        peer("连接步骤不匹配","BAD");
        peer("先收到 CLI 退出回执","START");
        report.putBoolean("wizardExitReceipt",true);
        report.putBoolean("wizardRecovery",true);
        check(platform.stores==1&&platform.downloads==1&&platform.opens==1,"implicit install or launch");
        return start();
    }
}
