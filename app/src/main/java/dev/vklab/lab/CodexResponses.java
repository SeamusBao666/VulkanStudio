package dev.vklab.lab;

import java.io.*;
import java.util.*;
import java.util.function.Consumer;
import org.json.*;
import static dev.vklab.lab.ModelProvider.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Task-local wire adapter. Upstream still owns the conversation, planning and tools.
 * Only the account-bound transport sees bearer credentials and DeepSeek thinking text.
 */
final class CodexResponses {
    record Payload(String body,long characters,boolean image){}
    private static final Set<String> TOP=Set.of("model","input","instructions","stream","store","tools","tool_choice",
        "parallel_tool_calls","reasoning","include","prompt_cache_key","client_metadata","text");
    private final Map<String,JSONArray> thinking=new HashMap<>();
    private final Set<String> opaque=new HashSet<>();
    private final Map<String,String> calls=new HashMap<>();
    private final Set<String> receipts=new HashSet<>();
    private final Set<String> menu=new HashSet<>();
    private AgentDriver.Model pinned;
    private final boolean nativeTools;
    CodexResponses(){this(false);}
    private final boolean codeMode;
    CodexResponses(boolean nativeTools){this(nativeTools,false);}
    private final Set<String> resumed;
    CodexResponses(boolean nativeTools,boolean mode){this(nativeTools,mode,Set.of());}
    CodexResponses(boolean nativeTools,boolean mode,Set<String> messages){
        this.nativeTools=nativeTools;codeMode=mode&&nativeTools;resumed=Set.copyOf(messages);
    }
    private boolean summaryOnly,established,collaboration;
    private final Map<String,String> envelopes=new HashMap<>();
    // Only the default "functions" namespace has flat and grouped spellings.
    // An explicit non-default namespace can never authorize a flat name or another group.
    private record Tool(String namespace,String name){}
    private final Map<Tool,String> nativeKinds=new HashMap<>();
    // Only a completed search in this task can admit a deferred Studio definition.
    // History from a resumed thread is context, never proof of tool discovery.
    private final Map<String,String> searches=new HashMap<>();
    private static String domain(String name){return "functions".equals(name)?"":name;}
    private static String namespace(JSONObject item)throws IOException{
        if(item.isNull("namespace"))return "";
        if(!(item.opt("namespace") instanceof String ns)||!ns.matches("[a-zA-Z0-9_.-]{0,128}"))throw new IOException();
        return domain(ns);
    }
    private void nativeMenu(JSONArray list,String group)throws Exception{
        for(int i=0;i<list.length();i++){
            var def=list.getJSONObject(i);
            String kind=string(def,"type");
            switch(kind){
                case "namespace" -> {
                    String name=string(def,"name");
                    require(group.isEmpty()&&name.matches("[a-zA-Z0-9_.-]{1,128}"));
                    nativeMenu(def.getJSONArray("tools"),name);
                }
                case "function","custom" -> {
                    String name=string(def,"name");
                    require(name.matches("[a-zA-Z0-9_.-]{1,128}"));
                    require(def.isNull("namespace")||def.opt("namespace") instanceof String);
                    String ns=namespace(def);
                    if(!group.isEmpty()){
                        require(def.isNull("namespace")||ns.equals(domain(group)));
                        ns=domain(group);
                    }
                    require(nativeKinds.putIfAbsent(new Tool(ns,name),kind)==null);
                }
                case "tool_search" -> {
                    require(domain(group).isEmpty()&&namespace(def).isEmpty());
                    require(nativeKinds.putIfAbsent(new Tool("","tool_search"),kind)==null);
                }
                default -> throw Issue.MENU.failure();
            }
        }
    }
    private void discovered(JSONObject receipt,String id)throws Exception{
        if(!plan()||summaryOnly||!searches.containsKey(id))return;
        require("client".equals(receipt.opt("execution"))&&"completed".equals(receipt.opt("status")));
        var tools=receipt.getJSONArray("tools");
        String digest=Protocol.hash(tools.toString());
        String prior=searches.get(id);
        require(prior.isEmpty()||prior.equals(digest));
        searches.put(id,digest);
        if(!"tool_search".equals(nativeKinds.get(new Tool("","tool_search"))))return;
        for(int i=0;i<tools.length();i++){
            var group=tools.getJSONObject(i);
            if(!"namespace".equals(group.opt("type"))||!"mcp__vf".equals(group.opt("name")))continue;
            var functions=group.getJSONArray("tools");
            for(int n=0;n<functions.length();n++){
                var fn=functions.getJSONObject(n);
                String name=string(fn,"name");
                require("function".equals(fn.opt("type"))&&name.matches("[a-zA-Z0-9_.-]{1,128}")&&
                    (fn.isNull("namespace")||"mcp__vf".equals(fn.opt("namespace"))));
                String kind=nativeKinds.putIfAbsent(new Tool("mcp__vf",name),"function");
                require(kind==null||"function".equals(kind));
            }
        }
    }
    private boolean nativeDeclared(JSONObject item,String kind)throws IOException{
        var key=new Tool(namespace(item),string(item,"name"));
        return !summaryOnly&&kind.equals(nativeKinds.get(key));
    }
    private boolean nativeExec(JSONObject item){
        return codeMode&&(plan()||flash())&&"exec".equals(item.opt("name"))&&item.opt("input") instanceof String s&&!s.isBlank();
    }
    private boolean supportedCustom(JSONObject item)throws IOException{
        if(!namespace(item).isEmpty()||!(item.opt("input") instanceof String))return false;
        String name=string(item,"name");
        // These are native Codex operations, never dynamic editor/MCP capabilities.
        return "apply_patch".equals(name)||nativeExec(item);
    }
    private long imageChars;
    private int imageCount;
    // Only fixed, local diagnostics may reach the task history. Never copy
    // parser messages, SSE payloads, account identifiers, or tool arguments.
    private enum Issue {
        REQUEST("请求格式或字段不受支持，未发送 [CX-REQ-101]"),
        MODEL("请求与选定模型或思考档位不一致，未发送 [CX-REQ-102]"),
        PRIVACY("请求的流式或隐私设置不符，未发送 [CX-REQ-103]"),
        MENU("工具目录或上下文压缩请求不符，未发送 [CX-REQ-104]"),
        INPUT("消息历史格式不受支持，未发送 [CX-REQ-105]"),
        CALL("历史工具调用的标识、名称或参数不符，未发送 [CX-REQ-106]"),
        RECEIPT("工具结果缺失、重复或无法配对，未发送 [CX-REQ-107]"),
        CONTINUATION("推理续接内容无法核对，未发送 [CX-REQ-108]"),
        IMAGE("图片格式、来源或数量不符合要求，未发送 [CX-REQ-109]"),
        SIZE("请求超过设备容量，未发送 [CX-REQ-110]"),
        EMPTY_BODY("ChatGPT 返回了空回复 [CX-BODY-101]"),
        HTML_BODY("收到网页，请检查网络或代理 [CX-BODY-102]"),
        JSON_BODY("收到单条 JSON，缺少完整事件流，未执行工具 [CX-BODY-103]"),
        ERROR_BODY("ChatGPT 返回了错误，未执行工具 [CX-BODY-104]"),
        OTHER_BODY("无法识别 ChatGPT 回复格式 [CX-BODY-105]"),
        MIME("模型未返回事件流 [CX-SSE-101]"),
        READ("读取模型回复时中断或编码无效 [CX-SSE-102]"),
        CAPACITY("单条回复事件或待校验内容超过内存预算 [CX-SSE-103]"),
        FRAME("回复事件格式无效 [CX-SSE-104]"),
        ORDER("回复事件顺序或会话标识不一致 [CX-SSE-105]"),
        FAILED("模型报告失败、取消或未完成 [CX-SSE-106]"),
        END("回复缺少完整结束事件或结束后仍有数据 [CX-SSE-107]"),
        SERVED("回复模型或存储设置不符合请求 [CX-SSE-108]"),
        ITEM("回复项目缺失、重复或未完成 [CX-SSE-109]"),
        CONFLICT("已结束项目和最终回复不一致 [CX-SSE-110]"),
        REASONING("推理续接格式不受支持 [CX-SSE-111]"),
        TOOL("工具调用重复、未经允许或不属于本轮目录 [CX-SSE-112]"),
        ARGUMENTS("工具参数不是有效的单个 JSON 对象 [CX-SSE-113]"),
        TEXT("模型的文本或总结格式无效 [CX-SSE-114]"),
        OUTPUT("模型返回了不支持的输出类型 [CX-SSE-115]"),
        CODE_MODE("此模型需要当前组件无法启动的 Code Mode。可改用 ADK 或其他可用模型 [CX-SSE-116]");

        final String message;
        Issue(String message){this.message=message;}
        Failure failure(){return new Failure(message,Reason.INTERRUPTED);}
    }
    // A provider instance belongs to one serial task.
    private Issue issue;
    private void require(boolean ok)throws Failure{if(!ok)throw issue.failure();}
    private static String string(JSONObject item,String key)throws IOException{
        if(item.opt(key) instanceof String value&&!value.isBlank())return value;
        throw new IOException();
    }
    private void only(JSONObject item,Set<String> keys)throws IOException{
        for(var it=item.keys();it.hasNext();)require(keys.contains(it.next()));
    }
    private static long integer(JSONObject item,String key)throws IOException{
        if(item.opt(key) instanceof java.math.BigDecimal n&&n.signum()>=0&&n.scale()==0&&n.precision()<=19)
            return n.longValueExact();
        throw new IOException();
    }
    private boolean deep(){return pinned.provider().equals("DEEPSEEK");}
    private boolean flash(){return deep()&&"deepseek-flash".equals(pinned.id());}
    private boolean plan(){return pinned.provider().equals("CHATGPT");}
    // The CLI can omit display fields (id/status) in its continuation. Bind everything
    // that identifies the operation, including the tool surface and the exact native input.
    private static String invocation(JSONObject item)throws IOException,JSONException{
        String type=string(item,"type");
        String name="tool_search_call".equals(type)?"tool_search":string(item,"name");
        if(!name.matches("[a-zA-Z0-9_.-]{1,128}"))throw new IOException();
        String payload=switch(type){
            case "function_call" -> string(item,"arguments");
            case "custom_tool_call" -> string(item,"input");
            case "tool_search_call" -> string(item,"execution")+"\n"+item.getJSONObject("arguments");
            default -> throw new IOException();
        };
        return Protocol.hash(type+"\n"+namespace(item)+"\n"+name+"\n"+payload);
    }

    Payload prepare(AgentDriver.Model model,String raw,int limit)throws Failure{
        try{
            issue=Issue.SIZE;
            require(raw.length()<=ModelProvider.requestBudget());
            issue=Issue.MODEL;
            require(pinned==null||pinned.equals(model));
            pinned=model;
            issue=Issue.REQUEST;
            var body=ApiReply.strict(raw);
            only(body,TOP);
            issue=Issue.MODEL;
            require(model.id().equals(body.opt("model")));
            issue=Issue.PRIVACY;
            require(Boolean.TRUE.equals(body.opt("stream"))&&Boolean.FALSE.equals(body.opt("store"))&&
                (!body.has("tool_choice")||"auto".equals(body.opt("tool_choice"))));
            issue=Issue.MENU;
            boolean compact=nativeTools&&CodexWire.compact(body);
            if(compact)require(established&&Boolean.FALSE.equals(body.opt("parallel_tool_calls"))&&
                (!body.has("tools")||body.getJSONArray("tools").length()==0));
            // Strip runtime identifiers, routing hints and optional summaries.
            for(String name:List.of("prompt_cache_key","client_metadata","text"))body.remove(name);
            if(body.has("instructions"))require(body.opt("instructions") instanceof String);
            if(body.has("parallel_tool_calls"))require(body.opt("parallel_tool_calls") instanceof Boolean);
            if(body.has("include")){
                var values=body.getJSONArray("include");
                for(int i=0;i<values.length();i++)require("reasoning.encrypted_content".equals(values.get(i)));
            }
            if(deep())body.remove("include");
            else body.put("include",new JSONArray().put("reasoning.encrypted_content"));
            issue=Issue.MODEL;
            if(model.effort().isEmpty())body.remove("reasoning"); // SIWC catalog default
            else{
                require(model.effort().equals(body.getJSONObject("reasoning").opt("effort")));
                body.put("reasoning",new JSONObject().put("effort",model.effort()));
            }
            issue=Issue.MENU;
            var names=new HashSet<String>();
            if(nativeTools&&!body.has("tools")&&plan()){
                var in=body.getJSONArray("input");
                if(in.length()>0&&"additional_tools".equals(in.getJSONObject(0).opt("type"))){
                    var declaration=in.getJSONObject(0);
                    require("developer".equals(declaration.opt("role")));
                    body.put("tools",compact?new JSONArray():declaration.getJSONArray("tools"));
                    in.remove(0);
                }else body.put("tools",new JSONArray());
            }
            var tools=body.getJSONArray("tools");
            if(nativeTools){
                nativeKinds.clear();
                nativeMenu(tools,"");
                summaryOnly=tools.length()==0;
                if(summaryOnly)require(Boolean.FALSE.equals(body.opt("parallel_tool_calls")));
            }else{
            for(int i=0;i<tools.length();i++){
                var tool=tools.getJSONObject(i);
                if(tool.isNull("namespace"))tool.remove("namespace");
                only(tool,Set.of("name","type","parameters","description","strict","defer_loading"));
                require("function".equals(tool.opt("type"))&&names.add(string(tool,"name"))
                    &&tool.optJSONObject("parameters")!=null&&(!tool.has("defer_loading")||Boolean.FALSE.equals(tool.opt("defer_loading"))));
                if(plan())tool.remove("defer_loading");
            }
            // App-server 0.180.0 compacts a running thread with a tool-free
            // text request. It cannot replace the menu or authorize an action.
            summaryOnly=names.isEmpty();
            if(summaryOnly)require(!menu.isEmpty()&&Boolean.FALSE.equals(body.opt("parallel_tool_calls"))
                &&"auto".equals(body.opt("tool_choice")));
            else{
                require(menu.isEmpty()||menu.equals(names));
                menu.addAll(names);
                // Isolated app-server accepts standalone functions. The SIWC HTTP
                // route requires a namespace, including for the standard wire format.
                // https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations
                if(plan())body.put("tools",new JSONArray().put(new JSONObject()
                    .put("type","namespace").put("name","functions")
                    .put("description","VicoFun operations for the current authorized task")
                    .put("tools",tools)));
            }
            }
            issue=Issue.INPUT;
            var input=body.getJSONArray("input");
            require(input.length()>0);
            imageChars=0;
            imageCount=0;
            body.put("input",validateInput(input));
            issue=Issue.IMAGE;
            require(imageCount<=limit);
            // Admission computes the editor image budget from the original payload.
            // A private reasoning replay must not lower the counted attachment bytes.
            return new Payload(body.toString(),Math.max(0,raw.length()-imageChars),imageCount>0);
        }catch(Failure safe){throw safe;}
        catch(Exception bad){throw issue.failure();}
    }

    private JSONArray validateInput(JSONArray input)throws Exception{
        var rebuilt=new JSONArray();
        var ids=new HashSet<String>();
        var pending=new HashMap<String,String>();
        for(int i=0;i<input.length();i++){
            issue=Issue.INPUT;
            var item=input.getJSONObject(i);
            switch(item.getString("type")){
                // A resumed handoff must exactly match a previously confirmed envelope.
                // This does not enable collaboration, grant tools or replace receipts.
                case "agent_message" -> {
                    require(nativeTools&&plan());
                    only(item,Set.of("type","id","author","recipient","content"));
                    String envelopeId=string(item,"id");
                    string(item,"author");string(item,"recipient");
                    var content=item.getJSONArray("content");
                    require(content.length()>0);
                    for(int n=0;n<content.length();n++){
                        var part=content.getJSONObject(n);
                        if("input_text".equals(part.opt("type"))){
                            only(part,Set.of("type","text"));
                            require(part.opt("text") instanceof String);
                        }else{
                            only(part,Set.of("type","encrypted_content"));
                            require("encrypted_content".equals(part.opt("type")));
                            string(part,"encrypted_content");
                        }
                    }
                    String fingerprint=Protocol.hash(item.toString());
                    require(collaboration||resumed.contains(fingerprint));
                    String old=envelopes.putIfAbsent(envelopeId,fingerprint);
                    require(old==null||old.equals(fingerprint));
                }
                case "message" -> {
                    only(item,Set.of("type","role","id","content","phase","status"));
                    String role=item.getString("role");
                    require(Set.of("user","developer","system","assistant").contains(role));
                    if(plan()&&role.equals("system"))item.put("role","developer");
                    parts(item.getJSONArray("content"),role.equals("user"),role.equals("assistant"));
                }
                case "function_call" -> {
                    issue=Issue.CALL;
                    normalizeNamespace(item);
                    if(nativeTools){
                        only(item,Set.of("type","name","call_id","arguments","id","status","namespace"));
                        String key=string(item,"call_id");
                        require(ids.add(key)&&pending.putIfAbsent(key,"function_call_output")==null);
                        ApiReply.strict(string(item,"arguments"));
                        var identity=invocation(item);
                        var prior=calls.putIfAbsent(key,identity);
                        require(prior==null||prior.equals(identity));
                        if(thinking.containsKey(key))rebuilt.put(new JSONObject().put("type","reasoning").put("content",thinking.get(key)));
                        break;
                    }
                    only(item,Set.of("type","name","call_id","arguments","id","status"));
                    String id=string(item,"call_id");
                    require(menu.contains(item.opt("name"))&&invocation(item).equals(calls.get(id))&&ids.add(id));
                    // Restore the HTTP namespace only after matching the worker's
                    // canonical call against the previously verified response.
                    if(plan())item.put("namespace","functions");
                    pending.put(id,"function_call_output");
                    // DeepSeek uses plaintext thinking instead of OpenAI encrypted items.
                    // Restore it only for its own prior call within the same task/account.
                    if(thinking.containsKey(id))
                        rebuilt.put(new JSONObject().put("type","reasoning").put("content",thinking.get(id)));
                }
                case "custom_tool_call","tool_search_call" -> {
                    issue=Issue.CALL;
                    require(nativeTools);
                    String key=string(item,"call_id");
                    boolean custom="custom_tool_call".equals(item.opt("type"));
                    if(custom)require(supportedCustom(item));
                    else require(namespace(item).isEmpty());
                    var identity=invocation(item);
                    var prior=calls.putIfAbsent(key,identity);
                    require(prior==null||prior.equals(identity));
                    require(ids.add(key)&&pending.putIfAbsent(key,custom?"custom_tool_call_output":"tool_search_output")==null);
                    if(custom&&flash()&&thinking.containsKey(key))
                        rebuilt.put(new JSONObject().put("type","reasoning").put("content",thinking.get(key)));
                }
                case "custom_tool_call_output","tool_search_output" -> {
                    issue=Issue.RECEIPT;
                    String key=string(item,"call_id");
                    require(nativeTools&&item.getString("type").equals(pending.remove(key)));
                    if("tool_search_output".equals(item.opt("type")))discovered(item,key);
                }
                case "function_call_output" -> {
                    issue=Issue.RECEIPT;
                    only(item,Set.of("type","call_id","id","output","status"));
                    require("function_call_output".equals(pending.remove(string(item,"call_id"))));
                    if(!(item.opt("output") instanceof String))parts(item.getJSONArray("output"),true,false);
                }
                case "reasoning" -> {
                    issue=Issue.CONTINUATION;
                    only(item,Set.of("type","id","summary","encrypted_content","status","content"));
                    require(item.isNull("content")); // 0.180.0 explicitly serializes null here.
                    item.remove("content");
                    if(deep())continue;
                    if(!item.isNull("encrypted_content"))
                        require(nativeTools||opaque.contains(Protocol.hash(string(item,"encrypted_content"))));
                    item.put("summary",new JSONArray());
                }
                default -> throw new IOException();
            }
            rebuilt.put(item);
        }
        issue=Issue.RECEIPT;
        require(pending.isEmpty()&&(nativeTools||ids.containsAll(receipts))&&rebuilt.length()>0);
        thinking.keySet().retainAll(ids);
        return rebuilt;
    }
    private void parts(JSONArray parts,boolean allowImage,boolean assistant)throws Exception{
        for(int n=0;n<parts.length();n++){
            var part=parts.getJSONObject(n);
            if(allowImage&&"input_image".equals(part.opt("type"))){
                var prior=issue;
                issue=Issue.IMAGE;
                only(part,Set.of("type","image_url","detail"));
                if(!pinned.vision()||pinned.id().equals("deepseek-v4-pro"))
                    throw new Failure("所选模型不支持图片，未发送 [CX-REQ-111]",Reason.NO_VISION);
                String url=string(part,"image_url");
                ChatGptResponses.validatePng(url);
                imageChars+=url.length();
                imageCount++;
                issue=prior;
            }else{
                only(part,Set.of("type","text","annotations","logprobs"));
                require((assistant?"output_text":"input_text").equals(part.opt("type"))&&part.opt("text") instanceof String);
                part.remove("annotations");
                part.remove("logprobs");
            }
        }
    }

    // No partial tool arguments reach Codex. Compare each done event to the authoritative
    // terminal output before returning it. Never forward raw server errors or thinking deltas.
    void forward(InputStream source,String type,ModelProvider.Observer events,ApiReply.Check check,
                 Consumer<String> sink)throws Exception{
        // ChatGptResponses admits exactly HTTP 200. Never include raw header
        // parameters, response snippets, request IDs or parser messages in errors.
        boolean plan=pinned!=null&&"CHATGPT".equals(pinned.provider());
        String prefix=plan?"HTTP 200 · 类型 "+mediaType(type)+" · ":"";
        try{
            issue=Issue.MIME;
            receive(source,type,events,check,sink,plan);
            established=true;
        }catch(Failure safe){
            if(!plan||safe.getMessage()==null||!safe.getMessage().contains("[CX-"))throw safe;
            throw new Failure(prefix+safe.getMessage(),safe.reason);
        }catch(java.net.SocketTimeoutException timeout){
            throw new Failure(prefix+"等待模型回复数据超时，请检查网络 [CX-SSE-117]",Reason.INTERRUPTED);
        }catch(Exception invalid){throw new Failure(prefix+issue.message,Reason.INTERRUPTED);}
    }
    private static String mediaType(String type){
        String mime=type==null?"":type.split(";",2)[0].strip().toLowerCase(Locale.ROOT);
        return switch(mime){
            case "" -> "缺失";
            case "text/event-stream" -> "SSE";
            case "text/html","application/xhtml+xml" -> "HTML";
            case "application/json","application/problem+json" -> "JSON";
            case "text/plain" -> "纯文本";
            case "application/octet-stream" -> "二进制";
            default -> "其他";
        };
    }
    // A single JSON response, even one labelled completed, cannot prove the
    // required SIWC stream. Decode only enough to classify a bounded error.
    private static Failure jsonFailure(BufferedReader reader,ApiReply.Check check)throws IOException{
        var text=new StringBuilder();
        char[] block=new char[4096];
        for(int n;(n=reader.read(block))!=-1;){
            check.run();
            if(text.length()+n>65536)return Issue.JSON_BODY.failure();
            text.append(block,0,n);
        }
        check.run();
        JSONObject root;
        try{root=ApiReply.strict(text.toString());}
        catch(Exception invalid){return Issue.OTHER_BODY.failure();}
        JSONObject response=root.optJSONObject("response");
        if(response==null)response=root;
        if(!root.isNull("error")||!root.isNull("detail")||!response.isNull("error")||
            Set.of("error","response.failed","response.incomplete","response.cancelled").contains(root.optString("type",""))||
            Set.of("failed","incomplete","cancelled").contains(response.optString("status",""))){
            return planFailure(root,Issue.ERROR_BODY);
        }
        return Issue.JSON_BODY.failure();
    }

    // SIWC can report a subscription error inside an HTTP 200 stream, even
    // before response.created. Show only the same local messages as Chat.
    private static Failure planFailure(JSONObject frame,Issue fallback){
        var nested=frame.optJSONObject("response");
        var error=ChatGptResponses.apiError(200,"",nested!=null&&frame.isNull("error")?nested:frame);
        if(error.code.isEmpty())return fallback.failure();
        return new Failure(error.explanation+" · "+fallback.message,error.quota()?Reason.QUOTA:Reason.INTERRUPTED);
    }

    // Bound a single untrusted frame before readLine() can allocate an unbounded
    // string. Discarded progress, keepalives and reasoning fragments have no
    // cumulative budget. CR, LF and CRLF separators can span buffer boundaries.
    private static final int FRAME_LIMIT=8*1024*1024;
    private void receive(InputStream source,String type,ModelProvider.Observer events,ApiReply.Check check,
                         Consumer<String> sink,boolean plan)throws Exception{
        if(!plan)require(type!=null&&type.split(";",2)[0].strip().equalsIgnoreCase("text/event-stream"));
        var limited=new FilterInputStream(source){
            int bytes;
            boolean empty=true,cr;
            public int read(byte[] buffer,int at,int length)throws IOException{
                check.run();
                int n=super.read(buffer,at,length);
                if(n>0){
                    for(int i=at;i<at+n;i++){
                        byte b=buffer[i];
                        if(b=='\n'&&cr){cr=false;continue;}
                        if(++bytes>FRAME_LIMIT)throw Issue.CAPACITY.failure();
                        cr=b=='\r';
                        if(cr||b=='\n'){
                            if(empty)bytes=0;
                            empty=true;
                        }else empty=false;
                    }
                    events.received(n);
                }
                return n;
            }
        };
        var reader=new BufferedReader(new InputStreamReader(limited,UTF_8.newDecoder()));
        if(plan){
            issue=Issue.READ;
            check.run();
            switch(ChatGptResponses.envelope(reader)){
                case EMPTY -> throw Issue.EMPTY_BODY.failure();
                case HTML -> throw Issue.HTML_BODY.failure();
                case JSON -> throw jsonFailure(reader,check);
                case OTHER -> throw Issue.OTHER_BODY.failure();
                case SSE -> { /* verify field names, framing and final output below */ }
            }
        }
        var data=new StringBuilder();
        var done=new HashMap<Integer,JSONObject>();
        JSONObject terminal=null;
        String id=null,kind="";
        long sequence=-1,retained=0;
        boolean ended=false;
        for(;;){
            issue=Issue.READ;
            String line=reader.readLine();
            if(line==null)break;
            check.run();
            if(line.startsWith(":"))continue;
            if(plan&&!line.isEmpty()){
                // No HTML, naked JSON or extra text before or after valid events.
                issue=terminal!=null?Issue.END:id==null?Issue.OTHER_BODY:Issue.FRAME;
                require(!ended);
                if(line.startsWith("id:")||line.startsWith("retry:")){
                    require(terminal==null);
                    continue;
                }
                require(line.startsWith("data:")||line.startsWith("event:"));
            }
            if(line.startsWith("data:")){
                if(data.length()>0)data.append('\n');
                data.append(line.substring(5));continue;
            }
            if(line.startsWith("event:")){kind=line.substring(6).strip();continue;}
            if(!line.isEmpty()||data.length()==0)continue;
            String value=data.toString().strip();
            data.setLength(0);
            issue=Issue.END;
            if(value.equals("[DONE]")){require(terminal!=null&&!ended&&kind.isEmpty());ended=true;continue;}
            require(terminal==null);
            issue=Issue.FRAME;
            JSONObject frame=ApiReply.strict(value);
            String name=string(frame,"type");
            require(kind.isEmpty()||kind.equals(name));
            kind="";
            issue=Issue.ORDER;
            if(!frame.isNull("error")||name.equals("error")||plan&&
                Set.of("response.failed","response.incomplete","response.cancelled").contains(name))
                throw plan?planFailure(frame,Issue.FAILED):Issue.FAILED.failure();
            // App Server 0.180.0 recognizes these only as progress. Never pass
            // their metadata, routing hints, or tool-like fields to the worker.
            if(plan&&Set.of("codex.response.metadata","response.metadata","responsesapi.websocket_timing")
                .contains(name))continue;
            if(!frame.isNull("sequence_number")){
                long next=integer(frame,"sequence_number");
                require(next>sequence);
                sequence=next;
            }
            require(name.startsWith("response."));
            if(name.equals("response.created")){
                require(id==null);
                id=string(frame.getJSONObject("response"),"id");
                events.stage("queued".equals(frame.getJSONObject("response").opt("status"))?Stage.QUEUED:Stage.CREATED);
                sink.accept(new JSONObject().put("type",name).put("response",new JSONObject().put("id",id)).toString());
                continue;
            }
            require(id!=null);
            switch(name){
                case "response.failed","response.incomplete","response.cancelled" -> throw Issue.FAILED.failure();
                // Progress is advisory. Never forward reasoning fragments or partial tool inputs.
                case "response.queued" -> events.stage(Stage.QUEUED);
                case "response.in_progress" -> events.stage(Stage.WORKING);
                case "response.output_item.added" -> {
                    var added=frame.optJSONObject("item");
                    if(added!=null&&"reasoning".equals(added.opt("type")))events.stage(Stage.THINKING);
                }
                case "response.reasoning_summary_text.delta","response.reasoning_text.delta" -> events.stage(Stage.THINKING);
                case "response.output_item.done" -> {
                    issue=Issue.ITEM;
                    if((retained+=value.length())>FRAME_LIMIT)throw Issue.CAPACITY.failure();
                    int index=Math.toIntExact(integer(frame,"output_index"));
                    var completed=frame.getJSONObject("item");
                    normalizeOptionalFields(completed);
                    require(index>=0&&done.put(index,completed)==null);
                    if("reasoning".equals(completed.opt("type")))events.stage(Stage.WORKING);
                }
                case "response.completed" -> {
                    issue=Issue.END;
                    terminal=frame.getJSONObject("response");
                    require("completed".equals(terminal.opt("status"))&&terminal.isNull("error")&&terminal.isNull("incomplete_details"));
                    if(plan)require(terminal.isNull("end_turn")||terminal.opt("end_turn") instanceof Boolean);
                    issue=Issue.ORDER;
                    require(id.equals(terminal.opt("id")));
                    events.stage(Stage.CHECKING);
                }
                case "response.output_text.delta" -> {
                    issue=Issue.TEXT;
                    require(frame.opt("delta") instanceof String);
                    String delta=frame.getString("delta");
                    String event=new JSONObject().put("type",name).put("delta",delta).toString();
                    if((retained+=event.length())>FRAME_LIMIT)throw Issue.CAPACITY.failure();
                    if(!delta.isEmpty())events.output(delta.length());
                    sink.accept(event);
                }
                default -> { /* non-authoritative progress, never execute or expose */ }
            }
        }
        check.run();
        issue=Issue.END;
        require(terminal!=null&&data.length()==0&&kind.isEmpty());
        issue=Issue.SERVED;
        if(!terminal.isNull("store"))require(Boolean.FALSE.equals(terminal.opt("store")));
        String served=terminal.isNull("model")?null:string(terminal,"model");
        if(served!=null)require(deep()?pinned.id().equals(served):ChatGptResponses.matchesModel(pinned.id(),served));
        issue=Issue.ITEM;
        var output=terminal.getJSONArray("output");
        require(output.length()>0&&output.length()==done.size());
        var usage=terminal.optJSONObject("usage");
        if(usage!=null){
            long in=count(usage,"input_tokens"),out=count(usage,"output_tokens");
            long cached=count(usage.optJSONObject("input_tokens_details"),"cached_tokens");
            if(in>=0&&out>=0)events.usage(in,Math.max(0,cached),out);
            if(plan)usage=nativeUsage(usage,in,cached,out);
        }
        var ids=new HashSet<String>();
        var confirmedSearches=new HashSet<String>();
        boolean spawned=false;
        receipts.clear();
        JSONArray previous=null;
        boolean reply=false;
        for(int i=0;i<output.length();i++){
            issue=Issue.CONFLICT;
            var item=output.getJSONObject(i);
            normalizeOptionalFields(item);
            require(same(item,done.get(i)));
            issue=Issue.ITEM;
            if(!item.isNull("id"))require(ids.add(string(item,"id")));
            if(!item.isNull("status"))require("completed".equals(item.opt("status")));
            issue=Issue.OUTPUT;
            switch(item.getString("type")){
                case "reasoning" -> {
                    issue=Issue.REASONING;
                    if(deep()&&!item.isNull("content")){
                        previous=item.getJSONArray("content");
                        for(int n=0;n<previous.length();n++){
                            var part=previous.getJSONObject(n);
                            only(part,Set.of("type","text"));
                            require("reasoning_text".equals(part.opt("type"))&&part.opt("text") instanceof String);
                        }
                    }
                    item.remove("content");
                    item.put("summary",new JSONArray());
                    if(deep())item.remove("encrypted_content");
                    else if(!item.isNull("encrypted_content"))
                        opaque.add(Protocol.hash(string(item,"encrypted_content")));
                }
                case "function_call" -> {
                    issue=Issue.TOOL;
                    String call=string(item,"call_id");
                    require(!summaryOnly&&!calls.containsKey(call)&&(nativeTools?nativeDeclared(item,"function"):menu.contains(item.opt("name"))&&item.isNull("namespace")));
                    issue=Issue.ARGUMENTS;
                    ApiReply.strict(string(item,"arguments"));
                    calls.put(call,invocation(item));
                    receipts.add(call);
                    if(nativeTools&&"collaboration".equals(item.opt("namespace"))&&"spawn_agent".equals(item.opt("name")))spawned=true;
                    if(previous!=null){thinking.put(call,previous);previous=null;}
                    reply=true;
                }
                case "custom_tool_call","tool_search_call" -> {
                    issue=Issue.TOOL;
                    require(nativeTools&&!summaryOnly);
                    String key=string(item,"call_id");
                    if("custom_tool_call".equals(item.opt("type"))){
                        require(nativeDeclared(item,"custom")&&item.opt("input") instanceof String raw&&!raw.isBlank()&&!calls.containsKey(key));
                        if((plan()||flash())&&namespace(item).isEmpty()&&"exec".equals(item.opt("name"))){
                            if(!nativeExec(item))throw Issue.CODE_MODE.failure();
                            string(item,"id");
                        }
                        require(supportedCustom(item));
                    }else{
                        require(namespace(item).isEmpty()&&"tool_search".equals(nativeKinds.get(new Tool("","tool_search"))));
                        require("client".equals(item.opt("execution"))&&item.optJSONObject("arguments")!=null);
                        confirmedSearches.add(key);
                    }
                    require(calls.putIfAbsent(key,invocation(item))==null);
                    // DeepSeek needs its own reasoning immediately before the matching exec on a follow-up.
                    // Never forward this field to the CLI or editor.
                    if(previous!=null&&flash()&&nativeExec(item)){thinking.put(key,previous);previous=null;}
                    reply=true;
                }
                case "message" -> {
                    issue=Issue.TEXT;
                    require("assistant".equals(item.opt("role")));
                    var content=item.getJSONArray("content");
                    parts(content,false,true);
                    boolean text=false;
                    for(int n=0;n<content.length();n++)
                        text|=!content.getJSONObject(n).getString("text").isBlank();
                    if(summaryOnly||output.length()==1)require(text);
                    reply|=text;
                }
                default -> throw new IOException();
            }
        }
        issue=Issue.OUTPUT;
        require(reply);
        check.run();
        for(int i=0;i<output.length();i++){
            check.run();
            sink.accept(new JSONObject().put("type","response.output_item.done").put("output_index",i)
                .put("item",output.get(i)).toString());
        }
        check.run();
        var response=new JSONObject().put("id",id).put("status","completed").put("output",output)
            .put("usage",usage).put("model",served);
        if(plan&&!terminal.isNull("end_turn"))response.put("end_turn",terminal.getBoolean("end_turn"));
        sink.accept(new JSONObject().put("type","response.completed").put("response",response).toString());
        for(String key:confirmedSearches)searches.put(key,"");
        collaboration|=spawned;
    }

    private static long count(JSONObject item,String key){
        if(item==null||item.isNull(key))return -1;
        try{return integer(item,key);}
        catch(IOException|ArithmeticException invalid){return -1;}
    }
    // Rust 0.180.0 rejects the entire response.completed if an optional usage
    // object is present but incomplete. Keep actual editor counts separately.
    private static JSONObject nativeUsage(JSONObject usage,long in,long cached,long out)throws JSONException{
        long total=count(usage,"total_tokens");
        if(in<0||out<0||total<0)return null;
        var result=new JSONObject().put("input_tokens",in).put("output_tokens",out).put("total_tokens",total);
        if(cached>=0){
            var details=new JSONObject().put("cached_tokens",cached);
            long written=count(usage.optJSONObject("input_tokens_details"),"cache_write_tokens");
            if(written>=0)details.put("cache_write_tokens",written);
            result.put("input_tokens_details",details);
        }
        long reasoning=count(usage.optJSONObject("output_tokens_details"),"reasoning_tokens");
        if(reasoning>=0)result.put("output_tokens_details",new JSONObject().put("reasoning_tokens",reasoning));
        return result;
    }

    // protocol::ToolName::is_default_namespace in 0.180.0. This only
    // canonicalizes a flat function. Its name, call_id and arguments must
    // still match the task menu and receipt.
    private void normalizeNamespace(JSONObject item){
        var ns=item.opt("namespace");
        if(item.isNull("namespace")||(nativeTools||plan())&&
            ("function_call".equals(item.opt("type"))||nativeTools&&"custom_tool_call".equals(item.opt("type")))&&("".equals(ns)||"functions".equals(ns)))
            item.remove("namespace");
    }

    // Providers can omit empty display metadata on item.done and serialize it
    // as null/[] on completed. Never normalize identifiers, arguments, status,
    // text or any non-empty value, including the literal string "null".
    private void normalizeOptionalFields(JSONObject item)throws JSONException{
        normalizeNamespace(item);
        if(!"message".equals(item.opt("type"))&&!"reasoning".equals(item.opt("type")))return;
        if(item.isNull("phase"))item.remove("phase");
        var content=item.optJSONArray("content");
        if(content==null)return;
        for(int i=0;i<content.length();i++){
            var part=content.getJSONObject(i);
            for(String key:List.of("annotations","logprobs")){
                var xs=part.optJSONArray(key);
                if(part.isNull(key)||xs!=null&&xs.length()==0)part.remove(key);
            }
        }
    }

    static boolean same(Object a,Object b)throws JSONException{
        if(a instanceof JSONObject x&&b instanceof JSONObject y){
            if(x.length()!=y.length())return false;
            for(var it=x.keys();it.hasNext();){
                String key=it.next();
                if(!y.has(key)||!same(x.get(key),y.get(key)))return false;
            }
            return true;
        }
        if(a instanceof JSONArray x&&b instanceof JSONArray y){
            if(x.length()!=y.length())return false;
            for(int i=0;i<x.length();i++)if(!same(x.get(i),y.get(i)))return false;
            return true;
        }
        return Objects.equals(a,b);
    }
}
