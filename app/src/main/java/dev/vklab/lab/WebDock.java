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

/** A single browser. A task can see only the tabs the user gave it or approved opening. */
final class WebDock extends WebPanel {
    private final StudioActivity a;
    private final StudioUi ui;
    private final BrowserAccess access;
    private final ArrayList<PersonalWindow> tabs=new ArrayList<>();
    private DeviceExecutor owner;
    private Bitmap frame;
    private PersonalWindow active,shared;
    private Dialog shell;
    private AlertDialog sheet;
    private FrameLayout content;
    private TextView handle,count,add,resize,fold,end,site,hand;
    private LinearLayout head,agentBar,nav;
    private ImageButton audio;
    private EditText address;
    private ProgressBar load;
    private View movie;
    private SharedPageView preview;
    private boolean small,strip,hidden=true,restore,clearing;
    private volatile boolean hold;
    private float x=.04f,y=.24f;
    private final View.OnLayoutChangeListener layout=(v,l,t,r,b,ol,ot,or,ob)->{
        if(r-l!=or-ol||b-t!=ob-ot)v.post(this::position);
    };
    String tr(String zh,String en){return a.getResources().getBoolean(R.bool.english_ui)?en:zh;}
    WebDock(StudioActivity a,BrowserAccess access){
        this.a=a;ui=a.deviceUi();this.access=access;
    }
    private boolean human(){return a.foreground()&&!a.controls.clicking()&&!a.isFinishing();}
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
        shell.setCancelable(false);
        var window=shell.getWindow();
        window.getDecorView().setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
        window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        window.setGravity(Gravity.TOP|Gravity.START);
        window.setWindowAnimations(0);
        var outer=ui.box(true,BG);outer.setBackground(ui.round(0xff324354,15));ui.pad(outer,1,1,1,1);
        var page=ui.box(true,BG);page.setBackground(ui.round(BG,14));
        ui.pad(page,4,3,4,4);outer.addView(page,ui.params(-1,-1));a.controls.protect(outer);
        head=ui.box(false,0);page.addView(head,ui.params(-1,44));
        handle=button("",tr("拖动窗口","Move window"),MINT,()->{});
        handle.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);
        ui.pad(handle,7,0,0,0);head.addView(handle,ui.weight(true,1));
        handle.setOnTouchListener(new Drag());
        count=button("1",tr("标签页","Tabs"),INK,this::list);
        count.setBackground(ui.round(0xff233347,9));head.addView(count,ui.params(46,36));
        add=button("＋",tr("新建标签页","New tab"),MINT,()->newPage(""));
        head.addView(add,ui.params(41,43));
        audio=new ImageButton(a);
        audio.setFilterTouchesWhenObscured(true);
        audio.setPadding(0,0,0,0);
        audio.setOnClickListener(v->{
            if(!human()||hidden)return;
            var tab=selectedTab();
            if(tab!=null&&PersonalWindow.supportsSound()){tab.sound(!tab.sound());syncAudio();}
        });
        head.addView(audio,ui.params(38,38));
        resize=button("",tr("切换窗口大小","Resize"),LILAC,()->size(!small));
        head.addView(resize,ui.params(48,43));
        fold=button("","",MUTED,()->{if(strip)size(true);else collapse();});
        head.addView(fold,ui.params(44,43));
        end=button("×",tr("关闭浏览器","Close browser"),RED,this::closeBrowser);
        head.addView(end,ui.params(42,43));
        agentBar=ui.box(false,0);page.addView(agentBar,ui.params(-1,42));
        site=ui.label("",12,MUTED,false);ui.pad(site,7,0,2,0);agentBar.addView(site,ui.weight(true,1));
        site.setSingleLine(true);site.setEllipsize(android.text.TextUtils.TruncateAt.END);
        hand=button("","",BG,()->{if(hold)resume();else take();});
        hand.setBackground(ui.round(MINT,9));
        agentBar.addView(hand,ui.params(112,40));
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
        address.setOnFocusChangeListener((v,focused)->{
            if(v!=address)return;
            // A cancelled edit can still contain the full pasted URL, including its query.
            if(!focused){address.setError(null);address.setText(active==null?"":active.address);}
            capturePolicy();
        });
        address.setOnTouchListener((v,e)->{
            if(small&&human()&&e.getActionMasked()==MotionEvent.ACTION_DOWN){
                size(false);
                address.post(()->{
                    if(v==address&&!hidden&&!small&&active!=null&&human()){
                        address.requestFocus();
                        a.getSystemService(InputMethodManager.class).showSoftInput(address,InputMethodManager.SHOW_IMPLICIT);
                    }
                });
            }
            return false;
        });
        address.setSelectAllOnFocus(true);nav.addView(address,ui.weight(true,1));
        nav.addView(button(tr("前往","Go"),tr("前往","Go"),MINT,this::go),ui.params(52,42));
        load=new ProgressBar(a,null,android.R.attr.progressBarStyleHorizontal);
        load.setMax(100);load.setProgressTintList(android.content.res.ColorStateList.valueOf(MINT));
        page.addView(load,ui.params(-1,3));
        content=new FrameLayout(a);content.setBackgroundColor(0xff0a1019);
        page.addView(content,ui.weight(false,1));
        preview=new SharedPageView(a,this);
        preview.setContentDescription(tr("当前共享网页","Live browser page"));
        preview.setFilterTouchesWhenObscured(true);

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
    BrowserWindow interactive(){
        if(hidden||strip||hold||owner==null||shared==null||active!=null||!human()||publicPages==null||
            !access.granted(owner)||!access.owns(publicPages))return null;
        return publicPages.visibleWindow(shared);
    }
    void edited(BrowserWindow target){
        if(interactive()!=target)return;
        target.editing();
        owner.invalidate();
        a.operator.returnedWeb(owner);
    }
    void typing(){
        if(small)size(false);
        position();
    }
    private void size(boolean compact){
        if(compact&&preview!=null)preview.endTyping();
        if(compact&&address!=null)address.clearFocus();
        boolean expand=strip;
        small=compact;strip=false;
        if(expand){
            bar();
            if(active==null){preview.display(frame);preview.refresh();}
        }
        position();
    }
    private void collapse(){
        if(hidden||strip||movie!=null)return;
        address.clearFocus();
        preview.suspend();
        small=strip=true;
        bar();position();
    }
    private void capturePolicy(){
        if(shell==null)return;
        // Ordinary page pixels can be recorded by the user. Never alter the Activity
        // or another dialog's flags. Keep credentials and an address being edited private.
        StudioUi.capturePrivate(shell,!strip&&active!=null&&(active.sensitive||address.hasFocus()));
    }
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
        if(strip){
            width=Math.min(usableW-2*gap,ui.dp(owner==null?258:368));
            height=Math.min(usableH-2*gap,ui.dp(53));
        }
        if(width<1||height<1)return;
        maxX=Math.max(0,usableW-width-2*gap);maxY=Math.max(0,usableH-height-2*gap);
        var win=shell.getWindow();
        var lp=win.getAttributes();
        // NOT_TOUCH_MODAL allows taps outside, but a focusable dialog still owns the IME.
        // Mini windows accept touch while the editor keeps its keyboard and hardware keys.
        int focus=WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        int beneathIme=WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM;
        lp.flags&=~(focus|beneathIme);
        if(small)lp.flags|=focus|beneathIme;

        lp.width=width;lp.height=height;lp.gravity=Gravity.START|Gravity.TOP;
        lp.x=ui.main.getPaddingLeft()+gap+Math.round(x*maxX);
        lp.y=ui.main.getPaddingTop()+gap+Math.round(y*maxY);
        win.setAttributes(lp);
        label();
        resize.setText(small?tr("全屏","Full"):tr("小窗","Mini"));
        resize.setContentDescription(resize.getText());
        fold.setText(strip?tr("小窗","Mini"):tr("收起","Fold"));
        fold.setContentDescription(fold.getText());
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
        String name=owner==null?tr("浏览器","Browser"):hold?tr("AI 已暂停","AI paused"):
            frame==null?tr("加载中","Loading"):tr("AI 操作中","AI active");
        String text=small?"⠿ "+name:name;
        if(!text.contentEquals(handle.getText()))handle.setText(text);
    }
    private PersonalWindow selectedTab(){
        if(active!=null)return active;
        return publicPages==null?null:(PersonalWindow)publicPages.selectedPage();
    }
    private void syncAudio(){
        var current=selectedTab();
        for(var tab:tabs)tab.audioSelected(!hidden&&tab==current&&a.foreground());
        if(audio==null)return;
        boolean enabled=current!=null&&current.sound();
        boolean supported=PersonalWindow.supportsSound();
        audio.setEnabled(current!=null&&supported);
        audio.setImageResource(enabled?R.drawable.browser_volume_on:R.drawable.browser_volume_off);
        audio.setBackground(ui.round(enabled?0xff16443e:0xff233347,9));
        String label=!supported?tr("系统 WebView 不支持标签静音","Tab mute unavailable"):
            enabled?tr("静音当前标签","Mute tab"):tr("开启当前标签声音","Unmute tab");
        audio.setContentDescription(label);audio.setTooltipText(label);
    }
    private void bar(){
        syncAudio();
        count.setText(String.format(java.util.Locale.ROOT,"▣ %d",tabs.size()));
        label();
        count.setVisibility(strip?View.GONE:View.VISIBLE);
        add.setVisibility(strip?View.GONE:View.VISIBLE);
        content.setVisibility(strip?View.GONE:View.VISIBLE);
        boolean running=owner!=null;
        agentBar.setVisibility(!strip&&running?View.VISIBLE:View.GONE);
        // The same pause/resume control moves into the title row when folded.
        var parent=strip?head:agentBar;
        if(hand.getParent()!=parent){
            ((ViewGroup)hand.getParent()).removeView(hand);
            parent.addView(hand,1,ui.params(strip?66:112,40));
        }
        hand.setVisibility(running?View.VISIBLE:View.GONE);
        String toggle=hold?tr("继续 AI","Resume AI"):tr("暂停 AI","Pause AI");
        hand.setText(toggle);
        hand.setContentDescription(toggle);hand.setEnabled(hold||frame!=null);
        nav.setVisibility(!strip&&active!=null?View.VISIBLE:View.GONE);
        load.setVisibility(strip?View.GONE:View.INVISIBLE);
        if(active==null){
            String name=BrowserWindow.DEMO.equals(start())?tr("自测","Demo"):android.net.Uri.parse(start()).getHost();
            site.setText(String.format(shared!=null&&shared.desktop()?tr("电脑版 · %s","Desktop · %s"):tr("共同浏览 · %s","Live · %s"),name));
            preview.setContentDescription(tr("当前共享网页","Live browser page"));
            load.setVisibility(View.INVISIBLE);
        }else{
            if(hold)site.setText(active==shared?tr("AI 已暂停","AI paused"):
                tr("AI 已暂停 · 将返回原标签","AI paused · Return to original tab"));
            address.clearFocus();address.setText(active.address);changed(active);
        }
    }
    private String start(){return owner==null?"":owner.publicStart();}
    void changed(PersonalWindow tab){
        if(tab!=active||shell==null)return;
        if(!address.hasFocus()&&!tab.address.contentEquals(address.getText()))address.setText(tab.address);
        capturePolicy();
        load.setVisibility(strip?View.GONE:tab.progress>=100?View.INVISIBLE:View.VISIBLE);load.setProgress(tab.progress);
    }
    void crashed(PersonalWindow tab){
        if(tabs.contains(tab))closeTab(tab);
    }
    boolean video(PersonalWindow tab,View video){
        if(!human()||tab!=active||hidden||strip||movie!=null)return false;
        movie=video;content.addView(video,new FrameLayout.LayoutParams(-1,-1));return true;
    }
    void endVideo(PersonalWindow tab){
        if(tab==active&&movie!=null){content.removeView(movie);movie=null;}
    }
    private void show(){
        if(!human()||active==null&&owner==null)return;
        prepare();
        hidden=false;
        capturePolicy();
        position();bar();
        content.removeAllViews();movie=null;
        if(active==null){
            preview.display(frame);content.addView(preview,new FrameLayout.LayoutParams(-1,-1));
        }else{
            content.addView(active.view,new FrameLayout.LayoutParams(-1,-1));active.visible(true);
        }
        shell.show();position();
        if(active==null&&!strip)preview.refresh();
    }
    private void hide(){
        if(hidden)return;
        dismissSheet();
        if(preview!=null)preview.suspend();
        hidden=true;syncAudio();
        if(active!=null)active.visible(false);
        if(shell!=null)shell.hide();
    }
    @Override boolean back(){
        if(hidden||strip||shell==null)return false;
        if(preview!=null&&preview.endTyping())return true;
        if(movie!=null&&active!=null)active.exitVideo();
        else if(active!=null&&active.view.canGoBack())active.view.goBack();
        else if(!small)size(true);
        else collapse();
        return true;
    }
    @Override void starting(DeviceExecutor task){
        if(publicPages==null||!access.granted(task))return;
        var tab=(PersonalWindow)publicPages.selectedPage();
        if(tab==null||!tabs.contains(tab))return;
        forgetContinuation();
        if(hidden){small=true;strip=false;}
        if(active!=null&&active!=tab)active.visible(false);
        active=null;shared=tab;owner=task;frame=null;
        show();
    }
    @Override void observed(DeviceExecutor task,Bitmap image){
        if(!access.granted(task)||hold||image==null)return;
        if(owner==null)starting(task);
        shared=publicPages==null?null:(PersonalWindow)publicPages.selectedPage();
        if(shared==null||!tabs.contains(shared)){access.stop();return;}
        owner=task;frame=image.copy(Bitmap.Config.ARGB_8888,false);
        if(!hidden&&active==null){if(!strip){preview.display(frame);preview.refresh();}bar();}
    }
    @Override void foreground(){if(restore){restore=false;show();}}
    @Override boolean demo(String prompt){return BrowserIntent.demo(prompt);}
    @Override boolean requested(String prompt){return BrowserIntent.requested(prompt);}
    @Override boolean explicit(String prompt){
        // An idle wireless connection never changes the default browser.
        if(prompt.matches("(?is).*(?:外置|外部|系统浏览器|默认浏览器|无线调试|设备控制|adb|computer[ _-]?use|(?:external|system|default) browser|chrome|firefox|com[.]android[.]).*"))return false;
        return BrowserIntent.explicit(prompt)||BrowserIntent.requested(prompt)||
            prompt.matches("(?is).*(?:浏览器|网页标签|新建标签页|瀏覽器|(?<![a-z])browser(?![a-z])).*")||
            prompt.matches("(?is).*(?:书签|書籤|bookmark|收藏(?:这|当前|网站|网页)).*")||
            prompt.matches("(?is).*(?<![a-z0-9_])(?:exa|web[ _-]?(?:search|fetch)|联网搜索|查阅原文)(?![a-z0-9_]).*");
    }
    private BrowserSession publicPages;
    // Keep only the live selected tab identity, never a previous frame or task grant.
    private PersonalWindow lastPage;
    private long lastDocument;
    private int lastEpoch;
    private String lastReceiver;
    @Override void forgetContinuation(){lastPage=null;lastReceiver=null;}
    @Override void remember(String receiver){
        forgetContinuation();
        if(owner==null||hold||shared==null||active!=null||frame==null)return;
        lastPage=shared;
        lastDocument=shared.document();
        lastReceiver=receiver;
        lastEpoch=a.operator.grantEpoch();
    }
    @Override boolean continuing(String receiver){
        return human()&&!hidden&&active!=null&&active==lastPage&&lastDocument==active.document()&&
            receiver.equals(lastReceiver)&&lastEpoch==a.operator.grantEpoch()&&active.shareable()!=null;
    }
    @Override boolean sameAddress(String url,String layout){
        if(active==null||active.shareable()==null)return false;
        boolean pc=active.desktop();
        if(!layout.isEmpty()&&!layout.equals(pc?"desktop":"mobile"))return false;
        String desired=BrowserIntent.normalize(url,pc);
        return desired!=null&&desired.equals(active.view.getUrl());
    }
    @Override String suggested(String prompt){
        String dest=BrowserIntent.destination(prompt);
        return dest==null?"":dest;
    }
    private BrowserSession session(){return session(null);}
    private BrowserSession session(PersonalWindow reuse){
        return new BrowserSession(a,a::foreground,()->{
            if(reuse!=null&&publicPages==null&&!tabs.contains(reuse))throw new IllegalStateException("标签已关闭");
            if(reuse!=null&&active==reuse&&publicPages==null)return reuse;
            var tab=new PersonalWindow(a,this);
            tabs.add(tab);
            return tab;
        });
    }
    @Override Plan currentPlan()throws java.io.IOException{
        if(!human()||publicPages!=null||owner!=null||active==null||movie!=null)
            throw new java.io.IOException("请先在浏览器选中要继续的网页");
        PersonalWindow tab=active;
        String origin=tab.shareable();
        if(origin==null)throw new java.io.IOException("网页尚未就绪或需要你本人操作，不能共享");
        long revision=tab.document();
        var group=session();
        var plan=group.currentPlan(origin,tab,()->{
            if(!human()||active!=tab||!tabs.contains(tab)||tab.document()!=revision||
                 !origin.equals(tab.shareable()))throw new IllegalStateException("标签已变化，请重新确认");
        });
        return new Plan(group,plan.review(),()->{
            plan.bind().run();
            publicPages=group;syncAudio();
        });
    }
    @Override boolean currentRequest(String prompt){return BrowserIntent.current(prompt);}
    @Override String layout(String prompt){return BrowserIntent.layout(prompt);}
    @Override Plan plan(String url,boolean create,String layout)throws java.io.IOException{
        if(clearing||hold||!human())throw new java.io.IOException("请等待浏览数据清除完成或返回公开页");
        var reuse=publicPages==null&&active!=null&&(!create||active.blankTab())?active:null;
        if(reuse!=null&&(!reuse.blankTab()&&reuse.shareable()==null||movie!=null))
            throw new java.io.IOException("当前标签未就绪或包含敏感内容");
        long original=reuse==null?0:reuse.document();
        var group=publicPages!=null?publicPages:session(reuse);
        if(reuse!=null&&layout.isEmpty()&&reuse.desktop())layout="desktop";
        var plan=group.plan(url,create,layout);
        return new Plan(group,plan.review(),()->{
            if(reuse!=null&&(active!=reuse||original!=reuse.document()))throw new IllegalStateException("标签已变化");
            plan.bind().run();publicPages=group;syncAudio();
        });
    }
    private WebBookmarks store(){return new WebBookmarks(a);}
    private void requireBookmarks()throws java.io.IOException{
        if(!human()||hold||clearing||sheet!=null||movie!=null||owner!=null&&!access.granted(owner))
            throw new java.io.IOException("浏览器当前不可用");
    }
    @Override Plan bookmarkPlan(int id)throws java.io.IOException{
        requireBookmarks();
        var item=store().byId(id);
        var group=publicPages!=null?publicPages:session();
        var plan=group.saved(item.url(),item.desktop());
        String review=plan.review().isEmpty()?item.site():plan.review();
        return new Plan(group,review,()->{
            try{
                requireBookmarks();
                if(!item.equals(store().byId(id)))throw new java.io.IOException("书签已变化");
            }catch(java.io.IOException stale){throw new IllegalStateException(stale.getMessage());}
            plan.bind().run();publicPages=group;syncAudio();
        });
    }
    @Override org.json.JSONObject bookmarks(String op,int id,int offset)throws java.io.IOException{
        requireBookmarks();
        var marks=store();
        return switch(op){
            case "list" -> marks.list(offset);
            case "add" -> {
                int before=marks.all().size();
                var item=marks.add(selectedTab());
                yield Protocol.obj("bookmark",item.id(),"site",item.site(),"name",item.name(),
                    "layout",item.desktop()?"desktop":"mobile","created",marks.all().size()>before);
            }
            case "remove" -> {marks.remove(id);yield Protocol.obj("removed",id);}
            default -> throw new java.io.IOException("未知书签操作");
        };
    }
    // Tabs outside the task get opaque local IDs. Titles, URLs and pixels stay local.
    private final java.util.WeakHashMap<PersonalWindow,Integer> localIds=new java.util.WeakHashMap<>();
    private int serial=100000;
    @Override boolean localTab(int id){return id>100000;}
    @Override org.json.JSONObject tabs(String op,int id)throws java.io.IOException{
        if(!human()||hold||sheet!=null||movie!=null)throw new java.io.IOException("浏览器当前不可用");
        if(clearing&&!op.equals("list"))throw new java.io.IOException("浏览数据正在清除");
        if(op.equals("close_all")){
            if(owner!=null)throw new java.io.IOException("请先结束当前网页操作");
            closeAllTabs();
        }else if(op.equals("new")){
            if(owner!=null)throw new java.io.IOException("请先结束当前网页操作");
            if(active!=null)active.visible(false);
            var fresh=new PersonalWindow(a,this);
            tabs.add(fresh);active=fresh;
            fresh.home("",false);show();
        }else if(localTab(id)){
            if(owner!=null)throw new java.io.IOException("请先结束当前网页操作");
            var tab=tabs.stream().filter(t->localIds.getOrDefault(t,0)==id).findFirst().orElseThrow(
                ()->new java.io.IOException("标签已变化，请重新列出"));
            if(op.equals("close"))closeTab(tab);
            else if(op.equals("switch")){
                if(active!=null&&active!=tab)active.visible(false);
                active=tab;show();
            }else throw new java.io.IOException("未知标签操作");
        }else if(!op.equals("list")){
            if(publicPages==null)throw new java.io.IOException("请先列出标签");
            var result=publicPages.tabs(op,id);
            if(!op.equals("list"))syncAudio();
            if(result.optInt("activeTab")==0){
                frame=null;
                if(preview!=null)preview.setImageDrawable(null);
                owner=null;shared=null;active=tabs.isEmpty()?null:tabs.get(tabs.size()-1);
                if(active==null)releaseShell();else show();
            }
            return result;
        }
        var result=publicPages==null?Protocol.obj("activeTab",0,"tabs",new org.json.JSONArray()):publicPages.tabs("list",0);
        var list=result.optJSONArray("tabs");
        int index=0;
        for(var tab:tabs){
            index++;
            if(publicPages!=null&&publicPages.contains(tab))continue;
            int key=localIds.computeIfAbsent(tab,t->++serial);
            list.put(Protocol.obj("tab",key,"position",index,"shared",false,"active",tab==active));
            if(tab==active)try{result.put("activeTab",key);}catch(org.json.JSONException bad){throw new java.io.IOException(bad);}
        }
        return result;
    }
    @Override org.json.JSONObject window(String mode)throws java.io.IOException{return window(mode,0,0);}
    @Override org.json.JSONObject window(String mode,int left,int top)throws java.io.IOException{
        if(!human()||hold||movie!=null||sheet!=null||owner!=null&&!access.granted(owner))
            throw new java.io.IOException("浏览器当前不可用");
        if(mode.equals("mute")||mode.equals("unmute")){
            var tab=selectedTab();
            if(tab==null||hidden)throw new java.io.IOException("请先打开网页");
            if(!PersonalWindow.supportsSound())throw new java.io.IOException("请更新 Android System WebView 后再控制网页声音");
            tab.sound(mode.equals("unmute"));syncAudio();
        }else if(mode.equals("close")||mode.equals("clear")){
            if(owner!=null||access.open())throw new java.io.IOException("当前页面仍被使用");
            if(mode.equals("clear")){
                if(tabs.isEmpty())blank();
                clearConfirmed();
            }else closeBrowser();
        }else if(!mode.equals("status")){
            if(hidden||shell==null)blank();
            switch(mode){
                case "strip","hide" -> collapse();
                case "small" -> size(true);
                case "fullscreen" -> size(false);
                case "show" -> {if(strip)size(true);}
                case "move" -> {
                    if(!small)size(true);
                    x=left/1000f;y=top/1000f;position();
                }
                default -> throw new java.io.IOException("无效的窗口操作");
            }
        }
        return Protocol.obj("visible",!hidden,"small",small,"mode",hidden?"closed":strip?"strip":small?"small":"fullscreen",
            "x",Math.round(x*1000),"y",Math.round(y*1000),"tabCount",tabs.size(),"soundSupported",hidden?null:PersonalWindow.supportsSound(),
            "soundEnabled",selectedTab()!=null&&selectedTab().sound(),"clearRequested",mode.equals("clear"),"clearing",clearing);
    }
    @Override Plan layoutPlan(String layout)throws java.io.IOException{
        var tab=active!=null?active:shared;
        if(tab==null||!human()||hold||movie!=null||publicPages!=null&&active!=null||active!=null&&!tab.canSwitchLayout())
            throw new java.io.IOException("请先打开可切换模式的网页");
        return plan(tab.view.getUrl(),false,layout);
    }
    @Override void requestHistory(String direction)throws java.io.IOException{
        if(publicPages==null||hold||!human()||!access.owns(publicPages))throw new java.io.IOException("没有可用的标签");
        publicPages.requestHistory(direction);
    }
    @Override void requestReload()throws java.io.IOException{
        if(publicPages==null||hold||!human()||!access.owns(publicPages))throw new java.io.IOException("没有可刷新的网页");
        publicPages.requestReload();
    }
    @Override void blank()throws java.io.IOException{
        if(clearing)throw new java.io.IOException("浏览数据正在清除");
        // Simply show the user's existing browser. This never shares a frame or URL.
        if(!human()||owner!=null||hold||movie!=null)throw new java.io.IOException("请先结束当前网页任务");
        try{
            if(active==null){
                var fresh=new PersonalWindow(a,this);
                fresh.home("",false);tabs.add(fresh);active=fresh;
            }
            if(hidden){small=strip=false;show();}else if(strip)size(true);
            if(shell==null||!shell.isShowing())throw new java.io.IOException("未打开网页窗口");
        }catch(RuntimeException|LinkageError e){throw new java.io.IOException("打开失败，请更新系统 WebView");}
    }
    @Override boolean paused(){return hold;}
    @Override void openPersonal(){
        if(clearing){a.hint(tr("浏览数据正在清除","Clearing browsing data"));return;}
        if(!human())return;
        if(owner!=null){
            if(hidden){small=strip=false;show();}else size(false);
        }else if(access.open()){
            a.hint(a.getString(R.string.browser_wait));
        }else if(!a.operator.personalAllowed()&&!(a.operator.chatting()&&active!=null&&!access.open())){
            a.hint(tr("请先结束当前任务或外部连接。","End the active task or external connection first."));
        }else if(active!=null){
            if(hidden){small=strip=false;show();}else size(false);
        }else{small=strip=false;newPage("");}
    }
    private boolean pause(){
        if(owner==null)return a.operator.personalAllowed();
        if(hold)return true;
        if(!a.operator.canPauseWeb(owner)){
            a.hint(tr("请等当前操作完成后再暂停。","Wait for this action to finish."));return false;
        }
        if(shared==null||publicPages==null||!access.owns(publicPages)||!tabs.contains(shared))return false;
        preview.suspend();
        hold=true;owner.invalidate();
        publicPages.takeOver();
        active=shared;
        frame=null;
        preview.setImageDrawable(null);
        return true;
    }
    private void take(){
        if(active!=null||owner==null||frame==null||!pause())return;
        if(!strip)small=false;
        show();
    }
    // WebView's default JS dialogs are separate windows and do not inherit FLAG_SECURE.
    boolean pageDialog(PersonalWindow source,String url,String message,String initial,
                       android.webkit.JsResult result,boolean alert){
        boolean prompt=result instanceof android.webkit.JsPromptResult;
        if(!prompt&&!source.sensitive&&!PersonalWindow.privateUrl(url))return false;
        if(!human()||hidden||strip||active!=source||sheet!=null){result.cancel();return true;}
        String site=PersonalWindow.origin(url);
        var builder=new AlertDialog.Builder(a).setTitle(site==null?tr("网页","Web page"):site).setMessage(message);
        EditText input=prompt?new EditText(a):null;
        if(input!=null){
            input.setSaveEnabled(false);
            input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
            input.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            input.setText(initial);builder.setView(input);
        }
        if(!alert)builder.setNegativeButton(android.R.string.cancel,null);
        long doc=source.document();
        boolean[] confirmed={false};
        sheet=StudioUi.privateDialog(builder.setPositiveButton(android.R.string.ok,(d,i)->{
            if(sheet!=d||!human()||hidden||strip||active!=source||doc!=source.document())return;
            confirmed[0]=true;
            if(result instanceof android.webkit.JsPromptResult reply)reply.confirm(input.getText().toString());
            else result.confirm();
        }));
        sheet.setOnDismissListener(d->{
            if(sheet==d)sheet=null;
            if(!confirmed[0])result.cancel();
        });
        sheet.show();sheet.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
        return true;
    }
    boolean offerLink(PersonalWindow source,String url){
        if(!human()||hidden||active!=source||sheet!=null)return false;
        String site=PersonalWindow.origin(url);
        if(site==null)return false;
        sheet=StudioUi.safeDialog(new AlertDialog.Builder(a).setTitle(site)
            .setNegativeButton(android.R.string.cancel,null)
            .setPositiveButton(tr("在新标签页打开","Open in new tab"),(d,i)->{
                if(sheet==d&&!hidden&&active==source&&human())addTab(url,true);
            }),source.sensitive||PersonalWindow.privateUrl(site));
        sheet.setOnDismissListener(d->{if(sheet==d)sheet=null;});
        sheet.show();sheet.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
        return true;
    }
    private void newPage(String start){addTab(start,false);}
    private void addTab(String start,boolean follow){addTab(start,follow,false);}
    private void addTab(String start,boolean follow,boolean pc){
        boolean wasPaused=hold;
        if(!human()||!pause())return;
        PersonalWindow next;
        try{next=new PersonalWindow(a,this);}
        catch(RuntimeException|LinkageError missing){
            if(!wasPaused&&hold)show();
            a.hint(tr("请更新系统 WebView 后再打开浏览器。","Update WebView to use the browser."));return;
        }
        tabs.add(next);
        if(!follow){
            next.home(start);
            if(!start.isEmpty())small=false;
        }
        select(next);
        if(follow){
            if(pc)next.view.getSettings().setUserAgentString(dev.vklab.lab.web.BrowserTransport.DESKTOP_AGENT);
            next.view.loadUrl(start);
        }
    }
    private void select(PersonalWindow next){
        if(!human()||!tabs.contains(next))return;
        if(owner!=null&&!hold&&next==shared){show();return;}
        if(!pause())return;
        if(hold&&next!=shared)publicPages.unshare(next);
        if(active!=null)active.visible(false);
        active=next;show();
    }
    private void resume(){
        if(!human()||!hold||owner==null||!access.granted(owner))return;
        if(shared==null||publicPages==null||!tabs.contains(shared)||!access.owns(publicPages))return;
        String origin=shared.shareable();
        String approved=BrowserWindow.DEMO.equals(start())?start():PersonalWindow.origin(start());
        if(origin==null||!origin.equals(approved)){
            a.hint(tr("请完成登录或返回原站点再继续。新站点请停止任务后说「看看当前网页」。",
                "Finish sign-in or return to the approved site. For a new site, stop and ask to use the current tab."));
            return;
        }
        if(active!=null)active.visible(false);
        active=null;owner.invalidate();a.operator.returnedWeb(owner);
        hold=false;
        if(!hidden)show();
    }
    private void closeBrowser(){
        dismissSheet();
        restore=false;
        hide();
        if(access.open())access.closeWeb();
        for(var tab:tabs)tab.close();
        tabs.clear();
        active=shared=null;
        releaseShell();
    }
    private void releaseShell(){
        hide();
        restore=false;small=strip=false;
        forgetContinuation();localIds.clear();
        x=.04f;y=.24f;
        ui.root.removeOnLayoutChangeListener(layout);
        if(preview!=null)preview.suspend();
        if(content!=null)content.removeAllViews();
        if(shell!=null)shell.dismiss();
        shell=null;frame=null;preview=null;content=null;movie=null;
        head=agentBar=nav=null;audio=null;load=null;address=null;
        handle=count=add=resize=fold=end=site=hand=null;
    }
    void discard(PersonalWindow tab){
        if(shared==tab)shared=null;
        if(active==tab)active=null;
        if(lastPage==tab)lastPage=null;
        tabs.remove(tab);tab.close();
    }
    private void closeTab(PersonalWindow tab){
        boolean restore=!hidden;
        if(publicPages!=null&&publicPages.contains(tab))access.closeWeb();

        int index=tabs.indexOf(tab);if(index<0)return;
        if(lastPage==tab)lastPage=null;
        tabs.remove(index);
        tab.close();
        if(active!=tab){if(!hidden)bar();return;}
        active=null;
        if(!tabs.isEmpty()){
            active=tabs.get(Math.min(index,tabs.size()-1));
            if(hold&&active!=shared)publicPages.unshare(active);
            if(restore)show();
        }
        else if(owner!=null){access.closeWeb();}
        else releaseShell();
    }
    private void closeAllTabs(){
        boolean compact=small,folded=strip;
        float left=x,top=y;
        closeBrowser();
        small=compact;strip=folded;x=left;y=top;
        var blank=new PersonalWindow(a,this);
        blank.home("",false);
        tabs.add(blank);active=blank;show();
    }
    private void list(){list(false);}
    private void list(boolean saved){
        if(!human()||sheet!=null)return;
        var panel=ui.box(true,PANEL);
        var actions=ui.box(false,0);
        panel.addView(actions,ui.params(-1,50));
        String clear=tr("清除浏览数据…","Clear data…"),all=tr("关闭全部标签","Close all tabs");
        actions.addView(button(clear,clear,MUTED,()->{dismissSheet();clear();}),ui.weight(true,1));
        actions.addView(button(all,all,RED,()->{dismissSheet();closeAllTabs();}),ui.weight(true,1));
        var marks=store();
        java.util.List<WebBookmarks.Item> items;
        try{items=marks.all();}
        catch(java.io.IOException bad){a.hint(bad.getMessage());items=java.util.List.of();}
        var switcher=ui.box(false,0);panel.addView(switcher,ui.params(-1,46));
        String pages=tr("标签页 ","Tabs ")+tabs.size(),stars=tr("★ 书签 ","★ Bookmarks ")+items.size();
        switcher.addView(button(pages,pages,saved?MUTED:MINT,()->{if(saved){dismissSheet();list(false);}}),ui.weight(true,1));
        switcher.addView(button(stars,stars,saved?MINT:MUTED,()->{if(!saved){dismissSheet();list(true);}}),ui.weight(true,1));
        var current=selectedTab();
        String urlNow=current==null?null:current.view.getUrl();
        String favorite=tr("☆ 收藏当前网页","☆ Bookmark current page");
        var save=button(favorite,favorite,MINT,()->{
            if(current!=selectedTab()||current==null||!java.util.Objects.equals(urlNow,current.view.getUrl()))return;
            try{marks.add(current);dismissSheet();list(true);}
            catch(java.io.IOException bad){a.hint(bad.getMessage());}
        });
        save.setEnabled(current!=null&&WebBookmarks.address(urlNow)!=null);
        if(!save.isEnabled())save.setTextColor(MUTED);
        panel.addView(save,ui.params(-1,44));
        var rows=ui.box(true,PANEL);
        var scroll=new ScrollView(a);scroll.addView(rows);
        scroll.setId(R.id.browser_tab_list);scroll.setVerticalScrollBarEnabled(true);
        panel.addView(scroll,new LinearLayout.LayoutParams(-1,-2,1));
        if(saved){
            if(items.isEmpty())rows.addView(ui.label(tr("还没有书签","No bookmarks yet"),14,MUTED,false),ui.params(-1,52));
            for(var mark:items){
                var row=ui.box(false,0);rows.addView(row,ui.params(-1,64));
                var item=button(mark.name(),tr("在新标签打开 ","Open in new tab ")+mark.name(),INK,()->{
                    dismissSheet();addTab(mark.url(),true,mark.desktop());
                });
                item.setAutoSizeTextTypeWithDefaults(TextView.AUTO_SIZE_TEXT_TYPE_NONE);
                item.setSingleLine(false);item.setMaxLines(2);item.setTextSize(14);item.setEllipsize(android.text.TextUtils.TruncateAt.END);
                item.setText(String.format(java.util.Locale.ROOT,"%s%n%s%s",mark.name(),mark.site(),
                    mark.desktop()?tr(" · 电脑版"," · Desktop"):""));
                item.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);ui.pad(item,12,0,4,0);
                row.addView(item,ui.weight(true,1));
                row.addView(button("×",tr("移除书签 ","Remove bookmark ")+mark.name(),RED,()->{
                    try{marks.remove(mark.id());dismissSheet();list(true);}
                    catch(java.io.IOException bad){a.hint(bad.getMessage());}
                }),ui.params(50,50));
            }
        }else for(PersonalWindow tab:tabs){
            var row=ui.box(false,0);rows.addView(row,ui.params(-1,54));
            String name=(tab==active?"●  ":"")+(tab==shared?"AI  ·  "+start():
                tab.blankTab()||tab.title.isBlank()?tr("新标签页","New tab"):tab.title);
            var item=button(name,name,tab==active?MINT:INK,()->{dismissSheet();select(tab);});
            item.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);ui.pad(item,12,0,4,0);
            item.setAutoSizeTextTypeWithDefaults(TextView.AUTO_SIZE_TEXT_TYPE_NONE);
            item.setTextSize(14);item.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.addView(item,ui.weight(true,1));
            row.addView(button("×",tr("关闭这个标签","Close this tab"),RED,()->{
                dismissSheet();closeTab(tab);
            }),ui.params(50,50));
        }
        var tab=active;
        if(!saved&&owner==null&&tab!=null&&tab.canSwitchLayout()){
            long document=tab.document();
            String url=tab.view.getUrl();
            String mode=tab.desktop()?tr("使用手机版网站","Use mobile site"):tr("使用电脑版网站","Use desktop site");
            panel.addView(button(mode,mode,INK,()->{
                dismissSheet();
                if(human()&&owner==null&&active==tab&&document==tab.document()&&url.equals(tab.view.getUrl()))
                    tab.switchLayout();
            }),ui.params(-1,48));
        }
        boolean privateList=saved?!items.isEmpty():tabs.stream().anyMatch(page->!page.blankTab());
        sheet=StudioUi.safeDialog(new AlertDialog.Builder(a)
            .setView(panel).setNegativeButton(android.R.string.cancel,null),privateList);
        sheet.setOnDismissListener(d->{if(sheet==d)sheet=null;});sheet.show();
    }
    private void dismissSheet(){
        var dialog=sheet;sheet=null;if(dialog!=null)dialog.dismiss();
    }
    private void clearConfirmed(){
        PersonalWindow first=tabs.get(0);
        closeBrowser();
        clearing=true;
        try{first.clear(()->clearing=false);}
        catch(RuntimeException error){clearing=false;throw error;}
    }
    private void clear(){
        if(!human()||tabs.isEmpty())return;
        sheet=StudioUi.safeDialog(new AlertDialog.Builder(a).setTitle(tr("清除浏览数据？","Clear browsing data?"))
            .setMessage(tr("会关闭全部标签、清除站点数据并退出这里的网站账号。书签保留。","Closes all tabs, clears site data and signs you out. Bookmarks are kept."))
            .setNegativeButton(android.R.string.cancel,null)
            .setPositiveButton(android.R.string.ok,(d,i)->{
                if(!human()||tabs.isEmpty())return;
                clearConfirmed();
            }),false);
        sheet.setOnDismissListener(d->{if(sheet==d)sheet=null;});
        sheet.show();sheet.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
    }
    @Override void finished(){
        if(preview!=null)preview.suspend();
        if(publicPages!=null)publicPages.takeOver();
        publicPages=null;
        if(owner==null&&shared==null)return;
        if(active==null)active=shared!=null&&tabs.contains(shared)?shared:tabs.isEmpty()?null:tabs.get(tabs.size()-1);
        owner=null;shared=null;hold=false;frame=null;
        if(preview!=null)preview.setImageDrawable(null);
        if(!hidden){
            if(active!=null&&human())show();else{restore=active!=null;hide();}
        }
    }
    @Override void reset(){
        forgetContinuation();dismissSheet();finished();
        // Revocation also happens when a task ends in the foreground. Only pause
        // an ordinary tab on Activity backgrounding, keeping the selected tab.
        if(!a.foreground()&&!hidden){restore=active!=null;hide();}
    }
    @Override void destroy(){
        hide();reset();
        for(var t:tabs)t.close();
        tabs.clear();active=null;releaseShell();
    }
}
