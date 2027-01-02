package dev.vklab.lab;

import dev.vklab.lab.ModelProvider.Model;
import dev.vklab.lab.ModelProvider.Observer;
import dev.vklab.lab.ModelProvider.Stage;
import dev.vklab.lab.ModelProvider.Selection;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.FilterInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.CharacterCodingException;
import java.util.ArrayList;
import java.util.List;
import java.util.Base64;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.HttpsURLConnection;
import static java.nio.charset.StandardCharsets.UTF_8;

/** One explicit SIWC turn. The caller checks chatgpt.tokens.use.direct and manages OAuth.
 * https://developers.openai.com/siwc/token-sharing-open-source/models-and-inference */
final class ChatGptResponses {
    private static final String MODELS = "https://api.openai.com/v1/models";
    private static final String RESPONSES = "https://api.openai.com/v1/responses";
    private static final int MAX_TEXT = 1024 * 1024;
    private static final String PNG = "data:image/png;base64,";
    private static final int MAX_PNG = 8 * 1024 * 1024;
    // Per-socket inactivity only. A slow response with heartbeats can run indefinitely.
    static final int RESPONSE_IDLE_MS = 15 * 60 * 1000;
    private final AtomicReference<Turn> current = new AtomicReference<>();
    private volatile boolean closed;
    private volatile String modelName="";
    String modelName(){return modelName;}

    /** Safe metadata for the caller. Never propagate response bodies or exception causes. */
    static final class Failure extends IOException {
        private static final long serialVersionUID = 1L;
        final int httpStatus;
        final String explanation;
        String userMessage(){return description(explanation,httpStatus,"");}
        boolean quota(){
            return httpStatus==429||Set.of("subscription_sharing_usage_limit_exceeded",
                "insufficient_quota","rate_limit_exceeded").contains(code);
        }
        final String code, param, requestId, bodyShape;
        Failure(String message, int status, String code, String param, String requestId, String shape) {
            super(description(message,status,safeRequestId(requestId)));
            explanation=message;
            this.httpStatus = status;
            this.code = code;
            this.param = param;
            this.requestId = safeRequestId(requestId);
            this.bodyShape = shape;
        }
        private static String description(String message,int status,String id) {
            return status==0 ? message : message + "（HTTP " + status + (id.isEmpty() ? "" : "，ID " + id) + "）";
        }
        Failure(String message) { this(message,0,"","","",""); }
    }

    private static final Observer NONE=new Observer(){};
    private final Observer observer;
    private final BooleanSupplier sessionActive;
    // Connections are per task. Only the authenticated provider can attach its current login directory.
    private JSONObject catalog;
    private String catalogOwner;
    void reuseCatalogFor(String tokenFingerprint){
        if(!tokenFingerprint.equals(catalogOwner))catalog=null;
        catalogOwner=tokenFingerprint;
    }
    JSONObject directory(){return catalog;}
    void attachDirectory(JSONObject value){catalog=value;}
    ChatGptResponses(){this(NONE,()->true);}
    ChatGptResponses(Observer observer,BooleanSupplier sessionActive){
        this.observer=observer;
        this.sessionActive=sessionActive;
    }

    // Keep SIWC authorization, catalog validation, cancellation and the HTTPS
    // connection in one place. Only Codex needs complete output-item events.
    interface CodexStream {
        String version();
        void read(InputStream source,String type)throws Exception;
    }

    static final class Turn {
        Observer progress=NONE;
        final List<Model> choices=new ArrayList<>();
        Selection selection=Selection.AUTO;
        boolean listing,agent;
        AgentDriver.Model spec;
        Consumer<String> events;
        CodexStream codex;
        BooleanSupplier sessionActive;
        JSONObject catalog;
        boolean image;
        volatile HttpsURLConnection active;
        String modelName="";
        String requestedModel="";
        volatile String stopped;
        void check() throws Failure {
            if (stopped != null) throw new Failure(stopped);
            if (Thread.currentThread().isInterrupted()) throw new Failure("请求已取消");
            if (sessionActive!=null&&!sessionActive.getAsBoolean())throw new Failure("登录或用量授权已变化");
        }
        void stop(String reason) {
            stopped = reason;
            HttpsURLConnection h = active;
            if (h != null) {
                // Disconnect can touch the network. Keep it off the UI thread.
                Thread closer = new Thread(h::disconnect,"ChatGPT cancel");
                closer.setDaemon(true);
                closer.start();
            }
        }
    }

    // A StudioAi instance is single use. Closing also covers cancel-before-connect.
    void close() { closed=true; cancel(); }

    void cancel() {
        Turn turn = current.getAndSet(null);
        if (turn != null) turn.stop("请求已取消");
    }

    /** Blocking, for use on an I/O executor only. No retry or billing fallback. */
    String generate(String accessToken, String instructions, String userText) throws Exception {
        return generate(accessToken,instructions,userText,List.of(),Selection.AUTO);
    }

    // Reuse the exact provider selector, without an extra catalog request or a guessed first row.
    String catalogDefault(boolean image,boolean agent){
        if(catalog==null||catalogOwner==null)return "";
        Turn turn=new Turn();
        turn.image=image;
        turn.agent=agent;
        try{return select(turn,catalog);}
        catch(Failure unavailable){return "";}
    }

    List<Model> imageModels(){
        var turn=new Turn();
        turn.image=true;
        turn.listing=true;
        try{select(turn,catalog);}
        catch(Failure unavailable){return List.of();}
        return List.copyOf(turn.choices);
    }
    String initialModel(){return initialModel(catalog);}
    private static String initialModel(JSONObject catalog){
        var all=catalog==null?null:catalog.optJSONArray("models");
        var first=new ModelProvider.Recommendation();
        if(catalog!=null)first.page(catalog);
        for(int i=0;all!=null&&i<all.length();i++){
            var row=all.optJSONObject(i);
            // SIWC permits only visibility=list rows in the account picker.
            if(row!=null&&"list".equals(row.opt("visibility")))first.accept(row,identifier(row.opt("slug")));
        }
        return first.id();
    }
    static Boolean tools(JSONObject raw,String slug){
        var all=raw==null?null:raw.optJSONArray("models");
        for(int i=0;all!=null&&i<all.length();i++){
            var row=all.optJSONObject(i);
            if(row!=null&&"list".equals(row.opt("visibility"))&&slug.equals(row.opt("slug")))return tools(row);
        }
        return null;
    }
    private static Boolean tools(JSONObject row){
        Object tools=row.opt("supports_tools"),functions=row.opt("supports_function_calling");
        if(Boolean.FALSE.equals(tools)||Boolean.FALSE.equals(functions))return false;
        return Boolean.TRUE.equals(tools)||Boolean.TRUE.equals(functions)?Boolean.TRUE:null;
    }

    List<Model> models(String token,boolean image) throws Exception {
        Turn turn=new Turn();
        turn.listing=true;
        turn.image=image;
        execute(turn,token,null,null,null);
        return List.copyOf(turn.choices);
    }

    String generate(String token,String instructions,String text,List<String> images,Selection selection) throws Exception {
        Turn turn=new Turn();
        turn.image=!images.isEmpty();
        turn.selection=selection;
        return execute(turn,token,instructions,text,images);
    }

    AgentDriver.Model agentModel(String token,Selection selection,boolean image)throws Exception{
        Turn turn=new Turn();
        turn.agent=turn.listing=true;
        turn.selection=selection;
        turn.image=image;
        execute(turn,token,null,null,null);
        return turn.spec;
    }

    // The driver supplies only the body. Never accept an endpoint, headers, server-side
    // conversation reference, hosted tool or third-party image URL from a driver.
    void stream(String token,AgentDriver.Model model,String body,Consumer<String> events,
                AgentProvider.Admission admission)throws Exception{
        JSONObject request=object(body);
        var allowed=Set.of("model","input","stream","store","reasoning","tools");
        for(var keys=request.keys();keys.hasNext();)if(!allowed.contains(keys.next()))throw invalidRequest();
        JSONObject reasoning=request.optJSONObject("reasoning");
        if(!model.id().equals(request.opt("model"))||!Boolean.TRUE.equals(request.opt("stream"))||
                !Boolean.FALSE.equals(request.opt("store"))||
                (model.effort().isEmpty()?request.has("reasoning"):
                    reasoning==null||reasoning.length()!=1||!model.effort().equals(reasoning.opt("effort"))))
            throw invalidRequest();
        if(request.has("tools")){
            JSONArray groups=request.getJSONArray("tools");
            JSONObject group=groups.getJSONObject(0);
            if(groups.length()!=1||!"namespace".equals(group.opt("type"))||!"studio".equals(group.opt("name")))
                throw invalidRequest();
            var tools=group.getJSONArray("tools");
            for(int i=0;i<tools.length();i++)
                if(!"function".equals(tools.getJSONObject(i).opt("type")))throw invalidRequest();
        }
        long images=0;
        var input=request.getJSONArray("input");
        if(input.length()==0)throw invalidRequest();
        for(int i=0;i<input.length();i++){
            var item=input.getJSONObject(i);
            switch(item.getString("type")){
                case "message" -> {
                    String role=item.getString("role");
                    if(!Set.of("user","developer","assistant").contains(role))throw invalidRequest();
                    var parts=item.getJSONArray("content");
                    for(int j=0;j<parts.length();j++){
                        var part=parts.getJSONObject(j);
                        if("input_image".equals(part.opt("type"))&&"user".equals(role)&&model.vision()){
                            String url=part.getString("image_url");
                            validatePng(url);
                            images+=url.length();
                        }else if(!("assistant".equals(role)?"output_text":"input_text").equals(part.opt("type")))
                            throw invalidRequest();
                    }
                }
                case "function_call" -> {if(!"studio".equals(item.opt("namespace")))throw invalidRequest();}
                case "function_call_output" -> {if(!(item.opt("output") instanceof String))throw invalidRequest();}
                case "reasoning" -> {if(item.has("content"))throw invalidRequest();}
                default -> throw invalidRequest();
            }
        }
        Turn turn=new Turn();
        turn.agent=true;
        turn.events=events;
        turn.image=images>0;
        turn.selection=new Selection(model.id(),model.effort());
        admission.before(body.length()-images,turn.image);
        execute(turn,token,null,body,null);
    }
    private static Failure invalidRequest(){
        return new Failure("请求与所选 ChatGPT 模型、工具或隐私设置不匹配");
    }
    void streamCodex(String token,AgentDriver.Model model,String payload,boolean image,CodexStream decoder)throws Exception{
        Turn turn=new Turn();
        turn.agent=true;
        turn.image=image;
        turn.selection=new Selection(model.id(),model.effort());
        turn.codex=decoder;
        execute(turn,token,null,payload,null);
    }

    private String execute(Turn turn,String accessToken,String instructions,String userText,List<String> images)
            throws Exception {
        if (accessToken == null || accessToken.isEmpty() || accessToken.length() > 65536 ||
                !accessToken.chars().allMatch(ch -> ch >= 33 && ch < 127))
            throw new Failure("请重新确认 ChatGPT 登录授权");
        if (!turn.listing && (userText == null || userText.isBlank())) throw new Failure("请先输入需求");
        if (!current.compareAndSet(null,turn)) throw new Failure("上一条请求尚未结束");
        modelName="";
        try {
            if(closed)throw new Failure("请求已取消");
            turn.progress=observer;
            turn.sessionActive=sessionActive;
            turn.check();
            observer.stage(Stage.MODELS);
            String model;
            if((!turn.listing||turn.agent)&&catalog!=null&&catalogOwner!=null)model=select(turn,catalog);
            else{
                model=request(turn,accessToken,null);
                if(catalogOwner!=null)catalog=turn.catalog;
            }
            turn.check();
            if (turn.listing) return "";
            turn.requestedModel=model;
            String payload=userText;
            if(!turn.agent){
                JSONObject body = requestBody(model,instructions,userText,images);
                if (!turn.selection.effort().isEmpty())
                    body.put("reasoning",new JSONObject().put("effort",turn.selection.effort()));
                payload=body.toString();
            }
            byte[] bytes;
            try{bytes=ModelProvider.utf8(payload,Long.MAX_VALUE);}
            catch(ModelProvider.Failure tooLarge){throw new Failure(tooLarge.getMessage());}
            observer.beforePost();
            turn.check();
            String result = request(turn,accessToken,bytes);
            turn.check();
            modelName=turn.modelName.isEmpty()?model:turn.modelName;
            return result;
        } catch (Failure e) {
            turn.check();
            throw e;
        } catch (ModelProvider.Failure safe) {
            turn.check();
            if(turn.codex!=null)throw safe;
            throw new Failure("连接 ChatGPT 失败，请检查网络后重试");
        } catch (Exception e) {
            turn.check();
            if (e instanceof SocketTimeoutException) throw new Failure("连接 ChatGPT 或传输数据超时，请检查网络");
            if (e instanceof JSONException) throw new Failure("无法解析 ChatGPT 返回的数据");
            throw new Failure("连接 ChatGPT 失败，请检查网络后重试");
        } finally {
            current.compareAndSet(turn,null);
        }
    }

    // Keep the original string content for text-only turns. Image data is a separate input
    // part and is never interpolated into the prompt or sent to the model catalog.
    static JSONObject requestBody(String model, String instructions, String text, List<String> images)
            throws JSONException, Failure {
        Object content = text;
        if (!images.isEmpty()) {
            var parts=new JSONArray().put(new JSONObject().put("type","input_text").put("text",text));
            for(String url:images){
                validatePng(url);
                parts.put(new JSONObject().put("type","input_image").put("image_url",url));
            }
            content=parts;
        }
        JSONObject input = new JSONObject().put("role","user").put("content",content);
        JSONObject body = new JSONObject().put("model",model)
            .put("input",new JSONArray().put(input)).put("stream",true).put("store",false);
        if (instructions != null && !instructions.isBlank()) body.put("instructions",instructions);
        return body;
    }

    static void validatePng(String url) throws Failure {
        if (!url.startsWith(PNG)) throw new Failure("截图必须是 PNG 图片");
        if (url.length()-PNG.length() > 4*((MAX_PNG + 2)/3))
            throw new Failure("截图超过 8 MiB，请缩小画面");
        byte[] data;
        try { data = Base64.getDecoder().decode(url.substring(PNG.length())); }
        catch (IllegalArgumentException e) { throw new Failure("截图编码无效，请重新截取"); }
        if (data.length > MAX_PNG || data.length < 33 || data[0] != (byte)0x89 || data[1] != 'P' ||
            data[2] != 'N' || data[3] != 'G' || data[4] != 13 || data[5] != 10 ||
            data[6] != 26 || data[7] != 10)
            throw new Failure("截图格式无效，请重新截取");
    }

    private static String request(Turn turn, String token, byte[] body) throws IOException, JSONException {
        boolean inference = body != null;
        HttpsURLConnection h = (HttpsURLConnection)new URL(inference ? RESPONSES : MODELS).openConnection();
        turn.active = h;
        try {
            turn.check();
            h.setInstanceFollowRedirects(false);
            h.setUseCaches(false);
            h.setConnectTimeout(30000);
            h.setReadTimeout(inference ? RESPONSE_IDLE_MS : 60000);
            h.setRequestMethod(inference ? "POST" : "GET");
            h.setRequestProperty("Authorization","Bearer " + token);
            if(turn.codex!=null){
                // This host performs HTTPS on behalf of the isolated app-server.
                // Keep the caller identity consistent with SIWC and initialize.
                h.setRequestProperty("originator","VicoFun");
                h.setRequestProperty("User-Agent","VicoFun/"+turn.codex.version());
            }
            h.setRequestProperty("Cache-Control","no-store");
            h.setRequestProperty("Accept",inference ? "text/event-stream" : "application/json");
            if (inference) {
                turn.progress.stage(Stage.UPLOAD);
                turn.progress.uploaded(0,body.length);
                h.setDoOutput(true);
                h.setRequestProperty("Content-Type","application/json; charset=utf-8");
                h.setFixedLengthStreamingMode(body.length);
                turn.check();
                try (OutputStream out = h.getOutputStream()) {
                    for(int offset=0;offset<body.length;){
                        turn.check();
                        int count=Math.min(32768,body.length-offset);
                        out.write(body,offset,count);
                        offset+=count;
                        turn.progress.uploaded(offset,body.length);
                    }
                }
                turn.progress.stage(Stage.WAITING);
            }
            turn.check();
            int status;
            try { status=h.getResponseCode(); }
            catch(SocketTimeoutException timeout) {
                turn.check();
                throw new Failure(inference ? "等待 ChatGPT 响应超时，未收到响应头" : "查询模型目录超时");
            }
            String id = h.getHeaderField("x-request-id");
            if (status != 200) {
                JSONObject error = null;
                try (InputStream in = h.getErrorStream()) {
                    if (in != null) error = new JSONObject(read(in,65536));
                } catch (IOException | JSONException ignored) { /* Keep HTTP status even for non-JSON bodies. */ }
                throw apiError(status,id,error);
            }
            if(inference)turn.progress.stage(Stage.HEADERS);
            try (InputStream in = h.getInputStream()) {
                if (!inference) return select(turn,turn.catalog=new JSONObject(read(in,8*MAX_TEXT)));
                if(turn.codex!=null){
                    try{turn.codex.read(in,h.getContentType());}
                    catch(Failure|ModelProvider.Failure safe){throw safe;}
                    catch(Exception bad){throw incomplete(id,"sse");}
                    return "";
                }
                return parse(turn,in,h.getContentType(),id);
            }
        } finally {
            turn.active = null;
            h.disconnect();
        }
    }

    private static String read(InputStream in,int limit) throws IOException {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        byte[] block = new byte[8192];
        int n;
        while ((n=in.read(block)) != -1) {
            if (result.size() + n > limit) throw new Failure("ChatGPT 返回的数据过大");
            result.write(block,0,n);
        }
        return result.toString("UTF-8");
    }

    // Listing and sending use the same account directory. An unsupported default
    // must prompt for a choice, even if another model could satisfy the request.
    static String select(Turn turn, JSONObject catalog) throws Failure {
        JSONArray models = catalog.optJSONArray("models");
        turn.choices.clear();
        Model chosen = null;
        String requested=turn.selection.slug().isEmpty()?initialModel(catalog):turn.selection.slug();
        for (int i=0; models != null && i<models.length(); i++) {
            JSONObject m = models.optJSONObject(i);
            if (m == null || !"list".equals(m.opt("visibility"))) continue;
            String slug = identifier(m.opt("slug"));
            JSONArray inputs = m.optJSONArray("input_modalities");
            if (slug.isEmpty() || !accepts(inputs,"text") ||
                    !accepts(m.optJSONArray("output_modalities"),"text") ||
                    (turn.image && (inputs==null||!accepts(inputs,"image")))) continue;
            Boolean support=tools(m);
            if(turn.agent&&Boolean.FALSE.equals(support))continue;
            String title=m.optString("display_name","").strip();
            if(title.isBlank()||title.length()>80||title.chars().anyMatch(Character::isISOControl))title=slug;
            Model choice=new Model(slug,ModelProvider.toolTitle(title,support),efforts(m),identifier(m.opt("default_reasoning_level")));
            turn.choices.add(choice);
            if(chosen!=null||!requested.equals(slug))continue;
            chosen=choice;
            if(turn.agent)turn.spec=new AgentDriver.Model("CHATGPT",slug,turn.selection.effort(),
                m.optLong("context_window",0),m.optLong("max_output_tokens",0),
                inputs!=null&&accepts(inputs,"image"));
        }
        if(turn.listing&&!turn.agent)return "";
        if (chosen != null) {
            if(!turn.selection.effort().isEmpty() && !chosen.efforts().contains(turn.selection.effort()))
                throw new Failure("思考强度已不可用，请重新选择模型和强度");
            turn.modelName=chosen.title();
            return chosen.slug();
        }
        if(!requested.isEmpty())
            throw new Failure(turn.image?"所选模型不可用或不支持截图，请重选或取消附图":"所选模型已不可用，请重新选择",0,turn.image?"no_vision":"","", "","");
        if (turn.image) throw new Failure("当前没有可接收截图的文本模型，请取消附图后再试",0,"no_vision","","","");
        throw new Failure("当前 ChatGPT 账户没有可用的文本模型，请检查账户和授权");
    }

    // Optional metadata varies between accounts. Never guess reasoning support from a model name.
    private static List<String> efforts(JSONObject model) {
        List<String> result=new ArrayList<>();
        for(String key:List.of("supported_reasoning_levels","supported_reasoning_efforts")){
            JSONArray levels=model.optJSONArray(key);
            if(levels==null)continue;
            for(int i=0;i<levels.length();i++){
                Object entry=levels.opt(i);
                String value=identifier(entry instanceof JSONObject o?o.opt("effort"):entry);
                if(value.matches("[a-z][a-z0-9_-]{0,19}")&&!result.contains(value))result.add(value);
            }
        }
        return List.copyOf(result);
    }

    private static boolean accepts(JSONArray modes, String kind) {
        if (modes == null) return true;
        for (int i=0;i<modes.length();i++) if (kind.equals(modes.opt(i))) return true;
        return false;
    }

    enum Envelope { EMPTY, HTML, JSON, SSE, OTHER }
    // Inspect the same reader, keeping the first record intact. An SSE prefix
    // is only a candidate. Each consumer must check the complete event stream.
    static Envelope envelope(BufferedReader reader)throws IOException{
        for(int n=0;n<8192;n++){
            reader.mark(1);
            int first=reader.read();
            if(first<0)return Envelope.EMPTY;
            if(first==0xfeff||first==' '||first=='\r'||first=='\n'||first=='\t')continue;
            reader.reset();
            return switch(first){
                case '{' -> Envelope.JSON;
                case '<' -> Envelope.HTML;
                case ':','d','e','i','r' -> Envelope.SSE;
                default -> Envelope.OTHER;
            };
        }
        return Envelope.OTHER;
    }

    // Some intermediaries replace or omit Content-Type. Identify the framing from the
    // decoded response before reading events. Never replay an accepted POST.
    static String parse(Turn turn, InputStream in, String type, String id) throws Failure {
        // Count the response body before decoding, including SSE comments, incomplete lines
        // and split UTF-8. Reading a heartbeat says nothing about the amount of work left.
        InputStream counted=new FilterInputStream(in){
            @Override public int read()throws IOException{
                turn.check();
                int b=super.read();
                if(b>=0)turn.progress.received(1);
                return b;
            }
            @Override public int read(byte[] buf,int start,int len)throws IOException{
                turn.check();
                int n=super.read(buf,start,len);
                if(n>0)turn.progress.received(n);
                return n;
            }
        };
        BufferedReader reader = new BufferedReader(new InputStreamReader(counted,UTF_8.newDecoder()));
        try {
            turn.check();
            var envelope=envelope(reader);
            if(envelope==Envelope.EMPTY)throw new Failure("ChatGPT 返回了空响应",200,"empty","",id,"empty");
            if(envelope==Envelope.JSON){
                char[] block=new char[8192];
                StringBuilder body=new StringBuilder();
                for (int n; (n=reader.read(block))!=-1;) {
                    turn.check();
                    if (body.length()+n>4*MAX_TEXT) throw new Failure("ChatGPT 响应过大",200,"limit","",id,"json");
                    body.append(block,0,n);
                }
                JSONObject root=object(body.toString());
                String kind=root.optString("type","");
                if (!root.isNull("error") || "error".equals(kind) || root.has("detail"))
                    throw apiError(200,id,root);
                JSONObject response=root;
                if (kind.startsWith("response.")) {
                    response=root.optJSONObject("response");
                    if ("response.failed".equals(kind)) throw apiError(200,id,response==null?root:response);
                    if (!"response.completed".equals(kind) || response==null) throw incomplete(id,"json");
                }
                if (!response.isNull("error") || "failed".equals(response.opt("status")))
                    throw apiError(200,id,response);
                // SIWC requires a streamed response.completed, including in
                // tool-free Chat. A JSON error still carries recovery details.
                throw incomplete(id,"json");
            }
            if(envelope==Envelope.SSE)return stream(turn,reader,id);
            throw unexpected(type,id,envelope==Envelope.HTML);
        } catch (Failure e) {
            throw e;
        } catch (SocketTimeoutException e) {
            throw new Failure("ChatGPT 响应流长时间未收到数据，连接超时",200,"timeout","",id,"interrupted");
        } catch (JSONException | CharacterCodingException e) {
            throw new Failure("ChatGPT 响应格式无效或内容被截断",200,"malformed","",id,"invalid");
        } catch (IOException e) {
            turn.check();
            throw new Failure("ChatGPT 连接中断，未收到完整回复",200,"interrupted","",id,"interrupted");
        }
    }

    private static Failure unexpected(String type,String id,boolean html) {
        String mime=type==null?"":type.split(";",2)[0].trim();
        String reason=html || "text/html".equalsIgnoreCase(mime)
                ? "收到网页内容，未收到 ChatGPT 回复，请检查网络或代理设置"
                : mime.isEmpty() ? "ChatGPT 响应缺少内容类型，且无法识别内容"
                : "无法识别 ChatGPT 响应格式，请检查网络或代理设置";
        return new Failure(reason,200,"unexpected","",id,html?"html":"unexpected");
    }

    private static JSONObject object(String text) throws JSONException {
        JSONTokener tokener=new JSONTokener(text);
        JSONObject value=new JSONObject(tokener);
        if (tokener.nextClean()!=0 || text.indexOf('\0')>=0) throw new JSONException("trailing data");
        return value;
    }

    private static Failure incomplete(String id,String shape) {
        return new Failure("ChatGPT 未完成回复，请缩小任务范围再试",200,"response.incomplete","",id,shape);
    }

    private static String stream(Turn turn, BufferedReader reader, String id) throws IOException, JSONException {
        StringBuilder data = new StringBuilder(), text = new StringBuilder();
        String event = "";
        JSONObject terminal=null;
        boolean complete=false,ended=false;
        // Bound buffered events and output below. Keepalive traffic has no cumulative deadline.
        // A clean EOF can end the last field and event, but is never itself a completion.
        StringBuilder line = new StringBuilder();
        while (true) {
            if(line.length()==0)turn.check();
            int ch = reader.read();
            if (ch < 0) {
                if (line.length()==0 && data.length()==0) break;
                ch='\n';
            }
            if (ch != '\r' && ch != '\n') {
                if (line.length() >= 4*MAX_TEXT) throw new Failure("ChatGPT 单条事件过大");
                line.append((char)ch);
                continue;
            }
            if (ch == '\r') {
                reader.mark(1);
                if (reader.read() != '\n') reader.reset();
            }
            if (line.length() != 0) {
                String field = line.toString();
                line.setLength(0);
                if(complete&&!field.startsWith(":")&&(ended||!field.startsWith("data:")))
                    throw incomplete(id,"event");
                int colon = field.indexOf(':');
                String name = colon < 0 ? field : field.substring(0,colon);
                String value = colon < 0 ? "" : field.substring(colon+1);
                if (value.startsWith(" ")) value=value.substring(1);
                if ("event".equals(name)) event=value;
                if ("data".equals(name)) {
                    if (data.length()+value.length() >= 4*MAX_TEXT) throw new Failure("ChatGPT 单条事件过大");
                    data.append(value).append('\n');
                }
                continue;
            }
            if (data.length() == 0) { event=""; continue; }
            String payload = data.toString().trim();
            data.setLength(0);
            if ("[DONE]".equals(payload)) {
                if(!complete||ended||!event.isEmpty())
                    throw new Failure("ChatGPT 连接中断，未收到完整回复",200,"interrupted","",id,"event");
                ended=true;
                continue;
            }
            if(complete)throw incomplete(id,"event");
            if (payload.isEmpty()) { event=""; continue; }
            JSONObject msg = object(payload);
            String kind = msg.optString("type",event);
            if(!event.isEmpty()&&!event.equals(kind))throw incomplete(id,"event");
            event = "";
            JSONObject response = msg.optJSONObject("response");
            if (!msg.isNull("error")) throw apiError(200,id,msg);
            switch (kind) {
                case "response.created":
                    turn.progress.stage(response!=null&&"queued".equals(response.optString("status"))?Stage.QUEUED:Stage.CREATED);
                    break;
                case "response.queued":
                    turn.progress.stage(Stage.QUEUED);
                    break;
                case "response.in_progress":
                    turn.progress.stage(Stage.WORKING);
                    break;
                case "response.output_item.added":
                    JSONObject item=msg.optJSONObject("item");
                    if(item!=null&&"reasoning".equals(item.optString("type")))turn.progress.stage(Stage.THINKING);
                    break;
                case "response.output_item.done":
                    JSONObject finished=msg.optJSONObject("item");
                    if(finished!=null&&"reasoning".equals(finished.optString("type")))turn.progress.stage(Stage.WORKING);
                    break;
                case "response.output_text.delta":
                    if (!(msg.opt("delta") instanceof String part)) throw new JSONException("delta");
                    text.append(part);
                    if(!part.isEmpty()){
                        turn.progress.output(part.codePointCount(0,part.length()));
                        if(turn.events==null)turn.progress.delta(part);
                        else turn.events.accept(new JSONObject().put("type",kind).put("delta",part).toString());
                    }
                    if (text.length()>MAX_TEXT) throw new Failure("ChatGPT 回复过长，请缩小任务范围");
                    break;
                case "response.failed":
                case "error":
                    throw apiError(200,id,response == null ? msg : response);
                case "response.incomplete":
                case "response.cancelled":
                    throw incomplete(id,"event");
                case "response.completed":
                    if (msg.has("response") && response==null) throw incomplete(id,"event");
                    if (msg.has("status") && !"completed".equals(msg.opt("status"))) throw incomplete(id,"event");
                    // Withhold the authoritative output until clean EOF, so
                    // trailing errors or an interrupted read cannot release tools.
                    complete=true;
                    terminal=response;
                    break;
            }
        }
        turn.check();
        if(complete)return completed(turn,terminal,text,id);
        throw new Failure("ChatGPT 连接中断，未收到完整回复",200,"interrupted","",id,"event");
    }

    private static String completed(Turn turn, JSONObject response, StringBuilder deltas, String id)
            throws Failure {
        String shape="event";
        if (response!=null) {
            if (!response.isNull("error")) throw apiError(200,id,response);
            if ((response.has("status") && !"completed".equals(response.opt("status"))) ||
                    !response.isNull("incomplete_details")||
                    !response.isNull("store")&&!Boolean.FALSE.equals(response.opt("store")))throw incomplete(id,shape);
            String served=identifier(response.opt("model"));
            if(!response.isNull("model")&&!turn.requestedModel.isEmpty()&&!matchesModel(turn.requestedModel,served))
                throw new Failure("ChatGPT 返回的模型与所选模型不一致",200,"model_mismatch","model",id,shape);
            JSONObject usage=response.optJSONObject("usage");
            if(usage!=null){
                long in=usage.optLong("input_tokens",-1),out=usage.optLong("output_tokens",-1);
                var details=usage.optJSONObject("input_tokens_details");
                if(in>=0&&out>=0)turn.progress.usage(in,details==null?-1:details.optLong("cached_tokens",-1),out);
            }
            if (!served.isEmpty()) turn.modelName=served;
        }
        if(turn.agent){
            // Only the terminal output is authoritative. Forward neither partial
            // arguments nor hidden reasoning deltas to the client or the UI.
            if(response==null||!"completed".equals(response.opt("status"))||response.optJSONArray("output")==null)
                throw incomplete(id,shape);
            JSONArray items=response.optJSONArray("output");
            for(int i=0;i<items.length();i++){
                JSONObject item=items.optJSONObject(i);
                if(item!=null&&"reasoning".equals(item.opt("type"))){
                    item.remove("content");
                    item.remove("summary");
                }
            }
            turn.check();
            turn.events.accept(response.toString());
            return "";
        }
        StringBuilder answer=new StringBuilder();
        if (response==null || !response.has("output")) {
            answer.append(deltas);
        } else {
            JSONArray items=response.optJSONArray("output");
            if (items==null) throw incomplete(id,shape);
            for (int i=0;i<items.length();i++) {
                JSONObject item=items.optJSONObject(i);
                if (item==null || !"message".equals(item.opt("type")) ||
                        !"assistant".equals(item.optString("role","assistant")) ||
                        "commentary".equals(item.opt("phase"))) continue;
                if (item.has("status") && !"completed".equals(item.opt("status"))) throw incomplete(id,shape);
                JSONArray parts=item.optJSONArray("content");
                if (parts==null) throw incomplete(id,shape);
                for (int j=0;j<parts.length();j++) {
                    JSONObject part=parts.optJSONObject(j);
                    if (part==null) throw incomplete(id,shape);
                    if ("refusal".equals(part.opt("type"))) throw new Failure("ChatGPT 未能完成这次请求",200,"refusal","",id,shape);
                    if ("output_text".equals(part.opt("type"))) {
                        if (!(part.opt("text") instanceof String value)) throw incomplete(id,shape);
                        answer.append(value);
                    }
                }
            }
        }
        if (answer.length()>MAX_TEXT) throw new Failure("ChatGPT 回复过长，请缩小任务范围",200,"limit","",id,shape);
        String result=answer.toString();
        if (result.isBlank()) throw new Failure("ChatGPT 本次没有返回可用文本",200,"empty","",id,shape);
        return result;
    }

    static boolean matchesModel(String selected,String served){
        String prefix=selected+"-";
        return selected.equals(served)||served.startsWith(prefix)&&
            served.substring(prefix.length()).matches("[0-9]{4}-[0-9]{2}-[0-9]{2}");
    }

    private static String safeRequestId(String raw) {
        if (raw==null || raw.length()>84 || !raw.matches("req_[a-zA-Z0-9_-]{3,80}")) return "";
        return raw.length()<=12 ? raw : raw.substring(0,8)+"…"+raw.substring(raw.length()-4);
    }

    private static String identifier(Object value) {
        return value instanceof String s && s.matches("[A-Za-z0-9_.:\\[\\]-]{1,160}") ? s : "";
    }

    static Failure apiError(int status, String id, JSONObject raw) {
        JSONObject err = raw == null ? null : raw.optJSONObject("error");
        String shape = err != null ? "error" : raw == null ? "other" : raw.has("detail") ? "detail" : "object";
        if (err == null) err=raw;
        String code = err == null ? "" : identifier(err.opt("code"));
        String param = err == null ? "" : identifier(err.opt("param"));
        if (!code.matches("[a-z][a-z0-9_]{0,95}")) code="";
        if (!param.matches("input|model|instructions|stream|store|tools|reasoning|text")) param="";
        String reason = switch (code) {
            case "subscription_sharing_usage_limit_exceeded" -> "本次 ChatGPT 用量已达限制，请查看 ChatGPT 设置中的用量";
            case "subscription_sharing_usage_unavailable", "subscription_sharing_user_unavailable" ->
                "暂时无法确认 ChatGPT 账户或用量，请稍后再试";
            case "subscription_sharing_user_not_eligible" -> "当前账户或工作区不支持通过此应用使用 ChatGPT 方案";
            case "subscription_sharing_unsupported_capability" -> "当前 ChatGPT 方案不支持这项请求能力";
            case "subscription_sharing_route_not_supported" -> "当前 ChatGPT 方案不支持此请求路径";
            case "subscription_sharing_invalid_user" -> "无法确认 ChatGPT 账户，请检查登录状态";
            case "chatpass_v2_scope_not_authorized", "chatpass_v2_invalid_authorization_context" ->
                "ChatGPT 授权范围或登录上下文不符合要求，请检查应用授权";
            default -> switch (status) {
                case 401 -> "ChatGPT 未接受当前登录授权，请核对账户与方案权限";
                case 403 -> "当前账户、地区或工作区策略限制了访问";
                case 429 -> "当前请求过多或用量受限，请稍后再试";
                case 408, 504 -> "ChatGPT 服务或上游网关超时";
                case 503 -> "ChatGPT 服务暂不可用，请稍后再试";
                case 200 -> "ChatGPT 未能生成完整回复";
                default -> "ChatGPT 请求失败，请检查网络和访问权限";
            };
        };
        return new Failure(reason,status,code,param,id,shape);
    }
}
