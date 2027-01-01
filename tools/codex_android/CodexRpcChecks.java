package dev.vklab.lab;

import java.io.*;
import java.util.*;
import java.util.function.Consumer;
import org.json.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static dev.vklab.lab.AgentDriver.*;
import static dev.vklab.lab.Protocol.obj;

/** Untrusted pipe tests. No CLI, network, credential, Android process or disk access. */
final class CodexRpcChecks implements Host,Actions {
    private enum Test {
        SUCCESS,DECLINED,ISOLATION,VERSION,PROVIDER,ROOTS,NETWORK,APPROVAL,EPHEMERAL,ACK,
        SHELL,HOOK,UNKNOWN_REQUEST,UNKNOWN_TOOL,THREAD,TURN,CALL_ID,NAMESPACE,ARGUMENTS,
        MISSING_PROOF,REPLAY,CANCEL,CHANGED,MENU,AFTER_ACTION,REMOTE_IMAGE,TRUNCATED,FAILED,
        STEER,STEER_ID,STEER_TURN,STEER_REPLAY,STEER_MISSING,STEER_EARLY,STEER_UNSENT,STEER_ERROR,
        EARLY_START,MISMATCH_START,DOUBLE_START,EARLY_THREAD,STALE_THREAD,
        BAD_PLATFORM,BAD_JSON,THREAD_RPC,TURN_PARAMS,EFFORT,SERVER,COMPACT_TOOL,COMPACT_ID,
        PARTIAL,COMMENTARY,PARTIAL_STARTED,PARTIAL_SUMMARY,PARTIAL_THEN_FINAL,LEGACY_ANSWER
    }
    private static final String PNG="data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAA"+
        "C0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=";
    private static final Model MODEL=new Model("CHATGPT","fixture","high",0,0,true);
    private static final String TASK="fixture-private-task";
    private static final String FOLLOW_UP="继续当前任务，核对这张图";
    private static final Definition EDIT=new Definition("edit","Fixture","{\"type\":\"object\"}",1);
    private final Test test;
    private int actions,proofs,stops;
    private CodexStdio driver;
    private boolean change;
    private final ByteArrayOutputStream sent=new ByteArrayOutputStream();
    private CodexRpcChecks(Test test){this.test=test;}
    private void check(boolean ok){if(!ok)throw new AssertionError(test);}
    public Actions actions(){return this;}
    public void post(String request,Consumer<String> event){throw new AssertionError(test);}
    public void text(String delta){}
    public List<Definition> definitions(){return change&&test==Test.MENU?List.of():List.of(EDIT);}
    public Result call(String name,String arguments)throws IOException{
        check(!change&&proofs==1&&stops==0&&actions++==0&&name.equals("edit")&&arguments.contains("main.cpp"));
        // Simulate a foreground submission while the original tool is still pending.
        switch(test){
            case STEER,STEER_ID,STEER_TURN,STEER_REPLAY,STEER_MISSING,STEER_ERROR ->
                driver.steer(driver.reserveSteer(),FOLLOW_UP,List.of(PNG));
            case STEER_EARLY,STEER_UNSENT -> check(driver.reserveSteer()==4);
        }
        if(test==Test.AFTER_ACTION)change=true;
        if(test==Test.DECLINED)return new Result("denied",true);
        return new Result("ok",List.of(test==Test.REMOTE_IMAGE?"https://invalid/":PNG),false);
    }
    public Turn update(){return change&&test!=Test.MENU?new Turn("edit changed",List.of()):null;}
    public void tool(String id,String name,Phase phase){
        if(phase==Phase.STARTED){
            if(test==Test.CANCEL)driver.close();
            if(test==Test.CHANGED||test==Test.MENU)change=true;
        }
    }
    private void consume(String id,String name,JSONObject args)throws IOException{
        check(proofs++==0&&"f".equals(id)&&"edit".equals(name)&&"main.cpp".equals(args.opt("path")));
        if(test==Test.MISSING_PROOF)throw new IOException(TASK);
    }
    private static String event(String type,JSONObject item){
        return obj("method","item/"+type,"params",obj("threadId","a","turnId","b","item",item))+"\n";
    }
    private String script()throws Exception{
        var thread=obj("id","a","model",MODEL.id(),"modelProvider","studio","ephemeral",test!=Test.EPHEMERAL,
            "environments",new JSONArray(),"turns",new JSONArray(),"cliVersion",test==Test.VERSION?"0.179.0":"0.180.0");
        var start=obj("thread",thread,"model",MODEL.id(),"modelProvider",test==Test.PROVIDER?"other":"studio",
            "isolatedDynamicTools",test!=Test.ISOLATION,"instructionSources",new JSONArray(),"approvalsReviewer","user",
            "approvalPolicy",test==Test.APPROVAL?"never":"on-request","sandbox",obj("type","readOnly","networkAccess",test==Test.NETWORK),
            "runtimeWorkspaceRoots",test==Test.ROOTS?new JSONArray().put("/"):new JSONArray());
        var turn=obj("id","b","status","inProgress");
        var ack=obj("id",3,"result",obj("turn",turn))+"\n";
        if(test==Test.MISMATCH_START)turn.put("id","stale");
        var begin=obj("method","turn/started","params",obj("threadId","a","turn",turn))+"\n";
        var early=obj("method","thread/tokenUsage/updated","params",obj("threadId","a","turnId","b",
            "tokenUsage",obj("total",obj("totalTokens",42))))+"\n";
        early+=event("started",obj("id","user","type","userMessage"))+event("completed",obj("id","user","type","userMessage"));
        if(test==Test.BAD_JSON)return "{"+TASK+"\n";
        var before=obj("id",1,"result",obj("platformOs",test==Test.BAD_PLATFORM?"other":"android"))+"\n";
        if(test==Test.THREAD_RPC)return before+obj("id",2,"error",obj("code",-32600,"message",TASK))+"\n";
        if(test==Test.EARLY_THREAD||test==Test.STALE_THREAD){
            var earlyThread=new JSONObject(thread.toString());
            if(test==Test.STALE_THREAD)earlyThread.put("id","stale");
            before+=obj("method","thread/started","params",obj("thread",earlyThread))+"\n";
        }
        before+=obj("id",test==Test.ACK?4:2,"result",start)+"\n";
        if(test==Test.TURN_PARAMS)return before+obj("id",3,"error",obj("code",-32602,"message",TASK))+"\n";
        if(test==Test.EFFORT){
            var settings=new JSONObject(start.toString());
            settings.put("environments",new JSONArray()).put("effort","low").put("sandboxPolicy",settings.remove("sandbox"));
            before+=obj("method","thread/settings/updated","params",obj("threadId","a","threadSettings",settings))+"\n";
        }
        before+=switch(test){
            case EARLY_START,MISMATCH_START -> begin+early+ack;
            case DOUBLE_START -> begin+begin+ack;
            default -> ack+begin;
        };
        if(test==Test.HOOK)before+=obj("method","hook/started","params",obj())+"\n";
        if(test==Test.SERVER)before+=obj("method","error","params",obj("error",obj("message",TASK)))+"\n";
        if(test==Test.COMPACT_TOOL||test==Test.COMPACT_ID){
            before+=event("started",obj("id","c","type","contextCompaction"));
            if(test==Test.COMPACT_ID)before+=event("completed",obj("id","other","type","contextCompaction"));
        }
        var args=obj("path","main.cpp");
        var item=obj("id","f","type",test==Test.SHELL?"commandExecution":"dynamicToolCall",
            "tool",test==Test.UNKNOWN_TOOL?"nonexistent":"edit","arguments",args,"status","inProgress");
        var params=obj("threadId",test==Test.THREAD?"c":"a","turnId",test==Test.TURN?"d":"b",
            "tool","edit","arguments",test==Test.ARGUMENTS?obj("path","other.cpp"):args,"callId",test==Test.CALL_ID?"g":"f",
            "supportedResultFormat","structuredContent");
        if(test==Test.NAMESPACE)params.put("namespace","studio");
        var request=obj("method",test==Test.UNKNOWN_REQUEST?"execCommandApproval":"item/tool/call","params",params,"id",0);
        before+=event("started",item)+request+"\n";
        var followAck=obj("id",test==Test.STEER_ID?5:4,"result",obj("turnId",test==Test.STEER_TURN?"other":"b"))+"\n";
        before+=switch(test){
            case STEER,STEER_ID,STEER_TURN,STEER_EARLY -> followAck;
            case STEER_REPLAY -> followAck+followAck;
            case STEER_ERROR -> obj("id",4,"error",obj("code",-32600,"message",TASK))+"\n";
            default -> ""; // No acknowledgement for STEER_MISSING or STEER_UNSENT.
        };
        if(test==Test.REPLAY)before+=request+"\n";
        boolean ok=test!=Test.DECLINED;
        before+=event("completed",item.put("success",ok).put("status",ok?"completed":"failed"));
        var items=new JSONArray();
        if(test==Test.PARTIAL_THEN_FINAL){
            var partial=obj("type","agentMessage","text","unfinished","id","p","phase","partial_answer");
            before+=event("started",partial)+event("completed",partial);
            items.put(partial);
        }
        var msg=obj("type","agentMessage","text","done","id","z","phase","final_answer");
        if(test==Test.PARTIAL||test==Test.PARTIAL_STARTED)msg.put("phase","partial_answer");
        if(test==Test.COMMENTARY)msg.put("phase","commentary");
        if(test==Test.LEGACY_ANSWER)msg.remove("phase");
        before+=event("started",msg);
        if(test==Test.PARTIAL_STARTED)msg.remove("phase");
        before+=event("completed",msg);
        if(test==Test.PARTIAL_SUMMARY)msg.put("phase","partial_answer");
        var result=obj("id","b","status",test==Test.FAILED?"failed":"completed","items",items.put(msg));
        return before+
            obj("method","turn/completed","params",obj("threadId","a","turn",result))+(test==Test.TRUNCATED?"":"\n");
    }
    private void run()throws Exception{
        var from=new ByteArrayInputStream(script().getBytes(UTF_8));
        var rpc=driver=new CodexStdio(from,sent,()->stops++,this::consume);
        check(driver.reserveSteer()==0);
        boolean ok=switch(test){
            case SUCCESS,DECLINED,EARLY_START,EARLY_THREAD,PARTIAL_THEN_FINAL,LEGACY_ANSWER,STEER -> true;
            default -> false;
        };
        try(rpc){
            String answer=driver.run(this,MODEL,"fixture",TASK,List.of(PNG,PNG));
            check(ok&&answer.equals("done"));
            if(test==Test.EARLY_START)check(driver.tokens==42);
        }catch(CodexStdio.Changed changed){
            check(test==Test.CHANGED||test==Test.MENU||test==Test.AFTER_ACTION);
        }catch(InterruptedIOException cancelled){check(test==Test.CANCEL);}
        catch(CodexStdio.Failure fail){
            String expected=switch(test){
                case BAD_JSON -> "INIT_JSON";
                case BAD_PLATFORM -> "INIT_PLATFORM";
                case EPHEMERAL,ISOLATION,ROOTS -> "THREAD_ISOLATION";
                case VERSION -> "THREAD_VERSION";
                case PROVIDER -> "THREAD_PROVIDER";
                case NETWORK -> "THREAD_SANDBOX";
                case APPROVAL -> "THREAD_APPROVAL";
                case ACK -> "THREAD_ACK";
                case STALE_THREAD -> "THREAD_ID";
                case THREAD_RPC -> "THREAD_RPC";
                case TURN_PARAMS -> "TURN_PARAMS";
                case EFFORT -> "TURN_EFFORT";
                case MISMATCH_START -> "TURN_ID";
                case DOUBLE_START -> "STREAM_ID";
                case SERVER -> "STREAM_SERVER";
                case STEER_ID,STEER_TURN,STEER_REPLAY,STEER_EARLY -> "STREAM_ACK";
                case STEER_ERROR -> "STREAM_RPC";
                case STEER_MISSING,STEER_UNSENT -> "RESULT_ACK";
                case COMPACT_TOOL,UNKNOWN_TOOL -> "STREAM_MENU";
                case COMPACT_ID,SHELL -> "STREAM_ITEM";
                case HOOK -> "STREAM_ISOLATION";
                case TRUNCATED -> "STREAM_EOF";
                case UNKNOWN_REQUEST -> "TOOL_REQUEST";
                case THREAD,TURN -> "TOOL_ID";
                case CALL_ID,NAMESPACE,ARGUMENTS -> "TOOL_ARGUMENTS";
                case MISSING_PROOF -> "TOOL_PROOF";
                case REPLAY -> "TOOL_REPLAY";
                case REMOTE_IMAGE -> "TOOL_IMAGE";
                case FAILED,PARTIAL,COMMENTARY,PARTIAL_STARTED -> "RESULT_INCOMPLETE";
                case PARTIAL_SUMMARY -> "RESULT_MESSAGE";
                default -> throw new AssertionError(test+" "+fail.code);
            };
            check(expected.equals(fail.code)&&expected.equals(fail.getMessage())&&fail.getCause()==null);
        }
        check(stops==1&&driver.reserveSteer()==0);
        if(test==Test.STEER){
            try{driver.steer(4,FOLLOW_UP,List.of(PNG));throw new AssertionError("steer after close");}
            catch(InterruptedIOException closed){}
        }
        int expected=switch(test){
            case REPLAY,AFTER_ACTION,REMOTE_IMAGE,TRUNCATED,FAILED,PARTIAL,COMMENTARY,PARTIAL_STARTED,PARTIAL_SUMMARY -> 1;
            case STEER_ID,STEER_TURN,STEER_REPLAY,STEER_MISSING,STEER_EARLY,STEER_UNSENT,STEER_ERROR -> 1;
            default -> ok?1:0;
        };
        check(actions==expected);
        var wire=sent.toString(UTF_8);
        if(EnumSet.of(Test.ISOLATION,Test.VERSION,Test.PROVIDER,Test.ROOTS,Test.NETWORK,Test.APPROVAL,
                Test.EPHEMERAL,Test.ACK,Test.STALE_THREAD,Test.THREAD_RPC,Test.BAD_JSON,Test.BAD_PLATFORM)
                .contains(test))check(!wire.contains(TASK)&&!wire.contains("base64"));
        var frames=wire.lines().toList();
        if(actions==0||test==Test.AFTER_ACTION||test==Test.REMOTE_IMAGE)check(frames.size()<=4);
        if(ok){
            check(frames.size()==(test==Test.STEER?6:5));
            var input=new JSONObject(frames.get(3)).getJSONObject("params").getJSONArray("input");
            check(input.length()==3&&PNG.equals(input.getJSONObject(2).getString("url")));
            if(test==Test.STEER){
                var settings=new JSONObject(frames.get(2)).getJSONObject("params");
                check(settings.getBoolean("isolatedDynamicTools")&&
                    Boolean.FALSE.equals(settings.getJSONObject("config").get("features.instant_interrupt")));
                var steer=new JSONObject(frames.get(4));
                check(steer.getInt("id")==4&&"turn/steer".equals(steer.getString("method")));
                var params=steer.getJSONObject("params");
                check("a".equals(params.getString("threadId"))&&"b".equals(params.getString("expectedTurnId")));
                var items=params.getJSONArray("input");
                check(items.length()==2&&"text".equals(items.getJSONObject(0).getString("type"))&&
                    FOLLOW_UP.equals(items.getJSONObject(0).getString("text"))&&
                    items.getJSONObject(0).getJSONArray("text_elements").length()==0&&
                    "image".equals(items.getJSONObject(1).getString("type"))&&PNG.equals(items.getJSONObject(1).getString("url")));
            }
            var receipt=new JSONObject(frames.get(frames.size()-1));
            check(receipt.getInt("id")==0);
            var answer=receipt.getJSONObject("result");
            var parts=answer.getJSONArray("contentItems");
            check(answer.getBoolean("success")==(test!=Test.DECLINED));
            if(test==Test.DECLINED)check(parts.length()==1&&parts.toString().contains("denied"));
            else check(parts.length()==2&&PNG.equals(parts.getJSONObject(1).getString("imageUrl")));
        }
    }
    // Match app-server 0.180.0 ServerRequest and ServerRequestResolvedNotification.
    // The synthetic provider never grants execution. Only Studio can authorize a real action.
    private void approvals(boolean replay)throws Exception{
        class ApprovalBridge implements CodexStdio.Native{
            int reviews;
            final List<String> marks=new ArrayList<>();
            public void consume(String id,String name,JSONObject args){throw new AssertionError();}
            public String cwd(){return "/qa";}
            public String previous(){return null;}
            public boolean remember(){return false;}
            int prepared;
            public boolean prepare(String key,String name,JSONObject args){
                check(key.equals("mcp-1")&&name.equals("edit")&&args.length()==1&&"main.cpp".equals(args.opt("path")));
                return ++prepared==1;
            }
            public void started(String thread){check(thread.equals("a"));}
            public boolean approve(String summary,Set<String> paths){return ++reviews==1;}
            public void sync(){}
            public void mark(String event){marks.add(event);}
            public void nativeWork(String id,boolean start,boolean ok){throw new AssertionError();}
            public void mcpEvent(JSONObject action,String turn,boolean start){check(turn.equals("b"));}
        }
        var bridge=new ApprovalBridge();
        var roots=new JSONArray().put(bridge.cwd());
        var env=obj("cwd",bridge.cwd(),"runtimeWorkspaceRoots",roots);
        var thread=obj("id","a","model",MODEL.id(),"modelProvider","studio","ephemeral",true,
            "cwd",bridge.cwd(),"environments",new JSONArray().put(env),"cliVersion","0.180.0");
        var settings=obj("thread",thread,"model",MODEL.id(),"modelProvider","studio",
            "cwd",bridge.cwd(),"runtimeWorkspaceRoots",roots,"approvalPolicy","on-request","approvalsReviewer","user",
            "sandbox",obj("type","workspaceWrite","networkAccess",false));
        var turn=obj("id","b","status","inProgress");
        String input=obj("id",1,"result",obj("platformOs","android"))+"\n"+
            obj("id",2,"result",settings)+"\n"+obj("id",3,"result",obj("turn",turn))+"\n"+
            obj("method","turn/started","params",obj("threadId","a","turn",turn))+"\n";
        var ids=List.of(7,"7","other","noTurn","url","fields","missingProps","wrongProps","wrongRequired","wrongMessage",
            "missing","wrongName","wrongArgs","parallel","sensitive","requiresInput","forced","exact","repeat");
        var item=obj("type","mcpToolCall","id","mcp-1","server","vf","tool","edit","arguments",obj("path","main.cpp"));
        var other=new JSONObject(item.toString()).put("id","mcp-2");
        for(Object request:ids){
            var schema=obj("type","object","properties","fields".equals(request)?obj("unsafe",obj("type","string")):obj());
            var params=obj("threadId","a","turnId","noTurn".equals(request)?JSONObject.NULL:"b",
                "serverName","other".equals(request)?"not-vf":"vf","mode","url".equals(request)?"url":"form",
                "requestedSchema",schema,"message","Run tool workspace");
            if("wrongName".equals(request))input+=event("started",item);
            if("parallel".equals(request))input+=event("started",other);
            if(ids.indexOf(request)>=ids.indexOf("missing")){
                var meta=obj("codex_approval_kind","mcp_tool_call","tool_name","wrongName".equals(request)?"write":"edit",
                    "tool_params",obj("path","wrongArgs".equals(request)?"other.cpp":"main.cpp"));
                if("sensitive".equals(request))meta.put("codex_sensitive_action",true);
                if("requiresInput".equals(request))meta.put("codex_requires_user_input",true);
                if("forced".equals(request))meta.put("codex_strict_auto_review",true);
                params.put("_meta",meta);
            }
            if("missingProps".equals(request))schema.remove("properties");
            if("wrongProps".equals(request))schema.put("properties",new JSONArray());
            if("wrongRequired".equals(request))schema.put("required",obj());
            if("wrongMessage".equals(request))params.put("message",obj());
            input+=obj("id",request,"method","mcpServer/elicitation/request","params",params)+"\n"+
                obj("method","serverRequest/resolved","params",obj("threadId","a","requestId",request))+"\n";
            if("parallel".equals(request))input+=event("completed",other);
        }
        input+=event("completed",item);
        if(replay)input+=obj("id","7","method","mcpServer/elicitation/request","params",obj())+"\n";
        var msg=obj("type","agentMessage","text","done","id","z","phase","final_answer");
        input+=event("started",msg)+event("completed",msg)+obj("method","turn/completed","params",obj("threadId","a",
            "turn",obj("id","b","status","completed","items",new JSONArray().put(msg))))+"\n";
        try(var cli=new CodexStdio(new ByteArrayInputStream(input.getBytes(UTF_8)),sent,()->stops++,bridge)){
            String result=cli.run(this,MODEL,"fixture",TASK,List.of());
            check(!replay&&result.equals("done")&&bridge.marks.contains("turnDone"));
        }catch(CodexStdio.Failure rejected){check(replay&&rejected.code.equals("TOOL_REPLAY"));}
        check(bridge.prepared==1&&bridge.reviews==5&&stops==1&&actions==0&&bridge.marks.subList(0,6).equals(List.of(
            "requestNumber","acceptedNumber","resolvedNumber","requestString","declinedString","resolvedString")));
        var out=sent.toString(UTF_8).lines().toList();
        check(out.size()==4+ids.size());
        check(!new JSONObject(out.get(2)).getJSONObject("params").has("config"));
        for(int i=0;i<ids.size();i++){
            var reply=new JSONObject(out.get(i+4));
            check(ids.get(i).equals(reply.get("id"))&&reply.getJSONObject("result").getString("action").equals(i==0||ids.get(i).equals("exact")?"accept":"decline"));
        }
    }
    public static void main(String[] args)throws Exception{
        if(args.length==1&&args[0].equals("--wire")){
            // The synthetic loopback server must exercise the Android decoder,
            // including the first-request prohibition on compaction.
            var in=new BufferedReader(new InputStreamReader(System.in,UTF_8));
            for(String line;(line=in.readLine())!=null;){
                String raw=line.substring(1);
                System.out.println(CodexWire.standard("CHATGPT",ApiReply.strict(raw),raw,line.startsWith("+")));
            }
            return;
        }
        var verifier=new CodexRpcChecks(Test.SUCCESS);
        for(var word:List.of("测试","继续测试","请测试一下当前程序"))verifier.check(new TaskRequest(word).testDraft());
        for(var word:List.of("不要运行","不测试","测试之前不要运行","继续测试？","说明如何测试","放大点","只读","test.cpp","继续测试，不要运行"))
            verifier.check(!new TaskRequest(word).testDraft());
        System.out.println("PASS explicit test intent negatives");
        for(boolean replay:new boolean[]{false,true})new CodexRpcChecks(Test.SUCCESS).approvals(replay);
        System.out.println("PASS native approval identity, exact item matching, forced review, typed replies, rejection and replay");
        for(var test:Test.values())new CodexRpcChecks(test).run();
        System.out.println("PASS "+Test.values().length+" offline pipe cases (synthetic Android RPC frames)");
    }
}
