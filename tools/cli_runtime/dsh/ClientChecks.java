package dev.vklab.lab;

import java.io.*;
import java.net.*;
import java.util.concurrent.*;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;

/** Local paired-socket fixture for the SDK JSON-RPC 0.4.0-rc.2 stream. No credentials or devices. */
public final class ClientChecks implements DshClient.Events,AutoCloseable {
    static final String MODEL="deepseek-v4-pro", PROVIDER="deepseek-official", NAME="mcp__vf__proof",
        ARGS="{\"value\":7}", PROMPT="/not-a-command";
    static int cases;
    static void check(boolean ok){if(!ok)throw new AssertionError("case "+(cases+1));}
    final Socket local,peer;
    final BufferedReader in;
    final PrintWriter out;
    final DshClient client;
    final FutureTask<String> run;
    final CountDownLatch announced=new CountDownLatch(1);
    int seq,serial,calls,results,failures;
    boolean error;

    ClientChecks()throws Exception{
        try(var listen=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))){
            local=new Socket("127.0.0.1",listen.getLocalPort());
            peer=listen.accept();
        }
        peer.setSoTimeout(3000);
        in=new BufferedReader(new InputStreamReader(peer.getInputStream(),UTF_8));
        out=new PrintWriter(peer.getOutputStream(),true,UTF_8);
        client=new DshClient(local,"s",MODEL,"high",1024,this);
        check(peer.getInputStream().available()==0);
        run=new FutureTask<>(()->client.run(PROMPT));
        new Thread(run).start();
        var init=request("initialize");
        check(init.length()==5&&MODEL.equals(init.get("model"))&&PROVIDER.equals(init.get("provider"))&&
            ".".equals(init.get("cwd"))&&"high".equals(init.get("reasoningEffort"))&&init.getInt("maxTokens")==1024);
        reply(obj("serverInfo",obj("name","deepseek-harness-sdk-runtime")));
        var prompt=request("session/prompt");
        var blocks=prompt.getJSONArray("contentBlocks");
        check(prompt.length()==3&&"s".equals(prompt.get("sessionId"))&&"UTC".equals(prompt.get("timeZone"))&&
            blocks.length()==1&&"text".equals(blocks.getJSONObject(0).get("type"))&&PROMPT.equals(blocks.getJSONObject(0).get("text")));
        event("agent/inbox/spliced",obj());
        reply(obj("messageId","msg"));
        var wait=request("session/wait");
        check(wait.length()==1&&"s".equals(wait.get("sessionId")));
        event("turn/start",obj("turn",1));
        event("step/start",step(1));
        event("user/message",obj("role","user","id","msg"));
        event("request/header",obj("header",obj("config",init)));
        event("request/context",obj("model",MODEL,"provider",PROVIDER));
    }
    public void call(String id,String name,JSONObject args){
        check("t".equals(id)&&"proof".equals(name)&&Long.valueOf(7).equals(args.opt("value")));
        calls++;
        announced.countDown();
    }
    public void result(String id,String value,boolean bad){
        check("t".equals(id)&&value.equals(bad?"Error: refused":"ok")&&calls==1);
        results++;
        error=bad;
    }
    public void failed(){failures++;}
    public void close()throws IOException{client.close();peer.close();}
    JSONObject request(String method)throws Exception{
        var req=new JSONObject(in.readLine());
        check("2.0".equals(req.get("jsonrpc"))&&method.equals(req.get("method"))&&req.getInt("id")==++serial);
        return req.getJSONObject("params");
    }
    void reply(JSONObject result){out.println(obj("jsonrpc","2.0","id",serial,"result",result));}
    void event(String type,JSONObject row){
        var event=obj("type",type,"data",row,"seq",seq++);
        out.println(obj("jsonrpc","2.0","method","session.event","params",obj("sessionId","s","event",event)));
    }
    static JSONObject step(int n){return obj("turn",1,"step",n);}
    static JSONObject text(String value){return obj("type","text","text",value);}
    static JSONObject tool(String name,String args){return obj("type","tool-call","id","t","name",name,"arguments",args);}
    void assistant(int n,String replay,JSONObject... content)throws Exception{
        var source=obj("model",MODEL,"provider",PROVIDER,"replayState",obj("response",obj("model",replay)));
        var blocks=new JSONArray();
        for(var block:content)blocks.put(block);
        event("assistant/message",step(n).put("message",obj("role","assistant","source",source,"content",blocks)));
    }
    void declare()throws Exception{assistant(1,MODEL,text("intermediate"),tool(NAME,ARGS));}
    void invocation(String args)throws Exception{
        event("tool/call",step(1).put("name",NAME).put("callId","t").put("arguments",args));
    }
    void receipt(String id,boolean bad)throws Exception{
        var content=new JSONArray().put(text(bad?"Error: refused":"ok"));
        event("tool/result",step(1).put("message",obj("role","tool","source",obj("kind","tool","callId","t"),
            "toolCallId",id,"content",content,"isError",bad)));
    }
    void finish(int n,String kind)throws Exception{
        assistant(n,MODEL,obj("type","reasoning","text","private"),text("final "),text("only"));
        event("step/end",step(n));
        event("turn/end",obj("turn",1,"reason",obj("kind",kind)));
    }
    static void success(boolean withTool,boolean bad)throws Exception{
        try(var c=new ClientChecks()){
            if(withTool){
                c.declare();c.invocation(ARGS);c.receipt("t",bad);
                c.event("step/end",step(1));
                c.event("step/start",step(2));
            }
            c.finish(withTool?2:1,"completed");
            c.reply(obj());
            check(c.request("shutdown").length()==0);
            c.reply(obj());
            check("final only".equals(c.run.get(3,SECONDS)));
            c.client.close();
            check(c.local.isClosed()&&c.calls==(withTool?1:0)&&c.results==c.calls&&c.error==bad&&c.failures==0);
            cases++;
        }
    }
    interface Fault {void send(ClientChecks c)throws Exception;}
    static void reject(int announced,Fault fault)throws Exception{
        try(var c=new ClientChecks()){
            fault.send(c);
            try{c.run.get(3,SECONDS);throw new AssertionError("accepted case "+(cases+1));}
            catch(ExecutionException e){check(e.getCause() instanceof IOException&&!e.getCause().toString().contains("private"));}
            c.client.close();
            check(c.local.isClosed()&&c.failures==1&&c.calls==announced&&c.results==0);
            cases++;
        }
    }
    public static void main(String[] args)throws Exception{
        success(false,false);
        success(true,false);
        success(true,true);
        reject(0,c->c.event("request/context",obj("model","flash","provider",PROVIDER)));
        reject(0,c->c.assistant(1,"flash",tool(NAME,ARGS)));
        reject(0,c->c.assistant(1,MODEL,tool("shell",ARGS)));
        reject(0,c->c.assistant(1,MODEL,tool(NAME,ARGS),tool(NAME,ARGS)));
        reject(0,c->c.invocation(ARGS));
        reject(0,c->{c.declare();c.invocation("{}");});
        reject(0,c->{c.declare();c.event("step/end",step(1));});
        reject(1,c->{c.declare();c.invocation(ARGS);c.receipt("other",false);});
        reject(1,c->{c.declare();c.invocation(ARGS);c.invocation(ARGS);});
        reject(1,c->{c.declare();c.invocation(ARGS);check(c.announced.await(3,SECONDS));c.client.close();c.receipt("t",false);});
        reject(0,c->{c.seq++;c.declare();});
        reject(0,c->c.finish(1,"cancelled"));
        reject(0,c->{c.finish(1,"completed");c.declare();});
        reject(0,c->c.reply(obj()));
        reject(0,c->c.out.println(obj("jsonrpc","2.0","id",3,"error",obj("message","private"))));
        reject(0,c->c.out.println(obj("jsonrpc","2.0","id",3,"method","request/approval","params",obj())));
        reject(0,c->c.out.println(obj("jsonrpc","2.0","method","session.status","params",obj("sessionId","x","status","running"))));
        reject(0,c->c.out.println("{\"jsonrpc\":\"2.0\",\"id\":3,\"id\":3,\"result\":{}}"));
        reject(0,c->c.peer.getOutputStream().write(new byte[]{(byte)0xff,'\n'}));
        reject(0,c->c.peer.shutdownOutput());
        System.out.println("PASS DshClient "+cases+" cases");
    }
}
