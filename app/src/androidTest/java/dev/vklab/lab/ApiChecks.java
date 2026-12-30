package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.security.cert.Certificate;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.HttpsURLConnection;
import org.json.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioAiChecks.*;
import static dev.vklab.lab.ModelProvider.*;

/** Entirely synthetic. Both the direct contract and the full Agent UI use in-memory HTTPS. */
final class ApiChecks extends ProviderContract {
    private final StudioAiChecks test;
    StudioActivity activity;
    CodexPanel panel;
    private final List<Mock> posts=new CopyOnWriteArrayList<>();
    ApiChecks(StudioAiChecks test){this.test=test;}
    void click(String id)throws Exception{
        View v=(View)field(panel,id);
        test.runOnMainSync(v::performClick);test.waitForIdleSync();
    }
    void switchTo(String label)throws Exception{
        click("builtinTab");
        if(label.equals("ChatGPT")||label.equals("OpenAI")){
            test.press("OpenAI");test.press(label.equals("ChatGPT")?"ChatGPT 登录":"API Key");
        }else test.press(label);
    }
    private static final String GENERATED="int main(){return 17;}";
    private volatile boolean preview;
    void enterKey()throws Exception{
        click("account");
        var dialog=(AlertDialog)field(panel,"popup");
        check((dialog.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)!=0,"insecure settings");
        test.runOnMainSync(()->{
            var views=new ArrayList<View>();dialog.getWindow().getDecorView().addFocusables(views,View.FOCUS_FORWARD);
            var input=(EditText)views.stream().filter(v->v instanceof EditText).findFirst().orElseThrow();
            check(!input.isSaveEnabled(),"saved key");input.setText(KEY+"ui");
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
        test.waitForIdleSync();
    }
    private void openAi()throws Exception{
        test.runOnMainSync(()->{
            activity.example("ondevice/hello","PrivateFixture","");
            try{((StudioUi)field(activity,"ui")).editor.getText().append("\n// private-marker-168");}
            catch(Exception e){throw new AssertionError(e);}
            activity.ai();
        });
        switchTo("OpenAI");
        check(ApiVendor.selected==ApiVendor.OPENAI&&!ApiVendor.selected.ready(),"OpenAI selection");
        click("modelPicker");
        var models=((AlertDialog)field(panel,"popup")).getListView();
        test.runOnMainSync(()->{
            check("gpt-5.4-mini".equals(models.getItemAtPosition(1)),"OpenAI model list");
            models.performItemClick(models.getChildAt(1),1,models.getItemIdAtPosition(1));
        });
        test.press("中  (medium)");
        enterKey();
        check(ApiVendor.selected.ready()&&posts.size()==2,"implicit API request");
        var history=(AiHistory)field(panel,"history");
        history.enabled(false);
        var input=(EditText)field(panel,"input");
        click("attach");test.press("当前代码");test.press("完成");
        Object transcript=field(panel,"feed");
        click("modePicker");test.press(activity.getString(R.string.ui_chat_mode));
        check(field(panel,"feed")==transcript&&((CheckBox)field(panel,"code")).isChecked(),"chat lost attachments or transcript");
        click("modePicker");test.press("Agent · Koog");
        check(panel.engine()==AgentDriver.Engine.KOOG&&field(panel,"feed")==transcript&&
            ((CheckBox)field(panel,"code")).isChecked(),"Agent lost selection, attachments or transcript");
        test.runOnMainSync(()->input.setText("test Agent"));
        click("send");test.press("允许执行");
        test.awaitUi(()->activity.operator.waiting()||!activity.operator.active(),"OpenAI Agent at step 20");
        test.runOnMainSync(()->check(posts.size()==22&&activity.operator.waiting()&&activity.operator.add("继续"),
            "could not answer at step 20, requests "+(posts.size()-2)));
        test.awaitUi(()->!activity.operator.active(),"OpenAI Agent completion");
        check(posts.size()==24,"expected 22 Agent requests");
        var agent=new JSONObject(posts.get(2).sent.toString("UTF-8"));
        check(agent.has("tools")&&agent.getString("reasoning_effort").equals("medium"),"OpenAI Agent effort");
        var firstPacket=new JSONObject(agent.getJSONArray("messages").getJSONObject(1).getString("content"));
        check(firstPacket.getJSONObject("attachments").getString("activeFile").equals("main.cpp")
            &&!firstPacket.getString("task").contains("private-marker-168")&&!posts.get(3).sent.toString("UTF-8").contains("private-marker-168")
            &&!((CheckBox)field(panel,"code")).isChecked(),"Agent first-packet attachment scope");
        int beforeChat=posts.size();
        preview=true;
        click("modePicker");test.press(activity.getString(R.string.ui_chat_mode));
        var question=(EditText)field(panel,"input");
        test.runOnMainSync(()->{
            try{for(String id:List.of("code","picture","log"))((CheckBox)field(panel,id)).setChecked(false);}
            catch(Exception e){throw new AssertionError(e);}
            question.setText("从零写一个完整工程");
        });
        click("send");
        test.awaitUi(()->{
            try{return posts.size()==beforeChat+1&&field(panel,"draft")!=null&&field(panel,"send")==null;}
            catch(Exception e){throw new AssertionError(e);}
        },"OpenAI chat preview");
        var body=new JSONObject(posts.get(beforeChat).sent.toString("UTF-8"));
        var messages=body.getJSONArray("messages");
        var instructions=messages.getJSONObject(0).getString("content");
        var data=new JSONObject(messages.getJSONObject(1).getString("content"));
        String context=data.getString("工程上下文");
        check(!body.has("tools")&&!body.toString().contains("private-marker-168")&&!body.toString().contains("PrivateFixture")
            &&!data.has("历史问答")&&!context.contains("发送时的工程与运行时状态"),"no-code attachment isolation");
        check(instructions.startsWith(SharePrompt.INTRO)&&instructions.contains("\"action\":\"project\"")
            &&instructions.contains("studio_files.hpp")&&context.contains("最小文件示例")&&context.contains("studio_main")
            &&!context.contains("请交付完整工程文件"),"no-code preview format");
        test.runOnMainSync(()->check(activity.current().source().contains("private-marker-168"),"automatic overwrite"));
        test.press("丢弃");
        check(field(panel,"draft")==null&&(boolean)field(panel,"previewOnly")&&field(panel,"send")!=null
            &&!((CheckBox)field(panel,"code")).isChecked()&&posts.size()==beforeChat+1,"discard left a preview");
        var retry=(EditText)field(panel,"input");
        test.runOnMainSync(()->{
            check(activity.current().source().contains("private-marker-168"),"discard changed editor");
            retry.setText("再生成一次");
        });
        click("send");
        test.awaitUi(()->{
            try{return posts.size()==beforeChat+2&&field(panel,"draft")!=null&&field(panel,"send")==null;}
            catch(Exception e){throw new AssertionError(e);}
        },"new chat preview");
        test.press("应用到编辑器");test.press("仅载入");
        test.runOnMainSync(()->check(activity.current().source().equals(GENERATED),"manual preview apply"));
        test.runOnMainSync(activity::ai);
        check((boolean)field(panel,"previewOnly")&&field(panel,"draft")==null&&
            !((CheckBox)field(panel,"code")).isChecked(),"applying preview lost mode or retained attachments");
        click("exchangeTab");switchTo("OpenAI");
        check((boolean)field(panel,"previewOnly"),"share changed chat mode");
        test.runOnMainSync(()->{activity.example("ondevice/hello","Other","");activity.ai();});
        check((boolean)field(panel,"previewOnly")&&posts.size()==beforeChat+2,"project switch lost chat mode or sent a request");
        history.clear();
    }
    Context signedOut(){
        Context ctx=test.getTargetContext();
        check("x86_64".equals(Build.SUPPORTED_ABIS[0])&&Build.MODEL.contains("sdk_gphone")&&
            !new ChatGptAuth(ctx).signedIn(),"dedicated signed-out AVD only");
        return ctx;
    }
    void catalogPicker(StudioActivity a,CodexPanel view)throws Exception{
        panel=view;
        var f=CodexPanel.class.getDeclaredField("builtin");f.setAccessible(true);
        var old=(AiMenus.Provider)f.get(panel);
        var vendor=ApiVendor.OPENAI;
        var gets=new java.util.concurrent.atomic.AtomicInteger();
        check(ApiVendor.selected==vendor&&!vendor.ready(),"unexpected account");
        String model="gpt-fixture";
        try{
            var fake=new AiMenus.Provider(old.name(),events->new ApiProvider(vendor,events,url->{
                int n=gets.incrementAndGet();
                var row=obj("id",model,"supported_reasoning_efforts",new JSONArray().put("low").put("high"));
                var page=obj("data",new JSONArray().put(obj("id",vendor.ids.get(0))).put(row));
                var mock=new Mock(url,page.toString(),false);
                if(n==3)mock.status=503;
                return mock;
            }),old.settings());
            vendor.configure(KEY+"picker");
            f.set(panel,fake);
            click("modelPicker");
            test.awaitUi(()->!panel.busy(),"model refresh");
            test.uiScreen("model-list");
            test.press(a.getString(R.string.ai_refresh_models));
            test.awaitUi(()->gets.get()==2&&!panel.busy(),"manual refresh");
            test.press(model);
            test.uiScreen("model-effort");
            test.press(a.getString(R.string.ui_high)+"  (high)");
            Selection selected=(Selection)field(panel,"selection");
            check(selected.slug().equals(model)&&selected.effort().equals("high"),"catalog choice");
            click("modelPicker");
            test.awaitUi(()->gets.get()==3&&!panel.busy(),"catalog fallback");
            var dialog=(AlertDialog)field(panel,"popup");
            check(dialog.getListView().getCount()==3,"did not reuse cached models");
            test.runOnMainSync(()->dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick());
            check(selected.equals(field(panel,"selection")),"refresh overwrote selection");
        }finally{
            f.set(panel,old);
            vendor.configure(null);
        }
        test.waitForIdleSync();
    }
    void launch(Context ctx)throws Exception{
        activity=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        test.waitForIdleSync();
        panel=(CodexPanel)field(field(activity,"assistant"),"codex");
    }
    void run()throws Exception{
        Context ctx=signedOut();
        URL.setURLStreamHandlerFactory(protocol->!"https".equals(protocol)?null:new URLStreamHandler(){
            protected URLConnection openConnection(URL url)throws IOException{
                try{
                    var vendor=ApiVendor.selected;
                    check(url.getHost().equals(vendor.host),"wrong endpoint");
                    String answer=preview?obj("action","cpp","name","Generated","files",new JSONArray().put(
                        obj("path","main.cpp","source",GENERATED))).toString():posts.isEmpty()?"{\"action\":\"fps\",\"value\":30}":DONE;
                    if(vendor==ApiVendor.OPENAI&&!preview){
                        int step=posts.size()-1;
                        if(step==20)answer=obj("action","ask_user","message","要继续吗？").toString();
                        else if(step<22)answer=obj("action","read","path","main.cpp","offset",step,"limit",1).toString();
                    }
                    Mock mock=new Mock(url,wire(vendor,answer,!preview),posts.isEmpty());
                    posts.add(mock);return mock;
                }catch(Exception e){throw new IOException();}
            }
        });
        for(var vendor:ApiVendor.values())contract(vendor);
        ApiVendor.CLAUDE.configure(KEY+"ui");
        new AiHistory(ctx,ApiVendor.CLAUDE).enabled(false);
        ApiVendor.CLAUDE.configure(null);
        launch(ctx);
        int rate=activity.ratePreference();
        try{
            test.runOnMainSync(()->{activity.setRate(60);activity.ai();});
            click("builtinTab");test.uiScreen("providers");test.press("Claude");
            check(ApiVendor.selected==ApiVendor.CLAUDE,"selection");
            click("modelPicker");test.press("claude-haiku-5-5");
            enterKey();
            check(posts.isEmpty()&&ApiVendor.selected.ready(),"implicit request");
            var history=(AiHistory)field(panel,"history");
            check(!history.enabled(),"restored key re-enabled history");
            check(((Selection)field(panel,"selection")).slug().equals("claude-haiku-5-5"),"lost preselected model");
            history.enabled(true);
            test.uiScreen("claude");
            var input=(EditText)field(panel,"input");
            test.runOnMainSync(()->input.setText("offline test"));
            click("send");test.press("允许执行");
            test.awaitUi(()->posts.size()==1,"synthetic agent POST");
            check(posts.get(0).entered.await(3,TimeUnit.SECONDS),"waiting for first response");
            String first=posts.get(0).sent.toString("UTF-8");
            check(new JSONObject(first).get("system").toString().contains(SharePrompt.INTRO.lines().findFirst().orElseThrow())&&first.contains("vrAvailable")&&first.contains("spatialAvailable"),"first Agent request");
            test.runOnMainSync(()->activity.startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));
            test.awaitUi(()->!activity.foreground(),"background");
            posts.get(0).gate.countDown();Thread.sleep(750);
            check(activity.ratePreference()==60&&posts.size()==1,"background control");
            try(var in=new ParcelFileDescriptor.AutoCloseInputStream(test.getUiAutomation().executeShellCommand(
                "am start -W -n "+ctx.getPackageName()+"/dev.vklab.lab.StudioActivity"))){in.readAllBytes();}
            test.awaitUi(()->activity.foreground()&&!activity.operator.active(),"resume");
            check(activity.ratePreference()==30&&posts.size()==2&&posts.get(1).sent.toString("UTF-8").contains("tool_use_id"),"resume packet");
            check(AiRequestService.DISK.submit(history::list).get().size()==1,"history");
            switchTo("Gemini");click("modelPicker");test.press("gemini-3.1-flash-lite");test.press("服务默认");
            check(((AiHistory)field(panel,"history")).list().isEmpty(),"cross provider history");
            switchTo("DeepSeek");click("modelPicker");test.press("deepseek-v4-pro");test.press("高  (high)");
            check(((Selection)field(panel,"selection")).effort().equals("high"),"effort");
            switchTo("Claude");
            check(((Selection)field(panel,"selection")).slug().equals("claude-haiku-5-5"),"model isolation");
            check(((AiHistory)field(panel,"history")).list().size()==1,"lost provider history");
            ApiVendor.CLAUDE.configure(KEY+"other");
            check(new AiHistory(ctx,ApiVendor.CLAUDE).list().isEmpty(),"cross key history");
            history.clear();
            if(BuildConfig.CHATGPT_PLAN){
                switchTo("ChatGPT");
                check(ApiVendor.selected==null&&((Selection)field(panel,"selection")).slug().isEmpty(),"ChatGPT selection");
            }else check(ApiVendor.selected==ApiVendor.CLAUDE,"implicit account change");
            check(new AiHistory(ctx).list().isEmpty()&&posts.size()==2,"ChatGPT isolation");
            openAi();
        }finally{
            for(var v:ApiVendor.values())v.configure(null);
            ApiVendor.selected=null;
            test.runOnMainSync(()->{activity.setRate(rate);activity.finish();});
        }
    }
}
