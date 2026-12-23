package dev.vklab.lab;

import org.json.*;
import java.util.*;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioActions.clip;

/** One task's model context. UI transcript and encrypted history have independent lifetimes. */
final class OperatorContext {
    static final Set<String> OBSERVATIONS=Set.of("skill_list","skill_read","read","find","list","stat","selection","input",
        "state","samples","tools","help","log","projects","capabilities","recall","sdk_list","sdk_search","sdk_read");
    private final List<JSONObject> steps=new ArrayList<>();
    static final class Observations {
        // Only keep fingerprints, never an external caller's source or UI transcript.
        private final Map<String,Integer> seen=new LinkedHashMap<>();
        void clear(){seen.clear();}
        int record(String op,JSONObject cmd,JSONObject result){
            if(!OBSERVATIONS.contains(op)||result.has("error"))return 0;
            String key=Protocol.hash(op+args(cmd)+Protocol.hash(result.toString()));
            if(seen.size()>=512&&!seen.containsKey(key))seen.remove(seen.keySet().iterator().next());
            return seen.merge(key,1,Integer::sum);
        }
    }
    private final Observations repeats=new Observations();
    private final int repeatLimit;
    OperatorContext(){this(AgentLimits.Option.REPEATS.initial);}
    OperatorContext(int repeatLimit){this.repeatLimit=repeatLimit;}
    private final LinkedHashSet<String> changes=new LinkedHashSet<>();
    private String lastRun="";
    private String lastLog="";
    void invalidate(){
        repeats.clear();
        lastLog="";
        for(int i=0;i<steps.size();i++){
            var row=steps.get(i);
            if(Set.of("skill_list","skill_read","read","find","stat","list","selection","input","log","run","play","diff").contains(row.optString("action")))
                steps.set(i,summary(row,true));
        }
    }
    void userUpdate(){repeats.clear();}
    void changed(String path){
        if(!path.isBlank())changes.add(clip(path,96));
        invalidate();
    }
    void switchProject(){
        steps.clear();changes.clear();invalidate();lastRun="";
    }
    String checkpoint(){
        String paths=clip(String.join("、",changes),380);
        return (paths.isEmpty()?"":"\n已操作："+paths)+(lastRun.isEmpty()?"":"\n上次运行："+lastRun);
    }
    static JSONObject command(JSONObject raw){
        var args=new LinkedHashMap<String,Object>();
        for(var keys=raw.keys();keys.hasNext();){
            String key=keys.next();
            if(key.equals("message")&&!raw.optString("action").equals("ask_user"))continue;
            Object v=raw.opt(key);
            args.put(key,v instanceof String text?clip(text,240):v);
        }
        return new JSONObject(args);
    }
    private static JSONObject summary(JSONObject row,boolean obsolete){
        var cmd=row.optJSONObject("command");
        String op=row.optString("action");
        if(cmd==null)return row;
        var result=row.optJSONObject("result");
        String where=cmd.optString("path",cmd.optString("name",cmd.optString("target")));
        String status=result==null?row.optString("status"):result.optString("error",result.optString("status","ok"));
        return obj("action",op,"path",where.isEmpty()?null:where,"status",obsolete?"outdated":clip(status,100));
    }
    private static JSONObject compactOutput(JSONObject original){
        if(original.has("next"))return original;
        JSONObject out=obj();
        JSONObject report=original.optJSONObject("report");
        if(report!=null){
            JSONArray ds=report.optJSONArray("diagnostics"),errors=new JSONArray();
            for(int i=0;ds!=null&&i<Math.min(4,ds.length());i++){
                JSONObject d=ds.optJSONObject(i);
                if(d!=null)errors.put(obj("file",clip(d.optString("file"),160),"line",d.optInt("line"),
                    "column",d.optInt("column"),"message",clip(d.optString("message"),320)));
            }
            out=obj("report",obj("status",report.opt("status"),"exitCode",report.opt("exitCode"),
                "diagnostics",errors,"compileMs",report.opt("compileMs"),"message",clip(report.optString("message"),240)));
        }
        String log=original.optString("log");
        try{
            if(log.length()>1000){
                int start=log.length()-680;
                if(Character.isLowSurrogate(log.charAt(start)))start++;
                log=clip(log,260)+"\n…\n"+log.substring(start);
                out.put("truncated",true);
            }
            out.put("log",log);
        }catch(JSONException impossible){throw new IllegalStateException(impossible);}
        return out;
    }
    // Repeated observations with an identical result cannot make progress. A changed
    // file, a new log or new instructions permit the same request again.
    boolean add(String op,JSONObject cmd,JSONObject result){
        if(repeatLimit>0){
            int count=repeats.record(op,cmd,result);
            if(count>=repeatLimit)return false;
            if(count>=2)result=obj("unchanged",true,"note","第 "+count+" 次相同结果。请使用已有信息或缩小范围，第 "+repeatLimit+" 次将停止任务");
        }
        if(op.equals("run")||op.equals("play")||op.equals("log")){
            JSONObject nested=result.optJSONObject("result");
            var out=nested!=null?nested:result;
            if(out.has("log")&&!out.has("next")){
                String hash=Protocol.hash(out.toString());
                JSONObject compact=compactOutput(out);
                if(op.equals("log")&&hash.equals(lastLog)&&!steps.isEmpty()&&
                        Set.of("run","log").contains(steps.get(steps.size()-1).optString("action")))
                    compact=obj("unchanged",true,"note","同上次输出。用 log(offset,limit) 获取细节");
                lastLog=hash;
                if(!op.equals("log")){
                    var report=out.optJSONObject("report");
                    lastRun=report==null?"已试跑":report.optString("status","已试跑")+
                        (report.has("exitCode")?" exit="+report.optInt("exitCode"):"");
                }
                if(nested==null)result=compact;
                else try{result.put("result",compact);}catch(JSONException impossible){throw new IllegalStateException(impossible);}
            }
        }
        if(steps.size()>=10)steps.remove(0);
        steps.add(obj("action",op,"command",cmd,"result",result));
        return true;
    }
    private static Map<String,Object> args(JSONObject cmd){
        Map<String,Object> map=new TreeMap<>();
        if(cmd!=null)for(var i=cmd.keys();i.hasNext();){String k=i.next();map.put(k,cmd.opt(k));}
        return map;
    }
    JSONArray packet(){
        int budget=3600;
        var kept=new ArrayDeque<JSONObject>();
        for(int i=steps.size()-1;i>=0&&kept.size()<10;i--){
            var row=steps.get(i);
            if(i!=steps.size()-1){
                int size=row.toString().length();
                if(size>budget||kept.size()>=4)row=summary(row,false);
                budget-=row.toString().length();
            }
            kept.addFirst(row);
        }
        return new JSONArray(kept);
    }
}
