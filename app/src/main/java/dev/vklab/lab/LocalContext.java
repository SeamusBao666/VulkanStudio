package dev.vklab.lab;

import java.util.List;
import org.json.*;
import static dev.vklab.lab.StudioActions.clip;

/** A short model-facing view. The editor retains the complete console and report. */
final class LocalContext {
    private LocalContext(){}
    private static final int LIMIT=512;
    // The initial snapshot and the live atomic list share a cursor over readable paths.
    // Keep a long first path whole. Never consume the first entry of the next page.
    static JSONObject sources(Project project,int offset){
        var paths=new JSONArray();
        int index=0,bytes=0;
        for(String path:project.files.keySet()){
            if(Project.document(path)||Project.binaryFile(path)||!Project.deviceFileName(path))continue;
            if(index++<offset)continue;
            int size=path.getBytes(java.nio.charset.StandardCharsets.UTF_8).length+3;
            if(paths.length()>0&&(paths.length()>=10||bytes+size>320))
                return Protocol.obj("paths",paths,"next",offset+paths.length());
            paths.put(path);
            bytes+=size;
        }
        return Protocol.obj("paths",paths);
    }
    static String excerpt(String text){
        if(text.length()<=LIMIT)return text;
        int error=text.indexOf("error:");
        int start=error<0?text.length()-LIMIT:Math.max(0,error-96);
        if(start>0&&Character.isLowSurrogate(text.charAt(start)))start--;
        return (start==0?"":"…")+clip(text.substring(start),LIMIT);
    }
    static void limit(JSONObject body)throws JSONException{
        if(body.has("log")){
            String full=body.optString("log");
            if(full.length()>LIMIT){
                if(body.has("next")){
                    String page=clip(full,LIMIT);
                    body.put("next",body.optInt("next")-full.length()+page.length()-1);
                    body.put("log",page);
                }else body.put("log",excerpt(full));
                body.put("logExcerpt",true);
            }
        }
        var report=body.optJSONObject("report");
        if(report==null)return;
        var compact=new JSONObject();
        for(var key:List.of("id","status","executed","exitCode","compileMs"))
            if(report.has(key))compact.put(key,report.get(key));
        var list=report.optJSONArray("diagnostics");
        if(list!=null){
            var selected=new JSONArray();
            for(int pass=0;pass<2;pass++)for(int i=0;i<list.length()&&selected.length()<2;i++){
                var d=list.optJSONObject(i);
                if(d==null)continue;
                boolean error=d.optString("severity",d.optString("kind")).contains("error")||
                    d.optString("message").contains("error:");
                if(error!=(pass==0))continue;
                var item=new JSONObject();
                for(var key:List.of("file","line","column","severity","kind","message")){
                    Object value=d.opt(key);
                    if(value!=null)item.put(key,value instanceof String s?clip(s,160):value);
                }
                selected.put(item);
            }
            compact.put("diagnostics",selected);
            if(selected.length()<list.length())compact.put("diagnosticCount",list.length());
        }
        body.put("report",compact);
    }
}
