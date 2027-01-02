package dev.vklab.lab;

import android.os.Handler;
import java.util.*;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;

/** Run with the existing tools/test_agent.py JVM fixtures. No device or model. */
public final class LocalAtomicChecks {
    private static void require(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args)throws Exception{
        long ample=6L<<30,threshold=200L<<20;
        require(LocalLlama.resourceProblem(ample,threshold,false,-1,true)==null);
        require(LocalLlama.resourceProblem(ample,threshold,false,2,true)==null);
        require(LocalLlama.resourceProblem(ample,threshold,false,3,false).contains("过热"));
        require(LocalLlama.resourceProblem(ample,threshold,true,0,false).contains("内存"));
        require(LocalLlama.resourceProblem(threshold,threshold,false,0,false).contains("内存"));
        require(LocalLlama.resourceProblem(3L<<30,threshold,false,0,true).contains("内存"));
        require(LocalLlama.resourceProblem(3L<<30,threshold,false,0,false)==null);
        var rows=new JSONArray();
        for(int i=0;i<80;i++)rows.put(obj("user","第"+i+"轮","assistant","历史内容".repeat(80)));
        var attachment=obj("activeFile","main.cpp","log","keep me");
        for(int window:List.of(4096,8192)){
            var packet=obj("task","continue","attachments",attachment);
            LocalContext.addHistory(packet,rows,window);
            var recent=packet.getJSONArray("history");
            require(recent.length()>0&&recent.length()+packet.getInt("historyOmitted")==rows.length());
            require(recent.getJSONObject(recent.length()-1).getString("user").equals("第79轮"));
            require(recent.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=window/4);
            String large="任务".repeat(window);
            var full=obj("task",large,"attachments",attachment);
            LocalContext.addHistory(full,rows,window);
            require(!full.has("history")&&full.getInt("historyOmitted")==rows.length());
            require(full.getString("task").equals(large)&&full.getJSONObject("attachments")==attachment);
        }
        require(rows.getJSONObject(79).getString("assistant").equals("历史内容".repeat(80)));
        var files=new LinkedHashMap<String,String>();
        String longPath=("目录".repeat(31)+"/").repeat(3)+"a.cpp";
        files.put("private.md",""); files.put(".agents/skills/x/n.txt","");files.put("mesh.glb","");
        files.put("../private.cpp",""); files.put(longPath,""); files.put("数学/计算器/unit.hpp","");
        for(int i=0;i<24;i++)files.put("nested/rate_"+i+".cpp","");
        var project=new Project("测试","cpp",files,List.of("directory"));
        var listed=new ArrayList<String>();
        for(int offset=0;;){
            var page=LocalContext.sources(project,offset);
            var paths=page.getJSONArray("paths");
            require(paths.length()>0&&paths.length()<=10);
            for(int i=0;i<paths.length();i++)listed.add(paths.getString(i));
            if(!page.has("next"))break;
            require(page.getInt("next")==listed.size());
            offset=listed.size();
        }
        require(listed.equals(new ArrayList<>(files.keySet()).subList(4,files.size())));
        require(LocalContext.sources(project,listed.size()).getJSONArray("paths").length()==0);
        var other=new Project("切换","cpp",Map.of("other.cpp",""));
        require(LocalContext.sources(other,0).getJSONArray("paths").getString(0).equals("other.cpp"));
        var actions=new ArrayList<String>();
        var offsets=new ArrayList<Integer>();
        try(var task=new TaskActions(new Handler(),(command,pending)->{
            actions.add(command.optString("action"));
            if(command.has("offset"))offsets.add(command.optInt("offset"));
            pending.json(obj("accepted",true));
        },(details,png)->true,()->false,null,LocalContext.Budget.coding(4096))){
            require(task.definitions().stream().map(AgentDriver.Definition::name).collect(
                java.util.stream.Collectors.toSet()).equals(Set.of("list","read","edit","build","log","run")));
            var readSchema=task.menu().describe("read").getJSONObject("inputSchema").getJSONObject("properties");
            require(readSchema.has("path")&&readSchema.has("offset")&&readSchema.length()==2);
            require(task.call("run",obj("capture",0).toString()).error());
            var edit=obj("path","main.cpp","old","anser","text","answer");
            require(!task.call("list","{}").error());
            require(task.call("read","{}").content().contains("list"));
            require(!task.call("log","{}").error());
            require(!task.call("read","{\"path\":\"main.cpp\"}").error());
            require(!task.call("read",obj("path","main.cpp","offset",1800).toString()).error());
            require(!task.call("list",obj("offset",10).toString()).error());
            require(task.call("list",obj("offset",-1).toString()).error());
            require(offsets.equals(List.of(1800,10)));
            require(task.call("read",obj("path","main.cpp","offset",-1).toString()).error());
            require(task.call("read",obj("path","main.cpp","line",2).toString()).error());
            require(task.call("log",obj("offset",0).toString()).error());
            require(!task.call("edit",edit.toString()).error());
            require(!task.call("build","{}").error());
            require(!task.call("run","{}").error());
            require(task.call("log","{\"action\":\"run\"}").error());
            require(task.call("edit",edit.put("then","run").toString()).error());
            require(task.call("write","{\"path\":\"main.cpp\",\"text\":\"\"}").error());
            require(actions.equals(List.of("list","log","read","read","list","edit","build","run")));
        }
        try(var task=new TaskActions(new Handler(),(command,pending)->pending.json(obj("accepted",true)),
            (details,png)->true,()->false,null,LocalContext.Budget.coding(8192))){
            require(task.definitions().stream().map(AgentDriver.Definition::name).collect(
                java.util.stream.Collectors.toSet()).equals(Set.of("state","list","samples","read","find","edit","write","build","log","run","execution_status")));
            require(!task.call("run",obj("capture",0).toString()).error());
            require(task.call("workspace",obj("op","new","name","Example").toString()).error());
            require(!task.call("list",obj("offset",1).toString()).error());
            require(!task.call("state","{}").error());
            require(!task.call("samples",obj("sample","openxr","path","main.cpp","offset",0).toString()).error());
            require(task.call("samples",obj("path","main.cpp").toString()).error());
            require(task.call("sample",obj("sample","openxr").toString()).error());
            require(!task.call("read",obj("path","main.cpp","offset",1800,"limit",512).toString()).error());
            require(!task.call("read",obj("path","main.cpp","line",2,"limit",512).toString()).error());
            require(task.call("read",obj("path","main.cpp","line",2,"offset",1).toString()).error());
            require(!task.call("log",obj("offset",0,"limit",512).toString()).error());
        }
        for(var engine:AgentDriver.Engine.values())require(engine.supports("LOCAL")==(engine==AgentDriver.Engine.ADK));
        var diagnostics=new JSONArray();
        for(int i=0;i<12;i++)diagnostics.put(obj("severity","warning","message","notice "+"x".repeat(200)));
        diagnostics.put(obj("severity","error","file","main.cpp","line",6,"message","unknown identifier"));
        var report=obj("exitCode",1,"diagnostics",diagnostics);
        var log="notice ".repeat(270)+"error: unknown identifier\n"+"tail ".repeat(580);
        var receipt=obj("report",report,"log",log);
        LocalContext.Budget.FULL.limitReceipt("run",receipt);
        LocalContext.Budget.coding(4096).limitReceipt("read",receipt);
        require(receipt.getString("log").equals(log)&&receipt.getJSONObject("report")==report);
        LocalContext.Budget.coding(4096).limitReceipt("run",obj("result",receipt));
        require(receipt.getString("log").length()<520&&receipt.getString("log").contains("error:"));
        require(receipt.getJSONObject("report").getJSONArray("diagnostics").getJSONObject(0).getInt("line")==6);
        require(receipt.getJSONObject("report").getJSONArray("diagnostics").length()==2);
        require(report.getJSONArray("diagnostics").length()==13);
        var page=obj("log",log,"next",log.length()+1000);
        LocalContext.Budget.coding(8192).limitReceipt("log",page);
        require(page.getInt("next")==1512);
        System.out.println("PASS source discovery, six and eleven bound tools, read paging, bounded history, injected/hidden arguments, LOCAL driver matrix and bounded logs");
        System.exit(0);
    }
}
