package dev.vklab.lab;

import android.app.UiAutomation;
import android.app.appfunctions.*;
import android.app.appsearch.GenericDocument;
import android.os.CancellationSignal;
import android.os.OutcomeReceiver;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.text.Spanned;
import android.text.style.ImageSpan;
import android.widget.LinearLayout;
import android.widget.TextView;
import static dev.vklab.lab.StudioAiChecks.check;
import static dev.vklab.lab.StudioAiChecks.field;
import static dev.vklab.lab.Protocol.obj;

/** Exercise budgets without changing real grants, approval mode or user preferences. */
final class CommonSettingsChecks {
    private final StudioAiChecks test;
    CommonSettingsChecks(StudioAiChecks test){this.test=test;}

    // Exercise platform discovery and argument validation only. Neither call can request a grant.
    @android.annotation.TargetApi(36)
    private static void checkTapEndpoint(StudioActivity a)throws Exception{
        check(!a.deviceActive(),"requires an idle editor");
        for(boolean valid:new boolean[]{false,true}){
            var args=new GenericDocument.Builder<>("","","params").setPropertyLong("x",500).setPropertyLong("y",500)
                .setPropertyLong("x2",800).setPropertyLong("y2",valid?400:1001).build();
            var request=new ExecuteAppFunctionRequest.Builder(a.getPackageName(),StudioFunctions.PREFIX+"tap")
                .setParameters(args).build();
            var result=new CompletableFuture<Integer>();
            a.getSystemService(AppFunctionManager.class).executeAppFunction(request,Runnable::run,new CancellationSignal(),
                new OutcomeReceiver<>(){
                    public void onResult(ExecuteAppFunctionResponse response){result.complete(-1);}
                    public void onError(AppFunctionException e){result.complete(e.getErrorCode());}
                });
            int code=result.get(6,TimeUnit.SECONDS);
            check(code==(valid?AppFunctionException.ERROR_DENIED:AppFunctionException.ERROR_INVALID_ARGUMENT),
                "AppFunctions tap rejection "+code);
        }
    }
    static void background(StudioAiChecks test,StudioActivity a,boolean enabled)throws Exception{
        setting(test,a,R.string.settings_background_tasks,enabled);
    }
    static void awake(StudioAiChecks test,StudioActivity a,boolean enabled)throws Exception{
        setting(test,a,R.string.settings_keep_awake,enabled);
    }
    private static void setting(StudioAiChecks test,StudioActivity a,int title,boolean enabled)throws Exception{
        var dialog=general(test,a);
        var decor=dialog.getWindow().getDecorView();
        var toggle=(android.widget.CheckBox)decor.findViewWithTag(title);
        check(toggle!=null&&toggle.getFilterTouchesWhenObscured()&&!CaptureChecks.protectedWindow(dialog.getWindow()),
            "settings protection");
        test.runOnMainSync(()->toggle.requestRectangleOnScreen(new Rect(0,0,toggle.getWidth(),toggle.getHeight()),true));
        test.waitForUiFrame();
        boolean bg=title==R.string.settings_background_tasks;
        boolean before=bg?StudioActivity.keepAwake(a):StudioActivity.backgroundTasks(a);
        var panel=a.feedbackPanel();
        boolean effective=StudioActivity.backgroundTasks(a)&&(panel.backgroundSession()<0||panel.planBackground());
        check(toggle.isChecked()==(bg?effective:StudioActivity.keepAwake(a)),"settings readback");
        if(toggle.isChecked()!=enabled)test.tapView(toggle);
        test.awaitUi(()->toggle.isChecked()==enabled&&(bg?StudioActivity.backgroundTasks(a)&&
                (panel.backgroundSession()<0||panel.planBackground()):StudioActivity.keepAwake(a))==enabled,
            "persist "+a.getString(title));
        check((bg?StudioActivity.keepAwake(a):StudioActivity.backgroundTasks(a))==before,"independent switches");
        test.tapView(dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE));
        test.awaitUi(()->!dialog.isShowing()&&a.hasWindowFocus(),"close settings");
        test.waitForUiFrame();
    }
    static android.app.AlertDialog general(StudioAiChecks test,StudioActivity a)throws Exception{
        var entry=((LinearLayout)field(a.feedbackPanel(),"routes")).getChildAt(3);
        test.awaitUi(()->a.hasWindowFocus()&&entry.isShown()&&entry.isEnabled()&&!entry.isLayoutRequested(),"General settings");
        test.waitForUiFrame();
        test.tapView(entry);
        test.awaitUi(()->!a.hasWindowFocus(),"General dialog");
        var dialog=(android.app.AlertDialog)field(a,"general");
        check(dialog!=null&&entry.getFilterTouchesWhenObscured(),"protected human entry");
        var decor=dialog.getWindow().getDecorView();
        test.awaitUi(()->decor.hasWindowFocus()&&decor.isShown(),"settings focus");
        var policy=(TextView)decor.findViewWithTag(R.string.ui_approval_mode);
        check(policy!=null&&policy.getFilterTouchesWhenObscured()&&policy.getText().toString().contains(
            a.getString(a.approvalMode()==Approval.MANUAL?R.string.ui_manual:R.string.ui_approval_auto_short)),
            "shared policy mode");
        return dialog;
    }
    static void languages(StudioAiChecks test,StudioActivity a)throws Exception{
        var manager=a.getSystemService(android.app.LocaleManager.class);
        var original=manager.getApplicationLocales();
        var ui=a.deviceUi();
        try{
            for(String target:new String[]{"zh","en","zh"}){
                String from=a.language();
                test.awaitUi(()->ui.bridge.isShown()&&a.hasWindowFocus()&&!ui.bridge.isLayoutRequested(),"language menu");
                test.waitForUiFrame();
                test.tapView(ui.bridge);
                test.awaitUi(()->!a.hasWindowFocus()&&a.controls.focusedWindow()!=null,"language card");
                test.waitForUiFrame();
                var hits=new java.util.ArrayList<android.view.View>();
                String label="语言 / Language";
                test.runOnMainSync(()->a.controls.focusedWindow().findViewsWithText(hits,label,android.view.View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION));
                check(hits.size()==1,"one bilingual language action");
                var card=(TextView)hits.get(0);
                check(label.contentEquals(card.getText())&&card.getLayout().getEllipsisCount(0)==0,"unabridged language label");
                int lines=card.getLineCount();
                test.checkpoint("language card dp="+a.getResources().getConfiguration().screenWidthDp+" lines="+lines);
                test.press(label);
                var auto=test.getUiAutomation();
                boolean visible=false;
                for(int retry=0;retry<40&&!visible;retry++){
                    Thread.sleep(100);
                    var root=auto.getRootInActiveWindow();
                    visible=root!=null&&!root.findAccessibilityNodeInfosByText(label).isEmpty()
                        &&!root.findAccessibilityNodeInfosByText("简体中文").isEmpty()
                        &&!root.findAccessibilityNodeInfosByText("English").isEmpty();
                }
                check(visible,"bilingual title and native names");
                test.press(target.equals("en")?"English":"简体中文");
                test.awaitUi(()->a.hasWindowFocus()&&a.language().equals(target)
                    &&a.getResources().getBoolean(R.bool.english_ui)==target.equals("en")
                    &&(target.equals("en")?"Projects":"工程").contentEquals(ui.tools.getChildAt(0).getContentDescription()),"localized tabs "+target);
                test.checkpoint("language "+from+" -> "+target);
            }
        }finally{
            test.runOnMainSync(()->manager.setApplicationLocales(original));
            test.awaitUi(()->original.equals(manager.getApplicationLocales()),"restore language");
        }
    }
    static void options(StudioAiChecks test,StudioActivity a)throws Exception{
        var ui=a.deviceUi();
        int[] titles={R.string.ui_vulkan_support,R.string.ui_openxr_support,R.string.language,R.string.ui_about_app,
            R.string.build_force_run,R.string.git_title,R.string.browser_personal,R.string.feedback_title};
        var cards=new TextView[titles.length];
        for(int pass=0;pass<2;pass++){
            test.awaitUi(()->a.hasWindowFocus()&&ui.bridge.isShown()&&ui.bridge.isEnabled(),"global options button");
            test.tapView(ui.bridge);
            test.awaitUi(()->!a.hasWindowFocus()&&a.controls.focusedWindow()!=null,"global options");
            test.waitForUiFrame();
            test.runOnMainSync(()->{
                var root=a.controls.focusedWindow();
                var colors=new java.util.HashSet<Integer>();
                for(int i=0;i<titles.length;i++){
                    var hits=new java.util.ArrayList<android.view.View>();
                    String name=a.getString(titles[i]);
                    root.findViewsWithText(hits,name,android.view.View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
                    check(hits.size()==1&&hits.get(0) instanceof TextView,"menu card "+name);
                    var card=cards[i]=(TextView)hits.get(0);
                    var layout=card.getLayout();
                    check(card.isEnabled()&&card.isClickable()&&card.getHeight()>=ui.dp(48)&&layout!=null&&
                        layout.getHeight()<=card.getHeight()-card.getPaddingTop()-card.getPaddingBottom(),"card bounds "+name);
                    for(int line=0;line<layout.getLineCount();line++)
                        check(layout.getEllipsisCount(line)==0,"shortened menu title "+name);
                    var icon=card.getCompoundDrawablesRelative()[0];
                    check(icon instanceof StudioGlyph&&!icon.getBounds().isEmpty(),"missing menu icon "+name);
                    colors.add(((StudioGlyph)icon).ink.getColor());
                    if(i%2==1)check(cards[i-1].getParent()==card.getParent()&&cards[i-1].getRight()<card.getLeft()
                        &&Math.abs(cards[i-1].getWidth()-card.getWidth())<=1,"two separate columns");
                    else if(i>0)check(((LinearLayout)cards[i-2].getParent()).getBottom()<((LinearLayout)card.getParent()).getTop(),
                        "separate menu rows");
                }
                check(colors.size()>=4,"menu icon colors");
            });
            if(pass==0){
                test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
                test.awaitUi(a::hasWindowFocus,"cancel options");
            }
        }
        var about=cards[3];
        test.runOnMainSync(()->about.requestRectangleOnScreen(new Rect(0,0,about.getWidth(),about.getHeight()),true));
        test.waitForUiFrame();
        test.tapView(about);
        test.awaitUi(()->{
            var root=a.controls.focusedWindow();
            if(root==null||about.isAttachedToWindow())return false;
            var hits=new java.util.ArrayList<android.view.View>();
            root.findViewsWithText(hits,a.getString(R.string.codex_licenses),android.view.View.FIND_VIEWS_WITH_TEXT);
            return !hits.isEmpty();
        },"About via menu card");
        test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        test.awaitUi(a::hasWindowFocus,"close About");
        test.checkpoint("8 accessible cards, two columns, four rows, icons, Back and About at "+
            a.getResources().getConfiguration().screenWidthDp+"dp");
    }
    private static void fits(TextView button){
        var rect=new Rect();
        check(button.getGlobalVisibleRect(rect)&&rect.width()==button.getWidth()&&rect.height()==button.getHeight()
            &&button.getLineCount()==1&&button.getLayout().getEllipsisCount(0)==0,
            "clipped "+button.getContentDescription());
    }
    private android.view.View consoleChoice(StudioActivity a,StudioUi ui,int id)throws Exception{
        test.awaitUi(()->a.hasWindowFocus()&&ui.consoleTab.isShown()&&!ui.consoleTab.isLayoutRequested(),"console tab");
        test.tapView(ui.consoleTab);
        test.awaitUi(()->ui.consolePage&&!a.hasWindowFocus(),"one tap opens console and menu");
        var menu=(android.widget.PopupWindow)field(ui,"consoleMenu");
        var scroll=(android.widget.ScrollView)menu.getContentView();
        var box=(LinearLayout)scroll.getChildAt(0);
        var rows=new LinearLayout[2];
        test.awaitUi(()->{
            if(!menu.isShowing()||!box.hasWindowFocus()||box.getChildCount()!=3)return false;
            for(int i=0;i<2;i++){
                rows[i]=(LinearLayout)box.getChildAt(i+1);
                if(!rows[i].isShown()||!rows[i].getGlobalVisibleRect(new Rect()))return false;
            }
            return true;
        },"console caption, output and terminal rows");
        test.runOnMainSync(()->{
            check(a.getString(R.string.ui_console).contentEquals(((TextView)box.getChildAt(0)).getText()),"console caption");
            for(int i=0;i<2;i++){
                var row=rows[i];
                var name=(TextView)row.getChildAt(0);
                boolean selected=ui.commandsVisible()==(i==1);
                check(row.isClickable()&&row.isSelected()==selected&&row.getHeight()==ui.dp(48)
                    &&a.getString(i==0?R.string.cli_output:R.string.cli_title).contentEquals(row.getContentDescription())
                    &&name.getCompoundDrawables()[0]!=null&&row.getChildCount()==(selected?2:1),"console choices and checkmark");
                fits(name);
            }
        });
        return rows[id-1];
    }
    private void consoleMenu(StudioActivity a,StudioUi ui)throws Exception{
        var input=ui.commands.input;
        var transcript=(TextView)field(ui.commands,"transcript");
        var output=ui.console.getText().toString();
        check(!ui.consolePage,"start from editor");
        consoleChoice(a,ui,1);
        test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        test.awaitUi(()->a.hasWindowFocus()&&ui.terminal.isShown()&&!ui.commandsVisible(),"cancel leaves program output");
        test.tapView(consoleChoice(a,ui,2));
        test.awaitUi(()->a.hasWindowFocus()&&input.isShown()&&input.hasFocus(),"selected terminal");
        test.runOnMainSync(()->input.setText("pwd"));
        var before=transcript.getText().toString();
        test.waitForUiFrame();
        test.tapView(ui.code);
        test.awaitUi(()->!ui.consolePage&&!ui.ime&&ui.editor.isShown(),"back to code");
        var row=consoleChoice(a,ui,1);
        check(ui.commandsVisible()&&"pwd".contentEquals(input.getText()),"restored terminal and unsent draft");
        test.tapView(row);
        test.awaitUi(()->a.hasWindowFocus()&&ui.terminal.isShown()&&!ui.commandsVisible(),"selected output");
        check(output.contentEquals(ui.console.getText())&&before.contentEquals(transcript.getText())&&
            "pwd".contentEquals(input.getText()),"console contents changed or command ran");
        test.tapView(ui.code);
        test.awaitUi(()->!ui.consolePage,"return to editor");
        test.checkpoint("one tap opens console and both choices, Back, terminal, code, retained draft, output");
    }
    void controls(Context ctx)throws Exception{
        check("dev.vklab.lab.drivers.lab30".equals(ctx.getPackageName())&&"x86_64".equals(android.os.Build.SUPPORTED_ABIS[0])
            &&!new ChatGptAuth(ctx).signedIn(),"test emulator only");
        var a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            var ui=a.deviceUi();
            test.awaitUi(()->a.foreground()&&a.hasWindowFocus()&&ui.tools.isShown(),"editor");
            check(a.current().onDevice(),"requires a local project");
            test.tapView(ui.tools.getChildAt(0));
            test.awaitUi(()->ui.onPage(StudioUi.Page.PROJECTS),"project page");
            LibraryChecks.projectActions(test,a);
            test.tapView(ui.tools.getChildAt(2));
            test.awaitUi(()->ui.onPage(StudioUi.Page.CODE),"code page");
            consoleMenu(a,ui);
        }finally{test.runOnMainSync(a::finish);}
    }
    void run(Context ctx)throws Exception{
        SharedChecks.run();
        var catalog=StudioActions.catalog(true);
        check(!catalog.getJSONObject("run").getJSONObject("properties").has("x")
            &&StudioActions.catalog(false).getJSONObject("run").getJSONObject("properties").has("x2"),"async run schema");
        var props=catalog.getJSONObject("tap").getJSONObject("properties");
        check(props.has("x2")&&props.has("endY2")&&props.has("durationMs"),"external tap schema");
        for(var invalid:java.util.List.of(obj("x2",2),obj("endX2",0,"endY2",0),obj("x2",-1,"y2",26),
                obj("x2",900,"y2",1001),obj("durationMs",5001))){
            invalid.put("action","tap").put("x",0).put("y",0);
            try{StudioActions.parse(invalid.toString());throw new AssertionError("accepted "+invalid);}
            catch(java.io.IOException expected){}
        }
        check("x86_64".equals(android.os.Build.SUPPORTED_ABIS[0]),"use phone AVD");
        ApiChecks.catalogContracts();
        var a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        var ui=(StudioUi)field(a,"ui");
        var panel=field(field(a,"assistant"),"codex");
        var approval=a.approvalMode();
        var auto=test.getUiAutomation();
        try{
            test.awaitUi(()->a.foreground()&&a.hasWindowFocus(),"foreground");
            if(android.os.Build.VERSION.SDK_INT>=36)checkTapEndpoint(a);
            test.runOnMainSync(a::options);
            test.waitForUiFrame();
            var options=auto.getRootInActiveWindow();
            check(options!=null&&!options.findAccessibilityNodeInfosByText(a.getString(R.string.ui_about_app)).isEmpty()
                &&!options.findAccessibilityNodeInfosByText(a.getString(R.string.build_force_run)).isEmpty()
                &&options.findAccessibilityNodeInfosByText("Task limits").isEmpty()
                &&options.findAccessibilityNodeInfosByText("任务限制").isEmpty(),"redundant overflow entry");
            test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
            test.awaitUi(a::hasWindowFocus,"menu closed");
            test.runOnMainSync(a::ai);
            test.runOnMainSync(a::hideKeyboard);
            test.awaitUi(()->!ui.ime&&a.hasWindowFocus(),"keyboard dismissed before rotation");
            var tabs=(LinearLayout)field(panel,"routes");
            for(int turn:new int[]{0,1,0}){
                check(auto.setRotation(turn),"rotation");
                test.awaitUi(()->ui.wide==(turn==1)&&ui.tools.getHeight()>0&&!ui.body.isLayoutRequested(),"layout");
                var mode=(TextView)field(panel,"modePicker");
                test.awaitUi(()->{
                    var bounds=new Rect();
                    return !ui.ime&&a.hasWindowFocus()&&!mode.isLayoutRequested()&&mode.getGlobalVisibleRect(bounds)
                        &&bounds.width()==mode.getWidth()&&bounds.height()==mode.getHeight();
                },"mode picker after IME and rotation");
                test.uiScreen("general-"+turn);
                test.runOnMainSync(()->{
                    check(tabs.getChildCount()==6,"AI toolbar");
                    for(int i=0;i<6;i++)fits((TextView)tabs.getChildAt(i));
                    if(turn==0)check(ui.tools.getHeight()==ui.dp(48),"bottom navigation height");
                    for(int i=0;i<4;i++){
                        var tab=(TextView)ui.tools.getChildAt(i);
                        fits(tab);
                        check(turn==1?tab.getCompoundDrawables()[1]!=null:
                            tab.getText() instanceof Spanned text&&text.getSpans(0,text.length(),ImageSpan.class).length==1,
                            "wrong navigation layout");
                    }
                });
                var picker=(TextView)field(panel,"modePicker");
                var model=(TextView)field(panel,"modelPicker");
                var head=(LinearLayout)field(panel,"head");
                test.runOnMainSync(()->{
                    fits(picker);
                    check(picker.getParent()==head&&model.getParent()==head&&
                        head.indexOfChild(model)==head.indexOfChild(picker)+1,
                        "expected a single Chat/Agent picker beside the model");
                    picker.performClick();
                });
                var menu=(android.widget.PopupWindow)field(field(panel,"menus"),"popup");
                check(menu!=null&&menu.isShowing(),"mode menu absent at rotation "+turn);
                // Back can reach the activity before the focusable popup takes window focus.
                test.awaitUi(()->menu.getContentView().hasWindowFocus(),"mode menu focus "+turn);
                test.waitForUiFrame();
                var modes=auto.getRootInActiveWindow();
                check(modes!=null&&modes.findAccessibilityNodeInfosByText("任务上限").isEmpty()&&
                    modes.findAccessibilityNodeInfosByText("Task limits").isEmpty(),"retired task setting");
                test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
                test.awaitUi(()->!menu.isShowing()&&a.hasWindowFocus(),"mode menu closed "+turn);
                test.checkpoint("mode menu opened and closed with Back at rotation "+turn);
            }
            test.press(a.getString(R.string.ui_built_in_ai));
            test.uiScreen("provider-list");
            test.press("OpenAI");test.uiScreen("openai-access");
            test.press("API Key");
            check(ApiVendor.selected==ApiVendor.OPENAI,"API Key branch");
            test.press("OpenAI API"+a.getString(R.string.ui_settings));
            check(auto.getRootInActiveWindow().findAccessibilityNodeInfosByText("输入和附图限制").isEmpty(),"duplicate limits");
            if(BuildConfig.CHATGPT_PLAN){
                test.press(a.getString(R.string.ai_use_chatgpt));
                check(ApiVendor.selected==null,"ChatGPT branch");
                test.press("ChatGPT"+a.getString(R.string.ui_settings));test.uiScreen("chatgpt-settings");
                test.press(a.getString(R.string.ai_use_api));
                check(ApiVendor.selected==ApiVendor.OPENAI,"switch to API");
            }else{
                check(auto.getRootInActiveWindow().findAccessibilityNodeInfosByText(a.getString(R.string.ai_use_chatgpt)).isEmpty(),
                    "no plan switch");
                test.press(a.getString(R.string.ui_cancel));
            }
            new ApiChecks(test).catalogPicker(a,(CodexPanel)panel);
            if(BuildConfig.CHATGPT_PLAN){
                test.press(a.getString(R.string.ui_built_in_ai));test.press("OpenAI");test.press(a.getString(R.string.ui_chatgpt_sign_in));
                check(ApiVendor.selected==null,"restore ChatGPT");
            }
            var modePicker=(android.view.View)field(panel,"modePicker");
            check(!modePicker.isLongClickable(),"obsolete hidden menu");
            check(approval==a.approvalMode(),"settings changed");
            for(int i=0;i<4;i++){
                int index=i;
                test.runOnMainSync(()->ui.tools.getChildAt(index).performClick());
                test.awaitUi(()->ui.onPage(StudioUi.Page.values()[index]),"navigation "+i);
            }
        }finally{
            test.runOnMainSync(a::finish);
            auto.setRotation(UiAutomation.ROTATION_UNFREEZE);
        }
    }
}
