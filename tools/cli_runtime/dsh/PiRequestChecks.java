package dev.vklab.lab;

import java.io.IOException;
import java.util.*;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Synthetic MCP read, based on captured 0.4.0-rc.2 pi-ai requests. No accounts or sockets. */
public final class PiRequestChecks {
    static final String TOOL="mcp__vf__read", ID="call_01", SDK_ID=TOOL+"_123_1";
    static final String SYSTEM="Use only the authorized VicoFun tools.\n\n### MCP server: vf\n\n"+
        "Use the authorized editor task only. Verify results before continuing.";
    static final JSONObject SCHEMA=obj("type","object","properties",obj("path",obj("type","string")),
        "required",new JSONArray().put("path"),"additionalProperties",false);
    static final String DESC="read an authorized test", PROMPT="synthetic-only", RESULT="VF_SYNTHETIC_RECEIPT";
    static final List<AgentDriver.Definition> MENU=List.of(new AgentDriver.Definition("read",DESC,SCHEMA.toString(),1));
    static final JSONObject ARGS=obj("path","fixture");
    static int count;
    interface Attempt {void run()throws Exception;}
    static void reject(Attempt attempt)throws Exception{
        count++;
        try{attempt.run();throw new AssertionError("accepted case "+count);}
        catch(IOException refused){if(!refused.getMessage().equals("DSH_REQUEST_REJECTED"))throw refused;}
    }
    static byte[] bytes(String value){return value.getBytes(UTF_8);}
    static JSONArray array(Object... values){return new JSONArray(Arrays.asList(values));}
    static JSONObject text(String value){return obj("type","text","text",value);}
    static JSONObject definition(String key){return obj("name",TOOL,"description",DESC,key,SCHEMA);}
    record Case(String protocol,String model,String field,int initial,String id,JSONArray metadata,JSONObject body){
        DshPiRequest fresh(){return new DshPiRequest(protocol,model,MENU);}
        DshPiRequest afterTool(String first,String effort)throws Exception{
            var check=fresh();
            check.request(bytes(first),PROMPT,effort,4096,Map.of());
            var ids=new HashMap<String,String>();
            var reply=new DshWire.Reply("",List.of(new DshWire.Call(id,"read",ARGS)),8,0,5);
            check.record(reply,metadata,ids);
            ids.put(id,SDK_ID); // Filled at MCP dispatch, after validating the model's raw response.
            return check;
        }
        void run(String effort)throws Exception{
            var rows=body.getJSONArray(field);
            var start=new JSONArray();
            for(int i=0;i<initial;i++)start.put(rows.get(i));
            String first=new JSONObject(body.toString()).put(field,start).toString(),next=body.toString();
            var receipts=Map.of(id,new AgentDriver.Result(RESULT,false));
            afterTool(first,effort).request(bytes(next),PROMPT,effort,4096,receipts);count++;
            reject(()->fresh().request(bytes(first),PROMPT,effort,4095,Map.of()));
            reject(()->fresh().request(bytes(first),PROMPT,effort.equals("")?"high":"",4096,Map.of()));
            for(String token:List.of("authorized editor",PROMPT,TOOL,DESC,"additionalProperties")){
                String modified=first.replace(token,"private");
                reject(()->fresh().request(bytes(modified),PROMPT,effort,4096,Map.of()));
            }
            if(body.has("model"))reject(()->fresh().request(bytes(first.replace(model,"another-model")),PROMPT,effort,4096,Map.of()));
            for(String extra:List.of("\"plugin_inventory\":[\"private\"]","\"session_log\":true","\"tools\":[]"))
                reject(()->fresh().request(bytes("{"+extra+","+first.substring(1)),PROMPT,effort,4096,Map.of()));
            for(String token:List.of("fixture",RESULT,id.startsWith("@")?SDK_ID:ID)){
                reject(()->afterTool(first,effort).request(bytes(next.replace(token,"private")),PROMPT,effort,4096,receipts));
            }
            reject(()->afterTool(first,effort).request(bytes(next),PROMPT,effort,4096,Map.of()));
            reject(()->afterTool(first,effort).request(bytes(next),PROMPT,effort,4096,Map.of(id,new AgentDriver.Result(RESULT,true))));
            String proof=protocol.equals("google-generative-ai")?"ZXhhbXBsZQ==":"stream thought";
            if(next.contains(proof))reject(()->afterTool(first,effort).request(bytes(next.replace(proof,"private")),PROMPT,effort,4096,receipts));
        }
    }
    static List<Case> fixtures(String effort)throws Exception{
        boolean off=effort.equals("off");
        var user=obj("role","user","content",array(text(PROMPT)));
        var system=obj("role","system","content",SYSTEM);
        var chatCall=obj("id",ID,"type","function","function",obj("name",TOOL,"arguments",ARGS.toString()));
        var chatSource=obj("content","trace","reasoning_content","stream thought");
        var chat=obj("model","glm-4.7-flash","stream",true,"stream_options",obj("include_usage",true),"max_tokens",4096,
            "tools",array(obj("type","function","function",definition("parameters"))),
            "messages",array(system,user,new JSONObject(chatSource.toString()).put("role","assistant").put("tool_calls",array(chatCall)),
                obj("role","tool","content",RESULT,"tool_call_id",ID)));
        var item=obj("type","function_call","status","completed","id","fc_tool","call_id",ID,"name",TOOL,"arguments",ARGS.toString());
        var responses=obj("model","gpt-5.4","stream",true,"store",false,"max_output_tokens",4096,
            "tools",array(definition("parameters").put("type","function")),
            "input",array(obj("role",effort.isEmpty()?"system":"developer","content",SYSTEM),
                obj("role","user","content",array(obj("type","input_text","text",PROMPT))),item,
                obj("type","function_call_output","call_id",ID,"output",RESULT)));
        var blocks=array(obj("type","tool_use","id",ID,"name",TOOL,"input",ARGS));
        var claude=obj("model","claude-sonnet-4-6","stream",true,"max_tokens",4096,"system",array(text(SYSTEM)),
            "tools",array(definition("input_schema").put("eager_input_streaming",true)),
            "messages",array(user,obj("role","assistant","content",blocks),
                obj("role","user","content",array(obj("type","tool_result","tool_use_id",ID,"content",RESULT,"is_error",false)))));
        var fn=obj("functionCall",obj("name",TOOL,"args",ARGS),"thoughtSignature","ZXhhbXBsZQ==");
        var raw=array(obj("text","thought","thought",true),obj("text","2","thought",true),obj("text","step"),fn);
        var call=new JSONObject(fn.toString());call.getJSONObject("functionCall").put("id",SDK_ID);
        var config=obj("maxOutputTokens",4096);
        var google=obj("generationConfig",config,"systemInstruction",obj("role","user","parts",array(obj("text",SYSTEM))),
            "tools",array(obj("functionDeclarations",array(definition("parametersJsonSchema")))),
            "contents",array(obj("role","user","parts",array(obj("text",PROMPT))),
                obj("role","model","parts",array(obj("text","thought2","thought",true),obj("text","step"),call)),
                obj("role","user","parts",array(obj("functionResponse",obj("name",TOOL,"id",SDK_ID,"response",obj("output",RESULT)))))));
        if(off){
            for(var b:List.of(chat,claude))b.put("thinking",obj("type","disabled"));
            responses.put("reasoning",obj("effort","none"));config.put("thinkingConfig",obj("thinkingBudget",0));
        }else if(!effort.isEmpty()){
            chat.put("thinking",obj("type","enabled","clear_thinking",false)).put("reasoning_effort",effort);
            responses.put("reasoning",obj("effort",effort,"summary","auto")).put("include",array("reasoning.encrypted_content"));
            claude.put("thinking",obj("type","adaptive","display","summarized")).put("output_config",obj("effort",effort));
            config.put("thinkingConfig",obj("includeThoughts",true,"thinkingLevel",effort.toUpperCase(Locale.ROOT)));
        }
        return List.of(
            new Case("openai-completions",chat.getString("model"),"messages",2,ID,array(chatSource),chat),
            new Case("openai-responses",responses.getString("model"),"input",2,ID+"|fc_tool",array(item),responses),
            new Case("anthropic-messages",claude.getString("model"),"messages",1,ID,blocks,claude),
            new Case("google-generative-ai","gemini-3.1-flash-lite","contents",1,"@gemini-1",raw,google));
    }
    static void claudeMenu()throws Exception{
        var c=fixtures("").get(2);
        var body=c.body();
        body.put("messages",array(body.getJSONArray("messages").get(0)));
        var nested=obj("type","object","dependentRequired",obj("from",array("to")));
        var schema=obj("type","object","properties",obj("edit",nested),"additionalProperties",false,
            "dependentRequired",obj("range",array("edit")),"$defs",obj("arg",obj("type","integer")));
        var menu=List.of(new AgentDriver.Definition("read",DESC,schema.toString(),1));
        var projected=new JSONObject(schema.toString()).put("required",new JSONArray());
        projected.remove("dependentRequired");
        var tool=body.getJSONArray("tools").getJSONObject(0);
        tool.put("input_schema",projected);
        new DshPiRequest(c.protocol(),c.model(),menu).request(bytes(body.toString()),PROMPT,"",4096,Map.of());count++;
        for(var bad:List.of(schema,new JSONObject(projected.toString()).put("properties",obj("edit",obj("type","object"))),
                new JSONObject(projected.toString()).put("$defs",obj()),new JSONObject(projected.toString()).put("additionalProperties",true))){
            tool.put("input_schema",bad);
            reject(()->new DshPiRequest(c.protocol(),c.model(),menu).request(bytes(body.toString()),PROMPT,"",4096,Map.of()));
        }
    }
    static void googleMenu()throws Exception{
        var c=fixtures("").get(3);
        var body=c.body();
        body.put("contents",array(body.getJSONArray("contents").get(0)));
        var literal=obj("const",5);
        var schema=obj("type","object","properties",obj("target",obj("type","string"),"const",obj("type","integer")),
            "default",literal,"allOf",array(obj("if",obj("properties",obj("target",obj("const","code"))),
                "then",obj("properties",obj("const",obj("const",5))))));
        var menu=List.of(new AgentDriver.Definition("read",DESC,schema.toString(),1));
        var projected=new JSONObject(schema.toString());
        projected.put("allOf",array(obj("if",obj("properties",obj("target",obj("enum",array("code")))),
            "then",obj("properties",obj("const",obj("enum",array(5)))))));
        var tool=body.getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations").getJSONObject(0);
        tool.put("parametersJsonSchema",projected);
        new DshPiRequest(c.protocol(),c.model(),menu).request(bytes(body.toString()),PROMPT,"",4096,Map.of());count++;
        for(var bad:List.of(schema,new JSONObject(projected.toString()).put("default",obj("enum",array(5))),
                new JSONObject(projected.toString()).put("allOf",new JSONArray()))){
            tool.put("parametersJsonSchema",bad);
            reject(()->new DshPiRequest(c.protocol(),c.model(),menu).request(bytes(body.toString()),PROMPT,"",4096,Map.of()));
        }
    }
    public static void main(String[] args)throws Exception{
        claudeMenu();googleMenu();
        for(String effort:List.of("","off","high"))for(var c:fixtures(effort))c.run(effort);
        for(String effort:List.of("low","medium","xhigh","max","minimal")){
            var list=fixtures(effort);
            if(!effort.equals("minimal"))list.get(2).run(effort);
            if(!effort.equals("max"))list.get(3).run(effort);
        }
        System.out.println("pi-ai request checks "+count);
    }
}
