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
    private record ToolRow(TextView view,String label,String outcome){}
    private final java.util.Map<String,ToolRow> tools=new java.util.HashMap<>();
    private boolean follow=true;
    // Only the already displayed user bubble. Never inspect tools, replies or page contents.
    private TextView recentUser;
    String feedbackCode="";
    Object feedbackMessage(){return recentUser;}
    String feedbackText(){return recentUser==null?"":recentUser.getText().toString();}
    void clearFeedback(){recentUser=null;feedbackCode="";}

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
        TextView heading=text(a.getString(R.string.ui_what_would_you_like_to_do),20,INK);
        heading.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        intro.addView(heading);
        hint=text("",13,MUTED);
        ui.pad(hint,0,6,0,12);
        intro.addView(hint);
        if(BuildConfig.PLAY){
            var note=text(a.getString(R.string.play_ai_transfers),12,MUTED);
            intro.addView(note);
            intro.addView(ui.action(a.getString(R.string.play_privacy),LILAC,"",v->PlayPrivacy.show(a)),ui.params(ui.wrap,44));
        }
        var examples=ui.box(false,PANEL);
        intro.addView(examples,ui.params(ui.match,44));
        inspect=example(a.getString(R.string.ui_explain_project),a.getString(R.string.ui_walk_me_through_this_project_starting),input);
        create=example(a.getString(R.string.ui_build_from_scratch),a.getString(R.string.ui_write_a_complete_c_project_from),input);
        examples.addView(inspect,ui.weight(true,1));
        examples.addView(create,ui.weight(true,1));
        examples.addView(new Space(a),ui.params(8,1));
        run=ui.graphics?example(a.getString(R.string.ui_check_viewport),a.getString(R.string.ui_run_this_project_inspect_the_viewport),input):
            example(a.getString(R.string.ui_check_results),a.getString(R.string.ui_build_and_run_this_project_and),input);
        examples.addView(run,ui.weight(true,1));
        view.addView(intro,0);
    }
    void languageChanged(){
        if(composer==null||!empty())return;
        view.removeView(intro);
        intro.removeAllViews();
        intro(composer);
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
            hint.setText(chat?a.getString(R.string.ui_attach_code_logs_or_images_with):
                a.getString(R.string.ui_authorize_edits_and_keep_chatting_use));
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
        transcript.images().forEach(image->image(null,image,true));
        // The result viewer scrolls to the start of the answer, including for long replies.
        follow=false;
    }
    void history(JSONArray turns){
        if(live.getChildCount()==0)clearFeedback();
        past.removeAllViews();
        earlier(turns,turns.length());
        bottom();
    }
    private void earlier(JSONArray turns,int end){
        int first=Math.max(0,end-12);
        var group=ui.box(true,PANEL);
        past.addView(group,0);
        if(first>0){
            var more=ui.action(a.getString(R.string.ui_earlier_messages)+first+a.getString(R.string.ui_turns_left),LILAC,"",v->{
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
                var line=bubble(group,value,user);
                if(user&&end==turns.length()&&live.getChildCount()==0)recentUser=line;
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
        recentUser=bubble(live,value,true);
        feedbackCode="";
        bottom();
    }
    void step(String value){
        TextView item=text("·   "+value,13,MUTED);
        ui.pad(item,3,4,3,4);
        live.addView(item,ui.params(ui.match,ui.wrap));
    }
    // Only this open feed retains local thumbnails. A failed or superseded
    // model delivery is distinct from the user being able to inspect a frame.
    private record Card(LinearLayout row,long cost){}
    private final java.util.ArrayDeque<Card> cards=new java.util.ArrayDeque<>();
    private long retained;
    void image(String id,AiImage image,boolean sent){
        while(!cards.isEmpty()&&retained+image.cost()>AiImage.BUDGET){
            var old=cards.removeFirst();
            retained-=old.cost();
            old.row().removeAllViews();
            old.row().addView(text(a.getString(R.string.ai_image_released),12,MUTED));
        }
        var row=ui.box(true,BG);
        row.setTag(id);
        row.setBackground(ui.round(BG,10));
        ui.pad(row,10,6,10,6);
        row.addView(image.thumb(a),ui.params(ui.match,120));
        var source=text(image.caption()+(sent?"":" · "+a.getString(R.string.ai_preview_local)),12,sent?MUTED:LILAC);
        source.setOnClickListener(v->image.inspect(a));
        row.addView(source,ui.params(ui.match,ui.wrap));
        var params=ui.params(ui.match,ui.wrap);
        params.bottomMargin=ui.dp(6);
        live.addView(row,params);
        cards.add(new Card(row,image.cost()));
        retained+=image.cost();
        bottom();
    }
    void describe(String id,ToolSummary summary){
        var row=tools.get(id);
        if(row==null)return;
        tools.put(id,new ToolRow(row.view(),summary.label(),summary.outcome()));
        if(summary.outcome().isEmpty())row.view().setText(a.getString(R.string.ai_tool_status,
            summary.label(),a.getString(R.string.ui_running_status)));
    }
    void tool(String id,String label,AgentDriver.Phase phase){
        if(id==null)return;
        if(phase==AgentDriver.Phase.STARTED){
            TextView line=text(a.getString(R.string.ai_tool_status,label,a.getString(R.string.ui_running_status)),13,MUTED);
            tools.put(id,new ToolRow(line,label,""));
            ui.pad(line,3,4,3,4);
            live.addView(line,ui.params(ui.match,ui.wrap));
            bottom();
        }else{
            ToolRow row=tools.remove(id);
            if(row==null)return;
            boolean failed=phase==AgentDriver.Phase.FAILED;
            String outcome=failed?a.getString(R.string.ai_tool_failed):
                row.outcome().isEmpty()?a.getString(R.string.ui_completed):row.outcome();
            row.view().setText(a.getString(R.string.ai_tool_status,row.label(),outcome));
            if(failed)row.view().setTextColor(RED);
        }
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
    // Live error card only. Take a snapshot so no task, SDK or conversation is retained.
    void dshStatus(DshDriver driver){
        String counts="VicoFun DSH · Android API "+android.os.Build.VERSION.SDK_INT+driver.delayReceipt();
        var copy=ui.action("复制脱敏状态",MINT,"",v->{
            if(!a.foreground()||a.controls.clicking())return;
            try{
                var clipboard=a.getSystemService(android.content.ClipboardManager.class);
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("VicoFun DSH",counts));
                ((TextView)v).setText("状态已复制");
            }catch(RuntimeException denied){((TextView)v).setText("复制失败，点此重试");}
        });
        live.addView(copy,ui.params(ui.match,44));
        bottom();
    }
    void receipt(String stats,boolean quota,boolean interrupted,TaskChanges changes){
        receipt(live,stats,quota,interrupted,changes);
        bottom();
    }
    private void receipt(LinearLayout group,String stats,boolean quota,boolean interrupted,TaskChanges changes){
        if(!stats.isBlank()){
            var label=text(stats,12,MUTED);
            WebResearch.links(a,label,stats);
            ui.pad(label,3,1,3,6);
            group.addView(label,ui.params(ui.match,ui.wrap));
        }
        var files=ui.box(false,PANEL);
        if(!changes.empty()){
            var open=ui.action(a.getString(R.string.ui_view_edits),MINT,"",v->changes.show(a,ui,""));
            open.setBackground(ui.touch(0xff203c40,8));
            files.addView(open,ui.params(96,40));
        }
        if(group==live&&undo!=null)files.addView(undo,ui.params(98,40));
        if(files.getChildCount()>0)group.addView(files,ui.params(ui.match,ui.wrap));
        var recovery=ui.box(false,PANEL);
        if(quota)recovery.addView(ui.action(a.getString(BuildConfig.PLAY?R.string.ui_usage:R.string.ui_usage_link),LILAC,"",v->a.openUsage()),ui.params(116,44));
        if(interrupted){
            resume=example(a.getString(R.string.ui_resume_task),a.getString(R.string.ui_resume_the_interrupted_task_check_current),composer);
            recovery.addView(resume,ui.params(108,44));
        }
        if(recovery.getChildCount()>0)group.addView(recovery,ui.params(ui.match,ui.wrap));
    }
    void finish(String value,boolean ok,String replyText){
        for(var row:tools.values())row.view().setText(a.getString(R.string.ai_tool_status,row.label(),
            a.getString(ok?R.string.ui_finished:R.string.ui_stopped)));
        feedbackCode=ok?"":FeedbackData.diagnostic(value);
        tools.clear();
        clearOptions();
        partial("");
        TextView line=bubble(live,value,false);
        if(!ok)line.setTextColor(RED);
        speech.add(live,replyText,true);
        if(a.operator.canUndo()){
            undo=ui.action(a.getString(R.string.ui_restore_draft),LILAC,"",v->StudioControls.dialog(a,StudioControls.RISK)
                .setTitle(a.getString(R.string.ui_restore_the_draft_from_before_these))
                .setMessage(a.getString(R.string.ui_saved_projects_stay_intact_manual_edits))
                .setPositiveButton(a.getString(R.string.ui_restore),(d,i)->a.operator.undo()).setNegativeButton(a.getString(R.string.ui_cancel),null).show());
        }
    }
}
