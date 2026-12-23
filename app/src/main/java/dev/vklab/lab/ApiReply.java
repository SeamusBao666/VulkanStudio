package dev.vklab.lab;

import android.util.JsonReader;
import android.util.JsonToken;
import java.io.*;
import java.util.Locale;
import java.util.Set;
import org.json.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static dev.vklab.lab.ModelProvider.*;

/** A fresh decoder for each step. Thinking content and server error bodies stay out of the transcript. */
final class ApiReply {
    interface Check {void run()throws IOException;}
    private final ApiVendor vendor;
    private final Observer events;
    private final boolean agent;
    private final StringBuilder text=new StringBuilder(),arguments=new StringBuilder();
    private boolean tool,ended,started,toolBlock;
    private int block=-1;
    private String finish="",toolId="";
    private long input=-1,cache,output=-1;
    ApiReply(ApiVendor vendor,Observer events,boolean agent){
        this.vendor=vendor;this.events=events;this.agent=agent;
    }
    private void require(boolean condition)throws IOException{
        if(!condition)throw new Failure(vendor.title+" 回复不完整或包含多条指令，未执行",Reason.INTERRUPTED);
    }
    private void delta(String value,boolean argument)throws IOException{
        if(value.isEmpty())return;
        require(text.length()+arguments.length()+value.length()<=1_200_000);
        (argument?arguments:text).append(value);
        events.output(value.length());
        if(argument||!tool)events.delta(value);
    }
    private void call(String name)throws IOException{
        require(agent&&!tool&&name.equals("studio_step"));tool=true;
    }
    private void reason(String value)throws IOException{
        if(value.isEmpty())return;
        require(finish.isEmpty());
        finish=value;
        if(!Set.of("stop","tool_calls","end_turn","tool_use","STOP").contains(value))
            throw new Failure(vendor.title+" 未正常完成，可能触发内容限制或长度上限，未执行",Reason.OTHER);
    }
    private void usage(JSONObject u){
        if(u==null)return;
        switch(vendor){
            case CLAUDE -> {
                cache=u.optLong("cache_read_input_tokens",cache);
                if(u.has("input_tokens"))input=u.optLong("input_tokens")+cache+u.optLong("cache_creation_input_tokens");
                output=u.optLong("output_tokens",output);
            }
            case GEMINI -> {
                input=u.optLong("promptTokenCount",input);cache=u.optLong("cachedContentTokenCount",cache);
                if(u.has("candidatesTokenCount"))output=u.optLong("candidatesTokenCount")+u.optLong("thoughtsTokenCount");
            }
            case OPENAI,DEEPSEEK -> {
                input=u.optLong("prompt_tokens",input);
                var details=u.optJSONObject("prompt_tokens_details");
                if(vendor==ApiVendor.OPENAI){
                    if(details!=null)cache=details.optLong("cached_tokens",cache);
                }else cache=u.optLong("prompt_cache_hit_tokens",cache);
                output=u.optLong("completion_tokens",output);
            }
        }
    }
    private void claudeBlock(JSONObject part)throws Exception{
        switch(part.getString("type")){
            case "text" -> delta(part.getString("text"),false);
            case "thinking","redacted_thinking" -> events.stage(Stage.THINKING);
            case "tool_use" -> {
                call(part.getString("name"));toolBlock=true;
                JSONObject args=part.getJSONObject("input");
                if(args.length()!=0)delta(args.toString(),true);
            }
            default -> require(false);
        }
    }
    private void claude(JSONObject event,boolean stream)throws Exception{
        if(!stream){
            var parts=event.getJSONArray("content");
            for(int i=0;i<parts.length();i++)claudeBlock(parts.getJSONObject(i));
            reason(event.getString("stop_reason"));usage(event.optJSONObject("usage"));ended=true;return;
        }
        switch(event.getString("type")){
            case "ping" -> {}
            case "message_start" -> {
                require(!started);started=true;usage(event.getJSONObject("message").optJSONObject("usage"));
            }
            case "content_block_start" -> {
                require(started&&block<0&&finish.isEmpty());block=event.getInt("index");require(block>=0);
                claudeBlock(event.getJSONObject("content_block"));
            }
            case "content_block_delta" -> {
                require(block>=0&&block==event.getInt("index"));
                var d=event.getJSONObject("delta");
                switch(d.getString("type")){
                    case "text_delta" -> {require(!toolBlock);delta(d.getString("text"),false);}
                    case "input_json_delta" -> {require(toolBlock);delta(d.getString("partial_json"),true);}
                    case "thinking_delta","signature_delta" -> events.stage(Stage.THINKING);
                    default -> require(false);
                }
            }
            case "content_block_stop" -> {require(block>=0&&event.getInt("index")==block);block=-1;toolBlock=false;}
            case "message_delta" -> {
                require(started&&block==-1);
                reason(event.getJSONObject("delta").optString("stop_reason",""));usage(event.optJSONObject("usage"));
            }
            case "message_stop" -> {require(started&&block==-1);ended=true;}
            default -> require(false);
        }
    }
    private void gemini(JSONObject event)throws Exception{
        usage(event.optJSONObject("usageMetadata"));
        var feedback=event.optJSONObject("promptFeedback");
        if(feedback!=null&&feedback.has("blockReason"))throw new Failure("Gemini 内容被拦截，未执行",Reason.OTHER);
        var candidates=event.optJSONArray("candidates");
        if(candidates==null||candidates.length()==0){require(event.has("usageMetadata"));return;}
        require(candidates.length()==1&&finish.isEmpty());
        var candidate=candidates.getJSONObject(0);
        require(candidate.optInt("index",0)==0);
        var content=candidate.optJSONObject("content");
        var parts=content==null?null:content.optJSONArray("parts");
        for(int i=0;parts!=null&&i<parts.length();i++){
            var part=parts.getJSONObject(i);
            if(part.optBoolean("thought")){events.stage(Stage.THINKING);continue;}
            if(part.has("functionCall")){
                var function=part.getJSONObject("functionCall");
                call(function.getString("name"));delta(function.getJSONObject("args").toString(),true);
            }else if(part.has("text"))delta(part.getString("text"),false);
            else require(part.has("thoughtSignature"));
        }
        reason(candidate.optString("finishReason",""));
    }
    private void chatCompletion(JSONObject event,boolean stream)throws Exception{
        usage(event.optJSONObject("usage"));
        var choices=event.getJSONArray("choices");
        if(choices.length()==0){require(event.has("usage"));return;}
        require(choices.length()==1&&finish.isEmpty());
        var choice=choices.getJSONObject(0);
        require(choice.optInt("index",0)==0);
        var part=choice.getJSONObject(stream?"delta":"message");
        if(!part.isNull("reasoning_content"))events.stage(Stage.THINKING);
        if(!part.isNull("content"))delta(part.getString("content"),false);
        require(part.isNull("refusal"));
        var calls=part.optJSONArray("tool_calls");
        if(calls!=null&&calls.length()>0){
            require(calls.length()==1);
            var item=calls.getJSONObject(0);
            require(item.optInt("index",0)==0&&(item.isNull("type")||"function".equals(item.getString("type"))));
            String id=item.isNull("id")?"":item.getString("id");
            if(!id.isEmpty()){require(toolId.isEmpty());toolId=id;}
            var function=item.getJSONObject("function");
            if(!function.isNull("name")&&!function.getString("name").isEmpty())call(function.getString("name"));
            require(tool);
            if(!function.isNull("arguments"))delta(function.getString("arguments"),true);
        }
        if(!choice.isNull("finish_reason"))reason(choice.getString("finish_reason"));
        if(!stream)ended=true;
    }
    private void event(String value,boolean stream)throws Exception{
        require(!ended);
        if(stream&&(vendor==ApiVendor.OPENAI||vendor==ApiVendor.DEEPSEEK)&&value.equals("[DONE]")){ended=true;return;}
        JSONObject row=strict(value);
        if(row.has("error")){
            var error=row.optJSONObject("error");
            boolean quota=error!=null&&(error.optInt("code")==429||"rate_limit_error".equals(error.optString("type")));
            throw new Failure(vendor.title+(quota?" 额度或频率受限":" 服务中断，未执行"),quota?Reason.QUOTA:Reason.INTERRUPTED);
        }
        switch(vendor){
            case CLAUDE -> claude(row,stream);
            case GEMINI -> gemini(row);
            case OPENAI,DEEPSEEK -> chatCompletion(row,stream);
        }
    }
    // Reject duplicate keys before JSONObject can silently overwrite a tool name or argument.
    private static Object readValue(JsonReader in,int depth)throws Exception{
        if(depth>32)throw new IOException();
        return switch(in.peek()){
            case BEGIN_OBJECT -> {
                JSONObject object=new JSONObject();in.beginObject();
                while(in.hasNext()){
                    String key=in.nextName();if(object.has(key))throw new IOException();
                    object.put(key,readValue(in,depth+1));
                }
                in.endObject();yield object;
            }
            case BEGIN_ARRAY -> {
                JSONArray values=new JSONArray();in.beginArray();
                while(in.hasNext())values.put(readValue(in,depth+1));
                in.endArray();yield values;
            }
            case STRING -> in.nextString();
            case NUMBER -> new java.math.BigDecimal(in.nextString());
            case BOOLEAN -> in.nextBoolean();
            case NULL -> {in.nextNull();yield JSONObject.NULL;}
            default -> throw new IOException();
        };
    }
    private static JSONObject strict(String data)throws Exception{
        try(var reader=new JsonReader(new StringReader(data))){
            var obj=(JSONObject)readValue(reader,0);
            if(reader.peek()!=JsonToken.END_DOCUMENT)throw new IOException();
            return obj;
        }
    }
    String read(InputStream source,String type,Check check)throws Exception{
        boolean stream=type!=null&&type.toLowerCase(Locale.ROOT).startsWith("text/event-stream");
        var limited=new FilterInputStream(source){
            int bytes;
            public int read(byte[] buf,int start,int count)throws IOException{
                check.run();int n=super.read(buf,start,count);
                if(n>0){if((bytes+=n)>8*1024*1024)throw new IOException();events.received(n);}
                return n;
            }
        };
        var reader=new BufferedReader(new InputStreamReader(limited,UTF_8.newDecoder()));
        var data=new StringBuilder();
        for(String line;(line=reader.readLine())!=null;){
            check.run();
            if(!stream)data.append(line).append('\n');
            else if(line.isEmpty()){
                if(data.length()>0){event(data.toString().strip(),true);data.setLength(0);}
                if(ended)break;
            }else if(line.startsWith("data:")){
                if(data.length()>0)data.append('\n');
                data.append(line.substring(5));
            }
        }
        if(data.length()>0)event(data.toString().strip(),stream);
        check.run();
        require(switch(vendor){
            case CLAUDE -> ended&&finish.equals(tool?"tool_use":"end_turn");
            case GEMINI -> finish.equals("STOP");
            case OPENAI -> ended&&agent==tool&&finish.equals(tool?"tool_calls":"stop");
            case DEEPSEEK -> ended&&finish.equals(tool?"tool_calls":"stop");
        });
        if(input>=0&&output>=0)events.usage(input,cache,output);
        String result=(tool?arguments:text).toString().strip();
        require(!result.isEmpty());
        if(agent)return StudioActions.parse(result).toString();
        return result;
    }
}
