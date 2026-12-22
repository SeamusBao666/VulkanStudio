package dev.vklab.lab;

import org.json.JSONObject;
import static dev.vklab.lab.StudioAiChecks.check;

/** No OAuth, SSE, API key or network. The adapter emits a native action after streaming. */
final class ProviderChecks implements ModelProvider {
    private Observer events;
    private volatile boolean closed,completed;
    private int step;
    public String modelName(){return "Offline";}
    public String complete(Request request)throws Exception{
        if(request.tools()==null)return "{\"action\":\"answer\",\"message\":\"preview\"}";
        JSONObject tools=new JSONObject(request.tools());
        if(!tools.has("read")||!tools.has("ask_user")||!new JSONObject(request.input()).has("steps"))
            throw new java.io.IOException("missing schema");
        events.beforePost();
        events.stage(Stage.WORKING);
        events.delta("{\"message\":\"offline\",\"action\":\"stop\"}");
        events.usage(10,2,4);
        if(step++==0)return Protocol.obj("action","state").toString();
        completed=new JSONObject(request.input()).getJSONArray("steps").length()==1;
        return Protocol.obj("action","done","message","offline").toString();
    }
    public void close(){closed=true;}
    static void run(StudioAiChecks test,StudioActivity a,StudioOperator.Grant grant)throws Exception{
        var model=new ProviderChecks();
        var history=new AiHistory(a);
        boolean remember=history.enabled();
        history.enabled(false);
        try{
            var chat=new StudioOperator.ChatPlanner[1];
            test.runOnMainSync(()->{
                chat[0]=a.operator.new ChatPlanner(events->{model.events=events;return model;},Selection.AUTO);
                a.operator.begin("离线工具",grant,chat[0],null);
            });
            test.awaitUi(()->!a.operator.active(),"alternate model");
            check(model.completed&&model.closed&&chat[0].stats().contains("输入 20"),"alternate adapter/usage");
            var preview=new StudioAi(events->new ProviderChecks(),new Observer(){});
            check("preview".equals(preview.ask("preview","",null,Selection.AUTO,new org.json.JSONArray()).message()),"preview adapter");
            preview.cancel();
        }finally{history.enabled(remember);}
    }
}
