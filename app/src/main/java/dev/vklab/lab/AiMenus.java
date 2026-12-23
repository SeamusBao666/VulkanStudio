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
    private android.app.AlertDialog limitsDialog;
    AiMenus(StudioActivity a,StudioUi ui){this.a=a;this.ui=ui;}
    void dismiss(){
        if(limitsDialog!=null){limitsDialog.dismiss();limitsDialog=null;}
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
    private void option(LinearLayout box,String title,String detail,String icon,boolean selected,Runnable choose){
        var row=ui.box(false,0);
        row.setBackground(ui.touch(selected?SELECTED:0,11));
        ui.pad(row,11,6,10,6);
        var name=ui.action(title,selected?MINT:INK,icon,null);
        name.setClickable(false);name.setFocusable(false);name.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        name.setTextSize(15);
        row.addView(name,ui.weight(true,1));
        if(detail!=null)row.addView(ui.label(detail,12,MUTED,false));
        if(selected){
            var iconView=new ImageView(a);
            iconView.setImageDrawable(new Glyph("check",MINT));row.addView(iconView,ui.params(20,20));
        }
        row.setContentDescription(title+(detail==null?"":" · "+detail.strip()));
        row.setSelected(selected);
        if(choose==null){row.setAlpha(.55f);row.setEnabled(false);}
        else row.setOnClickListener(v->{dismiss();choose.run();});
        box.addView(row,ui.params(-1,48));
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
    void providers(View anchor,Consumer<ApiVendor> select){
        var box=start("选择内置 AI");
        option(box,"GPT","ChatGPT 登录","ai",ApiVendor.selected==null,()->select.accept(null));
        for(ApiVendor vendor:ApiVendor.values())
            option(box,vendor.title,vendor.ready()?"已配置":"API Key","model",ApiVendor.selected==vendor,()->select.accept(vendor));
        display(anchor,box,false,false);
    }
    void external(View anchor,int active,Consumer<Integer> choose){
        var box=start("选择外置 AI");
        var choices=List.of("MCP","AppFunctions");
        for(int i=0;i<choices.size();i++){
            int index=i;
            option(box,choices.get(i),null,"",i==active,()->choose.accept(index));
        }
        display(anchor,box,false,true);
    }
    void mode(View anchor,boolean chat,Consumer<Boolean> choose){
        var box=start("选择模式");
        option(box,"Agent","可修改和运行  ","ai",!chat,()->choose.accept(false));
        option(box,"对话","手动应用回复  ","",chat,()->choose.accept(true));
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
        close.setContentDescription("关闭");top.addView(close,ui.params(42,42));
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
        var ok=ui.action("完成",0xff082c2a,"",v->{dismiss();commit.run();});
        ok.setBackground(ui.touch(MINT,13));ok.setTextSize(16);
        var size=ui.params(-1,46);size.topMargin=ui.dp(14);box.addView(ok,size);
        show(box);
    }
    private TextView info(String text){
        var sub=ui.label(text,13,MUTED,false);
        sub.setSingleLine(false);sub.setEllipsize(null);return sub;
    }
    void approval(Approval mode,Consumer<Approval> choose){
        var box=sheet("权限审批");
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
        group.setOnCheckedChangeListener((g,id)->{
            for(int i=0;i<g.getChildCount();i++){
                var item=g.getChildAt(i);
                boolean active=item.getId()==id;
                var fill=(GradientDrawable)ui.round(active?SELECTED:SURFACE,13);
                fill.setStroke(ui.dp(1),active?MINT:LINE);item.setBackground(fill);
            }
        });
        group.check(group.getChildAt(mode.ordinal()).getId());
        box.addView(info("内置 Agent、MCP 和 AppFunctions 共用。分享导入和对话仍由你应用。只有你能更改审批，切换会停止当前操作。配对、授权和系统权限需本人确认。"));
        done(box,()->choose.accept((Approval)group.findViewById(group.getCheckedRadioButtonId()).getTag()));
    }

    void editLimits(){
        if(!a.foreground()||limitsDialog!=null)return;
        a.hideKeyboard();
        var current=new AgentLimits(a);
        var choices=new java.util.EnumMap<AgentLimits.Option,Integer>(AgentLimits.Option.class);
        var rows=new java.util.EnumMap<AgentLimits.Option,TextView>(AgentLimits.Option.class);
        var scroll=new ScrollView(a);
        var box=ui.box(true,0);
        ui.pad(box,20,8,16,0);scroll.addView(box);
        box.addView(info(a.getString(R.string.ai_limits_note)));
        Runnable refresh=()->{
            rows.forEach((option,row)->{
                String label=option.label+"　"+option.display(choices.get(option));
                row.setText(a.getString(R.string.ai_limits_option,label));row.setContentDescription(label);
            });
            a.controls.clear();
        };
        var presets=ui.box(false,0);
        box.addView(presets,ui.params(-1,46));
        presets.addView(ui.action(a.getString(R.string.ai_limits_unlimited),LILAC,"",v->{
            choices.replaceAll((option,value)->0);refresh.run();
        }),ui.weight(true,1));
        presets.addView(ui.action(a.getString(R.string.ai_limits_restore),MINT,"",v->{
            choices.replaceAll((option,value)->option.initial);refresh.run();
        }),ui.weight(true,1));
        box.addView(ui.label(a.getString(R.string.ai_limits_shared),15,MINT,true),ui.params(-1,34));
        box.addView(info(a.getString(R.string.ai_limits_steps)));
        for(var option:AgentLimits.Option.values()){
            if(option==AgentLimits.Option.CHARS)
                box.addView(ui.label(a.getString(R.string.ai_limits_internal),15,MINT,true),ui.params(-1,34));
            choices.put(option,current.get(option));
            var row=ui.action(option.label,INK,"",v->a.controlMenu(option.label,List.of(option.labels()),index->{
                choices.put(option,option.value(index));
                refresh.run();
            }));
            row.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
            row.setTextSize(15);
            rows.put(option,row);box.addView(row,ui.params(-1,48));
        }
        refresh.run();
        var dialog=StudioControls.dialog(a,StudioControls.NORMAL).setTitle(a.getString(R.string.ai_general_title)).setView(scroll)
            .setNegativeButton("取消",null)
            .setPositiveButton(a.getString(R.string.ai_limits_save),(d,i)->{
                if(!a.foreground()||limitsDialog!=d)return;
                AgentLimits.save(a,choices);
                a.hint(a.getString(R.string.ai_limits_saved));
            }).create();
        limitsDialog=dialog;
        dialog.setOnDismissListener(d->{if(limitsDialog==d)limitsDialog=null;});
        dialog.show();
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
    }

    // Provider-specific rows are supplied by the selected integration.
    void gpt(ChatGptAuth auth,AiHistory history,Runnable manage,Runnable usage,Consumer<Boolean> saveHistory){
        var box=sheet("GPT 设置");
        var card=ui.box(true,SURFACE);card.setBackground(ui.round(0xff222f42,14));
        ui.pad(card,12,4,12,4);box.addView(card,ui.params(-1,ui.wrap));
        String state=auth.locked()?"已锁定":auth.signedIn()?"已登录":"登录";
        var account=ui.action("ChatGPT 账号",INK,"",v->{dismiss();manage.run();});
        account.setText(a.getString(R.string.ai_gpt_account,state));account.setTextSize(15);
        account.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        card.addView(account,ui.params(-1,52));
        var quota=ui.action("用量与额度   ↗",INK,"",v->{dismiss();usage.run();});
        quota.setTextSize(15);quota.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        card.addView(quota,ui.params(-1,52));
        var remember=new Switch(a);
        remember.setText("记住对话");remember.setTextColor(INK);remember.setTextSize(15);
        remember.setChecked(history.enabled());remember.setEnabled(!auth.locked());
        card.addView(remember,ui.params(-1,52));
        var sub=info("问答和中断进度加密保存在本机。关闭后不再自动附带历史，已保存的记录仍会保留。");
        ui.pad(sub,3,13,3,0);box.addView(sub);
        done(box,()->{if(!auth.locked()&&history.enabled()!=remember.isChecked())saveHistory.accept(remember.isChecked());});
    }
}
