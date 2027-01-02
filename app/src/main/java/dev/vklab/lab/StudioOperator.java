package dev.vklab.lab;

import android.content.Intent;
import android.graphics.Bitmap;
import android.os.*;
import android.widget.EditText;
import org.json.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.function.Supplier;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioActions.clip;

/** A foreground grant belongs to a single Session object. The main thread is the
 * only writer. A cancelled or stale network/PixelCopy result cannot start work. */
final class StudioOperator {
    static final int SPEECH=47;
    private final StudioActivity a;
    private final StudioUi ui;
    private final Assistant assistant;
    private final DeviceRunner runner;
    // Separate from MCP. AppFunctions receipts live only for the current foreground grant.
    final McpTraffic functionTraffic=new McpTraffic();
    void functionReceipt(ToolSummary summary){
        if(summary==null)functionTraffic.clear();else functionTraffic.record(summary);
        assistant.codex.updateTraffic();
    }
    private final OperatorPanel panel;
    private final Handler main=new Handler(Looper.getMainLooper());
    SdkReads.Reader sdkReader;
    final DeviceAccess devices;
    final BrowserAccess browser;
    int grantEpoch(){return assistant.grantEpoch();}
    private Session current;
    private Snapshot undo,after;
    private final TaskChanges emptyPreview=new TaskChanges();
    private TaskChanges preview=emptyPreview;
    private String previewProject;
    TaskChanges preview(){return previewProject!=null&&previewProject.equals(a.projectName())?preview:emptyPreview;}
    void forgetPreview(){previewProject=null;preview=emptyPreview;}
    void manualEdit(String path){
        if(!preserveEditor()){
            if(chatting())current.host.revokeDraft();
            preview().manual(List.of(path));
        }
    }
    // Project management is global for an authorized execution task. Read-only
    // clients and Chat previews never acquire this grant.
    record Grant(boolean manual){}
    static Grant sendGrant(Approval approval){return new Grant(approval==Approval.MANUAL);}
    static final String CHECK_PROJECT="工程已手动切换。旧指令已失效，请先调用 state 核对新工程，不要重放旧操作。";
    record Snapshot(Project project,String tab,String input,int fps){}
    // One return point per execution task. The ordinary before.json recovery
    // slot holds the project bytes. Editor context stays local to this task.
    private record Visit(ProjectVisit point,Snapshot before,TaskChanges changes,
                         boolean changed,boolean created,boolean incoming,List<SourceLibrary> sources){}
    String returnProject(){
        return current==null||current.visit==null?null:current.visit.point().name();
    }
    boolean keepTaskBackup(){return current!=null&&current.visit!=null;}
    boolean canVisit(String name){
        return active()&&!name.isBlank()&&!name.equals(a.projectName())&&
            (keepTaskBackup()?!a.atRisk()||name.equals(returnProject())&&current.pristineSample():
                a.getFileStreamPath(a.current().key()).isFile()&&a.savedSnapshot()!=null);
    }
    Project taskDraft(String name)throws IOException{
        var task=current;
        if(task!=null&&task.applying&&name.equals(returnProject())){
            if(!task.pristineSample()&&(a.atRisk()||!a.standardInput().isEmpty()))
                throw new IOException("请先保留参考工程的修改和标准输入，再返回暂存工程。");
            return task.visit.point().resume(a);
        }
        Project saved=Project.load(a,Project.key(name));
        if(saved==null||!saved.name.equals(name))throw new IOException("找不到存档");
        if(task==null||!task.applying)return saved;
        var next=ProjectVisit.prepare(a,saved,task.visit==null?null:task.visit.point(),task.actions.edits);
        // Only commit the return point once load() actually starts. The normal
        // backup and validation still run first and may fail.
        if(task.visit==null&&next.suspended()!=null)depart(task,next.suspended());
        return next.next();
    }
    void preserveForNew(boolean sample)throws IOException{
        var task=current;
        if(task==null||!task.applying||task.visit!=null||!sample&&!a.atRisk()&&a.standardInput().isEmpty())return;
        var baseline=a.getFileStreamPath(a.current().key()).isFile()?a.savedSnapshot():null;
        depart(task,ProjectVisit.suspend(a,baseline,task.actions.edits));
    }
    private void depart(Session task,ProjectVisit point){
        task.departure=new Visit(point,task.before,task.changes,task.actions.changed,
            task.createdProject,task.inheritedSource,List.copyOf(task.importedSources));
    }
    StudioOperator(StudioActivity a,StudioUi ui,Assistant assistant,DeviceRunner runner){
        this.a=a;this.ui=ui;this.assistant=assistant;this.runner=runner;
        devices=new DeviceAccess(a);
        browser=new BrowserAccess(a);
        panel=new OperatorPanel(a,ui);
        sdkReader=command->SdkHeaders.query(a.getAssets(),command);
    }
    boolean active(){return current!=null;}
    boolean personalAllowed(){return !active()&&!assistant.connected()&&!AiRequestService.available();}
    boolean canPauseWeb(DeviceExecutor task){
        return current!=null&&current.host!=null&&current.modelTask.page==task&&
            current.reply==null&&current.worker==null&&browser.granted(task);
    }
    boolean detachWeb(DeviceExecutor task){
        if(current==null||current.host==null||current.modelTask.page!=task)return false;
        current.modelTask.page=null;
        current.host.webReturned=false;
        current.host.webClosed=true;
        current.host.selectedLocalTab=false;
        current.host.detachedWeb=true;
        return true;
    }
    void returnedWeb(DeviceExecutor task){
        if(current!=null&&current.host!=null&&current.modelTask.page==task&&browser.granted(task))
            current.host.webReturned=true;
    }
    JSONObject toolGuide(String name)throws JSONException{
        if(chatting()&&current.host!=null)return current.host.taskActions.menu().describe(name);
        return obj("actions",StudioActionSchema.guide(!chatting(),deviceTools(),deviceSlots()));
    }
    boolean deviceTools(){return false;}
    List<String> deviceSlots(){return null;}
    boolean owns(TaskUsage usage){return current!=null&&current.usage==usage&&current.valid();}
    boolean canRun(){return active()&&a.foreground();}
    JSONObject taskUsage(){return current==null?null:current.usage.state();}
    Object uiRunOwner(){
        if(current!=null)return current;
        return android.os.Build.VERSION.SDK_INT>=36?StudioFunctions.usage(a.controls.clickOwner()):null;
    }
    boolean allowUiRun(Object owner){
        if(owner instanceof TaskUsage usage)return a.acceptsFunction()&&StudioFunctions.valid(usage);
        return current==owner&&current!=null&&!current.needsState&&current.valid();
    }
    void startedUiRun(Object owner){
        if(owner instanceof TaskUsage usage){usage.startedRun();return;}
        current.usage.startedRun();current.ownRun=runner.runToken();current.progressed=true;
    }
    EditGuard uiEditGuard(){
        return current!=null?current.actions.edits:android.os.Build.VERSION.SDK_INT>=36?
            StudioFunctions.uiEdits(a.controls.clickOwner()):null;
    }
    boolean prepareUiEdit(Project next){
        EditGuard edits=uiEditGuard();
        if(edits!=null)for(String path:edits.paths()){
            if(!Objects.equals(a.current().files.get(path),next.files.get(path))){
                a.controls.reject("用户已修改 "+path+"，请先 read 再用 edit 局部修改");
                return false;
            }
        }
        if(current==null)return a.backup();
        if(!current.actions.backed&&!a.backup()){a.controls.reject("无法备份工作区");return false;}
        current.actions.backed=true;
        return true;
    }
    boolean remote(){return active()&&current.modelTask==null;}
    boolean applyingExternal(){return remote()&&current.applying;}
    boolean needsExternalState(){return remote()&&current.needsState;}
    void externalWorkspaceChanging(){
        if(!remote()||current.applying)return;
        var session=current;
        session.cancelForReload();
        if(current!=session)return;
        if(session.reply!=null||session.worker!=null){
            interrupt("工程已重新加载，旧操作已中止，请重新授权");return;
        }
        session.leaveVisit();
        session.resetProjectState();
        session.actions.backed=session.actions.changed=false;
        session.needsState=true;
        session.sent=++session.revision;
        session.progress("工程已切换，等待外部 AI 核对状态");
    }
    void dictate(EditText target){assistant.codex.speech.stop();panel.dictate(target);}
    void dictated(int code,Intent data){panel.dictated(code,data);}
    boolean chatting(){return active()&&!remote();}
    boolean backgroundTransfer(){return chatting()&&current.modelTask.canTransfer();}
    boolean ownsBuild(){
        return chatting()&&current.ownRun!=null&&current.ownRun==runner.runToken()&&runner.compilingOnly();
    }
    void backgroundChanged(){
        AiRequestService.backgroundChanged(a);
        if(chatting())current.modelTask.updateTransfer();
    }
    void resumeForeground(){
        if(chatting()&&current.valid()){
            if(current.modelTask.driver instanceof DshDriver dsh)dsh.foreground(true);
            current.modelTask.updateTransfer();
        }
    }
    boolean waiting(){return chatting()&&current.question!=null;}
    boolean preserveEditor(){return chatting()&&current.applying;}
    void pageChanged(){panel.pageChanged();}
    void leaveForeground(){
        if(chatting()){
            var task=current.modelTask;
            if(task.driver instanceof DshDriver dsh)dsh.foreground(false);
            if(current.pagePlan!=null||task.page!=null||task.device!=null)
                interrupt("页面或设备授权已过期，返回后请核对进度并重新授权。未自动重发。");
            else if(current.confirmation()!=null)current.deferConfirmation();
            else if(current.question!=null)task.releaseTransfer();
            else task.checkTransfer();
        }
        browser.stop();
        devices.stop();
    }
    void revokeWeb(){
        a.libraries.cancel();
        if(current!=null&&current.web!=null)current.web.revoke();
    }
    void beforeProjectLoad(){
        if(chatting())current.host.revokeDraft();
        undo=after=null;
        if(current!=null&&current.applying&&current.departure!=null){
            current.visit=current.departure;
            current.departure=null;
            current.changes=new TaskChanges();
        }
        a.libraries.picker.clear();
        if(current!=null)current.actions.git.clear();
        // A workspace command is still the same user message. Keep its public
        // URLs and search usage, but release all project-bound capabilities.
        boolean global=chatting();
        if(global&&!current.applying&&current.modelTask.device==null)current.cancelForReload();
        if(global&&current.applying)a.libraries.cancel();else revokeWeb();
        if(global&&browser.open()){
            // A workspace transition releases the tab grant, never the chat.
            browser.closeWeb();
            if(chatting())current.host.webClosed=false;
        }
        browser.stop();
        devices.stop();
        cancelSdkReads("工程已重新加载");
        if(remote()){
            if(!current.applying&&current.reply!=null){interrupt("工程已重新加载，请核对后重新授权");return;}
            // A reload, even via an allowed UI action with the same project name,
            // ends the external diff scope. Never create a diff across workspaces.
            current.changes.clear();
            current.loadedDuringCommand=current.applying;
            return;
        }
        if(chatting()&&current.applying)current.loadedDuringCommand=true;
        // A name match cannot authorize a pending response against a reloaded workspace.
        if(!active()||current.applying)return;
        if(global&&chatting()&&!current.host.pageTask&&current.confirmation()==null&&current.worker==null&&current.reply==null&&
            current.question==null&&current.modelTask.device==null){
            current.rebindAfterLoad=true;
            return;
        }
        if(current.host!=null)interrupt("工程已重新加载，请重新开始任务");
    }
    void afterProjectLoad(){
        if(needsExternalState())current.before=current.capture(a.current().copy());
        if(!chatting()||!current.rebindAfterLoad)return;
        var session=current;
        session.rebindAfterLoad=false;
        session.leaveVisit();
        session.resetProjectState();
        session.request.replace(""); // The previous target was chosen before this manual switch.
        session.actions.backed=session.actions.changed=false;
        session.needsState=true;
        session.before=session.capture(a.current().copy());
        session.modelTask.scope=session.expected.key();
        session.host.projectLoaded();
        // A navigation is not another user message. The CLI receives a stale-tool receipt
        // until it observes state. Never inject text into, or replay, a live turn.
        if(!(session.modelTask.driver instanceof CodexDriver||session.modelTask.driver instanceof AcpDriver||session.modelTask.driver instanceof DshDriver)){
            session.updates.add("用户手动切换了工程。旧工程指令已失效。先用 state 核对新工程，不要把旧工程的修改用于新工程。");
            session.revision++;
        }
        forgetPreview();
    }
    boolean add(String prompt){return add(prompt,List.of());}
    Object conversation(){return chatting()?current:null;}
    boolean selectedImagesAllowed(){return chatting()&&current.host.selectedImagesAllowed;}
    boolean canSee(){return chatting()&&current.host.vision;}
    boolean add(String prompt,List<AiImage> images){
        if(a.controls.clicking()||!chatting()||!a.foreground()||!current.valid()||prompt.isBlank())return false;
        if(current.modelTask.driver instanceof DshDriver&&!waiting()){
            a.hint(a.getString(R.string.dsh_supplement));return false;
        }
        if(current.modelTask.driver instanceof AcpDriver&&!waiting()){
            a.hint("当前 ACP 会话不支持在途追加。请等待本轮结束或停止后再发送。");return false;
        }
        var codex=current.modelTask.driver instanceof CodexDriver driver?driver:null;
        // A pending ask_user is answered through its typed text result. Never
        // discard an attachment or silently send it via a different channel.
        if((codex!=null||current.modelTask.driver instanceof AcpDriver||current.modelTask.driver instanceof DshDriver)&&waiting()&&!images.isEmpty()){
            a.hint(a.getString(R.string.engine_codex_text_answer));return false;
        }
        // A typed follow-up during public-page observation supersedes the old frame.
        // Keep the existing stop rule for external device input.
        if(current.modelTask.device!=null&&current.lastCommand!=null&&
           StudioActionSchema.device(current.lastCommand.optString("action"))&&current.reply!=null){
            devices.stop();return false;
        }
        if(!images.isEmpty()){
            if(!current.host.vision){a.hint(a.getString(R.string.ai_images_no_vision));return false;}
            if(!current.host.reserve(images)){a.hint(a.getString(R.string.ai_images_too_large));return false;}
        }
        boolean answer=waiting();
        if(codex!=null&&!answer){
            if(current.host.webClosed||current.host.webReturned||
                    !codex.steer(current.revision+1,prompt,images)){
                current.host.imageBytes-=AiImage.cost(images);
                a.hint(a.getString(R.string.engine_codex_not_ready));return false;
            }
            current.host.steering=current.revision+1;
        }else current.host.queued.addAll(images);
        if(!images.isEmpty())current.host.selectedImagesAllowed=true;
        current.dialogue.put(obj("user",prompt));
        current.request.replace(prompt);
        current.updates.add(answer?"回答「"+clip(current.question,300)+"」："+prompt:prompt);
        current.revision++;
        current.declinedLibrary=false;
        a.libraries.cancel();
        if(current.modelTask.surface()!=null)current.modelTask.surface().invalidate();
        current.question=null;
        if(answer)current.modelTask.updateTransfer();
        current.modelTask.checkpoint(current.instructions(),a.current().id());
        assistant.codex.supplement(prompt,answer,images);
        current.web.user(prompt);
        if(!chatting())return true;
        if(answer){
            current.sent=current.revision;
            current.host.answeredQuestion=true;
            current.progress("已收到回答");
            current.deliver("ask_user",obj("answer",prompt),null);
        }
        return true;
    }
    void interrupt(String reason){
        if(current!=null)current.finish(reason,false,false);
    }
    void destroy(){
        if(chatting()){
            current.windowClosed=true;
            AiRequestService.planChanged();
        }
        interrupt("工作窗口已关闭，请检查进度后继续。未自动重发。");main.removeCallbacksAndMessages(null);panel.destroy();
    }
    boolean canUndo(){
        return !active()&&undo!=null&&after.input().equals(a.standardInput())&&after.fps()==a.ratePreference()
            &&a.unchanged(after.project());
    }
    void undo(){
        if(!canUndo()){a.hint("工作区已修改，未覆盖手动操作");return;}
        Snapshot old=undo;
        if(!a.backup())return;
        a.restoreTaskDraft(old);
        undo=null;after=null;panel.hide();a.hint("已恢复任务前的草稿");
    }

    void routeTask(String prompt,String recipient,Consumer<DeviceExecutor> run){
        // Only in-process browser tasks remain. Pairing cannot be initiated by a prompt.
        run.accept(null);
    }
    void request(String prompt,ModelProvider.Factory provider,ModelProvider.Selection choice,List<AiImage> images,
                 boolean includeCode,boolean includeLog,Runnable accepted){
        if(a.controls.clicking()||!a.foreground()||active()||assistant.busy()||assistant.connected()||AiRequestService.available())return;
        Project base=a.current().copy();
        String tab=a.activePath(),log=includeLog?a.debugText():"";
        int epoch=assistant.grantEpoch();
        var vendor=ApiVendor.selected;
        var codex=assistant.codex;
        var engine=codex.engine();
        if(engine==null){a.hint(a.getString(R.string.ai_agent_unavailable));return;}
        // Resolve once at admission. A tool or an account refresh cannot change the model mid-task.
        var pinnedChoice=CodexDriver.resolveDefault(a,engine,vendor,choice);
        int unsupported=CodexDriver.unavailable(a,engine,vendor,pinnedChoice);
        if(unsupported!=0){a.hint(a.getString(unsupported));return;}
        if(engine==AgentDriver.Engine.DSH){
            if(pinnedChoice.slug().isEmpty()){a.hint(a.getString(R.string.dsh_model));return;}
            if(!images.isEmpty()||browser.pages.demo(prompt)){a.hint(a.getString(R.string.dsh_text));return;}
            if(!DshSetup.ready(a)){DshSetup.show(a);return;}
        }
        var scope=codex.sendScope();
        if(scope==null){a.hint(a.getString(R.string.ui_project_or_access_changed_verify_again));return;}
        var approval=a.approvalMode();
        String recipient=LocalProfile.active()?LocalModel.ID:(vendor==null?"ChatGPT":vendor.title)+" · "+(pinnedChoice.slug().isEmpty()?a.getString(R.string.device_task_auto):pinnedChoice.slug());
        routeTask(prompt,recipient,device->{
            if(a.controls.clicking()||!a.foreground()||epoch!=assistant.grantEpoch()||!a.unchanged(base)||
                    approval!=a.approvalMode()||vendor!=ApiVendor.selected||engine!=codex.engine()||!scope.equals(codex.sendScope())){
                a.hint(a.getString(R.string.ui_project_or_access_changed_verify_again));return;
            }
            ProviderTask modelTask;
            AgentDriver opened=null;
            try{
                opened=CodexDriver.open(a,engine);
                modelTask=new ProviderTask(provider,pinnedChoice,opened,device==null&&browser.pages.demo(prompt));
            }catch(RuntimeException|LinkageError|ServiceConfigurationError unavailable){
                if(opened!=null)opened.close();
                if(engine==AgentDriver.Engine.DSH){
                    // No request was admitted. Keep the draft, do not change the account or resubmit.
                    a.hint(opened==null?"未能启动 DSH 组件，请检查组件状态。草稿未发送。":
                        "未能初始化 DSH 账号或工程会话。草稿未发送，请核对当前账号和工程。");
                }else a.hint(a.getString(R.string.ai_agent_unavailable));
                return;
            }
            // Explicit code attachment identifies the live file. The model reads
            // current pages through the checked workspace, never stale prefixes.
            modelTask.tab=includeCode?tab:null;
            modelTask.log=log;
            if(beginTask(prompt,sendGrant(approval),modelTask,images,device)){
                codex.confirmed(scope);
                accepted.run();
            }else modelTask.close();
        });
    }
    boolean requestAcp(AcpDriver driver,String prompt,List<AiImage> images,boolean includeCode,boolean includeLog){
        if(!BuildConfig.CLI_RUNTIME||a.controls.clicking()||!a.foreground()||assistant.busy()||active()||
            assistant.connected()||AiRequestService.available()||!driver.sessionActive())return false;
        var task=new ProviderTask(driver::observe,new ModelProvider.Selection(driver.modelName(),""),driver,browser.pages.demo(prompt));
        task.tab=includeCode?a.activePath():null;
        task.log=includeLog?a.debugText():"";
        if(beginTask(prompt,sendGrant(a.approvalMode()),task,images))return true;
        task.close();
        return false;
    }
    void requestExternal(){
        int epoch=assistant.grantEpoch();
        panel.authorize(a.approvalMode(),grant->{
            if(epoch==assistant.grantEpoch())startExternal(grant);
        });
    }
    boolean startExternal(Grant grant){
        return assistant.canRead()&&grant.manual()==(a.approvalMode()==Approval.MANUAL)&&beginTask("外部 AI",grant,null,List.of());
    }
    void external(String command,LocalBridge.Reply reply){
        if(!remote()){reply.error(assistant.mcp()?a.getString(R.string.ui_mcp_stopped):"请在 MCP 页点「允许外部 AI 操作」");return;}
        if(!current.needsState&&!a.projectName().equals(current.expected.name)){
            externalWorkspaceChanging();
            reply.error(CHECK_PROJECT);return;
        }
        current.command(command,reply);
    }
    void cancelSdkReads(String reason){
        if(active())current.sdkReads.cancelAll(reason);
    }

    boolean beginTask(String prompt,Grant grant,ProviderTask modelTask,List<AiImage> images){
        return beginTask(prompt,grant,modelTask,images,null);
    }
    boolean beginTask(String prompt,Grant grant,ProviderTask modelTask,List<AiImage> images,DeviceExecutor device){
        if(device!=null)return false;
        if(a.controls.clicking()||active()||!a.foreground()||assistant.busy()||AiRequestService.available()||
                (modelTask!=null&&assistant.connected())||runner.inXr()){
            a.hint("请先结束其他请求、连接或 VR 窗口");return false;
        }
        a.resetRunConfirmation();
        if(modelTask!=null){
            if(!a.checkpointForAgent()){if(device!=null)devices.stop();return false;}
            forgetPreview();
        }
        a.hideKeyboard();
        assistant.codex.speech.stop();
        if(ui.full)a.full(false);
        if(modelTask==null)assistant.agentOptions();else a.ai();
        if(android.os.Build.VERSION.SDK_INT>=36)StudioFunctions.revoke();
        if(modelTask!=null)modelTask.device=device;
        Session session=new Session(prompt,grant,modelTask);
        a.skills.begin();
        current=session;
        runner.updateAwake();
        ui.updateHistory();
        if(modelTask==null){session.progress("外部 AI 已连接");assistant.codex.refreshAccess();}
        else{
            modelTask.updateTransfer();
            modelTask.checkpoint(prompt,a.current().id());
            assistant.codex.started(prompt,images);
            session.host.start(images);
        }
        session.tick();
        return true;
    }

    static final class Usage {
        record Totals(int posts,int reports,int tools,long input,long cached,long output){}
        private int posts,reported,tools;
        private long input,cache,output;
        synchronized void post(){posts++;}
        synchronized void tool(){tools++;}
        synchronized Totals totals(){return new Totals(posts,reported,tools,input,cache,output);}
        synchronized void record(long in,long cached,long out){
            input+=in;output+=out;cache+=Math.max(0,cached);reported++;
        }
        synchronized String label(android.content.Context context){
            var line=new StringJoiner(" · ");
            line.add(context.getString(R.string.ai_usage_calls,posts,tools));
            if(reported==0)return line.add(context.getString(R.string.ai_usage_missing)).toString();
            if(reported<posts)line.add(context.getString(R.string.ai_usage_partial));
            String cached=cache>0?context.getString(R.string.ai_usage_cached,cache):"";
            return line.add(context.getString(R.string.ai_usage_tokens,input,cached,output)).toString();
        }
    }

    final class ProviderTask {
        private volatile DeviceExecutor device,page;
        DeviceExecutor surface(){var local=page;return local!=null?local:device;}
        boolean surfaceValid(){return page!=null?browser.granted(page):devices.granted(device);}
        boolean hasSurface(){var target=surface();return target!=null&&target.active();}
        private final AgentDriver driver;
        private final AgentProvider provider;
        private final LocalContext.Budget budget;
        private final LocalContext.OnDevice onDevice;
        private volatile AiRequestService.AgentTransfer transfer;
        private boolean checkpointed; // Accessed only by DISK.
        private final ApiVendor vendor=ApiVendor.selected;
        private volatile boolean posting;
        // Only the visible activity can acquire the service. A preference alone
        // cannot authorize a plan, a different key or an external session.
        private boolean permitted(){
            return !closed&&device==null&&page==null&&provider.sessionActive()
                &&vendor==ApiVendor.selected&&StudioActivity.backgroundTasks(a)
                &&(provider instanceof AcpDriver|| (onDevice!=null?LocalProfile.active():provider instanceof ApiProvider?vendor!=null:
                    provider instanceof ChatGptProvider&&assistant.codex.planBackground()));
        }
        boolean canTransfer(){
            var token=transfer;
            return token!=null&&token.ready()&&permitted();
        }
        void releaseTransfer(){
            var token=transfer;
            transfer=null;
            if(token!=null)token.close();
        }
        void checkTransfer(){
            if(!a.foreground()&&posting&&!canTransfer())
                interrupt(permitted()?a.getString(R.string.plan_background_unavailable):
                    "当前仅允许前台请求。已中断传输，请核对进度后继续，未自动重发。");
        }
        void updateTransfer(){
            if(!permitted()||current.question!=null||current.confirmation()!=null){
                releaseTransfer();
                checkTransfer();
            }else if(a.foreground()&&transfer==null){
                transfer=AiRequestService.supportAgent(a,()->{
                    transfer=null;
                    if(current!=null&&current.modelTask==this)checkTransfer();
                });
                if(transfer==null)a.hint(a.getString(R.string.ai_foreground_only).trim());
            }
        }
        // Wait before sending only. Never replay a POST whose delivery is ambiguous.
        void awaitProvider(boolean submit)throws IOException{
            int delay=200;
            long start=SystemClock.elapsedRealtime();
            while(!closed&&provider.sessionActive()){
                var token=transfer;
                // Give the service a chance to enter foreground before a fast Home.
                boolean starting=token!=null&&!token.ready()&&SystemClock.elapsedRealtime()-start<2000;
                if(!starting&&(a.foreground()||canTransfer())&&!browser.pages.paused()){
                    if(onDevice!=null||provider instanceof AcpDriver||AiRequestService.online(a)){
                        posting=submit;
                        // Close the race with onPause: it will either observe posting,
                        // or this second check will see the loss of authorization.
                        if(!closed&&(a.foreground()||canTransfer())&&!browser.pages.paused())return;
                        posting=false;
                    }else{
                        stage=ModelProvider.Stage.OFFLINE;
                        delay=Math.min(5000,delay*2);
                    }
                }else delay=200;
                try{Thread.sleep(delay);}
                catch(InterruptedException cancelled){Thread.currentThread().interrupt();throw new IOException("已取消");}
            }
            throw new IOException("任务已取消或账号已变化");
        }
        void checkpoint(String prompt,String revision){
            if(conversation.isEmpty())return;
            AiRequestService.DISK.execute(()->{
                try{
                    if(closed||!checkpointed&&history.hasReply()||!provider.sessionActive())return;
                    history.saveReply(obj("checkpoint","Agent · "+driver.engine().title,"agent",true,"at",System.currentTimeMillis(),
                        "prompt",prompt,"scope",origin,"revision",revision));
                    checkpointed=true;
                }catch(Exception ignored){ /* No automatic retry or plaintext fallback. */ }
            });
        }
        private volatile ModelProvider.Failure failure;
        private final AiHistory history;
        private final Usage usage=new Usage();
        private final ModelProvider.Observer observer=new ModelProvider.Observer(){
            @Override public void stage(ModelProvider.Stage next){
                stage=next;
                if(driver instanceof DshDriver dsh)dsh.network(next);
            }
            @Override public void received(int n){if(driver instanceof DshDriver dsh)dsh.received(n);}
            @Override public void beforePost()throws IOException{
                awaitProvider(true);
                if(closed||device!=null&&!device.active()||!provider.sessionActive())
                    throw new IOException("任务已取消或账号已变化");
                usage.post();
            }
            @Override public void usage(long in,long cached,long out){usage.record(in,cached,out);}
            @Override public void output(int count){stage=ModelProvider.Stage.OUTPUT;}
        };
        volatile ModelProvider.Stage stage;
        final ModelProvider.Selection selection;
        private final String conversation,origin;
        private JSONArray rows;
        String tab,log="";
        final TaskUsage counters=new TaskUsage();
        private String scope;
        volatile boolean closed;
        private final boolean browserOnly;
        ProviderTask(ModelProvider.Factory factory,ModelProvider.Selection choice,AgentDriver driver){
            this(factory,choice,driver,false);
        }
        ProviderTask(ModelProvider.Factory factory,ModelProvider.Selection choice,AgentDriver driver,boolean browserOnly){
            this.browserOnly=browserOnly;
            this.driver=Objects.requireNonNull(driver);
            provider=(AgentProvider)factory.open(observer);
            budget=provider instanceof LocalContext.Budgeted source?Objects.requireNonNull(source.budget()):LocalContext.Budget.FULL;
            onDevice=provider instanceof LocalContext.OnDevice local?local:null;
            selection=choice;scope=origin=a.current().key();
            if(driver instanceof DshDriver dsh)dsh.observer=observer;
            if(browserOnly||driver instanceof AcpDriver){
                // The offline exercise never reads or appends project history.
                // ACP authentication and session history stay in the CLI. Do not borrow the selected API store.
                history=null;conversation="";return;
            }
            // A late disk callback must never resolve a different signed-in account.
            var store=new AiHistory(a,vendor);
            String id=store.begin(origin);
            if(!id.isEmpty())try{store=store.scoped();}catch(IOException locked){id="";}
            history=store;conversation=id;
        }
        void prepare(JSONObject request)throws Exception{
            if(!budget.compact())request.put("sourceLibraryPresets",new JSONArray(a.libraries.names()));
            if(tab!=null||!log.isEmpty()){
                JSONObject attached=obj();
                if(tab!=null)attached.put("activeFile",tab).put("source","use read(path,offset) for the live revision");
                if(!log.isEmpty()){attached.put("log",budget.compact()?LocalContext.excerpt(log):log);log="";}
                request.put("attachments",attached);
            }
            if(history==null){rows=new JSONArray();return;}
            rows=AiRequestService.DISK.submit(()->history.turns(conversation)).get();
            if(rows.length()>0&&scope.equals(origin)){
                if(budget.compact()){
                    LocalContext.addHistory(request,rows,provider.contextTokens(selection,false));
                    return;
                }
                var page=AiHistory.context(rows,0,"",StudioActions.CHUNK);
                request.put("history",page.getJSONArray("history"));
                if(page.has("next"))request.put("olderOffset",page.getInt("next"));
            }
        }
        void close(){
            closed=true;
            releaseTransfer();
            if(page!=null)browser.stop();
            if(device!=null)devices.stop();
            provider.close();driver.close();
        }
        String stats(){return usage.label(a);}
        String receipt(long elapsed){
            var title=new StringJoiner(" · ").add("Agent").add(driver.engine().title);
            if(provider instanceof ChatGptProvider)title.add("ChatGPT");
            String model=Objects.toString(provider.modelName(),"");
            if(model.isBlank())model=selection.slug();
            if(!model.isBlank())title.add(model);
            if(!selection.effort().isBlank())title.add(selection.effort());
            title.add(a.getString(R.string.ai_task_elapsed,AiTransfer.duration(a,elapsed)));
            return title+"\n"+stats()+(driver instanceof DshDriver dsh?dsh.delayReceipt():"");
        }
        Usage.Totals totals(){return usage.totals();}
        void save(String prompt,String answer,JSONArray dialogue,boolean interrupted,JSONArray changes,String stats){
            if(!conversation.isEmpty())AiRequestService.DISK.execute(()->{
                try{history.append(conversation,prompt,answer,dialogue,interrupted,stats,changes);}
                catch(Exception e){main.post(()->{if(!a.isDestroyed())a.hint("任务已完成，未能保存历史");});}
            });
        }
    }

    private final class Session {
        final String prompt;
        final TaskRequest request;
        final Grant grant;
        final ProviderTask modelTask;
        final DriverHost host;
        final WebResearch web;
        boolean importedLibrary,declinedLibrary;
        final java.util.List<SourceLibrary> importedSources=new java.util.ArrayList<>();
        private int createdBookmark;
        private boolean inheritedSource,createdProject;
        private boolean automatic(){
            return host!=null&&!grant.manual()&&sent==revision&&(a.foreground()||modelTask.canTransfer());
        }
        private boolean requestedBuild(String op){return requestedBuild(op,false);}
        private boolean requestedBuild(String op,boolean testingDraft){
            if(!automatic()||!a.unchanged(expected)||inheritedSource)return false;
            if(!request.build(op)&&!(testingDraft&&op.equals("run")&&request.testDraft()&&!untrusted()&&
                    !actions.git.needsReview(a,expected,op)&&!GitActions.incoming(a,expected)))return false;
            // Git restore/switch and earlier external imports require their own trust decision.
            if(GitActions.incoming(a,expected)&&importedSources.isEmpty())return false;
            for(var spec:importedSources)if(!spec.intact(expected))return false;
            return currentTarget();
        }
        private boolean currentTarget(){
            return createdProject||modelTask.origin.equals(expected.key())||request.text().contains(expected.name);
        }
        private boolean automaticWorkspace(JSONObject c){
            if(!automatic()||!a.unchanged(expected))return false;
            var policy=ActionPolicy.of(c);
            boolean run=policy==ActionPolicy.WRITE?c.has("then")&&requestedBuild("run",true):
                policy==ActionPolicy.EXECUTE&&requestedBuild(c.optString("action"));
            return policy.requested(c,request,expected.name,currentTarget(),run,createdBookmark);
        }
        final StudioActions actions;
        Snapshot before;
        int revision,sent,answered;
        boolean applying,loadedDuringCommand,rebindAfterLoad;
        volatile boolean needsState;
        final List<String> updates=new ArrayList<>();
        final JSONArray dialogue=new JSONArray();
        final long startTime=SystemClock.elapsedRealtime();
        String title="";
        boolean waitingCodex;
        String question;
        final TaskUsage usage;
        android.app.AlertDialog confirmation(){return a.approvals.pending(this);}
        Runnable freshReview;
        boolean quota;
        boolean progressed,windowClosed;
        Project expected;
        String expectedInput;
        int expectedFps;
        Snapshot capture(Project project){
            expected=project;
            expectedInput=a.standardInput();
            expectedFps=a.ratePreference();
            return new Snapshot(project,a.activePath(),expectedInput,expectedFps);
        }
        // Only exclusive commands retain this slot across a main-thread callback.
        LocalBridge.Reply reply;
        final SdkReads sdkReads=new SdkReads(main);
        Thread worker;
        Object ownRun;
        RunFiles approvedOutputs;
        int outputEpoch;
        Bitmap initialFrame;
        String initialFrameId="";
        TaskChanges changes=new TaskChanges();
        Visit visit,departure;
        private Snapshot sampleCopy;
        private boolean pristineSample(){
            return sampleCopy!=null&&a.unchanged(sampleCopy.project())&&a.standardInput().equals(sampleCopy.input());
        }
        private String leaveVisit(){
            var old=visit==null?null:visit.point();
            visit=departure=null;
            if(old==null||!old.dirty()&&old.draft().input().isEmpty())return "";
            String note="「"+old.name()+"」的工程内容保留在「工程 → 恢复上一个工程」。"+
                (old.draft().input().isEmpty()?"":"标准输入仅在本次任务内保留。");
            if(a.foreground())a.hint(note);
            return note;
        }
        JSONObject lastCommand;
        Session(String prompt,Grant grant,ProviderTask modelTask){
            this.prompt=prompt;request=new TaskRequest(prompt);this.grant=grant;this.modelTask=modelTask;
            // Public research is scoped by the user's task, including in manual mode.
            // Enforce the local-data filter in both modes. Sending media stays separate.
            web=modelTask==null?null:new WebResearch(a,prompt,true);
            usage=modelTask!=null?modelTask.counters:new TaskUsage();
            dialogue.put(obj("user",prompt));
            actions=new StudioActions(a,ui,runner,true,new EditGuard(),
                modelTask==null?LocalContext.Budget.FULL:modelTask.budget);
            before=capture(a.current().copy());
            host=modelTask!=null?new DriverHost(modelTask):null;
        }
        String instructions(){
            return updates.isEmpty()?prompt:prompt+"\n补充："+String.join("\n补充：",updates);
        }
        void sendFrame(Bitmap frame,String source,String run){
            if(frame==null||run==null){failed("frame","当前没有可读取的视口画面");return;}
            if(!run.equals(runner.latestRunId())){failed("frame","运行已切换，请重新核对 execution_status");return;}
            assistant.codex.step((modelTask!=null&&modelTask.driver instanceof DshDriver?"仅本机预览":"已附上")+source+"  ·  "+frame.getWidth()+" × "+frame.getHeight());
            deliver("frame",obj("imageAttached",true,"source",source,"run",run.substring(0,8)),frame);
        }
        boolean valid(){
            if(current!=this)return false;
            if(modelTask!=null&&modelTask.page!=null&&!browser.granted(modelTask.page)){
                finish("网页操作已失效",false);return false;
            }
            if(modelTask!=null&&modelTask.device!=null&&!devices.granted(modelTask.device)){
                finish("设备授权已失效",false);return false;
            }
            if(host!=null&&host.agent.driver instanceof DshDriver dsh&&dsh.revoked()){
                var failure=host.agent.failure;
                if(failure!=null)quota=failure.reason==ModelProvider.Reason.QUOTA;
                finish(failure==null?dsh.interruption():failure.display(a::getString),false);return false;
            }
            if(host!=null&&!host.agent.provider.sessionActive()){
                finish(host.agent.provider instanceof AcpDriver acp?acp.interruption():host.agent.onDevice!=null?host.agent.onDevice.stopReason():
                    "账号或用量授权已变化，请重新发起任务",false);return false;
            }
            if(modelTask==null&&!a.foreground()||reply!=null&&!reply.active()){
                finish("工具连接已关闭",false);return false;
            }
            return true;
        }
        // Wait only at an action boundary. Browsing and editing are independent of the HTTP request.
        void advance(Runnable action){advance(action,false);}
        // Only non-interactive operations on the current project. The normal
        // edit, revision, trust and manual approval checks still follow dispatch.
        private boolean localAction(JSONObject command){
            if(command==null||command.has("then")||host==null||needsState||!currentTarget())return false;
            String op=command.optString("action");
            return SdkReads.supports(op)||ProjectFilters.tool(op)||switch(op){
                case "state","list","read","find","stat","diff","tools","help","recall","skill_list","skill_read",
                    "write","edit","mkdir","terminal_pwd","terminal_ls","terminal_cd","library_list" -> true;
                case "build" -> !runner.active()&&requestedBuild(op);
                case "overwrite","terminal_save" -> request.save();
                default -> false;
            };
        }
        void advance(Runnable action,boolean transfer){
            if(!valid())return;
            // Hold the driver turn boundary too. A reply already in flight cannot finish
            // the task or act on the old image while the user is operating the page.
            if(host!=null&&browser.pages.paused()){main.postDelayed(()->advance(action,transfer),this,180);return;}
            if((!a.foreground()&&!(transfer&&modelTask!=null&&modelTask.canTransfer()))||!a.projectName().equals(expected.name)){
                if(!transfer&&modelTask!=null&&!modelTask.posting)modelTask.releaseTransfer();
                progress(!a.foreground()?"等待回到前台":"等待返回「"+expected.name+"」");
                main.postDelayed(()->advance(action,transfer),this,350);return;
            }
            action.run();
        }
        void observeChanges(){
            if(a.unchanged(expected)&&expectedInput.equals(a.standardInput())&&expectedFps==a.ratePreference())return;
            Project latest=a.current().copy();
            if(host!=null)host.revokeDraft();
            Set<String> paths=EditGuard.differences(expected,latest);
            paths.forEach(actions.edits::modified);
            if(!expected.window.equals(latest.window))paths.add(TaskChanges.WINDOW);
            changes.manual(paths);
            if(!expectedInput.equals(a.standardInput()))paths.add("标准输入");
            if(expectedFps!=a.ratePreference())paths.add("帧率");
            initialFrame=null;
            before=capture(latest);
            actions.backed=actions.changed=false;
            if(modelTask!=null)assistant.codex.step("已同步手动修改  "+clip(paths.stream().map(ToolSummary::object).collect(java.util.stream.Collectors.joining("、")),90));
        }
        void later(Runnable action,long delay){
            main.postDelayed(()->advance(action),this,delay);
        }
        void progress(String label){
            title=label;
            waitingCodex=false;
            render();
        }
        // Only static stage labels can appear on a stop receipt. Tool titles may contain project data.
        String waitLabel(){
            if(modelTask==null||confirmation()!=null)return null;
            var stage=modelTask.stage;
            if(modelTask.driver instanceof DshDriver dsh){
                String detail=dsh.stage(stage);
                if(detail!=null)return detail;
                if(stage!=ModelProvider.Stage.OFFLINE)return null;
            }
            if(stage!=null)return AiTransfer.label(stage);
            return waitingCodex&&modelTask.driver instanceof CodexDriver codex?codex.replyStage():null;
        }
        void render(){
            String phase=title;
            String label=waitLabel();
            if(label!=null&&a.foreground()&&a.projectName().equals(expected.name)){
                phase=sent!=revision?"已收到补充，等待本次回复结束":(usage.steps()==0&&modelTask!=null&&
                        modelTask.driver instanceof DshDriver?"":"第 "+usage.steps()+" 步 · ")+label;
            }
            if(host!=null&&browser.pages.paused())phase="网页操作已暂停 · 点「继续 AI」恢复";
            String status=phase+(modelTask!=null&&modelTask.driver instanceof DshDriver?" · 总计 ":" · ")+AiTransfer.duration(a,SystemClock.elapsedRealtime()-startTime);
            panel.progress(status);
            if(modelTask!=null)assistant.codex.running(status);
        }
        boolean termuxHelpShown;
        void tick(){
            if(current!=this)return;
            if(!termuxHelpShown&&modelTask!=null&&modelTask.driver instanceof DshDriver dsh&&
                a.foreground()&&confirmation()==null&&question==null&&dsh.waitingLocally()){
                termuxHelpShown=true;
                assistant.codex.step("本机 SDK 暂无新回执。可切到 Termux 再返回，检查系统是否限制了 Termux 后台运行。停止后可复制脱敏状态，请勿重复发送。");
            }
            render();
            main.postDelayed(this::tick,this,1000);
        }
        void finish(String message,boolean ok){finish(message,ok,true);}
        void finish(String message,boolean ok,boolean show){finish(message,ok,show,"");}
        void finish(String message,boolean ok,boolean show,String replyText){
            if(current!=this)return;
            if(modelTask!=null&&modelTask.onDevice!=null)
                LocalModel.record(a,obj("event","finish","ok",ok));
            if(!ok&&host!=null&&host.pendingSteer()&&modelTask.driver instanceof CodexDriver)
                message+="\n"+a.getString(R.string.engine_codex_unconfirmed);
            String stoppedAt=!ok&&modelTask!=null&&modelTask.driver instanceof CodexDriver
                &&message.equals(a.getString(R.string.ui_task_stopped))?waitLabel():null;
            if(!ok&&modelTask!=null&&modelTask.driver instanceof DshDriver dsh&&message.equals(a.getString(R.string.ui_task_stopped))){
                String last=waitLabel();
                stoppedAt=(last==null?"工具执行或审批":last)+" · 已核验 "+dsh.verified()+" 次回复";
            }
            String notice=leaveVisit();
            if(!notice.isEmpty())message+="\n"+notice;
            current=null;
            runner.updateAwake();
            ui.updateHistory();
            ui.endTaskTerminal();
            if(modelTask==null)assistant.codex.refreshAccess();
            a.controls.clear();
            main.removeCallbacksAndMessages(this);
            actions.git.clear();
            sdkReads.cancelAll(message);
            if(web!=null){web.close();a.libraries.close();}
            if(worker!=null)worker.interrupt();
            if(host!=null)host.close();
            a.approvals.dismiss(this);
            runner.cancelGesture(this);
            String stats="";
            boolean interrupted=!ok&&progressed;
            if(modelTask!=null){
                if(ok&&worker==null&&modelTask.page!=null&&browser.release(modelTask.page,pageReceiver())){
                    modelTask.page=null;
                }
                if(ok&&worker==null&&modelTask.device!=null&&devices.release(modelTask.device))
                    modelTask.device=null;
                if(!(modelTask.driver instanceof AcpDriver))assistant.codex.recordUsage(modelTask.stats());
                modelTask.close();
                String receipt=modelTask.receipt(SystemClock.elapsedRealtime()-startTime)+web.receipt();
                if(stoppedAt!=null)receipt+="\n停止时 · "+stoppedAt;
                stats=receipt;
                if(!a.skills.used().isEmpty())stats+="\nSkill "+a.skills.used();
                if(interrupted&&!message.equals(a.getString(R.string.ui_task_stopped)))message="任务已中断 · "+message;
                if(ok||interrupted)modelTask.save(instructions(),message,dialogue,interrupted,changes.archive(),receipt);
                // When the activity itself disappears before a turn can be saved,
                // leave the encrypted draft for manual review on the next launch.
                if(!modelTask.conversation.isEmpty()&&(!windowClosed||interrupted))AiRequestService.DISK.execute(()->{
                    if(modelTask.checkpointed)modelTask.history.forgetReply();
                });
            }
            if(!ok&&ownRun!=null&&runner.runToken()==ownRun)a.stop();
            if(reply!=null&&reply.active())reply.json(obj("status",ok?"ok":"error","message",message,"taskBudget",usage.state()));
            reply=null;
            if(actions.changed&&(!before.project().sameContents(expected)||!before.input().equals(expectedInput)||before.fps()!=expectedFps)){
                undo=before;after=new Snapshot(expected,a.activePath(),expectedInput,expectedFps);
            }else if(!canUndo()){undo=null;after=null;}
            changes.seal();
            if(modelTask!=null)assistant.codex.finished(message,ok,stats,quota,interrupted,changes,replyText);
            if(!ok&&modelTask!=null&&modelTask.driver instanceof DshDriver dsh)assistant.codex.dshStatus(dsh);
            panel.result(ok,show&&modelTask!=null);
        }
        /** The driver owns the conversation. Only Session may admit a request or touch Studio. */
        final class DriverHost implements AgentDriver.Host {
            final ProviderTask agent;
            final TaskActions taskActions;
            private Thread thread;
            private volatile boolean vision;
            private volatile boolean sawPage;
            private boolean webReturned,webClosed,detachedWeb;
            private boolean windowOpened;
            private volatile boolean selectedLocalTab;
            private final boolean pageTask,pageHint;
            private final String suggestedPage;
            private volatile AgentDriver.Model selected;
            private boolean selectedImagesAllowed;
            private final List<AiImage> queued=new ArrayList<>();
            private long imageBytes;
            private String imageCall;
            // Only the main thread admits references. Reconcile retained image
            // data with each serialized prompt, including after context compression.
            boolean reserve(List<AiImage> images){
                long next=imageBytes+AiImage.cost(images);
                if(next>AiImage.BUDGET)return false;
                imageBytes=next;
                return true;
            }
            private int callsThisTurn;
            private int steering;
            private boolean pendingSteer(){
                return steering==revision&&sent!=revision&&queued.isEmpty()&&!webClosed&&!webReturned;
            }
            private boolean answeredQuestion;
            private final StringBuilder visible=new StringBuilder();
            private long lastPaint;
            DriverHost(ProviderTask agent){
                this.agent=agent;
                // A site name is an address hint, not a tool restriction. Only the offline
                // exercise gets a browser-only menu. Public navigation is independent of image delivery.
                pageHint=agent.device==null&&browser.pages.requested(prompt);
                pageTask=agent.browserOnly;
                suggestedPage=pageHint?browser.pages.suggested(prompt):"";
                taskActions=new TaskActions(main,(command,pending)->
                    advance(()->dispatch(command,pending,null),localAction(command)),this::preview,
                    ()->agent.hasSurface()&&(vision||agent.page!=null&&agent.device==null),
                    agent.device!=null?agent.device.slots():null,agent.budget,(id,summary)->{
                        if(current==Session.this)assistant.codex.describe(id,summary);
                    });
            }
            void start(List<AiImage> images){
                selectedImagesAllowed=!images.isEmpty();
                if(!reserve(images)){finish(a.getString(R.string.ai_images_too_large),false);return;}
                var packet=pageTask?obj("task",prompt,"taskBudget",usage.agentState(),"referenceImages",AiImage.metadata(images)):
                    actions.budget.compact()?obj("task",prompt,"project",expected.name,
                    "sources",LocalContext.sources(expected,0)):
                    obj("task",prompt,"state",actions.state(),"taskBudget",usage.agentState(),
                    "imageAttached",!images.isEmpty(),"referenceImages",AiImage.metadata(images),"library",true);
                if(!suggestedPage.isEmpty())try{packet.put("suggestedPage",suggestedPage);}
                catch(JSONException invalid){finish("无法准备网页任务",false);return;}
                try{if(!pageTask)attachSkills(packet);}catch(Exception invalid){finish(invalid.getMessage(),false);return;}
                agent.stage=ModelProvider.Stage.PREPARING;
                progress("正在准备任务");
                thread=new Thread(()->{
                    try{
                        agent.awaitProvider(false);
                        boolean modelImages=!images.isEmpty()||agent.device!=null||pageTask;
                        var model=agent.provider.agentSpec(agent.selection,modelImages);
                        if(agent.provider instanceof ChatGptProvider plan&&agent.selection.slug().isEmpty())
                            main.post(()->{
                                if(current==Session.this&&agent.provider==plan&&plan.sessionActive())
                                    assistant.codex.resolvedPlanModel(model.id(),modelImages);
                            });
                        if(!agent.driver.engine().supports(model.provider())){
                            main.post(()->finish(a.getString(R.string.engine_unsupported_account),false));return;
                        }
                        if(agent.driver instanceof CodexDriver&&!images.isEmpty()&&!model.vision()){
                            main.post(()->advance(()->{
                                assistant.codex.unsupportedImages(images);
                                finish(a.getString(R.string.ai_images_no_vision),false);
                            }));return;
                        }
                        if((agent.device!=null||pageTask)&&!model.vision()){
                            main.post(()->finish(pageTask?"浏览网页需要支持图片的模型":"设备控制需要支持图片的模型",false));return;
                        }
                        selected=agent.driver instanceof DshDriver?new AgentDriver.Model(model.provider(),model.id(),
                            model.effort(),model.contextTokens(),model.outputTokens(),false):model;
                        vision=selected.vision();
                        if(agent.driver instanceof CodexDriver codex){
                            agent.stage=ModelProvider.Stage.PREPARING;
                            codex.preparingContext();
                        }
                        if(pageTask)agent.rows=new JSONArray();else agent.prepare(packet);
                        boolean pages=agent.device==null&&(vision||!agent.budget.compact());
                        boolean ready=pages&&(!grant.manual()&&admitted(true,()->a.foreground()&&continuingPage())||
                            browser.pages.currentRequest(prompt));
                        taskActions.configureBrowser(pageTask,pages,()->(ready||selectedLocalTab)&&agent.device==null,vision);
                        if(ready)packet.put("browserReady",true);
                        String guide=agent.budget.compact()?LocalContext.GUIDE:pageTask?StudioActions.BROWSER_GUIDE:StudioActions.TOOL_GUIDE+
                            "\n"+StudioActions.TERMINAL_GUIDE+(pages?"\n所有 browser_* 均为 browser 的 op。只打开内置浏览器用 browser(op=browser_open)，仅用户要求访问网站时加 url。\n"+
                                (vision?StudioActions.BROWSER_GUIDE:StudioActions.TEXT_BROWSER_GUIDE):"");
                        if(agent.driver instanceof AcpDriver acp){
                            if(!admitted(true,()->{
                                observeChanges();
                                if(sent!=revision||!draftCurrent())return false;
                                usage.request(packet.toString().length(),!images.isEmpty());
                                progress("Antigravity · "+acp.modelName());
                                return true;
                            }))throw new CodexStdio.Changed();
                        }
                        String answer=agent.driver.run(this,model,guide,packet.toString(),
                            AiImage.urls(images));
                        main.post(()->advance(()->{
                            if(sent!=revision){finish("回复已过时，请按最新补充继续",false);return;}
                            if(pageTask&&!sawPage&&!windowOpened){finish(a.getString(R.string.browser_not_viewed),false);return;}
                            if(answer==null||answer.isBlank()){finish("模型未返回总结",false);return;}
                            finish(answer,true,true,answer);
                        },true));
                    }catch(Exception|LinkageError failure){
                        // Library exceptions may contain private request data. Only display
                        // failures produced by Studio's account-bound provider.
                        var error=agent.failure!=null?agent.failure:
                            failure instanceof ModelProvider.Failure f?f:null;
                        main.post(()->advance(()->{
                            quota=error!=null&&error.reason==ModelProvider.Reason.QUOTA;
                            if(selected==null&&error!=null&&error.reason==ModelProvider.Reason.NO_VISION
                                    &&agent.driver instanceof CodexDriver&&!images.isEmpty())
                                assistant.codex.unsupportedImages(images);
                            String reason=failure instanceof CodexStdio.Changed?a.getString(R.string.engine_codex_changed):
                                failure instanceof AgentDriver.IterationLimit?failure.getMessage():"Agent 请求未完成，请检查进度后继续";
                            if(agent.driver instanceof CodexDriver codex){
                                finish(codex.describe(failure,error,agent.stage),false);
                            }else finish(error==null?reason:error.display(a::getString),false);
                        },error==null||error.reason!=ModelProvider.Reason.NO_VISION));
                    }
                },"Studio-Agent");
                thread.start();
            }
            void close(){
                draftClosed=true;
                for(var wait:draftWaits)wait.cancel(false);
                taskActions.close();
                if(thread!=null)thread.interrupt();
            }
            @Override public AgentDriver.Actions actions(){return taskActions;}
            private volatile boolean draftClosed;
            private final Set<CompletableFuture<?>> draftWaits=ConcurrentHashMap.newKeySet();
            private BoundActions binding;
            private WorkingCopy copy;
            // A manual edit revokes this workspace even if the text is later restored.
            // Structural edits replace the live Project, so compare its identity too.
            // Only a successful host mutation can advance an existing binding.
            private boolean draftCurrent(){return copy==null||copy.bound==a.current();}
            private void revokeDraft(){
                if(copy!=null){copy.bound=null;copy.draft.invalidate();}
            }
            private void projectLoaded(){
                if(copy!=null){
                    copy.moved=true;
                    copy.bound=a.current();
                    copy.draft.invalidate();
                }
            }
            private void publishedDraft(){
                if(copy!=null&&copy.bound!=null){copy.bound=a.current();copy.draft.invalidate();}
            }

            @Override public AgentDriver.Workspace workspace()throws IOException{
                if(agent.driver.engine()==AgentDriver.Engine.ADK||agent.device!=null)
                    throw new IOException("此任务没有本地工程访问权");
                return onEditor(true,done->{
                    if(binding==null){
                        if(pageTask)binding=new BrowserWorkspace();
                        else binding=copy=new WorkingCopy();
                    }
                    done.complete(binding);
                });
            }
            private void requireEditor()throws IOException{requireEditor(false);}
            private void requireEditor(boolean snapshot)throws IOException{
                if(!draftCurrent())throw new CliSession.Conflict();
                if(!valid()||(!a.foreground()&&!(snapshot&&agent.canTransfer()))||agent.closed||a.controls.clicking()||a.gitVisible()||
                        ui.commandsVisible()&&!ui.taskTerminal()||browser.pages.paused()||
                        !agent.scope.equals(a.current().key())||!expected.key().equals(agent.scope)||
                        (!snapshot&&needsState)||rebindAfterLoad||reply!=null||confirmation()!=null||question!=null||
                        (sent!=revision&&!(snapshot&&pendingSteer()))||agent.vendor!=ApiVendor.selected||
                        grant.manual()!=(a.approvalMode()==Approval.MANUAL)||
                        !agent.conversation.isEmpty()&&(!agent.history.enabled()||
                            !agent.conversation.equals(agent.history.selected(agent.origin))))
                    throw new IOException("工程或任务授权已变化");
            }
            private interface EditorCall<T> {void accept(CompletableFuture<T> done)throws IOException;}
            // No Binder or driver worker holds an Activity lock while waiting for
            // a foreground window or a person. A stop releases every waiter.
            private <T> T onEditor(EditorCall<T> call)throws IOException{return onEditor(false,call);}
            private <T> T onEditor(boolean snapshot,EditorCall<T> call)throws IOException{
                if(Looper.myLooper()==Looper.getMainLooper())throw new IOException("需要工作线程");
                var done=new CompletableFuture<T>();
                draftWaits.add(done);
                try{
                    if(draftClosed||agent.closed||Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                    main.postAtTime(()->advance(()->{
                        if(done.isDone())return;
                        try{
                            requireEditor(snapshot);
                            observeChanges();
                            if(!draftCurrent())throw new CliSession.Conflict();
                            call.accept(done);
                        }catch(IOException|RuntimeException failure){done.completeExceptionally(failure);}
                    },snapshot),Session.this,SystemClock.uptimeMillis());
                    return done.get();
                }catch(InterruptedException cancelled){
                    Thread.currentThread().interrupt();throw new InterruptedIOException();
                }catch(CancellationException cancelled){throw new InterruptedIOException();}
                catch(ExecutionException failed){
                    if(failed.getCause() instanceof IOException checked)throw checked;
                    throw new IOException("工程同步失败");
                }finally{done.cancel(false);draftWaits.remove(done);}
            }
            /** A task ticket and its review belong to the same target throughout dispatch. */
            private abstract class BoundActions implements AgentDriver.Workspace {
                abstract boolean matches(AgentDriver.Draft target);
                private volatile AgentDriver.Draft pinned;
                private volatile Decision approved;
                @Override public boolean awaitingState(){return needsState;}
                @Override public Prepared prepare(AgentDriver.Draft target,String name,String arguments)throws IOException{
                    return onEditor(true,done->{
                        try{
                            if(sent!=revision||answeredQuestion){done.complete(null);return;}
                            JSONObject raw;
                            try{raw=taskActions.bind(name,arguments);}
                            catch(IOException|JSONException invalid){
                                // Binding is side-effect free. Return a tool error to the authenticated
                                // caller so it can correct the arguments. Never grant or dispatch here.
                                if(needsState||!matches(target)){done.complete(null);return;}
                                var error=taskActions.invalid(name,invalid);
                                done.complete((actions,draftTarget,tool,args)->error);
                                return;
                            }
                            var command=normalize(raw);
                            boolean state="state".equals(command.opt("action"));
                            if(!state&&(needsState||!matches(target))){
                                // A rejection is a tool result. A form decline loses the state recovery hint.
                                // This callback can only return the error, even if the project changes again.
                                done.complete((actions,draftTarget,tool,args)->new AgentDriver.Result(CHECK_PROJECT,true));
                                return;
                            }
                            var decision=decide(command);
                            Consumer<Decision> complete=checked->done.complete((actions,draftTarget,tool,args)->{
                                // Called once after CliMcpBindings consumes the authenticated item.
                                approved=checked;
                                try{return invoke(actions,draftTarget,tool,args);}
                                finally{approved=null;}
                            });
                            var review=decision.review();
                            if(review.warning()==null)complete.accept(decision);
                            else Session.this.confirmDecision(command,decision,complete);
                        }catch(Exception invalid){done.complete(null);}
                    });
                }
                @Override public AgentDriver.Result invoke(AgentDriver.Actions actions,AgentDriver.Draft target,
                        String name,String arguments)throws IOException{
                    // CliSession serializes MCP calls. Validate again after the UI queue,
                    // not just when the provider response or MCP request arrived.
                    pinned=target;
                    try{
                        var result=actions.call(name,arguments);
                        if((agent.driver instanceof AcpDriver||agent.driver instanceof DshDriver)&&!result.error())
                            onEditor(true,done->{answeredQuestion=false;done.complete(true);});
                        return result;
                    }
                    finally{pinned=null;}
                }
                boolean accepts(String op){
                    var target=pinned;
                    if(pageTask)return !needsState&&matches(target);
                    if(target==null||op.equals("state"))return true;
                    return !needsState&&matches(target);
                }
            }
            private final class BrowserWorkspace extends BoundActions {
                // Only the browser menu is bound. This token cannot be used as an editor draft.
                private final AgentDriver.Draft token=new AgentDriver.Draft("",UUID.randomUUID().toString(),Map.of());
                @Override boolean matches(AgentDriver.Draft target){return target==token;}
                @Override public boolean browserOnly(){return true;}
                @Override public String scope(){return token.revision();}
                @Override public AgentDriver.Draft snapshot()throws IOException{
                    return onEditor(true,done->done.complete(token));
                }
                @Override public boolean automatic(){return false;}
                @Override public boolean confirm(String summary){return false;}
                @Override public boolean confirmPatch(String summary,Set<String> paths){return false;}
                @Override public AgentDriver.Draft commit(AgentDriver.Draft base,Map<String,String> files,String receipt)throws IOException{
                    throw new IOException("网页自测无工程写入权限");
                }
            }
            private final class WorkingCopy extends BoundActions {
                final CliDraft draft=new CliDraft(a,CliDraft.scope(selected.provider(),agent.history==null?"":agent.history.profileId(),
                    agent.origin,agent.conversation));
                private Project bound=a.current();
                private volatile boolean moved=needsState||!agent.origin.equals(agent.scope);
                @Override boolean matches(AgentDriver.Draft target){return draft.matches(target,a.current(),revision);}
                @Override public String scope(){return draft.scope();}
                @Override public boolean remember(){return !moved&&!agent.conversation.isEmpty()&&agent.history.enabled();}
                private boolean autoAllowed(){
                    return !requireReview()&&!inheritedSource&&!actions.git.needsReview(a,expected,"write");
                }
                @Override public boolean automatic(){
                    try{return onEditor(done->done.complete(autoAllowed()));}
                    catch(IOException unavailable){return false;}
                }
                @Override public AgentDriver.Draft snapshot()throws IOException{
                    return onEditor(true,done->done.complete(draft.snapshot(expected,pendingSteer()?sent:revision)));
                }
                @Override public boolean confirm(String summary)throws IOException{
                    return review(summary,Set.of());
                }
                @Override public boolean confirmPatch(String summary,Set<String> paths)throws IOException{
                    if(paths.isEmpty())throw new IOException("缺少补丁目标");
                    var targets=Set.copyOf(paths);
                    for(String path:targets){
                        Project.requireTextFile(path);
                        if(Project.document(path))throw new IOException("未授权的补丁目标");
                    }
                    return review(summary,targets);
                }
                private boolean review(String summary,Set<String> paths)throws IOException{
                    if(summary==null||summary.isBlank())throw new IOException("缺少操作说明");
                    String warning=paths.isEmpty()?summary:
                        "仅允许本次修改以下工程文件并写入草稿\n"+String.join("\n",new TreeSet<>(paths))+"\n\n"+summary;
                    if(warning.length()>32000)throw new IOException("内容过长，请拆分操作后核对");
                    return onEditor(done->{
                        draft.clearReview();
                        Session.this.confirm(obj("action","cli"),warning,null,()->{
                            if(done.isDone())return;
                            try{
                                requireEditor();
                                if(!paths.isEmpty())draft.review(expected,revision,paths,assistant.grantEpoch());
                                done.complete(true);
                            }catch(IOException problem){done.completeExceptionally(problem);}
                        });
                    });
                }
                @Override public AgentDriver.Draft commit(AgentDriver.Draft base,Map<String,String> files,String receipt)throws IOException{
                    var proposed=Map.copyOf(files);
                    return onEditor(done->{
                        var edit=draft.plan(a,expected,revision,actions.edits,base,proposed,receipt,assistant.grantEpoch());
                        if(edit==null){done.complete(draft.snapshot(expected,revision));return;}
                        Runnable apply=()->{
                            if(done.isDone())return;
                            try{
                                requireEditor();
                                applying=true;
                                try{draft.publish(edit,a.current(),revision,actions::publishDraft);}
                                finally{applying=false;}
                                bound=a.current();
                                initialFrame=null;
                                changes.record(expected,edit.next());
                                capture(edit.next().copy());
                                previewProject=expected.name;preview=changes;
                                progressed=true;
                                assistant.codex.step("已更新工程草稿 · "+edit.paths().size()+" 个文件");
                                done.complete(draft.snapshot(expected,revision));
                            }catch(IOException|RuntimeException failure){done.completeExceptionally(failure);}
                        };
                        if(edit.approved()||autoAllowed())apply.run();
                        else Session.this.confirm(obj("action","cli"),edit.warning(),null,apply);
                    });
                }
            }

            // The driver runs on cancellable IO workers. Stop interrupts these waits,
            // including approvals, a paused activity and an unanswered question.
            private <T> T admitted(boolean transfer,Supplier<T> admission)throws IOException{
                var done=new CompletableFuture<T>();
                main.postAtTime(()->advance(()->{
                    try{done.complete(admission.get());}
                    catch(RuntimeException failure){done.completeExceptionally(failure);}
                },transfer),Session.this,SystemClock.uptimeMillis());
                try{return done.get();}
                catch(InterruptedException cancelled){
                    Thread.currentThread().interrupt();
                    throw new IOException("任务已取消");
                }catch(ExecutionException failed){throw new IOException("任务已失效");}
            }
            @Override public void resumeMessages(Set<String> digests){
                if(agent.driver.engine()==AgentDriver.Engine.CODEX&&agent.provider instanceof ChatGptProvider plan)
                    plan.resumeMessages(digests);
            }
            @Override public void post(String payload,Consumer<String> event)throws Exception{
                try{
                    agent.awaitProvider(false);
                    boolean codex=agent.driver.engine()==AgentDriver.Engine.CODEX;
                    AgentProvider.Admission admission=(characters,image)->{
                        if(!admitted(true,()->{
                            if(codex){
                                if(pendingSteer()&&((CodexDriver)agent.driver).delivered()==revision){
                                    sent=revision;
                                    assistant.codex.partial("");
                                }
                                if(sent!=revision&&!pendingSteer()||!queued.isEmpty()||webClosed||webReturned)return false;
                            }
                            observeChanges();
                            if(!draftCurrent())return false;
                            usage.request(characters,image);
                            // Older in-flight payloads exclude not-yet-steered images.
                            if(!codex||!pendingSteer())
                                imageBytes=Math.max(0,payload.length()-characters)*3L/4+AiImage.cost(queued);
                            callsThisTurn=0;
                            answeredQuestion=false;
                            visible.setLength(0);
                            lastPaint=0;
                            agent.stage=ModelProvider.Stage.PREPARING;
                            progress("第 "+usage.steps()+" 步 · "+(codex?"等待 Codex 处理回复":
                                agent.onDevice!=null?"准备本地推理":agent.driver instanceof DshDriver?"等待 DeepSeek 响应":"正在思考"));
                            waitingCodex=codex;
                            return true;
                        }))throw new CodexStdio.Changed();
                    };
                    if(codex)agent.provider.streamCodex(agent.selection,payload,event,admission);
                    else if(agent.driver instanceof DshDriver){
                        if(!(agent.provider instanceof ApiProvider api))throw new IOException();
                        api.streamDsh(agent.selection,payload,event,admission);
                    }else agent.provider.stream(agent.selection,payload,event,admission);
                }catch(ModelProvider.Failure failure){agent.failure=failure;throw failure;}
                finally{agent.posting=false;}
            }
            @Override public void text(String delta){
                main.postAtTime(()->{
                    if(current!=Session.this||sent!=revision)return;
                    visible.append(delta);
                    long now=SystemClock.uptimeMillis();
                    if(!a.foreground()||now-lastPaint<50)return;
                    lastPaint=now;
                    assistant.codex.partial(visible.toString());
                },Session.this,SystemClock.uptimeMillis());
            }
            @Override public AgentDriver.Turn update()throws IOException{
                record Addition(String text,List<AiImage> images){}
                Addition addition=admitted(true,()->{
                    agent.stage=null;
                    if(sent==revision&&queued.isEmpty()&&!webReturned&&!webClosed)return null;
                    // The app-server consumes supplements via turn/steer.
                    // A workspace or browser change must still invalidate the turn.
                    if(agent.driver instanceof AcpDriver||agent.driver instanceof DshDriver)return new Addition("",List.of());
                    if(agent.driver.engine()==AgentDriver.Engine.CODEX)
                        return pendingSteer()?null:new Addition("",List.of());
                    String amendment=String.join("\n",updates.subList(sent,revision));
                    if(webClosed){
                        webClosed=false;
                        amendment+="\n用户关闭了浏览器或共享标签，原网页和旧操作已失效。继续当前任务，若仍需要网页，可以用 "+
                            (pageTask?"browser_open":"browser(op=browser_open)")+" 重新打开需要的网址。不要重复已经提交的操作。";
                    }
                    if(webReturned){
                        webReturned=false;
                        amendment+="\n用户刚操作了当前标签或恢复了 AI 操作。旧画面和操作已失效。先用 "+
                            (pageTask?"browser_view":"browser(op=browser_view)")+
                            " 重新查看当前页，再继续原任务。不要重开起始网址。其他未授权标签仍不可访问。";
                    }
                    var images=List.copyOf(queued);
                    queued.clear();
                    if(!images.isEmpty())amendment+="\n用户补充的参考图（按顺序，仅供本次任务使用）\n"+AiImage.metadata(images);
                    sent=revision;
                    visible.setLength(0);
                    assistant.codex.partial("");
                    return new Addition(amendment,images);
                });
                return addition==null?null:new AgentDriver.Turn(addition.text(),AiImage.urls(addition.images()));
            }
            @Override public void tool(String id,String name,AgentDriver.Phase phase){
                if(agent.onDevice!=null)
                    LocalModel.record(a,obj("event","tool","id",id,"name",name,"phase",phase.name()));
                main.postAtTime(()->{
                    if(current!=Session.this)return;
                    if(agent.driver instanceof CodexDriver&&CodexDriver.nativeLabel(name)!=null){
                        if(phase==AgentDriver.Phase.STARTED)agent.usage.tool();
                        assistant.codex.tool(id,CodexDriver.nativeLabel(name),phase);
                        return;
                    }
                    if(!taskActions.menu().advertised(name))return;
                    if(visible.length()!=0){
                        assistant.codex.partial("");
                        if(sent==revision)assistant.codex.reply(visible.toString());
                        visible.setLength(0);
                    }
                    // Only immutable SDK queries may overlap. Their results have no images.
                    if(phase==AgentDriver.Phase.STARTED&&!SdkReads.supports(name))imageCall=id;
                    assistant.codex.tool(id,taskActions.menu().label(name),phase);
                },Session.this,SystemClock.uptimeMillis());
            }
            boolean preview(JSONObject result,byte[] png)throws IOException{
                String run=result.optString("run");
                String label=result.optString("path",result.optString("source","运行画面"))+
                    (run.isEmpty()?"":" · #"+run);
                var image=new AiImage(label,png);
                // The card remains useful on the phone even for text-only models.
                boolean send=admitted(false,()->{
                    boolean include=vision&&sent==revision&&reserve(List.of(image));
                    if(result.has("deviceFrame")){
                        // Text gets only the existing filtered web metadata, never the PNG.
                        // The frame is still single-use, must match the live task, and is tainted.
                        boolean controls=!vision&&agent.device==null&&agent.page!=null&&
                            StudioActionSchema.browser(agent.page.slots())&&result.optJSONArray("controls")!=null;
                        boolean valid=(include||controls)&&sent==revision&&agent.surfaceValid()&&!browser.pages.paused()&&
                            agent.surface().shared(result.optString("deviceFrame"));
                        if(!valid){
                            result.remove("controls");
                            result.remove("deviceFrame");
                        }else sawPage=true;
                        include&=valid;
                    }
                    assistant.codex.image(imageCall,image,include);
                    return include;
                });
                if(!send)try{
                    boolean page=!vision&&result.has("deviceFrame")&&result.has("controls");
                    if(!page)result.remove("controls");
                    result.put("imageAttached",false).put("imageUnavailable",page?
                        "仅提供已授权页面状态和可见控件，不含截图。":!vision?
                        "此模型不支持图片，仅供用户预览，请按日志核对":"图片超出当前请求的内存预算或已收到用户补充，仅供本机预览");
                }catch(JSONException impossible){throw new IllegalStateException(impossible);}
                return send;
            }
        }

        void attachSkills(JSONObject packet)throws Exception{
            JSONObject available=a.skills.catalog(expected,false,0);
            if(available.getJSONArray("skills").length()>0)packet.put("availableSkills",available);
            JSONArray selected=a.skills.attached(expected,ProjectSkills.Use.ATTACH,false,Project.SOURCE_LIMIT);
            if(selected.length()>0){
                packet.put("selectedSkills",selected);
                a.skills.recordAttachments();
            }
        }
        void command(String raw,LocalBridge.Reply incoming){
            JSONObject c=null;
            String problem="请按协议返回单个有效 JSON 指令，检查 action、参数名称和类型";
            try{c=StudioActions.parse(raw);}
            catch(Exception invalid){
                // Only relay validation messages we generated, never raw data from the JSON decoder.
                if(invalid.getClass()==IOException.class)problem=invalid.getMessage();
            }
            dispatch(c,incoming,problem);
        }
        void dispatch(JSONObject c,LocalBridge.Reply incoming,String problem){
            if(!valid()){
                if(incoming!=null&&incoming.active())incoming.error("任务已失效");
                return;
            }
            if(!incoming.active())return;
            if(browser.pages.paused()||!a.foreground()&&(!localAction(c)||!modelTask.canTransfer())){
                advance(()->dispatch(c,incoming,problem),localAction(c));
                return;
            }
            if(reply!=null||confirmation()!=null){incoming.error("上一条指令尚未完成");return;}
            if(host!=null&&(sent!=revision||host.answeredQuestion)){
                incoming.error("用户已补充要求，本批余下的指令已失效");return;
            }
            if(c==null){incoming.error(problem);return;}
            if(needsState){
                if(!"state".equals(c.optString("action"))){incoming.error(CHECK_PROJECT);return;}
                // Manual switches are reported before StudioActivity replaces the
                // workspace. Capture the new snapshot only when state is read.
                if(host==null)before=capture(a.current().copy());
            }
            if(!sdkReads.accepts(c.optString("action"))){
                incoming.error("上一条指令尚未完成");return;
            }
            observeChanges();
            if(host!=null&&host.binding!=null&&!host.binding.accepts(c.optString("action"))){
                incoming.error(CHECK_PROJECT);return;
            }
            if(host!=null&&!host.draftCurrent()){incoming.error("工程已变化，请核对后重新发送");return;}
            reply=incoming;
            incoming.onCancel(()->{
                if(current==this&&reply==incoming)finish("工具请求已取消或超时，保留此前的进度",false);
            });
            if(host==null||host.callsThisTurn++>0)usage.step();
            command(c);
        }
        private TerminalActions terminal=new TerminalActions();
        private void cancelForReload(){
            // Only calls whose callbacks check the exact reply identity are detachable.
            // Finish the abandoned tool with an error. Never submit a question or accept a dialog.
            if(reply==null)return;
            String op=lastCommand==null?"":lastCommand.has("then")?"run":lastCommand.optString("action");
            if(confirmation()==null&&question==null&&!op.startsWith("git_")&&
                !Set.of("library_import","web_search","web_fetch","projects","samples","capabilities","sdk_list","export_check","run","build","play").contains(op))return;
            var stale=reply;
            reply=null;
            a.approvals.dismiss(this);freshReview=null;
            question=null;
            if(worker!=null){worker.interrupt();worker=null;}
            stale.error("工程已手动切换，旧请求作废。请重新核对当前工程。");
        }
        private void resetProjectState(){
            sampleCopy=null;
            actions.edits.clear();actions.git.clear();
            changes.clear();initialFrame=null;initialFrameId="";
            ownRun=null;approvedOutputs=null;outputEpoch=0;
            pagePlan=null;terminal=new TerminalActions();importedSources.clear();
            inheritedSource=createdProject=false;
            a.controls.clear();
        }
        private WebPanel.Plan pagePlan;
        private boolean viewOnly;
        private static boolean toolbar(JSONObject c,String... modes){
            return c.optString("action").equals("browser_window")&&java.util.List.of(modes).contains(c.optString("target"));
        }
        private void releasePage()throws IOException{
            if(modelTask.page==null)return;
            if(!browser.release(modelTask.page))
                throw new IOException("网页任务已变化");
            modelTask.page=null;
        }
        private String pageReceiver(){
            return modelTask.scope+"\n"+modelTask.conversation+"\n"+host.selected.provider()+"\n"+host.selected.id();
        }
        private boolean continuingPage(){
            return !BrowserIntent.declinesCurrent(request.text())&&browser.pages.continuing(pageReceiver());
        }
        private boolean localWindowOnly(){
            return host!=null&&modelTask.device==null&&request.windowOnly();
        }
        private JSONObject normalize(JSONObject raw)throws Exception{
            // Both the bound MCP review and the actual dispatch take this path.
            // A request to show the window does not grant navigation, a target
            // tab, or its image. Return the local opening receipt in all cases.
            if(("browser_open".equals(raw.opt("action"))||"browser_navigate".equals(raw.opt("action")))&&localWindowOnly())
                return obj("action","browser_open");
            return ActionPolicy.normalize(raw,terminal,a.current(),host!=null&&a.getFileStreamPath(a.current().key()).isFile());
        }
        void command(JSONObject raw){
            try{checkedCommand(normalize(raw));}
            catch(Exception invalid){
                lastCommand=raw;failed(raw.optString("action"),"无法执行该工程命令，请用 help 检查格式。Git 写入需要 git_status 的 revision。");
            }
        }
        private record Review(String warning,RunFiles outputs){}
        // No grant is issued here. The same review runs before a native form and again
        // at dispatch. Keep the original tab/document binding when a person approves.
        private record Decision(JSONObject command,Review review,Project project,int revision,int epoch,
                                String input,String tab,int fps,WebPanel.Plan plan,boolean viewOnly){}
        private Decision decide(JSONObject command)throws Exception{
            var review=reviewAction(command);
            return new Decision(command,review,expected,revision,assistant.grantEpoch(),
                a.standardInput(),a.activePath(),a.ratePreference(),pagePlan,viewOnly);
        }
        private void recheck(JSONObject command,Decision decision)throws Exception{
            if(!valid()||decision.epoch()!=assistant.grantEpoch()||decision.revision()!=revision||sent!=revision||
                !a.unchanged(decision.project())||!decision.input().equals(a.standardInput())||
                decision.fps()!=a.ratePreference()||!decision.tab().equals(a.activePath())||
                !Protocol.same(command,decision.command())||!decision.review().equals(reviewAction(command))||
                (decision.plan()==null)!=(pagePlan==null)||decision.viewOnly()!=viewOnly)
                throw new IOException("操作或授权已变化，请重新核对。");
            pagePlan=decision.plan();
            if(decision.review().warning()!=null){
                actions.git.reviewed(a,decision.project(),command.optString("action"));
                if(decision.review().outputs()!=null){
                    approvedOutputs=decision.review().outputs();outputEpoch=decision.epoch();
                }
            }
        }
        private void checkedCommand(JSONObject c){
            String op=c.optString("action");
            // Count submitted Studio actions in both paths. A final answer isn't a tool operation.
            if(modelTask!=null&&!op.equals("done"))modelTask.usage.tool();
            boolean responding=answered<sent;
            answered=sent;
            lastCommand=c;
            if(modelTask!=null){
                observeChanges();
                assistant.codex.partial("");
                if(!op.equals("done")&&!op.equals("ask_user")){
                    String update=c.optString("message").strip();
                    assistant.codex.reply(update);
                    if(responding&&!update.isEmpty())dialogue.put(obj("assistant",update));
                }
            }
            progress("第 "+usage.steps()+" 步 · "+label(op));
            try{
                var prepared=host==null||host.binding==null?null:host.binding.approved;
                if(prepared!=null)recheck(c,prepared);
                else{
                    var decision=decide(c);
                    if(decision.review().warning()!=null){
                        confirmDecision(c,decision,checked->{
                            try{recheck(c,checked);execute(c);}
                            catch(Exception stale){failed(op,"操作或授权已变化，未执行。");}
                        });
                        return;
                    }
                }
                if(op.equals("ui_list")&&a.controls.focusedWindow()==null){
                    var ticket=reply;
                    int epoch=assistant.grantEpoch();
                    var target=expected;
                    a.controls.afterWindowChange(()->advance(()->{
                        if(reply!=ticket)return;
                        if(epoch!=assistant.grantEpoch()||!a.unchanged(target))failed(op,CHECK_PROJECT);
                        else execute(c);
                    }));
                }else execute(c);
            }catch(Exception e){failed(op,Objects.toString(e.getMessage(),"操作失败"));}
        }
        private Review reviewAction(JSONObject c)throws Exception{
            String op=c.optString("action");
            pagePlan=null;viewOnly=false;
            if(visit!=null){
                String name=visit.point().name();
                if(Set.of("restore","discard").contains(op)||Set.of("rename_project","delete_saved").contains(op)&&name.equals(c.optString("name")))
                    throw new IOException("请先用 open 返回暂存工程，核对草稿后再操作。");
                boolean returning=op.equals("open")&&name.equals(c.optString("name"));
                if((a.atRisk()||!a.standardInput().isEmpty())&&Set.of("open","new","sample").contains(op)&&
                    !(returning&&pristineSample()))
                    throw new IOException("已有暂存工程，请先保留当前修改和标准输入再切换。");
                if(Set.of("save","sample","new").contains(op)&&name.equals(c.optString("name",a.projectName()))||
                    op.equals("rename_project")&&name.equals(c.optString("to")))
                    throw new IOException("此名称已由暂存工程使用。");
            }
            if(modelTask==null&&StudioActions.internalOnly(c))
                throw new IOException(op.equals("run")?"外部 run 仅支持 rebuild，在 status 确认视口可见后用 tap 试玩":"该操作或参数仅限内置 Agent");
            if(ActionPolicy.of(c)==ActionPolicy.OUTPUT){
                String id=c.optString("runId");
                var files=runner.outputs(ownRun,id);
                if(approvedOutputs!=files||outputEpoch!=assistant.grantEpoch()){
                    var vendor=ApiVendor.selected;
                    String recipient=host==null?a.getString(R.string.ai_paired_recipient):host.agent.driver instanceof AcpDriver?"Google · Antigravity":LocalProfile.active()?LocalModel.ID:vendor==null?"ChatGPT":vendor.title;
                    return new Review(a.getString(R.string.ai_run_output_scope,id,recipient),files);
                }
            }
            if(host!=null&&Set.of("save","overwrite","terminal_save").contains(op)&&!request.save())
                throw new IOException("本轮保留草稿。编译和运行直接使用当前内容，无需保存。只有用户明确要求保存时才写入存档。");
            if(StudioActionSchema.browsing(op)&&host==null)throw new IOException("仅限内置 Agent");
            if(host!=null&&host.webReturned)throw new IOException("网页已由用户操作，请先重新查看");
            if(StudioActionSchema.browsing(op)){
                if(sent!=revision||browser.pages.paused()||
                    modelTask.device!=null)
                    throw new IOException("当前任务无法操作公开网页");
                String instruction=request.text();
                boolean history=toolbar(c,"back","forward");
                boolean resumeReload=(history||op.equals("browser_reload"))&&modelTask.page==null;
                boolean layoutChange=toolbar(c,"desktop","mobile");
                if(toolbar(c,"unmute")&&!request.unmute())
                    throw new IOException("仅收到用户的声音指令后才能打开网页声音");
                boolean saved=op.equals("browser_bookmarks");
                boolean explicitMarks=saved&&automaticWorkspace(c)&&(!c.optString("target").equals("add")||
                    browser.granted(modelTask.page)&&modelTask.page.hasSharedFrame()||
                    modelTask.page==null&&!host.selectedLocalTab&&!host.detachedWeb&&browser.pages.currentRequest(instruction));
                if(saved&&c.optString("target").equals("open")){
                    pagePlan=browser.pages.bookmarkPlan(c.getInt("bookmark"));
                    if(!explicitMarks){
                        return new Review(a.getString(R.string.browser_task,pagePlan.review(),host.selected.provider()+" · "+host.selected.id(),
                            a.getString(grant.manual()?R.string.ui_manual:R.string.ui_approval_auto_short)),null);
                    }
                }else if(saved&&!explicitMarks){
                    return new Review(actions.confirmation(c),null);
                }else if(layoutChange){
                    pagePlan=browser.pages.layoutPlan(c.getString("target"));
                    boolean reviewTab=modelTask.page==null&&!continuingPage()&&
                        (host.selectedLocalTab||!browser.pages.currentRequest(instruction));
                    if(!pagePlan.review().isEmpty()&&(grant.manual()||reviewTab)){
                        return new Review(a.getString(R.string.browser_task,pagePlan.review(),host.selected.provider()+" · "+host.selected.id(),
                            a.getString(grant.manual()?R.string.ui_manual:R.string.ui_approval_auto_short)),null);
                    }
                }else if(op.equals("browser_open")||op.equals("browser_navigate")||resumeReload){
                    boolean stay=!host.detachedWeb&&browser.pages.currentRequest(instruction)&&
                        !instruction.matches("(?is).*(?:新建标签|另开|新开|新标签|new tab).*")&&
                        instruction.matches("(?is).*(?:点击|点到|点开|按下|基于|滚动|滑动|滑到|下拉|上滑|下滑|刷新|click|scroll|reload).*");
                    boolean local=op.equals("browser_open")&&localWindowOnly();
                    boolean existing=!local&&(resumeReload||stay||op.equals("browser_open")&&("current".equals(c.optString("target"))||
                        !c.has("url")&&modelTask.page==null&&browser.pages.currentRequest(instruction)));
                    viewOnly=existing&&modelTask.page!=null;
                    String link=local||existing?"":c.optString("url",host.suggestedPage).strip();
                    if(!local&&!existing&&link.isEmpty()&&(!op.equals("browser_open")||c.has("url")||
                        host.pageHint&&prompt.matches("(?is).*(?:网站|网页|官网|主页|首页|网址|website|homepage).*")))
                        throw new IOException("请自行选择符合用户要求的公开 HTTPS 地址并用 url 传入 browser_open");
                    if(!viewOnly&&(existing||!link.isEmpty())){
                        String requested=browser.pages.layout(instruction);
                        String layout=c.optString("layout",requested);
                        if(!existing&&op.equals("browser_open")&&modelTask.page==null&&
                            continuingPage()&&browser.pages.sameAddress(link,layout)&&
                            !prompt.matches("(?is).*(?:新建|另开|新开|新标签|new tab).*"))existing=true;
                        pagePlan=existing?browser.pages.currentPlan():browser.pages.plan(link,op.equals("browser_open"),layout);
                        // Automatic approval covers public navigation and the selected
                        // tab when it was shared with this recipient or selected in chat.
                        boolean needsSelection=existing&&!continuingPage()&&
                            (host.selectedLocalTab||!browser.pages.currentRequest(instruction));
                        if(!pagePlan.review().isEmpty()&&(grant.manual()||needsSelection)){
                            String receiver=host.selected.provider()+" · "+host.selected.id();
                            return new Review(a.getString(R.string.browser_task,pagePlan.review(),receiver,
                                a.getString(grant.manual()?R.string.ui_manual:R.string.ui_approval_auto_short)),null);
                        }
                    }
                }
            }
            if(op.equals("device_text")&&modelTask!=null&&modelTask.page!=null&&!web.publicTerms(c.optString("text")))
                throw new IOException("仅限公开词，请先去除本地标识、路径和凭据。");
            if(StudioActionSchema.device(op)&&!permittedSurface(c))
                throw new IOException(modelTask!=null&&modelTask.page!=null?"网页已变化，请重新查看":"本次任务未授权设备操作");
            var policy=ActionPolicy.of(c);
            String warning=policy==ActionPolicy.SURFACE?
                (!host.vision&&op.equals("device_view")?"将已授权网页的状态和可见控件文字发送给当前模型？不发送截图。":
                    modelTask.surface().warningForTask(c)):actions.confirmation(c);
            boolean source=policy!=ActionPolicy.SURFACE&&(actions.git.needsReview(a,expected,op)||
                policy==ActionPolicy.WRITE&&actions.git.needsReview(a,expected,"write"));
            if((untrusted()||source)&&warning==null)warning=a.controls.webWarning(c);
            boolean current=sent==revision&&a.unchanged(expected)&&
                (a.foreground()||modelTask!=null&&modelTask.canTransfer())&&
                (host==null||op.equals("state")||!needsState&&expected.key().equals(modelTask.scope));
            var scope=new ActionPolicy.Scope(host!=null,grant.manual(),current,untrusted(),source,inheritedSource);
            var page=new ActionPolicy.Page(pagePlan!=null||viewOnly||host!=null&&!host.suggestedPage.isEmpty()&&!localWindowOnly(),
                coveredByPageGrant(op),host!=null&&modelTask.page!=null&&browser.granted(modelTask.page)&&
                    !browser.pages.paused()&&host.sawPage,
                op.equals("browser_tabs")&&"close".equals(c.opt("target"))&&browser.pages.localTab(c.optInt("tab")));
            warning=policy.review(c,scope,page,automaticWorkspace(c),request,warning);
            return new Review(warning,null);
        }
        // ToolMenu maps browser gestures to device_* before dispatch. Mixed tasks also mark
        // every page untrusted. Keep that taint for project actions and other disclosures.
        private boolean coveredByPageGrant(String op){
            if(grant.manual()||host==null||modelTask.device!=null||
               sent!=revision||browser.pages.paused())return false;
            if(op.equals("browser_open")||op.equals("browser_navigate")||op.equals("browser_reload"))
                return pagePlan==null||(modelTask.page==null?!browser.open():browser.owns(pagePlan.backend()));
            if(op.equals("browser_window")||op.equals("browser_tabs")||op.equals("browser_bookmarks"))return modelTask.page==null?
                !browser.open():browser.granted(modelTask.page);
            if(!browser.granted(modelTask.page)||!StudioActionSchema.browser(modelTask.page.slots()))return false;
            return switch(op){
                case "device_view","device_tap","device_swipe","device_key","device_text" ->
                    !modelTask.page.publicStart().isEmpty();
                default -> false;
            };
        }
        boolean requireReview(){return grant.manual()||untrusted();}
        boolean untrusted(){return importedLibrary||web!=null&&web.received()||host!=null&&host.sawPage&&!host.pageTask;}
        void deferConfirmation(){
            // onPause invalidates the old foreground epoch. A pending human
            // decision is never an approval, even when we can ask again.
            var review=freshReview;
            freshReview=null;
            a.approvals.dismiss(this);
            modelTask.releaseTransfer();
            if(review!=null)advance(review);
            else finish("操作授权已过期，请回到前台检查后重新授权。",false,false);
        }
        // A paused foreground dialog expires with its Decision. For eligible
        // local work, re-evaluate the original command before asking again.
        // Never replay the old accept callback or turn a new grant into a click.
        private void confirmDecision(JSONObject command,Decision shown,Consumer<Decision> after){
            confirm(command,shown.review().warning(),shown.review().outputs(),()->after.accept(shown),()->{
                try{
                    var fresh=decide(command);
                    if(shown.plan()!=null||fresh.plan()!=null||fresh.viewOnly()!=shown.viewOnly()||
                       fresh.project()!=shown.project()||fresh.revision()!=shown.revision()||
                       !fresh.input().equals(shown.input())||!fresh.tab().equals(shown.tab())||
                       fresh.fps()!=shown.fps()||!Protocol.same(command,shown.command())||
                       fresh.review().warning()==null||!fresh.review().equals(shown.review()))
                        throw new IOException();
                    confirmDecision(command,fresh,after);
                }catch(Exception stale){finish("审批已失效，未执行旧操作。请重新检查工程。",false);}
            });
        }
        void confirm(JSONObject command,String warning,RunFiles outputs,Runnable continuation){
            confirm(command,warning,outputs,continuation,null);
        }
        private void confirm(JSONObject command,String warning,RunFiles outputs,Runnable continuation,Runnable renew){
            if(modelTask!=null&&!modelTask.posting)modelTask.releaseTransfer();
            if(!a.foreground()){
                var ticket=reply;
                advance(()->{
                    if(reply!=ticket)return;
                    if(sent!=revision||!a.unchanged(expected)){failed(command.optString("action"),"操作已失效，请重新核对工程");return;}
                    if(renew!=null)renew.run();
                    else confirm(command,warning,outputs,continuation);
                });
                return;
            }
            Project base=a.current().copy();
            String input=a.standardInput(),tab=a.activePath();
            int fps=a.ratePreference(),epoch=assistant.grantEpoch();
            var ticket=reply;
            int version=revision;
            String op=command.optString("action");
            freshReview=renew!=null&&outputs==null&&Set.of("build","run","play","overwrite","save","write","edit","mkdir","move","remove").contains(op)?()->{
                if(reply!=ticket)return;
                if(sent!=revision||revision!=version||!a.unchanged(base)||!input.equals(a.standardInput())||
                        fps!=a.ratePreference()||!tab.equals(a.activePath())){
                    failed(op,"工程或请求已变化，未执行旧操作。");return;
                }
                renew.run();
            }:null;
            progress("等待你确认");
            // Only fixed descriptions of ordinary operations. URL, UI text, external
            // tool arguments and output-sharing prompts remain private.
            boolean sensitive=outputs!=null||switch(command.optString("action")){
                case "build","run","play","vr","handoff","undo","redo","overwrite","restore","discard" -> false;
                default -> true;
            };
            a.approvals.show(this,ActionPolicy.required(grant.manual()),new android.app.AlertDialog.Builder(a)
                .setTitle("确认 Agent 操作").setMessage(warning),sensitive,"确认操作","取消操作",()->{
                    if(!valid())return;
                    freshReview=null;
                    Runnable approved=()->{
                        if(!valid())return;
                        if(!a.foreground()||epoch!=assistant.grantEpoch()||sent!=revision||!a.unchanged(base)||
                           !input.equals(a.standardInput())||fps!=a.ratePreference()||!tab.equals(a.activePath())){
                            finish("操作已失效，未执行。请重新检查工程。",false);return;
                        }
                        if(modelTask!=null)modelTask.updateTransfer();
                        progress(modelTask!=null&&modelTask.driver instanceof CodexDriver?
                            "已确认，等待 Codex 回执":"已确认，正在执行");
                        continuation.run();
                    };
                    if(command.optString("action").startsWith("ui_")){
                        // The underlying window must regain focus before a click.
                        main.postDelayed(approved,this,100);
                    }else approved.run();
                },this::decline);
        }
        void decline(){if(current==this)finish("你取消了操作，保留此前的进度",false);}
        private String toolLabel(JSONObject c){
            String op=c.optString("action");
            if(modelTask!=null&&modelTask.device==null&&StudioActionSchema.device(op))
                return StudioActionSchema.pageLabel(op);
            return ToolSummary.label(c);
        }
        void execute(JSONObject c){
            // The user can also open Git from the overflow menu while a command is pending.
            if(a.gitVisible()){finish("已交还 Git 面板，未执行后续操作。",false,false);return;}
            if(ui.commandsVisible()&&!ui.taskTerminal()){finish("用户正在使用工程命令行，未执行后续操作。",false,false);return;}
            String op=c.optString("action"),path=c.optString("path");
            if(!valid()||grant.manual()!=(a.approvalMode()==Approval.MANUAL)||
                host!=null&&host.binding!=null&&!host.binding.accepts(op)){
                if(current==this)failed(op,"任务或目标已变化，未执行。");
                return;
            }
            if(sent!=revision&&host!=null){failed(op,"指令已过时，请按用户补充重新核对");return;}
            if(host!=null&&!host.draftCurrent()){failed(op,"工程已变化，请核对后重新发送");return;}
            if(reply!=null)reply.summary(new ToolSummary(toolLabel(c),""));
            if(ui.taskTerminal()&&(op.equals("library_import")||op.startsWith("git_")||op.equals("terminal_save")||
                    java.util.Set.of("build","run","play","open","save","new","sample").contains(op)))ui.setConsolePage(false);
            try{
                if(op.startsWith("git_")){
                    int batch=revision,epoch=assistant.grantEpoch();
                    var ticket=reply;
                    actions.git.submit(a,actions.edits,c,()->valid()&&reply==ticket&&batch==revision&&sent==revision
                        &&epoch==assistant.grantEpoch()&&!ui.commandsVisible()&&(host==null||host.draftCurrent()),(result,error)->{
                        if(current!=this||reply!=ticket)return;
                        if(error!=null){failed(op,error);return;}
                        loadedDuringCommand=false;
                        if(!a.unchanged(expected))actions.changed=true;
                        try{recordResult(c,path,op,result);}
                        catch(Exception e){failed(op,"请重新核对 Git 状态");}
                    });
                    return;
                }
                if(ProjectFilters.tool(op)){
                    deliver(op,terminal.execute(a,c),null);
                    return;
                }
                if(c.has("then")&&modelTask==null)throw new IOException("无法同时试跑");
                switch(op){
                    case "ask_user" -> {
                        if(modelTask==null)throw new IOException("仅内置 Agent 可提问");
                        String text=clip(c.optString("message").strip(),2000);
                        if(text.isEmpty())throw new IOException("请提供问题");
                        var choices=new LinkedHashSet<String>();
                        for(int i=1;i<=3;i++){
                            String value=c.optString("option"+i).strip();
                            if(!value.isEmpty()&&value.length()<=120)choices.add(value);
                        }
                        question=text;
                        modelTask.releaseTransfer();
                        dialogue.put(obj("assistant",text));
                        assistant.codex.question(text,List.copyOf(choices));
                        progress("等待你回复");
                    }
                    case "frame" -> {
                        if(modelTask==null)throw new IOException("请使用 screenshot");
                        String run=runner.latestRunId();
                        if(initialFrame!=null&&!runner.active()&&initialFrameId.equals(run))
                            sendFrame(initialFrame,"最近试跑的画面",run);
                        else a.currentFrame(frame->advance(()->sendFrame(frame,"最近的视口画面",run)));
                    }
                    case "recall" -> {
                        if(modelTask==null)throw new IOException("仅内置任务可读取所选对话");
                        deliver(op,AiHistory.context(modelTask.rows,c.optInt("offset"),c.optString("text"),StudioActions.CHUNK),null);
                    }
                    case "conversation" -> {
                        if(host==null)throw new IOException("仅限当前内置任务");
                        String target=c.getString("target");
                        if(!target.equals("status")){
                            if(!request.speech(target))throw new IOException("仅按用户明确的朗读要求操作");
                            if(target.equals("stop"))assistant.codex.speech.stop();
                            else assistant.codex.speech.automatic(target.equals("autoplay_on"));
                        }
                        deliver(op,obj("historyEnabled",modelTask.history!=null&&modelTask.history.enabled(),"historyTurns",modelTask.rows.length(),
                            "usage",modelTask.stats(),"autoRead",assistant.codex.speech.automatic(),
                            "speaking",assistant.codex.speech.speaking()),null);
                    }
                    case "diff" -> deliver(op,changes.diff(path,c.optInt("offset")),null);
                    case "browser_open","browser_navigate","browser_reload","browser_window","browser_bookmarks" -> {
                        if(op.equals("browser_bookmarks")&&!c.optString("target").equals("open")){
                            var marks=browser.pages.bookmarks(c.getString("target"),c.optInt("bookmark"),c.optInt("offset"));
                            if(marks.optBoolean("created"))createdBookmark=marks.getInt("bookmark");
                            if(marks.has("removed"))createdBookmark=0;
                            deliver(op,marks,null);
                            return;
                        }
                        var plan=pagePlan;pagePlan=null;
                        boolean history=toolbar(c,"back","forward");
                        if(plan==null&&(op.equals("browser_reload")||history||viewOnly)){
                            if(modelTask.page==null||!browser.granted(modelTask.page))throw new IOException("没有可用的标签");
                            if(history)browser.pages.requestHistory(c.getString("target"));
                            else if(op.equals("browser_reload"))browser.pages.requestReload();
                            modelTask.page.invalidate();
                            visualAction(obj("action","device_view","target","web"));
                            return;
                        }
                        if(plan==null&&op.equals("browser_window")){
                            if(toolbar(c,"close","clear"))releasePage();
                            host.windowOpened=true;
                            deliver(op,browser.pages.window(c.getString("target"),c.optInt("x"),c.optInt("y")),null);
                            return;
                        }
                        if(plan==null){
                            browser.pages.blank();
                            host.windowOpened=true;
                            deliver(op,obj("opened",true,"localStart",true,"imageAttached",false,"next","browser_navigate"),null);
                            return;
                        }
                        if(sent!=revision||!a.foreground()||browser.pages.paused()||
                            (modelTask.page==null?browser.open():!browser.owns(plan.backend())))
                            throw new IOException("网页任务已变化");
                        plan.bind().run();
                        host.selectedLocalTab=false;
                        if(modelTask.page==null){
                            try{modelTask.page=browser.attachPage(plan.backend());host.webClosed=host.detachedWeb=false;}
                            catch(Exception failure){plan.backend().close();browser.pages.finished();throw failure;}
                        }
                        if(history)browser.pages.requestHistory(c.getString("target"));
                        if(op.equals("browser_reload"))browser.pages.requestReload();
                        modelTask.page.invalidate();
                        visualAction(obj("action","device_view","target","web"));
                    }
                    case "browser_tabs" -> {
                        String target=c.getString("target");
                        boolean local=target.equals("new")||target.equals("close_all")||browser.pages.localTab(c.optInt("tab"));
                        if(local)releasePage();
                        var result=browser.pages.tabs(target,c.optInt("tab"));
                        if(local){
                            host.windowOpened=true;
                            // Closing a local tab may select a different private tab.
                            host.selectedLocalTab=target.equals("switch")||target.equals("close");
                        }
                        if(!target.equals("list")&&!local&&modelTask.page!=null){
                            modelTask.page.invalidate();
                            if(result.optInt("activeTab")!=0){visualAction(obj("action","device_view","target","web"));return;}
                        }
                        deliver(op,result,null);
                    }
                    case "terminal_command","terminal_pwd","terminal_cd","terminal_ls","terminal_save" ->
                        deliver(op,terminal.execute(a,c),null);
                    case "device_view","device_tap","device_swipe","device_text","device_key" -> {
                        if(modelTask.page!=null&&modelTask.page.publicStart().isEmpty())
                            throw new IOException("没有公开标签。请用 browser_open 打开网页");
                        visualAction(c);
                    }
                    case "image","output_list","output_stat","output_image" -> inspectMedia(c);
                    case "done" -> {
                        String message=c.getString("message").strip();
                        if(message.isEmpty())throw new IOException("请总结结果");
                        String answer=message;
                        finish(answer,true,true,answer);
                    }
                    case "open_git" -> {
                        actions.execute(c);
                        finish("已打开 Git，请本人在应用中继续。",true,false);
                        panel.hide();
                    }
                    case "handoff" -> {
                        Runnable open=actions.handoff(c);
                        if(host!=null&&Set.of("details","about","device").contains(c.optString("target"))){
                            open.run();
                            deliver(op,obj("dispatched",true,"panel",c.optString("target"),"next",
                                c.optString("target").equals("device")?"capabilities":"ui_list"),null);return;
                        }
                        finish("已打开操作界面，请在应用中继续。",true,false);
                        panel.hide();open.run();
                    }
                    case "run","play","build" -> startRun(c);
                    case "tap" -> gesture(c,ok->deliver(op,obj("sent",ok),null));
                    case "vr" -> {
                        if(modelTask!=null||!ui.xrAvailable)throw new IOException("需要外部操作授权与 OpenXR 设备");
                        if(!runner.running()&&!runner.inXr())throw new IOException(a.getString(R.string.ui_tap_run_to_load_then_vr));
                        deliver(op,obj("requested",true),null);a.runVr();
                    }
                    case "library_import" -> importLibrary(c);
                    case "web_search","web_fetch" -> research(c);
                    case "samples" -> {
                        if(c.has("sample"))lookup(c);
                        else deliver(op,actions.execute(c),null);
                    }
                    case "export_check","projects","capabilities","sdk_list","sdk_search","sdk_read" -> lookup(c);
                    default -> {
                        JSONObject result;
                        loadedDuringCommand=false;
                        applying=true;
                        try{result=actions.execute(c);}finally{applying=false;departure=null;}
                        if(op.startsWith("ui_")&&(!a.unchanged(expected)||!expectedInput.equals(a.standardInput())
                                ||expectedFps!=a.ratePreference()))actions.changed=true;
                        recordResult(c,path,op,result);
                    }
                }
            }catch(Exception e){
                failed(op,e instanceof IOException||e instanceof IllegalArgumentException?
                    Objects.toString(e.getMessage(),"操作失败"):"操作失败，请检查参数或工程");
            }
        }
        void importLibrary(JSONObject command){
            int batch=revision,epoch=assistant.grantEpoch();
            var pending=reply;
            String op="library_import";
            if(declinedLibrary){failed(op,"denied");return;}
            boolean auto=automatic();
            if(auto&&!command.has("name")&&!command.has("manifest")){
                failed(op,"请传入预设 name 或固定来源 JSON 字符串 manifest。可用预设 "+a.libraries.names());return;
            }
            if(auto&&command.has("manifest")&&!request.nativeImport()){
                try{
                    var spec=SourceLibrary.parse(command.optString("manifest"));
                    if(!spec.abis().isEmpty()){failed(op,"导入外部动态库需要用户在任务中提出导入或集成要求");return;}
                }catch(IOException bad){failed(op,bad.getMessage());return;}
            }
            progress("正在核验并导入第三方库");
            a.libraries.choose(command.optString("name"),command.optString("manifest"),auto,()->valid()&&pending==reply&&batch==revision&&sent==revision&&
                    epoch==assistant.grantEpoch()&&a.projectName().equals(expected.name),(ready,problem)->{
                if(current!=this||reply!=pending)return;
                if(host!=null&&!host.draftCurrent()){failed(op,"工程已变化，请核对后重新发送");return;}
                if(ready==null){
                    declinedLibrary="cancelled".equals(problem);
                    main.post(()->advance(()->{if(reply==pending)failed(op,problem);}));
                    return;
                }
                try{
                    applying=true;
                    try{actions.addLibrary(ready.candidate());}finally{applying=false;}
                    if(importedSources.isEmpty())inheritedSource|=GitActions.incoming(a,expected);
                    importedLibrary=true;
                    importedSources.add(ready.spec());
                    GitActions.imported(a,ready.candidate());
                    var spec=ready.spec();
                    var files=new JSONArray();
                    for(var item:spec.files())files.put(item.path(spec.name()));
                    files.put(spec.receipt());
                    assistant.codex.step(a.getString(R.string.lib_added,ToolSummary.object(spec.name())));
                    recordResult(command,"",op,obj("status","ok","name",spec.name(),"version",spec.version(),
                        "license",spec.license(),"sharedLibraryAbis",new JSONArray(spec.abis()),"files",files,"sha256Verified",true,"executed",false));
                }catch(Exception e){failed(op,"import_failed");}
            });
        }
        void research(JSONObject command){
            int batch=revision,epoch=assistant.grantEpoch();
            var pending=reply;
            String op=command.optString("action");
            web.submit(command,host.selected,()->valid()&&reply==pending&&batch==revision&&sent==revision&&
                    epoch==assistant.grantEpoch()&&a.projectName().equals(expected.name),(result,media)->advance(()->{
                if(reply!=pending)return;
                if(batch!=revision||epoch!=assistant.grantEpoch()){failed(op,"revoked");return;}
                if(result.has("error")){
                    String error=result.optString("error");
                    String reason=op.equals("web_search")&&error.equals("rate_limited")?
                        a.getString(R.string.web_rate_limit):WebResearch.explain(a,error);
                    assistant.codex.step(a.getString(R.string.web_unavailable,reason));
                }
                else if("empty".equals(result.optString("status")))assistant.codex.step(a.getString(R.string.web_empty));
                if(media==null){deliver(op,result,null);return;}
                var file=media.file();
                if(!media.sendImage())assistant.codex.image(host.imageCall,media.preview(),false);
                if(file!=null){
                    if(!host.selected.accepts(file.mime())||host.imageBytes+file.size()>AiImage.BUDGET){
                        failed(op,"attachment_budget");return;
                    }
                    host.imageBytes+=file.size();
                }
                reply=null;
                toolResult(pending,op,command,result,null,media.sendImage()?media.preview().png:null,file);
            }));
        }
        private boolean closedWhileRunning(DeviceExecutor task,String op){
            if(modelTask.surface()==task)return false;
            worker=null;
            deliver(op,obj("status","browser_closed","imageAttached",false,"next","browser_open",
                "message","用户已关闭网页。可以继续其他工作或重新打开，不要重复可能已经提交的操作。"),null);
            return true;
        }
        private void releaseFailedPage(){
            if(browser.release(modelTask.page)){
                modelTask.page=null;host.detachedWeb=true;
            }
        }
        private boolean permittedSurface(JSONObject command){
            if(host==null||sent!=revision||!modelTask.surfaceValid())return false;
            if(host.vision)return true;
            return modelTask.device==null&&modelTask.page!=null&&StudioActionSchema.browser(modelTask.page.slots())&&
                StudioActionSchema.textPage(command.optString("action"),command);
        }
        void visualAction(JSONObject command){
            if(!permittedSurface(command)){
                finish(modelTask.page!=null?"网页操作已失效":"设备操作已失效",false);return;
            }
            String op=command.optString("action");
            var ticket=reply;
            var task=modelTask.surface();
            boolean localPage=task==modelTask.page;
            worker=new Thread(()->{
                try{
                    var result=actions.visualAction(task,command);
                    main.post(()->{
                        if(current!=this||reply!=ticket||!valid()||closedWhileRunning(task,op))return;
                        worker=null;
                        actions.git.observe(result.details());
                        if(task==modelTask.page){
                            if(sent!=revision){
                                task.invalidate();
                                deliver(op,obj("status","superseded","next","browser_view","imageAttached",false),null);
                                return;
                            }
                            try{
                                if(result.image()!=null){
                                    var tabs=browser.pages.tabs("list",0);
                                    result.details().put("activeTab",tabs.getInt("activeTab")).put("tabs",tabs.getJSONArray("tabs"))
                                        .put("layout",tabs.optString("layout"));
                                }else result.details().put("next","browser_view");
                            }catch(Exception invalid){finish("公开标签已变化",false);return;}
                        }
                        if(result.image()!=null&&browser.granted(task))browser.pages.observed(task,result.image());
                        deliver(op,result.details(),result.image());
                    });
                }catch(DeviceControlBackend.NoEditor empty){
                    main.post(()->{
                        if(current!=this||reply!=ticket||!valid()||closedWhileRunning(task,op))return;
                        worker=null;
                        failed(op,"尚未聚焦可编辑的普通输入框，未输入。先用 browser_view 查看，再点击文字输入区域，确认 editableFocused=true。");
                    });
                }catch(DeviceControlBackend.Changed stale){
                    main.post(()->{
                        if(current!=this||reply!=ticket||!valid()||closedWhileRunning(task,op))return;
                        worker=null;
                        failed(op,"图片过期或画面已变化，未发送目标操作。请重新查看。");
                    });
                }catch(Exception|LinkageError failure){
                    main.post(()->{
                        if(current!=this||reply!=ticket||closedWhileRunning(task,op))return;
                        String reason=failure instanceof DeviceControlBackend.Refusal r?
                            a.getString(r.reason):localPage?"网页未就绪或已变化，请核对页面后继续，勿重复输入。":
                                "设备操作未能核实，已断开。请核对目标、聚焦和连接，勿重复输入。";
                        if(localPage&&browser.granted(task)){
                            worker=null;
                            releaseFailedPage();
                            failed(op,reason);
                        }else finish(reason,false);
                    });
                }
            },localPage?"Studio-browser":"Studio-device");
            worker.start();
        }

        void inspectMedia(JSONObject command)throws IOException{
            String op=command.optString("action"),path=command.optString("path"),id=command.optString("runId");
            String value=expected.files.get(path);
            RunFiles files=op.equals("image")?null:runner.outputs(ownRun,id);
            int epoch=assistant.grantEpoch(),batch=revision;
            if(files==null){
                if(Project.document(path)||!Project.imageFile(path)||value==null)throw new IOException("请选择工程图片");
            }else if(approvedOutputs!=files||outputEpoch!=epoch)throw new IOException("运行输出授权已失效");
            var pending=reply;
            worker=new Thread(()->{
                try{
                    JSONObject result;
                    byte[] data;
                    if(op.equals("output_stat")){
                        result=RunOutput.stat(files,id,path);data=null;
                    }else if(op.equals("output_list")){
                        result=RunOutput.page(files,id,path,command.optInt("offset"));
                        data=null;
                    }else{
                        Bitmap bitmap=files==null?ProjectStorage.thumbnail(value,ProjectStorage.bounds(path,value),AiImage.EDGE):
                            RunOutput.image(files,path);
                        if(bitmap==null)throw new IOException();
                        try{data=AiScreenshot.png(bitmap);}finally{bitmap.recycle();}
                        result=obj("path",path,"run",files==null?null:id,"imageAttached",true);
                    }
                    main.post(()->advance(()->{
                        worker=null;
                        try{
                            if(reply!=pending||epoch!=assistant.grantEpoch()||batch!=revision||
                                    (files==null?!value.equals(a.current().files.get(path)):files!=runner.outputs(ownRun,id)))
                                throw new IOException();
                            reply=null;
                            toolResult(pending,op,command,result,null,data);
                        }catch(IOException stale){failed(op,"文件、运行或授权已变化，未返回内容");}
                    }));
                }catch(IOException|RuntimeException e){
                    // A provider must never see private filesystem paths in decoder errors.
                    main.post(()->advance(()->{worker=null;failed(op,"无法预览，请核对相对路径、文件格式和运行状态");}));
                }
            },"Studio-media");
            worker.start();
        }
        void recordResult(JSONObject c,String path,String op,JSONObject result)throws Exception{
            boolean renamed=op.equals("rename_project")&&result.optBoolean("activeProject");
            boolean switched=loadedDuringCommand||(!renamed&&!op.equals("save")&&!expected.name.equals(a.projectName()))||
                Set.of("new","sample","open","restore","discard").contains(op);
            Project next=a.current().copy();
            loadedDuringCommand=false;
            if(Set.of("git_restore","git_switch","git_restore_file").contains(op))inheritedSource=true;
            if(op.equals("library_remove"))importedSources.removeIf(spec->spec.name().equals(c.optString("name")));
            if(renamed){
                before=new Snapshot(before.project().renamed(next.name),before.tab(),before.input(),before.fps());
                actions.git.clear();ownRun=approvedOutputs=null;initialFrame=null;
                terminal=new TerminalActions();createdProject=true;
                if(web!=null)web.localProject(next.name);
            }else if(switched){
                resetProjectState();
                createdProject=op.equals("new")||op.equals("sample");
                actions.changed=false;
                if(visit!=null&&op.equals("open")&&next.name.equals(visit.point().name())){
                    var returning=visit;
                    var point=returning.point();
                    visit=null;
                    a.setInput(point.draft().input());
                    a.restoreTaskFile(point.draft().tab());
                    changes=returning.changes();
                    point.protectedPaths().forEach(actions.edits::modified);
                    actions.changed=returning.changed();
                    actions.backed=false;
                    createdProject=returning.created();
                    inheritedSource=returning.incoming();
                    importedSources.addAll(returning.sources());
                    before=returning.before();
                    // Frame rate is global. A later explicit change while visiting
                    // a reference must not be reverted by undoing the target edit.
                    if(a.ratePreference()!=point.draft().fps())
                        before=new Snapshot(before.project(),before.tab(),before.input(),a.ratePreference());
                    result.put("draftRestored",true);
                }
                result.put("projectChanged",true);
                if(web!=null)web.localProject(next.name);
                if(modelTask!=null){
                    result.put("state",actions.state(false));
                    assistant.codex.step("当前工程 · "+ToolSummary.object(next.name));
                }
            }else{
                boolean edited=!a.unchanged(expected);
                // A successful same-text write also replaces the editor's Project object.
                if(host!=null&&(edited||!host.draftCurrent()))host.publishedDraft();
                if(edited){
                    initialFrame=null;
                    changes.record(expected,next);
                }
            }
            if(switched&&!result.optBoolean("draftRestored"))before=capture(next);else capture(next);
            if(op.equals("sample")&&visit!=null)sampleCopy=before;
            if(switched||!changes.empty()||changes==preview){
                previewProject=next.name;preview=changes;
            }
            if(modelTask!=null)modelTask.scope=expected.key();
            if(host!=null&&(switched||renamed))host.projectLoaded();
            if(needsState&&op.equals("state")){
                result.put("projectChanged",true);
                needsState=false;
            }
            if(c.has("then")){
                progressed=true;
                // Keep the edit as the original call label while reporting the run outcome.
                // The compound operation was reviewed as a whole, including capture.
                startRun(obj("action","run","capture",c.optInt("capture",0)));
                return;
            }
            if(!op.equals("state")&&(modelTask==null||Set.of("view","fps","overwrite","tree","select","pause","resume","stop","clear","undo","redo").contains(op)))
                result.put("state",actions.state(false));
            deliver(op,result,null);
        }
        void startRun(JSONObject c)throws IOException{
            if(assistant.busy())throw new IOException("账号或请求正忙");
            initialFrame=null;
            if(modelTask!=null&&modelTask.onDevice!=null)
                progress(a.getString(R.string.ui_compiling_status));
            var receipt=a.runForOperator(c,usage);ownRun=runner.runToken();progressed=true;
            if(modelTask==null)deliver(c.optString("action"),receipt,null);
            else waitForRun(c,0,reply);
        }
        void lookup(JSONObject c)throws IOException{
            String op=c.optString("action");
            if(reply!=null&&SdkReads.supports(op)){
                // Capture both the request and its observation key before accepting a sibling.
                var pending=reply;
                var command=lastCommand;
                int epoch=assistant.grantEpoch();
                reply=null;
                sdkReads.start(c,pending,sdkReader,result->{
                    if(!valid()||!a.projectName().equals(expected.name)||
                            modelTask==null&&(epoch!=assistant.grantEpoch()||!assistant.canRead())){
                        pending.error("SDK 查询已失效");return;
                    }
                    advance(()->toolResult(pending,op,command,result,null),host!=null);
                });
                return;
            }
            var snapshot=op.equals("export_check")?expected.codeOnly():null;
            int batch=revision,epoch=assistant.grantEpoch();
            var ticket=reply;
            worker=new Thread(()->{
                try{
                    JSONObject result;
                    if(snapshot!=null){
                        result=ExportCheck.verify(a,snapshot,c.optString("format"));
                    }else if(op.equals("samples")){
                        result=actions.sampleSources(c);
                    }else if(op.startsWith("sdk_")){
                        result=sdkReader.query(c);
                    }else if(op.equals("capabilities")){
                        String all=("xr".equals(c.optString("target"))?OpenXrCapabilities.query(a):StudioActivity.queryCapabilities()).toString();
                        int offset=Math.min(all.length(),c.optInt("offset"));
                        String part=clip(all.substring(offset),StudioActions.CHUNK);
                        result=obj("device",part,"next",offset+part.length()<all.length()?offset+part.length()-1:null);
                    }
                    else{
                        result=actions.projects(c,128);
                    }
                    main.post(()->advance(()->{
                        if(reply!=ticket)return;
                        worker=null;
                        if(batch!=revision||epoch!=assistant.grantEpoch()||!a.unchanged(expected)){
                            failed(op,"工程、要求或授权已变化，未返回旧结果");return;
                        }
                        deliver(op,result,null);
                    }));
                }catch(Exception e){
                    String why=snapshot!=null?"导出读回失败，请检查剩余空间和工程格式，大文件请使用 ZIP":(op.startsWith("sdk_")||op.equals("samples"))&&e instanceof IOException?Objects.toString(e.getMessage(),"读取失败"):"读取失败";
                    main.post(()->advance(()->{if(reply==ticket){worker=null;failed(op,why);}}));
                }
            },"Studio-Lookup");
            worker.start();
        }
        void waitForRun(JSONObject c,long started,LocalBridge.Reply ticket){
            if(reply!=ticket||!valid())return;
            String op=c.optString("action");
            if(!runner.ownsReport(ownRun)){
                deliver(op,obj("status","用户启动了另一次运行"),null);return;
            }
            if(!runner.active()){
                JSONObject out=actions.output();
                deliver(op,out,null);return;
            }
            if(!runner.running()){
                main.postDelayed(()->advance(()->waitForRun(c,0,ticket),op.equals("build")),this,120);
                return;
            }
            if(op.equals("play")){
                deliver(op,obj("started",true,"execution",a.executionStatus(),"next","execution_status"),null);return;
            }
            long now=SystemClock.elapsedRealtime();
            if(started==0){later(()->waitForRun(c,now,ticket),200);return;}
            if(now-started<(ui.graphics?c.optInt("waitMs",1000):5000)){
                later(()->waitForRun(c,started,ticket),120);return;
            }
            if(sent==revision&&c.has("x"))gesture(c,ok->later(()->collect(c,true,ok,ticket),400));
            else collect(c,false,false,ticket);
        }
        void collect(JSONObject c,boolean attempted,boolean touched,LocalBridge.Reply ticket){
            if(reply!=ticket||!valid())return;
            if(!runner.ownsReport(ownRun)){deliver("run",obj("status","运行已替换"),null);return;}
            if(!runner.active()){deliver("run",actions.output(),null);return;}
            String run=runner.latestRunId();
            Consumer<Bitmap> complete=image->advance(()->{
                if(reply!=ticket)return;
                if(!run.equals(runner.latestRunId())){deliver("run",obj("status","运行已替换"),null);return;}
                JSONObject result=actions.output();
                boolean stop=runner.running()&&c.optInt("keep")==0;
                if(stop||!runner.active()){initialFrame=image;initialFrameId=run;}
                if(stop)a.stop();
                deliver("run",obj("result",result,"run",run.substring(0,8),"stoppedAfterSample",stop,"imageAttached",image!=null,
                    "gestureRequested",attempted,"gestureSent",touched),image);
            });
            if(c.optInt("capture",1)==0)complete.accept(null);
            else a.currentFrame(complete);
        }
        void gesture(JSONObject c,Consumer<Boolean> done){
            runner.gesture(this,c,()->current==this&&(reply==null||reply.active())
                    &&a.projectName().equals(expected.name),sent->advance(()->done.accept(sent)));
        }
        void failed(String op,String why){
            if(!valid())return;
            if(actions.budget.compact()&&"read".equals(op)){
                String path=lastCommand==null?"":lastCommand.optString("path");
                if(!expected.files.containsKey(path)||Project.document(path)||Project.binaryFile(path))
                    why=LocalContext.READ_HINT;
            }
            deliver(op,obj("status","error","error",clip(why,300)),null);
        }
        void toolResult(LocalBridge.Reply pending,String op,JSONObject command,JSONObject result,Bitmap image){
            toolResult(pending,op,command,result,image,null);
        }
        void toolResult(LocalBridge.Reply pending,String op,JSONObject command,JSONObject result,Bitmap image,byte[] png){
            toolResult(pending,op,command,result,image,png,null);
        }
        void toolResult(LocalBridge.Reply pending,String op,JSONObject command,JSONObject result,Bitmap image,byte[] png,
                        AgentDriver.Attachment file){
            if(pending==null||!pending.active())return;
            try{
                if(Set.of("build","run","play").contains(op)&&!result.has("error"))
                    result.put("autoSaved",false).put("dirty",a.unsaved());
                if(actions.budget.compact())actions.budget.limitReceipt(op,result);
                else result.put("taskBudget",host!=null?usage.agentState():usage.state());
                if(modelTask!=null&&modelTask.onDevice!=null){
                    LocalModel.record(a,obj("event","receipt","name",op,"error",result.has("error"),
                        "bytes",result.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length));
                }
            }
            catch(JSONException impossible){throw new IllegalStateException(impossible);}
            if(!result.has("error")){
                if(!progressed&&modelTask!=null)modelTask.checkpoint(instructions(),expected.id());
                progressed=true;
            }
            if(web!=null)web.observed(op,result);
            // A failed review must never disclose the requested object. Dispatched
            // calls already have their local label and receive a failure phase.
            if(command!=null&&!result.has("error"))
                pending.summary(new ToolSummary(toolLabel(command),ToolSummary.outcome(op,result)+
                    (image!=null&&modelTask!=null&&modelTask.driver instanceof DshDriver?" · 仅本机预览":"")));
            if(file!=null&&host!=null)host.taskActions.reviewed(pending,result,file);
            else if(png!=null)pending.previewPng(result,png);
            else if(image!=null&&host!=null)pending.preview(result,image);
            else pending.json(result);
            progress((host!=null?"Agent":"外部 AI")+" · "+usage.steps()+" · "+label(op));
        }
        void deliver(String op,JSONObject result,Bitmap image){
            if(!valid())return;
            if(ui.taskTerminal()&&op.startsWith("terminal_"))ui.commands.write("AI · "+op+"\n"+result);
            var pending=reply;reply=null;
            toolResult(pending,op,lastCommand,result,image);
        }
    }

    private static String label(String action){return StudioActionSchema.label(action);}
}
