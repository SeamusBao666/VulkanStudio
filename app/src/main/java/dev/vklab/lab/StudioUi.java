package dev.vklab.lab;

import android.content.res.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.*;
import android.widget.*;
import android.text.*;
import android.text.style.ForegroundColorSpan;
import java.util.*;

final class StudioUi {
    static final int BG=0xff0d111a,PANEL=0xff181f2c,INK=0xffedf3ff,MUTED=0xffa3b1c6,
        LINE=0xff2a3344,MINT=0xff70e5ca,LILAC=0xffadbdff,RED=0xffff9696;
    final StudioActivity a;
    final FrameLayout root,viewport,canvas;
    final LinearLayout main,bar,body,monitor,workspace,info,tools,output,tabRow,projectRow;
    final CodeEditor editor;
    final TextView result,run,stop,bridge,indicator,device,exit,expand,console,heading,kind,title;
    final ScrollView terminal;
    final TextView consoleTab,stdin,code,undo,collapse,idle,fullRun;
    final Space tabSpace;
    boolean consolePage,collapsed;
    private boolean error;
    private String activeFile=Project.ENTRY;
    boolean hasGraphics(){return graphics;}
    final HorizontalScrollView strip;
    final Map<String,TextView> tabs=new HashMap<>();
    boolean wide,ime,full,graphics;
    final int wrap=ViewGroup.LayoutParams.WRAP_CONTENT, match=ViewGroup.LayoutParams.MATCH_PARENT;
    StudioUi(StudioActivity host){
        a=host;
        root=new FrameLayout(a);
        main=box(true,BG);
        root.addView(main,new FrameLayout.LayoutParams(match,match));
        main.setFocusableInTouchMode(true);
        main.requestFocus();

        bar=box(false,BG);
        pad(bar,13,0,10,0);
        main.addView(bar,params(match,54));
        ImageView icon=new ImageView(a);
        icon.setImageResource(R.drawable.ic_studio);
        icon.setClipToOutline(true);
        icon.setBackground(round(PANEL,8));
        bar.addView(icon,params(30,30));
        TextView brand=label("Vulkan Studio",18,INK,true);
        pad(brand,9,0,0,0);
        brand.setLetterSpacing(-.025f);
        bar.addView(brand,weight(true,1));
        indicator=label("",11,MINT,true);
        bar.addView(indicator,params(wrap,match));
        stop=action("停止",MUTED,"stop",v->a.stopButton());
        bar.addView(stop,params(43,42));
        run=action("运行",0xff0e2a26,"run",v->a.runCurrent());
        run.setBackground(touch(MINT,10));
        bar.addView(run,params(82,36));
        bridge=action("工作区工具",INK,"more",v->a.options());
        bar.addView(bridge,params(36,42));

        body=box(true,BG);
        main.addView(body,weight(false,1));
        monitor=box(true,BG);
        body.addView(monitor);
        projectRow=box(false,BG);
        pad(projectRow,14,0,8,0);
        monitor.addView(projectRow,params(match,38));
        title=label("",14,INK,true);
        title.setOnClickListener(v->a.projects());
        projectRow.addView(title,weight(true,1));
        heading=label("Vulkan",11,LILAC,true);
        pad(heading,6,0,5,0);
        projectRow.addView(heading,params(wrap,match));
        device=label("",11,MINT,false);
        pad(device,4,0,5,0);
        projectRow.addView(device,params(wrap,match));
        expand=action("全屏",MUTED,"",v->a.full(true));
        expand.setTextSize(12);
        projectRow.addView(expand,params(41,match));
        collapse=action("收起",LILAC,"",v->a.toggleViewport());
        collapse.setTextSize(12);
        projectRow.addView(collapse,params(44,match));

        viewport=new FrameLayout(a);
        viewport.setBackgroundColor(BG);
        monitor.addView(viewport,weight(false,1));
        canvas=new FrameLayout(a);
        canvas.setBackgroundColor(0xff101928);
        viewport.addView(canvas,new FrameLayout.LayoutParams(match,match));
        idle=label("视窗待机",11,MUTED,false);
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
        result=label("就绪",12,MUTED,false);
        output.addView(result,params(match,match));
        output.setOnClickListener(v->a.inspect());
        info.addView(output,weight(true,1));
        stdin=action("输入",LILAC,"",v->a.input());
        stdin.setTextSize(12.5f);
        info.addView(stdin,params(56,match));
        info.addView(action("AI 排错",LILAC,"",v->a.repair()),params(70,match));
        TextView moreLog=action("清空",MUTED,"",v->a.clearLog());
        moreLog.setTextSize(12);
        info.addView(moreLog,params(45,match));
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

        workspace=box(true,PANEL);
        body.addView(workspace);
        LinearLayout tabBar=box(false,PANEL);
        workspace.addView(tabBar,params(match,41));
        strip=new HorizontalScrollView(a);
        strip.setHorizontalScrollBarEnabled(false);
        tabRow=box(false,PANEL);
        pad(tabRow,6,0,5,0);
        strip.addView(tabRow,new HorizontalScrollView.LayoutParams(wrap,match));
        tabBar.addView(strip,weight(true,1));
        consoleTab=action("控制台",MUTED,"",v->a.openConsole());
        consoleTab.setTextSize(12.5f);
        tabBar.addView(consoleTab,params(64,32));
        tabSpace=new Space(a);
        tabBar.addView(tabSpace,weight(true,1));
        kind=action("文件",LILAC,"",v->a.files());
        kind.setTextSize(12.5f);
        pad(kind,9,0,9,0);
        tabBar.addView(kind,params(48,match));
        undo=action("撤销",MUTED,"undo",v->editorUndo());
        tabBar.addView(undo,params(38,40));
        tabBar.addView(action("保存",INK,"save",v->a.save()),params(66,40));
        editor=new CodeEditor(a);
        workspace.addView(editor,weight(false,1));
        workspace.addView(info,params(match,39));
        workspace.addView(terminal,weight(false,1));

        tools=box(false,BG);
        pad(tools,5,3,5,3);
        nav("工程","project",v->a.projects());
        nav("示例","samples",v->a.samples());
        code=nav("代码","code",v->a.showCode());
        nav("AI","ai",v->a.ai());
        main.addView(tools,params(match,58));
        fullRun=action("全屏运行",MINT,"",v->a.runCurrent());
        fullRun.setTextSize(12);
        fullRun.setBackground(touch(0xb0262b3a,12));
        fullRun.setVisibility(View.GONE);
        FrameLayout.LayoutParams fullBox=new FrameLayout.LayoutParams(dp(82),dp(36),Gravity.START|Gravity.TOP);
        fullBox.setMargins(dp(12),dp(9),0,0);
        root.addView(fullRun,fullBox);
        exit=action("退出全屏",INK,"",v->a.full(false));
        exit.setTextSize(12);
        exit.setBackground(touch(0xb0262b3a,12));
        exit.setVisibility(View.GONE);
        FrameLayout.LayoutParams x=new FrameLayout.LayoutParams(dp(82),dp(36),Gravity.END|Gravity.TOP);
        x.setMargins(0,dp(9),dp(12),0);
        root.addView(exit,x);
        root.setOnApplyWindowInsetsListener((v,win)->{
            Insets sys=win.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime());
            main.setPadding(sys.left,sys.top,sys.right,sys.bottom);
            fullRun.setTranslationY(sys.top);fullRun.setTranslationX(sys.left);
            exit.setTranslationY(sys.top);exit.setTranslationX(-sys.right);
            boolean now=win.isVisible(WindowInsets.Type.ime());
            if(ime!=now){ime=now;layout();}
            return win;
        });
    }
    private TextView nav(String label,String icon,View.OnClickListener click){
        int color=icon.equals("code")?MINT:INK;
        TextView t=action(label,color,"",click);
        t.setTextSize(11.5f);
        Glyph glyph=new Glyph(icon,color);
        glyph.setBounds(0,0,dp(21),dp(21));
        t.setCompoundDrawables(null,glyph,null,null);
        t.setCompoundDrawablePadding(dp(2));
        tools.addView(t,weight(true,1));
        return t;
    }
    void setCollapsed(boolean on){
        if(on==collapsed)return;
        collapsed=on;
        layout();
    }
    void layout(){
        wide=a.getResources().getConfiguration().orientation==Configuration.ORIENTATION_LANDSCAPE;
        boolean hide=collapsed&&!full;
        boolean sideBySide=wide&&!hide;
        body.setOrientation(sideBySide?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        bar.setVisibility(full?View.GONE:View.VISIBLE);
        projectRow.setVisibility(full?View.GONE:View.VISIBLE);
        fullRun.setVisibility(full&&graphics?View.VISIBLE:View.GONE);
        exit.setVisibility(full?View.VISIBLE:View.GONE);
        tools.setVisibility(full||(ime&&wide)?View.GONE:View.VISIBLE);
        workspace.setVisibility(full?View.GONE:View.VISIBLE);
        expand.setVisibility(hasGraphics()&&!hide?View.VISIBLE:View.GONE);
        collapse.setText(hide?"展开":"收起");
        collapse.setContentDescription(hide?"展开视窗":"收起视窗");
        viewport.setVisibility(hide?View.GONE:View.VISIBLE);
        stdin.setVisibility(hasGraphics()?View.GONE:View.VISIBLE);
        collapse.setVisibility(graphics?View.VISIBLE:View.GONE);
        device.setMaxWidth(dp(103));
        code.setSelected(true);
        code.setStateDescription(consolePage?"返回代码":"编辑代码");
        float amount=full?1f:sideBySide?.46f:ime?.29f:.415f;
        monitor.setLayoutParams(hide?params(match,38):weight(sideBySide,amount));
        workspace.setLayoutParams(weight(sideBySide,hide?1:1-amount));
        sizeTabs();
    }
    void showProject(Project p){
        graphics=p.graphics();
        canvas.removeAllViews();
        if(graphics){
            LinearLayout splash=box(true,0);
            splash.setGravity(Gravity.CENTER);
            ImageView thumbnail=new ImageView(a);
            thumbnail.setImageResource(R.drawable.ic_studio);
            int stages=0,images=0;
            for(String path:p.files.keySet()){
                if(Project.imageFile(path)){
                    if(images++==0){
                        byte[] b=android.util.Base64.decode(p.files.get(path),android.util.Base64.DEFAULT);
                        thumbnail.setImageBitmap(BitmapFactory.decodeByteArray(b,0,b.length));
                    }
                }else if(path.matches(".*[.](vert|frag|comp)"))stages++;
            }
            thumbnail.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumbnail.setBackground(round(PANEL,11));thumbnail.setClipToOutline(true);
            splash.addView(thumbnail,params(59,59));
            splash.addView(new Space(a),params(1,10));
            TextView name=label(p.name,17,INK,true);name.setGravity(Gravity.CENTER);
            splash.addView(name,params(match,28));
            TextView desc=label("C++17   ·   "+p.files.size()+" 个文件"+
                (stages>0?"   ·   "+stages+" 个着色器":"")+(images>0?"   ·   "+images+" 张贴图":""),12,MUTED,false);
            desc.setGravity(Gravity.CENTER);
            splash.addView(desc,params(match,25));
            canvas.addView(splash,new FrameLayout.LayoutParams(match,match));
        }
        canvas.setVisibility(graphics?View.VISIBLE:View.GONE);
        error=false;
        stdin.setText("输入");
        idle.setVisibility(graphics?View.VISIBLE:View.GONE);
        idle.setText("点运行  ·  本机离线编译");
        kind.setVisibility(View.VISIBLE);
        heading.setText(p.onDevice()?"C++17":"旧版源码");
        device.setTextColor(MINT);device.setText("");
        console.setText("");
        collapsed=!graphics;
        tabRow.removeAllViews();tabs.clear();
        for(String s:p.files.keySet()){
            TextView t=action(s,MUTED,"",v->a.select(s));
            t.setOnLongClickListener(v->{a.fileOptions(s);return true;});
            t.setTypeface(Typeface.MONOSPACE);
            t.setTextSize(12.3f);
            pad(t,12,0,12,0);
            tabs.put(s,t);
            tabRow.addView(t,params(wrap,32));
        }
        setConsolePage(false);
        layout();busy(false);
    }
    private void sizeTabs(){
        boolean singleTab=tabs.size()==1;
        strip.setLayoutParams(singleTab?params(101,match):weight(true,1));
        tabSpace.setVisibility(singleTab?View.VISIBLE:View.GONE);
    }
    void labelProject(Project p,boolean dirty){title.setText(p.name+(dirty?"  •":"  ▾"));}
    void highlight(Project p,String active,boolean dirty){
        labelProject(p,dirty);
        activeFile=active;
        editor.setContentDescription("编辑 "+active);
        setConsolePage(false);
    }
    void setConsolePage(boolean show){
        consolePage=show;
        code.setStateDescription(show?"返回代码":"编辑代码");
        editor.setVisibility(show?View.GONE:View.VISIBLE);
        info.setVisibility(show?View.VISIBLE:View.GONE);
        terminal.setVisibility(show?View.VISIBLE:View.GONE);
        undo.setEnabled(!show);
        undo.setAlpha(show?.35f:1);
        updateConsoleTab();
        tabs.forEach((name,t)->{
            boolean selected=!show&&name.equals(activeFile);
            t.setSelected(selected);
            t.setTextColor(selected?LILAC:MUTED);
            t.setBackground(touch(selected?0xff293350:Color.TRANSPARENT,7));
            if(selected)strip.post(()->strip.smoothScrollTo(Math.max(0,t.getLeft()-dp(15)),0));
        });
        if(show)terminal.post(()->terminal.scrollTo(0,console.getHeight()));
    }
    private void updateConsoleTab(){
        consoleTab.setSelected(consolePage);
        consoleTab.setTextColor(error?RED:consolePage?MINT:MUTED);
        consoleTab.setBackground(touch(consolePage?0xff153332:Color.TRANSPARENT,7));
        consoleTab.setStateDescription(error?"有错误，查看诊断":null);
    }
    boolean hasError(){return error&&console.length()>0;}
    void consoleClear(){console.setText("");}
    void note(String s,int color){
        if(s==null||s.isBlank())return;
        String text=s.endsWith("\n")?s:s+"\n";
        streamText(text,color);
    }
    void streamText(String text,int color){
        SpannableString line=new SpannableString(text);
        line.setSpan(new ForegroundColorSpan(color),0,text.length(),0);
        boolean end=!terminal.canScrollVertically(1);
        if(console.length()+line.length()>40000){
            CharSequence t=console.getText();
            console.setText(t.subSequence(Math.max(0,t.length()-20000),t.length()));
        }
        console.append(line);
        if(end)terminal.post(()->terminal.scrollTo(0,console.getHeight()));
    }
    void playing(){
        fullRun.setEnabled(true);fullRun.setText("全屏重跑");
        run.setText("重启");
        stop.setEnabled(true);stop.setAlpha(1);
    }
    void busy(boolean on){
        fullRun.setText(on?"编译中":"全屏运行");
        fullRun.setEnabled(!on);
        run.setText(on?"编译中":"运行");
        run.setTextSize(on?12:13.5f);
        stop.setEnabled(on);stop.setAlpha(on?1f:.45f);
    }
    void report(String status,String message,int color) {
        if(error!=(color==RED)){
            error=color==RED;
            updateConsoleTab();
        }
        result.setTextColor(color);
        output.setContentDescription(status+" "+message);
        result.setText(status+(color==RED||!hasGraphics()||message.isEmpty()?"":"   "+message));
        if(color==RED)note(status+"  "+message,RED);
    }
    void editorUndo() { editor.onTextContextMenuItem(android.R.id.undo); }
    void debug(boolean on){indicator.setText(on?"已连接":"");bridge.setBackground(touch(on?0xff265043:BG,11));}
    int dp(int n) { return Math.round(n*a.getResources().getDisplayMetrics().density); }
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
            t.setCompoundDrawables(icon,null,null,null);
            if(only) {
                int w=type.equals("stop")?43:type.equals("more")?36:38;
                t.setPadding((dp(w)-s)/2,0,0,0);
            } else {
                t.setCompoundDrawablePadding(dp(4));
                pad(t,type.equals("run")?10:6,0,2,0);
            }
        }
        t.setOnClickListener(click);
        return t;
    }
    private static final class Glyph extends Drawable {
        final String type;
        final Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG);
        Glyph(String type,int color) {this.type=type; ink.setColor(color);}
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
                case "stop" -> {ink.setStyle(Paint.Style.FILL);c.drawRoundRect(5,5,19,19,3,3,ink);}
                case "more" -> {ink.setStyle(Paint.Style.FILL);for(int i=5;i<21;i+=7)c.drawCircle(12,i,1.9f,ink);}
                case "undo" -> {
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
