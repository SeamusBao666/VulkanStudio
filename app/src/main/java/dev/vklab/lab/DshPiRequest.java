package dev.vklab.lab;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.util.*;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Outbound allowlist for the four pinned pi-ai transports, before account authentication.
 * The SDK chooses the wire encoding. Only the approved prompt, menu, verified replies and
 * corresponding editor receipts can pass. Never trust a replay from SDK state alone. */
final class DshPiRequest {
    private static final String CHAT="openai-completions", RESPONSES="openai-responses",
        CLAUDE="anthropic-messages", GOOGLE="google-generative-ai", PREFIX="mcp__vf__";
    private static final String SYSTEM="Use only the authorized VicoFun tools.\n\n### MCP server: vf\n\n"+
        "Use the authorized editor task only. Verify results before continuing.";
    private final String protocol,model;
    private final Map<String,AgentDriver.Definition> tools=new HashMap<>();
    private final Set<String> used=new HashSet<>();
    private record Batch(List<DshWire.Call> calls,int rows,String digest,Map<String,String> sdkIds){}
    private final List<Batch> history=new ArrayList<>();
    private enum Phase { REQUEST,REPLY,STOP }
    private Phase phase=Phase.REQUEST;

    DshPiRequest(String protocol,String model,List<AgentDriver.Definition> menu){
        this.protocol=protocol;this.model=model;
        for(var tool:menu)if(tools.put(PREFIX+tool.name(),tool)!=null)throw new IllegalArgumentException("DSH_MENU");
    }
    private static void check(boolean valid)throws IOException{if(!valid)throw new IOException("DSH_PROTOCOL");}
    private void begin(Phase expected)throws IOException{
        var previous=phase;phase=Phase.STOP;check(previous==expected);
    }
    private static JSONArray one(Object value){return new JSONArray().put(value);}
    private static BigDecimal number(int n){return BigDecimal.valueOf(n);}
    private static JSONObject googleText(String text){return obj("role","user","parts",one(obj("text",text)));}

    synchronized void request(byte[] raw,String prompt,String effort,int maxTokens,
                              Map<String,AgentDriver.Result> receipts)throws IOException{
        begin(Phase.REQUEST);
        try{
            check(raw.length<=Math.min(ModelProvider.requestBudget(),Protocol.LIMIT));
            check(!model.isBlank()&&maxTokens>0&&receipts.keySet().equals(used));
            var body=ApiReply.strict(UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString());
            var field=switch(protocol){case RESPONSES->"input";case GOOGLE->"contents";default->"messages";};
            var rows=body.getJSONArray(field);body.remove(field);
            var menu=body.getJSONArray("tools");body.remove("tools");
            check(Protocol.same(body,options(effort,maxTokens)));
            verifyTools(menu);
            int index=0;
            if(protocol.equals(CHAT)||protocol.equals(RESPONSES)){
                String role=protocol.equals(RESPONSES)&&!effort.isEmpty()?"developer":"system";
                check(Protocol.same(rows.get(index++),obj("role",role,"content",SYSTEM)));
            }
            var first=protocol.equals(GOOGLE)?googleText(prompt):
                obj("role","user","content",one(obj("type",protocol.equals(RESPONSES)?"input_text":"text","text",prompt)));
            check(Protocol.same(rows.get(index++),first));
            for(var batch:history){
                var prior=new JSONArray();
                for(int i=0;i<batch.rows();i++)prior.put(rows.getJSONObject(index++));
                normalize(prior,batch);
                check(batch.digest().equals(digest(prior)));
                var expected=results(batch,receipts);
                for(int i=0;i<expected.length();i++)check(Protocol.same(rows.get(index++),expected.get(i)));
            }
            check(index==rows.length());
            phase=Phase.REPLY;
        }catch(Exception invalid){throw new IOException("DSH_REQUEST_REJECTED");}
    }

    // An empty selection leaves the endpoint default untouched. Explicit off is distinct.
    private JSONObject options(String effort,int limit)throws Exception{
        check(Set.of("","off","minimal","low","medium","high","xhigh","max").contains(effort));
        boolean off=effort.equals("off"),explicit=!effort.isEmpty();
        var result=obj("model",model,"stream",true);
        switch(protocol){
            case CHAT -> {
                result.put("max_tokens",number(limit)).put("stream_options",obj("include_usage",true));
                if(off)result.put("thinking",obj("type","disabled"));
                else if(explicit)result.put("thinking",obj("type","enabled","clear_thinking",false)).put("reasoning_effort",effort);
            }
            case RESPONSES -> {
                result.put("store",false).put("max_output_tokens",number(limit));
                if(off)result.put("reasoning",obj("effort","none"));
                else if(explicit)result.put("reasoning",obj("effort",effort,"summary","auto"))
                    .put("include",one("reasoning.encrypted_content"));
            }
            case CLAUDE -> {
                result.put("max_tokens",number(limit)).put("system",one(obj("type","text","text",SYSTEM)));
                if(off)result.put("thinking",obj("type","disabled"));
                else if(explicit)result.put("thinking",obj("type","adaptive","display","summarized"))
                    .put("output_config",obj("effort",effort));
            }
            case GOOGLE -> {
                // Gemini's model and SSE flags are part of the paired endpoint's exact path.
                var config=obj("maxOutputTokens",number(limit));
                if(off)config.put("thinkingConfig",obj("thinkingBudget",number(0)));
                else if(explicit)config.put("thinkingConfig",obj("includeThoughts",true,
                    "thinkingLevel",effort.toUpperCase(Locale.ROOT)));
                return obj("generationConfig",config,"systemInstruction",googleText(SYSTEM));
            }
            default -> throw new IOException();
        }
        return result;
    }
    // Pinned anthropic-messages.js uses legacyInputSchema for non-strict tools. Only
    // this outbound description loses root constraints. MCP still checks the full schema.
    private static JSONObject claudeSchema(JSONObject schema)throws Exception{
        var result=obj("type","object","properties",schema.isNull("properties")?obj():schema.getJSONObject("properties"),
            "required",schema.isNull("required")?new JSONArray():schema.getJSONArray("required"));
        for(String field:List.of("additionalProperties","$schema","$defs","definitions"))
            if(schema.has(field))result.put(field,schema.get(field));
        return result;
    }
    // google-shared.js rewrites a schema const into a single-choice enum. Never rewrite
    // literal examples/defaults or treat a user property named "const" as a keyword.
    private static void googleSchema(Object node,boolean names)throws Exception{
        if(node instanceof JSONArray list){
            for(int i=0;i<list.length();i++)googleSchema(list.get(i),false);
        }else if(node instanceof JSONObject schema){
            for(var it=schema.keys();it.hasNext();){
                String key=it.next();
                if(names)googleSchema(schema.get(key),false);
                else switch(key){
                    case "properties","patternProperties","$defs","definitions","dependentSchemas","dependencies" ->
                        googleSchema(schema.get(key),true);
                    case "additionalProperties","unevaluatedProperties","propertyNames","items","prefixItems",
                        "additionalItems","unevaluatedItems","contains","allOf","anyOf","oneOf","not","if","then",
                        "else","contentSchema" -> googleSchema(schema.get(key),false);
                }
            }
            var value=schema.opt("const");
            if(!names&&!schema.has("enum")&&(value instanceof String||value instanceof Number))
                schema.put("enum",one(schema.remove("const")));
        }
    }
    private void verifyTools(JSONArray list)throws Exception{
        if(protocol.equals(GOOGLE)){
            check(list.length()==1&&list.getJSONObject(0).length()==1);
            list=list.getJSONObject(0).getJSONArray("functionDeclarations");
        }
        var remaining=new HashSet<>(tools.keySet());
        for(int i=0;i<list.length();i++){
            var tool=list.getJSONObject(i);
            String name=(protocol.equals(CHAT)?tool.getJSONObject("function"):tool).getString("name");
            check(remaining.remove(name));
            var definition=tools.get(name);
            var schema=ApiReply.strict(definition.inputSchema());
            var spec=obj("name",name,"description",definition.description());
            switch(protocol){
                case CHAT -> spec=obj("type","function","function",spec.put("parameters",schema));
                case RESPONSES -> spec.put("type","function").put("parameters",schema);
                case CLAUDE -> spec.put("input_schema",claudeSchema(schema)).put("eager_input_streaming",true);
                case GOOGLE -> {googleSchema(schema,false);spec.put("parametersJsonSchema",schema);}
            }
            check(Protocol.same(tool,spec));
        }
        check(remaining.isEmpty());
    }


    synchronized void record(DshWire.Reply reply,JSONArray metadata,Map<String,String> sdkIds)throws IOException{
        begin(Phase.REPLY);
        try{
            var calls=reply.calls();
            if(calls.isEmpty())return;
            for(var call:calls)check(used.add(call.id())&&tools.containsKey(PREFIX+call.name()));
            var rows=switch(protocol){
                case CHAT -> {
                    var source=metadata.getJSONObject(0);
                    var text=source.getString("content");
                    var list=new JSONArray();
                    for(var call:calls)list.put(obj("type","function","id",call.id(),"function",
                        obj("name",PREFIX+call.name(),"arguments",call.args())));
                    var row=obj("role","assistant","content",text.isBlank()?JSONObject.NULL:text,"tool_calls",list);
                    if(!source.optString("reasoning_content").isBlank())row.put("reasoning_content",source.get("reasoning_content"));
                    yield one(row);
                }
                case RESPONSES -> responseRows(metadata,calls);
                case GOOGLE -> one(obj("role","model","parts",googleParts(metadata,calls)));
                case CLAUDE -> one(obj("role","assistant","content",metadata));
                default -> throw new IOException();
            };
            history.add(new Batch(List.copyOf(calls),rows.length(),digest(rows),sdkIds));
            phase=Phase.REQUEST;
        }catch(Exception invalid){throw new IOException("DSH_REPLAY");}
    }
    private static JSONArray responseRows(JSONArray items,List<DshWire.Call> calls)throws Exception{
        var rows=new JSONArray();
        var pending=calls.iterator();
        for(int i=0;i<items.length();i++){
            var item=items.getJSONObject(i);
            switch(item.getString("type")){
                case "function_call" -> {
                    var call=pending.next();
                    String id=item.getString("id"),external=item.getString("call_id");
                    check(call.id().equals(external+"|"+id));
                    var row=obj("type","function_call","call_id",external,"name",PREFIX+call.name(),
                        "status","completed","arguments",call.args());
                    if(id.startsWith("fc_"))row.put("id",id);
                    rows.put(row);
                }
                case "message" -> {
                    var text=new StringBuilder();
                    var content=item.getJSONArray("content");
                    for(int j=0;j<content.length();j++)text.append(content.getJSONObject(j).getString("text"));
                    var block=obj("type","output_text","text",text.toString(),"annotations",new JSONArray());
                    var row=obj("type","message","role","assistant","status","completed","id",item.get("id"),"content",one(block));
                    if(item.opt("phase") instanceof String phase)row.put("phase",phase);
                    rows.put(row);
                }
                case "reasoning" -> rows.put(item);
                default -> throw new IOException();
            }
        }
        check(!pending.hasNext());return rows;
    }

    // The SDK merges adjacent text deltas and may assign a Gemini function id only at dispatch.
    private static JSONArray googleParts(JSONArray parts,List<DshWire.Call> calls)throws Exception{
        var rows=new JSONArray();
        var pending=calls.iterator();
        for(int i=0;i<parts.length();i++){
            var part=parts.getJSONObject(i);
            JSONObject row;
            if(part.has("functionCall")){
                var call=pending.next();
                row=obj("functionCall",obj("name",PREFIX+call.name(),"args",call.args()));
            }else{
                boolean thought=part.optBoolean("thought");
                var text=new StringBuilder(part.getString("text"));
                String signature=part.optString("thoughtSignature");
                while(i+1<parts.length()){
                    var next=parts.getJSONObject(i+1);
                    if(!next.has("text")||next.optBoolean("thought")!=thought)break;
                    text.append(next.getString("text"));i++;
                    if(!next.optString("thoughtSignature").isEmpty())signature=next.getString("thoughtSignature");
                }
                if(text.toString().isBlank()&&signature.isEmpty())continue;
                row=obj("text",text.toString());
                if(thought)row.put("thought",true);
                if(!signature.isEmpty())row.put("thoughtSignature",signature);
                rows.put(row);continue;
            }
            if(part.has("thoughtSignature"))row.put("thoughtSignature",part.get("thoughtSignature"));
            rows.put(row);
        }
        check(!pending.hasNext());return rows;
    }
    private boolean googleIds(){
        return model.startsWith("claude-")||model.startsWith("gpt-oss-")||
            model.toLowerCase(Locale.ROOT).matches(".*gemini(?:-live)?-(?:[3-9]|[1-9][0-9]+).*");
    }
    private static String sdkId(Batch batch,DshWire.Call call)throws IOException{
        var id=batch.sdkIds().getOrDefault(call.id(),call.id());
        check(id.matches("[A-Za-z0-9_-]{1,64}"));
        return id;
    }
    private static void arguments(JSONObject fn)throws Exception{
        check(fn.get("arguments") instanceof String);
        fn.put("arguments",ApiReply.strict(fn.getString("arguments")));
    }
    private void normalize(JSONArray rows,Batch batch)throws Exception{
        if(protocol.equals(CHAT)){
            var calls=rows.getJSONObject(0).getJSONArray("tool_calls");
            for(int i=0;i<calls.length();i++)arguments(calls.getJSONObject(i).getJSONObject("function"));
        }else if(protocol.equals(RESPONSES)){
            for(int i=0;i<rows.length();i++){
                var row=rows.getJSONObject(i);
                if("function_call".equals(row.opt("type")))arguments(row);
            }
        }else if(protocol.equals(GOOGLE)&&googleIds()){
            var parts=rows.getJSONObject(0).getJSONArray("parts");
            var pending=batch.calls().iterator();
            for(int i=0;i<parts.length();i++){
                var part=parts.getJSONObject(i);
                if(part.has("functionCall"))check(sdkId(batch,pending.next()).equals(part.getJSONObject("functionCall").remove("id")));
            }
        }
    }
    private JSONArray results(Batch batch,Map<String,AgentDriver.Result> receipts)throws Exception{
        var list=new JSONArray();
        for(var call:batch.calls()){
            var receipt=receipts.get(call.id());
            check(receipt!=null&&receipt.images().isEmpty()&&receipt.attachment()==null);
            String value=(receipt.error()?"Error: ":"")+receipt.content();
            if(value.isBlank()&&(protocol.equals(CHAT)||protocol.equals(RESPONSES)))value="(no tool output)";
            switch(protocol){
                case CHAT -> list.put(obj("role","tool","tool_call_id",call.id(),"content",value));
                case RESPONSES -> list.put(obj("type","function_call_output","call_id",call.id().split("\\|",2)[0],"output",value));
                case CLAUDE -> list.put(obj("type","tool_result","tool_use_id",call.id(),"content",value,"is_error",receipt.error()));
                case GOOGLE -> {
                    var fn=obj("name",PREFIX+call.name(),"response",obj(receipt.error()?"error":"output",value.isBlank()?"":value));
                    if(googleIds())fn.put("id",sdkId(batch,call));
                    list.put(obj("functionResponse",fn));
                }
            }
        }
        return switch(protocol){
            case CLAUDE -> one(obj("role","user","content",list));
            case GOOGLE -> one(obj("role","user","parts",list));
            default -> list;
        };
    }

    // Fingerprint only. Keep no second copy of assistant messages, reasoning or signatures.
    private static String digest(JSONArray rows)throws Exception{
        var out=new StringBuilder();canonical(rows,out);return Protocol.hash(out.toString());
    }
    private static void canonical(Object value,StringBuilder out)throws Exception{
        if(value instanceof JSONObject object){
            var keys=new TreeSet<String>();object.keys().forEachRemaining(keys::add);
            out.append('{');
            for(var key:keys){canonical(key,out);out.append(':');canonical(object.get(key),out);out.append(',');}
            out.append('}');
        }else if(value instanceof JSONArray array){
            out.append('[');
            for(int i=0;i<array.length();i++){canonical(array.get(i),out);out.append(',');}
            out.append(']');
        }else if(value instanceof String text){
            check(UTF_8.newEncoder().canEncode(text));out.append(JSONObject.quote(text));
        }else out.append(value);
    }
}
