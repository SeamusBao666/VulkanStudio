package dev.vklab.lab;

import java.util.*;
import org.json.*;

/** Bind every outgoing image to a user selection or an admitted tool result.
 * Keep fingerprints only. An upstream context compaction can drop old items. */
final class CodexImages {
    private final List<String> selected;
    private final Map<String,List<String>> results=new HashMap<>();
    private final Set<String> fresh=new HashSet<>();
    private boolean first=true;

    CodexImages(List<String> images){selected=fingerprints(images);}
    private static List<String> fingerprints(List<String> images){
        return images.stream().map(Protocol::hash).toList();
    }
    synchronized void result(String id,List<String> images){
        if(images.isEmpty())return;
        results.put(id,fingerprints(images));
        fresh.add(id);
    }
    private static void require(boolean condition)throws ModelProvider.Failure{
        if(!condition)throw new ModelProvider.Failure(
            "Codex 图片与已选附件或工具结果不一致，未发送。请检查图片后重试。",ModelProvider.Reason.INTERRUPTED);
    }
    private static List<String> images(JSONArray parts)throws JSONException{
        var list=new ArrayList<String>();
        if(parts!=null)for(int n=0;n<parts.length();n++){
            var part=parts.getJSONObject(n);
            if("input_image".equals(part.opt("type")))list.add(Protocol.hash(part.getString("image_url")));
        }
        return list;
    }
    synchronized void verify(JSONArray input)throws JSONException,ModelProvider.Failure{
        var users=new ArrayList<String>();
        var seen=new HashSet<String>();
        for(int i=0;i<input.length();i++){
            var item=input.getJSONObject(i);
            switch(item.getString("type")){
                case "message" -> {
                    var list=images(item.optJSONArray("content"));
                    require(list.isEmpty()||"user".equals(item.opt("role")));
                    users.addAll(list);
                }
                case "function_call_output" -> {
                    String call=item.getString("call_id");
                    require(seen.add(call)&&results.getOrDefault(call,List.of()).equals(images(item.optJSONArray("output"))));
                }
            }
        }
        require((!first&&users.isEmpty()||users.equals(selected))&&seen.containsAll(fresh));
        results.keySet().retainAll(seen);
        fresh.clear();
        first=false;
    }
}
