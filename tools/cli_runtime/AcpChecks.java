package dev.vklab.lab;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static dev.vklab.lab.Protocol.obj;

/** JVM-only duplex ACP fixtures. No CLI, model, Android service, account, or HTTP server. */
public final class AcpChecks {
    private static int checks;
    private static final String CWD="/data/tasks/base";
    private static final List<String> ROOTS=List.of("/data/tasks/a","/data/tasks/b");
    private static final JSONArray NONE=new JSONArray();
    private static final JSONObject CAPS=obj("loadSession",true,"sessionCapabilities",
        obj("resume",obj(),"additionalDirectories",obj(),"close",obj()),
        "promptCapabilities",obj("image",true),"mcpCapabilities",obj("http",true));

    private static synchronized void check(boolean ok){
        if(!ok)throw new AssertionError();
        checks++;
    }
    interface Probe {void run()throws Exception;}
    private static void fail(Probe probe,String message)throws Exception{
        try{probe.run();throw new AssertionError("Accepted "+message);}
        catch(IOException e){
            check(message.equals(e.getMessage()));
            if(message.equals("ACP_MODEL_CHANGED"))check(e instanceof AcpClient.ModelChanged);
        }
    }
    private static JSONArray config(String current){
        return new JSONArray().put(obj("id","choice","category","model","type","select","currentValue",current,
            "options",new JSONArray().put(obj("group","g","name","group","options",
                new JSONArray().put(obj("value","a","name","A")).put(obj("value","b","name","B"))))));
    }
    private static JSONObject session(String model){
        return obj("sessionId","one","configOptions",config(model));
    }
    private static JSONArray mcp(int port,String ticket){
        return new JSONArray().put(obj("name","vf","type","http","url","http://127.0.0.1:"+port+"/mcp",
            "headers",new JSONArray().put(obj("name","Authorization","value","Bearer "+ticket))));
    }

    // An actual pipe keeps the response reader active during idle, selection and
    // cancellation races. The scripted side replies only to a request it observed.
    private static final class Peer implements AutoCloseable {
        final PipedInputStream fromAgent=new PipedInputStream(65536);
        final PipedOutputStream send=new PipedOutputStream(fromAgent);
        final CountDownLatch ended=new CountDownLatch(1);
        final List<JSONObject> sent=new CopyOnWriteArrayList<>();
        final AcpClient client;
        JSONObject caps=CAPS;
        JSONObject initial=session("a");
        JSONObject ack=obj("configOptions",config("b"));
        JSONObject finish=obj("stopReason","end_turn");
        Integer error;
        boolean staleId,missingClose;
        Probe beforeReply;
        String raw;
        volatile Thread cancellationThread;
        CountDownLatch blockCancellation;
        Peer()throws IOException{
            client=new AcpClient(fromAgent,new ByteArrayOutputStream(){
                @Override public void flush()throws IOException{
                    String line=toString(UTF_8);
                    reset();
                    try{accept(ApiReply.strict(line));}
                    catch(Exception e){throw new AssertionError(e);}
                }
            },ended::countDown);
        }
        void frame(JSONObject value)throws IOException{
            send.write((value.toString()+"\n").getBytes(UTF_8));
            send.flush();
        }
        void event(String id,JSONObject update)throws IOException{
            frame(obj("jsonrpc","2.0","method","session/update","params",obj("sessionId",id,"update",update)));
        }
        void delta(String text)throws IOException{
            event("one",obj("sessionUpdate","agent_message_chunk","content",obj("type","text","text",text)));
        }
        void model(String current)throws IOException{
            event("one",obj("sessionUpdate","config_option_update","configOptions",config(current)));
        }
        void accept(JSONObject in)throws Exception{
            sent.add(in);
            if("session/cancel".equals(in.opt("method"))){
                cancellationThread=Thread.currentThread();
                if(blockCancellation!=null)blockCancellation.await(3,TimeUnit.SECONDS);
            }
            if(!in.has("method")||!in.has("id"))return;
            if(raw!=null){send.write(raw.getBytes(UTF_8));send.flush();return;}
            Object id=staleId?"1":in.get("id");
            String method=in.getString("method");
            if(error!=null||missingClose&&"session/close".equals(method)){
                frame(obj("jsonrpc","2.0","id",id,"error",obj("code",error==null?-32002:error,"message","sensitive")));
                return;
            }
            JSONObject value=switch(method){
                case "initialize" -> obj("agentCapabilities",caps,"protocolVersion",1);
                case "session/options","session/new","session/load","session/resume" -> initial;
                case "session/set_config_option","session/set_model" -> ack;
                case "session/close" -> obj();
                case "session/prompt" -> finish;
                default -> throw new AssertionError(method);
            };
            if(beforeReply!=null)beforeReply.run();
            if(value!=null)frame(obj("jsonrpc","2.0","id",id,"result",value));
        }
        JSONObject params(int index,String method)throws Exception{
            check(sent.get(index).getString("method").equals(method));
            return sent.get(index).getJSONObject("params");
        }
        AcpClient.Session start()throws IOException{
            client.initialize();
            return client.open(CWD,List.of(),NONE,null);
        }
        void stopped()throws Exception{
            check(ended.await(2,TimeUnit.SECONDS)&&!client.active());
        }
        public void close()throws IOException{
            client.close();
            send.close();
            fromAgent.close();
        }
    }

    private static void core()throws Exception{
        try(var p=new Peer()){
            var c=p.client;
            c.initialize();
            check(p.params(0,"initialize").getJSONObject("clientCapabilities").length()==0);
            check(c.supportsImages()&&!c.supportsOptions());
            fail(()->c.options(CWD,ROOTS,null),"ACP_OPTIONS_UNSUPPORTED");
            var s=c.open(CWD,ROOTS,mcp(8100,"first"),null);
            check(s.models().equals(List.of("a","b"))&&s.model().equals("a")&&s.sessionId().equals("one"));
            var create=p.params(1,"session/new");
            check(create.getJSONArray("additionalDirectories").length()==2&&!create.has("configOptions"));
            check(c.select("a")==s);
            fail(()->c.select("absent"),"ACP_MODEL_UNAVAILABLE");
            p.beforeReply=()->p.model("b");
            var chosen=c.select("b");
            check(chosen.model().equals("b")&&c.model().equals("b"));
            check("choice".equals(p.params(2,"session/set_config_option").getString("configId")));
            p.beforeReply=()->{
                check(c.active());
                p.event("one",obj("sessionUpdate","agent_thought_chunk","content",obj("type","text","text","private")));
                p.delta("text\n");
                p.model("b");
                p.delta("测试");
            };
            var chunks=new ArrayList<String>();
            String result=c.prompt("question",List.of("data:image/png;base64,AQ=="),chunks::add);
            check(result.equals("text\n测试")&&chunks.equals(List.of("text\n","测试"))&&!c.active());
            var prompt=p.params(3,"session/prompt").getJSONArray("prompt");
            check(prompt.length()==2&&prompt.getJSONObject(1).getString("data").equals("AQ=="));
            check(c.prompt("second",x->{}).equals(result));
            p.beforeReply=null;
            p.initial=obj("configOptions",config("b"));
            fail(()->c.open("/other",ROOTS,NONE,chosen),"ACP_SESSION");
            var again=c.open(CWD,ROOTS,mcp(8111,"second"),chosen);
            check(again.equals(chosen));
            check(p.params(5,"session/close").getString("sessionId").equals("one"));
            var resumed=p.params(6,"session/resume");
            check(resumed.getString("cwd").equals(CWD)&&resumed.getString("sessionId").equals("one"));
            check(Protocol.same(resumed.getJSONArray("mcpServers"),mcp(8111,"second")));
            check(Protocol.same(resumed.getJSONArray("additionalDirectories"),new JSONArray(ROOTS)));
            p.missingClose=true;
            c.open(CWD,List.of(),NONE,again);
            check(p.params(8,"session/resume").getJSONArray("additionalDirectories").length()==0);
        }
    }

    private static void boundaries()throws Exception{
        try(var p=new Peer()){
            var c=p.client;
            p.caps=obj("sessionCapabilities",obj("additionalDirectories",true));
            c.initialize();
            fail(()->c.open(CWD,ROOTS,NONE,null),"ACP_ROOTS_UNSUPPORTED");
            fail(()->c.open(CWD,List.of(),mcp(8190,"mock"),null),"ACP_HTTP_UNSUPPORTED");
            fail(()->c.open("/data/../app",List.of(),NONE,null),"ACP_ROOT");
            p.initial=session("a");
            p.initial.getJSONArray("configOptions").getJSONObject(0).remove("currentValue");
            var unknown=c.open(CWD,List.of(),NONE,null);
            check(!p.params(1,"session/new").has("additionalDirectories")&&unknown.model().isEmpty());
            fail(()->c.open(CWD,List.of(),NONE,unknown),"ACP_RESTORE_UNSUPPORTED");
            fail(()->c.prompt("image",List.of("data:image/png;base64,AQ=="),s->{}),"ACP_IMAGES_UNSUPPORTED");
            p.beforeReply=()->p.delta("ok");
            check(c.prompt("plain",x->{}).equals("ok"));
        }
        try(var p=new Peer()){
            p.caps=obj("loadSession",true,"sessionCapabilities",obj("additionalDirectories",obj(),"options",obj()));
            var c=p.client;
            c.initialize();
            check(c.supportsOptions()&&c.options(CWD,ROOTS,null).models().size()==2);
            check(!p.params(1,"session/options").has("mcpServers"));
            var state=new AcpClient.Session("one",CWD,"a",List.of("a","b"));
            p.beforeReply=()->p.delta("old reply");
            var current=c.open(CWD,ROOTS,NONE,state);
            check(current.equals(state));
            var restored=p.params(2,"session/load");
            check(restored.getString("cwd").equals(CWD)&&Protocol.same(restored.getJSONArray("additionalDirectories"),new JSONArray(ROOTS)));
            p.beforeReply=()->p.delta("fresh");
            check(c.prompt("new",text->{}).equals("fresh"));
        }
        try(var p=new Peer()){
            p.client.initialize();
            var remote=new JSONArray().put(obj("type","http","name","vf","url","http://127.0.0.1:8000@outside.example:4000/"));
            fail(()->p.client.open(CWD,List.of(),remote,null),"ACP_MCP");
            fail(()->p.client.open(CWD,List.of("relative"),NONE,null),"ACP_ROOT");
            p.error=-32000;
            try{p.client.open(CWD,List.of(),NONE,null);throw new AssertionError();}
            catch(AcpClient.RpcError e){check(e.code==-32000&&!e.auth&&!e.getMessage().contains("sensitive"));}
        }
    }

    private static void policy()throws Exception{
        try(var p=new Peer()){
            p.client.initialize();
            p.beforeReply=()->{
                p.event("one",obj("sessionUpdate","available_commands_update"));
                p.event("one",obj("sessionUpdate","session_info_update"));
                p.event("one",obj("sessionUpdate","current_mode_update","currentModeId","default"));
                p.event("one",obj("sessionUpdate","usage_update","used",0));
                p.model("a");
            };
            check("a".equals(p.client.open(CWD,List.of(),NONE,null).model()));
        }
        try(var p=new Peer()){
            p.client.initialize();
            p.beforeReply=()->p.event("wrong",obj("sessionUpdate","available_commands_update"));
            fail(()->p.client.open(CWD,List.of(),NONE,null),"ACP_SESSION");
        }
        try(var p=new Peer()){
            p.client.initialize();
            p.beforeReply=()->p.delta("premature");
            fail(()->p.client.open(CWD,List.of(),NONE,null),"ACP_SESSION");
        }
        try(var p=new Peer()){
            p.client.initialize();
            p.beforeReply=()->p.model("b");
            check("a".equals(p.client.open(CWD,List.of(),NONE,null).model()));
        }
        try(var p=new Peer()){
            p.start();
            p.beforeReply=()->{
                p.frame(obj("jsonrpc","2.0","id","req","method","session/request_permission","params",
                    obj("sessionId","one","toolCall",obj("toolCallId","t","title","vf","name","vf"),
                    "options",new JSONArray().put(obj("kind","allow_once","optionId","allow")))));
                p.frame(obj("jsonrpc","2.0","id",7,"method","fs/read_text_file","params",obj()));
                p.frame(obj("jsonrpc","2.0","id",8,"method","terminal/create","params",obj()));
                p.delta("safe");
            };
            check(p.client.prompt("permissions",x->{}).equals("safe"));
            check(p.sent.size()==6);
            var reply=p.sent.get(3);
            check("req".equals(reply.getString("id"))&&reply.getJSONObject("result").getJSONObject("outcome")
                .getString("outcome").equals("cancelled"));
            for(int i=4;i<6;i++)check(p.sent.get(i).getJSONObject("error").getInt("code")==-32601);
        }
        try(var p=new Peer()){
            p.start();
            p.beforeReply=()->{p.delta("cancel");p.delta("late");};
            var seen=new ArrayList<String>();
            fail(()->p.client.prompt("stop",s->{seen.add(s);p.client.cancel();}),"ACP_CANCELLED");
            p.stopped();
            check(seen.equals(List.of("cancel")));
            check("one".equals(p.params(3,"session/cancel").getString("sessionId")));
        }
    }

    private static void teardown()throws Exception{
        try(var p=new Peer()){
            p.start();
            var active=new CountDownLatch(1);
            p.beforeReply=active::countDown;
            p.finish=null;
            p.blockCancellation=new CountDownLatch(1);
            var worker=new FutureTask<Void>(()->{
                fail(()->p.client.prompt("never completes",s->{}),"ACP_CLOSED");
                return null;
            });
            new Thread(worker,"synthetic task").start();
            try{
                check(active.await(2,TimeUnit.SECONDS)&&p.client.active());
                p.client.close();
                check(!p.client.active());
                worker.get(2,TimeUnit.SECONDS);
                p.stopped();
                check(p.cancellationThread!=null&&p.cancellationThread!=Thread.currentThread());
            }finally{p.blockCancellation.countDown();}
        }
    }

    private static void downgrade()throws Exception{
        try(var p=new Peer()){
            p.start();
            p.beforeReply=()->{p.model("b");p.delta("unexpected");};
            fail(()->p.client.prompt("never accept",s->{throw new AssertionError();}),"ACP_MODEL_CHANGED");
            p.stopped();
            p.params(3,"session/cancel");
        }
        try(var p=new Peer()){
            p.start();p.client.select("a");
            p.model("b");
            p.stopped();
            check(p.client.failure() instanceof AcpClient.ModelChanged&&p.client.modelChanged());
            fail(()->p.client.prompt("never send",s->{}),"ACP_MODEL_CHANGED");
            check(p.sent.size()==2);
        }
        try(var p=new Peer()){
            p.caps=obj("loadSession",true);
            p.client.initialize();
            var previous=new AcpClient.Session("one",CWD,"a",List.of("a","b"));
            p.beforeReply=()->p.model("b");
            fail(()->p.client.open(CWD,List.of(),NONE,previous),"ACP_MODEL_CHANGED");
            check(p.client.modelChanged());
        }
        try(var p=new Peer()){
            var previous=p.start();
            p.initial=obj("configOptions",new JSONArray());
            check("a".equals(p.client.open(CWD,List.of(),NONE,previous).model()));
        }
        try(var p=new Peer()){
            p.initial=obj("sessionId","one","configOptions",new JSONArray());
            var previous=p.start();
            p.initial=obj();
            check(p.client.open(CWD,List.of(),NONE,previous).model().isEmpty());
        }
        try(var p=new Peer()){
            p.initial=session("a");
            p.initial.getJSONArray("configOptions").put(obj("id","thought_level","currentValue","high"));
            var state=p.start();
            p.initial=session("a");
            check("a".equals(p.client.open(CWD,List.of(),NONE,state).model()));
        }
        try(var p=new Peer()){
            p.start();
            p.beforeReply=()->p.event("one",obj("sessionUpdate","config_option_update","configOptions",new JSONArray()));
            p.client.prompt("partial",s->{});
            check(p.client.model().equals("a")&&!p.client.modelChanged());
            p.beforeReply=()->p.model("b");
            fail(()->p.client.prompt("changed",s->{}),"ACP_MODEL_CHANGED");
        }
        try(var p=new Peer()){
            p.start();
            p.ack=session("a");
            fail(()->p.client.select("b"),"ACP_MODEL_CHANGED");
        }
        try(var p=new Peer()){
            var s=p.start();
            p.initial=session("b");
            fail(()->p.client.open(CWD,ROOTS,NONE,s),"ACP_MODEL_CHANGED");
        }
        try(var p=new Peer()){
            p.initial=obj("sessionId","one","models",obj("currentModelId","a","availableModels",
                new JSONArray().put(obj("modelId","a")).put(obj("modelId","b"))));
            check(p.start().models().equals(List.of("a","b")));
            p.ack=obj();
            fail(()->p.client.select("b"),"ACP_MODEL_CHANGED");
            check(p.params(2,"session/set_model").getString("modelId").equals("b"));
        }
        try(var p=new Peer()){
            p.start();
            p.finish=obj("stopReason","end_turn","modelId","fallback");
            fail(()->p.client.prompt("fallback",s->{}),"ACP_MODEL_CHANGED");
        }
    }
    private static void wire()throws Exception{
        try(var p=new Peer()){
            p.raw="{\"id\":1,\"id\":2,\"jsonrpc\":\"2.0\",\"result\":{}}\n";
            fail(p.client::initialize,"ACP_JSON");
        }
        try(var p=new Peer()){
            p.staleId=true;
            fail(p.client::initialize,"ACP_REPLY");
        }
        try(var p=new Peer()){
            p.start();
            p.beforeReply=()->p.event("other",obj("sessionUpdate","agent_message_chunk"));
            fail(()->p.client.prompt("stale",s->{}),"ACP_SESSION");
        }
        try(var p=new Peer()){
            p.start();
            p.finish=obj("stopReason","cancelled");
            fail(()->p.client.prompt("cut",s->{}),"ACP_INCOMPLETE");
        }
    }
    private static JSONArray choices(String key,Object current,String effort,String... names){
        var options=new JSONArray();
        for(String name:names)options.put(obj("value",name,"name",name));
        var list=new JSONArray().put(obj("id",key,"category","model","type","select",
            "currentValue",current,"options",options));
        if(effort!=null)list.put(obj("id","thought_level","currentValue",effort));
        return list;
    }
    private static JSONObject legacy(String current){
        return obj("currentModelId",current,"availableModels",new JSONArray()
            .put(obj("modelId","a")).put(obj("modelId","b")));
    }
    private static JSONObject update(JSONArray options){
        return obj("sessionUpdate","config_option_update","configOptions",options);
    }
    // The reader also consumes events while idle. Wait for a specific published snapshot
    // without sending a prompt, an options request or another session/new as a barrier.
    private static void awaitSnapshot(Peer p,String current,String... ids)throws Exception{
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);
        do{
            var session=p.client.snapshot();
            if(p.client.failure()!=null)throw p.client.failure();
            if(session!=null&&current.equals(session.model())&&session.models().size()==ids.length&&
                    new HashSet<>(session.models()).equals(Set.of(ids))){
                check(session.sessionId().equals("one")&&session.cwd().equals(CWD));
                return;
            }
            Thread.sleep(2);
        }while(System.nanoTime()<until);
        throw new AssertionError("Missing discovery snapshot");
    }
    private static void discovery()throws Exception{
        var meta=obj("modelId","ghost","configOptions",config("ghost"),"models",legacy("ghost"));
        for(Object current:new Object[]{null,JSONObject.NULL,""}){
            try(var p=new Peer()){
                var c=p.client;
                c.initialize();
                p.initial=obj("sessionId","one","_meta",meta,"configOptions",choices("choice",current,null));
                var empty=c.discover(CWD);
                check(empty.model().isEmpty()&&empty.models().isEmpty());
                var create=p.params(1,"session/new");
                check(create.getString("cwd").equals(CWD)&&create.getJSONArray("mcpServers").length()==0);
                check(!create.has("sessionId")&&!create.has("configOptions")&&!create.has("modelId"));
                var changed=new CountDownLatch(1);
                c.catalogChanged=changed::countDown;
                p.model("a");
                check(changed.await(2,TimeUnit.SECONDS));
                awaitSnapshot(p,"a","a","b");
                fail(()->c.select("ghost"),"ACP_MODEL_UNAVAILABLE");
                check(empty.model().isEmpty()&&empty.models().isEmpty()&&p.sent.size()==2);
            }
        }
        try(var p=new Peer()){
            var c=p.client;
            c.initialize();
            p.initial=obj("sessionId","one","_meta",meta);
            p.beforeReply=()->{
                p.event("one",update(new JSONArray()));
                p.event("one",update(choices("choice",null,"high","a","b")));
                p.event("one",update(choices("choice","a",null,"b","a")));
            };
            check(c.discover(CWD).model().equals("a"));
            awaitSnapshot(p,"a","a","b");
            p.event("one",update(choices("choice","a",null,"c","a")));
            awaitSnapshot(p,"a","c","a");
            check(!c.snapshot().models().contains("b"));
            // The CLI controls effort. Changing effort alone cannot switch models.
            p.event("one",update(choices("choice","a","low","c","a","d")));
            awaitSnapshot(p,"a","c","a","d");
            p.model("b");
            awaitSnapshot(p,"b","a","b");
            check(!c.modelChanged()&&p.sent.size()==2);
        }
        try(var p=new Peer()){
            var c=p.client;
            c.initialize();
            p.initial=obj("sessionId","one","configOptions",choices("choice","a","high","a","c"));
            p.beforeReply=()->p.model("a");
            c.discover(CWD);
            awaitSnapshot(p,"a","a","c");
            // The result supplies effort, the preceding event did not.
            p.event("one",update(choices("choice","a","low","a","c","d")));
            awaitSnapshot(p,"a","a","c","d");
            c.select("a");p.model("b");
            p.stopped();
            check(c.modelChanged());
        }
        try(var p=new Peer()){
            p.client.initialize();
            p.initial=obj("sessionId","one","configOptions",choices("choice","a",null),"models",legacy("a"));
            p.client.discover(CWD);
            awaitSnapshot(p,"a"); // Never borrow legacy candidates for an empty selector.
        }
        try(var p=new Peer()){
            p.client.initialize();
            p.initial=obj("sessionId","one","models",legacy("b"));
            p.beforeReply=()->p.event("one",update(choices("choice","a",null,"a","c")));
            p.client.discover(CWD);
            awaitSnapshot(p,"a","a","c");
        }
        try(var p=new Peer()){
            p.client.initialize();
            p.initial=obj("sessionId","one");
            check(p.client.discover(CWD).model().isEmpty());
            p.client.sealDiscovery();
            p.model("b");
            awaitSnapshot(p,"b","a","b");
            p.model("a");
            p.stopped();
            check(p.client.modelChanged()&&p.sent.size()==2);
        }
        for(var conflict:List.of(choices("choice","b",null),choices("choice","a","low"),choices("other","a",null))){
            try(var p=new Peer()){
                p.client.initialize();
                p.initial=obj("sessionId","one","configOptions",choices("choice","a","high","a","b"));
                p.beforeReply=()->p.event("one",update(conflict));
                check("a".equals(p.client.discover(CWD).model()));
            }
        }
        try(var p=new Peer()){
            p.client.initialize();
            p.initial=obj("sessionId","one","configOptions",config("a"),"models",legacy("b"));
            check(p.client.discover(CWD).model().equals("a"));
        }
        try(var p=new Peer()){
            p.client.initialize();
            p.initial=obj("sessionId","one");
            p.beforeReply=()->p.event("other",update(config("a")));
            fail(()->p.client.discover(CWD),"ACP_SESSION");
        }
        try(var p=new Peer()){
            p.client.initialize();
            p.initial=null;
            p.beforeReply=()->{p.model("a");p.send.close();};
            fail(()->p.client.discover(CWD),"ACP_EOF");
            check(p.client.failure() instanceof EOFException&&p.sent.size()==2);
        }
    }
    private static void priority()throws Exception{
        // A modern menu without currentValue is valid. It must not erase
        // the known binding during a prompt, or pin a default during discovery.
        try(var p=new Peer()){
            p.initial=obj("sessionId","one","models",legacy("a"));
            p.start();
            p.beforeReply=()->{p.model(null);p.model("b");};
            fail(()->p.client.prompt("changed",s->{}),"ACP_MODEL_CHANGED");
        }
        try(var p=new Peer()){
            p.initial=obj("sessionId","one","models",legacy("a"));
            p.start();
            p.beforeReply=()->p.model(null);
            p.client.prompt("partial",s->{});
            check(p.client.model().equals("a")&&!p.client.modelChanged());
        }
        try(var p=new Peer()){
            p.initial=obj("sessionId","one","models",legacy("a"));
            p.start();
            p.model(null);
            awaitSnapshot(p,"","a","b");
            p.model("b");
            awaitSnapshot(p,"b","a","b");
        }
        // Real failure shape: two independent model ID spaces, in the same frame.
        try(var p=new Peer()){
            p.client.initialize();
            p.initial=obj("sessionId","one","models",legacy("b"),"configOptions",choices("model","x",null,"x","y"));
            p.beforeReply=()->p.model("early-default");
            p.client.discover(CWD);
            awaitSnapshot(p,"x","x","y");
            fail(()->p.client.select("b"),"ACP_MODEL_UNAVAILABLE");
            p.beforeReply=null;
            p.ack=obj("models",legacy("a"),"configOptions",choices("model","y",null,"x","y"));
            check(p.client.select("y").model().equals("y"));
            var sent=p.params(2,"session/set_config_option");
            check(sent.getString("configId").equals("model")&&sent.getString("value").equals("y"));
            p.finish=obj("stopReason","end_turn","models",legacy("a"),"configOptions",p.ack.get("configOptions"));
            p.client.prompt("bound",s->{});
            check(p.client.model().equals("y")&&p.sent.size()==4);
        }
        try(var p=new Peer()){
            p.client.initialize();
            p.initial=obj("sessionId","one","models",legacy("b"));
            p.client.discover(CWD);
            p.event("one",update(choices("model","x",null,"x","y")));
            awaitSnapshot(p,"x","x","y");
            var delta=obj("id","model","type","select","currentValue","y");
            p.event("one",update(new JSONArray().put(delta)));
            awaitSnapshot(p,"y","x","y");
            p.initial=obj("configOptions",choices("model","x",null,"x","y"));
            check(p.client.open(CWD,List.of(),NONE,p.client.snapshot(),true).model().equals("x"));
            p.beforeReply=()->p.event("one",update(choices("model","y",null,"x","y")));
            fail(()->p.client.prompt("pinned",s->{}),"ACP_MODEL_CHANGED");
        }
        try(var p=new Peer()){
            p.initial=obj("sessionId","one","models",legacy("b"),"configOptions",choices("model",null,null,"x"));
            check(p.start().model().isEmpty());
            awaitSnapshot(p,"","x");
            p.client.prompt("default",s->{});
            check(p.client.model().isEmpty());
        }
        try(var p=new Peer()){
            p.start();
            p.client.prompt("first",s->{});
            p.client.followDefault();
            p.model("b");
            awaitSnapshot(p,"b","a","b");
            check(!p.client.modelChanged());
        }
        try(var p=new Peer()){
            p.start();p.client.select("a");
            p.client.followDefault();
            p.finish=obj("stopReason","end_turn","models",legacy("b"));
            fail(()->p.client.prompt("bound",s->{}),"ACP_MODEL_CHANGED");
        }
        try(var p=new Peer()){
            p.start();p.ack=session("b").put("sessionId","other");
            fail(()->p.client.select("b"),"ACP_SESSION");
        }
        for(var wrong:List.of(obj("models",legacy("b"),"configOptions",config("a")),
            obj("models",legacy("b")),obj("configOptions",choices("choice","b",null,"a")))){
            try(var p=new Peer()){
                p.start();p.ack=wrong;
                fail(()->p.client.select("b"),"ACP_MODEL_CHANGED");
                check(p.sent.size()==3&&!p.client.model().equals("b"));
            }
        }
        try(var p=new Peer()){
            p.start();p.client.select("b");
            p.event("one",update(choices("choice","b",null)));
            p.stopped();
            check(p.client.modelChanged()&&p.sent.size()==3);
        }
    }
    private static void selection()throws Exception{
        for(boolean omitSelector:new boolean[]{false,true})try(var p=new Peer()){
            p.start();
            var c=p.client;
            var selector=c.selector();
            p.initial=omitSelector?obj("sessionId","one"):session("a");
            if(!omitSelector)p.initial.getJSONArray("configOptions").getJSONObject(0).remove("options");
            c.open(CWD,List.of(),new JSONArray(),null,true);
            check(c.select("b",selector).model().equals("b"));
            check(p.params(p.sent.size()-1,"session/set_config_option").getString("configId").equals("choice"));
        }
        for(boolean old:List.of(false,true)){
            try(var p=new Peer()){
                if(old)p.initial=obj("sessionId","one","models",legacy("a"));
                p.start();
                p.ack=obj();
                p.beforeReply=()->p.model("b");
                var chosen=p.client.select("b");
                check(chosen.model().equals("b")&&p.client.snapshot().equals(chosen));
                var params=p.params(2,old?"session/set_model":"session/set_config_option");
                check(params.getString("sessionId").equals("one")&&params.getString(old?"modelId":"value").equals("b"));
                p.beforeReply=null;
                fail(()->p.client.select("a"),"ACP_MODEL_CHANGED");
                check(p.sent.size()==4);
            }
        }
        try(var p=new Peer()){
            p.start();
            p.ack=obj("_meta",obj("configOptions",config("b"),"modelId","b"));
            fail(()->p.client.select("b"),"ACP_MODEL_CHANGED");
        }
        try(var p=new Peer()){
            p.start();
            p.ack=obj();
            p.beforeReply=()->p.model("a");
            fail(()->p.client.select("b"),"ACP_MODEL_CHANGED");
        }
        try(var p=new Peer()){
            p.start();
            p.ack=session("a");
            p.beforeReply=()->p.model("b");
            fail(()->p.client.select("b"),"ACP_MODEL_CHANGED");
        }
        try(var p=new Peer()){
            p.start();
            p.ack=obj();
            p.beforeReply=()->p.event("other",update(config("b")));
            fail(()->p.client.select("b"),"ACP_SESSION");
        }
        // Both frames in one pipe write. The same update arriving after {} is too late.
        var notification=obj("jsonrpc","2.0","method","session/update","params",
            obj("sessionId","one","update",update(config("b"))))+"\n";
        try(var p=new Peer()){
            p.start();
            p.raw=obj("jsonrpc","2.0","id",3,"result",obj())+"\n"+notification;
            fail(()->p.client.select("b"),"ACP_MODEL_CHANGED");
            check(p.sent.size()==3);
        }
        for(int code:List.of(-32601,-32602)){
            try(var p=new Peer()){
                p.start();
                p.raw=notification+obj("jsonrpc","2.0","id",3,"error",obj("code",code,"message","sensitive"))+"\n";
                try{p.client.select("b");throw new AssertionError("selection accepted despite RPC error");}
                catch(AcpClient.RpcError e){check(e.code==code&&!e.getMessage().contains("sensitive"));}
                check(!p.client.model().equals("b")&&p.sent.size()==3);
            }
        }
        try(var p=new Peer()){
            p.start();
            p.ack=null;
            p.beforeReply=()->{p.model("b");p.send.close();};
            fail(()->p.client.select("b"),"ACP_EOF");
            check(!p.client.model().equals("b")&&p.sent.size()==3);
        }
    }
    public static void main(String[] args)throws Exception{
        var checksRun=new FutureTask<Void>(()->{
            core();boundaries();policy();teardown();downgrade();wire();discovery();priority();selection();
            System.out.println("ACP v1 synthetic duplex checks: "+checks+" passed");
            return null;
        });
        Thread worker=new Thread(checksRun,"ACP checks");
        worker.setDaemon(true);
        worker.start();
        checksRun.get(20,TimeUnit.SECONDS);
    }
}
