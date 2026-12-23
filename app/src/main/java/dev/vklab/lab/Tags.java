package dev.vklab.lab;

import android.app.AlertDialog;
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
    private final LinearLayout chips;
    private final LinkedHashSet<String> selected=new LinkedHashSet<>();
    private Runnable changed=()->{};

    Tags(StudioActivity host,StudioUi ui,String collection){
        this.host=host;
        this.ui=ui;
        store=host.getSharedPreferences(STORE,0);
        selectionKey="filter:"+collection;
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
        if(!store.contains("games-v2")){
            if(values("catalog").stream().anyMatch(GAMES::equalsIgnoreCase))addCategory("games-v2",GAMES,List.of("mario"));
            else store.edit().putStringSet("games-v2",Set.of()).apply();
        }
        if(!store.contains("gltf-v1"))addCategory("gltf-v1","glTF",List.of("gltf","glb"));
        if(!store.contains("audio-v1"))addCategory("audio-v1","音频",
            List.of("mario","target","comic","fullscreen","neon","vk_run","arcade","touch","openxr","glb"));
        selected.addAll(values(selectionKey));
        selected.retainAll(values("catalog"));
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
    private List<String> labels(){
        var names=new ArrayList<>(values("catalog"));
        names.sort(String.CASE_INSENSITIVE_ORDER);
        return names;
    }
    static void forgetProject(StudioActivity host,String key){
        host.getSharedPreferences(STORE,0).edit().remove("item:"+key).apply();
    }
    boolean matches(String key){return values("item:"+key).containsAll(selected);}
    String display(String key){
        var names=new ArrayList<>(values("item:"+key));
        names.sort(String.CASE_INSENSITIVE_ORDER);
        return names.isEmpty()?"":"#"+String.join("  #",names);
    }
    void mount(LinearLayout parent,Runnable onChange){
        changed=onChange;
        HorizontalScrollView scroller=new HorizontalScrollView(host);
        scroller.setHorizontalScrollBarEnabled(false);
        host.controls.library(scroller);scroller.addView(chips);
        parent.addView(scroller,ui.params(ui.match,43));
        drawChips();
    }
    private void refresh(){
        store.edit().putStringSet(selectionKey,new HashSet<>(selected)).apply();
        drawChips();changed.run();
    }
    private void drawChips(){
        chips.removeAllViews();
        chip("",selected.isEmpty());
        for(String name:labels())chip(name,selected.contains(name));
    }
    private static boolean category(String name){
        return LESSONS.equalsIgnoreCase(name)||GAMES.equals(name)||XR.equalsIgnoreCase(name);
    }
    private void chip(String name,boolean active){
        boolean all=name.isEmpty();
        TextView t=ui.action(all?"全部":"#"+name,active?MINT:MUTED,"",v->{
            if(all)selected.clear();
            else if(!selected.add(name))selected.remove(name);
            else if(selectionKey.equals("filter:examples")&&category(name))
                selected.removeIf(other->!other.equals(name)&&category(other));
            refresh();
        });
        if(!all)t.setOnLongClickListener(v->{manage(name);return true;});
        t.setSelected(active);t.setTextSize(12.5f);t.setBackground(ui.touch(active?0xff203d40:BG,10));
        ui.pad(t,10,0,10,0);
        LinearLayout.LayoutParams lp=ui.params(ui.wrap,31);
        lp.gravity=Gravity.CENTER_VERTICAL;lp.rightMargin=ui.dp(6);chips.addView(t,lp);
    }
    TextView button(String key,String title){
        TextView tag=ui.action(display(key).isEmpty()?"＋标签":"标签",LILAC,"",v->edit(key,title));
        host.controls.library(tag);tag.setFocusable(false);tag.setTextSize(12);
        tag.setContentDescription("编辑标签 "+title);
        return tag;
    }
    void edit(String key,String title){
        Set<String> pending=new HashSet<>(values("item:"+key));
        LinearLayout box=ui.box(true,PANEL);
        EditText input=new EditText(host);
        input.setSingleLine();input.setHint("新标签名，例如 work");
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        LinearLayout addLine=ui.box(false,PANEL);
        addLine.addView(input,ui.weight(true,1));box.addView(addLine,ui.params(ui.match,48));
        LinearLayout entries=ui.box(true,PANEL);
        ScrollView scroll=new ScrollView(host){
            @Override protected void onMeasure(int width,int height){
                int max=Math.min(ui.dp(200),Math.max(ui.dp(54),host.getResources().getDisplayMetrics().heightPixels/3));
                super.onMeasure(width,MeasureSpec.makeMeasureSpec(Math.min(max,MeasureSpec.getSize(height)),MeasureSpec.AT_MOST));
            }
        };
        scroll.addView(entries);
        box.addView(scroll,ui.params(ui.match,ui.wrap));
        for(String name:labels())addOption(entries,pending,name);
        Runnable add=()->{
            String name=clean(input);if(name==null)return;
            for(String known:pending)if(known.equalsIgnoreCase(name)){input.setError("已选此标签");return;}
            for(int i=0;i<entries.getChildCount();i++){
                CheckBox cb=(CheckBox)entries.getChildAt(i);
                if(cb.getText().toString().equalsIgnoreCase(name)){
                    cb.setChecked(true);input.setText("");return;
                }
            }
            pending.add(name);addOption(entries,pending,name);
            input.setText("");scroll.post(()->scroll.fullScroll(View.FOCUS_DOWN));
        };
        TextView create=ui.action("添加",MINT,"",v->add.run());
        addLine.addView(create,ui.params(60,48));
        input.setOnEditorActionListener((v,id,e)->{add.run();return true;});
        AlertDialog d=ui.editDialog("标签 · "+title,input,box,"")
            .setNegativeButton("取消",null).setPositiveButton("保存",null).create();
        d.setOnShowListener(ignored->d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(!input.getText().toString().trim().isEmpty()){
                add.run();if(input.getText().length()>0)return;
            }
            var names=new HashSet<>(values("catalog"));names.addAll(pending);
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
        if(!target.equals("list")){
            if(!valid(tag))throw new java.io.IOException("标签需要 1 至 20 个字符");
            String existing=labels().stream().filter(tag::equalsIgnoreCase).findFirst().orElse(null);
            if(existing==null&&!target.equals("add"))throw new java.io.IOException("找不到标签");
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
                    if(!valid(dest)||labels().stream().anyMatch(v->!v.equals(existing)&&v.equalsIgnoreCase(dest)))
                        throw new java.io.IOException("新标签名无效或已存在");
                    change(existing,dest);
                }
                case "delete" -> change(existing,null);
                default -> throw new java.io.IOException("未知标签操作");
            }
        }
        return Protocol.obj("tags",StudioActions.clip(display(key),500),"catalog",StudioActions.clip(String.join("、",labels()),900));
    }
    private String clean(EditText input){
        String name=input.getText().toString().trim();
        if(!valid(name)){
            input.setError("请输入 1 至 20 个字符");return null;
        }
        return name;
    }
    private void addOption(LinearLayout entries,Set<String> pending,String name){
        CheckBox option=new CheckBox(host);
        option.setText(name);option.setTextColor(INK);option.setChecked(pending.contains(name));
        option.setOnCheckedChangeListener((v,checked)->{if(checked)pending.add(name);else pending.remove(name);});
        entries.addView(option,ui.params(ui.match,44));
    }
    private void manage(String old){
        host.controlMenu("#"+old,List.of("重命名","删除标签…"),StudioControls.LIBRARY,i->{
            if(i==1){
                StudioControls.dialog(host,StudioControls.LIBRARY|StudioControls.RISK).setTitle("删除 #"+old+"？")
                    .setMessage("同时从所有示例和工程移除此标签，保留文件。")
                    .setNegativeButton("取消",null).setPositiveButton("删除",(d,b)->change(old,null)).show();
                return;
            }
            EditText input=new EditText(host);input.setSingleLine();input.setText(old);input.selectAll();
            AlertDialog d=ui.editDialog("重命名标签",input,input,"")
                .setNegativeButton("取消",null).setPositiveButton("保存",null).create();
            d.setOnShowListener(ignored->d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                String next=clean(input);if(next==null)return;
                for(String name:labels())if(!name.equals(old)&&name.equalsIgnoreCase(next)){
                    input.setError("标签已存在");return;
                }
                change(old,next);d.dismiss();
            }));
            host.controls.register(d,StudioControls.LIBRARY|StudioControls.RISK);ui.showPrivateEditor(d);
        });
    }
    private void change(String old,String next){
        var writer=store.edit();
        for(String key:store.getAll().keySet()){
            var names=new HashSet<>(values(key));
            if(!names.remove(old))continue;
            if(next!=null)names.add(next);
            writer.putStringSet(key,names);
        }
        writer.apply();selected.clear();selected.addAll(values(selectionKey));refresh();
    }
}
