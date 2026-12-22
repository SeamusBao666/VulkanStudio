package dev.vklab.lab;

import org.json.JSONObject;
import static dev.vklab.lab.StudioAiChecks.check;

/** No OAuth, SSE, API key or network. The adapter emits a native action after streaming. */
final class ProviderChecks implements ModelProvider {
    private Observer events;
    private volatile boolean closed,completed;
    private int step;
    public java.util.Set<Approval> supportedApprovals(Selection selection){
        return selection==Selection.AUTO?java.util.Set.of(Approval.AUTO):java.util.Set.of();
    }
    public String modelName(){return "Offline";}
    public String complete(Request request)throws Exception{
        if(request.tools()==null&&request.nativeApproval()!=null)throw new AssertionError("preview received approval mode");
        if(request.tools()==null)return "{\"action\":\"answer\",\"message\":\"preview\"}";
        if(request.nativeApproval()!=Approval.AUTO)throw new AssertionError("native approval mapping");
        JSONObject tools=new JSONObject(request.tools());
        if(!tools.has("read")||!tools.has("ask_user")||!new JSONObject(request.input()).has("steps"))
            throw new java.io.IOException("missing schema");
        events.beforePost();
        events.stage(Stage.WORKING);
        events.delta("{\"message\":\"offline\",\"action\":\"stop\"}");
        events.usage(10,2,4);
        var steps=new JSONObject(request.input()).getJSONArray("steps");
        if(step++==0)return Protocol.obj("action","ui_list").toString();
        var result=steps.getJSONObject(steps.length()-1).getJSONObject("result");
        if(step==2){
            var items=result.getJSONArray("controls");
            for(int i=0;i<items.length();i++){
                var button=items.getJSONObject(i);
                if("更多选项".equals(button.optString("label")))
                    return Protocol.obj("action","ui_click","target",button.getString("target")).toString();
            }
            throw new java.io.IOException("missing toolbar");
        }
        completed=steps.length()==2&&result.has("performed");
        return Protocol.obj("action","done","message","offline").toString();
    }
    public void close(){closed=true;}
    static void run(StudioAiChecks test,StudioActivity a,StudioOperator.Grant grant)throws Exception{
        var model=new ProviderChecks();
        check(model.agentRequest("","",null,Selection.AUTO,"{}",Approval.MANUAL).nativeApproval()==null,"unsupported mode");
        check(model.agentRequest("","",null,new Selection("other",""),"{}",Approval.AUTO).nativeApproval()==null,"unsupported model");
        var history=new AiHistory(a);
        boolean remember=history.enabled();
        history.enabled(false);
        try{
            // The previous rollback dialog may still be handing focus back to Studio.
            test.awaitUi(a::hasWindowFocus,"focus after rollback");
            var chat=new StudioOperator.ChatPlanner[1];
            test.runOnMainSync(()->{
                chat[0]=a.operator.new ChatPlanner(events->{model.events=events;return model;},Selection.AUTO,Approval.AUTO);
                a.operator.begin("离线工具",grant,chat[0],null);
            });
            test.awaitUi(()->!a.operator.active(),"alternate model");
            check(model.completed&&model.closed&&chat[0].stats().contains("输入 30"),"alternate adapter/usage, steps="+model.step+", closed="+model.closed+", stats="+chat[0].stats());
            test.press("关于 Vulkan Studio");test.press("关闭");
            var preview=new StudioAi(events->new ProviderChecks(),new Observer(){});
            check("preview".equals(preview.ask("preview","",null,Selection.AUTO,new org.json.JSONArray()).message()),"preview adapter");
            preview.cancel();
        }finally{history.enabled(remember);}
    }
}
