package dev.vklab.lab;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;
import org.json.*;
import static dev.vklab.lab.CodexTransportChecks.*;
import static java.nio.charset.StandardCharsets.UTF_8;

// Only on the stand-alone JVM classpath. The legacy probe always defaults to the JNI transport.
final class BuildConfig {
    static final String VERSION_NAME="0.0.0-fixture";
    static final boolean CLI_RUNTIME=Boolean.getBoolean("probe.cli");
    static final boolean CLI_CODE_MODE_PROOF=CLI_RUNTIME;
}

/** No Android device, network, CLI executable, account, shell or tool implementations. */
public final class CodexCliPlanChecks {
    private static final AgentDriver.Model MODEL=new AgentDriver.Model("CHATGPT",ASTRA,"",100000,10000,true);
    private static JSONObject function(String name){
        return obj("type","function","name",name,"parameters",obj("type","object"));
    }
    private static JSONObject group(String ns,JSONObject... definitions){
        return obj("type","namespace","name",ns,"tools",list((Object[])definitions));
    }
    private static JSONObject requestWith(JSONObject... groups){
        var request=lite("turn").put("model",ASTRA);
        request.getJSONArray("input").getJSONObject(0).put("tools",list((Object[])groups));
        return request;
    }
    private static JSONObject request(){
        return requestWith(group("functions",function("read")),group("mcp__vf",function("find")));
    }
    private static JSONObject output(String type){
        return obj("type",type,"call_id","c1","output","fixture result");
    }
    private static JSONObject next(JSONObject... history){
        var request=request();
        for(var item:history)request.getJSONArray("input").put(item);
        return request;
    }
    private static CodexResponses wire(JSONObject request)throws Exception{
        var wire=new CodexResponses(true);
        wire.prepare(MODEL,request.toString(),0);
        return wire;
    }
    private static void send(CodexResponses wire,String data,List<String> sink)throws Exception{
        wire.forward(new ByteArrayInputStream(data.getBytes(UTF_8)),null,new Stats(),()->{},sink::add);
    }
    private static JSONObject success(CodexResponses wire,String data)throws Exception{
        return success(wire,data,"c1");
    }
    private static JSONObject success(CodexResponses wire,String data,String callId)throws Exception{
        var sink=new ArrayList<String>();
        send(wire,data,sink);
        check(sink.stream().filter(e->e.contains("response.output_item.done")).count()==1);
        check(sink.stream().filter(e->e.contains("response.completed")).count()==1);
        var result=new JSONObject(sink.get(sink.size()-1)).getJSONObject("response").getJSONArray("output");
        check(result.length()==1&&result.getJSONObject(0).getString("call_id").equals(callId));
        return result.getJSONObject(0);
    }
    private static void deny(CodexResponses wire,String data,String code)throws Exception{
        deny(wire,data,code,null);
    }
    private static void deny(CodexResponses wire,String data,String code,String mime)throws Exception{
        var sink=new ArrayList<String>();
        blocked(code,()->wire.forward(new ByteArrayInputStream(data.getBytes(UTF_8)),mime,new Stats(),()->{},sink::add));
        check(sink.stream().noneMatch(e->e.contains("output_item.done")||e.contains("response.completed")||e.contains(SECRET)));
    }
    private static void aliases()throws Exception{
        // response.output_item.done and response.completed can spell the default differently.
        Object[] aliases={null,JSONObject.NULL,"","functions"};
        for(Object first:aliases)for(Object last:aliases){
            var wire=wire(request());
            var returned=success(wire,finish(call().put("namespace",first),completed(call().put("namespace",last))));
            check(returned.getString("name").equals("read")&&returned.getString("arguments").equals(call().get("arguments")));
            var sent=wire.prepare(MODEL,next(returned,output("function_call_output")).toString(),0);
            var input=new JSONObject(sent.body()).getJSONArray("input");
            check(input.length()==3&&input.getJSONObject(1).getString("call_id").equals(input.getJSONObject(2).getString("call_id")));
        }
        var nativeCommand=call().put("name","exec_command").put("arguments",obj("cmd","echo fixture").toString());
        success(wire(requestWith(group("functions",function("exec_command")))),frames(nativeCommand));
        var flat=CodexTransportChecks.request(MINI).put("model",ASTRA);
        success(wire(flat),frames(call().put("namespace","functions")));
        var scoped=call().put("name","find").put("namespace","mcp__vf");
        var exact=success(wire(request()),frames(scoped));
        check("mcp__vf".equals(exact.opt("namespace")));
        for(Object ns:List.of("functions","mcp__other","vf","",1))
            deny(wire(request()),frames(call().put("name","find").put("namespace",ns)),"SSE-112");
        deny(wire(request()),frames(call().put("name","find")),"SSE-112");
        deny(wire(request()),frames(call().put("name","undeclared")),"SSE-112");
    }
    private static void duplicateAndKind()throws Exception{
        var second=call().put("id","fc_2");
        deny(wire(request()),frames(call(),second),"SSE-112");
        var wire=wire(request());
        success(wire,frames(call()));
        wire.prepare(MODEL,next(call(),output("function_call_output")).toString(),0);
        deny(wire,frames(second),"SSE-112");
        String done=sse(obj("type","response.output_item.done","output_index",0,"item",call()));
        String duplicate=frames(call()).replace("event: response.completed",done+"event: response.completed");
        deny(wire(request()),duplicate,"SSE-109");
        deny(wire(request()),finish(call(),completed(call().put("namespace","mcp__vf"))),"SSE-110");

        var custom=obj("type","custom","name","apply_patch","format",obj("type","text"));
        var patch=obj("type","custom_tool_call","name","apply_patch","input","fixture","call_id","c1","id","ct1");
        success(wire(requestWith(custom)),frames(patch));
        deny(wire(requestWith(custom)),frames(call().put("name","apply_patch")),"SSE-112");
        deny(wire(requestWith(function("apply_patch"))),frames(patch),"SSE-112");
        var fn=function("read");
        for(var invalid:List.of(requestWith(fn,fn),requestWith(fn,group("functions",fn)),
                requestWith(group("mcp__vf",fn,fn)),requestWith(custom,function("apply_patch"))))
            blocked("REQ-104",()->wire(invalid));
    }
    private static void receipts()throws Exception{
        var wire=wire(request());
        success(wire,frames(call()));
        var receipt=output("function_call_output");
        // A real scoped call with the same name must not confirm a default call or vice versa.
        var zoned=wire(requestWith(group("mcp__vf",function("read"))));
        success(zoned,frames(call().put("namespace","mcp__vf")));
        var forgedHistory=requestWith(group("mcp__vf",function("read")));
        forgedHistory.getJSONArray("input").put(call()).put(receipt);
        reject(()->zoned.prepare(MODEL,forgedHistory.toString(),0));
        for(var invalid:List.of(next(call(),receipt,receipt),next(call()),next(receipt),
                next(call(),output("function_call_output").put("call_id","c2")),
                next(call(),output("custom_tool_call_output")),next(call(),output("tool_search_output"))))
            reject(()->wire.prepare(MODEL,invalid.toString(),0));
        for(var forged:List.of(call().put("namespace","mcp__vf"),call().put("name","find"),
                call().put("arguments","{}")))
            reject(()->wire.prepare(MODEL,next(forged,receipt).toString(),0));
        reject(()->wire.prepare(new AgentDriver.Model("OPENAI",ASTRA,"",100000,10000,true),request().toString(),0));
    }
    // Astra Lite declares a free-form exec alongside the JSON wait function. Neither is a Studio MCP tool.
    private static JSONObject execRequest(JSONObject... history){
        var spec=obj("type","custom","name","exec","format",obj("type","text"));
        var request=requestWith(group("functions",spec,function("wait")));
        for(var item:history)request.getJSONArray("input").put(item);
        return request;
    }
    private static JSONObject execCall(){
        return obj("type","custom_tool_call","name","exec","input","offline probe text",
                   "call_id","c1","id","ct1","status","completed","namespace","functions");
    }
    private static void execTools()throws Exception{
        for(Object ns:new Object[]{null,JSONObject.NULL,"","functions"})
            deny(wire(execRequest()),frames(execCall().put("namespace",ns)),"SSE-116");
        success(wire(execRequest()),frames(call().put("name","wait").put("arguments","{}")));
        deny(wire(request()),frames(execCall()),"SSE-112");
        for(var forbidden:List.of(execCall().put("name","other"),execCall().put("namespace","mcp__vf"),
                execCall().put("input",obj("text","offline")),call().put("name","exec"),execCall().put("name","wait")))
            deny(wire(execRequest()),frames(forbidden),"SSE-112");
        // Even an explicit declaration cannot expand the approved type/name/namespace combinations.
        for(String[] scoped:List.of(new String[]{"mcp__vf","exec"},new String[]{"functions","unknown_custom"})){
            var spec=obj("type","custom","name",scoped[1],"format",obj("type","text"));
            CodexResponses candidate;
            try{candidate=wire(requestWith(group(scoped[0],spec)));}
            catch(ModelProvider.Failure rejected){check(rejected.getMessage().contains("CX-REQ-104"));continue;}
            deny(candidate,frames(execCall().put("namespace",scoped[0]).put("name",scoped[1])),"SSE-112");
        }
        // A provider switch must not acquire exec, even under a declared default namespace.
        for(String provider:List.of("OPENAI","DEEPSEEK")){
            var request=CodexTransportChecks.request(MINI).put("tools",
                execRequest().getJSONArray("input").getJSONObject(0).getJSONArray("tools"));
            var model=new AgentDriver.Model(provider,MINI.slug(),"high",100000,10000,false);
            var other=new CodexResponses(true);
            try{other.prepare(model,request.toString(),0);}
            catch(ModelProvider.Failure rejected){check(rejected.getMessage().contains("CX-REQ-104"));continue;}
            deny(other,frames(execCall()),"SSE-112","text/event-stream");
        }
        var patch=obj("type","custom_tool_call","name","apply_patch","input","fixture","call_id","c1","id","ct1");
        var custom=obj("type","custom","name","apply_patch","format",obj("type","text"));
        var wire=wire(requestWith(custom));
        success(wire,frames(patch));
        var receipt=output("custom_tool_call_output");
        for(var history:List.of(list(new JSONObject(patch.toString()).put("input","changed"),receipt),
                list(patch,output("function_call_output")),list(patch,output("tool_search_output")),
                list(patch,output("custom_tool_call_output").put("call_id","c2")),
                list(patch,receipt,receipt),list(patch),list(receipt))){
            var invalid=requestWith(custom);
            for(int i=0;i<history.length();i++)invalid.getJSONArray("input").put(history.get(i));
            reject(()->wire.prepare(MODEL,invalid.toString(),0));
        }
    }
    private static final ModelProvider.Selection FLASH=new ModelProvider.Selection("deepseek-flash","high");
    private static final AgentDriver.Model FLASH_MODEL=new AgentDriver.Model("DEEPSEEK",FLASH.slug(),"high",100000,10000,true);
    private static String flashRequest(JSONObject... history){
        var req=CodexTransportChecks.request(FLASH)
            .put("tools",execRequest().getJSONArray("input").getJSONObject(0).getJSONArray("tools"));
        for(var item:history)req.getJSONArray("input").put(item);
        return req.toString();
    }
    private static CodexResponses flashWire(boolean codeMode)throws Exception{
        var wire=new CodexResponses(true,codeMode);
        wire.prepare(FLASH_MODEL,flashRequest(),0);
        return wire;
    }
    private static void checkFlashReplay(JSONObject body,JSONObject exec){
        var input=body.getJSONArray("input");
        check(input.length()==4&&!input.getJSONObject(0).toString().contains(SECRET));
        var reason=input.getJSONObject(1);
        check("reasoning".equals(reason.opt("type"))&&SECRET.equals(reason.getJSONArray("content").getJSONObject(0).opt("text")));
        for(int i=2;i<=3;i++){
            var item=input.getJSONObject(i);
            check((i==2?"custom_tool_call":"custom_tool_call_output").equals(item.opt("type")));
            check(exec.get("call_id").equals(item.opt("call_id"))&&!item.toString().contains(SECRET));
            if(i==2)for(String k:List.of("id","name","input"))check(exec.get(k).equals(item.opt(k)));
            if(i==3)check("fixture result".equals(item.opt("output")));
        }
    }
    private static void flashExec()throws Exception{
        String id="call_Flash_71",mime="text/event-stream";
        var exec=execCall().put("id","ct_Flash_19").put("call_id",id);
        var reason=obj("type","reasoning","id","rs_1","summary",list(),
            "content",list(obj("type","reasoning_text","text",SECRET)));
        String delta=sse(obj("type","response.reasoning_text.delta","delta",SECRET+"-delta"));
        String data=frames(reason,exec).replace("event: response.completed",delta+"event: response.completed");
        var wire=flashWire(true);
        var sink=new ArrayList<String>();
        wire.forward(new ByteArrayInputStream(data.getBytes(UTF_8)),mime,new Stats(),()->{},sink::add);
        check(!sink.toString().contains(SECRET)&&sink.stream().filter(e->e.contains("response.output_item.done")).count()==2);
        var items=new JSONObject(sink.get(sink.size()-1)).getJSONObject("response").getJSONArray("output");
        var stripped=items.getJSONObject(0);
        var emitted=items.getJSONObject(1);
        check(items.length()==2&&!stripped.has("content")&&stripped.getJSONArray("summary").length()==0);
        for(String k:List.of("type","name","input","id","call_id"))check(exec.get(k).equals(emitted.get(k)));
        var receipt=output("custom_tool_call_output").put("call_id",id);
        String next=flashRequest(stripped,emitted,receipt);
        checkFlashReplay(new JSONObject(wire.prepare(FLASH_MODEL,next,0).body()),exec);
        check(!flashWire(true).prepare(FLASH_MODEL,next,0).body().contains(SECRET));
        blocked("REQ-108",()->wire.prepare(FLASH_MODEL,flashRequest(reason,emitted,receipt),0));
        blocked("REQ-106",()->wire.prepare(FLASH_MODEL,flashRequest(new JSONObject(emitted.toString()).put("input","changed"),receipt),0));
        for(String bad:List.of(flashRequest(emitted),flashRequest(emitted,receipt,receipt),
                flashRequest(emitted,output("function_call_output").put("call_id",id)),
                flashRequest(emitted,output("custom_tool_call_output").put("call_id",exec.get("id")))))
            blocked("REQ-107",()->wire.prepare(FLASH_MODEL,bad,0));
        deny(wire,data,"SSE-112",mime);
        deny(flashWire(false),data,"SSE-116",mime);
        for(var invalid:List.of(execCall().put("id",JSONObject.NULL),execCall().put("namespace","mcp__vf"),
                call().put("name","exec"),execCall().put("input"," ")))
            deny(flashWire(true),frames(reason,invalid),"SSE-112",mime);
        deny(flashWire(true),frames(reason,exec,execCall().put("call_id",id)),"SSE-112",mime);
        deny(flashWire(true),frames(obj("type","reasoning","content",list(obj("type","reasoning_text","text",1))),exec),"SSE-111",mime);

        // Exercise the provider boundary only through the in-memory connection fixture.
        var vendor=ApiVendor.DEEPSEEK;
        var queue=new Queue();
        var stats=new Stats();
        vendor.configure(KEY);
        try(var provider=new ApiProvider(vendor,stats,queue)){
            sink.clear();
            String endpoint="https://api.deepseek.com/responses";
            var first=queue.reply(endpoint,KEY,data);
            provider.streamCodex(FLASH,flashRequest(),sink::add,YES);
            check(first.closed&&!sink.toString().contains(SECRET)&&FLASH.slug().equals(first.sent().opt("model")));
            var returned=new JSONObject(sink.get(sink.size()-1)).getJSONObject("response").getJSONArray("output");
            var second=queue.reply(endpoint,KEY,frames(answer()));
            var followup=flashRequest(returned.getJSONObject(0),returned.getJSONObject(1),receipt);
            provider.streamCodex(FLASH,followup,sink::add,YES);
            checkFlashReplay(second.sent(),exec);
            check(second.closed&&stats.posts==2&&stats.usage==2&&queue.pending.isEmpty());
            check(!sink.toString().contains(SECRET)&&sink.get(sink.size()-1).contains("CHECKED"));
        }finally{vendor.configure(null);}
    }
    private static final AgentDriver.Model SEARCH_MODEL=new AgentDriver.Model("CHATGPT","gpt-5.5","",100000,10000,true);
    private static JSONObject searchRequest(JSONObject... history){
        var request=CodexTransportChecks.request(MINI).put("model",SEARCH_MODEL.id())
            .put("tools",list(obj("type","tool_search","execution","client")));
        for(var item:history)request.getJSONArray("input").put(item);
        return request;
    }
    private static CodexResponses searchWire()throws Exception{
        var wire=new CodexResponses(true);
        wire.prepare(SEARCH_MODEL,searchRequest().toString(),0);
        return wire;
    }
    private static JSONObject discover(CodexResponses wire)throws Exception{
        var query=obj("type","tool_search_call","id","ts_1","status","completed","call_id","s1",
            "arguments",obj("query","vf read"),"execution","client");
        var result=success(wire,frames(query),"s1");
        check("tool_search_call".equals(result.opt("type"))&&"client".equals(result.opt("execution"))&&
            "vf read".equals(result.getJSONObject("arguments").opt("query")));
        return result;
    }
    private static JSONObject discovered(String name){
        return obj("type","tool_search_output","call_id","s1","status","completed","execution","client",
            "tools",list(group("mcp__vf",function(name))));
    }
    private static void discovery()throws Exception{
        var read=call().put("namespace","mcp__vf");
        deny(searchWire(),frames(read),"SSE-112");
        var wire=searchWire();
        var query=discover(wire);
        var result=discovered("read");
        var history=searchRequest(query,result).toString();
        var sent=new JSONObject(wire.prepare(SEARCH_MODEL,history,0).body());
        check(sent.getJSONArray("tools").length()==1&&"tool_search".equals(sent.getJSONArray("tools").getJSONObject(0).opt("type")));
        check(sent.getJSONArray("input").length()==3&&"tool_search_output".equals(sent.getJSONArray("input").getJSONObject(2).opt("type")));
        var accepted=success(wire,frames(read));
        check("mcp__vf".equals(accepted.opt("namespace"))&&"read".equals(accepted.opt("name")));
        var receipt=output("function_call_output");
        wire.prepare(SEARCH_MODEL,searchRequest(query,result,accepted,receipt).toString(),0);
        var tampered=searchWire();
        var bound=discover(tampered);
        tampered.prepare(SEARCH_MODEL,searchRequest(bound,result).toString(),0);
        reject(()->tampered.prepare(SEARCH_MODEL,searchRequest(bound,discovered("write")).toString(),0));

        // Old history is displayable. It cannot grant tools to a new session.
        var replay=new CodexResponses(true);
        replay.prepare(SEARCH_MODEL,history,0);
        deny(replay,frames(read),"SSE-112");
        for(var forged:List.of(call(),call().put("namespace","functions"),call().put("namespace","mcp__other"),
                call().put("namespace","mcp__vf").put("name","write"))){
            var scoped=searchWire();
            scoped.prepare(SEARCH_MODEL,searchRequest(discover(scoped),result).toString(),0);
            deny(scoped,frames(forged),"SSE-112");
        }
        for(var wrong:List.of(discovered("read").put("call_id","s2"),output("function_call_output").put("call_id","s1"),
                output("custom_tool_call_output").put("call_id","s1"))){
            var bad=searchWire();
            var emitted=discover(bad);
            reject(()->bad.prepare(SEARCH_MODEL,searchRequest(emitted,wrong).toString(),0));
        }
        var duplicate=searchWire();
        var emitted=discover(duplicate);
        reject(()->duplicate.prepare(SEARCH_MODEL,searchRequest(emitted,result,result).toString(),0));
    }
    private static void nativeCompaction()throws Exception{
        // Upstream Lite can replay the full declaration while asking only for a summary.
        var summary=lite("compaction").put("model",ASTRA);
        check(summary.getJSONObject("client_metadata").get("x-codex-turn-metadata") instanceof String);
        check("additional_tools".equals(summary.getJSONArray("input").getJSONObject(0).opt("type")));
        reject(()->wire(summary));
        var wire=wire(lite("turn").put("model",ASTRA));
        send(wire,frames(answer()),new ArrayList<>());
        var reduced=new JSONObject(wire.prepare(MODEL,summary.toString(),0).body());
        check(!reduced.has("client_metadata")&&reduced.getJSONArray("tools").length()==0);
        check(reduced.getJSONArray("input").length()==1&&!reduced.toString().contains("additional_tools"));
        deny(wire,frames(call()),"SSE-112");
    }
    private static String editorRequest(boolean established,JSONObject... history)throws Exception{
        return execRequest(history).toString();
    }
    private static JSONObject listed(String slug,boolean image){
        return obj("slug",slug,"visibility","list","input_modalities",image?list("text","image"):list("text"));
    }
    private static void catalogDefaults(Queue queue)throws Exception{
        var client=new ChatGptResponses();
        try{
            check(client.catalogDefault(false,true).isEmpty());
            client.reuseCatalogFor("fixture-owner");
            String token="synthetic-token-1";
            var models=list(listed("codex-hidden",true).put("visibility","hide"),
                listed("codex-output",true).put("output_modalities",list("audio")),listed("codex-realtime",true),
                listed("plain-first",true),listed("plain-later",true),
                listed("codex-chat",true).put("supports_tools",false),
                listed("codex-no-fn",true).put("supports_function_calling",false),
                listed("codex-first",false).put("supports_tools",true),listed("codex-later",false));
            queue.reply(MODELS,token,obj("models",models).toString());
            client.models(token,false);
            client.reuseCatalogFor("fixture-owner");
            check(client.initialModel().equals("codex-output")&&client.catalogDefault(false,false).isEmpty());
            check(client.catalogDefault(false,true).isEmpty()&&client.catalogDefault(true,true).isEmpty());
            // Missing modality metadata is unknown. No ID substring changes that or outranks a row.
            queue.reply(MODELS,token,obj("models",models,"recommended_model","codex-realtime").toString());
            client.models(token,false);
            check(client.catalogDefault(false,true).equals("codex-realtime"));
            check(Boolean.FALSE.equals(ChatGptResponses.tools(client.directory(),"codex-chat")));
            check(ChatGptResponses.tools(client.directory(),"plain-first")==null);
            client.reuseCatalogFor("other-owner");
            check(client.catalogDefault(false,false).isEmpty());
            queue.reply(MODELS,token,obj("models",list(listed("chat",false).put("supports_tools",false))).toString());
            client.models(token,false);
            check(client.catalogDefault(false,false).equals("chat")&&client.catalogDefault(false,true).isEmpty());
            check(client.catalogDefault(true,false).isEmpty()&&queue.pending.isEmpty());
            // The directory and an unpinned transport choose the same original row.
            var entries=list(listed("plain-first",false),listed("codex-second",false));
            queue.reply(MODELS,token,obj("models",entries).toString());
            client.models(token,false);
            check(client.initialModel().equals("plain-first")&&client.catalogDefault(false,true).equals("plain-first"));
            queue.reply(MODELS,token,obj("models",entries,"default_model","codex-second").toString());
            client.models(token,false);
            check(client.initialModel().equals("codex-second")&&queue.pending.isEmpty());
        }finally{client.close();}
    }
    private static void subscription()throws Exception{
        var queue=new Queue();
        mockSiwc(queue);
        catalogDefaults(queue);
        var auth=new ChatGptAuth();
        var stats=new Stats();
        var choice=ModelProvider.Selection.AUTO;
        var catalog=CATALOG.replace(MINI.slug(),ASTRA);
        blocked("REQ-MENU",()->convert("CHATGPT",execRequest(),false));
        try(var provider=new ChatGptProvider(auth,stats)){
            queue.reply(MODELS,"synthetic-token-1",catalog);
            provider.models(false);
            var selected=provider.agentSpec(choice,false);
            check(selected.id().equals(ASTRA));
            var post=queue.reply(ENDPOINT,"synthetic-token-3",finish(execCall(),completed(execCall())));
            post.mime=null;post.fragmented=true;
            var sink=new ArrayList<String>();
            provider.streamCodex(choice,editorRequest(false),sink::add,YES);
            check(post.closed&&stats.posts==1&&stats.usage==1&&queue.pending.isEmpty());
            check(post.sent().getJSONArray("tools").toString().contains("exec"));
            check(ASTRA.equals(post.sent().opt("model"))&&!post.sent().toString().contains(SECRET));
            check(sink.stream().filter(e->e.contains("response.output_item.done")).count()==1);
            check(sink.stream().filter(e->e.contains("response.completed")).count()==1);
            var received=new JSONObject(sink.get(sink.size()-1)).getJSONObject("response").getJSONArray("output").getJSONObject(0);
            check("exec".equals(received.opt("name"))&&!received.has("namespace")&&"c1".equals(received.opt("call_id")));
            var receipt=output("custom_tool_call_output");
            for(var bad:List.of(editorRequest(true,received,receipt,receipt),
                    editorRequest(true,received,output("custom_tool_call_output").put("call_id","c2")),
                    editorRequest(true,received,output("function_call_output"))))
                reject(()->provider.streamCodex(choice,bad,sink::add,YES));
            check(auth.tokens==3&&stats.posts==1&&queue.pending.isEmpty());
            var followup=queue.reply(ENDPOINT,"synthetic-token-4",frames(answer()));
            provider.streamCodex(choice,editorRequest(true,received,receipt),sink::add,YES);
            check(followup.closed&&stats.posts==2&&stats.usage==2&&queue.pending.isEmpty());
            var input=followup.sent().getJSONArray("input");
            check(input.length()>=3&&
                "c1".equals(input.getJSONObject(input.length()-2).opt("call_id"))&&"c1".equals(input.getJSONObject(input.length()-1).opt("call_id")));
            auth.session++;
            reject(()->provider.streamCodex(choice,editorRequest(true),sink::add,YES));
            check(stats.posts==2&&queue.pending.isEmpty());
        }
        // Unknown kinds, missing identities, repeated calls and undeclared reads stop before dispatch.
        for(String data:List.of(frames(execCall().put("id",JSONObject.NULL)),frames(call().put("name","exec")),
                frames(execCall(),execCall().put("id","ct_2")),frames(call().put("namespace","mcp__vf")))){
            var blockedStats=new Stats();
            try(var provider=new ChatGptProvider(new ChatGptAuth(),blockedStats)){
                queue.reply(MODELS,"synthetic-token-1",catalog);
                provider.models(false);
                check(ASTRA.equals(provider.agentSpec(choice,false).id()));
                var post=queue.reply(ENDPOINT,"synthetic-token-3",data);
                post.mime=null;
                var sink=new ArrayList<String>();
                blocked("SSE-112",()->provider.streamCodex(choice,editorRequest(false),sink::add,YES));
                check(post.closed&&queue.pending.isEmpty()&&blockedStats.posts==1);
                check(sink.stream().noneMatch(e->e.contains("output_item.done")||e.contains("response.completed")));
            }
        }
    }
    private static JSONObject meta(String key){
        return obj("threadId","thread","sessionId","local","windowId","thread:1","callId",key,
            "itemId","exec-item","x-codex-turn-metadata",obj("turn_id","turn"));
    }
    private static void bindingChecks()throws Exception{
        var exact=obj("path","main.cpp","edits",list(obj("line",3,"value","x")));
        var bindings=new CliMcpBindings();
        bindings.register("exec-item","exec-call","thread","turn");
        for(String key:List.of("threadId","itemId","windowId","sessionId","callId","x-codex-turn-metadata",
                "turn","wrongAction","arguments","retired","wrongEvent")){
            bindings.start(key,key.equals("wrongEvent")?"other":"turn","edit",exact);
            var m=meta(key);
            if(key.equals("turn"))m.getJSONObject("x-codex-turn-metadata").put("turn_id","stale");
            else if(key.equals("retired"))bindings.end(key);
            else if(!List.of("wrongAction","arguments","wrongEvent").contains(key))m.put(key,JSONObject.NULL);
            var args=key.equals("arguments")?obj("path","main.cpp","edits",list(obj("line",3,"value","y"))):exact;
            check(bindings.consume(m,key.equals("wrongAction")?"write":"edit",args)==null);
            bindings.end(key);
        }
        for(String key:List.of("first","second")){
            bindings.start(key,"turn","edit",exact);
            check(key.equals(bindings.consume(meta(key),"edit",new JSONObject(exact.toString()))));
            check(bindings.consume(meta(key),"edit",exact)==null);
            try{bindings.start(key,"turn","edit",exact);throw new AssertionError("replayed start");}
            catch(java.io.IOException expected){}
        }
        for(String key:List.of("direct","nestedAsDirect","retiredDirect","wrongDirectArgs","wrongDirectId")){
            bindings.register("fc-"+key,key,"thread","turn","edit",exact);
            var args=key.equals("wrongDirectArgs")?obj("path","other"):exact;
            bindings.start(key,"turn","edit",args);
            if(key.equals("retiredDirect"))bindings.receipt(key);
            var m=meta(key);
            if(!key.equals("nestedAsDirect"))m.put("itemId","fc-"+(key.equals("wrongDirectId")?"direct":key));
            check(key.equals("direct")==key.equals(bindings.consume(m,"edit",args)));
            check(bindings.consume(m,"edit",args)==null);
        }
        bindings.start("third","turn","edit",exact);
        check(bindings.consume(meta("third").put("sessionId","other"),"edit",exact)==null);
        check(bindings.consume(meta("third"),"edit",exact)==null);
        try{bindings.register("exec-item","second-call","thread","turn");throw new AssertionError("reused id");}
        catch(java.io.IOException expected){}
    }
    private static void modeProof()throws Exception{
        var engine=new CodexResponses(true,true);
        engine.prepare(MODEL,execRequest().toString(),0);
        var actual=success(engine,frames(execCall().put("input","text(17*19)")));
        engine.prepare(MODEL,execRequest(actual,output("custom_tool_call_output")).toString(),0);
        deny(engine,frames(execCall()),"SSE-112");
        deny(wire(request()),frames(execCall()),"SSE-112");
        deny(wire(execRequest()),frames(execCall()),"SSE-116");
        bindingChecks();

        var envelope=obj("type","agent_message","id","msg_agent","author","parent","recipient","child",
            "content",list(obj("type","input_text","text","child task"),
                           obj("type","encrypted_content","encrypted_content","synthetic-opaque")));
        reject(()->wire(next(envelope)));
        var restored=new CodexResponses(true,true,java.util.Set.of(Protocol.hash(envelope.toString())));
        restored.prepare(MODEL,next(envelope).toString(),0);
        reject(()->restored.prepare(MODEL,next(new JSONObject(envelope.toString()).put("recipient","other")).toString(),0));
        reject(()->restored.prepare(MODEL,next(new JSONObject(envelope.toString()).put("id","other")).toString(),0));
        var w=wire(requestWith(group("collaboration",function("spawn_agent"))));
        success(w,frames(call().put("namespace","collaboration").put("name","spawn_agent")));
        w.prepare(MODEL,next(envelope).toString(),0);
        reject(()->w.prepare(MODEL,next(new JSONObject(envelope.toString()).put("recipient","other")).toString(),0));
        for(var forged:List.of(obj("type","function_call","name","exec"),obj("type","input_image","image_url","file:///private"),
                obj("type","encrypted_content","encrypted_content","synthetic-opaque","tool","read"))){
            var changed=new JSONObject(envelope.toString()).put("id","msg_forged").put("content",list(forged));
            reject(()->w.prepare(MODEL,next(changed).toString(),0));
        }
    }
    private static void catalogCapabilities()throws Exception{
        var ds=ApiVendor.DEEPSEEK;
        var oa=ApiVendor.OPENAI;
        String trial="deepseek-test-preview";
        check(!ds.ready()&&ds.codexCandidates().isEmpty()&&ds.models(false,true).isEmpty()&&ds.directory().isEmpty());
        check(ds.initial(false).isEmpty()&&!ds.codexSupported("",""));
        reject(()->ds.resolve(ModelProvider.Selection.AUTO));
        check(ds.codexSupported("deepseek-flash","high"));
        check(ds.codexAllowed(trial,"",true)&&!ds.codexSupported(trial,"")&&!ds.codexAllowed(trial,"max",true));
        // Legal IDs are opaque values. Only the selected account determines the host.
        check(ds.codexEffort(trial,"").isEmpty()&&ds.codexAllowed("next-model","",true));
        check(oa.codexAllowed("future-qa-audio","",true)&&!oa.codexSupported("future-qa-audio",""));
        check(oa.codexAllowed("ft:gpt-qa:custom","",true)&&!oa.codexAllowed("../gpt","",true));
        check(!oa.codexAllowed("sk-fake","",true)&&!ds.codexAllowed("https://example.invalid","",true));
        try{
            ds.configure("test-only-offline-provider");
            var first=obj("id",trial);
            var second=obj("id","deepseek-flash");
            var directory=obj("data",list(first,second));
            check(ApiCatalog.fetch(ds,path->directory).initial().equals(trial));
            first.put("rank",7);second.put("rank",3);
            check(ApiCatalog.fetch(ds,path->directory).initial().equals("deepseek-flash"));
            first.put("recommended",true);
            check(ApiCatalog.fetch(ds,path->directory).initial().equals(trial));
            second.put("is_default",true);
            check(ApiCatalog.fetch(ds,path->directory).initial().equals("deepseek-flash"));
            var rows=list(obj("id",trial,"input_modalities",list("text"),"effort",obj("supported_levels",list("high")),
                "api_capabilities",obj("anthropic_messages",obj("tool_update","addition-only"))),
                obj("id","deepseek-other","api_capabilities",obj("responses",obj("supported",false))),
                obj("id","deepseek-no-tools","supports_tools",false),
                obj("id","deepseek-book","input_modalities",list("audio")),
                obj("id","deepseek-new","tool_mode","code_mode_only"),
                obj("id","deepseek-v4-pro","capabilities",obj("responses",false)));
            ds.install(ds.profile(),ApiCatalog.fetch(ds,path->obj("data",rows)));
            check(ds.codexSupported(trial,"high")&&!ds.codexSupported(trial,"max")&&ds.codexTrial(trial));
            var names=ds.codexCandidates().stream().map(ModelProvider.Model::slug).toList();
            check(names.equals(List.of(trial,"deepseek-other","deepseek-no-tools","deepseek-book","deepseek-new","deepseek-v4-pro")));
            check(ds.resolve(ModelProvider.Selection.AUTO,true).equals(trial));
            check(names.stream().filter(id->ds.codexAllowed(id,"",true)).toList().equals(List.of(trial)));
            check(!ds.entry(trial).usable(true,true));
            check(ds.models(false,true).size()>1);
            for(String name:List.of("other","no-tools","book","new","v4-pro"))
                check(!ds.codexAllowed("deepseek-"+name,"",true));
            var routes=list(obj("id","preview-vision","api_capabilities",obj(
                    "responses",obj("supported",true),"chat_completions",obj("supported",false))),
                obj("id","messages-only","api_capabilities",obj("chat_completions",obj("tool_use",false),
                    "responses",obj("supported",false))),
                obj("id","deepseek-flash","api_capabilities",obj("responses",obj("code_mode",false))));
            ds.install(ds.profile(),ApiCatalog.fetch(ds,path->obj("data",routes)));
            check(ds.codexSupported("preview-vision","")&&!ds.codexTrial("preview-vision"));
            check(ds.rejectsChat("preview-vision",false)&&ds.rejectsChat("preview-vision",true));
            check(!ds.rejectsChat("messages-only",false)&&ds.rejectsChat("messages-only",true));
            check(!ds.codexSupported("messages-only","")&&!ds.codexSupported("deepseek-flash",""));
            check(ds.resolve(ModelProvider.Selection.AUTO).equals("preview-vision"));
            String pro="deepseek-v4-pro";
            ds.install(ds.profile(),ApiCatalog.fetch(ds,path->obj("data",list(obj("id",pro,
                "input_modalities",list("text"),"effort",obj("supported_levels",list("low")))))));
            check(ds.codexSupported(pro,"")&&ds.codexEffort(pro,"").isEmpty()&&ds.codexSupported(pro,"low"));
            check(!ds.codexSupported(pro,"high")&&ds.codexEffort(pro,"high").equals("high"));
            check(!ds.entry(pro).usable(true,true)&&ds.entry(pro).usable(false,true));
            ds.configure("other-test-only-offline-provider");
            check(ds.codexCandidates().isEmpty()&&ds.models(false,true).isEmpty()&&ds.initial(false).isEmpty());
            check(!ds.codexSupported(trial,"")&&ds.codexSupported("deepseek-v4-pro",""));
        }finally{ds.configure(null);}
        System.out.println("PASS official route, explicit unknown, negative capabilities, image, effort and account boundaries");
    }
    // The standard API and Coding Plan can use the same host. This fixture supplies
    // only the selected synthetic API key and verifies no discovery POST or fallback.
    private static void glmStandardResponses()throws Exception{
        var glm=ApiVendor.GLM;
        var stats=new Stats();
        var queue=new Queue();
        String endpoint="https://open.bigmodel.cn/api/v1/responses";
        glm.configure(KEY);
        try{
            String text=glm.ids.get(0);
            check(glm.initial(true).equals(text)&&glm.resolve(ModelProvider.Selection.AUTO,true).equals(text));
            check(glm.rememberCustom("glm-5.3")&&glm.rememberCustom("future-identifier"));
            check(glm.directory().size()==4&&glm.codexUrl().equals(endpoint));
            for(var model:glm.directory()){
                var choice=new ModelProvider.Selection(model.slug(),"");
                check(glm.codexSupported(model.slug(),"")&&glm.codexTrial(model.slug()));
                try(var provider=new ApiProvider(glm,stats,queue)){
                    var input=CodexTransportChecks.request(choice);
                    var part=obj("type","reasoning_text","text",SECRET);
                    var thought=obj("type","reasoning","id","rs_glm","content",part);
                    var events=new ArrayList<String>();
                    var first=queue.reply(endpoint,KEY,frames(thought,call()));
                    provider.streamCodex(choice,input.toString(),events::add,YES);
                    check(first.closed&&!events.toString().contains(SECRET)&&!first.sent().has("include")
                        &&!first.sent().has("reasoning")&&!first.sent().getBoolean("store")
                        &&choice.slug().equals(first.sent().getString("model")));
                    var output=new JSONObject(events.get(events.size()-1)).getJSONObject("response").getJSONArray("output");
                    input.getJSONArray("input").put(output.get(0)).put(output.get(1)).put(output("function_call_output"));
                    var second=queue.reply(endpoint,KEY,frames(answer()));
                    provider.streamCodex(choice,input.toString(),events::add,YES);
                    check(second.closed&&queue.pending.isEmpty()&&!events.toString().contains(SECRET)
                        &&events.get(events.size()-1).contains("CHECKED"));
                    check(second.sent().getJSONArray("input").getJSONObject(1).getJSONObject("content").getString("text").equals(SECRET));
                    reject(()->provider.streamCodex(choice,input.put("model","another-id").toString(),events::add,YES));
                }
            }
            check(stats.posts==8&&stats.usage==8);
        }finally{glm.configure(null);}
        System.out.println("PASS synthetic standard GLM Responses: presets and custom IDs, exact model, no-store SSE, private continuation");
    }
    public static void main(String[] args)throws Exception{
        check(BuildConfig.CLI_RUNTIME);
        catalogCapabilities();
        glmStandardResponses();
        modeProof();
        flashExec();
        subscription();
        execTools();
        nativeCompaction();
        discovery();
        aliases();
        duplicateAndKind();
        receipts();
        System.out.println("PASS offline Flash exec, private replay, receipt binding, provider admission, SIWC catalog defaults");
        System.out.println("PASS Codex CLI / SIWC Astra Lite: null MIME, native exec, nested MCP identities and replay, blocked unconfirmed handoff, native wait, compaction, deferred MCP, default aliases, scopes, kinds, duplicates, receipts, account");
    }
}
