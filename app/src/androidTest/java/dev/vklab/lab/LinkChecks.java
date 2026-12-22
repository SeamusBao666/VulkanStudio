package dev.vklab.lab;

import android.app.appfunctions.*;
import android.content.*;
import android.os.*;
import java.io.*;
import java.net.*;
import java.util.concurrent.*;
import org.json.*;
import static dev.vklab.lab.StudioAiChecks.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Test APK only. Never run against a user device. */
final class LinkChecks {
    private final StudioAiChecks test;
    private final StudioActivity a;
    private final Assistant assistant;
    LinkChecks(StudioAiChecks test)throws Exception{
        this.test=test;
        Context ctx=test.getTargetContext();
        check(ctx.getPackageName().equals("dev.vklab.lab")&&"x86_64".equals(Build.SUPPORTED_ABIS[0])&&
            (Build.FINGERPRINT.contains("generic")||Build.MODEL.contains("sdk_gphone")),"AVD only");
        check(!new ChatGptAuth(ctx).signedIn(),"requires signed out");
        a=(StudioActivity)test.startActivitySync(new Intent(ctx,StudioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        test.waitForIdleSync();
        assistant=(Assistant)field(a,"assistant");
    }

    void functions()throws Exception{
        var manager=a.getSystemService(AppFunctionManager.class);
        check(manager!=null,"no AppFunctionManager");
        var request=new ExecuteAppFunctionRequest.Builder(a.getPackageName(),StudioFunctions.STATE).build();
        for(int step=0;step<3;step++){
            CompletableFuture<String> result=new CompletableFuture<>();
            CancellationSignal signal=new CancellationSignal();
            manager.executeAppFunction(request,Runnable::run,signal,new OutcomeReceiver<>(){
                public void onResult(ExecuteAppFunctionResponse r){
                    result.complete(r.getResultDocument().getPropertyString(ExecuteAppFunctionResponse.PROPERTY_RETURN_VALUE));
                }
                public void onError(AppFunctionException e){result.complete("error "+e.getErrorCode());}
            });
            Thread.sleep(500);
            check(!result.isDone(),"function before consent "+result.getNow(""));
            if(step==0){
                test.uiScreen("function");
                test.press("允许一次");
                var state=new JSONObject(result.get(5,TimeUnit.SECONDS));
                check(state.has("name")&&state.has("active")&&!state.has("source")&&!state.getBoolean("runAllowed"),"unsafe state");
            }else if(step==1){
                test.press("拒绝");
                check(result.get(5,TimeUnit.SECONDS).equals("error "+AppFunctionException.ERROR_DENIED),"denial");
            }else{
                signal.cancel();
                test.waitForIdleSync();
                Thread.sleep(400);
                check(test.getUiAutomation().getRootInActiveWindow().findAccessibilityNodeInfosByText("允许一次").isEmpty(),"cancel");
            }
        }
        test.runOnMainSync(()->{a.example("ondevice/triangle","测试工程","");a.ai();});
        test.press("AppFunctions");
        test.uiScreen("functions-page");
        test.press("复制接口说明");
        var list=invoke("listFiles",null,true);
        check(list.getJSONArray("paths").toString().contains("main.cpp"),"list");
        var file=new android.app.appsearch.GenericDocument.Builder<>("","","params").setPropertyString("path","main.cpp").build();
        String source=invoke("readFile",file,true).getString("text");
        check(!source.isEmpty(),"empty source");
        var edit=new android.app.appsearch.GenericDocument.Builder<>("","","params").setPropertyString("path","main.cpp")
            .setPropertyString("old",source.substring(0,Math.min(600,source.length())))
            .setPropertyString("text","// function edit\n"+source.substring(0,Math.min(600,source.length()))).build();
        check(invoke("edit",edit,true).getBoolean("ok"),"edit");
        check(invoke("readFile",file,true).getString("text").startsWith("// function edit"),"missing edit");
        check(invoke("diagnostics",null,true).has("log"),"diagnostics");
        check(invoke("state",file,false).optInt("error")==AppFunctionException.ERROR_INVALID_ARGUMENT,"wrong parameter");
        test.runOnMainSync(a::finish);
    }
    private JSONObject invoke(String name,android.app.appsearch.GenericDocument args,boolean approve)throws Exception{
        var request=new ExecuteAppFunctionRequest.Builder(a.getPackageName(),StudioFunctions.PREFIX+name);
        if(args!=null)request.setParameters(args);
        var future=new CompletableFuture<String>();
        a.getSystemService(AppFunctionManager.class).executeAppFunction(request.build(),Runnable::run,new CancellationSignal(),
            new OutcomeReceiver<>(){
                public void onResult(ExecuteAppFunctionResponse result){
                    future.complete(result.getResultDocument().getPropertyString(ExecuteAppFunctionResponse.PROPERTY_RETURN_VALUE));
                }
                public void onError(AppFunctionException e){future.complete(Protocol.obj("error",e.getErrorCode()).toString());}
            });
        if(approve)test.press("允许一次");
        return new JSONObject(future.get(6,TimeUnit.SECONDS));
    }
    private void home()throws Exception{
        test.runOnMainSync(()->a.startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));
        test.awaitUi(()->!a.foreground(),"home");
        Thread.sleep(400);
        check(assistant.connected()&&!a.operator.remote(),"lost session or retained execution");
    }
    private void back()throws Exception{
        try(var in=new ParcelFileDescriptor.AutoCloseInputStream(test.getUiAutomation().executeShellCommand(
            "am start -W -n dev.vklab.lab/dev.vklab.lab.StudioActivity"))){in.readAllBytes();}
        test.awaitUi(()->a.foreground()&&assistant.connected(),"return");
        test.waitForIdleSync();
    }
    private void expire()throws Exception{
        var bridge=(LocalBridge)field(assistant,"local");
        Object current=field(bridge,"current");
        var deadline=current.getClass().getDeclaredField("deadline");deadline.setAccessible(true);
        deadline.setLong(current,SystemClock.elapsedRealtime()-1);
        check(!assistant.connected(),"deadline");
    }

    private static void pump(Socket from,Socket to){
        try{
            from.getInputStream().transferTo(to.getOutputStream());
            to.shutdownOutput();
        }catch(IOException ignored){}
    }
    // This AVD has outbound NAT only. Join two TCP sockets without terminating TLS.
    private static void relay(int hostPort,WifiLink link)throws IOException{
        Socket host=new Socket("10.0.2.2",hostPort);
        Socket phone=new Socket(link.address,link.socket.getLocalPort());
        new Thread(()->{
            try(host;phone){
                host.setSoTimeout(25000);phone.setSoTimeout(25000);
                new Thread(()->pump(host,phone)).start();
                pump(phone,host);
            }catch(IOException ignored){}
        }).start();
    }
    private String open(String mode)throws Exception{
        test.runOnMainSync(a::ai);
        test.waitForIdleSync();
        test.press("MCP");
        test.uiScreen("mcp-page");
        if(mode.equals("legacy")){
            test.press("兼容工具");test.press("Wi-Fi 直连");
        }else{
            test.press(mode.equals("local")?"安卓本机":"电脑 Wi-Fi");
            test.press("开启 MCP");
        }
        test.awaitUi(assistant::connected,"wifi start");
        test.uiScreen("wifi-"+mode);
        test.press("复制连接信息");
        String[] clip={null};
        test.runOnMainSync(()->{
            var data=a.getSystemService(ClipboardManager.class).getPrimaryClip();
            check(data.getDescription().getExtras().getBoolean(ClipDescription.EXTRA_IS_SENSITIVE),"clipboard sensitivity");
            clip[0]=data.getItemAt(0).getText().toString();
        });
        return clip[0];
    }
    void wifi(int port,boolean nativeMcp)throws Exception{
        check(Build.MODEL.contains("sdk_gphone")&&port>1024,"emulator only");
        try(Socket control=new Socket("10.0.2.2",port)){
            control.setSoTimeout(60000);
            var commands=new BufferedReader(new InputStreamReader(control.getInputStream(),UTF_8));
            var out=new PrintWriter(control.getOutputStream(),true,UTF_8);
            String invitation=open(nativeMcp?"pc":"legacy");
            WifiLink link=(WifiLink)field(assistant,"wifi");
            check(link.address.getHostAddress().startsWith("10.0.2."),"only emulator wifi");
            test.press("系统分享连接信息");
            test.awaitUi(()->!a.foreground(),"chooser");
            // Wait for the sharesheet's first window before Back, otherwise the launch animation can consume it.
            boolean chooser=false;
            for(int n=0;n<100&&!chooser;n++){
                var root=test.getUiAutomation().getRootInActiveWindow();
                chooser=root!=null&&"com.android.intentresolver".contentEquals(root.getPackageName());
                Thread.sleep(100);
            }
            check(chooser,"system sharesheet");
            for(int n=0;n<3&&!a.foreground();n++){
                Thread.sleep(600);
                if(a.foreground())break;
                try(var in=new ParcelFileDescriptor.AutoCloseInputStream(test.getUiAutomation().executeShellCommand("input keyevent BACK"))){
                    in.readAllBytes();
                }
                Thread.sleep(600);
            }
            test.awaitUi(()->a.foreground()&&assistant.connected(),"return from chooser");
            home();
            out.println(invitation);
            while(true){
                String line=commands.readLine();
                if(line==null)throw new EOFException();
                switch(line){
                    case "tcp" -> {relay(port,link);continue;}
                    case "back" -> back();
                    case "read" -> test.press("允许读取");
                    case "grant" -> {
                        test.press("管理连接");test.press("允许外部 AI 操作");test.press("允许执行");
                        test.awaitUi(a.operator::remote,"execute");
                    }
                    case "home" -> home();
                    case "close" -> {
                        test.runOnMainSync(assistant::agentOptions);
                        test.press("关闭连接");
                        check(link.socket.isClosed()&&!assistant.connected(),"manual close");
                    }
                    case "new" -> {
                        out.println(open("legacy"));
                        link=(WifiLink)field(assistant,"wifi");
                        continue;
                    }
                    case "deleted" -> {
                        test.awaitUi(()->fieldClosed(),"DELETE cleanup");
                        check(!assistant.connected()&&link.socket.isClosed(),"MCP not closed");
                        out.println("ok");return;
                    }
                    case "expire" -> expire();
                    case "finish" -> {
                        test.awaitUi(()->fieldClosed(),"expiry cleanup");
                        check(link.socket.isClosed(),"listener after deadline");
                        out.println("ok");return;
                    }
                    default -> throw new IOException("bad test step");
                }
                out.println("ok");
            }
        }finally{
            test.runOnMainSync(()->{assistant.close();a.finish();});
        }
    }
    // Raw on-device client, independent of PC transport, CLI and ADB socket forwarding.
    private String bearer,session="";
    private int mcpPort,seq;
    private JSONObject rpc(String method,JSONObject params,int expected)throws Exception{
        boolean notice=method.startsWith("notifications/");
        JSONObject message=Protocol.obj("jsonrpc","2.0","method",method,"params",params);
        if(!notice)message.put("id",++seq);
        byte[] payload=message.toString().getBytes(UTF_8);
        try(Socket client=new Socket("127.0.0.1",mcpPort)){
            client.setSoTimeout(12000);
            var out=new DataOutputStream(client.getOutputStream());
            out.writeBytes("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:"+mcpPort+"\r\nContent-Type: application/json\r\n"+
                "Accept: application/json, text/event-stream\r\nAuthorization: Bearer "+bearer+"\r\n"+
                (session.isEmpty()?"":"Mcp-Session-Id: "+session+"\r\nMCP-Protocol-Version: 2025-11-25\r\n")+
                "Content-Length: "+payload.length+"\r\n\r\n");
            out.write(payload);
            var in=new BufferedReader(new InputStreamReader(client.getInputStream(),UTF_8));
            check(in.readLine().startsWith("HTTP/1.1 "+expected+" "),"wrong HTTP status "+method);
            String row;
            while(!(row=in.readLine()).isEmpty()){
                if(row.startsWith("Mcp-Session-Id: "))session=row.substring(row.indexOf(' ')+1);
            }
            return notice||expected!=200?new JSONObject():new JSONObject(in.readLine()).getJSONObject("result");
        }
    }
    private JSONObject call(String tool,JSONObject command,boolean error)throws Exception{
        var result=rpc("tools/call",Protocol.obj("name",tool,"arguments",
            command==null?new JSONObject():Protocol.obj("command",command)),200);
        check(result.getBoolean("isError")==error,"unexpected result "+tool);
        if(error)return result;
        return new JSONObject(result.getJSONArray("content").getJSONObject(0).getString("text"));
    }
    private void pairLocal(boolean inBackground)throws Exception{
        session="";
        var invitation=new JSONObject(open("local"));
        URI uri=URI.create(invitation.getString("url"));
        check(uri.getHost().equals("127.0.0.1")&&uri.getPath().equals("/mcp")&&uri.getRawQuery()==null,"local endpoint");
        mcpPort=uri.getPort();bearer=invitation.getString("bearer");
        if(inBackground)home();
        var init=Protocol.obj("protocolVersion","2025-11-25","capabilities",new JSONObject(),
            "clientInfo",Protocol.obj("name","android-agent","version","1"));
        String intro=rpc("initialize",init,200).getString("instructions");
        check(intro.contains("C++17")&&intro.contains("request")&&intro.contains("operate")&&
            intro.length()<350&&!intro.contains("轮询 state")&&!intro.contains("first client only")&&!intro.contains("main.cpp")&&
            !intro.contains("projectName")&&!intro.contains("vkstudio"),"short static MCP introduction");
        check(!session.isEmpty(),"session id");
        rpc("initialize",init,409);
        rpc("notifications/initialized",new JSONObject(),202);
        check(rpc("tools/list",new JSONObject(),200).getJSONArray("tools").length()>=7,"tools");
        if(inBackground){call("status",null,true);back();}
        call("status",null,true);
        test.press("允许读取");call("project",null,false);
    }
    private android.app.AlertDialog composeRequest()throws Exception{
        test.press("管理连接");test.press("写下需求");
        return (android.app.AlertDialog)field(assistant,"requestEditor");
    }
    private void postRequest()throws Exception{
        var editor=composeRequest();
        test.runOnMainSync(()->{
            var fields=new java.util.ArrayList<android.view.View>();
            editor.getWindow().getDecorView().addFocusables(fields,android.view.View.FOCUS_FORWARD);
            var input=(android.widget.EditText)fields.stream().filter(v->v instanceof android.widget.EditText).findFirst().orElseThrow();
            input.setText("first client only");
            editor.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
        });
        test.waitForIdleSync();
    }
    private void emptyRequest()throws Exception{
        JSONObject request=call("request",null,false);
        check(request.getString("requestId").isEmpty()&&request.getString("prompt").isEmpty(),"previous session request");
    }
    void mcp()throws Exception{
        try{
            pairLocal(true);
            postRequest();
            var request=call("request",null,false);
            String api=request.getString("api");
            check(api.contains("studio_main")&&api.contains("vr_frame_presented")&&
                !api.contains("请交付完整工程文件")&&!api.contains("JSON 序列化器")&&!api.contains("不要使用游戏框架"),"MCP development guidance");
            check(request.getString("prompt").equals("first client only")&&!request.getString("requestId").isEmpty(),"request");
            call("operate",Protocol.obj("action","state"),true);
            test.press("管理连接");test.press("允许外部 AI 操作");test.press("允许执行");
            test.awaitUi(a.operator::remote,"MCP execute");
            call("operate",Protocol.obj("action","sample","sample","triangle"),false);
            call("operate",Protocol.obj("action","edit","path","main.cpp","old","studio_main(","text","/* mcp */ studio_main("),false);
            check(call("operate",Protocol.obj("action","read","path","main.cpp"),false).getString("text").contains("/* mcp */"),"readback");
            home();call("status",null,true);back();
            call("status",null,false);call("operate",Protocol.obj("action","state"),true);
            check(call("request",null,false).getString("requestId").equals(request.getString("requestId")),"lost on Home");
            test.runOnMainSync(assistant::agentOptions);
            test.press("关闭连接");check(!assistant.connected(),"still open");
            pairLocal(false);emptyRequest();
            postRequest();
            var pending=composeRequest();
            expire();
            test.awaitUi(()->!pending.isShowing(),"expired task dialog");
            pairLocal(false);emptyRequest();
        }finally{test.runOnMainSync(()->{assistant.close();a.finish();});}
    }
    boolean fieldClosed(){
        try{return field(assistant,"wifi")==null;}catch(Exception e){throw new AssertionError(e);}
    }
}
