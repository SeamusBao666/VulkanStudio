package dev.vklab.lab;

import java.io.*;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static dev.vklab.lab.Protocol.obj;

/**
 * App Server 0.180.0 owns the model loop, tool ordering, state and compaction.
 * The signed component owns native tools and persistent rollouts. The isolated baseline stays ephemeral.
 */
final class CodexStdio implements AgentDriver {
    /** Consume one matching tool call from a validated terminal Responses event. */
    interface Proof {
        void consume(String id,String name,JSONObject args)throws IOException;
        default void result(String id,List<String> images){}
    }
    interface Native extends Proof {
        default void mark(String event){}
        String cwd();
        String previous();
        boolean remember();
        boolean localApproval();
        void started(String thread);
        boolean approve(String summary,Set<String> paths)throws IOException;
        void sync()throws IOException;
        void nativeWork(String id,boolean start,boolean ok)throws IOException;
        void mcpEvent(JSONObject action,String turn,boolean start)throws Exception;
    }
    private Native runtime;
    private String lastEvent="",lastRequest="";
    private String rpcStatus="";
    private boolean mainEvent=true;
    private final Set<String> children=new HashSet<>();
    private record ChildWork(String thread,String turn,String type){}
    private final Map<String,ChildWork> childWork=new HashMap<>();
    private String formShape="";
    private final Set<String> reviewedQueries=new HashSet<>();
    // The upstream form has no item id. A matching, unique in-flight read is required.
    // This does not execute the call. CliMcpBindings and the editor must both admit it.
    private boolean pendingQuery(JSONObject meta)throws Exception{
        if(!runtime.localApproval()||meta==null||!"mcp_tool_call".equals(meta.opt("codex_approval_kind"))||
                !meta.isNull("codex_requires_user_input")||!meta.isNull("codex_sensitive_action")||
                !meta.isNull("codex_strict_auto_review"))return false;
        if(!(meta.opt("tool_name") instanceof String name)||!menu.containsKey(name))return false;
        var args=meta.optJSONObject("tool_params");
        if(!ordinaryQuery(name,args))return false;
        String key=null;
        for(var entry:nativeItems.entrySet()){
            var item=entry.getValue();
            if(!"mcpToolCall".equals(item.opt("type")))continue;
            if(key!=null||!"vf".equals(item.opt("server"))||!name.equals(item.opt("tool"))||
                    item.optJSONObject("arguments")==null||!CodexResponses.same(item.getJSONObject("arguments"),args))return false;
            key=entry.getKey();
        }
        return key!=null&&reviewedQueries.add(key);
    }
    static boolean ordinaryQuery(String name,JSONObject args){
        if(args==null||!(args.opt("op") instanceof String op))return false;
        // No paths, output files, script arguments, shell, Git mutations or arbitrary commands.
        if("terminal".equals(name)&&"terminal_command".equals(op))
            return args.length()==2&&"ls".equals(args.opt("text"));
        return args.length()==1&&switch(name){
            case "runtime" -> "execution_status".equals(op);
            case "editor" -> "help".equals(op)||"selection".equals(op);
            case "git" -> "git_status".equals(op);
            case "terminal" -> Set.of("terminal_pwd","terminal_ls","terminal_tree").contains(op);
            default -> false;
        };
    }
    private final Map<String,JSONObject> nativeItems=new HashMap<>();
    static final class Changed extends IOException {
        Changed(){super("任务输入或工程已变化，Codex 已停止。请核对草稿后重新发送。");}
    }
    // Only locally defined codes cross the UI boundary. Server messages, IDs,
    // tool arguments, file paths, JSON parser details and causes stay private.
    private enum Stage { INIT, THREAD, TURN, STREAM, TOOL, RESULT }
    private enum Problem {
        INVALID, WRITE, READ, EOF, ENCODING, SIZE, JSON, RPC, PARAMS, ACK, PLATFORM,
        VERSION, MODEL, PROVIDER, EFFORT, ISOLATION, SANDBOX, APPROVAL, ENVIRONMENT,
        ID, NOTIFICATION, SERVER, REQUEST, ITEM, MENU, IMAGE, REPLAY, ARGUMENTS, PROOF,
        ACTION, ATTACHMENT, INCOMPLETE, MESSAGE
    }
    static final class Failure extends IOException {
        final String code;
        private Failure(Stage stage,Problem reason){
            super(stage.name()+"_"+reason.name());
            code=getMessage();
        }
    }

    private final Reader input;
    private final char[] buffer=new char[8192];
    private int at,end;
    private final BufferedWriter output;
    private final AtomicBoolean closed=new AtomicBoolean();
    private final Runnable terminate;
    private final Proof proof;
    private final String provider;
    private final Map<String,Definition> menu=new LinkedHashMap<>();
    private final Set<String> calls=new HashSet<>();
    private final Map<String,Boolean> messages=new HashMap<>();
    private final Set<Object> requests=new HashSet<>();
    private final Map<String,Invocation> pending=new HashMap<>();
    private record Invocation(String tool,String arguments,Boolean success){}
    private Model model;
    private Stage stage=Stage.INIT;
    private String thread,turn,compaction,answer="",answerId="";
    private volatile boolean active;
    private boolean threadStarted;
    private long nextSteer=4;
    private final Set<Long> steering=java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Set<Long> awaitingAck=java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final ArrayDeque<JSONObject> beforeAck=new ArrayDeque<>();
    long tokens;

    CodexStdio(InputStream fromServer,OutputStream toServer,Runnable terminate,Proof proof){
        this(fromServer,toServer,terminate,Objects.requireNonNull(proof),"studio");
    }
    // Only local fixtures provide a Process. No process creation or channel selection here.
    CodexStdio(Process child){
        this(child.getInputStream(),child.getOutputStream(),child::destroyForcibly,null,"fixture");
    }
    private CodexStdio(InputStream fromServer,OutputStream toServer,Runnable terminate,Proof proof,String provider){
        input=new InputStreamReader(fromServer,UTF_8.newDecoder());
        output=new BufferedWriter(new OutputStreamWriter(toServer,UTF_8.newEncoder()));
        this.terminate=Objects.requireNonNull(terminate);
        this.proof=proof;
        if(proof instanceof Native live)runtime=live;
        this.provider=provider;
    }
    @Override public Engine engine(){return Engine.CODEX;}
    @Override public String chat(Transport t,Model m,String guide,String task,List<String> images){
        throw new UnsupportedOperationException();
    }
    private Failure failure(Problem reason){return new Failure(stage,reason);}
    private void require(boolean pass,Problem reason)throws Failure{
        if(!pass)throw failure(reason);
    }
    private String id(JSONObject obj,String key)throws IOException{
        Object raw=obj.opt(key);
        require(raw instanceof String&&!((String)raw).isBlank(),Problem.ID);
        return (String)raw;
    }
    private void live()throws IOException{
        if(closed.get()||Thread.currentThread().isInterrupted())throw new InterruptedIOException();
    }
    private Actions current(Host host)throws IOException{
        live();
        var actions=host.actions();
        if(!List.copyOf(menu.values()).equals(actions.definitions())||host.update()!=null)throw new Changed();
        live();
        return actions;
    }
    // Reserve before accepting the draft. Never block the UI on a pipe write.
    long reserveSteer(){
        synchronized(steering){
            if(!active||closed.get())return 0;
            long seq=nextSteer++;
            steering.add(seq);
            return seq;
        }
    }
    private JSONArray userInput(String text,List<String> images)throws IOException{
        var parts=new JSONArray().put(obj("type","text","text",text,"text_elements",new JSONArray()));
        for(var image:images){
            png(image);
            parts.put(obj("type","image","url",image));
        }
        return parts;
    }
    // The provider pipe is single-flight. Queue input on the existing upstream
    // turn, without preempting a buffered response or restarting the task.
    void steer(long seq,String text,List<String> images)throws IOException{
        live();
        if(!active)throw new Changed();
        var frame=obj("id",seq,"method","turn/steer","params",obj("threadId",thread,"expectedTurnId",turn,
            "input",userInput(text,images)));
        require(steering.contains(seq)&&awaitingAck.add(seq),Problem.ACK);
        send(frame);
    }
    private synchronized void send(JSONObject frame)throws IOException{
        live();
        try{
            output.write(frame.toString());
            output.write('\n');
            output.flush();
        }catch(IOException e){throw failure(Problem.WRITE);}
    }
    // Bound one IPC envelope, including echoed image attachments, not the task.
    // A broken pipe before LF cannot turn a partial frame into a complete RPC.
    private JSONObject receive()throws Exception{
        long limit=Math.max(Protocol.LIMIT,Runtime.getRuntime().maxMemory()/16);
        var line=new StringBuilder();
        for(;;){
            live();
            if(at==end){
                try{end=input.read(buffer);}
                catch(java.nio.charset.CharacterCodingException e){throw failure(Problem.ENCODING);}
                catch(IOException e){throw failure(Problem.READ);}
                if(end<0)throw failure(Problem.EOF);
                at=0;
            }
            int start=at;
            while(at<end&&buffer[at]!='\n')at++;
            require((long)line.length()+at-start<=limit,Problem.SIZE);
            line.append(buffer,start,at-start);
            if(at==end)continue;
            at++;
            JSONObject frame;
            try{frame=ApiReply.strict(line.toString());}
            catch(Exception e){throw failure(Problem.JSON);}
            lastEvent=frame.optString("method","ack");
            if(frame.has("method")&&frame.has("id"))lastRequest=lastEvent;
            if(frame.has("error")){
                var error=frame.optJSONObject("error");
                throw failure(error!=null&&error.optInt("code")==-32602?Problem.PARAMS:Problem.RPC);
            }
            live();
            return frame;
        }
    }
    private JSONObject request(int seq,String method,JSONObject params)throws Exception{
        send(obj("id",seq,"method",method,"params",params));
        long pendingBytes=0;
        for(;;){
            JSONObject frame=receive();
            if(!frame.has("id")){
                // The event producer and request handler can race on stdio.
                // Defer the prefix until the thread/turn ID is known. Validate
                // thread events before sending inputs, turn events before tools.
                if(seq>=2){
                    pendingBytes+=frame.toString().getBytes(UTF_8).length;
                    require(pendingBytes<=ModelProvider.requestBudget(),Problem.SIZE);
                    beforeAck.add(frame);
                    continue;
                }
                notification(frame);
                continue;
            }
            require(!frame.has("method")&&BigDecimal.valueOf(seq).equals(frame.opt("id"))&&
                frame.optJSONObject("result")!=null,Problem.ACK);
            return frame.getJSONObject("result");
        }
    }
    private void checkThread(JSONObject t)throws IOException,JSONException{
        require(thread.equals(t.opt("id")),Problem.ID);
        require("0.180.0".equals(t.opt("cliVersion")),Problem.VERSION);
        require(model.id().equals(t.opt("model")),Problem.MODEL);
        require(provider.equals(t.opt("modelProvider")),Problem.PROVIDER);
        if(runtime!=null){
            require(Boolean.valueOf(!runtime.remember()).equals(t.opt("ephemeral"))&&t.isNull("parentThreadId")&&t.isNull("forkedFromId"),Problem.ISOLATION);
            var env=t.getJSONArray("environments");
            require(env.length()==1&&runtime.cwd().equals(t.opt("cwd"))&&runtime.cwd().equals(env.getJSONObject(0).opt("cwd"))
                &&root(env.getJSONObject(0)),Problem.ENVIRONMENT);
            return;
        }
        require(t.getJSONArray("environments").length()==0,Problem.ENVIRONMENT);
        require(Boolean.TRUE.equals(t.opt("ephemeral"))&&
            t.isNull("path")&&t.isNull("parentThreadId")&&t.isNull("forkedFromId")&&t.isNull("attachedToThreadId")&&
            t.getJSONArray("turns").length()==0,Problem.ISOLATION);
    }
    private boolean root(JSONObject o){
        var paths=o.optJSONArray("runtimeWorkspaceRoots");
        return paths!=null&&paths.length()==1&&runtime.cwd().equals(paths.opt(0));
    }
    private void checkSettings(JSONObject settings,boolean initial)throws IOException,JSONException{
        var sandbox=settings.getJSONObject(initial?"sandbox":"sandboxPolicy");
        require(model.id().equals(settings.opt("model"))&&settings.isNull("serviceTier"),Problem.MODEL);
        require(provider.equals(settings.opt("modelProvider")),Problem.PROVIDER);
        if(runtime!=null){
            require("workspaceWrite".equals(sandbox.opt("type"))&&!sandbox.optBoolean("networkAccess",true),Problem.SANDBOX);
            require("on-request".equals(settings.opt("approvalPolicy"))&&"user".equals(settings.opt("approvalsReviewer")),Problem.APPROVAL);
            if(initial)require(runtime.cwd().equals(settings.opt("cwd"))&&root(settings)&&!settings.optBoolean("isolatedDynamicTools"),Problem.ENVIRONMENT);
            return;
        }
        require("readOnly".equals(sandbox.opt("type"))&&Boolean.FALSE.equals(sandbox.opt("networkAccess")),Problem.SANDBOX);
        require("on-request".equals(settings.opt("approvalPolicy"))&&
            "user".equals(settings.opt("approvalsReviewer")),Problem.APPROVAL);
        if(initial){
            require(Boolean.TRUE.equals(settings.opt("isolatedDynamicTools"))&&
                settings.getJSONArray("instructionSources").length()==0&&
                settings.getJSONArray("runtimeWorkspaceRoots").length()==0,Problem.ISOLATION);
        }else{
            require(settings.getJSONArray("environments").length()==0,Problem.ENVIRONMENT);
            require(model.effort().isBlank()||model.effort().equals(settings.opt("effort")),Problem.EFFORT);
        }
    }
    private void notification(JSONObject frame)throws IOException,JSONException{
        var data=frame.getJSONObject("params");
        if(data.has("threadId")&&!data.isNull("threadId"))require(thread!=null&&thread.equals(data.opt("threadId")),Problem.ID);
        if(data.has("turnId")&&!data.isNull("turnId"))require(turn!=null&&turn.equals(data.opt("turnId")),Problem.ID);
        switch(id(frame,"method")){
            case "remoteControl/status/changed" -> require("disabled".equals(data.opt("status")),Problem.ISOLATION);
            case "thread/started" -> {
                require(thread!=null&&!threadStarted,Problem.ID);
                checkThread(data.getJSONObject("thread"));
                threadStarted=true;
            }
            case "thread/settings/updated" -> {
                require(thread!=null&&thread.equals(data.opt("threadId")),Problem.ID);
                checkSettings(data.getJSONObject("threadSettings"),false);
            }
            // The CLI fixture may emit host policy notifications. Never accept hooks in Studio.
            case "hook/started","hook/completed" -> require(proof==null,Problem.ISOLATION);
            case "thread/status/changed","thread/readState/changed","account/rateLimits/updated",
                "warning","configWarning","deprecationNotice","skills/changed",
                "thread/compacted","item/reasoning/summaryTextDelta","item/reasoning/summaryPartAdded",
                "item/reasoning/textDelta","model/verification","model/safetyBuffering/updated" -> {}
            case "serverRequest/resolved" -> {
                if(runtime==null)throw failure(Problem.NOTIFICATION);
                // Informational only. No grant or task completion from a resolved request.
                Object resolved=data.opt("requestId");
                if(thread!=null&&thread.equals(data.opt("threadId"))&&requests.contains(requestKey(resolved)))
                    runtime.mark(resolved instanceof String?"resolvedString":"resolvedNumber");
            }
            case "error" -> throw failure(Problem.SERVER);
            // Native informational and progress notifications have no operation authority.
            default -> {if(runtime==null)throw failure(Problem.NOTIFICATION);}
        }
    }
    private void png(String url)throws IOException{
        require(model.vision()&&url.startsWith("data:image/png;base64,"),Problem.IMAGE);
    }
    private void sameTurn(JSONObject data)throws IOException{
        require(active&&thread.equals(data.opt("threadId"))&&turn.equals(data.opt("turnId")),Problem.ID);
    }
    // Legacy models may omit phase. An explicit commentary or partial_answer
    // must never become the final result because a later event omitted it.
    private static boolean canFinish(JSONObject item){
        return item.isNull("phase")||"final_answer".equals(item.opt("phase"));
    }
    private void item(JSONObject item,boolean starting)throws IOException,JSONException{
        var key=id(item,"id");
        switch(id(item,"type")){
            case "userMessage","reasoning" -> {}
            case "contextCompaction" -> {
                require(starting?compaction==null&&pending.isEmpty():key.equals(compaction),Problem.ITEM);
                compaction=starting?key:null;
            }
            case "agentMessage" -> {
                if(starting)require(messages.putIfAbsent(key,canFinish(item))==null,Problem.REPLAY);
                else{
                    var eligible=messages.remove(key);
                    require(eligible!=null&&item.opt("text") instanceof String,Problem.MESSAGE);
                    if(eligible&&canFinish(item)){
                        if(runtime!=null)runtime.mark("finalMessage");
                        answerId=key;
                        answer=(String)item.get("text");
                    }else answer=answerId="";
                }
            }
            case "dynamicToolCall" -> {
                String name=id(item,"tool"),args=item.getJSONObject("arguments").toString();
                require(compaction==null&&item.isNull("namespace")&&menu.containsKey(name),Problem.MENU);
                if(starting){
                    require("inProgress".equals(item.opt("status"))&&calls.add(key),Problem.REPLAY);
                    pending.put(key,new Invocation(name,args,null));
                    answer=answerId="";
                }else{
                    var call=pending.remove(key);
                    require(call!=null&&call.success()!=null&&name.equals(call.tool())&&args.equals(call.arguments())&&
                        call.success().equals(item.opt("success"))&&
                        (call.success()?"completed":"failed").equals(item.opt("status")),Problem.ITEM);
                }
            }
            // Includes shell, file edits, MCP, hosted search and delegation.
            default -> throw failure(Problem.ITEM);
        }
    }
    private void tool(JSONObject frame,Host host)throws Exception{
        var params=frame.getJSONObject("params");
        sameTurn(params);
        Object rpc=frame.get("id");
        require(compaction==null&&rpc instanceof BigDecimal n&&n.scale()==0&&n.signum()>=0&&requests.add(n.longValueExact()),Problem.REPLAY);
        String name=id(params,"tool"),key=id(params,"callId");
        var args=params.getJSONObject("arguments");
        var call=pending.get(key);
        require(call!=null&&call.success()==null&&params.isNull("namespace")&&name.equals(call.tool())&&
            args.toString().equals(call.arguments()),Problem.ARGUMENTS);
        if(proof!=null)try{proof.consume(key,name,args);}
        catch(IOException e){throw failure(Problem.PROOF);}
        current(host);
        host.tool(key,name,Phase.STARTED);
        boolean ok=false;
        try{
            var result=current(host).call(name,call.arguments());
            current(host);
            require(result.attachment()==null&&(!result.error()||result.images().isEmpty()),Problem.ATTACHMENT);
            var text=result.error()?obj("isError",true,"message",result.content()).toString():result.content();
            var items=new JSONArray().put(obj("type","inputText","text",text));
            for(var image:result.images()){
                png(image);
                items.put(obj("type","inputImage","imageUrl",image));
            }
            if(proof!=null)proof.result(key,result.images());
            send(obj("id",rpc,"result",obj("contentItems",items,"success",!result.error())));
            ok=!result.error();
            pending.put(key,new Invocation(name,call.arguments(),ok));
        }finally{
            host.tool(key,name,ok?Phase.COMPLETED:Phase.FAILED);
        }
    }
    @Override public String run(Host host,Model selected,String guide,String task,List<String> images)throws Exception{
        try{
            require(model==null&&Set.of("OPENAI","DEEPSEEK","CHATGPT").contains(selected.provider()),Problem.PROVIDER);
            require(!selected.id().isBlank(),Problem.MODEL);
            model=selected;
            var init=request(1,"initialize",obj("clientInfo",obj("name","VicoFun","title","VicoFun","version",BuildConfig.VERSION_NAME),
                "capabilities",obj("experimentalApi",true)));
            require(proof==null||"android".equals(init.opt("platformOs")),Problem.PLATFORM);
            send(obj("method","initialized"));
            stage=Stage.THREAD;
            var tools=new JSONArray();
            for(var d:host.actions().definitions()){
                require(menu.put(d.name(),d)==null,Problem.MENU);
                tools.put(obj("type","function","name",d.name(),"description",d.description(),
                    "inputSchema",new JSONObject(d.inputSchema()),"deferLoading",false));
            }
            JSONObject started;
            if(runtime==null){
            // Only static instructions and the menu precede the isolation acknowledgement.
            started=request(2,"thread/start",obj("isolatedDynamicTools",true,"ephemeral",true,"approvalPolicy","on-request",
                "sandbox","read-only","allowProviderModelFallback",false,"modelProvider",provider,
                "environments",new JSONArray(),"model",model.id(),"config",obj("features.instant_interrupt",false),
                "baseInstructions","Use only provided Studio tools.",
                "developerInstructions",guide,"dynamicTools",tools));
            }else{
                var options=obj("cwd",runtime.cwd(),"runtimeWorkspaceRoots",new JSONArray().put(runtime.cwd()),
                    "approvalPolicy","on-request","sandbox","workspace-write","allowProviderModelFallback",false,
                    "model",model.id(),"modelProvider",provider,"developerInstructions",guide+
                    "\nUse the vf MCP server for VicoFun editor actions, project builds, run and output checks. "+
                    "This task can use all local VicoFun projects through vf. Use workspace(op=projects), "+
                    "workspace(op=open,name=...), workspace(op=new,name=...), or list workspace(op=samples) "+
                    "then open an editable copy with workspace(op=sample,sample=...), without asking the user to click. "+
                    "Check returned state before the next operation. If the user switches projects, call state first. "+
                    "The native working directory mirrors one target at a time. Never access credentials or other file roots. "+
                    "Use relative source paths. The terminal in the editor and native shell are distinct.");
                // Delegate only named, advertised vf tools to Studio's task grant. The signed
                // MCP bridge still checks the invocation and Studio rechecks the actual operation,
                // project and revision. Manual build/run already have an editor review.
                var delegated=new JSONObject();
                for(String name:List.of("build","run","workspace","read","edit","write","state")){
                    if(!menu.containsKey(name))continue;
                    if(!runtime.localApproval()&&!name.equals("build")&&!name.equals("run"))continue;
                    delegated.put("mcp_servers.vf.tools."+name+".approval_mode","approve");
                }
                if(delegated.length()!=0)options.put("config",delegated);
                if(runtime.previous()==null)started=request(2,"thread/start",options.put("ephemeral",!runtime.remember()));
                else started=request(2,"thread/resume",options.put("threadId",runtime.previous()));
            }
            checkSettings(started,true);
            var t=started.getJSONObject("thread");
            thread=id(t,"id");
            checkThread(t);
            if(runtime!=null){
                require(runtime.previous()==null||runtime.previous().equals(thread),Problem.ID);
                runtime.started(thread);
            }
            while(!beforeAck.isEmpty())notification(beforeAck.remove());
            stage=Stage.TURN;
            var parts=userInput(task,images);
            if(runtime!=null&&task.contains("$vf-project")){
                var groups=request(1000000,"skills/list",obj("cwds",new JSONArray().put(runtime.cwd()))).getJSONArray("data");
                for(int i=0;i<groups.length();i++){
                    var skills=groups.getJSONObject(i).getJSONArray("skills");
                    for(int k=0;k<skills.length();k++){
                        var skill=skills.getJSONObject(k);
                        if("vf-project".equals(skill.opt("name"))&&skill.getString("path").endsWith("/skills/vf-project/SKILL.md"))
                            parts.put(obj("type","skill","name","vf-project","path",skill.getString("path")));
                    }
                }
            }
            var params=obj("threadId",thread,"input",parts);
            if(!model.effort().isBlank())params.put("effort",model.effort());
            current(host);
            var ack=request(3,"turn/start",params).getJSONObject("turn");
            require("inProgress".equals(ack.opt("status"))&&ack.isNull("error"),Problem.ACK);
            turn=id(ack,"id");
            return dispatch(host);
        }catch(Changed|Failure|InterruptedIOException|java.util.concurrent.CancellationException stop){
            close();
            throw stop;
        }catch(Exception e){
            close();
            throw failure(stage==Stage.TOOL?Problem.ACTION:Problem.INVALID);
        }
    }
    // Codex 0.180.0 RequestId is int64 or string. Keep "7" and 7 separate and
    // reply using the original JSON type. Invalid or reused IDs never reach a reviewer.
    private static Object requestKey(Object value){
        if(value instanceof String s&&!s.isBlank()&&s.length()<=1024)return s;
        if(value instanceof BigDecimal n&&n.scale()==0&&n.precision()<=19){
            try{return n.longValueExact();}catch(ArithmeticException invalid){return null;}
        }
        return null;
    }
    private void nativeRequest(JSONObject frame,String method)throws Exception{
        var p=frame.getJSONObject("params");
        Object request=frame.get("id");
        var key=requestKey(request);
        require(key!=null&&requests.add(key),Problem.REPLAY);
        boolean ok=false;
        if(method.equals("mcpServer/elicitation/request")){
            String kind=request instanceof String?"String":"Number";
            runtime.mark("request"+kind);
            // No login, arbitrary forms, URL launch, extra scopes or session-wide approval.
            var schema=p.optJSONObject("requestedSchema");
            if(BuildConfig.CLI_CODE_MODE_PROOF){
                var meta=p.optJSONObject("_meta");
                var shape=new StringBuilder();
                for(String field:List.of("tool_name","tool_params","codex_approval_kind","codex_requires_user_input",
                    "codex_strict_auto_review","codex_sensitive_action","toolName","toolParams")){
                    if(meta!=null&&!meta.isNull(field))shape.append(field).append("_").append(meta.opt(field).getClass().getSimpleName()).append(".");
                }
                formShape=shape+"active"+nativeItems.values().stream().filter(v->"mcpToolCall".equals(v.opt("type"))).count();
            }
            var props=schema==null?null:schema.optJSONObject("properties");
            var required=schema==null?null:schema.optJSONArray("required");
            if(active&&thread.equals(p.opt("threadId"))&&turn.equals(p.opt("turnId"))&&"vf".equals(p.opt("serverName"))&&
                "form".equals(p.opt("mode"))&&schema!=null&&"object".equals(schema.opt("type"))&&
                props!=null&&props.length()==0&&(schema.isNull("required")||required!=null&&required.length()==0)&&
                p.opt("message") instanceof String message&&!message.isBlank()&&message.length()<=2500)
                {
                    if(pendingQuery(p.optJSONObject("_meta"))){runtime.mark("readQuery");ok=true;}
                    else ok=runtime.approve("Codex · VicoFun MCP\n"+message,null);
                }
            send(obj("id",request,"result",obj("action",ok?"accept":"decline","content",ok?obj():JSONObject.NULL)));
            runtime.mark((ok?"accepted":"declined")+kind);
            return;
        }
        String item=p.optString("itemId","");
        var action=nativeItems.get(item);
        if(action!=null&&active&&thread.equals(p.opt("threadId"))&&turn.equals(p.opt("turnId"))){
            if("item/commandExecution/requestApproval".equals(method)&&"commandExecution".equals(action.opt("type"))&&
                runtime.cwd().equals(p.optString("cwd"))&&p.isNull("networkApprovalContext")&&p.isNull("additionalPermissions")){
                String command=p.optString("command","");
                if(!command.isBlank()&&command.length()<=2048)ok=runtime.approve("Codex · Shell\n"+command,null);
            }
            if("item/fileChange/requestApproval".equals(method)&&"fileChange".equals(action.opt("type"))&&p.isNull("grantRoot")){
                var changes=action.getJSONArray("changes");
                var paths=new TreeSet<String>();
                for(int n=0;n<changes.length();n++){
                    var change=changes.getJSONObject(n);
                    var kind=change.optJSONObject("kind");
                    for(String name:List.of(change.getString("path"),kind==null?"":kind.optString("move_path",""))){
                        if(name.isEmpty())continue;
                        var f=new File(name);
                        String root=runtime.cwd()+"/";
                        String path=f.isAbsolute()?name:root+name;
                        require(path.startsWith(root)&&!path.contains("/../")&&!path.contains("/./"),Problem.ENVIRONMENT);
                        paths.add(path.substring(root.length()));
                    }
                }
                if(!paths.isEmpty())ok=runtime.approve("Codex · 工程修改\n"+String.join("\n",paths),paths);
            }
        }
        if(method.equals("item/commandExecution/requestApproval")||method.equals("item/fileChange/requestApproval"))
            send(obj("id",request,"result",obj("decision",ok?"accept":"decline")));
        else send(obj("id",request,"error",obj("code",-32601,"message","Unsupported request")));
    }
    private boolean nativeEvent(Host host,JSONObject data,String method)throws Exception{
        lastEvent=method;
        mainEvent=data.isNull("threadId")||thread.equals(data.opt("threadId"));
        if(method.equals("thread/started")){
            var t=data.getJSONObject("thread");
            String child=id(t,"id");
            if(!thread.equals(child)){
                var source=t.optJSONObject("source");
                var sub=source==null?null:source.optJSONObject("subAgent");
                var spawn=sub==null?null:sub.optJSONObject("thread_spawn");
                String parent=spawn==null?t.optString("parentThreadId"):spawn.optString("parent_thread_id");
                if(thread.equals(parent)||children.contains(parent))children.add(child);
                return true;
            }
        }
        if(!mainEvent){
            var event=data.optJSONObject("item");
            if(event!=null&&(method.equals("item/started")||method.equals("item/completed"))&&
                    Set.of("commandExecution","fileChange").contains(event.optString("type"))){
                var child=id(data,"threadId");
                require(active&&children.contains(child),Problem.ID);
                String key=id(event,"id");
                var work=new ChildWork(child,id(data,"turnId"),id(event,"type"));
                boolean start=method.equals("item/started");
                if(start)require(childWork.putIfAbsent(key,work)==null,Problem.REPLAY);
                else require(work.equals(childWork.remove(key)),Problem.ITEM);
                trackWork(key,event,start);
                return true;
            }
            // The server emits lifecycle and tool progress before it announces a new child.
            // No off-thread event can complete the parent, change its binding or grant a tool.
            if(method.equals("warning")||children.contains(data.opt("threadId"))||method.startsWith("thread/")||method.startsWith("item/")||method.startsWith("turn/"))return true;
        }
        if(method.equals("thread/tokenUsage/updated")&&!turn.equals(data.opt("turnId")))return true;
        if(!method.equals("item/started")&&!method.equals("item/completed"))return false;
        var action=data.getJSONObject("item");
        String type=id(action,"type");
        if(Set.of("agentMessage","userMessage","reasoning","contextCompaction").contains(type))return false;
        sameTurn(data);
        String key=id(action,"id");
        boolean start=method.equals("item/started");
        if(start)require(nativeItems.putIfAbsent(key,action)==null,Problem.REPLAY);
        else {
            var initial=nativeItems.remove(key);
            require(initial!=null&&type.equals(initial.opt("type")),Problem.ITEM);
            rpcStatus=type+"."+action.optString("status");
            if(type.equals("subAgentActivity")&&"started".equals(action.opt("kind")))
                children.add(id(action,"agentThreadId"));
            if(type.equals("collabAgentToolCall")&&thread.equals(action.opt("senderThreadId"))){
                var receivers=action.optJSONArray("receiverThreadIds");
                for(int n=0;receivers!=null&&n<receivers.length();n++)children.add(receivers.getString(n));
            }
        }
        if(Set.of("commandExecution","fileChange").contains(type))trackWork(key,action,start);
        if(type.equals("mcpToolCall"))runtime.mcpEvent(action,turn,start);
        // Studio MCP already reports its own operation names and tool count.
        if(!type.equals("mcpToolCall"))
            host.tool(key,"cli."+type,start?Phase.STARTED:"failed".equals(action.opt("status"))?Phase.FAILED:Phase.COMPLETED);
        return true;
    }
    private void trackWork(String key,JSONObject action,boolean start)throws IOException{
        boolean ok="completed".equals(action.opt("status"))&&
            (!"commandExecution".equals(action.opt("type"))||action.optInt("exitCode",-1)==0);
        runtime.nativeWork(key,start,ok);
    }
    private String dispatch(Host host)throws Exception{
        for(;;){
            live();
            stage=active?Stage.STREAM:Stage.TURN;
            JSONObject frame=beforeAck.isEmpty()?receive():beforeAck.remove();
            if(frame.has("id")&&!frame.has("method")){
                require(active&&frame.opt("id") instanceof BigDecimal n&&n.scale()==0&&
                    awaitingAck.remove(n.longValueExact())&&steering.remove(n.longValueExact())&&
                    frame.optJSONObject("result")!=null&&
                    turn.equals(frame.getJSONObject("result").opt("turnId")),Problem.ACK);
                continue;
            }
            String method=id(frame,"method");
            if(frame.has("id")){
                stage=Stage.TOOL;
                if(runtime!=null){nativeRequest(frame,method);continue;}
                require(method.equals("item/tool/call"),Problem.REQUEST);
                tool(frame,host);
                continue;
            }
            var data=frame.getJSONObject("params");
            if(runtime!=null&&nativeEvent(host,data,method))continue;
            switch(method){
                case "turn/started" -> {
                    var started=data.getJSONObject("turn");
                    require(!active&&thread.equals(data.opt("threadId"))&&turn.equals(started.opt("id"))&&
                        "inProgress".equals(started.opt("status")),Problem.ID);
                    active=true;
                }
                case "turn/completed" -> {
                    stage=Stage.RESULT;
                    var result=data.getJSONObject("turn");
                    require(active&&thread.equals(data.opt("threadId"))&&turn.equals(result.opt("id")),Problem.ID);
                    synchronized(steering){
                        active=false;
                        require(steering.isEmpty(),Problem.ACK);
                    }
                    require("completed".equals(result.opt("status"))&&result.isNull("error")&&
                        compaction==null&&pending.isEmpty()&&nativeItems.isEmpty()&&childWork.isEmpty()&&messages.isEmpty()&&!answer.isBlank(),Problem.INCOMPLETE);
                    var summary=result.getJSONArray("items");
                    require(summary.length()>0,Problem.MESSAGE);
                    var last=summary.getJSONObject(summary.length()-1);
                    require("agentMessage".equals(last.opt("type"))&&canFinish(last)&&
                        answerId.equals(last.opt("id"))&&answer.equals(last.opt("text")),Problem.MESSAGE);
                    current(host);
                    if(runtime!=null)runtime.mark("turnDone");
                    return answer;
                }
                case "thread/tokenUsage/updated" -> {
                    sameTurn(data);
                    tokens=data.getJSONObject("tokenUsage").getJSONObject("total").getLong("totalTokens");
                }
                case "item/agentMessage/delta" -> {
                    sameTurn(data);
                    require(messages.containsKey(id(data,"itemId")),Problem.ID);
                    host.text(data.getString("delta"));
                }
                case "item/started","item/completed" -> {
                    sameTurn(data);
                    item(data.getJSONObject("item"),method.equals("item/started"));
                }
                default -> notification(frame);
            }
        }
    }
    @Override public void close(){
        if(closed.compareAndSet(false,true))terminate.run();
    }
}
