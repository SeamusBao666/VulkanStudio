package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.*;
import android.widget.*;
import java.util.*;
import static dev.vklab.lab.StudioUi.*;

/** Personal metadata, independent of project exports. Explicit tag operations require library access. */
final class Tags {
    private static final String STORE="studio-tags";
    private static final String LESSONS="Vulkan 教程", GAMES="小游戏", XR="OpenXR";
    private final StudioActivity host;
    private final StudioUi ui;
    private final SharedPreferences store;
    private final String selectionKey;
    private final boolean examples;
    private final LibraryOrder order;
    private DragSort drag;
    private List<String> sorted;
    private static final List<String> DEFAULTS=List.of(XR,"PICO Spatial",GAMES,LESSONS,"glTF","音频");
    private static boolean builtIn(String name){
        return DEFAULTS.stream().anyMatch(name::equalsIgnoreCase);
    }
    private final LinearLayout chips;
    private final LinkedHashSet<String> selected=new LinkedHashSet<>();
    private Runnable changed=()->{};

    Tags(StudioActivity host,StudioUi ui,String collection){
        this.host=host;
        this.ui=ui;
        store=host.getSharedPreferences(STORE,0);
        order=new LibraryOrder(host,LibraryOrder.TAGS);
        selectionKey="filter:"+collection;
        examples=collection.equals("examples");
        chips=ui.box(false,PANEL);
        if(!store.contains("catalog")){
            var edit=store.edit().putStringSet("catalog",Set.of(GAMES));
            for(String id:List.of("neon","vk_run","arcade","target"))
                edit.putStringSet("item:ondevice/"+id,Set.of(GAMES));
            edit.apply();
        }
        // Merge once for existing installations. Respect later user renames and removals.
        if(!store.contains("lessons-v1")){
            var lessons=new ArrayList<String>();
            for(int i=1;i<=13;i++)lessons.add(String.format(Locale.ROOT,"lesson%02d",i));
            addCategory("lessons-v1",LESSONS,lessons);
        }
        if(!store.contains("openxr-v1"))addCategory("openxr-v1",XR,List.of("openxr"));
        if(!store.contains("spatial-v2")&&new java.io.File(host.getApplicationInfo().nativeLibraryDir,
                "libspatial_pack_loader.so").isFile())addCategory("spatial-v2","PICO Spatial",List.of("spatial","spatial_ui","spatial_xr"));
        if(!store.contains("openxr-v2")){
            if(values("catalog").stream().anyMatch(XR::equalsIgnoreCase))addCategory("openxr-v2",XR,List.of("glb"));
            else store.edit().putStringSet("openxr-v2",Set.of()).apply();
        }
        if(!BuildConfig.PLAY&&!store.contains("games-v2")){
            if(values("catalog").stream().anyMatch(GAMES::equalsIgnoreCase))addCategory("games-v2",GAMES,List.of("mario"));
            else store.edit().putStringSet("games-v2",Set.of()).apply();
        }
        if(!store.contains("gltf-v1"))addCategory("gltf-v1","glTF",List.of("gltf","glb"));
        if(!store.contains("audio-v1")){
            var audio=new ArrayList<>(List.of("target","comic","fullscreen","neon","vk_run","arcade","touch","openxr","glb"));
            if(!BuildConfig.PLAY)audio.add("mario");
            addCategory("audio-v1","音频",audio);
        }
        selected.addAll(values(selectionKey));
        selected.retainAll(labels());
    }
    private void addCategory(String marker,String name,List<String> stems){
        var catalog=new HashSet<>(values("catalog"));
        String tag=catalog.stream().filter(name::equalsIgnoreCase).findFirst().orElse(name);
        catalog.add(tag);
        var edit=store.edit().putStringSet("catalog",catalog).putStringSet(marker,Set.of());
        for(String stem:stems){
            String key="item:ondevice/"+stem;
            var labels=new HashSet<>(values(key));
            labels.add(tag);
            edit.putStringSet(key,labels);
        }
        edit.apply();
    }
    private Set<String> values(String key){return store.getStringSet(key,Collections.emptySet());}
    List<String> labels(){
        var names=labels(store,order);
        if(examples)names.removeIf(name->!builtIn(name));
        return names;
    }
    private static List<String> labels(SharedPreferences store,LibraryOrder order){
        var names=new ArrayList<>(store.getStringSet("catalog",Set.of()));
        names.sort(String.CASE_INSENSITIVE_ORDER);
        names.sort(Comparator.comparingInt(name->{
            for(int i=0;i<DEFAULTS.size();i++)if(DEFAULTS.get(i).equalsIgnoreCase(name))return i;
            return DEFAULTS.size();
        }));
        return order.arrange(names);
    }
    static void renameProject(StudioActivity host,String old,String next)throws java.io.IOException{
        var store=host.getSharedPreferences(STORE,0);
        if(store.contains("item:"+old)&&!store.edit().putStringSet("item:"+next,
                new HashSet<>(store.getStringSet("item:"+old,Set.of()))).remove("item:"+old).commit())
            throw new java.io.IOException(host.getString(R.string.rename_recovery));
        var order=new LibraryOrder(host,LibraryOrder.PROJECTS);
        var keys=new ArrayList<>(LibraryOrder.projectFiles(host));
        keys.replaceAll(key->key.equals(next)?old:key);
        order.rename(order.arrange(keys),old,next);
    }
    static void forgetProject(StudioActivity host,String key){
        new LibraryOrder(host,LibraryOrder.PROJECTS).forget(key);
        host.getSharedPreferences(STORE,0).edit().remove("item:"+key).apply();
    }
    boolean matches(String key){return values("item:"+key).containsAll(selected);}
    String title(String name){return title(host,examples?DEFAULTS:values("catalog"),name);}
    private static String title(Context host,Collection<String> catalog,String name){
        String label=switch(name){
            case GAMES -> host.getString(R.string.tag_games);
            case LESSONS -> host.getString(R.string.tag_lesson);
            case "音频" -> host.getString(R.string.tag_audio);
            default -> name;
        };
        // A custom tag can legitimately have the same spelling as a translation.
        return !label.equals(name)&&catalog.stream().anyMatch(label::equalsIgnoreCase)?name:label;
    }
    String display(String key){
        if(sorted==null)sorted=labels();
        return display(host,store,sorted,key);
    }
    // Background lookups must not construct a View, seed default tags, or change the active filters.
    static java.util.function.Function<String,String> reader(Context host){
        var store=host.getSharedPreferences(STORE,0);
        var catalog=labels(store,new LibraryOrder(host,LibraryOrder.TAGS));
        return key->display(host,store,catalog,key);
    }
    private static String display(Context host,SharedPreferences store,List<String> catalog,String key){
        var names=new ArrayList<>(catalog);
        names.retainAll(store.getStringSet("item:"+key,Set.of()));
        boolean sample=key.startsWith("ondevice/");
        if(sample)names.removeIf(name->!builtIn(name));
        names.replaceAll(name->title(host,sample?DEFAULTS:catalog,name));
        return names.isEmpty()?"":"#"+String.join("  #",names);
    }
    void mount(LinearLayout parent,Runnable onChange){
        changed=onChange;
        HorizontalScrollView scroller=new HorizontalScrollView(host);
        scroller.setHorizontalScrollBarEnabled(false);
        host.controls.library(scroller);scroller.addView(chips);
        drag=new DragSort(ui,scroller,chips,order);
        drag.reload=this::refresh;
        parent.addView(drag,ui.params(ui.match,43));
        drawChips();
    }
    private void refresh(){
        store.edit().putStringSet(selectionKey,new HashSet<>(selected)).apply();
        drawChips();changed.run();
    }
    private void drawChips(){
        chips.removeAllViews();
        chip("",selected.isEmpty());
        sorted=labels();
        if(drag!=null)drag.items(examples?labels(store,order):sorted,sorted);
        for(String name:sorted)chip(name,selected.contains(name));
    }
    private static boolean category(String name){
        return LESSONS.equalsIgnoreCase(name)||GAMES.equals(name)||XR.equalsIgnoreCase(name);
    }
    private void chip(String name,boolean active){
        boolean all=name.isEmpty();
        TextView t=ui.action(all?host.getString(R.string.ui_all):"#"+title(name),active?MINT:MUTED,"",v->{
            if(all)selected.clear();
            else if(!selected.add(name))selected.remove(name);
            else if(examples&&category(name))
                selected.removeIf(other->!other.equals(name)&&category(other));
            refresh();
        });
        if(!all&&drag!=null)drag.bind(t,t,name,name,builtIn(name)?null:()->manage(name));
        t.setSelected(active);t.setTextSize(12.5f);t.setBackground(ui.touch(active?0xff203d40:BG,10));
        ui.pad(t,10,0,10,0);
        LinearLayout.LayoutParams lp=ui.params(ui.wrap,31);
        lp.gravity=Gravity.CENTER_VERTICAL;lp.rightMargin=ui.dp(6);chips.addView(t,lp);
    }
    TextView button(){
        TextView tag=ui.action("",LILAC,"",null);
        host.controls.library(tag);tag.setFocusable(false);tag.setTextSize(12);
        return tag;
    }
    TextView button(String key,String title){
        TextView tag=button();
        bindButton(tag,key,title);
        return tag;
    }
    void bindButton(TextView tag,String key,String title){
        tag.setText(display(key).isEmpty()?R.string.ui_tag:R.string.ui_tags);
        tag.setContentDescription(host.getString(R.string.ui_edit_tags_for)+title);
        tag.setOnClickListener(v->edit(key,title));
    }
    void edit(String key,String title){
        boolean sample=examples||key.startsWith("ondevice/");
        Set<String> pending=new HashSet<>(values("item:"+key));
        if(sample)pending.removeIf(name->!builtIn(name));
        LinearLayout box=ui.box(true,PANEL);
        EditText input=new EditText(host);
        input.setSingleLine();input.setHint(host.getString(R.string.ui_new_tag_name_e_g_work));
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        LinearLayout addLine=ui.box(false,PANEL);
        addLine.addView(input,ui.weight(true,1));
        if(!sample)box.addView(addLine,ui.params(ui.match,48));
        LinearLayout entries=ui.box(true,PANEL);
        ScrollView scroll=new ScrollView(host){
            @Override protected void onMeasure(int width,int height){
                int max=Math.min(ui.dp(200),Math.max(ui.dp(54),host.getResources().getDisplayMetrics().heightPixels/3));
                super.onMeasure(width,MeasureSpec.makeMeasureSpec(Math.min(max,MeasureSpec.getSize(height)),MeasureSpec.AT_MOST));
            }
        };
        scroll.addView(entries);
        box.addView(scroll,ui.params(ui.match,ui.wrap));
        for(String name:labels())if(!sample||builtIn(name))addOption(entries,pending,name,sample);
        Runnable add=()->{
            String name=clean(input);if(name==null)return;
            for(String known:pending)if(known.equalsIgnoreCase(name)){input.setError(host.getString(R.string.ui_tag_already_selected));return;}
            for(int i=0;i<entries.getChildCount();i++){
                CheckBox cb=(CheckBox)((LinearLayout)entries.getChildAt(i)).getChildAt(0);
                if(cb.getText().toString().equalsIgnoreCase(name)||name.equalsIgnoreCase((String)cb.getTag())){
                    cb.setChecked(true);input.setText("");return;
                }
            }
            pending.add(name);addOption(entries,pending,name,false);
            input.setText("");scroll.post(()->scroll.fullScroll(View.FOCUS_DOWN));
        };
        TextView create=ui.action(host.getString(R.string.ui_add),MINT,"",v->add.run());
        addLine.addView(create,ui.params(60,48));
        input.setOnEditorActionListener((v,id,e)->{add.run();return true;});
        AlertDialog d=ui.editDialog(host.getString(R.string.ui_tag_editor_title)+title,input,box,"")
            .setNegativeButton(host.getString(R.string.ui_cancel),null).setPositiveButton(host.getString(R.string.ui_save),null).create();
        d.setOnShowListener(ignored->d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(!sample&&!input.getText().toString().trim().isEmpty()){
                add.run();if(input.getText().length()>0)return;
            }
            var names=new HashSet<>(values("catalog"));
            if(sample){
                // Preserve hidden legacy associations, without restoring a deleted definition.
                for(String old:values("item:"+key))if(!builtIn(old)&&names.contains(old))pending.add(old);
            }else names.addAll(pending);
            store.edit().putStringSet("catalog",names).putStringSet("item:"+key,new HashSet<>(pending)).apply();
            d.dismiss();refresh();
        }));
        host.controls.register(d,StudioControls.LIBRARY);ui.showPrivateEditor(d);
    }
    private static boolean valid(String name){
        return !name.isEmpty()&&name.codePointCount(0,name.length())<=20&&!name.chars().anyMatch(Character::isISOControl);
    }
    org.json.JSONObject operate(String key,String target,String text,String to)throws java.io.IOException{
        String tag=text.trim(),dest=to.trim();
        boolean sample=examples||key.startsWith("ondevice/");
        if(!target.equals("list")){
            if(!valid(tag))throw new java.io.IOException(host.getString(R.string.ui_use_1_to_20_characters));
            String existing=labels().stream().filter(v->!sample||builtIn(v))
                .filter(v->tag.equalsIgnoreCase(v)||tag.equalsIgnoreCase(sample?title(host,DEFAULTS,v):title(v))).findFirst().orElse(null);
            if(sample&&existing==null)throw new java.io.IOException(host.getString(R.string.tag_samples_builtin));
            if(existing!=null&&builtIn(existing)&&(target.equals("rename")||target.equals("delete")))
                throw new java.io.IOException(host.getString(R.string.tag_builtin_fixed));
            if(existing==null&&!target.equals("add"))throw new java.io.IOException(host.getString(R.string.ui_tag_not_found));
            switch(target){
                case "add","remove" -> {
                    var catalog=new HashSet<>(values("catalog"));
                    var item=new HashSet<>(values("item:"+key));
                    if(target.equals("add")){
                        String value=existing==null?tag:existing;
                        catalog.add(value);item.add(value);
                    }else item.remove(existing);
                    store.edit().putStringSet("catalog",catalog).putStringSet("item:"+key,item).apply();
                }
                case "rename" -> {
                    if(!valid(dest)||labels().stream().anyMatch(v->!v.equals(existing)&&(v.equalsIgnoreCase(dest)||title(v).equalsIgnoreCase(dest))))
                        throw new java.io.IOException(host.getString(R.string.ui_invalid_or_duplicate_tag_name));
                    change(existing,dest);
                }
                case "delete" -> change(existing,null);
                default -> throw new java.io.IOException(host.getString(R.string.ui_unknown_tag_action));
            }
        }
        sorted=null;
        var names=labels();
        if(sample)names.removeIf(name->!builtIn(name));
        names.replaceAll(name->sample?title(host,DEFAULTS,name):title(name));
        return Protocol.obj("tags",StudioActions.clip(display(key),500),"catalog",StudioActions.clip(String.join("、",names),900));
    }
    private String clean(EditText input){
        String name=input.getText().toString().trim();
        if(!valid(name)){
            input.setError(host.getString(R.string.ui_enter_1_to_20_characters));return null;
        }
        return name;
    }
    private void addOption(LinearLayout entries,Set<String> pending,String name,boolean sample){
        CheckBox option=new CheckBox(host);
        option.setText(title(name));option.setTag(name);option.setTextColor(INK);option.setChecked(pending.contains(name));
        option.setOnCheckedChangeListener((v,checked)->{if(checked)pending.add(name);else pending.remove(name);});
        var row=ui.box(false,PANEL);
        option.setMinHeight(ui.dp(44));
        row.addView(option,new LinearLayout.LayoutParams(0,ui.wrap,1));
        if(!sample&&builtIn(name)){
            row.addView(ui.label(host.getString(R.string.tag_builtin),12,MUTED,false),ui.params(64,44));
        }else if(!sample&&values("catalog").contains(name)){
            var remove=ui.action(host.getString(R.string.ui_delete),RED,"",v->confirmDelete(name,()->{
                pending.remove(name);
                entries.removeView(row);
            }));
            remove.setContentDescription(host.getString(R.string.ui_delete_tag)+" #"+name);
            remove.setTextSize(13);remove.setFilterTouchesWhenObscured(true);
            host.controls.protect(remove);
            row.addView(remove,ui.params(64,44));
        }
        entries.addView(row,ui.params(ui.match,ui.wrap));
    }
    private void confirmDelete(String name,Runnable removed){
        if(!host.foreground()||host.controls.clicking()||builtIn(name)||!values("catalog").contains(name))return;
        // Keep irreversible deletion outside the controllable library dialog, even in auto mode.
        var dialog=new AlertDialog.Builder(host).setTitle(host.getString(R.string.ui_delete_tag_prefix)+title(name))
            .setMessage(R.string.tag_delete_notice)
            .setNegativeButton(R.string.ui_cancel,null).setPositiveButton(R.string.ui_delete,(d,b)->{
                if(!host.foreground()||host.controls.clicking()||!values("catalog").contains(name))return;
                change(name,null);
                removed.run();
            }).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
    }
    private void manage(String old){
        host.controlMenu("#"+title(old),List.of(host.getString(R.string.ui_rename),host.getString(R.string.ui_delete_tag),host.getString(R.string.ui_reorder)),StudioControls.LIBRARY,i->{
            if(i==2){drag.options(old,"#"+title(old));return;}
            if(i==1){
                confirmDelete(old,()->{});
                return;
            }
            EditText input=new EditText(host);input.setSingleLine();input.setText(title(old));input.selectAll();
            AlertDialog d=ui.editDialog(host.getString(R.string.ui_rename_tag),input,input,"")
                .setNegativeButton(host.getString(R.string.ui_cancel),null).setPositiveButton(host.getString(R.string.ui_save),null).create();
            d.setOnShowListener(ignored->d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                String next=clean(input);if(next==null)return;
                if(next.equals(title(old))){d.dismiss();return;}
                for(String name:labels())if(!name.equals(old)&&(name.equalsIgnoreCase(next)||title(name).equalsIgnoreCase(next))){
                    input.setError(host.getString(R.string.ui_tag_already_exists));return;
                }
                change(old,next);d.dismiss();
            }));
            host.controls.register(d,StudioControls.LIBRARY|StudioControls.RISK);ui.showPrivateEditor(d);
        });
    }
    private void change(String old,String next){
        if(builtIn(old)||!values("catalog").contains(old))return;
        if(next==null)order.forget(old);else order.rename(labels(),old,next);
        var writer=store.edit();
        for(String key:store.getAll().keySet()){
            if(!key.equals("catalog")&&!key.startsWith("filter:")&&!key.startsWith("item:"))continue;
            var names=new HashSet<>(values(key));
            if(!names.remove(old))continue;
            if(next!=null)names.add(next);
            writer.putStringSet(key,names);
        }
        writer.apply();selected.clear();selected.addAll(values(selectionKey));selected.retainAll(labels());refresh();
    }
}
