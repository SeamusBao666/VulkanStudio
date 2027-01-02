package dev.vklab.lab;

import android.app.AlertDialog;
import android.os.*;
import android.widget.*;
import java.net.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioAiChecks.*;

/** A local synthetic ACP peer. Real composer, socket, MCP, editor approval, compiler and console. */
final class AcpDeviceChecks {
    private final StudioAiChecks test;
    private final StudioActivity a;
    private final Bundle report;
    private final CodexUiChecks menus;
    private AcpLink link;
    private BufferedReader in;
    private PrintWriter out;
    private URI url;
    private String auth;
    private int seq;

    AcpDeviceChecks(StudioAiChecks test,StudioActivity a,Bundle report)throws Exception{
        this.test=test;this.a=a;this.report=report;
        menus=new CodexUiChecks(test,a,ApiVendor.OPENAI,false);
    }
    private <T>T ui(Callable<T> thunk)throws Exception{
        var f=new FutureTask<T>(thunk);test.runOnMainSync(f);return f.get(10,TimeUnit.SECONDS);
    }
    private JSONObject request(String method)throws Exception{
        report.putString("step",method);
        String raw=in.readLine();
        check(raw!=null&&!raw.contains("NO_TRANSFER_2266"),"ACP EOF or leaked file");
        var frame=new JSONObject(raw);
        check(method.equals(frame.getString("method")),"unexpected ACP method "+frame.optString("method"));
        return frame;
    }
    private void answer(JSONObject frame,JSONObject result)throws Exception{
        out.println(obj("jsonrpc","2.0","id",frame.get("id"),"result",result));
    }
    private JSONObject config(String model){
        var choices=new JSONArray().put(obj("value","default-qa")).put(obj("value","selected-qa"));
        return obj("sessionId","session-qa","models",obj("currentModelId","legacy-qa",
            "availableModels",new JSONArray().put(obj("modelId","legacy-qa"))),"configOptions",new JSONArray()
            .put(obj("id","model","category","model","type","select","currentValue",model,"options",choices)));
    }
    private JSONObject mcp(String method,JSONObject args)throws Exception{
        report.putString("step",method+" "+args.optString("name"));
        String body=obj("jsonrpc","2.0","id","qa"+(++seq),"method",method,"params",args).toString();
        try(var socket=new Socket("127.0.0.1",url.getPort())){
            socket.setSoTimeout(28000);
            String headers="POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:"+url.getPort()+"\r\nAuthorization: "+auth+
                "\r\nContent-Type: application/json\r\nContent-Length: "+body.getBytes(UTF_8).length+"\r\n\r\n";
            socket.getOutputStream().write((headers+body).getBytes(UTF_8));
            var response=new String(socket.getInputStream().readAllBytes(),UTF_8);
            check(response.startsWith("HTTP/1.1 200"),"MCP HTTP");
            return new JSONObject(response.substring(response.indexOf("\r\n\r\n")+4));
        }
    }
    private String call(String name,JSONObject args,boolean ok)throws Exception{
        var result=mcp("tools/call",obj("name",name,"arguments",args)).getJSONObject("result");
        check(result.getBoolean("isError")!=ok,"wrong tool status "+name+" "+result.toString().substring(0,Math.min(230,result.toString().length())));
        return result.getJSONArray("content").getJSONObject(0).getString("text");
    }
    private void bind(JSONObject params)throws Exception{
        check(params.getJSONArray("mcpServers").length()==1,"only vf is authorized");
        var server=params.getJSONArray("mcpServers").getJSONObject(0);
        url=URI.create(server.getString("url"));
        String token=server.getJSONArray("headers").getJSONObject(0).getString("value");
        check(!token.equals(auth),"ticket reused");
        auth=token;
    }
    private JSONArray menu()throws Exception{
        var init=mcp("initialize",obj("protocolVersion","2025-06-18","capabilities",obj(),"clientInfo",obj("name","qa","version","1")));
        check(init.has("result"),"initialize");
        return mcp("tools/list",obj()).getJSONObject("result").getJSONArray("tools");
    }
    private void start(boolean again)throws Exception{
        var panel=menus.panel;
        ui(()->{
            ((EditText)field(panel,"input")).setText("读取当前工程 main.cpp，修改程序并编译运行，核对输出");
            var send=(TextView)field(panel,"send");
            report.putString("admission",send.getTag()+"/"+send.isShown()+"/"+link.ready()+"/"+a.foreground()+"/"+a.operator.active());
            check(send.isShown()&&"SEND".equals(String.valueOf(send.getTag()))&&send.performClick()&&a.operator.active(),"send");
            return null;
        });
        var open=request(again?"session/resume":"session/new");
        var params=open.getJSONObject("params");
        check(AcpLink.CWD.equals(params.getString("cwd"))&&params.getJSONArray("additionalDirectories").length()==0,"roots");
        if(again)check("session-qa".equals(params.getString("sessionId")),"resume");
        bind(params);
        // Same-session resume can omit the config, while the first session must
        // still receive explicit confirmation for a user-chosen model.
        var opened=again?obj():config("default-qa");
        if(!again)opened.getJSONArray("configOptions").getJSONObject(0).remove("options");
        answer(open,opened);
        if(!again){
            var select=request("session/set_config_option");
            check("selected-qa".equals(select.getJSONObject("params").getString("value")),"effective selection");
            answer(select,config("selected-qa"));
        }
        var turn=request("session/prompt");
        PlanBackgroundChecks.awake(test,a,StudioActivity.keepAwake(a),"ACP active");
        var tools=menu();
        report.putInt("menu",tools.length());
        check(tools.toString().contains("\"edit\"")&&tools.toString().contains("\"terminal\""),"editor menu");
        if(again){
            var second=new Project("B"+Long.toHexString(SystemClock.elapsedRealtimeNanos()),"cpp",
                Map.of(Project.ENTRY,"// B\nint main(){return 0;}\n")).check();
            ui(()->{a.open(second.copy());a.ai();return null;});
            check(call("edit",obj("path","main.cpp","old","return 0;","text","return 777;"),false).contains("state")
                &&ui(()->a.current().sameContents(second)),"stale write");
            check(call("state",obj(),true).contains(second.name),"observe B");
            report.putBoolean("stale",true);
        }
        String before=ui(()->a.current().source());
        check(call("read",obj("path","main.cpp"),true).contains("return 0;"),"read");
        String marker=again?"VF_MANUAL_81":"VF_AUTO_81";
        String program="#include <stdio.h>\nint main(){puts(\""+marker+"\");return 0;}\n";
        call("edit",obj("path","main.cpp","old",before,"text",program),true);
        check(ui(()->a.current().source().equals(program)),"edit");
        var run=new FutureTask<String>(()->call("run",obj("capture",0),true));
        new Thread(run,"QA MCP request").start();
        long until=SystemClock.elapsedRealtime()+30000;
        int prompts=0;
        while(!run.isDone()&&SystemClock.elapsedRealtime()<until){
            var dialog=ui(()->a.operator.active()?(AlertDialog)field(field(a.operator,"current"),"confirmation"):null);
            if(dialog!=null){
                check(again&&++prompts==1,"unexpected review");
                ui(()->{
                    var msg=(TextView)dialog.findViewById(android.R.id.message);
                    check(dialog.isShowing()&&msg.getText().toString().contains(a.current().name)&&
                        msg.getText().toString().contains(a.getString(R.string.agent_draft_build))&&
                        a.current().source().equals(program),"fixture scope");
                    check(dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick(),"QA run review");
                    return null;
                });
            }
            Thread.sleep(40);
        }
        check(run.get(1,TimeUnit.SECONDS).contains(marker)&&prompts==(again?1:0),"compiled run");
        report.putInt(again?"manualPrompts":"autoPrompts",prompts);
        report.putBoolean(again?"runB":"runA",true);
        String done="fixture-"+marker;
        out.println(obj("jsonrpc","2.0","method","session/update","params",obj("sessionId","session-qa","update",
            obj("sessionUpdate","agent_message_chunk","content",obj("type","text","text",done)))));
        answer(turn,obj("stopReason","end_turn"));
        test.awaitUi(()->!a.operator.active(),"finish");
        PlanBackgroundChecks.awake(test,a,false,"ACP idle");
        check(ui(()->CodexUiChecks.text(((ChatFeed)field(panel,"feed")).view).contains(done)),"final text");
        if(!again){
            check(ui(a.operator::canUndo),"undo enabled");
            ui(()->{a.operator.undo();a.ai();return null;});
            test.awaitUi(()->a.current().source().equals(before),"undo");
            report.putBoolean("undo",true);
        }
    }
    private static final String WEB_SESSION="session-web-qa";
    private String page(String name,JSONObject args,String project)throws Exception{
        var result=mcp("tools/call",obj("name",name,"arguments",args)).getJSONObject("result");
        var blocks=result.getJSONArray("content");
        check(!result.getBoolean("isError")&&blocks.length()==2,"offline browser result "+name);
        String text=blocks.getJSONObject(0).getString("text");
        var details=new JSONObject(text);
        var image=blocks.getJSONObject(1);
        check(!text.contains(project)&&!text.contains("VF_MANUAL_81")&&details.getBoolean("untrusted")&&
            "image".equals(image.getString("type"))&&"image/png".equals(image.getString("mimeType"))&&
            image.getString("data").startsWith("iVBOR"),"isolated demo frame");
        return details.getString("deviceFrame");
    }
    private void browserOnly(String original)throws Exception{
        var before=ui(()->a.current().copy());
        var panel=menus.panel;
        ui(()->{
            ((EditText)field(panel,"input")).setText("网页自测");
            var send=(TextView)field(panel,"send");
            check(send.isShown()&&"SEND".equals(String.valueOf(send.getTag()))&&send.performClick()&&a.operator.active(),"browser send");
            return null;
        });
        var open=request("session/new");
        var params=open.getJSONObject("params");
        check(!params.has("sessionId")&&AcpLink.CWD.equals(params.getString("cwd"))&&
            params.getJSONArray("additionalDirectories").length()==0,"fresh demo roots");
        bind(params);
        answer(open,config("default-qa").put("sessionId",WEB_SESSION));
        var choose=request("session/set_config_option");
        var selection=choose.getJSONObject("params");
        check(WEB_SESSION.equals(selection.getString("sessionId"))&&
            "selected-qa".equals(selection.getString("value")),"preserve explicit browser model");
        answer(choose,config("selected-qa").put("sessionId",WEB_SESSION));
        report.putBoolean("browserSelection",true);
        var turn=request("session/prompt");
        var input=turn.getJSONObject("params");
        var blocks=input.getJSONArray("prompt");
        check(WEB_SESSION.equals(input.getString("sessionId"))&&blocks.length()==1,"browser session only");
        String text=blocks.getJSONObject(0).getString("text");
        check(text.contains("网页自测")&&!text.contains(original)&&!text.contains(before.name)&&
            !text.contains("VF_AUTO_81")&&!text.contains("VF_MANUAL_81")&&!text.contains("main.cpp")&&
            !text.contains("读取当前工程")&&!text.contains("session-qa"),"project or history leaked into demo");
        var tools=menu();
        var names=new HashSet<String>();
        for(int i=0;i<tools.length();i++)check(names.add(tools.getJSONObject(i).getString("name")),"duplicate browser tool");
        check(names.equals(Set.of("ask_user","browser_open","browser_navigate","browser_reload","browser_bookmarks",
            "browser_tabs","browser_window","browser_view","browser_click","browser_type","browser_scroll","browser_key")),
            "unexpected browser-only projection "+names);
        report.putInt("browserMenu",names.size());
        for(String name:List.of("state","read","edit","run","terminal")){
            var args=switch(name){
                case "read"->obj("path",Project.ENTRY);
                case "edit"->obj("path",Project.ENTRY,"old","VF_MANUAL_81","text","LEAKED_EDIT");
                case "terminal"->obj("op","terminal_pwd");
                default->obj();
            };
            var denied=mcp("tools/call",obj("name",name,"arguments",args));
            check(denied.getJSONObject("error").getInt("code")==-32602,"accepted unadvertised tool "+name);
        }
        // BrowserWindow serves this address exclusively from the bundled demo.
        String frame=page("browser_open",obj("url",BrowserWindow.DEMO),before.name);
        check(!frame.isBlank()&&!frame.equals(page("browser_view",obj(),before.name)),"fresh demo frame");
        call("browser_window",obj("target","strip"),true);
        String done="VF_BROWSER_ONLY";
        out.println(obj("jsonrpc","2.0","method","session/update","params",obj("sessionId",WEB_SESSION,"update",
            obj("sessionUpdate","agent_message_chunk","content",obj("type","text","text",done)))));
        answer(turn,obj("stopReason","end_turn"));
        test.awaitUi(()->!a.operator.active(),"demo finish");
        check(ui(()->a.current().sameContents(before)&&a.current().name.equals(before.name)&&
            CodexUiChecks.text(((ChatFeed)field(panel,"feed")).view).contains(done)),"demo mutated project or missing reply");
        PlanBackgroundChecks.awake(test,a,false,"ACP browser idle");
        check(!link.resumeProject&&link.session.sessionId().equals(WEB_SESSION),"demo cannot be resumed as a project");
        report.putBoolean("browserOnly",true);
    }
    void run()throws Exception{
        var first=new Project("A"+Long.toHexString(SystemClock.elapsedRealtimeNanos()),"cpp",
            Map.of(Project.ENTRY,"// A\nint main(){return 0;}\n","private.md","NO_TRANSFER_2266")).check();
        ui(()->{a.loadDraft(first);a.ai();return null;});test.waitForIdleSync();
        var panel=menus.panel;
        Approval previous=a.approvalMode();
        link=new AcpWizardChecks(test,a,report,menus).run();
        String command=link.command(a);
        check(!command.contains(link.pin)&&command.contains(AgySetup.SHA)&&command.contains("--sandbox"),"pairing command");
        var lib=NativeTools.installed(a,a.getPackageName());
        report.putBoolean("sharedTools",lib!=null);
        check((lib!=null)==command.contains("libvfrg.so"),"optional CLI path");
        if(lib!=null){
            var testRg=new ProcessBuilder(lib.resolve("libvfrg.so").toString(),"--version");
            testRg.environment().clear();testRg.environment().put("LD_LIBRARY_PATH",lib.toString());
            var child=testRg.start();
            check(child.waitFor(3,TimeUnit.SECONDS)&&child.exitValue()==0&&
                new String(child.getInputStream().readAllBytes(),UTF_8).contains("ripgrep 16."),"shared rg");
        }
        try(var connection=link;var socket=new Socket("127.0.0.1",link.listener.getLocalPort());var ctl=new Socket("127.0.0.1",link.listener.getLocalPort())){
            socket.setSoTimeout(14000);
            in=new BufferedReader(new InputStreamReader(socket.getInputStream(),UTF_8));
            out=new PrintWriter(new OutputStreamWriter(socket.getOutputStream(),UTF_8),true);
            out.println("VF87 "+link.pin);
            var challenge=in.readLine();
            check(challenge!=null&&command.contains(TermuxPackage.digest(challenge.getBytes(UTF_8))),
                "local port proof");
            new PrintWriter(new OutputStreamWriter(ctl.getOutputStream(),UTF_8),true).println("REPORT "+challenge);
            out.println("START");check("OK START".equals(in.readLine()),"setup phase");
            answer(request("initialize"),obj("protocolVersion",1,"agentInfo",obj("name","Antigravity ACP Server","version","1.6.7"),
                "agentCapabilities",obj("promptCapabilities",obj("image",true),"mcpCapabilities",obj("http",true),"sessionCapabilities",obj("resume",obj(),"additionalDirectories",obj()))));
            var discovery=request("session/new");
            check(discovery.getJSONObject("params").getJSONArray("mcpServers").length()==0,"discovery has no grant");
            // Open with no model, then publish the account catalog on its own frame.
            // No permissions or tools are attached until a real editor task starts.
            out.println(obj("jsonrpc","2.0","method","session/update","params",obj("sessionId","discovery-qa",
                "update",obj("sessionUpdate","current_mode_update","currentModeId","default"))));
            answer(discovery,obj("sessionId","discovery-qa","configOptions",new JSONArray()));
            test.awaitUi(()->link.ready()&&link.chosen.isEmpty(),"undeclared default");
            out.println(obj("jsonrpc","2.0","method","session/update","params",obj("sessionId","discovery-qa",
                "update",config("selected-qa").put("sessionUpdate","config_option_update"))));
            test.awaitUi(()->"selected-qa".equals(link.chosen),"modern selector wins over legacy");
            out.println(obj("jsonrpc","2.0","method","session/update","params",obj("sessionId","discovery-qa",
                "update",config("default-qa").put("sessionUpdate","config_option_update"))));
            report.putBoolean("modernCatalog",true);
            report.putBoolean("delayedCatalog",true);
            var acp=(AcpPanel)field(panel,"acp");
            test.awaitUi(()->acp.ready()&&"default-qa".equals(acp.label())&&a.hasWindowFocus(),"wizard to model");
            test.waitForIdleSync();
            menus.ui.click("modelPicker");
            var picker=(AlertDialog)field(acp,"dialog");
            ui(()->{var list=picker.getListView();check(list.getCount()==2&&list.performItemClick(list.getChildAt(1),1,1),"select");return null;});
            test.waitForIdleSync();
            check(acp.ready()&&"selected-qa".equals(acp.label()),"real picker");
            menus.ui.chooseApproval(Approval.AUTO);
            start(false);
            menus.ui.chooseApproval(Approval.MANUAL);
            start(true);
            report.putBoolean("continued",true);
            menus.ui.chooseApproval(Approval.AUTO);
            browserOnly(first.name);
            out.println(obj("jsonrpc","2.0","method","session/update","params",obj("sessionId",WEB_SESSION,
                "update",obj("sessionUpdate","config_option_update","configOptions",config("default-qa").getJSONArray("configOptions")))));
            test.awaitUi(()->!link.ready(),"unsolicited model change");
            check(link.client.failure() instanceof AcpClient.ModelChanged&&!a.operator.active(),"fail closed");
            report.putBoolean("downgradeStopped",true);
            test.waitForIdleSync();
            menus.ui.click("modePicker");menus.option("Agent · ADK");
            test.waitForIdleSync();
            check(!acp.selected&&!a.getSharedPreferences("agent_driver",0).getBoolean("agy_selected",false),
                "driver preference survived explicit switch");
            report.putBoolean("wizardExit",true);
        }finally{
            if(!a.operator.active()&&a.approvalMode()!=previous)menus.ui.chooseApproval(previous);
        }
    }
}
