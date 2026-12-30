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
    private static void fits(TextView button){
        var rect=new Rect();
        check(button.getGlobalVisibleRect(rect)&&rect.width()==button.getWidth()&&rect.height()==button.getHeight()
            &&button.getLineCount()==1&&button.getLayout().getEllipsisCount(0)==0,
            "clipped "+button.getContentDescription());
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
            var tabs=(LinearLayout)field(panel,"routes");
            for(int turn:new int[]{0,1,0}){
                check(auto.setRotation(turn),"rotation");
                test.awaitUi(()->ui.wide==(turn==1)&&ui.tools.getHeight()>0&&!ui.body.isLayoutRequested(),"layout");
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
                test.waitForUiFrame();
                var modes=auto.getRootInActiveWindow();
                check(modes!=null&&modes.findAccessibilityNodeInfosByText("任务上限").isEmpty()&&
                    modes.findAccessibilityNodeInfosByText("Task limits").isEmpty(),"retired task setting");
                test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
                test.awaitUi(a::hasWindowFocus,"mode menu closed");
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
