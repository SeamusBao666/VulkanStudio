package dev.vklab.lab;

import android.app.AlertDialog;
import android.text.InputType;
import android.widget.*;
import java.io.IOException;
import java.util.*;
import static dev.vklab.lab.ApkManifest.Scope;

/** The checkboxes and advanced rows edit the same project file. No signing identity goes into it. */
final class ApkManifestPanel {
    private static final Map<String,Integer> COMMON=new LinkedHashMap<>();
    static {
        COMMON.put(RunPermissions.ANDROID_HAND,R.string.manifest_android_hand);
        COMMON.put(RunPermissions.PICO_HAND,R.string.manifest_pico_hand);
        COMMON.put(android.Manifest.permission.CAMERA,R.string.apk_camera);
        COMMON.put(android.Manifest.permission.RECORD_AUDIO,R.string.apk_microphone);
    }
    private final StudioActivity host;
    private final Project snapshot;
    private final LinearLayout rows;
    private final Button apply;
    private ApkManifest config;
    private boolean changed;

    ApkManifestPanel(StudioActivity host,Project snapshot,LinearLayout parent)throws IOException{
        this.host=host;
        this.snapshot=snapshot;
        config=ApkManifest.from(snapshot);
        label(parent,R.string.apk_features);
        for(var entry:COMMON.entrySet()){
            var check=new CheckBox(host);
            check.setText(entry.getValue());
            check.setChecked(config.permissions.contains(entry.getKey()));
            check.setOnCheckedChangeListener((v,on)->{
                if(on)config.permissions.add(entry.getKey());else config.permissions.remove(entry.getKey());
                modified();
            });
            parent.addView(check);
        }
        label(parent,R.string.manifest_custom);
        rows=new LinearLayout(host);
        rows.setOrientation(LinearLayout.VERTICAL);
        parent.addView(rows);
        var add=new Button(host);
        add.setText(R.string.manifest_add);
        add.setOnClickListener(v->new AlertDialog.Builder(host).setTitle(R.string.manifest_add)
            .setItems(new String[]{host.getString(R.string.manifest_uses),"meta-data",
                    host.getString(R.string.manifest_guard)},(d,i)->edit(new Row(i,null,null,null))).show());
        parent.addView(add);
        apply=new Button(host);
        apply.setText(R.string.manifest_apply);
        apply.setEnabled(false);
        apply.setOnClickListener(v->{
            try{commit();host.hint(host.getString(R.string.manifest_saved));}
            catch(IOException e){host.hint(e.getMessage());}
        });
        parent.addView(apply);
        render();
    }
    private void modified(){changed=true;apply.setEnabled(true);}
    void commit()throws IOException{
        if(!changed)return;
        if(!host.foreground()||!host.unchanged(snapshot))throw new IOException(host.getString(R.string.ui_project_changed_run_again));
        String text=config.encode();
        ApkManifest.parse(text);
        Project next=snapshot.copy();
        next.files.put(ApkManifest.FILE,text);
        next.check();
        if(!host.modify(next,host.activePath()))throw new IOException(ApkManifest.FILE);
        snapshot.files.put(ApkManifest.FILE,text);
        changed=false;
        apply.setEnabled(false);
    }
    private void label(LinearLayout box,int res){
        var text=new TextView(host);
        text.setText(res);
        box.addView(text);
    }
    private static final int USES=0,META=1,GUARD=2;
    private record Row(int kind,Scope scope,String name,Object value){}
    private void render(){
        rows.removeAllViews();
        for(var name:config.permissions)if(!COMMON.containsKey(name))row(new Row(USES,null,name,null));
        if(!config.guards.isEmpty())label(rows,R.string.manifest_warning);
        for(var scope:Scope.values()){
            if(config.guards.containsKey(scope))row(new Row(GUARD,scope,config.guards.get(scope),null));
            config.metadata.get(scope).forEach((key,value)->row(new Row(META,scope,key,value)));
        }
    }
    private void row(Row item){
        var button=new Button(host);
        button.setAllCaps(false);
        button.setSingleLine(false);
        button.setGravity(android.view.Gravity.START|android.view.Gravity.CENTER_VERTICAL);
        String where=item.scope==null?"uses-permission":host.getString(item.scope.title);
        String what=item.kind==GUARD?" · android:permission":item.kind==META?" · meta-data":"";
        // Keep custom strings out of the general signing form. The protected editor
        // and the signed XML preview still show the original, unmodified values.
        String value=item.value instanceof String?"••••":String.valueOf(item.value);
        button.setText(where+what+"\n"+item.name+(item.kind==META?" = "+value:""));
        button.setOnClickListener(v->edit(item));
        rows.addView(button);
    }
    private Spinner spinner(LinearLayout box,String[] choices,int selected){
        var spinner=new Spinner(host);
        spinner.setAdapter(new ArrayAdapter<>(host,android.R.layout.simple_spinner_dropdown_item,choices));
        spinner.setSelection(selected);
        box.addView(spinner);
        return spinner;
    }
    private EditText field(LinearLayout box,int hint,String initial){
        var edit=new EditText(host);
        edit.setSingleLine();
        edit.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        edit.setHint(hint);
        edit.setText(initial);
        box.addView(edit);
        return edit;
    }
    private void edit(Row original){
        int kind=original.kind;
        var scroll=ApkExportPanel.formScroll(host);
        var body=new LinearLayout(host);
        body.setOrientation(LinearLayout.VERTICAL);
        int pad=Math.round(20*host.getResources().getDisplayMetrics().density);
        body.setPadding(pad,pad/2,pad,0);
        scroll.addView(body);
        if(kind==GUARD)label(body,R.string.manifest_warning);
        var targets=Arrays.stream(Scope.values()).map(s->host.getString(s.title)).toArray(String[]::new);
        var scope=kind==USES?null:spinner(body,targets,original.scope==null?0:original.scope.ordinal());
        var name=field(body,kind==META?R.string.manifest_key:R.string.manifest_permission,original.name);
        int selected=original.value instanceof Boolean?1:original.value instanceof Integer?2:original.value instanceof Float?3:0;
        var type=kind==META?spinner(body,new String[]{"String","Boolean","Int32","Float"},selected):null;
        var value=kind==META?field(body,R.string.manifest_value,Objects.toString(original.value,"")):null;
        var dialog=new AlertDialog.Builder(host).setView(scroll)
            .setTitle(kind==USES?host.getString(R.string.manifest_uses):kind==META?"meta-data":host.getString(R.string.manifest_guard))
            .setNegativeButton(android.R.string.cancel,null).setPositiveButton(R.string.ui_apply,null);
        if(original.name!=null)dialog.setNeutralButton(R.string.ui_delete,(d,i)->{
            remove(config,original);modified();render();
        });
        var editor=StudioUi.safeDialog(dialog,false);
        if(kind==META)StudioUi.privateWhileEditing(editor,value);
        editor.show();
        editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            try{
                String key=name.getText().toString().trim();
                var next=ApkManifest.parse(config.encode());
                remove(next,original);
                var target=scope==null?null:Scope.values()[scope.getSelectedItemPosition()];
                boolean ok;
                if(kind==USES){
                    if(COMMON.containsKey(key)){name.setError(host.getString(R.string.manifest_common));return;}
                    ok=next.permissions.add(key);
                }else if(kind==GUARD)ok=next.guards.putIfAbsent(target,key)==null;
                else{
                    String s=value.getText().toString();
                    Object data=switch(type.getSelectedItemPosition()){
                        case 1 -> {
                            if(!s.equals("true")&&!s.equals("false"))throw new IllegalArgumentException();
                            yield Boolean.valueOf(s);
                        }
                        case 2 -> Integer.valueOf(s);
                        case 3 -> {
                            float f=Float.parseFloat(s);
                            if(!Float.isFinite(f))throw new IllegalArgumentException();
                            yield f;
                        }
                        default -> s;
                    };
                    ok=next.metadata.get(target).putIfAbsent(key,data)==null;
                }
                if(!ok){name.setError(host.getString(R.string.manifest_duplicate));return;}
                config=ApkManifest.parse(next.encode());
                modified();render();editor.dismiss();
            }catch(IOException e){name.setError(e.getMessage());}
            catch(IllegalArgumentException e){if(value!=null)value.setError(host.getString(R.string.manifest_invalid));}
        });
    }
    private static void remove(ApkManifest config,Row item){
        if(item.name==null)return;
        if(item.kind==USES)config.permissions.remove(item.name);
        else if(item.kind==GUARD)config.guards.remove(item.scope);
        else config.metadata.get(item.scope).remove(item.name);
    }
}
