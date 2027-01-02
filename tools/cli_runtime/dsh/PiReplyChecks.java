package dev.vklab.lab;

import java.util.*;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.WireChecks.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Raw provider streams, before SDK normalization. No credentials or network. */
public final class PiReplyChecks {
    private static final String CHAT="openai-completions", RESP="openai-responses",
        GOOGLE="google-generative-ai", CLAUDE="anthropic-messages";
    private static final String DONE="data: [DONE]\n\n";
    private static JSONArray array(JSONObject... items){return new JSONArray(Arrays.asList(items));}
    private static String data(JSONObject frame){return "data: "+frame+"\n\n";}
    private static byte[] bytes(String stream){return stream.getBytes(UTF_8);}
    private static DshPiReply parser(String protocol){return new DshPiReply(protocol,MODEL,MENU);}
    private static void bad(String protocol,String s)throws Exception{reject(()->parser(protocol).reply(bytes(s)));}
    private static String chunk(JSONObject delta,String finish){
        return data(obj("id","chat1","model",MODEL,"object","chat.completion.chunk",
            "choices",array(obj("index",0,"delta",delta,"finish_reason",finish==null?JSONObject.NULL:finish))));
    }
    private static JSONObject fragment(int index,String args){
        return obj("index",index,"function",obj("arguments",args));
    }
    private static JSONObject tool(int index,String args){
        return obj("index",index,"id","call"+index,"type","function","function",obj("name",TOOL,"arguments",args));
    }
    private static String chat(){
        return chunk(obj("role","assistant","reasoning_content","private","tool_calls",array(tool(0,"{\"value\":"))),null)+
            chunk(obj("tool_calls",array(fragment(0,"7}"))),"tool_calls")+
            data(obj("id","chat1","model",MODEL,"choices",array(),"usage",
                obj("prompt_tokens",8,"prompt_tokens_details",obj("cached_tokens",3),"completion_tokens",2)))+DONE;
    }
    private static String gemini(JSONObject... parts){
        return data(obj("responseId","gem1","modelVersion",MODEL,"candidates",
            array(obj("index",0,"content",obj("role","model","parts",array(parts)),"finishReason","STOP")),
            "usageMetadata",obj("promptTokenCount",8,"candidatesTokenCount",2,"thoughtsTokenCount",1,
                "cachedContentTokenCount",3)));
    }
    private static JSONObject gemCall(int n){
        return obj("functionCall",obj("name",TOOL,"args",obj("value",n)),"thoughtSignature","sig");
    }
    private static String response(String kind,String phase,JSONObject... items){
        var r=obj("id","resp1","model",MODEL,"status",phase,"output",array(items));
        if(phase.equals("completed"))r.put("usage",obj("input_tokens",8,"output_tokens",2,
            "input_tokens_details",obj("cached_tokens",3)));
        return event("response."+kind,obj("response",r));
    }
    private static JSONObject item(int n,String phase,String args){
        return obj("type","function_call","id","fc_"+n,"call_id","call"+n,"name",TOOL,
            "status",phase,"arguments",args);
    }
    private static String output(int n,JSONObject item,String action){
        return event("response.output_item."+action,obj("item",item,"output_index",n));
    }
    private static String function(int n,JSONObject done){
        return output(n,item(n,"in_progress",""),"added")+
            event("response.function_call_arguments.delta",obj("output_index",n,"item_id","fc_"+n,"delta",done.getString("arguments")))+
            event("response.function_call_arguments.done",obj("output_index",n,"item_id","fc_"+n,
                "arguments",done.getString("arguments")))+output(n,done,"done");
    }
    private static final String START=response("created","in_progress");
    private static final JSONObject ITEM=item(0,"completed","{\"value\":7}");
    private static final String ACTION=START+function(0,ITEM)+response("completed","completed",ITEM);
    private static final String GEM=gemini(obj("thought",true,"text","private"),gemCall(7));

    private static void general(String protocol,String raw,String expected)throws Exception{
        var guard=parser(protocol);
        var reply=guard.reply(bytes(": comment\r\n\r\n"+raw.replace("\n","\r\n")));
        check(reply.calls().size()==1&&reply.text().isEmpty());
        var call=reply.calls().get(0);
        check(call.id().equals(expected)&&call.name().equals("proof")&&Long.valueOf(7).equals(call.args().get("value")));
        check(protocol.equals(CLAUDE)?reply.input()==19&&reply.cache()==7:reply.input()==8&&reply.cache()==3);
        check(reply.output()==(protocol.equals(CLAUDE)||protocol.equals(GOOGLE)?3:2));
        var parts=guard.metadata();
        check(parts.length()>0&&guard.metadata()==null);
        switch(protocol){
            case CHAT -> check(parts.getJSONObject(0).getString("reasoning_content").equals("private"));
            case GOOGLE -> check(parts.getJSONObject(1).getString("thoughtSignature").equals("sig"));
            case RESP -> check(parts.getJSONObject(0).getString("id").equals("fc_0"));
            case CLAUDE -> check(parts.getJSONObject(0).getString("signature").equals("signed"));
        }
        reject(()->guard.reply(bytes(raw)));
        var broken=parser(protocol);
        reject(()->broken.reply(bytes(raw.replace(MODEL,FLASH))));
        reject(()->broken.reply(bytes(raw)));
        check(broken.metadata()==null);
        for(String s:List.of(raw.replace(MODEL,MODEL+"-alias"),raw.replace("model","hidden"),
            raw.replace(TOOL,"shell"),raw.replace(TOOL,"mcp__vf__unlisted"),raw+raw,raw.substring(0,raw.length()-1),
            raw+"data: {}\n\n",raw.replaceFirst("data: \\{","data: {\"model\":\"conflict\","),
            raw.replaceFirst("data: ","event: error\ndata: "),raw.replaceFirst("data: \\{","data: {\"error\":{},"),
            raw.replaceFirst("data: \\{","data: {\"id\":1,\"id\":2,"))){
            check(!s.equals(raw));bad(protocol,s);
        }
        var malformed=bytes(raw);malformed[malformed.length/2]=(byte)0xff;
        reject(()->parser(protocol).reply(malformed));
        reject(()->new DshPiReply(protocol,MODEL,List.of()).reply(bytes(raw)));
    }
    private static void textOnly(String protocol,String body)throws Exception{
        var p=parser(protocol);
        var result=p.reply(bytes(body));
        check(result.calls().isEmpty()&&result.text().equals("done"));
        reject(()->p.reply(bytes(body)));
    }
    static String sample(ApiVendor vendor,String model,int n,String name,JSONObject args){
        boolean tool=name!=null;
        String raw=switch(vendor){
            case GEMINI -> gemini(tool?obj("functionCall",obj("name",TOOL,"args",args),"thoughtSignature","c2ln"):obj("text","done"));
            case GLM -> chunk(tool?obj("role","assistant","tool_calls",array(tool(0,args.toString()))):
                     obj("role","assistant","content","done"),null)+chunk(obj(),tool?"tool_calls":"stop")+DONE;
            case CLAUDE -> start("msg"+n)+(tool?block(0,obj("type","tool_use","name",TOOL,"id","call0","input",obj()),
                     obj("type","input_json_delta","partial_json",args.toString()))+end("tool_use"):
                     block(0,text(""),obj("type","text_delta","text","done"))+end("end_turn"));
            case OPENAI -> {
                var done=tool?item(0,"completed",args.toString()):obj("type","message","id","msg","role","assistant",
                    "status","completed","content",array(obj("type","output_text","text","done","annotations",array())));
                yield START+(tool?function(0,done):
                    output(0,obj("type","message","id","msg","role","assistant","content",array()),"added")+
                    event("response.output_text.delta",obj("item_id","msg","output_index",0,"content_index",0,"delta","done"))+
                    output(0,done,"done"))+response("completed","completed",done);
            }
            default -> throw new AssertionError();
        };
        return raw.replace(MODEL,model).replace(TOOL,"mcp__vf__"+name).replace("call0","call"+n)
            .replace("fc_0","fc_"+n).replace("resp1","resp"+n).replace("chat1","chat"+n).replace("gem1","gem"+n);
    }
    public static void main(String[] args)throws Exception{
        int before=checks;
        general(CHAT,chat(),"call0");general(RESP,ACTION,"call0|fc_0");
        general(GOOGLE,GEM,"@gemini-1");general(CLAUDE,FIRST,"call1");
        textOnly(CHAT,chunk(obj("content","done"),"stop")+DONE);
        textOnly(CLAUDE,LAST);
        textOnly(GOOGLE,gemini(obj("text","done")));
        var text=obj("type","message","id","msg","role","assistant","status","completed",
            "content",array(obj("type","output_text","text","done")));
        String plain=START+output(0,obj("type","message","id","msg","role","assistant","content",array()),"added")+
            event("response.output_text.delta",obj("item_id","msg","output_index",0,"delta","done"))+
            output(0,text,"done")+response("completed","completed",text);
        textOnly(RESP,plain);
        bad(RESP,plain.replace("\"delta\":\"done\"","\"delta\":\"private\""));
        var two=chunk(obj("tool_calls",array(tool(0,"{\"x\":1}"),tool(1,"{\"x\":2}"))),"tool_calls")+DONE;
        check(parser(CHAT).reply(bytes(two)).calls().size()==2);
        bad(CHAT,two.replace("call1","call0"));
        bad(CHAT,two.replace(":2}",":1}"));
        bad(CHAT,chat().replace("\"finish_reason\":\"tool_calls\"","\"finish_reason\":\"stop\""));
        bad(CHAT,chat().replace(DONE,""));
        bad(CHAT,chat().replace("cached_tokens\":3","cached_tokens\":99"));
        bad(CHAT,chat().replaceFirst(MODEL,FLASH));
        bad(CHAT,chat().replace("7}","7,\\\"value\\\":9}"));
        var reasoning=obj("id","rs_0","type","reasoning","summary",array());
        var encrypted=obj("id","rs_0","type","reasoning","summary",array(),"encrypted_content","opaque");
        var second=item(1,"completed","{\"value\":8}");
        String encryptedEnd=function(1,second)+response("completed","completed",encrypted,second);
        var guard=parser(RESP);
        guard.reply(bytes(START+output(0,reasoning,"added")+output(0,reasoning,"done")+encryptedEnd));
        check("opaque".equals(guard.metadata().getJSONObject(0).getString("encrypted_content")));
        bad(RESP,START+output(0,reasoning,"added")+output(0,encrypted,"done").replace("opaque","wrong")+encryptedEnd);
        String both=START+function(0,ITEM)+function(1,second)+response("completed","completed",ITEM,second);
        check(parser(RESP).reply(bytes(both)).calls().size()==2);
        for(String s:List.of(both.replace("call1","call0"),both.replace("fc_1","fc_0"),
            START+function(0,ITEM)+response("completed","completed",second),
            START+function(0,ITEM)+response("completed","completed",ITEM).replace(MODEL,FLASH),
            START+function(0,ITEM),ACTION.replace("response.completed","response.incomplete"),
            ACTION.replace("function_call_arguments.delta","output_text.delta"),
            ACTION.replaceFirst("call0","other"),ACTION.replaceFirst("fc_0","fc_two"),
            ACTION.replaceFirst("7","6"),ACTION.replace("output_index\":0","output_index\":2")))bad(RESP,s);
        check(parser(GOOGLE).reply(bytes(gemini(gemCall(7),gemCall(8)))).calls().size()==2);
        bad(GOOGLE,gemini(gemCall(7),gemCall(7)));
        var nativeId=gemCall(7);nativeId.getJSONObject("functionCall").put("id","callA");
        check(parser(GOOGLE).reply(bytes(gemini(nativeId))).calls().get(0).id().equals("callA"));
        bad(GOOGLE,GEM.replace("STOP","MAX_TOKENS"));
        bad(GOOGLE,GEM.replace("functionCall","functionResponse"));
        bad(GOOGLE,GEM.replace("\"index\":0","\"index\":1"));
        bad(GOOGLE,GEM.replace(",\"finishReason\":\"STOP\"","").replace("\"finishReason\":\"STOP\",",""));
        bad(CLAUDE,FIRST.replace("input_json_delta","text_delta"));
        bad(CLAUDE,FIRST.replace("\"tool_use\"","\"end_turn\""));
        bad(CLAUDE,FIRST.replace("content_block_stop","ping"));
        bad(CLAUDE,FIRST.replace("message_stop","message_delta"));
        System.out.println("DSH pi reply PASS "+(checks-before));
    }
}
