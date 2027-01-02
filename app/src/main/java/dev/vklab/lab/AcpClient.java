package dev.vklab.lab;

import java.io.*;
import java.math.BigDecimal;
import java.net.URI;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import org.json.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static dev.vklab.lab.Protocol.obj;

/**
 * ACP v1, one active session per authorized transport. The owner supplies the streams and a
 * teardown that revokes the task endpoint and unblocks I/O. No credentials, process
 * creation, host filesystem, terminal, or permission grants cross this adapter.
 */
final class AcpClient implements AutoCloseable {
    record Session(String sessionId,String cwd,String model,List<String> models){
        Session{models=List.copyOf(models);}
    }
    static final class RpcError extends IOException {
        final int code;
        final boolean auth;
        RpcError(int code,boolean auth){super("ACP_RPC_"+code);this.code=code;this.auth=auth;}
    }
    static final class ModelChanged extends IOException {
        enum Field { CURRENT, ACK, REMOVED }
        final Field field;
        ModelChanged(){this(Field.CURRENT);}
        ModelChanged(Field field){super("ACP_MODEL_CHANGED");this.field=field;}
    }
    private record Models(String key,String current,List<String> values,boolean listed){
        boolean excludes(String id){return listed&&!values.contains(id);}
    }
    private record Turn(Consumer<String> chunks,StringBuilder text){}
    private interface Accept {void result(JSONObject data)throws IOException;}
    private record Request(int id,String method,Accept accept,Turn turn,String selecting,CompletableFuture<JSONObject> reply){}

    private final Reader input;
    private final OutputStream output;
    private final Runnable terminate;
    private final ReentrantLock writing=new ReentrantLock();
    private final AtomicReference<IOException> failure=new AtomicReference<>();
    private final AtomicReference<Request> pending=new AtomicReference<>();
    private volatile Session session;
    private volatile Models models;
    private volatile Session loading;
    // Read only by the frame reader, discarded before the next session.
    private String announced;
    private Models announcedModels,selectionUpdate;
    // Before an implicit-default turn the CLI may still be resolving its account catalog.
    // Never take the request monitor on the reader thread.
    private final Object catalogLock=new Object();
    private volatile boolean discovering;
    private String selected; // under catalogLock except while handling the selection reply
    volatile Runnable catalogChanged=()->{};
    Session snapshot(){return session;}
    void sealDiscovery(){synchronized(catalogLock){discovering=false;}}
    // Only after the driver has recorded the completed turn's own model.
    void followDefault(){
        synchronized(catalogLock){if(selected==null&&pending.get()==null)discovering=true;}
    }
    synchronized Session discover(String cwd)throws IOException{
        require(session==null&&initialized,"STATE");
        return open(cwd,List.of(),new JSONArray(),null,true);
    }
    private int serial;
    private boolean initialized,roots,load,resume,http,options,images,canClose;
    private volatile boolean closing;

    AcpClient(InputStream fromAgent,OutputStream toAgent,Runnable terminate){
        input=new InputStreamReader(fromAgent,UTF_8.newDecoder());
        output=Objects.requireNonNull(toAgent);
        this.terminate=Objects.requireNonNull(terminate);
    }

    IOException failure(){return failure.get();}
    boolean modelChanged(){return failure.get() instanceof ModelChanged;}
    boolean supportsOptions(){return options;}
    boolean supportsImages(){return images;}
    String model(){var s=session;return s==null?"":s.model();}
    boolean active(){
        var call=pending.get();
        return call!=null&&call.turn()!=null&&failure.get()==null;
    }

    private static boolean advertised(JSONObject object,String field){
        return object!=null&&Boolean.TRUE.equals(object.opt(field));
    }
    private static boolean capability(JSONObject object,String field){
        return object!=null&&object.optJSONObject(field)!=null;
    }
    synchronized JSONObject initialize()throws IOException{
        require(serial==0,"STATE");
        return request("initialize",obj("protocolVersion",1,"clientCapabilities",obj(),
            "clientInfo",obj("name","VicoFun","version","1")),result->{
            require(integer(result.opt("protocolVersion"))==1,"VERSION");
            var caps=result.optJSONObject("agentCapabilities");
            require(caps!=null,"CAPABILITIES");
            var sessions=caps.optJSONObject("sessionCapabilities");
            load=advertised(caps,"loadSession");
            canClose=capability(sessions,"close");
            resume=capability(sessions,"resume");
            roots=capability(sessions,"additionalDirectories");
            options=capability(sessions,"options");
            http=advertised(caps.optJSONObject("mcpCapabilities"),"http");
            images=advertised(caps.optJSONObject("promptCapabilities"),"image");
            initialized=true;
        },null,null);
    }

    // Caller supplies only currently authorized absolute Bionic paths. Never infer
    // an extra root from history, a model response or the editor's current project.
    private static void path(String value)throws IOException{
        require(value!=null&&value.startsWith("/")&&!value.contains("//")&&value.indexOf('\0')<0,"ROOT");
        for(String part:value.split("/"))require(!part.equals(".")&&!part.equals(".."),"ROOT");
    }
    private JSONObject scope(String cwd,List<String> extra,Session previous)throws IOException{
        check();
        require(initialized,"STATE");
        path(cwd);
        if(previous!=null)require(cwd.equals(previous.cwd())&&!previous.sessionId().isBlank(),"SESSION");
        require(roots||extra.isEmpty(),"ROOTS_UNSUPPORTED");
        var dirs=new JSONArray();
        for(String dir:extra){path(dir);dirs.put(dir);}
        return obj("cwd",cwd,"additionalDirectories",roots?dirs:null,"sessionId",previous==null?null:previous.sessionId());
    }
    synchronized Session options(String cwd,List<String> extra,Session previous)throws IOException{
        require(options,"OPTIONS_UNSUPPORTED");
        var result=request("session/options",scope(cwd,extra,previous),data->{},null,null);
        var listing=catalog(result);
        return new Session(previous==null?"":previous.sessionId(),cwd,listing.current(),listing.values());
    }
    // A task-private loopback endpoint supplied by the host. No stdio command,
    // environment, remote URL, or credential can be nominated by the agent.
    private JSONArray servers(JSONArray trusted)throws IOException{
        require(trusted.length()==0||http,"HTTP_UNSUPPORTED");
        var servers=new JSONArray();
        for(int i=0;i<trusted.length();i++){
            var entry=trusted.optJSONObject(i);
            require(entry!=null&&"http".equals(entry.opt("type")),"MCP");
            URI uri;
            try{uri=URI.create(string(entry,"url"));}catch(IllegalArgumentException e){throw new IOException("ACP_MCP");}
            require("http".equals(uri.getScheme())&&"127.0.0.1".equals(uri.getHost())&&
                uri.getPort()>0&&uri.getPort()<=65535&&uri.getRawUserInfo()==null&&
                uri.getRawQuery()==null&&uri.getRawFragment()==null,"MCP");
            var headers=entry.optJSONArray("headers");
            require(headers!=null,"MCP");
            servers.put(obj("name",string(entry,"name"),"type","http","url",uri.toString(),"headers",headers));
        }
        return servers;
    }
    synchronized Session open(String cwd,List<String> extra,JSONArray trusted,Session previous)throws IOException{
        return open(cwd,extra,trusted,previous,previous==null);
    }
    synchronized Session open(String cwd,List<String> extra,JSONArray trusted,Session previous,boolean followDefault)throws IOException{
        if(session!=null&&!followDefault)sealDiscovery();
        var params=scope(cwd,extra,previous);
        try{params.put("mcpServers",servers(trusted));}catch(JSONException e){throw new IOException("ACP_MCP");}
        require(previous==null||resume||load,"RESTORE_UNSUPPORTED");
        // End the old binding before resuming with a fresh task ticket. Closing
        // releases resources only. It does not delete persistent history.
        // A resumed session may report no config at all. Preserve only its own
        // previously bound declarations, never a default from another session.
        Models prior=previous==null?null:previous.equals(session)?models:
            new Models(null,previous.model(),previous.models(),!previous.models().isEmpty());
        if(session!=null&&canClose){
            closing=true;
            try{request("session/close",obj("sessionId",session.sessionId()),data->{},null,null);}
            finally{closing=false;}
        }
        session=null;
        models=null;
        String method=previous==null?"session/new":resume?"session/resume":"session/load";
        loading=previous;
        announcedModels=prior;
        synchronized(catalogLock){discovering=followDefault;selected=null;}
        request(method,params,result->{
            String id=previous==null?string(result,"sessionId"):previous.sessionId();
            require(!result.has("sessionId")||id.equals(result.opt("sessionId")),"SESSION");
            var list=catalog(result);
            require(announced==null||announced.equals(id),"SESSION");
            if(announcedModels!=null)list=sessionMetadata(announcedModels,list,followDefault);
            announced=null;
            announcedModels=null;
            install(id,cwd,list);
            loading=null;
        },null,null);
        return session;
    }

    private void install(String id,String cwd,Models list){
        models=list;
        session=new Session(id,cwd,list.current(),list.values());
    }
    private static String string(JSONObject object,String field)throws IOException{
        if(object!=null&&object.opt(field) instanceof String s&&!s.isBlank()&&s.length()<=1024&&
            s.chars().noneMatch(Character::isISOControl))return s;
        throw new IOException("ACP_FIELD");
    }
    private static void values(JSONArray items,Set<String> ids,boolean legacy,boolean groups)throws IOException{
        if(items==null)return;
        for(int i=0;i<items.length();i++){
            var item=items.optJSONObject(i);
            if(groups&&item!=null&&item.optJSONArray("options")!=null){
                values(item.optJSONArray("options"),ids,false,false);
            }else if(item!=null){
                String field=legacy?"modelId":"value";
                if(item.opt(field) instanceof String id&&!id.isBlank()&&id.length()<=1024&&
                    id.chars().noneMatch(Character::isISOControl))ids.add(id);
            }
        }
    }
    private static Models sessionMetadata(Models before,Models after,boolean follow)throws ModelChanged{
        var merged=metadata(before,after,follow);
        // A menu without a current value cannot unbind a running turn.
        // Preserve only the comparison ID, never the old menu or a selection ACK.
        if(!follow&&before!=null&&!before.current().isEmpty()&&merged.current().isEmpty())
            return new Models(merged.key(),before.current(),merged.values(),merged.listed());
        return merged;
    }
    // Never combine two selectors' ID spaces. A modern selector supersedes a
    // legacy snapshot, including a legacy reply following an early modern update.
    private static Models metadata(Models before,Models after,boolean follow)throws ModelChanged{
        if(before==null)return after;
        if(!follow&&!before.current().isEmpty()&&!after.current().isEmpty()&&!before.current().equals(after.current()))
            throw new ModelChanged();
        if(before.key()!=null&&after.key()==null)return before;
        if(before.key()==null&&after.key()!=null)return after;
        return new Models(after.key(),after.current().isEmpty()?before.current():after.current(),
            after.listed()?after.values():before.values(),after.listed()||before.listed());
    }
    private static String optional(JSONObject obj,String field)throws IOException{
        return obj.isNull(field)||"".equals(obj.opt(field))?"":string(obj,field);
    }
    private static Models catalog(JSONObject data)throws IOException{
        String key=null,current="";
        boolean listed=false;
        var ids=new LinkedHashSet<String>();
        var config=data.optJSONArray("configOptions");
        for(int i=0;config!=null&&i<config.length();i++){
            var option=config.optJSONObject(i);
            if(option==null)continue;
            if("thought_level".equals(option.opt("id")))continue;
            if(!option.isNull("type")&&!"select".equals(option.opt("type")))continue;
            if(!"model".equals(option.opt("category"))&&!"model".equals(option.opt("id")))continue;
            require(key==null,"MODEL_DUPLICATE");
            key=string(option,"id");
            current=optional(option,"currentValue");
            listed=option.optJSONArray("options")!=null;
            values(option.optJSONArray("options"),ids,false,true);
        }
        // Google advertises "model" via session config options. Only older
        // servers without a model selector use the legacy models extension.
        var old=data.optJSONObject("models");
        if(key==null&&old!=null){
            current=optional(old,"currentModelId");
            listed=old.optJSONArray("availableModels")!=null;
            values(old.optJSONArray("availableModels"),ids,true,false);
        }
        return new Models(key,current,List.copyOf(ids),listed);
    }
    boolean removed(String id){
        var current=models;
        return current!=null&&current.excludes(id);
    }

    String selector(){return models==null?null:models.key();}
    Session select(String id)throws IOException{return select(id,null);}
    synchronized Session select(String id,String priorSelector)throws IOException{
        check();
        require(session!=null&&id!=null&&!id.isBlank(),"STATE");
        sealDiscovery();
        synchronized(catalogLock){
            if(id.equals(model())){
                if(removed(id))throw new ModelChanged(ModelChanged.Field.REMOVED);
                selected=id;
                return session;
            }
        }
        selectionUpdate=null;
        // A session may omit the menu discovered earlier. Re-request the explicit
        // ID via the same selector, without inheriting a previous session's value.
        // Only a positive acknowledgement from this session admits the prompt.
        var available=models;
        require(!available.listed()||available.values().contains(id),"MODEL_UNAVAILABLE");
        String key=available.key()==null&&!available.listed()&&available.current().isEmpty()
            ?priorSelector:available.key();
        boolean legacy=key==null;
        var params=legacy?obj("sessionId",session.sessionId(),"modelId",id):
            obj("sessionId",session.sessionId(),"configId",key,"value",id);
        request(legacy?"session/set_model":"session/set_config_option",params,result->{
            // An empty acknowledgement alone proves nothing. A matching declaration
            // from this session during this request + a successful reply does.
            require(!result.has("sessionId")||session.sessionId().equals(result.opt("sessionId")),"SESSION");
            var next=metadata(selectionUpdate,catalog(result),false);
            selectionUpdate=null;
            if(!id.equals(next.current())||!legacy&&!key.equals(next.key()))
                throw new ModelChanged(ModelChanged.Field.ACK);
            if(next.excludes(id))throw new ModelChanged(ModelChanged.Field.REMOVED);
            selected=id;
            install(session.sessionId(),session.cwd(),next);
        },null,id);
        return session;
    }

    String prompt(String text,Consumer<String> chunks)throws IOException{return prompt(text,List.of(),chunks);}
    synchronized String prompt(String text,List<String> imageDataUrls,Consumer<String> chunks)throws IOException{
        check();
        require(session!=null,"STATE");
        sealDiscovery();
        require(images||imageDataUrls.isEmpty(),"IMAGES_UNSUPPORTED");
        var blocks=new JSONArray().put(obj("type","text","text",Objects.requireNonNull(text)));
        String prefix="data:image/png;base64,";
        for(String url:imageDataUrls){
            require(url.startsWith(prefix)&&url.length()>prefix.length(),"IMAGE");
            blocks.put(obj("type","image","mimeType","image/png","data",url.substring(prefix.length())));
        }
        var turn=new Turn(Objects.requireNonNull(chunks),new StringBuilder());
        request("session/prompt",obj("sessionId",session.sessionId(),"prompt",blocks),result->{
            if(result.has("modelId")||result.has("models")||result.has("configOptions")){
                var next=sessionMetadata(models,catalog(result),false);
                String declared=optional(result,"modelId");
                if(!declared.isEmpty()){
                    if(!next.current().isEmpty()&&!next.current().equals(declared))throw new ModelChanged();
                    next=new Models(next.key(),declared,next.values(),next.listed());
                }
                if(selected!=null&&next.excludes(selected))throw new ModelChanged(ModelChanged.Field.REMOVED);
                install(session.sessionId(),session.cwd(),next);
            }
            require("end_turn".equals(result.opt("stopReason")),"INCOMPLETE");
        },turn,null);
        return turn.text().toString();
    }

    private static int integer(Object value)throws IOException{
        if(value instanceof Number n){
            try{return new BigDecimal(n.toString()).intValueExact();}catch(ArithmeticException ignored){}
        }
        throw new IOException("ACP_NUMBER");
    }
    private static void require(boolean test,String code)throws IOException{
        if(!test)throw new IOException("ACP_"+code);
    }
    private void check()throws IOException{
        var error=failure.get();
        if(error!=null)throw error;
    }
    private void send(JSONObject message)throws IOException{
        byte[] bytes=(message.toString()+"\n").getBytes(UTF_8);
        require(bytes.length<=Protocol.LIMIT,"SIZE");
        writing.lock();
        try{
            check();
            output.write(bytes);
            output.flush();
        }finally{writing.unlock();}
    }
    // Calls are serialized. Keep consuming notifications even *between* calls so
    // an unsolicited downgrade invalidates the connection before the next turn.
    private JSONObject request(String method,JSONObject params,Accept accept,Turn turn,String selecting)throws IOException{
        check();
        var call=new Request(++serial,method,accept,turn,selecting,new CompletableFuture<>());
        require(pending.compareAndSet(null,call),"BUSY");
        try{
            send(obj("jsonrpc","2.0","id",call.id(),"method",method,"params",params));
            if(call.id()==1){
                var reader=new Thread(this::read,"VicoFun ACP");
                reader.setDaemon(true);
                reader.start();
            }
            // Session control only. No wall-clock cap on a user's prompt or tools.
            return turn==null?call.reply().get(45,TimeUnit.SECONDS):call.reply().get();
        }catch(TimeoutException timeout){
            var error=new IOException("ACP_TIMEOUT");
            stop(error);throw error;
        }catch(InterruptedException ex){
            Thread.currentThread().interrupt();
            cancel();
            throw new InterruptedIOException("ACP_CANCELLED");
        }catch(ExecutionException ex){
            throw (IOException)ex.getCause();
        }catch(IOException ex){
            stop(ex);
            throw ex;
        }
    }
    private void read(){
        var buffer=new char[8192];
        var line=new StringBuilder();
        boolean retried=false;
        try{
            while(failure.get()==null){
                int count;
                try{count=input.read(buffer);}
                catch(java.net.SocketTimeoutException timeout){
                    // An already pending read may retain the handshake timeout
                    // after the owner switches to an untimed session.
                    if(session==null||line.length()!=0||retried)throw new IOException("ACP_TIMEOUT");
                    retried=true;
                    continue;
                }
                if(count<0)throw new EOFException("ACP_EOF");
                for(int i=0;i<count;i++){
                    char c=buffer[i];
                    if(c=='\n'){
                        JSONObject frame;
                        try{frame=ApiReply.strict(line.toString());}
                        catch(Exception e){throw new IOException("ACP_JSON");}
                        line.setLength(0);
                        receive(frame);
                    }else{
                        require(line.length()<Protocol.LIMIT,"SIZE");
                        line.append(c);
                    }
                }
            }
        }catch(IOException ex){stop(ex);}
        catch(RuntimeException ex){stop(new IOException("ACP_PROTOCOL"));}
    }
    private void receive(JSONObject frame)throws IOException{
        check();
        require("2.0".equals(frame.opt("jsonrpc")),"VERSION");
        var call=pending.get();
        if(frame.has("method")){
            require(!frame.has("result")&&!frame.has("error"),"FRAME");
            String method=string(frame,"method");
            if(frame.has("id")){
                var id=frame.opt("id");
                require(id instanceof Number||id instanceof String,"ID");
                if("session/request_permission".equals(method))
                    send(obj("jsonrpc","2.0","id",id,"result",obj("outcome",obj("outcome","cancelled"))));
                else send(obj("jsonrpc","2.0","id",id,"error",obj("code",-32601,"message","Method not found")));
            }else if("session/update".equals(method))update(frame.optJSONObject("params"),call);
            return;
        }
        require(call!=null&&frame.opt("id") instanceof Number&&integer(frame.opt("id"))==call.id()&&frame.has("result")!=frame.has("error"),"REPLY");
        if(frame.has("error")){
            var error=frame.optJSONObject("error");
            require(error!=null,"ERROR");
            int code=integer(error.opt("code"));
            if(!closing||code!=-32002)throw new RpcError(code,code==-32000&&"Authentication required".equals(error.opt("message")));
            if(pending.compareAndSet(call,null))call.reply().complete(obj());
            return;
        }
        var result=frame.optJSONObject("result");
        require(result!=null,"RESULT");
        call.accept().result(result);
        if(pending.compareAndSet(call,null))call.reply().complete(result);
    }
    private void update(JSONObject params,Request call)throws IOException{
        String id=string(params,"sessionId");
        var update=params.optJSONObject("update");
        String type=string(update,"sessionUpdate");
        // Replayed text cannot become current output. A conflicting model update
        // remains grounds to stop, even if the subsequent load reply looks valid.
        if(session==null&&call!=null&&"session/new".equals(call.method())){
            // Metadata can race the opening reply. Never accept text, actions or
            // grants here. The reply must bind the same session and active model.
            require(announced==null||id.equals(announced),"SESSION");
            announced=id;
            if("config_option_update".equals(type)){
                var next=catalog(update);
                announcedModels=sessionMetadata(announcedModels,next,discovering);
            }else require(Set.of("available_commands_update","session_info_update","current_mode_update",
                "usage_update").contains(type),"SESSION");
            return;
        }
        var previous=loading;
        if(session==null&&previous!=null&&id.equals(previous.sessionId())){
            if("config_option_update".equals(type)){
                announcedModels=sessionMetadata(announcedModels,catalog(update),discovering);
            }
            return;
        }
        require(session!=null&&id.equals(session.sessionId()),"SESSION");
        if("config_option_update".equals(type)){
            var next=catalog(update);
            boolean notify=false;
            synchronized(catalogLock){
                if(discovering){
                    var combined=metadata(models,next,true);
                    notify=!combined.equals(models);
                    if(notify)install(id,session.cwd(),combined);
                }else if(call!=null&&call.selecting()!=null){
                    if(!next.current().isEmpty()&&!call.selecting().equals(next.current()))throw new ModelChanged();
                    if(next.excludes(call.selecting()))throw new ModelChanged(ModelChanged.Field.REMOVED);
                    selectionUpdate=metadata(selectionUpdate,next,false);
                }else{
                    var combined=sessionMetadata(models,next,false);
                    if(selected!=null&&combined.excludes(selected))throw new ModelChanged(ModelChanged.Field.REMOVED);
                    install(id,session.cwd(),combined);
                }
            }
            if(notify)catalogChanged.run();
        }else if("agent_message_chunk".equals(type)&&call!=null&&call.turn()!=null){
            var content=update.optJSONObject("content");
            require(content!=null,"CONTENT");
            if(!"text".equals(content.opt("type")))return;
            if(!(content.opt("text") instanceof String delta))throw new IOException("ACP_TEXT");
            var turn=call.turn();
            require(delta.length()<=Protocol.LIMIT-turn.text().length(),"SIZE");
            turn.text().append(delta);
            turn.chunks().accept(delta);
        }
    }

    void cancel(){stop(new InterruptedIOException("ACP_CANCELLED"));}
    @Override public void close(){stop(new IOException("ACP_CLOSED"));}
    private void stop(IOException why){
        if(!failure.compareAndSet(null,why))return;
        var call=pending.getAndSet(null);
        if(call!=null)call.reply().completeExceptionally(why);
        if(call==null||call.turn()==null||session==null){terminate.run();return;}
        // close() can run on the editor's UI thread. Invalidate the turn above,
        // send the best-effort notification off-thread and bound teardown even
        // when the peer has stopped reading a large prompt.
        String id=session.sessionId();
        CompletableFuture.runAsync(()->{
            try{
                if(!writing.tryLock(100,TimeUnit.MILLISECONDS))return;
                try{
                    var note=obj("jsonrpc","2.0","method","session/cancel","params",obj("sessionId",id));
                    output.write((note.toString()+"\n").getBytes(UTF_8));
                    output.flush();
                }finally{writing.unlock();}
            }catch(InterruptedException e){Thread.currentThread().interrupt();}
            catch(IOException ignored){}
        }).orTimeout(250,TimeUnit.MILLISECONDS).whenComplete((unused,error)->terminate.run());
    }
}
