package dev.vklab.lab;

import java.util.*;
import org.json.*;

/** Bind every outgoing image to a user selection or an admitted tool result.
 * Keep fingerprints only. An upstream context compaction can drop old items. */
final class CodexImages {
    private final List<String> selected=new ArrayList<>();
    private record Addition(int revision,String text,List<String> images){}
    private final Deque<Addition> additions=new ArrayDeque<>();
    private final List<Addition> retained=new ArrayList<>();
    private volatile int delivered;
    private boolean summarized;
    int delivered(){return delivered;}
    synchronized void expect(int revision,String text,List<String> images){
        additions.add(new Addition(revision,Protocol.hash(text),fingerprints(images)));
    }
    private final Map<String,List<String>> results=new HashMap<>();
    private final Set<String> fresh=new HashSet<>();
    private boolean first=true;
    private final Set<String> admitted=new HashSet<>();
    // Native child requests may omit the parent's images. Never grant a new URL from a rollout.
    synchronized boolean hasMedia(){return !admitted.isEmpty()||!selected.isEmpty()||!results.isEmpty();}
    synchronized void nativeInput(JSONArray input,boolean summary,boolean resumed)throws Exception{
        admitted.addAll(selected);
        for(var entry:additions)admitted.addAll(entry.images());
        for(var values:results.values())admitted.addAll(values);
        var pending=additions.peek();
        for(int i=0;i<input.length();i++){
            var item=input.getJSONObject(i);
            for(String field:List.of("content","output")){
                var parts=item.optJSONArray(field);
                if(parts==null)continue;
                var listed=images(parts);
                require(admitted.containsAll(listed));
                if(!summary&&pending!=null&&"user".equals(item.opt("role"))){
                    for(int n=0;n<parts.length();n++){
                        var p=parts.getJSONObject(n);
                        if("input_text".equals(p.opt("type"))&&pending!=null&&
                          Protocol.hash(p.getString("text")).equals(pending.text())&&listed.equals(pending.images())){
                            delivered=additions.remove().revision();pending=additions.peek();
                        }
                    }
                }
            }
        }
    }

    CodexImages(List<String> images){selected.addAll(fingerprints(images));}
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
            "Codex 补充要求、附件或工具结果不匹配，未发送。请核对后重试。",ModelProvider.Reason.INTERRUPTED);
    }
    private static List<String> images(JSONArray parts)throws JSONException{
        var list=new ArrayList<String>();
        if(parts!=null)for(int n=0;n<parts.length();n++){
            var part=parts.getJSONObject(n);
            if("input_image".equals(part.opt("type")))list.add(Protocol.hash(part.getString("image_url")));
        }
        return list;
    }
    void verify(JSONArray input)throws JSONException,ModelProvider.Failure{verify(input,false);}
    synchronized void verify(JSONArray input,boolean summary)throws JSONException,ModelProvider.Failure{
        var expected=new ArrayList<>(selected);
        // Fingerprints cover the entire typed input including its revision. Two
        // intentional submissions of the same words therefore remain distinct.
        var known=new HashSet<String>();
        if(!summary){
            for(var entry:retained)known.add(entry.text());
            for(var entry:additions)known.add(entry.text());
        }
        var next=additions.iterator();
        var addition=next.hasNext()?next.next():null;
        int consumed=0,prior=0;
        var users=new ArrayList<String>();
        var seen=new HashSet<String>();
        for(int i=0;i<input.length();i++){
            var item=input.getJSONObject(i);
            switch(item.getString("type")){
                case "message" -> {
                    var list=images(item.optJSONArray("content"));
                    require(list.isEmpty()||"user".equals(item.opt("role")));
                    users.addAll(list);
                    // An RPC ack confirms queuing, not delivery. Only the actual
                    // next model input can authorize actions for a new revision.
                    if(!known.isEmpty()&&"user".equals(item.opt("role"))){
                        var content=item.optJSONArray("content");
                        boolean matched=false;
                        for(int j=0;content!=null&&j<content.length();j++){
                            var part=content.getJSONObject(j);
                            if(!"input_text".equals(part.opt("type")))continue;
                            var digest=Protocol.hash(part.getString("text"));
                            if(!known.contains(digest))continue;
                            var match=prior<retained.size()?retained.get(prior):addition;
                            require(!matched&&match!=null&&match.text().equals(digest)&&list.equals(match.images()));
                            matched=true;
                            if(prior<retained.size())prior++;
                            else{
                                expected.addAll(match.images());
                                consumed++;
                                addition=next.hasNext()?next.next():null;
                            }
                        }
                    }
                }
                case "function_call_output" -> {
                    String call=item.getString("call_id");
                    require(seen.add(call)&&results.getOrDefault(call,List.of()).equals(images(item.optJSONArray("output"))));
                }
            }
        }
        if(!first&&(summary||summarized)&&users.equals(expected.subList(selected.size(),expected.size()))){
            if(!summary)expected.subList(0,selected.size()).clear();
        }else require(users.equals(expected));
        require((summary||prior==retained.size())&&seen.containsAll(fresh));
        if(summary)retained.clear();
        summarized=summary;
        selected.clear();
        selected.addAll(expected);
        while(consumed-->0){
            var sent=additions.remove();
            retained.add(sent);
            delivered=sent.revision();
        }
        results.keySet().retainAll(seen);
        fresh.clear();
        first=false;
    }
}
