package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.net.Socket;
import java.util.concurrent.atomic.AtomicBoolean;

/** DSH uses the existing Termux permission and direct-launch preference.
 * A separate local consent binds this profile to the inspected Termux installation.
 * Setup never launches a prompt. Sending never installs or requests permission. */
final class DshSetup {
    private DshSetup(){}
    private static final String GRANT="dsh_sdk_040_rc2";
    private static TermuxRunner.Ticket installing; // UI thread only

    static String[] direct(TermuxRunner.Mode mode,AcpLink link,Context context){
        if(mode==null||mode==TermuxRunner.Mode.LOGIN||(mode==TermuxRunner.Mode.CONNECT)!=(link!=null))
            throw new IllegalArgumentException();
        return DshCommand.direct(mode==TermuxRunner.Mode.INSTALL,link,context);
    }
    private static boolean idle(StudioActivity a){
        return BuildConfig.CLI_RUNTIME&&!BuildConfig.PLAY&&!a.isFinishing()&&!a.isDestroyed()&&
            a.foreground()&&!a.controls.clicking()&&!a.operator.active()&&ApiVendor.selected==ApiVendor.DEEPSEEK;
    }
    private static boolean enabled(StudioActivity a){
        return TermuxRunner.granted(a)&&a.getSharedPreferences("agent_driver",0).getBoolean("termux_direct",false);
    }
    static boolean ready(StudioActivity a){
        if(installing!=null||!idle(a)||!enabled(a)||!TermuxRunner.available(a))return false;
        var status=TermuxPackage.inspect(a);
        return status.state()==TermuxPackage.State.READY&&status.updated()>0&&
            a.getSharedPreferences("agent_driver",0).getLong(GRANT,-1)==status.updated();
    }
    private static void visit(StudioActivity a,Intent intent){
        if(!idle(a))return;
        try{a.startActivity(intent);}
        catch(RuntimeException denied){a.hint(a.getString(R.string.dsh_failed));}
    }
    static void show(StudioActivity a){
        if(!idle(a))return;
        if(installing!=null){a.hint(a.getString(R.string.dsh_installing));return;}
        var status=TermuxPackage.inspect(a);
        var prefs=a.getSharedPreferences("agent_driver",0);
        String intro=a.getString(R.string.dsh_privacy)+"\n\n";
        var dialog=new AlertDialog.Builder(a).setTitle(R.string.dsh_setup).setNegativeButton(android.R.string.cancel,null);
        if(!TermuxRunner.available(a)){
            dialog.setMessage(intro+a.getString(R.string.dsh_platform))
                .setPositiveButton("F-Droid",(d,w)->visit(a,new Intent(Intent.ACTION_VIEW,Uri.parse(TermuxPackage.STORE))));
        }else if(!enabled(a)){
            dialog.setMessage(intro+a.getString(R.string.dsh_grant))
                .setNeutralButton(R.string.dsh_copy_setup,(d,w)->{
                    if(!idle(a)||!status.equals(TermuxPackage.inspect(a)))return;
                    try{new AcpPanel.Platform().configure(a,status);}
                    catch(RuntimeException failure){a.hint(a.getString(R.string.dsh_failed));}
                });
            if(TermuxRunner.granted(a)||!TermuxRunner.requested(a))
                dialog.setPositiveButton(R.string.dsh_consent,(d,w)->{
                    if(!idle(a)||!status.equals(TermuxPackage.inspect(a)))return;
                    prefs.edit().putBoolean("termux_direct",true).apply();
                    if(TermuxRunner.granted(a)){show(a);return;}
                    try{TermuxRunner.request(a);}
                    catch(RuntimeException problem){a.hint(a.getString(R.string.dsh_failed));}
                });
            else dialog.setPositiveButton(R.string.dsh_permissions,(d,w)->visit(a,new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:"+a.getPackageName()))));
        }else{
            dialog.setMessage(intro+a.getString(R.string.dsh_size))
                .setPositiveButton(R.string.dsh_install,(d,w)->{
                    if(!idle(a)||!enabled(a)||installing!=null||!status.equals(TermuxPackage.inspect(a)))return;
                    prefs.edit().remove(GRANT).apply();
                    a.hint(a.getString(R.string.dsh_installing));
                    var owner=new WeakReference<>(a);
                    installing=TermuxRunner.startDsh(a,TermuxRunner.Mode.INSTALL,null,r->installed(owner,status,r));
                });
            if(ready(a))dialog.setNeutralButton(R.string.dsh_disable,(d,w)->{
                if(!idle(a))return;
                prefs.edit().remove(GRANT).apply();
                a.hint(a.getString(R.string.dsh_disabled));
            });
        }
        var window=StudioUi.privateDialog(dialog);
        window.show();
        a.controls.protect(window.getWindow().getDecorView());
    }
    private static void installed(WeakReference<StudioActivity> owner,TermuxPackage.Status status,TermuxRunner.Result r){
        installing=null;
        var a=owner.get();
        if(a==null||a.isFinishing()||a.isDestroyed())return;
        int message=R.string.dsh_failed;
        if(r.state()==TermuxRunner.State.TIMEOUT)message=R.string.dsh_timeout;
        if(r.state()==TermuxRunner.State.EXIT)message=switch(r.exitCode()){
            case 0 -> {
                if(!enabled(a)||!status.equals(TermuxPackage.inspect(a)))yield R.string.dsh_failed;
                a.getSharedPreferences("agent_driver",0).edit().putLong(GRANT,status.updated()).apply();
                yield R.string.dsh_installed;
            }
            case 21 -> R.string.dsh_network;
            case 23,24 -> R.string.dsh_cache;
            case 25,28 -> R.string.dsh_node;
            default -> R.string.dsh_failed;
        };
        if(a.foreground())a.hint(a.getString(message));
    }

    static AgentDriver open(Context context){
        if(!(context instanceof StudioActivity a)||!ready(a))throw new IllegalStateException();
        try{
            var link=new AcpLink(true);
            var ticket=TermuxRunner.startDsh(a,TermuxRunner.Mode.CONNECT,link,result->{
                if(result.state()!=TermuxRunner.State.EXIT||result.exitCode()!=0)link.close();
            });
            return new DshDriver(new DshDriver.Link(){
                final AtomicBoolean closed=new AtomicBoolean();
                public Socket pair()throws IOException{return link.pairing();}
                public void close(){
                    if(closed.compareAndSet(false,true)){ticket.close();link.close();}
                }
            });
        }catch(IOException problem){throw new IllegalStateException();}
    }
}
