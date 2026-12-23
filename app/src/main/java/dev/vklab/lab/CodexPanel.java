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
    private AiHistory history;
    private TextView historyButton,newButton;
    private String replyScope="",replyRevision="";
    private boolean historyBusy;
    private AlertDialog popup;
    private final Assistant assistant;
    private LinearLayout panel,head,dock,entry,activity;
    private TextView status;
    private LinearLayout routes;
    private TextView builtinTab,speaker;
    final ReplySpeech speech;
    private boolean awaitingReply;
    private ScrollView access;
    private boolean showingMcp,showingFunctions;
    private boolean accessOpen(){return showingMcp||showingFunctions;}
    private ChatFeed feed;
    private TextView modePicker,approval,externalTab,exchangeTab,policy,quickCopy,voice,attach,attachmentSummary;
    private final AiMenus menus;
    private AiMenus.Provider builtin;
    private final java.util.Map<Boolean,List<Model>> chatCatalog=new java.util.HashMap<>();
    private final java.util.Map<String,Selection> modelsByAccount=new java.util.HashMap<>();
    private final java.util.Map<String,String> titlesByAccount=new java.util.HashMap<>();
    private final java.util.Map<String,String> promptsByAccount=new java.util.HashMap<>();
    private String accountId(){
        var vendor=ApiVendor.selected;
        return vendor==null?"ChatGPT":vendor.name()+vendor.profile();
    }
    private boolean configured(){
        return ApiVendor.selected==null?auth.signedIn()&&auth.planGranted():ApiVendor.selected.ready();
    }
    private void bind(ApiVendor vendor){
        ApiVendor.selected=vendor;
        history=new AiHistory(a,vendor);
        builtin=vendor==null?new AiMenus.Provider("ChatGPT",observer->new ChatGptProvider(auth,observer),this::gptSettings):
            new AiMenus.Provider(vendor==ApiVendor.OPENAI?"OpenAI API":vendor.title,observer->new ApiProvider(vendor,observer),this::apiSettings);
    }
    private void selectProvider(ApiVendor vendor){
        if(!a.foreground()||busy()||a.operator.active()||AiRequestService.available())return;
        if(vendor==ApiVendor.selected){mode(false,previewOnly);return;}
        if(draft!=null){
            popup=new AlertDialog.Builder(a).setTitle("离开当前预览？")
                .setMessage("切换后会关闭未应用的工程预览，附件不会发给新的提供方。")
                .setNegativeButton("取消",null).setPositiveButton("切换",(d,i)->{
                    if(a.foreground()){draft=null;selectProvider(vendor);}
                }).show();return;
        }
        modelsByAccount.put(accountId(),selection);titlesByAccount.put(accountId(),modelTitle);
        if(send!=null)promptsByAccount.put(accountId(),input.getText().toString());
        bind(vendor);resetAccount(promptsByAccount.getOrDefault(accountId(),""));
    }
    private void resetAccount(String text){
        if(android.os.Build.VERSION.SDK_INT>=36)StudioFunctions.revoke();
        a.operator.forgetPreview();
        selection=modelsByAccount.getOrDefault(accountId(),Selection.AUTO);
        modelTitle=titlesByAccount.getOrDefault(accountId(),"");
        lastModel=lastSummary=replyScope=replyRevision="";draft=null;
        showWelcome=false;external=false;leaveAccess();
        compose(false,false);input.setText(text);input.setSelection(input.length());
        AiRequestService.restore(a);refreshRequest();
    }
    private void apiSettings(){
        var vendor=ApiVendor.selected;
        if(vendor==null||!a.foreground()||busy()||a.operator.active()||AiRequestService.available())return;
        if(!readyForRequest("配置密钥",this::apiSettings))return;
        if(android.os.Build.VERSION.SDK_INT>=36)StudioFunctions.revoke();
        var box=ui.box(true,0);ui.pad(box,22,8,22,6);
        var info=ui.label(vendor.host+" · "+(vendor.ready()?"已配置，仅本进程有效":"尚未配置")+
            (vendor==ApiVendor.OPENAI?"\nOpenAI API 与 ChatGPT 套餐分开计费。建议使用权限和预算受限的项目密钥。":"")+
            "\n使用个人 API Key，可能按量计费。密钥仅保存在内存，退出进程后需重新输入。请只运行可信代码。"+
            "\n历史按服务和密钥分别加密。更换或移除密钥后，原历史保留，重新输入同一密钥可恢复。",14,MUTED,false);
        info.setSingleLine(false);info.setEllipsize(null);box.addView(info);
        EditText secret=new EditText(a);
        secret.setHint(vendor.ready()?"留空保留当前密钥":"API Key");secret.setSingleLine();
        secret.setContentDescription(vendor.title+" API Key");
        secret.setSaveEnabled(false);secret.setLongClickable(true);
        secret.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        secret.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        secret.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        secret.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        secret.setFilters(new InputFilter[]{new InputFilter.LengthFilter(513)});
        box.addView(secret,ui.params(-1,56));
        menus.addLimits(box);
        var remember=new CheckBox(a);remember.setText("记住对话");remember.setChecked(history.enabled());box.addView(remember);
        var scrollBox=new ScrollView(a);scrollBox.addView(box);
        var builder=new AlertDialog.Builder(a).setTitle(builtin.name()+" 设置").setView(scrollBox)
            .setNegativeButton("取消",null).setPositiveButton("完成",null);
        if(vendor.ready())builder.setNeutralButton("移除密钥",null);
        var dialog=builder.create();popup=dialog;
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        if(vendor==ApiVendor.OPENAI){
            var chat=ui.action(a.getString(R.string.ai_use_chatgpt),LILAC,"",v->{
                if(!a.foreground()||vendor!=ApiVendor.selected)return;
                if(secret.length()!=0){secret.setError("请先保存或清空已输入的密钥");return;}
                dialog.dismiss();selectProvider(null);
            });
            chat.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);chat.setTextSize(15);
            box.addView(chat,ui.params(-1,48));
        }
        dialog.setOnDismissListener(ignored->secret.getText().clear());
        dialog.setOnShowListener(ignored->{
            for(int id:new int[]{AlertDialog.BUTTON_POSITIVE,AlertDialog.BUTTON_NEUTRAL}){
                var button=dialog.getButton(id);if(button==null)continue;
                button.setFilterTouchesWhenObscured(true);
                button.setOnClickListener(v->{
                    if(!a.foreground()||a.deviceActive()||busy()||a.operator.active()||assistant.connected()
                            ||AiRequestService.available()||vendor!=ApiVendor.selected||!dialog.isShowing())return;
                    String value=secret.getText().toString().strip();
                    String before=vendor.profile();
                    try{
                        if(id==AlertDialog.BUTTON_NEUTRAL)vendor.configure(null);
                        else if(!value.isEmpty()||!vendor.ready())vendor.configure(value);
                    }catch(IOException e){secret.setError(e.getMessage());return;}
                    dialog.dismiss();
                    if(before.equals(vendor.profile())){history.enabled(remember.isChecked());if(send!=null)controls();return;}
                    String prompt=before.isEmpty()&&send!=null?input.getText().toString():"";
                    String oldId=vendor.name()+before;
                    promptsByAccount.remove(oldId);
                    if(!before.isEmpty()){
                        modelsByAccount.put(oldId,selection);
                        titlesByAccount.put(oldId,modelTitle);
                    }
                    bind(vendor);
                    if(before.isEmpty()&&(!selection.slug().isEmpty()||!modelsByAccount.containsKey(accountId()))){
                        modelsByAccount.put(accountId(),selection);
                        titlesByAccount.put(accountId(),modelTitle);
                    }
                    // An unchecked preference for this key survives process death and key removal.
                    if(vendor.ready()&&!remember.isChecked())history.enabled(false);
                    resetAccount(prompt);
                    message(vendor.ready()?"密钥只保存在本进程，尚未联网验证。":"已移除内存中的密钥。",MUTED);
                });
            }
        });
        dialog.show();
    }
    // Memory only. Automatic approval never comes from a saved Bundle or external intent.
    record Choices(Approval approval,Selection model,String title,boolean preview){}
    Choices choices(){return new Choices(policyMode,selection,modelTitle,previewOnly);}
    void restoreChoices(Choices choices){
        policyMode=choices.approval();
        selection=choices.model();
        modelTitle=choices.title();
        previewOnly=choices.preview();
    }
    private Approval policyMode=Approval.MANUAL;
    boolean manualApproval(){return policyMode==Approval.MANUAL;}
    Approval approvalMode(){return policyMode;}
    private void chooseApproval(){
        a.hideKeyboard();
        menus.approval(policyMode,mode->{
            if(mode==policyMode)return;
            policyMode=mode;
            a.controls.clear();
            if(android.os.Build.VERSION.SDK_INT>=36)StudioFunctions.revoke();
            a.operator.interrupt("权限审批已更改，请重新授权执行");
            updateTabs();
            a.hint("已切换为"+mode.title);
        });
    }
    private AiScreenshot screenshot;
    private boolean external,previewOnly;
    private AiExchangeDialog sharing;
    private TextView account,usage,progress,send,cancel;
    private LinearLayout body,footer,options;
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
    private AiRequestService.Transcript draftThread;
    private String lastModel="",lastSummary="";
    private final Runnable tick=this::elapsed;

    CodexPanel(StudioActivity a,StudioUi ui,Assistant assistant){
        this.assistant=assistant;
        this.a=a;
        this.ui=ui;
        speech=new ReplySpeech(a,ui);
        auth=new ChatGptAuth(a);
        menus=new AiMenus(a,ui);
        bind(ApiVendor.selected);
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
            // Loading a project replaces the views and draft, not the editor's AI mode.
            external=false;
            if(AiRequestService.available())previewOnly=true;
            panel=ui.box(true,PANEL);
            panel.setClickable(true);
            ui.pad(panel,15,6,15,9);
            routes=ui.box(false,BG);
            routes.setBackground(ui.round(BG,12));ui.pad(routes,2,2,2,2);
            builtinTab=ui.action("内置 AI ▾",MUTED,"",v->{
                if(busy()||assistant.preparing()||a.operator.chatting())return;
                if(external||accessOpen())mode(false,previewOnly);
                a.hideKeyboard();
                menus.providers(builtinTab,this::selectProvider);
            });
            builtinTab.setContentDescription("内置 AI");
            externalTab=ui.action("外置 AI ▾",MUTED,"",v->{
                if(busy()||assistant.preparing()||a.operator.chatting())return;
                a.hideKeyboard();
                menus.external(v,showingMcp?0:showingFunctions?1:-1,index->showAccess(index==0));
            });
            externalTab.setContentDescription("外置 AI");
            exchangeTab=ui.action("分享导入",MUTED,"",v->mode(true));
            approval=ui.action("",INK,"",v->chooseApproval());
            a.controls.protect(approval);
            approval.setFilterTouchesWhenObscured(true);
            var general=ui.action(a.getString(R.string.ai_general),LILAC,"",v->menus.editLimits());
            general.setFilterTouchesWhenObscured(true);
            routes.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
                boolean compact=r-l<ui.dp(340);
                var title=a.getString(compact?R.string.ai_general_short:R.string.ai_general);
                if(!title.contentEquals(general.getText()))general.setText(title);
            });
            for(var tab:List.of(builtinTab,externalTab,exchangeTab,general,approval)){
                tab.setHorizontallyScrolling(false);
                tab.setMaxLines(1);
                tab.setAutoSizeTextTypeUniformWithConfiguration(10,14,1,android.util.TypedValue.COMPLEX_UNIT_SP);
                routes.addView(tab,ui.weight(true,tab==approval?1.22f:1f));
            }
            speaker=speech.toggle();
            routes.addView(speaker,ui.params(42,ui.match));
            panel.addView(routes,ui.params(ui.match,40));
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
            // A long press exposes only this provider's budget. Account and key UI stay protected.
            modePicker.setOnLongClickListener(v->{menus.editLimits(true);return true;});
            modePicker.setTooltipText(a.getString(R.string.ai_limits_internal));
            modelPicker=ui.action("",INK,"",v->models());
            modelPicker.setEllipsize(android.text.TextUtils.TruncateAt.END);
            for(TextView item:List.of(modePicker,modelPicker)){
                item.setHorizontallyScrolling(false);
                item.setAutoSizeTextTypeUniformWithConfiguration(11,14,1,android.util.TypedValue.COMPLEX_UNIT_SP);
                head.addView(item,ui.weight(true,item==modePicker?.8f:1.4f));
            }
            account=icon(builtin.name()+" 设置","gear",INK,v->builtin.settings().run());
            head.addView(account,ui.params(42,42));
            // Keep navigation and model controls available. A project grant must never
            // expose account UI, connection permissions, private prompts or chat history.
            for(View privateView:List.of(access,account,modelPicker,builtinTab,scroll,dock))a.controls.protect(privateView);
            panel.addView(head,ui.params(ui.match,42));
            entry=ui.box(true,0);
            a.controls.protect(entry);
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
        if(input==null)return;
        if(external&&send!=null){
            if(input.getParent()!=body){
                entry.removeView(input);
                entry.setOrientation(LinearLayout.VERTICAL);
                footer.setLayoutParams(ui.params(ui.match,46));
                scroll.setFillViewport(true);
                input.setMaxLines(Integer.MAX_VALUE);
                input.setVerticalScrollBarEnabled(true);
                var size=ui.weight(false,1);
                size.topMargin=ui.dp(6);
                int index=body.indexOfChild(quickCopy)+1;
                screenshot.placePreview(body,index);
                body.addView(input,index+1,size);
            }
            return;
        }
        if(input.getParent()==body){
            body.removeView(input);
            screenshot.placePreview(dock,-1);
            scroll.setFillViewport(false);
            input.setVerticalScrollBarEnabled(false);
            entry.addView(input,0,ui.params(ui.match,ui.wrap));
        }
        if(input.getParent()!=entry)return;
        int lines=compact?1:panel.getHeight()<ui.dp(360)?2:4;
        if(input.getMaxLines()!=lines)input.setMaxLines(lines);
        // Change the layout in place so resizing for the keyboard keeps focus and selection.
        int buttons=progressActive()?(panel.getWidth()>=ui.dp(500)?350:252):
            draft!=null?260:attach.getVisibility()==View.VISIBLE?230:190;
        boolean inline=ui.wide&&panel.getHeight()<ui.dp(360)&&panel.getWidth()>=ui.dp(buttons+150);
        int orientation=inline?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL;
        if(entry.getOrientation()!=orientation){
            entry.setOrientation(orientation);
            input.setLayoutParams(inline?new LinearLayout.LayoutParams(0,ui.wrap,1):ui.params(ui.match,ui.wrap));
        }
        int width=inline?buttons:ui.match;
        if(footer.getLayoutParams().width!=(inline?ui.dp(width):ui.match))
            footer.setLayoutParams(ui.params(width,46));
    }
    private void resetComposer(){
        speech.stop();
        scroll.setFillViewport(false);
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
        if(panel!=null){loginStatus();refreshRequest();panel.post(this::welcome);}
    }
    void showAccess(boolean mcp){
        if(busy()||assistant.preparing()||a.operator.chatting())return;
        speech.stop();
        a.hideKeyboard();menus.dismiss();
        showingMcp=mcp;showingFunctions=!mcp;
        access.setVisibility(View.VISIBLE);
        scroll.setVisibility(View.GONE);dock.setVisibility(View.GONE);entry.setVisibility(View.GONE);
        refreshAccess();fitComposer();
    }
    private AgentAccess accessPage;
    void updateTraffic(){
        if(showingMcp&&accessPage!=null)accessPage.updateTraffic();
    }
    void refreshAccess(){
        if(panel==null||!accessOpen())return;
        access.removeAllViews();
        accessPage=new AgentAccess(a,ui,assistant);
        access.addView(accessPage.page(showingMcp));
        access.scrollTo(0,0);
        updateTabs();
    }
    private void leaveAccess(){
        if(!accessOpen())return;
        accessPage=null;
        showingMcp=showingFunctions=false;
        access.setVisibility(View.GONE);access.removeAllViews();
        scroll.setVisibility(View.VISIBLE);dock.setVisibility(View.VISIBLE);entry.setVisibility(View.VISIBLE);
        updateTabs();fitComposer();
    }
    private void updateTabs(){
        activate(builtinTab,!accessOpen()&&!external);
        speaker.setVisibility(!accessOpen()&&!external?View.VISIBLE:View.GONE);
        activate(externalTab,accessOpen());
        activate(exchangeTab,external&&!accessOpen());
        approval.setText(manualApproval()?R.string.ai_approval_manual:R.string.ai_approval_auto);
        approval.setContentDescription("权限 · "+(manualApproval()?"手动":"自动"));
        approval.setTextColor(manualApproval()?INK:0xffffc481);
    }
    private void mode(boolean useExternal){mode(useExternal,previewOnly);}
    private void mode(boolean useExternal,boolean preview){
        if(busy()||assistant.preparing()||a.operator.chatting())return;
        leaveAccess();
        if(external==useExternal&&previewOnly==preview)return;
        speech.stop();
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
        symbol(t,name,color);t.setTooltipText(label);return t;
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
        // Mode changes remain locked during a task, but its limits shortcut remains available.
        modePicker.setEnabled(!busy()||a.operator.chatting());
        modePicker.setAlpha(locked?.65f:1);
        account.setEnabled(!locked);account.setAlpha(locked?.65f:1);
        // The result viewer has no active request composer or cancellation control.
        modelPicker.setEnabled(send!=null&&!locked&&(ApiVendor.selected!=null||configured()));
        modelPicker.setAlpha(modelPicker.isEnabled()?1:.62f);
        modelPicker.setText(selection.slug().isEmpty()?a.getString(R.string.ai_model,ApiVendor.selected==null?"自动":builtin.name()):
            a.getString(R.string.ai_selected_model,modelTitle,level(selection.effort())));
        modelPicker.setTooltipText(modelPicker.getText());
        modelPicker.setContentDescription(modelPicker.getText());
        account.setContentDescription(builtin.name()+" 设置");account.setTooltipText(builtin.name()+" 设置");
    }
    private void gptSettings(){
        if(panel==null||busy()||a.operator.chatting())return;
        a.hideKeyboard();
        menus.gpt(auth,history,()->{
            if(auth.signedIn())accounts();else signIn();
        },this::manageUsage,()->selectProvider(ApiVendor.OPENAI),on->{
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
        if(send==null&&draft!=null){
            t.setHorizontallyScrolling(false);
            t.setAutoSizeTextTypeUniformWithConfiguration(10,14,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        }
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

    private void attachments(){
        if(send==null||external||busy()||a.operator.chatting())return;
        a.hideKeyboard();
        var box=ui.box(true,0);
        ui.pad(box,20,4,20,0);
        var note=ui.label(previewOnly?"只附上所选内容，预览需手动应用。":
            "附件随首次请求发送。授权后 Agent 仍可按需读取工程、日志和运行画面。",13,MUTED,false);
        note.setSingleLine(false);note.setEllipsize(null);box.addView(note);
        for(var source:List.of(code,log)){
            var choice=new CheckBox(a);
            choice.setText(source==log&&!log.isEnabled()?"运行日志（暂无）":source.getText());
            choice.setEnabled(source.isEnabled());
            choice.setChecked(source.isChecked());
            choice.setOnCheckedChangeListener((v,on)->source.setChecked(on));
            box.addView(choice,ui.params(ui.match,48));
        }
        if(log.isEnabled())box.addView(ui.label("运行日志可能含输入和报错处源码。",12,MUTED,false));
        var card=new ScrollView(a);card.addView(box);
        var dialog=new AlertDialog.Builder(a).setTitle("本次附件").setView(card).setPositiveButton("完成",null).create();
        var target=screenshot;
        var actions=new java.util.LinkedHashMap<String,Runnable>();
        actions.put("截取当前视口",target::capture);
        actions.put("选择本机图片",target::pick);
        if(picture.isChecked())actions.put("移除图片",target::clear);
        actions.forEach((label,action)->{
            var item=ui.action(label,LILAC,"",v->{
                dialog.dismiss();
                if(a.foreground()&&target==screenshot&&!busy())action.run();
            });
            item.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
            box.addView(item,ui.params(ui.match,48));
        });
        popup=dialog;
        dialog.show();
    }

    private void showTransfer(AiTransfer.Status transfer){
        progress.setVisibility(View.GONE);
        status.setMaxLines(1);
        status.setText(transfer.line());
        status.setContentDescription(transfer.description());
        status.setTooltipText(transfer.description());
    }

    private void compose(boolean includeCode,boolean includeLog){
        compose(includeCode,includeLog,null);
    }
    private void compose(boolean includeCode,boolean includeLog,org.json.JSONArray selectedRows){
        if(draft==null)draftThread=null;
        if(screenshot!=null){send=null;screenshot.clear();screenshot=null;}
        body.removeAllViews();
        resetComposer();
        scroll.scrollTo(0,0);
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
        activity=ui.box(false,0);
        ui.pad(activity,6,0,0,0);
        activity.setGravity(Gravity.CENTER_VERTICAL);
        var spinner=new ProgressBar(a,null,android.R.attr.progressBarStyleSmall);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(MINT));
        activity.addView(spinner,ui.params(16,16));
        status=ui.label("",13,MINT,false);
        status.setSingleLine(false);
        status.setMaxLines(2);
        status.setAutoSizeTextTypeUniformWithConfiguration(11,13,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        ui.pad(status,6,0,0,0);
        activity.addView(status,ui.weight(true,1));
        if(usage.getParent() instanceof ViewGroup old)old.removeView(usage);
        activity.addView(usage,ui.params(42,42));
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
        feed=new ChatFeed(a,ui,scroll,input,speech);
        body.addView(feed.view,ui.params(ui.match,ui.wrap));
        if(selectedRows==null)loadHistory();
        else feed.history(selectedRows);
        cancel=button("导入回复",false,()->{
            if(external)importReply();
            else if(draft!=null)showResult(lastSummary,draft,lastModel,false);
        });
        send=button("发送",true,this::primaryAction);
        voice=icon("语音","mic",INK,v->a.operator.dictate(input));
        footer.addView(voice,footer.indexOfChild(send),ui.params(42,44));
        attach=icon("添加附件","plus",INK,v->attachments());
        footer.addView(attach,0,ui.params(42,44));
        attachmentSummary=ui.action("",MINT,"",v->attachments());
        attachmentSummary.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        attachmentSummary.setTextSize(12);
        attachmentSummary.setEllipsize(android.text.TextUtils.TruncateAt.END);
        footer.addView(attachmentSummary,1,ui.weight(true,1));
        footer.addView(activity,footer.indexOfChild(voice),ui.weight(true,1));
        conversationControls();
        input.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence text,int start,int count,int after){}
            public void onTextChanged(CharSequence text,int start,int before,int count){}
            public void afterTextChanged(android.text.Editable text){
                if(send!=null&&input.getText()==text&&a.operator.chatting())updatePrimary();
            }
        });
        controls();
    }
    private void loadHistory(){
        String id=history.selected(a.current().key());
        if(feed==null||id.isEmpty()||!history.enabled()||!configured()||ApiVendor.selected==null&&auth.locked())return;
        ChatFeed target=feed;
        AiHistory source=history;
        AiRequestService.DISK.execute(()->{
            try{
                var rows=source.turns(id);
                main.post(()->{
                    if(feed!=target||source!=history||!source.enabled()||!id.equals(source.selected(a.current().key())))return;
                    target.history(rows);
                    target.display(external,previewOnly);
                });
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
    void finished(String summary,boolean ok,String stats,boolean quota,boolean interrupted,TaskChanges changes,String replyText){
        controls();
        feed.finish(summary,ok,replyText);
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
        }
        else info=history.enabled()?"":"对话保存已关闭，本轮不会附带历史。可在「"+builtin.name()+" 设置」中开启。";
        if(external&&log.isChecked())info+=" 日志可能含输入和报错处源码。";
        var active=AiRequestService.request();
        options.setVisibility(external?View.VISIBLE:View.GONE);
        var selected=new java.util.ArrayList<String>();
        if(code.isChecked())selected.add(draft==null?"代码":"预览代码");
        if(log.isChecked())selected.add("日志");
        if(picture.isChecked())selected.add("图片");
        String summary=String.join(" · ",selected);
        symbol(attach,"plus",selected.isEmpty()?INK:MINT);
        attach.setContentDescription(selected.isEmpty()?"添加附件":"管理附件 · "+summary);
        attach.setTooltipText(attach.getContentDescription());
        attachmentSummary.setText(summary);
        boolean show=!external&&!progressActive()&&!selected.isEmpty();
        attachmentSummary.setVisibility(show?View.VISIBLE:View.GONE);
        if(show)activity.setVisibility(View.GONE);
        else if(!external&&!progressActive())activity.setVisibility(View.INVISIBLE);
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
    }

    private boolean progressActive(){
        return a.operator.chatting()||signingIn||pending!=null||AiRequestService.busy();
    }
    private enum Action { SHARE, CANCEL_LOGIN, CANCEL, STOP, FOLLOW_UP, ACCOUNT, SEND }
    private Action primary(){
        if(external)return Action.SHARE;
        if(a.operator.chatting())return input.getText().toString().isBlank()?Action.STOP:Action.FOLLOW_UP;
        if(signingIn)return Action.CANCEL_LOGIN;
        if(pending!=null||AiRequestService.busy())return Action.CANCEL;
        return configured()?Action.SEND:Action.ACCOUNT;
    }
    private void updatePrimary(){
        Action action=primary();
        boolean stop=action==Action.STOP||action==Action.CANCEL||action==Action.CANCEL_LOGIN;
        boolean enabled=!historyBusy&&!AiRequestService.saving()&&
            (!AiRequestService.busy()||AiRequestService.request()!=null)&&
            !(external&&assistant.preparing())&&(!busy()||stop);
        String label=switch(action){
            case CANCEL_LOGIN -> "停止登录";
            case CANCEL -> "取消";
            case STOP -> "停止";
            case FOLLOW_UP -> "发送补充";
            case SHARE -> "分享给 AI";
            case ACCOUNT -> ApiVendor.selected!=null?"配置 "+builtin.name():auth.locked()?"解锁 ChatGPT":auth.signedIn()?"重新授权":"登录 ChatGPT";
            case SEND -> "发送";
        };
        send.setEnabled(enabled);send.setAlpha(enabled?1:.4f);
        if(label.contentEquals(send.getContentDescription())&&send.getTag()==action)return;
        send.setTag(action);
        if(external){
            send.setCompoundDrawables(null,null,null,null);ui.pad(send,0,0,0,0);
            send.setText(R.string.ai_share);send.setBackground(ui.touch(MINT,10));
        }else{
            symbol(send,stop?"stop":"send",stop?INK:0xff0e2a26);
            send.setBackground(ui.touch(stop?0xffa23949:MINT,24));
        }
        send.setContentDescription(label);send.setTooltipText(label);
    }
    private void primaryAction(){
        // A request can finish between rendering the stop icon and the tap. Never resubmit it.
        Action action=primary();
        if(send.getTag()!=action){controls();refreshRequest();return;}
        switch(action){
            case STOP -> a.operator.interrupt("已主动终止任务");
            case FOLLOW_UP, SHARE, SEND -> submit();
            case ACCOUNT -> {
                if(ApiVendor.selected!=null)apiSettings();else if(auth.locked())verifyLogin();else signIn();
            }
            case CANCEL_LOGIN -> {
                cancelLogin();controls();message("已取消登录，已停止等待授权。",MUTED);
            }
            case CANCEL -> {
                if(pending!=null){
                    stopRequest();controls();message("已取消，未更改工程。",MUTED);
                }else if(AiRequestService.request()!=null&&!AiRequestService.saving()){
                    awaitingReply=false;AiRequestService.cancel();main.removeCallbacks(tick);
                    controls();message("已取消，未更改工程。",MUTED);
                }else refreshRequest();
            }
        }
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
        // The invisible status area is also the flexible space between idle shortcuts and voice.
        boolean active=progressActive();
        activity.setVisibility(external?View.GONE:active?View.VISIBLE:View.INVISIBLE);
        if(!active)status.setText("");
        feed.display(external,previewOnly);
        if(!AiRequestService.busy()){
            status.setMaxLines(2);
            status.setContentDescription(null);
            status.setTooltipText(null);
        }
        boolean allowed=configured();
        updateTabs();
        updateShortcuts();
        entry.setBackground(external?null:entryOutline());
        ui.pad(entry,external?0:5,0,external?0:5,external?0:5);
        input.setBackground(external?ui.round(BG,11):null);
        footer.setBackgroundColor(0);
        send.setLayoutParams(external?ui.weight(true,1.25f):ui.params(42,42));
        cancel.setLayoutParams(external?ui.weight(true,1):ui.params(76,42));
        if(working){builtinTab.setEnabled(false);externalTab.setEnabled(false);exchangeTab.setEnabled(false);}
        quickCopy.setVisibility(external?View.VISIBLE:View.GONE);
        voice.setEnabled(!busy&&!assistant.preparing());
        voice.setVisibility(external?View.GONE:View.VISIBLE);
        attach.setVisibility(!external&&!active?View.VISIBLE:View.GONE);
        attach.setEnabled(!busy);
        quickCopy.setEnabled(!busy&&!assistant.preparing());
        code.setText(external?"当前工程":draft==null?"当前代码":"预览代码");
        if(signingIn)loginStatus();
        updateConversationControls();
        cancel.setVisibility(external||!busy&&!working&&draft!=null?View.VISIBLE:View.GONE);
        usage.setVisibility(working&&allowed?View.VISIBLE:View.GONE);
        fitComposer();
        externalTab.setEnabled(!busy&&!working);
        exchangeTab.setEnabled(!busy&&!working&&!assistant.preparing());
        input.setEnabled(!busy);
        input.setHint(external?"补充你的需求（可选）…":a.operator.waiting()?"回复 AI 或选择上面的选项…":
            working?"追问或补充要求…":!allowed?(ApiVendor.selected!=null?"点发送配置 "+ApiVendor.selected.title+" API Key…":auth.locked()?"点箭头解锁 ChatGPT…":"输入需求，点发送登录 ChatGPT…"):previewOnly?"输入问题或描述要预览的修改…":"描述任务或继续追问…");
        code.setEnabled(!busy);screenshot.enabled(!busy&&!working);
        logChanged();
        cancel.setText(external?"导入回复":"返回预览");
        cancel.setContentDescription(cancel.getText());
        cancel.setEnabled(!busy);
        if(external&&assistant.preparing()){
            builtinTab.setEnabled(false);account.setEnabled(false);
            cancel.setEnabled(false);
            input.setEnabled(false);code.setEnabled(false);log.setEnabled(false);screenshot.enabled(false);
        }
        updatePrimary();
        attachmentsChanged();
    }

    private void message(String text,int color){
        progress.setVisibility(View.VISIBLE);
        progress.setTextColor(color);
        progress.setText(text);
        if(color==RED)scroll.post(()->{
            if(scroll==null||progress==null||body==null)return;
            if(body.indexOfChild(progress)==0)scroll.scrollTo(0,0);
            else scroll.fullScroll(View.FOCUS_DOWN);
        });
    }

    private void showStage(int label,long since){
        var duration=AiTransfer.duration(SystemClock.elapsedRealtime()-since);
        status.setText(a.getString(R.string.ai_stage_elapsed,a.getString(label),duration));
    }

    private void loginStatus(){
        main.removeCallbacks(loginTick);
        if(!signingIn||panel==null)return;
        int label=switch(phase){
            case PREPARE -> R.string.ai_login_prepare;
            case BROWSER -> R.string.ai_login_browser;
            case EXCHANGE -> R.string.ai_login_exchange;
            case VERIFY -> R.string.ai_login_verify;
        };
        showStage(label,phaseStarted);
        if(!a.foreground())return;
        main.postDelayed(loginTick,1000);
    }

    private void signIn(){
        if(busy()||!a.foreground())return;
        if(assistant.connected()){message("请在 MCP 页点「关闭连接」。",RED);return;}
        if(a.deviceActive()){
            popup=new AlertDialog.Builder(a).setTitle("停止运行并登录？")
                .setMessage("为保护登录信息，请先终止本次原生程序。已选截图和工程仍会保留。")
                .setNegativeButton("取消",null)
                .setPositiveButton("停止并登录",(d,i)->{a.stopButton();signIn();}).show();
            return;
        }
        chatCatalog.clear();
        selection=Selection.AUTO;
        modelTitle="";
        a.hideKeyboard();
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
        if(ApiVendor.selected!=null||!showWelcome||!a.foreground()||panel==null||!panel.isShown())return;
        showWelcome=false;
        var prefs=a.getPreferences(0);
        if(prefs.getBoolean(WELCOME,false))return;
        popup=new AlertDialog.Builder(a).setTitle("正在使用 ChatGPT 套餐")
            .setMessage("本应用中符合条件的 AI 请求会使用你的 ChatGPT 套餐额度或点数。可随时打开「管理用量」，在 ChatGPT 设置中查看和调整限额。")
            .setPositiveButton("知道了",null).show();
        prefs.edit().putBoolean(WELCOME,true).apply();
    }

    void manageUsage(){
        if(ApiVendor.selected!=null){a.hint("本机仅显示返回的 Token 用量，余额和限额请在 "+builtin.name()+" 控制台查看。");return;}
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
            case "max" -> "最高";
            case "xhigh" -> "极高";
            default -> effort;
        };
    }

    private ModelProvider.Factory provider(){
        return builtin.factory();
    }
    private void models(){
        if(send==null||busy()||a.operator.chatting()||!a.foreground()||external)return;
        var vendor=ApiVendor.selected;
        boolean image=picture.isChecked();
        if(vendor!=null&&!vendor.ready()){
            chooseModel(vendor.models(image,!previewOnly),image,"预设");
            return;
        }
        if(vendor==null&&!auth.planGranted())return;
        if(!readyForRequest("查询模型",this::models))return;
        a.hideKeyboard();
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
                    if(!complete(ai)||vendor!=ApiVendor.selected)return;
                    progress.setVisibility(View.GONE);
                    if(vendor==null)chatCatalog.put(image,available);
                    if(panel.isShown()&&a.foreground()&&!external)
                        chooseModel(vendor==null?available:vendor.models(image,!previewOnly),image,"");
                });
            }catch(Exception e){
                main.post(()->{
                    if(!complete(ai)||vendor!=ApiVendor.selected)return;
                    progress.setVisibility(View.GONE);
                    if(!panel.isShown()||!a.foreground()||external)return;
                    if(vendor==null){
                        if(auth.signedIn()&&!auth.locked()&&chatCatalog.containsKey(image)
                                &&e instanceof ModelProvider.Failure f&&f.reason==ModelProvider.Reason.INTERRUPTED){
                            a.hint("刷新失败，显示上次查询的模型");
                            chooseModel(chatCatalog.get(image),image,"上次查询");
                        }else failed(e);
                    }else{
                        a.hint(e instanceof ModelProvider.Failure?e.getMessage():"无法刷新模型目录");
                        chooseModel(vendor.models(image,!previewOnly),image,vendor.cached()?"上次查询":"预设");
                    }
                });
            }
        },"Studio-Models").start();
    }

    private void chooseModel(List<Model> available,boolean image,String source){
        var vendor=ApiVendor.selected;
        String autoId=vendor==null?"":vendor.ids.get(0);
        boolean automatic=vendor==null||available.stream().anyMatch(m->m.slug().equals(autoId));
        int offset=automatic?1:0;
        String[] labels=new String[available.size()+offset];
        if(automatic)labels[0]=vendor==null?"自动选择":"自动 · "+autoId;
        int checked=selection.slug().isEmpty()&&automatic?0:-1;
        for(int i=0;i<available.size();i++){
            Model m=available.get(i);
            labels[i+offset]=m.title();
            if(m.slug().equals(selection.slug()))checked=i+offset;
        }
        var dialog=new AlertDialog.Builder(a).setTitle("选择模型"+(source.isEmpty()?"":" · "+source))
            .setNegativeButton("取消",null);
        if(configured())dialog.setNeutralButton(R.string.ai_refresh_models,(d,i)->models());
        if(labels.length==0)dialog.setMessage(image?"没有适合当前模式和图片的模型，请取消附图或切换模式。":"没有适合当前模式的模型，请切换模式。");
        else{
            if(checked<0)a.hint("原选项在当前列表中不可用，请重新选择模型");
            dialog.setSingleChoiceItems(labels,checked,(d,index)->{
                d.dismiss();
                if(vendor!=ApiVendor.selected||!a.foreground())return;
                if(automatic&&index==0){
                    selection=Selection.AUTO;
                    modelTitle="";
                    controls();
                }else chooseEffort(available.get(index-offset));
            });
        }
        popup=dialog.show();
    }

    private void chooseEffort(Model model){
        if(model.efforts().isEmpty()){
            setModel(model,"");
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
        popup=new AlertDialog.Builder(a).setTitle(model.title()+" · 思考强度\n越高通常等待越久")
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
                auth.deleteAccount();
                chatCatalog.clear();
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
        if(assistant.connected()){message("请在 MCP 页点「关闭连接」。",RED);return false;}
        if(!a.deviceActive())return true;
        popup=new AlertDialog.Builder(a).setTitle("停止程序并"+purpose+"？")
            .setMessage("为保护账号，访问 "+(ApiVendor.selected==null?"ChatGPT":builtin.name())+" 期间需要停止本机程序。已选截图、工程和日志都会保留。")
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
        if(!configured()){controls();return;}
        if(assistant.connected()){message("请先断开外部 AI 连接。",RED);return;}
        if(previewOnly){submitPreview(prompt);return;}
        a.operator.request(prompt,provider(),selection,screenshot.selected(),code.isChecked(),log.isChecked(),()->{
            input.setText("");code.setChecked(false);log.setChecked(false);screenshot.clear();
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
        String state=includeCode&&draft==null?a.status().toString():"";
        var request=new AiRequestService.Request(prompt,p,includeCode,a.activePath(),state,logs,screenshot.selected(),provider(),selection,
            modelTitle,current.key(),revision,history.begin(current.key()));
        a.hideKeyboard();
        if(!AiRequestService.send(a,request)){
            message("暂时无法启动后台传输，请稍后重试。",RED);
            return;
        }
        speech.stop();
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
                // A turn can still be in flight when the editor returns to the foreground.
                if(a.foreground())awaitingReply=true;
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
            // Only a new foreground turn can auto-play. Recovered and reopened replies stay silent.
            boolean fresh=awaitingReply;
            awaitingReply=false;
            controls();
            if(reply.error()!=null){
                // Put recovery details above the draft, where the IME cannot hide them.
                a.hideKeyboard();
                body.removeView(progress);
                body.addView(progress,0,ui.params(ui.match,ui.wrap));
                if(!reply.message().isEmpty()&&reply.scope().equals(a.current().key())&&input.length()==0)
                    input.setText(reply.message());
                failed(reply.error());
            }else{
                replyScope=reply.scope();
                replyRevision=reply.revision();
                draftThread=reply.transcript();
                showResult(reply.message(),reply.project(),reply.model(),fresh);
            }
            return;
        }
        if(pending!=null)showStage(R.string.ai_query_models,started);
        else{
            var status=AiRequestService.status();
            if(status==null)this.status.setText("正在读取上次回复…");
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
        if(ApiVendor.selected==null&&e instanceof ModelProvider.Failure f&&f.reason==ModelProvider.Reason.QUOTA){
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
        if(historyButton==null){
            historyButton=icon("对话历史","history",LILAC,v->historyList());
            newButton=icon("新对话","compose",MINT,v->beginConversation("",null));
            a.controls.protect(historyButton);a.controls.protect(newButton);
            head.addView(historyButton,head.indexOfChild(account),ui.params(42,42));
            head.addView(newButton,head.indexOfChild(account),ui.params(42,42));
        }
        updateConversationControls();
    }

    private void updateConversationControls(){
        boolean visible=!external&&(send==null||!progressActive());
        for(var item:List.of(historyButton,newButton)){
            item.setVisibility(visible?View.VISIBLE:View.GONE);
            item.setEnabled(!busy());
            item.setAlpha(busy()?.5f:1);
        }
        if(send==null)updateShortcuts();
    }

    private void beginConversation(String id,org.json.JSONArray rows){
        if(busy())return;
        if(!id.isEmpty()&&id.equals(history.selected(a.current().key()))&&history.enabled()&&send!=null&&draft==null){
            // Keep unsent input and live turns, which can already be in the saved transcript.
            if(feed.empty())feed.history(rows);
            feed.display(external,previewOnly);
            feed.reveal();
            return;
        }
        a.operator.forgetPreview();
        history.select(a.current().key(),id);
        if(!id.isEmpty())history.enabled(true);
        draft=null;
        lastSummary=lastModel="";
        compose(false,false,rows);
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
        if(ApiVendor.selected!=null&&!configured()){apiSettings();return;}
        if(busy())return;
        speech.stop();
        a.hideKeyboard();
        disk(history::list,items->{
            var dialog=new AlertDialog.Builder(a).setTitle("对话历史")
                .setNegativeButton("关闭",null)
                .setNeutralButton("清空全部历史",(d,i)->confirmDelete(null));
            if(items.isEmpty())dialog.setMessage(history.enabled()?"还没有完成的对话。":"可在「"+builtin.name()+" 设置」开启「记住对话」。");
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
        disk(()->history.turns(entry.id()),rows->{
            ScrollView view=new ScrollView(a);
            var transcript=new ChatFeed(a,ui,view,null,speech);
            ui.pad(transcript.view,18,10,18,6);
            view.addView(transcript.view);
            transcript.history(rows);
            popup=new AlertDialog.Builder(a).setTitle("对话历史 · "+entry.count()+" 轮").setView(view)
                .setOnDismissListener(d->speech.stop())
                .setNegativeButton("返回",(d,i)->historyList())
                .setNeutralButton("删除",(d,i)->confirmDelete(entry.id()))
                .setPositiveButton(history.enabled()?"继续对话":"开启保存并继续",(d,i)->beginConversation(entry.id(),rows)).show();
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
            a.beforeSwitch("应用 AI 预览",false,()->{
                a.applyCodex(p);
                if(a.current()==p&&history.enabled())history.select(p.key(),id);
            });
            return;
        }
        Project approved=current.copy();
        popup=new AlertDialog.Builder(a).setTitle("当前工程已变化")
            .setMessage("这份回复基于发送时的工程。要用预览内容替换当前编辑器吗？"+(a.atRisk()?"\n\n"+a.draftNotice():""))
            .setNegativeButton("取消",null).setPositiveButton("应用预览",(d,i)->{
                if(a.unchanged(approved))a.applyCodex(p);else a.hint("工程再次变化，未应用");
            }).show();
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

    private void showResult(String summary,Project p,String model,boolean fresh){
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
        boolean sameProject=replyScope.equals(a.current().key());
        if(sameProject&&draftThread!=null){
            feed=new ChatFeed(a,ui,scroll,null,speech);
            body.addView(feed.view,ui.params(ui.match,ui.wrap));
            feed.beforeAnswer(draftThread);
        }
        if(!model.isBlank())paragraph(model,12,MUTED);
        if(!sameProject)paragraph("这是另一工程的回复。当前工程不会自动接续那次对话。",13,LILAC);
        TextView answer=paragraph(summary.isBlank()?(p==null?"没有文字回复。":"工程已生成，请检查源码。"):summary,15,INK);
        answer.setTextIsSelectable(true);
        answer.addOnLayoutChangeListener(new View.OnLayoutChangeListener(){
            public void onLayoutChange(View v,int l,int t,int r,int b,int ol,int ot,int or,int ob){
                v.removeOnLayoutChangeListener(this);
                v.post(()->{if(v.getParent()==body&&scroll!=null)scroll.scrollTo(0,Math.max(0,v.getTop()-ui.dp(34)));});
            }
        });
        speech.add(body,summary,fresh&&sameProject);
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
            button("丢弃",false,()->{
                currentQuestion();
                a.hint("已丢弃预览，工程未修改");
            });
            button("应用到编辑器",true,()->applyPreview(p));
        }else{
            button(sameProject?"继续提问":"当前工程提问",true,this::currentQuestion);
        }
    }

    private void currentQuestion(){
        draft=null;
        lastSummary=lastModel=replyScope=replyRevision="";
        compose(false,false);
    }

    void onPause(){speech.stop();awaitingReply=false;main.removeCallbacks(tick);main.removeCallbacks(loginTick);menus.dismiss();}
    void close(){
        speech.stop();awaitingReply=false;
        menus.dismiss();
        promptsByAccount.clear();
        draft=null;
        draftThread=null;
        lastSummary=lastModel="";
        showWelcome=false;
        panel=null;feed=null;
        cancelLogin();auth.cancelUnlock();stopRequest();
        if(popup!=null){popup.dismiss();popup=null;}
        send=null;
        if(screenshot!=null){screenshot.clear();screenshot=null;}
        if(sharing!=null){sharing.close();sharing=null;}
        accessPage=null;
        showingMcp=showingFunctions=false;
        access=null;routes=null;builtinTab=speaker=null;
        policy=modePicker=approval=externalTab=exchangeTab=quickCopy=voice=attach=attachmentSummary=null;
        historyButton=newButton=null;
        account=usage=progress=send=cancel=null;
        body=head=dock=entry=activity=footer=options=null;
        input=null;
        modelPicker=null;
        picture=log=code=null;
        scroll=null;
    }
}
