package dev.vklab.lab;

import android.os.Handler;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.ResponsesTest.*;
import static java.util.concurrent.TimeUnit.SECONDS;

/** JVM-only account. No OAuth, Android keystore, network, or saved project access. */
final class ChatGptAuth {
    long session=1;
    int calls;
    long planSession(){return session;}
    String accessToken(){calls++;return TOKEN;}
}

public final class ChatGptDriverChecks implements AgentDriver.Host,AutoCloseable {
    private static final ModelProvider.Selection CHOICE=new ModelProvider.Selection("trial","high");
    private static final String CATALOG=obj("models",new JSONArray()
        .put(obj("slug","no-tools","visibility","list","supports_tools",false))
        .put(obj("slug","trial","visibility","list","supported_reasoning_efforts",new JSONArray().put("high"),
                 "input_modalities",new JSONArray().put("text").put("image")))).toString();
    private static final String PNG="data:image/png;base64,"+
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=";
    private final ChatGptAuth auth=new ChatGptAuth();
    private final String opaque=UUID.randomUUID().toString();
    private final StringBuilder display=new StringBuilder();
    private final List<String> actions=new ArrayList<>(),finished=new ArrayList<>();
    private String code="int main(){return 0;}";
    private int posts,admissions,reported,updates;
    private ModelProvider.Reason error;
    private final AgentDriver driver;
    private final ChatGptProvider provider=new ChatGptProvider(auth,new ModelProvider.Observer(){
        public void beforePost(){posts++;}
        public void usage(long in,long cached,long out){check(in==42&&cached==3&&out==8);reported++;}
        public void delta(String raw){throw new AssertionError();}
    });
    private final TaskActions task=new TaskActions(new Handler(),(command,reply)->{
        try{
            String action=command.getString("action");
            actions.add(action);
            switch(action){
                case "read" -> reply.json(obj("text",code));
                case "ask_user" -> reply.json(obj("answer","Return 17"));
                case "edit" -> {
                    code=Project.replaceUnique(command.getString("path"),code,
                        command.getString("old"),command.getString("text"));
                    reply.json(obj("changed",true));
                }
                default -> reply.error("unexpected");
            }
        }catch(Exception invalid){reply.error("invalid");}
    });
    private final String fault;
    ChatGptDriverChecks(String fault,AgentDriver.Engine engine){
        this.fault=fault;
        driver=AgentDriver.open(engine);
        check(driver.engine()==engine);
    }
    @Override public void close(){provider.close();driver.close();task.close();}
    @Override public AgentDriver.Actions actions(){return task;}
    @Override public void text(String text){display.append(text);}
    @Override public void tool(String id,String name,AgentDriver.Phase phase){
        if(phase==AgentDriver.Phase.COMPLETED)finished.add(id);
    }
    @Override public AgentDriver.Turn update(){return updates++==0?new AgentDriver.Turn("Ask me before editing.",List.of(PNG)):null;}

    private static JSONObject call(String id,String name,JSONObject args){
        return obj("type","function_call","namespace","studio","name",name,"arguments",args.toString(),
            "id","fc_"+id,"call_id",id,"status","completed");
    }
    private static JSONObject message(String phase,String value){
        return obj("type","message","role","assistant","phase",phase,"status","completed",
            "content",new JSONArray().put(obj("type","output_text","text",value,"annotations",new JSONArray())));
    }
    private static String event(String type,JSONObject data){
        return "data: "+data.put("type",type)+"\n\n";
    }
    private static String output(JSONArray input,String id){
        for(int i=0;i<input.length();i++){
            var item=input.getJSONObject(i);
            if(item.optString("type").equals("function_call_output")&&item.optString("call_id").equals(id))
                return item.getString("output");
        }
        throw new AssertionError();
    }
    @Override public void post(String body,Consumer<String> sink)throws Exception{
        check(!body.contains(TOKEN)&&!body.contains(SECRET));
        var request=new JSONObject(body);
        check(request.keySet().equals(Set.of("model","reasoning","stream","store","tools","input")));
        check(request.getBoolean("stream")&&!request.getBoolean("store")&&request.getString("model").equals("trial"));
        check("high".equals(request.getJSONObject("reasoning").getString("effort")));
        var group=request.getJSONArray("tools").getJSONObject(0);
        check(group.getString("type").equals("namespace")&&group.getString("name").equals("studio"));
        var functions=group.getJSONArray("tools");
        var pending=new java.util.HashMap<String,JSONObject>();
        for(var d:actions().definitions())pending.put(d.name(),new JSONObject(d.inputSchema()));
        for(int i=0;i<functions.length();i++){
            var f=functions.getJSONObject(i);
            String name=f.getString("name");
            check(pending.containsKey(name)&&"function".equals(f.getString("type"))&&!f.getBoolean("strict"));
            check(f.getJSONObject("parameters").similar(pending.remove(name)));
        }
        check(pending.isEmpty());
        var input=request.getJSONArray("input");
        check(input.getJSONObject(0).getString("role").equals("developer")&&input.toString().contains("Original task"));
        check(input.toString().contains(PNG));
        var items=new JSONArray();
        var edit=obj("path","main.cpp","old","return 0;","text","return 17;");
        var read=obj("path","main.cpp");
        switch(posts){
            case 0 -> {
                var stale=call("stale","edit",edit);
                if(fault.equals("namespace"))stale.put("namespace","other");
                if(fault.equals("duplicate"))items.put(stale);
                items.put(stale);
            }
            case 1 -> {
                check(!input.toString().contains("stale")&&input.toString().contains("Ask me before editing."));
                items.put(obj("type","reasoning","id","rs_1","summary",new JSONArray(),"encrypted_content",opaque,
                    "content",new JSONArray().put(obj("type","reasoning_text","text",SECRET))));
                items.put(message("commentary","Checking."));
                items.put(call("question","ask_user",obj("message","Which value?")));
            }
            case 2 -> {
                check(output(input,"question").contains("Return 17")&&input.toString().contains(opaque));
                check(input.toString().contains("commentary")&&input.toString().contains("fc_question"));
                items.put(call("inspect","read",read));
            }
            case 3 -> {
                check(output(input,"inspect").contains("return 0;"));
                items.put(call("replace","edit",edit)).put(call("verify","read",read));
            }
            case 4 -> {
                check(output(input,"replace").contains("changed")&&output(input,"verify").contains("return 17;"));
                items.put(message("final_answer","Checked."));
            }
            default -> throw new AssertionError();
        }
        String stream=event("response.reasoning_text.delta",obj("delta",SECRET))+
            event("response.function_call_arguments.delta",obj("delta",SECRET));
        if(posts==4)stream+="event: response.output_text.delta\ndata: {\"delta\":\"Check\"}\n\n"+
            event("response.output_text.delta",obj("delta","ed."));
        var response=obj("status","completed","output",items,"model","trial","usage",
            obj("input_tokens",42,"input_tokens_details",obj("cached_tokens",3),"output_tokens",8,"total_tokens",50));
        if(fault.equals("other-model"))response.put("model","other");
        if(fault.equals("store"))response.put("store",true);
        stream+=switch(fault){
            case "disconnect" -> event("response.output_item.done",obj("item",items.get(0)));
            case "quota" -> event("response.failed",obj("response",obj("error",
                obj("code","subscription_sharing_usage_limit_exceeded","message",SECRET))));
            case "incomplete" -> event("response.incomplete",obj("response",response));
            case "cancelled" -> event("response.cancelled",obj())+event("response.completed",obj("response",response));
            case "trailing" -> event("response.completed",obj("response",response))+event("response.failed",obj());
            default -> event("response.completed",obj("response",response));
        };
        if(fault.equals("revoked"))auth.session++;
        boolean noPost=Set.of("revoked","budget","changed").contains(fault);
        var post=noPost?null:new Fake("responses",200,fault.equals("cancel")?null:stream);
        try{
            provider.stream(CHOICE,body,data->{
                check(!data.contains(SECRET)&&!data.contains(TOKEN));
                sink.accept(data);
                if(fault.equals("late"))auth.session++;
            },(chars,image)->{
                if(fault.equals("budget"))throw new ModelProvider.Failure("Budget",ModelProvider.Reason.OTHER);
                if(fault.equals("changed"))auth.session++;
                check(image&&chars==body.length()-(posts==0?2:3)*PNG.length());
                admissions++;
            });
        }catch(ModelProvider.Failure e){
            check(!e.getMessage().contains(SECRET)&&!e.getMessage().contains(TOKEN));
            error=e.reason;
            throw e;
        }
        check(post.closed&&post.body.toString("UTF-8").equals(body));
    }
    private String run()throws Exception{
        new Fake("models",200,CATALOG);
        provider.models(false);
        var model=provider.agentSpec(CHOICE,true);
        check(model.provider().equals("CHATGPT")&&model.id().equals("trial")&&model.vision());
        return driver.run(this,model,"Use Studio.","Original task",List.of(PNG,PNG));
    }
    private static void gates()throws Exception{
        var auth=new ChatGptAuth();
        auth.session=-1;
        try(var denied=new ChatGptProvider(auth,new ModelProvider.Observer(){})){
            try{denied.agentSpec(CHOICE,false);throw new AssertionError();}catch(ModelProvider.Failure expected){}
            try{denied.models(false);throw new AssertionError();}catch(ModelProvider.Failure expected){}
            check(auth.calls==0&&requests.isEmpty());
        }
        auth.session=2;
        try(var stale=new ChatGptProvider(auth,new ModelProvider.Observer(){
            public void beforePost(){auth.session++;}
        })){
            new Fake("models",200,CATALOG);
            try{
                stale.models(false);
                stale.complete(new ModelProvider.Request("guide","private",List.of(),CHOICE));
                throw new AssertionError();
            }catch(ModelProvider.Failure expected){}
            check(!stale.sessionActive()&&requests.isEmpty());
        }
        try(var account=new ChatGptProvider(auth,new ModelProvider.Observer(){})){
            new Fake("models",200,CATALOG);
            account.models(false);
            try{account.agentSpec(new ModelProvider.Selection("no-tools",""),false);throw new AssertionError();}
            catch(ModelProvider.Failure expected){}
            // A rejected model never triggers a second directory lookup within this login.
            // The default explicitly lacks tools. Never fall through to the next
            // account model, even when its capabilities are sufficient.
            try{account.agentSpec(ModelProvider.Selection.AUTO,false);throw new AssertionError();}
            catch(ModelProvider.Failure expected){check(requests.isEmpty());}
            check(account.agentSpec(new ModelProvider.Selection("trial",""),false).id().equals("trial")&&requests.isEmpty());
            var content=new JSONArray().put(obj("type","input_text","text","probe"));
            var valid=obj("model","trial","stream",true,"store",false,"input",new JSONArray()
                .put(obj("type","message","role","user","content",content)));
            for(var change:List.of(obj("store",true),obj("stream",false),obj("model","other"),
                    obj("previous_response_id","stale"),obj("tools",new JSONArray().put(obj("type","mcp"))),
                    obj("reasoning",obj("effort","high")),obj("input",new JSONArray().put(
                        obj("type","message","role","user","content",new JSONArray().put(
                            obj("type","input_image","image_url","https://example.invalid/picture.png"))))))){
                var body=new JSONObject(valid.toString());
                for(String key:change.keySet())body.put(key,change.get(key));
                try{
                    account.stream(ModelProvider.Selection.AUTO,body.toString(),s->{throw new AssertionError();},
                        (n,image)->{throw new AssertionError();});
                    throw new AssertionError();
                }catch(ModelProvider.Failure expected){}
            }
            check(requests.isEmpty());
        }
    }
    public static void main(String[] args){
        try{
            intercept();
            gates();
            var engine=args.length==0?AgentDriver.Engine.ADK:AgentDriver.Engine.valueOf(args[0]);
            try(var ok=new ChatGptDriverChecks("",engine)){
                check(ok.run().equals("Checked.")&&ok.display.toString().equals("Checked."));
                check(ok.actions.equals(List.of("ask_user","read","edit","read")));
                check(ok.finished.equals(List.of("question","inspect","replace","verify")));
                check(ok.posts==5&&ok.reported==5&&ok.admissions==5&&ok.auth.calls==7);
                check(ok.code.equals("int main(){return 17;}")&&requests.isEmpty());
            }
            for(String fault:List.of("disconnect","incomplete","quota","duplicate","namespace","revoked","budget","changed","late",
                    "cancelled","trailing","other-model","store")){
                try(var bad=new ChatGptDriverChecks(fault,engine)){
                    try{bad.run();throw new AssertionError();}catch(Exception expected){}
                    check(bad.posts==(Set.of("revoked","budget","changed").contains(fault)?0:1));
                    if(fault.equals("quota"))check(bad.error==ModelProvider.Reason.QUOTA);
                    if(fault.equals("revoked"))check(bad.auth.calls==2);
                    if(Set.of("changed","late","revoked").contains(fault))check(!bad.provider.sessionActive());
                    check(bad.actions.isEmpty()&&bad.updates==0&&bad.display.isEmpty()&&requests.isEmpty());
                }
            }
            try(var blocked=new ChatGptDriverChecks("cancel",engine)){
                var future=new FutureTask<>(blocked::run);
                new Thread(future).start();
                check(waiting.await(8,SECONDS));
                blocked.close();
                try{future.get(5,SECONDS);throw new AssertionError();}catch(ExecutionException expected){}
                check(blocked.actions.isEmpty()&&blocked.posts==1&&requests.isEmpty());
            }
            System.out.println("PASS ChatGPT + "+engine.title+" · synthetic HTTPS · 5 posts · direct ask/read/edit/read · faults and Stop");
        }catch(Throwable failed){
            for(Throwable e=failed;e!=null;e=e.getCause()){
                System.err.println(e.getClass().getName());
                for(var frame:e.getStackTrace())if(frame.getClassName().startsWith("dev.vklab."))
                    System.err.println(frame.getClassName()+"."+frame.getMethodName()+":"+frame.getLineNumber());
            }
            System.exit(1);
        }
    }
}
