package dev.vklab.lab;

import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import android.text.*;
import android.graphics.Typeface;
import java.util.*;
import static dev.vklab.lab.StudioUi.*;

final class Examples {
    private final StudioActivity a;
    private final StudioUi ui;
    private final List<Item> items=new ArrayList<>();
    private Item active;
    private Map<String,String> openXrFiles,glbFiles;
    private record Item(int number,String title,String stem,String subtitle){}

    Examples(StudioActivity host,StudioUi ui){
        a=host;
        this.ui=ui;
        for(String line:Project.asset(a,"examples.tsv").split("\n")){
            String[] f=line.strip().split("\t");
            if(f.length==3)
                items.add(new Item(items.size()+1,f[0],"ondevice/"+f[1],f[2]));
        }
    }
    private static final String COPY=" · 副本";
    Project firstCopy(){
        Item first=items.get(0);
        return copy(first.stem,first.title);
    }
    Project copy(String stem,String title){
        String base=title+COPY;
        String name=base;
        for(int i=2;a.getFileStreamPath(Project.key(name)).exists();i++)name=base+" "+i;
        Project p=Project.sample(a,stem,name);
        // The first preview can reuse the freshly read assets. Keep the map
        // independent of edits but share the immutable file contents.
        if(stem.equals("ondevice/glb"))glbFiles=Map.copyOf(p.files);
        if(stem.equals("ondevice/openxr"))openXrFiles=Map.copyOf(p.files);
        return p;
    }
    boolean originalCopy(Project p){
        if(active==null||!p.name.startsWith(active.title+COPY))return false;
        Project original=Project.sample(a,active.stem,p.name);
        return original.mode.equals(p.mode)&&original.files.equals(p.files)&&original.folders.equals(p.folders);
    }
    void restore(Project p){
        active=null;
        for(Item it:items)if(it.title.equals(p.name)||p.name.startsWith(it.title+COPY)){active=it;break;}
    }

    // Match the bundled scene by content, even when a copy has been renamed.
    // Keep the preview out of the editable files, compiler and AI attachments.
    int preview(Project p){
        if(!p.vr())return 0;
        if(p.files.containsKey("assets/dawn.glb")){
            if(glbFiles==null)glbFiles=Project.sample(a,"ondevice/glb","曙光号 · GLB 飞船").files;
            return p.files.equals(glbFiles)?R.drawable.glb_preview:0;
        }
        if(openXrFiles==null)openXrFiles=Project.sample(a,"ondevice/openxr","星环立方体").files;
        return p.files.equals(openXrFiles)?R.drawable.openxr_preview:0;
    }

    View page(){
        LinearLayout panel=ui.box(true,PANEL);
        ui.pad(panel,10,0,10,0);
        panel.setFocusableInTouchMode(true);
        panel.setDescendantFocusability(ViewGroup.FOCUS_BEFORE_DESCENDANTS);
        LinearLayout head=ui.box(false,PANEL);
        TextView title=ui.label("示例",17,INK,true);
        ui.pad(title,5,0,0,0);
        head.addView(title,ui.params(53,ui.match));
        EditText filter=new EditText(a);
        filter.setSingleLine();
        filter.setHint("搜索示例、标签或 API");
        filter.setTextSize(13.5f);
        filter.setBackground(ui.round(BG,9));
        filter.setTextColor(INK);
        filter.setHintTextColor(MUTED);
        filter.setImeOptions(EditorInfo.IME_ACTION_SEARCH|EditorInfo.IME_FLAG_NO_EXTRACT_UI|EditorInfo.IME_FLAG_NO_FULLSCREEN);
        filter.setOnEditorActionListener((v,id,event)->{a.hideKeyboard();return true;});
        ui.pad(filter,11,0,8,0);
        head.addView(filter,new LinearLayout.LayoutParams(0,ui.dp(38),1));
        head.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            int visibility=r-l<ui.dp(280)?View.GONE:View.VISIBLE;
            if(title.getVisibility()!=visibility){title.setVisibility(visibility);head.post(head::requestLayout);}
        });
        panel.addView(head,ui.params(ui.match,50));

        ListView list=new ListView(a);
        list.setDividerHeight(0);
        panel.addView(list,ui.weight(false,1));
        Tags tags=new Tags(a,ui,"examples");
        List<Item> group=new ArrayList<>();
        BaseAdapter adapter=new BaseAdapter(){
            public int getCount(){return Math.max(1,group.size());}
            public Item getItem(int i){return group.isEmpty()?null:group.get(i);}
            public long getItemId(int i){return i;}
            public boolean areAllItemsEnabled(){return false;}
            public boolean isEnabled(int i){return !group.isEmpty();}
            public View getView(int i,View v,ViewGroup parent){
                Item it=getItem(i);
                if(it==null){
                    TextView empty=ui.label("无匹配示例，请修改搜索词或标签",13,MUTED,false);
                    ui.pad(empty,6,12,0,12);
                    return empty;
                }
                boolean chosen=it==active;
                LinearLayout row=ui.box(false,PANEL);
                row.setBackground(ui.touch(chosen?0xff20343e:PANEL,10));
                ui.pad(row,4,6,4,6);
                TextView number=ui.label(String.format(Locale.ROOT,"%02d",it.number),12,chosen?MINT:LILAC,true);
                number.setGravity(Gravity.CENTER);
                number.setTypeface(Typeface.MONOSPACE);
                row.addView(number,ui.params(32,40));
                LinearLayout lines=ui.box(true,0);
                ui.pad(lines,6,0,3,0);
                lines.addView(ui.label(it.title,15,chosen?MINT:INK,true),ui.params(ui.match,24));
                lines.addView(ui.label(it.subtitle,11.8f,MUTED,false),ui.params(ui.match,21));
                String text=tags.display(it.stem);
                if(!text.isEmpty())lines.addView(ui.label(text,11.5f,MINT,false),ui.params(ui.match,20));
                row.addView(lines,new LinearLayout.LayoutParams(0,ui.wrap,1));
                row.addView(tags.button(it.stem,it.title),ui.params(51,44));
                return row;
            }
        };
        Runnable reload=()->{
            String query=filter.getText().toString().trim().toLowerCase(Locale.ROOT);
            group.clear();
            for(Item item:items)if(tags.matches(item.stem)&&
                (item.title+" "+item.subtitle+" "+item.stem+" "+tags.display(item.stem)).toLowerCase(Locale.ROOT).contains(query))
                group.add(item);
            adapter.notifyDataSetChanged();
            list.setSelection(0);
        };

        // Scroll the chips with results to leave room for rows above a landscape keyboard.
        LinearLayout chips=ui.box(true,PANEL);
        LinearLayout bar=ui.box(true,PANEL);
        tags.mount(bar,reload);
        chips.addView(bar,ui.params(ui.match,43));
        panel.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            boolean side=r-l>=ui.dp(670)&&(ui.wide||b-t<ui.dp(360));
            if(side==(bar.getParent()==head))return;
            if(side){
                chips.removeView(bar);
                head.addView(bar,ui.params(340,43));
            }else{
                head.removeView(bar);
                chips.addView(bar,0,ui.params(ui.match,43));
            }
            panel.post(panel::requestLayout);
        });
        TextView hint=ui.label("示例只读  ·  点开创建副本，保存后可在工程中找到",12,MUTED,false);
        ui.pad(hint,5,0,0,0);
        chips.addView(hint,ui.params(ui.match,27));
        list.addHeaderView(chips,null,false);
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent,v,i,id)->{
            if(parent.getItemAtPosition(i) instanceof Item it)
                a.beforeSwitch("打开示例「"+it.title+"」",false,()->a.example(it.stem,it.title,""));
        });
        list.setOnScrollListener(new AbsListView.OnScrollListener(){
            public void onScrollStateChanged(AbsListView view,int state){
                if(state==SCROLL_STATE_TOUCH_SCROLL&&filter.hasFocus())a.hideKeyboard();
            }
            public void onScroll(AbsListView view,int first,int visible,int total){}
        });
        reload.run();
        filter.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(Editable e){reload.run();}
        });
        return panel;
    }
}
