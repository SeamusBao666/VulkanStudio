package dev.vklab.lab;

import android.os.SystemClock;
import org.json.JSONObject;
import static dev.vklab.lab.AgentLimits.Option.*;
import static dev.vklab.lab.Protocol.obj;

/** Main-thread counters. Owning a budget never grants permission to act. */
final class TaskBudget {
    final AgentLimits limits;
    private final long start=SystemClock.elapsedRealtime();
    private final OperatorContext.Observations observations=new OperatorContext.Observations();
    private int steps,runs,errors,images;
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
    // Built-in requests already check repeated observations in OperatorContext.add().
    String externalResult(String op,JSONObject command,JSONObject result,boolean building){
        succeeded();
        // Compiles may take several polls without a new log line. AppFunctions has no separate status endpoint.
        if(building&&(op.equals("state")||op.equals("log")))return null;
        if(!OperatorContext.OBSERVATIONS.contains(op)){
            if(!op.equals("ui_list"))changed();
            return null;
        }
        if(limits.get(REPEATS)>0&&limits.reached(REPEATS,observations.record(op,command,result)))
            return "同一查询已 "+limits.get(REPEATS)+" 次返回相同结果";
        return null;
    }
    boolean beginImage(){
        if(limits.reached(IMAGES,images))return false;
        images++;
        return true;
    }
    JSONObject agentState(){
        var snapshot=state();
        try{return snapshot.put("imagesUsed",images).put("imageLimit",limits.get(IMAGES));}
        catch(org.json.JSONException impossible){throw new IllegalStateException(impossible);}
    }
    JSONObject state(){
        return obj("stepsUsed",steps,"stepLimit",limits.get(STEPS),"runsUsed",runs,"runLimit",limits.get(RUNS),
            "minuteLimit",limits.get(MINUTES),"errorLimit",limits.get(ERRORS),"repeatLimit",limits.get(REPEATS));
    }
}
