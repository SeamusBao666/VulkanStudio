package dev.vklab.lab;

import android.os.Bundle;
import org.json.JSONArray;
import org.json.JSONObject;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioAiChecks.check;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Offline SIWC response bodies only. The signed CLI must dispatch the child and deliver its answer. */
final class ModeChild {
    private static final String MODEL="gpt-6.3-astra",GROUP="collaboration";
    private static final String SPAWN="qa_mode_spawn",WAIT="qa_mode_wait";
    // Never include the answer in the assignment, or the parent's spawn history could pass the test.
    private static final String TASK="QA_MODE_CHILD_REQUEST",ANSWER="QA_MODE_CHILD_FINISHED";
    private static final String READ="qa_child_read";
    static final String SCRIPT="text(await tools.exec_command({cmd:'/system/bin/cat src/readback.h',shell:'/system/bin/sh',login:false}));";
    private final String nonce;
    private String result;
    private boolean readback,clean,received,original;
    ModeChild(String nonce){this.nonce=nonce;result=ANSWER;}
    private int posts,children;
    private boolean offered,spawned,waiting,waited,returned,finished;

    private static void require(boolean valid,String reason){
        if(!valid)throw new IllegalStateException(reason);
    }
    private static JSONObject declaration(JSONObject body,String name)throws Exception{
        var tools=body.getJSONArray("tools");
        for(int i=0;i<tools.length();i++){
            var group=tools.getJSONObject(i);
            if(!"namespace".equals(group.opt("type"))||!GROUP.equals(group.opt("name")))continue;
            var functions=group.getJSONArray("tools");
            for(int j=0;j<functions.length();j++){
                var fn=functions.getJSONObject(j);
                if("function".equals(fn.opt("type"))&&name.equals(fn.opt("name")))
                    return fn.getJSONObject("parameters").getJSONObject("properties");
            }
        }
        throw new IllegalStateException("Missing native collaboration function");
    }
    private static JSONObject call(String name,String id,JSONObject args){
        return obj("type","function_call","namespace",GROUP,"name",name,"call_id",id,
            "arguments",args.toString(),"id","fc_"+id,"status","completed");
    }
    private static JSONObject message(String id,String text){
        return obj("type","message","role","assistant","id",id,"status","completed","phase","final_answer",
            "content",new JSONArray().put(obj("type","output_text","text",text)));
    }
    private static String frame(JSONObject event){
        return "event: "+event.optString("type")+"\r\ndata: "+event+"\r\n\r\n";
    }
    private byte[] reply(JSONObject item){
        String id="resp_mode_child_"+posts;
        var response=obj("id",id,"object","response","model",MODEL,"output",new JSONArray().put(item),
            "status","completed","store",false,"usage",obj("input_tokens",42,"output_tokens",8,"total_tokens",50));
        return (frame(obj("type","response.created","response",obj("id",id)))+
            frame(obj("type","response.output_item.done","output_index",0,"item",item))+
            frame(obj("type","response.completed","response",response))).getBytes(UTF_8);
    }

    synchronized byte[] respond(String request)throws Exception{
        var body=new JSONObject(request);
        require(++posts<=8&&!finished&&MODEL.equals(body.opt("model"))&&Boolean.TRUE.equals(body.opt("stream"))&&
            Boolean.FALSE.equals(body.opt("store")),"unexpected collaboration request");
        var input=body.getJSONArray("input");
        boolean assignment=false,answer=false,waitReceipt=false;
        String spawnReceipt=null,output=null;
        boolean sent=false;
        for(int i=0;i<input.length();i++){
            var item=input.getJSONObject(i);
            if(!READ.equals(item.opt("call_id")))continue;
            switch(item.optString("type")){
                case "custom_tool_call" -> {
                    require(!sent&&"exec".equals(item.opt("name"))&&SCRIPT.equals(item.opt("input")),"child command changed");
                    sent=true;
                }
                case "custom_tool_call_output" -> {
                    require(output==null,"duplicate child read");
                    output=item.getString("output");
                }
                default -> throw new IllegalStateException("wrong child receipt");
            }
        }
        for(int i=0;i<input.length();i++){
            var item=input.getJSONObject(i);
            if(("message".equals(item.opt("type"))||"agent_message".equals(item.opt("type")))&&!"assistant".equals(item.opt("role"))){
                String text=item.optString("content","");
                assignment|=text.contains(TASK);
                answer|=text.contains(result);
            }
            if(!"function_call_output".equals(item.opt("type")))continue;
            if(SPAWN.equals(item.opt("call_id"))){
                require(spawnReceipt==null,"duplicate spawn receipt");
                spawnReceipt=item.optString("output","");
            }else if(WAIT.equals(item.opt("call_id"))){
                require(!waitReceipt,"duplicate wait receipt");
                waitReceipt=true;
                answer|=item.optString("output","").contains(result);
            }
        }
        if(posts==1){
            require((nonce==null||!request.contains(nonce))&&!assignment&&!answer&&spawnReceipt==null&&!waitReceipt,"unexpected prior collaboration");
            var fields=declaration(body,"spawn_agent");
            declaration(body,"wait_agent");
            offered=true;
            require(fields.has("message"),"missing assignment field");
            var args=obj("message",TASK);
            if(fields.has("task_name"))args.put("task_name","vf_probe");
            if(fields.has("fork_turns"))args.put("fork_turns","none");
            if(fields.has("fork_context"))args.put("fork_context",false);
            return reply(call("spawn_agent",SPAWN,args));
        }
        // Parent and child HTTP requests may arrive in either order.
        if(assignment&&spawnReceipt==null&&!waitReceipt){
            require(!answer&&++children<3,"unexpected child request");
            if(nonce==null){
                require(children==1,"duplicate child");
                return reply(message("msg_mode_child",ANSWER));
            }
            if(children==1){
                require(!sent&&output==null&&!request.contains(nonce),"leaked answer");
                clean=true;
                return reply(obj("type","custom_tool_call","namespace","functions","name","exec","id","ct_child",
                    "call_id",READ,"status","completed","input",SCRIPT));
            }
            received=output!=null;
            original=sent;
            require(sent&&output!=null,"no child read receipt");
            var found=java.util.regex.Pattern.compile("VF_READ_[0-9a-f]{32}").matcher(output);
            require(found.find()&&found.group().equals(nonce),"no child source in receipt");
            readback=true;
            result=ANSWER+" "+found.group();
            return reply(message("msg_mode_child",result));
        }
        require(spawnReceipt!=null&&!spawnReceipt.isBlank(),"missing parent spawn receipt");
        spawned=true;
        require(!sent&&output==null,"child execution attributed to parent");
        returned|=answer&&(nonce==null?children==1:readback);
        if(!waiting){
            require(!waitReceipt,"unsolicited wait receipt");
            var fields=declaration(body,"wait_agent");
            var args=obj();
            if(fields.has("timeout_ms"))args.put("timeout_ms",10000);
            if(fields.has("ids")){
                var id=java.util.regex.Pattern.compile("(?i)[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}").matcher(spawnReceipt);
                require(id.find(),"missing spawned agent reference");
                args.put("ids",new JSONArray().put(id.group()));
            }
            waiting=true;
            return reply(call("wait_agent",WAIT,args));
        }
        waited=waitReceipt;
        finished=true;
        return reply(message("msg_mode_parent",waited&&returned?"已核对返回值 31415":"QA_MODE_INCOMPLETE"));
    }

    synchronized void verify(Bundle status){
        status.putInt("childPosts",posts);
        status.putInt("childRequests",children);
        status.putBoolean("childMenu",offered);
        status.putBoolean("childSpawnReceipt",spawned);
        status.putBoolean("childWaitSent",waiting);
        status.putBoolean("childWaitReceipt",waited);
        status.putBoolean("childReturned",returned);
        if(nonce!=null){
            status.putBoolean("childClean",clean);
            status.putBoolean("childReceipt",received);
            status.putBoolean("childScript",original);
            status.putBoolean("childFileReceipt",readback);
        }
        check(offered&&(nonce==null?children==1:children==2&&clean&&readback)&&spawned&&waiting&&waited&&returned&&finished,"incomplete native collaboration");
    }
}
