package dev.vklab.lab;

import java.io.IOException;
import java.util.*;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;

/**
 * One signed component connection and one editor turn. The two independent
 * transcripts meet here. Neither a script, a tool name nor an HTTP request
 * creates an editor grant. The editor still checks its own policy at use.
 */
final class CliMcpBindings {
    // Export the same scoped schema as the editor. MCP hints describe a menu item,
    // never a grant. Mixed groups and scoped aliases keep conservative hints.
    static JSONArray tools(List<AgentDriver.Definition> menu)throws JSONException{
        var definitions=new JSONArray();
        for(var d:menu){
            var annotations=StudioActionSchema.available(d.name(),false)?
                StudioActionSchema.tool(d.name(),false).getJSONObject("annotations"):
                obj("readOnlyHint",false,"openWorldHint",true);
            definitions.put(obj("name",d.name(),"description",d.description(),
                "inputSchema",new JSONObject(d.inputSchema()),"annotations",annotations));
        }
        return definitions;
    }
    private record Origin(String call,String thread,String turn,String name,JSONObject args){}
    private record Started(String turn,String name,JSONObject args){}
    private final Map<String,Origin> origins=new HashMap<>();
    private final Set<String> outer=new HashSet<>(),used=new HashSet<>();
    private final Set<String> direct=new HashSet<>();
    private final Map<String,Started> live=new HashMap<>();
    private String session;

    // Only fresh, fully validated model outputs. No transcript or request replay.
    void register(String item,String call,String thread,String turn)throws IOException{
        register(item,call,thread,turn,null,null);
    }
    void register(String item,String call,String thread,String turn,String name,JSONObject args)throws IOException{
        if(item.isBlank()||call.isBlank()||thread==null||thread.isBlank()||turn==null||turn.isBlank()||
            !outer.add(call)||origins.putIfAbsent(item,new Origin(call,thread,turn,name,args))!=null)
            throw new IOException("Duplicate or missing Code Mode identity");
        if(name!=null)direct.add(call);
    }
    void receipt(String call){
        if(direct.contains(call))end(call);
    }
    boolean active(){return !origins.isEmpty();}
    void start(String key,String turn,String name,JSONObject args)throws IOException{
        if(used.contains(key)||live.putIfAbsent(key,new Started(turn,name,args))!=null)
            throw new IOException("Replayed native event");
    }
    void end(String key){live.remove(key);used.add(key);}
    boolean started(String key){return live.containsKey(key)&&!used.contains(key);}
    boolean pending(String key){return !used.contains(key)&&!live.containsKey(key);}
    String consume(JSONObject meta,String name,JSONObject args)throws Exception{
        if(meta==null||!(meta.opt("callId") instanceof String key)||key.isBlank()||!used.add(key))return null;
        var start=live.remove(key);
        var origin=origins.get(meta.opt("itemId"));
        var stamp=meta.optJSONObject("x-codex-turn-metadata");
        if(start==null||origin==null||stamp==null||!origin.thread.equals(meta.opt("threadId"))||
            !origin.turn.equals(stamp.opt("turn_id"))||!origin.turn.equals(start.turn)||
            !(meta.opt("sessionId") instanceof String sid)||sid.isBlank()||session!=null&&!session.equals(sid)||
            !(meta.opt("windowId") instanceof String window)||!window.startsWith(origin.thread+":")||
            !start.name.equals(name)||!Protocol.same(start.args,args))return null;
        if(origin.name!=null){
            if(!key.equals(origin.call)||!origin.name.equals(name)||!Protocol.same(origin.args,args))return null;
        }else if(outer.contains(key))return null;
        session=sid;
        return key;
    }
}
