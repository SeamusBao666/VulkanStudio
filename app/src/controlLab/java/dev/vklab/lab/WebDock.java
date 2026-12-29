package dev.vklab.lab;

import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import java.util.ArrayList;
import static dev.vklab.lab.StudioUi.*;

/** A single window per Studio activity. Its personal tabs never enter the tool tree. */
final class WebDock extends WebPanel {
    private final StudioActivity a;
    private final StudioUi ui;
    private final DeviceAccess access;
    private final ArrayList<PersonalWindow> tabs=new ArrayList<>();
    private DeviceExecutor owner;
    private Bitmap frame;
    private PersonalWindow active;
    private Dialog shell;
    private AlertDialog sheet;
    private FrameLayout content;
    private TextView link,handle,count,resize,end,site,stop;
    private LinearLayout agentBar,nav;
    private EditText address;
    private ProgressBar load;
    private View movie;
    private ImageView preview;
    private boolean small,hidden=true;
    private volatile boolean hold;
    private float x=.04f,y=.24f;
    private final View.OnLayoutChangeListener layout=(v,l,t,r,b,ol,ot,or,ob)->{
        if(r-l!=or-ol||b-t!=ob-ot)v.post(this::position);
    };
    String tr(String zh,String en){return a.getResources().getBoolean(R.bool.english_ui)?en:zh;}
    WebDock(StudioActivity a,DeviceAccess access){
        this.a=a;ui=a.deviceUi();this.access=access;
    }
    private boolean human(){return a.foreground()&&!a.controls.clicking()&&!a.isFinishing();}
    @Override void attach(TextView row){
        link=row;link.setFilterTouchesWhenObscured(true);
        link.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);
        link.setBackground(ui.round(0xff202e41,9));ui.pad(link,13,0,10,0);
        link.setOnClickListener(v->{if(human()){if(hidden)openPersonal();else hide();}});
        caption();
    }
    private void caption(){
        if(link==null)return;
        link.setVisibility(owner==null?View.GONE:View.VISIBLE);
        String text=hidden?tr("网页窗口    ·    点击展开  ↗","Web window    ·    Show  ↗"):
            tr("网页窗口    ·    点击收起    −","Web window    ·    Hide    −");
        link.setText(text);link.setContentDescription(text);
    }
    private TextView button(String name,String label,int tint,Runnable click){
        var v=ui.action(name,tint,"",x->{if(human()&&!hidden)click.run();});
        v.setContentDescription(label);v.setFilterTouchesWhenObscured(true);
        v.setMaxLines(1);v.setAutoSizeTextTypeUniformWithConfiguration(10,16,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        return v;
    }
    @android.annotation.SuppressLint("ClickableViewAccessibility") // Drag ends with performClick; resize is also a separate action.
    private void prepare(){
        if(shell!=null)return;
        shell=new Dialog(a,android.R.style.Theme_Material_NoActionBar);
        StudioUi.protectWindow(shell);shell.setCancelable(false);
        var window=shell.getWindow();
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
        window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        window.setGravity(Gravity.TOP|Gravity.START);
        window.setWindowAnimations(0);
        var outer=ui.box(true,BG);outer.setBackground(ui.round(0xff324354,15));ui.pad(outer,1,1,1,1);
        var page=ui.box(true,BG);page.setBackground(ui.round(BG,14));
        ui.pad(page,4,3,4,4);outer.addView(page,ui.params(-1,-1));a.controls.protect(outer);
        var head=ui.box(false,0);page.addView(head,ui.params(-1,44));
        handle=button("",tr("拖动窗口","Move window"),MINT,()->{});
        handle.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);
        ui.pad(handle,7,0,0,0);head.addView(handle,ui.weight(true,1));
        handle.setOnTouchListener(new Drag());
        count=button("1",tr("标签页","Tabs"),INK,this::list);
        count.setBackground(ui.round(0xff233347,9));head.addView(count,ui.params(46,36));
        head.addView(button("＋",tr("新建标签页","New tab"),MINT,()->newPage("")),ui.params(41,43));
        resize=button("",tr("切换窗口大小","Resize"),LILAC,()->size(!small));
        head.addView(resize,ui.params(48,43));
        head.addView(button(tr("收起","Hide"),tr("收起","Hide"),MUTED,this::hide),ui.params(44,43));
        end=button("×",tr("关闭当前标签","Close tab"),RED,this::closeSelected);
        head.addView(end,ui.params(42,43));
        agentBar=ui.box(false,0);page.addView(agentBar,ui.params(-1,42));
        site=ui.label("",12,MUTED,false);ui.pad(site,7,0,2,0);agentBar.addView(site,ui.weight(true,1));
        var hand=button(tr("我来操作","Take over"),"Take over",BG,this::take);
        hand.setContentDescription(tr("我来操作","Take over"));hand.setBackground(ui.round(MINT,9));
        agentBar.addView(hand,ui.params(95,38));
        stop=button(tr("停止","Stop"),tr("停止 Agent","Stop Agent"),RED,access::stop);
        agentBar.addView(stop,ui.params(52,40));
        nav=ui.box(false,0);page.addView(nav,ui.params(-1,44));
        nav.addView(button("←",tr("后退","Back"),INK,()->{if(active!=null&&active.view.canGoBack())active.view.goBack();}),ui.params(38,42));
        nav.addView(button("→",tr("前进","Forward"),INK,()->{if(active!=null&&active.view.canGoForward())active.view.goForward();}),ui.params(38,42));
        nav.addView(button("↻",tr("刷新","Reload"),INK,()->{if(active!=null)active.view.reload();}),ui.params(38,42));
        address=new EditText(a);address.setSingleLine(true);address.setSaveEnabled(false);
        address.setTextColor(INK);address.setTextSize(14);address.setHint("https://");address.setHintTextColor(MUTED);
        address.setBackground(ui.round(PANEL,11));ui.pad(address,10,0,6,0);
        address.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
        address.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        address.setImeOptions(EditorInfo.IME_ACTION_GO|EditorInfo.IME_FLAG_NO_EXTRACT_UI|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        address.setOnEditorActionListener((v,action,event)->{
            if(action==EditorInfo.IME_ACTION_GO||event!=null&&event.getKeyCode()==KeyEvent.KEYCODE_ENTER){
                if(human()&&(event==null||event.getAction()==KeyEvent.ACTION_DOWN))go();
                return true;
            }return false;
        });
        address.setSelectAllOnFocus(true);nav.addView(address,ui.weight(true,1));
        nav.addView(button(tr("前往","Go"),tr("前往","Go"),MINT,this::go),ui.params(52,42));
        load=new ProgressBar(a,null,android.R.attr.progressBarStyleHorizontal);
        load.setMax(100);load.setProgressTintList(android.content.res.ColorStateList.valueOf(MINT));
        page.addView(load,ui.params(-1,3));
        content=new FrameLayout(a);content.setBackgroundColor(0xff0a1019);
        page.addView(content,ui.weight(false,1));
        preview=new ImageView(a);preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        preview.setContentDescription(tr("Agent 最近查看的网页","Last page seen by Agent"));
        preview.setOnClickListener(v->{if(human())size(false);});
        shell.setContentView(outer);
        shell.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
            android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,this::back);
        ui.root.addOnLayoutChangeListener(layout);
    }
    private void go(){
        if(active==null)return;
        String input=address.getText().toString().strip();
        if(!active.go(input)){address.setError(tr("请输入公开 HTTPS 地址","Use a public HTTPS URL"));return;}
        a.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(address.getWindowToken(),0);
        address.clearFocus();address.setText(active.address);
    }
    private void size(boolean compact){small=compact;position();}
    private int width,height,maxX,maxY;
    private void position(){
        if(shell==null||hidden)return;
        int w=ui.root.getWidth(),h=ui.root.getHeight();
        if(w<1||h<1)return;
        int usableW=w-ui.main.getPaddingLeft()-ui.main.getPaddingRight();
        int usableH=h-ui.main.getPaddingTop()-ui.main.getPaddingBottom();
        int gap=small?ui.dp(5):0;
        width=small?Math.min(usableW-2*gap,Math.max(ui.dp(310),Math.min(ui.dp(510),(int)(usableW*.43f)))):usableW;
        height=small?Math.min(usableH-2*gap,Math.min(width*2/3+ui.dp(100),Math.max(ui.dp(232),usableH*3/4))):usableH;
        if(width<1||height<1)return;
        maxX=Math.max(0,usableW-width-2*gap);maxY=Math.max(0,usableH-height-2*gap);
        var win=shell.getWindow();
        var lp=win.getAttributes();
        lp.width=width;lp.height=height;lp.gravity=Gravity.START|Gravity.TOP;
        lp.x=ui.main.getPaddingLeft()+gap+Math.round(x*maxX);
        lp.y=ui.main.getPaddingTop()+gap+Math.round(y*maxY);
        win.setAttributes(lp);
        label();
        resize.setText(small?tr("全屏","Full"):tr("小窗","Mini"));
        resize.setContentDescription(resize.getText());
    }
    private final class Drag implements View.OnTouchListener{
        float fromX,fromY,fx,fy;
        @Override public boolean onTouch(View v,MotionEvent e){
            if(!small||!human())return false;
            switch(e.getActionMasked()){
                case MotionEvent.ACTION_DOWN->{fromX=e.getRawX();fromY=e.getRawY();fx=x;fy=y;}
                case MotionEvent.ACTION_MOVE->{
                    if(maxX>0)x=Math.max(0,Math.min(1,fx+(e.getRawX()-fromX)/maxX));
                    if(maxY>0)y=Math.max(0,Math.min(1,fy+(e.getRawY()-fromY)/maxY));
                    position();
                }
                case MotionEvent.ACTION_UP->v.performClick();
                default->{}
            }
            return true;
        }
    }
    private void label(){
        String name=active==null?"Agent":hold?tr("已暂停","Paused"):tr("个人","Personal");
        String text=small?"⠿ "+name:name;
        if(!text.contentEquals(handle.getText()))handle.setText(text);
    }
    private void bar(){
        count.setText(String.format(java.util.Locale.ROOT,"▣ %d",tabs.size()+(owner!=null?1:0)));
        label();
        agentBar.setVisibility(active==null?View.VISIBLE:View.GONE);
        nav.setVisibility(active!=null?View.VISIBLE:View.GONE);
        if(active==null){
            site.setText(String.format(tr("最近查看 · %s","Last view · %s"),BrowserWindow.DEMO.equals(start())?tr("自测","Demo"):android.net.Uri.parse(start()).getHost()));
            load.setVisibility(View.INVISIBLE);
        }else{
            address.clearFocus();address.setText(active.address);changed(active);
        }
    }
    private String start(){return owner==null?"":owner.publicStart();}
    void changed(PersonalWindow tab){
        if(tab!=active||shell==null)return;
        if(!address.hasFocus()&&!tab.address.contentEquals(address.getText()))address.setText(tab.address);
        load.setVisibility(tab.progress>=100?View.INVISIBLE:View.VISIBLE);load.setProgress(tab.progress);
    }
    void crashed(PersonalWindow tab){
        if(tabs.contains(tab))closeTab(tab);
    }
    boolean video(PersonalWindow tab,View video){
        if(!human()||tab!=active||hidden||movie!=null)return false;
        movie=video;content.addView(video,new FrameLayout.LayoutParams(-1,-1));return true;
    }
    void endVideo(PersonalWindow tab){
        if(tab==active&&movie!=null){content.removeView(movie);movie=null;}
    }
    private void show(){
        if(!human()||active==null&&owner==null)return;
        prepare();
        hidden=false;
        var win=shell.getWindow();
        if(active==null)win.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        else win.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        position();bar();
        content.removeAllViews();movie=null;
        if(active==null){
            preview.setImageBitmap(frame);content.addView(preview,new FrameLayout.LayoutParams(-1,-1));
        }else{
            content.addView(active.view,new FrameLayout.LayoutParams(-1,-1));active.visible(true);
        }
        shell.show();position();
        access.stopBadge(owner!=null&&active!=null);
        caption();
    }
    private void hide(){
        if(hidden)return;
        hidden=true;
        if(active!=null)active.visible(false);
        if(shell!=null)shell.hide();
        access.stopBadge(true);caption();
    }
    @Override boolean back(){
        if(hidden||shell==null)return false;
        if(movie!=null&&active!=null)active.exitVideo();
        else if(active!=null&&active.view.canGoBack())active.view.goBack();
        else if(!small)size(true);
        else hide();
        return true;
    }
    @Override void observed(DeviceExecutor task,Bitmap image){
        if(!access.granted(task)||hold||image==null)return;
        boolean first=owner==null;
        owner=task;frame=image.copy(Bitmap.Config.ARGB_8888,false);
        if(first){if(active!=null)active.visible(false);active=null;small=true;show();}
        else if(!hidden&&active==null){preview.setImageBitmap(frame);bar();}
        caption();
    }
    @Override void beforeTask(){if(active!=null)hide();}
    @Override boolean requested(String prompt){return BrowserIntent.requested(prompt);}
    @Override boolean explicit(String prompt){return BrowserIntent.explicit(prompt);}
    private BrowserSession publicPages;
    @Override String suggested(String prompt){
        String dest=BrowserIntent.destination(prompt);
        return dest==null?"":dest;
    }
    @Override Plan plan(String url,boolean create)throws java.io.IOException{
        if(hold||!human())throw new java.io.IOException("请先返回公开页");
        var group=publicPages!=null?publicPages:new BrowserSession(a,a::foreground);
        var plan=group.plan(url,create);
        return new Plan(group,plan.review(),()->{plan.bind().run();publicPages=group;});
    }
    @Override org.json.JSONObject tabs(String op,int id)throws java.io.IOException{
        if(publicPages==null||hold)throw new java.io.IOException("请先用 browser_open 打开网页");
        var result=publicPages.tabs(op,id);
        if(!op.equals("list")&&result.optInt("activeTab")==0){
            hide();frame=null;
            if(preview!=null)preview.setImageDrawable(null);
            owner=null;caption();
        }
        return result;
    }
    @Override org.json.JSONObject window(String mode)throws java.io.IOException{
        if(owner==null||active!=null||hold||!access.granted(owner))throw new java.io.IOException("请先查看公开页");
        if("hide".equals(mode))hide();
        else{
            if(!"show".equals(mode))small="small".equals(mode);
            if(hidden)show();else position();
        }
        return Protocol.obj("visible",!hidden,"small",small);
    }
    @Override void blank()throws java.io.IOException{
        // A new local home page for the user. Never inspect a personal URL, DOM, cookie or tab.
        if(!human()||owner!=null||hold||movie!=null)throw new java.io.IOException("请先结束当前公开网页任务");
        try{
            var fresh=new PersonalWindow(a,this);
            fresh.home("",false);
            if(active!=null)active.visible(false);
            tabs.add(fresh);active=fresh;small=false;show();
            if(shell==null||!shell.isShowing()||active!=fresh)throw new java.io.IOException("未打开网页窗口");
        }catch(RuntimeException|LinkageError e){throw new java.io.IOException("打开失败，请更新系统 WebView");}
    }
    @Override boolean paused(){return hold;}
    @Override void openPersonal(){
        if(!human())return;
        if(owner!=null){
            if(hidden)show();else size(false);
        }else if(!a.operator.personalAllowed()){
            a.hint(tr("请先结束当前任务或外部连接。","End the active task or external connection first."));
        }else if(active!=null){
            small=false;if(hidden)show();else size(false);
        }else{small=false;newPage("");}
    }
    private boolean pause(){
        if(owner==null)return a.operator.personalAllowed();
        if(hold)return true;
        if(!a.operator.canPauseWeb(owner)){
            a.hint(tr("请等当前操作完成后再接管。","Wait for this action to finish."));return false;
        }
        hold=true;owner.invalidate();return true;
    }
    private void take(){newPage(start());}
    boolean offerLink(PersonalWindow source,String url){
        if(!human()||hidden||active!=source||sheet!=null)return false;
        String site=PersonalWindow.origin(url);
        if(site==null)return false;
        sheet=StudioUi.privateDialog(new AlertDialog.Builder(a).setTitle(site)
            .setNegativeButton(android.R.string.cancel,null)
            .setPositiveButton(tr("在新标签页打开","Open in new tab"),(d,i)->{
                if(sheet==d&&!hidden&&active==source&&human())addTab(url,true);
            }));
        sheet.setOnDismissListener(d->{if(sheet==d)sheet=null;});
        sheet.show();sheet.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
        return true;
    }
    private void newPage(String start){addTab(start,false);}
    private void addTab(String start,boolean follow){
        if(!human()||!pause())return;
        PersonalWindow next;
        try{next=new PersonalWindow(a,this);}
        catch(RuntimeException|LinkageError missing){
            if(active==null)hold=false;
            a.hint(tr("系统 WebView 不支持独立个人空间，请更新。","Update WebView for separate personal browsing."));return;
        }
        tabs.add(next);
        if(!follow){
            next.home(start);
            if(!start.isEmpty())small=false;
        }
        select(next);
        if(follow)next.view.loadUrl(start);
    }
    private void select(PersonalWindow next){
        if(!human()||!tabs.contains(next)||!pause()||active==next&&!hidden)return;
        if(active!=null)active.visible(false);
        active=next;show();
    }
    private void resume(){
        if(!human()||owner==null||!access.granted(owner))return;
        if(active!=null)active.visible(false);
        active=null;owner.invalidate();hold=false;show();
    }
    private void closeSelected(){
        if(active!=null)closeTab(active);else if(owner!=null)access.stop();
    }
    private void closeTab(PersonalWindow tab){
        int index=tabs.indexOf(tab);if(index<0)return;
        tabs.remove(index);
        tab.close();
        if(active!=tab){bar();return;}
        active=null;
        if(!tabs.isEmpty())select(tabs.get(Math.min(index,tabs.size()-1)));
        else if(owner!=null){access.stop();}
        else hide();
    }
    private void list(){
        if(!human()||sheet!=null)return;
        var rows=ui.box(true,PANEL);
        var scroll=new ScrollView(a);scroll.addView(rows);
        if(owner!=null){
            rows.addView(button(hold?tr("返回公开页并继续 Agent","Return to public page and resume Agent"):
                tr("Agent · 公开网页","Agent · Public page"),"Agent",MINT,()->{
                    dismissSheet();if(hold)resume();
                }),ui.params(-1,50));
            if(hold)rows.addView(button(tr("停止 Agent","Stop Agent"),"Stop",RED,()->{
                dismissSheet();access.stop();
            }),ui.params(-1,46));
        }
        for(PersonalWindow tab:tabs){
            var row=ui.box(false,0);rows.addView(row,ui.params(-1,54));
            String name=(tab==active?"●  ":"")+(tab.title.isBlank()?tr("新标签页","New tab"):tab.title);
            var item=button(name,name,tab==active?MINT:INK,()->{dismissSheet();select(tab);});
            item.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);ui.pad(item,12,0,4,0);
            item.setAutoSizeTextTypeWithDefaults(TextView.AUTO_SIZE_TEXT_TYPE_NONE);
            item.setTextSize(14);item.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.addView(item,ui.weight(true,1));
            row.addView(button("×",tr("关闭这个标签","Close this tab"),RED,()->{
                dismissSheet();closeTab(tab);
            }),ui.params(50,50));
        }
        rows.addView(button(tr("＋ 新建个人网页","＋ New personal tab"),"New tab",MINT,()->{
            dismissSheet();newPage("");
        }),ui.params(-1,48));
        if(!tabs.isEmpty())rows.addView(button(tr("清除个人网页数据…","Clear personal site data…"),"Clear",MUTED,()->{
            dismissSheet();clear();
        }),ui.params(-1,46));
        sheet=StudioUi.privateDialog(new AlertDialog.Builder(a).setTitle(tr("网页标签","Browser tabs"))
            .setView(scroll).setNegativeButton(android.R.string.cancel,null));
        sheet.setOnDismissListener(d->{if(sheet==d)sheet=null;});sheet.show();
    }
    private void dismissSheet(){
        var dialog=sheet;sheet=null;if(dialog!=null)dialog.dismiss();
    }
    private void clear(){
        if(!human()||tabs.isEmpty())return;
        sheet=StudioUi.privateDialog(new AlertDialog.Builder(a).setTitle(tr("清除个人网页数据？","Clear personal browsing data?"))
            .setMessage(tr("会关闭个人标签、清除站点数据并退出这里的网站账号。","This closes personal tabs and signs you out of websites here."))
            .setNegativeButton(android.R.string.cancel,null)
            .setPositiveButton(android.R.string.ok,(d,i)->{
                if(!human()||tabs.isEmpty())return;
                PersonalWindow first=tabs.get(0);
                for(var t:tabs)t.close();
                tabs.clear();first.clear();
                if(active!=null){active=null;if(owner!=null)access.stop();else hide();}
                else if(owner!=null)bar();
            }));
        sheet.setOnDismissListener(d->{if(sheet==d)sheet=null;});
        sheet.show();sheet.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
    }
    @Override void finished(){
        publicPages=null;
        if(owner==null)return;
        if(active==null)hide();
        owner=null;hold=false;frame=null;
        if(preview!=null)preview.setImageDrawable(null);
        if(active==null&&!tabs.isEmpty())active=tabs.get(tabs.size()-1);
        if(!hidden&&active!=null)bar();
        caption();
    }
    @Override void reset(){dismissSheet();hide();finished();}
    @Override void destroy(){
        reset();ui.root.removeOnLayoutChangeListener(layout);
        for(var t:tabs)t.close();
        tabs.clear();active=null;
        if(shell!=null)shell.dismiss();
        shell=null;
    }
}
