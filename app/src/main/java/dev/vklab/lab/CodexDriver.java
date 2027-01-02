package dev.vklab.lab;

import android.content.*;
import android.app.Activity;
import android.os.*;
import android.os.Process;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Only the editor owns a provider. The optional component receives a staged project and
 * per-task IPC capabilities. The older isolated build uses four anonymous pipes. */
final class CodexDriver implements AgentDriver, ServiceConnection {
    private final Context context;
    private final Activity editor;
    private volatile CliSession session;
    static String nativeLabel(String name){
        return switch(name){
            case "cli.commandExecution" -> "Codex · Shell";
            case "cli.fileChange" -> "Codex · 工程修改";
            case "cli.collabAgentToolCall" -> "Codex · 子任务";
            case "cli.imageView" -> "Codex · 查看图片";
            case "cli.toolSearch" -> "Codex · 查询工具";
            default -> null;
        };
    }
    private final CompletableFuture<IBinder> ready=new CompletableFuture<>();
    private final AtomicBoolean used=new AtomicBoolean();
    private final List<ParcelFileDescriptor> pipes=new ArrayList<>();
    private final Map<String,Call> permitted=new HashMap<>();
    private record Call(String name,JSONObject args){}
    private boolean bound;
    private volatile boolean closed;
    private volatile Thread transport;
    private volatile Exception failure;
    private volatile int worker=-1;
    private volatile CodexStdio channel;
    private CodexImages inputs;
    private final ExecutorService additions=Executors.newSingleThreadExecutor(r->new Thread(r,"Codex-input"));

    // Called from the foreground composer. PNG encoding and pipe writes never
    // run on the UI thread, including while the RPC reader awaits a tool result.
    boolean steer(int revision,String prompt,List<AiImage> selected){
        var rpc=channel;
        if(closed||rpc==null)return false;
        long seq=rpc.reserveSteer();
        if(seq==0)return false;
        var images=List.copyOf(selected);
        try{
            additions.execute(()->{
                try{
                    String text="用户补充（"+revision+"）\n"+prompt;
                    if(!images.isEmpty())text+="\n"+AiImage.metadata(images);
                    var urls=AiImage.urls(images);
                    inputs.expect(revision,text,urls);
                    rpc.steer(seq,text,urls);
                }catch(Exception problem){failed(problem);}
            });
            return true;
        }catch(RejectedExecutionException stopped){return false;}
    }
    int delivered(){return inputs.delivered();}
    String replyStage(){
        var link=session;
        return link!=null&&link.awaitingCodeMode?"等待 Code Mode 回执":"等待 Codex 处理回复";
    }

    CodexDriver(Context app){context=app.getApplicationContext();editor=app instanceof Activity a?a:null;}
    private volatile String diagnostic="";
    private enum Phase {
        START("任务准备"), CONTEXT("准备历史和附件"), BIND("启动隔离进程"),
        INIT("启动 App Server"), PIPE("接收模型请求"), PAYLOAD("解析模型请求"),
        IMAGE("检查图片"), MENU("检查工具目录"), POST("连接模型服务"),
        CHECK("核对完整回复"), SEND("传回完整回复"), FINISH("核对任务回执");
        final String title;
        Phase(String label){title=label;}
    }
    private volatile Phase phase=Phase.START;
    void preparingContext(){phase=Phase.CONTEXT;}

    // Never display a native or parser exception, request ID, payload, or URL.
    String describe(Throwable error,ModelProvider.Failure safe,ModelProvider.Stage stage){
        if(error instanceof CliSession.Conflict)return context.getString(R.string.engine_codex_conflict);
        if(error instanceof CodexStdio.Changed)return context.getString(R.string.engine_codex_changed);
        if(error instanceof CodexStdio.Failure rpc&&safe==null){
            String location=switch(rpc.code.split("_",2)[0]){
                case "INIT" -> "服务初始化";
                case "THREAD" -> "创建临时会话";
                case "TURN" -> "提交本轮输入";
                case "TOOL" -> "核对工具调用";
                case "RESULT" -> "接收任务结果";
                default -> "接收服务事件";
            };
            return "Codex "+location+"失败，请核对进度 [CX-RPC-"+rpc.code+"]";
        }
        String code=phase.name();
        if(stage==ModelProvider.Stage.AUTH)code="AUTH";
        if(stage==ModelProvider.Stage.MODELS)code="CATALOG";
        if(safe!=null){
            String text=safe.getMessage();
            if(text!=null&&!text.isBlank()){
                if(text.contains("[CX-"))return text;
                return text+" [CX-"+code+"]";
            }
        }
        return "Codex "+phase.title+"失败，请核对进度 [CX-"+code+"]";
    }
    private void diagnose(Throwable error){
        diagnostic=error instanceof CodexStdio.Failure rpc?rpc.code:phase.name();
    }
    int workerUid(){return worker;}
    @Override public Engine engine(){return Engine.CODEX;}
    @Override public String chat(Transport t,Model m,String guide,String task,List<String> images){
        throw new UnsupportedOperationException();
    }
    static ModelProvider.Selection resolveDefault(Context app,Engine engine,ApiVendor vendor,ModelProvider.Selection choice){
        if(engine==Engine.DSH){
            if(vendor!=ApiVendor.DEEPSEEK||choice.slug().isEmpty()||!choice.effort().isEmpty())return choice;
            var catalog=vendor.directorySnapshot();
            var entry=catalog==null?null:catalog.advertised(choice.slug());
            if(entry==null||entry.model().defaultEffort().isEmpty())return choice;
            return new ModelProvider.Selection(choice.slug(),entry.model().defaultEffort());
        }
        if(vendor==null||!choice.slug().isEmpty())return choice;
        return new ModelProvider.Selection(vendor.initial(false),choice.effort());
    }
    static int unavailable(Context app,Engine engine,ApiVendor vendor,ModelProvider.Selection choice){
        return unavailable(app,engine,vendor,choice,false);
    }
    static int unavailable(Context app,Engine engine,ApiVendor vendor,ModelProvider.Selection choice,boolean custom){
        choice=resolveDefault(app,engine,vendor,choice);
        int why=unavailable(engine,vendor,choice,custom);
        if(engine!=Engine.CODEX||!BuildConfig.CLI_RUNTIME)return why;
        boolean available=RuntimePeer.available(app);
        return runtimeIssue(vendor,choice.slug(),why,available,available&&RuntimePeer.supportsFlash(app));
    }
    // The picker supplies one runtime snapshot for all rows. Dispatch takes a fresh one.
    static int runtimeIssue(ApiVendor vendor,String id,int why,boolean available,boolean withFlash){
        if(why!=0&&why!=R.string.engine_codex_model)return why;
        if(!available)return R.string.runtime_missing;
        if(!withFlash&&vendor!=null&&CodexResponses.codeModeProfile(vendor.name(),id))
            return R.string.engine_codex_flash_catalog;
        return why;
    }
    static int unavailable(Engine engine,ApiVendor vendor,ModelProvider.Selection choice){
        return unavailable(engine,vendor,choice,false);
    }
    static int unavailable(Engine engine,ApiVendor vendor,ModelProvider.Selection choice,boolean custom){
        if(engine==null)return R.string.ai_agent_unavailable;
        if(LocalProfile.active())return engine.supports("LOCAL")?0:R.string.local_adk;
        if(engine==Engine.CODEX&&!BuildConfig.CLI_RUNTIME&&!BuildConfig.CODEX_ISOLATED)
            return BuildConfig.PLAY?R.string.engine_no_play:R.string.engine_no_server;
        if(engine==Engine.DSH){
            if(!BuildConfig.CLI_RUNTIME||vendor!=ApiVendor.DEEPSEEK)return R.string.engine_unsupported_account;
            String id=choice.slug();
            if(!custom&&id.isEmpty())return 0; // Let the user open setup before picking a model.
            var list=vendor.directorySnapshot();
            return !custom&&list!=null&&vendor.listed(id)&&list.allowsDsh(id)&&!DshDriver.effort(choice.effort()).isEmpty()?
                0:R.string.dsh_model;
        }
        if(vendor==null)return 0; // SIWC enrollment and model list are verified by ChatGptProvider.
        if(!engine.supports(vendor.name())){
            if(engine!=Engine.CODEX)return R.string.engine_unsupported_account;
            return vendor==ApiVendor.CLAUDE?R.string.engine_codex_claude:R.string.engine_codex_account;
        }
        String id=choice.slug().isEmpty()?vendor.initial(false):choice.slug();
        // The user can choose a driver before login or before entering a custom ID.
        // ApiVendor.resolve requires a concrete selection before any inference.
        if(!custom&&id.isEmpty())return 0;
        var directory=vendor.directorySnapshot();
        if(directory!=null){
            if(directory.excludes(id)||engine==Engine.ADK&&directory.rejectsChat(id))return R.string.engine_model_protocol;
            if(engine==Engine.ADK&&directory.rejectsChatTools(id))return R.string.ui_custom_model_tools;
            if(engine==Engine.CODEX&&directory.rejectsResponses(id))return R.string.engine_model_protocol;
        }
        if(engine==Engine.ADK)return 0;
        return vendor.codexAllowed(id,choice.effort(),custom)?0:R.string.engine_codex_model;
    }
    static AgentDriver open(Context app,Engine engine){
        if(engine==Engine.DSH)return DshSetup.open(app);
        if(engine!=Engine.CODEX)return AgentDriver.open(engine);
        if(!BuildConfig.CLI_RUNTIME&&!BuildConfig.CODEX_ISOLATED)throw new UnsupportedOperationException();
        return new CodexDriver(app);
    }
    @Override public void onServiceConnected(ComponentName name,IBinder remote){ready.complete(remote);}
    @Override public void onServiceDisconnected(ComponentName name){close();}
    @Override public void onBindingDied(ComponentName name){close();}
    @Override public void onNullBinding(ComponentName name){close();}

    private synchronized void bind()throws IOException{
        check(!closed&&BuildConfig.CODEX_ISOLATED);
        for(int i=0;i<4;i++)Collections.addAll(pipes,ParcelFileDescriptor.createPipe());
        String instance="codex"+UUID.randomUUID().toString().replace("-","");
        bound=true;
        check(context.bindIsolatedService(new Intent(context,CodexIsolation.class),Context.BIND_AUTO_CREATE,
            instance,context.getMainExecutor(),this));
    }
    private void connect(IBinder server)throws Exception{
        var data=Parcel.obtain(server);
        var result=Parcel.obtain();
        try{
            data.writeInterfaceToken(CodexIsolation.DESCRIPTOR);
            for(int i:new int[]{0,3,5,6})data.writeTypedObject(pipes.get(i),0);
            check(!closed&&server.transact(CodexIsolation.RUN,data,result,0));
            result.readException();
            worker=result.readInt();
            check(worker!=Process.myUid()&&Process.isIsolatedUid(worker));
        }finally{
            data.recycle();
            result.recycle();
            for(int i:new int[]{0,3,5,6})pipes.get(i).close();
        }
    }
    private InputStream input(int pos){return new ParcelFileDescriptor.AutoCloseInputStream(pipes.get(pos));}
    private OutputStream output(int pos){return new ParcelFileDescriptor.AutoCloseOutputStream(pipes.get(pos));}

    @Override public String run(Host host,Model model,String guide,String task,List<String> images)throws Exception{
        check(used.compareAndSet(false,true)&&engine().supports(model.provider()));
        try{
            if(BuildConfig.CLI_RUNTIME)return runComponent(host,model,guide,task,images);
            try{
                phase=Phase.BIND;
                bind();
                // Only obtaining a service binding has a deadline, never the model or task.
                connect(ready.get(30,TimeUnit.SECONDS));
            }catch(Exception|LinkageError unavailable){
                diagnose(unavailable);
                throw new ModelProvider.Failure(context.getString(R.string.engine_isolation_failed),ModelProvider.Reason.INTERRUPTED);
            }
            check(!closed);
            phase=Phase.INIT;
            var menu=List.copyOf(host.actions().definitions());
            var admitted=new CodexImages(images);
            var rpc=new CodexStdio(input(2),output(1),this::close,proof(admitted));
            inputs=admitted;
            channel=rpc;
            String provider=model.provider();
            transport=new Thread(()->serve(host,menu,admitted,provider),"Codex-provider");
            transport.start();
            try(rpc){
                if(!model.provider().equals("CHATGPT")&&model.effort().isEmpty()){
                    String effort=ApiVendor.valueOf(model.provider()).codexEffort(model.id(),"");
                    model=new Model(model.provider(),model.id(),effort,model.contextTokens(),model.outputTokens(),model.vision());
                }
                var answer=rpc.run(host,model,guide,task,images);
                phase=Phase.FINISH;
                synchronized(permitted){check(permitted.isEmpty());}
                check(!closed);
                return answer;
            }catch(Exception stopped){
                diagnose(failure!=null?failure:stopped);
                if(failure!=null)throw failure;
                throw stopped;
            }
        }finally{close();}
    }

    private String runComponent(Host host,Model model,String guide,String task,List<String> images)throws Exception{
        phase=Phase.BIND;
        if(editor==null||!RuntimePeer.available(editor))throw new ModelProvider.Failure(
            context.getString(R.string.runtime_missing),ModelProvider.Reason.INTERRUPTED);
        if(!model.provider().equals("CHATGPT")&&model.effort().isEmpty())
            model=new Model(model.provider(),model.id(),ApiVendor.valueOf(model.provider()).codexEffort(model.id(),""),
                model.contextTokens(),model.outputTokens(),model.vision());
        inputs=new CodexImages(images);
        var link=new CliSession(editor,host,model,inputs,this::failed);
        session=link;
        try(link){
            check(!closed);
            var child=link.open();
            worker=child.uid();
            phase=Phase.INIT;
            var rpc=new CodexStdio(child.stdout(),child.stdin(),this::close,link);
            channel=rpc;
            String answer=rpc.run(host,model,guide,task,images);
            phase=Phase.FINISH;
            check(!closed);
            link.finished();
            return answer;
        }catch(Exception stopped){
            if(failure!=null)throw failure;
            if(stopped instanceof RuntimePeer.Unfinished)throw new ModelProvider.Failure(
                context.getString(R.string.runtime_unfinished),ModelProvider.Reason.INTERRUPTED);
            if(phase==Phase.BIND&&!(stopped instanceof ModelProvider.Failure))throw new ModelProvider.Failure(
                context.getString(R.string.runtime_failed),ModelProvider.Reason.INTERRUPTED);
            throw stopped;
        }
    }

    private CodexStdio.Proof proof(CodexImages admitted){
        return new CodexStdio.Proof(){
            public void consume(String id,String name,JSONObject args)throws IOException{
                CodexDriver.this.consume(id,name,args);
            }
            public void result(String id,List<String> urls){admitted.result(id,urls);}
        };
    }
    private static void check(boolean ok)throws IOException{
        if(!ok)throw new IOException("Invalid Codex session");
    }
    private static boolean equal(JSONObject a,JSONObject b){
        // Studio's schema only accepts flat scalar arguments. Reject coercions.
        if(a.length()!=b.length())return false;
        for(var it=a.keys();it.hasNext();){
            String key=it.next();
            Object x=a.opt(key),y=b.opt(key);
            if(x instanceof java.math.BigDecimal n&&(y instanceof Long||y instanceof Integer))
                {if(!n.equals(java.math.BigDecimal.valueOf(((Number)y).longValue())))return false;}
            else if(!b.has(key)||!Objects.equals(x,y))return false;
        }
        return true;
    }
    private void consume(String id,String name,JSONObject args)throws IOException{
        synchronized(permitted){
            var call=permitted.remove(id);
            check(!closed&&call!=null&&call.name().equals(name)&&equal(call.args(),args));
        }
    }
    private void allow(JSONObject response,Set<String> names)throws Exception{
        check("completed".equals(response.getString("status")));
        var items=response.getJSONArray("output");
        synchronized(permitted){
            check(permitted.isEmpty());
            for(int i=0;i<items.length();i++){
                var item=items.getJSONObject(i);
                switch(item.getString("type")){
                    case "message","reasoning" -> {}
                    case "function_call" -> {
                        var name=item.getString("name");
                        var id=item.getString("call_id");
                        check(names.contains(name)&&!id.isBlank()&&item.isNull("namespace"));
                        var args=ApiReply.strict(item.getString("arguments"));
                        check(permitted.put(id,new Call(name,args))==null);
                    }
                    default -> throw new IOException();
                }
            }
        }
    }
    private static String request(BufferedInputStream from)throws IOException{
        var bytes=new ByteArrayOutputStream();
        long limit=ModelProvider.requestBudget();
        for(;;){
            int ch=from.read();
            if(ch==-1)throw new EOFException();
            if(ch=='\n')return UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes.toByteArray())).toString();
            check(ch!='\r'&&bytes.size()<limit);
            bytes.write(ch);
        }
    }
    private void serve(Host host,List<Definition> menu,CodexImages admitted,String provider){
        try(var from=new BufferedInputStream(input(4));var to=new BufferedWriter(new OutputStreamWriter(output(7),UTF_8))){
            try{
                exchange(host,menu,admitted,provider,from,to);
            }catch(Exception|LinkageError stopped){
                // Publish the original local failure before closing either pipe.
                // Otherwise the native side may report EOF and mask the cause.
                failed(stopped);
            }
        }catch(Exception|LinkageError stopped){failed(stopped);}
    }
    private synchronized void failed(Throwable stopped){
        if(closed)return;
        failure=stopped instanceof Exception e?e:new IOException();
        close();
    }
    private void exchange(Host host,List<Definition> menu,CodexImages admitted,String provider,
                          BufferedInputStream from,BufferedWriter to)throws Exception{
        var studio=new StudioExchange(host,menu,admitted,provider);
        while(!closed){
            phase=Phase.PIPE;
            for(String frame:studio.frames(request(from))){
                check(!closed);
                to.write(frame);to.write('\n');
            }
            to.write('\n');to.flush();
        }
    }

    // Identical authorization checks for the two app-server transports.
    private final class StudioExchange implements CliEndpoint.Handler {
        private final Host host;
        private final List<Definition> menu;
        private final CodexImages admitted;
        private final String provider;
        private final Set<String> names=new HashSet<>();
        private boolean established;
        StudioExchange(Host host,List<Definition> menu,CodexImages admitted,String provider)throws IOException{
            this.host=host;this.menu=menu;this.admitted=admitted;this.provider=provider;
            for(var def:menu)check(names.add(def.name()));
        }
        public synchronized String post(byte[] raw)throws Exception{
            var body=UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(raw)).toString();
            var out=new StringBuilder();
            for(var frame:frames(body))out.append("data: ").append(frame).append("\n\n");
            return out.toString();
        }
        private List<String> frames(String body)throws Exception{
            phase=Phase.PAYLOAD;
            var payload=ApiReply.strict(body);
            body=CodexWire.standard(provider,payload,body,established);
            phase=Phase.IMAGE;
            var tools=payload.getJSONArray("tools");
            // Upstream local compaction emits a text-only summary request.
            // Keep the original menu pinned and grant no calls in this exchange.
            boolean compact=established&&tools.length()==0&&Boolean.FALSE.equals(payload.opt("parallel_tool_calls"));
            admitted.verify(payload.getJSONArray("input"),compact);
            phase=Phase.MENU;
            Set<String> allowed=compact?Set.of():names;
            var expected=new HashSet<>(allowed);
            for(int i=0;i<tools.length();i++){
                var tool=tools.getJSONObject(i);
                check("function".equals(tool.getString("type"))&&expected.remove(tool.getString("name")));
            }
            check(expected.isEmpty()&&!closed&&menu.equals(host.actions().definitions()));
            synchronized(permitted){check(permitted.isEmpty());}
            if(host.update()!=null)throw new CodexStdio.Changed();
            // Buffer until the provider verifies the terminal event and end of stream.
            // Never dispatch a tool from speculative arguments on an interrupted stream.
            var frames=new ArrayList<String>();
            phase=Phase.POST;
            host.post(body,frames::add);
            phase=Phase.CHECK;
            check(!closed&&!frames.isEmpty());
            if(host.update()!=null)throw new CodexStdio.Changed();
            var last=ApiReply.strict(frames.get(frames.size()-1));
            check("response.completed".equals(last.getString("type")));
            allow(last.getJSONObject("response"),allowed);
            phase=Phase.SEND;
            established=true;
            for(String frame:frames)check(!closed&&!frame.isBlank()&&!frame.contains("\n")&&!frame.contains("\r"));
            return frames;
        }
    }

    @Override public synchronized void close(){
        if(closed)return;
        closed=true;
        additions.shutdownNow();
        if(session!=null)session.close();
        ready.cancel(false);
        if(transport!=null)transport.interrupt();
        if(bound)try{context.unbindService(this);}catch(IllegalArgumentException ignored){}
        for(var p:pipes)try{p.close();}catch(IOException ignored){}
    }
}
