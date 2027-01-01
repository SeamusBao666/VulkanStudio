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
    private final java.util.function.BooleanSupplier hasViewport;
    private final List<String> slots;
    private volatile boolean closed;
    private ToolMenu menu;
    Set<String> localTools;
    private boolean onlyPages,pages,withDevice;
    private volatile java.util.function.BooleanSupplier canResume=()->false;
    synchronized void configureBrowser(boolean onlyPages,boolean pages){
        configureBrowser(onlyPages,pages,()->false);
    }
    synchronized void configureBrowser(boolean onlyPages,boolean pages,java.util.function.BooleanSupplier canResume){
        this.canResume=canResume;
        this.onlyPages=onlyPages;
        this.pages=pages;
        menu=null;
    }
    synchronized ToolMenu menu(){
        // A browser session can become active during a task. That never grants ADB tools.
        boolean current=!pages&&hasViewport.getAsBoolean();
        if(menu==null||withDevice!=current){
            var catalog=StudioActionSchema.agentTools(onlyPages,pages,current,slots);
            if(localTools!=null)catalog=catalog.stream().filter(d->localTools.contains(d.name())).toList();
            menu=new ToolMenu(catalog);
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
        this.slots=slots==null?null:List.copyOf(slots);
        this.hasViewport=hasViewport;
        this.preview=preview;
        this.main=main;
        this.dispatch=dispatch;
    }
    @Override public List<AgentDriver.Definition> definitions(){
        var all=menu().definitions;
        if(localTools!=LocalLlama.SHORT_TOOLS)return all;
        // Required fields plus the existing read/list cursors. No new routes or privileges.
        return all.stream().map(LocalLlama::shortDefinition).toList();
    }

    @Override public AgentDriver.Result call(String name,String arguments)throws IOException{
        if(closed||Thread.currentThread().isInterrupted())throw new CancellationException();
        final JSONObject command;
        try{
            if(name==null||arguments==null)throw new IOException("无效工具参数");
            var args=StudioActionSchema.arguments(arguments,name);
            String action=menu().resolve(name,args);
            if(localTools==LocalLlama.SHORT_TOOLS){
                var definition=definitions().stream().filter(d->d.name().equals(name)).findFirst().orElseThrow();
                var fields=new JSONObject(definition.inputSchema()).getJSONObject("properties");
                // arguments() has already bound the action and rejects a duplicate from the model.
                for(var keys=args.keys();keys.hasNext();){
                    String field=keys.next();
                    if(!field.equals("action")&&!fields.has(field))
                        throw new IOException("Unexpected field for "+name);
                }
            }
            String op=StudioActionSchema.canonical(action);
            boolean page=StudioActionSchema.browsing(action);
            // An initial browser_view asks Studio for the selected tab. Validate the
            // original input before mapping it to the same admission as target=current.
            boolean resume=page&&action.equals("browser_view")&&!hasViewport.getAsBoolean()&&canResume.getAsBoolean();
            if(!resume&&StudioActionSchema.device(op)&&!hasViewport.getAsBoolean())
                throw new IOException(page?"请先使用 browser_open 打开一个公开网页":"设备授权已失效");
            var valid=StudioActionSchema.validate(args.put("action",op),page?StudioActionSchema.WEB_SLOT:slots);
            command=resume?Protocol.obj("action","browser_open","target","current"):valid;
        }catch(Exception invalid){
            String reason=invalid.getClass()==IOException.class?invalid.getMessage():"无效工具参数";
            if(localTools!=null&&"read".equals(name))reason+=" "+LocalLlama.READ_HINT;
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
