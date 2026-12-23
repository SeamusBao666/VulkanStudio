package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.res.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.util.Log;
import android.widget.*;
import android.text.*;
import android.text.style.ForegroundColorSpan;
import android.text.style.ImageSpan;
import java.util.*;

final class StudioUi {
    static final int BG=0xff0d111a,PANEL=0xff181f2c,INK=0xffedf3ff,MUTED=0xffa3b1c6,
        LINE=0xff2a3344,MINT=0xff70e5ca,LILAC=0xffadbdff,RED=0xffff9696;
    private static final int PHONE_BAR=42, PROJECT_ROW=38, PHONE_NAV=48;
    final StudioActivity a;
    enum Page { PROJECTS, SAMPLES, CODE, AI }
    private final FrameLayout pages,buffer;
    private Page page=Page.CODE;
    final FrameLayout root,viewport,canvas,workspace;
    final FileExplorer explorer;
    final LinearLayout main,bar,identity,body,monitor,pageColumn,info,tools,output,projectRow;
    final CodeEditor editor;
    final FileDiff diff;
    final TextView result,run,stop,bridge,indicator,device,exit,expand,console,heading,activeTab,title;
    final ScrollView terminal;
    final TextView runtimeFiles;
    final TextView consoleTab,stdin,code,undo,redo,collapse,idle,fullRun;
    final RunButton vr,fullVr;
    enum VrState { IDLE, ENTERING, ACTIVE, LEAVING }
    private VrState vrState=VrState.IDLE;
    private boolean compiling;
    final boolean xrAvailable,spatialAvailable;
    final TextView save;
    private final TextView fullStop,brand,rate,fullRate;
    boolean consolePage,collapsed;
    private boolean error;
    private String activeFile=Project.ENTRY;
    private final TextView changes;
    void showChanges(TaskChanges preview){
        String label=preview.label(activeFile);
        changes.setVisibility(label.isEmpty()||diff.active()?View.GONE:View.VISIBLE);
        changes.setText(pageColumn.getWidth()>=dp(440)?"AI "+label:"AI");
        changes.setContentDescription(a.getString(R.string.ui_review_ai_edits)+activeFile+" "+label);
        changes.setTooltipText(a.getString(R.string.ui_ai_snapshot)+label);
    }
    private final Runnable translateToolbar;
    private TextView splashTitle;
    boolean hasGraphics(){return graphics;}
    boolean wide,ime,full,graphics;
    final int wrap=ViewGroup.LayoutParams.WRAP_CONTENT, match=ViewGroup.LayoutParams.MATCH_PARENT;
    StudioUi(StudioActivity host){
        a=host;
        xrAvailable=XrRunActivity.available(a);
        spatialAvailable=SpatialContainerActivity.available(a);
        root=new FrameLayout(a);
        main=box(true,BG);
        root.addView(main,new FrameLayout.LayoutParams(match,match));
        main.setFocusableInTouchMode(true);
        main.requestFocus();

        bar=box(false,BG);
        pad(bar,11,0,5,0);
        main.addView(bar,params(match,PHONE_BAR));
        ImageView icon=new ImageView(a);
        icon.setImageResource(R.drawable.ic_studio);
        icon.setClipToOutline(true);
        icon.setBackground(round(PANEL,8));
        bar.addView(icon,params(30,30));
        brand=label("Vulkan Studio",18,INK,true);
        pad(brand,7,0,0,0);
        brand.setHorizontallyScrolling(false);
        brand.setAutoSizeTextTypeUniformWithConfiguration(dp(11),dp(19),1,android.util.TypedValue.COMPLEX_UNIT_PX);
        brand.setLetterSpacing(-.025f);
        identity=box(true,BG);
        identity.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(identity,weight(true,1));
        identity.addView(brand,weight(false,1));
        indicator=label("",11,MINT,true);
        pad(indicator,7,0,3,2);
        indicator.setVisibility(View.GONE);
        identity.addView(indicator,params(wrap,22));
        stop=action(a.getString(R.string.ui_stop),MUTED,"stop",v->a.stopButton());
        bar.addView(stop);
        run=new RunButton(a);run.setGravity(Gravity.CENTER);run.setOnClickListener(v->a.playback());run.setCompoundDrawablePadding(dp(2));
        run.setBackground(touch(MINT,10));
        run.setHorizontallyScrolling(false);
        run.setAutoSizeTextTypeUniformWithConfiguration(dp(10),dp(14),1,android.util.TypedValue.COMPLEX_UNIT_PX);
        bar.addView(run);
        vr=vrButton();
        bar.addView(vr);
        bridge=action(a.getString(R.string.ui_more_options),INK,"more",v->a.options());
        bar.addView(bridge);

        body=box(true,BG);
        main.addView(body,weight(false,1));
        monitor=box(true,BG);
        body.addView(monitor);
        projectRow=box(false,BG);
        pad(projectRow,14,0,8,0);
        monitor.addView(projectRow,params(match,PROJECT_ROW));
        title=label("",14,INK,true);
        title.setOnClickListener(v->a.projects());
        projectRow.addView(title,weight(true,1));
        heading=label("Vulkan",11,LILAC,true);
        pad(heading,6,0,5,0);
        projectRow.addView(heading,params(wrap,match));
        device=label("",11,MINT,false);
        pad(device,4,0,5,0);
        device.setSingleLine(false);device.setMaxLines(2);device.setGravity(Gravity.CENTER);
        projectRow.addView(device,params(wrap,match));
        rate=rateButton();
        projectRow.addView(rate,params(68,match));
        expand=action(a.getString(R.string.ui_full),MUTED,"",v->a.full(true));
        expand.setTextSize(12);
        projectRow.addView(expand,params(41,match));
        collapse=action(a.getString(R.string.ui_hide),LILAC,"",v->a.toggleViewport());
        collapse.setTextSize(12);
        projectRow.addView(collapse,params(44,match));

        viewport=new FrameLayout(a);
        viewport.setBackgroundColor(BG);
        monitor.addView(viewport,weight(false,1));
        canvas=new FrameLayout(a);
        canvas.setBackgroundColor(0xff101928);
        viewport.addView(canvas,new FrameLayout.LayoutParams(match,match));
        idle=label(a.getString(R.string.ui_viewport_idle),11,MUTED,false);
        pad(idle,9,0,9,0);
        idle.setBackground(round(0xc01b2535,7));
        FrameLayout.LayoutParams badge=new FrameLayout.LayoutParams(wrap,dp(26),Gravity.BOTTOM|Gravity.START);
        badge.setMargins(dp(12),0,0,dp(11));
        viewport.addView(idle,badge);
        info=box(false,0xff101622);
        pad(info,8,0,5,0);
        output=box(true,0xff101622);
        pad(output,6,0,4,0);
        output.setGravity(Gravity.CENTER_VERTICAL);
        result=label(a.getString(R.string.ui_ready),12,MUTED,false);
        output.addView(result,params(match,match));
        output.setTooltipText(a.getString(R.string.ui_view_diagnostics));
        output.setOnClickListener(v->a.inspect());
        info.addView(output,weight(true,1));
        runtimeFiles=action(a.getString(R.string.ui_file_i_o),MINT,"",v->a.runFiles.show());
        runtimeFiles.setTextSize(12);
        runtimeFiles.setContentDescription(a.getString(R.string.ui_file_i_o));
        info.addView(runtimeFiles,params(86,match));
        stdin=action(a.getString(R.string.ui_input),LILAC,"",v->a.input());
        stdin.setTextSize(12.5f);
        info.addView(stdin,params(56,match));
        TextView repair=action(a.getString(R.string.ui_ai_fix),LILAC,"",v->a.repair());
        info.addView(repair,params(70,match));
        TextView moreLog=action(a.getString(R.string.ui_clear_log),LILAC,"",v->{a.clearLog();a.hint(a.getString(R.string.ui_log_cleared));});
        moreLog.setTextSize(12);
        info.addView(moreLog,params(70,match));
        terminal=new ScrollView(a);
        terminal.setBackgroundColor(0xff0b1019);
        console=label("",13,INK,false);
        console.setSingleLine(false);
        console.setTextIsSelectable(true);
        console.setTypeface(Typeface.MONOSPACE);
        console.setLineSpacing(dp(4),1f);
        pad(console,15,11,14,13);
        console.setGravity(Gravity.TOP|Gravity.START);
        terminal.addView(console,new ScrollView.LayoutParams(match,wrap));

        workspace=new FrameLayout(a);
        pages=new FrameLayout(a);
        pages.setBackgroundColor(PANEL);
        // The task strip belongs to the lower/right pane. Showing it must not
        // resize the Vulkan swapchain when navigating away from chat.
        pageColumn=box(true,PANEL);
        body.addView(pageColumn);
        pageColumn.addView(pages,weight(false,1));
        pages.addView(workspace,new FrameLayout.LayoutParams(match,match));
        explorer=new FileExplorer(a,this);
        LinearLayout right=box(true,PANEL);
        workspace.addView(right,new FrameLayout.LayoutParams(match,match));
        workspace.addView(explorer.panel,new FrameLayout.LayoutParams(match,match));
        LinearLayout tabBar=box(false,PANEL);
        pad(tabBar,4,0,4,0);
        right.addView(tabBar,params(match,41));
        TextView files=toolbar(a.getString(R.string.ui_files),"project",LILAC,v->a.files());
        tabBar.addView(files,params(40,40));
        activeTab=action(Project.ENTRY,LILAC,"",v->cycleFileMode());
        activeTab.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        activeTab.setOnLongClickListener(v->{a.files();return true;});
        activeTab.setTypeface(Typeface.MONOSPACE);
        activeTab.setTextSize(12.5f);
        activeTab.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        pad(activeTab,8,0,7,0);
        activeTab.setCompoundDrawablePadding(dp(3));
        LinearLayout.LayoutParams activeSize=weight(true,1);
        activeSize.height=dp(32);
        tabBar.addView(activeTab,activeSize);
        changes=action("",MINT,"",v->a.operator.preview().show(a,this,activeFile));
        changes.setTextSize(11);changes.setMinWidth(dp(32));changes.setMaxWidth(dp(92));
        changes.setVisibility(View.GONE);changes.setBackground(touch(0xff203c40,7));
        pad(changes,5,0,5,0);
        var changesSize=params(wrap,32);
        changesSize.leftMargin=dp(4);
        tabBar.addView(changes,changesSize);
        TextView search=toolbar(a.getString(R.string.ui_search_file_or_project),"search",LILAC,v->a.findText());
        consoleTab=toolbar(a.getString(R.string.ui_console),"terminal",MUTED,v->a.openConsole());
        undo=toolbar(a.getString(R.string.ui_undo),"undo",MUTED,v->editHistory(false));
        redo=toolbar(a.getString(R.string.ui_redo),"redo",MUTED,v->editHistory(true));
        save=toolbar(a.getString(R.string.ui_save),"save",INK,v->a.save());
        for(TextView item:List.of(search,consoleTab,undo,redo,save))tabBar.addView(item,params(40,40));
        right.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            if(r-l==or-ol)return;
            if(a.operator!=null)showChanges(a.operator.preview());
            boolean compact=r-l<dp(325);
            runtimeFiles.setText(compact?a.getString(R.string.ui_file_io_compact):a.getString(R.string.ui_file_i_o));
            runtimeFiles.setLayoutParams(params(compact?60:86,match));
            output.setVisibility(compact?View.GONE:View.VISIBLE);
            moreLog.setText(compact?a.getString(R.string.ui_clear):a.getString(R.string.ui_clear_log));
            moreLog.setLayoutParams(params(compact?45:70,match));
            repair.setText(compact?"AI":a.getString(R.string.ui_ai_fix));
            repair.setLayoutParams(params(compact?40:70,match));
            stdin.setLayoutParams(params(compact?40:56,match));
            info.setGravity(Gravity.CENTER_VERTICAL|Gravity.END);
            int width=r-l<dp(330)?32:r-l<dp(380)?36:40;
            for(TextView item:List.of(files,search,consoleTab,undo,redo,save)){
                if(item.getLayoutParams().width==dp(width))continue;
                item.setLayoutParams(params(width,40));
                pad(item,(width-19)/2,0,0,0);
            }
        });
        buffer=new FrameLayout(a);
        right.addView(buffer,weight(false,1));
        editor=new CodeEditor(a);
        buffer.addView(editor,new FrameLayout.LayoutParams(match,match));
        diff=new FileDiff(this);
        buffer.addView(diff.root,new FrameLayout.LayoutParams(match,match));
        right.addView(info,params(match,39));
        right.addView(terminal,weight(false,1));

        tools=box(false,BG);
        pad(tools,5,0,5,0);
        nav(a.getString(R.string.nav_projects),"project",v->a.projects());
        nav(a.getString(R.string.nav_samples),"samples",v->a.samples());
        code=nav(a.getString(R.string.nav_code),"code",v->a.showCode());
        nav("AI","ai",v->a.ai());
        main.addView(tools,params(match,PHONE_NAV));
        showPage(Page.CODE,null);
        fullRun=new RunButton(a);fullRun.setTextColor(MINT);fullRun.setGravity(Gravity.CENTER);fullRun.setOnClickListener(v->a.playback());
        fullRun.setTextSize(12);
        fullRun.setBackground(touch(0xb0262b3a,12));
        fullRun.setVisibility(View.GONE);
        FrameLayout.LayoutParams fullBox=new FrameLayout.LayoutParams(dp(82),dp(36),Gravity.START|Gravity.TOP);
        fullBox.setMargins(dp(12),dp(9),0,0);
        root.addView(fullRun,fullBox);
        fullVr=vrButton();
        fullVr.setVisibility(View.GONE);
        var fullVrBox=new FrameLayout.LayoutParams(dp(54),dp(36),Gravity.START|Gravity.TOP);
        fullVrBox.setMargins(dp(101),dp(9),0,0);
        root.addView(fullVr,fullVrBox);
        fullStop=action(a.getString(R.string.ui_stop),RED,"stop",v->a.stopButton());
        fullStop.setBackground(touch(0xb0262b3a,10));
        FrameLayout.LayoutParams stopBox=new FrameLayout.LayoutParams(dp(43),dp(36),Gravity.START|Gravity.TOP);
        stopBox.setMargins(dp(101),dp(9),0,0);root.addView(fullStop,stopBox);
        fullStop.setVisibility(View.GONE);
        fullRate=rateButton();
        fullRate.setBackground(touch(0xb0262b3a,10));
        fullRate.setVisibility(View.GONE);
        FrameLayout.LayoutParams rateBox=new FrameLayout.LayoutParams(dp(70),dp(36),Gravity.START|Gravity.TOP);
        rateBox.setMargins(dp(151),dp(9),0,0);
        root.addView(fullRate,rateBox);
        vrState(VrState.IDLE);
        exit=action(a.getString(R.string.ui_exit_full_screen),INK,"",v->a.full(false));
        exit.setTextSize(12);
        exit.setBackground(touch(0xb0262b3a,12));
        exit.setVisibility(View.GONE);
        FrameLayout.LayoutParams x=new FrameLayout.LayoutParams(dp(82),dp(36),Gravity.END|Gravity.TOP);
        x.setMargins(0,dp(9),dp(12),0);
        root.addView(exit,x);
        translateToolbar=()->{
            int[] labels={R.string.ui_files,R.string.ui_search_file_or_project,R.string.ui_console,
                R.string.ui_undo,R.string.ui_redo,R.string.ui_save};
            int i=0;
            for(TextView item:List.of(files,search,consoleTab,undo,redo,save)){
                var label=a.getString(labels[i++]);
                item.setTooltipText(label);item.setContentDescription(label);
            }
            boolean compact=right.getWidth()<dp(325);
            runtimeFiles.setText(compact?R.string.ui_file_io_compact:R.string.ui_file_i_o);
            runtimeFiles.setContentDescription(a.getString(R.string.ui_file_i_o));
            repair.setText(compact?"AI":a.getString(R.string.ui_ai_fix));
            repair.setContentDescription(a.getString(R.string.ui_ai_fix));
            moreLog.setText(compact?R.string.ui_clear:R.string.ui_clear_log);
            moreLog.setContentDescription(a.getString(R.string.ui_clear_log));
            output.setTooltipText(a.getString(R.string.ui_view_diagnostics));
        };
        root.setOnApplyWindowInsetsListener((v,win)->{
            Insets sys=win.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime());
            boolean resized=main.getPaddingLeft()!=sys.left||main.getPaddingTop()!=sys.top||
                main.getPaddingRight()!=sys.right||main.getPaddingBottom()!=sys.bottom;
            main.setPadding(sys.left,sys.top,sys.right,sys.bottom);
            positionFullControls();
            fullRun.setTranslationY(sys.top);fullRun.setTranslationX(sys.left);
            fullVr.setTranslationY(sys.top);fullVr.setTranslationX(sys.left);
            exit.setTranslationY(sys.top);exit.setTranslationX(-sys.right);
            boolean now=win.isVisible(WindowInsets.Type.ime());
            if(ime!=now||resized){ime=now;layout();}
            return win;
        });
        root.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            positionFullControls();
            if(r-l!=or-ol||b-t!=ob-ot)root.post(this::layout);
        });
    }
    void languageChanged(Project project,boolean noInput,DeviceRunner runner){
        translateToolbar.run();
        int[] labels={R.string.nav_projects,R.string.nav_samples,R.string.nav_code};
        for(int i=0;i<labels.length;i++){
            TextView t=(TextView)tools.getChildAt(i);
            t.setContentDescription(a.getString(labels[i]));
            navLayout(t,tools.getOrientation()==LinearLayout.VERTICAL);
        }
        bridge.setContentDescription(a.getString(R.string.ui_more_options));
        for(TextView item:List.of(stop,fullStop))item.setContentDescription(a.getString(R.string.ui_stop));
        expand.setText(R.string.ui_full);expand.setContentDescription(expand.getText());
        exit.setText(R.string.ui_exit_full_screen);exit.setContentDescription(exit.getText());
        stdin.setText(noInput?R.string.ui_input:R.string.ui_input_present);stdin.setContentDescription(stdin.getText());
        editor.setContentDescription(a.getString(R.string.ui_edit)+activeFile);
        if(indicator.getVisibility()==View.VISIBLE)indicator.setText(R.string.ui_connected);
        int action=compiling?R.string.ui_building:!runner.running()?R.string.ui_run:
            runner.paused()?R.string.ui_resume:R.string.ui_pause;
        run.setText(action);run.setContentDescription(run.getText());
        fullRun.setText(action==R.string.ui_run?R.string.ui_run_full_screen:action);
        fullRun.setContentDescription(fullRun.getText());
        if(!runner.active()){
            idle.setText(project.vr()?R.string.ui_run_to_preview_use_a_headset:R.string.ui_tap_run_to_compile_on_this);
            if(idleStatus)showIdle(project);
        }
        showRate();updateFileMode();
    }
    private void positionFullControls(){
        int left=main.getPaddingLeft(), extra=dp(61);
        int available=root.getWidth()-left-main.getPaddingRight();
        boolean secondRow=available<dp(323)+extra;
        fullStop.setTranslationX(left+extra);
        fullStop.setTranslationY(main.getPaddingTop());
        fullRate.setTranslationX(left+(secondRow?dp(12)-dp(151):extra));
        fullRate.setTranslationY(main.getPaddingTop()+(secondRow?dp(43):0));
    }
    private RunButton vrButton(){
        var button=new RunButton(a);
        button.setGravity(Gravity.CENTER);
        button.setHorizontallyScrolling(false);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setTextSize(14);
        button.setOnClickListener(v->a.runVr());
        button.setVisibility(View.GONE);
        return button;
    }
    // A running program and an open VR window are independent states.
    void vrState(VrState state){
        vrState=state;
        vrMetric=NO_VR_RATE;
        showRate();
        // Keep the status outline, but don't redraw the editor for a
        // decorative animation while the headset and viewport are running.
        boolean animate=state==VrState.IDLE;
        ((RunButton)run).animateGlow(animate);
        ((RunButton)fullRun).animateGlow(animate);
        vr.animateGlow(animate);
        fullVr.animateGlow(animate);
        boolean active=state==VrState.ACTIVE;
        boolean pending=state==VrState.ENTERING||state==VrState.LEAVING;
        int action=switch(state){
            case IDLE -> R.string.xr_action;
            case ENTERING -> R.string.xr_cancel;
            case ACTIVE -> R.string.xr_leave;
            case LEAVING -> R.string.xr_leaving;
        };
        for(RunButton button:List.of(vr,fullVr)){
            button.setSelected(active);
            button.setText(active?"● VR":pending?"VR…":"VR");
            button.setTextColor(active?Color.WHITE:pending?LILAC:0xffbcc8da);
            GradientDrawable fill=(GradientDrawable)round(active?0xff6341c1:0xff1b2332,10);
            fill.setStroke(dp(1),active?0xffb9a7ff:0xff39455b);
            button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x55b3acff),fill,round(Color.WHITE,10)));
            button.setGlow(active?0xffd2baff:0);
            button.setContentDescription(a.getString(action));
            button.setTooltipText(a.getString(action));
            button.setStateDescription(a.getString(switch(state){
                case IDLE -> R.string.xr_off;
                case ENTERING -> R.string.xr_entering;
                case ACTIVE -> R.string.xr_on;
                case LEAVING -> R.string.xr_leaving;
            }));
        }
        updateVrEnabled();
    }
    private void updateVrEnabled(){
        boolean enabled=(!compiling||vrState!=VrState.IDLE)&&vrState!=VrState.LEAVING;
        for(RunButton button:List.of(vr,fullVr)){
            button.setEnabled(enabled);
            button.setAlpha(enabled?1f:.55f);
        }
    }
    TextView toolbar(String label,String icon,int color,View.OnClickListener click){
        TextView t=action(label,color,"",click);
        t.setText("");t.setTooltipText(label);
        Glyph glyph=new Glyph(icon,color);
        glyph.setBounds(0,0,dp(19),dp(19));
        t.setCompoundDrawables(glyph,null,null,null);pad(t,10,0,0,0);
        return t;
    }
    private TextView nav(String label,String icon,View.OnClickListener click){
        int color=icon.equals("code")?MINT:INK;
        TextView t=action(label,color,"",click);
        t.setTag(new Glyph(icon,color));
        navLayout(t,false);
        t.addOnLayoutChangeListener((v,l,top,r,b,ol,ot,or,ob)->{
            int inset=tools.getOrientation()==LinearLayout.VERTICAL?Math.max(0,(b-top-dp(42))/2):0;
            if(v.getPaddingTop()!=inset)v.setPadding(0,inset,0,inset);
        });
        tools.addView(t,weight(true,1));
        return t;
    }
    private void navLayout(TextView tab,boolean rail){
        Glyph glyph=(Glyph)tab.getTag();
        int size=dp(rail?21:19);
        glyph.setBounds(0,0,size,size);
        tab.setCompoundDrawables(null,rail?glyph:null,null,null);
        tab.setCompoundDrawablePadding(rail?dp(2):0);
        tab.setPadding(0,0,0,0);
        tab.setTextSize(rail?11.5f:13);
        tab.setHorizontallyScrolling(false);
        tab.setAutoSizeTextTypeUniformWithConfiguration(9,rail?11:13,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        CharSequence label=tab.getContentDescription();
        if(rail)tab.setText(label);
        else{
            var text=new SpannableString("\uFFFC\u2002"+label);
            text.setSpan(new ImageSpan(glyph,ImageSpan.ALIGN_CENTER),0,1,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            tab.setText(text);
        }
    }
    boolean onPage(Page id){return page==id;}
    Page currentPage(){return page;}
    void showPage(Page id,View pane){
        if(id!=Page.CODE)explorer.close();
        if(pages.getChildCount()>1)pages.removeViewAt(1);
        page=id;
        // All tabs share the same monitor, including its surface and collapse state.
        workspace.setVisibility(id==Page.CODE?View.VISIBLE:View.GONE);
        if(pane!=null)pages.addView(pane,new FrameLayout.LayoutParams(match,match));
        if(a.operator!=null)a.operator.pageChanged();
        for(int i=0;i<tools.getChildCount();i++){
            TextView item=(TextView)tools.getChildAt(i);
            boolean active=i==id.ordinal();
            int tint=active?MINT:MUTED;
            item.setSelected(active);
            item.setTextColor(tint);
            Glyph icon=(Glyph)item.getTag();
            icon.ink.setColor(tint);icon.invalidateSelf();
            item.setBackground(touch(active?0xff14292c:BG,12));
        }
    }
    private TextView rateButton(){
        TextView button=action("",LILAC,"",v->a.rates());
        button.setSingleLine(false);
        button.setMaxLines(2);
        button.setIncludeFontPadding(false);
        button.setAutoSizeTextTypeUniformWithConfiguration(8,12,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        return button;
    }
    static final String NO_VR_RATE="VR — FPS";
    private String vrMetric=NO_VR_RATE;
    void showVrMetric(String value){
        if(value.equals(vrMetric))return;
        vrMetric=value;
        showRate();
    }
    void showRate(){
        int fps=a.ratePreference();
        String text=fps==0?a.getString(R.string.ui_auto):fps+" FPS ▾";
        String description=fps==0?a.getString(R.string.ui_match_display_refresh_rate):a.getString(R.string.ui_target_frame_rate)+fps+" FPS";
        if(vrState==VrState.ACTIVE){
            text+="\n"+vrMetric;
            description+="，"+(NO_VR_RATE.equals(vrMetric)?a.getString(R.string.ui_vr_frame_data_unavailable):vrMetric);
        }
        if(text.contentEquals(rate.getText()))return;
        for(TextView control:List.of(rate,fullRate)){
            control.setText(text);
            control.setContentDescription(description);
        }
    }
    void setCollapsed(boolean on){
        if(on==collapsed)return;
        collapsed=on;
        layout();
    }
    // Move only the navigation and toolbar. The editor and the running SurfaceView
    // must remain attached through rotations, resizes and fullscreen transitions.
    private void navigation(boolean rail){
        if(rail!=(tools.getParent()==body)){
            ((ViewGroup)tools.getParent()).removeView(tools);
            tools.setOrientation(rail?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
            for(int i=0;i<tools.getChildCount();i++){
                var tab=(TextView)tools.getChildAt(i);
                navLayout(tab,rail);
                tab.setLayoutParams(weight(!rail,1));
            }
            if(rail)body.addView(tools,0,params(58,match));
            else main.addView(tools,params(match,PHONE_NAV));
        }
        if(!rail)tools.setLayoutParams(params(match,PHONE_NAV));
        tools.setVisibility(full||(ime&&wide)?View.GONE:View.VISIBLE);
    }
    void layout(){
        // Insets may arrive after the configuration change but before root has
        // its new bounds. Do not switch back to portrait for that traversal.
        var bounds=a.getWindowManager().getCurrentWindowMetrics().getBounds();
        layout(bounds.width(),bounds.height());
    }
    private void layoutPlayback(int width,boolean split){
        // Widths in dp. Only share the title bar with the project when there is room.
        int base=46+38+65+6+46+36; // padding, logo and minimum control widths
        int titleWidth=126,projectWidth=split?380:0;
        boolean showBrand=!split||width>=base+projectWidth+titleWidth;
        brand.setVisibility(showBrand?View.VISIBLE:View.GONE);
        identity.setLayoutParams(split?params(showBrand?titleWidth:wrap,match):weight(true,1));
        int extra=Math.max(0,width-base-projectWidth-(showBrand?titleWidth:0));
        if(split)extra=extra*2/3; // Leave space for longer project names.
        int icons=Math.min(10,extra/8);
        int playExtra=Math.min(64,extra*2/5);
        int vrExtra=Math.min(50,extra*3/10);
        int space=extra-2*icons-playExtra-vrExtra;
        int gap=space/4;
        var stopBox=params(38+icons,42);
        stopBox.setMarginStart(dp(gap));
        stop.setLayoutParams(stopBox);
        stop.setPadding((stopBox.width-dp(20))/2,0,0,0);
        var playBox=params(65+playExtra,36);
        playBox.setMarginStart(dp(gap));
        run.setLayoutParams(playBox);
        // TextView anchors its compound drawable to the leading padding.
        pad(run,6+playExtra/2,0,4+playExtra/2,0);
        var vrBox=params(46+vrExtra,36);
        vrBox.setMarginStart(dp(6+space-3*gap));
        vr.setLayoutParams(vrBox);
        var moreBox=params(36+icons,42);
        moreBox.setMarginStart(dp(gap));
        bridge.setLayoutParams(moreBox);
        bridge.setPadding((moreBox.width-dp(20))/2,0,0,0);
    }
    void layout(int windowWidth,int windowHeight){
        // The resizable 2D window may have a different aspect from the physical display.
        var config=a.getResources().getConfiguration();
        wide=windowHeight>0?windowWidth>windowHeight:config.orientation==Configuration.ORIENTATION_LANDSCAPE;
        boolean hide=collapsed&&!full;
        int usable=windowWidth-main.getPaddingLeft()-main.getPaddingRight();
        int width=usable>0?Math.round(usable/a.getResources().getDisplayMetrics().density):config.screenWidthDp;
        boolean split=wide&&width>=560;
        layoutPlayback(width,split);
        navigation(split);
        body.setOrientation(split?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        if(split&&projectRow.getParent()==monitor){
            monitor.removeView(projectRow);
            bar.addView(projectRow,bar.indexOfChild(identity)+1,weight(true,1));
        }else if(!split&&projectRow.getParent()==bar){
            bar.removeView(projectRow);
            monitor.addView(projectRow,0,params(match,PROJECT_ROW));
        }
        bar.setLayoutParams(params(match,wide?44:PHONE_BAR));
        bar.setVisibility(full||(wide&&ime)?View.GONE:View.VISIBLE);
        ((FrameLayout.LayoutParams)idle.getLayoutParams()).bottomMargin=dp(wide&&ime?2:11);
        projectRow.setVisibility(full?View.GONE:View.VISIBLE);
        int room=width-(split?62:0);
        heading.setVisibility(!graphics||room>=(split?660:500)?View.VISIBLE:View.GONE);
        rate.setVisibility(graphics?View.VISIBLE:View.GONE);
        fullRate.setVisibility(full&&graphics?View.VISIBLE:View.GONE);
        fullRun.setVisibility(full&&graphics?View.VISIBLE:View.GONE);
        vr.setVisibility(View.VISIBLE);
        fullVr.setVisibility(full&&graphics?View.VISIBLE:View.GONE);
        if(full)positionFullControls();
        fullStop.setVisibility(full&&stop.isEnabled()?View.VISIBLE:View.GONE);
        exit.setVisibility(full?View.VISIBLE:View.GONE);
        pageColumn.setVisibility(full?View.GONE:View.VISIBLE);
        expand.setVisibility(hasGraphics()&&!hide?View.VISIBLE:View.GONE);
        collapse.setText(hide?a.getString(R.string.ui_show):a.getString(R.string.ui_hide));
        collapse.setContentDescription(hide?a.getString(R.string.ui_show_viewport):a.getString(R.string.ui_hide_viewport));
        viewport.setVisibility(hide?View.GONE:View.VISIBLE);
        stdin.setVisibility(hasGraphics()?View.GONE:View.VISIBLE);
        collapse.setVisibility(graphics?View.VISIBLE:View.GONE);
        device.setMaxWidth(dp(split&&graphics?Math.max(42,Math.min(103,room-465)):103));
        code.setStateDescription(consolePage||diff.active()?a.getString(R.string.ui_back_to_code):a.getString(R.string.ui_edit_code));
        if(split){
            int available=width-(ime?0:58);
            float left=Math.min(ime?.32f:.41f,1-336f/available);
            monitor.setLayoutParams(hide?params(0,match):weight(true,full?1:left));
            pageColumn.setLayoutParams(weight(true,hide?1:1-left));
        }else{
            float amount=full?1f:ime?.26f:wide?.35f:portraitFraction(usable,windowHeight);
            monitor.setLayoutParams(hide?params(match,PROJECT_ROW):weight(false,amount));
            pageColumn.setLayoutParams(weight(false,hide?1:1-amount));
        }
        explorer.resize();
    }
    private float portraitFraction(int width,int height){
        int space=height-main.getPaddingTop()-main.getPaddingBottom()-dp(PHONE_BAR)-dp(PHONE_NAV);
        int saved=dp(54)-dp(PHONE_BAR);
        if(width<=0||space<=saved)return .415f;
        // Spend only the freed toolbar space on approaching 16:9. Neither pane loses height.
        // Give the 10 dp reclaimed from the former stacked tabs to the workspace.
        float baseline=(space-saved-(dp(58)-dp(PHONE_NAV)))*.415f;
        float target=dp(PROJECT_ROW)+width*9f/16;
        return Math.max(baseline,Math.min(target,baseline+saved))/space;
    }
    void showProject(Project p,int preview){
        explorer.bind(p);
        graphics=p.graphics();
        canvas.removeAllViews();
        splashTitle=null;
        if(graphics&&preview!=0){
            ImageView shot=new ImageView(a);
            shot.setImageResource(preview);
            shot.setContentDescription(p.name+a.getString(R.string.ui_preview));
            shot.setBackgroundColor(0xff080c1b);
            shot.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
                // Fill ordinary viewports, keeping the orbits intact in very wide or tall windows.
                float aspect=(float)(r-l)/Math.max(1,b-t);
                shot.setScaleType(aspect>=.98f&&aspect<=2.35f?
                    ImageView.ScaleType.CENTER_CROP:ImageView.ScaleType.FIT_CENTER);
            });
            canvas.addView(shot,new FrameLayout.LayoutParams(match,match));
        }else if(graphics){
            LinearLayout splash=box(true,0);
            splash.setGravity(Gravity.CENTER);
            ImageView thumbnail=new ImageView(a);
            thumbnail.setImageResource(R.drawable.ic_studio);
            int stages=0,images=0,clips=0;
            for(String path:p.files.keySet()){
                if(Project.document(path))continue;
                if(Project.imageFile(path)){
                    if(images++==0){
                        String value=p.files.get(path);
                        try{thumbnail.setImageBitmap(ProjectStorage.thumbnail(value,ProjectStorage.bounds(path,value),dp(128)));}
                        catch(java.io.IOException ignored){/* Keep app icon. */}
                    }
                }else if(Project.audioFile(path))clips++;
                else if(path.matches(".*[.](vert|frag|comp)"))stages++;
            }
            thumbnail.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumbnail.setBackground(round(PANEL,11));thumbnail.setClipToOutline(true);
            splash.addView(thumbnail,params(59,59));
            Space gap=new Space(a);
            splash.addView(gap,params(1,10));
            TextView name=splashTitle=label(p.name,17,INK,true);name.setGravity(Gravity.CENTER);
            splash.addView(name,params(match,28));
            TextView desc=label("C++17   ·   "+a.getResources().getQuantityString(R.plurals.file_count,p.files.size(),p.files.size())+
                (stages>0?"   ·   "+stages+a.getString(R.string.ui_shaders):"")+(images>0?"   ·   "+images+a.getString(R.string.ui_textures):"")+
                (clips>0?"   ·   "+clips+a.getString(R.string.ui_audio_clips):""),12,MUTED,false);
            desc.setGravity(Gravity.CENTER);
            splash.addView(desc,params(match,25));
            splash.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
                boolean compact=b-t<dp(155);
                gap.setVisibility(compact?View.GONE:View.VISIBLE);
                name.setVisibility(compact?View.GONE:View.VISIBLE);
                desc.setVisibility(compact?View.GONE:View.VISIBLE);
                thumbnail.setVisibility(b-t<dp(60)?View.GONE:View.VISIBLE);
                if(b-t!=ob-ot)v.post(v::requestLayout);
            });
            canvas.addView(splash,new FrameLayout.LayoutParams(match,match));
        }
        canvas.setVisibility(graphics?View.VISIBLE:View.GONE);
        error=false;
        idle.setVisibility(graphics?View.VISIBLE:View.GONE);
        idle.setText(p.vr()?a.getString(R.string.ui_run_to_preview_use_a_headset):a.getString(R.string.ui_tap_run_to_compile_on_this));
        heading.setText(p.spatial()?"Spatial":p.xr()?"OpenXR":p.onDevice()?"C++17":a.getString(R.string.ui_legacy_source));
        device.setTextColor(MINT);device.setText("");
        console.setText("");
        collapsed=!graphics;
        setConsolePage(false);
        layout();busy(false);
    }
    void labelProject(Project p,boolean dirty){
        String label=StudioActivity.mark(p.name,dirty);
        title.setText(label+"  ▾");
        if(splashTitle!=null)splashTitle.setText(label);
        activeTab.setText(a.fileLabel(activeFile,false));
        activeTab.setContentDescription(a.fileLabel(activeFile,true));
    }
    void highlight(Project p,String active,boolean dirty){
        activeFile=active;
        labelProject(p,dirty);
        explorer.highlight(active);
        editor.setContentDescription(a.getString(R.string.ui_edit)+active);
        setConsolePage(false);
    }
    private void cycleFileMode(){
        if(consolePage||diff.active()&&diff.split){setConsolePage(false);return;}
        if(diff.active()){diff.stack();updateFileMode();return;}
        a.hideKeyboard();
        a.showFileDiff(false);
    }
    void setConsolePage(boolean show){
        if(diff.active())diff.close();
        consolePage=show;
        buffer.setVisibility(show?View.GONE:View.VISIBLE);
        info.setVisibility(show?View.VISIBLE:View.GONE);
        terminal.setVisibility(show?View.VISIBLE:View.GONE);
        updateFileMode();
        updateConsoleTab();
        if(show)terminal.post(()->terminal.scrollTo(0,console.getHeight()));
    }
    void updateFileMode(){
        boolean compare=diff.active(),editing=!consolePage&&!compare;
        editor.setVisibility(compare?View.INVISIBLE:View.VISIBLE);
        code.setStateDescription(editing?a.getString(R.string.ui_edit_code):a.getString(R.string.ui_back_to_code));
        for(TextView item:List.of(undo,redo)){
            item.setEnabled(editing);
            item.setAlpha(editing?1:.35f);
        }
        if(a.operator!=null)showChanges(a.operator.preview());
        int tint=consolePage?MUTED:compare?MINT:LILAC;
        String action=editing?a.getString(R.string.ui_show_unsaved_changes_inline):compare&&!diff.split?a.getString(R.string.ui_stacked_diff):a.getString(R.string.ui_back_to_editor);
        activeTab.setSelected(!consolePage);
        activeTab.setTextColor(tint);
        activeTab.setBackground(touch(consolePage?Color.TRANSPARENT:compare?0xff193839:0xff202b40,6));
        activeTab.setStateDescription(action);
        activeTab.setTooltipText(activeFile+" · "+action);
        var icon=new Glyph(editing?"diff":compare&&!diff.split?"stack":"code",tint);
        icon.setBounds(0,0,dp(15),dp(15));
        activeTab.setCompoundDrawables(null,null,icon,null);
    }
    private void updateConsoleTab(){
        consoleTab.setSelected(consolePage);
        int tint=error?RED:consolePage?MINT:MUTED;
        Glyph terminalIcon=(Glyph)consoleTab.getCompoundDrawables()[0];
        terminalIcon.ink.setColor(tint);terminalIcon.invalidateSelf();
        consoleTab.setBackground(touch(consolePage?0xff153332:Color.TRANSPARENT,7));
        consoleTab.setStateDescription(error?a.getString(R.string.ui_view_errors):null);
    }
    boolean hasError(){return error&&console.length()>0;}
    void consoleClear(){
        console.setText("");
        terminal.scrollTo(0,0);
        if(error){
            report(a.getString(R.string.ui_log_cleared),"",MUTED);
            device.setText(a.getString(R.string.ui_finished));device.setTextColor(MUTED);
            if(graphics)idle.setText(a.getString(R.string.ui_tap_run_to_recompile));
        }
    }
    void note(String s,int color){note(s,color,"S");}
    void note(String s,int color,String source){
        if(s==null||s.isBlank())return;
        appendConsole(s.endsWith("\n")?s:s+"\n",color,source,color==RED?Log.ERROR:Log.INFO);
    }
    void programOutput(String text,boolean stderr){
        appendConsole(text,stderr?RED:INK,stderr?"E":"O",stderr?Log.WARN:Log.INFO);
    }
    private void appendConsole(String text,int color,String source,int priority){
        // Android truncates long entries. Leave room for the prefix and UTF-8.
        // Bound the number of writes even when a program prints thousands of newlines.
        String prefix="["+source+"] ";
        for(int start=0;start<text.length();){
            int end=Math.min(text.length(),start+640);
            if(end<text.length()&&Character.isHighSurrogate(text.charAt(end-1)))end--;
            String part=text.substring(start,end);
            if(part.endsWith("\n"))part=part.substring(0,part.length()-1);
            if(!part.isEmpty())Log.println(priority,"VS",prefix+part.replace("\n","\n"+prefix));
            start=end;
        }
        SpannableString line=new SpannableString(text);
        line.setSpan(new ForegroundColorSpan(color),0,text.length(),0);
        boolean end=!terminal.canScrollVertically(1);
        if(console.length()+line.length()>40000){
            CharSequence t=console.getText();
            console.setText(t.subSequence(Math.max(0,t.length()-20000),t.length()));
        }
        boolean first=console.length()==0;
        console.append(line);
        if(first)a.logStarted();
        if(end)terminal.post(()->terminal.scrollTo(0,console.getHeight()));
    }
    private void outline(int glow){
        ((RunButton)run).setGlow(glow);((RunButton)fullRun).setGlow(glow);
        int tint=glow==0?0xff0e2a26:glow;
        run.setBackground(touch(glow==0?MINT:glow==MINT?0xff143f3c:0xff2c3051,10));
        run.setTextColor(tint);
        Glyph icon=new Glyph(glow==MINT?"pause":"run",tint);
        icon.setBounds(0,0,dp(15),dp(15));
        run.setCompoundDrawables(icon,null,null,null);
        run.setStateDescription(null);
        run.setContentDescription(run.getText());
        fullRun.setContentDescription(fullRun.getText());
    }
    void playing(){
        compiling=false;
        updateVrEnabled();
        fullRun.setEnabled(true);fullRun.setText(a.getString(R.string.ui_pause));
        run.setText(a.getString(R.string.ui_pause));run.setEnabled(true);
        run.setTextSize(13.5f);
        root.setKeepScreenOn(true);
        outline(MINT);
        stop.setEnabled(true);stop.setAlpha(1);
    }
    void paused(boolean waiting){
        root.setKeepScreenOn(false);
        run.setText(a.getString(R.string.ui_resume));fullRun.setText(a.getString(R.string.ui_resume));
        outline(0);
        run.setStateDescription(waiting?a.getString(R.string.ui_pausing):a.getString(R.string.ui_paused));
        if(waiting)report(a.getString(R.string.ui_pausing),a.getString(R.string.ui_waiting_for_control_to_return_to),LILAC);
    }
    void busy(boolean on){
        compiling=on;
        updateVrEnabled();
        fullRun.setText(on?a.getString(R.string.ui_building):a.getString(R.string.ui_run_full_screen));
        fullRun.setEnabled(!on);
        run.setText(on?a.getString(R.string.ui_building):a.getString(R.string.ui_run));
        run.setTextSize(on?12:13.5f);run.setEnabled(!on);
        root.setKeepScreenOn(false);
        outline(on?LILAC:0);
        stop.setEnabled(on);stop.setAlpha(on?1f:.45f);
        fullStop.setVisibility(full&&on?View.VISIBLE:View.GONE);
    }
    void showIdle(Project project){
        device.setText(R.string.ui_idle);
        report(a.getString(R.string.ui_local_build),a.getString(project.spatial()?R.string.ui_run_to_start_spatial:
            project.vr()?R.string.ui_tap_run_then_vr:project.graphics()?R.string.ui_run_to_start_vulkan:R.string.ui_run_to_start_main),MINT);
        idleStatus=true;
    }
    private boolean idleStatus;
    void report(String status,String message,int color) {
        idleStatus=false;
        if(error!=(color==RED)){
            error=color==RED;
            updateConsoleTab();
        }
        result.setTextColor(color);
        output.setContentDescription(status+" "+message);
        result.setText(status+(color==RED||!hasGraphics()||message.isEmpty()?"":"   "+message));
        if(color==RED)note(status+"  "+message,RED);
    }
    private void editHistory(boolean forward){
        if(!editor.onTextContextMenuItem(forward?android.R.id.redo:android.R.id.undo))
            a.hint(forward?a.getString(R.string.ui_nothing_to_redo):a.getString(R.string.ui_nothing_to_undo));
    }
    void debug(boolean on){indicator.setVisibility(on?View.VISIBLE:View.GONE);indicator.setText(on?a.getString(R.string.ui_connected):"");bridge.setBackground(touch(on?0xff265043:BG,11));}
    int dp(int n) { return Math.round(n*a.getResources().getDisplayMetrics().density); }
    // Keep the field and its actions together above a landscape keyboard.
    AlertDialog.Builder editDialog(String title,EditText field,View content,String help){
        field.setImeOptions(field.getImeOptions()|EditorInfo.IME_FLAG_NO_EXTRACT_UI|EditorInfo.IME_FLAG_NO_FULLSCREEN);
        LinearLayout header=box(true,0);
        var name=label(title,17,INK,true);
        name.setAccessibilityHeading(true);
        header.addView(name,params(match,38));
        var note=label(help,13,MUTED,false);
        note.setSingleLine(false);note.setEllipsize(null);
        pad(note,0,0,0,6);
        header.addView(note,params(match,wrap));
        var form=new LinearLayout(a){
            private final Rect visible=new Rect();
            @Override protected void onMeasure(int w,int h){
                int height=MeasureSpec.getMode(h)==MeasureSpec.UNSPECIFIED?Integer.MAX_VALUE:MeasureSpec.getSize(h);
                // Floating dialogs can be measured against the whole display while the IME is open.
                getWindowVisibleDisplayFrame(visible);
                if(visible.height()>0)height=Math.min(height,Math.max(dp(42),visible.height()-dp(72)));
                boolean side=MeasureSpec.getSize(w)>=dp(500);
                setOrientation(side?HORIZONTAL:VERTICAL);
                header.getLayoutParams().width=side?dp(176):match;
                header.setVisibility(!side&&height<dp(105)?GONE:VISIBLE);
                note.setVisibility(help.isEmpty()||height<dp(168)?GONE:VISIBLE);
                pad(this,18,height<dp(105)?0:10,18,0);
                super.onMeasure(w,MeasureSpec.makeMeasureSpec(height,MeasureSpec.AT_MOST));
            }
        };
        pad(header,0,0,10,0);
        form.addView(header,params(match,wrap));
        form.addView(content,params(match,wrap));
        return new AlertDialog.Builder(a).setView(form);
    }
    void showEditor(AlertDialog dialog){
        a.controls.register(dialog,StudioControls.NORMAL);
        showPrivateEditor(dialog);
    }
    void showPrivateEditor(AlertDialog dialog){
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dialog.show();
        fitDialog(dialog,620);
    }
    // Custom alert widths must follow the hosting window even when it rotates while open.
    void fitDialog(AlertDialog dialog,int maxWidth){
        Window window=dialog.getWindow();
        Runnable resize=()->{
            int available=root.getWidth()-main.getPaddingLeft()-main.getPaddingRight()-dp(24);
            if(available>0)window.setLayout(Math.min(dp(maxWidth),available),wrap);
        };
        View.OnLayoutChangeListener listener=(v,l,t,r,b,ol,ot,or,ob)->resize.run();
        root.addOnLayoutChangeListener(listener);
        window.getDecorView().addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
            public void onViewAttachedToWindow(View v){}
            public void onViewDetachedFromWindow(View v){root.removeOnLayoutChangeListener(listener);}
        });
        resize.run();
    }
    void pad(View v,int l,int t,int r,int b){v.setPadding(dp(l),dp(t),dp(r),dp(b));}
    LinearLayout.LayoutParams params(int w,int h) {
        return new LinearLayout.LayoutParams(w<0?w:dp(w),h<0?h:dp(h));
    }
    LinearLayout.LayoutParams weight(boolean horizontal,float value) {
        return new LinearLayout.LayoutParams(horizontal?0:match,horizontal?match:0,value);
    }
    LinearLayout box(boolean column,int color) {
        LinearLayout b=new LinearLayout(a);
        b.setOrientation(column?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
        b.setGravity(column?Gravity.START:Gravity.CENTER_VERTICAL);
        b.setBackgroundColor(color);
        return b;
    }
    EditText librarySearch(int hint){
        EditText filter=new EditText(a);
        filter.setSingleLine();
        filter.setHint(hint);
        filter.setTextSize(13.5f);
        filter.setBackground(round(BG,9));
        filter.setTextColor(INK);
        filter.setHintTextColor(MUTED);
        filter.setImeOptions(EditorInfo.IME_ACTION_SEARCH|EditorInfo.IME_FLAG_NO_EXTRACT_UI|EditorInfo.IME_FLAG_NO_FULLSCREEN);
        filter.setOnEditorActionListener((v,id,event)->{a.hideKeyboard();return true;});
        pad(filter,11,0,8,0);
        return filter;
    }
    TextView label(String text,float size,int color,boolean bold) {
        TextView t=new TextView(a);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setText(text);
        t.setSingleLine(true);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setEllipsize(TextUtils.TruncateAt.END);
        if(bold)t.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        return t;
    }
    Drawable round(int color,int r) {
        GradientDrawable d=new GradientDrawable();
        d.setCornerRadius(dp(r));
        d.setColor(color);
        return d;
    }
    Drawable touch(int color,int r) {
        return new RippleDrawable(ColorStateList.valueOf(0x558d84bf),round(color,r),round(Color.WHITE,r));
    }
    TextView action(String name,int color,String type,View.OnClickListener click) {
        boolean only=type.equals("stop")||type.equals("more")||type.equals("undo");
        TextView t=label(only?"":name,13.5f,color,true);
        t.setGravity(Gravity.CENTER);
        t.setContentDescription(name);
        t.setBackground(touch(Color.TRANSPARENT,9));
        if(!type.isEmpty()) {
            Glyph icon=new Glyph(type,color);
            int s=dp(only?20:17);
            icon.setBounds(0,0,s,s);
            if(type.equals("save")||type.equals("share")){
                // Center the icon and label together, including in wide project and export buttons.
                var label=new SpannableString("\uFFFC\u2009"+name);
                label.setSpan(new ImageSpan(icon,ImageSpan.ALIGN_CENTER),0,1,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                t.setText(label);
            }else{
                t.setCompoundDrawables(icon,null,null,null);
                if(only) {
                    int w=type.equals("stop")?43:type.equals("more")?36:38;
                    t.setPadding((dp(w)-s)/2,0,0,0);
                } else {
                    t.setCompoundDrawablePadding(dp(4));
                    pad(t,type.equals("run")?10:6,0,2,0);
                }
            }
        }
        t.setOnClickListener(click);
        return t;
    }
    static final class Glyph extends Drawable {
        final String type;
        final Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG);
        Glyph(String type,int color) {this.type=type; ink.setColor(color);}
        public int getIntrinsicWidth(){return 24;}
        public int getIntrinsicHeight(){return 24;}
        public void draw(Canvas c) {
            c.save();
            c.translate(getBounds().left,getBounds().top);
            c.scale(getBounds().width()/24f,getBounds().height()/24f);
            ink.setStyle(Paint.Style.FILL);
            ink.setStrokeJoin(Paint.Join.ROUND);
            ink.setStrokeCap(Paint.Cap.ROUND);
            ink.setStrokeWidth(2);
            Path p=new Path();
            ink.setStyle(Paint.Style.STROKE);
            ink.setStrokeWidth(1.8f);
            switch(type) {
                case "left","right","down" -> {
                    if(type.equals("left"))c.rotate(180,12,12);
                    if(type.equals("down"))c.rotate(90,12,12);
                    p.moveTo(9,6);p.lineTo(15,12);p.lineTo(9,18);c.drawPath(p,ink);
                }
                case "diff" -> {
                    c.drawLine(6,7,18,7,ink);c.drawLine(12,2,12,12,ink);
                    c.drawLine(6,19,18,19,ink);
                }
                case "stack" -> {
                    c.drawRoundRect(3,3,21,10,2,2,ink);
                    c.drawRoundRect(3,14,21,21,2,2,ink);
                }
                case "gear" -> {
                    for(int i=0;i<24;i++){
                        double angle=i*Math.PI/12;
                        float r=(i%3==0)?8:10;
                        float x=12+r*(float)Math.cos(angle),y=12+r*(float)Math.sin(angle);
                        if(i==0)p.moveTo(x,y);else p.lineTo(x,y);
                    }
                    p.close();c.drawPath(p,ink);c.drawCircle(12,12,3.3f,ink);
                }
                case "speaker","muted" -> {
                    p.moveTo(3,9);p.lineTo(7,9);p.lineTo(12,5);p.lineTo(12,19);
                    p.lineTo(7,15);p.lineTo(3,15);p.close();c.drawPath(p,ink);
                    if(type.equals("speaker")){
                        c.drawArc(9,7,18,17,-48,96,false,ink);
                        c.drawArc(5,3,22,21,-48,96,false,ink);
                    }else{
                        c.drawLine(16,10,21,15,ink);c.drawLine(16,15,21,10,ink);
                    }
                }
                case "mic" -> {
                    c.drawRoundRect(9,2,15,15,3,3,ink);c.drawArc(5,5,19,19,0,180,false,ink);
                    c.drawLine(12,19,12,22,ink);
                }
                case "history" -> {
                    c.drawArc(3,3,21,21,200,299,false,ink);
                    p.moveTo(3,4);p.lineTo(3,10);p.lineTo(9,10);
                    p.moveTo(12,7);p.lineTo(12,12);p.lineTo(15,14);c.drawPath(p,ink);
                }
                case "compose" -> {
                    p.moveTo(12,4);p.lineTo(4,4);p.lineTo(4,20);p.lineTo(20,20);p.lineTo(20,12);
                    p.moveTo(10,14);p.lineTo(11,10);p.lineTo(19,2);p.lineTo(22,5);p.lineTo(14,13);p.close();c.drawPath(p,ink);
                }
                case "send" -> {
                    ink.setStrokeWidth(2.3f);
                    p.moveTo(12,20);p.lineTo(12,4);p.moveTo(5,11);p.lineTo(12,4);p.lineTo(19,11);c.drawPath(p,ink);
                }
                case "check" -> {
                    p.moveTo(4,12);p.lineTo(9,17);p.lineTo(20,6);c.drawPath(p,ink);
                }
                case "shield" -> {
                    p.moveTo(12,2);p.lineTo(21,5);p.lineTo(21,10);p.quadTo(21,18,12,22);
                    p.quadTo(3,18,3,10);p.lineTo(3,5);p.close();
                    p.moveTo(8,12);p.lineTo(11,15);p.lineTo(16,9);c.drawPath(p,ink);
                }
                case "plus" -> {c.drawLine(5,12,19,12,ink);c.drawLine(12,5,12,19,ink);}
                case "pic" -> {
                    c.drawRoundRect(3,4,21,20,2,2,ink);c.drawCircle(8,9,1.5f,ink);
                    p.moveTo(4,18);p.lineTo(10,13);p.lineTo(13,16);p.lineTo(17,11);p.lineTo(21,16);c.drawPath(p,ink);
                }
                case "audio" -> {
                    p.moveTo(8,17);p.lineTo(8,6);p.lineTo(20,3);p.lineTo(20,14);c.drawPath(p,ink);
                    ink.setStyle(Paint.Style.FILL);c.drawOval(2,15,9,21,ink);c.drawOval(14,12,21,18,ink);
                }
                case "model" -> {
                    p.moveTo(12,2);p.lineTo(21,7);p.lineTo(21,17);p.lineTo(12,22);p.lineTo(3,17);p.lineTo(3,7);p.close();
                    p.moveTo(3,7);p.lineTo(12,12);p.lineTo(21,7);p.moveTo(12,12);p.lineTo(12,22);c.drawPath(p,ink);
                }
                case "project" -> {
                    p.moveTo(4,5);p.lineTo(9,5);p.lineTo(11.5f,7.5f);p.lineTo(20,7.5f);
                    p.quadTo(22,7.5f,22,10);p.lineTo(22,18);p.quadTo(22,20,20,20);
                    p.lineTo(4,20);p.quadTo(2,20,2,18);p.lineTo(2,7);p.quadTo(2,5,4,5);
                    c.drawPath(p,ink);
                }
                case "samples" -> {
                    for(int x=3;x<=14;x+=11)for(int y=3;y<=14;y+=11)
                        c.drawRoundRect(x,y,x+7,y+7,1.6f,1.6f,ink);
                }
                case "code" -> {
                    p.moveTo(7,7);p.lineTo(2,12);p.lineTo(7,17);
                    p.moveTo(17,7);p.lineTo(22,12);p.lineTo(17,17);
                    p.moveTo(14,4);p.lineTo(10,20);c.drawPath(p,ink);
                }
                case "ai" -> {
                    p.moveTo(10,4);p.quadTo(11,12,18,13);p.quadTo(11,14,10,22);
                    p.quadTo(9,14,2,13);p.quadTo(9,12,10,4);c.drawPath(p,ink);
                    c.drawLine(19,2,19,8,ink);c.drawLine(16,5,22,5,ink);
                }
                case "share" -> {
                    c.drawCircle(5,12,3,ink);c.drawCircle(18,5,3,ink);c.drawCircle(18,19,3,ink);
                    c.drawLine(7.7f,10.6f,15.3f,6.4f,ink);c.drawLine(7.7f,13.4f,15.3f,17.6f,ink);
                }
                case "run" -> {ink.setStyle(Paint.Style.FILL);p.moveTo(5,3);p.lineTo(21,12);p.lineTo(5,21);p.close();c.drawPath(p,ink);}
                case "pause" -> {
                    ink.setStyle(Paint.Style.FILL);
                    c.drawRoundRect(5,4,10,20,1,1,ink);c.drawRoundRect(14,4,19,20,1,1,ink);
                }
                case "stop" -> {ink.setStyle(Paint.Style.FILL);c.drawRoundRect(5,5,19,19,3,3,ink);}
                case "more" -> {ink.setStyle(Paint.Style.FILL);for(int i=5;i<21;i+=7)c.drawCircle(12,i,1.9f,ink);}
                case "search" -> {
                    c.drawCircle(10,10,6.5f,ink);
                    c.drawLine(15,15,21,21,ink);
                }
                case "terminal" -> {
                    c.drawRoundRect(2,4,22,20,2.5f,2.5f,ink);
                    p.moveTo(6,9);p.lineTo(9,12);p.lineTo(6,15);c.drawPath(p,ink);
                    c.drawLine(12,15,17,15,ink);
                }
                case "undo","redo" -> {
                    if(type.equals("redo"))c.scale(-1,1,12,12);
                    ink.setStyle(Paint.Style.STROKE);
                    p.moveTo(8,4);p.lineTo(3,9);p.lineTo(8,14);
                    p.moveTo(4,9);p.lineTo(14,9);p.cubicTo(23,9,23,20,15,20);p.lineTo(10,20);
                    c.drawPath(p,ink);
                }
                case "save" -> {
                    ink.setStyle(Paint.Style.STROKE);
                    p.moveTo(4,3);p.lineTo(16,3);p.lineTo(21,8);p.lineTo(21,21);p.lineTo(3,21);p.lineTo(3,3);p.close();
                    p.moveTo(8,4);p.lineTo(8,9);p.lineTo(16,9);p.lineTo(16,4);
                    p.moveTo(8,21);p.lineTo(8,14);p.lineTo(16,14);p.lineTo(16,21);
                    c.drawPath(p,ink);
                }
            }
            c.restore();
        }
        public void setAlpha(int alpha){ink.setAlpha(alpha);}
        public void setColorFilter(ColorFilter filter){ink.setColorFilter(filter);}
        public int getOpacity(){return PixelFormat.TRANSLUCENT;}
    }
}
