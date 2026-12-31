package dev.vklab.lab;

import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import android.text.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.function.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Manual and Agent imports share validation, download and disposable candidates. */
final class LibraryPanel implements AutoCloseable {
    record Ready(SourceLibrary spec,Project candidate){}
    private final StudioActivity a;
    final LibraryPicker picker;
    private final Handler main=new Handler(Looper.getMainLooper());
    private AlertDialog dialog;
    private WebRequest<Project> pending;
    private BooleanSupplier valid;
    private BiConsumer<Ready,String> done;
    private Project base;
    LibraryPanel(StudioActivity a){this.a=a;picker=new LibraryPicker(a);}

    List<String> names(){
        try{
            String[] files=a.getAssets().list("libraries");
            if(files!=null)return Arrays.stream(files).filter(path->path.matches(Project.LIBRARY_NAME+"[.]json"))
                .map(path->path.substring(0,path.length()-5)).sorted().toList();
        }catch(IOException unavailable){/* Optional catalog. Keep ordinary Studio tasks available. */}
        return List.of();
    }
    void show(){
        if(a.controls.clicking()||!a.foreground())return;
        if(a.operator.active()||AiRequestService.busy()){a.hint(a.getString(R.string.lib_busy));return;}
        choose("","",false,this::manual,this::apply,true);
    }
    private boolean manual(){return !a.operator.active()&&!AiRequestService.busy();}
    private void apply(Ready ready,String error){
        if(ready==null){
            if(!"cancelled".equals(error))a.hint(a.getString(R.string.lib_failed,explain(error)));
            return;
        }
        String tab=ready.candidate().files.containsKey(a.activePath())?a.activePath():Project.ENTRY;
        if(!a.backup()||!a.modify(ready.candidate(),tab))return;
        a.projects();
        boolean added=ready.candidate().files.containsKey(ready.spec().receipt());
        if(added)GitActions.imported(a,ready.candidate());
        a.hint(a.getString(added?R.string.lib_added:R.string.lib_removed,ready.spec().name()));
    }
    void choose(String name,BooleanSupplier current,BiConsumer<Ready,String> onResult){
        choose(name,"",false,current,onResult,false);
    }
    void choose(String name,String manifest,boolean auto,BooleanSupplier current,BiConsumer<Ready,String> onResult){
        choose(name,manifest,auto,current,onResult,false);
    }
    private void choose(String name,String manifest,boolean auto,BooleanSupplier current,BiConsumer<Ready,String> onResult,boolean editor){
        if(done!=null){onResult.accept(null,"busy");return;}
        valid=current;done=onResult;base=a.current().copy();
        if(!allowed())return;
        try{
            if(!manifest.isEmpty()){
                if(!name.isEmpty()){finish(null,"ambiguous_manifest");return;}
                try{review(SourceLibrary.parse(manifest),auto,false);}
                catch(IOException invalid){finish(null,invalid.getMessage());}
                return;
            }
            var presets=new LinkedHashMap<String,SourceLibrary>();
            for(String id:names()){
                try(var input=a.getAssets().open("libraries/"+id+".json")){
                    var spec=SourceLibrary.parse(new String(input.readNBytes(SourceLibrary.MANIFEST_LIMIT+1),UTF_8));
                    if(!id.equals(spec.name()))throw new IOException("preset_name");
                    presets.put(spec.name(),spec);
                }
            }
            if(!name.isEmpty()){
                if(!presets.containsKey(name)){finish(null,"unknown_preset");return;}
                review(presets.get(name),auto,true);return;
            }
            var specs=new ArrayList<>(presets.values());
            var labels=new ArrayList<String>();
            for(var spec:specs)labels.add(spec.name()+" "+spec.version()+"  ·  "+spec.license());
            labels.add(a.getString(R.string.lib_custom));
            if(editor){
                labels.add(a.getString(R.string.lib_local));
                if(!SourceLibrary.installed(base).isEmpty())labels.add(a.getString(R.string.lib_remove));
            }
            showDialog(builder(R.string.lib_choose).setItems(labels.toArray(String[]::new),(d,i)->{
                if(dialog!=d||!allowed())return;
                if(i<specs.size())review(specs.get(i),false,true);
                else if(i==specs.size())custom();
                else if(editor&&i==specs.size()+1)localInstructions();
                else if(editor)remove();
            }));
        }catch(IOException problem){finish(null,"catalog_unavailable");}
    }
    private AlertDialog.Builder builder(int title){
        return new AlertDialog.Builder(a).setTitle(title)
            .setNegativeButton(R.string.ui_cancel,(d,i)->{if(dialog==d)cancel();})
            .setOnCancelListener(d->{if(dialog==d)cancel();});
    }
    private void showDialog(AlertDialog.Builder prompt){
        showDialog(prompt.create());
    }
    private void showDialog(AlertDialog prompt){
        if(dialog!=null)dialog.dismiss();
        dialog=prompt;
        dialog.getWindow().getDecorView().setFilterTouchesWhenObscured(true);
        dialog.show();
    }
    private void custom(){
        var edit=new EditText(a);
        edit.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        edit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(SourceLibrary.MANIFEST_LIMIT+1)});
        edit.setHint(R.string.lib_manifest_hint);
        edit.setMaxLines(10);
        a.controls.protect(edit);
        var entry=StudioUi.safeDialog(builder(R.string.lib_custom).setMessage(R.string.lib_format).setView(edit)
            .setPositiveButton(R.string.lib_review,null),false);
        StudioUi.privateWhileEditing(entry,edit);
        showDialog(entry);
        var prompt=dialog;
        prompt.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(dialog!=prompt||!allowed())return;
            try{review(SourceLibrary.parse(edit.getText().toString()),false,false);}
            catch(IOException bad){edit.setError(a.getString(R.string.lib_failed,explain(bad.getMessage())));}
        });
    }
    private void review(SourceLibrary spec,boolean auto,boolean preset){
        if(!allowed())return;
        try{spec.checkTarget(base);}
        catch(IOException invalid){finish(null,invalid.getMessage());return;}
        if(auto){download(spec,true,preset);return;}
        var details=new StringBuilder(a.getString(R.string.lib_scope,base.name,spec.baseUrl()));
        if(!spec.requires().isEmpty())details.append("\nrequires ").append(spec.requires());
        for(var item:spec.files())
            details.append("\n\n").append(item.from()).append(" → ").append(item.path(spec.name()))
                .append("\nSHA-256 ").append(item.sha256());
        showDialog(StudioUi.safeDialog(builder(R.string.lib_review).setTitle(label(spec)).setMessage(details)
            .setPositiveButton(R.string.lib_fetch,(d,i)->{if(dialog==d&&allowed())download(spec,false,preset);}),!preset));
    }
    private String label(SourceLibrary spec){return spec.name()+" "+spec.version()+" · "+spec.license()+
        (spec.abis().isEmpty()?"":"\n"+String.join(" / ",spec.abis()));}
    private void download(SourceLibrary spec,boolean auto,boolean preset){
        if(!auto)showDialog(builder(R.string.lib_fetching).setMessage(label(spec)));
        Project snapshot=base;
        pending=new WebRequest<>(a.webClient,60_000,web->spec.download(snapshot,web),(candidate,failure)->{
            if(!allowed())return;
            pending.close();pending=null;
            if(failure!=null){
                finish(null,failure.getReason()+(failure.getStatus()>0?" · HTTP "+failure.getStatus():""));return;
            }
            var ready=new Ready(spec,candidate);
            if(auto)finish(ready,null);
            else confirm(ready,false,false,preset);
        });
    }
    private void localInstructions(){
        showDialog(builder(R.string.lib_local).setMessage(R.string.lib_local_help)
            .setPositiveButton(R.string.lib_pick,(d,i)->{
                if(dialog!=d||!allowed())return;
                Project snapshot=base;
                close();
                picker.open(snapshot);
            }));
    }
    void local(Project snapshot,android.net.Uri uri){
        if(done!=null||!manual())return;
        base=snapshot;valid=this::manual;done=this::apply;
        if(!allowed())return;
        checking();
        picker.read(uri,(archive,error)->{
            if(!allowed())return;
            main.removeCallbacksAndMessages(null);
            if(archive==null){finish(null,error);return;}
            if(archive.declared()!=null)prepare(archive,archive.declared());
            else describe(archive);
        });
    }
    private void checking(){
        showDialog(builder(R.string.lib_checking));
        main.postDelayed(()->finish(null,"timeout"),30_000);
    }
    private void describe(LibraryArchive archive){
        boolean binary=archive.singleBinary();
        var column=new LinearLayout(a);
        column.setOrientation(LinearLayout.VERTICAL);
        var fields=new ArrayList<EditText>();
        var hints=new ArrayList<>(List.of(R.string.lib_name,R.string.lib_version,R.string.lib_license));
        if(binary)hints.add(R.string.lib_notice);
        for(int hint:hints){
            var edit=new EditText(a);
            edit.setHint(hint);edit.setSingleLine(true);
            edit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(hint==R.string.lib_notice?8192:64)});
            edit.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            a.controls.protect(edit);
            fields.add(edit);column.addView(edit);
        }
        if(binary){
            String path=archive.entries().keySet().iterator().next();
            var label=new TextView(a);label.setText(path);column.addView(label,0);
            String stem=path.substring(path.lastIndexOf('/')+4,path.length()-3).toLowerCase(java.util.Locale.ROOT);
            if(stem.matches(Project.LIBRARY_NAME))fields.get(0).setText(stem);
            fields.get(3).setSingleLine(false);
        }
        var scroll=new ScrollView(a);scroll.addView(column);
        showDialog(builder(R.string.lib_local_info).setView(scroll).setPositiveButton(R.string.lib_review,null));
        var prompt=dialog;
        prompt.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(prompt!=dialog||!allowed())return;
            try{
                var source=binary?archive.withNotice(fields.get(3).getText().toString()):archive;
                var spec=source.describe(fields.get(0).getText().toString().strip(),
                    fields.get(1).getText().toString().strip(),fields.get(2).getText().toString().strip());
                prepare(source,spec);
            }catch(IOException problem){fields.get(0).setError(explain(problem.getMessage()));}
        });
    }
    private void prepare(LibraryArchive archive,SourceLibrary spec){
        checking();
        var snapshot=base;
        picker.load(token->spec.assemble(snapshot,item->archive.entries().get(item.from())),(candidate,error)->{
            if(!allowed())return;
            main.removeCallbacksAndMessages(null);
            if(candidate==null){finish(null,error);return;}
            confirm(new Ready(spec,candidate),true,archive.declared()==null,false);
        });
    }
    private void confirm(Ready ready,boolean local,boolean calculated,boolean preset){
        var spec=ready.spec();
        var body=new StringBuilder(a.getString(calculated?R.string.lib_calculated:R.string.lib_verified,base.name,spec.files().size()));
        if(local){
            body.append("\n").append(a.getString(R.string.lib_local_origin));
            if(!spec.baseUrl().isEmpty())body.append("\n").append(spec.baseUrl());
            if(!spec.requires().isEmpty())body.append("\nrequires ").append(spec.requires());
        }
        for(var item:spec.files()){
            body.append("\n");
            if(local)body.append("\n").append(item.from()).append(" → ");
            body.append(item.path(spec.name()));
            if(local)body.append("\nSHA-256 ").append(item.sha256());
        }
        body.append("\n").append(spec.receipt()).append("\n\n").append(ready.candidate().files.get(spec.root()+"LICENSE.txt"));
        showDialog(StudioUi.safeDialog(builder(R.string.lib_add).setTitle(label(spec)).setMessage(body)
            .setPositiveButton(R.string.lib_add,(d,i)->{if(dialog==d&&allowed())finish(ready,null);}),!preset));
    }
    private void remove(){
        String[] names=SourceLibrary.installed(base).toArray(String[]::new);
        showDialog(builder(R.string.lib_remove).setItems(names,(d,i)->{
            if(dialog!=d||!allowed())return;
            try{
                String file="third_party/"+names[i]+"/library.json";
                var spec=SourceLibrary.installed(base,names[i]);
                var next=spec.without(base);
                var message=new StringBuilder(a.getString(R.string.lib_remove_detail,base.name));
                for(var item:spec.files())message.append("\n").append(item.path(spec.name()));
                message.append("\n").append(file);
                showDialog(builder(R.string.lib_remove).setTitle(label(spec)).setMessage(message)
                    .setPositiveButton(R.string.lib_remove,(prompt,which)->{
                        if(dialog==prompt&&allowed())finish(new Ready(spec,next),null);
                    }));
            }catch(IOException problem){finish(null,problem.getMessage());}
        }));
    }
    private String explain(String problem){
        if(problem==null)return a.getString(R.string.lib_bad_zip);
        int text=switch(problem.split(" · ",2)[0]){
            case "invalid_zip","invalid_file","zip_link","unsafe_path","path_collision","invalid_source",
                "invalid_utf8","unsupported_file","zip_manifest_mismatch"->R.string.lib_bad_zip;
            case "invalid_elf","invalid_soname","missing_soname","elf_search_path","unsupported_abi",
                "shared_stl","reserved_soname","elf_target"->R.string.lib_bad_elf;
            case "hash_mismatch"->R.string.lib_mismatch;
            case "already_exists","dependency_modified","required_by"->R.string.lib_conflict;
            case "invalid_identity"->R.string.lib_bad_identity;
            case "library_too_large","too_large","too_many_files"->R.string.lib_limits;
            case "need_source_and_license"->R.string.lib_missing;
            case "revoked"->R.string.lib_changed;
            default->0;
        };
        return text==0?WebResearch.explain(a,problem):a.getString(text)+" · "+problem;
    }

    private boolean allowed(){
        if(done==null)return false;
        if(!a.canUseProjectTools()||!a.unchanged(base)||!valid.getAsBoolean()){
            finish(null,"revoked");return false;
        }
        return true;
    }
    private void finish(Ready ready,String error){
        var callback=done;
        close();
        if(callback!=null)callback.accept(ready,error);
    }
    void cancel(){if(done!=null)finish(null,"cancelled");}
    @Override public void close(){
        main.removeCallbacksAndMessages(null);
        picker.cancel();
        if(pending!=null)pending.close();
        if(dialog!=null)dialog.dismiss();
        pending=null;dialog=null;valid=null;base=null;done=null;
    }
}
