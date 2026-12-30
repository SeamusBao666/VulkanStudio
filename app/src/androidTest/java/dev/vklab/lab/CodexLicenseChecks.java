package dev.vklab.lab;

import android.content.Intent;
import android.os.Bundle;
import java.util.concurrent.FutureTask;
import org.json.JSONObject;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioAiChecks.check;

/** Offline, through the same foreground control route used by Agent, MCP and App Functions. */
final class CodexLicenseChecks {
    private final StudioAiChecks test;
    private StudioActivity a;

    CodexLicenseChecks(StudioAiChecks test){this.test=test;}

    private JSONObject perform(JSONObject command)throws Exception{
        var task=new FutureTask<>(()->a.controls.perform(command,this,false));
        test.runOnMainSync(task);
        return task.get();
    }
    private JSONObject list()throws Exception{return perform(obj("action","ui_list"));}
    private JSONObject find(JSONObject screen,String action,String label)throws Exception{
        var controls=screen.getJSONArray("controls");
        for(int i=0;i<controls.length();i++){
            var item=controls.getJSONObject(i);
            if(action.equals(item.getString("action"))&&label.equals(item.getString("label")))return item;
        }
        return null;
    }
    private void use(String action,String label,String text)throws Exception{
        for(int i=0;i<120;i++){
            var screen=list();
            var item=find(screen,action,label);
            if(item!=null){
                var reply=perform(obj("action",action,"target",item.getString("target"),"text",text));
                check(reply.getBoolean("dispatched")&&(text==null||reply.optBoolean("inputApplied")),"dispatch "+label);
                test.waitForIdleSync();
                return;
            }
            if(label.equals(a.getString(R.string.codex_licenses))&&screen.optBoolean("dialog")&&
                    find(screen,"ui_click",a.getString(R.string.ui_source_code))!=null){
                var scroll=find(screen,"ui_scroll","滚动");
                if(scroll!=null)perform(obj("action","ui_scroll","target",scroll.getString("target"),"value",1));
            }
            Thread.sleep(100);
        }
        throw new AssertionError("unavailable "+label);
    }
    private void click(int id)throws Exception{use("ui_click",a.getString(id),null);}
    private void page(String... expected)throws Exception{
        for(int i=0;i<120;i++){
            String value=list().optString("licensePage");
            if(java.util.Arrays.stream(expected).allMatch(value::contains))return;
            Thread.sleep(100);
        }
        throw new AssertionError("missing "+expected[0]);
    }
    private void search(String query)throws Exception{
        use("ui_input",a.getString(R.string.codex_notices_query),query);
        click(R.string.codex_notices_search);
    }
    void run(Bundle out)throws Exception{
        var intent=new Intent(test.getTargetContext(),StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        a=(StudioActivity)test.startActivitySync(intent);
        try{
            test.awaitUi(a::foreground,"foreground");
            click(R.string.ui_more_options);
            click(R.string.ui_about_app);
            click(R.string.codex_licenses);
            use("ui_click","VicoFun · LICENSE",null);
            page("Apache License","Version 2.0, January 2004");
            click(R.string.ui_close);
            use("ui_click","VicoFun · NOTICE",null);
            page("Seamus Bao","Apache-2.0","Third-party");
            click(R.string.ui_close);
            if(!BuildConfig.CODEX_ISOLATED){
                check(find(list(),"ui_click",a.getString(R.string.codex_sources))==null,"unexpected source");
                click(R.string.ui_close);
                click(R.string.ui_close);
                out.putString("driver-licenses","PASS · VicoFun license, Codex omitted");
                return;
            }
            search(a.getString(R.string.codex_sources));
            click(R.string.codex_sources);
            page("https://github.com/openai/codex/tree/rust-v0.180.0","assets/codex-licenses/"+LocalClang.targetAbi()+
                "/notices.zip","Mozilla Public License 2.0","nucleo-matcher","https://static.crates.io/");
            click(R.string.codex_notices_next);
            page("symphonia-metadata");
            click(R.string.codex_notices_prev);
            page("https://github.com/openai/codex/tree/");
            click(R.string.ui_close);
            search("OpenAI Codex · NOTICE");
            use("ui_click","OpenAI Codex · NOTICE",null);
            page("OpenAI Codex","Ratatui");
            click(R.string.ui_close);
            search("OpenAI Codex · LICENSE");
            use("ui_click","OpenAI Codex · LICENSE",null);
            page("Apache License","Version 2.0");
            click(R.string.ui_close);
            search(a.getString(R.string.codex_changes));
            click(R.string.codex_changes);
            page("modified by VicoFun","studio_jni.rs");
            click(R.string.ui_close);
            search("no-such-licensed-component-4212");
            page(a.getString(R.string.ui_no_matches_try_a_different_search));
            search("option-ext v0.2.0");
            use("ui_click","option-ext v0.2.0 · option-ext-0.2.0/LICENSE.txt",null);
            page("Mozilla Public License Version 2.0");
            click(R.string.ui_close);
            click(R.string.ui_close);
            check(!list().has("licensePage"),"no published text outside reader");
            click(R.string.ui_close);
            out.putString("driver-licenses","PASS · About, offline sources, pages, NOTICE, changes, Apache and MPL");
        }finally{test.runOnMainSync(a::finish);}
    }
}
