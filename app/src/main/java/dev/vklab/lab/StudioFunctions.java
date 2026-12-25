package dev.vklab.lab;

import android.app.AlertDialog;
import android.widget.CheckBox;
import android.app.appfunctions.*;
import android.app.appsearch.GenericDocument;
import android.content.pm.SigningInfo;
import android.os.*;
import android.view.View;
import java.util.Set;
import org.json.JSONObject;
import static dev.vklab.lab.Protocol.obj;
import static android.app.appfunctions.AppFunctionException.*;

/** Android 16 platform endpoint. No generic command forwarding or implicit grants. */
@android.annotation.TargetApi(36)
public final class StudioFunctions extends AppFunctionService {
    static final String PREFIX="dev.vklab.lab.StudioFunctions#",STATE=PREFIX+"state";
    static String guide(String packageName){
        return SharePrompt.INTRO+"Android AppFunctions · "+packageName+"\n标识前缀 "+PREFIX+
            "\nstate() · listFiles([offset]) · readFile(path,[offset]) · listSkills([offset]) · readSkill(name,[path],[offset]) 仅用户开放的文档或 Skill · diagnostics([offset]) · edit(path,old,text)"+
            "\n参数为字符串，offset 为从 0 开始的 Long。edit 仅替换唯一匹配，每段最多 1200 字符。"+
            "\nui(action,[target],[text],[value]) 先 ui_list，再按返回的 action 和 target 单次 ui_click、ui_long、ui_input(text)、ui_scroll(value 为 Long 1 或 -1)。"+
            "\ntap(x,y,[endX,endY],[durationMs],[x2,y2],[endX2,endY2]) 单独授权操作运行中的平面视口。参数均为 Long，坐标从左上 0,0 到右下 1000,1000，第二指可选，时长 40 到 5000 毫秒。sent 仅表示已发送，可用 diagnostics 查询游戏日志。"+
            "返回 JSON 字符串，environment 说明开发环境。仅可调用上述接口。Studio 须在前台。按调用方和功能授权，可勾选合并授权四项读取，切后台或更换工程失效，手动模式另确认高风险操作。跨应用须获平台授权。"+AgentLimits.GUIDE;
    }
    private static final Set<String> FUNCTIONS=Set.of(STATE,PREFIX+"listFiles",PREFIX+"readFile",PREFIX+"diagnostics",PREFIX+"edit",PREFIX+"ui",PREFIX+"tap",PREFIX+"listSkills",PREFIX+"readSkill");
    private static final Set<String> READS=Set.of(STATE,PREFIX+"listFiles",PREFIX+"readFile",PREFIX+"diagnostics");
    private record Call(JSONObject action,String title,String detail){}
    private static String string(GenericDocument args,String key)throws Exception{
        if(!(args.getProperty(key) instanceof String[] values)||values.length!=1||values[0].length()>1200||
                values[0].codePoints().anyMatch(c->Character.getType(c)==Character.FORMAT))throw new IllegalArgumentException();
        return values[0];
    }
    private static Call parse(String id,GenericDocument args)throws Exception{
        JSONObject command;
        String detail,title;
        var names=new java.util.HashSet<>(args.getPropertyNames());
        String name=id.substring(PREFIX.length());
        switch(name){
            case "state" -> {
                command=obj("action","state");title="允许读取工程状态？";detail="工程名、文件名、运行和视口状态，不含源码。";
            }
            case "listSkills" -> {
                command=obj("action","skill_list");title="允许查询 Skill？";detail="仅已选为外置 AI 可读的文档和 Skill 简介。";
            }
            case "readSkill" -> {
                names.remove("name");
                String key=string(args,"name");
                command=obj("action","skill_read","name",key);
                if(names.remove("path"))command.put("path",string(args,"path"));
                title="允许读取 Skill？";detail="仅用户已开放的正文或参考资料。\n"+key+" · "+command.optString("path");
            }
            case "listFiles" -> {
                command=obj("action","list");title="允许列出文件？";detail="当前工程的文件名和目录名。";
            }
            case "diagnostics" -> {
                command=obj("action","log","limit",1800);title="允许读取日志？";detail="最多 1800 字符，可能包含输入、诊断和部分源码。";
            }
            case "tap" -> {
                command=obj("action","tap");
                for(String field:Set.of("x","y","endX","endY","durationMs","x2","y2","endX2","endY2")){
                    if(!names.remove(field))continue;
                    if(!(args.getProperty(field) instanceof long[] values)||values.length!=1)throw new IllegalArgumentException();
                    command.put(field,Math.toIntExact(values[0]));
                }
                title="允许试玩当前工程？";
                detail="可在运行中的平面视口内模拟单指或双指点按、长按和拖动。不能用它操作编辑器、弹窗或系统界面。";
            }
            case "ui" -> {
                String op=string(args,"action");
                if(!Set.of("ui_list","ui_click","ui_long","ui_input","ui_scroll").contains(op))throw new IllegalArgumentException();
                command=obj("action",op);names.remove("action");
                for(String field:Set.of("target","text"))if(names.remove(field))command.put(field,string(args,field));
                if(names.remove("value")){
                    if(!(args.getProperty("value") instanceof long[] values)||values.length!=1||
                        (values[0]!=1&&values[0]!=-1))throw new IllegalArgumentException();
                    command.put("value",values[0]);
                }
                title="授权操作 Studio 界面？";
                detail="可操作按钮和应用弹窗，包括编译运行和丢弃未保存内容。编译前会保存整个当前工程、更新同名存档。图形和 Spatial 程序可读写应用文件并联网。仅授权可信调用方。";
            }
            case "readFile","edit" -> {
                names.remove("path");
                String path=string(args,"path");
                if(!Project.deviceFileName(path)||Project.binaryFile(path))throw new IllegalArgumentException();
                if(name.equals("edit")){
                    String old=string(args,"old"),text=string(args,"text");
                    if(old.isEmpty())throw new IllegalArgumentException();
                    names.remove("old");names.remove("text");
                    command=obj("action","edit","path",path,"old",old,"text",text);
                    title="确认修改草稿？";
                    detail="仅替换唯一匹配，不保存或运行。\n\n文件  "+path+"\n\n原文\n"+old+"\n\n替换为\n"+(text.isEmpty()?"（删除原文）":text);
                }else{
                    command=obj("action","read","path",path,"limit",1800);
                    title="允许读取源码？";detail="文件  "+path+"，最多 1800 字符。";
                }
            }
            default -> throw new IllegalArgumentException();
        }
        if(names.remove("offset")){
            if(!(args.getProperty("offset") instanceof long[] values)||values.length!=1||values[0]<0||
                    values[0]>Integer.MAX_VALUE)throw new IllegalArgumentException();
            command.put("offset",values[0]);
            detail+="\n起始位置  "+values[0];
        }
        if(!names.isEmpty())throw new IllegalArgumentException();
        return new Call(StudioActions.parse(command.toString()),title,detail);
    }
    private static StudioActivity visible;
    private static AlertDialog pending;
    private static boolean touching;
    // The platform supplies caller. Never accept an identity or approval mode from parameters.
    private record Scope(String caller,String function){}
    private static final java.util.Map<Scope,Boolean> allowed=new java.util.HashMap<>();
    private static Object generation=new Object();
    // Permissions remain scoped per function. Limits span all functions of one
    // caller in this foreground/project, so changing functions cannot reset them.
    private static final java.util.Map<String,TaskBudget> tasks=new java.util.HashMap<>();
    static TaskBudget budget(Object caller){
        return caller instanceof Scope scope&&allowed.containsKey(scope)&&scope.function.equals(PREFIX+"ui")
            ?tasks.get(scope.caller):null;
    }
    static boolean valid(TaskBudget task){return tasks.containsValue(task);}
    private static void end(String caller,TaskBudget task){
        if(tasks.remove(caller,task))allowed.keySet().removeIf(scope->scope.caller.equals(caller));
    }
    static void revoke(){
        generation=new Object();allowed.clear();tasks.clear();
        if(visible!=null)visible.controls.clear();
        if(pending!=null)pending.cancel();
    }
    static void enter(StudioActivity a){
        if(a!=visible)revoke();
        visible=a;
    }
    static void leave(StudioActivity a){
        if(visible==a){
            visible=null;
            revoke();
        }
    }
    @Override public void onExecuteFunction(ExecuteAppFunctionRequest request,String caller,SigningInfo signing,
            CancellationSignal cancel,OutcomeReceiver<ExecuteAppFunctionResponse,AppFunctionException> reply){
        new Handler(Looper.getMainLooper()).post(()->{
            if(cancel.isCanceled()){reply.onError(new AppFunctionException(ERROR_CANCELLED,"已取消"));return;}
            if(!FUNCTIONS.contains(request.getFunctionIdentifier())||!getPackageName().equals(request.getTargetPackageName())){
                reply.onError(new AppFunctionException(ERROR_FUNCTION_NOT_FOUND,"未知操作"));return;
            }
            Call call;
            try{call=parse(request.getFunctionIdentifier(),request.getParameters());}
            catch(Exception invalid){reply.onError(new AppFunctionException(ERROR_INVALID_ARGUMENT,"参数无效"));return;}
            StudioActivity a=visible;
            if(a==null||pending!=null||touching||!a.acceptsFunction()){
                reply.onError(new AppFunctionException(ERROR_DENIED,a==null?
                    "STUDIO_BACKGROUND · 等待用户回到 Studio，重新申请本次前台访问，请勿自动重放操作":"Studio 正忙或有其他控制会话"));return;
            }
            Handler main=new Handler(Looper.getMainLooper());
            Project approved=a.current().copy();
            var scope=new Scope(caller,request.getFunctionIdentifier());
            Object epoch=generation;
            TaskBudget prior=tasks.get(caller);
            AgentLimits limits=prior==null?new AgentLimits(a):prior.limits;
            if(prior!=null&&prior.expired()){
                end(caller,prior);
                reply.onError(new AppFunctionException(ERROR_DENIED,"已到任务时长上限，需要重新授权"));return;
            }
            boolean ui=scope.function().equals(PREFIX+"ui");
            boolean tap=scope.function().equals(PREFIX+"tap");
            Object run=tap?a.previewRun():null;
            if(tap&&run==null){
                reply.onError(new AppFunctionException(ERROR_DENIED,"平面视口未运行或已暂停"));return;
            }
            if(ui&&!"ui_list".equals(call.action().optString("action"))&&
                    (!allowed.containsKey(scope)||!a.controls.owns(call.action(),scope))){
                reply.onError(new AppFunctionException(ERROR_DENIED,"请重新获取目标"));return;
            }
            String warning=ui?a.controls.warning(call.action()):
                "edit".equals(call.action().optString("action"))&&StudioActions.clearsFile(approved,call.action())?"清空文件？":null;
            boolean once=a.approvalMode()==Approval.MANUAL&&warning!=null;
            var reads=new CheckBox(a);
            reads.setText("同时允许读取本工程状态、文件列表、源码和日志");
            reads.setFilterTouchesWhenObscured(true);
            var library=new CheckBox(a);
            library.setFilterTouchesWhenObscured(true);
            library.setText("允许访问本地存档和管理标签");
            Runnable perform=()->{
                if(cancel.isCanceled()){reply.onError(new AppFunctionException(ERROR_CANCELLED,"已取消"));return;}
                if(a!=visible||epoch!=generation||tasks.get(caller)!=prior||touching||!a.acceptsFunction()
                        ||!a.unchanged(approved)||tap&&a.previewRun()!=run){
                    reply.onError(new AppFunctionException(ERROR_DENIED,"工程或权限已变化"));return;
                }
                var task=prior==null?new TaskBudget(limits):prior;
                String blocked=task.beginStep();
                if(blocked!=null){
                    end(caller,task);
                    reply.onError(new AppFunctionException(ERROR_DENIED,blocked+"，需要重新授权"));return;
                }
                boolean access=ui&&allowed.getOrDefault(scope,library.isChecked());
                java.util.function.Consumer<JSONObject> complete=data->{
                    String reason=task.externalResult(call.action.optString("action"),OperatorContext.command(call.action),data,a.building());
                    if(reason!=null){
                        end(caller,task);
                        reply.onError(new AppFunctionException(ERROR_DENIED,reason+"，需要重新授权"));return;
                    }
                    // AppFunctions has no initialize exchange. Any function can be the caller's first.
                    try{
                        data.put("taskBudget",task.state());
                        data.put("environment",SharePrompt.INTRO);
                    }catch(org.json.JSONException impossible){throw new IllegalStateException(impossible);}
                    var result=new GenericDocument.Builder<>("","","studioState")
                        .setPropertyString(ExecuteAppFunctionResponse.PROPERTY_RETURN_VALUE,data.toString()).build();
                    if(!once&&epoch==generation){
                        tasks.put(caller,task);
                        allowed.put(scope,access);
                        if(reads.isChecked())for(String id:READS)allowed.put(new Scope(caller,id),false);
                    }
                    reply.onResult(new ExecuteAppFunctionResponse(result));
                };
                if(tap){
                    touching=true;
                    java.util.function.BooleanSupplier valid=()->!cancel.isCanceled()&&a==visible&&generation==epoch
                        &&a.acceptsFunction()&&!task.expired()&&tasks.get(caller)==prior&&a.previewRun()==run;
                    a.previewGesture(task,call.action(),valid,sent->{
                        touching=false;
                        if(!valid.getAsBoolean()){
                            reply.onError(new AppFunctionException(cancel.isCanceled()?ERROR_CANCELLED:ERROR_DENIED,"已取消或当前运行已变化"));
                            return;
                        }
                        complete.accept(obj("sent",sent));
                    });
                    return;
                }
                try{
                    complete.accept(a.functionCall(call.action(),approved,scope,access));
                }catch(Exception denied){
                    String reason=task.failed();
                    if(reason!=null)end(caller,task);
                    else if(ui&&task.runDenial().equals(denied.getMessage()))reason=task.runDenial();
                    reply.onError(new AppFunctionException(ERROR_DENIED,reason!=null?reason:"当前不可用，请重新获取目标"));
                }
            };
            String operation=call.action().optString("action");
            if(!once&&allowed.containsKey(scope)){
                if(ui&&operation.equals("ui_list"))a.controls.afterWindowChange(perform);
                else perform.run();
                return;
            }
            String detail=call.detail()+"\n本轮限制 · "+limits.summary(true)+"。";
            if(ui&&!operation.equals("ui_list"))detail+="\n"+operation+" · "+a.controls.describe(call.action())+
                (call.action().has("text")?"\n"+call.action().optString("text"):"");
            if(once)detail+="\n\n"+warning;
            else detail+="\n\n本次前台期间，该调用方可在当前工程重复使用 "+scope.function().substring(PREFIX.length())+
                "。切换工程、离开前台或更改审批后失效。"+(a.approvalMode()==Approval.MANUAL?"高风险操作将再询问。":"");
            var builder=new AlertDialog.Builder(a).setTitle(once?"确认高风险操作？":call.title())
                .setMessage("调用方  "+caller+"\n当前工程  "+approved.name+"\n\n"+detail);
            if(!once){
                var options=new android.widget.LinearLayout(a);
                options.setOrientation(android.widget.LinearLayout.VERTICAL);
                if(READS.stream().anyMatch(id->!id.equals(scope.function())&&!allowed.containsKey(new Scope(caller,id))))
                    options.addView(reads);
                if(ui)options.addView(library);
                if(options.getChildCount()>0)builder.setView(options);
            }
            // Retain only a weak reference to the target window across user confirmation.
            var previous=new java.lang.ref.WeakReference<View>(ui||tap?a.controls.focusedWindow():null);
            AlertDialog dialog=builder.setNegativeButton("拒绝",(d,i)->d.cancel())
                .setPositiveButton(once?"允许一次":"允许本次前台",(d,i)->{
                    if(pending!=d)return;
                    d.dismiss();
                    long end=SystemClock.uptimeMillis()+2000;
                    main.post(new Runnable(){
                        public void run(){
                            if(pending!=d)return;
                            View target=previous.get();
                            if(target!=null&&target.isAttachedToWindow()&&!target.hasWindowFocus()&&
                                    !cancel.isCanceled()&&epoch==generation&&a==visible&&SystemClock.uptimeMillis()<end){
                                main.postDelayed(this,32);
                                return;
                            }
                            pending=null;
                            perform.run();
                        }
                    });
                }).setOnCancelListener(d->{
                    if(pending!=d)return;
                    pending=null;
                    reply.onError(new AppFunctionException(cancel.isCanceled()?ERROR_CANCELLED:ERROR_DENIED,"已取消"));
                }).create();
            pending=dialog;
            Runnable timeout=dialog::cancel;
            dialog.setOnDismissListener(d->{main.removeCallbacks(timeout);cancel.setOnCancelListener(null);});
            dialog.show();
            main.postDelayed(timeout,20_000);
            cancel.setOnCancelListener(()->main.post(timeout));
        });
    }
}
