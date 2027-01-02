package dev.vklab.lab;

import java.io.*;
import java.net.*;
import java.util.*;
import javax.net.ssl.HttpsURLConnection;
import org.json.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** One HTTPS POST per step. The server never receives a Studio address or an execution grant. */
final class ApiProvider implements AgentProvider {
    interface Open { HttpsURLConnection connection(URL url)throws IOException; }
    private final ApiVendor vendor;
    private final String owner;
    private final long generation;
    private final Observer events;
    private final Open open;
    private final CodexResponses codex=new CodexResponses(BuildConfig.CLI_RUNTIME,BuildConfig.CLI_RUNTIME);
    private volatile boolean closed;
    private volatile HttpsURLConnection active;
    private volatile String name="";
    ApiProvider(ApiVendor vendor,Observer events){
        this(vendor,events,url->(HttpsURLConnection)url.openConnection());
    }
    ApiProvider(ApiVendor vendor,Observer events,Open open){
        this.vendor=vendor;this.events=events;this.open=open;
        synchronized(vendor){this.owner=vendor.profile();this.generation=vendor.generation();}
    }
    public String modelName(){return name;}
    private void authenticate(HttpsURLConnection connection,String key){
        switch(vendor){
            case CLAUDE -> {
                connection.setRequestProperty("x-api-key",key);
                connection.setRequestProperty("anthropic-version","2026-10-21");
            }
            case GEMINI -> connection.setRequestProperty("x-goog-api-key",key);
            case OPENAI,DEEPSEEK,GLM -> connection.setRequestProperty("Authorization","Bearer "+key);
        }
    }
    @Override public List<Model> models(boolean image)throws Exception{
        final String key;
        synchronized(vendor){
            check();
            key=vendor.credential();
            if(vendor==ApiVendor.GLM)return vendor.models(image,false);
            vendor.markAttempt(generation);
        }
        try{
            check();
            bytesRead=0;
            events.stage(Stage.MODELS);
            ApiCatalog catalog=ApiCatalog.fetch(vendor,path->readPage(path,key));
            synchronized(this){
                synchronized(vendor){
                    check();
                    vendor.install(owner,catalog);
                    return vendor.models(image,false);
                }
            }
        }catch(Failure safe){throw safe;}
        catch(Exception bad){
            throw new Failure(vendor.title+(closed?" 已取消":" 模型目录未更新，请检查网络和模型权限"),Reason.INTERRUPTED);
        }
    }
    private int bytesRead;
    private JSONObject readPage(String path,String key)throws Exception{
        check();
        var connection=open.connection(new URL("https://"+vendor.host+path));
        active=connection;
        try{
            check();
            connection.setConnectTimeout(10000);connection.setReadTimeout(15000);
            connection.setInstanceFollowRedirects(false);connection.setUseCaches(false);
            connection.setRequestMethod("GET");connection.setRequestProperty("Accept","application/json");
            authenticate(connection,key);
            int status=connection.getResponseCode();
            if(status!=200)throw http(status,connection);
            try(var in=connection.getInputStream();var out=new ByteArrayOutputStream()){
                byte[] buffer=new byte[8192];
                for(int n;(n=in.read(buffer))!=-1;){
                    check();
                    if((bytesRead+=n)>4*1024*1024)throw new IOException();
                    out.write(buffer,0,n);
                }
                return new JSONObject(out.toString("UTF-8"));
            }
        }finally{
            active=null;
            connection.disconnect();
        }
    }
    public synchronized void close(){
        closed=true;
        var connection=active;
        if(connection!=null)new Thread(connection::disconnect,"Studio-Disconnect").start();
    }
    // Revoking and then entering even the same key must not revive an old task.
    @Override public boolean sessionActive(){return !closed&&owner.equals(vendor.profile())&&generation==vendor.generation();}
    private void check()throws IOException{
        if(closed||Thread.currentThread().isInterrupted())throw new InterruptedIOException();
        if(!sessionActive())throw new IOException("账号已切换，请重新提交");
    }
    // Only allowlisted business codes may leave the transport. Never display the response body.
    static Failure glmLimit(JSONObject error){
        if(error==null)return null;
        return switch(error.optString("code","")){
            case "1302" -> new Failure("GLM 1302",Reason.RATE_LIMIT,R.string.glm_rate_limit);
            case "1305" -> new Failure("GLM 1305",Reason.OVERLOADED,R.string.glm_busy);
            case "1308" -> new Failure("GLM 1308",Reason.QUOTA,R.string.glm_usage_limit);
            case "1113" -> new Failure("GLM 1113",Reason.QUOTA,R.string.glm_balance);
            default -> null;
        };
    }
    private Failure http(int status,HttpsURLConnection connection){
        if(vendor==ApiVendor.GLM&&status==429){
            try(var in=connection.getErrorStream()){
                if(in!=null){
                    byte[] data=in.readNBytes(8193);
                    if(data.length<=8192){
                        var detail=glmLimit(ApiReply.strict(new String(data,UTF_8)).optJSONObject("error"));
                        if(detail!=null)return detail;
                    }
                }
            }catch(Exception ignored){} // A malformed error body must not turn a 429 into a transport retry.
        }
        String why=switch(status){
            case 401,403 -> "请检查 API Key、地区和模型权限";
            case 402,429 -> "余额、配额或请求频率受限，请查看提供方控制台";
            case 404 -> "模型或接口不可用，请重新选择模型";
            case 400,413,422 -> "请求不受支持，请检查模型、附件或上下文长度";
            case 500,502,503,504,529 -> "服务暂时不可用";
            default -> "请求未完成";
        };
        return new Failure(vendor.title+" HTTP "+status+" · "+why,
            status==429||status==402?Reason.QUOTA:Reason.OTHER);
    }
    private String resolve(Selection choice,boolean image,boolean tools)throws IOException{
        synchronized(vendor){
            check();
            String model=vendor.resolve(choice,image);
            var entry=vendor.entry(model);
            if(image&&!Boolean.TRUE.equals(entry.image()))
                throw new Failure("未确认该模型支持图片，请取消图片或切换模型",Reason.NO_VISION);
            if(tools&&Boolean.FALSE.equals(entry.tools()))
                throw new Failure("该模型不支持工具调用，请切换到对话或选择其他模型",Reason.OTHER);
            name=vendor.title+" · "+model;
            return model;
        }
    }
    // The driver-independent model lookup is shared with Codex. Only enforce Chat
    // protocol flags on the Chat/ADK wire. Responses has its own independent checks.
    private String resolveChat(Selection choice,boolean image,boolean tools)throws IOException{
        synchronized(vendor){
            String id=resolve(choice,image,tools);
            if(vendor.rejectsChat(id,tools))
                throw new Failure(vendor.title+" 目录未开放所需的对话或工具接口",Reason.OTHER);
            return id;
        }
    }
    @Override public long contextTokens(Selection choice,boolean image)throws IOException{
        return vendor.agentSpec(resolve(choice,image,false),choice.effort()).contextTokens();
    }
    public String complete(Request request)throws Exception{
        var choice=request.choice();
        var images=request.images();
        var model=vendor.agentSpec(resolveChat(choice,!images.isEmpty(),false),choice.effort());
        var selected=new Selection(model.id(),choice.effort());
        final Failure[] error={null};
        try(var driver=AgentDriver.open()){
            return driver.chat(new AgentDriver.Transport(){
                public void post(String body,java.util.function.Consumer<String> sink)throws Exception{
                    try{send(selected,body,sink,(n,i)->{},false);}
                    catch(Failure failure){error[0]=failure;throw failure;}
                }
                public void text(String delta){events.output(delta.length());events.delta(delta);}
            },model,request.instructions(),request.input(),images);
        }catch(Exception failure){
            if(error[0]!=null)throw error[0];
            throw new Failure(vendor.title+" 对话未完成，请检查模型和网络后重试",Reason.INTERRUPTED);
        }
    }

    // One provider per Agent task. Summaries and follow-ups can omit the initial images.
    private volatile Selection automatic;
    @Override public AgentDriver.Model agentSpec(Selection choice,boolean image)throws IOException{
        String id=resolve(choice,image,true);
        if(choice.slug().isEmpty())automatic=new Selection(id,choice.effort());
        return vendor.agentSpec(id,choice.effort());
    }
    void stream(Selection choice,String body,java.util.function.Consumer<String> sink)throws Exception{
        stream(choice,body,sink,(length,image)->{});
    }
    @Override public void stream(Selection choice,String body,java.util.function.Consumer<String> sink,Admission admission)throws Exception{
        send(choice,body,sink,admission,true);
    }
    @Override public void streamCodex(Selection choice,String body,java.util.function.Consumer<String> sink,
                                      Admission admission)throws Exception{
        var directory=vendor.directorySnapshot();
        if(choice.slug().isEmpty()&&automatic!=null)choice=automatic;
        String model=resolve(choice,false,true);
        if(!vendor.codexSupported(model,choice.effort()))
            throw new Failure("该模型或思考强度不支持 Codex Responses，请重新选择",Reason.OTHER);
        var spec=vendor.agentSpec(model,vendor.codexEffort(model,choice.effort()));
        var request=codex.prepare(spec,body,vendor.imageLimit(model));
        byte[] payload=ModelProvider.utf8(request.body(),vendor.bodyLimit());
        admission.before(request.characters(),request.image());
        resolve(new Selection(model,choice.effort()),request.image(),true);
        post(vendor.codexUrl(),payload,directory,(input,type)->{
            codex.forward(input,type,events,this::check,sink);
            return null;
        });
    }
    private static final String DSH_URL="https://api.deepseek.com/anthropic/v1/messages";
    // The caller validates the exact SDK prompt, tools, history and complete raw reply.
    // This account boundary pins the directory entry, reasoning choice and destination.
    // Only recognize the literal SSE header for a progress hint. Framing, provider
    // identity, tools and trailing bytes are still checked over the entire response.
    private static final class EndMarker {
        private static final byte[] NAME="event: message_stop".getBytes(UTF_8);
        private int at;
        private boolean seen;
        boolean found(byte[] part,int length){
            if(seen)return false;
            for(int i=0;i<length;i++){
                byte b=part[i];
                if(b=='\n'){
                    if(at==NAME.length){seen=true;return true;}
                    at=0;
                }else if(at==NAME.length&&b=='\r')continue;
                else if(at==6&&b=='m')at=8; // optional space after "event:"
                else if(at>=0&&at<NAME.length&&b==NAME[at])at++;
                else at=-1;
            }
            return false;
        }
    }
    void streamDsh(Selection choice,String body,java.util.function.Consumer<String> sink,
                   Admission admission)throws Exception{
        var directory=vendor.directorySnapshot();
        String id=choice.slug();
        if(vendor!=ApiVendor.DEEPSEEK){
            if(!DshRoute.allows(vendor,choice,false)||!id.equals(resolve(choice,false,true)))
                throw new Failure("DSH 需要重新核对当前目录、型号和工具能力",Reason.OTHER);
            // The driver already checked the exact path (including Gemini ID), history,
            // tool schemas, limits and effort. Only this provider chooses the remote endpoint.
            var request=ApiReply.strict(body);
            if(vendor==ApiVendor.GEMINI?request.has("model")||request.has("stream"):
                !id.equals(request.opt("model"))||!Boolean.TRUE.equals(request.opt("stream"))||
                vendor==ApiVendor.OPENAI&&!Boolean.FALSE.equals(request.opt("store")))
                throw new Failure("DSH 请求与所选协议或型号不匹配",Reason.OTHER);
            deliverDsh(vendor==ApiVendor.OPENAI?vendor.codexUrl():vendor.url(id),
                ModelProvider.utf8(body,vendor.bodyLimit()),body.length(),directory,sink,admission);
            return;
        }
        if(directory==null||!directory.allowsDsh(id)||!vendor.listed(id))
            throw new Failure("DSH 需要从当前 DeepSeek 目录选择支持 Messages 和工具的模型",Reason.OTHER);
        String level=switch(choice.effort()){case "off"->"none";case ""->"high";default->choice.effort();};
        boolean off=level.equals("none");
        var efforts=directory.advertised(id).model().efforts();
        if(!Set.of("none","low","high","max").contains(level)||!efforts.isEmpty()&&!efforts.contains(level)||
                !id.equals(resolve(new Selection(id,choice.effort().isEmpty()?"":level),false,true)))
            throw new Failure("DSH 不支持当前思考强度",Reason.OTHER);
        byte[] payload=ModelProvider.utf8(body,vendor.bodyLimit());
        try{
            var request=ApiReply.strict(body);
            if(!id.equals(request.opt("model"))||!Boolean.TRUE.equals(request.opt("stream"))||
                    !Protocol.same(Protocol.obj("type",off?"disabled":"enabled"),request.opt("thinking"))||
                    (off?request.has("output_config"):!Protocol.same(Protocol.obj("effort",level),request.opt("output_config"))))
                throw new IOException();
        }catch(Exception bad){throw new Failure("DSH 请求与所选模型或思考强度不匹配",Reason.OTHER);}
        deliverDsh(DSH_URL,payload,body.length(),directory,sink,admission);
    }
    private void deliverDsh(String endpoint,byte[] payload,int characters,ApiCatalog directory,
                            java.util.function.Consumer<String> sink,Admission admission)throws Exception{
        checkDirectory(directory);
        admission.before(characters,false);
        String reply=post(endpoint,payload,directory,(input,type)->{
            if(type==null||!"text/event-stream".equalsIgnoreCase(type.split(";",2)[0].trim()))throw new IOException();
            var out=new ByteArrayOutputStream();
            var marker=new EndMarker();
            byte[] buffer=new byte[8192];
            for(int n;(n=input.read(buffer))!=-1;){
                checkDirectory(directory);
                if(out.size()+n>Math.min(8*1024*1024,ModelProvider.requestBudget()))
                        throw new Failure("DSH 响应超过本机安全接收容量。本批未执行，请分段处理。",Reason.INTERRUPTED);
                out.write(buffer,0,n);
                events.received(n);
                if(marker.found(buffer,n))events.stage(Stage.CHECKING);
            }
            String text=UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(out.toByteArray())).toString();
            if(!(text.endsWith("\n\n")||text.endsWith("\r\n\r\n")))throw new IOException();
            return text;
        });
        checkDirectory(directory);
        sink.accept(reply);
    }
    // The provider codec serializes messages. Only the selected app account decides the model,
    // destination and credentials. Never follow a remote attachment or redirect.
    private void send(Selection choice,String body,java.util.function.Consumer<String> sink,
                      Admission admission,boolean agent)throws Exception{
        JSONObject request=new JSONObject(body);
        boolean google=vendor==ApiVendor.GEMINI;
        if(!agent&&request.has("tools"))throw new Failure("对话不能执行工具",Reason.OTHER);
        long images=0;
        int imageCount=0;
        String attachment=null;
        JSONArray messages=request.getJSONArray(google?"contents":"messages");
        for(int i=0;i<messages.length();i++){
            JSONArray parts=messages.getJSONObject(i).optJSONArray(google?"parts":"content");
            if(parts==null)continue;
            for(int n=0;n<parts.length();n++){
                var item=parts.getJSONObject(n);
                if(item.has("fileData")||item.has("file_data")||item.has("inline_data")||
                        google&&item.has("type")||!google&&item.has("inlineData"))throw invalidImage();
                if("image_url".equals(item.optString("type"))){
                    String url=item.getJSONObject("image_url").getString("url");
                    if(!url.startsWith("data:image/png;base64,"))throw invalidImage();
                    if(vendor==ApiVendor.GLM){
                        int padding=url.endsWith("==")?2:url.endsWith("=")?1:0;
                        int encoded=url.length()-"data:image/png;base64,".length();
                        if(encoded<=0||encoded%4!=0||encoded/4*3-padding>=5_000_000)
                            throw new Failure("GLM 单张图片须小于 5 MB，未发送",Reason.OTHER);
                    }
                    images+=url.length();imageCount++;
                }else if("image".equals(item.optString("type"))||item.has("inlineData")){
                    if(vendor==ApiVendor.GLM)throw invalidImage();
                    var data=item.getJSONObject(google?"inlineData":"source");
                    String mime=data.optString(google?"mimeType":"media_type");
                    int length=data.getString("data").length();
                    if(!"image/png".equals(mime)){
                        if(!google||!agent||!"user".equals(messages.getJSONObject(i).opt("role"))||
                                attachment!=null||length<4||length>4*((AgentDriver.Attachment.LIMIT+2)/3))throw invalidImage();
                        attachment=mime;
                    }
                    if(!google&&!"base64".equals(data.opt("type")))throw invalidImage();
                    if(vendor==ApiVendor.CLAUDE&&length>10_000_000)
                        throw new Failure("单张图片编码超过 Claude 的 10 MB 限制，未发送",Reason.OTHER);
                    images+=length;imageCount++;
                }
            }
        }
        if(agent&&choice.slug().isEmpty()&&automatic!=null)choice=automatic;
        var directory=vendor.directorySnapshot();
        String model=resolveChat(choice,images>0,agent);
        if(attachment!=null&&!vendor.agentSpec(model,choice.effort()).accepts(attachment))throw invalidImage();
        if(!google&&(!model.equals(request.opt("model"))||!Boolean.TRUE.equals(request.opt("stream")))||
                vendor==ApiVendor.OPENAI&&!Boolean.FALSE.equals(request.opt("store")))
            throw new Failure("请求与所选模型或隐私设置不匹配",Reason.OTHER);
        if(imageCount>vendor.imageLimit(model))
            throw new Failure("图片数量超过 "+model+" 的单次请求上限，未发送",Reason.OTHER);
        byte[] bytes=ModelProvider.utf8(body,vendor.bodyLimit());
        admission.before(body.length()-images,images>0);
        post(vendor.url(model),bytes,directory,(input,type)->{
            new ApiReply(vendor,events).forward(input,type,this::check,sink);
            return null;
        });
    }
    private Failure invalidImage(){return new Failure("所选连接不支持此附件，未发送",Reason.OTHER);}
    private interface Decoder {String read(InputStream input,String type)throws Exception;}
    // Approval and foreground waits can suspend. The payload was built for one immutable
    // directory snapshot, including protocol, effort, tool and attachment capabilities.
    private void checkDirectory(ApiCatalog directory)throws IOException{
        check();
        if(directory!=vendor.directorySnapshot())
            throw new Failure("模型目录已更新，请核对所选模型后重试，未发送",Reason.OTHER);
    }
    private String post(String endpoint,byte[] payload,ApiCatalog directory,Decoder decoder)throws Exception{
        final String key;
        synchronized(vendor){checkDirectory(directory);key=vendor.credential();}
        HttpsURLConnection connection=null;
        try{
            events.beforePost();checkDirectory(directory);
            active=connection=open.connection(new URL(endpoint));
            check();
            connection.setConnectTimeout(30000);connection.setReadTimeout(900000);
            connection.setInstanceFollowRedirects(false);connection.setUseCaches(false);
            connection.setRequestMethod("POST");connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(payload.length);
            connection.setRequestProperty("Content-Type","application/json");
            connection.setRequestProperty("Cache-Control","no-store");
            if(vendor==ApiVendor.DEEPSEEK&&DSH_URL.equals(endpoint)){
                connection.setRequestProperty("Accept","text/event-stream");
                connection.setRequestProperty("x-api-key",key);
                connection.setRequestProperty("anthropic-version","2023-06-01");
            }else{
                connection.setRequestProperty("Accept","text/event-stream, application/json");
                authenticate(connection,key);
            }
            events.stage(Stage.UPLOAD);checkDirectory(directory);
            try(OutputStream out=connection.getOutputStream()){
                for(int at=0;at<payload.length;){
                    check();int length=Math.min(16384,payload.length-at);
                    out.write(payload,at,length);at+=length;events.uploaded(at,payload.length);
                }
            }
            events.stage(Stage.WAITING);
            int status=connection.getResponseCode();
            if(status!=200){
                if((status==400||status==404||status==422)&&endpoint.endsWith("/responses"))
                    throw new Failure(vendor.title+" Responses HTTP "+status+(status==404?
                        " · 模型或接口不可用，请核对型号和账号权限":
                        " · 请求被拒绝，请核对所选模型的工具、图片、推理强度和上下文限制"),Reason.OTHER);
                throw http(status,connection);
            }
            check();events.stage(Stage.HEADERS);
            try(InputStream in=connection.getInputStream()){
                String result=decoder.read(in,connection.getContentType());
                check();
                return result;
            }
        }catch(Failure safe){throw safe;}
        catch(Exception failure){
            throw new Failure(vendor.title+(closed?" 已取消":" 传输中断或回复不完整，未自动重发"),Reason.INTERRUPTED);
        }finally{
            active=null;
            if(connection!=null)connection.disconnect();
        }
    }
}
