package dev.vklab.lab;

import android.app.AlertDialog;
import android.widget.CheckBox;
import android.app.appfunctions.*;
import android.app.appsearch.GenericDocument;
import android.content.pm.SigningInfo;
import android.os.*;
import android.view.View;
import java.util.Set;
import java.util.function.Function;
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
            "\nterminalTree、terminalGrep、terminalHead、terminalTail、terminalWc、terminalSort、terminalUniq、terminalDiff 和 terminalPipe 只读工程文字，不执行系统命令。"+
            "\nterminalPwd()、terminalCd([path])、terminalLs([path],[offset])、terminalSave()。仅本次前台调用方的工程目录。gitChanges(target,[path],[offset]) 查询 staged 或 unstaged。"+
            "\ngitStatus([offset]) 返回 revision，gitBranches([offset])、gitLog([offset])、gitDiff(path,[offset])。gitInit()、gitAdd(revision,path)、gitUnstage(revision,path)、gitCommit(revision,subject)、gitCreateBranch(revision,name)、gitSwitch(revision,name)、gitRestoreFile(revision,path)、gitRestore(revision,commit)。openGit() 交还本人配置身份、同步。"+
            "\nbuild([rebuild]) 保存并仅编译 · run([rebuild]) 保存并编译运行，rebuild 是 Long 0 或 1。二者分别授权，异步返回 id，不能自动重发。status() 读取同一 id 的阶段、用时和退出码，日志另查 diagnostics。"+
            "\n参数为字符串，offset 为从 0 开始的 Long。edit 仅替换唯一匹配，每段最多 1200 字符。文件被他人修改后先重新 readFile。"+
            "\nui(action,[target],[text],[value],[offset]) 先 ui_list（以 next 作为下次 offset 翻页），再按返回的 action 和 target 单次 ui_click、ui_long、ui_input(text)、ui_scroll(value 为 Long 1 或 -1)。"+
            "\ntap(x,y,[endX,endY],[durationMs],[x2,y2],[endX2,endY2]) 单独授权操作运行中的平面视口。参数均为 Long，坐标从左上 0,0 到右下 1000,1000，第二指可选，时长 40 到 5000 毫秒。sent 仅表示已发送，可用 diagnostics 查询游戏日志。"+
            "返回 JSON 字符串，environment 说明开发环境。仅可调用上述接口。Studio 须在前台。按调用方和功能授权，可勾选合并授权四项读取，切后台或更换工程失效，手动模式另确认高风险操作。跨应用须获平台授权。"+AgentLimits.GUIDE;
    }
    private static final Set<String> READS=Set.of(STATE,PREFIX+"listFiles",PREFIX+"readFile",PREFIX+"diagnostics");
    record Call(JSONObject action,String title,String detail){}
    private static String string(Function<String,Object> args,String key)throws Exception{
        if(!(args.apply(key) instanceof String[] values)||values.length!=1||values[0].length()>1200||
                values[0].codePoints().anyMatch(c->Character.getType(c)==Character.FORMAT))throw new IllegalArgumentException();
        return values[0];
    }
    private static int integer(Function<String,Object> args,String name){
        if(!(args.apply(name) instanceof long[] values)||values.length!=1)throw new IllegalArgumentException();
        return Math.toIntExact(values[0]);
    }
    // Only the explicitly allowed functions below can use this property adapter.
    // The action schema owns argument names, types, valid ranges and coordinate dependencies.
    private static void inputs(Function<String,Object> args,Set<String> names,JSONObject command)throws Exception{
        var fields=StudioActionSchema.tool(command.getString("action"),true).getJSONObject("inputSchema").getJSONObject("properties");
        for(String key:names){
            if("message".equals(key)||!fields.has(key))throw new IllegalArgumentException();
            if("integer".equals(fields.getJSONObject(key).getString("type")))command.put(key,integer(args,key));
            else command.put(key,string(args,key));
        }
        names.clear();
    }
    static Call parse(String id,GenericDocument args)throws Exception{
        return parse(id,args.getPropertyNames(),args::getProperty);
    }
    // Keep the remote caller and service lifecycle out of field normalization.
    static Call parse(String id,Set<String> properties,Function<String,Object> args)throws Exception{
        if(!id.startsWith(PREFIX))throw new java.util.NoSuchElementException();
        JSONObject command;
        String detail,title;
        var names=new java.util.HashSet<>(properties);
        String name=id.substring(PREFIX.length());
        switch(name){
            case "state" -> {
                command=obj("action","state");title="允许读取工程状态？";detail="工程名、文件名、运行和视口状态，不含源码。";
            }
            case "terminalTree","terminalGrep","terminalHead","terminalTail","terminalWc",
                 "terminalDiff","terminalSort","terminalUniq","terminalPipe",
                 "terminalPwd","terminalCd","terminalLs","terminalSave","gitChanges",
                 "gitStatus","gitBranches","gitLog","gitDiff","gitInit","gitAdd",
                 "gitUnstage","gitCommit","gitCreateBranch","gitSwitch","gitRestoreFile","gitRestore" -> {
                String op=name.replaceAll("([A-Z])","_$1").toLowerCase(java.util.Locale.ROOT);
                command=obj("action",op);
                inputs(args,names,command);
                title="允许"+StudioActionSchema.label(op)+"？";
                detail=StudioActionSchema.tool(op,true).getString("description")+" 仅限本地，不提供账号和远端配置。";
            }
            case "openGit" -> {
                command=obj("action","open_git");title="允许打开 Git 面板？";
                detail="由你继续操作，不会自动提交或联网。";
            }
            case "status" -> {
                command=obj("action","execution_status");title="允许查看编译和运行结果？";
                detail="读取本工程最近一次构建或运行标识、阶段、耗时与退出码，不含日志或源码。";
            }
            case "build","run" -> {
                command=obj("action",name);
                inputs(args,names,command);
                boolean execute=name.equals("run");
                title=execute?"允许保存、编译并运行当前工程？":"允许保存并编译当前工程？";
                detail=(command.optInt("rebuild")==1?"本次强制重编。":"")+"编译前保存整个工程，可能更新同名存档。"+
                    (execute?"只运行可信代码。将使用当前标准输入，不开放输入文件。图形、VR 和 Spatial 程序可访问应用数据和网络。":"只编译，不启动程序。");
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
                inputs(args,names,command);
                title="允许试玩当前工程？";
                detail="可在运行中的平面视口内模拟单指或双指点按、长按和拖动。不能用它操作编辑器、弹窗或系统界面。";
            }
            case "ui" -> {
                String op=string(args,"action");
                if(!Set.of("ui_list","ui_click","ui_long","ui_input","ui_scroll").contains(op))throw new IllegalArgumentException();
                command=obj("action",op);names.remove("action");
                inputs(args,names,command);
                title="授权操作 Studio 界面？";
                detail="可操作按钮和应用弹窗，包括编译运行和丢弃未保存内容。编译前会保存整个当前工程、更新同名存档。图形和 Spatial 程序可读写应用文件并联网。仅授权可信调用方。";
            }
            case "readFile","edit" -> {
                names.remove("path");
                String path=string(args,"path");
                Project.requireTextFile(path);
                if(name.equals("edit")){
                    String old=string(args,"old"),text=string(args,"text");
                    names.remove("old");names.remove("text");
                    command=obj("action","edit","path",path,"old",old,"text",text);
                    title="确认修改草稿？";
                    detail="仅替换唯一匹配，不保存或运行。\n\n文件  "+path+"\n\n原文\n"+old+"\n\n替换为\n"+(text.isEmpty()?"（删除原文）":text);
                }else{
                    command=obj("action","read","path",path,"limit",1800);
                    title="允许读取源码？";detail="文件  "+path+"，最多 1800 字符。";
                }
            }
            default -> throw new java.util.NoSuchElementException();
        }
        if(names.remove("offset")){
            int offset=integer(args,"offset");
            command.put("offset",offset);
            detail+="\n起始位置  "+offset;
        }
        if(!names.isEmpty())throw new IllegalArgumentException();
        return new Call(StudioActions.parse(command.toString()),title,detail);
    }
    private static StudioActivity visible;
    private static AlertDialog pending;
    private static boolean dispatchPending;
    private static GitActions pendingGit;
    // The platform supplies caller. Never accept an identity or approval mode from parameters.
    private record Scope(String caller,String function){}
    static boolean matchesLaunch(Object caller,String op){
        return caller instanceof Scope scope&&scope.function.equals(PREFIX+op)&&("build".equals(op)||"run".equals(op));
    }
    private static final java.util.Map<Scope,Boolean> allowed=new java.util.HashMap<>();
    private static Object generation=new Object();
    // Permissions remain scoped per function. Limits span all functions of one
    // caller in this foreground/project, so changing functions cannot reset them.
    private record Task(TaskBudget budget,EditGuard edits,GitActions git,TerminalActions terminal){}
    private static final java.util.Map<String,Task> tasks=new java.util.HashMap<>();
    private static Task uiTask(Object caller){
        return caller instanceof Scope scope&&allowed.containsKey(scope)&&scope.function.equals(PREFIX+"ui")
            ?tasks.get(scope.caller):null;
    }
    static TaskBudget budget(Object caller){
        var task=uiTask(caller);
        return task==null?null:task.budget;
    }
    static EditGuard uiEdits(Object caller){
        var task=uiTask(caller);
        return task==null?null:task.edits;
    }
    static void modified(String path){
        for(var task:tasks.values())task.edits.modified(path);
    }
    static void modified(Project before,Project after,EditGuard author){
        if(tasks.isEmpty())return;
        var paths=EditGuard.differences(before,after);
        for(var task:tasks.values())if(task.edits!=author)paths.forEach(task.edits::modified);
    }
    static boolean valid(TaskBudget budget){
        for(var task:tasks.values())if(task.budget==budget)return true;
        return false;
    }
    private static void end(String caller,Task task){
        if(tasks.remove(caller,task))allowed.keySet().removeIf(scope->scope.caller.equals(caller));
    }
    static void revoke(){
        if(pendingGit!=null)pendingGit.cancel();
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
            if(!getPackageName().equals(request.getTargetPackageName())){
                reply.onError(new AppFunctionException(ERROR_FUNCTION_NOT_FOUND,"未知操作"));return;
            }
            Call call;
            try{call=parse(request.getFunctionIdentifier(),request.getParameters());}
            catch(java.util.NoSuchElementException unknown){reply.onError(new AppFunctionException(ERROR_FUNCTION_NOT_FOUND,"未知操作"));return;}
            catch(Exception invalid){reply.onError(new AppFunctionException(ERROR_INVALID_ARGUMENT,"参数无效"));return;}
            StudioActivity a=visible;
            if(a==null||pending!=null||dispatchPending||!a.acceptsFunction()){
                reply.onError(new AppFunctionException(ERROR_DENIED,a==null?
                    "STUDIO_BACKGROUND · 等待用户回到 Studio，重新申请本次前台访问，请勿自动重放操作":"Studio 正忙或有其他控制会话"));return;
            }
            Handler main=new Handler(Looper.getMainLooper());
            Project approved=a.current().copy();
            var scope=new Scope(caller,request.getFunctionIdentifier());
            Object epoch=generation;
            Task prior=tasks.get(caller);
            AgentLimits limits=prior==null?new AgentLimits(a):prior.budget.limits;
            if(prior!=null&&prior.budget.expired()){
                end(caller,prior);
                reply.onError(new AppFunctionException(ERROR_DENIED,"已到任务时长上限，需要重新授权"));return;
            }
            String operation=call.action().optString("action");
            boolean launch=matchesLaunch(scope,operation);
            if(launch&&(a.deviceActive()||prior!=null&&!prior.budget.canRun())){
                reply.onError(new AppFunctionException(ERROR_DENIED,a.deviceActive()?
                    a.getString(R.string.ai_execution_busy):prior.budget.runDenial()));return;
            }
            String approvedInput=launch?a.standardInput():"";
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
            String warning=operation.equals("terminal_save")?TerminalActions.saveWarning(a):
                operation.startsWith("git_")?StudioActionSchema.gitWarning(call.action()):ui?a.controls.warning(call.action()):
                "edit".equals(call.action().optString("action"))&&StudioActions.clearsFile(approved,call.action())?"清空文件？":null;
            var mode=a.approvalMode();
            var current=prior==null?new Task(new TaskBudget(limits),new EditGuard(),new GitActions(),new TerminalActions()):prior;
            boolean externalSource=current.git.needsReview(a,approved,operation);
            if(externalSource&&ui&&warning==null)warning=a.controls.webWarning(call.action());
            boolean once=(mode==Approval.MANUAL||externalSource)&&(launch||warning!=null);
            var reads=new CheckBox(a);
            reads.setText("同时允许读取本工程状态、文件列表、源码和日志");
            reads.setFilterTouchesWhenObscured(true);
            var library=new CheckBox(a);
            library.setFilterTouchesWhenObscured(true);
            library.setText("允许访问本地存档和管理标签");
            Runnable perform=()->{
                if(cancel.isCanceled()){reply.onError(new AppFunctionException(ERROR_CANCELLED,"已取消"));return;}
                if(a!=visible||epoch!=generation||tasks.get(caller)!=prior||dispatchPending||!a.acceptsFunction()
                        ||mode!=a.approvalMode()||!a.unchanged(approved)||tap&&a.previewRun()!=run
                        ||launch&&(!approvedInput.equals(a.standardInput())||a.deviceActive())){
                    reply.onError(new AppFunctionException(ERROR_DENIED,"工程或权限已变化"));return;
                }
                var task=current.budget;
                String blocked=task.beginStep();
                if(blocked!=null){
                    end(caller,current);
                    reply.onError(new AppFunctionException(ERROR_DENIED,blocked+"，需要重新授权"));return;
                }
                if(once&&externalSource)current.git.reviewed(a,approved,operation);
                boolean access=ui&&allowed.getOrDefault(scope,library.isChecked());
                java.util.function.Consumer<JSONObject> complete=data->{
                    String reason=task.externalResult(call.action.optString("action"),call.action,data,a.deviceActive());
                    if(reason!=null){
                        end(caller,current);
                        reply.onError(new AppFunctionException(ERROR_DENIED,reason+"，需要重新授权"));return;
                    }
                    // AppFunctions has no initialize exchange. Any function can be the caller's first.
                    try{
                        data.put("taskBudget",task.state());
                        data.put("environment",SharePrompt.INTRO);
                    }catch(org.json.JSONException impossible){throw new IllegalStateException(impossible);}
                    var result=new GenericDocument.Builder<>("","","studioState")
                        .setPropertyString(ExecuteAppFunctionResponse.PROPERTY_RETURN_VALUE,data.toString()).build();
                    // A one-shot consent consumes the caller's quota but grants no reusable scope.
                    if(epoch==generation)tasks.put(caller,current);
                    if(!once&&epoch==generation){
                        allowed.put(scope,access);
                        if(reads.isChecked())for(String id:READS)allowed.put(new Scope(caller,id),false);
                    }
                    reply.onResult(new ExecuteAppFunctionResponse(result));
                };
                if(operation.startsWith("git_")){
                    dispatchPending=true;
                    pendingGit=current.git;
                    cancel.setOnCancelListener(()->main.post(()->{if(pendingGit==current.git)current.git.cancel();}));
                    current.git.submit(a,current.edits,call.action(),()->!cancel.isCanceled()&&a==visible&&generation==epoch
                        &&a.acceptsFunction()&&mode==a.approvalMode()&&!task.expired()&&tasks.get(caller)==prior,(data,error)->{
                        pendingGit=null;
                        cancel.setOnCancelListener(null);
                        dispatchPending=false;
                        if(error==null)complete.accept(data);
                        else{
                            if(task.failed()!=null)end(caller,current);
                            reply.onError(new AppFunctionException(cancel.isCanceled()?ERROR_CANCELLED:ERROR_DENIED,error));
                        }
                    });
                    return;
                }
                if(tap){
                    dispatchPending=true;
                    java.util.function.BooleanSupplier valid=()->!cancel.isCanceled()&&a==visible&&generation==epoch
                        &&a.acceptsFunction()&&!task.expired()&&tasks.get(caller)==prior&&a.previewRun()==run;
                    a.previewGesture(task,call.action(),valid,sent->{
                        dispatchPending=false;
                        if(!valid.getAsBoolean()){
                            reply.onError(new AppFunctionException(cancel.isCanceled()?ERROR_CANCELLED:ERROR_DENIED,"已取消或当前运行已变化"));
                            return;
                        }
                        complete.accept(obj("sent",sent));
                    });
                    return;
                }
                try{
                    if(operation.startsWith("terminal_"))complete.accept(current.terminal.execute(a,call.action()));
                    else complete.accept(a.functionCall(call.action(),approved,scope,access,current.edits,task));
                }catch(Exception denied){
                    String reason=task.failed();
                    if(reason!=null)end(caller,current);
                    else if(denied instanceof EditGuard.Conflict)reason="文件已被修改，请先用 readFile 读取最新内容";
                    else if((ui||launch)&&task.runDenial().equals(denied.getMessage()))reason=task.runDenial();
                    reply.onError(new AppFunctionException(ERROR_DENIED,reason!=null?reason:"当前不可用，请重新获取目标"));
                }
            };
            if(!once&&allowed.containsKey(scope)){
                if(ui&&operation.equals("ui_list")){
                    dispatchPending=true;
                    a.controls.afterWindowChange(()->{dispatchPending=false;perform.run();});
                }else perform.run();
                return;
            }
            String detail=call.detail()+"\n本轮限制 · "+limits.summary(true)+"。";
            if(ui&&!operation.equals("ui_list"))detail+="\n"+operation+" · "+a.controls.describe(call.action())+
                (call.action().has("text")?"\n"+call.action().optString("text"):"");
            if(launch&&!once)detail+="\n自动审批下，此前台授权包括本工程之后的新改动。";
            if(once&&externalSource)detail+="\n请核对刚读取的 Git 内容或外部源码。";
            if(once&&warning!=null)detail+="\n\n"+warning;
            if(operation.equals("git_commit")&&prior!=null)detail+=prior.git.selectionNotice();
            if(once&&launch)detail+="\n仅执行本次已核对的版本。";
            if(!once)detail+="\n\n本次前台期间，该调用方可在当前工程重复使用 "+scope.function().substring(PREFIX.length())+
                "。切换工程、离开前台或更改审批后失效。"+(a.approvalMode()==Approval.MANUAL?"高风险操作将再询问。":"");
            var builder=new AlertDialog.Builder(a).setTitle(once&&!launch?"确认高风险操作？":call.title())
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
            AlertDialog dialog=StudioUi.privateDialog(builder.setNegativeButton("拒绝",(d,i)->d.cancel())
                .setPositiveButton(once?"允许一次":"允许本次前台",(d,i)->{
                    if(pending!=d)return;
                    if(a.controls.clicking()){d.cancel();return;}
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
                }));
            pending=dialog;
            Runnable timeout=dialog::cancel;
            dialog.setOnDismissListener(d->{main.removeCallbacks(timeout);cancel.setOnCancelListener(null);});
            dialog.show();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
            main.postDelayed(timeout,20_000);
            cancel.setOnCancelListener(()->main.post(timeout));
        });
    }
}
