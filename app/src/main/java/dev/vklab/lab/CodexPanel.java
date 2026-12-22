package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputFilter;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.io.IOException;
import java.util.List;
import dev.vklab.lab.ModelProvider.Model;
import dev.vklab.lab.ModelProvider.Selection;

import static dev.vklab.lab.StudioUi.*;

/** The AI tab launches a foreground task. File exchange and recovery of old replies stay manual. */
final class CodexPanel {
    private static final String USAGE="https://chatgpt.com/settings/usage";
    private static final String WELCOME="chatgpt-plan-introduced";
    private final Handler main=new Handler(Looper.getMainLooper());
    private final StudioActivity a;
    private final StudioUi ui;
    private final ChatGptAuth auth;
    private final AiHistory history;
    private LinearLayout conversationBar;
    private TextView historyButton,newButton;
    private String replyScope="",replyRevision="";
    private boolean historyBusy;
    private AlertDialog popup;
    private final Assistant assistant;
    private LinearLayout panel,head,dock,entry,activity;
    private TextView status;
    private LinearLayout routes;
    private TextView builtinTab,mcpTab,functionsTab;
    private ScrollView access;
    private boolean showingMcp,showingFunctions;
    private boolean accessOpen(){return showingMcp||showingFunctions;}
    private ChatFeed feed;
    private TextView modePicker,approval,externalTab,policy,quickCopy,voice,attach,pause;
    private Space spacer;
    private final AiMenus menus;
    private final AiMenus.Provider builtin;
    private boolean manual=true;
    boolean manualApproval(){return manual;}
    private AiScreenshot screenshot;
    private boolean external,previewOnly;
    private AiExchangeDialog sharing;
    private TextView account,login,note,usage,progress,send,cancel;
    private LinearLayout body,footer,transferBox,options;
    private TextView transferTitle,transferDetail,transferNote;
    private ScrollView scroll;
    private EditText input;
    private CheckBox code,log,picture;
    private TextView modelPicker;
    private Selection selection=Selection.AUTO;
    private String modelTitle="";
    private boolean listing;
    private volatile ModelProvider pending;
    private long started;
    private int attempt;
    private boolean signingIn,showWelcome;
    private ChatGptAuth.Phase phase;
    private long phaseStarted;
    private final Runnable loginTick=this::loginStatus;
    private Project draft;
    private String lastModel="",lastSummary="";
    private final Runnable tick=this::elapsed;

    CodexPanel(StudioActivity a,StudioUi ui,Assistant assistant){
        this.assistant=assistant;
        this.a=a;
        this.ui=ui;
        auth=new ChatGptAuth(a);
        history=new AiHistory(a);
        menus=new AiMenus(a,ui);
        builtin=new AiMenus.Provider("GPT",observer->new ChatGptProvider(auth,observer),this::gptSettings);
    }

    boolean busy(){return signingIn||pending!=null||historyBusy||AiRequestService.busy()||ChatGptAuth.authorizing();}
    boolean externalMode(){return external;}
    void continueProject(){
        if(busy()||AiRequestService.available()){a.hint("请先处理内置 AI 的请求");return;}
        if(draft!=null||send==null){a.hint("请先处理当前 AI 预览");return;}
        mode(true);
        if(code!=null)code.setChecked(true);
    }
    void preparing(boolean active){
        if(send==null)return;
        if(active)message("正在准备附件…",MINT);
        else progress.setVisibility(View.GONE);
        controls();
    }

    View page(boolean repair){
        if(panel==null){
            external=false;previewOnly=AiRequestService.available();
            panel=ui.box(true,PANEL);
            panel.setClickable(true);
            ui.pad(panel,15,6,15,9);
            routes=ui.box(false,BG);
            routes.setBackground(ui.round(BG,12));ui.pad(routes,3,3,3,3);
            builtinTab=ui.action("内置 AI ▾",MUTED,"",v->{
                if(busy()||assistant.preparing()||a.operator.chatting())return;
                if(external||accessOpen())mode(false,previewOnly);
                a.hideKeyboard();
                menus.providers(builtinTab,builtin,()->mode(false,previewOnly));
            });
            builtinTab.setContentDescription("内置 AI");
            externalTab=ui.action("分享导入",MUTED,"",v->mode(true));
            mcpTab=ui.action("MCP",MUTED,"",v->showAccess(true));
            functionsTab=ui.action("AppFunctions",MUTED,"",v->showAccess(false));
            for(var tab:List.of(builtinTab,externalTab,mcpTab,functionsTab)){
                tab.setHorizontallyScrolling(false);
                tab.setAutoSizeTextTypeUniformWithConfiguration(10,14,1,android.util.TypedValue.COMPLEX_UNIT_SP);
                routes.addView(tab,ui.weight(true,tab==functionsTab?1.65f:tab==mcpTab?.85f:1.1f));
            }
            panel.addView(routes,ui.params(ui.match,42));
            access=new ScrollView(a);
            access.setVisibility(View.GONE);
            panel.addView(access,ui.weight(false,1));
            usage=ui.action("用量",LILAC,"",v->manageUsage());
            usage.setContentDescription("管理用量");
            usage.setVisibility(View.GONE);
            scroll=new ScrollView(a);
            // One listener per scroller, including after new conversations and preview replies.
            scroll.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
                if(feed!=null&&b-t!=ob-ot)feed.resized();
            });
            body=ui.box(true,PANEL);scroll.addView(body);
            panel.addView(scroll,ui.weight(false,1));
            dock=ui.box(true,PANEL);
            panel.addView(dock,ui.params(ui.match,ui.wrap));
            head=ui.box(false,PANEL);
            modePicker=ui.action("Agent ▾",MINT,"",v->{
                if(!busy()&&!a.operator.chatting())menus.mode(v,previewOnly,chat->mode(false,chat));
            });
            modelPicker=ui.action("",INK,"",v->models());
            modelPicker.setEllipsize(android.text.TextUtils.TruncateAt.END);
            approval=ui.action("",INK,"",v->{
                if(!busy()&&!a.operator.chatting())menus.approval(manual,ask->{
                    manual=ask;updateShortcuts();
                });
            });
            for(TextView item:List.of(modePicker,modelPicker,approval)){
                item.setHorizontallyScrolling(false);
                item.setAutoSizeTextTypeUniformWithConfiguration(11,14,1,android.util.TypedValue.COMPLEX_UNIT_SP);
                head.addView(item,ui.weight(true,item==modePicker?.76f:item==approval?1f:1.26f));
            }
            account=icon("GPT 设置","gear",INK,v->builtin.settings().run());
            head.addView(account,ui.params(42,42));
            panel.addView(head,ui.params(ui.match,42));
            entry=ui.box(true,0);
            entry.setGravity(Gravity.CENTER_VERTICAL);
            panel.addView(entry,ui.params(ui.match,ui.wrap));
            footer=ui.box(false,0);
            entry.addView(footer,ui.params(ui.match,46));
            panel.addOnLayoutChangeListener((view,l,t,r,b,ol,ot,or,ob)->{
                if(view!=panel)return;
                boolean shortWindow=b-t<ui.dp(300);
                fitComposer();
                ui.pad(panel,11,shortWindow?0:6,11,shortWindow?0:8);
            });
            compose(repair,repair&&a.hasLog());
        }else if(repair&&!busy()){
            leaveAccess();external=false;
            if(send==null||draft!=null){draft=null;compose(true,true);}
            else{
                code.setChecked(true);
                log.setChecked(a.hasLog());
                if(input.getText().toString().isBlank())input.setText("请定位第一个错误并修复，保留原有功能。");
                controls();
            }
        }else if(send!=null)controls();
        refreshRequest();
        panel.post(()->{welcome();refreshRequest();});
        return panel;
    }
    private void fitComposer(){
        boolean compact=ui.ime&&panel.getHeight()<ui.dp(300);
        boolean working=a.operator.chatting();
        routes.setVisibility((compact&&!accessOpen())||working&&panel.getHeight()<ui.dp(340)?View.GONE:View.VISIBLE);
        head.setVisibility(accessOpen()||external||compact&&(panel.getHeight()<ui.dp(173)||working)?View.GONE:View.VISIBLE);
        if(usage!=null&&conversationBar!=null&&activity!=null){
            LinearLayout holder=working?activity:conversationBar;
            if(usage.getParent()!=holder){
                if(usage.getParent() instanceof ViewGroup old)old.removeView(usage);
                holder.addView(usage,working?holder.getChildCount():1,ui.params(48,working?34:40));
            }
        }
        if(input==null||input.getParent()!=entry)return;
        int lines=compact?1:panel.getHeight()<ui.dp(360)?2:4;
        if(input.getMaxLines()!=lines)input.setMaxLines(lines);
        // Change the layout in place so resizing for the keyboard keeps focus and selection.
        boolean inline=ui.wide&&panel.getHeight()<ui.dp(360)&&panel.getWidth()>=ui.dp(working?386:340)
            &&login.getVisibility()!=View.VISIBLE&&!signingIn;
        int orientation=inline?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL;
        if(entry.getOrientation()!=orientation){
            entry.setOrientation(orientation);
            input.setLayoutParams(inline?new LinearLayout.LayoutParams(0,ui.wrap,1):ui.params(ui.match,ui.wrap));
        }
        int width=inline?(working?222:external?190:168):ui.match;
        if(footer.getLayoutParams().width!=(inline?ui.dp(width):ui.match))
            footer.setLayoutParams(ui.params(width,46));
    }
    private void resetComposer(){
        if(input!=null)entry.removeView(input);
        feed=null;
        scroll.setOnScrollChangeListener(null);
        dock.removeAllViews();
        footer.removeAllViews();
        entry.setOrientation(LinearLayout.VERTICAL);
        footer.setLayoutParams(ui.params(ui.match,46));
    }
    void imagePicked(Uri uri){if(screenshot!=null)screenshot.picked(uri);}
    void onResume(){
        if(panel!=null){refreshRequest();panel.post(this::welcome);}
    }
    private void showAccess(boolean mcp){
        if(busy()||assistant.preparing()||a.operator.chatting())return;
        a.hideKeyboard();menus.dismiss();
        showingMcp=mcp;showingFunctions=!mcp;
        access.setVisibility(View.VISIBLE);
        scroll.setVisibility(View.GONE);dock.setVisibility(View.GONE);entry.setVisibility(View.GONE);
        refreshAccess();fitComposer();
    }
    void refreshAccess(){
        if(panel==null||!accessOpen())return;
        access.removeAllViews();
        access.addView(new AgentAccess(a,ui,assistant).page(showingMcp));
        access.scrollTo(0,0);
        updateTabs();
    }
    private void leaveAccess(){
        if(!accessOpen())return;
        showingMcp=showingFunctions=false;
        access.setVisibility(View.GONE);access.removeAllViews();
        scroll.setVisibility(View.VISIBLE);dock.setVisibility(View.VISIBLE);entry.setVisibility(View.VISIBLE);
        updateTabs();fitComposer();
    }
    private void updateTabs(){
        activate(builtinTab,!accessOpen()&&!external);
        activate(externalTab,!accessOpen()&&external);
        activate(mcpTab,showingMcp);activate(functionsTab,showingFunctions);
    }
    private void mode(boolean useExternal){mode(useExternal,false);}
    private void mode(boolean useExternal,boolean preview){
        if(busy()||assistant.preparing()||a.operator.chatting())return;
        leaveAccess();
        if(external==useExternal&&previewOnly==preview)return;
        previewOnly=preview;
        a.hideKeyboard();
        external=useExternal;
        if(send==null||draft!=null){draft=null;compose(false,false);}
        else{progress.setVisibility(View.GONE);controls();}
    }
    private void activate(TextView tab,boolean on){
        tab.setSelected(on);tab.setTextColor(on?MINT:MUTED);
        tab.setBackground(ui.touch(on?0xff203c40:BG,7));
        tab.setEnabled(!busy());
    }
    private TextView icon(String label,String name,int color,View.OnClickListener click){
        var t=ui.action(label,color,"",click);
        symbol(t,name,color);return t;
    }
    private void symbol(TextView t,String name,int color){
        var glyph=new Glyph(name,color);int size=ui.dp(20);
        glyph.setBounds(0,0,size,size);t.setText("");
        t.setCompoundDrawables(glyph,null,null,null);
        t.setPadding((ui.dp(42)-size)/2,0,0,0);
    }
    private void updateShortcuts(){
        boolean locked=busy()||a.operator.chatting();
        modePicker.setText(previewOnly?"对话 ▾":"Agent ▾");
        modePicker.setContentDescription(previewOnly?"对话":"Agent");
        approval.setText(manual?"手动审批 ▾":"自动审批 ▾");
        approval.setContentDescription(manual?"手动审批":"自动审批");
        approval.setTextColor(manual?INK:0xffffc481);
        approval.setVisibility(previewOnly?View.GONE:View.VISIBLE);
        for(var item:List.of(modePicker,approval,account,modelPicker)){
            item.setEnabled(!locked);item.setAlpha(locked?.65f:1);
        }
        // The result viewer has no active request composer or cancellation control.
        modelPicker.setEnabled(send!=null&&!locked&&auth.planGranted()&&auth.signedIn());
        if(!modelPicker.isEnabled())modelPicker.setAlpha(.62f);
        modelPicker.setText(selection.slug().isEmpty()?a.getString(R.string.ai_model,"自动"):
            a.getString(R.string.ai_selected_model,modelTitle,level(selection.effort())));
        modelPicker.setTooltipText(modelPicker.getText());
        modelPicker.setContentDescription(modelPicker.getText());
        account.setContentDescription(builtin.name()+" 设置");
    }
    void pauseChanged(){
        boolean paused=a.operator.paused();
        pause.setText(paused?"继续":"暂停");
        pause.setContentDescription(paused?"继续 Agent":"暂停 Agent");
        pause.setTextColor(paused?MINT:INK);
        pause.setTooltipText(paused?"继续 Agent 任务":"在下一步前暂停，已提交的请求和运行中的程序不受影响");
    }
    private void gptSettings(){
        if(panel==null||busy()||a.operator.chatting())return;
        a.hideKeyboard();
        menus.gpt(auth,history,()->{
            if(auth.signedIn())accounts();else signIn();
        },this::manageUsage,on->{
            history.enabled(on);
            if(on&&feed!=null&&feed.empty())loadHistory();
            if(send!=null)attachmentsChanged();
        });
    }
    private TextView paragraph(String text,float size,int color){
        TextView t=ui.label(text,size,color,false);
        t.setSingleLine(false);
        t.setEllipsize(null);
        t.setLineSpacing(ui.dp(3),1);
        ui.pad(t,0,4,0,6);
        body.addView(t,ui.params(ui.match,ui.wrap));
        return t;
    }

    private TextView button(String title,boolean primary,Runnable action){
        TextView t=ui.action(title,primary?0xff0e2a26:LILAC,"",v->action.run());
        if(primary)t.setBackground(ui.touch(MINT,10));
        footer.addView(t,ui.weight(true,primary?1.25f:1));
        return t;
    }

    private CheckBox option(LinearLayout row,String title,boolean selected){
        CheckBox c=new CheckBox(a);
        c.setText(title);
        c.setChecked(selected);
        c.setTextColor(INK);
        c.setTextSize(13);
        row.addView(c,ui.weight(true,1));
        return c;
    }

    private TextView transferLabel(float size,int color){
        var label=ui.label("",size,color,false);
        label.setSingleLine(false);
        label.setEllipsize(null);
        ui.pad(label,0,2,0,2);
        return label;
    }
    private void transferPanel(){
        transferBox=ui.box(true,0);
        transferBox.setBackground(ui.round(0xff142f34,11));
        ui.pad(transferBox,12,8,12,8);
        var row=ui.box(false,0);
        var spinner=new ProgressBar(a,null,android.R.attr.progressBarStyleSmall);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(MINT));
        row.addView(spinner,ui.params(17,17));
        row.addView(new Space(a),ui.params(8,1));
        transferTitle=transferLabel(15,MINT);
        row.addView(transferTitle,new LinearLayout.LayoutParams(0,ui.wrap,1));
        transferBox.addView(row,ui.params(ui.match,ui.wrap));
        transferDetail=transferLabel(13,INK);
        transferNote=transferLabel(12,MUTED);
        transferBox.addView(transferDetail,ui.params(ui.match,ui.wrap));
        transferBox.addView(transferNote,ui.params(ui.match,ui.wrap));
        transferBox.setVisibility(View.GONE);
        body.addView(transferBox,ui.params(ui.match,ui.wrap));
    }

    private void showTransfer(AiTransfer.Status status){
        boolean first=transferBox.getVisibility()!=View.VISIBLE;
        transferBox.setVisibility(View.VISIBLE);
        progress.setVisibility(View.GONE);
        transferTitle.setText(status.title());
        transferDetail.setText(status.detail());
        transferNote.setVisibility(status.note().isEmpty()?View.GONE:View.VISIBLE);
        transferNote.setText(status.note());
        if(first)scroll.scrollTo(0,0);
    }

    private void compose(boolean includeCode,boolean includeLog){
        if(screenshot!=null){send=null;screenshot.clear();screenshot=null;}
        body.removeAllViews();
        resetComposer();
        scroll.scrollTo(0,0);
        transferPanel();
        conversationControls();
        note=paragraph("",13,MUTED);
        login=ui.action("Continue with ChatGPT",0xff111111,"",v->{
            if(signingIn&&phase==ChatGptAuth.Phase.BROWSER)cancelLogin();
            if(auth.locked())verifyLogin();else signIn();
        });
        login.setBackground(ui.touch(0xffffffff,22));
        login.setTextSize(15);

        input=new EditText(a);
        input.setTextSize(15);
        input.setTextColor(INK);
        input.setHintTextColor(MUTED);
        input.setHint("例如，打开三角形示例，把背景改成深蓝色，运行并检查画面");
        input.setContentDescription("输入需求");
        input.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI|EditorInfo.IME_FLAG_NO_FULLSCREEN);
        input.setMinLines(1);
        input.setMaxLines(4);
        input.setFilters(new InputFilter[]{(s,start,end,dest,from,to)->{
            int limit=external?16000:3000;
            if(dest.length()-(to-from)+(end-start)<=limit||end==start)return null;
            a.hint("需求最多 "+limit+" 个字符，本次输入未插入");
            return dest.subSequence(from,to);
        }});
        input.setGravity(Gravity.START|Gravity.TOP);
        ui.pad(input,9,11,9,8);
        activity=ui.box(false,PANEL);
        activity.setGravity(Gravity.CENTER_VERTICAL);
        var spinner=new ProgressBar(a,null,android.R.attr.progressBarStyleSmall);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(MINT));
        activity.addView(spinner,ui.params(18,18));
        status=ui.label("",13,MINT,false);
        ui.pad(status,9,0,0,0);
        activity.addView(status,ui.weight(true,1));
        dock.addView(activity,ui.params(ui.match,34));
        options=ui.box(false,PANEL);
        boolean logs=draft==null&&a.hasLog();
        code=option(options,draft==null?"当前代码":"预览代码",includeCode);
        picture=option(options,"当前截图",false);
        picture.setTooltipText("勾选时截取当前帧，取消勾选移除截图");
        log=option(options,"运行日志",logs&&includeLog);
        log.setEnabled(logs);
        if(!logs)log.setAlpha(.45f);
        if(logs&&includeLog&&includeCode){
            input.setText("请根据日志修复错误，保留原有功能，重新运行并验证。");
            input.setSelection(input.length());
        }
        body.addView(options,ui.params(ui.match,48));
        screenshot=new AiScreenshot(a,ui,picture,dock,this::attachmentsChanged);
        entry.addView(input,0,ui.params(ui.match,ui.wrap));

        policy=paragraph("",12,MUTED);
        quickCopy=ui.action("复制文本",LILAC,"",v->{
            var selection=externalSelection();
            if(selection!=null)assistant.copyBrief(selection);
        });
        quickCopy.setBackground(ui.touch(0xff253047,10));
        body.addView(quickCopy,ui.params(ui.match,42));
        log.setOnCheckedChangeListener((v,on)->attachmentsChanged());
        code.setOnCheckedChangeListener((v,on)->attachmentsChanged());
        progress=paragraph("",13,MINT);
        progress.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        progress.setVisibility(View.GONE);
        feed=new ChatFeed(a,ui,scroll,input);
        body.addView(feed.view,ui.params(ui.match,ui.wrap));
        loadHistory();
        cancel=button("取消",false,()->{
            if(a.operator.chatting()){a.operator.confirmStop();return;}
            if(signingIn){
                cancelLogin();controls();message("已取消登录。",MUTED);
            }else if(AiRequestService.available()){
                if(AiRequestService.request()==null||AiRequestService.saving()){refreshRequest();return;}
                AiRequestService.cancel();
                main.removeCallbacks(tick);
                controls();
                message("已取消，未更改工程。",MUTED);
            }else if(pending!=null){
                stopRequest();controls();message("已取消，未更改工程。",MUTED);
            }else if(external)importReply();
            else if(draft!=null)showResult(lastSummary,draft,lastModel);
            else a.codePage();
        });
        send=button("发送",true,this::submit);
        voice=icon("语音","mic",INK,v->a.operator.dictate(input));
        footer.addView(voice,0,ui.params(42,44));
        attach=icon("附图","plus",INK,v->{
            if(picture.isChecked()){screenshot.clear();return;}
            a.menu("附在第一条消息中",List.of("截取当前视口","选择本机图片"),i->{
                if(i==0)picture.setChecked(true);else screenshot.pick();
            });
        });
        footer.addView(attach,0,ui.params(42,44));
        spacer=new Space(a);footer.addView(spacer,2,ui.weight(true,1));
        pause=ui.action("暂停",INK,"",v->a.operator.togglePause());
        pause.setBackground(ui.touch(0xff233247,16));
        footer.addView(pause,3,ui.params(54,38));
        footer.addView(login,ui.weight(true,1));
        controls();
    }
    private void loadHistory(){
        String id=history.selected(a.current().key());
        if(feed==null||id.isEmpty()||!history.enabled()||!auth.signedIn()||auth.locked())return;
        ChatFeed target=feed;
        AiRequestService.DISK.execute(()->{
            try{
                var rows=history.turns(id);
                main.post(()->{if(feed==target)target.history(rows);});
            }catch(Exception ignored){
                main.post(()->{if(feed==target)message("未能读取当前对话，请重试或新建对话。",RED);});
            }
        });
    }
    void started(String prompt){
        external=previewOnly=false;
        if(send==null)compose(false,false);
        progress.setVisibility(View.GONE);
        feed.user(prompt);
        controls();
    }
    void question(String text,List<String> choices){
        feed.question(text,choices);
        controls();
    }
    void supplement(String prompt,boolean answer){
        feed.user(prompt);
        if(answer)controls();
        else feed.step("已补充，下一步会一起处理");
    }
    void step(String label){feed.step(label);}
    void reply(String value){feed.reply(value);}
    void partial(String value){feed.partial(value);}
    void running(String label){
        status.setText(label);
    }
    void finished(String summary,boolean ok,String stats,boolean quota,boolean interrupted,TaskChanges changes){
        controls();
        feed.finish(summary,ok);
        feed.receipt(stats,quota,interrupted&&history.enabled(),changes);
    }

    private void attachmentsChanged(){
        if(send==null||screenshot==null)return;
        boolean hasImage=screenshot.selected()!=null;
        String info;
        if(external){
            info="AI 创作包附带开发规范和交付说明。";
            if(code.isChecked()){
                Project p=a.current();
                info+="已附完整工程（"+p.files.size()+" 个文件）。"+
                    (AiPackage.preferZip(p)?"建议使用 .zip。":"");
            }else info+="未附工程，续写请勾选「当前工程」。";
            quickCopy.setText(hasImage?"仅复制文字（不含图片）":"复制文本");
            quickCopy.setContentDescription(quickCopy.getText());
            if(sharing!=null)sharing.imageChanged();
            cancel.setText("导入回复");
            cancel.setContentDescription(cancel.getText());
        }
        else info=history.enabled()?"":"对话保存已关闭，本轮不会附带历史。可在「GPT 设置」中开启。";
        if(previewOnly)info+="只发送勾选的附件，回复须手动应用，不执行代码。";
        if((external||previewOnly)&&log.isChecked())info+=" 日志可能含输入和报错处源码。";
        var active=AiRequestService.request();
        options.setVisibility(active==null&&(external||previewOnly)?View.VISIBLE:View.GONE);
        symbol(attach,picture.isChecked()?"pic":"plus",picture.isChecked()?MINT:INK);
        attach.setContentDescription(picture.isChecked()?"移除图片":"附图");
        if(active!=null){
            var included=new java.util.ArrayList<String>();
            if(active.code())included.add("工程代码");
            if(active.image()!=null)included.add("截图");
            if(!active.log().isBlank())included.add("运行日志");
            info=(active.scope().equals(a.current().key())?"":"正在等待另一工程的回复。\n")+
                (included.isEmpty()?"本次无附件":"本次附件 · "+String.join("、",included))+
                (active.conversation().isEmpty()?" · 不记录对话":"")+
                "\n可以切到后台，重新打开 AI 页查看进度。";
        }
        policy.setText(info);
        policy.setVisibility(info.isEmpty()||a.operator.chatting()?View.GONE:View.VISIBLE);
        if(external){
            send.setCompoundDrawables(null,null,null,null);ui.pad(send,0,0,0,0);
            send.setText(R.string.ai_share);send.setBackground(ui.touch(MINT,10));
        }else{
            symbol(send,"send",0xff0e2a26);
            send.setBackground(ui.touch(send.isEnabled()?MINT:LINE,24));
        }
        send.setContentDescription(external?"分享给 AI":a.operator.chatting()?"发送补充":"发送");
    }
    void logChanged(){
        if(send==null)return;
        boolean available=draft==null&&a.hasLog();
        if(!available)log.setChecked(false);
        log.setEnabled(available&&!busy());
        log.setAlpha(available?1:.45f);
    }
    private android.graphics.drawable.Drawable entryOutline(){
        var outline=(android.graphics.drawable.GradientDrawable)ui.round(BG,17);
        outline.setStroke(ui.dp(1),0xff354359);
        return outline;
    }
    private void controls(){
        if(send==null)return;
        boolean busy=busy(),working=a.operator.chatting();
        activity.setVisibility(working?View.VISIBLE:View.GONE);
        feed.view.setVisibility(external||previewOnly?View.GONE:View.VISIBLE);
        if(!AiRequestService.busy())transferBox.setVisibility(View.GONE);
        boolean signed=auth.signedIn(),allowed=signed&&auth.planGranted();
        updateTabs();
        updateShortcuts();
        pause.setVisibility(working?View.VISIBLE:View.GONE);
        pauseChanged();
        entry.setBackground(external?null:entryOutline());
        ui.pad(entry,external?0:5,0,external?0:5,external?0:5);
        input.setBackground(external?ui.round(BG,11):null);
        footer.setBackgroundColor(0);
        spacer.setVisibility(external?View.GONE:View.VISIBLE);
        send.setLayoutParams(external?ui.weight(true,1.25f):ui.params(42,42));
        cancel.setLayoutParams(external?ui.weight(true,1):ui.params(working?54:76,42));
        if(working){builtinTab.setEnabled(false);mcpTab.setEnabled(false);functionsTab.setEnabled(false);}
        if(previewOnly&&options.getParent()!=dock){
            body.removeView(options);dock.addView(options,0,ui.params(ui.match,40));
        }else if(!previewOnly&&options.getParent()==dock){
            dock.removeView(options);body.addView(options,3,ui.params(ui.match,48));
        }
        note.setVisibility(external||working||allowed&&!signingIn?View.GONE:View.VISIBLE);
        quickCopy.setVisibility(external?View.VISIBLE:View.GONE);
        voice.setEnabled(!busy&&!assistant.preparing());
        voice.setVisibility(external?View.GONE:View.VISIBLE);
        code.setVisibility(external||previewOnly?View.VISIBLE:View.GONE);
        log.setVisibility(external||previewOnly?View.VISIBLE:View.GONE);
        attach.setVisibility(!external&&!previewOnly&&!working&&allowed?View.VISIBLE:View.GONE);
        attach.setEnabled(!busy);
        quickCopy.setEnabled(!busy&&!assistant.preparing());
        code.setText(external?"当前工程":draft==null?"当前代码":"预览代码");
        if(signingIn)loginStatus();
        else if(auth.locked())note.setText("用指纹或锁屏密码解锁已保存的登录。");
        else note.setText((allowed?"":signed?"请重新授权。":"登录后可直接发送。")+
            "符合条件的请求使用 ChatGPT 套餐额度或点数。");
        boolean waiting=signingIn&&phase==ChatGptAuth.Phase.BROWSER;
        login.setText(auth.locked()?"解锁 ChatGPT":waiting?"重新发起登录":"Continue with ChatGPT");
        login.setContentDescription(login.getText());
        updateConversationControls();
        boolean loginNeeded=!working&&!external&&!AiRequestService.busy()&&(waiting||(!allowed&&!signingIn));
        login.setVisibility(loginNeeded?View.VISIBLE:View.GONE);
        if(loginNeeded)spacer.setVisibility(View.GONE);
        fitComposer();
        cancel.setVisibility(working||external||busy||draft!=null?View.VISIBLE:View.GONE);
        send.setVisibility(loginNeeded?View.GONE:View.VISIBLE);

        usage.setVisibility(!external&&allowed&&!signingIn?View.VISIBLE:View.GONE);
        externalTab.setEnabled(!busy&&!working);
        input.setEnabled(!busy);
        input.setHint(external?"补充你的需求（可选）…":a.operator.waiting()?"回复 AI 或选择上面的选项…":
            working?"追问或补充要求…":previewOnly?"输入问题或描述要预览的修改…":"描述任务或继续追问…");
        code.setEnabled(!busy);screenshot.enabled(!busy&&!working);
        logChanged();
        cancel.setText(working?"终止":busy?"取消":draft==null?"返回代码":"返回预览");
        cancel.setTextColor(working?RED:LILAC);
        cancel.setContentDescription(cancel.getText());
        cancel.setEnabled(!historyBusy&&!AiRequestService.saving()&&
            (!AiRequestService.busy()||AiRequestService.request()!=null));
        send.setEnabled(!busy&&(working||external||allowed));
        if(external&&assistant.preparing()){
            builtinTab.setEnabled(false);account.setEnabled(false);
            send.setEnabled(false);cancel.setEnabled(false);
            input.setEnabled(false);code.setEnabled(false);log.setEnabled(false);screenshot.enabled(false);
        }
        send.setAlpha(send.isEnabled()?1:.4f);
        attachmentsChanged();
    }

    private void message(String text,int color){
        progress.setVisibility(View.VISIBLE);
        progress.setTextColor(color);
        progress.setText(text);
        if(color==RED)scroll.post(()->{
            if(scroll==null||progress==null||body==null)return;
            if(body.indexOfChild(progress)==1)scroll.scrollTo(0,0);
            else scroll.fullScroll(View.FOCUS_DOWN);
        });
    }

    private void loginStatus(){
        main.removeCallbacks(loginTick);
        if(!signingIn||panel==null)return;
        long seconds=(SystemClock.elapsedRealtime()-phaseStarted)/1000;
        String help=phase==ChatGptAuth.Phase.BROWSER?
            "\n在本机浏览器完成授权。看到回调提示后请切回应用。若浏览器无法访问 127.0.0.1，可取消后重试。":"";
        note.setText(phase.label+" · "+seconds+" 秒（最长 "+phase.seconds+" 秒）"+help);
        main.postDelayed(loginTick,1000);
    }

    private void signIn(){
        if(busy()||!a.foreground())return;
        if(assistant.connected()){message("请在「MCP → 管理连接」中断开连接。",RED);return;}
        if(a.deviceActive()){
            popup=new AlertDialog.Builder(a).setTitle("停止运行并登录？")
                .setMessage("为保护登录信息，请先终止本次原生程序。已选截图和工程仍会保留。")
                .setNegativeButton("取消",null)
                .setPositiveButton("停止并登录",(d,i)->{a.stopButton();signIn();}).show();
            return;
        }
        selection=Selection.AUTO;
        modelTitle="";
        int id=++attempt;
        signingIn=true;
        phase=ChatGptAuth.Phase.PREPARE;
        phaseStarted=SystemClock.elapsedRealtime();
        progress.setVisibility(View.GONE);
        controls();
        auth.signIn(a,next->{
            if(id!=attempt||panel==null||!signingIn)return;
            phase=next;
            phaseStarted=SystemClock.elapsedRealtime();
            controls();
        },error->{
            if(id!=attempt||panel==null)return;
            // Authorization may finish while the browser still has focus.
            signingIn=false;
            main.removeCallbacks(loginTick);
            controls();
            if(error!=null)message(error,RED);
            else if(auth.signedIn()&&auth.planGranted()){
                loadHistory();
                AiRequestService.restore(a);
                refreshRequest();
                showWelcome=true;
                welcome();
            }else message("请在登录时允许本应用使用 ChatGPT 套餐。",RED);
        });
    }

    private void welcome(){
        if(!showWelcome||!a.foreground()||panel==null||!panel.isShown())return;
        showWelcome=false;
        var prefs=a.getPreferences(0);
        if(prefs.getBoolean(WELCOME,false))return;
        popup=new AlertDialog.Builder(a).setTitle("正在使用 ChatGPT 套餐")
            .setMessage("本应用中符合条件的 AI 请求会使用你的 ChatGPT 套餐额度或点数。可随时打开「管理用量」，在 ChatGPT 设置中查看和调整限额。")
            .setPositiveButton("知道了",null).show();
        prefs.edit().putBoolean(WELCOME,true).apply();
    }

    void manageUsage(){
        try{a.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(USAGE)));}
        catch(RuntimeException e){a.hint("无法打开浏览器，请在 ChatGPT 设置中查看用量。");}
    }

    static String level(String effort){
        return switch(effort){
            case "" -> "默认";
            case "none" -> "关";
            case "minimal" -> "极低";
            case "low" -> "低";
            case "medium" -> "中";
            case "high" -> "高";
            case "xhigh" -> "极高";
            default -> effort;
        };
    }

    private ModelProvider.Factory provider(){
        return builtin.factory();
    }
    private void models(){
        if(send==null||busy()||a.operator.chatting()||!a.foreground()||!auth.planGranted()||external)return;
        if(!readyForRequest("查询模型",this::models))return;
        a.hideKeyboard();
        boolean image=picture.isChecked();
        ModelProvider ai=provider().open(new ModelProvider.Observer(){});
        pending=ai;listing=true;
        started=SystemClock.elapsedRealtime();
        controls();
        elapsed();
        new Thread(()->{
            try{
                if(pending!=ai)return;
                List<Model> available=ai.models(image);
                main.post(()->{
                    if(!complete(ai))return;
                    progress.setVisibility(View.GONE);
                    if(panel.isShown()&&a.foreground())chooseModel(available,image);
                });
            }catch(Exception e){
                main.post(()->{if(complete(ai))failed(e);});
            }
        },"Studio-Models").start();
    }

    private void chooseModel(List<Model> available,boolean image){
        String[] labels=new String[available.size()+1];
        labels[0]="自动选择";
        int checked=selection.slug().isEmpty()?0:-1;
        for(int i=0;i<available.size();i++){
            Model m=available.get(i);
            labels[i+1]=m.title();
            if(m.slug().equals(selection.slug()))checked=i+1;
        }
        popup=new AlertDialog.Builder(a).setTitle(image?"选择模型 · 已附图":"选择模型")
            .setSingleChoiceItems(labels,checked,(d,index)->{
                d.dismiss();
                if(index==0){
                    selection=Selection.AUTO;
                    modelTitle="";
                    controls();
                }else chooseEffort(available.get(index-1));
            }).setNegativeButton("取消",null).show();
    }

    private void chooseEffort(Model model){
        if(model.efforts().isEmpty()){
            setModel(model,"");
            message("该模型未提供可选思考深度，将使用服务默认值。",MUTED);
            return;
        }
        String[] labels=new String[model.efforts().size()+1];
        labels[0]="服务默认"+(model.efforts().contains(model.defaultEffort())?" · "+level(model.defaultEffort()):"");
        int checked=0;
        for(int i=0;i<model.efforts().size();i++){
            String value=model.efforts().get(i);
            labels[i+1]=level(value)+"  ("+value+")";
            if(model.slug().equals(selection.slug())&&value.equals(selection.effort()))checked=i+1;
        }
        popup=new AlertDialog.Builder(a).setTitle(model.title()+" · 思考深度\n越高通常等待越久")
            .setSingleChoiceItems(labels,checked,(d,index)->{
                d.dismiss();
                setModel(model,index==0?"":model.efforts().get(index-1));
            }).setNegativeButton("取消",null).show();
    }

    private void setModel(Model model,String effort){
        selection=new Selection(model.slug(),effort);
        modelTitle=model.title();
        controls();
    }

    private void verifyLogin(){
        if(busy()||!a.foreground())return;
        if(!readyForRequest("验证登录",this::verifyLogin))return;
        boolean locked=auth.locked();
        auth.authenticate(a,ok->{
            if(panel==null)return;
            if(send==null)compose(false,false);
            controls();
            if(ok){
                if(locked)loadHistory();
                message(locked?"登录已解锁。":"已开启保持登录，重启后可用系统验证解锁。",MINT);
                AiRequestService.restore(a);
                refreshRequest();
            }else message(locked?"未解锁。可重试，或在账号设置清除本机登录后重新授权。":
                "未开启。请先设置安全锁屏，再完成系统验证。当前登录未更改。",RED);
        });
    }

    private void accounts(){
        if(!auth.signedIn())return;
        String state=auth.locked()?"登录已锁定。只清除本机记录不能撤销服务端授权。":
            auth.kept()?"保持登录已开启。进程重启后使用系统验证解锁。":
            "开启「保持登录」后，试跑代码也能保留加密登录。下次启动只需用指纹或锁屏密码解锁。";
        var dialog=new AlertDialog.Builder(a).setTitle(auth.locked()?"ChatGPT 账号":auth.label())
            .setMessage(state+"\n\n退出会清除本机登录凭据、账号和对话记录，保留本地工程。")
            .setPositiveButton(auth.locked()?"清除本机登录":"退出登录",(d,i)->{
                auth.deleteAccount();manual=true;
                clearConversations(null);
                selection=Selection.AUTO;modelTitle="";
                draft=null;
                if(send==null)compose(false,false);else controls();
                message("已退出登录。",MUTED);
            }).setNegativeButton("返回",null);
        if(!auth.kept()||auth.locked())dialog.setNeutralButton(auth.locked()?"解锁":"保持登录",(d,i)->verifyLogin());
        popup=dialog.show();
    }

    private void cancelLogin(){
        if(!signingIn)return;
        ++attempt;
        signingIn=false;
        main.removeCallbacks(loginTick);
        auth.cancel();
    }

    private boolean readyForRequest(String purpose,Runnable proceed){
        if(assistant.connected()){message("请在「MCP → 管理连接」中断开连接。",RED);return false;}
        if(!a.deviceActive())return true;
        popup=new AlertDialog.Builder(a).setTitle("停止程序并"+purpose+"？")
            .setMessage("为保护账号，访问 ChatGPT 期间需要停止本机程序。已选截图、工程和日志都会保留。")
            .setNegativeButton("取消",null)
            .setPositiveButton("停止并"+purpose,(d,i)->{
                if(panel==null||!panel.isShown()||!a.foreground())return;
                a.stopButton();
                proceed.run();
            }).show();
        return false;
    }

    private AiPackage externalSelection(){
        if(!external||busy()||assistant.preparing()||!a.foreground()||sharing!=null)return null;
        if(picture.isChecked()&&screenshot.selected()==null){a.hint("正在准备截图，请稍候");return null;}
        return new AiPackage(input.getText().toString(),code.isChecked()?a.current().copy():null,
            log.isChecked()?a.debugText():"",screenshot.selected());
    }
    private void importReply(){
        if(!external||busy()||assistant.preparing()||!a.foreground())return;
        a.hideKeyboard();
        popup=new AiExchangeDialog(a,ui,assistant,"导入 AI 回复").reply();
    }
    void share(AiPackage selection,String reason){
        a.hideKeyboard();
        if(sharing!=null)sharing.close();
        var sheet=new AiExchangeDialog(a,ui,assistant,"分享给外部 AI");
        sharing=sheet;
        sheet.share(selection,external&&ui.onPage(Page.AI)?screenshot:null,reason,()->{
            if(sharing==sheet)sharing=null;
        });
    }
    private void submit(){
        if(external){
            var selection=externalSelection();
            if(selection!=null)share(selection,"");
            return;
        }
        if(busy()||!a.foreground())return;
        if(picture.isChecked()&&screenshot.selected()==null){a.hint("正在准备截图，请稍候");return;}
        String prompt=input.getText().toString().strip();
        if(prompt.length()>3000){a.hint("内置 AI 的需求最多 3000 个字符");return;}
        if(prompt.isEmpty()){input.requestFocus();a.hint("请先输入需求");return;}
        if(a.operator.chatting()){
            if(a.operator.add(prompt))input.setText("");
            return;
        }
        if(!auth.signedIn()||!auth.planGranted()){controls();return;}
        if(assistant.connected()){message("请先断开外部 AI 连接。",RED);return;}
        if(previewOnly){submitPreview(prompt);return;}
        a.operator.request(prompt,provider(),selection,screenshot.selected(),()->{
            input.setText("");screenshot.clear();
        });
    }

    private void submitPreview(String prompt){
        if(!readyForRequest("发送",this::submit))return;
        boolean includeCode=code.isChecked();
        Project p=includeCode?(draft==null?a.current():draft).copy():Project.sample(a,"ondevice/hello","Hello");
        String logs=log.isChecked()?a.debugText():"";
        Project current=a.current();
        // A follow-up on a preview still describes the snapshot that produced it.
        // Editing the workspace in the meantime must not remove the replacement warning.
        String revision=includeCode&&draft!=null?replyRevision:current.id();
        var request=new AiRequestService.Request(prompt,p,includeCode,a.activePath(),logs,screenshot.selected(),provider(),selection,
            modelTitle,current.key(),revision,history.begin(current.key()));
        a.hideKeyboard();
        if(!AiRequestService.send(a,request)){
            message("暂时无法启动后台传输，请稍后重试。",RED);
            return;
        }
        controls();
        refreshRequest();
    }

    // The page observes work. Closing it never owns the lifetime of a submitted turn.
    private void refreshRequest(){
        main.removeCallbacks(tick);
        if(panel==null||(!AiRequestService.available()&&pending==null))return;
        if(AiRequestService.available()){
            external=false;previewOnly=true;
            var request=AiRequestService.request();
            if(request!=null&&send!=null&&request.scope().equals(a.current().key())){
                if(!input.getText().toString().equals(request.prompt()))input.setText(request.prompt());
                selection=request.choice();
                modelTitle=request.modelTitle();
            }
            if(send!=null)controls();
        }
        elapsed();
    }

    private void elapsed(){
        main.removeCallbacks(tick);
        if(!a.foreground()||panel==null||send==null)return;
        if(pending==null&&!AiRequestService.busy()){
            if(!ui.onPage(Page.AI))return;
            var reply=AiRequestService.take(history);
            if(reply==null)return;
            controls();
            if(reply.error()!=null){
                // Put recovery details above the draft, where the IME cannot hide them.
                a.hideKeyboard();
                body.removeView(progress);
                body.addView(progress,1,ui.params(ui.match,ui.wrap));
                if(!reply.message().isEmpty()&&reply.scope().equals(a.current().key())&&input.length()==0)
                    input.setText(reply.message());
                failed(reply.error());
            }else{
                replyScope=reply.scope();
                replyRevision=reply.revision();
                showResult(reply.message(),reply.project(),reply.model());
            }
            return;
        }
        if(pending!=null)message("正在查询账号模型…  ·  "+AiTransfer.duration(SystemClock.elapsedRealtime()-started),MINT);
        else{
            var status=AiRequestService.status();
            if(status==null)message("正在读取上次回复…",MINT);
            else showTransfer(status);
        }
        main.postDelayed(tick,1000);
    }

    private boolean complete(ModelProvider ai){
        ai.close();
        if(pending!=ai||panel==null)return false;
        pending=null;listing=false;
        main.removeCallbacks(tick);
        controls();
        return true;
    }

    private void stopRequest(){
        ModelProvider ai=pending;
        pending=null;listing=false;
        main.removeCallbacks(tick);
        if(ai!=null)ai.close();
    }

    private void failed(Exception e){
        String text=e.getMessage();
        if(!(e instanceof IOException)||text==null||text.isBlank())text="请求失败，请检查网络后重试。";
        if(e instanceof ModelProvider.Failure f&&f.reason==ModelProvider.Reason.QUOTA){
            message(text,RED);
            if(panel==null||!panel.isShown()||!a.foreground())return;
            popup=new AlertDialog.Builder(a).setTitle("ChatGPT 用量受限")
                .setMessage("请在 ChatGPT 设置中查看套餐或本应用的限额。")
                .setPositiveButton("管理用量",(d,i)->manageUsage()).setNegativeButton("关闭",null).show();
        }else if(e instanceof java.net.SocketTimeoutException)message("请求超时，请稍后重试。",RED);
        else if(e instanceof java.net.UnknownHostException)message("无法连接 OpenAI，请检查网络。",RED);
        else message(text,RED);
    }

    private void conversationControls(){
        conversationBar=ui.box(false,PANEL);
        var name=ui.action(builtin.name(),INK,"ai",null);
        name.setClickable(false);name.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        conversationBar.addView(name,ui.weight(true,1));
        historyButton=icon("对话历史","history",LILAC,v->historyList());
        conversationBar.addView(historyButton,ui.params(42,42));
        newButton=icon("新对话","compose",MINT,v->beginConversation(""));
        conversationBar.addView(newButton,ui.params(42,42));
        body.addView(conversationBar,ui.params(ui.match,42));
        updateConversationControls();
    }

    private void updateConversationControls(){
        conversationBar.setVisibility(!external&&!a.operator.chatting()?View.VISIBLE:View.GONE);
        historyButton.setEnabled(!busy());
        newButton.setEnabled(!busy());
        conversationBar.setAlpha(busy()?.55f:1f);
    }

    private void beginConversation(String id){
        if(busy())return;
        if(!id.isEmpty()&&id.equals(history.selected(a.current().key()))&&history.enabled()&&send!=null&&draft==null)return;
        a.operator.forgetPreview();
        history.select(a.current().key(),id);
        if(!id.isEmpty())history.enabled(true);
        draft=null;
        lastSummary=lastModel="";
        compose(false,false);
        message(id.isEmpty()?"新对话不会附带此前记录。":"已切换对话，接下来会附带最近的需求和结果。",MINT);
    }

    private <T> void disk(java.util.concurrent.Callable<T> work,java.util.function.Consumer<T> done){
        if(historyBusy)return;
        historyBusy=true;
        View original=panel;
        if(send!=null)controls();else updateConversationControls();
        AiRequestService.DISK.execute(()->{
            T value=null;
            try{value=work.call();}catch(Exception ignored){}
            T result=value;
            main.post(()->{
                historyBusy=false;
                if(panel==null||a.isDestroyed())return;
                if(send!=null)controls();else updateConversationControls();
                if(panel!=original||!a.foreground()||!panel.isShown())return;
                if(result==null)a.hint("未能完成本机对话操作，请重试");
                else done.accept(result);
            });
        });
    }

    private void historyList(){
        if(busy())return;
        a.hideKeyboard();
        disk(history::list,items->{
            var dialog=new AlertDialog.Builder(a).setTitle("对话历史")
                .setNegativeButton("关闭",null)
                .setNeutralButton("清空全部历史",(d,i)->confirmDelete(null));
            if(items.isEmpty())dialog.setMessage(history.enabled()?"还没有完成的对话。":"可在「GPT 设置」开启「记住对话」。");
            else{
                String selected=history.selected(a.current().key());
                String[] labels=items.stream().map(e->(selected.equals(e.id())?"当前 · ":"")+
                    e.title()+"\n"+android.text.format.DateFormat.format("yyyy-MM-dd HH:mm",e.time())+
                    "   ·   "+e.count()+" 轮").toArray(String[]::new);
                dialog.setAdapter(new ArrayAdapter<String>(a,android.R.layout.simple_list_item_1,labels){
                    @Override public View getView(int i,View old,ViewGroup parent){
                        TextView label=(TextView)super.getView(i,old,parent);
                        label.setSingleLine(false);label.setEllipsize(null);label.setTextSize(15);
                        label.setTextColor(selected.equals(items.get(i).id())?MINT:INK);
                        ui.pad(label,22,12,22,12);
                        label.setLayoutParams(new AbsListView.LayoutParams(ui.match,ui.wrap));
                        return label;
                    }
                },(d,i)->historyDetail(items.get(i)));
            }
            popup=dialog.show();
        });
    }

    private void historyDetail(AiHistory.Entry entry){
        if(entry.count()==0){confirmDelete(entry.id());return;}
        disk(()->{
            var rows=history.turns(entry.id());
            var text=new StringBuilder();
            for(int i=0;i<rows.length();i++){
                var row=rows.getJSONObject(i);
                AiHistory.messages(row,(user,value)->text.append(user?"我\n":"ChatGPT\n").append(value).append("\n\n"));
            }
            return text.toString();
        },text->{
            ScrollView view=new ScrollView(a);
            var lines=ui.label(text,14,INK,false);
            lines.setSingleLine(false);lines.setEllipsize(null);lines.setTextIsSelectable(true);
            lines.setLineSpacing(ui.dp(3),1);ui.pad(lines,22,10,22,6);
            view.addView(lines);
            popup=new AlertDialog.Builder(a).setTitle("对话历史 · "+entry.count()+" 轮").setView(view)
                .setNegativeButton("返回",(d,i)->historyList())
                .setNeutralButton("删除",(d,i)->confirmDelete(entry.id()))
                .setPositiveButton(history.enabled()?"继续对话":"开启保存并继续",(d,i)->beginConversation(entry.id())).show();
        });
    }

    private void confirmDelete(String id){
        popup=new AlertDialog.Builder(a).setTitle(id==null?"清空全部历史？":"删除这段对话？")
            .setMessage((id==null?"将删除本机所有对话和当前上下文。":"这段对话将从本机移除。")+
                "删除后无法恢复。工程和登录状态会保留。")
            .setNegativeButton("取消",null).setPositiveButton(id==null?"确认清空":"确认删除",
                (d,i)->clearConversations(id)).show();
    }

    private void clearConversations(String id){
        boolean reset=id==null||id.equals(history.selected(a.current().key()));
        disk(()->{
            if(id==null)history.clear();else history.delete(id);
            return true;
        },ok->{
            if(reset){
                a.operator.forgetPreview();
                draft=null;
                lastSummary=lastModel="";
                compose(false,false);
            }
            a.hint(id==null?"已清空本机对话历史":"已删除对话");
        });
    }

    private void applyPreview(Project p){
        Project current=a.current();
        if(replyScope.equals(current.key())&&replyRevision.equals(current.id())){
            String id=history.selected(replyScope);
            a.applyCodex(p);
            if(a.current()==p&&history.enabled())history.select(p.key(),id);
            return;
        }
        popup=new AlertDialog.Builder(a).setTitle("当前工程已变化")
            .setMessage("这份回复基于发送时的工作区。要用预览内容替换当前编辑器吗？")
            .setNegativeButton("取消",null).setPositiveButton("应用预览",(d,i)->a.applyCodex(p)).show();
    }

    private void filePreview(LinearLayout files,String name,String source){
        TextView file=ui.label(name,13,MINT,true);
        ui.pad(file,10,0,10,0);
        files.addView(file,ui.params(ui.match,38));
        TextView content=ui.label("",12,INK,false);
        if(Project.binaryFile(name)){
            content.setText("二进制资源 · studio::"+Project.assetSymbol(name));
            ui.pad(content,10,0,10,4);files.addView(content,ui.params(ui.match,34));return;
        }
        content.setSingleLine(false);
        content.setEllipsize(null);
        content.setTypeface(Typeface.MONOSPACE);
        content.setTextIsSelectable(true);
        ui.pad(content,10,0,10,11);
        files.addView(content,ui.params(ui.match,ui.wrap));
        // Avoid laying out an entire native source file when opening the preview.
        TextView more=ui.action("继续显示源码",LILAC,"",null);
        Runnable reveal=()->{
            int end=Math.min(content.length()+8192,source.length());
            if(end<source.length()&&Character.isLowSurrogate(source.charAt(end)))end--;
            content.setText(source.substring(0,end));
            more.setVisibility(end==source.length()?View.GONE:View.VISIBLE);
        };
        more.setOnClickListener(v->reveal.run());
        files.addView(more,ui.params(ui.match,44));
        reveal.run();
    }

    private void showResult(String summary,Project p,String model){
        lastSummary=summary;
        lastModel=model;
        draft=p;
        send=null;
        if(screenshot!=null){screenshot.clear();screenshot=null;}
        body.removeAllViews();
        resetComposer();
        scroll.scrollTo(0,0);
        conversationControls();
        entry.setBackground(null);ui.pad(entry,0,0,0,0);
        updateShortcuts();fitComposer();
        if(!model.isBlank())paragraph(model,12,MUTED);
        boolean sameProject=replyScope.equals(a.current().key());
        if(!sameProject)paragraph("这是另一工程的回复。当前工程不会自动接续那次对话。",13,LILAC);
        TextView answer=paragraph(summary.isBlank()?(p==null?"没有文字回复。":"工程已生成，请检查源码。"):summary,15,INK);
        answer.setTextIsSelectable(true);
        if(p!=null){
            paragraph(p.name+"  ·  "+p.files.size()+" 个文件",14,MINT);
            LinearLayout files=ui.box(true,BG);
            files.setVisibility(View.GONE);
            TextView preview=ui.action("展开源码预览  ▾",LILAC,"",null);
            preview.setOnClickListener(v->{
                boolean open=files.getVisibility()!=View.VISIBLE;
                if(open&&files.getChildCount()==0)
                    p.files.forEach((name,source)->filePreview(files,name,source));
                files.setVisibility(open?View.VISIBLE:View.GONE);
                preview.setText(open?"收起源码预览  ▴":"展开源码预览  ▾");
                preview.setContentDescription(preview.getText());
            });
            LinearLayout actions=ui.box(false,PANEL);
            actions.addView(preview,ui.weight(true,1.35f));
            if(sameProject)actions.addView(ui.action("继续修改",LILAC,"",v->compose(true,false)),ui.weight(true,1));
            else actions.addView(ui.action("当前工程提问",LILAC,"",v->currentQuestion()),ui.weight(true,1));
            body.addView(actions,ui.params(ui.match,44));
            body.addView(files,ui.params(ui.match,ui.wrap));
            button("返回代码",false,a::codePage);
            button("应用到编辑器",true,()->applyPreview(p));
        }else{
            button("返回代码",false,a::codePage);
            button(sameProject?"继续提问":"当前工程提问",true,this::currentQuestion);
        }
    }

    private void currentQuestion(){
        draft=null;
        compose(false,false);
    }

    void onPause(){main.removeCallbacks(tick);menus.dismiss();}
    void close(){
        menus.dismiss();
        draft=null;
        lastSummary=lastModel="";
        showWelcome=false;
        panel=null;feed=null;
        cancelLogin();auth.cancelUnlock();stopRequest();
        if(popup!=null){popup.dismiss();popup=null;}
        send=null;
        if(screenshot!=null){screenshot.clear();screenshot=null;}
        if(sharing!=null){sharing.close();sharing=null;}
        showingMcp=showingFunctions=false;
        access=null;routes=null;builtinTab=mcpTab=functionsTab=null;
        policy=modePicker=approval=externalTab=quickCopy=voice=attach=pause=null;spacer=null;
        conversationBar=null;historyButton=newButton=null;
        account=login=note=usage=progress=send=cancel=null;
        body=head=dock=entry=activity=footer=transferBox=options=null;
        transferTitle=transferDetail=transferNote=null;
        input=null;
        modelPicker=null;
        picture=log=code=null;
        scroll=null;
    }
}
