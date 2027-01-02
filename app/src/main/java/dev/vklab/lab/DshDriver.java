package dev.vklab.lab;

import java.io.*;
import java.net.Socket;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;
import static java.nio.charset.StandardCharsets.UTF_8;

/** One paired, non-resumable SDK process. Only the editor sees the account or executes operations. */
final class DshDriver implements AgentDriver,DshClient.Events {
    interface Link extends AutoCloseable {
        Socket pair()throws Exception;
        void close();
    }
    private static final class Candidate {
        final DshWire.Call call;
        final CompletableFuture<Void> announced=new CompletableFuture<>(),recorded=new CompletableFuture<>();
        final AtomicBoolean consumed=new AtomicBoolean();
        Candidate(DshWire.Call call){this.call=call;}
    }
    private final Link link;
    private final AtomicBoolean running=new AtomicBoolean(),closed=new AtomicBoolean(),posting=new AtomicBoolean();
    private final AtomicReference<String> problem=new AtomicReference<>();
    private final CliMcp mcp=new CliMcp();
    private final Set<Object> seen=ConcurrentHashMap.newKeySet();
    private final Map<String,Candidate> pending=new ConcurrentHashMap<>();
    private final Map<String,Result> receipts=new ConcurrentHashMap<>();
    private final String session=UUID.randomUUID().toString();
    private volatile CliEndpoint tools,api;
    private volatile DshClient client;
    private volatile String answer;
    private Host host;
    private Workspace workspace;
    private volatile Draft target;
    private List<Definition> menu;
    private DshWire wire;
    private String prompt,effort;
    private int maxTokens;
    private volatile boolean succeeded;
    ModelProvider.Observer observer;

    DshDriver(Link link){this.link=Objects.requireNonNull(link);}
    public Engine engine(){return Engine.DSH;}
    public String chat(Transport transport,Model model,String guide,String text,List<String> images)throws IOException{
        throw new IOException("DSH_AGENT_ONLY");
    }
    boolean revoked(){return closed.get()&&!succeeded;}
    String interruption(){return Objects.requireNonNullElse(problem.get(),"DSH 连接已中断，未重放操作。请检查 Termux 和组件版本。");}
    private static void check(boolean valid)throws IOException{if(!valid)throw new IOException("DSH_PROTOCOL");}
    private void active()throws IOException{
        if(closed.get()||Thread.currentThread().isInterrupted())throw new InterruptedIOException();
    }
    static String effort(String level){
        return switch(level){case "none","off"->"off";case ""->"high";case "low","high","max"->level;default->"";};
    }
    private void current()throws IOException{
        active();
        if(host.update()!=null||!host.actions().definitions().equals(menu))
            throw new IOException("DSH_CHANGED");
        active();
    }
    public String run(Host task,Model model,String guide,String text,List<String> images)throws Exception{
        check(running.compareAndSet(false,true));
        try{
            active();
            if(!images.isEmpty())throw new ModelProvider.Failure("DSH 当前仅支持文本，请移除图片。",ModelProvider.Reason.NO_VISION);
            effort=effort(model.effort());
            check("DEEPSEEK".equals(model.provider())&&!model.id().isBlank()&&!effort.isEmpty());
            maxTokens=(int)Math.min(8192,model.outputTokens()>0?model.outputTokens():8192);
            host=task;
            workspace=host.workspace();
            check(!workspace.browserOnly());
            target=workspace.snapshot();
            menu=List.copyOf(host.actions().definitions());
            wire=new DshWire(model.id(),menu);
            prompt="Use only vf MCP tools for this task. Verify state after changing projects. No external files or credentials.\n"+guide+"\n"+text;
            ModelProvider.utf8(prompt,Protocol.LIMIT);
            current();
            tools=new CliEndpoint("/mcp","application/json",this::dispatch);
            api=CliEndpoint.messages(session,this::message);
            active();
            try(var socket=link.pair()){
                socket.setSoTimeout(45000);
                active();
                var bootstrap=obj("model",model.id(),"api",api.port(),"apiToken",api.token,
                    "mcp",tools.port(),"mcpToken",tools.token);
                var out=socket.getOutputStream();
                out.write((bootstrap+"\n").getBytes(UTF_8));out.flush();
                var in=socket.getInputStream();
                for(byte b:"VF DSH 0.4.0-rc.2\n".getBytes(UTF_8))check(in.read()==b);
                current();
                client=new DshClient(socket,session,model.id(),effort,maxTokens,this);
                active();
                String result=client.run(prompt);
                current();
                check(result!=null&&!result.isBlank()&&result.equals(answer)&&pending.isEmpty());
                succeeded=true;
                host.text(result);
                return result;
            }
        }catch(ModelProvider.Failure safe){throw safe;}
        catch(Exception bad){throw new ModelProvider.Failure(interruption(),ModelProvider.Reason.INTERRUPTED);}
        finally{close();}
    }
    // The original Messages response is checked in full before the SDK can see any bytes.
    // Neither an SDK event nor an MCP bearer authorizes an operation by itself.
    private String message(byte[] bytes)throws Exception{
        try{
            check(posting.compareAndSet(false,true)&&answer==null);
            for(var c:pending.values())c.recorded.get(5,TimeUnit.SECONDS);
            // Every item in one reply stays bound to the same draft. Only a
            // subsequent, receipt-backed model turn may see an advanced draft.
            if(!pending.isEmpty()&&!workspace.awaitingState())target=workspace.snapshot();
            pending.clear();
            current();
            wire.request(bytes,prompt,effort,maxTokens,receipts);
            var raw=new AtomicReference<String>();
            host.post(new String(bytes,UTF_8),value->{
                if(value==null||!raw.compareAndSet(null,value))throw new IllegalStateException();
            });
            active();
            var response=Objects.requireNonNull(raw.get());
            var reply=wire.reply(response.getBytes(UTF_8));
            if(observer!=null)observer.usage(reply.input(),reply.cache(),reply.output());
            current();
            if(reply.calls().isEmpty())answer=reply.text();
            else for(var action:reply.calls())check(pending.putIfAbsent(action.id(),new Candidate(action))==null);
            active();
            posting.set(false);
            return response;
        }catch(Exception failure){
            problem.compareAndSet(null,failure instanceof ModelProvider.Failure f?f.getMessage():
                "DSH_MODEL_MISMATCH".equals(failure.getMessage())?"DeepSeek 响应型号与所选型号不符，已停止，未转发本次工具。":
                "DSH 请求或响应未通过完整性检查，已停止。");
            close();
            throw failure;
        }
    }
    private synchronized String dispatch(byte[] request)throws Exception{
        try{active();return mcp.dispatch(request,menu,this::invoke);}
        catch(Exception bad){problem.compareAndSet(null,"DSH 工具身份或授权已失效。");close();throw bad;}
    }
    private String invoke(Object seq,JSONObject params)throws Exception{
        active();
        check(!posting.get()&&seen.add(seq));
        String name=params.getString("name");
        JSONObject args=params.has("arguments")?params.getJSONObject("arguments"):obj();
        Candidate found=null;
        for(var c:pending.values()){
            if(!c.consumed.get()&&c.call.name().equals(name)&&Protocol.same(c.call.args(),args)){
                check(found==null);
                found=c;
            }
        }
        check(found!=null&&found.consumed.compareAndSet(false,true));
        found.announced.get(5,TimeUnit.SECONDS);
        current();
        String id=found.call.id();
        host.tool(id,name,Phase.STARTED);
        boolean ok=false;
        try{
            String json=args.toString();
            var prepared=workspace.prepare(target,name,json);
            check(prepared!=null);
            active();
            var result=prepared.invoke(host.actions().forCall(id),target,name,json);
            active();
            if(!result.images().isEmpty()||result.attachment()!=null)
                result=new Result("This DSH session supports text only. The requested media could not be sent.",true);
            check(receipts.putIfAbsent(id,result)==null);
            var content=new JSONArray().put(obj("type","text","text",result.content()));
            ok=!result.error();
            return obj("jsonrpc","2.0","id",seq,"result",obj("content",content,"isError",!ok)).toString();
        }finally{host.tool(id,name,ok?Phase.COMPLETED:Phase.FAILED);}
    }
    public void call(String id,String name,JSONObject args)throws IOException{
        active();
        var item=pending.get(id);
        try{check(item!=null&&item.call.name().equals(name)&&Protocol.same(item.call.args(),args)&&item.announced.complete(null));}
        catch(JSONException bad){throw new IOException("DSH_CALL");}
    }
    public void result(String id,String text,boolean error)throws IOException{
        active();
        var item=pending.get(id);
        var result=receipts.get(id);
        check(item!=null&&result!=null&&error==result.error()&&text.equals((error?"Error: ":"")+result.content())&&item.recorded.complete(null));
    }
    public void failed(){close();}
    public void close(){
        closed.set(true);
        for(var c:pending.values()){c.announced.cancel(false);c.recorded.cancel(false);}
        var a=api;if(a!=null)a.close();
        var t=tools;if(t!=null)t.close();
        var c=client;if(c!=null)c.close();
        link.close();
    }
}
