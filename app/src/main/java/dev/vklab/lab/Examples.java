package dev.vklab.lab;

import android.app.*;
import android.view.*;
import android.widget.*;
import android.text.*;
import android.graphics.Typeface;
import java.util.*;
import static dev.vklab.lab.StudioUi.*;

final class Examples {
    private final StudioActivity a;
    private final StudioUi ui;
    private final List<Item> items=new ArrayList<>(),group=new ArrayList<>();
    private Item active;
    private record Item(String title,String stem,String subtitle){}
    Examples(StudioActivity host,StudioUi ui){
        a=host;this.ui=ui;
        for(String line:Project.asset(a,"examples.tsv").split("\n")){
            String[] f=line.strip().split("\t");
            if(f.length==3)items.add(new Item(f[0],"ondevice/"+f[1],f[2]));
        }
    }
    void restore(Project p){
        active=null;
        for(Item it:items)if(it.title.equals(p.name)){active=it;break;}
    }
    void show(){
        LinearLayout panel=ui.box(true,PANEL);
        ui.pad(panel,10,10,10,7);
        LinearLayout head=ui.box(false,PANEL);
        TextView title=ui.label("示例",20,INK,true);
        ui.pad(title,9,0,0,0);
        head.addView(title,ui.weight(true,1));
        TextView gpu=ui.action("设备兼容性  ›",MINT,"",null);
        head.addView(gpu,ui.params(110,42));
        panel.addView(head,ui.params(ui.match,44));
        EditText filter=new EditText(a);
        filter.setSingleLine();filter.setHint("搜索示例、标签或 API");
        filter.setTextSize(14);filter.setBackground(ui.round(BG,10));filter.setTextColor(INK);filter.setHintTextColor(MUTED);
        ui.pad(filter,14,0,8,0);panel.addView(filter,ui.params(ui.match,42));
        panel.setFocusableInTouchMode(true);panel.requestFocus();
        ListView list=new ListView(a);list.setDividerHeight(0);
        AlertDialog d=new AlertDialog.Builder(a).setView(panel).create();
        gpu.setOnClickListener(v->{d.dismiss();a.capabilities();});
        Tags tags=new Tags(a,ui,"examples");
        BaseAdapter adapter=new BaseAdapter(){
            public int getCount(){return group.size();}
            public Item getItem(int i){return group.get(i);}
            public long getItemId(int i){return i;}
            public View getView(int i,View v,ViewGroup parent){
                Item it=getItem(i);
                boolean chosen=it==active;
                LinearLayout row=ui.box(false,PANEL);
                row.setBackground(ui.touch(chosen?0xff20343e:PANEL,10));
                ui.pad(row,7,7,8,7);
                TextView number=ui.label(String.format(Locale.ROOT,"%02d",items.indexOf(it)+1),12,chosen?MINT:LILAC,true);
                number.setGravity(Gravity.CENTER);number.setTypeface(Typeface.MONOSPACE);
                row.addView(number,ui.params(34,40));
                LinearLayout lines=ui.box(true,0x00000000);
                ui.pad(lines,8,0,3,0);
                lines.addView(ui.label(it.title,15,chosen?MINT:INK,true),ui.params(ui.match,25));
                lines.addView(ui.label(it.subtitle,11.8f,MUTED,false),ui.params(ui.match,22));
                row.addView(lines,new LinearLayout.LayoutParams(0,ui.wrap,1));
                String text=tags.display(it.stem);
                if(!text.isEmpty())lines.addView(ui.label(text,11.5f,MINT,false),ui.params(ui.match,20));
                row.addView(tags.button(it.stem,it.title),ui.params(48,43));return row;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent,v,i,id)->{
            Item it=group.get(i);d.dismiss();a.example(it.stem,it.title,"");
        });
        list.setOnItemLongClickListener((parent,v,i,id)->{
            Item it=group.get(i);tags.edit(it.stem,it.title);return true;
        });
        Runnable reload=()->{
            String query=filter.getText().toString().trim().toLowerCase(Locale.ROOT);
            group.clear();
            for(Item item:items)if(tags.matches(item.stem)&&
                (item.title+" "+item.subtitle+" "+item.stem+" "+tags.display(item.stem)).toLowerCase(Locale.ROOT).contains(query))
                group.add(item);
            title.setText(group.isEmpty()?"无匹配示例":group.size()==items.size()?"示例":"示例 · "+group.size());
            adapter.notifyDataSetChanged();list.setSelection(0);
        };
        tags.mount(panel,reload);panel.addView(list,new LinearLayout.LayoutParams(ui.match,0,1));
        reload.run();
        filter.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(Editable e){reload.run();}
        });
        d.show();
        Window w=d.getWindow();
        w.setBackgroundDrawable(ui.round(PANEL,19));
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN|WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        w.setLayout(Math.min(ui.dp(525),ui.root.getWidth()-ui.dp(24)),Math.min(ui.dp(690),(int)(ui.root.getHeight()*.87)));
    }
}
