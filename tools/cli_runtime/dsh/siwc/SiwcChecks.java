package dev.vklab.lab;

import java.io.IOException;
import java.util.*;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.PiRequestChecks.*;

/** One offline, synthetic read. Not a transport, login, tool dispatcher or SDK plugin. */
public final class SiwcChecks {
    private static final String NS="studio";
    private static final IOException STOP=new IOException("stopped before network");
    private static int count;
    private static void check(boolean ok){if(!ok)throw new AssertionError();count++;}
    private static void refused(Attempt attempt,String reason)throws Exception{
        try{attempt.run();throw new AssertionError("expected refusal");}
        catch(IOException e){check(reason.equals(e.getMessage()));}
    }
    // Admission is after the real host shape check and before execute(). No credentials supplied.
    private static void admit(JSONObject body,String model,String effort,boolean expected)throws Exception{
        var selected=new AgentDriver.Model("CHATGPT",model,effort,0,0,false);
        try{
            new ChatGptResponses().stream(null,selected,body.toString(),s->{throw new AssertionError();},
                (n,image)->{check(n>0&&!image);throw STOP;});
            throw new AssertionError("unreachable");
        }catch(ChatGptResponses.Failure denied){check(!expected&&denied.httpStatus==0);}
        catch(IOException e){check(expected&&e==STOP);}
    }
    // Input is the immutable fixture string already accepted by DshPiRequest. Only one read tool.
    private static JSONObject mapped(String accepted){
        var body=new JSONObject(accepted);
        body.remove("max_output_tokens");
        if(body.has("reasoning")){
            body.remove("include");
            body.getJSONObject("reasoning").remove("summary");
        }
        var tools=body.getJSONArray("tools");
        check(tools.length()==1&&TOOL.equals(tools.getJSONObject(0).getString("name")));
        body.put("tools",array(obj("type","namespace","name",NS,"description","Fixture read","tools",tools)));
        var input=body.getJSONArray("input");
        var system=input.getJSONObject(0);
        system.put("type","message").put("role","developer").put("content",
            array(obj("type","input_text","text",system.getString("content"))));
        input.getJSONObject(1).put("type","message");
        if(input.length()==4)input.getJSONObject(2).put("namespace",NS);
        return body;
    }
    private static String event(String name,JSONObject row){
        return "event: "+name+"\ndata: "+row.put("type",name)+"\n\n";
    }
    private static JSONObject item(JSONObject original,boolean map)throws IOException{
        var copy=new JSONObject(original.toString());
        if(map){
            if(!NS.equals(copy.remove("namespace")))throw new IOException("unexpected namespace");
            if(!TOOL.equals(copy.get("name")))throw new IOException("unexpected tool");
        }
        return copy;
    }
    // Pair the three appearances of a function call. The production parser checks IDs, data,
    // response model and terminal event. No regex rewriting of arguments or assistant content.
    private static String events(String model,JSONObject done,boolean map,boolean complete)throws Exception{
        var start=item(done,map).put("arguments","").put("status","in_progress");
        var result=item(done,map);
        String args=done.getString("arguments");
        return event("response.created",obj("response",obj("id","resp_01","model",model,
                "status","in_progress","output",array())))+
            event("response.output_item.added",obj("output_index",0,"item",start))+
            event("response.function_call_arguments.delta",obj("output_index",0,"item_id","fc_tool","delta",args))+
            event("response.function_call_arguments.done",obj("output_index",0,"item_id","fc_tool","arguments",args))+
            event("response.output_item.done",obj("output_index",0,"item",result))+
            (complete?event("response.completed",obj("response",obj("id","resp_01","model",model,
                "status","completed","output",array(item(done,map))))):"");
    }
    private static DshPiReply parser(Case c){return new DshPiReply(c.protocol(),c.model(),MENU);}
    private static void run(String effort)throws Exception{
        var c=fixtures(effort).stream().filter(t->t.protocol().equals("openai-responses")).findFirst().orElseThrow();
        var first=new JSONObject(c.body().toString());
        var rows=first.getJSONArray("input");
        first.put("input",array(rows.get(0),rows.get(1)));
        String raw=first.toString(),next=c.body().toString();
        var guard=c.fresh();
        guard.request(bytes(raw),PROMPT,effort,4096,Map.of());
        admit(first,c.model(),effort,false);
        admit(mapped(raw),c.model(),effort,true);
        admit(mapped(raw).put("max_output_tokens",4096),c.model(),effort,false);
        admit(mapped(raw).put("tools",first.get("tools")),c.model(),effort,false);
        admit(mapped(raw),"different",effort,false);
        refused(()->c.fresh().request(bytes(raw.replace(TOOL,"mcp__vf__other")),PROMPT,effort,4096,Map.of()),
            "DSH_REQUEST_REJECTED");

        var call=rows.getJSONObject(2).put("namespace",NS);
        refused(()->parser(c).reply(bytes(events(c.model(),call,false,true))),"DSH_RESPONSE_REJECTED");
        refused(()->parser(c).reply(bytes(events(c.model(),call,true,false))),"DSH_RESPONSE_REJECTED");
        refused(()->parser(c).reply(bytes(events("different",call,true,true))),"DSH_MODEL_MISMATCH");
        refused(()->events(c.model(),new JSONObject(call.toString()).put("namespace","other"),true,true),
            "unexpected namespace");
        refused(()->events(c.model(),new JSONObject(call.toString()).put("name","other"),true,true),
            "unexpected tool");
        var replyGuard=parser(c);
        var reply=replyGuard.reply(bytes(events(c.model(),call,true,true)));
        check(reply.calls().size()==1);
        var accepted=reply.calls().get(0);
        check(c.id().equals(accepted.id())&&"read".equals(accepted.name())&&Protocol.same(ARGS,accepted.args()));
        guard.record(reply,replyGuard.metadata(),Map.of(accepted.id(),SDK_ID));
        var receipts=Map.of(accepted.id(),new AgentDriver.Result(RESULT,false));
        guard.request(bytes(next),PROMPT,effort,4096,receipts);
        var posted=mapped(next);
        var input=posted.getJSONArray("input");
        check(NS.equals(input.getJSONObject(2).get("namespace")));
        check(ID.equals(input.getJSONObject(3).get("call_id"))&&RESULT.equals(input.getJSONObject(3).get("output")));
        admit(posted,c.model(),effort,true);
        refused(()->c.afterTool(raw,effort).request(bytes(next.replace(RESULT,"forged")),PROMPT,effort,4096,receipts),
            "DSH_REQUEST_REJECTED");
        refused(()->c.afterTool(raw,effort).request(bytes(next.replace(ID,"wrong")),PROMPT,effort,4096,receipts),
            "DSH_REQUEST_REJECTED");
    }
    public static void main(String[] args)throws Exception{
        java.net.URL.setURLStreamHandlerFactory(protocol->{
            if(protocol.equals("https")||protocol.equals("http"))throw new AssertionError("no HTTP");
            return null;
        });
        run("");run("high");
        System.out.println("PASS: "+count+" offline checks, default/high. No OAuth, network, SDK or tool execution.");
    }
}
