package dev.vklab.lab;

import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.*;
import org.json.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static dev.vklab.lab.ModelProvider.*;
import static dev.vklab.lab.ApiVendor.*;

// Stand-in for the Android account store only. No real user, key, login or network.
final class ChatGptAuth {
    long session=123;
    int tokens;
    static void protectProcess()throws IOException{}
    long planSession(){return session;}
    String accessToken(){return "synthetic-token-"+(++tokens);}
}

public class CodexTransportChecks {
    static final String KEY="local-fake-key";
    static final String ENDPOINT="https://api.openai.com/v1/responses";
    static final String PNG="data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=";
    static final String SECRET="fixture-private-thinking";
    static final Selection MINI=new Selection("gpt-5.4-mini","high");
    static final Selection PRO=new Selection("deepseek-v4-pro","max");
    static final AgentProvider.Admission YES=(chars,image)->check(chars>0);
    static void check(boolean ok){if(!ok)throw new AssertionError();}
    static JSONObject obj(Object... pairs){
        var o=new JSONObject();
        for(int i=0;i<pairs.length;i+=2)o.put((String)pairs[i],pairs[i+1]);
        return o;
    }
    static JSONArray list(Object... values){return new JSONArray(Arrays.asList(values));}
    static JSONObject request(Selection selection){
        var input=obj("type","message","role","user","content",list(obj("type","input_text","text","Read main.cpp")));
        var tool=obj("type","function","name","read","parameters",obj("type","object"));
        return obj("model",selection.slug(),"input",list(input),"stream",true,"store",false,
            "tools",list(tool),"tool_choice","auto","parallel_tool_calls",true,
            "client_metadata",obj("local","forbidden"),"prompt_cache_key","forbidden",
            "reasoning",obj("effort",selection.effort(),"summary","auto"),"include",list("reasoning.encrypted_content"));
    }
    static JSONObject call(){
        return obj("type","function_call","name","read","arguments","{\"path\":\"main.cpp\"}",
            "id","fc_1","call_id","c1","status","completed");
    }
    static JSONObject answer(){
        return obj("type","message","role","assistant","id","msg_1","status","completed",
            "phase","final_answer","content",list(obj("type","output_text","text","CHECKED","annotations",list(),"logprobs",list())));
    }
    static String sse(JSONObject item){return "event: "+item.getString("type")+"\ndata: "+item+"\n\n";}
    static String frames(JSONObject... output){
        var result=obj("id","resp_1","status","completed","output",list((Object[])output),
            "usage",obj("input_tokens",42,"input_tokens_details",obj("cached_tokens",3),"output_tokens",8));
        var data=new StringBuilder(sse(obj("type","response.created","response",obj("id","resp_1"))));
        for(int i=0;i<output.length;i++){
            if(output[i].getString("type").equals("message"))
                data.append(sse(obj("type","response.output_text.delta","delta","CHECKED")));
            data.append(sse(obj("type","response.output_item.done","output_index",i,"item",output[i])));
        }
        return data+sse(obj("type","response.completed","response",result));
    }
    static class Stats implements ModelProvider.Observer{
        int posts,usage,delta;
        public void beforePost(){posts++;}
        public void output(int n){delta+=n;}
        public void usage(long in,long cached,long out){check(in==42&&cached==3&&out==8);usage++;}
    }
    interface Attempt{void run()throws Exception;}
    static void reject(Attempt attempt)throws Exception{
        try{attempt.run();throw new AssertionError("Expected fail closed");}
        catch(IOException blocked){
            check(!String.valueOf(blocked.getMessage()).contains(KEY)&&!String.valueOf(blocked.getMessage()).contains(SECRET));
        }
    }
    static Failure blocked(String code,Attempt attempt)throws Exception{
        try{attempt.run();throw new AssertionError("Expected "+code);}
        catch(Failure safe){
            String message=safe.getMessage();
            if(!message.endsWith("[CX-"+code+"]"))throw new AssertionError("Missing "+code,safe);
            if(code.startsWith("BODY-"))check(message.contains("HTTP 200"));
            check(!message.contains(SECRET)&&!message.contains(KEY)&&!message.contains("main.cpp")
                &&!message.contains("synthetic-token-")&&!message.contains("CHECKED")&&safe.getCause()==null);
            return safe;
        }
    }
    static class Response extends HttpsURLConnection {
        final String key,data;
        int status=200;
        String mime="text/event-stream; charset=utf-8";
        final ByteArrayOutputStream request=new ByteArrayOutputStream();
        boolean closed,fragmented,brokenEof,codex=true;
        Response(String url,String key,String data)throws Exception{super(new URL(url));this.key=key;this.data=data;}
        JSONObject sent(){return new JSONObject(request.toString(UTF_8));}
        public int getResponseCode(){
            check(!getInstanceFollowRedirects()&&!getUseCaches());
            check(("Bearer "+key).equals(getRequestProperty("Authorization")));
            check(getRequestMethod().equals(url.getPath().endsWith("models")?"GET":"POST"));
            if(codex&&key.startsWith("synthetic-token-")&&getRequestMethod().equals("POST")){
                check("VicoFun".equals(getRequestProperty("originator")));
                check(("VicoFun/"+BuildConfig.VERSION_NAME).equals(getRequestProperty("User-Agent")));
            }
            return status;
        }
        public String getContentType(){return mime;}
        public void disconnect(){closed=true;}
        public void connect(){}
        public boolean usingProxy(){return false;}
        public String getCipherSuite(){return "";}
        public Certificate[] getLocalCertificates(){return null;}
        public Certificate[] getServerCertificates(){return null;}
        public InputStream getInputStream(){
            return new FilterInputStream(new ByteArrayInputStream(data.getBytes(UTF_8))){
                public int read(byte[] buffer,int at,int length)throws IOException{
                    int count=super.read(buffer,at,fragmented?Math.min(1,length):length);
                    if(count<0&&brokenEof)throw new IOException(SECRET);
                    return count;
                }
            };
        }
        public OutputStream getOutputStream(){return request;}
    }
    static class Queue implements ApiProvider.Open {
        final ArrayDeque<Response> pending=new ArrayDeque<>();
        public Response connection(URL url){
            Response r=pending.remove();
            check(r.getURL().toExternalForm().equals(url.toExternalForm()));
            return r;
        }
        Response reply(String endpoint,String key,String body)throws Exception{
            Response r=new Response(endpoint,key,body);
            pending.add(r);
            return r;
        }
    }
    static void rounds(ApiVendor vendor,Selection selection)throws Exception{
        boolean deep=vendor==DEEPSEEK;
        String endpoint=deep?"https://api.deepseek.com/responses":ENDPOINT;
        var stats=new Stats();
        var queue=new Queue();
        var first=request(selection);
        var reasoning=obj("type","reasoning","id","rs_1","summary",list());
        if(deep)reasoning.put("content",list(obj("type","reasoning_text","text",SECRET)));
        else reasoning.put("encrypted_content","opaque");
        var one=queue.reply(endpoint,KEY,frames(reasoning,call()));
        var two=queue.reply(endpoint,KEY,frames(answer())+(deep?"":"data: [DONE]\n\n"));
        try(var provider=new ApiProvider(vendor,stats,queue)){
            var emitted=new ArrayList<String>();
            provider.streamCodex(selection,first.toString(),emitted::add,YES);
            check(stats.usage==1&&one.closed&&!emitted.toString().contains(SECRET));
            check(provider.sessionActive());
            check(!one.sent().toString().contains("forbidden")&&!one.sent().toString().contains("summary"));
            check(one.sent().getJSONObject("reasoning").getString("effort").equals(selection.effort()));
            check(one.sent().has("include")!=deep);
            var output=new JSONObject(emitted.get(emitted.size()-1)).getJSONObject("response").getJSONArray("output");
            check(output.length()==2&&output.getJSONObject(1).getString("call_id").equals("c1"));
            reject(()->provider.streamCodex(selection,first.toString(),emitted::add,YES));
            var result=obj("type","function_call_output","call_id","c1","output","empty");
            boolean images=!selection.equals(PRO);
            if(images)result.put("output",list(obj("type","input_text","text","empty"),
                obj("type","input_image","image_url",PNG),obj("type","input_image","image_url",PNG)));
            first.getJSONArray("input").put(output.get(0)).put(output.get(1)).put(result);
            reject(()->provider.streamCodex(selection,first.toString().replace("main.cpp","other.cpp"),emitted::add,YES));
            emitted.clear();
            String raw=first.toString();
            provider.streamCodex(selection,raw,emitted::add,(chars,image)->
                check(image==images&&chars==raw.length()-(images?2L*PNG.length():0)));
            check(two.closed&&stats.usage==2&&stats.posts==2&&stats.delta==7&&queue.pending.isEmpty());
            check(two.sent().toString().contains(deep?SECRET:"opaque"));
            check(!emitted.toString().contains(SECRET)&&emitted.stream().anyMatch(x->x.contains("output_text.delta")));
            check(new JSONObject(emitted.get(emitted.size()-1)).getJSONObject("response").getJSONArray("output").length()==1);
            reject(()->provider.streamCodex(selection,first.toString().replace("c1","c2"),emitted::add,YES));
            if(!deep)reject(()->provider.streamCodex(selection,first.toString().replace("opaque","invented"),emitted::add,YES));
            var next=deep?new Selection("deepseek-flash","high"):new Selection("gpt-5.4","high");
            reject(()->provider.streamCodex(next,request(next).toString(),emitted::add,YES));
            // A fresh login starts a new directory session, including with the same key.
            var owner=vendor.profile();
            vendor.configure(KEY);
            check(owner.equals(vendor.profile())&&!provider.sessionActive());
            reject(()->provider.streamCodex(selection,first.toString(),emitted::add,YES));
            check(stats.posts==2&&queue.pending.isEmpty());
        }
    }
    static void longFlash()throws Exception{
        var queue=new Queue();
        var stats=new Stats();
        var flash=new Selection("deepseek-flash","high");
        var body=request(flash);
        body.getJSONArray("tools").put(obj("type","function","name","write","parameters",obj("type","object")));
        var history=body.getJSONArray("input");
        var picture=obj("type","input_image","image_url",PNG);
        history.getJSONObject(0).getJSONArray("content").put(picture).put(picture);
        int calls=0;
        String source="double f(double x) {\n"+"    x += 1.75e-04 * 0.25; // null\n".repeat(2048)+"    return x;\n}";
        try(var provider=new ApiProvider(DEEPSEEK,stats,queue)){
            for(int turn=1;turn<=14;turn++){
                var items=new ArrayList<JSONObject>();
                items.add(obj("type","reasoning","id","rs_"+turn,"summary",JSONObject.NULL,
                    "content",list(obj("type","reasoning_text","text",SECRET+turn,"annotations",JSONObject.NULL,"logprobs",list()))));
                if(turn==14)items.add(answer());
                else for(int i=0;i<(turn<=7?2:1);i++){
                    calls++;
                    var call=call().put("id","fc_"+calls).put("call_id","call_"+calls);
                    if(turn==10)call.put("name","write").put("arguments",obj("path","main.cpp","text",source).toString());
                    items.add(call);
                }
                String data=frames(items.toArray(JSONObject[]::new)).replace("resp_1","resp_"+turn)
                    .replaceFirst("\"logprobs\":\\[\\]","\"logprobs\":null");
                if(turn==14){
                    // Many discarded deltas should not exhaust the per-message allocation.
                    String delta=sse(obj("type","response.reasoning_text.delta","delta",SECRET+" ".repeat(8192)));
                    data=data.replace("event: response.output_item.done",delta.repeat(513)+"event: response.output_item.done");
                }
                var r=queue.reply("https://api.deepseek.com/responses",KEY,data);
                var emitted=new ArrayList<String>();
                provider.streamCodex(flash,body.toString(),emitted::add,(n,image)->check(image));
                check(stats.posts==turn&&stats.usage==turn&&r.closed&&queue.pending.isEmpty());
                check(!emitted.toString().contains(SECRET));
                var wire=r.sent().getJSONArray("input");
                int restored=0;
                for(int n=0;n<wire.length();n++){
                    var item=wire.getJSONObject(n);
                    if(item.getString("type").equals("reasoning")){
                        restored++;
                        check(item.getJSONArray("content").getJSONObject(0).getString("text").equals(SECRET+restored));
                    }
                }
                check(restored==turn-1);
                var result=new JSONObject(emitted.get(emitted.size()-1)).getJSONObject("response").getJSONArray("output");
                check(result.length()==items.size());
                for(int i=0;i<result.length();i++)history.put(result.get(i));
                if(turn<14)for(int i=result.length()-1;i>0;i--){
                    String id=result.getJSONObject(i).getString("call_id");
                    var output=obj("type","function_call_output","call_id",id,"output","null");
                    if(turn==8)output.put("output",list(obj("type","input_text","text","null"),picture));
                    history.put(output);
                }
            }
        }
        check(stats.posts==14&&stats.usage==14&&calls==20);
        System.out.println("PASS DeepSeek Flash 14 responses / 20 calls, multi-image, reordered results, long C++, >8 MiB SSE");
    }
    static void diagnostics()throws Exception{
        var queue=new Queue();
        var stats=new Stats();
        var emitted=new ArrayList<String>();
        try(var p=new ApiProvider(OPENAI,stats,queue)){
            String body=request(MINI).toString();
            blocked("REQ-101",()->p.streamCodex(MINI,"{\""+SECRET+"\":",emitted::add,YES));
            for(String key:List.of("service_tier","system_messages","access_programs","stream_options","prompt_cache_options"))
                blocked("REQ-101",()->p.streamCodex(MINI,request(MINI).put(key,SECRET).toString(),emitted::add,YES));
            blocked("REQ-102",()->p.streamCodex(MINI,body.replace(MINI.slug(),SECRET),emitted::add,YES));
            blocked("REQ-103",()->p.streamCodex(MINI,request(MINI).put("store",true).toString(),emitted::add,YES));
            blocked("REQ-104",()->p.streamCodex(MINI,request(MINI).put("tools",list()).toString(),emitted::add,YES));
            blocked("REQ-105",()->p.streamCodex(MINI,body.replace("input_text","input_file"),emitted::add,YES));
            blocked("REQ-106",()->p.streamCodex(MINI,request(MINI).put("input",list(call())).toString(),emitted::add,YES));
            var receipt=obj("type","function_call_output","call_id","unknown","output",SECRET);
            blocked("REQ-107",()->p.streamCodex(MINI,request(MINI).put("input",list(receipt)).toString(),emitted::add,YES));
            var continuation=obj("type","reasoning","encrypted_content",SECRET);
            blocked("REQ-108",()->p.streamCodex(MINI,request(MINI).put("input",list(continuation)).toString(),emitted::add,YES));
            var photo=request(MINI);
            photo.getJSONArray("input").getJSONObject(0).getJSONArray("content").put(obj("type","input_image","image_url",SECRET));
            blocked("REQ-109",()->p.streamCodex(MINI,photo.toString(),emitted::add,YES));
            check(stats.posts==0&&emitted.isEmpty());
        }
        String good=frames(call());
        var invalid=new LinkedHashMap<String,String>();
        invalid.put("SSE-101",good);
        invalid.put("SSE-103",": "+"x".repeat(8*1024*1024)+"\r\n\r\n"+good);
        invalid.put("SSE-104","data: "+SECRET+"\n\n");
        invalid.put("SSE-105",good.replaceFirst("resp_1","changed"));
        invalid.put("SSE-106",good.replace("response.completed","response.failed"));
        invalid.put("SSE-107",good.substring(0,good.indexOf("event: response.completed")));
        invalid.put("SSE-108",good.replace("\"usage\":","\"model\":\""+SECRET+"\",\"usage\":"));
        invalid.put("SSE-109",frames(call(),call().put("call_id","c2")));
        invalid.put("SSE-110",good.replaceFirst("main.cpp","other.cpp"));
        invalid.put("SSE-111",frames(obj("type","reasoning","content",list(obj("type","reasoning_text","text",JSONObject.NULL))),call()));
        invalid.put("SSE-112",frames(call(),call().put("id","fc_2")));
        invalid.put("SSE-113",frames(call().put("arguments","null")));
        invalid.put("SSE-114",frames(answer().put("content",list(obj("type","output_text","text",JSONObject.NULL)))));
        invalid.put("SSE-115",frames(obj("type","web_search_call","id","wc1")));
        for(var test:invalid.entrySet()){
            boolean deep=test.getKey().equals("SSE-111");
            ApiVendor vendor=deep?DEEPSEEK:OPENAI;
            var model=deep?PRO:MINI;
            try(var p=new ApiProvider(vendor,stats,queue)){
                emitted.clear();
                int start=stats.posts;
                var r=queue.reply(vendor.codexUrl(),KEY,test.getValue());
                if(test.getKey().equals("SSE-101"))r.mime="application/json";
                blocked(test.getKey(),()->p.streamCodex(model,request(model).toString(),emitted::add,YES));
                check(r.closed&&stats.posts==start+1&&queue.pending.isEmpty());
                check(emitted.stream().noneMatch(x->x.contains("output_item.done")||x.contains("response.completed")));
            }
        }
        var decoder=new CodexResponses();
        blocked("SSE-102",()->decoder.forward(new ByteArrayInputStream(new byte[]{(byte)0xff}),
            "text/event-stream",stats,()->{},emitted::add));
        var text=answer().put("content",list(obj("type","output_text","text","null")));
        String fixture=frames(text).replace("\"usage\":","\"model\":\"gpt-5.4-mini-2026-03-17\",\"usage\":")
            .replace("\n","\r\n");
        try(var p=new ApiProvider(OPENAI,stats,queue)){
            emitted.clear();
            queue.reply(ENDPOINT,KEY,fixture);
            p.streamCodex(MINI,request(MINI).toString(),emitted::add,YES);
            check(emitted.get(emitted.size()-1).contains("\"text\":\"null\""));
        }
        try(var p=new ApiProvider(OPENAI,stats,queue)){
            var req=request(MINI);
            var tool=req.getJSONArray("tools").getJSONObject(0);
            tool.put("namespace","null");
            blocked("REQ-104",()->p.streamCodex(MINI,req.toString(),emitted::add,YES));
            tool.put("namespace",JSONObject.NULL);
            String callFrame=frames(call()).replaceFirst("\"call_id\":","\"namespace\":null,\"call_id\":");
            var first=queue.reply(ENDPOINT,KEY,callFrame);
            p.streamCodex(MINI,req.toString(),emitted::add,YES);
            check(!first.sent().toString().contains("namespace"));
            var oldCall=call().put("namespace","null");
            req.getJSONArray("input").put(oldCall).put(obj("type","function_call_output","call_id","c1","output","null"));
            blocked("REQ-106",()->p.streamCodex(MINI,req.toString(),emitted::add,YES));
            oldCall.put("namespace",JSONObject.NULL);
            var second=queue.reply(ENDPOINT,KEY,frames(call().put("call_id","c2").put("namespace","null")));
            blocked("SSE-112",()->p.streamCodex(MINI,req.toString(),emitted::add,YES));
            check(!second.sent().toString().contains("namespace"));
        }
        System.out.println("PASS request/stream diagnostics, redaction, CRLF, null text, snapshots, no auto-retry");
    }
    static void compaction()throws Exception{
        var queue=new Queue();
        var emitted=new ArrayList<String>();
        for(boolean malicious:List.of(false,true)){
            try(var provider=new ApiProvider(OPENAI,new Stats(),queue)){
                var compact=request(MINI).put("tools",list()).put("parallel_tool_calls",false);
                reject(()->provider.streamCodex(MINI,compact.toString(),emitted::add,YES));
                queue.reply(ENDPOINT,KEY,frames(call()));
                provider.streamCodex(MINI,request(MINI).toString(),emitted::add,YES);
                emitted.clear();
                compact.getJSONArray("input").put(call()).put(obj("type","function_call_output","call_id","c1","output","empty"))
                    .put(obj("type","message","role","user","content",list(obj("type","input_text","text","summarize"))));
                reject(()->provider.streamCodex(MINI,compact.put("parallel_tool_calls",true).toString(),emitted::add,YES));
                compact.put("parallel_tool_calls",false);
                if(malicious){
                    queue.reply(ENDPOINT,KEY,frames(call().put("id","fc_bad").put("call_id","bad")));
                    reject(()->provider.streamCodex(MINI,compact.toString(),emitted::add,YES));
                    check(emitted.stream().noneMatch(x->x.contains("output_item.done")||x.contains("response.completed")));
                }else{
                    queue.reply(ENDPOINT,KEY,frames(answer()));
                    provider.streamCodex(MINI,compact.toString(),emitted::add,YES);
                    queue.reply(ENDPOINT,KEY,frames(call().put("id","fc_2").put("call_id","c2")));
                    provider.streamCodex(MINI,request(MINI).toString(),emitted::add,YES);
                    check(emitted.get(emitted.size()-1).contains("c2"));
                }
                check(queue.pending.isEmpty());
            }
        }
    }
    static void negative()throws Exception{
        var queue=new Queue();
        var stats=new Stats();
        var emitted=new ArrayList<String>();
        try(var p=new ApiProvider(OPENAI,stats,queue)){
            var image=obj("type","input_image","image_url","https://untrusted.invalid/image");
            var remote=request(MINI);
            remote.getJSONArray("input").getJSONObject(0).getJSONArray("content").put(image);
            for(JSONObject invalid:List.of(remote,request(MINI).put("stream",false),request(MINI).put("store",true),
                    request(MINI).put("model","gpt-5.4"),request(MINI).put("previous_response_id","resp_1"),
                    request(MINI).put("reasoning",obj("effort","max")),request(MINI).put("tools",list(obj("type","web_search")))))
                reject(()->p.streamCodex(MINI,invalid.toString(),emitted::add,YES));
            reject(()->p.streamCodex(MINI,request(MINI).toString(),emitted::add,(n,i)->{throw new IOException();}));
            check(stats.posts==0&&emitted.isEmpty());
        }
        check(!GEMINI.codexSupported("","")&&!CLAUDE.codexSupported("","")&&!OPENAI.codexSupported("","max"));
        var picture=request(PRO);
        picture.getJSONArray("input").getJSONObject(0).getJSONArray("content").put(obj("type","input_image","image_url",PNG));
        try(var p=new ApiProvider(DEEPSEEK,stats,queue)){
            blocked("REQ-111",()->p.streamCodex(PRO,picture.toString(),emitted::add,YES));
        }
        String good=frames(call());
        for(String invalid:List.of(good.replaceFirst("main.cpp","other.cpp"),good.replaceFirst("resp_1","other"),
                good.replace("\"output_index\":0","\"output_index\":0.1"),
                good.replace("\"usage\":","\"store\":true,\"usage\":"),good.replace("\"usage\":","\"model\":\"other\",\"usage\":"),
                good.substring(0,good.indexOf("event: response.completed")),good+"data: [DONE]\n\ndata: [DONE]\n\n",
                good.replace("response.completed","response.failed"),good.replace("response.completed","response.incomplete"),
                good.replace("response.completed","response.cancelled"),good.replace("read","shell"),
                good.replace("call_id\"","call_id\":\"bad\",\"call_id\""),good+good,frames(call(),call().put("id","fc_2")),
                frames(call(),call().put("call_id","c2")),frames(obj("type","web_search_call","id","wc1")))){
            try(var p=new ApiProvider(OPENAI,stats,queue)){
                emitted.clear();
                var r=queue.reply(ENDPOINT,KEY,invalid);
                reject(()->p.streamCodex(MINI,request(MINI).toString(),emitted::add,YES));
                check(r.closed&&emitted.stream().noneMatch(x->x.contains("output_item.done")||x.contains("response.completed")));
            }
        }
        for(int code:List.of(307,401,429,500,200)){
            try(var p=new ApiProvider(OPENAI,stats,queue)){
                Response r=queue.reply(ENDPOINT,KEY,SECRET);
                r.status=code;
                r.mime="application/json";
                reject(()->p.streamCodex(MINI,request(MINI).toString(),emitted::add,YES));
                check(r.closed&&queue.pending.isEmpty());
            }
        }
        for(boolean revoke:List.of(true,false)){
            try(var p=new ApiProvider(OPENAI,stats,queue)){
                emitted.clear();
                queue.reply(ENDPOINT,KEY,good);
                reject(()->p.streamCodex(MINI,request(MINI).toString(),frame->{
                    emitted.add(frame);
                    if(revoke)try{OPENAI.configure(null);OPENAI.configure(KEY);}catch(IOException bad){throw new AssertionError(bad);}
                    else p.close();
                },YES));
                check(emitted.size()==1&&!p.sessionActive());
            }finally{OPENAI.configure(KEY);}
        }
    }
    static final String MODELS="https://api.openai.com/v1/models";
    static final String CATALOG=obj("models",list(obj("slug",MINI.slug(),"visibility","list","supports_tools",true,
        "input_modalities",list("text","image"),"supported_reasoning_levels",list("high")))).toString();
    static void mockSiwc(Queue queue){
        // This factory only exists for this standalone JVM after the real TLS tests.
        URL.setURLStreamHandlerFactory(scheme->!scheme.equals("https")?null:new URLStreamHandler(){
            protected URLConnection openConnection(URL url){return queue.connection(url);}
        });
    }
    static JSONObject lite(String kind){
        var req=request(MINI);
        var group=obj("type","namespace","name","functions","tools",req.remove("tools"));
        var declaration=obj("type","additional_tools","id","tools_1","role","developer","tools",list(group));
        var metadata=obj("request_kind",kind,"private",SECRET);
        if(kind.equals("compaction"))metadata.put("compaction",obj());
        return req.put("parallel_tool_calls",false)
            .put("input",list(declaration,req.getJSONArray("input").get(0)))
            .put("client_metadata",obj("x-codex-turn-metadata",metadata.toString()));
    }
    static String convert(String provider,JSONObject request,boolean established)throws Exception{
        return CodexWire.standard(provider,request,request.toString(),established);
    }
    static final String ASTRA="gpt-6.3-astra";
    static String autoBody(boolean codex)throws Exception{
        if(codex)return convert("CHATGPT",lite("turn").put("model",ASTRA),false);
        var req=request(MINI);
        return obj("model",ASTRA,"stream",true,"store",false,"input",req.get("input"),"tools",
            list(obj("type","namespace","name","studio","tools",req.get("tools")))).toString();
    }
    static JSONObject completed(JSONObject item){
        return obj("id","resp_1","object","response","status","completed","model",ASTRA,"output",list(item),
            "usage",obj("input_tokens",42,"input_tokens_details",obj("cached_tokens",3),"output_tokens",8));
    }
    // Real account transport for Codex or ADK. Only the account store and
    // HTTPS connection are fixtures. A replay exhausts the URL queue.
    static JSONObject autoReply(Queue queue,boolean codex,String type,String data,String problem)throws Exception{
        return autoReply(queue,codex,type,data,problem,false);
    }
    static JSONObject autoReply(Queue queue,boolean codex,String type,String data,String problem,boolean quota)throws Exception{
        var auth=new ChatGptAuth();
        var stats=new Stats();
        var result=new ArrayList<String>();
        var models=CATALOG.replace(MINI.slug(),ASTRA);
        try(var p=new ChatGptProvider(auth,stats)){
            queue.reply(MODELS,"synthetic-token-1",models);
            p.models(false);
            check(p.agentSpec(Selection.AUTO,false).id().equals(ASTRA));
            var post=queue.reply(ENDPOINT,"synthetic-token-3",data);
            post.codex=codex;
            post.mime=type;
            post.fragmented=true; // Split BOM, field names, JSON, UTF-8 and CRLF at every byte.
            String request=autoBody(codex);
            Attempt send=()->{
                if(codex)p.streamCodex(Selection.AUTO,request,result::add,YES);
                else p.stream(Selection.AUTO,request,result::add,YES);
            };
            JSONObject terminal=null;
            if(problem==null){
                send.run();
                check(stats.usage==1&&!result.isEmpty());
                terminal=new JSONObject(result.get(result.size()-1));
                if(codex){
                    check(terminal.getString("type").equals("response.completed"));
                    terminal=terminal.getJSONObject("response");
                    check(result.stream().filter(e->e.contains("response.completed")).count()==1);
                    check(result.stream().filter(e->e.contains("response.output_item.done")).count()==1);
                }
                var output=terminal.getJSONArray("output");
                check(output.length()==1);
                var item=output.getJSONObject(0);
                if(item.getString("type").equals("function_call"))
                    check(item.getString("call_id").equals("c1")&&item.getString("name").equals("read")
                        &&item.getString("arguments").equals(call().getString("arguments")));
                else check(item.getJSONArray("content").getJSONObject(0).getString("text").equals("CHECKED"));
            }else{
                if(codex){
                    var failure=blocked(problem,send);
                    check((failure.reason==Reason.QUOTA)==quota);
                    if(quota){
                        check(failure.getMessage().contains("HTTP 200"));
                        if(data.contains("subscription_sharing_usage_limit_exceeded"))check(failure.getMessage().contains("用量"));
                    }
                }else reject(send);
                check(result.stream().noneMatch(e->e.contains("response.completed")||e.contains("output_item.done")||e.contains("function_call")));
            }
            check(!result.toString().contains(SECRET));
            check(post.closed&&stats.posts==1&&auth.tokens==3&&queue.pending.isEmpty());
            check(!post.sent().has("reasoning")&&ASTRA.equals(post.sent().getString("model")));
            checkPlanTools(post.sent(),codex?"functions":"studio");
            return terminal;
        }
    }
    static void checkPlanTools(JSONObject body,String namespace){
        var groups=body.getJSONArray("tools");
        var group=groups.getJSONObject(0);
        check(groups.length()==1&&group.getString("type").equals("namespace")
            &&group.getString("name").equals(namespace));
        var functions=group.getJSONArray("tools");
        check(functions.length()>0);
        for(int i=0;i<functions.length();i++){
            var tool=functions.getJSONObject(i);
            check(tool.getString("type").equals("function")&&!tool.has("namespace")&&!tool.has("defer_loading"));
        }
    }
    static String metadata(){
        var prefix=new StringBuilder("\ufeff \t\r\n: 心跳\r\nid: 1\r\nretry: 1000\r\n\r\n");
        for(String kind:List.of("codex.response.metadata","response.metadata","responsesapi.websocket_timing"))
            prefix.append(sse(obj("type",kind,"private",SECRET,"item",call().put("name","shell"))));
        return prefix.toString();
    }
    static String finish(JSONObject item,JSONObject terminal){
        String first=frames(item);
        return first.substring(0,first.indexOf("event: response.completed"))
            +sse(obj("type","response.completed","response",terminal));
    }
    static String turn(Object value){
        return finish(call(),completed(call()).put("end_turn",value));
    }
    static void planErrors(Queue queue)throws Exception{
        String created=sse(obj("type","response.created","response",obj("id","resp_1")));
        var limits=Set.of("subscription_sharing_usage_limit_exceeded","insufficient_quota","rate_limit_exceeded");
        var codes=new ArrayList<>(limits);
        codes.addAll(List.of("subscription_sharing_usage_unavailable","subscription_sharing_user_not_eligible",
            "subscription_sharing_usage_limit_exceeded_fake"));
        for(String code:codes){
            var error=obj("message",SECRET,"code",code,"param",SECRET);
            var failed=obj("type","response.failed","response",obj("id","resp_1","status","failed","error",error));
            boolean quota=limits.contains(code);
            for(String prefix:List.of("",created)){
                for(var event:List.of(failed,obj("type","error","message",SECRET,"code",code),
                        obj("type","error","error",error)))
                    autoReply(queue,true,null,prefix+sse(event),"SSE-106",quota);
            }
            for(var body:List.of(failed,obj("error",error)))
                autoReply(queue,true,"application/json",body.toString(),"BODY-104",quota);
        }
    }
    static void planItems(Queue queue)throws Exception{
        for(String ns:List.of("","functions")){
            var item=call().put("namespace",ns);
            for(String data:List.of(finish(item,completed(call())),finish(call(),completed(item)))){
                var response=autoReply(queue,true,null,data,null);
                check(!response.getJSONArray("output").getJSONObject(0).has("namespace"));
                // The fixture reports input/output but no total. autoReply
                // requires exactly one host receipt, even with no native usage.
                check(!response.has("usage"));
            }
        }
        for(Object ns:List.of("studio","shell"," functions",1))
            autoReply(queue,true,null,frames(call().put("namespace",ns)),"SSE-112");
        for(boolean details:List.of(false,true)){
            var response=completed(call());
            var usage=response.getJSONObject("usage").put("total_tokens",50);
            usage.put("output_tokens_details",details?obj("reasoning_tokens",5):obj());
            var nativeUsage=autoReply(queue,true,null,finish(call(),response),null).getJSONObject("usage");
            check(nativeUsage.getLong("input_tokens")==42&&nativeUsage.getLong("output_tokens")==8
                &&nativeUsage.getLong("total_tokens")==50);
            check(nativeUsage.getJSONObject("input_tokens_details").getLong("cached_tokens")==3);
            if(details)check(nativeUsage.getJSONObject("output_tokens_details").getLong("reasoning_tokens")==5);
            else check(!nativeUsage.has("output_tokens_details"));
        }
    }
    static void interruptedPlan(Queue queue)throws Exception{
        for(String stop:List.of("socket","revoke","close")){
            var auth=new ChatGptAuth();
            var stats=new Stats();
            try(var p=new ChatGptProvider(auth,stats)){
                queue.reply(MODELS,"synthetic-token-1",CATALOG);
                p.models(false);
                p.agentSpec(MINI,false);
                var post=queue.reply(ENDPOINT,"synthetic-token-3",metadata()+frames(call()));
                post.mime=null;
                // Even when the terminal event arrived, an I/O failure in
                // place of clean EOF must not release the pending tool.
                post.brokenEof=stop.equals("socket");
                var created=new AtomicInteger();
                Attempt send=()->p.streamCodex(MINI,convert("CHATGPT",lite("turn"),false),event->{
                    check(new JSONObject(event).getString("type").equals("response.created"));
                    created.incrementAndGet();
                    if(stop.equals("revoke"))auth.session++;
                    if(stop.equals("close"))p.close();
                },YES);
                if(post.brokenEof)blocked("SSE-102",send);
                else{reject(send);check(!p.sessionActive());}
                check(post.closed&&stats.posts==1&&stats.usage==0&&queue.pending.isEmpty()&&created.get()==1);
            }
        }
    }
    static void framing(Queue queue)throws Exception{
        String stream=frames(call());
        String json="application/json; private="+SECRET;
        for(String type:new String[]{null,"",json,"text/plain","application/octet-stream","text/event-stream"}){
            autoReply(queue,true,type,metadata()+stream,null);
            autoReply(queue,false,type,metadata()+frames(call().put("namespace","studio")),null);
            autoReply(queue,true,type,frames(answer()).replace("\n","\r\n"),null);
            autoReply(queue,false,type,frames(answer()),null);
        }
        for(boolean value:List.of(false,true)){
            var response=autoReply(queue,true,json,turn(value),null);
            check(Boolean.valueOf(value).equals(response.get("end_turn")));
        }
        check(autoReply(queue,true,json,turn(JSONObject.NULL),null).isNull("end_turn"));
        for(Object value:List.of("true",1))autoReply(queue,true,json,turn(value),"SSE-107");

        for(var item:List.of(answer(),call())){
            var complete=completed(item);
            String wrapped=obj("type","response.completed","response",complete).toString();
            for(String body:List.of(complete.toString(),wrapped)){
                autoReply(queue,true,json,body,"BODY-103");
                autoReply(queue,false,json,body,"ADK");
            }
        }
        for(String body:List.of("","\ufeff   \r\n"))autoReply(queue,true,json,body,"BODY-101");
        autoReply(queue,true,null,"\n<html>"+SECRET+"</html>","BODY-102");
        for(String body:List.of(obj("error",obj("message",SECRET)).toString(),obj("detail",SECRET).toString(),
                obj("error",obj("code","subscription_sharing_user_not_eligible","message",SECRET)).toString(),
                obj("status","failed","message",SECRET).toString(),obj("type","response.failed","message",SECRET).toString())){
            autoReply(queue,true,json,body,"BODY-104");
            autoReply(queue,false,json,body,"ADK");
        }
        for(String body:List.of("not SSE "+SECRET,"{"+SECRET,completed(call())+" "+SECRET,
                completed(call()).toString()+completed(answer()),"{\"id\":1,\"id\":2}"))
            autoReply(queue,true,"x-"+SECRET+"/untrusted",body,"BODY-105");
        for(String body:List.of("","<html>"+SECRET,SECRET,"{"+SECRET))autoReply(queue,false,json,body,"ADK");
        for(String body:List.of(stream.substring(0,stream.indexOf("event: response.completed")),
                stream+stream,stream+"data: [DONE]\n\ndata: [DONE]\n\n",stream+"<html>"+SECRET,
                stream+completed(answer()),stream+sse(obj("type","response.failed","error",SECRET))))
            autoReply(queue,true,json,body,"SSE-107");
        autoReply(queue,true,null,stream.replace("response.completed","response.failed"),"SSE-106");
        autoReply(queue,true,json,sse(obj("type","response.metadata","error",SECRET))+stream,"SSE-106");
        autoReply(queue,true,null,stream.replaceFirst("main.cpp",SECRET),"SSE-110");
        autoReply(queue,true,null,frames(call().put("name","shell")),"SSE-112");
        planErrors(queue);
        planItems(queue);
        interruptedPlan(queue);
        for(var vendor:List.of(OPENAI,DEEPSEEK)){
            var model=vendor==OPENAI?MINI:PRO;
            var stats=new Stats();
            try(var p=new ApiProvider(vendor,stats,queue)){
                for(String mime:new String[]{null,json,"text/plain"}){
                    var post=queue.reply(vendor.codexUrl(),KEY,stream);
                    post.mime=mime;
                    blocked("SSE-101",()->p.streamCodex(model,request(model).toString(),e->{throw new AssertionError();},YES));
                    check(post.closed&&queue.pending.isEmpty());
                }
                queue.reply(vendor.codexUrl(),KEY,sse(obj("type","codex.response.metadata"))+stream);
                blocked("SSE-105",()->p.streamCodex(model,request(model).toString(),e->{throw new AssertionError();},YES));
                var valid=queue.reply(vendor.codexUrl(),KEY,turn(true).replace(ASTRA,model.slug()));
                p.streamCodex(model,request(model).toString(),e->check(!e.contains("end_turn")),YES);
                check(valid.closed&&stats.posts==5&&stats.usage==1&&queue.pending.isEmpty());
            }
        }
        System.out.println("PASS SIWC AUTO gpt-6.3-astra HTTP 200, mislabeled SSE, ADK transport control, metadata, end_turn,"
            +" body diagnostics, no retries, no unconfirmed tools, strict API MIME");
    }
    static void siwc()throws Exception{
        var queue=new Queue();
        mockSiwc(queue);
        framing(queue);
        blocked("REQ-MENU",()->convert("DEEPSEEK",lite("turn"),false));
        blocked("REQ-MENU",()->convert("CHATGPT",lite("compaction"),false));
        blocked("REQ-MENU",()->convert("CHATGPT",lite("invalid"),true));
        var top=request(MINI).put("client_metadata",lite("compaction").get("client_metadata"));
        blocked("REQ-MENU",()->convert("CHATGPT",top,false));
        blocked("REQ-MENU",()->convert("CHATGPT",top,true));
        var invalid=lite("turn").put("client_metadata",obj("x-codex-turn-metadata",obj("request_kind","turn")));
        blocked("REQ-MENU",()->convert("CHATGPT",invalid,true));
        String summary=convert("CHATGPT",lite("compaction"),true);
        check(!summary.contains(SECRET)&&new JSONObject(summary).getJSONArray("tools").length()==0);
        ChatGptAuth auth=new ChatGptAuth();
        Stats stats=new Stats();
        try(var p=new ChatGptProvider(auth,stats)){
            queue.reply(MODELS,"synthetic-token-1",CATALOG);
            p.models(false);
            check(p.agentSpec(MINI,false).id().equals(MINI.slug()));
            var post=queue.reply(ENDPOINT,"synthetic-token-3",frames(
                obj("type","reasoning","id","rs_1","summary",list(),"encrypted_content","opaque-siwc"),call()));
            var result=new ArrayList<String>();
            p.streamCodex(MINI,convert("CHATGPT",lite("turn"),false),result::add,YES);
            checkPlanTools(post.sent(),"functions");
            check(!post.sent().toString().contains(SECRET));
            check(post.closed&&stats.usage==1&&result.get(result.size()-1).contains("call_id"));
            var next=request(MINI);
            next.getJSONArray("input").getJSONObject(0).put("role","system");
            next.getJSONArray("tools").getJSONObject(0).put("defer_loading",false);
            var output=new JSONObject(result.get(result.size()-1)).getJSONObject("response").getJSONArray("output");
            check(!output.getJSONObject(1).has("namespace"));
            next.getJSONArray("input").put(output.get(0)).put(output.get(1))
                .put(obj("type","function_call_output","call_id","c1","output","empty"));
            var followup=queue.reply(ENDPOINT,"synthetic-token-4",frames(answer()));
            p.streamCodex(MINI,next.toString(),result::add,YES);
            check(followup.closed&&stats.usage==2&&followup.sent().toString().contains("opaque-siwc"));
            checkPlanTools(followup.sent(),"functions");
            var sent=followup.sent().getJSONArray("input");
            check(sent.getJSONObject(0).getString("role").equals("developer"));
            check(sent.getJSONObject(2).getString("namespace").equals("functions"));
            check(sent.getJSONObject(2).getString("call_id").equals(sent.getJSONObject(3).getString("call_id")));
            // Explicit refresh invalidates the selected model. Rotating access tokens alone do not reload the directory.
            queue.reply(MODELS,"synthetic-token-5",CATALOG.replace(MINI.slug(),ASTRA));
            p.models(false);
            reject(()->p.streamCodex(MINI,request(MINI).toString(),result::add,YES));
            check(queue.pending.isEmpty()&&stats.posts==2);
            auth.session++;
            reject(()->p.streamCodex(MINI,request(MINI).toString(),result::add,YES));
            check(auth.tokens==6&&!p.sessionActive());
        }
        // The subscription transport must not replace the decoder's safe
        // stage code with a generic login or network error.
        try(var p=new ChatGptProvider(new ChatGptAuth(),stats)){
            queue.reply(MODELS,"synthetic-token-1",CATALOG);
            p.models(false);
            p.agentSpec(MINI,false);
            queue.reply(ENDPOINT,"synthetic-token-3",frames(call()).replaceFirst("main.cpp",SECRET));
            blocked("SSE-110",()->p.streamCodex(MINI,convert("CHATGPT",lite("turn"),false),x->{},YES));
            check(queue.pending.isEmpty()&&stats.posts==3);
        }
    }
    static void tls(String path)throws Exception{
        var store=KeyStore.getInstance("PKCS12");
        char[] password="fixture-only".toCharArray();
        try(var file=new FileInputStream(path)){store.load(file,password);}
        var key=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        key.init(store,password);
        var serverContext=SSLContext.getInstance("TLS");
        serverContext.init(key.getKeyManagers(),null,null);
        var trust=KeyStore.getInstance("PKCS12");
        trust.load(null,null);
        trust.setCertificateEntry("loopback",store.getCertificate("loopback"));
        var trustManager=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManager.init(trust);
        var client=SSLContext.getInstance("TLS");
        client.init(null,trustManager.getTrustManagers(),null);
        var server=HttpsServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var reached=new AtomicInteger();
        server.setHttpsConfigurator(new HttpsConfigurator(serverContext));
        server.createContext("/responses",exchange->{
            try(exchange){
                reached.incrementAndGet();
                check(exchange.getRequestHeaders().getFirst("Authorization").equals("Bearer "+KEY));
                check(new JSONObject(new String(exchange.getRequestBody().readAllBytes(),UTF_8)).getString("model").equals(MINI.slug()));
                byte[] data=frames(answer()).getBytes(UTF_8);
                exchange.getResponseHeaders().set("Content-Type","text/event-stream");
                exchange.sendResponseHeaders(200,data.length);
                exchange.getResponseBody().write(data);
            }
        });
        server.start();
        try{
            for(String mode:List.of("untrusted","hostname","trusted")){
                var stats=new Stats();
                try(var p=new ApiProvider(OPENAI,stats,url->{
                    check(url.toExternalForm().equals(ENDPOINT));
                    String host=mode.equals("hostname")?"localhost":"127.0.0.1";
                    var local=new URL("https",host,server.getAddress().getPort(),"/responses");
                    var h=(HttpsURLConnection)local.openConnection(Proxy.NO_PROXY);
                    if(!mode.equals("untrusted"))h.setSSLSocketFactory(client.getSocketFactory());
                    return h;
                })){
                    Attempt run=()->p.streamCodex(MINI,request(MINI).toString(),x->{},YES);
                    if(mode.equals("trusted")){run.run();check(stats.usage==1&&reached.get()==1);}
                    else{reject(run);check(stats.usage==0&&reached.get()==0);}
                }
            }
        }finally{server.stop(0);}
    }
    // stdin is a fixture pipe from test_transport.py, never an app or user session.
    static void validateProbe(ApiVendor vendor,String model,String effort,boolean images)throws Exception{
        var input=new BufferedReader(new InputStreamReader(System.in,UTF_8));
        var queue=new Queue();
        var selection=effort.isEmpty()?Selection.AUTO:new Selection(model,effort);
        String syntheticCatalog=CATALOG.replace(MINI.slug(),model);
        var stats=new ModelProvider.Observer(){};
        boolean compact=Boolean.getBoolean("probe.compact");
        int posts=0;
        try(AgentProvider provider=vendor==null?new ChatGptProvider(new ChatGptAuth(),stats):new ApiProvider(vendor,stats,queue)){
            if(vendor==null){
                mockSiwc(queue);
                queue.reply(MODELS,"synthetic-token-1",syntheticCatalog);
                provider.models(false);
            }
            check(provider.agentSpec(selection,images).id().equals(model));
            for(String line;(line=input.readLine())!=null;){
                var exchange=new JSONObject(line);
                var request=exchange.getJSONObject("request");
                var frames=exchange.getJSONArray("frames");
                boolean mislabeled=exchange.optBoolean("mislabeled");
                if(mislabeled)check(vendor==null&&effort.isEmpty());
                var reply=new StringBuilder(mislabeled?metadata():"");
                for(int i=0;i<frames.length();i++)reply.append(sse(frames.getJSONObject(i)));
                String token="synthetic-token-"+(posts+3);
                var r=queue.reply(vendor==null?ENDPOINT:vendor.codexUrl(),vendor==null?token:KEY,reply.toString());
                if(mislabeled){
                    r.mime=switch(posts%3){case 0->null;case 1->"application/json";default->"text/plain";};
                    r.fragmented=true;
                }
                var verified=new JSONArray();
                var body=convert(vendor==null?"CHATGPT":vendor.name(),request,posts>0);
                provider.streamCodex(selection,body,frame->verified.put(new JSONObject(frame)),YES);
                check(r.closed&&!verified.toString().contains(SECRET));
                if(vendor==null&&r.sent().getJSONArray("tools").length()>0)checkPlanTools(r.sent(),"functions");
                if(effort.isEmpty())check(!r.sent().has("reasoning"));
                if(images){
                    var urls=new ArrayList<String>();
                    var items=r.sent().getJSONArray("input");
                    for(int i=0;i<items.length();i++){
                        var item=items.getJSONObject(i);
                        var parts=item.optJSONArray(item.has("output")?"output":"content");
                        if(parts==null)continue;
                        for(int j=0;j<parts.length();j++){
                            var part=parts.getJSONObject(j);
                            if("input_image".equals(part.optString("type")))urls.add(part.getString("image_url"));
                        }
                    }
                    check(urls.size()==(posts==0?2:3)&&!urls.get(0).equals(PNG)&&urls.get(1).equals(PNG));
                    if(posts>0)check(urls.get(2).equals(PNG));
                }
                if(posts>0)check(r.sent().toString().contains(vendor==DEEPSEEK?SECRET:"opaque-test-continuation")
                    ==(!compact||posts==1));
                posts++;
                System.out.println(verified);
            }
        }
        check(posts==(compact?7:6));
    }
    public static void main(String[] args)throws Exception{
        OPENAI.configure(KEY);DEEPSEEK.configure(KEY);
        if(args.length==4){validateProbe(args[0].equals("CHATGPT")?null:ApiVendor.valueOf(args[0]),args[1],args[2],
            Boolean.parseBoolean(args[3]));return;}
        tls(args[0]);
        rounds(OPENAI,MINI);
        rounds(DEEPSEEK,PRO);
        rounds(DEEPSEEK,new Selection("deepseek-flash","low"));
        longFlash();
        diagnostics();
        compaction();
        negative();
        siwc();
        System.out.println("PASS Codex Responses: mock OpenAI, DeepSeek, SIWC rollover, rejection, stop, TLS");
    }
}
