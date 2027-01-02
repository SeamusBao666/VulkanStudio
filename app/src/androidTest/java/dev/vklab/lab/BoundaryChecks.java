package dev.vklab.lab;

import android.app.AlertDialog;
import android.text.InputType;
import android.widget.*;
import java.io.IOException;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioAiChecks.check;

/** Test APK only, after LinkChecks has required a signed-out disposable AVD. */
final class BoundaryChecks {
    private final StudioAiChecks test;
    private final StudioActivity activity;
    private final StudioControls controls;
    private final Object owner=new Object();
    private AlertDialog dialog;
    private EditText edit;
    private LinearLayout group;
    private boolean longPressed,changed;
    BoundaryChecks(StudioAiChecks test,StudioActivity activity){
        this.test=test;this.activity=activity;controls=activity.controls;
    }
    private void show(){
        var box=new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        group=new LinearLayout(activity);
        var button=new Button(activity);
        button.setText("ordinary");
        button.setOnClickListener(v->{throw new AssertionError("stale control invoked");});
        button.setOnLongClickListener(v->{
            longPressed=controls.clickOwner()==owner;
            try{
                controls.perform(obj("action","ui_list"),owner,false);
                throw new AssertionError("nested tool call");
            }catch(IOException expected){return true;}
        });
        group.addView(button);box.addView(group);
        edit=new EditText(activity);
        edit.setHint("draft");
        edit.setSingleLine();
        edit.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence text,int start,int count,int after){}
            public void onTextChanged(CharSequence text,int start,int before,int count){}
            public void afterTextChanged(android.text.Editable text){changed=controls.clickOwner()==owner;}
        });
        box.addView(edit);
        var privateField=new EditText(activity);
        privateField.setHint("private");
        privateField.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        box.addView(privateField);
        var parent=new LinearLayout(activity);
        parent.setOnClickListener(v->{throw new AssertionError("protected parent invoked");});
        var secret=new TextView(activity);
        secret.setText("protected child");controls.protect(secret);controls.library(secret);
        parent.addView(secret);box.addView(parent);
        dialog=StudioControls.dialog(activity,StudioControls.NORMAL)
            .setTitle("Input boundaries").setView(box).show();
        dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
    }
    private JSONObject target(String operation,String label)throws Exception{
        var screen=controls.perform(obj("action","ui_list"),owner,true);
        var items=screen.getJSONArray("controls");
        check(!items.toString().contains("private")&&!items.toString().contains("protected child"),"private label");
        for(int i=0;i<items.length();i++){
            var item=items.getJSONObject(i);
            if(label.equals(item.getString("label"))&&operation.equals(item.getString("action")))
                return obj("action",operation,"target",item.getString("target"));
        }
        throw new AssertionError("missing control "+operation);
    }
    private void denied(JSONObject command,Object caller,boolean library)throws Exception{
        try{
            controls.perform(command,caller,library);
            throw new AssertionError("accepted private or stale target");
        }catch(IOException expected){check(!controls.clicking(),"origin retained");}
    }
    private void verify(){
        try{
            denied(target("ui_click","ordinary"),new Object(),true);
            controls.perform(target("ui_long","ordinary"),owner,true);
            check(longPressed&&!controls.clicking(),"long press lost caller");
            controls.perform(target("ui_input","draft").put("text","123"),owner,true);
            check(changed&&!controls.clicking(),"text watcher lost caller");
            var stale=target("ui_click","ordinary");
            controls.library(group);
            denied(stale,owner,false);
            stale=target("ui_click","ordinary");
            controls.protect(group);controls.library(group);
            denied(stale,owner,true);
            var fill=target("ui_input","draft").put("text","def");
            edit.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_VARIATION_PASSWORD);
            edit.setTransformationMethod(null);
            denied(fill,owner,true);
            check(edit.getText().toString().equals("123"),"changed protected input");
            var list=controls.perform(obj("action","ui_list"),owner,true);
            check(!list.toString().contains("draft")&&!list.toString().contains("ordinary"),"reclassified control");
        }catch(Exception e){throw new AssertionError(e);}
    }
    @android.annotation.TargetApi(36)
    private void platformBindings()throws Exception{
        var ids=new java.util.HashSet<String>();
        try(var input=activity.getAssets().open("app_functions.xml")){
            var xml=android.util.Xml.newPullParser();
            xml.setInput(input,"UTF-8");
            while(xml.next()!=org.xmlpull.v1.XmlPullParser.END_DOCUMENT){
                if(xml.getEventType()==org.xmlpull.v1.XmlPullParser.START_TAG&&"function_id".equals(xml.getName()))
                    check(ids.add(xml.nextText()),"duplicate function");
            }
        }
        var fixture=new java.util.HashMap<>(java.util.Map.of("state","state","listFiles","list","readFile","read","listSkills","skill_list",
            "readSkill","skill_read","diagnostics","log","edit","edit","ui","ui_scroll","tap","tap"));
        fixture.putAll(java.util.Map.of("build","build","run","run","status","execution_status","openGit","open_git","samples","samples"));
        for(String op:java.util.List.of("terminalPwd","terminalCd","terminalLs","terminalSave",
                "terminalTree","terminalGrep","terminalHead","terminalTail","terminalWc","terminalDiff",
                "terminalSort","terminalUniq","terminalPipe","gitChanges",
                "gitStatus","gitBranches","gitLog","gitDiff","gitInit","gitAdd","gitUnstage",
                "gitCommit","gitCreateBranch","gitSwitch","gitRestoreFile","gitRestore")){
            fixture.put(op,op.replaceAll("([A-Z])","_$1").toLowerCase(java.util.Locale.ROOT));
        }
        check(fixture.size()==40,"platform binding count");
        for(var item:fixture.entrySet()){
            String name=item.getKey(),id=StudioFunctions.PREFIX+name;
            check(ids.remove(id),"missing platform binding "+name);
            var args=new android.app.appsearch.GenericDocument.Builder<>("","","params");
            switch(name){
                case "edit" -> args.setPropertyString("path",Project.ENTRY).setPropertyString("old","return 0").setPropertyString("text","return 7");
                case "readFile","gitDiff","terminalHead","terminalTail","terminalWc","terminalSort","terminalUniq" ->
                    args.setPropertyString("path",Project.ENTRY);
                case "terminalDiff" -> args.setPropertyString("path",Project.ENTRY).setPropertyString("to","lib.cpp");
                case "terminalGrep" -> args.setPropertyString("text","main");
                case "terminalPipe" -> args.setPropertyString("text","cat main.cpp | wc -l");
                case "gitChanges" -> args.setPropertyString("target","staged");
                case "gitAdd","gitUnstage","gitRestoreFile" -> args.setPropertyString("revision","1".repeat(40)).setPropertyString("path",Project.ENTRY);
                case "gitCommit" -> args.setPropertyString("revision","1".repeat(40)).setPropertyString("subject","fixture");
                case "gitSwitch","gitCreateBranch" -> args.setPropertyString("revision","1".repeat(40)).setPropertyString("name","topic");
                case "gitRestore" -> args.setPropertyString("revision","1".repeat(40)).setPropertyString("commit","2".repeat(40));
                case "readSkill" -> args.setPropertyString("name","fixture");
                case "tap" -> args.setPropertyLong("x",100).setPropertyLong("y",250).setPropertyLong("x2",900).setPropertyLong("y2",250);
                case "ui" -> args.setPropertyString("action","ui_scroll").setPropertyString("target","fixture").setPropertyLong("value",-1);
            }
            var command=StudioFunctions.parse(id,args.build()).action();
            check(item.getValue().equals(command.getString("action"))&&!StudioActions.internalOnly(command),
                "incorrect platform action "+name);
        }
        check(ids.isEmpty(),"unexpected platform function");
        for(long value:new long[]{0,2,Long.MAX_VALUE}){
            var args=new android.app.appsearch.GenericDocument.Builder<>("","","params").setPropertyString("action","ui_scroll")
                .setPropertyString("target","fixture").setPropertyLong("value",value).build();
            try{StudioFunctions.parse(StudioFunctions.PREFIX+"ui",args);throw new AssertionError("invalid scroll");}
            catch(IOException|IllegalArgumentException|ArithmeticException expected){}
        }
    }
    private AlertDialog importDialog(){
        try{return (AlertDialog)StudioAiChecks.field(activity,"importDialog");}
        catch(Exception e){throw new AssertionError(e);}
    }
    private void projectSearch()throws Exception{
        var ui=(StudioUi)StudioAiChecks.field(activity,"ui");
        var runner=(DeviceRunner)StudioAiChecks.field(activity,"deviceRunner");
        var denied=new StudioActions(activity,ui,runner,false);
        var search=StudioActions.parse(obj("action","projects","text","  #openxr ").toString());
        try{denied.projects(search,1);throw new AssertionError("searched private tags without a grant");}
        catch(IOException expected){}
        var granted=new StudioActions(activity,ui,runner,true);
        String name="Search"+Long.toHexString(android.os.SystemClock.elapsedRealtimeNanos());
        var sample=new Project(name,"cpp",java.util.Map.of(Project.ENTRY,"int main(){return 0;}"));
        String key=sample.key();
        check(!activity.getFileStreamPath(key).exists(),"search fixture collision");
        sample.store(activity,key);
        try{
            test.runOnMainSync(()->{
                try{
                    var tags=new Tags(activity,ui,"projects");
                    tags.operate(key,"add","OpenXR","");
                    check(tags.display(key).equals(Tags.reader(activity).apply(key)),"tag title mismatch");
                }catch(Exception e){throw new AssertionError(e);}
            });
            var prefs=activity.getSharedPreferences("studio-tags",0);
            var before=prefs.getAll();
            int offset=new LibraryOrder(activity,LibraryOrder.PROJECTS)
                .arrange(LibraryOrder.projectFiles(activity)).indexOf(key);
            check(offset>=0,"search fixture missing");
            for(String term:new String[]{"  #openxr ",name.toUpperCase(java.util.Locale.ROOT),""}){
                var page=granted.projects(search.put("text",term).put("offset",offset),1);
                var rows=page.getJSONArray("projects");
                check(rows.length()==1&&rows.getString(0).equals(name),"search page");
            }
            check(granted.projects(search.put("text","missing-"+name),1).getJSONArray("projects").length()==0,
                "unrelated row returned");
            check(before.equals(prefs.getAll()),"lookup changed tag preferences");
        }finally{test.runOnMainSync(()->check(activity.deleteSaved(key),"remove temporary search fixture"));}
    }
    private void importFlow()throws Exception{
        var original=activity.current().copy();
        String source="int main(){return 0;}\n";
        var project=new Project("Import checks","cpp",java.util.Map.of(Project.ENTRY,source));
        String expected=source.replace("return 0","return 7");
        var edits=new JSONArray().put(obj("path",Project.ENTRY,"old","return 0","new","return 7"));
        var patch=obj("action","edit","base",AiPackage.revision(project),"edits",edits,
            "approval","AUTO","grant",true,"controller","fixture","run",true);
        try{
            var parsed=Project.incoming(patch.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8),project);
            check(parsed.project().source().equals(expected)&&project.source().equals(source),"staged edits");
            for(String old:new String[]{"","missing","n"}){
                try{
                    Project.replaceUnique(Project.ENTRY,source,old,"bad");
                    throw new AssertionError("accepted missing or ambiguous source");
                }catch(IOException expectedError){}
            }
            try{
                Project.incoming(patch.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8),parsed.project());
                throw new AssertionError("replayed patch");
            }catch(IOException expectedError){}
            test.runOnMainSync(()->{
                activity.loadDraft(project.copy());
                activity.pasteProject(patch.toString());
            });
            test.awaitUi(()->importDialog()!=null&&importDialog().isShowing()&&
                importDialog().getWindow().getDecorView().hasWindowFocus(),"import review");
            test.runOnMainSync(()->{
                check(activity.current().source().equals(source),"applied before confirmation");
                try{
                    var review=controls.perform(obj("action","ui_list"),owner,true);
                    check(review.optBoolean("userRequired")&&review.getJSONArray("controls").length()==0,
                        "import consent exposed");
                }catch(Exception e){throw new AssertionError(e);}
                var stale=importDialog();
                activity.loadDraft(project.copy());
                check(!stale.isShowing(),"review survived workspace reload");
                stale.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            });
            test.waitForIdleSync();
            test.runOnMainSync(()->{
                check(activity.current().source().equals(source),"late import confirmation");
                activity.pasteProject(patch.toString());
            });
            test.awaitUi(()->importDialog()!=null&&importDialog().isShowing(),"second import review");
            test.press(activity.getString(R.string.ui_apply_changes));
            test.awaitUi(()->activity.current().source().equals(expected),"approved import readback");
            test.runOnMainSync(()->{
                check(activity.approvalMode()==Approval.MANUAL&&!activity.operator.active()
                    &&!activity.deviceActive()&&activity.acceptsFunction(),"import affected authority");
                activity.loadDraft(project.copy());
                try{
                    var actions=new StudioActions(activity,(StudioUi)StudioAiChecks.field(activity,"ui"),
                        (DeviceRunner)StudioAiChecks.field(activity,"deviceRunner"),false);
                    var edit=StudioActions.parse(obj("action","edit","path",Project.ENTRY,"old","return 0","text","return 7").toString());
                    actions.execute(edit);
                    check(activity.current().sameContents(parsed.project()),"agent and share edits differ");
                }catch(Exception e){throw new AssertionError(e);}
            });
        }finally{
            test.runOnMainSync(()->{activity.loadDraft(original);activity.persist();});
        }
    }
    void run()throws Exception{
        try{
            SharedChecks.run();
            platformBindings();
            projectSearch();
            importFlow();
            test.runOnMainSync(this::show);
            test.awaitUi(()->dialog.getWindow().getDecorView().hasWindowFocus(),"fixture dialog focus");
            test.runOnMainSync(this::verify);
            test.runOnMainSync(dialog::dismiss);
            test.awaitUi(activity::hasWindowFocus,"editor focus");
            check(activity.approvalMode()==Approval.MANUAL&&!activity.operator.active(),"permission changed");
            for(String op:new String[]{"authorize","approval","grant","login","set_approval","permissions"}){
                try{
                    StudioActions.parse(obj("action",op,"value",1).toString());
                    throw new AssertionError("unexpected authority action "+op);
                }catch(IOException expected){}
            }
        }finally{test.runOnMainSync(()->{
            if(dialog!=null)dialog.dismiss();
            activity.finish();
        });}
    }
}
