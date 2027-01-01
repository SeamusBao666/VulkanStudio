package dev.vklab.lab;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.PowerManager;
import java.io.*;
import java.util.*;
import java.util.function.*;
import org.json.*;
import static dev.vklab.lab.Protocol.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** One authenticated Studio task. Only the component owns native processes and rollout storage. */
final class CliSession implements CodexStdio.Native, AutoCloseable {
    private final Activity editor;
    private final AgentDriver.Host host;
    private final AgentDriver.Workspace workspace;
    private final AgentDriver.Model model;
    private final CodexImages images;
    private final SharedPreferences ledger;
    private final String scope;
    private final boolean remember;
    private final PowerManager power;
    private final PowerManager.OnThermalStatusChangedListener heat;
    private final Consumer<Throwable> failure;
    private final Map<String,Call> allowed=new LinkedHashMap<>();
    private record Call(String name,String args){}
    private final List<AgentDriver.Definition> menu;
    private volatile CliEndpoint responses,mcp;
    private volatile RuntimePeer peer;
    private volatile boolean closed;
    private AgentDriver.Draft base;
    private String root,prior,id;
    private boolean established;
    private final Set<String> writers=new HashSet<>();
    private boolean abandoned;
    private int inputRevision;
    private String nonce;
    private final Set<Object> seen=new HashSet<>();
    private McpServer server;
    private String mcpStage="";
    private final StringBuffer trace=new StringBuffer();
    private volatile String activeExec;
    // Signed, offline instrumentation can specify one independently known nested operation.
    // The protocol does not promise a parent ID. Never infer a grant from JavaScript.
    record Expectation(String source,String method,String arguments){}
    static volatile Expectation offlineExpected;
    private final Expectation expected=BuildConfig.CLI_CODE_MODE_PROOF?offlineExpected:null;
    private boolean issued;
    private String nested;
    private int turns;
    private volatile String shape="";
    private static String describe(JSONArray input)throws Exception{
        var out=new StringBuilder();
        for(int i=0;i<input.length()&&out.length()<620;i++){
            var item=input.getJSONObject(i);
            String type=item.optString("type","?");
            out.append(type.matches("[a-z_]{1,36}")?type:"other");
            if("agent_message".equals(type)){
                for(String k:List.of("id","author","recipient")){
                    Object v=item.opt(k);
                    out.append('/').append(k).append(v instanceof String val?(val.isBlank()?"Empty":"Ok"):"Other");
                }
                var content=item.optJSONArray("content");
                if(content==null)out.append("/noContent");
                for(int n=0;content!=null&&n<content.length()&&n<8;n++){
                    var value=content.optJSONObject(n);
                    if(value==null){out.append("/item");continue;}
                    var name=value.optString("type","");
                    out.append('/').append(name.matches("[a-z_]{1,32}")?name:"other").append(value.length());
                }
            }
            if("message".equals(type)){
                String role=item.optString("role","?");
                out.append('/').append(role.matches("[a-z_]{1,16}")?role:"other");
                var content=item.optJSONArray("content");
                if(content==null)out.append("/nonArray");
                for(int k=0;content!=null&&k<content.length()&&k<6;k++){
                    String kind=content.getJSONObject(k).optString("type","");
                    out.append('/').append(kind.matches("[a-z_]{1,24}")?kind:"other");
                }
            }
            if(!"message".equals(type)||item.length()>4)for(var it=item.keys();it.hasNext();){
                String key=it.next();if(key.matches("[A-Za-z_]{1,32}"))out.append('.').append(key);
            }
            out.append(' ');
        }
        return out.toString();
    }
    private void mark(String code){
        if(BuildConfig.CLI_CODE_MODE_PROOF&&CodexResponses.offlineProbe!=null&&trace.length()<400)trace.append(code).append(" ");
    }
    public synchronized void mcpEvent(JSONObject item,boolean start)throws Exception{
        if(activeExec==null)return;
        String key=item.getString("id");
        mark((start?"start":"end")+(key.equals(activeExec)?"Same":key.startsWith(activeExec)?"Prefix":"Different"));
        if(start){
            mark("vf".equals(item.opt("server"))?"vf":"foreign");
            mark("find".equals(item.opt("tool"))?"find":"other");
            mark(item.optJSONObject("arguments")!=null?"args":"noArgs");
            mark(item.has("parentCallId")?"parent":"independent");
            if(expected==null||issued||turns!=1||!allowed.isEmpty()||closed||id==null||
                !"vf".equals(item.opt("server"))||!expected.method().equals(item.opt("tool"))||
                !expected.source().equals(CodexResponses.offlineProbe)||
                menu.stream().noneMatch(d->d.name().equals(expected.method()))||
                !equal(ApiReply.strict(expected.arguments()),ApiReply.strict(item.getJSONObject("arguments").toString())))return;
            check();
            issued=true;
            nested=key;
            allowed.put(key,new Call(expected.method(),expected.arguments()));
            mark("matched");
            notifyAll();
        }else if(key.equals(nested)){
            mark("completed".equals(item.opt("status"))?"done":"failed");
            nested=null;
        }
    }

    CliSession(Activity a,AgentDriver.Host host,AgentDriver.Model model,CodexImages images,Consumer<Throwable> failure)throws IOException{
        editor=a;this.host=host;this.model=model;this.images=images;this.failure=failure;
        workspace=host.workspace();
        remember=workspace.remember();
        menu=List.copyOf(host.actions().definitions());
        scope=hash(workspace.scope()+"\n"+model.provider()+"\n"+model.id()+"\n"+menu);
        ledger=a.getSharedPreferences("runtime_session",0);
        power=a.getSystemService(PowerManager.class);
        heat=status->{if(status>=PowerManager.THERMAL_STATUS_SEVERE&&!closed)
            failure.accept(new ModelProvider.Failure("设备温度过高，已停止 Codex。请降温后继续。",ModelProvider.Reason.INTERRUPTED));};
    }
    private void check()throws IOException{
        if(closed||Thread.currentThread().isInterrupted())throw new InterruptedIOException();
        if(!menu.equals(host.actions().definitions())||host.update()!=null)throw new CodexStdio.Changed();
    }
    RuntimePeer open(CliEndpoint.Handler studio)throws Exception{
        if(power.getCurrentThermalStatus()>=PowerManager.THERMAL_STATUS_SEVERE)
            throw new ModelProvider.Failure("请等待设备降温后再启动 Codex。",ModelProvider.Reason.INTERRUPTED);
        power.addThermalStatusListener(heat);
        check();
        peer=RuntimeGate.open(editor);
        check();
        responses=new CliEndpoint("/v1/responses","text/event-stream",bytes->{
            try{return studio==null?post(bytes):studio.post(bytes);}catch(Exception problem){if(!closed)failure.accept(problem);throw problem;}
        });
        if(studio!=null){
            // Ephemeral editor-only turns have no MCP listener, project mirror or rollout.
            if(!ledger.edit().clear().commit())throw new IOException();
            root=peer.start(UUID.randomUUID().toString(),Map.of(),responses.port(),responses.token,0,"");
            check();
            return peer;
        }
        base=workspace.snapshot();
        mcp=new CliEndpoint("/mcp","application/json",this::mcp);
        if(remember&&scope.equals(ledger.getString("scope",null))&&
            hash(new JSONObject(new TreeMap<>(base.files())).toString()).equals(ledger.getString("tree",null)))
            prior=ledger.getString("thread",null);
        nonce=prior==null?null:ledger.getString("nonce",null);
        if(nonce==null){prior=null;nonce=UUID.randomUUID().toString();}
        // Interrupted or rejected turns must not be replayed as fresh authorization.
        if(!ledger.edit().clear().commit())throw new IOException();
        root=peer.start(nonce,base.files(),responses.port(),responses.token,mcp.port(),mcp.token,
            "DEEPSEEK".equals(model.provider())&&"deepseek-v4-pro".equals(model.id()));
        check();
        if(!peer.sameScope())prior=null;
        return peer;
    }
    public String cwd(){return root;}
    public boolean remember(){return remember;}
    public String previous(){return prior;}
    public void started(String thread){id=thread;}
    void finished()throws Exception{
        sync();
        if(!remember||!workspace.remember()||images.hasMedia()||!writers.isEmpty())return;
        peer.keep();
        if(!ledger.edit().putString("nonce",nonce).putString("scope",scope).putString("thread",id)
              .putString("tree",hash(new JSONObject(new TreeMap<>(base.files())).toString())).commit())throw new IOException();
    }
    public boolean approve(String summary,Set<String> paths)throws IOException{
        check();
        return paths==null?workspace.confirm(summary):workspace.confirmPatch(summary,paths);
    }
    // A Studio edit changes the editor first. A native edit changes the staged tree first.
    // Reject two writers. Publish one whole-source transaction before any dependent call.
    public synchronized void nativeWork(String key,boolean start,boolean ok)throws IOException{
        if(start){
            if(!writers.add(key))throw new IOException();
            return;
        }
        if(!writers.remove(key))throw new IOException();
        abandoned|=!ok;
        if(writers.isEmpty())sync();
    }
    public synchronized void sync()throws IOException{
        if(!writers.isEmpty())throw new CodexStdio.Changed();
        check();
        var now=workspace.snapshot();
        var files=peer.snapshot();
        if(!now.project().equals(base.project()))throw new CodexStdio.Changed();
        if(abandoned&&!base.files().equals(files))throw new CodexStdio.Changed();
        abandoned=false;
        if(inputRevision!=images.delivered()&&base.files().equals(now.files())&&base.files().equals(files)){
            inputRevision=images.delivered();
            base=now;
        }
        if(!base.files().equals(files)){
            if(!now.equals(base))throw new CodexStdio.Changed();
            base=workspace.commit(base,files,UUID.randomUUID().toString());
            if(!base.files().equals(files))throw new CodexStdio.Changed();
        }else if(!now.equals(base)){
            // Only refresh from host actions below, never silently absorb a manual edit.
            throw new CodexStdio.Changed();
        }
    }
    private void changed()throws IOException{
        var now=workspace.snapshot();
        if(!now.project().equals(base.project()))throw new CodexStdio.Changed();
        if(!now.equals(base)){peer.replace(base.files(),now.files());base=now;}
    }
    public void consume(String key,String name,JSONObject args)throws IOException{
        throw new IOException("Unexpected dynamic tool");
    }
    public synchronized void retireMcp(String id){allowed.remove(id);}
    private static String tool(String namespace,String name){
        if((namespace.isEmpty()||namespace.equals("functions"))&&name.startsWith("mcp__vf__"))return name.substring(9);
        return "mcp__vf".equals(namespace)||"vf".equals(namespace)?name:null;
    }
    private synchronized String post(byte[] request)throws Exception{
        check();
        turns++;
        if(nested!=null)allowed.remove(nested);
        activeExec=null;
        String body=UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(request)).toString();
        var data=ApiReply.strict(body);
        if(!model.id().equals(data.opt("model"))||!data.optBoolean("stream")||data.optBoolean("store",true))throw new IOException();
        var input=data.getJSONArray("input");
        boolean compact=CodexWire.compact(data)||data.has("tools")&&data.getJSONArray("tools").length()==0;
        if(compact&&!established)throw new IOException();
        // A receipt closes any unused ticket (including a declined subagent action).
        // Replaying history cannot mint a grant.
        for(int i=0;i<input.length();i++){
            var entry=input.getJSONObject(i);
            if("function_call_output".equals(entry.opt("type")))allowed.remove(entry.getString("call_id"));
        }
        images.nativeInput(input,compact,prior!=null);
        var frames=new ArrayList<String>();
        try{host.post(body,frames::add);}
        catch(Exception e){
            if(BuildConfig.CLI_CODE_MODE_PROOF&&"gpt-6.3-astra".equals(model.id()))shape=describe(input);
            throw e;
        }
        check();
        var last=ApiReply.strict(frames.get(frames.size()-1));
        if(!"response.completed".equals(last.opt("type")))throw new IOException();
        var result=last.getJSONObject("response");
        if(!"completed".equals(result.opt("status")))throw new IOException();
        var items=result.getJSONArray("output");
        for(int i=0;i<items.length();i++){
            var item=items.getJSONObject(i);
            if(BuildConfig.CLI_CODE_MODE_PROOF&&CodexResponses.offlineProbe!=null&&
                !compact&&turns==1&&items.length()==1&&CodexResponses.offlineProbe.equals(item.opt("input"))&&
                "custom_tool_call".equals(item.opt("type"))&&"exec".equals(item.opt("name"))){
                activeExec=item.getString("call_id");mark("accepted");
            }
            if(!"function_call".equals(item.opt("type")))continue;
            String name=tool(item.optString("namespace"),item.getString("name"));
            if(name==null)continue;
            String key=item.getString("call_id");
            if(compact||allowed.containsKey(key)||menu.stream().noneMatch(d->d.name().equals(name)))throw new IOException();
            allowed.put(key,new Call(name,item.getString("arguments")));
        }
        var out=new StringBuilder();
        for(String frame:frames){
            if(frame.isBlank()||frame.contains("\n")||frame.contains("\r"))throw new IOException();
            out.append("data: ").append(frame).append("\n\n");
        }
        established=true;
        return out.toString();
    }
    private static boolean equal(JSONObject a,JSONObject b){
        if(a.length()!=b.length())return false;
        for(var it=a.keys();it.hasNext();){
            var k=it.next();
            if(!b.has(k)||!Objects.equals(a.opt(k),b.opt(k)))return false;
        }
        return true;
    }
    private synchronized String mcp(byte[] request)throws Exception{
        var rpc=McpServer.parse(request);
        var bad=McpServer.requestError(rpc);
        if(bad!=null)return bad.toString();
        Object seq=rpc.opt("id");String method=rpc.getString("method");
        mcpStage=method;
        if(closed)return null;
        if("initialize".equals(method)){
            var params=rpc.getJSONObject("params");
            if(!McpServer.canInitialize(params))return McpServer.error(seq,-32602,"Initialization").toString();
            server=new McpServer(params.getString("protocolVersion"),"runtime",params.getJSONObject("clientInfo"));
            var response=server.initialize(seq);
            response.getJSONObject("result").put("instructions","Use the authorized editor task only. Verify results before continuing.");
            return response.toString();
        }
        if(server==null)return McpServer.error(seq,-32002,"Not initialized").toString();
        if("notifications/initialized".equals(method))return null;
        if("ping".equals(method))return obj("jsonrpc","2.0","id",seq,"result",obj()).toString();
        if("tools/list".equals(method)){
            var definitions=new JSONArray();
            for(var d:menu){
                // Preserve the shared schema. Category tools can include a mutation and stay conservative.
                var annotations=StudioActionSchema.names(false).contains(d.name())?
                    StudioActionSchema.tool(d.name(),false).getJSONObject("annotations"):obj("readOnlyHint",false,"openWorldHint",true);
                definitions.put(obj("name",d.name(),"description",d.description(),"inputSchema",new JSONObject(d.inputSchema()),"annotations",annotations));
            }
            return obj("jsonrpc","2.0","id",seq,"result",obj("tools",definitions)).toString();
        }
        if(!"tools/call".equals(method))return McpServer.error(seq,-32601,"Unknown method").toString();
        mark("request");
        if(!seen.add(seq))return McpServer.error(seq,-32600,"Duplicate request").toString();
        var params=rpc.getJSONObject("params");
        String name=params.getString("name");
        var args=params.has("arguments")?params.getJSONObject("arguments"):obj();
        // Only the offline, one-operation fixture has a known script and a separately
        // pinned action. HTTP and stdio are independent. An early HTTP request may
        // wait for its checked start event, but cannot issue or renew its own grant.
        if(BuildConfig.CLI_CODE_MODE_PROOF&&expected!=null&&activeExec!=null&&turns==1){
            if(!expected.method().equals(name)||!equal(ApiReply.strict(expected.arguments()),ApiReply.strict(args.toString()))){
                issued=true;
                if(nested!=null)allowed.remove(nested);
                mark("denied");
                return McpServer.error(seq,-32602,"No matching action").toString();
            }
            if(!issued){
                mark("early");
                long until=System.nanoTime()+500_000_000L;
                while(!issued&&!closed&&turns==1&&activeExec!=null){
                    long left=until-System.nanoTime();
                    if(left<=0)break;
                    wait(Math.max(1,left/1_000_000L));
                }
            }
            if(closed||turns!=1||activeExec==null||nested==null||!allowed.containsKey(nested)){
                issued=true;
                mark("denied");
                return McpServer.error(seq,-32602,"No matching action").toString();
            }
        }
        String key=null;
        for(var e:allowed.entrySet()){
            var call=e.getValue();
            if(name.equals(call.name())&&equal(ApiReply.strict(call.args()),ApiReply.strict(args.toString()))){
                // MCP request IDs are not Responses call IDs. Never guess between two authorizations.
                if(key!=null)return McpServer.error(seq,-32602,"Ambiguous action").toString();
                key=e.getKey();
            }
        }
        if(key==null){mark("denied");return McpServer.error(seq,-32602,"No matching action").toString();}
        allowed.remove(key);
        mark("consumed");
        boolean success=false;
        try{
            sync();
            host.tool(key,name,AgentDriver.Phase.STARTED);
            var result=host.actions().call(name,args.toString());
            check();changed();
            if(result.attachment()!=null)throw new IOException();
            var content=new JSONArray().put(obj("type","text","text",result.content()));
            for(var url:result.images()){
                if(!model.vision()||!url.startsWith("data:image/png;base64,"))throw new IOException();
                content.put(obj("type","image","mimeType","image/png","data",url.substring(url.indexOf(',')+1)));
            }
            images.result(key,result.images());
            success=!result.error();
            return obj("jsonrpc","2.0","id",seq,"result",obj("content",content,"isError",!success)).toString();
        }catch(Exception ex){if(!closed)failure.accept(ex);throw ex;}
        finally{host.tool(key,name,success?AgentDriver.Phase.COMPLETED:AgentDriver.Phase.FAILED);}
    }
    public void close(){
        closed=true;
        try{power.removeThermalStatusListener(heat);}catch(IllegalArgumentException ignored){}
        if(responses!=null)responses.close();
        if(mcp!=null)mcp.close();
        if(peer!=null)peer.close();
    }
}
