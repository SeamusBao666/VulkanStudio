package dev.vklab.lab;

import android.app.AlertDialog;
import android.os.SystemClock;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioAiChecks.*;

/** Disposable preview AVD only. No real account, URL handler, approval or network. */
final class CodexUiChecks {
    private static final String SOURCE="int main(){return 31415;}";
    private static final String PROMPT="只调用 read 读取 main.cpp，核对返回值。";
    private static final String DONE="已核对返回值 31415";
    private final StudioAiChecks test;
    final ApiChecks ui;
    private final ApiVendor vendor;
    final String model,effort;
    private final boolean longTask;
    private final String opaque=UUID.randomUUID().toString(),call="call_"+UUID.randomUUID();
    private final List<ProviderContract.Mock> posts=new CopyOnWriteArrayList<>();
    final CodexPanel panel;
    private final StudioActivity a;

    static void run(StudioAiChecks test,StudioActivity a,boolean deepseek,boolean flash)throws Exception{
        check(BuildConfig.CODEX_ISOLATED&&DriverChecks.preview(a)&&!new ChatGptAuth(a).signedIn()
            &&ApiVendor.selected==null&&Arrays.stream(ApiVendor.values()).noneMatch(v->v.ready()||ApiKeyStorage.saved(a,v)),
            "requires signed-out disposable preview");
        new CodexUiChecks(test,a,deepseek?ApiVendor.DEEPSEEK:ApiVendor.OPENAI,flash).exercise();
    }
    static void api(StudioAiChecks test,StudioActivity a,ApiVendor vendor)throws Exception{
        check(DriverChecks.preview(a)&&!new ChatGptAuth(a).signedIn()&&ApiVendor.selected==null&&
            Arrays.stream(ApiVendor.values()).noneMatch(v->v.ready()||ApiKeyStorage.saved(a,v)),
            "requires empty signed-out emulator");
        new CodexUiChecks(test,a,vendor,false).api();
    }
    CodexUiChecks(StudioAiChecks test,StudioActivity a,ApiVendor vendor,boolean flash)throws Exception{
        this.test=test;this.a=a;
        ui=new ApiChecks(test);
        ui.activity=a;
        ui.panel=panel=(CodexPanel)field(field(a,"assistant"),"codex");
        this.vendor=vendor;
        longTask=flash;
        model=vendor==ApiVendor.DEEPSEEK&&!flash?"deepseek-v4-pro":vendor.ids.get(0);
        effort=vendor==ApiVendor.DEEPSEEK?"max":"none";
    }
    private <T>T main(Callable<T> work)throws Exception{
        var task=new FutureTask<>(work);
        test.runOnMainSync(task);
        return task.get();
    }
    /** The API route is selected through the actual mode popup. Test the user-visible rows, not the enum. */
    void selectHarness()throws Exception{
        var selection=main(()->panel.choices().model());
        int epoch=BuildConfig.DSH_STANDALONE?main(()->(int)field(a,"foregroundEpoch")):0;
        boolean stopped=BuildConfig.DSH_STANDALONE&&main(()->DshSetup.firstUse(a));
        ui.click("modePicker");
        if(BuildConfig.DSH_STANDALONE)main(()->{
            var popup=(PopupWindow)field(field(panel,"menus"),"popup");
            var rows=(ViewGroup)((ViewGroup)popup.getContentView()).getChildAt(0);
            var titles=new ArrayList<String>();
            for(int i=0;i<rows.getChildCount();i++){
                View row=rows.getChildAt(i);
                if(!(row instanceof ViewGroup group)||group.getChildCount()!=2||
                    !(group.getChildAt(0) instanceof TextView name))continue;
                String title=name.getText().toString();
                if(!Objects.toString(row.getContentDescription(),"").startsWith(title+" · "))continue;
                check(!text(row).contains("Termux"),"external terminal in standalone menu");
                String note=((TextView)group.getChildAt(1)).getText().toString();
                if(title.equals("Agent · DeepSeek Harness"))
                    check(row.isEnabled()&&note.equals(a.getString(R.string.dsh_standalone_entry))&&note.equals("API Key"),"DSH API Key label");
                if(title.equals("Agent · ADK"))check(note.equals(a.getString(R.string.engine_default)),"ADK default label");
                if(title.equals("Agent · Codex")&&row.isEnabled()&&RuntimePeer.available(a))
                    check(note.equals("OpenAI / DeepSeek / GLM"),"Codex provider label");
                titles.add(title);
            }
            check(titles.size()==4&&new HashSet<>(titles).equals(Set.of(a.getString(R.string.ui_chat_mode),
                "Agent · ADK","Agent · Codex","Agent · DeepSeek Harness")),"expected Chat and three agents");
            return null;
        });
        option("Agent · DeepSeek Harness");
        if(BuildConfig.DSH_STANDALONE){
            test.awaitUi(()->panel.engine()==AgentDriver.Engine.DSH&&a.hasWindowFocus(),"DSH picker only");
            test.waitForIdleSync();
            check(main(()->a.foreground()&&(int)field(a,"foregroundEpoch")==epoch&&
                !a.operator.active()&&DshSetup.firstUse(a)==stopped&&
                selection.equals(panel.choices().model())),"mode switch launched a component or replaced the model");
        }
    }
    void option(String label)throws Exception{
        main(()->{
            var popup=(PopupWindow)field(field(panel,"menus"),"popup");
            var rows=(ViewGroup)((ViewGroup)popup.getContentView()).getChildAt(0);
            for(int i=0;i<rows.getChildCount();i++){
                View row=rows.getChildAt(i);
                if(Objects.toString(row.getContentDescription(),"").startsWith(label+" · ")){
                    check(row.isEnabled()&&row.performClick(),"disabled "+label);
                    return null;
                }
            }
            throw new AssertionError("missing "+label);
        });
        test.waitForIdleSync();
    }
    void choose(String value)throws Exception{
        main(()->{
            var rows=((AlertDialog)field(panel,"popup")).getListView();
            for(int i=0;i<rows.getCount();i++){
                String label=rows.getItemAtPosition(i).toString();
                if(value.equals(label)||value.startsWith("(")&&label.endsWith(value)){
                    check(rows.performItemClick(rows.getChildAt(i-rows.getFirstVisiblePosition()),i,rows.getItemIdAtPosition(i)),
                        "model row rejected");
                    return null;
                }
            }
            throw new AssertionError("missing model or effort");
        });
        test.waitForIdleSync();
    }
    private static String frame(JSONObject item){return "data: "+item+"\n\n";}
    // 7 double reads, 6 single reads and a final summary. Stream discarded
    // reasoning events lazily to exercise the old aggregate 8 MiB cutoff.
    private String flash(int n)throws Exception{
        if(n==13)return reply(true);
        var items=new JSONArray().put(obj("type","reasoning","id","rs_"+n,"summary",new JSONArray(),
            "content",new JSONArray().put(obj("type","reasoning_text","text",opaque+"-"+n))));
        for(int k=0;k<(n<7?2:1);k++)items.put(obj("type","function_call","id","fc_"+n+"_"+k,
            "call_id","call_"+n+"_"+k,"name",k==0?"read":"state","status","completed",
            "arguments",k==0?obj("path",Project.ENTRY).toString():"{}"));
        var response=obj("id","flash_"+n,"model",model,"output",items,"status","completed",
            "usage",obj("input_tokens",15000,"input_tokens_details",obj("cached_tokens",14000),
                "output_tokens",250,"total_tokens",15250));
        var stream=new StringBuilder(frame(obj("type","response.created","response",obj("id","flash_"+n))));
        for(int i=0;i<items.length();i++)stream.append(frame(obj("type","response.output_item.done",
            "output_index",i,"item",items.get(i))));
        return stream.append(frame(obj("type","response.completed","response",response))).toString();
    }
    private ProviderContract.Mock large(java.net.URL url,String last){
        return new ProviderContract.Mock(url,last,false){
            public InputStream getInputStream()throws IOException{
                String chunk=frame(obj("type","response.reasoning_text.delta","delta","x".repeat(8192)));
                var bytes=chunk.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                var prefix=java.util.stream.IntStream.range(0,1050)
                    .mapToObj(i->(InputStream)new ByteArrayInputStream(bytes));
                var in=super.getInputStream();
                // Only emit deltas after response.created.
                var full=in.readAllBytes();
                int split=data.indexOf("\n\n")+2;
                var head=new ByteArrayInputStream(full,0,split);
                var tail=new ByteArrayInputStream(full,split,full.length-split);
                return new SequenceInputStream(Collections.enumeration(java.util.stream.Stream.concat(
                    java.util.stream.Stream.of(head),java.util.stream.Stream.concat(prefix,java.util.stream.Stream.of(tail))).toList()));
            }
        };
    }
    private String reply(boolean done)throws Exception{
        var items=new JSONArray();
        if(done){
            items.put(obj("type","message","role","assistant","id","msg_2","phase","final_answer",
                "status","completed","content",new JSONArray().put(obj("type","output_text","text",DONE))));
        }else{
            var reasoning=obj("type","reasoning","id","rs_1","summary",new JSONArray());
            if(vendor==ApiVendor.DEEPSEEK)
                reasoning.put("content",new JSONArray().put(obj("type","reasoning_text","text",opaque)));
            else reasoning.put("encrypted_content",opaque);
            items.put(reasoning).put(obj("type","function_call","call_id",call,"id","fc_1","name","read",
                "arguments",obj("path",Project.ENTRY).toString(),"status","completed"));
        }
        var id=done?"resp_2":"resp_1";
        var response=obj("id",id,"model",model,"output",items,"status","completed",
            "usage",obj("input_tokens",42,"output_tokens",8,"total_tokens",50));
        var body=new StringBuilder(frame(obj("type","response.created","response",obj("id",id))));
        for(int i=0;i<items.length();i++)body.append(frame(obj("type","response.output_item.done",
            "output_index",i,"item",items.get(i))));
        return body.append(frame(obj("type","response.completed","response",response))).toString();
    }
    static String text(View view){
        if(view instanceof TextView label)return label.getText().toString();
        var result=new StringBuilder();
        if(view instanceof ViewGroup rows)for(int i=0;i<rows.getChildCount();i++)result.append(text(rows.getChildAt(i)));
        return result.toString();
    }
    private StudioOperator.ProviderTask send(Object offline)throws Exception{
        return main(()->{
            var send=(View)field(panel,"send");
            check(field(panel,"builtin")==offline&&vendor.ready()&&ApiVendor.selected==vendor
                &&panel.engine()==AgentDriver.Engine.CODEX&&!a.operator.active(),"wrong synthetic account or driver");
            check(send.isShown()&&send.isEnabled()&&"SEND".equals(String.valueOf(send.getTag())),
                "inactive send button tag="+send.getTag());
            check(send.performClick()&&a.operator.active(),"send ignored");
            return (StudioOperator.ProviderTask)field(field(a.operator,"current"),"modelTask");
        });
    }
    private void report(StudioOperator.ProviderTask task)throws Exception{
        var driver=field(task,"driver");
        test.checkpoint("Codex UI "+vendor+" uid="+field(driver,"worker")+" mock="+posts.size()+
            " post="+task.totals().posts()+" tools="+task.totals().tools()+" "+field(driver,"diagnostic"));
    }
    private void verify()throws Exception{
        check(posts.size()==3,"expected one cancelled request and two completed requests, got "+posts.size());
        for(int n=0;n<3;n++){
            var body=new JSONObject(posts.get(n).sent.toString("UTF-8"));
            var input=body.getJSONArray("input");
            check(model.equals(body.getString("model"))&&effort.equals(body.getJSONObject("reasoning").getString("effort"))
                &&body.getBoolean("stream")&&!body.getBoolean("store"),"wrong Responses selection");
            if(n<2){
                check(!input.toString().contains(SOURCE)&&!input.toString().contains(opaque),"unselected input");
                continue;
            }
            int continuation=0,results=0;
            for(int i=0;i<input.length();i++){
                var item=input.getJSONObject(i);
                if(item.getString("type").equals("reasoning")){
                    String value=vendor==ApiVendor.DEEPSEEK?item.getJSONArray("content").getJSONObject(0).getString("text"):
                        item.getString("encrypted_content");
                    check(opaque.equals(value),"continuation changed");
                    continuation++;
                }
                if(item.getString("type").equals("function_call_output")){
                    var parts=item.optJSONArray("output");
                    var result=new JSONObject(parts==null?item.getString("output"):parts.getJSONObject(0).getString("text"));
                    check(call.equals(item.getString("call_id"))&&SOURCE.equals(result.getString("text")),"wrong tool result");
                    results++;
                }
            }
            check(results==1&&continuation==1,"missing or duplicated continuation or read result");
        }
        var feed=main(()->text(((ChatFeed)field(panel,"feed")).view));
        check(feed.contains(DONE)&&feed.contains("Agent · Codex · "+vendor.title+" · "+model+" · "+effort)
            &&!feed.contains(opaque),"answer, receipt or private continuation");
    }
    // Exercise the account form and both real upstream loops, with no usable
    // secret and no delegate to a network connection in this test process.
    private void api()throws Exception{
        var previous=panel.engine();
        var source=new Project("ModelUi"+Long.toHexString(SystemClock.elapsedRealtimeNanos()),"cpp",Map.of(Project.ENTRY,SOURCE));
        String lookup=ProviderContract.wire(vendor,obj("action","read","path",Project.ENTRY).toString(),true);
        String result=ProviderContract.wire(vendor,DONE,false);
        String endpoint=vendor.url(model);
        boolean glm=vendor==ApiVendor.GLM;
        if(glm)check("https://open.bigmodel.cn/api/paas/v4/chat/completions".equals(endpoint)
            &&vendor.ids.equals(List.of("glm-4.7-flash","glm-4.6v-flash")),"GLM endpoint or models");
        var unexpected=new java.util.concurrent.atomic.AtomicInteger();
        java.net.URL.setURLStreamHandlerFactory(protocol->!Set.of("http","https").contains(protocol)?null:
            new java.net.URLStreamHandler(){
                @Override protected java.net.URLConnection openConnection(java.net.URL url)throws IOException{
                    int index=posts.size();
                    if(!url.toString().equals(endpoint)||index>=(glm?12:4)){
                        unexpected.incrementAndGet();throw new IOException("unexpected request");
                    }
                    String body=index%2==0?lookup:result;
                    if(glm&&index>=2)body=body.replace(model,vendor.ids.get(1));
                    var mock=new ProviderContract.Mock(url,body,false);
                    posts.add(mock);return mock;
                }
            });
        main(()->{
            check(a.approvalMode()==Approval.MANUAL&&!a.operator.active()&&!a.getFileStreamPath(source.key()).exists(),
                "manual mode and new project required");
            a.loadDraft(source);a.ai();return null;
        });
        test.waitForIdleSync();
        try{
            ui.click("builtinTab");option(vendor.title);
            ui.enterKey();
            if(!glm){
                ui.click("modelPicker");choose(model);
                if(vendor==ApiVendor.GEMINI)choose(a.getString(R.string.ui_provider_default));
            }
            var selection=panel.choices().model();
            check(ApiVendor.selected==vendor&&vendor.ready()&&posts.isEmpty()&&!ApiKeyStorage.saved(a,vendor)&&
                model.equals(selection.slug()),"account setup");
            var history=(AiHistory)field(panel,"history");
            boolean remember=history.enabled();
            history.enabled(false);
            try{
                if(glm)glmMenu(false,false);
                agents(source,null);
                if(glm){
                    var image=DriverChecks.color(android.graphics.Color.CYAN);
                    var refs=(AiScreenshot)field(panel,"screenshot");
                    main(()->{refs.restoreSelection(List.of(image));return null;});
                    glmMenu(true,false);
                    agents(source,image);
                    main(()->{refs.restoreSelection(List.of(image));return null;});
                    glmMenu(true,true);
                    ui.click("modePicker");test.press(a.getString(R.string.ui_chat_mode));
                    check(panel.choices().preview()&&vendor.ids.get(1).equals(panel.choices().model().slug())
                        &&refs.selected().equals(List.of(image)),"Chat lost GLM selection or image");
                    agents(source,image);
                }
                check(unexpected.get()==0,"unexpected API request");
            }finally{history.enabled(remember);}
            // Restore a Codex preference only after leaving the incompatible API.
            if(previous==AgentDriver.Engine.CODEX){
                ui.click("builtinTab");option(ApiVendor.DEEPSEEK.title);
            }
            if(previous!=panel.engine()){ui.click("modePicker");option("Agent · "+previous.title);}
            check(a.getSharedPreferences("agent_driver",0).edit().commit(),"restore driver");
        }finally{
            main(()->{a.operator.interrupt("测试结束");vendor.configure(null);ApiVendor.selected=null;return null;});
        }
    }
    private void glmMenu(boolean image,boolean manual)throws Exception{
        int count=posts.size();
        String automatic=a.getString(R.string.ui_auto_prefix)+vendor.ids.get(0);
        var frozen=panel.choices().model();
        var title=a.getString(R.string.ai_model,frozen.slug());
        check(frozen.slug().equals(vendor.ids.get(manual?1:0))&&panel.choices().automatic()!=manual
            &&main(()->title.equals(text((View)field(panel,"modelPicker")))),"GLM auto changed on attachment");
        ui.click("modelPicker");
        main(()->{
            var dialog=(AlertDialog)field(panel,"popup");
            var rows=dialog.getListView();
            check(rows.getCount()==4&&rows.getCheckedItemPosition()==(manual?2:0)
                &&a.getString(R.string.ui_custom_model).equals(rows.getItemAtPosition(3))
                &&!ApiChecks.visible(dialog.getButton(AlertDialog.BUTTON_NEUTRAL)),"GLM presets, manual ID or refresh");
            check(automatic.equals(rows.getItemAtPosition(0)),"GLM default option");
            for(int i=1;i<3;i++)check(rows.getItemAtPosition(i).toString().startsWith(vendor.ids.get(i-1)),"GLM model order");
            return null;
        });
        choose(image?vendor.ids.get(1):automatic);
        var choice=panel.choices().model();
        check(posts.size()==count&&choice.effort().isEmpty()&&choice.slug().equals(vendor.ids.get(image?1:0))
            &&panel.choices().automatic()!=image,"GLM model, discovery or reasoning level");
    }
    private void glmPost(ProviderContract.Mock post,AiImage image)throws Exception{
        var body=new JSONObject(post.sent.toString("UTF-8"));
        String expected=vendor.ids.get(image==null?0:1);
        check(expected.equals(body.getString("model"))&&body.getBoolean("stream")&&body.getJSONArray("tools").length()>0
            &&!body.has("reasoning_effort")&&!body.has("response_format")
            &&("Bearer "+ProviderContract.KEY+"ui").equals(post.getRequestProperty("Authorization")),"GLM request");
        var messages=body.getJSONArray("messages");
        var urls=new ArrayList<String>();
        for(int i=0;i<messages.length();i++){
            var parts=messages.getJSONObject(i).optJSONArray("content");
            if(parts==null)continue;
            for(int j=0;j<parts.length();j++){
                var part=parts.getJSONObject(j);
                if("image_url".equals(part.optString("type")))urls.add(part.getJSONObject("image_url").getString("url"));
            }
        }
        check(urls.equals(image==null?List.of():List.of(image.dataUrl())),"GLM missing, duplicate or unselected image");
    }
    void checkReconnect(String kind)throws Exception{
        test.awaitUi(()->a.foreground()&&!a.operator.active()&&RuntimeGate.failed(a,kind),"connection loss");
        var button=main(()->(TextView)field(panel,"reconnect"));
        test.awaitUi(()->button.isShown()&&button.isEnabled(),"connection recovery button");
        var choice=main(panel::choices);
        check(main(()->a.getString(R.string.component_reconnect).contentEquals(button.getText())&&
            button.performClick()&&a.components.probing()),"reconnect action");
        test.awaitUi(()->a.foreground()&&!a.components.probing()&&!button.isShown()&&!RuntimeGate.failed(a,kind),
            "binder-only reconnect");
        check(main(()->!a.operator.active()&&choice.model().equals(panel.choices().model())),"model changed or replay");
    }
    void codexUnavailable(int reason)throws Exception{
        ui.click("modePicker");
        var rows=main(()->(ViewGroup)((ViewGroup)((PopupWindow)field(field(panel,"menus"),"popup"))
            .getContentView()).getChildAt(0));
        check(main(()->{
            for(int i=0;i<rows.getChildCount();i++){
                var row=rows.getChildAt(i);
                if(Objects.toString(row.getContentDescription(),"").startsWith("Agent · Codex · "))
                    return !row.isEnabled()&&(BuildConfig.DSH_STANDALONE?
                        text(row).contains(a.getString(R.string.engine_codex_providers))&&
                        a.getString(reason).equals(row.getStateDescription()):text(row).contains(a.getString(reason)));
            }
            return false;
        }),"unsupported Codex was offered");
    }
    private void agents(Project source,AiImage image)throws Exception{
        for(var engine:List.of(AgentDriver.Engine.ADK)){
            if(image!=null)
                main(()->{((AiScreenshot)field(panel,"screenshot")).restoreSelection(List.of(image));return null;});
            if(vendor==ApiVendor.GLM)ui.click("modePicker");
            else codexUnavailable(vendor==ApiVendor.CLAUDE?R.string.engine_codex_claude:R.string.engine_codex_account);
            option("Agent · "+engine.title);
            int count=posts.size();
            var task=main(()->{
                ((EditText)field(panel,"input")).setText(PROMPT);
                check(panel.engine()==engine&&((View)field(panel,"send")).performClick()&&a.operator.active(),"send");
                return (StudioOperator.ProviderTask)field(field(a.operator,"current"),"modelTask");
            });
            test.awaitUi(()->!a.operator.active(),"API tool receipt");
            test.waitForIdleSync();
            var usage=task.totals();
            check(posts.size()==count+2&&usage.posts()==2&&usage.tools()==1&&usage.reports()==2,"API accounting");
            String selected=panel.choices().model().slug();
            if(selected.isEmpty())selected="auto "+new JSONObject(posts.get(count).sent.toString("UTF-8")).getString("model");
            test.checkpoint(vendor.title+" "+engine.title+" "+selected+" posts="+usage.posts()+" tools="+usage.tools());
            String next=posts.get(count+1).sent.toString("UTF-8");
            check(next.contains(SOURCE)&&!next.contains(ProviderContract.KEY)&&next.contains(
                vendor==ApiVendor.CLAUDE?"tool_use_id":vendor==ApiVendor.GLM?"tool_call_id":"functionResponse"),"missing tool output");
            if(vendor==ApiVendor.GLM)for(int i=count;i<count+2;i++)glmPost(posts.get(i),image);
            String feed=main(()->text(((ChatFeed)field(panel,"feed")).view));
            check(feed.contains(DONE)&&!feed.contains("hidden-signature")&&!feed.contains(ProviderContract.KEY)&&
                main(()->a.current().sameContents(source)&&a.approvalMode()==Approval.MANUAL),"reply, project or scope");
        }
    }
    private void exercise()throws Exception{
        var source=new Project("CodexUi"+Long.toHexString(SystemClock.elapsedRealtimeNanos()),"cpp",Map.of(Project.ENTRY,SOURCE));
        var previous=panel.engine();
        main(()->{
            check(a.approvalMode()==Approval.MANUAL&&!a.operator.active()&&!a.getFileStreamPath(source.key()).exists(),
                "requires unused project and manual mode");
            a.loadDraft(source);a.ai();return null;
        });
        test.waitForIdleSync();
        if(!BuildConfig.CHATGPT_PLAN){
            main(()->{((EditText)field(panel,"input")).setText("offline draft");return null;});
            ui.click("send");
        }else ui.click("builtinTab");
        option(vendor.title);
        if(vendor==ApiVendor.OPENAI)option("API Key");
        check(vendor==ApiVendor.selected&&!vendor.ready(),"unexpected account");
        if(!BuildConfig.CHATGPT_PLAN)check(main(()->"offline draft".contentEquals(((EditText)field(panel,"input")).getText())
            &&!AiRequestService.busy()&&!ChatGptAuth.authorizing()&&!a.operator.active()),"first provider changed draft or sent a request");
        // Signed-out accounts have no model list. Seed a test-only authenticated directory.
        check(main(()->{
            var picker=(TextView)field(panel,"modelPicker");
            var label=picker.getText().toString();
            return !picker.isEnabled()&&label.equals(a.getString(R.string.ai_model,a.getString(R.string.model_login)))
                &&label.contentEquals(picker.getContentDescription())&&label.contentEquals(picker.getTooltipText())
                &&picker.getLineCount()==1&&picker.getLayout().getEllipsisCount(0)==0;
        }),"API selection mislabeled as plan");
        main(()->{
            vendor.configure("offline-test-"+UUID.randomUUID());
            DirectoryFixture.ready(vendor,model);
            var change=CodexPanel.class.getDeclaredMethod("keyChanged",ApiVendor.class,String.class);
            change.setAccessible(true);change.invoke(panel,vendor,"");return null;
        });
        ui.click("modelPicker");choose(model);choose("("+effort+")");
        var expected=new ModelProvider.Selection(model,effort);
        check(expected.equals(field(panel,"selection")),"model not selected");
        test.waitForIdleSync();
        main(()->{
            var picker=(TextView)field(panel,"modelPicker");
            var label=a.getString(R.string.ai_selected_model,field(panel,"modelTitle"),CodexPanel.level(a,effort));
            check(label.contentEquals(picker.getText())&&label.contentEquals(picker.getContentDescription())
                &&label.contentEquals(picker.getTooltipText())&&picker.getLineCount()==1
                &&picker.getLayout().getEllipsisCount(0)==0,"model and effort only");
            test.checkpoint("API model "+label+" screenDp="+a.getResources().getConfiguration().screenWidthDp
                +" lines="+picker.getLineCount()+" ellipsis="+picker.getLayout().getEllipsisCount(0));
            return null;
        });
        var factory=CodexPanel.class.getDeclaredField("builtin");factory.setAccessible(true);
        var original=(AiMenus.Provider)factory.get(panel);
        var history=CodexPanel.class.getDeclaredField("history");history.setAccessible(true);
        var originalHistory=history.get(panel);
        var first=reply(false);var last=reply(true);
        var script=new ArrayList<String>();
        if(longTask){
            for(int n=0;n<14;n++)script.add(flash(n));
            var broken=first.replace("\"name\":\"read\"","\"name\":\"edit\"");
            script.add(broken.substring(0,broken.lastIndexOf("data: ")));
            script.add(first);
            script.add(last);
        }
        var offline=new AiMenus.Provider(original.name(),events->new ApiProvider(vendor,events,url->{
            int n=posts.size();
            if(n>(longTask?16:2)||!vendor.codexUrl().equals(url.toString()))throw new IOException("unexpected fixture request");
            var fake=longTask?(n==13?large(url,script.get(n)):new ProviderContract.Mock(url,script.get(n),false)):
                new ProviderContract.Mock(url,n==2?last:first,n==0);
            posts.add(fake);
            return fake;
        }),()->{throw new AssertionError("unexpected settings");});
        try{
            var input=(EditText)field(panel,"input");
            main(()->{
                factory.set(panel,offline);
                var synthetic=new AiHistory(a,vendor);
                synthetic.enabled(false);history.set(panel,synthetic);
                // Mirror the normal account setup callback after the in-memory binding.
                var controls=CodexPanel.class.getDeclaredMethod("controls");
                controls.setAccessible(true);controls.invoke(panel);
                input.setText(PROMPT);return null;
            });
            ui.click("modePicker");option("Agent · ADK");
            ui.click("modePicker");option("Agent · Codex");
            check(main(()->panel.engine()==AgentDriver.Engine.CODEX&&PROMPT.contentEquals(input.getText())&&
                field(panel,"builtin")==offline&&expected.equals(field(panel,"selection"))),"driver switch lost selection");
            if(longTask){
                var task=send(offline);
                test.awaitUi(()->!a.operator.active(),"long Flash task");
                report(task);
                var usage=task.totals();
                check(posts.size()==14&&usage.posts()==14&&usage.tools()==20&&usage.reports()==14&&
                    usage.input()==195042&&usage.cached()==182000&&usage.output()==3258,"Flash totals");
                var prior=new JSONObject(posts.get(13).sent.toString("UTF-8")).getJSONArray("input");
                var calls=new HashSet<String>();
                for(int n=0;n<prior.length();n++){
                    var item=prior.getJSONObject(n);
                    if("function_call_output".equals(item.opt("type")))check(calls.add(item.getString("call_id")),"duplicate");
                }
                check(calls.size()==20&&prior.toString().contains(opaque+"-12"),"continuation");
                var feed=((ChatFeed)field(panel,"feed")).view;
                check(main(()->text(feed).contains(DONE)&&!text(feed).contains(opaque)),"answer or privacy");
                main(()->{input.setText(PROMPT);return null;});
                var broken=send(offline);
                test.awaitUi(()->!a.operator.active(),"truncated Flash task");
                report(broken);
                check(posts.size()==15&&broken.totals().tools()==0&&main(()->text(feed).contains("CX-SSE-107")
                    &&a.current().sameContents(source)),"truncated post retried, wrote, or missed code");
                main(()->{input.setText("继续任务，核对当前文件。");return null;});
                var fresh=send(offline);
                test.awaitUi(()->!a.operator.active(),"manual continuation");
                report(fresh);
                check(posts.size()==17&&fresh.totals().tools()==1&&fresh.totals().reports()==2&&
                    !posts.get(15).sent.toString("UTF-8").contains(opaque)&&
                    main(()->a.current().sameContents(source)&&a.approvalMode()==Approval.MANUAL),"stale state");
                test.checkpoint("PASS Flash 14 requests, 20 tools, >8 MiB stream, truncation rejected, fresh manual continuation");
                return;
            }
            var stopped=send(offline);
            test.awaitUi(()->!posts.isEmpty()||!a.operator.active(),"Codex UI post");
            report(stopped);
            check(posts.size()==1&&posts.get(0).entered.await(10,TimeUnit.SECONDS),"first request not held");
            check(main(()->!((View)field(panel,"modePicker")).isEnabled()&&input.length()==0&&
                "STOP".equals(String.valueOf(((View)field(panel,"send")).getTag()))),"stop or driver lock missing");
            ui.click("send");
            test.awaitUi(()->!a.operator.active(),"Codex UI stop");
            check(posts.get(0).gate.await(5,TimeUnit.SECONDS)&&posts.size()==1,"request survived stop");
            main(()->{
                check(panel.engine()==AgentDriver.Engine.CODEX&&field(panel,"builtin")==offline&&
                    expected.equals(field(panel,"selection"))&&a.current().sameContents(source),"stop changed selection or draft");
                input.setText(PROMPT);return null;
            });
            var completed=send(offline);
            test.awaitUi(()->!a.operator.active(),"Codex UI completion");
            report(completed);
            verify();
            check(main(()->a.approvalMode()==Approval.MANUAL&&a.current().sameContents(source)),"read mutated project or approval");
            if(previous!=panel.engine()) {ui.click("modePicker");option("Agent · "+previous.title);}
            test.checkpoint("PASS Codex UI "+vendor.title+" "+model+" "+effort+" · offline HTTPS stop, retry, read, continuation and receipt");
        }finally{
            main(()->{
                a.operator.interrupt("测试已结束");
                vendor.configure(null);ApiVendor.selected=null;
                history.set(panel,originalHistory);factory.set(panel,original);
                return null;
            });
        }
    }
}
