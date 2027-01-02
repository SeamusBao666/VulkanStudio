package dev.vklab.lab;

import java.io.IOException;
import java.util.*;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;
import static java.nio.charset.StandardCharsets.UTF_8;

/** JVM-only. Uses the JSON stand-ins from tools/test_agent.py. */
public final class WireChecks {
    static final String MODEL="deepseek-v4-pro", FLASH="deepseek-v4-flash", TOOL="mcp__vf__proof";
    static final String SYSTEM="Use only the authorized VicoFun tools.\n\n### MCP server: vf\n\nUse the authorized editor task only. Verify results before continuing.";
    static final JSONObject SCHEMA=obj("type","object","properties",obj("value",obj("type","integer","enum",new JSONArray().put(7))));
    static final List<AgentDriver.Definition> MENU=List.of(new AgentDriver.Definition("proof","Read.",SCHEMA.toString(),1));
    static final Map<String,AgentDriver.Result> RECEIPT=Map.of("call1",new AgentDriver.Result("checked",false));
    static int checks;
    static void check(boolean ok){if(!ok)throw new AssertionError("check "+checks);checks++;}
    interface Test {void run()throws Exception;}
    static void reject(Test test)throws Exception{
        try{test.run();throw new AssertionError("accepted invalid case "+checks);}
        catch(IOException rejected){check(!rejected.getMessage().contains("private"));}
    }
    static JSONObject msg(String role,JSONObject... blocks){return obj("role",role,"content",new JSONArray(Arrays.asList(blocks)));}
    static JSONObject text(String value){return obj("type","text","text",value);}
    static JSONObject thought(){return obj("type","thinking","thinking","private","signature","signed");}
    static JSONObject call(JSONObject args){return obj("type","tool_use","id","call1","name",TOOL,"input",args);}
    static JSONObject request(boolean again){
        var rows=new JSONArray().put(msg("user",text("test")));
        if(again){
            rows.put(msg("assistant",thought(),call(obj("value",7))));
            rows.put(msg("user",obj("type","tool_result","tool_use_id","call1","is_error",false,"content",new JSONArray().put(text("checked")))));
        }
        return obj("model",MODEL,"stream",true,"max_tokens",1024,"thinking",obj("type","enabled"),
            "output_config",obj("effort","high"),"system",SYSTEM,"messages",rows,
            "tools",new JSONArray().put(obj("name",TOOL,"description","Read.","input_schema",SCHEMA)));
    }
    static void send(DshWire wire,JSONObject body,Map<String,AgentDriver.Result> receipts)throws Exception{
        wire.request(body.toString().getBytes(UTF_8),"test","high",1024,0,receipts);
    }
    static DshWire ready()throws Exception{
        var wire=new DshWire(MODEL,MENU);send(wire,request(false),Map.of());return wire;
    }
    static String event(String type,JSONObject frame){
        return "event: "+type+"\ndata: "+frame.put("type",type)+"\n\n";
    }
    static String block(int i,JSONObject start,JSONObject... deltas){
        String data=event("content_block_start",obj("index",i,"content_block",start));
        for(var d:deltas)data+=event("content_block_delta",obj("index",i,"delta",d));
        return data+event("content_block_stop",obj("index",i));
    }
    static String start(String id){
        return event("message_start",obj("message",obj("type","message","role","assistant","content",new JSONArray(),"id",id,
            "model",MODEL,"usage",obj("input_tokens",11,"cache_read_input_tokens",7,"cache_creation_input_tokens",1))));
    }
    static String end(String reason){
        return event("message_delta",obj("delta",obj("stop_reason",reason),"usage",obj("output_tokens",3)))+event("message_stop",obj());
    }
    static final String THINK=block(0,obj("type","thinking","thinking",""),
        obj("type","thinking_delta","thinking","private"),obj("type","signature_delta","signature","signed"));
    static final String USE=block(1,call(obj()),obj("type","input_json_delta","partial_json","{\"value\":"),
        obj("type","input_json_delta","partial_json","7}"));
    static final String FIRST=start("msg1")+THINK+USE+end("tool_use");
    static final String LAST=start("msg2")+block(0,text("do"),obj("type","text_delta","text","ne"))+end("end_turn");
    static DshWire second()throws Exception{
        var w=ready();w.reply(FIRST.getBytes(UTF_8));return w;
    }
    private static void rejected(boolean request,String label,Test probe)throws Exception{
        try{probe.run();throw new AssertionError("expected "+label);}
        catch(DshWire.Rejected failure){
            check((request?"DSH_REQUEST_REJECTED":"DSH_RESPONSE_REJECTED").equals(failure.getMessage()));
            check(failure.hint.equals("DSH "+label+"，已停止。")&&failure.getCause()==null);
        }
    }
    private static void response(String label,String sse)throws Exception{
        var target=ready();
        rejected(false,label,()->target.reply(sse.getBytes(UTF_8)));
        reject(()->target.reply(FIRST.getBytes(UTF_8)));
    }
    private static void diagnostics()throws Exception{
        rejected(true,"请求格式或模型设置不符",()->send(new DshWire(MODEL,MENU),request(false).put("model","private"),Map.of()));
        rejected(true,"请求工具列表与本次任务不符",()->send(new DshWire(MODEL,MENU),request(false).put("tools",new JSONArray()),Map.of()));
        var altered=new JSONObject(request(true).toString().replace("signed","private signature"));
        rejected(true,"请求历史与本次会话不符",()->send(second(),altered,RECEIPT));
        rejected(true,"工具回执与执行记录不符",()->send(second(),request(true),Map.of("call1",new AgentDriver.Result("private",false))));
        response("响应分片缺失、乱序或格式错误",FIRST.substring(0,FIRST.length()-1));
        response("响应消息编号无效或重复",FIRST.replace("msg1",""));
        response("响应缺少有效的用量信息",FIRST.replace("output_tokens","private"));
        response("工具调用编号无效或重复",FIRST.replace(USE,USE+block(2,call(obj()))));
        response("模型请求了本轮未提供的工具",FIRST.replace(TOOL,"private tool"));
        response("工具参数不完整或格式错误",FIRST.replace(USE,USE.replace("7}","7")));
        response("工具参数不完整或格式错误",FIRST.replace(USE,block(1,call(obj()),
            obj("type","input_json_delta","partial_json","  "))));
        response("模型输出达到长度上限",FIRST.replace(end("tool_use"),end("max_tokens")));
        response("响应结束状态与内容不符",FIRST.replace(end("tool_use"),end("private")));
        try{ready().reply(FIRST.replace(MODEL,FLASH).getBytes(UTF_8));throw new AssertionError();}
        catch(IOException mismatch){check("DSH_MODEL_MISMATCH".equals(mismatch.getMessage()));}
    }
    static DshWire.Rejected failure(DshWire wire,String sse)throws Exception{
        try{wire.reply(sse.getBytes(UTF_8));throw new AssertionError("expected withholding");}
        catch(DshWire.Rejected e){return e;}
    }
    static void recovery()throws Exception{
        String raw=request(false).toString();
        String partial=start("msg1")+THINK+block(1,call(obj()),obj("type","input_json_delta","partial_json","{"))+end("max_tokens");
        String unknown=FIRST.replace(TOOL,"write");
        for(String sse:List.of(partial,unknown)){
            var w=ready();
            var e=failure(w,sse);
            if(e.usage==null)throw new AssertionError(e.hint);
            check(e.usage.calls().isEmpty()&&e.usage.input()==19&&e.usage.output()==3);
            String corrected=w.correction(e,raw);
            var b=ApiReply.strict(corrected);
            check(b.getLong("max_tokens")==1024);
            check(Protocol.same(b.getJSONArray("tools"),ApiReply.strict(raw).getJSONArray("tools")));
            var rows=b.getJSONArray("messages");
            if(sse.equals(partial))check(rows.length()==1&&!corrected.contains("private")&&!corrected.contains("call1"));
            else{
                check(rows.length()==3&&Protocol.same(rows.getJSONObject(1).getJSONArray("content").getJSONObject(0),thought()));
                var refusal=rows.getJSONObject(2).getJSONArray("content").getJSONObject(0);
                check(refusal.getBoolean("is_error")&&"call1".equals(refusal.getString("tool_use_id"))&&
                    refusal.getJSONArray("content").getJSONObject(0).getString("text").contains("Tool unavailable"));
            }
            check(w.correction(e,raw)==null);
            check(w.reply(LAST.getBytes(UTF_8)).text().equals("done"));
        }
        for(String bad:List.of(partial+LAST,partial.replace(end("max_tokens"),""),
                unknown.replace(end("tool_use"),end("end_turn")),unknown.replace("7}","7"),
                partial.replace(end("max_tokens"),end("tool_use")),unknown.replace("call1",""),FIRST.replace(TOOL,"private tool"))){
            var w=ready();var e=failure(w,bad);
            check(e.usage==null&&w.correction(e,raw)==null);
        }
        var bound=ready();var e=failure(bound,partial);
        reject(()->bound.correction(e,raw.replace("test","changed")));
        var w=second();
        String prior=request(true).toString();send(w,request(true),RECEIPT);
        var denied=failure(w,unknown.replace("call1","call2").replace("msg1","msg2"));
        String retry=w.correction(denied,prior);
        check(retry!=null&&retry.contains("checked")&&retry.contains("call2")&&retry.contains("Tool unavailable"));
        var twice=failure(w,unknown.replace("call1","call3").replace("msg1","msg3"));
        check(w.correction(twice,prior)==null);
        var replay=second();send(replay,request(true),RECEIPT);
        var reused=failure(replay,partial.replace("msg1","msg3"));
        check(reused.usage==null&&replay.correction(reused,prior)==null);
        var wrong=ready();var cut=failure(wrong,partial);
        check(wrong.correction(cut,raw)!=null);
        reject(()->wrong.reply(LAST.replace(MODEL,FLASH).getBytes(UTF_8)));
    }
    static void budgets()throws Exception{
        String atLimit="{\"text\":\""+"a".repeat(512000-11)+"\"}";
        check(atLimit.length()==512000&&StudioActionSchema.arguments(atLimit,"write").has("text"));
        reject(()->StudioActionSchema.arguments(atLimit+" ","write"));
        for(int limit:new int[]{0,1024,393216}){
            var w=new DshWire(MODEL,MENU);
            // The SDK already fitted this call to the context. Do not expand it.
            var body=request(false).put("max_tokens",18765);
            var data=w.request(body.toString().getBytes(UTF_8),"test","high",256000,limit,Map.of());
            int expected=limit==1024?1024:18765;
            check(ApiReply.strict(data).getInt("max_tokens")==expected);
            var e=failure(w,FIRST.replace(end("tool_use"),end("max_tokens")));
            check(ApiReply.strict(w.correction(e,data)).getInt("max_tokens")==expected);
        }
        for(Object cap:List.of(0,-1,256001,1.5,"12345")){
            var w=new DshWire(MODEL,MENU);
            reject(()->w.request(request(false).put("max_tokens",cap).toString().getBytes(UTF_8),"test","high",256000,0,Map.of()));
        }
    }
    public static void main(String[] args)throws Exception{
        budgets();
        diagnostics();
        recovery();
        var w=ready();
        var first=w.reply(FIRST.getBytes(UTF_8));
        check(first.text().isEmpty()&&first.calls().size()==1&&first.input()==19&&first.cache()==7&&first.output()==3);
        var c=first.calls().get(0);
        check(c.name().equals("proof")&&c.id().equals("call1")&&Protocol.same(c.args(),obj("value",7L)));
        send(w,request(true),RECEIPT);
        var last=w.reply((": keepalive\n\n"+LAST).replace("\n","\r\n").getBytes(UTF_8));
        check(last.text().equals("done")&&last.calls().isEmpty());
        reject(()->send(w,request(false),Map.of()));
        reject(()->new DshWire(MODEL,MENU).reply(FIRST.getBytes(UTF_8)));
        var outOfOrder=ready();
        reject(()->send(outOfOrder,request(false),Map.of()));
        reject(()->outOfOrder.reply(FIRST.getBytes(UTF_8)));
        var off=request(false).put("thinking",obj("type","disabled"));
        off.remove("output_config");
        var withoutThinking=new DshWire(MODEL,MENU);
        withoutThinking.request(off.toString().getBytes(UTF_8),"test","off",1024,0,Map.of());
        check(withoutThinking.reply(LAST.getBytes(UTF_8)).text().equals("done"));
        var failure=request(true);
        var error=failure.getJSONArray("messages").getJSONObject(2).getJSONArray("content").getJSONObject(0);
        error.put("is_error",true).put("content",new JSONArray().put(text("Error: checked")));
        send(second(),failure,Map.of("call1",new AgentDriver.Result("checked",true)));
        var malformed=FIRST.getBytes(UTF_8);
        malformed[0]=(byte)0xff;
        reject(()->ready().reply(malformed));
        var changed=start("msg1")+THINK+USE+event("message_delta",obj("delta",
            obj("stop_reason","tool_use","model",FLASH),"usage",obj("output_tokens",3)))+event("message_stop",obj());
        var bad=List.of(
            changed,FIRST.replace(MODEL,FLASH), FIRST.replace("\"model\"","\"hidden\""),FIRST.replace("\"model\":","\"model\":\"wrong\",\"model\":"),
            FIRST.replace(THINK,start("again")),FIRST+FIRST,FIRST.substring(0,FIRST.length()-1),FIRST.replace("event: message_start","event: error"),
            FIRST.replace(TOOL,"mcp__vf__wrong"),FIRST.replace(TOOL,"shell"),FIRST.replace("7}","7"),FIRST.replace("7}","7,\\\"value\\\":7}"),
            FIRST.replace("event: content_block_stop","event: ping"), FIRST.replace("tool_use\"","max_tokens\""),FIRST.replace("call1",""),
            FIRST.replace(end("tool_use"),end("end_turn")),FIRST.replace(end("tool_use"),end("max_tokens")),
            FIRST.replace(THINK,THINK+event("ping",obj("model",FLASH))),FIRST.replace(USE,USE+block(2,call(obj()))),
            FIRST.replace("data: ","data: {\"type\":\"error\"}\ndata: "),FIRST.replace("partial_json","unexpected"));
        for(String item:bad){
            check(!item.equals(FIRST));
            var target=ready();reject(()->target.reply(item.getBytes(UTF_8)));
            reject(()->target.reply(FIRST.getBytes(UTF_8)));
        }
        var repeat=second();send(repeat,request(true),RECEIPT);
        reject(()->repeat.reply(FIRST.replace("msg1","msg2").getBytes(UTF_8)));
        var reusedMessage=second();send(reusedMessage,request(true),RECEIPT);
        reject(()->reusedMessage.reply(LAST.replace("msg2","msg1").getBytes(UTF_8)));
        for(String field:List.of("session_log","plugin_inventory","metadata"))
            reject(()->send(new DshWire(MODEL,MENU),request(false).put(field,"private"),Map.of()));
        for(String key:List.of("model","system","max_tokens","output_config","tools","stream"))
            reject(()->send(new DshWire(MODEL,MENU),request(false).put(key,"wrong"),Map.of()));
        for(String value:List.of("test","private","signed","checked","call1",TOOL,"Read.","value"))
            reject(()->send(second(),new JSONObject(request(true).toString().replace(value,"changed")),RECEIPT));
        reject(()->send(second(),request(true),Map.of()));
        reject(()->send(second(),request(true),Map.of("call1",new AgentDriver.Result("checked",true))));
        System.out.println("DSH wire PASS "+checks);
    }
}
