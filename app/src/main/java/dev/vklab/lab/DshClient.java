package dev.vklab.lab;

import java.io.*;
import java.math.BigDecimal;
import java.net.Socket;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;
import static java.nio.charset.StandardCharsets.UTF_8;

/** One paired SDK stream, one in-memory session, one prompt. No query, resume or approval RPCs.
 * Session events corroborate the separately checked provider stream. They never authorize an operation. */
final class DshClient implements AutoCloseable {
    interface Events {
        void call(String id,String name,JSONObject args)throws IOException;
        void result(String id,String text,boolean error)throws IOException;
        default void settling(){}
        default void activity(){}
        void failed();
    }
    // Match sdk.mjs streamIdleTimeoutMs. A pending tool may wait for a human decision.
    private static final int MODEL_IDLE_MS=900_000;
    private static final String PREFIX="mcp__vf__";
    private final String provider,protocol;
    private final Socket socket;
    private final String session,model,effort;
    private final int maxTokens;
    // Zero requests native adapter defaults on the direct route. The session
    // header and the HTTP payload travel on independent local channels.
    private final CompletableFuture<Integer> configuredBudget=new CompletableFuture<>();
    int budget()throws Exception{return configuredBudget.get(45,TimeUnit.SECONDS);}
    private final Events events;
    private final AtomicBoolean used=new AtomicBoolean(),closed=new AtomicBoolean();
    private BufferedInputStream input;
    private final Map<String,JSONObject> declared=new HashMap<>();
    private final Set<String> seen=new HashSet<>(),pending=new HashSet<>();
    private int serial,step,seq=-1;
    private boolean started,inStep,answered,hasTools,header,completed;
    private String receipt,userMessage,answer;

    DshClient(Socket socket,String session,String model,String effort,int maxTokens,Events events){
        this(socket,session,model,effort,maxTokens,events,DshRoute.DEEPSEEK);
    }
    DshClient(Socket socket,String session,String model,String effort,int maxTokens,Events events,DshRoute route){
        provider=route==DshRoute.DEEPSEEK?"deepseek-official":"vfroute";
        protocol=route.protocol;
        this.socket=socket;this.session=session;this.model=model;this.effort=effort;
        this.maxTokens=maxTokens;this.events=events;
    }

    private static void require(boolean ok)throws IOException{
        if(!ok)throw new IOException("DSH_PROTOCOL");
    }
    private void active()throws IOException{
        if(closed.get()||Thread.currentThread().isInterrupted())throw new InterruptedIOException("DSH_CANCELLED");
    }
    private static int number(Object value)throws IOException{
        if(value instanceof Number n)try{return new BigDecimal(n.toString()).intValueExact();}
        catch(ArithmeticException ignored){}
        throw new IOException("DSH_NUMBER");
    }
    private static String string(JSONObject row,String key)throws IOException{
        if(row.opt(key) instanceof String s&&!s.isBlank())return s;
        throw new IOException("DSH_STRING");
    }

    String run(String prompt)throws Exception{
        require(used.compareAndSet(false,true));
        try{
            active();
            input=new BufferedInputStream(socket.getInputStream());
            var options=obj("provider",provider,"model",model,"cwd",".");
            if(maxTokens>0)options.put("maxTokens",maxTokens);
            else require(maxTokens==0&&protocol.isEmpty());
            if(!effort.isEmpty())options.put("reasoningEffort",effort);
            var startup=rpc("initialize",options,45);
            require("deepseek-harness-sdk-runtime".equals(startup.getJSONObject("serverInfo").opt("name")));
            receipt=string(rpc("session/prompt",obj("sessionId",session,"timeZone","UTC",
                "contentBlocks",new JSONArray().put(obj("type","text","text",prompt))),45),"messageId");
            require(userMessage==null||receipt.equals(userMessage));
            require(rpc("session/wait",obj("sessionId",session),0).length()==0&&completed);
            events.settling();
            require(rpc("shutdown",obj(),8).length()==0);
            active();
            require(stop(false));
            return answer;
        }catch(IOException io){throw io;}
        catch(Exception bad){throw new IOException("DSH_PROTOCOL");}
        finally{close();}
    }

    private JSONObject rpc(String method,JSONObject params,int deadline)throws Exception{
        active();
        int id=++serial;
        byte[] bytes=(obj("jsonrpc","2.0","id",id,"method",method,"params",params)+"\n").getBytes(UTF_8);
        require(bytes.length<=Protocol.LIMIT);
        // Include a stalled prompt write in the deadline. Human approvals are owned by the host.
        var timer=new CompletableFuture<Void>();
        if(deadline>0)timer.orTimeout(deadline,TimeUnit.SECONDS).whenComplete((v,e)->{if(e!=null)close();});
        try{
            var out=socket.getOutputStream();
            out.write(bytes);out.flush();
            while(true){
                active();
                socket.setSoTimeout(deadline==0&&pending.isEmpty()?MODEL_IDLE_MS:0);
                var frame=read();
                active();
                require("2.0".equals(frame.opt("jsonrpc"))&&!frame.has("error"));
                if(frame.has("id")){
                    require(!frame.has("method")&&!frame.has("params")&&number(frame.opt("id"))==id);
                    var result=frame.getJSONObject("result");
                    events.activity();
                    return result;
                }
                require(!frame.has("result")&&(id==2||id==3));
                var data=frame.getJSONObject("params");
                require(session.equals(data.opt("sessionId")));
                if("session.status".equals(frame.opt("method"))){
                    require("idle".equals(data.opt("status"))||(!completed&&"running".equals(data.opt("status"))));
                }else{
                    require("session.event".equals(frame.opt("method"))&&!completed);
                    event(data.getJSONObject("event"));
                    events.activity();
                }
            }
        }finally{timer.complete(null);}
    }

    private JSONObject read()throws Exception{
        var frame=new ByteArrayOutputStream();
        for(int b;(b=input.read())!=-1;){
            if(b=='\n'){
                var data=java.nio.ByteBuffer.wrap(frame.toByteArray());
                return ApiReply.strict(UTF_8.newDecoder().decode(data).toString());
            }
            require(frame.size()<Protocol.LIMIT);
            frame.write(b);
        }
        throw new EOFException("DSH_EOF");
    }

    private void event(JSONObject event)throws Exception{
        int next=number(event.opt("seq"));
        require(next==seq+1);
        seq=next;
        String type=string(event,"type");
        var row=event.getJSONObject("data");
        switch(type){
            case "agent/inbox/spliced","system/message" -> {}
            case "request/context" -> require(inStep&&!answered&&model.equals(row.opt("model"))&&
                provider.equals(row.opt("provider")));
            case "turn/start" -> {require(!started&&number(row.opt("turn"))==1);started=true;}
            case "step/start" -> {
                require(started&&!inStep&&(step==0||hasTools)&&number(row.opt("turn"))==1&&
                    number(row.opt("step"))==step+1);
                step++;inStep=true;answered=hasTools=false;
            }
            case "user/message" -> {
                require(inStep&&step==1&&userMessage==null&&"user".equals(row.opt("role")));
                userMessage=string(row,"id");
                require(receipt==null||receipt.equals(userMessage));
            }
            case "request/header" -> {
                var config=row.getJSONObject("header").getJSONObject("config");
                int budget=number(config.opt("maxTokens"));
                require(inStep&&!answered&&model.equals(config.opt("model"))&&provider.equals(config.opt("provider"))&&
                    (effort.isEmpty()?!config.has("reasoningEffort"):effort.equals(config.opt("reasoningEffort")))&&
                    budget>0&&(maxTokens==0||budget==maxTokens));
                require(configuredBudget.complete(budget)||configuredBudget.getNow(0)==budget);
                header=true;
            }
            case "turn/end" -> {
                require(started&&!inStep&&answered&&!hasTools&&answer!=null&&!answer.isBlank()&&
                    number(row.opt("turn"))==1&&"completed".equals(row.getJSONObject("reason").opt("kind")));
                completed=true;
            }
            default -> {
                require(inStep&&number(row.opt("turn"))==1&&number(row.opt("step"))==step);
                switch(type){
                    case "assistant/message" -> assistant(row.getJSONObject("message"));
                    case "tool/call" -> call(row);
                    case "tool/result" -> result(row.getJSONObject("message"));
                    case "step/end" -> {
                        require(answered&&declared.isEmpty()&&pending.isEmpty());
                        inStep=false;
                    }
                    default -> throw new IOException("DSH_EVENT");
                }
            }
        }
    }

    private void assistant(JSONObject message)throws Exception{
        var source=message.getJSONObject("source");
        require(header&&!answered&&receipt!=null&&receipt.equals(userMessage)&&"assistant".equals(message.opt("role"))&&
            provider.equals(source.opt("provider"))&&model.equals(source.opt("model")));
        var replay=source.getJSONObject("replayState").getJSONObject("response");
        require(model.equals(replay.opt("model"))&&(!replay.has("responseModel")||model.equals(replay.opt("responseModel"))));
        if(!protocol.isEmpty())require("pi-ai".equals(replay.opt("kind"))&&protocol.equals(replay.opt("api"))
            &&provider.equals(replay.opt("provider")));
        answered=true;
        var text=new StringBuilder();
        var blocks=message.getJSONArray("content");
        for(int i=0;i<blocks.length();i++){
            var block=blocks.getJSONObject(i);
            switch(string(block,"type")){
                case "reasoning" -> {} // Private reasoning is never projected into the editor.
                case "text" -> {require(block.opt("text") instanceof String);text.append(block.getString("text"));}
                case "tool-call" -> {
                    String id=string(block,"id");
                    require(seen.add(id)&&string(block,"name").startsWith(PREFIX));
                    declared.put(id,block);
                }
                default -> throw new IOException("DSH_BLOCK");
            }
        }
        hasTools=!declared.isEmpty();
        answer=hasTools?null:text.toString();
    }
    private void call(JSONObject row)throws Exception{
        String id=string(row,"callId"),name=string(row,"name"),args=string(row,"arguments");
        var block=declared.remove(id);
        require(block!=null&&name.equals(block.opt("name"))&&name.length()>PREFIX.length()&&
            args.equals(block.opt("arguments"))&&pending.add(id)&&UTF_8.newEncoder().canEncode(args));
        var parsed=McpServer.parse(args.getBytes(UTF_8));
        require(parsed!=null);
        active();
        events.call(id,name.substring(PREFIX.length()),parsed);
    }
    private void result(JSONObject message)throws Exception{
        String id=string(message,"toolCallId");
        var blocks=message.getJSONArray("content");
        var source=message.getJSONObject("source");
        require("tool".equals(source.opt("kind"))&&id.equals(source.opt("callId"))&&pending.remove(id)&&
            "tool".equals(message.opt("role"))&&message.opt("isError") instanceof Boolean&&
            blocks.length()==1&&"text".equals(blocks.getJSONObject(0).opt("type"))&&
            blocks.getJSONObject(0).opt("text") instanceof String);
        active();
        events.result(id,blocks.getJSONObject(0).getString("text"),message.getBoolean("isError"));
    }

    private boolean stop(boolean failed){
        if(!closed.compareAndSet(false,true))return false;
        configuredBudget.cancel(false);
        try{if(failed)events.failed();}
        finally{try{socket.close();}catch(IOException ignored){}}
        return true;
    }
    @Override public void close(){stop(true);}
}
