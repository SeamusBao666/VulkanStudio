package dev.vklab.lab;

import android.app.AlertDialog;
import android.widget.EditText;
import android.widget.TextView;
import dev.vklab.lab.AgentDriver.Engine;
import dev.vklab.lab.ModelProvider.Selection;
import static dev.vklab.lab.StudioAiChecks.*;

/** Isolated QA login and catalog GET. No real credential, inference or system prompt. */
final class CodexDeepSeekUiChecks {
    private static final String FLASH="deepseek-flash",PRO="deepseek-v4-pro";
    private static final ApiVendor VENDOR=ApiVendor.DEEPSEEK;

    private static void preference(StudioActivity a){
        var wanted=new Selection("private-fixture","high");
        var model=new ModelProvider.Model(wanted.slug(),"test",java.util.List.of("low","high"),"low");
        var other=VENDOR.preset(PRO).model();
        var refreshed=java.util.List.of(other,model);
        for(boolean automatic:new boolean[]{false,true}){
            String stored=ModelPreference.encode("fixture-1",wanted,automatic);
            check(!stored.contains(wanted.slug())&&!stored.contains(wanted.effort()),"private preference");
            var found=ModelPreference.match("fixture-1",stored,refreshed);
            check(found.choice().equals(wanted)&&found.automatic()==automatic,"preserve actual default or explicit selection");
            check(ModelPreference.match("fixture-1",stored,java.util.List.of(other)).choice().slug().isEmpty()&&
                ModelPreference.match("fixture-2",stored,refreshed).choice().slug().isEmpty()&&
                ModelPreference.match("fixture-1","broken",refreshed).choice().slug().isEmpty(),"unmatched choice must prompt");
        }
        var price=new Selection(other.slug(),"");
        check(ModelPreference.match("fixture-1",ModelPreference.encode("fixture-1",price,true),refreshed).choice().equals(price),
            "unspecified effort");
        check(ModelPreference.read(a,VENDOR,null,refreshed)==null,"signed-out preference");
    }
    static void run(StudioAiChecks test,StudioActivity a)throws Exception{
        check("dev.vklab.lab.cliproof".equals(a.getPackageName())&&RuntimePeer.available(a)&&
            !VENDOR.ready()&&(ApiVendor.selected==null||ApiVendor.selected==VENDOR)&&!a.operator.active(),"idle QA only");
        CatalogChecks.run();
        preference(a);
        var ui=new CodexUiChecks(test,a,VENDOR,false);
        var panel=ui.panel;
        var previous=panel.engine();
        test.runOnMainSync(a::ai);
        test.waitForIdleSync();
        if(ApiVendor.selected!=VENDOR){ui.ui.click("builtinTab");ui.option(VENDOR.title);}
        var picker=(TextView)field(panel,"modelPicker");
        check(ApiVendor.selected==VENDOR&&!VENDOR.ready()&&!picker.isEnabled()&&
            !picker.getText().toString().contains(FLASH)&&VENDOR.models(false,false).isEmpty()
            &&VENDOR.codexCandidates().isEmpty(),"signed-out directory");
        ui.ui.click("modePicker");ui.option("Agent · ADK");
        test.runOnMainSync(()->{
            try{((EditText)field(panel,"input")).setText("QA unsent model draft");}
            catch(Exception e){throw new AssertionError(e);}
        });
        try(var fixture=DirectoryFixture.picker(test,a,VENDOR)){
            check(panel.choices().automatic()&&FLASH.equals(panel.choices().model().slug())
                &&picker.getText().toString().contains(FLASH),"resolved first ID");
            check(RuntimePeer.supportsFlash(a),"paired runtime required");
            ui.ui.click("modelPicker");ui.choose(FLASH);ui.choose("(high)");
            var selected=new Selection(FLASH,"high");
            check(!panel.choices().automatic()&&selected.equals(panel.choices().model()),"explicit ADK Flash");
            ui.ui.click("modePicker");ui.option("Agent · Codex");
            check(panel.engine()==Engine.CODEX&&selected.equals(panel.choices().model()),"explicit switch");
            ui.ui.click("modelPicker");
            var rows=((AlertDialog)field(panel,"popup")).getListView();
            check(rows.getCount()==4&&rows.getItemAtPosition(0).equals(a.getString(R.string.ui_auto_prefix)+FLASH)
                &&PRO.equals(rows.getItemAtPosition(2))&&rows.getAdapter().isEnabled(2)
                &&a.getString(R.string.ui_custom_model).equals(rows.getItemAtPosition(3)),"provider order");
            ui.choose(PRO);ui.choose("(max)");
            ui.ui.click("modePicker");ui.option("Agent · ADK");
            var pro=new Selection(PRO,"max");
            check(panel.engine()==Engine.ADK&&pro.equals(panel.choices().model()),"shared Pro");
            ui.ui.click("modePicker");ui.option("Agent · Codex");
            check(panel.engine()==Engine.CODEX&&pro.equals(panel.choices().model()),"shared Pro changed");
            ui.ui.click("modelPicker");ui.choose(a.getString(R.string.ui_auto_prefix)+FLASH);
            check(panel.choices().automatic()&&FLASH.equals(panel.choices().model().slug()),"default not frozen");
            trial(test,a,ui,VENDOR,"deepseek-qa-preview",FLASH);
            check(fixture.gets.get()==1,"extra catalog request");
            fixture.reverse=true;
            ui.ui.click("modelPicker");
            var prior=(AlertDialog)field(panel,"popup");
            test.runOnMainSync(()->prior.getButton(AlertDialog.BUTTON_NEUTRAL).performClick());
            test.awaitUi(()->fixture.gets.get()==2&&PRO.equals(VENDOR.initial(false)),"explicit refresh");
            test.awaitUi(()->{
                try{return field(panel,"popup") instanceof AlertDialog d&&d!=prior&&d.isShowing();}
                catch(Exception e){throw new AssertionError(e);}
            },"refreshed menu");
            check(panel.choices().automatic()&&FLASH.equals(panel.choices().model().slug()),"refresh changed default tier");
            ui.choose(a.getString(R.string.ui_auto_prefix)+PRO);
            check(panel.choices().automatic()&&PRO.equals(panel.choices().model().slug()),"manual default reset");
            check("QA unsent model draft".contentEquals(((EditText)field(panel,"input")).getText()),"lost draft");
            fixture.reverse=false;
            fixture.relogin();
            check(PRO.equals(panel.choices().model().slug())&&FLASH.equals(VENDOR.initial(false)),
                "same-account re-login changed a frozen choice");
            check(fixture.gets.get()==3,"re-login catalog count");
            // A transient refresh failure must not reset metadata for a remembered custom ID.
            var snapshot=VENDOR.directorySnapshot();
            fixture.fail=true;
            ui.ui.click("modelPicker");
            var beforeFailure=(AlertDialog)field(panel,"popup");
            test.runOnMainSync(()->beforeFailure.getButton(AlertDialog.BUTTON_NEUTRAL).performClick());
            test.awaitUi(()->{
                try{return fixture.gets.get()==4&&field(panel,"popup") instanceof AlertDialog d&&d!=beforeFailure&&d.isShowing();}
                catch(Exception e){throw new AssertionError(e);}
            },"failed refresh menu");
            var failed=(AlertDialog)field(panel,"popup");
            check((boolean)field(panel,"directoryFailed")&&VENDOR.directorySnapshot()==snapshot&&
                PRO.equals(panel.choices().model().slug()),"failed refresh discarded restrictions or changed model");
            test.runOnMainSync(failed::dismiss);
            test.waitForIdleSync();
            test.checkpoint("Authenticated catalog, fixed default, explicit refresh success/failure and one GET per login, no model POST");
        }
        check(!picker.isEnabled()&&!picker.getText().toString().contains(PRO)&&!VENDOR.cached(),"signed-out residue");
        ui.ui.click("builtinTab");ui.option("OpenAI");ui.option("API Key");
        try(var fixture=DirectoryFixture.picker(test,a,ApiVendor.OPENAI)){
            trial(test,a,ui,ApiVendor.OPENAI,"gpt-qa-codex",ApiVendor.OPENAI.ids.get(0));
            check(fixture.gets.get()==1,"duplicate OpenAI GET");
            fixture.fail=true;
            fixture.relogin();
            ui.ui.click("modelPicker");
            var failed=(AlertDialog)field(panel,"popup");
            var rows=failed.getListView();
            check(rows!=null&&rows.getCount()>0&&a.getString(R.string.ui_custom_model).equals(rows.getItemAtPosition(rows.getCount()-1)),
                "manual ID option missing on failed directory");
            for(int i=0;i<rows.getCount()-1;i++)check(rows.getItemAtPosition(i).toString().startsWith("gpt-qa-codex"),
                "failed directory returned a bundled suggestion");
            test.runOnMainSync(()->failed.getButton(AlertDialog.BUTTON_NEGATIVE).performClick());
            test.waitForIdleSync();
            check(fixture.gets.get()==2,"retry on open after unavailable directory");
            fixture.fail=false;
            fixture.relogin();
            check(fixture.gets.get()==3,"re-login after failed directory");
        }
        ui.ui.click("modePicker");ui.option("Agent · ADK");
        for(var vendor:java.util.List.of(ApiVendor.CLAUDE,ApiVendor.GEMINI)){
            ui.ui.click("builtinTab");ui.option(vendor.title);
            try(var fixture=DirectoryFixture.picker(test,a,vendor)){
                int reason=vendor==ApiVendor.CLAUDE?R.string.engine_codex_claude:R.string.engine_codex_account;
                var table=(AgentCompatibility)field(panel,"compatibility");
                for(var engine:Engine.editorAccounts())for(var model:vendor.directory()){
                    var route=table.get(engine,model.slug());
                    int issue=engine==Engine.CODEX?reason:model.slug().equals("inactive")?R.string.engine_model_protocol:0;
                    check(route!=null&&route.issue()==issue,"incomplete login matrix "+vendor+"/"+engine+"/"+model.slug());
                }
                ui.ui.click("modelPicker");
                var rows=((AlertDialog)field(panel,"popup")).getListView();
                check(rows.getCount()==6&&rows.getAdapter().isEnabled(3)&&!rows.getAdapter().isEnabled(4)&&
                    rows.getItemAtPosition(4).toString().contains(a.getString(R.string.engine_model_protocol)),
                    "explicitly unavailable row or unknown family");
                ui.choose("new-family · "+a.getString(R.string.model_trial));
                ui.codexUnavailable(reason);ui.option("Agent · ADK");
                check(fixture.gets.get()==1&&panel.choices().model().slug().equals("new-family"),
                    "driver menu altered the selected ID or made an extra request");
                if(vendor==ApiVendor.GEMINI){
                    fixture.relogin(ui);
                    check(panel.choices().model().slug().equals("new-family")&&fixture.gets.get()==2,
                        "tab switch changed model during discovery");
                }
                test.checkpoint(vendor.title+" authenticated directory, local Agent matrix and distinct Codex reason");
            }
        }
        signedOutGlm(test,a,ui);
        ui.ui.click("builtinTab");ui.option(VENDOR.title);
        if(previous==Engine.CODEX){ui.ui.click("modePicker");ui.option("Agent · Codex");}
        check(ApiVendor.selected==VENDOR&&!VENDOR.ready()&&!a.operator.active()&&!AiRequestService.busy(),"unexpected send");
        test.checkpoint("DeepSeek and OpenAI picker checks");
    }

    private static void signedOutGlm(StudioAiChecks test,StudioActivity a,CodexUiChecks ui)throws Exception{
        var glm=ApiVendor.GLM;
        var panel=ui.panel;
        check(!glm.ready()&&!ApiKeyStorage.saved(a,glm)&&!glm.cached(),"signed-out GLM fixture only");
        ui.ui.click("builtinTab");ui.option(glm.title);
        check(ApiVendor.selected==glm&&panel.engine()==Engine.ADK&&!glm.attempted(),"signed-out GLM discovery");
        var picker=(TextView)field(panel,"modelPicker");
        check(!picker.isEnabled()&&!picker.getText().toString().contains("glm-")&&glm.directory().isEmpty()&&
            glm.initial(false).isEmpty()&&!glm.listed(glm.ids.get(0)),"signed-out GLM exposed a model");
        var input=(EditText)field(panel,"input");
        test.runOnMainSync(()->input.setText("Offline GLM draft"));
        test.waitForIdleSync();
        var send=(TextView)field(panel,"send");
        check(panel.choices().model().slug().isEmpty()&&"ACCOUNT".equals(String.valueOf(send.getTag())),
            "signed-out GLM send must open account");
        ui.ui.click("send");
        var settings=(AlertDialog)field(panel,"popup");
        check(settings.isShowing()&&ApiChecks.keyField(settings.getWindow().getDecorView())!=null&&
            a.getString(R.string.api_login).contentEquals(settings.getButton(AlertDialog.BUTTON_POSITIVE).getText()),"GLM login form");
        var notice=CodexUiChecks.text(settings.getWindow().getDecorView());
        check(notice.contains(a.getString(R.string.ui_glm_key_notice,glm.ids.get(1)))&&notice.contains("Coding Plan")&&
            notice.contains("Responses"),"missing GLM route or billing warning");
        test.runOnMainSync(settings::dismiss);
        test.waitForIdleSync();
        check("Offline GLM draft".contentEquals(input.getText())&&!glm.ready()&&!glm.cached()&&!glm.attempted()
            &&!a.operator.active()&&!AiRequestService.busy()&&!ApiKeyStorage.saved(a,glm),"GLM sent or lost signed-out draft");
        check(glm.codexUrl().equals("https://open.bigmodel.cn/api/v1/responses")
            &&glm.url(glm.ids.get(0)).equals("https://open.bigmodel.cn/api/paas/v4/chat/completions")
            &&glm.codexAllowed("glm-5.3","",true)&&glm.codexTrial("glm-5.3")
            &&glm.codexAllowed("gpt-qa-test","",true)&&glm.codexAllowed("future-api-42","",true)
            &&!glm.codexAllowed("glm-5.3","high",true)&&!glm.codexAllowed("glm-../a","",true)
            &&!glm.codexAllowed("sk-qa-invalid","",true)&&VENDOR.codexAllowed("glm-5.3","",true)
            &&VENDOR.codexUrl().equals("https://api.deepseek.com/responses")
            &&RuntimeWire.Catalog.select("GLM","glm-5.3")==RuntimeWire.Catalog.DEFAULT,"GLM Responses boundary");
        for(var other:java.util.List.of(ApiVendor.CLAUDE,ApiVendor.GEMINI)){
            int reason=other==ApiVendor.CLAUDE?R.string.engine_codex_claude:R.string.engine_codex_account;
            check(CodexDriver.unavailable(Engine.CODEX,other,Selection.AUTO)==reason,
                "declared protocol limit and missing integration must differ");
        }
        try(var fixture=DirectoryFixture.picker(test,a,glm)){
            check(panel.choices().automatic()&&glm.ids.get(0).equals(panel.choices().model().slug())&&
                ((TextView)field(panel,"modelPicker")).getText().toString().contains(glm.ids.get(0)),"GLM default");
            ui.ui.click("modelPicker");
            var menu=(AlertDialog)field(panel,"popup");
            var rows=menu.getListView();
            check(rows.getCount()==4&&a.getString(R.string.ui_custom_model).equals(rows.getItemAtPosition(3))
                &&!ApiChecks.visible(menu.getButton(AlertDialog.BUTTON_NEUTRAL))
                &&(a.getString(R.string.ui_auto_prefix)+glm.ids.get(0)).equals(rows.getItemAtPosition(0))
                &&glm.ids.get(0).equals(rows.getItemAtPosition(1))&&glm.ids.get(1).equals(rows.getItemAtPosition(2)),
                "authenticated GLM presets");
            ui.choose("glm-4.6v-flash");
            ui.ui.click("modePicker");ui.option("Agent · Codex");
            check(panel.engine()==Engine.CODEX&&"glm-4.6v-flash".equals(panel.choices().model().slug()),
                "switching to Codex changed GLM");
            ui.ui.click("modelPicker");
            var cliMenu=(AlertDialog)field(panel,"popup");
            var cliRows=cliMenu.getListView();
            check("OpenAI / DeepSeek / GLM".equals(a.getString(R.string.engine_codex_providers))&&
                !((TextView)field(panel,"modelPicker")).getText().toString().contains(a.getString(R.string.model_trial)),
                "GLM menu or selection label");
            for(int n=0;n<glm.ids.size();n++)
                check(cliRows.getAdapter().isEnabled(n+1)&&
                    glm.ids.get(n).equals(cliRows.getItemAtPosition(n+1))&&glm.codexTrial(glm.ids.get(n)),
                    "GLM trial must stay selectable");
            test.runOnMainSync(cliMenu::dismiss);test.waitForIdleSync();
            ui.ui.click("modePicker");ui.option("Agent · ADK");
            check("glm-4.6v-flash".equals(panel.choices().model().slug())&&fixture.gets.get()==0&&!glm.attempted(),
                "ADK return changed GLM or queried an account");
        }
        var signedOut=(TextView)field(panel,"modelPicker");
        check(!signedOut.isEnabled()&&!signedOut.getText().toString().contains("glm-")&&glm.directory().isEmpty(),"GLM residue");
        test.checkpoint("GLM hidden before login and on logout, two presets and custom after login, no GET or POST");
    }

    private static void trial(StudioAiChecks test,StudioActivity a,CodexUiChecks ui,ApiVendor vendor,
                              String id,String automatic)throws Exception{
        var panel=ui.panel;
        check(panel.engine()==Engine.CODEX&&ApiVendor.selected==vendor&&vendor.ready(),"test account only");
        var previous=panel.choices().model();
        ui.ui.click("modelPicker");ui.choose(a.getString(R.string.ui_custom_model));
        var form=(AlertDialog)field(panel,"popup");
        var input=ApiChecks.keyField(form.getWindow().getDecorView());
        var ok=form.getButton(AlertDialog.BUTTON_POSITIVE);
        check(input!=null&&a.getString(R.string.ui_model_id).contentEquals(input.getHint()),"model ID form");
        String other="https://example.invalid/route";
        test.runOnMainSync(()->{
            input.setText(other);ok.performClick();
            check(form.isShowing()&&input.getError()!=null&&previous.equals(panel.choices().model())&&
                vendor.entry(other)==null,"URL accepted as a model ID");
            input.setText(id);ok.performClick();
        });
        test.waitForIdleSync();
        var selected=new Selection(id,"");
        var picker=(TextView)field(panel,"modelPicker");
        String label=id+" · "+a.getString(R.string.model_trial);
        check(!form.isShowing()&&selected.equals(panel.choices().model())&&picker.getText().toString().contains(label)
            &&vendor.codexSupported(id,"")&&!vendor.codexSupported(id,"high")
            &&!vendor.entry(id).usable(true,true),"unknown model, effort or vision");
        ui.ui.click("modelPicker");ui.choose(label);
        check(selected.equals(panel.choices().model()),"trial not selectable");
        if(vendor==VENDOR)checkImages(test,a,ui,selected);
        ui.ui.click("modelPicker");ui.choose(a.getString(R.string.ui_auto_prefix)+automatic);
        check(panel.choices().automatic()&&automatic.equals(panel.choices().model().slug())&&
            a.getString(R.string.ai_model,automatic).contentEquals(picker.getText()),"frozen default");
        test.checkpoint(vendor.title+" trial selected, URL rejected, default reset");
    }

    private static void checkImages(StudioAiChecks test,StudioActivity a,CodexUiChecks ui,Selection selected)throws Exception{
        var screenshot=(AiScreenshot)field(ui.panel,"screenshot");
        var image=DriverChecks.color(android.graphics.Color.CYAN);
        check(screenshot.selected().isEmpty(),"unexpected initial attachment");
        test.runOnMainSync(()->screenshot.restoreSelection(java.util.List.of(image)));
        try{
            ui.ui.click("modelPicker");
            var dialog=(AlertDialog)field(ui.panel,"popup");
            var rows=dialog.getListView();
            int verified=0;
            for(int i=0;i<rows.getCount();i++){
                String label=rows.getItemAtPosition(i).toString();
                if(!label.startsWith(PRO)&&!label.startsWith(selected.slug()))continue;
                int message=label.startsWith(PRO)?R.string.model_no_images:R.string.ui_custom_model_images;
                check(rows.getAdapter().isEnabled(i)&&label.contains(a.getString(message))
                    &&!label.contains(a.getString(R.string.model_agent_unsupported)),"vision mistaken for agent support");
                verified++;
            }
            check(verified==2,"image-limited models hidden");
            test.runOnMainSync(()->dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick());
            test.waitForIdleSync();
            check(!dialog.isShowing()&&selected.equals(ui.panel.choices().model())&&screenshot.selected().equals(java.util.List.of(image)),
                "cancel dropped image or changed model");
            test.checkpoint("Known and unconfirmed image support, enabled rows and attachment retained");
        }finally{test.runOnMainSync(screenshot::clear);}
    }

}
