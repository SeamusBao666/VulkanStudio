package dev.vklab.lab;

import android.app.AlertDialog;
import android.graphics.text.LineBreaker;
import android.text.*;
import android.text.style.*;
import android.view.*;
import android.widget.*;
import java.util.function.Consumer;
import org.json.*;
import static dev.vklab.lab.StudioUi.*;

/** All rows stay visible in a single vertical scroll. Copy uses the same unabridged data. */
final class CapabilityReport {
    private final StudioActivity a;
    private final StudioUi ui;
    final ScrollView scroll;
    private final LinearLayout body;
    private final StringBuilder copy=new StringBuilder();
    private static final int TABLE=0xff101722;

    private final boolean xr;
    private final String api;
    CapabilityReport(StudioActivity a,StudioUi ui,boolean xr){
        this.a=a;this.ui=ui;
        this.xr=xr;
        api=xr?"OpenXR":"Vulkan";
        scroll=new ScrollView(a);
        scroll.setBackgroundColor(PANEL);
        scroll.setMinimumHeight(ui.dp(104));
        body=ui.box(true,0);
        ui.pad(body,16,4,16,10);
        scroll.addView(body,new ScrollView.LayoutParams(ui.match,ui.wrap));
    }
    void render(JSONObject data){
        body.removeAllViews();
        copy.setLength(0);
        copy.append(a.getString(R.string.device_support)+" · ").append(api).append('\n');
        JSONArray sections=data.optJSONArray("sections");
        if(sections==null||sections.length()==0){
            String error=data.optString("error",a.getString(R.string.cannot_query,api));
            body.addView(text(error,14,RED,false));
            copy.append(error);
            return;
        }
        for(int i=0;i<sections.length();i++)section(sections.optJSONObject(i));
    }

    private TextView text(String value,float size,int color,boolean bold){
        TextView t=ui.label(value,size,color,bold);
        t.setSingleLine(false);
        t.setEllipsize(null);
        t.setBreakStrategy(LineBreaker.BREAK_STRATEGY_SIMPLE);
        t.setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
        t.setLineSpacing(ui.dp(2),1f);
        t.setFontFeatureSettings("tnum");
        return t;
    }
    private void section(JSONObject group){
        String title=group.optString("title"),note=group.optString("note");
        var heading=text(title,15,LILAC,true);
        heading.setAccessibilityHeading(true);
        ui.pad(heading,3,12,3,7);
        body.addView(heading,ui.params(ui.match,ui.wrap));
        copy.append('\n').append(title).append('\n');
        LinearLayout table=ui.box(true,TABLE);
        table.setBackground(ui.round(TABLE,10));
        ui.pad(table,11,2,11,2);
        body.addView(table,ui.params(ui.match,ui.wrap));
        JSONArray columns=group.optJSONArray("columns"),rows=group.optJSONArray("rows");
        // A queue count needs less space than a memory capacity. Use one width for the entire column.
        int second=16;
        if(columns.length()==4){
            for(int i=0;i<rows.length();i++)if(rows.optJSONArray(i).optString(1).length()>3)second=26;
            row(table,columns,true,second);
        }
        for(int i=0;i<rows.length();i++)row(table,rows.optJSONArray(i),false,second);
        if(!note.isEmpty()){
            var hint=text(note,12,MUTED,false);
            ui.pad(hint,3,6,3,1);
            body.addView(hint,ui.params(ui.match,ui.wrap));
            copy.append(note).append('\n');
        }
    }
    private void row(LinearLayout table,JSONArray cells,boolean header,int second){
        if(table.getChildCount()>0){
            View divider=new View(a);
            divider.setBackgroundColor(LINE);
            table.addView(divider,new LinearLayout.LayoutParams(ui.match,1));
        }
        LinearLayout line=ui.box(false,0);
        line.setBaselineAligned(false);
        ui.pad(line,0,8,0,8);
        table.addView(line,ui.params(ui.match,ui.wrap));
        boolean pair=cells.length()==2;
        String value=cells.optString(1);
        int status=switch(value){
            case "支持","可见","已授权","已加载","已检测到" -> MINT;
            case "不支持","不可见","未检测到","未授权" -> 0xffffbc93;
            default -> 0;
        };
        for(int i=0;i<cells.length();i++){
            String label=cells.optString(i);
            if(i>0)copy.append('\t');
            copy.append(label.replace('\n',' '));
            boolean last=i==cells.length()-1;
            int color=header?MUTED:pair&&last&&status!=0?status:pair&&i==0&&status==0?MUTED:INK;
            // Allow wrapping between queue capabilities, keeping each individual name together.
            String display=label;
            if(!pair&&!header&&i==2){
                var parts=label.split(" · ");
                for(int n=0;n<parts.length;n++)parts[n]=String.join("\u2060",parts[n].split(""));
                display=String.join(" · ",parts);
            }
            var t=text(display,header?12:pair?13.5f:13,color,last&&status!=0);
            t.setGravity(Gravity.CENTER_VERTICAL|(last?Gravity.END:Gravity.START));
            int split=pair?label.indexOf('\n'):-1;
            if(split>0){
                var spans=new SpannableString(label);
                spans.setSpan(new ForegroundColorSpan(MUTED),split+1,label.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                spans.setSpan(new RelativeSizeSpan(.88f),split+1,label.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                t.setText(spans);
            }
            if(!last)ui.pad(t,0,0,5,0);
            int weight;
            if(pair){
                int left=status!=0?76:cells.optString(0).length()>8?56:42;
                weight=last?100-left:left;
            }
            else weight=switch(i){case 0 -> 16;case 1 -> second;case 2 -> 62-second;default -> 22;};
            line.addView(t,new LinearLayout.LayoutParams(0,ui.wrap,weight));
        }
        copy.append('\n');
    }

    String plain(){return copy.toString();}
    AlertDialog show(Consumer<String> onCopy){
        var status=ui.label(a.getString(R.string.query_support,api),14,MUTED,false);
        status.setGravity(Gravity.CENTER);
        body.addView(status,ui.params(ui.match,90));
        var dialog=StudioControls.dialog(a,StudioControls.NORMAL).setTitle(a.getString(xr?R.string.ui_openxr_support:R.string.ui_vulkan_support))
            .setView(scroll).setPositiveButton(R.string.ui_close,null).setNeutralButton(R.string.copy_report,null).show();
        ui.fitDialog(dialog,680);
        var button=dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        button.setEnabled(false);
        button.setOnClickListener(v->onCopy.accept(plain()));
        new Thread(()->{
            JSONObject data=xr?OpenXrCapabilities.query(a):StudioActivity.queryCapabilities();
            a.runOnUiThread(()->{
                if(!dialog.isShowing()||a.isDestroyed())return;
                render(data);
                button.setEnabled(true);
            });
        },api+"-capabilities").start();
        return dialog;
    }
}
