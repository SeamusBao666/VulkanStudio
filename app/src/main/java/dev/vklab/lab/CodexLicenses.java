package dev.vklab.lab;

import android.app.AlertDialog;
import android.text.*;
import android.text.style.BackgroundColorSpan;
import android.view.*;
import android.widget.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import org.json.JSONException;
import static dev.vklab.lab.StudioUi.*;

/** Read-only offline viewer. No WebView, active hyperlinks, project access or provider session. */
final class CodexLicenses {
    static final class Page extends TextView {
        private Page(StudioActivity a){
            super(a);
            setTextSize(14);
            setTextColor(INK);
            setLineSpacing(a.deviceUi().dp(2),1);
        }
    }
    private record Hit(CodexNotices.Document document,int offset,int length){}

    static void show(StudioActivity a){
        if(!BuildConfig.CODEX_ISOLATED)return;
        var ui=a.deviceUi();
        var box=ui.box(true,PANEL);
        ui.pad(box,16,12,16,0);
        var status=new Page(a);
        status.setText(R.string.ui_loading);
        box.addView(status,ui.params(ui.match,ui.wrap));
        var bar=ui.box(false,PANEL);
        var field=ui.librarySearch(R.string.codex_notices_query);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(120)});
        bar.addView(field,ui.weight(true,1));
        var search=ui.action(a.getString(R.string.codex_notices_search),MINT,"",null);
        bar.addView(search,ui.params(72,ui.match));
        ui.pad(bar,0,6,0,6);
        box.addView(bar,ui.params(ui.match,56));
        var list=new ListView(a);
        box.addView(list,new LinearLayout.LayoutParams(ui.match,ui.dp(360),1));
        var dialog=StudioControls.dialog(a,StudioControls.NORMAL).setTitle(a.getString(R.string.codex_licenses))
            .setView(box).setNegativeButton(a.getString(R.string.ui_close),null).create();
        var worker=Executors.newSingleThreadExecutor();
        dialog.setOnDismissListener(ignored->worker.shutdownNow());
        field.setEnabled(false);
        search.setEnabled(false);
        dialog.show();
        class Catalog {
            List<CodexNotices.Document> docs;
            void load(){
                try{
                    docs=CodexNotices.read(a);
                    find("");
                }catch(IOException|JSONException e){
                    a.runOnUiThread(()->{if(dialog.isShowing())status.setText(R.string.codex_notices_error);});
                }
            }
            void query(){
                if(!dialog.isShowing()||!search.isEnabled())return;
                dialog.getWindow().getInsetsController().hide(WindowInsets.Type.ime());
                var query=field.getText().toString().strip();
                status.setText(R.string.ui_searching);
                field.setEnabled(false);
                search.setEnabled(false);
                list.setAdapter(null);
                worker.execute(()->find(query));
            }
            void find(String query){
                var found=new ArrayList<Hit>();
                var pattern=Pattern.compile(query,Pattern.LITERAL|Pattern.CASE_INSENSITIVE|Pattern.UNICODE_CASE);
                for(var doc:docs){
                    if(Thread.currentThread().isInterrupted())return;
                    if(query.isEmpty()||pattern.matcher(doc.title()).find())found.add(new Hit(doc,0,0));
                    else{
                        var match=pattern.matcher(doc.text());
                        if(match.find())found.add(new Hit(doc,match.start(),match.end()-match.start()));
                    }
                }
                a.runOnUiThread(()->{
                    if(!dialog.isShowing()||a.isFinishing()||a.isDestroyed())return;
                    field.setEnabled(true);
                    search.setEnabled(true);
                    status.setText(found.isEmpty()?R.string.ui_no_matches_try_a_different_search:R.string.codex_notices_intro);
                    list.setAdapter(new ArrayAdapter<Hit>(a,android.R.layout.simple_list_item_1,found){
                        @Override public View getView(int index,View reuse,ViewGroup parent){
                            var row=reuse instanceof TextView text?text:ui.label("",14,LILAC,false);
                            ui.pad(row,0,10,0,10);
                            row.setMinHeight(ui.dp(48));
                            row.setSingleLine(false);
                            row.setMaxLines(2);
                            row.setText(getItem(index).document().title());
                            return row;
                        }
                    });
                    list.setOnItemClickListener((parent,row,index,id)->read(a,found.get(index)));
                });
            }
        }
        var catalog=new Catalog();
        search.setOnClickListener(v->catalog.query());
        field.setOnEditorActionListener((v,id,event)->{catalog.query();return true;});
        worker.execute(catalog::load);
    }

    private static void read(StudioActivity a,Hit hit){
        var ui=a.deviceUi();
        var scroll=new ScrollView(a);
        scroll.setBackgroundColor(PANEL);
        var page=new Page(a);
        page.setTextIsSelectable(true);
        ui.pad(page,16,12,16,12);
        scroll.addView(page);
        var dialog=StudioControls.dialog(a,StudioControls.NORMAL).setTitle(hit.document().title())
            .setView(scroll).setNegativeButton(a.getString(R.string.ui_close),null)
            .setNeutralButton(a.getString(R.string.codex_notices_prev),null)
            .setPositiveButton(a.getString(R.string.codex_notices_next),null).show();
        var previous=dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        var next=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        var text=hit.document().text();
        // Bound layout and ui_list size even for the Rust copyright file. Preserve exact text.
        var starts=new ArrayList<Integer>();
        int initial=0;
        for(int i=0;i<text.length();){
            if(i<=hit.offset())initial=starts.size();
            starts.add(i);
            int end=Math.min(i+2800,text.length());
            if(end<text.length()&&Character.isHighSurrogate(text.charAt(end-1)))end--;
            if(end>hit.offset()&&end<hit.offset()+hit.length())end=hit.offset();
            i=end;
        }
        starts.add(text.length());
        class Reader {
            int index;
            void display(int at){
                index=at;
                int start=starts.get(at),end=starts.get(at+1);
                var body=new SpannableString(text.substring(start,end));
                if(hit.length()>0&&hit.offset()>=start&&hit.offset()<end)
                    body.setSpan(new BackgroundColorSpan(0xff42578b),hit.offset()-start,
                        hit.offset()+hit.length()-start,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                page.setText(body);
                previous.setEnabled(at>0);
                next.setEnabled(at+2<starts.size());
                dialog.setTitle(hit.document().title()+"  ·  "+(at+1)+"/"+(starts.size()-1));
                scroll.scrollTo(0,0);
                if(hit.length()>0&&hit.offset()>=start&&hit.offset()<end)page.post(()->{
                    var layout=page.getLayout();
                    if(index==at&&layout!=null)scroll.scrollTo(0,layout.getLineTop(layout.getLineForOffset(hit.offset()-start)));
                });
            }
        }
        var reader=new Reader();
        previous.setOnClickListener(v->reader.display(reader.index-1));
        next.setOnClickListener(v->reader.display(reader.index+1));
        reader.display(initial);
    }
}
