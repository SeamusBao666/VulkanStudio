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
    private final Set<String> used=new HashSet<>(),messages=new HashSet<>();
    private final List<JSONArray> history=new ArrayList<>();
    private enum Phase { REQUEST,REPLY,STOP }
    private Phase phase=Phase.REQUEST;
    private void begin(Phase expected)throws IOException{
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
    synchronized void request(byte[] raw,String prompt,String effort,int maxTokens,
                              Map<String,AgentDriver.Result> receipts)throws IOException{
        begin(Phase.REQUEST);
        try{
            check(raw.length<=Math.min(ModelProvider.requestBudget(),Protocol.LIMIT));
            var body=ApiReply.strict(UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString());
            check(!model.isBlank()&&model.equals(body.opt("model")));
            boolean off="off".equals(effort);
            check(Set.of("off","low","high","max").contains(effort)&&maxTokens>0);
            check(body.length()==(off?7:8)&&Boolean.TRUE.equals(body.opt("stream"))&&
                BigDecimal.valueOf(maxTokens).equals(body.opt("max_tokens"))&&SYSTEM.equals(body.opt("system"))&&
                Protocol.same(obj("type",off?"disabled":"enabled"),body.opt("thinking"))&&
                (off||Protocol.same(obj("effort",effort),body.opt("output_config"))));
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
            var rows=body.getJSONArray("messages");
            check(remaining.isEmpty()&&rows.length()==1+history.size()*2&&receipts.keySet().equals(used));
            check(Protocol.same(rows.get(0),obj("role","user","content",one(text(prompt)))));
            for(int i=0;i<history.size();i++){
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
            phase=Phase.REPLY;
        }catch(Exception e){throw new IOException("DSH_REQUEST_REJECTED");}
    }

    synchronized Reply reply(byte[] sse)throws IOException{
        begin(Phase.REPLY);
        try{
            check(sse.length<=Math.min(8*1024*1024,ModelProvider.requestBudget()));
            var reader=new BufferedReader(new InputStreamReader(new ByteArrayInputStream(sse),UTF_8.newDecoder()));
            var stream=new Stream();
            String event=null;
            var data=new StringBuilder();
            for(String line;(line=reader.readLine())!=null;){
                if(line.isEmpty()){
                    if(data.length()>0){
                        var frame=McpServer.parse(data.toString().getBytes(UTF_8));
                        check(frame!=null&&!frame.has("error")&&(event==null||event.equals(frame.opt("type"))));
                        stream.accept(frame);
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
            if(!stream.calls.isEmpty()){
                history.add(stream.parts);
                phase=Phase.REQUEST;
            }
            return new Reply(stream.text.toString(),List.copyOf(stream.calls),stream.input+stream.cache+stream.created,
                stream.cache,stream.output);
        }catch(ModelMismatch mismatch){throw mismatch;}
        catch(Exception e){throw new IOException("DSH_RESPONSE_REJECTED");}
    }

    private static long count(JSONObject o,String key,long fallback)throws IOException{
        if(!o.has(key))return fallback;
        if(o.opt(key) instanceof Long n&&n>=0&&n<=9_007_199_254_740_991L)return n;
        throw new IOException("DSH_USAGE");
    }

    private final class Stream{
        final List<Call> calls=new ArrayList<>();
        final StringBuilder text=new StringBuilder(),value=new StringBuilder(),signature=new StringBuilder();
        final JSONArray parts=new JSONArray();
        boolean started,settled,ended,signed;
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
                String key=string(m,"id");
                check(!key.isBlank()&&key.length()<=512&&messages.add(key)&&"assistant".equals(m.opt("role"))&&
                    "message".equals(m.opt("type"))&&m.getJSONArray("content").length()==0&&m.isNull("stop_reason"));
                usage(m.getJSONObject("usage"));
                started=true;return;
            }
            check(started&&!frame.has("message"));
            if(type.equals("ping")){check(frame.length()==1);return;}
            if(type.equals("message_stop")){
                check(settled&&input>=0&&output>=0&&!frame.has("delta"));
                ended=true;return;
            }
            check(!settled);
            if(type.equals("message_delta")){
                var d=frame.getJSONObject("delta");
                check(block==null&&!d.has("model")&&(!calls.isEmpty()||!text.toString().isBlank()));
                check((calls.isEmpty()?"end_turn":"tool_use").equals(d.opt("stop_reason")));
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
                            id=string(start,"id");name=string(start,"name");
                            check(!id.isBlank()&&id.length()<=256&&used.add(id)&&tools.containsKey(name));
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
                        var args=value.length()==0?initial:McpServer.parse(value.toString().getBytes(UTF_8));
                        check(args!=null);
                        calls.add(new Call(id,name.substring(PREFIX.length()),args));
                        parts.put(obj("type",block,"id",id,"name",name,"input",ApiReply.strict(args.toString())));
                    }else if(block.equals("thinking")||value.length()!=0){
                        var part=obj("type",block,block,value.toString());
                        if(signed)part.put("signature",signature.toString());
                        compact(part);parts.put(part);
                        if(block.equals("text"))text.append(value);
                    }
                    block=null;index++;
                }
                default -> check(false);
            }
        }
    }
}
