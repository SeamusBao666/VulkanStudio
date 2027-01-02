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
    private boolean started,ended,finished;
    private int block=-1,nextBlock;
    private long input=-1,cache,output=-1;
    ApiReply(ApiVendor vendor,Observer events){
        this.vendor=vendor;this.events=events;
    }
    private void require(boolean condition)throws IOException{
        if(!condition)throw new Failure(vendor.title+" 流式回复不完整，未自动重发",Reason.INTERRUPTED);
    }
    private void usage(JSONObject u){
        if(u==null)return;
        switch(vendor){
            case CLAUDE -> {
                cache=u.optLong("cache_read_input_tokens",cache);
                long tokens=u.optLong("input_tokens",-1);
                if(tokens>=0)input=tokens+cache+u.optLong("cache_creation_input_tokens");
                // message_start may contain only an initial count. Only the final delta is billable evidence.
                if(finished)output=u.optLong("output_tokens",-1);
            }
            case GEMINI -> {
                input=u.optLong("promptTokenCount",input);cache=u.optLong("cachedContentTokenCount",cache);
                long candidates=u.optLong("candidatesTokenCount",-1);
                if(candidates>=0)output=candidates+u.optLong("thoughtsTokenCount");
            }
            case OPENAI,DEEPSEEK,GLM -> {
                input=u.optLong("prompt_tokens",input);
                var details=u.optJSONObject("prompt_tokens_details");
                if(vendor!=ApiVendor.DEEPSEEK){
                    if(details!=null)cache=details.optLong("cached_tokens",cache);
                }else cache=u.optLong("prompt_cache_hit_tokens",cache);
                output=u.optLong("completion_tokens",output);
            }
        }
    }
    // Transport framing and usage only. The provider codec assembles complete calls.
    private void event(String value,java.util.function.Consumer<String> sink)throws Exception{
        require(!ended);
        if((vendor==ApiVendor.OPENAI||vendor==ApiVendor.DEEPSEEK||vendor==ApiVendor.GLM)&&value.equals("[DONE]")){
            ended=true;
            sink.accept(value);
            return;
        }
        JSONObject row=strict(value);
        if(row.has("error")){
            var error=row.optJSONObject("error");
            boolean quota=error!=null&&(error.optInt("code")==429||"rate_limit_error".equals(error.optString("type")));
            if(vendor==ApiVendor.GLM){
                var detail=ApiProvider.glmLimit(error);
                if(detail!=null)throw detail;
                if(error!=null&&error.optInt("code")==1310)quota=true;
            }
            throw new Failure(vendor.title+(quota?" 额度或频率受限":" 服务中断，未执行"),quota?Reason.QUOTA:Reason.INTERRUPTED);
        }
        switch(vendor){
            case CLAUDE -> {
                switch(row.getString("type")){
                    case "message_start" -> {
                        require(!started);started=true;
                        usage(row.getJSONObject("message").optJSONObject("usage"));
                    }
                    case "content_block_start" -> {
                        require(started&&block<0&&!finished);
                        block=row.getInt("index");require(block==nextBlock++);
                    }
                    case "content_block_delta" -> require(block>=0&&row.getInt("index")==block);
                    case "content_block_stop" -> {
                        require(block>=0&&row.getInt("index")==block);block=-1;
                    }
                    case "message_delta" -> {
                        require(started&&!finished&&block<0);
                        finished=Set.of("end_turn","tool_use").contains(row.getJSONObject("delta").optString("stop_reason",""));
                        require(finished);usage(row.optJSONObject("usage"));
                    }
                    case "message_stop" -> {require(finished);ended=true;}
                    case "ping" -> {return;}
                    default -> require(false);
                }
            }
            case GEMINI -> {
                usage(row.optJSONObject("usageMetadata"));
                var candidates=row.optJSONArray("candidates");
                if(candidates!=null&&candidates.length()>0){
                    require(!finished&&candidates.length()==1);
                    var candidate=candidates.getJSONObject(0);
                    if(candidate.has("finishReason")){
                        require("STOP".equals(candidate.getString("finishReason")));finished=true;
                    }
                }
            }
            default -> usage(row.optJSONObject("usage"));
        }
        sink.accept(value);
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
    static JSONObject strict(String data)throws Exception{
        try(var reader=new JsonReader(new StringReader(data))){
            var obj=(JSONObject)readValue(reader,0);
            if(reader.peek()!=JsonToken.END_DOCUMENT)throw new IOException();
            return obj;
        }
    }
    private void receive(InputStream source,String type,Check check,java.util.function.Consumer<String> sink)throws Exception{
        boolean stream=type!=null&&type.toLowerCase(Locale.ROOT).startsWith("text/event-stream");
        if(!stream)throw new Failure("未收到流式回复，未自动重发",Reason.INTERRUPTED);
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
            if(line.isEmpty()){
                if(data.length()>0){event(data.toString().strip(),sink);data.setLength(0);}
                if(ended)break;
            }else if(line.startsWith("data:")){
                if(data.length()>0)data.append('\n');
                data.append(line.substring(5));
            }
        }
        if(data.length()>0)event(data.toString().strip(),sink);
        check.run();
    }
    // Preserve each event unchanged. Do not send provider errors or private metadata to the UI.
    void forward(InputStream source,String type,Check check,java.util.function.Consumer<String> sink)throws Exception{
        receive(source,type,check,java.util.Objects.requireNonNull(sink));
        if(vendor==ApiVendor.GEMINI?!finished:!ended)throw new Failure("流式回复中断，未自动重发",Reason.INTERRUPTED);
        if(input>=0&&output>=0)events.usage(input,cache,output);
    }
}
