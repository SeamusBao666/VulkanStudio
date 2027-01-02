package dev.vklab.lab;

import java.io.*;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.util.*;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;
import static java.nio.charset.StandardCharsets.UTF_8;

/** One SDK task. Only complete, model-identified Messages replies can authorize a tool candidate.
 * The SDK's source.model and replayState repeat the requested model, even on mismatched responses. */
final class DshWire {
    record Call(String id,String name,JSONObject args){}
    record Reply(String text,List<Call> calls,long input,long cache,long output){}
    private static final String PREFIX="mcp__vf__";
    private static final String SYSTEM="Use only the authorized VicoFun tools.\n\n### MCP server: vf\n\n"+
        "Use the authorized editor task only. Verify results before continuing.";
    private final String model;
    private final Map<String,AgentDriver.Definition> tools=new HashMap<>();
    private final Set<String> used=new HashSet<>(),seen=new HashSet<>(),messages=new HashSet<>();
    private final EnumSet<Fault> corrected=EnumSet.noneOf(Fault.class);
    private String validated;
    private Rejected withheld;
    private JSONArray declined;
    private final List<JSONArray> history=new ArrayList<>();
    private enum Phase { REQUEST,REPLY,STOP }
    private Phase phase=Phase.REQUEST;
    private void begin(Phase expected)throws IOException{
        withheld=null;declined=null;
        var previous=phase;
        phase=Phase.STOP; // fail closed on malformed, duplicate or out-of-order frames
        check(previous==expected);
    }

    DshWire(String model,List<AgentDriver.Definition> menu){
        this.model=Objects.requireNonNull(model);
        for(var d:menu)if(tools.put(PREFIX+d.name(),d)!=null)throw new IllegalArgumentException("DSH_MENU");
    }
    private static void check(boolean valid)throws IOException{
        if(!valid)throw new IOException("DSH_PROTOCOL");
    }
    // Only fixed labels cross the UI boundary. Parser messages and causes may
    // contain model text, arguments, or credentials from a tool result.
    private enum Fault{
        REQUEST("请求格式或模型设置不符"),MENU("请求工具列表与本次任务不符"),
        HISTORY("请求历史与本次会话不符"),RECEIPT("工具回执与执行记录不符"),
        FRAME("响应分片缺失、乱序或格式错误"),MESSAGE_ID("响应消息编号无效或重复"),
        USAGE("响应缺少有效的用量信息"),TOOL_ID("工具调用编号无效或重复"),
        TOOL_NAME("模型请求了本轮未提供的工具"),ARGUMENTS("工具参数不完整或格式错误"),
        LIMIT("模型输出达到长度上限"),FINISH("响应结束状态与内容不符");
        final String label;
        Fault(String label){this.label=label;}
    }
    static final class Rejected extends IOException{
        final String hint;
        private final Fault fault;
        final Reply usage;
        private Rejected(boolean request,Fault fault){this(request,fault,null);}
        private Rejected(boolean request,Fault fault,Reply usage){
            super(request?"DSH_REQUEST_REJECTED":"DSH_RESPONSE_REJECTED");
            this.fault=fault;
            this.usage=usage;
            hint="DSH "+fault.label+"，已停止。";
        }
    }
    private static final class ModelMismatch extends IOException{
        ModelMismatch(){super("DSH_MODEL_MISMATCH");}
    }
    private static String string(JSONObject obj,String field)throws IOException{
        if(obj.opt(field) instanceof String text&&UTF_8.newEncoder().canEncode(text))return text;
        throw new IOException("DSH_PROTOCOL");
    }
    private static JSONArray one(Object value){return new JSONArray().put(value);}
    private static JSONObject text(String value){return obj("type","text","text",value);}

    // Do not keep a second copy of assistant prose, thinking or signatures in the host.
    private static void compact(JSONObject block)throws Exception{
        String type=string(block,"type");
        if(type.equals("text")||type.equals("thinking")){
            block.put(type,Protocol.hash(string(block,type)));
            if(block.has("signature"))block.put("signature",Protocol.hash(string(block,"signature")));
        }
    }
    synchronized String request(byte[] raw,String prompt,String effort,int maxTokens,long modelLimit,
                              Map<String,AgentDriver.Result> receipts)throws IOException{
        begin(Phase.REQUEST);
        Fault fault=Fault.REQUEST;
        try{
            check(raw.length<=Math.min(ModelProvider.requestBudget(),Protocol.LIMIT));
            String original=UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString();
            var body=ApiReply.strict(original);
            check(!model.isBlank()&&model.equals(body.opt("model")));
            boolean off="off".equals(effort);
            check(Set.of("off","low","high","max").contains(effort)&&maxTokens>0);
            // The SDK fits each request to the remaining context. Its positive
            // integral budget may shrink but cannot exceed the verified session header.
            int requested=((BigDecimal)body.get("max_tokens")).intValueExact();
            check(requested>0&&requested<=maxTokens);
            check(body.length()==(off?7:8)&&Boolean.TRUE.equals(body.opt("stream"))&&
                SYSTEM.equals(body.opt("system"))&&
                Protocol.same(obj("type",off?"disabled":"enabled"),body.opt("thinking"))&&
                (off||Protocol.same(obj("effort",effort),body.opt("output_config"))));
            fault=Fault.MENU;
            var menu=body.getJSONArray("tools");
            var remaining=new HashSet<>(tools.keySet());
            for(int i=0;i<menu.length();i++){
                var tool=menu.getJSONObject(i);
                String name=string(tool,"name");
                check(remaining.remove(name)&&tool.length()==3);
                var d=tools.get(name);
                check(d.description().equals(tool.opt("description"))&&
                    Protocol.same(ApiReply.strict(d.inputSchema()),tool.opt("input_schema")));
            }
            check(remaining.isEmpty());
            fault=Fault.HISTORY;
            var rows=body.getJSONArray("messages");
            check(rows.length()==1+history.size()*2);
            fault=Fault.RECEIPT;
            check(receipts.keySet().equals(used));
            fault=Fault.HISTORY;
            check(Protocol.same(rows.get(0),obj("role","user","content",one(text(prompt)))));
            for(int i=0;i<history.size();i++){
                fault=Fault.HISTORY;
                var previous=history.get(i);
                var row=rows.getJSONObject(1+2*i);
                var content=row.getJSONArray("content");
                var pending=new HashSet<String>();
                for(int j=0;j<content.length();j++){
                    var block=content.getJSONObject(j);
                    compact(block);
                    if("tool_use".equals(block.opt("type")))pending.add(string(block,"id"));
                }
                check(Protocol.same(row,obj("role","assistant","content",previous)));
                fault=Fault.RECEIPT;
                var user=rows.getJSONObject(2+2*i);
                var results=user.getJSONArray("content");
                check(user.length()==2&&"user".equals(user.opt("role"))&&results.length()==pending.size());
                for(int j=0;j<results.length();j++){
                    var result=results.getJSONObject(j);
                    String id=string(result,"tool_use_id");
                    check(pending.remove(id));
                    var receipt=receipts.get(id);
                    check(receipt.images().isEmpty()&&receipt.attachment()==null);
                    String value=(receipt.error()?"Error: ":"")+receipt.content();
                    check(Protocol.same(result,obj("type","tool_result","tool_use_id",id,"is_error",receipt.error(),
                        "content",value.isEmpty()?new JSONArray():one(text(value)))));
                }
            }
            // Only the account owner has the endpoint's catalog. A lower explicit
            // ceiling may narrow the request. Never enlarge an SDK-selected budget.
            if(modelLimit>0&&modelLimit<requested){
                fault=Fault.REQUEST;
                var projected=ApiReply.strict(original); // history in body is now compacted
                projected.put("max_tokens",BigDecimal.valueOf(modelLimit));
                original=projected.toString();
                check(original!=null&&Protocol.same(projected,ApiReply.strict(original)));
                ModelProvider.utf8(original,Math.min(ModelProvider.requestBudget(),Protocol.LIMIT));
            }
            validated=Protocol.hash(original);
            phase=Phase.REPLY;
            return original;
        }catch(Exception e){throw new Rejected(true,fault);}
    }

    String guidance(){
        return "The guide, tool index and previous tasks use shorthand. Call only exact names in this request's tools: "+
            String.join(", ",new TreeSet<>(tools.keySet()))+". An op is an argument of its listed group, never a separate tool. "+
            "Check the current state before continuing. Do not repeat completed changes. Read only needed excerpts. "+
            "Split long files into complete edits. write replaces the whole file. Continue with edit at a unique anchor. "+
            "Keep each complete tool argument JSON below 512000 UTF-16 units, including escaping.";
    }

    // Retry only a fully framed, model-identified but withheld step. No bytes of that
    // reply reached the SDK. The provider sees refusals only for complete calls.
    // One correction per cause per task. Never retry transport, authorization or protocol errors.
    synchronized String correction(Rejected rejection,String original)throws Exception{
        if(rejection==null||rejection!=withheld||phase!=Phase.STOP)return null;
        var batch=declined;
        withheld=null;declined=null;
        if(!corrected.add(rejection.fault))return null;
        check(validated.equals(Protocol.hash(original)));
        var request=ApiReply.strict(original);
        boolean limit=rejection.fault==Fault.LIMIT;
        var rows=request.getJSONArray("messages");
        if(limit){
            String note="The last output hit max_tokens. Nothing in that batch ran. Produce just one small complete operation or a short final answer.";
            rows.getJSONObject(rows.length()-1).getJSONArray("content").put(text(note+" "+guidance()));
        }else{
            // The Messages API ignores is_error. Pair the complete original assistant
            // (including thinking/signatures) with a textual refusal for EACH withheld
            // tool. These are host refusals, never successful MCP receipts or SDK events.
            var results=new JSONArray();
            for(int i=0;i<batch.length();i++){
                var part=batch.getJSONObject(i);
                if(!"tool_use".equals(part.opt("type")))continue;
                String why=tools.containsKey(part.getString("name"))?"Batch rejected because another tool was unavailable.":
                    "Tool unavailable. Use only exact advertised tool names and the listed group op.";
                results.put(obj("type","tool_result","tool_use_id",part.getString("id"),"is_error",true,
                    "content",one(text("Error: "+why+" Nothing in that batch ran."))));
            }
            check(results.length()>0);
            rows.put(obj("role","assistant","content",batch));
            rows.put(obj("role","user","content",results));
        }
        String result=request.toString();
        check(result!=null&&Protocol.same(request,ApiReply.strict(result)));
        ModelProvider.utf8(result,Math.min(ModelProvider.requestBudget(),Protocol.LIMIT));
        phase=Phase.REPLY;
        return result;
    }

    synchronized Reply reply(byte[] sse)throws IOException{
        begin(Phase.REPLY);
        var stream=new Stream();
        try{
            check(sse.length<=Math.min(8*1024*1024,ModelProvider.requestBudget()));
            var reader=new BufferedReader(new InputStreamReader(new ByteArrayInputStream(sse),UTF_8.newDecoder()));
            String event=null;
            var data=new StringBuilder();
            for(String line;(line=reader.readLine())!=null;){
                if(line.isEmpty()){
                    if(data.length()>0){
                        var frame=McpServer.parse(data.toString().getBytes(UTF_8));
                        check(frame!=null&&!frame.has("error")&&(event==null||event.equals(frame.opt("type"))));
                        stream.accept(frame);
                        stream.fault=Fault.FRAME;
                    }else check(event==null);
                    event=null;data.setLength(0);
                }else if(line.startsWith("event:")){
                    check(event==null);
                    event=line.substring(line.startsWith("event: ")?7:6);
                }else if(line.startsWith("data:")){
                    data.append(line,5,line.length()).append('\n');
                }else check(line.startsWith(":"));
            }
            check(event==null&&data.length()==0&&stream.ended);
            if(stream.limited||stream.unknown){
                var usage=new Reply("",List.of(),stream.input+stream.cache+stream.created,stream.cache,stream.output);
                if(!stream.limited)declined=stream.parts;
                withheld=new Rejected(false,stream.limited?Fault.LIMIT:Fault.TOOL_NAME,usage);
                throw withheld;
            }
            if(!stream.calls.isEmpty()){
                for(var call:stream.calls)used.add(call.id());
                for(int i=0;i<stream.parts.length();i++)compact(stream.parts.getJSONObject(i));
                history.add(stream.parts);
                phase=Phase.REQUEST;
            }
            return new Reply(stream.text.toString(),List.copyOf(stream.calls),stream.input+stream.cache+stream.created,
                stream.cache,stream.output);
        }catch(ModelMismatch|Rejected rejection){throw rejection;}
        catch(Exception e){throw new Rejected(false,stream.fault);}
    }

    private static long count(JSONObject o,String key,long fallback)throws IOException{
        if(!o.has(key))return fallback;
        if(o.opt(key) instanceof Long n&&n>=0&&n<=9_007_199_254_740_991L)return n;
        throw new IOException("DSH_USAGE");
    }

    private final class Stream{
        Fault fault=Fault.FRAME;
        final List<Call> calls=new ArrayList<>();
        final StringBuilder text=new StringBuilder(),value=new StringBuilder(),signature=new StringBuilder();
        final JSONArray parts=new JSONArray();
        boolean started,settled,ended,signed,limited,unknown,incomplete;
        int index;
        String block,id,name;
        JSONObject initial;
        long input=-1,output=-1,cache,created;
        void usage(JSONObject u)throws IOException{
            check(!u.has("model"));
            input=count(u,"input_tokens",input);
            output=count(u,"output_tokens",output);
            cache=count(u,"cache_read_input_tokens",cache);
            created=count(u,"cache_creation_input_tokens",created);
        }
        void accept(JSONObject frame)throws Exception{
            check(!ended&&!frame.has("model"));
            String type=string(frame,"type");
            if(type.equals("message_start")){
                check(!started);
                var m=frame.getJSONObject("message");
                if(!model.equals(m.opt("model")))throw new ModelMismatch();
                fault=Fault.MESSAGE_ID;
                String key=string(m,"id");
                check(!key.isBlank()&&key.length()<=512&&messages.add(key));
                fault=Fault.FRAME;
                check("assistant".equals(m.opt("role"))&&
                    "message".equals(m.opt("type"))&&m.getJSONArray("content").length()==0&&m.isNull("stop_reason"));
                fault=Fault.USAGE;
                usage(m.getJSONObject("usage"));
                started=true;return;
            }
            check(started&&!frame.has("message"));
            if(type.equals("ping")){check(frame.length()==1);return;}
            if(type.equals("message_stop")){
                check(settled&&!frame.has("delta"));
                fault=Fault.USAGE;
                check(input>=0&&output>=0);
                ended=true;return;
            }
            check(!settled);
            if(type.equals("message_delta")){
                var d=frame.getJSONObject("delta");
                check(block==null&&!d.has("model"));
                limited="max_tokens".equals(d.opt("stop_reason"));
                if(!limited){
                    fault=Fault.ARGUMENTS;
                    check(!incomplete);
                    fault=Fault.FINISH;
                    check(!calls.isEmpty()||unknown||!text.toString().isBlank());
                    check((calls.isEmpty()&&!unknown?"end_turn":"tool_use").equals(d.opt("stop_reason")));
                }
                fault=Fault.USAGE;
                usage(frame.getJSONObject("usage"));
                settled=true;return;
            }
            check(count(frame,"index",-1)==index);
            check(type.equals("content_block_delta")==frame.has("delta")&&
                type.equals("content_block_start")==frame.has("content_block"));
            switch(type){
                case "content_block_start" -> {
                    check(block==null);
                    var start=frame.getJSONObject("content_block");
                    check(!start.has("model"));
                    block=string(start,"type");
                    value.setLength(0);signature.setLength(0);signed=false;
                    switch(block){
                        case "text","thinking" -> {
                            value.append(string(start,block));
                            if(block.equals("thinking")&&start.has("signature")){
                                signed=true;signature.append(string(start,"signature"));
                            }
                        }
                        case "tool_use" -> {
                            fault=Fault.TOOL_ID;
                            id=string(start,"id");
                            check(!id.isBlank()&&id.length()<=256&&seen.add(id));
                            fault=Fault.TOOL_NAME;
                            name=string(start,"name");
                            if(!tools.containsKey(name)){
                                check(name.matches("[a-zA-Z0-9_-]{1,128}"));
                                unknown=true;
                            }
                            fault=Fault.ARGUMENTS;
                            initial=start.getJSONObject("input");
                        }
                        default -> check(false);
                    }
                }
                case "content_block_delta" -> {
                    var d=frame.getJSONObject("delta");
                    check(block!=null&&!d.has("model"));
                    String kind=string(d,"type");
                    if(block.equals("tool_use")){
                        fault=Fault.ARGUMENTS;
                        check(kind.equals("input_json_delta")&&initial.length()==0);
                        value.append(string(d,"partial_json"));
                    }else if(block.equals("thinking")&&kind.equals("signature_delta")){
                        signed=true;signature.append(string(d,"signature"));
                    }else{
                        check(kind.equals(block+"_delta"));
                        value.append(string(d,block));
                    }
                }
                case "content_block_stop" -> {
                    check(block!=null);
                    if(block.equals("tool_use")){
                        fault=Fault.ARGUMENTS;
                        JSONObject args=initial;
                        if(value.length()!=0)try{args=McpServer.parse(value.toString().getBytes(UTF_8));}
                        catch(IOException|JSONException malformed){args=null;}
                        // stop_reason arrives after block_stop. An incomplete JSON fragment
                        // may only be discarded on an explicit max_tokens terminal frame.
                        if(args==null)incomplete=true;
                        else{
                            if(tools.containsKey(name))calls.add(new Call(id,name.substring(PREFIX.length()),args));
                            parts.put(obj("type",block,"id",id,"name",name,"input",ApiReply.strict(args.toString())));
                        }
                    }else if(block.equals("thinking")||value.length()!=0){
                        var part=obj("type",block,block,value.toString());
                        if(signed)part.put("signature",signature.toString());
                        parts.put(part);
                        if(block.equals("text"))text.append(value);
                    }
                    block=null;index++;
                }
                default -> check(false);
            }
        }
    }
}
