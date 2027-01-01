package dev.vklab.lab;

import android.app.AlertDialog;
import android.app.Instrumentation;
import android.content.Intent;
import android.content.SharedPreferences;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioAiChecks.*;

/** Run seed and read as separate instrumentations. No provider calls, refresh token or system prompt. */
final class AccountChecks {
    private static final String KEY=ProviderContract.KEY+"account",PROMPT="offline account history";
    private static final String GLM_USAGE="https://open.bigmodel.cn/finance/expensebill/list?active=detail";
    private final StudioAiChecks test;
    private final StudioActivity a;
    private final ApiChecks ui;
    private final ChatGptAuth auth;
    private AccountChecks(StudioAiChecks test,StudioActivity a)throws Exception{
        this.test=test;this.a=a;
        ui=new ApiChecks(test);ui.activity=a;
        ui.panel=(CodexPanel)field(field(a,"assistant"),"codex");
        auth=new ChatGptAuth(a);
    }
    static void run(StudioAiChecks test,StudioActivity a,String mode)throws Exception{
        ConversationChecks.requirePlanFixture(a,new AiHistory(a));
        var sample=new AccountChecks(test,a);
        check(!sample.auth.signedIn()&&!sample.auth.kept()&&!sample.auth.temporary(),"signed out only");
        test.runOnMainSync(a::ai);test.waitForIdleSync();
        try{
            if(mode.equals("driver-account-models"))sample.models();
            else if(mode.equals("driver-account-glm"))sample.glm();
            else sample.exercise(mode.endsWith("-seed"));
        }
        finally{
            for(var v:ApiVendor.values())v.configure(null);
            if(sample.auth.temporary())sample.auth.signOut();
        }
    }
    private static boolean secure(android.app.Dialog dialog){
        return (dialog.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)!=0;
    }
    private AlertDialog settings()throws Exception{
        ui.click("account");
        var dialog=(AlertDialog)field(ui.panel,"popup");
        check(!secure(dialog)&&dialog.getWindow().getDecorView().getImportantForContentCapture()==
            View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS,"blank or fixed-dot settings capture policy");
        test.awaitUi(()->dialog.getWindow().getDecorView().hasWindowFocus(),"settings focus");
        return dialog;
    }
    private static TextView label(View root,String text){
        var matches=new java.util.ArrayList<View>();
        root.findViewsWithText(matches,text,View.FIND_VIEWS_WITH_TEXT);
        for(var v:matches)if(v instanceof TextView item&&item.isShown()&&text.contentEquals(item.getText()))return item;
        return null;
    }
    private void menuStatus(PopupWindow menu,String title,String state){
        ViewGroup rows=(ViewGroup)((ViewGroup)menu.getContentView()).getChildAt(0);
        for(int i=1;i<rows.getChildCount();i++){
            ViewGroup row=(ViewGroup)rows.getChildAt(i);
            if(!(title+" · "+state).contentEquals(String.valueOf(row.getContentDescription())))continue;
            for(int j=0;j<2;j++){
                var text=(TextView)row.getChildAt(j);
                check((j==0?title:state).contentEquals(text.getText())&&text.getLineCount()>0,"provider status label");
                for(int line=0;line<text.getLineCount();line++)
                    check(text.getLayout().getEllipsisCount(line)==0,"truncated provider label");
            }
            return;
        }
        throw new AssertionError("missing or unexpected account status for "+title);
    }
    private void providerStates(boolean signedIn,boolean api,boolean deep)throws Exception{
        var menus=(AiMenus)field(ui.panel,"menus");
        String configured=a.getString(R.string.ui_configured),login=a.getString(R.string.ui_signed_in);
        String summary=signedIn?"ChatGPT · "+login:"";
        if(api)summary+=(signedIn?"\n":"")+"API · "+configured;
        String expected=summary.isEmpty()?"ChatGPT / API":summary;
        ui.click("builtinTab");
        var menu=(PopupWindow)field(menus,"popup");
        test.awaitUi(()->menu.isShowing()&&menu.getContentView().hasWindowFocus(),"vendor status menu");
        test.runOnMainSync(()->{
            menuStatus(menu,"OpenAI",expected);
            menuStatus(menu,"DeepSeek",deep?"API · "+configured:"API Key");
            menuStatus(menu,"Gemini","API Key");
            menuStatus(menu,"GLM","API Key");
        });
        test.press("OpenAI");
        var access=(PopupWindow)field(menus,"popup");
        test.awaitUi(()->access!=menu&&access.isShowing()&&access.getContentView().hasWindowFocus(),"OpenAI access");
        test.runOnMainSync(()->{
            menuStatus(access,a.getString(R.string.ui_chatgpt_sign_in),signedIn?login:a.getString(R.string.ui_plan));
            menuStatus(access,"API Key",api?configured:a.getString(R.string.ui_billed_separately));
            menus.dismiss();
        });
        test.awaitUi(a::hasWindowFocus,"vendor menu dismissed");
        test.checkpoint("vendor states GPT="+signedIn+" API="+api+" DeepSeek="+deep);
    }
    private void singleVendor(View root,ApiVendor selected){
        for(var other:ApiVendor.values())if(other!=selected)
            check(label(root,other.title)==null,"foreign provider option in settings");
    }
    private void copyFixture(TextView copy,String value){
        // Only run when the caller explicitly confirms an isolated clipboard.
        check(test.offlineClipboard&&KEY.equals(value),"synthetic clipboard only");
        var clipboard=a.getSystemService(android.content.ClipboardManager.class);
        check(!clipboard.hasPrimaryClip(),"requires an empty isolated test clipboard");
        check(copy.performClick(),"copy rejected");
        var info=clipboard.getPrimaryClipDescription();
        check(info!=null&&info.getExtras()!=null&&info.getExtras().getBoolean(
            android.content.ClipDescription.EXTRA_IS_SENSITIVE,false),"credential copy not marked sensitive");
        var clip=clipboard.getPrimaryClip();
        check(clip!=null&&clip.getItemCount()==1&&value.contentEquals(clip.getItemAt(0).getText()),"copy failed");
        clipboard.clearPrimaryClip();
    }
    private TextView[] officialLinks(View root,int... titles){
        var links=new java.util.ArrayList<View>();
        root.findViewsWithText(links,"\u2197",View.FIND_VIEWS_WITH_TEXT);
        links.removeIf(v->!v.isShown()||!v.isClickable());
        check(links.size()==titles.length,"unexpected official link count");
        var expected=new TextView[titles.length];
        for(int i=0;i<titles.length;i++){
            var link=label(root,a.getString(titles[i])+" \u2197");
            check(link!=null&&links.contains(link)&&link.isEnabled()&&link.getLineCount()==1&&
                link.getLayout().getEllipsisCount(0)==0&&link.getLayout().getLineWidth(0)<=link.getLayout().getWidth(),
                "missing or clipped official link");
            expected[i]=link;
        }
        if(expected.length==2){
            var left=expected[0];var right=expected[1];
            check(left.getParent()==right.getParent()&&left.getRight()<=right.getLeft()&&
                left.getTop()==right.getTop()&&left.getHeight()==right.getHeight()&&left.getHeight()>0,
                "manage key and usage must share one row");
        }
        return expected;
    }
    // Block every activity launch during the click, even if a regression changes the destination.
    private void official(TextView link,String page){
        var block=new Instrumentation.ActivityMonitor(){
            Intent seen;
            int count;
            @Override public Instrumentation.ActivityResult onStartActivity(Intent intent){
                seen=intent;count++;
                return new Instrumentation.ActivityResult(android.app.Activity.RESULT_CANCELED,null);
            }
        };
        test.addMonitor(block);
        try{test.runOnMainSync(link::performClick);}
        finally{test.removeMonitor(block);}
        var sent=block.seen;
        check(block.count==1&&sent!=null&&Intent.ACTION_VIEW.equals(sent.getAction())
            &&page.equals(sent.getDataString())&&page.startsWith("https://")&&
            (sent.getData().getQuery()==null||GLM_USAGE.equals(page)&&ApiVendor.selected==ApiVendor.GLM)
            &&sent.getData().getFragment()==null&&sent.getData().getUserInfo()==null
            &&sent.getExtras()==null&&sent.getClipData()==null&&sent.getSelector()==null,"unexpected official destination");
    }
    private void key(String value,boolean current)throws Exception{
        var vendor=ApiVendor.selected;
        var dialog=settings();
        View root=dialog.getWindow().getDecorView();
        var show=ApiChecks.option(root,R.string.api_show_key);
        View preview=root.findViewWithTag(Integer.valueOf(R.string.api_show_key));
        var input=ApiChecks.keyField(root);
        var copy=label(root,a.getString(R.string.api_copy_key));
        if(current&&vendor==ApiVendor.OPENAI){
            test.runOnMainSync(()->{
                input.setBackgroundColor(CaptureChecks.SAFE);
                preview.setBackgroundColor(CaptureChecks.PRIVATE);
            });
            CaptureChecks.pixels(test,"masked saved key",true);
        }
        if(!current){
            test.runOnMainSync(()->input.setText(value));
            check(secure(dialog),"draft not protected");
            test.runOnMainSync(()->input.getText().clear());
            test.awaitUi(()->!secure(dialog),"empty key field did not release capture protection");
        }
        test.runOnMainSync(()->{
            singleVendor(root,vendor);
            if(vendor==ApiVendor.GLM)check(CodexUiChecks.text(root).contains(
                a.getString(R.string.ui_glm_key_notice,vendor.ids.get(1))),"GLM key notice");
            check(!show.isChecked()&&!show.isSaveEnabled()&&!preview.isShown()&&input!=null
                &&!input.isSaveEnabled()&&input.getTransformationMethod() instanceof android.text.method.PasswordTransformationMethod
                &&input.getImportantForAccessibility()==View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                &&input.getParent()==preview.getParent(),"unsafe credential field");
            check(!current?input.length()==0&&copy==null:input.length()>0&&!input.getText().toString().contains(value)
                &&!input.isFocusable()&&input.getKeyListener()==null&&copy!=null&&copy.isEnabled()
                &&!ApiChecks.visible(dialog.getButton(AlertDialog.BUTTON_POSITIVE))
                &&ApiChecks.visible(dialog.getButton(AlertDialog.BUTTON_NEUTRAL))
                &&a.getString(R.string.ui_remove_key).contentEquals(dialog.getButton(AlertDialog.BUTTON_NEUTRAL).getText()),
                "unexpected API credential controls");
            if(!current)input.setText(value);
            show.performClick();
        });
        check(secure(dialog),"preview enabled before window protection");
        test.awaitUi(()->preview.isShown()&&preview.getHeight()>0,"key preview");
        var layout=(android.text.Layout)field(preview,"lines");
        check(value.contentEquals(layout.getText())&&(!current||!input.getText().toString().contains(value))&&
            preview.getImportantForAccessibility()==View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,"wrong preview");
        if(current&&vendor==ApiVendor.OPENAI){
            CaptureChecks.pixels(test,"shown synthetic key",false);
            PlanBackgroundChecks.shell(test,"input keyevent KEYCODE_HOME");
            test.awaitUi(()->!a.foreground()&&!root.hasWindowFocus()&&!show.isChecked()&&!preview.isShown(),
                "background must mask key");
            check(field(preview,"lines")==null,"preview retained key");
            PlanBackgroundChecks.shell(test,"am start -W -n "+a.getPackageName()+"/"+StudioActivity.class.getName());
            // A transient focus callback during Home animation can immediately mask the preview again.
            int[] focused={0};
            test.awaitUi(()->{
                focused[0]=a.foreground()&&show.isShown()&&show.hasWindowFocus()?focused[0]+1:0;
                return focused[0]>=4;
            },"stable return to private settings");
            check(!show.isChecked()&&!input.getText().toString().contains(value),"key revealed on return");
            test.awaitUi(()->!secure(dialog),"masked key still blocks capture on return");
            CaptureChecks.pixels(test,"masked after Home",true);
            test.runOnMainSync(show::performClick);
            test.checkpoint("Key preview cleared on Home and remained masked on return");
        }
        test.runOnMainSync(()->{
            show.performClick();
            check(!show.isChecked()&&!preview.isShown(),"unmasked after toggle");
        });
        test.runOnMainSync(()->{
            show.performClick();
            check(show.hasWindowFocus()&&show.isChecked(),"fixture key not revealed");
        });
        test.awaitUi(()->preview.isShown()&&preview.getHeight()>0,"key preview before official link");
        test.waitForUiFrame();
        check(secure(dialog),"stale unmask callback cleared a new protection");
        var links=current?officialLinks(root,R.string.api_manage_key,R.string.api_check_usage)
            :officialLinks(root,R.string.api_get_key);
        official(links[0],vendor.keyPage());
        check(!show.isChecked()&&!preview.isShown(),"key remained visible after opening platform");
        if(current){
            test.awaitUi(()->!secure(dialog),"fixed dots still block capture");
            official(links[1],vendor.usagePage());
        }else check(secure(dialog),"editable draft lost protection");
        test.checkpoint(vendor.title+" official links intercepted offline, configured="+current+", links="+links.length);
        if(current){
            test.checkpoint(vendor.title+" read-only masked field, explicit copy control, no login button");
            if(test.offlineClipboard&&vendor==ApiVendor.OPENAI&&KEY.equals(value)){
                test.runOnMainSync(()->copyFixture(copy,value));
                test.checkpoint("Explicit synthetic key copy marked sensitive on isolated clipboard");
            }
            test.runOnMainSync(()->dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick());
            test.waitForIdleSync();
        }else ui.loginFixture(dialog,input,value);
        check(!dialog.isShowing()&&field(preview,"lines")==null&&!ApiKeyStorage.saved(a,vendor)
            &&vendor.ready()!=current,"remove or synthetic binding");
    }
    private AiHistory history()throws Exception{return (AiHistory)field(ui.panel,"history");}
    // Resolve the same provider port and model descriptor used by StudioOperator.
    // Opening this factory does not run an Agent, refresh a catalog or issue a POST.
    private AgentProvider binding(ApiVendor vendor)throws Exception{
        var entry=(AiMenus.Provider)field(ui.panel,"builtin");
        var provider=(AgentProvider)entry.factory().open(new ModelProvider.Observer(){});
        var choice=(ModelProvider.Selection)field(ui.panel,"selection");
        var model=provider.agentSpec(choice,false);
        check(ApiVendor.selected==vendor&&provider.sessionActive()&&vendor.name().equals(model.provider())
            &&vendor.ids.contains(model.id()),"wrong driver account");
        for(var engine:AgentDriver.Engine.values()){
            boolean needsCli=engine==AgentDriver.Engine.CODEX&&vendor==ApiVendor.GLM&&!BuildConfig.CLI_RUNTIME;
            check(engine.supports(model.provider())&&CodexDriver.unavailable(engine,vendor,choice)==
                (needsCli?R.string.engine_codex_model:0),"driver binding");
        }
        return provider;
    }
    private static String writeSeparate(AiHistory store,String scope,String text)throws Exception{
        check(store.list().isEmpty()&&store.selected(scope).isEmpty()&&!store.hasReply(),"foreign history");
        String id=store.begin(scope);
        store.append(id,text,"fixture");
        return id;
    }
    private void restored(String scope,String id,String text)throws Exception{
        var account=history();
        check(id.equals(account.selected(scope))&&account.list().size()==1&&
            text.equals(account.turns(id).getJSONObject(0).getString("user")),"wrong selected conversation");
        var feed=(ChatFeed)field(ui.panel,"feed");
        test.awaitUi(()->text.equals(feed.feedbackText()),"restored transcript");
    }
    private AlertDialog modelMenu(AlertDialog refresh)throws Exception{
        if(refresh==null)ui.click("modelPicker");
        else test.runOnMainSync(()->refresh.getButton(AlertDialog.BUTTON_NEUTRAL).performClick());
        test.awaitUi(()->{
            try{return field(ui.panel,"popup") instanceof AlertDialog d&&d!=refresh&&d.isShowing()
                &&d.getListView()!=null&&field(ui.panel,"listingAccount")==null;}
            catch(Exception e){throw new AssertionError(e);}
        },"model picker");
        test.waitForIdleSync();
        var dialog=(AlertDialog)field(ui.panel,"popup");
        check(dialog!=refresh&&dialog.isShowing()&&dialog.getListView()!=null&&dialog.getListView().getCount()>0,
            "expected model menu");
        var rows=dialog.getListView();
        for(int i=0;i<rows.getCount();i++){
            boolean custom=a.getString(R.string.ui_custom_model).equals(rows.getItemAtPosition(i));
            check(custom==(ApiVendor.selected!=null&&ApiVendor.selected.ready()&&i==rows.getCount()-1),"custom model placement");
        }
        return dialog;
    }
    private void custom(CodexUiChecks picker,String invalid,int error,String id)throws Exception{
        var previous=ui.panel.choices().model();
        modelMenu(null);
        picker.choose(a.getString(R.string.ui_custom_model));
        var form=(AlertDialog)field(ui.panel,"popup");
        var input=ApiChecks.keyField(form.getWindow().getDecorView());
        var ok=form.getButton(AlertDialog.BUTTON_POSITIVE);
        check(input!=null&&a.getString(R.string.ui_model_id).contentEquals(input.getHint())&&!input.isSaveEnabled()
            &&ok.getFilterTouchesWhenObscured(),"custom ID form");
        test.runOnMainSync(()->{
            input.setText(invalid);ok.performClick();
            check(form.isShowing()&&input.getError()!=null&&a.getString(error).contentEquals(input.getError())
                &&previous.equals(ui.panel.choices().model()),"bad custom ID accepted or wrong error");
            input.setText(ApiVendor.selected==ApiVendor.GEMINI?"models/"+id:id);
            if(id.isEmpty())form.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            else ok.performClick();
        });
        test.waitForIdleSync();
        check(!form.isShowing()&&(id.isEmpty()?previous:new ModelProvider.Selection(id,"")).equals(ui.panel.choices().model()),
            "custom model selection or cancellation");
    }
    private void customLogin(String value)throws Exception{
        var dialog=settings();
        ui.loginFixture(dialog,ApiChecks.keyField(dialog.getWindow().getDecorView()),value);
    }
    private void models()throws Exception{
        String key=KEY+"-"+UUID.randomUUID(),vision="gpt-fixture-photo";
        var gets=new AtomicInteger();
        var unexpected=new AtomicInteger();
        // Catalog reads only. Fail even if an unexpected request is caught by the UI.
        URL.setURLStreamHandlerFactory(protocol->!protocol.equals("https")&&!protocol.equals("http")?null:new URLStreamHandler(){
            @Override protected URLConnection openConnection(URL url)throws IOException{
                var vendor=ApiVendor.selected;
                String endpoint=vendor==null?"https://api.openai.com/v1/models":"https://"+vendor.host+switch(vendor){
                    case OPENAI -> "/v1/models";
                    case CLAUDE -> "/v1/models?limit=100";
                    case DEEPSEEK -> "/models";
                    case GEMINI -> "/v1beta/models?pageSize=1000";
                    case GLM -> "";
                };
                if(vendor==ApiVendor.GLM||!endpoint.equals(url.toString())){
                    unexpected.incrementAndGet();throw new IOException("unexpected model request");
                }
                var list=new JSONArray();
                if(vendor==null)list.put(obj("slug","gpt-plan-fixture","visibility","list","supports_tools",true));
                else if(vendor==ApiVendor.GEMINI){
                    var methods=new JSONArray().put("generateContent");
                    list.put(obj("name","models/"+vendor.ids.get(0),"supportedGenerationMethods",methods));
                    list.put(obj("name","models/gemini-test.2","supportedGenerationMethods",methods));
                }else list.put(obj("id",vendor.ids.get(0)));
                if(vendor==ApiVendor.OPENAI)list.put(obj("id",vision,"supports_tools",true,
                    "input_modalities",new JSONArray().put("text").put("image")));
                var body=obj(vendor==null||vendor==ApiVendor.GEMINI?"models":"data",list);
                return new ProviderContract.Mock(url,body.toString(),false){
                    @Override public int getResponseCode(){
                        if(!"GET".equals(getRequestMethod())||getInstanceFollowRedirects()||sent.size()!=0)unexpected.incrementAndGet();
                        gets.incrementAndGet();return 200;
                    }
                };
            }
        });
        var picker=new CodexUiChecks(test,a,ApiVendor.GLM,false);
        var menus=(AiMenus)field(ui.panel,"menus");
        var ids=java.util.Map.of(ApiVendor.OPENAI,"gpt-test.2",ApiVendor.CLAUDE,"claude-test.2",
            ApiVendor.GEMINI,"gemini-test.2",ApiVendor.DEEPSEEK,"deepseek-test.2",ApiVendor.GLM,"glm-5.3-flash");
        for(var vendor:ApiVendor.values()){
            String id=ids.get(vendor);
            ui.switchTo(vendor.title);
            check(ApiVendor.selected==vendor&&ui.panel.choices().model().equals(ModelProvider.Selection.AUTO),
                "another account selected a model");
            int before=gets.get();
            check(((View)field(ui.panel,"modelPicker")).isEnabled()==(vendor==ApiVendor.GLM),"signed-out model picker");
            if(vendor==ApiVendor.GLM){
                var offline=modelMenu(null);
                check(offline.getListView().getCount()==4&&!ApiChecks.visible(offline.getButton(AlertDialog.BUTTON_NEUTRAL))
                    &&a.getString(R.string.ui_custom_needs_key).equals(offline.getListView().getItemAtPosition(3)),
                    "expected default, two GLM presets and a sign-in link");
                test.runOnMainSync(offline::dismiss);
            }
            // loginFixture seeds the authenticated directory in memory. This test counts explicit
            // refresh GETs through its URL handler. The CLI login test counts automatic discovery.
            customLogin(key);
            check(vendor.ready()&&ui.panel.choices().automatic()&&vendor.ids.get(0).equals(ui.panel.choices().model().slug())
                &&vendor.cached()==(vendor!=ApiVendor.GLM),"login directory");
            custom(picker,"https://example.invalid/m",R.string.ui_custom_model_invalid,id);
            var selected=ui.panel.choices().model();
            check(selected.equals(new ModelProvider.Selection(id,""))&&!ui.panel.choices().automatic()
                &&gets.get()==before,"picker issued a request or changed custom model");
            var catalog=modelMenu(null);
            if(vendor!=ApiVendor.GLM)catalog=modelMenu(catalog);
            var rows=catalog.getListView();
            int checked=rows.getCheckedItemPosition(),matches=0;
            for(int i=0;i<rows.getCount();i++)if(rows.getItemAtPosition(i).toString().contains(id))matches++;
            check(matches==1&&checked>=0&&rows.getItemAtPosition(checked).toString().startsWith(id)
                &&gets.get()==before+(vendor==ApiVendor.GLM?0:1)&&ui.panel.choices().model().equals(selected),
                "lost custom model after refresh "+vendor);
            test.runOnMainSync(catalog::dismiss);
            var entry=(AiMenus.Provider)field(ui.panel,"builtin");
            try(var provider=(AgentProvider)entry.factory().open(new ModelProvider.Observer(){})){
                var spec=provider.agentSpec(selected,false);
                check(id.equals(spec.id())&&spec.effort().isEmpty()&&!spec.vision()&&spec.contextTokens()==0
                    &&spec.outputTokens()==0,"unknown model inferred capabilities");
                try{provider.agentSpec(selected,true);throw new AssertionError("unknown model accepted images");}
                catch(ModelProvider.Failure blocked){check(blocked.reason==ModelProvider.Reason.NO_VISION,"wrong image error");}
            }
            if(AgentDriver.Engine.CODEX.supports(vendor.name())){
                // An explicit ID stays on the chosen provider.
                check(CodexDriver.unavailable(AgentDriver.Engine.CODEX,vendor,selected)==
                    (BuildConfig.CLI_RUNTIME?0:R.string.engine_codex_model),"custom Codex route");
            }else{
                picker.codexUnavailable(vendor==ApiVendor.CLAUDE?R.string.engine_codex_claude:R.string.engine_codex_account);
                test.runOnMainSync(menus::dismiss);
            }
            test.checkpoint("PASS "+vendor.title+" custom ID, invalid URL, catalog, default effort, image and Codex boundaries");
        }
        ui.switchTo("OpenAI");
        var refs=(AiScreenshot)field(ui.panel,"screenshot");
        var photo=DriverChecks.color(android.graphics.Color.BLUE);
        test.runOnMainSync(()->refs.restoreSelection(List.of(photo)));
        custom(picker,ids.get(ApiVendor.OPENAI),R.string.ui_custom_model_images,vision);
        check(refs.selected().equals(List.of(photo))&&ApiVendor.OPENAI.agentSpec(vision,"").vision(),"advertised photo input");
        test.runOnMainSync(refs::clear);
        ui.switchTo("GLM");
        String id=ids.get(ApiVendor.GLM);
        check(id.equals(ui.panel.choices().model().slug()),"provider switch lost custom ID");
        custom(picker,"bad:route",R.string.ui_custom_model_invalid,"");
        key(key,true);customLogin(key+"-new");
        check(ui.panel.choices().automatic()&&"glm-4.7-flash".equals(ui.panel.choices().model().slug())&&ApiVendor.GLM.models(false,false)
            .stream().noneMatch(m->m.slug().equals(id)),"new key inherited custom ID");
        key(key+"-new",true);customLogin(key);
        check(id.equals(ui.panel.choices().model().slug())&&ApiVendor.GLM.models(false,true)
            .stream().anyMatch(m->m.slug().equals(id)),"same key lost custom ID");
        var glmRefs=(AiScreenshot)field(ui.panel,"screenshot");
        var glm=(AiMenus.Provider)field(ui.panel,"builtin");
        for(boolean image:List.of(false,true)){
            if(image)test.runOnMainSync(()->glmRefs.restoreSelection(List.of(photo)));
            String preset=image?"glm-4.6v-flash":"glm-4.7-flash";
            modelMenu(null);
            picker.choose(image?preset:a.getString(R.string.ui_auto_prefix)+preset);
            var choice=ui.panel.choices().model();
            try(var provider=(AgentProvider)glm.factory().open(new ModelProvider.Observer(){})){
                check(ui.panel.choices().automatic()!=image&&choice.slug().equals(preset)&&preset.equals(provider.agentSpec(choice,image).id()),
                    "GLM custom ID replaced automatic preset");
            }
        }
        test.runOnMainSync(glmRefs::clear);
        test.checkpoint("PASS Gemini models/ normalized once, GLM default text and explicitly selected image preset");
        account("models-"+UUID.randomUUID());
        ui.switchTo("ChatGPT");
        var plan=modelMenu(null);
        check(ApiVendor.selected==null&&plan.getListView().getCount()==2&&(a.getString(R.string.ui_auto_prefix)+"gpt-plan-fixture")
            .equals(plan.getListView().getItemAtPosition(0))&&"gpt-plan-fixture".equals(plan.getListView().getItemAtPosition(1)),
            "subscription menu changed");
        test.runOnMainSync(plan::dismiss);
        check(gets.get()==5&&unexpected.get()==0&&!a.operator.active()&&!AiRequestService.available(),
            "custom selection issued inference or unexpected discovery");
        test.checkpoint("PASS 4 offline API refreshes and one subscription directory GET, no inference, declared image, key isolation");
    }
    private void glm()throws Exception{
        String value=KEY+"-"+UUID.randomUUID(),scope=a.current().key();
        check("https://bigmodel.cn/usercenter/proj-mgmt/apikeys".equals(ApiVendor.GLM.keyPage())
            &&GLM_USAGE.equals(ApiVendor.GLM.usagePage()),"GLM account links");
        ui.switchTo("GLM");
        ui.click("modelPicker");
        new CodexUiChecks(test,a,ApiVendor.GLM,false).choose("glm-4.6v-flash");
        // Returning to this signed-out draft must not pin its model to the next key.
        ui.switchTo("DeepSeek");ui.switchTo("GLM");
        key(value,false);
        check("glm-4.6v-flash".equals(ui.panel.choices().model().slug()),"GLM pre-login choice lost");
        var api=history();
        String id=writeSeparate(api,scope,PROMPT);
        ui.switchTo("DeepSeek");ui.switchTo("GLM");
        isolate(ApiVendor.GLM,value,api,scope,id);
        api.clear();key(value,true);
        ui.switchTo("DeepSeek");key(value,true);
    }
    private void isolate(ApiVendor primary,String value,AiHistory api,String scope,String id)throws Exception{
        String second=value+"-second";
        restored(scope,id,PROMPT);
        try(var first=binding(primary)){
            String profile=primary.profile();
            ui.switchTo("DeepSeek");key(value,false);
            var deep=history();
            String deepId=writeSeparate(deep,scope,"fixture-deep");
            try(var other=binding(ApiVendor.DEEPSEEK)){
                check(!profile.equals(ApiVendor.DEEPSEEK.profile()),"same key merged two vendors");
                ui.switchTo(primary.title);restored(scope,id,PROMPT);
                key(value,true);
                providerStates(false,false,true);
                check(!first.sessionActive()&&other.sessionActive()&&history().list().isEmpty(),"removed key binding");
                key(second,false);
                if(primary==ApiVendor.GLM)check(ui.panel.choices().automatic()&&primary.ids.get(0).equals(ui.panel.choices().model().slug()),
                    "new GLM key inherited model");
                var changed=history();
                String changedId=writeSeparate(changed,scope,"fixture-second");
                check(!profile.equals(primary.profile()),"different key merged two profiles");
                // Never let a fixture pending reply reach the UI's automatic recovery path.
                api.saveReply(obj("marker",id));
                check(!deep.hasReply()&&!changed.hasReply(),"shared pending slot");
                deep.saveReply(obj("marker",deepId));changed.saveReply(obj("marker",changedId));
                check(id.equals(api.loadReply().getString("marker"))&&deepId.equals(deep.loadReply().getString("marker"))
                    &&changedId.equals(changed.loadReply().getString("marker")),"pending reply overwritten");
                api.forgetReply();deep.forgetReply();changed.forgetReply();
                ui.switchTo("DeepSeek");restored(scope,deepId,"fixture-deep");
                ui.switchTo(primary.title);restored(scope,changedId,"fixture-second");
                try(var replacement=binding(primary)){
                    key(second,true);key(value,false);
                    check(!replacement.sessionActive()&&!first.sessionActive()&&other.sessionActive()
                        &&profile.equals(primary.profile()),"old binding revived");
                }
                restored(scope,id,PROMPT);
                if(primary==ApiVendor.GLM)check(primary.ids.get(1).equals(ui.panel.choices().model().slug()),
                    "GLM selection lost on return");
                changed.clear();deep.clear();
            }
        }
        test.checkpoint(primary.title+" and DeepSeek same key, replacement key, selected chats, pending replies and driver bindings");
    }
    // Round-trip the API serializer across two processes with public fixture bytes.
    // No real vendor file, Keystore alias, credential prompt or stored user material.
    private void sealedFixture(boolean seed)throws Exception{
        var file=new android.util.AtomicFile(new File(a.getNoBackupFilesDir(),"fixture-account-v2.bin"));
        var wrap=new javax.crypto.spec.SecretKeySpec(java.util.Arrays.copyOf(
            PROMPT.getBytes(java.nio.charset.StandardCharsets.US_ASCII),32),"AES");
        var finish=SessionLock.class.getDeclaredMethod("finish",javax.crypto.Cipher.class,byte[].class);
        finish.setAccessible(true);
        var cipher=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
        byte[] value=KEY.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        if(seed){
            check(!file.getBaseFile().exists(),"occupied synthetic storage slot");
            cipher.init(javax.crypto.Cipher.ENCRYPT_MODE,wrap);
            var lock=(SessionLock)finish.invoke(null,cipher,null);
            var write=ApiKeyStorage.class.getDeclaredMethod("write",android.util.AtomicFile.class,byte[].class);
            write.setAccessible(true);write.invoke(null,file,lock.seal(value,0));
        }else{
            var record=ApiKeyStorage.class.getDeclaredMethod("record",android.util.AtomicFile.class);
            record.setAccessible(true);
            var data=(byte[])record.invoke(null,file);
            check(data[0]==2&&data[1]==0&&!new String(data,java.nio.charset.StandardCharsets.ISO_8859_1).contains(KEY),
                "unsealed synthetic API record");
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE,wrap,new javax.crypto.spec.GCMParameterSpec(128,data,2,12));
            var lock=(SessionLock)finish.invoke(null,cipher,data);
            check(java.util.Arrays.equals(value,lock.open(data)),"fixture record after restart");
            file.delete();
            check(!file.getBaseFile().exists(),"synthetic record cleanup");
            test.checkpoint("Cross-process API storage format with synthetic wrapping material only");
        }
    }
    private void exercise(boolean seed)throws Exception{
        sealedFixture(seed);
        providerStates(false,false,false);
        ui.switchTo("OpenAI");key(KEY,false);
        providerStates(false,true,false);
        var api=history();
        String scope=a.current().key(),pid=String.valueOf(android.os.Process.myPid());
        if(seed){
            check(api.list().isEmpty()&&api.enabled()&&!api.hasReply(),"occupied history");
            api.append(api.begin(scope),PROMPT,pid);
            check(((SharedPreferences)field(api,"prefs")).edit().commit(),"persist selection");
            test.checkpoint("Masked login form, no insecure save, synthetic history seed pid="+pid);
            return;
        }
        var entries=api.list();
        check(entries.size()==1&&entries.get(0).title().equals(PROMPT)&&entries.get(0).id().equals(api.selected(scope))&&
            !pid.equals(api.turns(api.selected(scope)).getJSONObject(0).getString("assistant")),"cross-process history");
        isolate(ApiVendor.OPENAI,KEY,api,scope,entries.get(0).id());
        test.checkpoint("Cross-process transcript read pid="+pid);
        ui.switchTo("Claude");
        // A damaged slot must remain removable without any attempt to unlock it.
        var slot=new File(a.getNoBackupFilesDir(),"api-CLAUDE.sealed").toPath();
        Files.write(slot,new byte[]{0},java.nio.file.StandardOpenOption.CREATE_NEW);
        try{
            var locked=settings();
            check(a.getString(R.string.ui_unlock).contentEquals(locked.getButton(AlertDialog.BUTTON_POSITIVE).getText()),
                "expected locked record");
            test.runOnMainSync(()->locked.getButton(AlertDialog.BUTTON_NEUTRAL).performClick());
            test.waitForIdleSync();
            check(!Files.exists(slot)&&!ApiVendor.CLAUDE.ready(),"locked removal");
        }finally{Files.deleteIfExists(slot);}
        for(var v:List.of(ApiVendor.CLAUDE,ApiVendor.GEMINI)){
            ui.switchTo(v.title);key(KEY,false);key(KEY,true);
        }
        ui.switchTo("ChatGPT");
        planRow(a.getString(R.string.ui_sign_in),true);
        plan(scope);
        check(api.list().size()==1,"plan sign-out deleted API history");
        api.clear();
        ui.switchTo("DeepSeek");key(KEY,true);
        ui.switchTo("ChatGPT");
    }
    private void planRow(String state,boolean dismiss)throws Exception{
        ui.click("account");
        var dialog=(android.app.Dialog)field(field(ui.panel,"menus"),"sheet");
        var root=dialog.getWindow().getDecorView();
        var exact=a.getString(R.string.ai_gpt_account,state);
        check(secure(dialog)==state.contains("@"),"protect only displayed account identities");
        test.runOnMainSync(()->{
            singleVendor(root,ApiVendor.OPENAI);
            check(label(root,exact)!=null&&ApiChecks.keyField(root)==null,"unexpected ChatGPT identity or API field");
        });
        var usage=officialLinks(root,R.string.api_check_usage);
        if(dismiss)official(usage[0],"https://chatgpt.com/settings/usage");
        test.waitForIdleSync();
        if(dismiss)check(!dialog.isShowing(),"usage link did not dismiss settings");
        test.checkpoint("ChatGPT settings checked, intercepted usage link="+dismiss+", signed in="+auth.signedIn());
        if(!dismiss)test.press(exact);
    }
    // Same memory-only fixture as CodexPlanUiChecks. No real account or credential file.
    private void account(String name)throws Exception{
        var memory=ChatGptAuth.class.getDeclaredField("memoryRecord");memory.setAccessible(true);
        var store=ChatGptAuth.class.getDeclaredField("STORE");store.setAccessible(true);
        var write=ChatGptAuth.class.getDeclaredMethod("write",JSONObject.class);write.setAccessible(true);
        synchronized(store.get(null)){
            memory.set(null,"{}");
            var masked=ChatGptAuth.class.getDeclaredField("masked");masked.setAccessible(true);masked.set(null,null);
            write.invoke(auth,obj("subject","offline-"+name,"client","client-"+name,"label","Fixture "+name,
                "displayEmail",name.startsWith("A-")?"se***@example.com":"",
                "access","not-a-token-offline","scope","chatgpt.tokens.use.direct","expires",System.currentTimeMillis()/1000+600));
            check(auth.temporary()&&auth.planGranted(),"memory account");
        }
    }
    private void plan(String scope)throws Exception{
        var history=history();
        boolean remember=history.enabled();
        String one="A-"+UUID.randomUUID(),two="B-"+UUID.randomUUID();
        try{
            history.enabled(true);
            for(String name:List.of(one,two)){
                account(name);
                check(auth.backgroundChoice()==null,"background consent inherited");
                boolean granted=name.equals(one);
                check(auth.setBackground(auth.planSession(),granted),"save background choice");
                var loaded=ChatGptAuth.class.getDeclaredField("choiceLoaded");loaded.setAccessible(true);
                loaded.setBoolean(null,false);
                check(Boolean.valueOf(granted).equals(new ChatGptAuth(a).backgroundChoice())
                    &&!auth.setBackground(auth.planSession()+1,!granted),"background persistence or stale session");
                test.checkpoint("login choice read back, stale change rejected, allowed="+granted);
                check(history.list().isEmpty()&&history.selected(scope).isEmpty()&&!history.hasReply(),"cross plan history");
                if(name.equals(two)){
                    // Model an older shared directory. Account A must neither see nor delete B.
                    var write=AiHistory.class.getDeclaredMethod("write",String.class,JSONObject.class);
                    write.setAccessible(true);
                    var rows=new org.json.JSONArray().put(obj("user",name,"assistant","fixture"));
                    write.invoke(history,history.begin(scope),obj("owner",auth.historyOwner(),"turns",rows));
                    write.invoke(history,"pending",obj("owner",auth.historyOwner(),"marker",name));
                }else{
                    history.append(history.begin(scope),name,"fixture");
                    history.saveReply(obj("marker",name));
                }
            }
            planRow(a.getString(R.string.ui_signed_in),true);
            account(one);
            check(history.list().size()==1&&one.equals(history.loadReply().getString("marker")),"plan A isolation");
            providerStates(true,true,true);
            planRow("se***@example.com",false);
            check(secure((AlertDialog)field(ui.panel,"popup")),"account details lost protection");
            test.press(a.getString(R.string.ui_sign_out));
            test.awaitUi(()->!auth.signedIn()&&!ui.panel.busy(),"sign-out");
            check(history.list().isEmpty()&&!history.hasReply(),"signed-out access");
            providerStates(false,true,true);
            account(one);
            check(history.list().isEmpty()&&history.selected(scope).isEmpty()&&!history.hasReply(),"plan A not erased");
            account(two);
            check(history.list().size()==1&&two.equals(history.loadReply().getString("marker"))&&
                two.equals(history.turns(history.selected(scope)).getJSONObject(0).getString("user")),"plan B erased");
            history.clear();
            test.checkpoint("ChatGPT sign-out removed only active history, legacy owner and pending reply migrated intact");
        }finally{history.enabled(remember);}
    }
}
