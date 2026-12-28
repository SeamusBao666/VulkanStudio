package dev.vklab.lab;

import android.app.AlertDialog;
import android.os.Looper;
import java.io.*;
import java.net.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.json.*;
import org.robolectric.util.ReflectionHelpers;
import static dev.vklab.lab.Protocol.obj;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Real loopback transport, Android pairing and editor. No adb daemon, model or remote host. */
final class BridgeFlow {
    private final StudioActivity activity;
    private final Assistant assistant;
    private URI invite;
    private String session;
    private int seq;
    BridgeFlow(StudioActivity a){activity=a;assistant=ReflectionHelpers.getField(a,"assistant");}
    private void pump(BooleanSupplier check)throws Exception{
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(14);
        do{
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16));
            if(check.getAsBoolean())return;
            Thread.sleep(4);
        }while(System.nanoTime()<end);
        fail("No response from local Studio");
    }
    private FutureTask<JSONObject> post(String method,JSONObject args,Object id){
        FutureTask<JSONObject> task=new FutureTask<>(()->{
            byte[] json=obj("jsonrpc","2.0","method",method,"params",args,"id",id).toString().getBytes(UTF_8);
            try(var socket=new Socket("127.0.0.1",invite.getPort())){
                socket.setSoTimeout(12000);
                var out=new DataOutputStream(socket.getOutputStream());
                out.writeBytes("POST "+invite.getPath()+" HTTP/1.1\r\nHost: 127.0.0.1:"+invite.getPort()+
                    "\r\nAccept: application/json, text/event-stream\r\nContent-Type: application/json\r\n"+
                    (session==null?"":"Mcp-Session-Id: "+session+"\r\nMCP-Protocol-Version: 2025-11-25\r\n")+
                    "Content-Length: "+json.length+"\r\n\r\n");
                out.write(json);out.flush();
                var in=new BufferedReader(new InputStreamReader(socket.getInputStream(),UTF_8));
                assertTrue(method,in.readLine().startsWith(id==null?"HTTP/1.1 202 ":"HTTP/1.1 200 "));
                for(String row;!(row=in.readLine()).isEmpty();)
                    if(row.startsWith("Mcp-Session-Id: ")&&method.equals("initialize"))session=row.substring(row.indexOf(' ')+1);
                if(id==null)return obj();
                var response=new JSONObject(in.readLine());
                assertEquals("2.0",response.getString("jsonrpc"));assertEquals(id,response.get("id"));
                return response.getJSONObject("result");
            }
        });
        new Thread(task,"Host-Studio-POST").start();
        return task;
    }
    private JSONObject end(FutureTask<JSONObject> task)throws Exception{pump(task::isDone);return task.get();}
    private JSONObject call(String name,JSONObject args,boolean denied)throws Exception{
        var result=end(post("tools/call",obj("name",name,"arguments",args),++seq));
        assertEquals(name,denied,result.getBoolean("isError"));return result;
    }
    private void concurrentReads()throws Exception{
        var original=activity.operator.sdkReader;
        var waiting=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        activity.operator.sdkReader=command->{
            var result=original.query(command);
            if(command.optString("action").equals("sdk_read")){
                waiting.countDown();
                try{if(!release.await(10,TimeUnit.SECONDS))throw new IOException("gate");}
                catch(InterruptedException e){throw new IOException("cancelled");}
            }
            return result;
        };
        try{
            var one=post("tools/call",obj("name","sdk_read","arguments",obj("path","studio_input.hpp","limit",80)),"801");
            pump(()->waiting.getCount()==0||one.isDone());assertFalse(one.isDone());
            var two=post("tools/call",obj("name","sdk_search","arguments",obj("text","XrInstance","path","openxr/")),801);
            var result=end(two);
            assertFalse(result.getBoolean("isError"));assertTrue(result.getJSONObject("structuredContent").toString().contains("XrInstance"));
            assertFalse(one.isDone());
            call("edit",obj("path","main.cpp","old","17","text","0"),true);
            release.countDown();
            assertTrue(end(one).getJSONObject("structuredContent").toString().contains("studio_input.hpp"));
        }finally{release.countDown();activity.operator.sdkReader=original;}
    }
    void exercise(byte[] reference)throws Exception{
        assistant.startMcp(McpRoute.ADB);
        var start=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(start.isShowing());start.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        try{
            pump(()->assistant.adbInvitation()!=null);
            invite=URI.create(new JSONObject(assistant.adbInvitation()).getString("url"));
            assertEquals("127.0.0.1",invite.getHost());
            var hello=end(post("initialize",obj("protocolVersion","2025-11-25","capabilities",obj(),
                "clientInfo",obj("name","disposable-local-test","version","1.0")),++seq));
            assertNotNull(session);assertEquals("2025-11-25",hello.getString("protocolVersion"));
            end(post("notifications/initialized",obj(),null));
            assertEquals("awaiting_consent",call("pairing",obj(),false).getJSONObject("structuredContent").getString("state"));
            call("image",obj("path","tile.png"),true);
            AlertDialog pairing=ReflectionHelpers.getField(assistant,"pairing");
            assertTrue(pairing.isShowing());pairing.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            pump(activity.operator::remote);
            assertEquals("ready",call("pairing",obj(),false).getJSONObject("structuredContent").getString("state"));
            var tools=end(post("tools/list",obj(),++seq)).getJSONArray("tools");
            var names=new HashSet<String>();
            for(int i=0;i<tools.length();i++)assertTrue(names.add(tools.getJSONObject(i).getString("name")));
            assertTrue(names.containsAll(List.of("selection","image","audio","apk_status","output_list","output_image","build","operate","inspect")));
            for(String key:List.of("approval","authorize","ask_user","recall","overwrite","delete_saved",
                    "web_fetch","web_search","library_import"))assertFalse(names.contains(key));
            concurrentReads();
            var image=call("image",obj("path","tile.png"),false);
            assertEquals("tile.png",image.getJSONObject("structuredContent").getString("path"));
            var payload=image.getJSONArray("content").getJSONObject(1);
            assertEquals("image/png",payload.getString("mimeType"));
            assertArrayEquals(reference,Base64.getDecoder().decode(payload.getString("data")));
            call("output_list",obj("runId","01234567"),true);
            call("operate",obj("command",obj("action","approval","mode","auto")),true);
            call("ui_click",obj("target","approval"),true);
            call("operate",obj("command",obj("action","web_search","query","Vulkan")),true);
            call("operate",obj("command",obj("action","web_fetch","url",PublicReads.DOC)),true);
            call("operate",obj("command",obj("action","library_import","name","earcut")),true);
            assertEquals(Approval.MANUAL,activity.approvalMode());
            var before=call("read",obj("path","main.cpp"),false);
            assertTrue(before.toString().contains("return 17"));
            call("edit",obj("path","main.cpp","old","return 17","text","return 42"),false);
            var after=call("operate",obj("command",obj("action","read","path","main.cpp")),false);
            assertTrue(after.toString().contains("return 42"));
            assertTrue(activity.current().source().contains("return 42"));
            call("done",obj("message","已核对草稿"),false);
            assertEquals("read_only",call("pairing",obj(),false).getJSONObject("structuredContent").getString("state"));
            call("edit",obj("path","main.cpp","old","42","text","0"),true);
        }finally{assistant.close();}
        assertFalse(assistant.connected());
    }
}
