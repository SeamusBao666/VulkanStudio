package dev.vklab.lab;

import android.app.AlertDialog;
import android.graphics.Typeface;
import android.text.*;
import android.text.style.ForegroundColorSpan;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.util.*;
import java.util.regex.Pattern;
import static dev.vklab.lab.StudioUi.*;

/** Literal search over the editor snapshot. Text offsets stay in Android's UTF-16 coordinates. */
final class CodeSearch {
    record Hit(String path,int line,int start,int end){}
    private final StudioActivity a;
    private final StudioUi ui;
    private final Project source;
    private final String active;
    private final EditText query,replacement;
    private final TextView file,project,summary,replace,empty;
    private final ListView list;
    private final AlertDialog dialog;
    private final Results results=new Results();
    private List<Hit> hits=List.of();
    private boolean whole;
    private int revision;

    static List<Hit> search(Project source,String active,String query,boolean whole){
        var hits=new ArrayList<Hit>();
        if(query.isEmpty())return hits;
        var match=Pattern.compile(query,Pattern.LITERAL|Pattern.CASE_INSENSITIVE|Pattern.UNICODE_CASE);
        if(whole)for(String folder:source.folders){
            var m=match.matcher(folder);
            if(m.find())hits.add(new Hit(folder,0,m.start(),m.end()));
        }
        for(var entry:source.files.entrySet()){
            String path=entry.getKey(),text=entry.getValue();
            if(!whole&&!path.equals(active))continue;
            if(whole){
                var name=match.matcher(path);
                if(name.find())hits.add(new Hit(path,0,name.start(),name.end()));
            }
            if(Project.binaryFile(path))continue;
            var m=match.matcher(text);
            int line=1,offset=0;
            while(m.find()){
                while(offset<m.start())if(text.charAt(offset++)=='\n')line++;
                hits.add(new Hit(path,line,m.start(),m.end()));
            }
        }
        return hits;
    }

    CodeSearch(StudioActivity a,StudioUi ui){
        this.a=a;this.ui=ui;
        active=a.activePath();
        source=a.current().copy();
        LinearLayout panel=ui.box(true,PANEL);ui.pad(panel,14,10,14,0);
        ScrollView controls=new ScrollView(a);
        LinearLayout box=ui.box(true,PANEL);
        controls.addView(box);
        panel.addView(controls,ui.params(ui.match,ui.wrap));
        LinearLayout scope=ui.box(false,BG);
        scope.setBackground(ui.round(BG,10));ui.pad(scope,3,3,3,3);
        file=ui.action(a.getString(R.string.ui_this_file),INK,"",v->scope(false));
        project=ui.action(a.getString(R.string.ui_project),INK,"",v->scope(true));
        scope.addView(file,ui.weight(true,1));scope.addView(project,ui.weight(true,1));
        box.addView(scope,ui.params(ui.match,42));
        query=input(a.getString(R.string.ui_find_code));
        query.setImeOptions(query.getImeOptions()|EditorInfo.IME_ACTION_SEARCH);
        query.setOnEditorActionListener((view,id,event)->{
            if(id!=EditorInfo.IME_ACTION_SEARCH)return false;
            next(false);
            return true;
        });
        box.addView(query,ui.params(ui.match,48));
        replacement=input(a.getString(R.string.ui_replace_with));
        box.addView(replacement,ui.params(ui.match,46));
        replacement.setVisibility(View.GONE);
        LinearLayout bar=ui.box(false,PANEL);
        summary=ui.label("",12,MUTED,false);ui.pad(summary,6,0,0,0);
        bar.addView(summary,ui.weight(true,1));
        replace=ui.action(a.getString(R.string.ui_replace),LILAC,"",v->{
            if(replacement.getVisibility()==View.GONE){
                replacement.setVisibility(View.VISIBLE);
                ((TextView)v).setText(a.getString(R.string.ui_replace_one));
                replacement.requestFocus();
            }else next(true);
        });
        a.controls.protect(replace); // Automated replacements use edit and its unique-match check.
        bar.addView(replace,ui.params(75,38));
        box.addView(bar,ui.params(ui.match,38));
        list=new ListView(a);
        list.setAdapter(results);
        list.setFastScrollEnabled(true);
        list.setOnItemClickListener((parent,view,index,id)->open(hits.get(index),false));
        FrameLayout pane=new FrameLayout(a);
        pane.setMinimumHeight(ui.dp(208));
        pane.addView(list);
        empty=ui.label("",14,MUTED,false);
        empty.setGravity(Gravity.CENTER);
        pane.addView(empty);
        list.setEmptyView(empty);
        panel.addView(pane,new LinearLayout.LayoutParams(ui.match,ui.dp(260),1));
        panel.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            boolean side=r-l>=ui.dp(520);
            if(side==(panel.getOrientation()==LinearLayout.HORIZONTAL))return;
            panel.setOrientation(side?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
            controls.setLayoutParams(side?ui.params(244,ui.match):ui.params(ui.match,ui.wrap));
            ui.pad(controls,0,0,side?14:0,0);
            pane.setLayoutParams(new LinearLayout.LayoutParams(side?0:ui.match,side?ui.wrap:ui.dp(260),1));
            panel.post(panel::requestLayout);
        });
        // A result can contain a literal excerpt of an unselected document. Keep
        // the user's full search local; automated search uses StudioActions.find.
        var builder=source.hasDocuments()?
            new AlertDialog.Builder(a):StudioControls.dialog(a,StudioControls.NORMAL);
        dialog=builder.setView(panel).setNegativeButton(a.getString(R.string.ui_close),null)
            .setPositiveButton(a.getString(R.string.ui_next),null).create();
        dialog.setOnDismissListener(d->revision++);
        query.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence text,int start,int count,int after){}
            public void onTextChanged(CharSequence text,int start,int before,int count){}
            public void afterTextChanged(Editable text){update();}
        });
    }

    private EditText input(String hint){
        EditText t=new EditText(a);
        t.setHint(hint);
        t.setSingleLine(true);
        t.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI|EditorInfo.IME_FLAG_NO_FULLSCREEN);
        t.setTextSize(15);
        t.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS|
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        return t;
    }
    void show(String previous,boolean all){
        dialog.setOnShowListener(ignore->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->next(false)));
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dialog.show();
        ui.fitDialog(dialog,720);
        int start=ui.editor.getSelectionStart(),end=ui.editor.getSelectionEnd();
        if(start>=0&&end>start&&end-start<200)previous=ui.editor.getText().subSequence(start,end).toString();
        query.setText(previous);
        query.selectAll();
        query.requestFocus();
        scope(all);
    }
    private void scope(boolean all){
        whole=all;
        for(TextView tab:List.of(file,project)){
            boolean on=all==(tab==project);
            tab.setSelected(on);tab.setTextColor(on?MINT:MUTED);
            tab.setBackground(ui.touch(on?0xff203c40:BG,7));
        }
        query.setHint(all?a.getString(R.string.ui_find_file_names_paths_or_code):a.getString(R.string.ui_search)+a.fileLabel(active,false));
        replace.setVisibility(all?View.GONE:View.VISIBLE);
        replace.setText(a.getString(R.string.ui_replace));
        replacement.setVisibility(View.GONE);
        update();
    }

    private void update(){
        String text=query.getText().toString();
        int request=++revision;
        boolean all=whole;
        hits=List.of();
        results.notifyDataSetChanged();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        summary.setText(text.isEmpty()?(all?a.getString(R.string.ui_search_folders_and_all_text_files):a.fileLabel(active,false)):a.getString(R.string.ui_searching));
        empty.setText(text.isEmpty()?a.getString(R.string.ui_enter_a_search_term):a.getString(R.string.ui_searching));
        if(text.isEmpty())return;
        query.postDelayed(()->{
            if(revision!=request)return;
            new Thread(()->{
                List<Hit> found=search(source,active,text,all);
                a.runOnUiThread(()->{
                    if(revision!=request||!dialog.isShowing()||a.isDestroyed())return;
                    hits=found;
                    summary.setText(found.isEmpty()?a.getString(R.string.ui_no_results):found.size()+a.getString(R.string.ui_matches));
                    if(found.isEmpty())empty.setText(a.getString(R.string.ui_no_matches_try_a_different_search));
                    results.notifyDataSetChanged();
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(!hits.isEmpty());
                    list.setSelection(0);
                });
            },"Studio-Search").start();
        },140);
    }
    private void next(boolean change){
        if(hits.isEmpty())return;
        int position=change?ui.editor.getSelectionStart():ui.editor.getSelectionEnd();
        int current=-1;
        for(int i=0;i<hits.size();i++){
            Hit hit=hits.get(i);
            if(!active.equals(hit.path()))continue;
            if(hit.line()>0&&hit.start()>=position){open(hit,change);return;}
            current=i;
        }
        open(hits.get((current+1)%hits.size()),change);
    }
    private void open(Hit hit,boolean change){
        dialog.dismiss();
        if(!source.name.equals(a.current().name)||!source.id().equals(a.current().id())){
            a.hint(a.getString(R.string.ui_project_changed_search_again));return;
        }
        a.searchState(query.getText().toString(),whole);
        if(source.folders.contains(hit.path())){a.files();ui.explorer.showFolder(hit.path());return;}
        a.select(hit.path());
        if(hit.line()==0)return;
        ui.editor.requestFocus();
        int end=hit.end();
        if(change){
            String value=replacement.getText().toString();
            if(!ui.editor.accepts(value,0,value.length(),ui.editor.getText(),hit.start(),end)){
                a.hint(a.getString(R.string.ui_replacement_exceeds_project_size_or_contains));return;
            }
            ui.editor.getText().replace(hit.start(),end,value);
            end=hit.start()+value.length();
        }
        ui.editor.reveal(hit.start(),end);
    }

    private final class Results extends BaseAdapter {
        public int getCount(){return hits.size();}
        public Hit getItem(int position){return hits.get(position);}
        public long getItemId(int position){return position;}
        public View getView(int position,View recycled,ViewGroup parent){
            LinearLayout row=(LinearLayout)recycled;
            if(row==null){
                row=ui.box(true,PANEL);ui.pad(row,7,4,7,6);
                var title=ui.label("",12,LILAC,true);
                title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                row.addView(title,ui.params(ui.match,22));
                var sample=ui.label("",13,INK,false);sample.setTypeface(Typeface.MONOSPACE);
                row.addView(sample,ui.params(ui.match,25));
            }
            Hit hit=getItem(position);
            String path=hit.path();
            boolean name=hit.line()==0;
            ((TextView)row.getChildAt(0)).setText(name?(source.folders.contains(path)?a.getString(R.string.ui_folder):a.getString(R.string.ui_file_tree))+"  ·  "+a.fileLabel(path,false):a.fileLabel(path,true)+a.getString(R.string.ui_line)+hit.line()+a.getString(R.string.ui_line_suffix));
            String value=name?path:source.files.get(path);
            int start=hit.start(),end=hit.end();
            while(start>0&&hit.start()-start<10&&value.charAt(start-1)!='\n')start--;
            while(end<value.length()&&end-hit.end()<100&&value.charAt(end)!='\n')end++;
            var span=new SpannableString(value.substring(start,end).replace('\t',' '));
            span.setSpan(new ForegroundColorSpan(MINT),hit.start()-start,hit.end()-start,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            ((TextView)row.getChildAt(1)).setText(span);
            return row;
        }
    }
}
