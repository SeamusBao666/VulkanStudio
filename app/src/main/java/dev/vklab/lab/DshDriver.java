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
        default boolean supports(DshRoute route){return true;}
        default String stage(){return "等待本机连接";}
        default String failure(){return null;}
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
    private DshRoute route;
    private DshPiRequest requests;
    private DshPiReply replies;
    private final Map<String,String> sdkIds=new ConcurrentHashMap<>();
    private final Map<String,Candidate> bySdkId=new ConcurrentHashMap<>();
    private String prompt,effort;
    private int bootstrapTokens;
    private long modelLimit;
    private volatile int withheld;
    private volatile boolean correcting;
    private volatile boolean succeeded;
    ModelProvider.Observer observer;

    // Display only locally generated labels and counters. Never project a raw SDK event,
    // private reasoning, command, model payload or tool result into a stop receipt.
    private record Step(String name,long since){}
    private volatile Step step;
    private volatile int bytes,verified,modelPosts;
    private int local,written,confirmed,batchLocal;
    private Object receiptWatch;
    private long progressAt;
    private static final long RECEIPT_IDLE=TimeUnit.SECONDS.toNanos(90);
    private volatile long received,lastFrame;
    private long leftAt,returnedAt,maxLocalGap;
    private String resumed="";
    // Observe existing authenticated SDK events. No heartbeat, keepalive, wake lock or retry.
    private long quiet(long now){
        var current=step;
        if(current==null||current.name()==null||posting.get()||closed.get())return 0;
        return Math.max(0,now-Math.max(current.since(),lastFrame))/1_000_000_000L;
    }
    public synchronized void activity(){
        long now=System.nanoTime();
        maxLocalGap=Math.max(maxLocalGap,quiet(now));
        if(leftAt!=0){
            resumed=returnedAt==0?"离开编辑器期间收到 SDK 事件":
                "返回编辑器 "+seconds(returnedAt)+" 秒后收到 SDK 事件";
            leftAt=returnedAt=0;
        }
        lastFrame=now;
    }
    synchronized void foreground(boolean here){
        long now=System.nanoTime(),gap=quiet(now);
        maxLocalGap=Math.max(maxLocalGap,gap);
        if(!here&&gap>=8){leftAt=now;returnedAt=0;resumed="";}
        else if(here&&leftAt!=0&&returnedAt==0)returnedAt=now;
    }
    synchronized String delayReceipt(){
        maxLocalGap=Math.max(maxLocalGap,quiet(System.nanoTime()));
        return "\n工具本机返回 "+local+" · 已写出 "+written+" · SDK 确认 "+confirmed+
            " · 模型请求 "+modelPosts+" / 已核验 "+verified+
            (withheld==0?"":" · 整批未执行 "+withheld)+" · 最长静默 "+maxLocalGap+" 秒"+
            (resumed.isEmpty()?"":" · "+resumed);
    }
    synchronized boolean waitingLocally(){
        long gap=quiet(System.nanoTime());
        maxLocalGap=Math.max(maxLocalGap,gap);
        return gap>=8;
    }
    private void phase(String text){step=new Step(text,System.nanoTime());}
    void network(ModelProvider.Stage state){
        if(!posting.get())return;
        if(state==ModelProvider.Stage.WAITING)phase("已发送，等待模型响应");
        if(state==ModelProvider.Stage.HEADERS)phase("接收模型响应");
        if(state==ModelProvider.Stage.CHECKING)phase("收到结束标记，等待传输结束");
    }
    void received(int n){
        if(n>0){received=System.nanoTime();bytes+=n;}
    }
    private static long seconds(long since){return Math.max(0,(System.nanoTime()-since)/1_000_000_000L);}
    String stage(ModelProvider.Stage transfer){
        var now=step;
        if(transfer==ModelProvider.Stage.OFFLINE)return null;
        if(now==null)return link.stage();
        String label=now.name();
        if(label==null)return null; // editor owns the active tool and approval UI
        if(posting.get()&&transfer!=null){
            if(transfer==ModelProvider.Stage.CHECKING)label="收到结束标记，等待传输结束 · "+bytes+" B";
            if(transfer==ModelProvider.Stage.UPLOAD)label="正在上传请求";
            if(transfer==ModelProvider.Stage.WAITING)label="已发送，等待模型响应";
            if(transfer==ModelProvider.Stage.HEADERS)label=bytes==0?"已连接，等待响应数据":
                "接收响应流 "+bytes+" B · 最近收包 "+seconds(received)+" 秒前";
        }
        if(waitingLocally())return label+" · "+seconds(now.since())+" 秒 · 正在等待本机 SDK 响应";
        return (correcting&&posting.get()?"本批未执行，正在纠正 · ":"")+label+" · 本阶段 "+seconds(now.since())+" 秒";
    }
    int verified(){return verified;}

    // A batch includes every authenticated call, even those still queued for approval.
    // Only the last local return arms the idle bound. No timer owns a tool or a model call.
    private synchronized void returned(CliEndpoint.Write write){
        if(closed.get())return;
        local++;
        phase("工具已返回，正在写出本机回执");
        Step expected=step;
        write.flushed=()->flushed(expected);
        if(++batchLocal==pending.size()&&confirmed<local){
            progressAt=System.nanoTime();
            receiptWatch=new Object();
            scheduleReceipt(receiptWatch,RECEIPT_IDLE);
        }
    }
    private synchronized void flushed(Step expected){
        if(closed.get())return;
        written++;
        if(step!=expected||posting.get())return;
        long now=System.nanoTime();
        maxLocalGap=Math.max(maxLocalGap,quiet(now));
        progressAt=now;
        phase("工具回执已写出，等待 SDK 确认");
    }
    private void scheduleReceipt(Object watch,long nanos){
        var weak=new java.lang.ref.WeakReference<>(this);
        CompletableFuture.delayedExecutor(nanos,TimeUnit.NANOSECONDS).execute(()->{
            var driver=weak.get();
            if(driver!=null)driver.checkReceipt(watch);
        });
    }
    private void checkReceipt(Object watch){
        synchronized(this){
            if(receiptWatch!=watch||closed.get()||posting.get()||confirmed==local)return;
            long now=System.nanoTime();
            long left=RECEIPT_IDLE-(now-Math.max(progressAt,lastFrame));
            if(left>0){scheduleReceipt(watch,left);return;}
            maxLocalGap=Math.max(maxLocalGap,quiet(now));
            problem.compareAndSet(null,"工具已返回，但本机 SDK 静默 90 秒仍未确认回执。已停止，未重发。");
            closed.set(true);
        }
        close();
    }
    // A fully verified final answer has no tool, approval or further model call pending.
    // Bound only the SDK's local confirmation. Never publish an unconfirmed answer.
    private void finalReceipt(){
        phase("已核验最终回复，等待 SDK 确认（上限 45 秒）");
        Step expected=step;
        var weak=new java.lang.ref.WeakReference<>(this);
        CompletableFuture.delayedExecutor(45,TimeUnit.SECONDS).execute(()->{
            var driver=weak.get();
            if(driver!=null)driver.expire(expected);
        });
    }
    private void expire(Step expected){
        if(step!=expected||closed.get()||succeeded)return;
        problem.compareAndSet(null,"已核验模型回复，但 SDK 未在 45 秒内完成确认。已停止，未重发。");
        close();
    }

    DshDriver(Link link){this.link=Objects.requireNonNull(link);}
    public Engine engine(){return Engine.DSH;}
    public String chat(Transport transport,Model model,String guide,String text,List<String> images)throws IOException{
        throw new IOException("DSH_AGENT_ONLY");
    }
    boolean revoked(){return !succeeded&&(closed.get()||link.failure()!=null);}
    String interruption(){
        String why=problem.get();
        if(why==null)why=link.failure();
        if(why!=null)return why;
        var state=step;
        return "DSH 连接中断，未重发。"+(state==null||state.name()==null?"请检查本机 DSH 组件。":"最后阶段 · "+state.name());
    }
    private static void check(boolean valid)throws IOException{if(!valid)throw new IOException("DSH_PROTOCOL");}
    private void active()throws IOException{
        if(closed.get()||Thread.currentThread().isInterrupted())throw new InterruptedIOException();
    }
    private void current()throws IOException{
        active();
        if(host.update()!=null||!host.actions().definitions().equals(menu)){
            problem.compareAndSet(null,"任务上下文或可用工具已变化，请核对当前工程和授权后继续。");
            throw new IOException("DSH_CHANGED");
        }
        active();
    }
    public String run(Host task,Model model,String guide,String text,List<String> images)throws Exception{
        check(running.compareAndSet(false,true));
        try{
            active();
            if(!images.isEmpty())throw new ModelProvider.Failure("DSH 当前仅支持文本，请移除图片。",ModelProvider.Reason.NO_VISION);
            route=DshRoute.valueOf(model.provider());
            if(!link.supports(route))throw new ModelProvider.Failure("DSH 组件或当前账号已变化，请重新核对后发送。",ModelProvider.Reason.INTERRUPTED);
            effort=route.effort(model.effort());
            check(effort!=null&&ApiCatalog.validId(ApiVendor.valueOf(model.provider()),model.id()));
            modelLimit=model.outputTokens();
            // v1 sdk.mjs requires this legacy field even on the direct route, where
            // it is ignored. Only the optional pi-ai extension uses it for models.
            bootstrapTokens=(int)Math.min(8192,modelLimit>0?modelLimit:8192);
            host=task;
            workspace=host.workspace();
            check(!workspace.browserOnly());
            target=workspace.snapshot();
            menu=List.copyOf(host.actions().definitions());
            if(route==DshRoute.DEEPSEEK)wire=new DshWire(model.id(),menu);
            else{
                requests=new DshPiRequest(route.protocol,model.id(),menu);
                replies=new DshPiReply(route.protocol,model.id(),menu);
            }
            prompt="Use only vf MCP tools for this task. Verify state after changing projects. No external files or credentials.\n"+guide+"\n"+text;
            if(wire!=null)prompt="VicoFun MCP naming: "+wire.guidance()+"\n"+prompt;
            ModelProvider.utf8(prompt,Protocol.LIMIT);
            current();
            tools=CliEndpoint.tools(this::dispatch);
            api=wire!=null?CliEndpoint.messages(session,this::message):CliEndpoint.pi(route,model.id(),this::message);
            active();
            try(var socket=link.pair()){
                phase("已连接，等待 SDK 启动");
                socket.setSoTimeout(45000);
                active();
                var bootstrap=obj("model",model.id(),"api",api.port(),"apiToken",api.token,
                    "mcp",tools.port(),"mcpToken",tools.token,
                    "vendor",route.name(),"effort",effort,"maxTokens",bootstrapTokens);
                var out=socket.getOutputStream();
                out.write((bootstrap+"\n").getBytes(UTF_8));out.flush();
                var in=socket.getInputStream();
                for(byte b:"VF DSH 0.4.0-rc.2\n".getBytes(UTF_8))check(in.read()==b);
                current();
                phase("初始化 SDK 和内存会话");
                client=new DshClient(socket,session,model.id(),effort,wire==null?bootstrapTokens:0,this,route);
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
    private void recordUsage(DshWire.Reply reply){
        if(observer!=null&&reply.input()>=0&&reply.output()>=0)observer.usage(reply.input(),reply.cache(),reply.output());
    }
    // The original provider response is checked in full before the SDK can see any bytes.
    // Neither an SDK event nor an MCP bearer authorizes an operation by itself.
    private String message(byte[] bytes)throws Exception{
        try{
            synchronized(this){
                active();
                check(posting.compareAndSet(false,true)&&answer==null);
                receiptWatch=null;
                phase("收到 SDK 的模型请求，正在核对回执");
            }
            for(var c:pending.values())c.recorded.get(5,TimeUnit.SECONDS);
            // Every item in one reply stays bound to the same draft. Only a
            // subsequent, receipt-backed model turn may see an advanced draft.
            if(!pending.isEmpty()&&!workspace.awaitingState())target=workspace.snapshot();
            pending.clear();
            batchLocal=0;
            phase("正在核对工程和模型请求");
            current();
            String original;
            if(wire!=null)original=wire.request(bytes,prompt,effort,client.budget(),modelLimit,receipts);
            else{
                requests.request(bytes,prompt,effort,bootstrapTokens,receipts);
                original=new String(bytes,UTF_8);
            }
            String payload=original,response;
            DshWire.Reply reply;
            for(;;){
                current();
                this.bytes=0;received=0;
                correcting=!payload.equals(original);
                phase("准备发送模型请求");
                var raw=new AtomicReference<String>();
                modelPosts++;
                host.post(payload,value->{
                    if(value==null||!raw.compareAndSet(null,value))throw new IllegalStateException();
                });
                active();
                response=Objects.requireNonNull(raw.get());
                phase("核验完整响应和型号");
                byte[] sse=response.getBytes(UTF_8);
                try{
                    reply=wire!=null?wire.reply(sse):replies.reply(sse);
                    break;
                }catch(DshWire.Rejected rejected){
                    if(wire==null||rejected.usage==null)throw rejected;
                    withheld++;
                    recordUsage(rejected.usage);
                    current();
                    // Reissue this unexecuted model step, never the task or any MCP call.
                    // Per-task cause limits are enforced by DshWire, including across steps.
                    payload=wire.correction(rejected,original);
                    if(payload==null){
                        problem.compareAndSet(null,rejected.hint+" 本批未执行，先前已确认的进度保留。");
                        throw rejected;
                    }
                }
            }
            correcting=false;
            if(wire==null&&!reply.calls().isEmpty())requests.record(reply,replies.metadata(),sdkIds);
            verified++;
            recordUsage(reply);
            current();
            if(reply.calls().isEmpty())answer=reply.text();
            else for(var action:reply.calls())check(pending.putIfAbsent(action.id(),new Candidate(action))==null);
            active();
            posting.set(false);
            if(answer!=null)finalReceipt();
            else phase("已核验模型回复，等待 SDK 分派工具");
            return response;
        }catch(Exception failure){
            problem.compareAndSet(null,failure instanceof ModelProvider.Failure f?f.getMessage():
                failure instanceof DshWire.Rejected refused?refused.hint:
                "DSH_MODEL_MISMATCH".equals(failure.getMessage())?"DSH 未能核实响应型号。型号缺失、不同或未确认的别名都会停止本次工具调用，请选择精确版本。":
                "DSH 请求或响应未通过完整性检查，已停止。");
            close();
            throw failure;
        }
    }
    // A tool can wait for the main thread and SDK events. Never hold the
    // progress monitor across that wait. Keep MCP requests serialized.
    private final Object dispatchLock=new Object();
    private String dispatch(byte[] request,CliEndpoint.Write write)throws Exception{
        synchronized(dispatchLock){
            try{active();return mcp.dispatch(request,menu,(seq,params)->invoke(seq,params,write));}
            catch(Exception bad){
                problem.compareAndSet(null,bad instanceof TimeoutException?"DSH 未按时收到 SDK 的工具调用声明，未执行。":
                    "DSH 工具请求与本轮调用记录不符，已停止。");
                close();throw bad;
            }
        }
    }
    private String invoke(Object seq,JSONObject params,CliEndpoint.Write write)throws Exception{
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
        String rawId=found.call.id();
        String id=sdkIds.get(rawId);
        check(id!=null);
        phase(null);
        host.tool(id,name,Phase.STARTED);
        boolean ok=false;
        try{
            String json=args.toString();
            Workspace.Prepared prepared;
            try{
                prepared=workspace.prepare(target,name,json);
                check(prepared!=null);
            }catch(IOException changed){
                problem.compareAndSet(null,"工具未执行，无法确认当前工程或操作授权。");
                throw changed;
            }
            active();
            Result result;
            try{result=prepared.invoke(host.actions().forCall(id),target,name,json);}
            catch(IOException interrupted){
                problem.compareAndSet(null,"工具执行时中断，未自动重试。请先核对当前工程。");
                throw interrupted;
            }
            active();
            if(!result.images().isEmpty()||result.attachment()!=null)
                result=new Result("This DSH session supports text only. The requested media could not be sent.",true);
            check(receipts.putIfAbsent(rawId,result)==null);
            var content=new JSONArray().put(obj("type","text","text",result.content()));
            ok=!result.error();
            returned(write);
            return obj("jsonrpc","2.0","id",seq,"result",obj("content",content,"isError",!ok)).toString();
        }finally{host.tool(id,name,ok?Phase.COMPLETED:Phase.FAILED);}
    }
    public void call(String id,String name,JSONObject args)throws IOException{
        active();
        var item=pending.get(id);
        try{
            // Gemini may omit IDs. Bind the SDK-generated ID once, only for a unique
            // same-turn candidate with identical arguments. Never use it as authority.
            if(route==DshRoute.GEMINI&&item==null&&id.matches("mcp__vf__"+java.util.regex.Pattern.quote(name)+"_[0-9]{13}_[1-9][0-9]*")){
                for(var c:pending.values())if(c.call.id().startsWith("@gemini-")&&c.call.name().equals(name)&&
                        Protocol.same(c.call.args(),args)){check(item==null);item=c;}
            }
            check(item!=null&&item.call.name().equals(name)&&Protocol.same(item.call.args(),args)&&
                sdkIds.putIfAbsent(item.call.id(),id)==null&&bySdkId.putIfAbsent(id,item)==null&&item.announced.complete(null));
        }
        catch(JSONException bad){throw new IOException("DSH_CALL");}
    }
    public void result(String id,String text,boolean error)throws IOException{
        active();
        var item=bySdkId.remove(id);
        check(item!=null);
        var result=receipts.get(item.call.id());
        check(result!=null&&error==result.error()&&text.equals((error?"Error: ":"")+result.content()));
        synchronized(this){
            active();
            check(item.recorded.complete(null));
            confirmed++;
            if(confirmed==local)receiptWatch=null;
            // An earlier result can arrive during another tool's approval or execution.
            if(!posting.get()&&confirmed==local&&step!=null&&step.name()!=null){
                maxLocalGap=Math.max(maxLocalGap,quiet(System.nanoTime()));
                phase(batchLocal==pending.size()?"工具回执已确认，等待 SDK 下一步":"工具回执已确认，等待 SDK 分派下一项");
            }
        }
    }
    public void settling(){phase("SDK 已确认总结，正在关闭会话");}
    public void failed(){close();}
    public void close(){
        synchronized(this){
            maxLocalGap=Math.max(maxLocalGap,quiet(System.nanoTime()));
            closed.set(true);
            receiptWatch=null;
        }
        for(var c:pending.values()){c.announced.cancel(false);c.recorded.cancel(false);}
        var a=api;if(a!=null)a.close();
        var t=tools;if(t!=null)t.close();
        var c=client;if(c!=null)c.close();
        link.close();
    }
}
