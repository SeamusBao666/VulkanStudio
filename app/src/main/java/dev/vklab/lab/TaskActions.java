package dev.vklab.lab;

import android.os.Handler;
import org.json.JSONObject;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BiConsumer;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Direct, private action calls for a single authorized StudioOperator session. */
final class TaskActions implements AgentDriver.Actions,AutoCloseable {
    private final Handler main;
    private final BiConsumer<JSONObject,LocalBridge.Reply> dispatch;
    private final Set<LocalBridge.Pending> pending=ConcurrentHashMap.newKeySet();
    interface Preview { boolean attach(JSONObject details,byte[] png)throws IOException; }
    private final Preview preview;
    private final BiConsumer<String,ToolSummary> summaries;
    private final java.util.function.BooleanSupplier hasViewport;
    private final List<String> slots;
    private volatile boolean closed;
    private ToolMenu menu;
    private final LocalContext.Budget budget;
    private boolean onlyPages,pages,withDevice;
    private volatile boolean vision=true;
    private volatile java.util.function.BooleanSupplier canResume=()->false;
    synchronized void configureBrowser(boolean onlyPages,boolean pages){
        configureBrowser(onlyPages,pages,()->false);
    }
    synchronized void configureBrowser(boolean onlyPages,boolean pages,java.util.function.BooleanSupplier canResume){
        configureBrowser(onlyPages,pages,canResume,true);
    }
    synchronized void configureBrowser(boolean onlyPages,boolean pages,java.util.function.BooleanSupplier canResume,boolean vision){
        this.vision=vision;
        this.canResume=canResume;
        this.onlyPages=onlyPages;
        this.pages=pages;
        menu=null;
    }
    synchronized ToolMenu menu(){
        // A browser session can become active during a task. That never grants ADB tools.
        boolean current=!pages&&hasViewport.getAsBoolean();
        if(menu==null||withDevice!=current){
            var catalog=StudioActionSchema.agentTools(onlyPages,pages,current,slots,vision);
            menu=new ToolMenu(budget.project(catalog));
            withDevice=current;
        }
        return menu;
    }

    TaskActions(Handler main,BiConsumer<JSONObject,LocalBridge.Reply> dispatch){
        this(main,dispatch,(details,png)->true);
    }
    TaskActions(Handler main,BiConsumer<JSONObject,LocalBridge.Reply> dispatch,Preview preview){
        this(main,dispatch,preview,()->false);
    }
    TaskActions(Handler main,BiConsumer<JSONObject,LocalBridge.Reply> dispatch,Preview preview,
                java.util.function.BooleanSupplier hasViewport){
        this(main,dispatch,preview,hasViewport,null);
    }
    TaskActions(Handler main,BiConsumer<JSONObject,LocalBridge.Reply> dispatch,Preview preview,
                java.util.function.BooleanSupplier hasViewport,List<String> slots){
        this(main,dispatch,preview,hasViewport,slots,LocalContext.Budget.FULL);
    }
    TaskActions(Handler main,BiConsumer<JSONObject,LocalBridge.Reply> dispatch,Preview preview,
                java.util.function.BooleanSupplier hasViewport,List<String> slots,LocalContext.Budget budget){
        this(main,dispatch,preview,hasViewport,slots,budget,(id,summary)->{});
    }
    TaskActions(Handler main,BiConsumer<JSONObject,LocalBridge.Reply> dispatch,Preview preview,
                java.util.function.BooleanSupplier hasViewport,List<String> slots,LocalContext.Budget budget,
                BiConsumer<String,ToolSummary> summaries){
        this.summaries=summaries;
        this.budget=Objects.requireNonNull(budget);
        this.slots=slots==null?null:List.copyOf(slots);
        this.hasViewport=hasViewport;
        this.preview=preview;
        this.main=main;
        this.dispatch=dispatch;
    }
    @Override public List<AgentDriver.Definition> definitions(){
        return menu().definitions;
    }

    JSONObject bind(String name,String arguments)throws Exception{
        var command=menu().bind(name,arguments,slots,hasViewport.getAsBoolean(),canResume.getAsBoolean());
        String op=command.optString("action");
        if(!vision&&StudioActionSchema.device(op)&&!StudioActionSchema.textPage(op,command))
            throw new IOException("纯文本任务只能使用最新网页控件编号");
        if(budget.compact())budget.checkFields(definitions(),name,command);
        return command;
    }
    @Override public AgentDriver.Actions forCall(String id){
        // SDK queries may finish out of order. Never use a shared "last ID" or thread local.
        return new AgentDriver.Actions(){
            @Override public List<AgentDriver.Definition> definitions(){return TaskActions.this.definitions();}
            @Override public AgentDriver.Result call(String name,String arguments)throws IOException{
                return TaskActions.this.call(name,arguments,id);
            }
        };
    }
    @Override public AgentDriver.Result call(String name,String arguments)throws IOException{
        return call(name,arguments,null);
    }
    AgentDriver.Result invalid(String name,Exception invalid){
        String reason=invalid.getClass()==IOException.class?invalid.getMessage():"无效工具参数";
        if(budget.compact()&&"read".equals(name))reason+=" "+LocalContext.READ_HINT;
        return new AgentDriver.Result(reason,true);
    }
    private AgentDriver.Result call(String name,String arguments,String id)throws IOException{
        if(closed||Thread.currentThread().isInterrupted())throw new CancellationException();
        final JSONObject command;
        try{
            command=bind(name,arguments);
        }catch(Exception invalid){
            return invalid(name,invalid);
        }
        var reply=new LocalBridge.Pending(main,this,()->!closed);
        if(id!=null)reply.onSummary(summary->summaries.accept(id,summary));
        pending.add(reply);
        try{
            if(closed||!reply.post(p->dispatch.accept(command,p)))throw new CancellationException();
            // Waiting for an approval, foreground or answer is governed by this task.
            Object raw=reply.value.get();
            if(closed||Thread.currentThread().isInterrupted())throw new CancellationException();
            if(raw instanceof AgentDriver.Result reviewed){
                if(!name.equals("web_fetch")||reviewed.attachment()==null)throw new IOException("附件不可用");
                return reviewed;
            }
            if(raw instanceof JSONObject data){
                // A finished execution_status reports the program's outcome, including failed builds.
                boolean report="execution_status".equals(command.opt("action"))&&"finished".equals(data.opt("phase"));
                boolean failed=data.has("error")||!report&&"error".equals(data.opt("status"));
                return new AgentDriver.Result(data.toString(),failed);
            }
            // Use the same PNG ownership, size checks and background encoding as the bridge.
            LocalBridge.Result result=reply.resolve(raw,true);
            if(closed||Thread.currentThread().isInterrupted())throw new CancellationException();
            if(result.png){
                var metadata=result.details==null?new JSONObject():result.details;
                boolean send=preview.attach(metadata,result.bytes);
                if(closed||Thread.currentThread().isInterrupted())throw new CancellationException();
                return new AgentDriver.Result(metadata.toString(),send?
                    List.of("data:image/png;base64,"+Base64.getEncoder().encodeToString(result.bytes)):List.of(),false);
            }
            return new AgentDriver.Result(new String(result.bytes,UTF_8),result.code!=200);
        }catch(LocalBridge.Problem failed){
            return new AgentDriver.Result(failed.getMessage(),true);
        }catch(InterruptedException cancelled){
            Thread.currentThread().interrupt();
            throw new CancellationException();
        }catch(ExecutionException failed){
            throw new IOException("任务已结束");
        }finally{
            pending.remove(reply);
            reply.finish();
        }
    }
    // Only the built-in task owns this Pending. Never add binary files to the external bridge protocol.
    void reviewed(LocalBridge.Reply target,JSONObject details,AgentDriver.Attachment file){
        if(target instanceof LocalBridge.Pending reply&&pending.contains(reply)&&reply.active())
            reply.value.complete(new AgentDriver.Result(details.toString(),List.of(),false,file));
        else target.error("附件授权已失效");
    }
    @Override public void close(){
        closed=true;
        pending.forEach(reply->reply.value.cancel(false));
    }
}
