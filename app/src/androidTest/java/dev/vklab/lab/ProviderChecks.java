package dev.vklab.lab;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.function.Consumer;
import org.json.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static dev.vklab.lab.StudioAiChecks.check;

/** Only the network is synthetic. The real executor decides when to post,
 * owns history and dispatches each tool through the actual session. */
final class ProviderChecks implements AgentProvider {
    interface Reply {
        String respond(JSONObject previous,Bitmap frame)throws Exception;
        default void completed(String answer){}
        default void imagePart(Bitmap image){}
        default boolean deviceTools(){return false;}
        default boolean browserOnly(){return false;}
        default boolean simulateDeepSeek(){return false;}
    }
    private final Reply reply;
    private final Observer events;
    private volatile boolean closed;
    ProviderChecks(Reply reply,Observer events){this.reply=reply;this.events=events;}
    public String modelName(){return "Fixture";}
    public boolean sessionActive(){return !closed;}
    public void close(){closed=true;}
    public String complete(Request request){throw new AssertionError("Chat received an Agent request");}
    public AgentDriver.Model agentSpec(Selection choice,boolean image){
        if(reply.simulateDeepSeek())return ApiVendor.DEEPSEEK.agentSpec("deepseek-flash","none");
        return new AgentDriver.Model("OPENAI","fixture","",0,0,true);
    }
    public void stream(Selection choice,String body,Consumer<String> event,Admission admission)throws Exception{
        var request=new JSONObject(body);
        var messages=request.getJSONArray("messages");
        var expected=StudioActionSchema.agentTools(reply.browserOnly(),!reply.deviceTools(),reply.deviceTools(),null);
        var menu=new ToolMenu(expected);
        var advertised=new java.util.TreeSet<String>();
        var tools=request.getJSONArray("tools");
        for(int i=0;i<tools.length();i++){
            var function=tools.getJSONObject(i).getJSONObject("function");
            String name=function.getString("name");
            check(advertised.add(name),"duplicate tool");
            if(menu.group(name)){
                var ops=function.getJSONObject("parameters").getJSONObject("properties").getJSONObject("op").getJSONArray("enum");
                var members=new java.util.TreeSet<String>();
                for(int j=0;j<ops.length();j++)members.add(ops.getString(j));
                var wanted=new java.util.TreeSet<String>();
                for(var d:expected)if(name.equals(menu.route(d.name())))wanted.add(d.name());
                check(members.equals(wanted),"operation coverage "+name);
            }
        }
        check(advertised.size()==menu.definitions.size()&&advertised.stream().allMatch(menu::advertised),"schema coverage");
        if(advertised.contains("browser")&&
                messages.length()<=3&&messages.getJSONObject(0).optString("role").equals("system")){
            String guide=messages.getJSONObject(0).optString("content");
            check(advertised.containsAll(java.util.Set.of("web_search","web_fetch"))&&
                guide.contains("web_search")&&guide.contains("web_fetch")&&guide.contains("target=current")&&
                guide.contains("用户点名"),"web choice and user precedence in system instructions");
        }
        var last=messages.getJSONObject(messages.length()-1);
        Bitmap frame=null;
        JSONArray content=last.optJSONArray("content");
        if(content!=null){
            for(int i=0;i<content.length();i++){
                var part=content.getJSONObject(i);
                if(!part.has("image_url"))continue;
                String url=part.getJSONObject("image_url").getString("url");
                byte[] png=Base64.getDecoder().decode(url.substring(url.indexOf(',')+1));
                frame=BitmapFactory.decodeByteArray(png,0,png.length);
                reply.imagePart(frame);
            }
            if(frame!=null)last=messages.getJSONObject(messages.length()-2);
        }
        JSONObject previous="tool".equals(last.opt("role"))?new JSONObject(last.getString("content")):new JSONObject();
        admission.before(body.length(),frame!=null);
        events.beforePost();
        String action=reply.respond(previous,frame);
        var answer=new JSONObject(action);
        var vendor=reply.simulateDeepSeek()?ApiVendor.DEEPSEEK:ApiVendor.OPENAI;
        String atom=answer.getString("action"),route=menu.route(atom);
        // The fixture emits the final answer as assistant text, never as a workspace operation.
        if(!"done".equals(atom)&&route!=null&&!route.equals(atom))answer.put("action",route).put("op",atom);
        String data=ProviderContract.wire(vendor,answer.toString(),true);
        new ApiReply(vendor,events).forward(new ByteArrayInputStream(data.getBytes(UTF_8)),
            "text/event-stream",()->{if(closed)throw new IOException("Cancelled");},event);
        if("done".equals(answer.opt("action")))reply.completed(answer.optString("message"));
    }
    static void begin(StudioActivity a,String prompt,StudioOperator.Grant grant,Reply reply,Bitmap image){
        var task=a.operator.new ProviderTask(observer->new ProviderChecks(reply,observer),Selection.AUTO,AgentDriver.open());
        java.util.List<AiImage> refs;
        try{refs=image==null?java.util.List.of():java.util.List.of(AiImage.freeze("fixture",image));}
        catch(IOException invalid){throw new AssertionError(invalid);}
        if(!a.operator.beginTask(prompt,grant,task,refs)){
            task.close();
            throw new AssertionError("Studio task not admitted");
        }
    }
}
