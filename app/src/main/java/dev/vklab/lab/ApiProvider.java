package dev.vklab.lab;

import java.io.*;
import java.net.*;
import java.util.*;
import javax.net.ssl.HttpsURLConnection;
import org.json.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static dev.vklab.lab.Protocol.obj;

/** One HTTPS POST per step. The server never receives a Studio address or an execution grant. */
final class ApiProvider implements ModelProvider {
    interface Open { HttpsURLConnection connection(URL url)throws IOException; }
    private final ApiVendor vendor;
    private final String owner;
    private final Observer events;
    private final Open open;
    private volatile boolean closed;
    private volatile HttpsURLConnection active;
    private String name="";
    ApiProvider(ApiVendor vendor,Observer events){
        this(vendor,events,url->(HttpsURLConnection)url.openConnection());
    }
    ApiProvider(ApiVendor vendor,Observer events,Open open){
        this.vendor=vendor;this.owner=vendor.profile();this.events=events;this.open=open;
    }
    public String modelName(){return name;}
    private void authenticate(HttpsURLConnection connection,String key){
        switch(vendor){
            case CLAUDE -> {
                connection.setRequestProperty("x-api-key",key);
                connection.setRequestProperty("anthropic-version","2026-10-21");
            }
            case GEMINI -> connection.setRequestProperty("x-goog-api-key",key);
            case OPENAI,DEEPSEEK -> connection.setRequestProperty("Authorization","Bearer "+key);
        }
    }
    @Override public List<Model> models(boolean image)throws Exception{
        final String key;
        synchronized(vendor){
            check();
            key=vendor.credential();
        }
        try{
            check();
            bytesRead=0;
            events.stage(Stage.MODELS);
            ApiCatalog catalog=ApiCatalog.fetch(vendor,path->readPage(path,key));
            synchronized(this){
                check();
                vendor.install(owner,catalog);
            }
            return catalog.list(image,false);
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
            if(status!=200)throw http(status);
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
    private void check()throws IOException{
        if(closed||Thread.currentThread().isInterrupted())throw new InterruptedIOException();
        if(!owner.equals(vendor.profile()))throw new IOException("账号已切换，请重新提交");
    }
    // A single flat declaration fits the different schema dialects. StudioActions validates the
    // required and allowed fields for the chosen action again, after the final event.
    private static JSONObject parameters(String catalog)throws JSONException{
        var actions=new JSONObject(catalog);
        var names=new TreeSet<String>();
        var fields=obj();
        for(var it=actions.keys();it.hasNext();){
            String name=it.next();names.add(name);
            var props=actions.getJSONObject(name).getJSONObject("properties");
            for(var keys=props.keys();keys.hasNext();){
                String key=keys.next();
                if(!key.equals("action"))fields.put(key,props.getJSONObject(key));
            }
        }
        fields.put("action",obj("type","string","enum",new JSONArray(names)));
        return obj("type","object","properties",fields,"required",new JSONArray().put("action"));
    }
    private JSONObject body(Request r,String model)throws JSONException{
        boolean agent=r.tools()!=null;
        var schema=agent?parameters(r.tools()):null;
        String system=r.instructions()+(agent?"\n通过 studio_step 提交唯一的一步，参数即上述 JSON 对象。禁止并行调用，不要在工具外输出其他指令。":"");
        String description="Submit exactly one Studio action. The device checks all arguments and permissions.";
        String image=r.image(),data=image==null?null:image.substring(image.indexOf(',')+1);
        var parts=new JSONArray();
        switch(vendor){
            case CLAUDE -> {
                if(data!=null)parts.put(obj("type","image","source",obj("type","base64","media_type","image/png","data",data)));
                parts.put(obj("type","text","text",r.input()));
                var body=obj("model",model,"stream",true,"max_tokens",16384,"system",system,
                    "messages",new JSONArray().put(obj("role","user","content",parts)));
                if(!r.choice().effort().isEmpty())body.put("output_config",obj("effort",r.choice().effort()));
                if(agent)body.put("tools",new JSONArray().put(obj("name","studio_step","description",description,"input_schema",schema)));
                return body;
            }
            case GEMINI -> {
                if(data!=null)parts.put(obj("inlineData",obj("mimeType","image/png","data",data)));
                parts.put(obj("text",r.input()));
                var body=obj("systemInstruction",obj("parts",new JSONArray().put(obj("text",system))),
                    "contents",new JSONArray().put(obj("role","user","parts",parts)));
                if(agent)body.put("tools",new JSONArray().put(obj("functionDeclarations",new JSONArray().put(
                    obj("name","studio_step","description",description,"parameters",schema)))));
                var config=new JSONObject();
                if(!agent)config.put("responseMimeType","application/json");
                if(!r.choice().effort().isEmpty())
                    config.put("thinkingConfig",obj("thinkingLevel",r.choice().effort().toUpperCase(Locale.ROOT)));
                if(config.length()>0)body.put("generationConfig",config);
                return body;
            }
            case OPENAI,DEEPSEEK -> {
                if(image!=null)parts.put(obj("type","image_url","image_url",obj("url",image)));
                parts.put(obj("type","text","text",r.input()));
                var body=obj("model",model,"stream",true,"stream_options",obj("include_usage",true),
                    "messages",new JSONArray().put(obj("role","system","content",system))
                    .put(obj("role","user","content",image==null?r.input():parts)));
                String effort=r.choice().effort();
                if(vendor==ApiVendor.OPENAI){
                    body.put("store",false);
                    if(!effort.isEmpty())body.put("reasoning_effort",effort);
                    if(agent)body.put("parallel_tool_calls",false).put("tool_choice","required");
                }else if(effort.equals("none"))body.put("thinking",obj("type","disabled"));
                else if(!effort.isEmpty())
                    body.put("thinking",obj("type","enabled")).put("reasoning_effort",effort);
                if(agent)body.put("tools",new JSONArray().put(obj("type","function","function",
                    obj("name","studio_step","description",description,"parameters",schema))));
                else body.put("response_format",obj("type","json_object"));
                return body;
            }
        }
        throw new AssertionError();
    }
    private Failure http(int status){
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
    public String complete(Request request)throws Exception{
        final String model,key;
        final ApiCatalog.Entry entry;
        synchronized(vendor){
            check();
            model=vendor.resolve(request.choice());
            entry=vendor.entry(model);
            key=vendor.credential();
        }
        if(request.image()!=null&&Boolean.FALSE.equals(entry.image()))
            throw new Failure("该模型仅支持文字，请取消图片或切换模型",Reason.NO_VISION);
        if(request.tools()!=null&&Boolean.FALSE.equals(entry.tools()))
            throw new Failure("该模型不支持工具调用，请切换到对话或选择其他模型",Reason.OTHER);
        name=vendor.title+" · "+model;
        check();
        byte[] payload=body(request,model).toString().getBytes(UTF_8);
        HttpsURLConnection connection=null;
        try{
            events.beforePost();check();
            active=connection=open.connection(new URL(vendor.url(model)));
            check();
            connection.setConnectTimeout(30000);connection.setReadTimeout(900000);
            connection.setInstanceFollowRedirects(false);connection.setUseCaches(false);
            connection.setRequestMethod("POST");connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(payload.length);
            connection.setRequestProperty("Content-Type","application/json");
            connection.setRequestProperty("Accept","text/event-stream, application/json");
            authenticate(connection,key);
            events.stage(Stage.UPLOAD);check();
            try(OutputStream out=connection.getOutputStream()){
                for(int at=0;at<payload.length;){
                    check();int length=Math.min(16384,payload.length-at);
                    out.write(payload,at,length);at+=length;events.uploaded(at,payload.length);
                }
            }
            events.stage(Stage.WAITING);
            int status=connection.getResponseCode();
            if(status!=200)throw http(status);
            check();events.stage(Stage.HEADERS);
            try(InputStream in=connection.getInputStream()){
                String result=new ApiReply(vendor,events,request.tools()!=null).read(in,connection.getContentType(),this::check);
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
