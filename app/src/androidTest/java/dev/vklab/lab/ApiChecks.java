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
final class ApiChecks {
    private static final String KEY="synthetic-test-value-";
    private static final String ANSWER="{\"action\":\"answer\",\"message\":\"离线预览\"}";
    private static final String DONE="{\"action\":\"done\",\"message\":\"离线完成\"}";
    private static String event(JSONObject row){return "data: "+row+"\n\n";}
    private static String wire(ApiVendor vendor,String raw,boolean tool)throws Exception{
        JSONObject args=new JSONObject(raw);
        JSONObject function=obj("name","studio_step","args",args);
        int half=raw.length()/2;
        String result="";
        switch(vendor){
            case CLAUDE -> {
                result=event(obj("type","message_start","message",obj("usage",obj("input_tokens",9,"cache_read_input_tokens",1))))+
                    event(obj("type","content_block_start","index",0,"content_block",tool?
                        obj("type","tool_use","name","studio_step","input",obj()):obj("type","text","text","")));
                for(String part:List.of(raw.substring(0,half),raw.substring(half)))
                    result+=event(obj("type","content_block_delta","index",0,"delta",tool?
                        obj("type","input_json_delta","partial_json",part):obj("type","text_delta","text",part)));
                return result+event(obj("type","content_block_stop","index",0))+
                    event(obj("type","message_delta","delta",obj("stop_reason",tool?"tool_use":"end_turn"),"usage",obj("output_tokens",6)))+
                    event(obj("type","message_stop"));
            }
            case GEMINI -> {
                var parts=new JSONArray().put(obj("thought",true,"text","hidden-reasoning"))
                    .put(tool?obj("functionCall",function,"thoughtSignature","hidden-signature"):obj("text",raw));
                return event(obj("candidates",new JSONArray().put(obj("finishReason","STOP","content",obj("parts",parts))),
                    "usageMetadata",obj("promptTokenCount",10,"cachedContentTokenCount",1,"candidatesTokenCount",4,"thoughtsTokenCount",2)));
            }
            case OPENAI,DEEPSEEK -> {
                for(int i=0;i<2;i++){
                    var part=i==0?raw.substring(0,half):raw.substring(half);
                    var delta=tool?obj("tool_calls",new JSONArray().put(obj("index",0,"id",i==0?"a":null,"function",
                        obj("name",i==0?"studio_step":null,"arguments",part)))):obj("content",part);
                    if(vendor==ApiVendor.DEEPSEEK)delta.put("reasoning_content","hidden-reasoning");
                    result+=event(obj("choices",new JSONArray().put(obj("delta",delta,"finish_reason",JSONObject.NULL))));
                }
                if(vendor==ApiVendor.OPENAI)return result+
                    event(obj("choices",new JSONArray().put(obj("delta",obj(),"finish_reason",tool?"tool_calls":"stop"))))+
                    event(obj("choices",new JSONArray(),"usage",obj("prompt_tokens",10,
                        "prompt_tokens_details",obj("cached_tokens",1),"completion_tokens",6)))+"data: [DONE]\n\n";
                return result+event(obj("usage",obj("prompt_tokens",10,"prompt_cache_hit_tokens",1,"completion_tokens",6),
                    "choices",new JSONArray().put(obj("delta",obj(),"finish_reason",tool?"tool_calls":"stop"))))+"data: [DONE]\n\n";
            }
        }
        throw new AssertionError();
    }
    private static String json(ApiVendor vendor,int count)throws Exception{
        var parts=new JSONArray();
        for(int i=0;i<count;i++)parts.put(switch(vendor){
            case CLAUDE -> obj("type","tool_use","name","studio_step","input",new JSONObject(DONE));
            case GEMINI -> obj("functionCall",obj("name","studio_step","args",new JSONObject(DONE)));
            case OPENAI,DEEPSEEK -> obj("type","function","id","t"+i,"function",obj("name","studio_step","arguments",DONE));
        });
        return (switch(vendor){
            case CLAUDE -> obj("content",parts,"stop_reason","tool_use");
            case GEMINI -> obj("candidates",new JSONArray().put(obj("finishReason","STOP","content",obj("parts",parts))));
            case OPENAI,DEEPSEEK -> obj("choices",new JSONArray().put(obj("finish_reason","tool_calls","message",obj("tool_calls",parts))));
        }).toString();
    }
    private static final class Mock extends HttpsURLConnection {
        final ByteArrayOutputStream sent=new ByteArrayOutputStream();
        final CountDownLatch gate,entered=new CountDownLatch(1);
        final String data;
        int status=200;
        Mock(URL url,String data,boolean wait){super(url);this.data=data;gate=new CountDownLatch(wait?1:0);}
        public void connect(){}
        public boolean usingProxy(){return false;}
        public void disconnect(){gate.countDown();}
        public String getCipherSuite(){return "test";}
        public Certificate[] getLocalCertificates(){return null;}
        public Certificate[] getServerCertificates(){return null;}
        public OutputStream getOutputStream(){return sent;}
        public int getResponseCode(){return status;}
        public String getContentType(){return data.startsWith("{")?"application/json":"text/event-stream; charset=UTF-8";}
        public InputStream getInputStream()throws IOException{
            entered.countDown();
            try{if(!gate.await(20,TimeUnit.SECONDS))throw new IOException();}
            catch(InterruptedException e){throw new IOException();}
            return new ByteArrayInputStream(data.getBytes(UTF_8));
        }
    }
    private static final class Events implements ModelProvider.Observer {
        int posts,usage;
        StringBuilder message=new StringBuilder();
        public void beforePost(){posts++;}
        public void delta(String s){message.append(s);}
        public void usage(long in,long cached,long out){check(in==10&&cached==1&&out==6,"token accounting");usage++;}
    }
    // Read what the model receives, independent of JSON escaping of slashes or Unicode.
    private static String systemText(ApiVendor vendor,String payload)throws Exception{
        var json=new JSONObject(payload);
        return switch(vendor){
            case CLAUDE -> json.getString("system");
            case GEMINI -> json.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text");
            case OPENAI,DEEPSEEK -> json.getJSONArray("messages").getJSONObject(0).getString("content");
        };
    }
    private static void contract(ApiVendor vendor)throws Exception{
        vendor.configure(KEY+vendor.name());
        var url=new URL(vendor.url(vendor.ids.get(0)));
        var events=new Events();
        String stream=wire(vendor,DONE,true);
        Mock ok=new Mock(url,stream,false);
        ApiProvider provider=new ApiProvider(vendor,events,u->{check(u.toExternalForm().equals(url.toExternalForm()),"endpoint");return ok;});
        String catalog=StudioActions.catalog(false).toString();
        Request request=provider.agentRequest(StudioActions.GUIDE,"prompt","data:image/png;base64,AA==",Selection.AUTO,catalog,Approval.AUTO);
        check(request.nativeApproval()==null&&provider.supportedApprovals(Selection.AUTO).isEmpty(),"approval downgrade");
        check(new JSONObject(provider.complete(request)).getString("message").equals("离线完成"),"tool");
        check(events.posts==1&&events.usage==1&&!events.message.toString().contains("hidden"),"events");
        String payload=ok.sent.toString("UTF-8");
        check(systemText(vendor,payload).startsWith(SharePrompt.INTRO)&&payload.contains("sdk_search"),"Agent environment "+vendor);
        check(!ok.getInstanceFollowRedirects()&&!payload.contains(KEY)&&!payload.contains("nativeApproval")&&
            payload.contains("studio_step")&&payload.contains("AA==")&&payload.contains("ask_user"),"wire isolation");
        String header=switch(vendor){case CLAUDE->"x-api-key";case GEMINI->"x-goog-api-key";case OPENAI,DEEPSEEK->"Authorization";};
        check(ok.getRequestProperty(header).endsWith(KEY+vendor.name())&&!url.toString().contains(KEY),"auth");
        Mock preview=new Mock(url,wire(vendor,ANSWER,false),false);
        var chat=new StudioAi(o->new ApiProvider(vendor,o,u->preview),events);
        check(chat.ask("preview","",null,Selection.AUTO,new JSONArray()).message().equals("离线预览")&&
            !new JSONObject(preview.sent.toString("UTF-8")).has("tools")&&systemText(vendor,preview.sent.toString("UTF-8")).startsWith(SharePrompt.INTRO),"preview");
        if(vendor==ApiVendor.OPENAI){
            var body=new JSONObject(payload);
            check(url.toString().equals("https://api.openai.com/v1/chat/completions")&&
                ok.getRequestProperty(header).equals("Bearer "+KEY+"OPENAI")&&!body.getBoolean("store")&&
                !body.getBoolean("parallel_tool_calls")&&body.getString("tool_choice").equals("required")&&
                !body.has("thinking")&&body.getString("model").equals("gpt-5.4-mini"),"OpenAI API request");
            check(new JSONObject(preview.sent.toString("UTF-8")).getJSONObject("response_format").getString("type")
                .equals("json_object"),"OpenAI chat JSON");
            var plain=new Mock(url,wire(vendor,DONE,false),false);
            try{
                new ApiProvider(vendor,events,u->plain).complete(request);
                throw new AssertionError("text executed as an OpenAI tool call");
            }catch(Failure expected){}
        }
        for(int status:new int[]{302,401,403,429,503,200}){
            Mock error=new Mock(url,status==200?stream.substring(0,stream.lastIndexOf("data:")):KEY,false);
            error.status=status;int posts=events.posts;
            try{new ApiProvider(vendor,events,u->error).complete(request);throw new AssertionError("accepted "+status);}
            catch(Failure e){
                check(events.posts==posts+1&&!e.getMessage().contains(KEY)&&(status==429)==(e.reason==Reason.QUOTA),"unsafe error");
            }
        }
        var complete=new Mock(url,json(vendor,1),false);
        check(new JSONObject(new ApiProvider(vendor,events,u->complete).complete(request))
            .getString("message").equals("离线完成"),"non-streaming JSON");
        String duplicate=json(vendor,1).replaceFirst("\\{","{\"x\":1,\"x\":2,");
        for(String bad:List.of(json(vendor,2),duplicate,wire(vendor,"{\"action\":\"state\",\"bad\":1}",true),
                event(obj("error",obj("message",KEY))),wire(vendor,DONE,true))){
            boolean previewTool=bad.equals(stream);
            try{
                new ApiProvider(vendor,events,u->new Mock(u,bad,false)).complete(previewTool?
                    Request.preview("","",null,Selection.AUTO):request);
                throw new AssertionError("unvalidated command");
            }catch(Failure okError){check(!okError.getMessage().contains(KEY),"echoed error");}
        }
        var blocked=new Mock(url,stream,true);
        var cancelled=new ApiProvider(vendor,events,u->blocked);
        var result=CompletableFuture.supplyAsync(()->{
            try{cancelled.complete(request);return false;}catch(Exception stopped){return true;}
        });
        check(blocked.entered.await(4,TimeUnit.SECONDS),"cancel start");cancelled.close();
        check(result.get(4,TimeUnit.SECONDS),"completed after cancel");
        if(vendor==ApiVendor.GEMINI){
            var effort=new Mock(url,wire(vendor,ANSWER,false),false);
            new ApiProvider(vendor,events,u->effort).complete(Request.preview("","test",null,
                new Selection(vendor.ids.get(0),"medium")));
            var cfg=new JSONObject(effort.sent.toString("UTF-8")).getJSONObject("generationConfig");
            check(cfg.getString("responseMimeType").equals("application/json")
                &&cfg.getJSONObject("thinkingConfig").getString("thinkingLevel").equals("MEDIUM"),"Gemini effort");
        }
        if(vendor==ApiVendor.DEEPSEEK){
            int posts=events.posts;
            try{provider.complete(provider.agentRequest("","","data:image/png;base64,AA==",
                    new Selection("deepseek-v4-pro","high"),catalog,Approval.MANUAL));throw new AssertionError("vision");}
            catch(Failure e){check(e.reason==Reason.NO_VISION&&events.posts==posts,"sent unsupported image");}
        }
        vendor.configure(null);
    }
    // Use the real picker with a local connection factory. No account login or network.
    void catalogPicker(CodexPanel view)throws Exception{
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
            test.press("刷新");
            test.awaitUi(()->gets.get()==2&&!panel.busy(),"manual refresh");
            test.press(model);
            test.uiScreen("model-effort");
            test.press("高  (high)");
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
    private static JSONObject modelPage(ApiVendor v,String id,boolean more)throws Exception{
        var text=new JSONArray().put("text");
        var list=new JSONArray();
        if(v==ApiVendor.GEMINI){
            var method=new JSONArray().put("generateContent");
            list.put(obj("name","models/"+id,"supportedGenerationMethods",method));
            list.put(obj("name","models/evil?key=bad","supportedGenerationMethods",method));
            list.put(obj("name","models/embed","supportedGenerationMethods",new JSONArray().put("embedContent")));
            return obj("models",list,"nextPageToken",more?"page +2":null);
        }
        var row=obj("id",id);
        if(v==ApiVendor.CLAUDE)row.put("capabilities",obj("image_input",obj("supported",true),
            "effort",obj("supported",true,"high",obj("supported",true))));
        if(v==ApiVendor.DEEPSEEK)row.put("effort",obj("supported_levels",new JSONArray().put("high").put("max")));
        list.put(row).put(row).put(obj("id",id+"/invalid"));
        if(more||v==ApiVendor.DEEPSEEK)list.put(obj("id",id+"-text","input_modalities",text,"supports_tools",false));
        return obj("data",list,"has_more",more,"last_id",id);
    }
    static void catalogContracts()throws Exception{
        for(ApiVendor v:ApiVendor.values()){
            check(!v.ready(),"requires a fresh test process");
            try{
                contract(v);
                v.configure(KEY+v.name());
                var calls=new ArrayList<Mock>();
                String id=v.ids.get(0)+"-new";
                var events=new Events();
                try(var provider=new ApiProvider(v,events,url->{
                    check(url.getProtocol().equals("https")&&url.getHost().equals(v.host)&&!url.toString().contains(KEY),"catalog host");
                    boolean first=calls.isEmpty();
                    if(!first)check(url.getQuery().contains(switch(v){
                        case OPENAI -> "after="+id;
                        case CLAUDE -> "after_id="+id;
                        case GEMINI -> "pageToken=page+%2B2";
                        default -> throw new AssertionError();
                    }),"pagination "+url);
                    try{
                        var mock=new Mock(url,modelPage(v,first?id:id+"-2",first&&v!=ApiVendor.DEEPSEEK).toString(),false);
                        calls.add(mock);return mock;
                    }catch(Exception bad){throw new IOException(bad);}
                })){
                    var list=provider.models(true);
                    check(list.size()==(v==ApiVendor.DEEPSEEK?1:2)&&list.get(0).slug().equals(id),"catalog "+v);
                }
                String header=switch(v){case CLAUDE->"x-api-key";case GEMINI->"x-goog-api-key";default->"Authorization";};
                for(var call:calls)check(call.getRequestMethod().equals("GET")&&call.sent.size()==0&&!call.getInstanceFollowRedirects()
                    &&call.getRequestProperty(header).endsWith(KEY+v.name()),"unsafe catalog request");
                check(events.posts==0&&v.cached(),"unexpected inference");
                if(v!=ApiVendor.GEMINI)check(v.models(false,false).size()>v.models(false,true).size(),"tools filter");
                String effort=v==ApiVendor.CLAUDE||v==ApiVendor.DEEPSEEK?"high":"";
                var choice=new Selection(id,effort);
                check(v.resolve(choice).equals(id),"new model not selectable");
                var post=new Mock(new URL(v.url(id)),wire(v,ANSWER,false),false);
                new ApiProvider(v,events,url->{check(url.toString().equals(v.url(id)),"request route");return post;})
                    .complete(Request.preview("","test",null,choice));
                var request=new JSONObject(post.sent.toString("UTF-8"));
                if(v!=ApiVendor.GEMINI)check(id.equals(request.getString("model")),"model not sent");
                if(v==ApiVendor.CLAUDE)check("high".equals(request.getJSONObject("output_config").getString("effort")),"Claude effort");
                if(v==ApiVendor.DEEPSEEK)check("high".equals(request.getString("reasoning_effort")),"DeepSeek effort");
                try{
                    new ApiProvider(v,events,url->{var bad=new Mock(url,"{}",false);bad.status=302;return bad;}).models(false);
                    throw new AssertionError("accepted redirect");
                }catch(Failure expected){check(v.resolve(choice).equals(id),"cache lost on failure");}
                String owner=v.profile();
                ApiCatalog next=ApiCatalog.fetch(v,path->modelPage(v,id+"-replacement",false));
                v.install(owner,next);
                try{v.resolve(choice);throw new AssertionError("silently changed model");}catch(IOException expected){}
                var stale=new ApiProvider(v,events,url->{throw new AssertionError("stale request");});
                v.configure(KEY+"new-account");
                try{stale.models(false);throw new AssertionError("stale query");}catch(IOException expected){}
                try{stale.complete(Request.preview("","test",null,Selection.AUTO));throw new AssertionError("stale post");}
                catch(IOException expected){}
                check(!v.cached(),"cross-account cache");
                try{v.install(owner,next);throw new AssertionError("stale catalog");}catch(IOException expected){}
            }finally{v.configure(null);}
        }
    }
    private final StudioAiChecks test;
    private StudioActivity activity;
    private CodexPanel panel;
    private final List<Mock> posts=new CopyOnWriteArrayList<>();
    ApiChecks(StudioAiChecks test){this.test=test;}
    private void click(String id)throws Exception{
        View v=(View)field(panel,id);
        test.runOnMainSync(v::performClick);test.waitForIdleSync();
    }
    private void switchTo(String label)throws Exception{
        click("builtinTab");
        if(label.equals("ChatGPT")||label.equals("OpenAI")){
            test.press("OpenAI");test.press(label.equals("ChatGPT")?"ChatGPT 登录":"API Key");
        }else test.press(label);
    }
    private static final String GENERATED="int main(){return 17;}";
    private volatile boolean preview;
    private void enterKey()throws Exception{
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
        click("modePicker");test.press("对话");
        check(field(panel,"feed")==transcript&&((CheckBox)field(panel,"code")).isChecked(),"chat lost attachments or transcript");
        click("modePicker");test.press("Agent");
        check(field(panel,"feed")==transcript&&((CheckBox)field(panel,"code")).isChecked(),"Agent lost attachments or transcript");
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
        check(firstPacket.getJSONObject("attachments").getJSONObject("files").getString("main.cpp").contains("private-marker-168")
            &&!firstPacket.getString("task").contains("private-marker-168")&&!posts.get(3).sent.toString("UTF-8").contains("private-marker-168")
            &&!((CheckBox)field(panel,"code")).isChecked(),"Agent first-packet attachment scope");
        int beforeChat=posts.size();
        preview=true;
        click("modePicker");test.press("对话");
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
        check(instructions.startsWith(SharePrompt.INTRO)&&instructions.contains("\"action\":\"cpp\"")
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
        test.press("应用到编辑器");test.press("不保存，继续");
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
    void run()throws Exception{
        Context ctx=test.getTargetContext();
        check("x86_64".equals(Build.SUPPORTED_ABIS[0])&&Build.MODEL.contains("sdk_gphone")&&
            !new ChatGptAuth(ctx).signedIn(),"dedicated signed-out AVD only");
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
        activity=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        test.waitForIdleSync();
        panel=(CodexPanel)field(field(activity,"assistant"),"codex");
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
            check(systemText(ApiVendor.CLAUDE,first).startsWith(SharePrompt.INTRO)&&first.contains("vrAvailable")&&first.contains("spatialAvailable"),"first Agent request");
            test.runOnMainSync(()->activity.startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));
            test.awaitUi(()->!activity.foreground(),"background");
            posts.get(0).gate.countDown();Thread.sleep(750);
            check(activity.ratePreference()==60&&posts.size()==1,"background control");
            try(var in=new ParcelFileDescriptor.AutoCloseInputStream(test.getUiAutomation().executeShellCommand(
                "am start -W -n "+ctx.getPackageName()+"/dev.vklab.lab.StudioActivity"))){in.readAllBytes();}
            test.awaitUi(()->activity.foreground()&&!activity.operator.active(),"resume");
            check(activity.ratePreference()==30&&posts.size()==2&&posts.get(1).sent.toString("UTF-8").contains("resumed"),"resume packet");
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
            switchTo("ChatGPT");
            check(ApiVendor.selected==null&&((Selection)field(panel,"selection")).slug().isEmpty()&&
                new AiHistory(ctx).list().isEmpty()&&posts.size()==2,"ChatGPT isolation");
            openAi();
        }finally{
            for(var v:ApiVendor.values())v.configure(null);
            ApiVendor.selected=null;
            test.runOnMainSync(()->{activity.setRate(rate);activity.finish();});
        }
    }
}
