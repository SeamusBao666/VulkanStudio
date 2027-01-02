package dev.vklab.lab;

import java.io.*;
import java.util.*;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Check the original SSE before pi-ai sees it. Its source.model repeats the requested
 * ID and its replay envelope can omit a conflicting provider response model. */
final class DshPiReply {
    private static final String PREFIX="mcp__vf__";
    private final String protocol,model;
    private final Set<String> allowed=new HashSet<>(),messages=new HashSet<>(),used=new HashSet<>();
    private int synthetic;
    private boolean stopped;
    private JSONArray metadata;

    DshPiReply(String protocol,String model,List<AgentDriver.Definition> menu){
        this.protocol=protocol;
        this.model=Objects.requireNonNull(model);
        for(var d:menu)if(!allowed.add(PREFIX+d.name()))throw new IllegalArgumentException("DSH_MENU");
    }
    // Supply the assistant parts to the history validator, never the UI or persistence.
    synchronized JSONArray metadata(){
        var result=metadata;
        metadata=null;
        return result;
    }
    private static void check(boolean ok)throws IOException{if(!ok)throw new IOException("DSH_RESPONSE_REJECTED");}
    private static String string(JSONObject o,String key)throws IOException{
        if(o.opt(key) instanceof String s)return s;
        throw new IOException("DSH_RESPONSE_REJECTED");
    }
    private static String id(JSONObject o,String key)throws IOException{
        String s=string(o,key);
        check(!s.isBlank()&&s.length()<=512);
        return s;
    }
    private static long number(JSONObject o,String key,long missing)throws IOException{
        if(!o.has(key))return missing;
        if(o.opt(key) instanceof Long n&&n>=0&&n<=9_007_199_254_740_991L)return n;
        throw new IOException("DSH_RESPONSE_REJECTED");
    }
    private static JSONObject parse(String s)throws Exception{
        var o=McpServer.parse(s.getBytes(UTF_8));
        check(o!=null);
        return o;
    }
    private static final class Mismatch extends IOException{
        Mismatch(){super("DSH_MODEL_MISMATCH");}
    }

    synchronized DshWire.Reply reply(byte[] raw)throws IOException{
        check(!stopped);
        stopped=true;
        metadata=null;
        try{
            check(raw.length<=Math.min(8*1024*1024,ModelProvider.requestBudget()));
            var reader=new BufferedReader(new InputStreamReader(new ByteArrayInputStream(raw),UTF_8.newDecoder()));
            Step step=switch(protocol){
                case "openai-completions" -> new Chat();
                case "openai-responses" -> new Responses();
                case "google-generative-ai" -> new Gemini();
                case "anthropic-messages" -> new Messages();
                default -> throw new IOException();
            };
            var data=new StringBuilder();
            String event=null;
            for(String line;(line=reader.readLine())!=null;){
                check(!Thread.currentThread().isInterrupted());
                if(line.isEmpty()){
                    if(!data.isEmpty()){
                        check(!step.ended||step instanceof Gemini);
                        String record=data.toString();
                        if("[DONE]".equals(record)){
                            check(event==null&&step instanceof Chat&&step.finished);
                            step.ended=true;
                        }else{
                            var row=parse(record);
                            check(!row.has("error")&&(event==null||event.equals(row.opt("type"))));
                            step.accept(row);
                        }
                    }else check(event==null);
                    event=null;data.setLength(0);
                }else if(line.startsWith("event:")){
                    check(event==null);
                    event=line.substring(line.startsWith("event: ")?7:6);
                }else if(line.startsWith("data:")){
                    check(line.length()>(line.startsWith("data: ")?6:5));
                    if(!data.isEmpty())data.append('\n');
                    data.append(line,line.startsWith("data: ")?6:5,line.length());
                }else check(line.startsWith(":"));
            }
            check(data.isEmpty()&&event==null&&step.ended&&step.finished);
            if(!step.identified)throw new Mismatch();
            check(!step.calls.isEmpty()||!step.text.toString().isBlank());
            check(step.input<0||step.cache<=step.input);
            var result=new DshWire.Reply(step.text.toString(),List.copyOf(step.calls),step.input,step.cache,step.output);
            metadata=step.parts;
            stopped=step.calls.isEmpty();
            return result;
        }catch(Mismatch wrong){throw wrong;}
        catch(Exception bad){throw new IOException("DSH_RESPONSE_REJECTED");}
    }

    private abstract class Step {
        final ArrayList<DshWire.Call> calls=new ArrayList<>();
        final StringBuilder text=new StringBuilder();
        final JSONArray parts=new JSONArray();
        boolean identified,finished,ended;
        long input=-1,cache,output=-1;
        String message;
        abstract void accept(JSONObject row)throws Exception;
        void identify(Object actual)throws IOException{
            if(model.isBlank()||!model.equals(actual))throw new Mismatch();
            identified=true;
        }
        void message(String key)throws IOException{
            if(message==null){check(messages.add(key));message=key;}
            else check(message.equals(key));
        }
        void call(String key,String name,JSONObject args)throws Exception{
            check(allowed.contains(name)&&used.add(key));
            // MCP lacks a reliable vendor call ID. Ambiguous calls cannot be bound safely.
            String tool=name.substring(PREFIX.length());
            for(var old:calls)check(!old.name().equals(tool)||!Protocol.same(old.args(),args));
            calls.add(new DshWire.Call(key,tool,args));
        }
        void usage(JSONObject u,String in,String out)throws Exception{
            if(u==null)return;
            check(!u.has("model")&&!u.has("modelVersion"));
            input=number(u,in,input);
            output=number(u,out,output);
            if(u.has(in+"_details")&&!u.isNull(in+"_details"))
                cache=number(u.getJSONObject(in+"_details"),"cached_tokens",cache);
        }
    }

    private final class Chat extends Step {
        final StringBuilder thought=new StringBuilder();
        final List<Chunk> chunks=new ArrayList<>();
        final class Chunk{
            String id,name;
            final StringBuilder args=new StringBuilder();
            void append(JSONObject part)throws Exception{
                check(!part.has("custom")&&(!part.has("type")||"function".equals(part.opt("type"))));
                if(part.has("id")){
                    String key=id(part,"id");
                    check(id==null||key.equals(id));id=key;
                }
                var fn=part.getJSONObject("function");
                if(!fn.isNull("name")){
                    String tool=id(fn,"name");
                    check(name==null||tool.equals(name));name=tool;
                }
                if(fn.has("arguments"))args.append(string(fn,"arguments"));
            }
        }
        void accept(JSONObject row)throws Exception{
            check(!row.has("modelVersion")&&(!row.has("object")||"chat.completion.chunk".equals(row.opt("object"))));
            message(id(row,"id"));
            var choices=row.getJSONArray("choices");
            if(row.has("model")||choices.length()>0)identify(row.opt("model"));
            if(!row.isNull("usage"))usage(row.getJSONObject("usage"),"prompt_tokens","completion_tokens");
            if(choices.length()==0){check(finished&&!row.isNull("usage"));return;}
            check(!finished&&choices.length()==1);
            var choice=choices.getJSONObject(0);
            check(!choice.has("model")&&number(choice,"index",0)==0);
            var d=choice.getJSONObject("delta");
            check(!d.has("model")&&!d.has("function_call")&&d.isNull("refusal")&&
                (d.isNull("role")||"assistant".equals(d.opt("role"))));
            if(!d.isNull("content"))text.append(string(d,"content"));
            if(!d.isNull("reasoning_content"))thought.append(string(d,"reasoning_content"));
            if(!d.isNull("tool_calls")){
                var batch=d.getJSONArray("tool_calls");
                for(int i=0;i<batch.length();i++){
                    var part=batch.getJSONObject(i);
                    long pos=number(part,"index",0);
                    check(pos<=chunks.size()&&(part.has("index")||batch.length()==1&&chunks.size()<=1));
                    if(pos==chunks.size())chunks.add(new Chunk());
                    chunks.get((int)pos).append(part);
                }
            }
            if(!choice.isNull("finish_reason")){
                check((chunks.isEmpty()?"stop":"tool_calls").equals(choice.opt("finish_reason")));
                for(var item:chunks){
                    check(item.id!=null&&item.name!=null);
                    call(item.id,item.name,parse(item.args.toString()));
                }
                var assistant=obj("content",text.toString());
                if(!thought.isEmpty())assistant.put("reasoning_content",thought.toString());
                parts.put(assistant);
                finished=true;
            }
        }
    }

    private final class Gemini extends Step {
        void accept(JSONObject row)throws Exception{
            check(!row.has("model")&&!row.has("error")&&!row.has("finishReason"));
            if(row.has("modelVersion"))identify(row.opt("modelVersion"));
            if(row.has("responseId"))message(id(row,"responseId"));
            if(row.has("promptFeedback"))check(!row.getJSONObject("promptFeedback").has("blockReason"));
            if(row.has("usageMetadata")){
                var u=row.getJSONObject("usageMetadata");
                usage(u,"promptTokenCount","candidatesTokenCount");
                cache=number(u,"cachedContentTokenCount",cache);
                if(output>=0&&u.has("candidatesTokenCount"))output+=number(u,"thoughtsTokenCount",0);
            }
            var candidates=row.has("candidates")?row.getJSONArray("candidates"):null;
            if(candidates==null||candidates.length()==0){check(row.has("usageMetadata")||row.has("promptFeedback"));return;}
            check(!finished&&candidates.length()==1);
            var c=candidates.getJSONObject(0);
            check(number(c,"index",0)==0&&!c.has("model")&&!c.has("modelVersion"));
            if(c.has("content")){
                var content=c.getJSONObject("content");
                check("model".equals(content.opt("role")));
                var batch=content.getJSONArray("parts");
                for(int i=0;i<batch.length();i++){
                    var part=batch.getJSONObject(i);
                    for(var keys=part.keys();keys.hasNext();)
                        check(Set.of("text","thought","thoughtSignature","functionCall").contains(keys.next()));
                    if(part.has("thought"))check(part.opt("thought") instanceof Boolean);
                    if(part.has("thoughtSignature"))string(part,"thoughtSignature");
                    if(part.has("functionCall")){
                        check(!part.has("text")&&!part.optBoolean("thought"));
                        var fn=part.getJSONObject("functionCall");
                        String key;
                        if(fn.has("id")){key=id(fn,"id");check(!key.startsWith("@gemini-"));}
                        else key="@gemini-"+(++synthetic);
                        check(!fn.has("partialArgs")&&!fn.has("willContinue"));
                        call(key,string(fn,"name"),fn.has("args")?fn.getJSONObject("args"):obj());
                    }else{
                        String value=string(part,"text");
                        if(!part.optBoolean("thought"))text.append(value);
                    }
                    parts.put(part);
                }
            }
            if(c.has("finishReason")){
                check("STOP".equals(c.opt("finishReason")));
                ended=finished=true;
            }
        }
    }

    private final class Responses extends Step {
        final List<Item> items=new ArrayList<>();

        long sequence=-1;
        class Item {
            final String key,type,callId,name;
            final StringBuilder value=new StringBuilder();
            boolean sealed;
            JSONObject done;
            Item(JSONObject row)throws Exception{
                key=id(row,"id");type=string(row,"type");
                check(used.add(key)&&!key.contains("|")&&!row.has("model")&&Set.of("function_call","message","reasoning").contains(type));
                if(type.equals("function_call")){
                    callId=id(row,"call_id");name=string(row,"name");
                    check(!callId.contains("|")&&used.add(callId)&&
                        row.isNull("namespace")&&"".equals(row.opt("arguments")));
                }else{
                    callId=name=null;
                    if(type.equals("message"))check("assistant".equals(row.opt("role"))&&row.getJSONArray("content").length()==0);
                }
            }
            void accept(String event,JSONObject row)throws Exception{
                check(done==null);
                if(event.equals("response.output_item.done")){
                    done=row.getJSONObject("item");
                    check(key.equals(done.opt("id"))&&type.equals(done.opt("type"))&&!done.has("model"));
                    if(type.equals("function_call")){
                        check("completed".equals(done.opt("status"))&&done.isNull("namespace")&&
                            name.equals(done.opt("name"))&&callId.equals(done.opt("call_id"))&&
                            value.toString().equals(done.opt("arguments")));
                    }else if(type.equals("message")){
                        check("completed".equals(done.opt("status"))&&"assistant".equals(done.opt("role")));
                        var blocks=done.getJSONArray("content");
                        var full=new StringBuilder();
                        for(int i=0;i<blocks.length();i++){
                            var block=blocks.getJSONObject(i);
                            check("output_text".equals(block.opt("type")));
                            full.append(string(block,"text"));
                        }
                        check(value.toString().contentEquals(full));
                    }
                    return;
                }
                check(key.equals(row.opt("item_id")));
                if(type.equals("reasoning")){
                    check(Set.of("response.reasoning_summary_part.added","response.reasoning_summary_part.done",
                        "response.reasoning_summary_text.delta","response.reasoning_summary_text.done",
                        "response.reasoning_text.delta","response.reasoning_text.done").contains(event));
                    return;
                }
                if(type.equals("message")&&(event.equals("response.content_part.added")||event.equals("response.content_part.done"))){
                    var part=row.getJSONObject("part");
                    check("output_text".equals(part.opt("type")));
                    return;
                }
                String family=type.equals("message")?"response.output_text":"response.function_call_arguments";
                check(!sealed);
                if(event.equals(family+".delta"))value.append(string(row,"delta"));
                else{
                    check(event.equals(family+".done")&&value.toString().equals(
                        row.opt(type.equals("message")?"text":"arguments")));
                    if(row.has("name"))check(Objects.equals(name,row.opt("name")));
                    sealed=true;
                }
            }
        }
        void accept(JSONObject row)throws Exception{
            check(!row.has("model")&&!row.has("modelVersion"));
            long seq=number(row,"sequence_number",-1);
            if(sequence>=0)check(seq==sequence+1);
            sequence=seq;
            String event=string(row,"type");
            if(event.equals("response.created")||event.equals("response.in_progress")||event.equals("response.completed")){
                var response=row.getJSONObject("response");
                check(event.equals("response.created")==(message==null));
                message(id(response,"id"));
                identify(response.opt("model"));
                check(response.isNull("error")&&response.isNull("incomplete_details"));
                var outputItems=response.getJSONArray("output");
                if(!event.equals("response.completed")){
                    check(items.isEmpty()&&outputItems.length()==0&&"in_progress".equals(response.opt("status")));
                    return;
                }
                check("completed".equals(response.opt("status"))&&outputItems.length()==items.size());
                for(int i=0;i<items.size();i++){
                    var item=items.get(i);
                    var completed=outputItems.getJSONObject(i);
                    check(item.done!=null);
                    // pi-ai accepts an encrypted reasoning payload first supplied in the final snapshot.
                    if(item.type.equals("reasoning")&&item.done.isNull("encrypted_content")&&
                        !completed.isNull("encrypted_content"))
                        item.done.put("encrypted_content",string(completed,"encrypted_content"));
                    check(Protocol.same(item.done,completed));
                    if(item.type.equals("function_call"))
                        call(item.callId+"|"+item.key,item.name,parse(item.value.toString()));
                    if(item.type.equals("message"))text.append(item.value);
                    parts.put(item.done);
                }
                usage(response.isNull("usage")?null:response.getJSONObject("usage"),"input_tokens","output_tokens");
                ended=finished=true;
                return;
            }
            check(message!=null&&!row.has("response"));
            long pos=number(row,"output_index",-1);
            if(event.equals("response.output_item.added")){
                check(pos==items.size());
                items.add(new Item(row.getJSONObject("item")));
            }else{
                check(pos>=0&&pos<items.size());
                items.get((int)pos).accept(event,row);
            }
        }
    }

    // A pi-ai Messages route replays the native blocks and signatures. The existing
    // direct DeepSeek wire retains hashes and expects a different request format.
    private final class Messages extends Step {
        String type;
        JSONObject block;
        StringBuilder value,signature;
        long created;
        void tokens(JSONObject u)throws Exception{
            usage(u,"input_tokens","output_tokens");
            cache=number(u,"cache_read_input_tokens",cache);
            created=number(u,"cache_creation_input_tokens",created);
        }
        void accept(JSONObject row)throws Exception{
            check(!row.has("model")&&!row.has("modelVersion"));
            String event=string(row,"type");
            if(event.equals("ping")){check(row.length()==1);return;}
            if(event.equals("message_start")){
                check(message==null);
                var m=row.getJSONObject("message");
                identify(m.opt("model"));
                message(id(m,"id"));
                check("assistant".equals(m.opt("role"))&&"message".equals(m.opt("type"))&&
                    m.getJSONArray("content").length()==0&&m.isNull("stop_reason"));
                tokens(m.getJSONObject("usage"));
                return;
            }
            check(message!=null&&!row.has("message"));
            if(event.equals("message_stop")){check(finished&&!row.has("delta"));ended=true;return;}
            check(!finished);
            if(event.equals("message_delta")){
                var d=row.getJSONObject("delta");
                check(block==null&&!d.has("model")&&
                    (calls.isEmpty()?"end_turn":"tool_use").equals(d.opt("stop_reason")));
                var u=row.getJSONObject("usage");
                tokens(u);
                check(input>=0&&u.has("output_tokens"));
                input+=cache+created;
                finished=true;
                return;
            }
            check(number(row,"index",-1)==parts.length()&&
                event.equals("content_block_delta")==row.has("delta")&&
                event.equals("content_block_start")==row.has("content_block"));
            switch(event){
                case "content_block_start" -> {
                    check(block==null);
                    block=row.getJSONObject("content_block");
                    type=string(block,"type");
                    check(!block.has("model")&&Set.of("text","thinking","tool_use").contains(type));
                    value=new StringBuilder();
                    signature=null;
                    if(type.equals("tool_use"))block.getJSONObject("input");
                    else value.append(string(block,type));
                    if(block.has("signature")){
                        check(type.equals("thinking"));signature=new StringBuilder(string(block,"signature"));
                    }
                }
                case "content_block_delta" -> {
                    var d=row.getJSONObject("delta");
                    check(block!=null&&!d.has("model"));
                    String kind=string(d,"type");
                    if(type.equals("tool_use")){
                        check(kind.equals("input_json_delta")&&block.getJSONObject("input").length()==0);
                        value.append(string(d,"partial_json"));
                    }else if(type.equals("thinking")&&kind.equals("signature_delta")){
                        if(signature==null)signature=new StringBuilder();
                        signature.append(string(d,"signature"));
                    }else{
                        check(kind.equals(type+"_delta"));
                        value.append(string(d,type));
                    }
                }
                case "content_block_stop" -> {
                    check(block!=null);
                    if(type.equals("tool_use")){
                        JSONObject args=value.isEmpty()?block.getJSONObject("input"):parse(value.toString());
                        call(id(block,"id"),string(block,"name"),args);
                        block.put("input",args);
                    }else{
                        block.put(type,value.toString());
                        if(signature!=null)block.put("signature",signature.toString());
                        if(type.equals("text"))text.append(value);
                    }
                    parts.put(block);
                    block=null;
                }
                default -> check(false);
            }
        }
    }
}
