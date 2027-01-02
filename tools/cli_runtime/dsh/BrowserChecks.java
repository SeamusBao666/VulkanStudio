package dev.vklab.lab;

import android.os.Handler;
import java.util.*;
import org.json.*;
import static dev.vklab.lab.AgentDriver.*;
import static dev.vklab.lab.DriverChecks.require;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.WireChecks.*;

/** Production TaskActions with the desktop test Handler. The fake UI accepts two
 * expected opens only. No browser, page contents, permissions or real URL fetch. */
final class BrowserChecks {
    private static final Set<String> TEXT=Set.of("browser_open","browser_navigate","browser_reload","browser_tabs",
        "browser_window","browser_bookmarks","browser_view","browser_click","browser_type");
    private static final String URL="https://fixture.invalid/";
    private static final JSONObject EMPTY=obj("op","browser_open"),OPEN=obj("op","browser_open","url",URL);
    private final List<String> phases=new java.util.concurrent.CopyOnWriteArrayList<>();
    private final ApiVendor vendor;
    private final List<String> started=new java.util.concurrent.CopyOnWriteArrayList<>();
    private volatile int dispatches,opened,previews;
    final TaskActions task=new TaskActions(new Handler(),this::dispatch,(details,png)->{
        require(png.length>0);
        previews++;
        details.put("imageAttached",false).put("imageUnavailable","VF_LOCAL_ONLY");
        return false;
    },()->opened==2);

    BrowserChecks(ApiVendor vendor){
        this.vendor=vendor;
        task.configureBrowser(false,true,()->false,false);
        var text=task.menu();
        // Codex, ADK and DSH all obtain this same task-scoped list from Host.actions().
        var original=new ToolMenu(StudioActionSchema.agentTools(false,false,false,null));
        var visual=new ToolMenu(StudioActionSchema.agentTools(false,true,false,null,true));
        require(text.definitions.equals(new ToolMenu(StudioActionSchema.agentTools(false,true,false,null,false)).definitions));
        require(original.definitions.size()==19&&text.definitions.size()==20);
        for(var menu:List.of(text,visual)){
            require(menu.definitions.stream().filter(d->!d.name().equals("browser")).toList().equals(original.definitions));
            require(menu.group("browser")&&!menu.group("device")&&!menu.advertised("browser_open"));
        }
        require(!new ToolMenu(StudioActionSchema.agentTools(false,false,true,List.of("one"),false)).group("device"));
        var all=new HashSet<>(TEXT);
        all.addAll(List.of("browser_scroll","browser_key"));
        require(ops(text).equals(TEXT)&&ops(visual).equals(all));
        for(String name:List.of("browser_click","browser_type")){
            var schema=text.describe(name).getJSONObject("inputSchema");
            var fields=schema.getJSONObject("properties");
            var required=schema.getJSONArray("required").toList();
            require(!fields.has("x")&&!fields.has("y")&&required.containsAll(List.of("deviceFrame","ref")));
        }
        require(text.describe("network").getJSONObject("actions").getJSONObject("browser").keySet().equals(TEXT));
    }
    private static Set<String> ops(ToolMenu menu){
        var d=menu.definitions.stream().filter(t->t.name().equals("browser")).findFirst().orElseThrow();
        var names=new JSONObject(d.inputSchema()).getJSONObject("properties").getJSONObject("op").getJSONArray("enum");
        var ops=new HashSet<String>();
        for(int i=0;i<names.length();i++)require(ops.add(names.getString(i)));
        return ops;
    }
    private void dispatch(JSONObject command,LocalBridge.Reply reply){
        dispatches++;
        if(!Thread.currentThread().getName().equals("fake-ui")||!"browser_open".equals(command.opt("action"))){
            reply.error("unexpected fixture action");return;
        }
        if(++opened==1&&command.length()==1)
            reply.json(obj("opened",true,"localStart",true,"imageAttached",false,"next","browser_navigate"));
        else if(opened==2&&command.length()==2&&URL.equals(command.opt("url")))
            reply.preview(obj("opened",true,"imageAttached",true,"deviceFrame","a123beef",
                "controls",new JSONArray().put(obj("ref",1,"name","VF_VISIBLE_CONTROL"))),new android.graphics.Bitmap());
        else reply.error("unexpected fixture arguments");
    }
    Workspace.Prepared prepare(Draft target,String name,String args){
        require(name.equals("browser")&&Protocol.same(new JSONObject(args),opened==0?EMPTY:OPEN));
        return (actions,draft,n,a)->{
            require(target.equals(draft)&&n.equals(name)&&a.equals(args));
            var r=actions.call(n,a);
            require(!r.error()&&r.images().isEmpty()&&r.attachment()==null);
            return r;
        };
    }
    void tool(String id,String name,Phase phase){
        require(name.equals("browser")&&!id.isBlank());
        if(phase==Phase.STARTED){
            require(!started.contains(id));
            started.add(id);
        }
        phases.add(id+" "+phase);
    }
    private void checkMenu(JSONArray sent){
        // DshPiRequest validates the full protocol projection before POST. Independently
        // check the real outbound tool set and the complete browser schema on every turn.
        if(vendor==ApiVendor.GEMINI){
            require(sent.length()==1);
            sent=sent.getJSONObject(0).getJSONArray("functionDeclarations");
        }
        String schema=switch(vendor){
            case GEMINI -> "parametersJsonSchema";
            case CLAUDE,DEEPSEEK -> "input_schema";
            case GLM,OPENAI -> "parameters";
        };
        var expected=new HashMap<String,Definition>();
        for(var d:task.definitions())require(expected.put("mcp__vf__"+d.name(),d)==null);
        require(sent.length()==20&&expected.containsKey("mcp__vf__browser")&&!expected.containsKey("mcp__vf__device"));
        for(int i=0;i<sent.length();i++){
            var tool=sent.getJSONObject(i);
            if(vendor==ApiVendor.GLM)tool=tool.getJSONObject("function");
            var d=expected.remove(tool.getString("name"));
            require(d!=null&&d.description().equals(tool.getString("description")));
            if(vendor==ApiVendor.DEEPSEEK)require(tool.length()==3);
            if(vendor==ApiVendor.DEEPSEEK||d.name().equals("browser"))
                require(Protocol.same(new JSONObject(d.inputSchema()),tool.getJSONObject(schema)));
        }
        require(expected.isEmpty());
    }
    String response(int request,JSONObject body,String selected){
        checkMenu(body.getJSONArray("tools"));
        String json=body.getJSONArray(switch(vendor){
            case GEMINI -> "contents";
            case OPENAI -> "input";
            default -> "messages";
        }).toString();
        require(!json.contains("base64")&&!json.contains("iVBORw0")&&opened==request-1);
        if(request>=2)require(json.contains("localStart"));
        if(request==3)require(json.contains("VF_LOCAL_ONLY")&&json.contains("VF_VISIBLE_CONTROL")&&json.contains("a123beef"));
        var args=request==1?EMPTY:OPEN;
        if(vendor!=ApiVendor.DEEPSEEK)
            return PiReplyChecks.sample(vendor,selected,request,request<3?"browser":null,args);
        String head=start("msg"+request).replace(MODEL,selected);
        if(request<3)return head+THINK+DriverChecks.use(1,request,"browser",args)+end("tool_use");
        return head+block(0,text(""),obj("type","text_delta","text","done"))+end("end_turn");
    }
    void check()throws Exception{
        require(opened==2&&previews==1&&started.size()==2);
        // Some SDK providers assign their own IDs. Each start still needs the same completion.
        if(vendor==ApiVendor.DEEPSEEK)require(started.equals(List.of("call1","call2")));
        require(phases.equals(List.of(started.get(0)+" STARTED",started.get(0)+" COMPLETED",
            started.get(1)+" STARTED",started.get(1)+" COMPLETED")));
        // Check binding with a simulated page present. No gestures, keys or private-device tools.
        String frame="a123beef";
        for(var invalid:List.of(obj("op","browser_scroll"),obj("op","browser_key"),obj("op","device_view"),
                obj("op","browser_click","deviceFrame",frame,"x",1,"y",2),
                obj("op","browser_type","deviceFrame",frame,"text","test"))){
            require(task.call("browser",invalid.toString()).error());
        }
        require(task.call("device",obj("op","device_view").toString()).error());
        require(dispatches==2&&opened==2&&!task.menu().group("device"));
        // Schema/binding only. Real frame ownership and fresh DOM refs are checked by Studio.
        var click=obj("op","browser_click","deviceFrame",frame,"ref",1);
        require(task.bind("browser",click.toString()).getInt("ref")==1);
        var type=obj("op","browser_type","deviceFrame",frame,"ref",2,"text","test");
        require(task.bind("browser",type.toString()).getInt("ref")==2);
    }
    void rejectInputImage(Host host,Model model)throws Exception{
        try(var rejected=new DshDriver(new DshDriver.Link(){
            public java.net.Socket pair(){throw new AssertionError("unexpected SDK start");}
            public void close(){}
        })){
            rejected.run(host,model,"guide","test",List.of("data:image/png;base64,VkY="));
            throw new AssertionError("unexpected image support");
        }catch(ModelProvider.Failure failure){require(failure.reason==ModelProvider.Reason.NO_VISION);}
    }
    void checkFile(String data){
        for(String marker:List.of(URL,"VF_LOCAL_ONLY","VF_VISIBLE_CONTROL","iVBORw0"))require(!data.contains(marker));
    }
    String stats(){return "postedTools="+task.definitions().size()+" browserOps="+TEXT.size()+" opens="+opened+" uiCalls="+dispatches+" imagesSent=0";}
}
