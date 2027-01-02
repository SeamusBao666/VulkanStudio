package dev.vklab.lab;

import android.app.Dialog;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.*;
import android.widget.*;
import java.util.List;
import java.util.function.Consumer;
import static dev.vklab.lab.StudioUi.*;

/** Common shortcuts stay outside each provider's settings surface. */
final class AiMenus {
    record Provider(String name,ModelProvider.Factory factory,Runnable settings){}
    private static final int SURFACE=0xff1b2738,SELECTED=0xff214143;
    private final StudioActivity a;
    private final StudioUi ui;
    private PopupWindow popup;
    private Dialog sheet;
    AiMenus(StudioActivity a,StudioUi ui){this.a=a;this.ui=ui;}
    void dismiss(){
        if(popup!=null){popup.dismiss();popup=null;}
        if(sheet!=null){sheet.dismiss();sheet=null;}
    }
    private LinearLayout start(String title){
        dismiss();
        var box=ui.box(true,SURFACE);
        var bg=(GradientDrawable)ui.round(SURFACE,17);
        bg.setStroke(ui.dp(1),0xff3a495e);box.setBackground(bg);
        ui.pad(box,8,8,8,8);
        var caption=ui.label(title,13,MUTED,false);
        ui.pad(caption,10,0,0,0);
        box.addView(caption,ui.params(-1,34));
        return box;
    }
    private LinearLayout option(LinearLayout box,String title,String detail,String icon,boolean selected,Runnable choose){
        var row=ui.box(false,0);
        row.setBackground(ui.touch(selected?SELECTED:0,11));
        ui.pad(row,11,6,10,6);
        var name=ui.action(title,selected?MINT:INK,icon,null);
        name.setClickable(false);name.setFocusable(false);name.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        name.setTextSize(15);
        row.addView(name,ui.weight(true,1));
        if(detail!=null){
            var state=ui.label(detail,12,MUTED,false);
            if(detail.contains("\n")){
                state.setSingleLine(false);state.setMaxLines(2);
                state.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
            }
            row.addView(state);
        }
        if(selected){
            var iconView=new ImageView(a);
            iconView.setImageDrawable(new StudioGlyph("check",MINT));row.addView(iconView,ui.params(20,20));
        }
        row.setContentDescription(title+(detail==null?"":" · "+detail.strip()));
        row.setSelected(selected);
        if(choose==null){row.setAlpha(.55f);row.setEnabled(false);}
        else row.setOnClickListener(v->{dismiss();choose.run();});
        box.addView(row,ui.params(-1,48));
        return row;
    }
    private void display(View anchor,LinearLayout box,boolean above,boolean expose){
        var frame=new Rect();anchor.getWindowVisibleDisplayFrame(frame);
        int[] loc=new int[2];anchor.getLocationOnScreen(loc);
        int w=Math.min(ui.dp(256),frame.width()-ui.dp(16)),gap=ui.dp(5);
        int top=loc[1]-frame.top-gap,bottom=frame.bottom-loc[1]-anchor.getHeight()-gap;
        box.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),0);
        int h=box.getMeasuredHeight();
        if((above?top:bottom)<h)above=top>bottom;
        h=Math.min(h,Math.max(ui.dp(54),above?top:bottom));
        var scroll=new ScrollView(a);scroll.addView(box);
        popup=new PopupWindow(scroll,w,h,true);
        popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popup.setOutsideTouchable(true);popup.setElevation(ui.dp(12));
        if(expose)a.controls.menu(popup);
        popup.showAsDropDown(anchor,0,above?-h-anchor.getHeight()-gap:gap,Gravity.START);
    }
    // Only report local readiness. Never unlock a key, fetch an account label or contact a provider.
    private String apiState(ApiVendor vendor){
        if(vendor.ready())return a.getString(R.string.ui_configured);
        return ApiKeyStorage.saved(a,vendor)?a.getString(R.string.ui_unlock):null;
    }
    private String planState(ChatGptAuth auth){
        if(!BuildConfig.CHATGPT_PLAN||!auth.signedIn()||auth.cleanupPending())return null;
        if(auth.locked())return a.getString(R.string.ui_unlock);
        return a.getString(auth.planGranted()?R.string.ui_signed_in:R.string.ui_reauthorize);
    }
    void providers(View anchor,ChatGptAuth auth,Consumer<ApiVendor> select,Runnable clearLocal,Runnable chooseLocal){
        var box=start(a.getString(R.string.ui_choose_built_in_ai));
        boolean openai=ApiVendor.selected==ApiVendor.OPENAI||!LocalProfile.active()&&BuildConfig.CHATGPT_PLAN&&ApiVendor.selected==null;
        String plan=planState(auth),api=apiState(ApiVendor.OPENAI);
        String detail=plan==null?"":"ChatGPT · "+plan;
        if(api!=null)detail+=(detail.isEmpty()?"":"\n")+"API · "+api;
        if(detail.isEmpty())detail=BuildConfig.CHATGPT_PLAN?"ChatGPT / API":"API Key";
        option(box,"OpenAI",detail,"ai",openai,()->openAi(anchor,auth,select,clearLocal));
        for(ApiVendor vendor:ApiVendor.values())if(vendor!=ApiVendor.OPENAI){
            String state=apiState(vendor);
            option(box,vendor.title,state==null?"API Key":"API · "+state,"model",ApiVendor.selected==vendor,()->select.accept(vendor));
        }
        if(BuildConfig.LOCAL_4B)option(box,a.getString(R.string.local_model_title),
            a.getString(R.string.local_model_detail),"model",LocalProfile.active(),chooseLocal);
        display(anchor,box,false,false);
    }
    private void openAi(View anchor,ChatGptAuth auth,Consumer<ApiVendor> select,Runnable clearLocal){
        var box=start(a.getString(R.string.ai_openai_access));
        String plan=planState(auth),api=apiState(ApiVendor.OPENAI);
        option(box,a.getString(R.string.ui_chatgpt_sign_in),
            plan!=null?plan:a.getString(BuildConfig.CHATGPT_PLAN?R.string.ui_plan:R.string.engine_unavailable),
            "ai",!LocalProfile.active()&&BuildConfig.CHATGPT_PLAN&&ApiVendor.selected==null,BuildConfig.CHATGPT_PLAN?()->select.accept(null):null);
        option(box,"API Key",api!=null?api:a.getString(R.string.ui_billed_separately),"model",ApiVendor.selected==ApiVendor.OPENAI,()->select.accept(ApiVendor.OPENAI));
        if(clearLocal!=null)option(box,a.getString(R.string.ui_clear_local_login),"ChatGPT","",false,clearLocal);
        display(anchor,box,false,false);
    }
    PopupWindow console(View anchor,boolean commands,Consumer<Boolean> choose){
        var box=start(a.getString(R.string.ui_console));
        option(box,a.getString(R.string.cli_output),null,"stack",!commands,()->choose.accept(false));
        option(box,a.getString(R.string.cli_title),null,"terminal",commands,()->choose.accept(true));
        display(anchor,box,false,false);
        return popup;
    }
    void external(View anchor,int active,Consumer<Integer> choose){
        var box=start(a.getString(R.string.ui_choose_external_ai));
        var choices=List.of("MCP","AppFunctions");
        for(int i=0;i<choices.size();i++){
            int index=i;
            option(box,choices.get(i),null,"",i==active,()->choose.accept(index));
        }
        display(anchor,box,false,true);
    }
    // Two lines keep both the full driver name and localized status visible on narrow screens.
    private void modeOption(LinearLayout box,String title,String detail,boolean selected,Runnable choose){
        var row=ui.box(true,0);
        row.setBackground(ui.touch(selected?SELECTED:0,11));
        ui.pad(row,11,7,10,7);
        var name=ui.label(title,15,selected?MINT:INK,true);
        name.setSingleLine(false);
        if(selected){
            var check=new StudioGlyph("check",MINT);
            check.setBounds(0,0,ui.dp(18),ui.dp(18));
            name.setCompoundDrawablesRelative(null,null,check,null);
        }
        row.addView(name,ui.params(-1,ui.wrap));
        var note=ui.label(detail.strip(),12,MUTED,false);
        note.setSingleLine(false);
        row.addView(note,ui.params(-1,ui.wrap));
        row.setContentDescription(title+" · "+detail.strip());
        row.setSelected(selected);
        if(choose==null){row.setAlpha(.65f);row.setEnabled(false);}
        else row.setOnClickListener(v->{dismiss();choose.run();});
        box.addView(row,ui.params(-1,ui.wrap));
    }
    static int engineNote(AgentDriver.Engine engine,int why){
        if(why!=0)return why;
        return switch(engine){
            case ADK -> R.string.engine_default;
            case DSH -> BuildConfig.DSH_STANDALONE?R.string.dsh_standalone_entry:R.string.dsh_entry;
            case ANTIGRAVITY -> R.string.agy_entry;
            case CODEX -> R.string.engine_codex_providers;
        };
    }
    void modes(View anchor,boolean chat,AgentDriver.Engine current,
               java.util.function.ToIntFunction<AgentDriver.Engine> issue,Runnable chooseChat,Consumer<AgentDriver.Engine> choose){
        var box=start(a.getString(R.string.ui_mode));
        modeOption(box,a.getString(R.string.ui_chat_mode),a.getString(R.string.ui_apply_manually),chat,chooseChat);
        for(var engine:AgentCompatibility.engines()){
            int why=issue.applyAsInt(engine);
            String status=a.getString(engineNote(engine,BuildConfig.DSH_STANDALONE?0:why));
            modeOption(box,"Agent · "+engine.title,status,!chat&&engine==current,why==0?()->choose.accept(engine):
                why==R.string.runtime_missing&&ComponentManager.enabled()?a.components::show:null);
            if(why!=0&&BuildConfig.DSH_STANDALONE){
                var row=box.getChildAt(box.getChildCount()-1);
                row.setTooltipText(a.getString(why));
                row.setStateDescription(a.getString(why));
            }
        }
        if(BuildConfig.CLI_RUNTIME&&!BuildConfig.DSH_STANDALONE)modeOption(box,"Agent · Antigravity",a.getString(R.string.agy_entry),
            current==AgentDriver.Engine.ANTIGRAVITY,()->choose.accept(AgentDriver.Engine.ANTIGRAVITY));
        display(anchor,box,true,true);
    }
    private LinearLayout sheet(String title){
        dismiss();
        sheet=new Dialog(a,android.R.style.Theme_Material_Dialog_NoActionBar);
        var box=ui.box(true,PANEL);
        box.setBackground(ui.round(PANEL,22));ui.pad(box,18,10,18,16);
        var grip=new View(a);grip.setBackground(ui.round(0xff53637b,3));
        var size=ui.params(40,4);size.gravity=Gravity.CENTER_HORIZONTAL;box.addView(grip,size);
        var top=ui.box(false,PANEL);box.addView(top,ui.params(-1,56));
        top.addView(ui.label(title,20,INK,true),ui.weight(true,1));
        var close=ui.action("×",MUTED,"",v->dismiss());close.setTextSize(23);
        close.setContentDescription(a.getString(R.string.ui_close));top.addView(close,ui.params(42,42));
        return box;
    }
    private void show(LinearLayout box){
        var scroll=new ScrollView(a);scroll.addView(box);
        sheet.setContentView(scroll);
        var win=sheet.getWindow();
        win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        win.setGravity(Gravity.BOTTOM);win.setDimAmount(.58f);
        win.setLayout(Math.min(ui.dp(480),ui.root.getWidth()-ui.dp(16)),ui.wrap);
        sheet.setCanceledOnTouchOutside(true);
        sheet.show();
    }
    private void done(LinearLayout box,Runnable commit){
        var ok=ui.action(a.getString(R.string.ui_done),0xff082c2a,"",v->{dismiss();commit.run();});
        ok.setFilterTouchesWhenObscured(true);
        ok.setBackground(ui.touch(MINT,13));ok.setTextSize(16);
        var size=ui.params(-1,46);size.topMargin=ui.dp(14);box.addView(ok,size);
        show(box);
    }
    private TextView info(String text){
        var sub=ui.label(text,13,MUTED,false);
        sub.setSingleLine(false);sub.setEllipsize(null);return sub;
    }
    void approval(Approval mode,String notice,Consumer<Approval> choose){
        var box=sheet(a.getString(R.string.ui_approval_mode));
        StudioUi.protectWindow(sheet,false);
        a.controls.protect(box);
        var group=new RadioGroup(a);
        group.setOrientation(LinearLayout.VERTICAL);box.addView(group,ui.params(-1,ui.wrap));
        for(var option:Approval.values()){
            var item=new RadioButton(a);item.setId(View.generateViewId());item.setTag(option);
            item.setText(option==Approval.MANUAL?R.string.ai_manual_approval:R.string.ai_auto_approval);
            item.setFilterTouchesWhenObscured(true);
            item.setContentDescription(option.title);
            item.setTextColor(INK);item.setTextSize(14);item.setLineSpacing(ui.dp(3),1);
            item.setButtonTintList(android.content.res.ColorStateList.valueOf(MINT));
            ui.pad(item,8,10,8,10);
            var params=new RadioGroup.LayoutParams(-1,-2);params.bottomMargin=ui.dp(7);group.addView(item,params);
        }
        var disclosure=info(notice+"\n"+OperatorPanel.scope(a,Approval.AUTO)+"\n"+a.getString(OperatorPanel.WARNING)+"\n"+a.getString(R.string.permission_scope));
        box.addView(disclosure);
        group.setOnCheckedChangeListener((g,id)->{
            disclosure.setVisibility(id!=View.NO_ID&&g.findViewById(id).getTag()==Approval.AUTO?View.VISIBLE:View.GONE);
            for(int i=0;i<g.getChildCount();i++){
                var item=g.getChildAt(i);
                boolean active=item.getId()==id;
                var fill=(GradientDrawable)ui.round(active?SELECTED:SURFACE,13);
                fill.setStroke(ui.dp(1),active?MINT:LINE);item.setBackground(fill);
            }
        });
        group.check(group.getChildAt(mode.ordinal()).getId());
        box.addView(info(a.getString(R.string.ui_applies_to_the_built_in_agent)));
        done(box,()->choose.accept((Approval)group.findViewById(group.getCheckedRadioButtonId()).getTag()));
    }

    // Provider-specific rows are supplied by the selected integration.
    void gpt(ChatGptAuth auth,AiHistory history,boolean working,
             Runnable manage,Runnable usage,Runnable switchToApi,Consumer<Boolean> saveHistory){
        var box=sheet("OpenAI · ChatGPT");
        String email=working?"":auth.label();
        StudioUi.protectWindow(sheet,!email.isEmpty());
        a.controls.protect(box);
        var card=ui.box(true,SURFACE);card.setBackground(ui.round(0xff222f42,14));
        ui.pad(card,12,4,12,4);box.addView(card,ui.params(-1,ui.wrap));
        String state=auth.locked()?a.getString(R.string.ui_locked):auth.signedIn()?a.getString(R.string.ui_signed_in):a.getString(R.string.ui_sign_in);
        if(!email.isEmpty())state=email;
        var account=ui.action(a.getString(R.string.ui_chatgpt_account),INK,"",v->{dismiss();manage.run();});
        account.setText(a.getString(R.string.ai_gpt_account,state));account.setTextSize(15);
        account.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        account.setSingleLine(false);account.setMinHeight(ui.dp(52));
        if(!working)card.addView(account,ui.params(-1,ui.wrap));
        String title=BuildConfig.PLAY?a.getString(R.string.ui_usage):a.getString(R.string.api_check_usage)+" ↗";
        var quota=ui.action(title,INK,"",v->{dismiss();usage.run();});
        if(!BuildConfig.PLAY)quota.setContentDescription(a.getString(R.string.ui_manage_usage));
        quota.setTextSize(15);quota.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        card.addView(quota,ui.params(-1,52));
        if(working){show(box);return;}
        var api=ui.action(a.getString(R.string.ai_use_api),LILAC,"",v->{dismiss();switchToApi.run();});
        api.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);api.setTextSize(15);
        card.addView(api,ui.params(-1,48));
        var remember=new Switch(a);
        remember.setText(a.getString(R.string.ui_remember_chats));remember.setTextColor(INK);remember.setTextSize(15);
        remember.setChecked(history.enabled());remember.setEnabled(!auth.locked());
        card.addView(remember,ui.params(-1,52));
        var sub=info(a.getString(R.string.ui_messages_and_interrupted_progress_are_encrypted));
        ui.pad(sub,3,13,3,0);box.addView(sub);
        done(box,()->{if(!auth.locked()&&history.enabled()!=remember.isChecked())saveHistory.accept(remember.isChecked());});
    }
}
