package dev.vklab.lab;

import android.app.Instrumentation;
import android.os.Bundle;
import java.util.*;
import org.json.JSONObject;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioAiChecks.check;

/** Disposable project only. The synthetic provider sees native Koog tool receipts. No human input. */
final class TerminalToolChecks {
    private static <T> T ui(Instrumentation test,java.util.concurrent.Callable<T> action)throws Exception{
        var call=new java.util.concurrent.FutureTask<>(action);
        test.runOnMainSync(call);
        return call.get();
    }
    static void run(Instrumentation test,StudioActivity a,Bundle out)throws Exception{
        var commands=List.of(
            obj("action","tools"),obj("action","tools","name","terminal_grep"),
            obj("action","terminal_pwd"),
            obj("action","terminal_tree"),
            obj("action","terminal_grep","text","return"),
            obj("action","terminal_head","path","lines.hpp","limit",1),
            obj("action","terminal_tail","path","lines.hpp","limit",1),
            obj("action","terminal_wc","path","lines.hpp"),
            obj("action","terminal_sort","path","lines.hpp"),
            obj("action","terminal_uniq","path","lines.hpp"),
            obj("action","terminal_diff","path","lines.hpp","to","other.hpp"),
            obj("action","terminal_pipe","text","cat lines.hpp | sort | uniq | wc -l"),
            obj("action","terminal_command","text","grep return main.cpp | head -n 1"),
            obj("action","terminal_cd","path","src"),
            obj("action","terminal_ls"),
            obj("action","terminal_command","text","cat a.cpp"),
            obj("action","terminal_command","text","git status"));
        var expected=List.of("terminal_grep","inputSchema","/","lines.hpp","main.cpp:1:","b\n","c\n","4 4 8","a\na\nb\nc\n",
            "b\na\nc\n","@@","3\n","main.cpp:1:","/src","a.cpp","coded_value","initialized");
        class Script implements ProviderChecks.Reply {
            volatile int step;
            volatile boolean done;
            public boolean simulateDeepSeek(){return true;}
            public String respond(JSONObject r,android.graphics.Bitmap image)throws Exception{
                check(image==null&&!r.has("error")&&!r.toString().contains("notes.md"),"private data");
                if(step>0){
                    var result=r.has("text")?r.optString("text"):r.toString();
                    check(result.contains(expected.get(step-1)),"receipt "+step);
                }
                if(step==1)check(r.getJSONObject("actions").getJSONObject("terminal").has("terminal_grep"),"discovery");
                if(step==2)check(r.getString("tool").equals("terminal")&&r.getString("op").equals("terminal_grep"),"schema");
                if(step<commands.size()){
                    var command=commands.get(step++);
                    if(step>2)command.put("op",command.getString("action")).put("action","terminal");
                    return command.toString();
                }
                done=true;
                return obj("action","done","message","Checked").toString();
            }
        }
        var p=new Project("Atoms "+UUID.randomUUID().toString().substring(0,8),"cpp",
            Map.of("main.cpp","int main(){return 42;}\n","src/a.cpp","int coded_value=835;",
                "lines.hpp","b\na\na\nc\n","other.hpp","b\na\nz\n","notes.md","private fixture")).check();
        var script=new Script();
        ui(test,()->{
            a.loadDraft(p);
            ProviderChecks.begin(a,"查看当前工程的目录、文本和 Git 状态",new StudioOperator.Grant(false,true),script,null);
            return null;
        });
        for(int i=0;i<600&&ui(test,a.operator::active);i++)Thread.sleep(100);
        check(!a.operator.active()&&script.done,"terminal tool #"+script.step);
        out.putString("atoms","PASS 2 discovery + 15 grouped simulated deepseek-flash calls through real Koog and Studio project tools");
        for(String raw:List.of("cat notes.md | wc","cat ../main.cpp | wc","cat main.cpp | sh","cat main.cpp | head; ls",
            "tree | grep a | adb","sh","id","git push","cat main.cpp | grep $HOME","cat main.cpp | wc > file")){
            try{
                var cmd=new TerminalActions().translate(p,obj("text",raw));
                new ProjectFilters(p,"").execute(cmd);
                throw new AssertionError("unexpected pipeline");
            }catch(Exception expectedFailure){}
        }
        var match=new ProjectFilters(p,"").execute(obj("action","terminal_pipe","text","cat lines.hpp | grep 'b|a' | wc -l"));
        check(match.getString("text").equals("0\n"),"quoted pipes");
        out.putString("isolation","PASS private files, traversal, unsupported shell, redirects, quotes and chained commands");
    }
}
