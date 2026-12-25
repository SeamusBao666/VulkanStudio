package dev.vklab.lab;

import android.content.Intent;
import android.graphics.Bitmap;
import android.os.*;
import android.widget.EditText;
import org.json.*;
import java.io.*;
import java.util.*;
import java.util.function.Consumer;
import static dev.vklab.lab.AgentLimits.Option.*;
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
    private final OperatorPanel panel;
    private final Handler main=new Handler(Looper.getMainLooper());
    private Session current;
    private Snapshot undo,after;
    private final TaskChanges emptyPreview=new TaskChanges();
    private TaskChanges preview=emptyPreview;
    private String previewProject;
    TaskChanges preview(){return previewProject!=null&&previewProject.equals(a.projectName())?preview:emptyPreview;}
    void forgetPreview(){previewProject=null;preview=emptyPreview;ui.showChanges(preview);}
    void manualEdit(String path){if(!preserveEditor())preview().manual(List.of(path));}
    record Grant(boolean library,boolean manual){}
    record Snapshot(Project project,String tab,String input,int fps){}
    interface Planner {
        String next(JSONObject request,Bitmap image)throws Exception;
        default void close(){}
        default void completed(String answer){}
        default void completed(String instructions,String answer,JSONArray dialogue){completed(answer);}
    }

    StudioOperator(StudioActivity a,StudioUi ui,Assistant assistant,DeviceRunner runner){
        this.a=a;this.ui=ui;this.assistant=assistant;this.runner=runner;
        panel=new OperatorPanel(a,ui);
    }
    boolean active(){return current!=null;}
    boolean canRun(){return active()&&a.foreground()&&current.budget.canRun();}
    JSONObject taskBudget(){return current==null?null:current.budget.state();}
    Object uiRunOwner(){
        if(current!=null)return current;
        return android.os.Build.VERSION.SDK_INT>=36?StudioFunctions.budget(a.controls.clickOwner()):null;
    }
    boolean allowUiRun(Object owner){
        if(owner instanceof TaskBudget budget)return a.acceptsFunction()&&StudioFunctions.valid(budget)&&budget.canRun();
        return current==owner&&current!=null&&current.valid()&&current.hasRuns();
    }
    String runLimitMessage(Object owner){
        if(owner instanceof TaskBudget budget&&StudioFunctions.valid(budget))return budget.runDenial();
        return current!=null&&current==owner?current.budget.runDenial():"任务已失效";
    }
    void startedUiRun(Object owner){
        if(owner instanceof TaskBudget budget){budget.startedRun();return;}
        current.budget.startedRun();current.ownRun=runner.runToken();current.progressed=true;
    }
    boolean prepareUiEdit(Project next){
        if(current==null)return a.backup();
        for(String path:current.manual){
            if(!Objects.equals(a.current().files.get(path),next.files.get(path))){
                a.controls.reject("用户已修改 "+path+"，请先 read 再用 edit 局部修改");
                return false;
            }
        }
        if(!current.actions.backed&&!a.backup()){a.controls.reject("无法备份工作区");return false;}
        current.actions.backed=true;
        return true;
    }
    boolean remote(){return active()&&current.planner==null;}
    void dictate(EditText target){assistant.codex.speech.stop();panel.dictate(target);}
    void dictated(int code,Intent data){panel.dictated(code,data);}
    boolean chatting(){return active()&&!remote();}
    boolean waiting(){return chatting()&&current.question!=null;}
    boolean preserveEditor(){return chatting()&&current.applying;}
    void pageChanged(){panel.pageChanged();}
    void beforeProjectLoad(){
        // A name match cannot authorize a pending response against a reloaded workspace.
        if(active()&&!current.applying&&current.withSkills)interrupt("工程已重新加载，请重新选择 Skill");
    }
    void pause(){
        if(chatting())current.leftForeground=true;
    }
    boolean add(String prompt){
        if(!chatting()||!a.foreground()||prompt.isBlank())return false;
        if(current.instructions().length()+prompt.length()>12000){
            a.hint("本轮补充内容已达上限，请在完成后继续发送");return false;
        }
        boolean answer=waiting();
        current.dialogue.put(obj("user",prompt));
        current.updates.add(answer?"回答「"+clip(current.question,300)+"」："+prompt:prompt);
        current.revision++;
        current.memory.userUpdate();
        current.question=null;
        assistant.codex.supplement(prompt,answer);
        if(answer){
            current.progress("已收到回答");
            current.deliver("ask_user",obj("answer",prompt),null);
        }
        return true;
    }
    void interrupt(String reason){
        if(current!=null)current.finish(reason,false,false);
    }
    void destroy(){
        interrupt("已结束");main.removeCallbacksAndMessages(null);panel.destroy();
    }
    boolean canUndo(){
        return !active()&&undo!=null&&after.input().equals(a.standardInput())&&after.fps()==a.ratePreference()
            &&a.unchanged(after.project());
    }
    void undo(){
        if(!canUndo()){a.hint("工作区已修改，未覆盖手动操作");return;}
        Snapshot old=undo;
        if(!a.backup())return;
        a.loadDraft(old.project());a.setInput(old.input());a.setRate(old.fps());
        a.select(old.tab());a.persist();
        undo=null;after=null;panel.hide();a.hint("已恢复任务前的草稿");
    }

    void request(String prompt,ModelProvider.Factory provider,ModelProvider.Selection choice,Bitmap image,
                 boolean includeCode,boolean includeLog,Runnable accepted){
        if(active()||assistant.busy()||assistant.connected()||AiRequestService.available())return;
        Project base=a.current().copy();
        String tab=a.activePath(),log=includeLog?a.debugText():"";
        int epoch=assistant.grantEpoch();
        panel.authorize(false,prompt,a.approvalMode(),grant->{
            if(!a.foreground()||epoch!=assistant.grantEpoch()||!a.unchanged(base)){a.hint("工作区已变化，请重新发出指令");return;}
            var planner=new ChatPlanner(provider,choice,grant.manual()?Approval.MANUAL:Approval.AUTO);
            planner.source=includeCode?base.codeOnly():null;
            planner.tab=tab;
            planner.log=log;
            if(begin(prompt,grant,planner,image))accepted.run();else planner.close();
        });
    }
    void requestExternal(){
        int epoch=assistant.grantEpoch();
        panel.authorize(true,"",a.approvalMode(),grant->{
            if(epoch==assistant.grantEpoch())startExternal(grant);
        });
    }
    boolean startExternal(Grant grant){
        return assistant.canRead()&&grant.manual()==(a.approvalMode()==Approval.MANUAL)&&begin("外部 AI",grant,null,null);
    }
    void external(String command,LocalBridge.Reply reply){
        if(!remote()){reply.error("请在 MCP 页点「允许外部 AI 操作」");return;}
        if(current.reply!=null){reply.error("上一条指令尚未完成");return;}
        if(!a.projectName().equals(current.expected.name)){reply.error("请先返回原工程");return;}
        current.observeChanges();
        current.reply=reply;
        current.command(command);
    }

    // The network boundary is replaceable by the Android instrumentation runner.
    boolean begin(String prompt,Grant grant,Planner planner,Bitmap image){
        if(active()||!a.foreground()||assistant.busy()||AiRequestService.available()||
                (planner!=null&&assistant.connected())||runner.inXr()){
            a.hint("请先结束其他请求、连接或 VR 窗口");return false;
        }
        a.hideKeyboard();
        assistant.codex.speech.stop();
        if(ui.full)a.full(false);
        if(planner==null)assistant.agentOptions();else a.ai();
        if(android.os.Build.VERSION.SDK_INT>=36)StudioFunctions.revoke();
        Session session=new Session(prompt,grant,planner);
        a.skills.begin();
        current=session;
        int minutes=session.limits.get(MINUTES);
        if(minutes>0)main.postDelayed(()->session.finish("已到 "+minutes+" 分钟上限，已保留当前进度",false),session,minutes*60000L);
        if(planner==null){session.progress("外部 AI 已连接");assistant.codex.refreshAccess();}
        else{
            assistant.codex.started(prompt);
            session.start(image);
        }
        session.tick();
        return true;
    }

    static final class Usage {
        private int posts,reported;
        private long input,cache,output;
        synchronized void post(){posts++;}
        synchronized void record(long in,long cached,long out){
            input+=in;output+=out;cache+=Math.max(0,cached);reported++;
        }
        synchronized String label(){
            return posts+" 次请求"+(reported==0?" · 未返回 Token 统计":
                (reported<posts?" · 部分统计":"")+" · 输入 "+input+(cache>0?"（缓存 "+cache+"）":"")+" · 输出 "+output+" Token");
        }
    }

    final class ChatPlanner implements Planner {
        private final AiHistory history=new AiHistory(a,ApiVendor.selected);
        private final Usage usage=new Usage();
        private final ModelProvider connection;
        private final ModelProvider.Observer observer=new ModelProvider.Observer(){
            @Override public void stage(ModelProvider.Stage next){stage=next;}
            @Override public void beforePost()throws IOException{
                // A worker may still be preparing an attachment when the activity pauses.
                while(!closed&&!a.foreground()){
                    try{Thread.sleep(200);}catch(InterruptedException e){throw new IOException("已取消");}
                }
                if(closed)throw new IOException("已取消");
                usage.post();
            }
            @Override public void usage(long in,long cached,long out){usage.record(in,cached,out);}
            @Override public void output(int count){stage=ModelProvider.Stage.OUTPUT;}
            @Override public void delta(String part){
                if(closed||!stream.append(part))return;
                long now=SystemClock.uptimeMillis();
                if(lastUpdate!=0&&now-lastUpdate<50)return;
                lastUpdate=now;
                String text=stream.value();
                Thread source=Thread.currentThread();
                main.post(()->{
                    if(current!=null&&current.worker==source&&current.sent==current.revision)
                        assistant.codex.partial(text);
                });
            }
        };
        private StreamMessage stream;
        private volatile ModelProvider.Stage stage;
        private long lastUpdate;
        private final ModelProvider.Selection selection;
        private final Approval approval;
        private final String conversation,origin;
        private JSONArray rows;
        private final AgentLimits limits=new AgentLimits(a);
        private Project source;
        private String tab,log="";
        private long sentChars;
        private String scope;
        private volatile boolean closed;
        ChatPlanner(ModelProvider.Factory provider,ModelProvider.Selection choice,Approval approval){
            this.approval=approval;
            connection=provider.open(observer);
            selection=choice;scope=origin=a.current().key();conversation=history.begin(origin);
        }
        public String next(JSONObject request,Bitmap image)throws Exception{
            stage=ModelProvider.Stage.PREPARING;
            stream=new StreamMessage();lastUpdate=0;
            // Attach a bounded snapshot once. Never fold it into the user's prompt or saved history.
            if(source!=null||!log.isEmpty()){
                JSONObject attached=obj();
                if(source!=null){
                    var paths=new LinkedHashSet<String>();
                    paths.add(tab);paths.add(Project.ENTRY);paths.addAll(source.files.keySet());
                    var files=obj();
                    int room=Math.max(0,Math.min(24000,38000-request.toString().length()));
                    for(String path:paths){
                        if(path==null||!source.files.containsKey(path)||Project.binaryFile(path))continue;
                        if(room<256)break;
                        String content=clip(source.files.get(path),room);
                        int size=JSONObject.quote(content).length()+JSONObject.quote(path).length()+2;
                        if(size>room){content=clip(content,Math.max(1,room/6-300));size=JSONObject.quote(content).length()+JSONObject.quote(path).length()+2;}
                        if(size>room)break;
                        files.put(path,content);
                        room-=size;
                        if(room<256)break;
                    }
                    attached.put("files",files);
                    attached.put("note","首条消息附带的源码片段，可能截短或省略文件，请用 read 获取最新原文。");
                    source=null;
                }
                if(!log.isEmpty()){attached.put("log",clip(log,6000));log="";}
                request.put("attachments",attached);
            }
            if(rows==null)rows=AiRequestService.DISK.submit(()->history.turns(conversation)).get();
            if(rows.length()>0&&scope.equals(origin)){
                int limit=request.getJSONArray("steps").length()==0?1200:640;
                var brief=AiHistory.context(rows,0,"",limit);
                request.put("history",brief.getJSONArray("history"));
                if(brief.has("next"))request.put("olderOffset",brief.getInt("next"));
            }
            String data=AiScreenshot.dataUrl(image);
            if(closed)throw new IOException("已取消");
            String text=request.toString();
            sentChars+=text.length()+StudioActions.GUIDE.length();
            if(text.length()>48000)throw new IOException("本次上下文超过 48,000 字符，请缩小读取范围");
            int budget=limits.get(CHARS);
            if(budget>0&&sentChars>budget*10000L)throw new IOException("本轮累计输入将超过 "+budget+" 万字符，已保留进度");
            String tools=StudioActions.catalog(false).toString();
            try{return connection.complete(connection.agentRequest(StudioActions.GUIDE,text,data,selection,tools,approval));}
            catch(ModelProvider.Failure e){
                // NO_VISION is only valid before submission. Explicit attachments stay mandatory.
                if(e.reason!=ModelProvider.Reason.NO_VISION||data==null||request.getJSONArray("steps").length()==0)throw e;
                request.put("imageAttached",false).put("imageUnavailable","模型只支持文本，按日志判断，不能声称已看图");
                return connection.complete(connection.agentRequest(StudioActions.GUIDE,request.toString(),null,selection,tools,approval));
            }
        }
        public void close(){closed=true;connection.close();}
        String stats(){return usage.label();}
        void save(String prompt,String answer,JSONArray dialogue,boolean interrupted,JSONArray changes){
            String target=scope.equals(origin)?conversation:history.begin(scope);
            String stats=usage.label();
            if(!conversation.isEmpty()&&!target.isEmpty())AiRequestService.DISK.execute(()->{
                try{history.append(target,prompt,answer,dialogue,interrupted,stats,changes);}
                catch(Exception e){main.post(()->{if(!a.isDestroyed())a.hint("任务已完成，未能保存历史");});}
            });
        }
    }

    private final class Session {
        final String prompt;
        final Grant grant;
        final boolean withSkills;
        final Planner planner;
        final StudioActions actions;
        Snapshot before;
        int revision,sent,answered;
        boolean applying;
        final List<String> updates=new ArrayList<>();
        final JSONArray dialogue=new JSONArray();
        final Set<String> manual=new LinkedHashSet<>(),reread=new HashSet<>();
        final long startTime=SystemClock.elapsedRealtime();
        String title="";
        String question;
        final AgentLimits limits;
        final OperatorContext memory;
        final TaskBudget budget;
        boolean hasRuns(){return budget.canRun();}
        android.app.AlertDialog confirmation;
        boolean quota;
        boolean progressed;
        Project expected;
        String expectedInput;
        int expectedFps;
        Snapshot capture(Project project){
            expected=project;
            expectedInput=a.standardInput();
            expectedFps=a.ratePreference();
            return new Snapshot(project,a.activePath(),expectedInput,expectedFps);
        }
        LocalBridge.Reply reply;
        Thread worker;
        boolean leftForeground;
        Object ownRun;
        Bitmap initialFrame;
        final TaskChanges changes=new TaskChanges();
        JSONObject lastCommand;
        Session(String prompt,Grant grant,Planner planner){
            this.prompt=prompt;this.grant=grant;this.planner=planner;
            withSkills=planner==null?!a.skills.names(ProjectSkills.Use.EXTERNAL).isEmpty():
                !a.skills.names(ProjectSkills.Use.ATTACH).isEmpty()||!a.skills.names(ProjectSkills.Use.AUTO).isEmpty();
            limits=planner instanceof ChatPlanner chat?chat.limits:new AgentLimits(a);
            budget=new TaskBudget(limits);
            memory=new OperatorContext(limits.get(REPEATS));
            dialogue.put(obj("user",prompt));
            actions=new StudioActions(a,ui,runner,grant.library());
            before=capture(a.current().copy());
        }
        String instructions(){
            return updates.isEmpty()?prompt:prompt+"\n补充："+String.join("\n补充：",updates);
        }
        void start(Bitmap image){ask(image);}
        void sendFrame(Bitmap frame,String source){
            if(frame==null){failed("frame","当前没有可读取的视口画面");return;}
            assistant.codex.step("已附上"+source+"  ·  "+frame.getWidth()+" × "+frame.getHeight());
            deliver("frame",obj("imageAttached",true,"source",source),frame);
        }
        boolean valid(){
            if(current!=this)return false;
            if(budget.expired()){finish("已到任务时长上限",false);return false;}
            if(planner==null&&(!a.foreground()||reply!=null&&!reply.active())){
                finish("外部连接已关闭",false);return false;
            }
            return true;
        }
        // Wait only at an action boundary. Browsing and editing are independent of the HTTP request.
        void advance(Runnable action){
            if(!valid())return;
            if(!a.foreground()||!a.projectName().equals(expected.name)){
                progress(!a.foreground()?"等待回到前台":"等待返回「"+expected.name+"」");
                later(action,350);return;
            }
            action.run();
        }
        void observeChanges(){
            if(a.unchanged(expected)&&expectedInput.equals(a.standardInput())&&expectedFps==a.ratePreference())return;
            Project latest=a.current().copy();
            Set<String> paths=new LinkedHashSet<>(latest.files.keySet());
            paths.addAll(expected.files.keySet());
            paths.removeIf(path->Objects.equals(expected.files.get(path),latest.files.get(path)));
            paths.removeIf(Project::document);
            manual.addAll(paths);
            changes.manual(paths);
            reread.removeAll(paths);
            if(!expectedInput.equals(a.standardInput()))paths.add("标准输入");
            if(expectedFps!=a.ratePreference())paths.add("帧率");
            memory.invalidate();budget.changed();
            initialFrame=null;
            before=capture(latest);
            actions.backed=actions.changed=false;
            if(planner!=null)assistant.codex.step("已同步手动修改  "+clip(String.join("、",paths),90));
        }
        void later(Runnable action,long delay){
            main.postDelayed(()->advance(action),this,delay);
        }
        void progress(String label){
            title=label;
            render();
        }
        void render(){
            String phase=title;
            ModelProvider.Stage stage=planner instanceof ChatPlanner chat?chat.stage:null;
            if(worker!=null&&stage!=null&&a.foreground()
                    &&a.projectName().equals(expected.name)){
                phase=sent!=revision?"已收到补充，等待本次回复结束":"第 "+budget.steps()+" 步 · "+AiTransfer.label(stage);
            }
            String status=phase+" · "+AiTransfer.duration(SystemClock.elapsedRealtime()-startTime);
            panel.progress(status);
            if(planner!=null)assistant.codex.running(status);
        }
        void tick(){
            if(current!=this)return;
            render();
            main.postDelayed(this::tick,this,1000);
        }
        void finish(String message,boolean ok){finish(message,ok,true);}
        void finish(String message,boolean ok,boolean show){finish(message,ok,show,"");}
        void finish(String message,boolean ok,boolean show,String replyText){
            if(current!=this)return;
            current=null;
            if(planner==null)assistant.codex.refreshAccess();
            a.controls.clear();
            main.removeCallbacksAndMessages(this);
            if(worker!=null)worker.interrupt();
            if(confirmation!=null)confirmation.dismiss();
            runner.cancelGesture(this);
            String stats="";
            boolean interrupted=!ok&&progressed;
            if(planner!=null){
                planner.close();
                if(planner instanceof ChatPlanner chat){
                    stats=chat.stats();
                    if(!a.skills.used().isEmpty())stats+=" · Skill "+a.skills.used();
                    if(interrupted)message="任务已中断 · "+message+memory.checkpoint();
                    if(ok||interrupted)chat.save(instructions(),message,dialogue,interrupted,changes.archive());
                }else if(ok)planner.completed(instructions(),message,dialogue);
            }
            if(!ok&&ownRun!=null&&runner.runToken()==ownRun)a.stop();
            if(reply!=null&&reply.active())reply.json(obj("status",ok?"ok":"error","message",message,"taskBudget",budget.state()));
            reply=null;
            if(actions.changed){
                undo=before;after=new Snapshot(expected,a.activePath(),expectedInput,expectedFps);
            }else{undo=null;after=null;}
            changes.seal();
            if(planner!=null)assistant.codex.finished(message,ok,stats,quota,interrupted,changes,replyText);
            panel.result(ok,show&&planner!=null);
        }
        void ask(Bitmap image){
            if(!valid())return;
            String reason=budget.beginStep();
            if(reason!=null){finish(reason+"，已保留进度",false);return;}
            if(image!=null&&!budget.beginImage()){
                finish("本次任务已达 "+limits.get(IMAGES)+" 次带图请求上限，已保留进度",false);return;
            }
            observeChanges();
            if(planner instanceof ChatPlanner chat)chat.scope=expected.key();
            sent=revision;
            progress("第 "+budget.steps()+" 步 · 正在思考");
            JSONObject packet=obj("task",prompt,"updates",new JSONArray(updates),"answeredUpdates",answered,"manualChanges",new JSONArray(manual),
                "frameAvailable",initialFrame!=null||ui.graphics&&!ui.collapsed&&runner.hasFrame(),"imageAttached",image!=null,
                "state",actions.state(),"remaining",limits.get(STEPS)==0?null:limits.get(STEPS)-budget.steps()+1,
                "runsRemaining",budget.runsRemaining(),"taskBudget",budget.agentState(),"steps",memory.packet());
            try{
                JSONObject available=a.skills.catalog(expected,false,0);
                if(available.getJSONArray("skills").length()>0)packet.put("availableSkills",available);
                JSONArray selected=a.skills.attached(expected,ProjectSkills.Use.ATTACH,false,12000);
                if(selected.length()>0){
                    packet.put("selectedSkills",selected);
                    a.skills.recordAttachments();
                }
            }catch(Exception invalid){finish(invalid.getMessage(),false);return;}
            if(leftForeground){
                leftForeground=false;
                try{packet.put("lifecycle",obj("state","resumed","message",
                    "用户已返回 Studio。离开期间暂停了工具操作，请核对当前状态，不要重复执行已完成的步骤。"));}
                catch(JSONException impossible){throw new IllegalStateException(impossible);}
            }
            if(!changes.empty())try{packet.put("changes",changes.summary());}catch(JSONException impossible){throw new IllegalStateException(impossible);}
            worker=new Thread(()->{
                try{
                    String raw=planner.next(packet,image);
                    if(planner instanceof ChatPlanner chat)chat.stage=null;
                    main.post(()->advance(()->{
                        worker=null;
                        if(sent!=revision){later(()->ask(image),250);return;}
                        command(raw);
                    }));
                }catch(Exception e){
                    main.post(()->advance(()->{
                        worker=null;
                        // Even if a supplement arrived, a rejected request is never auto-retried.
                        quota=e instanceof ModelProvider.Failure f&&f.reason==ModelProvider.Reason.QUOTA;
                        String why=e instanceof IOException&&e.getMessage()!=null?clip(e.getMessage(),280):"未能取得模型回复";
                        finish(why,false);
                    }));
                }
            },"Studio-Operator");
            worker.start();
        }
        void command(String raw){
            if(!valid())return;
            lastCommand=null;
            if(planner==null){
                String reason=budget.beginStep();
                if(reason!=null){finish(reason,false);return;}
            }
            JSONObject c;
            try{c=StudioActions.parse(raw);}
            catch(Exception invalid){
                if(planner!=null)assistant.codex.partial("");
                failed("parse","请按协议返回单个有效 JSON 指令，检查 action、参数名称和类型");return;
            }
            String op=c.optString("action");
            boolean responding=answered<sent;
            answered=sent;
            lastCommand=OperatorContext.command(c);
            String path=c.optString("path");
            String detail=label(op)+"  "+clip(c.optString("path",c.optString("name",c.optString("sample",c.optString("target")))),80);
            if(planner!=null){
                observeChanges();
                assistant.codex.partial("");
                if(!op.equals("done")&&!op.equals("ask_user")){
                    String update=clip(c.optString("message").strip(),12000);
                    assistant.codex.reply(update);
                    if(responding&&!update.isEmpty())dialogue.put(obj("assistant",update));
                    assistant.codex.step(budget.steps()+"   "+detail);
                }
            }
            progress("第 "+budget.steps()+" 步 · "+label(op));
            try{
                if(planner==null&&StudioActions.internalOnly(c))throw new IOException("仅限内置 Agent");
                if(planner==null&&op.equals("run")&&c.has("x"))
                    throw new IOException("请先单独 run，在 status 确认视口可见后用 tap 试玩");
                String warning=actions.confirmation(c);
                if(grant.manual()&&warning!=null){confirm(c,warning);return;}
                if(op.equals("ui_list")&&a.controls.focusedWindow()==null){
                    a.controls.afterWindowChange(()->advance(()->execute(c)));
                }else execute(c);
            }catch(Exception e){failed(op,Objects.toString(e.getMessage(),"操作失败"));}
        }
        void confirm(JSONObject command,String warning){
            Project base=a.current().copy();
            String input=a.standardInput(),tab=a.activePath();
            int fps=a.ratePreference(),epoch=assistant.grantEpoch();
            progress("等待你确认");
            confirmation=new android.app.AlertDialog.Builder(a).setTitle("确认 Agent 操作")
                .setMessage(warning)
                .setPositiveButton("确认操作",(d,i)->{
                    if(confirmation!=d||!valid())return;
                    confirmation=null;
                    Runnable approved=()->{
                        if(!valid())return;
                        if(!a.foreground()||epoch!=assistant.grantEpoch()||sent!=revision||!a.unchanged(base)||
                           !input.equals(a.standardInput())||fps!=a.ratePreference()||!tab.equals(a.activePath())){
                            finish("操作已失效，未执行。请重新检查工程。",false);return;
                        }
                        execute(command);
                    };
                    if(command.optString("action").startsWith("ui_")){
                        d.dismiss(); // The underlying dialog must regain focus before a click.
                        main.postDelayed(approved,this,100);
                    }else approved.run();
                }).setNegativeButton("取消操作",(d,i)->decline())
                .setOnCancelListener(d->decline()).show();
        }
        void decline(){if(current==this)finish("你取消了操作，保留此前的进度",false);}
        void execute(JSONObject c){
            String op=c.optString("action"),path=c.optString("path");
            try{
                if((op.equals("undo")||op.equals("redo"))&&manual.contains(a.activePath()))
                    throw new IOException("用户已修改当前文件，请先 read 并用 edit 局部修改");
                if(Set.of("edit","write","remove","move").contains(op)&&!(op.equals("edit")&&reread.contains(path))&&
                        manual.stream().anyMatch(p->p.equals(path)||p.startsWith(path+"/")))
                    throw new IOException("用户已修改 "+path+"，请先 read 最新文件，再用 edit 局部修改");
                if(c.has("then")&&(planner==null||!hasRuns()))throw new IOException("无法同时试跑");
                switch(op){
                    case "ask_user" -> {
                        if(planner==null)throw new IOException("仅内置 Agent 可提问");
                        if(limits.reached(STEPS,budget.steps()))throw new IOException("已到任务步数上限");
                        String text=clip(c.optString("message").strip(),2000);
                        if(text.isEmpty())throw new IOException("请提供问题");
                        var choices=new LinkedHashSet<String>();
                        for(int i=1;i<=3;i++){
                            String value=c.optString("option"+i).strip();
                            if(!value.isEmpty()&&value.length()<=120)choices.add(value);
                        }
                        question=text;
                        dialogue.put(obj("assistant",text));
                        assistant.codex.question(text,List.copyOf(choices));
                        progress("等待你回复");
                    }
                    case "frame" -> {
                        if(planner==null)throw new IOException("请使用 screenshot");
                        if(initialFrame!=null&&!runner.active())sendFrame(initialFrame,"最近试跑的画面");
                        else a.currentFrame(frame->advance(()->sendFrame(frame,"最近的视口画面")));
                    }
                    case "recall" -> {
                        if(!(planner instanceof ChatPlanner chat)||!chat.scope.equals(chat.origin))
                            throw new IOException("当前工程没有可查的本轮历史");
                        deliver(op,AiHistory.context(chat.rows,c.optInt("offset"),clip(c.optString("text"),120),3000),null);
                    }
                    case "diff" -> {
                        TaskChanges source=changes;
                        if(changes.empty()&&planner instanceof ChatPlanner chat&&chat.scope.equals(chat.origin)){
                            for(int i=chat.rows.length()-1;i>=0&&source.empty();i--)
                                source=TaskChanges.from(chat.rows.getJSONObject(i).optJSONArray("changes"));
                        }
                        deliver(op,source.diff(path,c.optInt("offset")),null);
                    }
                    case "image" -> {
                        if(Project.document(path)||!Project.imageFile(path)||!expected.files.containsKey(path))throw new IOException("请选择工程图片");
                        String data=expected.files.get(path);
                        var bitmap=ProjectStorage.thumbnail(data,ProjectStorage.bounds(path,data),800);
                        if(bitmap==null)throw new IOException("无法预览");
                        deliver(op,obj("path",path,"imageAttached",true),bitmap);
                    }
                    case "done" -> {
                        String message=c.getString("message").strip();
                        if(message.isEmpty())throw new IOException("请总结结果");
                        String answer=clip(message,12000);
                        finish(answer,true,true,answer);
                    }
                    case "handoff" -> {
                        Runnable open=actions.handoff(c);
                        finish("已打开操作界面，请在应用中继续。",true,false);
                        panel.hide();open.run();
                    }
                    case "run","play" -> startRun(c);
                    case "tap" -> gesture(c,ok->deliver(op,obj("sent",ok),null));
                    case "vr" -> {
                        if(planner!=null||!ui.xrAvailable)throw new IOException("需要外部操作授权与 OpenXR 设备");
                        deliver(op,obj("requested",true),null);a.runVr();
                    }
                    case "projects","capabilities","sdk_list","sdk_search","sdk_read" -> lookup(c);
                    default -> {
                        JSONObject result;
                        applying=true;
                        try{result=actions.execute(c);}finally{applying=false;}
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
        void recordResult(JSONObject c,String path,String op,JSONObject result)throws Exception{
            boolean switched=(!op.equals("save")&&!expected.name.equals(a.projectName()))||
                Set.of("new","sample","open","restore","discard").contains(op);
            Project next=a.current().copy();
            if(switched){
                manual.clear();reread.clear();memory.switchProject();changes.clear();initialFrame=null;
            }else if(!a.unchanged(expected)){
                initialFrame=null;
                changes.record(expected,next);
                String changedPath=path.isEmpty()?a.activePath():path;
                memory.changed(Project.document(changedPath)?"":changedPath);
            }
            if(op.equals("read")&&result.optInt("offset")==0&&result.optInt("next")==result.optInt("length"))
                manual.remove(path);
            if(op.equals("read"))reread.add(path);
            capture(next);
            if(switched||!changes.empty()||changes==preview){
                previewProject=next.name;preview=changes;ui.showChanges(preview);
            }
            if(planner instanceof ChatPlanner chat)chat.scope=expected.key();
            if(c.has("then")){
                progressed=true;
                memory.add(op,lastCommand,result);
                lastCommand=obj("action","run");
                var run=obj("action","run","capture",c.optInt("capture",1));
                if(grant.manual())confirm(run,actions.confirmation(run));
                else startRun(run);
                return;
            }
            if(!op.equals("state")&&planner==null)result.put("state",actions.state(false));
            deliver(op,result,null);
        }
        void startRun(JSONObject c)throws IOException{
            if(!hasRuns())throw new IOException(budget.runDenial());
            if(assistant.busy())throw new IOException("账号或请求正忙");
            initialFrame=null;
            a.runForOperator(c.optInt("rebuild")==1);ownRun=runner.runToken();budget.startedRun();progressed=true;
            if(planner==null)deliver(c.optString("action"),obj("startedBuild",true),null);
            else waitForRun(c,0);
        }
        void lookup(JSONObject c)throws IOException{
            String op=c.optString("action");
            if(op.equals("projects")&&!grant.library())throw new IOException("本次任务没有其他存档访问权限");
            worker=new Thread(()->{
                try{
                    JSONObject result;
                    if(op.startsWith("sdk_")){
                        result=SdkHeaders.query(a.getAssets(),c);
                    }else if(op.equals("capabilities")){
                        String all=("xr".equals(c.optString("target"))?OpenXrCapabilities.query(a):StudioActivity.queryCapabilities()).toString();
                        int offset=Math.min(all.length(),c.optInt("offset"));
                        String part=clip(all.substring(offset),planner==null?16000:3600);
                        result=obj("device",part,"next",offset+part.length()<all.length()?offset+part.length()-1:null);
                    }
                    else{
                        JSONArray names=new JSONArray();
                        var files=new LibraryOrder(a,LibraryOrder.PROJECTS).arrange(LibraryOrder.projectFiles(a));
                        int offset=c.optInt("offset"),limit=planner==null?128:40;
                        int n=0;
                        for(String key:files){
                            if(Thread.interrupted()||n>=offset+(long)limit)break;
                            if(n++<offset)continue;
                            Project.Summary p=Project.summary(a,key);
                            if(p!=null)names.put(p.name());
                        }
                        result=obj("projects",names,"next",n<files.size()?n:null);
                    }
                    main.post(()->advance(()->{worker=null;deliver(op,result,null);}));
                }catch(Exception e){
                    String why=op.startsWith("sdk_")&&e instanceof IOException?Objects.toString(e.getMessage(),"读取失败"):"读取失败";
                    main.post(()->advance(()->{worker=null;failed(op,why);}));
                }
            },"Studio-Lookup");
            worker.start();
        }
        void waitForRun(JSONObject c,long started){
            if(!valid())return;
            String op=c.optString("action");
            if(runner.active()&&runner.runToken()!=ownRun){
                deliver(op,obj("status","用户启动了另一次运行"),null);return;
            }
            if(!runner.active()){
                JSONObject out=actions.output();
                if(sent==revision&&op.equals("play")&&"ok".equals(a.report().optString("status"))){
                    finish("运行完成\n"+clip(out.optString("log"),1600),true);return;
                }
                deliver(op,out,null);return;
            }
            if(!runner.running()){later(()->waitForRun(c,0),120);return;}
            if(sent==revision&&op.equals("play")){
                String answer=clip(c.optString("message"),1500);
                finish("程序已启动。"+answer,true,true,answer);return;
            }
            long now=SystemClock.elapsedRealtime();
            if(started==0){later(()->waitForRun(c,now),200);return;}
            if(now-started<(ui.graphics?c.optInt("waitMs",1000):5000)){
                later(()->waitForRun(c,started),120);return;
            }
            if(sent==revision&&c.has("x"))gesture(c,ok->later(()->collect(c,true,ok),400));
            else collect(c,false,false);
        }
        void collect(JSONObject c,boolean attempted,boolean touched){
            if(!valid())return;
            if(!runner.active()){deliver("run",actions.output(),null);return;}
            Consumer<Bitmap> complete=image->advance(()->{
                if(ownRun!=runner.runToken()){deliver("run",obj("status","运行已切换或结束"),null);return;}
                JSONObject result=actions.output();
                boolean stop=runner.running()&&c.optInt("keep")==0;
                if(stop){initialFrame=image;a.stop();}
                deliver("run",obj("result",result,"stoppedAfterSample",stop,"imageAttached",image!=null,
                    "gestureRequested",attempted,"gestureSent",touched),image);
            });
            if(c.optInt("capture",1)==0)complete.accept(null);
            else a.currentFrame(complete);
        }
        void gesture(JSONObject c,Consumer<Boolean> done){
            runner.gesture(this,c,()->current==this&&!budget.expired()&&(reply==null||reply.active())
                    &&a.projectName().equals(expected.name),sent->advance(()->done.accept(sent)));
        }
        void failed(String op,String why){
            if(!valid())return;
            if(planner!=null)assistant.codex.step(clip(why,160));
            String reason=budget.failed();
            if(reason!=null){finish(reason+" · "+clip(why,160),false);return;}
            deliver(op,obj("status","error","error",clip(why,300)),null);
        }
        void deliver(String op,JSONObject result,Bitmap image){
            if(!valid())return;
            if(planner==null){
                if(!result.has("error")){
                    String reason=budget.externalResult(op,lastCommand,result,a.building());
                    if(reason!=null){finish(reason,false);return;}
                }
                try{result.put("taskBudget",budget.state());}catch(JSONException impossible){throw new IllegalStateException(impossible);}
                var pending=reply;reply=null;
                if(pending!=null&&pending.active())pending.json(result);
                progress("外部 AI · "+budget.steps()+" · "+label(op));return;
            }
            if(!result.has("error"))budget.succeeded();
            if(op.equals("run")||op.equals("play")){
                JSONObject out=result.optJSONObject("result");
                if(out==null)out=result;
                JSONObject report=out.optJSONObject("report");
                String summary=result.optBoolean("stoppedAfterSample")?
                    (result.optBoolean("imageAttached")?"已取得运行画面":"运行结束，未取得画面"):"试跑结束";
                if(report!=null){
                    JSONArray diagnostics=report.optJSONArray("diagnostics");
                    if(diagnostics!=null&&diagnostics.length()>0){
                        var item=diagnostics.optJSONObject(0);
                        if(item!=null)summary=item.optString("file")+" 第 "+item.optInt("line")+" 行  "+clip(item.optString("message"),140);
                    }else if(report.has("exitCode")){
                        summary="编译 "+report.optLong("compileMs")+" ms   ·   退出码 "+report.optInt("exitCode");
                    }
                }
                assistant.codex.step(summary);
            }
            if(!result.has("error"))progressed=true;
            if(!memory.add(op,lastCommand,result)){
                String path=lastCommand==null?"":clip(lastCommand.optString("path"),96);
                finish("「"+label(op)+(path.isBlank()?"":" "+path)+"」已 "+limits.get(REPEATS)+
                    " 次返回相同结果。可补充要求后继续",false);return;
            }
            later(()->ask(image),120);
        }
    }

    private static String label(String action){
        return switch(action){
            case "ui_list" -> "查看界面";case "ui_click" -> "点击";case "ui_long" -> "长按";
            case "ui_input" -> "填写";case "ui_scroll" -> "滚动";
            case "state" -> "查看状态";case "help" -> "查看开发规范";case "list" -> "列出文件";
            case "skill_list" -> "查询 Skill";case "skill_read" -> "读取 Skill";
            case "read" -> "读取";case "select" -> "定位";case "write" -> "写入";case "edit" -> "替换";
            case "sdk_list" -> "列出 SDK 头文件";case "sdk_search" -> "搜索 SDK 声明";case "sdk_read" -> "读取 SDK 头文件";
            case "new" -> "新建";case "sample" -> "打开示例";case "open" -> "打开存档";
            case "mkdir" -> "创建目录";case "move" -> "移动";case "remove" -> "移除草稿文件";
            case "projects" -> "查看存档";case "find" -> "查找";case "save" -> "另存";case "clear" -> "清空日志";
            case "stdin" -> "设置输入";case "fps" -> "调整帧率";case "view" -> "切换视图";
            case "capabilities" -> "查询设备";case "log" -> "查看输出";
            case "ask_user" -> "提问";case "frame" -> "查看视口";case "run" -> "编译试跑";case "play" -> "启动";case "tap" -> "预览交互";
            case "stop" -> "停止";case "pause" -> "暂停";case "resume" -> "继续";case "vr" -> "切换 VR";
            case "done" -> "提交结果";case "handoff" -> "打开操作界面";case "stat" -> "查看文件信息";
            case "diff" -> "检查修改";case "image" -> "查看图片";case "recall" -> "查找历史";
            case "tools" -> "查看操作";case "samples" -> "查看示例";case "tag" -> "管理标签";
            case "audio" -> "试听音频";case "tree" -> "整理文件树";case "input" -> "查看输入";
            case "overwrite" -> "更新存档";case "delete_saved" -> "删除存档";case "discard" -> "丢弃草稿";
            case "restore" -> "恢复工程";case "undo" -> "撤销";case "redo" -> "重做";case "selection" -> "读取选区";
            default -> action;
        };
    }
}
