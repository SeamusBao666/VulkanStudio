package dev.vklab.lab;

import android.app.AlertDialog;
import android.view.*;
import android.widget.*;
import org.json.JSONArray;
import static dev.vklab.lab.StudioUi.*;

/** In-memory transcript for the open conversation. Persistent receipts never become part of the model prompt. */
final class ChatFeed {
    final LinearLayout view;
    private final StudioActivity a;
    private final StudioUi ui;
    private final ReplySpeech speech;
    private final ScrollView scroll;
    private final LinearLayout past,live;
    private final LinearLayout intro;
    private TextView partial,undo,resume,hint,inspect,run,create;
    private final EditText composer;
    private LinearLayout options;
    private boolean follow=true;

    ChatFeed(StudioActivity a,StudioUi ui,ScrollView scroll,EditText input,ReplySpeech speech){
        this.a=a;this.ui=ui;this.scroll=scroll;composer=input;this.speech=speech;
        view=ui.box(true,PANEL);
        intro=ui.box(true,PANEL);
        if(input!=null)intro(input);
        past=ui.box(true,PANEL);view.addView(past);
        live=ui.box(true,PANEL);view.addView(live);
        scroll.setOnScrollChangeListener((v,x,y,oldX,oldY)->{
            if(y!=oldY)follow=!v.canScrollVertically(1)||scroll.getChildAt(0).getHeight()-v.getHeight()-y<ui.dp(48);
        });
        view.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            if(follow&&b-t!=ob-ot)bottom();
        });
    }
    private void intro(EditText input){
        ui.pad(intro,0,12,0,10);
        TextView heading=text("想在这个工程里做什么？",20,INK);
        heading.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        intro.addView(heading);
        hint=text("",13,MUTED);
        ui.pad(hint,0,6,0,12);
        intro.addView(hint);
        var examples=ui.box(false,PANEL);
        intro.addView(examples,ui.params(ui.match,44));
        inspect=example("讲解当前工程","帮我梳理当前工程，从入口开始讲解代码。",input);
        create=example("从零生成示例","请从零写一个完整的 C++ 工程，并说明如何运行。",input);
        examples.addView(inspect,ui.weight(true,1));
        examples.addView(create,ui.weight(true,1));
        examples.addView(new Space(a),ui.params(8,1));
        run=ui.graphics?example("检查运行画面","运行当前工程，看看视口效果，分析可以改进的地方。",input):
            example("检查运行结果","编译并运行当前工程，检查输出和报错。",input);
        examples.addView(run,ui.weight(true,1));
        view.addView(intro);
    }
    void resized(){
        if(follow&&view.isShown())bottom();
    }
    private TextView example(String title,String prompt,EditText input){
        var button=ui.action(title+"   ↗",LILAC,"",v->{
            if(!input.isEnabled())return;
            if(!input.getText().toString().isBlank())input.append("\n");
            input.append(prompt);
            input.setSelection(input.length());
            input.requestFocus();
            a.getWindow().getInsetsController().show(WindowInsets.Type.ime());
        });
        button.setBackground(ui.touch(0xff232e41,14));
        return button;
    }
    private void bottom(){
        scroll.post(()->{
            if(follow&&view.isShown()&&intro.getVisibility()!=View.VISIBLE)
                scroll.scrollTo(0,scroll.getChildAt(0).getHeight());
        });
    }
    private TextView text(String value,int size,int color){
        TextView label=ui.label(value,size,color,false);
        label.setSingleLine(false);label.setEllipsize(null);
        label.setLineSpacing(ui.dp(3),1);
        return label;
    }
    private TextView bubble(LinearLayout parent,String value,boolean user){
        intro.setVisibility(View.GONE);
        TextView line=text(value,15,INK);
        line.setTextIsSelectable(true);
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(ui.wrap,ui.wrap);
        p.gravity=user?Gravity.END:Gravity.START;
        p.setMargins(ui.dp(user?28:0),ui.dp(6),ui.dp(user?0:12),ui.dp(6));
        if(user){
            line.setBackground(ui.round(0xff244549,15));
            ui.pad(line,14,10,14,10);
        }else ui.pad(line,2,4,2,4);
        parent.addView(line,p);
        return line;
    }
    boolean empty(){return intro.getVisibility()==View.VISIBLE;}
    void display(boolean external,boolean chat){
        view.setVisibility(external?View.GONE:View.VISIBLE);
        if(hint!=null&&empty()&&(hint.length()==0||chat!=(create.getVisibility()==View.VISIBLE))){
            hint.setText(chat?"用「＋」附上代码、日志或图片。只生成回复或预览，由你决定是否应用。":
                "授权后可以边聊边改代码。用「＋」附上代码、日志或图片。");
            create.setVisibility(chat?View.VISIBLE:View.GONE);
            inspect.setVisibility(chat?View.GONE:View.VISIBLE);
            run.setVisibility(chat?View.GONE:View.VISIBLE);
        }
        if(resume!=null)resume.setVisibility(chat?View.GONE:View.VISIBLE);
        if(undo!=null)undo.setVisibility(chat?View.GONE:View.VISIBLE);
    }
    void reveal(){
        follow=true;
        bottom();
    }
    void beforeAnswer(AiRequestService.Transcript transcript){
        history(transcript.previous());
        if(!transcript.prompt().isEmpty())user(transcript.prompt());
        // The result viewer scrolls to the start of the answer, including for long replies.
        follow=false;
    }
    void history(JSONArray turns){
        past.removeAllViews();
        earlier(turns,turns.length());
        bottom();
    }
    private void earlier(JSONArray turns,int end){
        int first=Math.max(0,end-12);
        var group=ui.box(true,PANEL);
        past.addView(group,0);
        if(first>0){
            var more=ui.action("↑  查看更早的对话（还剩 "+first+" 轮）",LILAC,"",v->{
                group.removeView(v);
                follow=false;
                earlier(turns,first);
            });
            group.addView(more,ui.params(ui.match,44));
        }
        for(int i=first;i<end;i++){
            var row=turns.optJSONObject(i);
            if(row==null)continue;
            AiHistory.messages(row,(user,value)->{
                bubble(group,value,user);
                if(!user)speech.add(group,value,false);
            });
            if(composer!=null)receipt(group,row.optString("usage"),false,row.optBoolean("interrupted")&&i==turns.length()-1&&live.getChildCount()==0,TaskChanges.from(row.optJSONArray("changes")));
        }
    }
    void user(String value){
        follow=true;
        clearOptions();
        if(undo!=null&&undo.getParent() instanceof ViewGroup bar){bar.removeView(undo);undo=null;}
        if(resume!=null&&resume.getParent() instanceof ViewGroup parent){parent.removeView(resume);resume=null;}
        partial("");
        bubble(live,value,true);
        bottom();
    }
    void step(String value){
        TextView item=text("·   "+value,13,MUTED);
        ui.pad(item,3,4,3,4);
        live.addView(item,ui.params(ui.match,ui.wrap));
    }
    void partial(String value){
        if(value.isEmpty()){
            if(partial!=null)live.removeView(partial);
            partial=null;
        }else if(partial==null)partial=bubble(live,value,false);
        else partial.setText(value);
    }
    void reply(String value){
        if(value.isBlank())return;
        bubble(live,value,false);
        speech.add(live,value,false);
    }
    void question(String value,java.util.List<String> choices){
        reply(value);
        boolean pair=choices.size()==2&&choices.stream().allMatch(choice->choice.length()<=8);
        options=ui.box(!pair,PANEL);
        for(String choice:choices){
            TextView button=ui.action(choice,MINT,"",v->{
                if(a.operator.waiting())a.operator.add(choice);
            });
            button.setSingleLine(false);
            button.setEllipsize(null);
            button.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
            button.setMinHeight(ui.dp(44));
            ui.pad(button,14,8,14,8);
            button.setBackground(ui.touch(0xff20393f,12));
            var params=pair?new LinearLayout.LayoutParams(0,ui.wrap,1):ui.params(ui.match,ui.wrap);
            if(pair&&options.getChildCount()>0)params.setMarginStart(ui.dp(8));
            params.bottomMargin=ui.dp(6);
            options.addView(button,params);
        }
        live.addView(options);
        bottom();
    }
    private void clearOptions(){
        if(options!=null){live.removeView(options);options=null;}
    }
    void receipt(String stats,boolean quota,boolean interrupted,TaskChanges changes){
        receipt(live,stats,quota,interrupted,changes);
        bottom();
    }
    private void receipt(LinearLayout group,String stats,boolean quota,boolean interrupted,TaskChanges changes){
        if(!stats.isBlank()){
            var label=text(stats,12,MUTED);
            ui.pad(label,3,1,3,6);
            group.addView(label,ui.params(ui.match,ui.wrap));
        }
        var files=ui.box(false,PANEL);
        if(!changes.empty()){
            var open=ui.action("查看修改",MINT,"",v->changes.show(a,ui,""));
            open.setBackground(ui.touch(0xff203c40,8));
            files.addView(open,ui.params(96,40));
        }
        if(group==live&&undo!=null)files.addView(undo,ui.params(98,40));
        if(files.getChildCount()>0)group.addView(files,ui.params(ui.match,ui.wrap));
        var recovery=ui.box(false,PANEL);
        if(quota)recovery.addView(ui.action("管理用量 ↗",LILAC,"",v->a.openUsage()),ui.params(116,44));
        if(interrupted){
            resume=example("继续任务","继续上一次中断的任务。先核对当前工程的改动，接着完成未完成部分。",composer);
            recovery.addView(resume,ui.params(108,44));
        }
        if(recovery.getChildCount()>0)group.addView(recovery,ui.params(ui.match,ui.wrap));
    }
    void finish(String value,boolean ok,String replyText){
        clearOptions();
        partial("");
        TextView line=bubble(live,value,false);
        if(!ok)line.setTextColor(RED);
        speech.add(live,replyText,true);
        if(a.operator.canUndo()){
            undo=ui.action("还原草稿",LILAC,"",v->StudioControls.dialog(a,StudioControls.RISK)
                .setTitle("恢复到本轮修改前？")
                .setMessage("会保留已另存的工程。如果期间手动改过文件，只恢复到最近一次手动修改后的版本。")
                .setPositiveButton("恢复",(d,i)->a.operator.undo()).setNegativeButton("取消",null).show());
        }
    }
}
