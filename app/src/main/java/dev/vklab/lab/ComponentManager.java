package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.provider.Settings;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/** Human-only component inventory. The updater owns verification and the system installation flow. */
final class ComponentManager {
    private static final int PICK=0x6e34;
    private final StudioActivity a;
    private AlertDialog dialog;
    private boolean returning;
    private boolean reconnecting;
    AlertDialog required(String kind,int text){
        if(!enabled()||!a.foreground()||a.controls.clicking()||a.operator.active())return null;
        present(new AlertDialog.Builder(a).setTitle(title(kind)).setMessage(text)
            .setNegativeButton(android.R.string.cancel,null)
            .setPositiveButton(R.string.manage_components,(d,w)->show()));
        return dialog;
    }
    boolean probing(){return reconnecting;}
    // A manual retry verifies only the service. It never opens a project, model or API request.
    void reconnect(String kind){
        if(reconnecting||!enabled()||!a.foreground()||a.controls.clicking()||a.operator.active()||
            !RuntimeGate.failed(a,kind))return;
        reconnecting=true;
        a.feedbackPanel().refreshConnection();
        a.hint(a.getString(R.string.component_connecting));
        new Thread(()->{
            boolean success=false;
            try(var lease="runtime".equals(kind)?RuntimeGate.open(a):DshSetup.probe(a)){success=true;}
            catch(Exception failure){RuntimeGate.lost(a,kind);}
            boolean connected=success;
            a.runOnUiThread(()->{
                reconnecting=false;
                if(a.isFinishing()||a.isDestroyed())return;
                a.feedbackPanel().refreshConnection();
                if(a.foreground())a.hint(a.getString(!connected||RuntimeGate.failed(a,kind)?
                    R.string.component_disconnected:R.string.component_connected));
            });
        },"Runtime connection").start();
    }
    private String picking;
    private Uri pending;
    private record Action(String label,Runnable run){}

    ComponentManager(StudioActivity a){this.a=a;}
    static boolean enabled(){return BuildConfig.CLI_RUNTIME&&!BuildConfig.PLAY;}
    boolean visible(){return dialog!=null&&dialog.isShowing();}
    void pause(){if(dialog!=null)dialog.dismiss();dialog=null;}
    private boolean idle(){
        return enabled()&&a.updateIdle()&&"idle".equals(a.updates.stage())&&!LocalModel.busy();
    }
    void resume(){
        if(!returning||!a.foreground())return;
        returning=false;
        var kind=picking;
        var uri=pending;
        pending=null;picking=null;
        if(!idle()){a.hint(a.getString(R.string.manage_busy));return;}
        if(kind!=null&&uri!=null)a.updates.component(kind,uri);
        else show();
    }
    boolean result(int request,int result,Intent data){
        if(request!=PICK)return false;
        if(picking==null||returning)return true;
        pending=result==android.app.Activity.RESULT_OK&&data!=null?data.getData():null;
        returning=true;
        a.getWindow().getDecorView().post(this::resume);
        return true;
    }
    private void choose(String kind){
        var pick=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        picking=kind;
        try{a.startActivityForResult(pick,PICK);}
        catch(RuntimeException failure){picking=null;a.hint(a.getString(R.string.component_file_invalid));}
    }
    private void present(AlertDialog.Builder builder){
        pause();
        var next=StudioUi.privateDialog(builder);
        dialog=next;
        next.setOnDismissListener(d->{if(dialog==next)dialog=null;});
        next.show();
        var decor=next.getWindow().getDecorView();
        a.controls.protect(decor);
        decor.setFilterTouchesWhenObscured(true);
    }
    private void page(String title,String note,List<Action> actions,boolean back){
        var head=new LinearLayout(a);
        head.setOrientation(LinearLayout.VERTICAL);
        int pad=Math.round(20*a.getResources().getDisplayMetrics().density);
        head.setPadding(pad,pad,pad,pad/3);
        var h=new TextView(a);
        h.setText(title);h.setTextSize(19);h.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        head.addView(h);
        var message=new TextView(a);
        message.setPadding(0,pad/2,0,0);message.setText(note);message.setTextSize(14);
        head.addView(message);
        var box=new AlertDialog.Builder(a).setCustomTitle(head)
            .setItems(actions.stream().map(Action::label).toArray(String[]::new),null)
            .setNegativeButton(back?R.string.manage_back:R.string.ui_close,null);
        present(box);
        var owner=dialog;
        if(back)owner.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v->{
            if(dialog==owner&&owner.isShowing()&&idle())show();
        });
        owner.getListView().setOnItemClickListener((parent,v,i,id)->{
            if(dialog!=owner||!owner.isShowing()||!idle()||i<0||i>=actions.size())return;
            pause();
            actions.get(i).run().run();
        });
    }
    private String title(String kind){
        return switch(kind){
            case "runtime" -> "Codex CLI · "+a.getString(R.string.runtime_download_title);
            case "tools" -> a.getString(R.string.tools_download_title);
            case "dsh" -> "DeepSeek Harness";
            default -> throw new IllegalArgumentException();
        };
    }
    private String size(long bytes){return android.text.format.Formatter.formatFileSize(a,bytes);}
    private String status(String kind,RuntimeManager.Status state,RuntimeManager.Entry entry){
        if(state.code()==0)return a.getString(R.string.manage_missing)+(entry==null?"":" · "+size(entry.size()));
        if(!state.trusted())return a.getString(R.string.manage_untrusted);
        if(!state.enabled())return a.getString(R.string.component_disabled);
        if(entry!=null&&state.code()<entry.versionCode())return a.getString(R.string.component_upgrade_available,state.code(),entry.versionCode());
        if(entry!=null&&state.code()>entry.versionCode())return a.getString(R.string.component_newer,state.code());
        if(RuntimeGate.failed(a,kind))return a.getString(R.string.component_disconnected);
        if("dsh".equals(kind)&&DshSetup.firstUse(a)||"runtime".equals(kind)&&!RuntimePeer.canBind(a))
            return a.getString(R.string.component_inactive);
        return a.getString(R.string.manage_installed,state.code());
    }
    void show(){
        if(!idle()){if(a.foreground()&&!a.controls.clicking())a.hint(a.getString(R.string.manage_busy));return;}
        var rows=new ArrayList<Action>();
        for(String kind:List.of("runtime","dsh")){
            var version=RuntimeManager.installed(a,kind);
            var expected=RuntimeManager.expected(a,kind);
            rows.add(new Action(title(kind)+"\n"+status(kind,version,expected),()->detail(kind)));
        }
        var legacy=RuntimeManager.installed(a,"tools");
        if(legacy.trusted()&&legacy.code()==1)
            rows.add(new Action(title("tools")+"\n"+status("tools",legacy,null),()->detail("tools")));
        if(BuildConfig.LOCAL_4B){
            int state=LocalModel.ready(a)?R.string.manage_ready:
                LocalModel.hasFile(a)?R.string.local_verify:R.string.manage_missing;
            rows.add(new Action(a.getString(R.string.local_model_title)+" · "+a.getString(state),this::model));
        }
        rows.add(new Action(a.getString(R.string.component_cache),this::clear));
        page(a.getString(R.string.manage_components),a.getString(R.string.component_retention),rows,false);
    }
    private void clear(){
        present(new AlertDialog.Builder(a).setTitle(R.string.component_cache)
            .setMessage(R.string.component_cache_confirm)
            .setNegativeButton(android.R.string.cancel,null)
            .setPositiveButton(R.string.component_cache,(d,w)->{
                if(!idle())return;
                a.hint(a.getString(a.updates.clearComponents()?R.string.component_cache_done:R.string.component_cache_failed));
            }));
    }
    private void model(){
        var f=LocalModel.file(a);
        long bytes=f.length()+new java.io.File(f.getPath()+".partial").length();
        present(new AlertDialog.Builder(a).setTitle(R.string.local_model_title)
            .setMessage((bytes>0?a.getString(R.string.manage_bytes_model,size(bytes))+"\n\n":"")+a.getString(R.string.manage_model))
            .setNegativeButton(R.string.manage_back,(d,w)->show()));
    }
    private void detail(String kind){
        var state=RuntimeManager.installed(a,kind);
        var entry=RuntimeManager.expected(a,kind);
        var actions=new ArrayList<Action>();
        String info=status(kind,state,entry);
        boolean legacy="tools".equals(kind);
        if(legacy&&(!state.trusted()||state.code()!=1)){show();return;}
        if(!legacy&&(state.code()==0||state.trusted()&&entry!=null&&state.code()<entry.versionCode())){
            if(entry!=null)actions.add(new Action(a.getString(R.string.component_local,size(entry.size())),()->choose(kind)));
            if(BuildConfig.CHECK_UPDATES)actions.add(new Action(a.getString(R.string.component_download),()->a.updates.component(kind)));
            info+="\n"+a.getString(R.string.component_source);
        }
        if(state.trusted()){
            if(!legacy&&state.enabled()&&RuntimeGate.failed(a,kind))
                actions.add(new Action(a.getString(R.string.component_reconnect),()->reconnect(kind)));
            actions.add(new Action(a.getString(R.string.component_details),()->settings(kind,state)));
            actions.add(new Action(a.getString(R.string.component_notice_export),()->a.componentNotices.export(a,kind)));
            try{
                var app=a.getPackageManager().getApplicationInfo(state.packageName(),PackageManager.MATCH_DISABLED_COMPONENTS);
                if(state.uid()==app.uid&&app.sourceDir!=null){
                    long bytes=new java.io.File(app.sourceDir).length();
                    if(bytes>0)info+="\n"+a.getString(R.string.manage_bytes_apk,size(bytes));
                }
            }catch(PackageManager.NameNotFoundException|RuntimeException ignored){}
            info+="\n"+a.getString(switch(kind){
                case "runtime" -> R.string.manage_runtime;
                case "tools" -> RuntimeManager.installed(a,"runtime").code()==14
                        ?R.string.manage_tools_upgrade:R.string.manage_tools;
                default -> R.string.component_dsh;
            });
        }else if(state.code()<0)info+="\n"+a.getString(R.string.component_mismatch);
        info+="\n"+state.packageName();
        page(title(kind),info,actions,true);
    }
    private void settings(String kind,RuntimeManager.Status state){
        if(!state.equals(RuntimeManager.installed(a,kind))){show();return;}
        var intent=new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.fromParts("package",state.packageName(),null));
        try{
            var pm=a.getPackageManager();
            var target=pm.resolveActivity(intent,PackageManager.MATCH_SYSTEM_ONLY|PackageManager.MATCH_DEFAULT_ONLY);
            if(target==null||target.activityInfo==null||!target.activityInfo.exported){
                a.hint(a.getString(R.string.manage_no_settings));return;
            }
            intent.setClassName(target.activityInfo.packageName,target.activityInfo.name);
            returning=true;
            a.startActivity(intent);
        }catch(RuntimeException blocked){returning=false;a.hint(a.getString(R.string.manage_no_settings));}
    }
}
