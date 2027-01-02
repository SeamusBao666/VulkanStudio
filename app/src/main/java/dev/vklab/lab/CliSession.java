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
    private final List<AgentDriver.Definition> menu;
    private volatile CliEndpoint responses,mcp;
    private volatile RuntimePeer peer;
    private volatile boolean closed;
    private AgentDriver.Draft base;
    private String root,prior,id;
    private final Set<String> messages=new HashSet<>();
    private boolean established;
    volatile boolean awaitingCodeMode;
    private final Set<String> writers=new HashSet<>();
    private boolean abandoned;
    private int inputRevision;
    // Only an opaque revision travels with a verified tool origin. No file content
    // or project identity is taken from model-supplied arguments or MCP metadata.
    private final Map<String,String> targets=new HashMap<>();
    static final class Conflict extends IOException {}
    private String nonce;
    private record Request(String session,Object seq){}
    private final Set<Request> seen=new HashSet<>();
    private final CliMcp server=new CliMcp();
    // Only bounded local schema names, no data values, shell text or JSON-RPC IDs.
    private final Set<String> audit=Collections.synchronizedSet(new LinkedHashSet<>());
    private final StringBuffer trace=new StringBuffer();
    private final CliMcpBindings bindings=new CliMcpBindings();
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
    @Override public void mark(String code){
        if(BuildConfig.CLI_CODE_MODE_PROOF&&trace.length()<1400)trace.append(code).append(" ");
    }
    public synchronized void mcpEvent(JSONObject item,String turn,boolean start)throws Exception{
        if(!bindings.active()||closed)return;
        String key=item.getString("id");
        if(!start){prepared.remove(key);bindings.end(key);mark("itemDone");notifyAll();return;}
        if(!"vf".equals(item.opt("server"))||item.optJSONObject("arguments")==null||
            menu.stream().noneMatch(d->d.name().equals(item.opt("tool"))))return;
        check();
        bindings.start(key,turn,item.getString("tool"),ApiReply.strict(item.getJSONObject("arguments").toString()));
        mark("started");
        notifyAll();
    }

    CliSession(Activity a,AgentDriver.Host host,AgentDriver.Model model,CodexImages images,Consumer<Throwable> failure)throws IOException{
        editor=a;this.host=host;this.model=model;this.images=images;this.failure=failure;
        workspace=host.workspace();
        remember=workspace.remember();
        menu=List.copyOf(host.actions().definitions());
        // Never resume an automatic native configuration after a change of trust or approval mode.
        boolean localApproval=workspace.automatic();
        scope=hash("action-policy-v1\n"+workspace.scope()+"\n"+model.provider()+"\n"+model.id()+"\n"+menu+"\n"+localApproval);
        ledger=a.getSharedPreferences("runtime_session",0);
        power=a.getSystemService(PowerManager.class);
        heat=status->{if(status>=PowerManager.THERMAL_STATUS_SEVERE&&!closed)
            failure.accept(new ModelProvider.Failure("设备温度过高，已停止 Codex。请降温后继续。",ModelProvider.Reason.INTERRUPTED));};
    }
    private void check()throws IOException{
        if(closed||Thread.currentThread().isInterrupted())throw new InterruptedIOException();
        if(!menu.equals(host.actions().definitions())||host.update()!=null)throw new CodexStdio.Changed();
    }
    RuntimePeer open()throws Exception{
        if(power.getCurrentThermalStatus()>=PowerManager.THERMAL_STATUS_SEVERE)
            throw new ModelProvider.Failure("请等待设备降温后再启动 Codex。",ModelProvider.Reason.INTERRUPTED);
        power.addThermalStatusListener(heat);
        check();
        // Freeze the starting tree before any cold-start Activity can change focus.
        base=workspace.snapshot();
        peer=RuntimeGate.open(editor,()->!closed);
        check();
        responses=new CliEndpoint("/v1/responses","text/event-stream",bytes->{
            try{return post(bytes);}catch(Exception problem){if(!closed)failure.accept(problem);throw problem;}
        });
        mcp=new CliEndpoint("/mcp","application/json",this::mcp);
        if(remember&&workspace.remember()&&!workspace.awaitingState()&&scope.equals(ledger.getString("scope",null))&&
            hash(new JSONObject(new TreeMap<>(base.files())).toString()).equals(ledger.getString("tree",null)))
            prior=ledger.getString("thread",null);
        nonce=prior==null?null:ledger.getString("nonce",null);
        if(nonce==null){prior=null;nonce=UUID.randomUUID().toString();}
        if(prior!=null)messages.addAll(ledger.getStringSet("messages",Set.of()));
        // Interrupted or rejected turns must not be replayed as fresh authorization.
        if(!ledger.edit().clear().commit())throw new IOException();
        root=peer.start(nonce,base.files(),responses.port(),responses.token,mcp.port(),mcp.token,
            model.provider(),model.id());
        check();
        if(!peer.sameScope()){prior=null;messages.clear();}
        return peer;
    }
    private final Map<String,AgentDriver.Workspace.Prepared> prepared=new HashMap<>();
    @Override public synchronized boolean prepare(String key,String name,JSONObject args)throws IOException{
        check();
        if(!bindings.started(key)||prepared.containsKey(key))return false;
        var approval=workspace.prepare(base,name,args.toString());
        if(approval==null){bindings.end(key);return false;}
        prepared.put(key,approval);
        return true;
    }
    public String cwd(){return root;}
    public boolean browserOnly(){return workspace.browserOnly();}
    public boolean remember(){return remember;}
    public String previous(){return prior;}
    public void started(String thread){
        id=thread;
        if(!thread.equals(prior))messages.clear();
        if(!messages.isEmpty())host.resumeMessages(Set.copyOf(messages));
    }
    void finished()throws Exception{
        sync();
        if(!remember||!workspace.remember()||images.hasMedia()||!writers.isEmpty()||messages.size()>1024)return;
        peer.keep();
        if(!ledger.edit().putString("nonce",nonce).putString("scope",scope).putString("thread",id)
              .putStringSet("messages",Set.copyOf(messages))
              .putString("tree",hash(new JSONObject(new TreeMap<>(base.files())).toString())).commit())throw new IOException();
    }
    public boolean approve(String summary,Set<String> paths)throws IOException{
        check();
        return paths==null?workspace.confirm(summary):workspace.confirmPatch(summary,paths);
    }
    // A Studio edit changes the editor first. A native edit changes the staged tree first.
    // Reject two writers. Publish one whole-source transaction before any dependent call.
    public synchronized void nativeWork(String key,boolean start,boolean ok)throws IOException{
        if(browserOnly())throw new IOException("网页自测不允许本地命令或补丁");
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
        // A UI visit does not retarget the native tree. Only a successful state
        // observation or a checked editor operation below can replace it.
        if(workspace.awaitingState()){
            if(!base.files().equals(files))throw new Conflict();
            return;
        }
        if(!now.project().equals(base.project()))throw new Conflict();
        if(abandoned&&!base.files().equals(files))throw new Conflict();
        abandoned=false;
        if(inputRevision!=images.delivered()&&base.files().equals(now.files())&&base.files().equals(files)){
            inputRevision=images.delivered();
            base=now;
        }
        if(!base.files().equals(files)){
            if(!now.equals(base))throw new Conflict();
            base=workspace.commit(base,files,UUID.randomUUID().toString());
            if(!base.files().equals(files))throw new CodexStdio.Changed();
        }else if(!now.equals(base)){
            // Only refresh from host actions below, never silently absorb a manual edit.
            throw new Conflict();
        }
    }
    private void changed()throws IOException{
        var now=workspace.snapshot();
        if(workspace.awaitingState())return;
        if(!now.equals(base)){peer.replace(base.files(),now.files());base=now;}
    }
    public void consume(String key,String name,JSONObject args)throws IOException{
        throw new IOException("Unexpected dynamic tool");
    }
    private static String tool(String namespace,String name){
        if((namespace.isEmpty()||namespace.equals("functions"))&&name.startsWith("mcp__vf__"))return name.substring(9);
        return "mcp__vf".equals(namespace)||"vf".equals(namespace)?name:null;
    }
    // Keep only capabilities supplied by this task. Filter both ordinary and deferred menus.
    private JSONArray browserTools(JSONArray tools,String group)throws JSONException{
        var safe=new JSONArray();
        for(int i=0;i<tools.length();i++){
            var def=tools.getJSONObject(i);
            if(group.isEmpty()&&"namespace".equals(def.opt("type"))){
                var nested=browserTools(def.getJSONArray("tools"),def.getString("name"));
                if(nested.length()>0)safe.put(def.put("tools",nested));
            }else if("function".equals(def.opt("type"))){
                var name=tool(group.isEmpty()?def.optString("namespace"):group,def.getString("name"));
                if(name!=null&&menu.stream().anyMatch(d->d.name().equals(name)))safe.put(def);
            }
        }
        return safe;
    }
    private synchronized String post(byte[] request)throws Exception{
        awaitingCodeMode=false;
        check();
        String body=UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(request)).toString();
        var data=ApiReply.strict(body);
        if(!model.id().equals(data.opt("model"))||!data.optBoolean("stream")||data.optBoolean("store",true))throw new IOException();
        var input=data.getJSONArray("input");
        boolean compact=CodexWire.compact(data)||data.has("tools")&&data.getJSONArray("tools").length()==0;
        if(compact&&!established)throw new IOException();
        if(browserOnly()&&!compact){
            var declarations=data.has("tools")?data:input.optJSONObject(0);
            if(declarations==null||declarations!=data&&!"additional_tools".equals(declarations.opt("type")))throw new IOException();
            var safe=browserTools(declarations.getJSONArray("tools"),"");
            if(safe.length()==0)throw new IOException("Codex 未提供网页工具");
            declarations.put("tools",safe);
            body=data.toString();
        }
        // A receipt closes any unused ticket (including a declined subagent action).
        // Replaying history cannot mint a grant.
        for(int i=0;i<input.length();i++){
            var entry=input.getJSONObject(i);
            if("function_call_output".equals(entry.opt("type")))bindings.receipt(entry.getString("call_id"));
        }
        images.nativeInput(input,compact,prior!=null);
        // Pin the request before waiting for the network, not after a possible UI switch.
        String revision=base.revision();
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
        // Record only provider-validated successful input. No opaque text or account secrets.
        for(int i=0;i<input.length();i++){
            var item=input.getJSONObject(i);
            if("agent_message".equals(item.opt("type")))messages.add(hash(item.toString()));
        }
        if(inputRevision!=images.delivered()&&writers.isEmpty()){
            // Only the request that actually contained the steer may adopt its revision.
            sync();
            revision=base.revision();
        }
        var items=result.getJSONArray("output");
        for(int i=0;i<items.length();i++){
            var item=items.getJSONObject(i);
            if(browserOnly()&&item.optString("type").endsWith("_call")&&!"function_call".equals(item.opt("type")))
                throw new IOException("网页自测只允许当前浏览器工具");
            if(!compact&&"custom_tool_call".equals(item.opt("type"))&&"exec".equals(item.opt("name"))){
                var metadata=data.getJSONObject("client_metadata").getString("x-codex-turn-metadata");
                var turn=ApiReply.strict(metadata).getString("turn_id");
                bindings.register(item.getString("id"),item.getString("call_id"),id,turn);
                targets.put(item.getString("id"),revision);
                awaitingCodeMode=true;
                mark("accepted");
            }
            if(!"function_call".equals(item.opt("type")))continue;
            if(!compact&&item.isNull("namespace")&&"wait".equals(item.opt("name")))awaitingCodeMode=true;
            String name=tool(item.optString("namespace"),item.getString("name"));
            if(name==null){if(browserOnly())throw new IOException("网页自测不允许原生命令");continue;}
            String key=item.getString("call_id");
            if(compact||menu.stream().noneMatch(d->d.name().equals(name)))throw new IOException();
            var metadata=data.getJSONObject("client_metadata").getString("x-codex-turn-metadata");
            bindings.register(item.getString("id"),key,id,ApiReply.strict(metadata).getString("turn_id"),
                name,ApiReply.strict(item.getString("arguments")));
            targets.put(item.getString("id"),revision);
            mark("direct");
        }
        var out=new StringBuilder();
        for(String frame:frames){
            if(frame.isBlank()||frame.contains("\n")||frame.contains("\r"))throw new IOException();
            out.append("data: ").append(frame).append("\n\n");
        }
        established=true;
        return out.toString();
    }
    private synchronized String mcp(byte[] request)throws Exception{
        if(closed)return null;
        return server.dispatch(request,menu,this::call);
    }
    private String call(Object seq,JSONObject params)throws Exception{
        mark("request");
        String name=params.getString("name");
        var args=params.has("arguments")?params.getJSONObject("arguments"):obj();
        String key=null;
        var meta=params.optJSONObject("_meta");
        if(meta!=null&&meta.opt("callId") instanceof String call&&meta.opt("sessionId") instanceof String sid){
            if(!seen.add(new Request(sid,seq)))return McpServer.error(seq,-32600,"Duplicate request").toString();
            // HTTP and app-server stdout may arrive in either order.
            long until=System.nanoTime()+500_000_000L;
            while(!closed&&bindings.pending(call)){
                long left=until-System.nanoTime();
                if(left<=0)break;
                mark("early");
                wait(Math.max(1,left/1_000_000L));
            }
            if(!closed)key=bindings.consume(meta,name,ApiReply.strict(args.toString()));
            if(key!=null)mark("linked");
        }
        if(key==null){mark("denied");return McpServer.error(seq,-32602,"No matching action").toString();}
        mark("consumed");
        var ticket=prepared.remove(key);
        if(BuildConfig.CLI_CODE_MODE_PROOF){
            String op=args.optString("op","");
            if(!StudioActionSchema.names(false).contains(op)&&!StudioActionSchema.browsing(op))op="";
            if(menu.stream().anyMatch(d->d.name().equals(name)))
                audit.add(name+(op.isEmpty()?"":"."+op)+(args.has("then")?".then":""));
        }
        boolean success=false;
        try{
            String origin=meta.getString("itemId");
            sync();
            boolean fresh=base.revision().equals(targets.get(origin));
            boolean observe=workspace.awaitingState();
            host.tool(key,name,AgentDriver.Phase.STARTED);
            var result=(fresh&&!observe)||name.equals("state")?
                (ticket==null?workspace.invoke(host.actions().forCall(key),base,name,args.toString()):
                    ticket.invoke(host.actions().forCall(key),base,name,args.toString())):
                new AgentDriver.Result("工程或版本已变化，旧操作未执行。请先用 state 核对当前工程。",true);
            check();
            changed();
            // A script can continue after its own edit. Project changes and state
            // observations require a new model call before accepting another write.
            if(!result.error()&&fresh&&!observe&&!workspace.awaitingState()&&
                !"state".equals(name)&&!"workspace".equals(name))
                targets.put(origin,base.revision());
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
