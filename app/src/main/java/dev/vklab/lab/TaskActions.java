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
    private final java.util.function.BooleanSupplier device;
    private final List<String> slots;
    private volatile boolean closed;
    private ToolMenu menu;
    private boolean lab,onlyPages,pages,withDevice;
    synchronized void lab(boolean onlyPages,boolean pages){
        this.lab=true;
        this.onlyPages=onlyPages;
        this.pages=pages;
        menu=null;
    }
    synchronized ToolMenu menu(){
        // A browser session can become active during a task. That never grants ADB tools.
        boolean current=!pages&&device.getAsBoolean();
        if(menu==null||withDevice!=current){
            menu=new ToolMenu(lab?StudioActionSchema.labTools(onlyPages,pages,current,slots):
                StudioActionSchema.builtIn(current,slots));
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
                java.util.function.BooleanSupplier device){
        this(main,dispatch,preview,device,null);
    }
    TaskActions(Handler main,BiConsumer<JSONObject,LocalBridge.Reply> dispatch,Preview preview,
                java.util.function.BooleanSupplier device,List<String> slots){
        this.slots=slots==null?null:List.copyOf(slots);
        this.device=device;
        this.preview=preview;
        this.main=main;
        this.dispatch=dispatch;
    }
    @Override public List<AgentDriver.Definition> definitions(){
        return menu().definitions;
    }

    @Override public AgentDriver.Result call(String name,String arguments)throws IOException{
        if(closed||Thread.currentThread().isInterrupted())throw new CancellationException();
        final JSONObject command;
        try{
            if(name==null||arguments==null)throw new IOException("无效工具参数");
            var args=StudioActionSchema.arguments(arguments,name);
            String action=menu().resolve(name,args);
            String op=StudioActionSchema.canonical(action);
            boolean page=StudioActionSchema.browsing(action);
            if(StudioActionSchema.device(op)&&!device.getAsBoolean())
                throw new IOException(page?"请先使用 browser_open 打开一个公开网页":"设备授权已失效");
            command=StudioActionSchema.validate(args.put("action",op),page?StudioActionSchema.WEB_SLOT:slots);
        }catch(Exception invalid){
            String reason=invalid.getClass()==IOException.class?invalid.getMessage():"无效工具参数";
            return new AgentDriver.Result(reason,true);
        }
        var reply=new LocalBridge.Pending(main,this,()->!closed);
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
            if(raw instanceof JSONObject data)
                return new AgentDriver.Result(data.toString(),"error".equals(data.opt("status"))||data.has("error"));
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
