package dev.vklab.lab;

import java.io.*;
import java.util.*;
import java.util.function.Consumer;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;

/** A task bound to the selected, user-connected CLI. Google retains authentication and planning. */
final class AcpDriver implements AgentDriver,AgentProvider {
    private final AcpLink link;
    private final String chosen;
    private final boolean explicit;
    private volatile String effective;
    private final CliMcp rpc=new CliMcp();
    private final Set<String> ids=new HashSet<>();
    private final java.util.concurrent.atomic.AtomicBoolean dispatching=new java.util.concurrent.atomic.AtomicBoolean();
    private Host host;
    private Workspace workspace;
    private Draft target;
    private List<Definition> menu;
    private Observer observer;
    private volatile boolean closed,finished;
    private volatile CliEndpoint endpoint;

    AcpDriver(AcpLink link){
        this.link=link;chosen=effective=link.chosen;explicit=link.explicitChoice();
    }
    ModelProvider observe(Observer value){observer=value;return this;}
    public Engine engine(){return Engine.ANTIGRAVITY;}
    // A displayed default is not a user selection. The client pins the actual
    // model while a prompt is running, including every tool call.
    private boolean matches(String actual){return !explicit||chosen.equals(actual);}
    public String modelName(){return effective.isEmpty()?"CLI 默认（未声明型号）":effective;}
    String interruption(){
        return link.client!=null&&link.client.failure() instanceof AcpClient.ModelChanged?"Antigravity 的实际模型或配置发生变化，任务已停止。请重新连接核对。":
            "Antigravity 连接已中断。请在官方 CLI 检查授权后重新连接，未自动重发。";
    }
    public boolean sessionActive(){return !closed&&link.ready()&&(!dispatching.get()||link.client.active());}
    public AgentDriver.Model agentSpec(Selection selection,boolean image)throws IOException{
        if(!sessionActive()||!modelName().equals(selection.slug()))throw new IOException();
        return new AgentDriver.Model("ANTIGRAVITY",modelName(),"",0,0,link.client.supportsImages());
    }
    public String chat(Transport t,AgentDriver.Model m,String g,String p,List<String> i)throws IOException{throw new IOException();}
    public String complete(ModelProvider.Request request)throws IOException{throw new IOException();}
    public void stream(Selection selection,String body,Consumer<String> event,Admission admission)throws IOException{throw new IOException();}

    public String run(Host task,AgentDriver.Model model,String guide,String text,List<String> images)throws Exception{
        if(!sessionActive()||!modelName().equals(model.id()))throw new IOException();
        host=task;
        workspace=task.workspace();
        target=workspace.snapshot();
        menu=List.copyOf(host.actions().definitions());
        try(var http=new CliEndpoint("/mcp","application/json",this::dispatch)){
            endpoint=http;
            if(!sessionActive())throw new InterruptedIOException();
            var config=obj("type","http","name","vf","url","http://127.0.0.1:"+http.port()+"/mcp",
                "headers",new JSONArray().put(obj("name","Authorization","value","Bearer "+http.token)));
            // No host paths or previous editor credentials. Every task gets a fresh MCP capability.
            AcpClient agent=link.client;
            // Cross the demo boundary in a fresh session in either direction. Never
            // use an old session ID as an isolated one, even if the peer echoes it.
            var previous=!workspace.browserOnly()&&link.resumeProject?link.session:null;
            String priorSelector=agent.selector();
            // Resolve the new session's own default before reapplying a user choice.
            var session=agent.open(AcpLink.CWD,List.of(),new JSONArray().put(config),previous,true);
            if(previous==null&&session.sessionId().equals(link.session.sessionId()))
                throw new Failure("Antigravity 未建立独立会话，未发送任务。请重新连接。",Reason.INTERRUPTED);
            if(explicit){
                if(agent.removed(chosen))
                    throw new AcpClient.ModelChanged(AcpClient.ModelChanged.Field.REMOVED);
                session=agent.select(chosen,priorSelector);
            }
            if(!matches(session.model())||!sessionActive())throw new AcpClient.ModelChanged();
            effective=session.model();
            link.session=session;
            String input="The local directory is empty staging. Use only the vf MCP tools for VicoFun. "+
                (workspace.browserOnly()?"Browser exercise only. No project or file access. ":"Check state before changing targets. ")+
                "No credentials, external shell or other workspaces.\n"+guide+"\n"+text;
            ModelProvider.checkSize(input.getBytes(java.nio.charset.StandardCharsets.UTF_8).length,ModelProvider.requestBudget());
            observer.beforePost();
            if(!sessionActive()||task.update()!=null)throw new InterruptedIOException();
            if(!matches(agent.model()))throw new AcpClient.ModelChanged();
            String result=agent.prompt(input,images,task::text);
            if(!sessionActive()||dispatching.get())throw new InterruptedIOException();
            if(!matches(agent.model()))throw new AcpClient.ModelChanged();
            link.session=agent.snapshot();
            effective=link.session.model();
            if(!explicit){
                link.chosen=link.initialModel=effective;
                agent.followDefault();
            }
            link.resumeProject=!workspace.browserOnly();
            finished=true;
            return result;
        }catch(AcpClient.ModelChanged e){
            throw new Failure(e.field==AcpClient.ModelChanged.Field.REMOVED?
                "原厂目录中已无所选型号。请重新连接并选择，未改用其他型号。":
                "Antigravity 的实际模型或配置发生变化，任务已停止。请重新连接核对。",Reason.INTERRUPTED);
        }catch(AcpClient.RpcError e){
            String why=e.auth?"请在 Termux 完成本人 Google 登录":switch(e.code){
                case -32601 -> "该 CLI 不支持本次会话操作";
                case -32602 -> "CLI 拒绝本次会话参数";
                default -> "原厂拒绝本次请求";
            };
            throw new Failure("Antigravity · "+why+" ("+e.code+")。未改用其他模型。",Reason.OTHER);
        }catch(IOException e){
            if("ACP_TIMEOUT".equals(e.getMessage()))
                throw new Failure("Antigravity 会话或型号确认 45 秒未返回，未自动重发。",Reason.INTERRUPTED);
            throw e;
        }finally{endpoint=null;if(!finished)link.close();}
    }
    private final java.util.concurrent.locks.ReentrantLock framing=new java.util.concurrent.locks.ReentrantLock();
    private String dispatch(byte[] request)throws Exception{
        if(!sessionActive())return null;
        // Never queue a second action behind an edit and accidentally re-target it.
        if(!framing.tryLock())
            return McpServer.error(McpServer.parse(request).opt("id"),-32000,"Wait for the active action").toString();
        try{return rpc.dispatch(request,menu,this::call);}finally{framing.unlock();}
    }
    private String call(Object seq,JSONObject params)throws Exception{
        if(!link.client.active()||!matches(link.client.model())||!sessionActive()||
            !ids.add(seq.getClass().getName()+":"+seq)||!menu.equals(host.actions().definitions()))
            return McpServer.error(seq,-32600,"Inactive or repeated request").toString();
        String name=params.getString("name");
        if(menu.stream().noneMatch(d->d.name().equals(name)))return McpServer.error(seq,-32602,"Not advertised").toString();
        var args=params.has("arguments")?params.getJSONObject("arguments"):obj();
        String id=UUID.randomUUID().toString();
        dispatching.set(true);
        host.tool(id,name,Phase.STARTED);
        boolean success=false;
        try{
            // WorkingCopy pins project, revision and current authority again on the editor thread.
            var result=workspace.invoke(host.actions().forCall(id),target,name,args.toString());
            if(!sessionActive()||!link.client.active())throw new InterruptedIOException();
            if(!result.error()&&!workspace.awaitingState())target=workspace.snapshot();
            var content=new JSONArray().put(obj("type","text","text",result.content()));
            if(result.attachment()!=null)throw new IOException();
            for(var url:result.images()){
                if(!link.client.supportsImages()||!url.startsWith("data:image/png;base64,"))throw new IOException();
                content.put(obj("type","image","mimeType","image/png","data",url.substring(url.indexOf(',')+1)));
            }
            success=!result.error();
            return obj("jsonrpc","2.0","id",seq,"result",obj("content",content,"isError",!success)).toString();
        }finally{dispatching.set(false);host.tool(id,name,success?Phase.COMPLETED:Phase.FAILED);}
    }
    @Override public void close(){
        if(closed)return;
        closed=true;
        var e=endpoint;
        if(e!=null)e.close();
        if(!finished&&link.ready())link.close();
    }
}
