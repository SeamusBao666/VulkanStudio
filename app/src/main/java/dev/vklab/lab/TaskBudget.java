package dev.vklab.lab;

import android.os.SystemClock;
import org.json.JSONObject;
import java.util.*;
import static dev.vklab.lab.AgentLimits.Option.*;
import static dev.vklab.lab.Protocol.obj;

/** Main-thread counters. Owning a budget never grants permission to act. */
final class TaskBudget {
    final AgentLimits limits;
    private final long start=SystemClock.elapsedRealtime();
    private static final Set<String> OBSERVATIONS=Set.of("web_search","web_fetch","skill_list","skill_read","read","find","list","stat",
        "selection","input","state","execution_status","samples","tools","help","log","projects","capabilities","recall","sdk_list","sdk_search","sdk_read");
    // Allocate fingerprints only for users who explicitly saved this old guard.
    private final Map<String,Integer> observations=new LinkedHashMap<>();
    private int steps,runs,errors,images;
    private long characters;
    TaskBudget(AgentLimits limits){this.limits=limits;}

    int steps(){return steps;}
    boolean expired(){return timedOut(SystemClock.elapsedRealtime()-start);}
    boolean timedOut(long elapsedMillis){return limits.reached(MINUTES,elapsedMillis/60000);}
    boolean canRun(){return !expired()&&!limits.reached(RUNS,runs);}
    void startedRun(){runs++;}
    Integer runsRemaining(){return limits.get(RUNS)==0?null:Math.max(0,limits.get(RUNS)-runs);}
    String runDenial(){
        if(expired())return "已到任务时长上限";
        return limits.reached(RUNS,runs)?"已用完 "+limits.get(RUNS)+" 次运行机会":"任务已失效";
    }
    String beginStep(){
        if(expired())return "已到任务时长上限";
        if(limits.reached(STEPS,steps))return "已到 "+steps+" 步任务上限";
        steps++;
        return null;
    }
    String failed(){return limits.reached(ERRORS,++errors)?"连续 "+errors+" 次指令失败":null;}
    void succeeded(){errors=0;}
    void changed(){observations.clear();}
    String externalResult(String op,JSONObject command,JSONObject result,boolean running){
        succeeded();
        if(limits.get(REPEATS)==0||running&&(op.equals("state")||op.equals("log")||op.equals("execution_status")))return null;
        if(!OBSERVATIONS.contains(op)){
            if(!op.equals("ui_list"))changed();
            return null;
        }
        var args=new TreeMap<String,Object>();
        if(command!=null)for(var it=command.keys();it.hasNext();){
            var key=it.next();
            if(!"message".equals(key))args.put(key,command.opt(key));
        }
        String key=Protocol.hash(op+args+Protocol.hash(result.toString()));
        if(observations.size()>=512&&!observations.containsKey(key))
            observations.remove(observations.keySet().iterator().next());
        if(limits.reached(REPEATS,observations.merge(key,1,Integer::sum)))
            return "同一查询已 "+limits.get(REPEATS)+" 次返回相同结果";
        return null;
    }
    boolean beginImage(){
        if(limits.reached(IMAGES,images))return false;
        images++;
        return true;
    }
    // The provider worker charges the rendered text once. Images are counted separately.
    synchronized void chargeInput(long length)throws java.io.IOException{
        if(length<0)throw new IllegalArgumentException("negative length");
        long allowed=limits.get(CHARS)*10000L;
        if(allowed>0&&length>allowed-characters)
            throw new java.io.IOException("本轮累计输入将超过 "+limits.get(CHARS)+" 万字符，已保留进度");
        characters+=length;
    }
    synchronized JSONObject agentState(){
        var snapshot=state();
        try{return snapshot.put("imagesUsed",images).put("imageLimit",limits.get(IMAGES))
            .put("charsUsed",characters).put("charLimit",limits.get(CHARS)*10000L);}
        catch(org.json.JSONException impossible){throw new IllegalStateException(impossible);}
    }
    JSONObject state(){
        return obj("stepsUsed",steps,"stepLimit",limits.get(STEPS),"runsUsed",runs,"runLimit",limits.get(RUNS),
            "minuteLimit",limits.get(MINUTES),"errorLimit",limits.get(ERRORS),"repeatLimit",limits.get(REPEATS));
    }
}
