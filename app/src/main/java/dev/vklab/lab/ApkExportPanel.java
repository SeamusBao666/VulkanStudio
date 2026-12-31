package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.text.InputType;
import android.view.View;
import android.widget.*;
import android.view.WindowManager;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Manual signing and document selection. Neither dialog nor key names enter StudioControls. */
final class ApkExportPanel {
    static final int SAVE=0x3121, REPLACE=0x3122, SOURCES=0x3123, KEEP=0x3124, KEEP_REPLACE=0x3125;
    private boolean busy,building;
    boolean building(){return building;}
    String stage(){
        if(cancelled&&busy)return "cancelling";
        if(building)return "building";
        if(awaiting!=0)return "system";
        if(busy)return "processing";
        if(signing!=null)return "signing";
        if(pending!=null)return "ready";
        return progress!=null?"review":"idle";
    }
    private int awaiting;
    private String packageName;
    private boolean compatible,cleanInstall,replaceOnInstall;
    private AlertDialog signing;
    private static boolean swept;
    private final StudioActivity host;
    private volatile ApkExport compiler;
    private volatile boolean cancelled;
    private volatile Path root;
    private AlertDialog progress;
    private File pending;
    private RunDocuments transfer;

    ApkExportPanel(StudioActivity host){this.host=host;}
    // Only private export directories. A process may have died in the picker or during a build.
    void cleanup(){
        if(swept)return;
        swept=true;
        File[] stale=host.getCacheDir().listFiles(f->f.getName().matches("studio-apk-[0-9]+"));
        if(stale!=null&&stale.length>0)new Thread(()->{
            for(File file:stale)try{RunFiles.erase(file.toPath());}catch(IOException ignored){}
        },"Studio-APK-stale").start();
    }
    private File recovery(){return host.getFileStreamPath("apk-restore.apk");}

    void show(){
        if(busy||progress!=null||signing!=null||pending!=null)return;
        if(recovery().isFile()){
            progress=new AlertDialog.Builder(host).setTitle(R.string.apk_recover)
                .setMessage(R.string.apk_recover_notice)
                .setPositiveButton(R.string.apk_local,(d,i)->{
                    progress=null;
                    cancelled=false;
                    pending=recovery();
                    pick(SAVE);
                }).setNegativeButton(R.string.ui_cancel,(d,i)->done(null))
                .setNeutralButton(R.string.apk_export,(d,i)->{progress=null;configure();})
                .setOnCancelListener(d->done(null)).show();
        }else configure();
    }
    static ScrollView formScroll(android.content.Context context){
        var scroll=new ScrollView(context);
        scroll.setVerticalScrollBarEnabled(true);
        scroll.setScrollbarFadingEnabled(false);
        scroll.setScrollBarStyle(View.SCROLLBARS_INSIDE_INSET);
        int width=Math.round(5*context.getResources().getDisplayMetrics().density);
        var thumb=new android.graphics.drawable.GradientDrawable();
        thumb.setColor(0xff32ad9a);
        thumb.setSize(width,width);
        thumb.setCornerRadius(width);
        scroll.setScrollBarSize(width);
        scroll.setVerticalScrollbarThumbDrawable(thumb);
        scroll.setVerticalScrollbarTrackDrawable(new android.graphics.drawable.ColorDrawable(0x2427ab98));
        return scroll;
    }
    private void configure(){
        Project p=host.current().copy();
        var box=new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad=Math.round(20*host.getResources().getDisplayMetrics().density);
        box.setPadding(pad,pad/2,pad,0);
        var scroll=formScroll(host);
        scroll.addView(box);
        String suffix=Protocol.hash(p.name).substring(0,10);
        EditText title=field(box,R.string.apk_title,p.name);
        EditText id=field(box,R.string.apk_id,"dev.example.app"+suffix);
        EditText version=field(box,R.string.apk_version,"1.0");
        EditText number=field(box,R.string.apk_code,"1");
        number.setInputType(InputType.TYPE_CLASS_NUMBER);
        String local;
        try{local=LocalClang.targetAbi();}catch(IOException e){failure(e);return;}
        var targetLabel=new TextView(host);
        targetLabel.setText(R.string.apk_targets);
        box.addView(targetLabel);
        var targets=new LinkedHashMap<String,CheckBox>();
        for(String abi:ApkExport.ABIS){
            var choice=new CheckBox(host);
            choice.setText(abi.equals(local)?host.getString(R.string.apk_local_abi,abi):abi);
            choice.setChecked(abi.equals(local));
            targets.put(abi,choice);
            box.addView(choice);
        }
        var force=new CheckBox(host);
        force.setText(R.string.build_force_export);
        box.addView(force);
        final ApkManifestPanel manifest;
        try{manifest=new ApkManifestPanel(host,p,box);}
        catch(IOException e){failure(e);return;}
        var icons=new ArrayList<String>();
        icons.add(host.getString(R.string.apk_default_icon));
        for(String path:p.files.keySet())if(Project.imageFile(path))icons.add(path);
        Spinner icon=choose(box,icons);
        var aliases=new ArrayList<String>();
        aliases.add(host.getString(R.string.apk_new_key));
        try{
            for(String key:Collections.list(ApkExport.keys().aliases()))
                if(key.startsWith(ApkExport.PREFIX))aliases.add(key.substring(ApkExport.PREFIX.length()));
            Collections.sort(aliases.subList(1,aliases.size()));
        }catch(Exception e){failure(e);return;}
        Spinner key=choose(box,aliases);
        EditText name=field(box,R.string.apk_alias,"app-"+suffix);
        key.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
            public void onItemSelected(AdapterView<?> parent,View v,int pos,long row){
                name.setVisibility(pos==0?View.VISIBLE:View.GONE);
            }
            public void onNothingSelected(AdapterView<?> parent){}
        });
        if(aliases.contains("app-"+suffix))key.setSelection(aliases.indexOf("app-"+suffix));
        var note=new TextView(host);
        note.setText(host.getString(R.string.apk_note,host.getString(R.string.build_save_notice)));
        box.addView(note);
        var dialog=StudioUi.safeDialog(new AlertDialog.Builder(host).setTitle(R.string.apk_export).setView(scroll)
                .setNegativeButton(android.R.string.cancel,null).setPositiveButton(R.string.apk_sign,null),false);
        signing=dialog;
        dialog.setOnDismissListener(d->{if(signing==dialog)signing=null;});
        dialog.show();
        var sign=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        for(var choice:targets.values())choice.setOnCheckedChangeListener((v,checked)->
                sign.setEnabled(targets.values().stream().anyMatch(CheckBox::isChecked)));
        sign.setOnClickListener(v->{
            try{
                var abis=new ArrayList<String>();
                targets.forEach((abi,choice)->{if(choice.isChecked())abis.add(abi);});
                boolean create=key.getSelectedItemPosition()==0;
                String applicationId=value(id);
                if(!ApkExport.Options.validId(applicationId)){
                    id.requestFocus();
                    id.setError(host.getString(R.string.apk_invalid_id));
                    return;
                }
                var options=new ApkExport.Options(applicationId,value(title),value(version),Integer.parseInt(value(number)),
                        icon.getSelectedItemPosition()==0?null:(String)icon.getSelectedItem(),
                        create?value(name):(String)key.getSelectedItem(),abis);
                if(create&&ApkExport.keys().containsAlias(ApkExport.PREFIX+options.key())){
                    name.setError(host.getString(R.string.apk_key_exists));return;
                }
                if(!host.foreground()||signing!=dialog)return;
                manifest.commit();
                prepareBuild(p);
                dialog.dismiss();
                start(p,options,create,force.isChecked());
            }catch(Exception e){failure(e);}
        });
    }
    private EditText field(LinearLayout box,int title,String value){
        var label=new TextView(host);
        label.setText(title);
        box.addView(label);
        var edit=new EditText(host);
        edit.setSingleLine();
        edit.setText(value);
        edit.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        box.addView(edit);
        return edit;
    }
    private static String value(EditText edit){return edit.getText().toString().trim();}
    private Spinner choose(LinearLayout box,List<String> options){
        var spinner=new Spinner(host);
        spinner.setAdapter(new ArrayAdapter<>(host,android.R.layout.simple_spinner_dropdown_item,options));
        box.addView(spinner);
        return spinner;
    }
    void prepareBuild(Project p)throws IOException{
        host.saveForBuild(p);
        host.stop();
    }
    private void start(Project p,ApkExport.Options options,boolean create,boolean force){
        building=true;
        cancelled=false;
        working(options.id());
        new Thread(()->{
            try{
                root=ApkExport.createWork(host.getCacheDir());
                compiler=new ApkExport(host,root);
                compiler.forceRebuild(force);
                if(cancelled)throw new InterruptedIOException();
                if(create)ApkExport.createKey(options.key());
                File result=compiler.build(p,options,line->host.runOnUiThread(()->{
                    if(progress!=null&&!cancelled)progress.setMessage(line.trim());
                }));
                host.runOnUiThread(()->offer(result,options.id(),options.abis()));
            }catch(Exception|LinkageError e){host.runOnUiThread(()->done(e));}
        },"Studio-APK").start();
    }
    void offer(File apk,String id,List<String> abis){
        building=false;
        pending=apk;
        packageName=id;
        cleanInstall=true;
        replaceOnInstall=false;
        compatible=abis.stream().anyMatch(Arrays.asList(android.os.Build.SUPPORTED_ABIS)::contains);
        ready();
    }
    private void working(String message){
        busy=true;
        progress=new AlertDialog.Builder(host).setTitle(R.string.apk_export).setMessage(message)
            .setCancelable(false).setNegativeButton(android.R.string.cancel,(d,w)->cancel()).show();
    }
    // This dialog is deliberately outside StudioControls. Only a local user chooses a destination.
    private void ready(){
        busy=false;
        if(cancelled||host.isDestroyed()||host.isFinishing()){done(null);return;}
        if(progress!=null)progress.dismiss();
        var labels=new ArrayList<>(List.of(host.getString(R.string.apk_local),host.getString(R.string.apk_replace)));
        if(!BuildConfig.PLAY)labels.add(host.getString(R.string.apk_install));
        var skipped=compiler==null?List.<String>of():compiler.skippedScopes();
        String note=skipped.isEmpty()?"":host.getString(R.string.manifest_skipped,String.join(", ",skipped));
        String title=host.getString(R.string.apk_ready,pending.getName());
        progress=new AlertDialog.Builder(host).setTitle(note.isEmpty()?title:title+"\n"+note)
            .setNeutralButton(R.string.manifest_preview,(d,i)->preview(note))
            .setItems(labels.toArray(new String[0]),(d,i)->{
                if(cancelled||progress!=d||!host.foreground())return;
                progress=null;
                if(i==0)pick(SAVE);
                else if(i==1)pick(REPLACE);
                else installOptions();
            }).setNegativeButton(android.R.string.cancel,(d,i)->done(null))
            .setOnCancelListener(d->done(null)).show();
    }
    private void preview(String note){
        File apk=pending;
        working(host.getString(R.string.manifest_preview));
        new Thread(()->{
            try{
                String xml=ApkManifest.preview(host,apk);
                host.runOnUiThread(()->{
                    busy=false;
                    if(cancelled||host.isDestroyed()||host.isFinishing()){done(null);return;}
                    progress.dismiss();
                    var scroll=formScroll(host);
                    var text=new TextView(host);
                    int pad=Math.round(16*host.getResources().getDisplayMetrics().density);
                    text.setPadding(pad,pad,pad,pad);
                    text.setId(android.R.id.text1);
                    text.setTypeface(android.graphics.Typeface.MONOSPACE);
                    text.setTextSize(13);
                    text.setTextIsSelectable(true);
                    text.setTextDirection(View.TEXT_DIRECTION_LTR);
                    text.setText(note.isEmpty()?xml:note+"\n\n"+xml);
                    scroll.addView(text);
                    progress=StudioUi.safeDialog(new AlertDialog.Builder(host).setTitle("AndroidManifest.xml").setView(scroll)
                            .setPositiveButton(android.R.string.ok,(d,i)->ready())
                            .setOnCancelListener(d->ready()),xml.contains("<meta-data"));
                    progress.show();
                });
            }catch(Exception e){host.runOnUiThread(()->retry(e));}
        },"Studio-APK-preview").start();
    }
    private void pick(int request){
        boolean replacing=request==REPLACE||request==KEEP_REPLACE;
        if(replacing&&recovery().exists()){
            retry(new IOException(host.getString(R.string.apk_recover_notice)));
            return;
        }
        var intent=new Intent(replacing?Intent.ACTION_OPEN_DOCUMENT:Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType(ApkExport.MIME);
        if(!replacing)intent.putExtra(Intent.EXTRA_TITLE,pending.getName());
        else intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        launch(request,intent);
    }
    private void launch(int request,Intent intent){
        try{
            awaiting=request;
            host.startActivityForResult(intent,request);
        }catch(RuntimeException e){retry(e);}
    }
    boolean receive(int request,Uri target){
        if(request!=SAVE&&request!=REPLACE&&request!=SOURCES&&request!=KEEP&&request!=KEEP_REPLACE)return false;
        if(pending==null||request!=awaiting)return true;
        awaiting=0;
        if(request==SOURCES){installOptions();return true;}
        if(target==null||!"content".equals(target.getScheme())){
            if(pending.equals(recovery()))done(null);else ready();
            return true;
        }
        if(request==REPLACE||request==KEEP_REPLACE){
            working(host.getString(R.string.apk_review));
            new Thread(()->{
                try{
                    var selected=ApkReplacement.prepare(host.getContentResolver(),target,root,()->cancelled);
                    host.runOnUiThread(()->confirm(selected,request==KEEP_REPLACE));
                }catch(Exception e){host.runOnUiThread(()->retry(e));}
            },"Studio-APK-review").start();
        }else write(target,null,request==KEEP);
        return true;
    }
    private void discardReview(ApkReplacement selected){
        // Only the review copy under this build directory. Never touch the selected document.
        selected.previous().toFile().delete();
        ready();
    }
    private void confirm(ApkReplacement selected,boolean installAfter){
        busy=false;
        if(cancelled){done(null);return;}
        progress.dismiss();
        progress=new AlertDialog.Builder(host).setTitle(R.string.apk_replace)
            .setMessage(host.getString(R.string.apk_replace_note,selected.name(),pending.getName()))
            .setNegativeButton(android.R.string.cancel,(d,i)->discardReview(selected))
            .setOnCancelListener(d->discardReview(selected))
            .setPositiveButton(R.string.apk_replace,(d,i)->{
                if(!cancelled&&progress==d&&host.foreground())write(selected.target(),selected,installAfter);
            }).show();
    }
    private void write(Uri target,ApkReplacement selected,boolean installAfter){
        File apk=pending;
        var io=transfer=new RunDocuments(host.getContentResolver());
        working(host.getString(R.string.apk_writing));
        if(selected!=null)progress.getButton(AlertDialog.BUTTON_NEGATIVE).setVisibility(View.GONE);
        new Thread(()->{
            try{
                long length=apk.length();
                if(selected!=null){
                    if(cancelled)throw new InterruptedIOException();
                    selected.replace(host.getContentResolver(),apk.toPath(),recovery().toPath());
                }else{
                    io.save(apk.toPath(),target);
                    if(installAfter||apk.equals(recovery()))
                        ApkReplacement.verify(host.getContentResolver(),target,apk.toPath());
                    if(apk.equals(recovery()))Files.delete(apk.toPath());
                }
                host.runOnUiThread(()->{
                    if(!cancelled)host.hint(host.getString(R.string.apk_saved,length));
                    if(installAfter&&!cancelled){
                        transfer=null;
                        busy=false;
                        progress.dismiss();
                        progress=null;
                        if(host.foreground())install();
                        else progress=new AlertDialog.Builder(host).setTitle(R.string.apk_install)
                            .setMessage(R.string.apk_keep_saved).setPositiveButton(R.string.apk_continue,(d,i)->install())
                            .setNegativeButton(android.R.string.cancel,(d,i)->done(null)).setOnCancelListener(d->done(null)).show();
                    }else done(null);
                });
            }catch(Exception e){host.runOnUiThread(()->retry(e));}
        },"Studio-APK-save").start();
    }
    private void installOptions(){
        if(BuildConfig.PLAY||cancelled)return;
        if(!compatible){
            host.hint(host.getString(R.string.apk_incompatible));
            ready();
            return;
        }
        var clean=new CheckBox(host);
        clean.setText(R.string.apk_clean);
        clean.setChecked(cleanInstall);
        var detail=new TextView(host);
        detail.setText(cleanInstall?R.string.apk_clean_note:R.string.apk_keep_note);
        var box=new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad=Math.round(22*host.getResources().getDisplayMetrics().density);
        box.setPadding(pad,pad/2,pad,pad/2);
        box.addView(clean);
        box.addView(detail);
        var method=new RadioGroup(host);
        var create=new RadioButton(host);
        var overwrite=new RadioButton(host);
        create.setId(View.generateViewId());
        overwrite.setId(View.generateViewId());
        create.setText(R.string.apk_local);
        overwrite.setText(R.string.apk_replace);
        method.addView(create);
        method.addView(overwrite);
        method.check(replaceOnInstall?overwrite.getId():create.getId());
        method.setVisibility(cleanInstall?View.GONE:View.VISIBLE);
        box.addView(method);
        var scroll=formScroll(host);
        scroll.addView(box);
        progress=new AlertDialog.Builder(host).setTitle(R.string.apk_install).setView(scroll)
            .setPositiveButton(cleanInstall?R.string.apk_continue:R.string.apk_keep_install,(d,i)->{
                if(cancelled||progress!=d||!host.foreground())return;
                progress=null;
                replaceOnInstall=overwrite.isChecked();
                proceed();
            }).setNegativeButton(android.R.string.cancel,(d,i)->ready()).setOnCancelListener(d->ready()).show();
        var button=progress.getButton(AlertDialog.BUTTON_POSITIVE);
        clean.setOnCheckedChangeListener((v,checked)->{
            cleanInstall=checked;
            method.setVisibility(checked?View.GONE:View.VISIBLE);
            detail.setText(checked?R.string.apk_clean_note:R.string.apk_keep_note);
            button.setText(checked?R.string.apk_continue:R.string.apk_keep_install);
        });
    }
    private void proceed(){
        if(!ApkInstaller.available(host)){
            progress=new AlertDialog.Builder(host).setTitle(R.string.apk_install)
                .setMessage(R.string.apk_sources_note)
                .setNegativeButton(android.R.string.cancel,(d,i)->ready()).setOnCancelListener(d->ready())
                .setPositiveButton(R.string.apk_sources,(d,i)->{
                    if(cancelled||progress!=d||!host.foreground())return;
                    progress=null;
                    launch(SOURCES,new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.fromParts("package",host.getPackageName(),null)));
                }).show();
            return;
        }
        if(cleanInstall)install();else pick(replaceOnInstall?KEEP_REPLACE:KEEP);
    }
    private void install(){
        if(cancelled||!host.foreground()||!ApkInstaller.available(host)){
            done(new IOException(host.getString(R.string.apk_install_unavailable)));
            return;
        }
        working(host.getString(R.string.apk_staging));
        File apk=pending;
        new Thread(()->{
            try{
                int session=ApkInstaller.stage(host,apk,packageName,()->cancelled);
                host.runOnUiThread(()->{
                    if(cancelled){ApkInstaller.abandon(host,session);done(null);return;}
                    try{ApkInstaller.submit(host,session);done(null);}
                    catch(Exception e){done(e);}
                });
            }catch(Exception e){host.runOnUiThread(()->done(e));}
        },"Studio-APK-install").start();
    }
    void cancel(){
        if(!busy&&signing==null&&progress==null&&pending==null)return;
        cancelled=true;
        if(signing!=null){signing.dismiss();signing=null;}
        if(compiler!=null)compiler.cancel();
        if(transfer!=null)transfer.cancelled=true;
        if(!busy)done(null);
        else if(progress!=null)progress.dismiss();
    }
    private void retry(Throwable error){
        busy=false;transfer=null;awaiting=0;
        if(cancelled||pending==null||pending.equals(recovery())||error instanceof ApkReplacement.RestoreFailed){
            done(error);return;
        }
        if(progress!=null)progress.dismiss();
        progress=new AlertDialog.Builder(host).setTitle(R.string.apk_export)
            .setMessage(host.getString(R.string.apk_retry,error.getMessage()))
            .setPositiveButton(android.R.string.ok,(d,i)->ready())
            .setOnCancelListener(d->ready()).show();
    }
    private void done(Throwable error){
        if(progress!=null)progress.dismiss();
        building=false;busy=false;awaiting=0;
        progress=null;pending=null;compiler=null;transfer=null;packageName=null;
        Path dir=root;
        root=null;
        if(dir!=null)new Thread(()->{
            try{RunFiles.erase(dir);}catch(IOException ignored){}
        },"Studio-APK-cleanup").start();
        if(error!=null&&!cancelled&&!host.isDestroyed()&&!host.isFinishing())failure(error);
    }
    private void failure(Throwable error){
        new AlertDialog.Builder(host).setTitle(R.string.apk_export)
                .setMessage(error instanceof ApkReplacement.RestoreFailed?host.getString(R.string.apk_recover_notice):
                    error.getMessage()==null?error.toString():error.getMessage())
                .setPositiveButton(android.R.string.ok,null).show();
    }
}
