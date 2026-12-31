package dev.vklab.lab;

import android.app.AlertDialog;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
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
    private static void noScopeCheckbox(View view){
        assertFalse(view instanceof CheckBox);
        if(view instanceof ViewGroup group)
            for(int i=0;i<group.getChildCount();i++)noScopeCheckbox(group.getChildAt(i));
    }
    private JSONObject pairing()throws Exception{
        return call("pairing",obj(),false).getJSONObject("structuredContent");
    }
    private String status()throws Exception{return pairing().getString("state");}
    private void ready(boolean changed)throws Exception{
        var status=pairing();
        assertEquals("ready",status.getString("state"));
        assertTrue(status.getBoolean("canRead")&&status.getBoolean("canExecute"));
        assertEquals(changed,status.getBoolean("projectChanged"));
    }
    private JSONObject operate(JSONObject command,boolean denied)throws Exception{
        var result=call("operate",obj("command",command),denied);
        return denied?result:result.getJSONObject("structuredContent");
    }
    // In-process Robolectric fixture. Use the same local start prompt as the phone.
    private McpSession connect()throws Exception{
        McpSession fixture=ReflectionHelpers.getField(assistant,"session");
        assistant.startMcp(McpRoute.ADB);
        var prompt=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(prompt.isShowing());
        assertFalse(assistant.connected());
        assertFalse(activity.operator.remote());
        noScopeCheckbox(prompt.getWindow().getDecorView());
        assertFalse(prompt.getButton(AlertDialog.BUTTON_NEUTRAL).isShown());
        prompt.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        pump(()->!prompt.isShowing());
        assertFalse(assistant.connected());
        assistant.startMcp(McpRoute.ADB);
        var start=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(start.isShowing());
        // Robolectric's ActivityController only focuses the activity. Give the
        // dialog its own focus event through the same ViewRoot shadow API.
        var decor=start.getWindow().getDecorView();
        pump(decor::isAttachedToWindow);
        org.robolectric.shadows.ShadowViewRootImpl root=org.robolectric.shadow.api.Shadow.extract(decor.getParent());
        root.callWindowFocusChanged(true);
        var allow=start.getButton(AlertDialog.BUTTON_POSITIVE);
        pump(allow::hasWindowFocus);
        allow.performClick();
        pump(()->assistant.adbInvitation()!=null);
        invite=URI.create(new JSONObject(assistant.adbInvitation()).getString("url"));
        assertEquals("127.0.0.1",invite.getHost());
        var hello=end(post("initialize",obj("protocolVersion","2025-11-25","capabilities",obj(),
            "clientInfo",obj("name","disposable-local-test","version","1.0")),++seq));
        assertNotNull(session);assertEquals("2025-11-25",hello.getString("protocolVersion"));
        end(post("notifications/initialized",obj(),null));
        ready(false);
        assertTrue(activity.operator.remote());
        assertNull(assistant.adbInvitation());
        AlertDialog pairing=ReflectionHelpers.getField(assistant,"pairing");
        assertTrue(pairing==null||!pairing.isShowing());
        return fixture;
    }
    void draftRoundTrip(boolean conflict)throws Exception{
        String base="int main(){return 17;}";
        var a=new Project("ReferenceA","cpp",Map.of(Project.ENTRY,"int main(){return 42;}"));
        var b=new Project("DraftB","cpp",Map.of(Project.ENTRY,base));
        a.store(activity,a.key());
        activity.loadDraft(b.copy());
        assertTrue(activity.save());
        String manual="// keep manual changes\n"+base,stdin="B input\n";
        var read=obj("action","read","path",Project.ENTRY);
        try{
            connect();
            String client=session;
            StudioUi ui=ReflectionHelpers.getField(activity,"ui");
            ui.editor.setText(manual);activity.setInput(stdin);
            assertTrue(activity.atRisk());
            assertEquals(manual,activity.current().source());
            var opened=operate(obj("action","open","name",a.name),false);
            assertTrue(opened.getBoolean("projectChanged"));
            assertEquals(a.name,opened.getJSONObject("state").getString("name"));
            assertEquals(b.name,opened.getJSONObject("state").getString("returnProject"));
            ready(false);
            assertEquals(a.name,activity.projectName());assertEquals("",activity.standardInput());
            String source=operate(read,false).getString("text");
            assertEquals(a.source(),source);
            assertEquals(base,Project.load(activity,b.key()).source());
            var back=obj("action","open","name",opened.getJSONObject("state").getString("returnProject"));
            if(conflict){
                var changed=new Project(b.name,"cpp",Map.of(Project.ENTRY,"int main(){return 23;}"));
                changed.store(activity,b.key());
                operate(back,true);
                assertEquals(a.name,activity.projectName());assertEquals(a.source(),activity.current().source());
                assertEquals(changed.source(),Project.load(activity,b.key()).source());
                assertEquals(manual,Project.load(activity,"before.json").source());
                return;
            }
            var restored=operate(back,false);
            assertTrue(restored.getBoolean("projectChanged")&&restored.getBoolean("draftRestored"));
            assertEquals(b.name,restored.getJSONObject("state").getString("name"));
            assertFalse(restored.getJSONObject("state").has("returnProject"));
            ready(false);
            assertEquals(client,session);assertEquals(b.name,activity.projectName());
            assertEquals(manual,activity.current().source());assertEquals(stdin,activity.standardInput());
            var edit=obj("action","edit","path",Project.ENTRY,"old",base,"text",source);
            // A read of A must not acknowledge the user's prior edit of B/main.cpp.
            operate(edit,true);
            assertEquals(manual,operate(read,false).getString("text"));
            operate(edit,false);
            String merged=manual.replace(base,source);
            assertEquals(merged,operate(read,false).getString("text"));
            assertEquals(merged,Project.load(activity,"work.json").source());
            assertEquals(base,Project.load(activity,b.key()).source());
            assertEquals(a.source(),Project.load(activity,a.key()).source());
            String diff=operate(obj("action","diff","path",Project.ENTRY),false).getString("diff");
            assertTrue(diff.contains("return 17")&&diff.contains("return 42"));
            call("done",obj("message","merged"),false);
            assertEquals("read_only",status());
            operate(back,true);
            assertTrue(activity.operator.canUndo());activity.operator.undo();
            assertEquals(b.name,activity.projectName());assertEquals(manual,activity.current().source());
            assertEquals(stdin,activity.standardInput());assertEquals(base,Project.load(activity,b.key()).source());
        }finally{assistant.close();}
    }
    void globalWorkspace()throws Exception{
        var other=new Project("GlobalOther","cpp",Map.of("main.cpp","int main(){return 17;}"));
        other.store(activity,other.key());
        try{
            var fixture=connect();
            String client=session;
            var tag=obj("action","tag","name",other.name,"target","add","text","GlobalFixture");
            assertTrue(operate(tag,false).getString("tags").contains("GlobalFixture"));
            assertEquals(other.name,operate(obj("action","projects","text","GlobalFixture"),false)
                .getJSONArray("projects").getString(0));
            assertNotEquals(other.name,activity.projectName());
            var edit=obj("path","main.cpp","old","return 17","text","return 42");
            for(var replacement:List.of(activity.current().copy(),other)){
                fixture.prompt="previous request";fixture.requestId="previous";
                var queued=post("tools/call",obj("name","operate","arguments",obj("command",obj("action","build"))),++seq);
                Object task=ReflectionHelpers.getField(activity.operator,"current");
                pump(()->queued.isDone()||ReflectionHelpers.getField(task,"confirmation")!=null);
                AlertDialog approval=ReflectionHelpers.getField(task,"confirmation");
                assertNotNull(approval);assertTrue(approval.isShowing());
                activity.loadDraft(replacement);
                assertTrue(end(queued).getBoolean("isError"));assertFalse(approval.isShowing());
                assertFalse(activity.deviceActive());ready(true);assertEquals(client,session);
                var request=call("inspect",obj("topic","request"),false).getJSONObject("structuredContent");
                assertEquals("",request.getString("prompt"));assertEquals("",request.getString("requestId"));
                call("edit",edit,true);
                operate(obj("action","projects"),true);
                call("inspect",obj("topic","project"),true);
                var state=operate(obj("action","state"),false);
                assertEquals(replacement.name,state.getString("name"));
                assertTrue(state.getBoolean("projectChanged"));assertTrue(state.getBoolean("library"));
                ready(false);
                assertTrue(operate(obj("action","diff"),false).getString("changes").isEmpty());
                assertTrue(call("read",obj("path","main.cpp"),false).toString().contains("return 17"));
            }
            call("edit",edit,false);
            assertTrue(activity.current().source().contains("return 42"));
            assertTrue(Project.load(activity,other.key()).source().contains("return 17"));
            call("done",obj("message","ok"),false);
            assertEquals("read_only",status());
            operate(obj("action","projects"),true);
            activity.loadDraft(new Project("Unshared","cpp",Map.of("main.cpp","// private draft")));
            pump(()->!assistant.connected());
            assertFalse(assistant.canRead());
            assertFalse(activity.operator.remote());
        }finally{assistant.close();}
    }
    void exercise(byte[] reference)throws Exception{
        try{
            connect();
            var tools=end(post("tools/list",obj(),++seq)).getJSONArray("tools");
            var names=new HashSet<String>();
            for(int i=0;i<tools.length();i++)assertTrue(names.add(tools.getJSONObject(i).getString("name")));
            assertTrue(names.containsAll(List.of("editor","runtime","git","workspace","terminal","build","operate","inspect")));
            for(String key:List.of("approval","authorize","ask_user","recall","overwrite","delete_saved",
                    "web_fetch","web_search","library_import"))assertFalse(names.contains(key));
            concurrentReads();
            var image=call("runtime",obj("op","image","path","tile.png"),false);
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
