package dev.vklab.lab;

import android.app.AlertDialog;
import android.widget.EditText;
import android.widget.TextView;
import dev.vklab.lab.AgentDriver.Engine;
import dev.vklab.lab.ModelProvider.Selection;
import static dev.vklab.lab.StudioAiChecks.*;

/** The signed-out QA picker uses presets only. No provider request, key entry or device grant. */
final class CodexDeepSeekUiChecks {
    private static final String FLASH="deepseek-flash",PRO="deepseek-v4-pro";
    private static final ApiVendor VENDOR=ApiVendor.DEEPSEEK;

    static void run(StudioAiChecks test,StudioActivity a)throws Exception{
        check("dev.vklab.lab.cliproof".equals(a.getPackageName())&&RuntimePeer.available(a)&&
            !VENDOR.ready()&&(ApiVendor.selected==null||ApiVendor.selected==VENDOR)&&!a.operator.active(),"idle QA only");
        var ui=new CodexUiChecks(test,a,VENDOR,false);
        var panel=ui.panel;
        var previous=panel.engine();
        test.runOnMainSync(a::ai);
        test.waitForIdleSync();
        if(ApiVendor.selected!=VENDOR){ui.ui.click("builtinTab");ui.option(VENDOR.title);}
        check(ApiVendor.selected==VENDOR&&!VENDOR.ready(),"DeepSeek presets");
        ui.ui.click("modePicker");ui.option("Agent · ADK");
        var input=(EditText)field(panel,"input");
        test.runOnMainSync(()->input.setText("QA unsent model draft"));
        boolean flash=a.getPackageManager().getPackageInfo(a.getPackageName()+".runtime",0).getLongVersionCode()>=12;
        check(RuntimePeer.supportsFlash(a)==flash&&VENDOR.codexSupported(FLASH,"high"),"Flash runtime or provider gate");
        String expected=flash?FLASH:PRO;
        var picker=(TextView)field(panel,"modelPicker");
        ui.ui.click("modelPicker");ui.choose(FLASH);ui.choose("(high)");
        var selected=new Selection(FLASH,"high");
        check(selected.equals(panel.choices().model()),"ADK Flash");
        ui.ui.click("modePicker");ui.option("Agent · Codex");
        if(!flash){
            confirm(test,panel,false);
            check(panel.engine()==Engine.ADK&&selected.equals(panel.choices().model()),"cancel changed ADK");
            ui.ui.click("modePicker");ui.option("Agent · Codex");
            confirm(test,panel,true);
        }
        check(panel.engine()==Engine.CODEX&&panel.choices().model().equals(new Selection(expected,"high")),
            "incompatible or changed explicit model");
        ui.ui.click("modelPicker");
        var rows=((AlertDialog)field(panel,"popup")).getListView();
        check(rows.getCount()==4&&rows.getItemAtPosition(0).equals(a.getString(R.string.ui_auto_prefix)+expected)
            &&PRO.equals(rows.getItemAtPosition(2))&&rows.getAdapter().isEnabled(2)
            &&a.getString(R.string.ui_custom_model).equals(rows.getItemAtPosition(3)),"default, provider or custom order");
        var flashLabel=rows.getItemAtPosition(1).toString();
        check(flashLabel.startsWith(FLASH)&&rows.getAdapter().isEnabled(1)==flash,"Flash state");
        if(!flash){
            int why=CodexDriver.unavailable(a,Engine.CODEX,VENDOR,new Selection(FLASH,""));
            check(why==R.string.engine_codex_flash_catalog
                &&flashLabel.contains(a.getString(R.string.model_agent_unsupported))
                &&flashLabel.contains(a.getString(why)),"Flash rejection reason");
        }
        ui.choose(PRO);ui.choose("(max)");
        ui.ui.click("modePicker");ui.option("Agent · ADK");
        var pro=new Selection(PRO,"max");
        check(panel.engine()==Engine.ADK&&pro.equals(panel.choices().model()),"shared Pro changed in ADK");
        ui.ui.click("modePicker");ui.option("Agent · Codex");
        check(panel.engine()==Engine.CODEX&&pro.equals(panel.choices().model()),"shared Pro changed in Codex");
        ui.ui.click("modePicker");ui.option("Agent · ADK");
        ui.ui.click("modelPicker");ui.choose(a.getString(R.string.ui_auto_prefix)+FLASH);
        String unresolved=a.getString(R.string.ai_model,a.getString(R.string.ui_choose_model));
        check(Selection.AUTO.equals(panel.choices().model())&&unresolved.contentEquals(picker.getText()),"unsigned ADK default");
        ui.ui.click("modePicker");ui.option("Agent · Codex");
        if(!flash){
            confirm(test,panel,false);
            check(panel.engine()==Engine.ADK&&Selection.AUTO.equals(panel.choices().model()),"cancel changed default");
            ui.ui.click("modePicker");ui.option("Agent · Codex");
            confirm(test,panel,true);
        }
        check(panel.engine()==Engine.CODEX&&Selection.AUTO.equals(panel.choices().model())&&
            unresolved.contentEquals(picker.getText())&&expected.equals(
                CodexDriver.resolveDefault(a,Engine.CODEX,VENDOR,panel.choices().model()).slug()),"unresolved default");
        ui.ui.click("modelPicker");ui.choose(a.getString(R.string.ui_auto_prefix)+expected);
        check(Selection.AUTO.equals(panel.choices().model())&&unresolved.contentEquals(picker.getContentDescription()),
            "explicit choice or fabricated signed-out default");
        // Exercise account-ready labels without opening a model list or constructing a network client.
        var controls=CodexPanel.class.getDeclaredMethod("controls");
        controls.setAccessible(true);
        try{
            VENDOR.configure("offline-test-"+java.util.UUID.randomUUID());
            test.runOnMainSync(()->{
                try{controls.invoke(panel);}catch(Exception e){throw new AssertionError(e);}
            });
            check(Selection.AUTO.equals(panel.choices().model())&&
                a.getString(R.string.ai_model,expected).contentEquals(picker.getText()),"resolved Codex default");
            test.checkpoint("Resolved API default "+expected+" / auto retained");
        }finally{
            VENDOR.configure(null);
            test.runOnMainSync(()->{
                try{controls.invoke(panel);}catch(Exception e){throw new AssertionError(e);}
            });
        }
        check(unresolved.contentEquals(picker.getText()),"signed-out model residue");
        trial(test,a,ui,VENDOR,"deepseek-qa-preview",expected);
        ui.ui.click("builtinTab");ui.option("OpenAI");ui.option("API Key");
        trial(test,a,ui,ApiVendor.OPENAI,"gpt-qa-codex",ApiVendor.OPENAI.defaultId(false));
        ui.ui.click("builtinTab");ui.option(VENDOR.title);
        if(previous==Engine.ADK){ui.ui.click("modePicker");ui.option("Agent · ADK");}
        check(ApiVendor.selected==VENDOR&&!VENDOR.ready()&&!a.operator.active()&&!AiRequestService.busy()&&
            "QA unsent model draft".contentEquals(((EditText)field(panel,"input")).getText()),
            "switch changed account, sent or discarded draft");
        test.checkpoint("DeepSeek picker explicit/default, cancel, shared Pro and effort, draft retained. Flash="+flash);
    }

    private static void trial(StudioAiChecks test,StudioActivity a,CodexUiChecks ui,ApiVendor vendor,
                              String id,String automatic)throws Exception{
        var panel=ui.panel;
        check(panel.engine()==Engine.CODEX&&ApiVendor.selected==vendor&&!vendor.ready(),"signed-out Codex only");
        var previous=panel.choices().model();
        ui.ui.click("modelPicker");ui.choose(a.getString(R.string.ui_custom_model));
        var form=(AlertDialog)field(panel,"popup");
        var input=ApiChecks.keyField(form.getWindow().getDecorView());
        var ok=form.getButton(AlertDialog.BUTTON_POSITIVE);
        check(input!=null&&a.getString(R.string.ui_model_id).contentEquals(input.getHint()),"model ID form");
        String other=vendor==VENDOR?"gpt-qa-other":"deepseek-qa-other";
        test.runOnMainSync(()->{
            input.setText(other);ok.performClick();
            check(form.isShowing()&&input.getError()!=null&&previous.equals(panel.choices().model())&&
                vendor.entry(other)==null,"foreign model remembered");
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
        check(Selection.AUTO.equals(panel.choices().model())&&
            a.getString(R.string.ai_model,a.getString(R.string.ui_choose_model)).contentEquals(picker.getText()),
            "trial promoted to default or fabricated signed-out selection");
        test.checkpoint(vendor.title+" trial selected, foreign ID rejected, unsigned default retained");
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
                check(!rows.getAdapter().isEnabled(i)&&label.contains(a.getString(message))
                    &&!label.contains(a.getString(R.string.model_agent_unsupported)),"vision mistaken for agent support");
                verified++;
            }
            check(verified==2,"image-limited models hidden");
            test.runOnMainSync(()->dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick());
            test.waitForIdleSync();
            check(!dialog.isShowing()&&selected.equals(ui.panel.choices().model())&&screenshot.selected().equals(java.util.List.of(image)),
                "cancel dropped image or changed model");
            test.checkpoint("Known and unconfirmed image support, disabled rows and attachment retained");
        }finally{test.runOnMainSync(screenshot::clear);}
    }

    private static void confirm(StudioAiChecks test,CodexPanel panel,boolean accept)throws Exception{
        var dialog=(AlertDialog)field(panel,"popup");
        check(panel.engine()==Engine.ADK&&dialog!=null&&dialog.isShowing(),"switched before confirmation");
        TextView message=dialog.findViewById(android.R.id.message);
        check(message!=null&&message.getText().toString().contains(FLASH)&&message.getText().toString().contains(PRO),
            "missing model change disclosure");
        test.runOnMainSync(()->dialog.getButton(accept?AlertDialog.BUTTON_POSITIVE:AlertDialog.BUTTON_NEGATIVE).performClick());
        test.waitForIdleSync();
    }
}
