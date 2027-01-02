package dev.vklab.lab;

import java.io.*;
import java.net.*;
import java.security.cert.Certificate;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.HttpsURLConnection;
import org.json.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.ModelProvider.*;

/** In-memory HTTPS fixture used by both the Android exercise and the JVM smoke test. */
class ProviderContract {
    static final String KEY="synthetic-test-value-";
    static final String ANSWER="{\"action\":\"answer\",\"message\":\"离线预览\"}";
    static final String DONE="{\"action\":\"done\",\"message\":\"离线完成\"}";
    private static void check(boolean ok,String reason){if(!ok)throw new AssertionError(reason);}
    private static String event(JSONObject row){return "data: "+row+"\n\n";}
    static String wire(ApiVendor vendor,String raw,boolean tool)throws Exception{
        var action=tool?new JSONObject(raw):null;
        String name=tool?(String)action.remove("action"):"";
        if(name.equals("done")){tool=false;raw=action.getString("message");}
        String text=tool?action.toString():raw;
        int half=text.length()/2;
        String id="id-"+java.util.UUID.randomUUID();
        var stream=new StringBuilder();
        if(vendor==ApiVendor.CLAUDE){
            stream.append(event(obj("type","message_start","message",obj("id",id,"type","message","model",vendor.ids.get(0),
                "role","assistant","content",new JSONArray(),"usage",obj("input_tokens",9,"cache_read_input_tokens",1)))));
            stream.append(event(obj("type","content_block_start","index",0,"content_block",tool?
                obj("type","tool_use","id",id,"name",name,"input",obj()):obj("type","text","text",""))));
            for(String part:List.of(text.substring(0,half),text.substring(half)))
                stream.append(event(obj("type","content_block_delta","index",0,"delta",tool?
                    obj("type","input_json_delta","partial_json",part):obj("type","text_delta","text",part))));
            return stream+event(obj("type","content_block_stop","index",0))+
                event(obj("type","message_delta","delta",obj("stop_reason",tool?"tool_use":"end_turn"),"usage",obj("output_tokens",6)))+
                event(obj("type","message_stop"));
        }
        if(vendor==ApiVendor.GEMINI){
            var parts=new JSONArray().put(obj("thought",true,"text","hidden-reasoning"))
                .put(tool?obj("functionCall",obj("name",name,"args",action),"thoughtSignature","hidden-signature"):obj("text",raw));
            return event(obj("candidates",new JSONArray().put(obj("content",obj("parts",parts)))))+
                event(obj("candidates",new JSONArray().put(obj("finishReason","STOP")),
                "usageMetadata",obj("promptTokenCount",10,"cachedContentTokenCount",1,"candidatesTokenCount",4,"thoughtsTokenCount",2)));
        }
        var data=new ArrayList<JSONObject>();
        data.add(obj("role","assistant"));
        if(vendor==ApiVendor.DEEPSEEK||vendor==ApiVendor.GLM)data.add(obj("reasoning_content","hidden-reasoning"));
        for(int i=0;i<2;i++){
            String part=i==0?text.substring(0,half):text.substring(half);
            var call=obj("index",0,"function",obj("arguments",part));
            if(i==0){call.put("id",id).put("type","function");call.getJSONObject("function").put("name",name);}
            data.add(tool?obj("tool_calls",new JSONArray().put(call)):obj("content",part));
        }
        data.add(obj());
        for(int i=0;i<data.size();i++){
            boolean last=i==data.size()-1;
            var row=obj("id",id,"object","chat.completion.chunk","created",1,"model",vendor.ids.get(0),
                "choices",new JSONArray().put(obj("index",0,"delta",data.get(i),"finish_reason",last?(tool?"tool_calls":"stop"):JSONObject.NULL)));
            if(last)row.put("usage",obj("prompt_tokens",10,"prompt_cache_hit_tokens",1,
                "prompt_tokens_details",obj("cached_tokens",1),"completion_tokens",6,"total_tokens",16));
            if(vendor==ApiVendor.GLM){
                row.remove("object"); // Standard streams can omit the OpenAI chunk type.
                if(last)row.getJSONObject("usage").remove("prompt_cache_hit_tokens");
            }
            stream.append(event(row));
        }
        return stream+"data: [DONE]\n\n";
    }
    static class Mock extends HttpsURLConnection {
        final ByteArrayOutputStream sent=new ByteArrayOutputStream();
        final CountDownLatch gate,entered=new CountDownLatch(1);
        final String data;
        int status=200;
        Mock(URL url,String data,boolean wait){super(url);this.data=data;gate=new CountDownLatch(wait?1:0);}
        public void connect(){}
        public boolean usingProxy(){return false;}
        public void disconnect(){gate.countDown();}
        public String getCipherSuite(){return "test";}
        public Certificate[] getLocalCertificates(){return null;}
        public Certificate[] getServerCertificates(){return null;}
        public OutputStream getOutputStream(){return sent;}
        public int getResponseCode(){return status;}
        public InputStream getErrorStream(){return status>=400?new ByteArrayInputStream(data.getBytes(UTF_8)):null;}
        public String getContentType(){return data.startsWith("{")?"application/json":"text/event-stream; charset=UTF-8";}
        public InputStream getInputStream()throws IOException{
            entered.countDown();
            try{if(!gate.await(20,TimeUnit.SECONDS))throw new IOException();}
            catch(InterruptedException e){throw new IOException();}
            return new ByteArrayInputStream(data.getBytes(UTF_8));
        }
    }
    private static final class Events implements ModelProvider.Observer {
        int posts,usage;
        StringBuilder message=new StringBuilder();
        public void beforePost(){posts++;}
        public void delta(String s){message.append(s);}
        public void usage(long in,long cached,long out){check(in==10&&cached==1&&out==6,"token accounting");usage++;}
    }

    private static void missingUsage(ApiVendor v,String wire)throws Exception{
        var events=new Events();
        new ApiReply(v,events).forward(new ByteArrayInputStream(wire.getBytes(UTF_8)),
            "text/event-stream",()->{},ignored->{});
        check(events.usage==0,"incomplete usage reported as complete: "+v);
    }
    static void contract(ApiVendor v)throws Exception{contract(v,AgentDriver.Engine.ADK);}
    private static void contract(ApiVendor v,AgentDriver.Engine engine)throws Exception{
        v.configure(KEY+v.name());
        String first="iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/aZkAAAAASUVORK5CYII=";
        String last="iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=";
        var images=List.of("data:image/png;base64,"+first,"data:image/png;base64,"+last);
        var choice=new Selection(v.ids.get(v==ApiVendor.GLM?1:0),v==ApiVendor.GEMINI?"medium":"");
        String read=wire(v,obj("action","read","path","main.cpp").toString(),true).replace(v.ids.get(0),choice.slug());
        String done=wire(v,"Checked",false).replace(v.ids.get(0),choice.slug());
        if(v==ApiVendor.GLM)missingUsage(v,done.replace("\"completion_tokens\":6","\"completion_tokens\":null"));
        if(v==ApiVendor.CLAUDE){
            missingUsage(v,done.replace("\"input_tokens\":9","\"input_tokens\":null"));
            missingUsage(v,done.replace("\"output_tokens\":6","\"output_tokens\":null")
                .replace("\"input_tokens\":9","\"input_tokens\":9,\"output_tokens\":1"));
        }else if(v==ApiVendor.GEMINI){
            missingUsage(v,done.replace("\"candidatesTokenCount\":4","\"candidatesTokenCount\":null"));
        }
        var posts=new ArrayList<Mock>();
        var events=new Events();
        int[] calls={0};
        try(var provider=new ApiProvider(v,events,url->{
            check(url.toString().equals(v.url(choice.slug()))&&posts.size()<2,"wrong endpoint or replay");
            var mock=new Mock(url,posts.isEmpty()?read:done,false);
            posts.add(mock);return mock;
        });var driver=AgentDriver.open(engine)){
            check(driver.engine()==engine,"wrong driver");
            var host=new AgentDriver.Host(){
                public AgentDriver.Actions actions(){return new AgentDriver.Actions(){
                    public List<AgentDriver.Definition> definitions(){return StudioActionSchema.builtIn();}
                    public AgentDriver.Result call(String name,String json){
                        check("read".equals(name)&&json.contains("main.cpp")&&++calls[0]==1,"unexpected tool");
                        return new AgentDriver.Result(obj("text","return 42;").toString(),
                            List.of(images.get(1),images.get(0)),false);
                    }
                };}
                public void post(String body,java.util.function.Consumer<String> event)throws Exception{
                    provider.stream(choice,body,event,(n,image)->check(n>0&&image,"admission"));
                }
                public void tool(String id,String name,AgentDriver.Phase phase){}
                public AgentDriver.Turn update(){return null;}
                public void text(String delta){events.delta(delta);}
            };
            var spec=provider.agentSpec(choice,true);
            check(spec.contextTokens()>spec.outputTokens()&&spec.outputTokens()>0,"verified preset window "+v);
            String answer=driver.run(host,spec,"Use Studio","Read main.cpp",images);
            check("Checked".equals(answer)&&calls[0]==1&&posts.size()==2&&events.usage==2&&events.posts==2,"round trip "+v);
            check("Checked".contentEquals(events.message),"private metadata rendered");
        }
        String second=posts.get(1).sent.toString("UTF-8");
        String initial=posts.get(0).sent.toString("UTF-8");
        check(initial.indexOf(first)>=0&&initial.indexOf(first)<initial.indexOf(last),"Agent image order "+v);
        check(second.indexOf(first)>=0&&second.lastIndexOf(first)>second.lastIndexOf(last)&&
            second.lastIndexOf(last)>second.indexOf(last),"Agent tool attachment order "+v);
        check(second.contains("return 42;")&&second.contains("sdk_search")&&!second.contains(KEY)&&
            !second.contains("studio_step")&&!posts.get(0).getInstanceFollowRedirects(),"request isolation");
        if(v==ApiVendor.CLAUDE)check(second.contains("tool_use_id")&&second.contains("input_schema"),"Claude pair");
        if(v==ApiVendor.GEMINI)check(second.contains("functionResponse")&&second.contains("hidden-signature")&&
            !second.contains("hidden-reasoning")&&second.contains("MEDIUM"),"signature or effort");
        if(v==ApiVendor.DEEPSEEK)check(second.contains("hidden-reasoning"),"continuation");
        if(v==ApiVendor.GLM){
            var followup=new JSONObject(second);
            check(followup.length()==5&&followup.has("tools")&&followup.has("messages")&&followup.getBoolean("stream")&&
                followup.getJSONObject("thinking").getString("type").equals("disabled")&&
                followup.getString("model").equals(choice.slug())&&second.contains("tool_call_id")&&
                !second.contains("hidden-reasoning")&&("Bearer "+KEY+v.name()).equals(posts.get(0).getRequestProperty("Authorization")),
                "GLM tools, private metadata or authentication");
        }
        var request=new Request("Return JSON","explain",List.of(),choice);
        var url=new URL(v.url(choice.slug()));
        var chat=new Mock(url,wire(v,ANSWER,false),false);
        var observer=new Events();
        check(ANSWER.equals(new ApiProvider(v,observer,u->chat).complete(request))&&observer.usage==1&&
            !new JSONObject(chat.sent.toString("UTF-8")).has("tools"),"tool-free chat");
        check(ANSWER.contentEquals(observer.message),"chat delta");
        if(v==ApiVendor.DEEPSEEK||v==ApiVendor.GLM){
            var textOnly=new Selection(v==ApiVendor.GLM?"glm-4.7-flash":"deepseek-v4-pro","");
            try(var noVision=new ApiProvider(v,events,u->{throw new AssertionError("image posted");})){
                try{noVision.complete(new Request("chat","compare",images,textOnly));throw new AssertionError("nonvision");}
                catch(Failure expected){check(expected.reason==Reason.NO_VISION,"false vision");}
                try{noVision.agentSpec(textOnly,true);throw new AssertionError("Agent nonvision");}
                catch(Failure expected){check(expected.reason==Reason.NO_VISION,"false Agent vision");}
            }
            try(var limited=new ApiProvider(v,events,u->{throw new AssertionError("oversize posted");})){
                try{
                    limited.complete(new Request("chat","compare",Collections.nCopies(v==ApiVendor.GLM?51:601,images.get(0)),choice));
                    throw new AssertionError("should reject before sending");
                }catch(Failure expected){check(expected.getMessage().contains("图片数量"),"image count limit");}
            }
        }
        {
            var compare=new Mock(url,wire(v,ANSWER,false),false);
            check(ANSWER.equals(new ApiProvider(v,observer,u->compare).complete(new Request("chat","compare",images,choice))),"chat images "+v);
            var body=compare.sent.toString("UTF-8");
            check(body.indexOf(first)>=0&&body.indexOf(first)<body.indexOf(last)&&!new JSONObject(body).has("tools"),"image order "+v);
        }
        for(int status:new int[]{302,401,403,429,503,200,0}){
            Mock error=new Mock(url,status==0?read:status==200?done.substring(0,done.lastIndexOf("data:")):KEY,false);
            error.status=status==0?200:status;int before=events.posts;
            try{new ApiProvider(v,events,u->error).complete(request);throw new AssertionError("accepted "+status);}
            catch(Failure e){
                check(events.posts==before+1&&!e.getMessage().contains(KEY)&&(status==429)==(e.reason==Reason.QUOTA),"error or replay "+v);
            }
        }
        var waiting=new Mock(url,done,true);
        var cancelled=new ApiProvider(v,events,u->waiting);
        var stopped=new FutureTask<>(()->{
            try{cancelled.complete(request);return false;}catch(Exception interrupted){return true;}
        });
        new Thread(stopped).start();
        check(waiting.entered.await(8,TimeUnit.SECONDS),"never posted");
        cancelled.close();
        check(stopped.get(8,TimeUnit.SECONDS),"late response");
        System.out.println("PASS "+engine+" "+v+" tools + chat + errors + stop");
    }
    private static void mediaProjection(ApiVendor v)throws Exception{
        boolean nativeFiles=v==ApiVendor.GEMINI;
        var claimed=v.media(true,true);
        check(claimed.video()==nativeFiles&&claimed.pdf()==nativeFiles,"unverified file codec "+v);
        var bare=new AgentDriver.Model(v.name(),"unknown","",0,0,true);
        check(!bare.accepts("video/mp4")&&!bare.accepts("application/pdf"),"vision implied file support");
        if(v==ApiVendor.GLM)return; // No directory on this account type.
        var before=v.directorySnapshot();
        try{
            var models=new JSONArray();
            for(String id:List.of("missing","pdf-only","video-only","no-vision","both")){
                var row=v==ApiVendor.GEMINI?obj("name","models/"+id):obj("id",id);
                if(!id.equals("missing"))row.put("input_modalities",new JSONArray(List.of("text","image","video/mp4","application/pdf")))
                    .put("capabilities",obj("image_input",!id.equals("no-vision"),
                        "video_input",!id.equals("pdf-only"),"pdf_input",!id.equals("video-only")));
                models.put(row);
            }
            var catalog=ApiCatalog.fetch(v,path->obj(v==ApiVendor.GEMINI?"models":"data",models));
            v.install(v.profile(),catalog);
            for(String id:List.of("missing","pdf-only","video-only","no-vision","both")){
                var spec=v.agentSpec(id,"");
                check(spec.accepts("application/pdf")== (nativeFiles&&Set.of("both","pdf-only").contains(id))&&
                    spec.accepts("video/mp4")== (nativeFiles&&Set.of("both","video-only").contains(id)),
                    "directory escaped model/codec intersection "+v+" "+id);
            }
        }finally{v.install(v.profile(),before);}
    }
    // Wire-only sentinels. Real document parsing and frame extraction use separate media fixtures.
    private static void attachmentContracts(ApiVendor v,AgentDriver.Engine engine)throws Exception{
        mediaProjection(v);
        var selection=new Selection(v.ids.get(0),"");
        var model=v.agentSpec(selection.slug(),"");
        for(String mime:List.of("video/mp4","application/pdf")){
            check(model.accepts(mime)==(v==ApiVendor.GEMINI),"unexpected native file support "+v);
            if(v!=ApiVendor.GEMINI){
                var part=obj("inlineData",obj("mimeType",mime,"data","AA=="));
                var messages=new JSONArray().put(obj("role","user","content",new JSONArray().put(part)));
                var forged=obj("messages",messages,"model",selection.slug(),"stream",true,"store",false);
                try(var blocked=new ApiProvider(v,new Events(),target->{throw new AssertionError("foreign media sent");})){
                    try{blocked.stream(selection,forged.toString(),ignored->{});throw new AssertionError("foreign codec accepted media");}
                    catch(Failure expected){check(expected.reason==Reason.OTHER&&expected.getMessage().contains("未发送"),"attachment warning");}
                }
                continue;
            }
            String marker="SYNTHETIC-ATTACHMENT-"+mime;
            byte[] data=marker.getBytes(UTF_8);
            String encoded=Base64.getEncoder().encodeToString(data);
            var attachment=new AgentDriver.Attachment(mime,data);
            data[0]=0;
            check(!attachment.toString().contains(marker),"attachment in log");
            String url="https://docs.vulkan.org/resources/sample";
            String read=wire(v,obj("action","web_fetch","url",url).toString(),true);
            String answer=wire(v,"Reviewed",false);
            var posts=new ArrayList<Mock>();
            var events=new Events();
            try(var provider=new ApiProvider(v,events,target->{
                check(target.toString().equals(v.url(selection.slug()))&&posts.size()<2,"unexpected target or replay");
                var mock=new Mock(target,posts.isEmpty()?read:answer,false);
                posts.add(mock);
                return mock;
            });var driver=AgentDriver.open(engine)){
                var host=new AgentDriver.Host(){
                    public AgentDriver.Actions actions(){return new AgentDriver.Actions(){
                        public List<AgentDriver.Definition> definitions(){return StudioActionSchema.builtIn();}
                        public AgentDriver.Result call(String name,String json){
                            check(name.equals("web_fetch")&&json.contains("sample"),"attachment tool");
                            return new AgentDriver.Result(obj("url",url,"untrusted",true).toString(),List.of(),false,attachment);
                        }
                    };}
                    public void post(String body,java.util.function.Consumer<String> sink)throws Exception{
                        provider.stream(selection,body,sink,(n,image)->check(n>0&&image==!posts.isEmpty(),"attachment budget"));
                    }
                    public void tool(String id,String name,AgentDriver.Phase phase){}
                    public AgentDriver.Turn update(){return null;}
                    public void text(String delta){events.delta(delta);}
                };
                check("Reviewed".equals(driver.run(host,model,"Check","Read the approved resource",List.of())),"no answer");
                check(posts.size()==2&&events.posts==2&&events.usage==2,"attachment retry");
            }
            String initial=posts.get(0).sent.toString("UTF-8"),body=posts.get(1).sent.toString("UTF-8");
            check(!initial.contains(encoded)&&!initial.contains("googleSearch")&&!initial.contains("web_search_options"),"premature transfer");
            check(!body.contains("fileData")&&body.contains("hidden-signature")&&body.indexOf("functionResponse")<body.indexOf(encoded)
                &&body.indexOf(encoded)>0&&body.indexOf(encoded)==body.lastIndexOf(encoded),"unpaired attachment");
            var rows=new JSONObject(body).getJSONArray("contents");
            var last=rows.getJSONObject(rows.length()-1);
            var parts=last.getJSONArray("parts");
            var file=parts.getJSONObject(parts.length()-1).getJSONObject("inlineData");
            check("user".equals(last.getString("role"))&&mime.equals(file.getString("mimeType"))
                &&encoded.equals(file.getString("data")),"native attachment bytes");
            try(var blocked=new ApiProvider(v,events,target->{throw new AssertionError("invalid file was sent");})){
                for(String invalid:List.of(body.replace(mime,"audio/png"),body.replace("inlineData","fileData"))){
                    try{blocked.stream(selection,invalid,ignored->{});throw new AssertionError("accepted unsupported media");}
                    catch(Failure expected){check(expected.reason==Reason.OTHER,"bad failure");}
                }
                var before=v.directorySnapshot();
                var reduced=ApiCatalog.fetch(v,path->modelPage(v,selection.slug(),false));
                try{
                    blocked.stream(selection,body,ignored->{},(n,image)->v.install(v.profile(),reduced));
                    throw new AssertionError("attachment accepted after downgrade");
                }catch(Failure expected){check(expected.reason==Reason.OTHER&&expected.getMessage().contains("未发送"),"stale media");}
                finally{v.install(v.profile(),before);}
            }
        }
        check(!model.accepts("video/webm")&&!model.accepts("text/html"),"overbroad formats");
        if(v==ApiVendor.GEMINI){
            var reduced=ApiCatalog.fetch(v,path->modelPage(v,selection.slug(),false)).get(selection.slug());
            check(reduced.image()&&!reduced.pdf()&&!reduced.video(),"capability downgrade ignored");
            var conflict=ApiCatalog.fetch(v,path->{
                var page=modelPage(v,selection.slug(),false);
                page.getJSONArray("models").getJSONObject(0)
                    .put("inputModalities",new JSONArray().put("text"))
                    .put("capabilities",obj("image_input",true,"video_input",true,"pdf_input",true));
                return page;
            }).get(selection.slug());
            check(!conflict.image()&&!conflict.pdf()&&!conflict.video(),"conflicting modality enabled media");
        }
    }
    public static void main(String[] args)throws Exception{
        catalogContracts(args.length==0?AgentDriver.Engine.ADK:AgentDriver.Engine.valueOf(args[0]));
    }
    private static JSONObject modelPage(ApiVendor v,String id,boolean more)throws Exception{
        var text=new JSONArray().put("text");
        var list=new JSONArray();
        if(v==ApiVendor.GEMINI){
            var method=new JSONArray().put("generateContent");
            list.put(obj("name","models/"+id,"supportedGenerationMethods",method,"inputModalities",new JSONArray().put("text").put("image"),"inputTokenLimit",32768,"outputTokenLimit",4096));
            list.put(obj("name","models/evil?key=bad","supportedGenerationMethods",method));
            list.put(obj("name","models/embed","supportedGenerationMethods",new JSONArray().put("embedContent")));
            return obj("models",list,"nextPageToken",more?"page +2":null);
        }
        var row=obj("id",id,"input_modalities",new JSONArray().put("text").put("image"));
        if(v==ApiVendor.CLAUDE)row.put("capabilities",obj("image_input",obj("supported",true),
            "effort",obj("supported",true,"high",obj("supported",true))));
        if(v==ApiVendor.DEEPSEEK)row.put("effort",obj("supported_levels",new JSONArray().put("high").put("max")));
        list.put(row).put(row).put(obj("id",id+"/invalid"));
        if(more||v==ApiVendor.DEEPSEEK)list.put(obj("id",id+"-text","input_modalities",text,"supports_tools",false));
        return obj("data",list,"has_more",more,"last_id",id);
    }
    private static void customContract(ApiVendor v,AgentDriver.Engine engine)throws Exception{
        var events=new Events();
        String owner=KEY+"custom-"+v.name();
        v.configure(null);
        check(v.rememberCustom("locked-draft"),"unbound model");
        v.configure(null);
        v.configure(owner);
        check(v.entry("locked-draft")==null,"locked key transferred a custom ID");
        for(String bad:List.of("","..",".hidden","https://example.invalid/q","a?key=x","a/b","models/","models/models/x",
                "models/../x","models/x?key=a","models/%2Fx","models/"+owner,"a#b","a b","x..y",
                "x\\y","bad:streamGenerateContent","x%3Fy","x\ny","模型","a".repeat(193),"sk-test",owner)){
            check(v.custom(bad)==null&&!v.rememberCustom(bad),"unsafe ID "+v);
        }
        check((v.custom("ft:gpt-test:fixture::v1")!=null)==(v==ApiVendor.OPENAI),"fine tune ID scope");
        String id=v==ApiVendor.GLM?"glm-5.4":v.ids.get(0)+"-custom";
        var choice=new Selection(id,"");
        try{v.resolve(choice);throw new AssertionError("unregistered model");}catch(IOException expected){}
        check(v.rememberCustom("models/"+id)==(v==ApiVendor.GEMINI),"resource name scope");
        if(v==ApiVendor.GEMINI){
            check(v.resolve(choice).equals(id)&&v.entry("models/"+id)==null&&v.custom("models/"+id).model().slug().equals(id)
                &&v.url(id).equals("https://generativelanguage.googleapis.com/v1beta/models/"+id+":streamGenerateContent?alt=sse"),
                "Gemini resource name must reduce to one bare ID");
        }
        check(v.rememberCustom(id)&&v.rememberCustom(id)&&v.models(false,true).stream().filter(m->id.equals(m.slug())).count()==1,
            "custom ID missing or duplicated");
        var unknown=v.custom(id);
        check(unknown.image()==null&&unknown.tools()==null&&unknown.model().efforts().isEmpty()&&v.codexSupported(id,"")==(BuildConfig.CLI_RUNTIME&&AgentDriver.Engine.CODEX.supports(v.name()))
            &&v.initial(false).equals(v==ApiVendor.GLM?v.ids.get(0):""),"model inferred capability or changed default");
        if(v!=ApiVendor.GLM)try{v.resolve(Selection.AUTO);throw new AssertionError("invented a default before discovery");}
            catch(IOException expected){}
        try(var p=new ApiProvider(v,events,u->{throw new AssertionError("unexpected request");})){
            try{p.agentSpec(choice,true);throw new AssertionError("custom image");}
            catch(Failure e){check(e.reason==Reason.NO_VISION,"unknown vision");}
            try{p.agentSpec(new Selection(id,"high"),false);throw new AssertionError("guessed effort");}catch(IOException expected){}
            try{p.streamCodex(choice,"{}",s->{},(n,i)->{});throw new AssertionError("custom Codex");}
            catch(Failure e){check(e.reason==(v.codexSupported(id,"")?Reason.INTERRUPTED:Reason.OTHER),"Codex invalid body or unavailable");}
        }
        var posts=new ArrayList<Mock>();
        String read=wire(v,obj("action","read","path","main.cpp").toString(),true);
        var bodies=List.of(wire(v,ANSWER,false),read,wire(v,"Checked",false));
        try(var p=new ApiProvider(v,events,url->{
            check(url.toString().equals(v.url(id))&&posts.size()<3,"custom endpoint or replay");
            var mock=new Mock(url,bodies.get(posts.size()).replace(v.ids.get(0),id),false);
            posts.add(mock);return mock;
        });var driver=AgentDriver.open(engine)){
            check(ANSWER.equals(p.complete(new Request("Return JSON","explain",List.of(),choice))),"custom chat "+v);
            var spec=p.agentSpec(choice,false);
            check(spec.id().equals(id)&&!spec.vision()&&spec.contextTokens()==0&&spec.outputTokens()==0,"guessed window");
            check(!spec.accepts("video/mp4")&&!spec.accepts("application/pdf"),"custom ID inferred native files");
            var host=new AgentDriver.Host(){
                public AgentDriver.Actions actions(){return new AgentDriver.Actions(){
                    public List<AgentDriver.Definition> definitions(){return StudioActionSchema.builtIn();}
                    public AgentDriver.Result call(String name,String json){
                        check(name.equals("read")&&json.contains("main.cpp"),"custom tool");
                        return new AgentDriver.Result(obj("text","return 42;").toString(),List.of(),false);
                    }
                };}
                public void post(String body,java.util.function.Consumer<String> sink)throws Exception{p.stream(choice,body,sink);}
                public void tool(String id,String name,AgentDriver.Phase phase){}
                public AgentDriver.Turn update(){return null;}
                public void text(String delta){events.delta(delta);}
            };
            check("Checked".equals(driver.run(host,spec,"Use Studio","Read main.cpp",List.of())),"custom agent "+v);
            check(posts.size()==3&&events.posts==3&&events.usage==3&&!events.message.toString().contains("hidden-reasoning"),
                "custom request accounting");
            for(int i=0;i<posts.size();i++){
                var body=new JSONObject(posts.get(i).sent.toString("UTF-8"));
                check((v==ApiVendor.GEMINI||body.getString("model").equals(id))&&body.has("tools")==(i>0)
                    &&!body.has("reasoning_effort")&&!body.toString().contains(owner),"custom model ignored or tools leaked "+v);
                if(v==ApiVendor.GLM)check(!body.has("thinking")&&body.toString().contains("hidden-reasoning")==(i==2),
                    "GLM forced thinking or lost continuation");
            }
            check(posts.get(2).sent.toString("UTF-8").contains("return 42;"),"custom tool result");
            v.configure(KEY+"other");
            check(v.entry(id)==null&&!p.sessionActive(),"custom model crossed accounts");
            v.configure(owner);
            check(id.equals(v.resolve(choice))&&!p.sessionActive(),"original key lost model or stale binding revived");
        }
        if(v!=ApiVendor.GLM){
            var list=ApiCatalog.fetch(v,path->modelPage(v,id,false));
            v.install(v.profile(),list);
            check(Boolean.TRUE.equals(v.custom(id).image())&&v.models(false,true).stream().filter(m->id.equals(m.slug())).count()==1,
                "live ID metadata or duplicate");
            if(v==ApiVendor.GEMINI){
                check(!v.rememberCustom("models/embed")&&!v.rememberCustom("embed"),"non-generative Gemini");
                check(v.custom("models/"+id).tools()==null,"generateContent is not a tool declaration");
            }
            var reduced=ApiCatalog.fetch(v,path->{
                var row=obj("id",id,"name","models/"+id,"supportedGenerationMethods",new JSONArray().put("generateContent"),
                    "input_modalities",new JSONArray().put("text"),"supports_tools",false);
                return obj(v==ApiVendor.GEMINI?"models":"data",new JSONArray().put(row));
            });
            v.install(v.profile(),reduced);
            check(!v.custom(id).usable(true,false)&&!v.custom(id).usable(false,true)&&v.custom(id).usable(false,false),
                "manual ID bypassed metadata");
            try(var p=new ApiProvider(v,events,u->{throw new AssertionError("model rejected by catalog");})){
                try{p.agentSpec(choice,false);throw new AssertionError("tool capability widened");}
                catch(Failure e){check(e.reason==Reason.OTHER,"tool denial");}
            }
            v.install(v.profile(),ApiCatalog.fetch(v,path->modelPage(v,id+"-replacement",false)));
            check(v.resolve(choice).equals(id)&&v.entry(id).image()==null,"manual ID vanished or kept stale vision");
        }
        System.out.println("PASS "+engine+" "+v+" custom Chat, tool, account, capability, URL, no implicit POST");
    }

    private static void glmCatalog()throws Exception{
        var v=ApiVendor.GLM;
        var events=new Events();
        var text="glm-4.7-flash";
        var vision="glm-4.6v-flash";
        check(v.ids.equals(List.of(text,vision))&&v.resolve(Selection.AUTO).equals(text),"GLM free presets");
        check(v.keyPage().equals("https://bigmodel.cn/usercenter/proj-mgmt/apikeys")&&
            v.usagePage().equals("https://open.bigmodel.cn/finance/expensebill/list?active=detail"),"GLM official links");
        for(String id:v.ids)check(v.url(id).equals("https://open.bigmodel.cn/api/paas/v4/chat/completions")&&
            v.codexSupported(id,"")==BuildConfig.CLI_RUNTIME&&v.codexTrial(id)&&v.preset(id).model().efforts().isEmpty(),"GLM standard API");
        check(AgentDriver.Engine.CODEX.supports(v.name())&&v.codexUrl().equals("https://open.bigmodel.cn/api/v1/responses"),"GLM Responses");
        try(var p=new ApiProvider(v,events,url->{throw new AssertionError("unexpected model request");})){
            check(p.models(false).stream().map(Model::slug).toList().equals(v.ids)&&
                p.models(true).stream().map(Model::slug).toList().equals(List.of(vision)),"GLM offline catalog");
            var auto=p.agentSpec(Selection.AUTO,false);
            var visual=p.agentSpec(new Selection(vision,""),true);
            check(auto.contextTokens()==200000&&auto.outputTokens()==128000&&
                visual.contextTokens()==128000&&visual.outputTokens()==32000,"GLM windows");
            for(var choice:List.of(new Selection("glm-4.7",""),new Selection("glm-4.6v",""),new Selection(text,"high"))){
                try{p.agentSpec(choice,false);throw new AssertionError("unexpected GLM selection");}
                catch(IOException expected){}
            }
            try{p.streamCodex(Selection.AUTO,"{}",ignored->{},(n,pic)->{});throw new AssertionError("GLM Codex");}
            catch(Failure expected){check(expected.reason==(BuildConfig.CLI_RUNTIME?Reason.INTERRUPTED:Reason.OTHER),"GLM malformed Codex body");}
            var request=obj("model","glm-4.7","stream",true,"messages",new JSONArray());
            try{p.stream(Selection.AUTO,request.toString(),ignored->{});throw new AssertionError("GLM model changed");}
            catch(Failure expected){check(expected.reason==Reason.OTHER,"model pin");}
            v.configure(null);
            v.configure(KEY+v.name());
            try{p.models(false);throw new AssertionError("revived GLM session");}catch(IOException expected){}
        }
        check(events.posts==0&&!v.cached(),"GLM implicit network access");
        var chat=new Mock(new URL(v.url(text)),wire(v,ANSWER,false),false);
        try(var p=new ApiProvider(v,events,u->chat)){
            check(ANSWER.equals(p.complete(new Request("Return JSON","chat",List.of(),Selection.AUTO))),"GLM auto chat");
            var request=new JSONObject(chat.sent.toString("UTF-8"));
            check(request.length()==4&&request.has("messages")&&request.getBoolean("stream")&&
                text.equals(request.getString("model"))&&"disabled".equals(request.getJSONObject("thinking").getString("type")),
                "GLM chat parameters");
        }
        var limits=Map.of(1302,Reason.RATE_LIMIT,1305,Reason.OVERLOADED,1308,Reason.QUOTA,1113,Reason.QUOTA);
        for(int code:limits.keySet())for(boolean sse:List.of(false,true)){
            var error=obj("error",obj("code",sse?Integer.toString(code):code,"message",KEY));
            try(var p=new ApiProvider(v,events,url->{
                var mock=new Mock(url,sse?event(error):error.toString(),false);
                mock.status=sse?200:429;return mock;
            })){
                try{p.complete(new Request("Return JSON","chat",List.of(),Selection.AUTO));throw new AssertionError("GLM limit");}
                catch(Failure expected){
                    check(expected.reason==limits.get(code)&&expected.getMessage().equals("GLM "+code)&&
                        expected.display(id->"safe").equals("GLM "+code+" · safe"),"GLM error classification "+code);
                }
            }
        }
        check(events.posts==9&&events.usage==1,"GLM replay or estimated usage");
        var visualChoice=new Selection(vision,"");
        var imageChat=new Mock(new URL(v.url(vision)),wire(v,ANSWER,false).replace(text,vision),false);
        try(var p=new ApiProvider(v,events,u->imageChat)){
            check(v.resolve(Selection.AUTO,true).equals(text)&&p.contextTokens(Selection.AUTO,false)==200000,"pinned first preset");
            try{p.agentSpec(Selection.AUTO,true);throw new AssertionError("silently switched to vision");}
            catch(Failure expected){check(expected.reason==Reason.NO_VISION&&imageChat.sent.size()==0,"unsupported auto image");}
            var image="data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/aZkAAAAASUVORK5CYII=";
            check(ANSWER.equals(p.complete(new Request("Return JSON","compare",List.of(image),visualChoice)))&&
                vision.equals(new JSONObject(imageChat.sent.toString("UTF-8")).getString("model")),"GLM selected image chat");
        }
        var summary=new Mock(new URL(v.url(vision)),wire(v,"ok",false).replace(text,vision),false);
        try(var p=new ApiProvider(v,events,u->summary)){
            check(vision.equals(p.agentSpec(visualChoice,true).id()),"GLM selected image agent");
            var request=obj("model",vision,"stream",true,"messages",new JSONArray().put(obj("role","user","content","summary")));
            p.stream(visualChoice,request.toString(),ignored->{});
            check(summary.sent.size()>0,"summary lost original model");
            try{p.stream(visualChoice,request.put("model",text).toString(),ignored->{});throw new AssertionError("model changed");}
            catch(Failure expected){check(expected.reason==Reason.OTHER,"selected task model pin");}
        }
    }
    static void catalogContracts()throws Exception{catalogContracts(AgentDriver.Engine.ADK);}
    private static void catalogContracts(AgentDriver.Engine engine)throws Exception{
        for(ApiVendor v:ApiVendor.values()){
            check(!v.ready(),"requires a fresh test process");
            try{
                contract(v,engine);
                v.configure(KEY+v.name());
                attachmentContracts(v,engine);
                if(v==ApiVendor.GLM){glmCatalog();customContract(v,engine);continue;}
                var calls=new ArrayList<Mock>();
                String id=v.ids.get(0)+"-new";
                var events=new Events();
                try(var provider=new ApiProvider(v,events,url->{
                    check(url.getProtocol().equals("https")&&url.getHost().equals(v.host)&&!url.toString().contains(KEY),"catalog host");
                    boolean first=calls.isEmpty();
                    if(!first)check(url.getQuery().contains(switch(v){
                        case OPENAI -> "after="+id;
                        case CLAUDE -> "after_id="+id;
                        case GEMINI -> "pageToken=page+%2B2";
                        default -> throw new AssertionError();
                    }),"pagination "+url);
                    try{
                        var mock=new Mock(url,modelPage(v,first?id:id+"-2",first&&v!=ApiVendor.DEEPSEEK).toString(),false);
                        calls.add(mock);return mock;
                    }catch(Exception bad){throw new IOException(bad);}
                })){
                    var list=provider.models(true);
                    check(list.size()==(v==ApiVendor.DEEPSEEK?1:2)&&list.get(0).slug().equals(id),"catalog "+v);
                }
                String header=switch(v){case CLAUDE->"x-api-key";case GEMINI->"x-goog-api-key";default->"Authorization";};
                for(var call:calls)check(call.getRequestMethod().equals("GET")&&call.sent.size()==0&&!call.getInstanceFollowRedirects()
                    &&call.getRequestProperty(header).endsWith(KEY+v.name()),"unsafe catalog request");
                check(events.posts==0&&v.cached(),"unexpected inference");
                if(v!=ApiVendor.GEMINI)check(v.models(false,false).size()>v.models(false,true).size(),"tools filter");
                String effort=v==ApiVendor.CLAUDE||v==ApiVendor.DEEPSEEK?"high":"";
                var choice=new Selection(id,effort);
                check(v.resolve(choice).equals(id),"new model not selectable");
                var unknown=v.agentSpec(id,effort);
                check(!unknown.accepts("video/mp4")&&!unknown.accepts("application/pdf"),"guessed file capabilities");
                var post=new Mock(new URL(v.url(id)),wire(v,ANSWER,false),false);
                new ApiProvider(v,events,url->{check(url.toString().equals(v.url(id)),"request route");return post;})
                    .complete(new Request("Test","test",List.of(),choice));
                var request=new JSONObject(post.sent.toString("UTF-8"));
                if(v!=ApiVendor.GEMINI)check(id.equals(request.getString("model")),"model not sent");
                if(v==ApiVendor.CLAUDE)check("high".equals(request.getJSONObject("output_config").getString("effort")),"Claude effort");
                if(v==ApiVendor.DEEPSEEK)check("high".equals(request.getString("reasoning_effort")),"DeepSeek effort");
                try{
                    new ApiProvider(v,events,url->{var bad=new Mock(url,"{}",false);bad.status=302;return bad;}).models(false);
                    throw new AssertionError("accepted redirect");
                }catch(Failure expected){check(v.resolve(choice).equals(id),"cache lost on failure");}
                String owner=v.profile();
                ApiCatalog next=ApiCatalog.fetch(v,path->modelPage(v,id+"-replacement",false));
                v.install(owner,next);
                try{v.resolve(choice);throw new AssertionError("silently changed model");}catch(IOException expected){}
                var stale=new ApiProvider(v,events,url->{throw new AssertionError("stale request");});
                v.configure(KEY+"new-account");
                try{stale.models(false);throw new AssertionError("stale query");}catch(IOException expected){}
                try{stale.complete(new Request("Test","test",List.of(),Selection.AUTO));throw new AssertionError("stale post");}
                catch(IOException expected){}
                check(!v.cached(),"cross-account cache");
                try{v.install(owner,next);throw new AssertionError("stale catalog");}catch(IOException expected){}
                customContract(v,engine);
            }finally{v.configure(null);}
        }
    }
}
