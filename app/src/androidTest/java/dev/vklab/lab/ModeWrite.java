package dev.vklab.lab;

import android.os.Bundle;
import java.nio.file.Files;
import org.json.JSONObject;
import static dev.vklab.lab.StudioAiChecks.check;

/** A disposable project only. Requires the normal write policy and a real compiler result. */
final class ModeWrite {
    static final String SOURCE="#include <stdio.h>\nint main(){puts(\"VF_MODE_731\");return 0;}\n";
    static final String SCRIPT="text(await tools.exec_command({cmd:"+
        JSONObject.quote("printf '%s\\n' '#include <stdio.h>' 'int main(){puts(\"VF_MODE_731\");return 0;}' >main.cpp && /system/bin/cat main.cpp")+
        ",shell:'/system/bin/sh',login:false}));";
    static boolean current(StudioActivity a){
        var files=a.current().files;
        return files.size()==1&&SOURCE.strip().equals(files.getOrDefault(Project.ENTRY,"").strip());
    }
    static void receipt(String sent,String call)throws Exception{
        var input=new JSONObject(sent).getJSONArray("input");
        int count=0;
        for(int i=0;i<input.length();i++){
            var item=input.getJSONObject(i);
            if("custom_tool_call_output".equals(item.opt("type"))&&call.equals(item.opt("call_id"))){
                String out=item.getString("output");
                check(out.contains("VF_MODE_731")&&out.contains("include <stdio.h>"),"missing output");
                count++;
            }
        }
        check(count==1,"receipt count");
    }
    static void ready(StudioAiChecks test,StudioActivity a,String name,String sent,String call)throws Exception{
        receipt(sent,call);
        var file=a.getFileStreamPath("work.json");
        var marker=a.getSharedPreferences("qa_interrupt",0);
        check(file.isFile()&&marker.edit().putString("name",name).putLong("stamp",file.lastModified())
            .putString("draft",Protocol.hash(new String(Files.readAllBytes(file.toPath()),java.nio.charset.StandardCharsets.UTF_8))).putInt("pid",android.os.Process.myPid()).commit(),
            "durable marker");
        var status=new Bundle();status.putBoolean("publishedWhilePending",true);
        test.sendStatus(1,status);
        Thread.sleep(15000);
        throw new AssertionError("interrupt not observed");
    }
    static void recover(StudioAiChecks test,StudioActivity a,Bundle result)throws Exception{
        var marker=a.getSharedPreferences("qa_interrupt",0);
        var file=a.getFileStreamPath("work.json");
        int original=marker.getInt("pid",-1);
        check(original>0&&android.os.Process.myPid()!=original,"same process");
        check(!a.getSharedPreferences("runtime_session",0).contains("thread"),"incomplete session persisted");
        Thread.sleep(1000);
        test.runOnMainSync(()->{
            check(!a.operator.active()&&current(a)&&a.current().name.equals(marker.getString("name","")),"draft");
        });
        check(file.lastModified()==marker.getLong("stamp",0)&&
            Protocol.hash(new String(Files.readAllBytes(file.toPath()),java.nio.charset.StandardCharsets.UTF_8)).equals(marker.getString("draft","")),"draft republished");
        result.putBoolean("newProcess",true);result.putBoolean("draftUnchanged",true);
        result.putBoolean("noAutoRestart",true);
    }
}
