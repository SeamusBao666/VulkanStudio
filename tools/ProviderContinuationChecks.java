package dev.vklab.lab;

import java.util.List;
import java.util.ArrayList;
import java.util.function.Consumer;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.ModelProvider.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** JVM-only mocks for Claude Messages and Gemini streamGenerateContent. */
final class ProviderContinuationChecks extends ProviderContract implements AgentDriver.Host, AgentDriver.Actions {
    private static final String SIGNATURE="signed-block";
    private final Selection selection;
    private final ApiProvider provider;
    private final List<Mock> posts=new ArrayList<>();
    private final StringBuilder visible=new StringBuilder();
    private int calls,failed;

    private static void check(boolean condition){if(!condition)throw new AssertionError();}
    private static String event(JSONObject row){return "data: "+row+"\n\n";}
    private static String block(int i,JSONObject value,JSONObject... deltas){
        var s=new StringBuilder(event(obj("type","content_block_start","index",i,"content_block",value)));
        for(var d:deltas)s.append(event(obj("type","content_block_delta","index",i,"delta",d)));
        return s+event(obj("type","content_block_stop","index",i));
    }
    private static String claude(){
        return event(obj("type","message_start","message",obj("id","test","type","message","role","assistant",
            "model",ApiVendor.CLAUDE.ids.get(0),"usage",obj("input_tokens",9),"content",new JSONArray())))+
            block(0,obj("type","thinking","thinking","","signature",""),
                obj("type","thinking_delta","thinking","internal"),obj("type","signature_delta","signature",SIGNATURE))+
            block(1,obj("type","redacted_thinking","data","opaque"))+
            block(2,obj("type","thinking","thinking","","signature",""),obj("type","signature_delta","signature","signed-empty"))+
            block(3,obj("type","tool_use","id","first","name","read","input",obj()),
                obj("type","input_json_delta","partial_json",obj("path","main.cpp").toString()))+
            block(4,obj("type","tool_use","id","second","name","read","input",obj()),
                obj("type","input_json_delta","partial_json",obj("path","missing.cpp").toString()))+
            event(obj("type","message_delta","delta",obj("stop_reason","tool_use"),"usage",obj("output_tokens",9)))+
            event(obj("type","message_stop"));
    }
    private static String gemini(){
        var parts=new JSONArray().put(obj("thought",true,"text","internal"))
            .put(obj("functionCall",obj("name","read","id","first","args",obj("path","main.cpp")),"thoughtSignature",SIGNATURE))
            .put(obj("functionCall",obj("name","read","args",obj("path","missing.cpp"))));
        return event(obj("candidates",new JSONArray().put(obj("content",obj("role","model","parts",parts)))))+
            event(obj("candidates",new JSONArray().put(obj("finishReason","STOP"))));
    }

    ProviderContinuationChecks(ApiVendor v,String first)throws Exception{
        var done=wire(v,"Checked",false);
        selection=new Selection(v.ids.get(0),"");
        provider=new ApiProvider(v,new Observer(){},url->{
            check(posts.size()<2&&url.toString().equals(v.url(selection.slug())));
            var mock=new Mock(url,posts.isEmpty()?first:done,false);
            posts.add(mock);return mock;
        });
    }
    public AgentDriver.Actions actions(){return this;}
    public List<AgentDriver.Definition> definitions(){return StudioActionSchema.builtIn();}
    public AgentDriver.Result call(String name,String args){
        check("read".equals(name));
        calls++;
        return args.contains("missing.cpp")?new AgentDriver.Result("missing",true):new AgentDriver.Result("present",false);
    }
    public void post(String body,Consumer<String> event)throws Exception{provider.stream(selection,body,event);}
    public void tool(String id,String name,AgentDriver.Phase phase){if(phase==AgentDriver.Phase.FAILED)failed++;}
    public AgentDriver.Turn update(){return null;}
    public void text(String delta){visible.append(delta);}

    private void run(AgentDriver.Engine engine,boolean accept)throws Exception{
        try(provider;var driver=AgentDriver.open(engine)){
            var model=provider.agentSpec(selection,false);
            try{
                check("Checked".equals(driver.run(this,model,"Use Studio.","Read both files.",List.of())));
                check(accept);
            }catch(Exception rejected){
                if(accept)throw rejected;
                check(posts.size()==1&&calls==0&&visible.length()==0);
                return;
            }
            check(calls==2&&failed==1&&posts.size()==2&&"Checked".contentEquals(visible));
            var body=new JSONObject(posts.get(1).sent.toString(UTF_8));
            if(model.provider().equals("CLAUDE")){
                check("2026-10-21".equals(posts.get(1).getRequestProperty("anthropic-version")));
                var turns=body.getJSONArray("messages");
                var parts=turns.getJSONObject(1).getJSONArray("content");
                check(parts.length()==5&&parts.getJSONObject(0).getString("signature").equals(SIGNATURE));
                check(parts.getJSONObject(0).getString("thinking").equals("internal"));
                check(parts.getJSONObject(1).getString("data").equals("opaque"));
                check(parts.getJSONObject(2).getString("thinking").isEmpty()&&parts.getJSONObject(2).getString("signature").equals("signed-empty"));
                var results=turns.getJSONObject(2).getJSONArray("content");
                for(int i=0;i<2;i++){
                    check(results.getJSONObject(i).getString("tool_use_id").equals(parts.getJSONObject(i+3).getString("id")));
                    check(results.getJSONObject(i).optBoolean("is_error")== (i==1));
                }
            }else{
                var turns=body.getJSONArray("contents");
                var parts=turns.getJSONObject(1).getJSONArray("parts");
                check(parts.length()==2&&parts.getJSONObject(0).getString("thoughtSignature").equals(SIGNATURE));
                check(!parts.getJSONObject(1).has("thoughtSignature")&&!turns.toString().contains("internal"));
                var results=turns.getJSONObject(2).getJSONArray("parts");
                check(results.getJSONObject(0).getJSONObject("functionResponse").getString("id").equals("first"));
                var error=results.getJSONObject(1).getJSONObject("functionResponse");
                check(!error.has("id")&&error.getJSONObject("response").getBoolean("isError"));
            }
        }
    }
    public static void main(String[] args)throws Exception{
        var engine=AgentDriver.Engine.valueOf(args[0]);
        for(var v:List.of(ApiVendor.CLAUDE,ApiVendor.GEMINI)){
            v.configure(KEY+v.name());
            try{
                String good=v==ApiVendor.CLAUDE?claude():gemini();
                new ProviderContinuationChecks(v,good).run(engine,true);
                for(String bad:List.of(good.replace(SIGNATURE,""),good.substring(0,good.lastIndexOf("data:")),
                    v==ApiVendor.GEMINI?good.replace("\"args\":","\"partialArgs\":"):good.replace("\"second\"","\"first\"")))
                    new ProviderContinuationChecks(v,bad).run(engine,false);
                System.out.println("PASS "+engine+" "+v+" signed parallel tools, error, missing signature, malformed calls, disconnect");
            }finally{v.configure(null);}
        }
    }
}
