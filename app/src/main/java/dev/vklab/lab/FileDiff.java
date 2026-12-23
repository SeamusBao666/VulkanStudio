package dev.vklab.lab;

import android.graphics.Typeface;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;
import static dev.vklab.lab.StudioUi.*;

/** Read-only view of one live buffer. No changes to the editor, task archive or project. */
final class FileDiff {
    private static final ExecutorService WORKER=Executors.newSingleThreadExecutor();
    private static final int PAPER=0xff161923;
    private final StudioUi ui;
    final LinearLayout root;
    private final TextView title,plus,minus,position,previous,next,status,upperLabel,lowerLabel;
    private final ListView upper,lower;
    private Future<?> task;
    private int revision,index;
    private String baseline;
    private LineDiff diff;
    boolean split;

    FileDiff(StudioUi ui){
        this.ui=ui;
        root=ui.box(true,PAPER);
        root.setVisibility(View.GONE);
        var bar=ui.box(false,0xff1d2636);
        ui.pad(bar,10,0,2,0);
        root.addView(bar,ui.params(ui.match,36));
        title=ui.label("",12,LILAC,true);
        bar.addView(title,ui.weight(true,1));
        plus=ui.label("",12,MINT,true);
        minus=ui.label("",12,RED,true);
        bar.addView(plus);bar.addView(minus);
        ui.pad(minus,6,0,4,0);
        previous=ui.toolbar(ui.a.getString(R.string.ui_previous_change),"left",LILAC,v->jump(index-1));
        next=ui.toolbar(ui.a.getString(R.string.ui_next_change),"right",LILAC,v->jump(index+1));
        position=ui.label("",12,INK,false);
        bar.addView(previous,ui.params(38,36));
        bar.addView(position);
        bar.addView(next,ui.params(38,36));
        var edit=ui.action(ui.a.getString(R.string.ui_edit_action),MINT,"",v->ui.setConsolePage(false));
        edit.setTextSize(12);
        bar.addView(edit,ui.params(46,36));
        status=ui.label("",13,MUTED,false);
        status.setGravity(Gravity.CENTER);
        status.setSingleLine(false);
        root.addView(status,ui.weight(false,1));
        upperLabel=caption(RED,0xff33242f);
        upper=pane();
        lowerLabel=caption(MINT,0xff173333);
        lower=pane();
        lowerLabel.setText(ui.a.getString(R.string.ui_draft));
    }
    private TextView caption(int color,int background){
        var view=ui.label("",11,color,true);
        view.setBackgroundColor(background);
        ui.pad(view,10,0,0,0);
        root.addView(view,ui.params(ui.match,23));
        return view;
    }
    private ListView pane(){
        var view=new ListView(ui.a);
        view.setDivider(null);
        view.setSelector(android.R.color.transparent);
        root.addView(view,ui.weight(false,1));
        return view;
    }
    boolean active(){return root.getVisibility()==View.VISIBLE;}
    void close(){
        revision++;
        if(task!=null)task.cancel(true);
        task=null;diff=null;
        upper.setAdapter(null);lower.setAdapter(null);
        root.setVisibility(View.GONE);
    }
    void open(String saved,String draft,boolean named,boolean stacked){
        close();
        int ticket=revision;
        split=stacked;
        index=0;
        baseline=saved==null?ui.a.getString(R.string.ui_new_file):named?ui.a.getString(R.string.ui_last_save):ui.a.getString(R.string.ui_when_opened);
        root.setVisibility(View.VISIBLE);
        message(ui.a.getString(R.string.ui_comparing));
        if(draft.equals(saved)){
            message(named?ui.a.getString(R.string.ui_no_unsaved_changes):ui.a.getString(R.string.ui_unchanged_since_opening));
            return;
        }
        if(saved==null&&draft.isEmpty()){
            message(ui.a.getString(R.string.ui_new_empty_file_unsaved));
            return;
        }
        task=WORKER.submit(()->{
            try{
                var result=new LineDiff(saved==null?"":saved,draft);
                ui.root.post(()->{
                    if(ticket!=revision)return;
                    diff=result;
                    render();
                });
            }catch(IllegalArgumentException ex){
                ui.root.post(()->{if(ticket==revision)message(ex.getMessage());});
            }
        });
    }
    void stack(){
        split=true;
        if(diff==null)heading();else render();
    }
    private void heading(){
        String mode=split?ui.a.getString(R.string.diff_stacked):ui.a.getString(R.string.diff_inline,baseline);
        title.setText(diff!=null&&diff.coarse?ui.a.getString(R.string.diff_coarse,mode):mode);
    }
    private void message(String text){
        heading();
        status.setText(text);
        status.setVisibility(View.VISIBLE);
        for(View v:List.of(plus,minus,previous,position,next,upperLabel,upper,lowerLabel,lower))v.setVisibility(View.GONE);
    }
    private void render(){
        heading();
        status.setVisibility(View.GONE);
        plus.setText(ui.a.getString(R.string.diff_added,diff.added));
        minus.setText(ui.a.getString(R.string.diff_removed,diff.removed));
        plus.setVisibility(View.VISIBLE);minus.setVisibility(View.VISIBLE);
        for(View v:List.of(previous,position,next))v.setVisibility(diff.edits.size()>1?View.VISIBLE:View.GONE);
        upperLabel.setText(baseline);
        for(View v:List.of(upperLabel,lowerLabel,lower))v.setVisibility(split?View.VISIBLE:View.GONE);
        upper.setVisibility(View.VISIBLE);
        upper.setAdapter(new Rows(split?Side.OLD:Side.BOTH));
        if(split)lower.setAdapter(new Rows(Side.NEW));
        jump(index);
    }
    private void jump(int target){
        if(diff==null)return;
        index=Math.floorMod(target,diff.edits.size());
        position.setText(ui.a.getString(R.string.diff_position,index+1,diff.edits.size()));
        locate(upper);
        if(split)locate(lower);
    }
    private void locate(ListView pane){
        int row=((Rows)pane.getAdapter()).starts[index];
        pane.setSelectionFromTop(row,ui.dp(split?20:40));
    }

    // Lists share the source strings. Only bind text and line numbers for visible rows.
    private enum Side { OLD, NEW, BOTH }
    private record Section(int row,int line,LineDiff.Lines source,int sign){}
    private final class Rows extends BaseAdapter {
        final int[] starts=new int[diff.edits.size()];
        final List<Section> sections=new ArrayList<>();
        int count;
        Rows(Side side){
            boolean old=side==Side.OLD;
            var source=old?diff.before:diff.after;
            int line=0,i=0;
            for(var e:diff.edits){
                add(source,line,old?e.oldStart():e.newStart(),0);
                starts[i++]=count;
                if(side!=Side.NEW)add(diff.before,e.oldStart(),e.oldEnd(),-1);
                if(side!=Side.OLD)add(diff.after,e.newStart(),e.newEnd(),1);
                // Show the location of pure insertions/deletions on the empty side too.
                if(count==starts[i-1])add(null,0,1,side==Side.OLD?-1:1);
                line=old?e.oldEnd():e.newEnd();
            }
            add(source,line,source.size(),0);
        }
        private void add(LineDiff.Lines source,int start,int end,int sign){
            if(start==end)return;
            sections.add(new Section(count,start,source,sign));
            count+=end-start;
        }
        public int getCount(){return count;}
        public long getItemId(int row){return row;}
        public Section getItem(int row){
            int lo=0,hi=sections.size();
            while(hi-lo>1){
                int mid=(lo+hi)/2;
                if(sections.get(mid).row<=row)lo=mid;else hi=mid;
            }
            return sections.get(lo);
        }
        public boolean areAllItemsEnabled(){return false;}
        public boolean isEnabled(int row){return false;}
        public View getView(int row,View recycled,ViewGroup parent){
            LinearLayout view=(LinearLayout)recycled;
            if(view==null){
                view=ui.box(false,PAPER);
                view.setGravity(Gravity.TOP);
                TextView number=ui.label("",10.5f,MUTED,false);
                number.setGravity(Gravity.END);
                number.setTypeface(Typeface.MONOSPACE);
                ui.pad(number,0,4,6,0);
                view.addView(number,ui.params(58,ui.wrap));
                TextView code=ui.label("",12,INK,false);
                code.setSingleLine(false);code.setEllipsize(null);
                code.setTextDirection(View.TEXT_DIRECTION_LTR);
                code.setTypeface(Typeface.MONOSPACE);
                ui.pad(code,0,2,8,2);
                view.addView(code,ui.params(ui.match,ui.wrap));
            }
            TextView number=(TextView)view.getChildAt(0),code=(TextView)view.getChildAt(1);
            Section s=getItem(row);
            int line=s.line+row-s.row;
            int color=s.sign<0?RED:s.sign>0?MINT:MUTED;
            view.setBackgroundColor(s.sign==0||s.source==null?PAPER:s.sign<0?0xff40252f:0xff143931);
            number.setTextColor(color);
            code.setTextColor(s.source==null?MUTED:s.sign==0?0xffc3ccdf:s.sign<0?0xffffbec0:0xffa1f3d9);
            number.setText(s.source==null?"⋯":(line+1)+(s.sign<0?" −":s.sign>0?" +":"  "));
            code.setText(s.source==null?(s.sign<0?ui.a.getString(R.string.ui_inserted_here):ui.a.getString(R.string.ui_removed_here)):s.source.display(line,s.sign!=0));
            return view;
        }
    }
}
