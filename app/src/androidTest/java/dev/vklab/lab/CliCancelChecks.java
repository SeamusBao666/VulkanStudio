package dev.vklab.lab;

import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioAiChecks.check;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Cancel real stdio while the upstream command and one child are still running. QA package only. */
final class CliCancelChecks {
    private static final String MARK="live.h";
    private static final Map<String,String> TREE=Map.of("main.cpp","int main(){return 0;}\n");
    private static final String WAIT="/system/bin/sleep 25 & child=$!; "+
        "[ -d /proc/$$ ] && [ -d /proc/$child ] || exit 7; "+
        "printf '%s %s' \"$$\" \"$child\" >live.h; wait \"$child\"; echo done >live.h";
    // Only stat the two fixture-owned PID directories previously observed from the same UID.
    private static final String CHECK="[ -d /proc/$$ ] && [ ! -d \"/proc/$1\" ] && "+
        "[ ! -d \"/proc/$2\" ] && [ ! -d \"$3\" ]";

    private static final class Rpc {
        final String cwd;
        final PrintWriter out;
        final BufferedReader in;
        int seq;
        Rpc(RuntimePeer peer,int port)throws Exception{this(peer,port,"gpt-qa");}
        Rpc(RuntimePeer peer,int port,String id)throws Exception{
            cwd=peer.start(UUID.randomUUID().toString(),TREE,port,UUID.randomUUID().toString(),0,"",
                id.startsWith("deepseek-")?"DEEPSEEK":"OPENAI",id);
            check(!peer.sameScope()&&cwd.startsWith("/")&&cwd.endsWith("/project")&&!cwd.contains("..")&&
                  cwd.contains("/dev.vklab.lab.cliproof.runtime/no_backup/"),"wrong workspace");
            in=new BufferedReader(new InputStreamReader(peer.stdout(),UTF_8));
            out=new PrintWriter(new OutputStreamWriter(peer.stdin(),UTF_8),true);
            send("initialize",obj("clientInfo",obj("name","vicofun-qa","version","0.1.0"),
                "capabilities",obj("experimentalApi",true)));
            check(reply().getJSONObject("result").getString("userAgent").split(" ")[0].endsWith("/0.180.0"),
                  "unexpected version");
            out.println(obj("method","initialized"));
        }
        void send(String method,JSONObject args)throws Exception{
            out.println(obj("id",++seq,"method",method,"params",args));
            if(out.checkError())throw new IOException("runtime closed");
        }
        void command(int timeout,String... args)throws Exception{
            var cmd=new JSONArray(List.of("/system/bin/sh","-c"));
            for(String arg:args)cmd.put(arg);
            send("command/exec",obj("cwd",cwd,"timeoutMs",timeout,"command",cmd,
                "sandboxPolicy",obj("type","workspaceWrite","writableRoots",new JSONArray().put(cwd),
                    "networkAccess",false,"excludeSlashTmp",true,"excludeTmpdirEnvVar",true)));
        }
        JSONObject reply()throws Exception{
            for(int i=0;i<128;i++){
                String line=in.readLine();
                if(line==null||line.length()>1_000_000)throw new IOException("runtime closed");
                var reply=new JSONObject(line);
                if(!reply.has("id"))continue;
                check(!reply.has("method")&&reply.getInt("id")==seq,"unexpected call");
                return reply;
            }
            throw new IOException("notification flood");
        }
    }

    private static void await(StudioAiChecks test,StudioActivity activity)throws Exception{
        long end=SystemClock.elapsedRealtime()+10000;
        while(SystemClock.elapsedRealtime()<end){
            var visible=new FutureTask<Boolean>(activity::foreground);
            test.runOnMainSync(visible);
            if(visible.get(2,TimeUnit.SECONDS))return;
            Thread.sleep(40);
        }
        throw new IOException("editor not visible");
    }

    // Local app-server introspection only. The ephemeral loopback socket has no provider.
    static void catalog(StudioAiChecks test,StudioActivity editor,Bundle report,String id)throws Exception{
        var timeout=Executors.newSingleThreadScheduledExecutor();
        try(var unused=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"));
            var peer=RuntimeGate.open(editor)){
            timeout.schedule(peer::close,16,TimeUnit.SECONDS);
            var rpc=new Rpc(peer,unused.getLocalPort(),id);
            rpc.send("modelProvider/capabilities/read",obj());
            var caps=rpc.reply().getJSONObject("result");
            report.putString("capabilities",caps.toString());
            rpc.send("model/list",obj("modelProvider","studio","limit",100));
            var result=rpc.reply().getJSONObject("result");
            var models=result.getJSONArray("data");
            report.putInt("count",models.length());
            report.putBoolean("more",!result.isNull("nextCursor"));
            var names=new ArrayList<String>();
            for(int i=0;i<models.length();i++){
                var m=models.getJSONObject(i);
                names.add(m.getString("id"));
                if(i==0){
                    var fields=new TreeSet<String>();
                    m.keys().forEachRemaining(fields::add);
                    report.putString("fields",fields.toString());
                }
                if(id.equals(m.getString("id"))){
                    report.putString("input",m.optString("inputModalities","unknown"));
                    report.putString("effort",m.optString("defaultReasoningEffort","unknown"));
                    report.putBoolean("default",m.optBoolean("isDefault"));
                }
            }
            report.putString("models",names.toString());
            if(id.startsWith("deepseek-"))check(names.equals(List.of(id)),"wrong scoped catalog");
            unused.setSoTimeout(200);
            try(var unexpected=unused.accept()){throw new AssertionError("unexpected connection");}
            catch(SocketTimeoutException expected){report.putBoolean("noProvider",true);}
        }finally{timeout.shutdownNow();}
        await(test,editor);
    }

    static void run(StudioAiChecks test,Bundle report)throws Exception{
        var c=test.getTargetContext();
        check("dev.vklab.lab.cliproof".equals(c.getPackageName())&&BuildConfig.CLI_RUNTIME&&
              !new ChatGptAuth(c).signedIn()&&ApiVendor.selected==null&&
              Arrays.stream(ApiVendor.values()).noneMatch(ApiVendor::ready),"requires isolated CLI QA identity");
        var editor=(StudioActivity)test.startActivitySync(new Intent(c,StudioActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        await(test,editor);
        var timeout=Executors.newSingleThreadScheduledExecutor();
        try(var unused=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))){
            int uid;
            long issued;
            String previous;
            String[] ids;
            report.putString("cancelStage","start");
            try(var peer=RuntimeGate.open(editor)){
                timeout.schedule(peer::close,16,TimeUnit.SECONDS);
                uid=peer.uid();
                check(uid!=android.os.Process.myUid(),"shared UID");
                var first=new Rpc(peer,unused.getLocalPort());
                previous=first.cwd;
                report.putString("cancelStage","pending");
                issued=SystemClock.elapsedRealtime();
                first.command(35000,WAIT);
                String marker="";
                do{
                    Thread.sleep(120);
                    marker=peer.snapshot().getOrDefault(MARK,"");
                }while(marker.isEmpty()&&SystemClock.elapsedRealtime()-issued<7000);
                check(marker.matches("[1-9][0-9]{0,7} [1-9][0-9]{0,7}"),"fixture not running");
                ids=marker.split(" ");
                check(!ids[0].equals(ids[1]),"fixture PID alias");
                Thread.sleep(160);
                check(marker.equals(peer.snapshot().get(MARK)),"command ended before cancel");
                report.putBoolean("cancelChildObserved",true);
            }
            long closed=SystemClock.elapsedRealtime();
            report.putString("cancelStage","reconnect");
            await(test,editor);
            try(var peer=RuntimeGate.open(editor)){
                timeout.schedule(peer::close,15,TimeUnit.SECONDS);
                check(uid==peer.uid(),"component reinstalled");
                var next=new Rpc(peer,unused.getLocalPort());
                check(!previous.equals(next.cwd)&&peer.snapshot().equals(TREE),"old workspace retained");
                report.putString("cancelStage","revoked");
                next.send("fs/readFile",obj("path",previous+"/"+MARK));
                var error=next.reply().getJSONObject("error");
                int code=error.getInt("code");
                report.putInt("cancelOldReadCode",code);
                check(code==-32603&&error.optString("message").contains("os error 2"),"old workspace readable");
                report.putBoolean("cancelOldScopeGone",true);
                report.putString("cancelStage","reap");
                next.command(4000,CHECK,"vf-check",ids[0],ids[1],previous);
                int exit=next.reply().getJSONObject("result").getInt("exitCode");
                report.putInt("cancelProbeExit",exit);
                long delta=SystemClock.elapsedRealtime()-issued;
                report.putLong("cancelReopenMs",SystemClock.elapsedRealtime()-closed);
                report.putLong("cancelTotalMs",delta);
                check(exit==0&&delta<20000,"no early termination proof");
                report.putBoolean("cancelEarlyExit",true);
                report.putString("cancelStage","verified");
            }
        }finally{timeout.shutdownNow();}
    }
}
