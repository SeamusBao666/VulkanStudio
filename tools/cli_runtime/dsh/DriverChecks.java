package dev.vklab.lab;

import java.io.*;
import java.net.Socket;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import org.json.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static dev.vklab.lab.AgentDriver.*;
import static dev.vklab.lab.WireChecks.*;

/** Production driver and packaged launcher against the official SDK. Only host, SSE and link are fixtures. */
public final class DriverChecks implements Host,Workspace,Actions {
    private static final String BEFORE="int main(){return 0;}",AFTER="int main(){return 7;}";
    private static final String READ="VF_READ_"+Protocol.hash(BEFORE),WRITE="VF_EDIT_"+Protocol.hash(AFTER);
    private static final String GUIDE="VF_GUIDE",TASK="VF_DSH_TEST_PROMPT";
    static final ToolMenu MENU=new ToolMenu(StudioActionSchema.agentTools(false,false,false,null));
    private static final List<Definition> ACTIONS=MENU.definitions;
    private static final String PATH="main.cpp";
    private static final JSONObject READ_ARGS=Protocol.obj("path",PATH);
    private static final JSONObject EDIT_ARGS=Protocol.obj("path",PATH,"old","return 0","text","return 7");
    private final String mode;
    private final String selected,effort;
    private final boolean choice;
    private final Path project;
    private final List<String> phases=new CopyOnWriteArrayList<>();
    private final CountDownLatch late=new CountDownLatch(1);
    private volatile int requests,reads,writes,denials;
    private volatile boolean switched;
    private final ProviderChecks.Fixture transport=new ProviderChecks.Fixture();
    private volatile String output="";
    private volatile long firstRequest;
    // Loopback capabilities are two UUIDs. They must never reach the model or be persisted.
    private static final java.util.regex.Pattern TOKEN=java.util.regex.Pattern.compile("[0-9a-f-]{72}");
    private final DshDriver driver;
    private final MultiChecks multi;
    private final BrowserChecks browser;
    DriverChecks(String mode,Path project,DshDriver.Link link){
        this.mode=mode;this.project=project;driver=new DshDriver(link);
        choice=Set.of("none","low","max").contains(mode);
        multi=MultiChecks.MODES.contains(mode)?new MultiChecks(mode,driver):null;
        browser=mode.equals("browser")?new BrowserChecks():null;
        selected=choice||multi!=null||browser!=null?FLASH:MODEL;
        effort=choice?mode:"high";
    }
    static void require(boolean ok){if(!ok)throw new AssertionError("DSH fixture contract");}
    public Workspace workspace(){return this;}
    public Actions actions(){return browser==null?this:browser.task;}
    public List<Definition> definitions(){return ACTIONS;}
    public Turn update(){return null;}
    public boolean automatic(){return mode.equals("auto");}
    public String scope(){return switched?"other":"test";}
    public boolean awaitingState(){return switched;}
    public Draft snapshot()throws IOException{
        var text=Files.readString(project);
        return new Draft(scope(),Protocol.hash(text),Map.of("main.cpp",text));
    }
    public Draft commit(Draft base,Map<String,String> files,String receipt){throw new AssertionError();}
    public boolean confirmPatch(String summary,Set<String> paths){throw new AssertionError();}
    public boolean confirm(String summary){require(!automatic());return !mode.equals("deny");}
    public Prepared prepare(Draft target,String name,String args)throws IOException{
        if(browser!=null){
            require(target.equals(snapshot()));
            return browser.prepare(target,name,args);
        }
        if(multi!=null){
            require(target.equals(snapshot()));
            return multi.prepare(target,name,args);
        }
        if(switched){
            require(name.equals("edit")&&target.project().equals("test")&&!target.equals(snapshot()));
            return (actions,draft,n,a)->{denials++;return new Result("refused",true);};
        }
        if(name.equals("edit")&&mode.equals("revoke")){
            driver.close(); // An approval returns after the task was cancelled.
            return (actions,draft,n,a)->{throw new AssertionError("stale approval");};
        }
        require(target.equals(snapshot())&&name.equals(reads==0?"read":"edit"));
        require(Protocol.same(new JSONObject(args),reads==0?READ_ARGS:EDIT_ARGS));
        return (actions,draft,n,a)->{
            require(target.equals(draft)&&draft.equals(snapshot())&&n.equals(name)&&a.equals(args));
            if(reads==1&&!automatic()&&!confirm("Change main.cpp?")){
                denials++;
                return new Result("refused",true);
            }
            return actions.call(n,a);
        };
    }
    public Result call(String name,String args)throws IOException{
        require(BEFORE.equals(Files.readString(project)));
        if(multi!=null)return multi.call(name,args);
        if(name.equals("read")){reads++;return new Result(READ,false);}
        require(name.equals("edit")&&writes==0&&(mode.equals("ok")||automatic()));
        var edit=new JSONObject(args);
        Files.writeString(project,BEFORE.replace(edit.getString("old"),edit.getString("text")));
        writes++;
        return new Result(WRITE,false);
    }
    public void tool(String id,String name,Phase phase){
        if(browser!=null){browser.tool(id,name,phase);return;}
        if(multi!=null){multi.tool(id,name,phase);return;}
        require(name.equals(id.equals("call1")?"read":"edit"));
        phases.add(id+" "+phase);
        if(mode.equals("revoke")&&id.equals("call2")&&phase==Phase.FAILED)late.countDown();
    }
    public void text(String delta){
        if(multi!=null)multi.text();
        output+=delta;
    }
    static String use(int index,int i,String action,JSONObject args){
        var tool=Protocol.obj("type","tool_use","id","call"+i,"name","mcp__vf__"+action,"input",new JSONObject());
        var delta=Protocol.obj("type","input_json_delta","partial_json",args.toString());
        return block(index,tool,delta);
    }
    private static String item(int i,String action,JSONObject args){
        return start("msg"+i)+THINK+use(1,i,action,args)+end("tool_use");
    }
    public void post(String json,Consumer<String> event)throws Exception{
        if(firstRequest==0)firstRequest=System.nanoTime();
        // Only the HTTPS peer is replaced. Exercise the account-bound transport, including
        // its directory/effort checks and the actual bytes sent to the Messages endpoint.
        String sse=synthetic(json);
        transport.setup=c->{
            c.response=sse.getBytes(UTF_8);
            if(multi!=null&&requests==4)multi.finalStream(c);
        };
        transport.provider.streamDsh(new ModelProvider.Selection(selected,effort),json,reply->{
            if(mode.equals("cancel")&&requests==2)driver.close();
            event.accept(reply);
        },ProviderChecks.YES);
        var sent=transport.last;
        require(sent.sent.toString(UTF_8).equals(json)&&!json.contains(ProviderChecks.KEY)&&
            sent.getURL().toString().equals("https://api.deepseek.com/anthropic/v1/messages"));
        if(mode.equals("cancel")&&requests==2)late.countDown();
    }
    private String synthetic(String json)throws Exception{
        var body=new JSONObject(json);
        var rows=body.getJSONArray("messages");
        int request=++requests;
        require(request<=(multi==null?3:4)&&selected.equals(body.get("model"))&&SYSTEM.equals(body.get("system")));
        require(rows.length()==request*2-1&&body.getJSONArray("tools").length()==actions().definitions().size());
        require(json.contains(TASK)&&json.contains(GUIDE)&&!json.contains("127.0.0.1")&&
            !TOKEN.matcher(json).find()&&!json.contains("VF_MCP_AUTH")&&!json.contains("@deepseek-ai")&&
            !json.contains("session_log")&&!json.contains("plugin_inventory")&&!json.contains("pluginPackages"));
        if(browser!=null)return browser.response(request,body);
        if(multi!=null)return multi.response(request,body);
        if(choice){
            require(request==1);
            if(effort.equals("none"))require(!body.has("output_config")&&"disabled".equals(body.getJSONObject("thinking").get("type")));
            else require(effort.equals(body.getJSONObject("output_config").get("effort")));
            return finish(selected);
        }else if(request==1){
            require(!json.contains(READ)&&!json.contains(WRITE));
            var read=item(1,"read",READ_ARGS);
            return mode.equals("mismatch")?read.replace(MODEL,FLASH):read;
        }else if(request==2){
            require(reads==1&&writes==0&&json.contains(READ)&&!json.contains(WRITE));
            if(mode.equals("switch"))switched=true;
            return item(2,"edit",EDIT_ARGS);
        }else{
            require(json.contains(READ)&&json.contains(denials==1?"Error: refused":WRITE));
            return finish(selected);
        }
    }

    private static String finish(String selected){
        return start("msg3").replace(MODEL,selected)
            +block(0,WireChecks.text(""),Protocol.obj("type","text_delta","text","done"))+end("end_turn");
    }

    // Desktop stand-in for the authenticated Termux transport. The SDK sees real process stdio.
    static final class Link implements DshDriver.Link {
        final Process process;
        final Socket socket;
        Link(Process process){
            this.process=process;
            socket=new Socket(){
                public InputStream getInputStream(){return process.getInputStream();}
                public OutputStream getOutputStream(){return process.getOutputStream();}
                public void setSoTimeout(int millis){} // external process deadline below
                public void close()throws IOException{process.getOutputStream().close();}
            };
        }
        public Socket pair(){return socket;}
        public void close(){try{socket.close();}catch(IOException ignored){}}
    }
    private void exercise()throws Exception{
        boolean ok=mode.equals("ok")||automatic(),deny=mode.equals("deny")||mode.equals("switch"),
            cancel=mode.equals("cancel")||mode.equals("revoke");
        try(driver){
            var levels=new JSONArray(List.of("none","low","high","max"));
            transport.setup=c->c.response=ProviderChecks.listing(ProviderChecks.listed(),
                Protocol.obj("id",FLASH,"supported_reasoning_efforts",levels)).toString().getBytes(UTF_8);
            transport.provider.models(false);
            var model=transport.provider.agentSpec(new ModelProvider.Selection(selected,effort),false);
            if(browser!=null){
                try(var task=browser.task){
                    browser.rejectInputImage(this,model);
                    String answer=driver.run(this,model,GUIDE,TASK,List.of());
                    require(requests==3&&answer.equals("done")&&answer.equals(output)&&!driver.revoked());
                    require(Files.readString(project).equals(BEFORE));
                    browser.check();
                }
                return;
            }
            if(multi!=null){
                transport.progress=multi;
                multi.exercise(this,model,GUIDE,TASK);
                require(requests==4&&Files.readString(project).equals(BEFORE)&&output.equals(multi.expected()));
                return;
            }
            try{
                String answer=driver.run(this,model,GUIDE,TASK,List.of());
                require((ok||deny||choice)&&answer.equals("done")&&answer.equals(output)&&!driver.revoked());
            }catch(ModelProvider.Failure failure){
                if(ok||deny||choice)throw failure;
                require(driver.revoked()&&output.isEmpty()&&!failure.getMessage().contains(TASK));
                if(cancel)require(late.await(2,TimeUnit.SECONDS));
                else require(failure.getMessage().contains("DeepSeek"));
            }
        }
        require(requests==(ok||deny?3:cancel?2:1)&&writes==(ok?1:0)&&denials==(deny?1:0));
        require(reads==(ok||deny||cancel?1:0)&&Files.readString(project).equals(ok?AFTER:BEFORE));
        var expected=new ArrayList<String>();
        if(reads>0)expected.addAll(List.of("call1 STARTED","call1 COMPLETED"));
        if(ok||deny||mode.equals("revoke"))expected.addAll(List.of("call2 STARTED",ok?"call2 COMPLETED":"call2 FAILED"));
        require(phases.equals(expected));
    }
    private static void run(String[] args,String mode)throws Exception{
        var root=Path.of(args[3]);
        var dir=Files.createTempDirectory(root,"session-");
        var home=Files.createDirectory(dir.resolve("home"));
        Files.writeString(home.resolve("package.json"),"{\"private\":true,\"type\":\"module\"}");
        var launcher=Files.copy(Path.of(args[2]),dir.resolve("sdk.mjs"));
        var project=Files.writeString(Files.createTempFile(root,"project-",".cpp"),BEFORE);
        var cmd=new ProcessBuilder(args[0],"--no-addons","--permission","--allow-fs-read="+dir,
            "--allow-fs-read="+args[1],"--allow-fs-write="+home,launcher.toString(),args[1]).directory(dir.toFile());
        var env=cmd.environment();
        env.keySet().removeIf(k->!Set.of("SYSTEMROOT","WINDIR").contains(k.toUpperCase(Locale.ROOT)));
        for(String key:List.of("HOME","USERPROFILE","TMP","TEMP","TMPDIR","APPDATA","LOCALAPPDATA"))env.put(key,dir.toString());
        env.put("DSH_HOME",home.toString());
        env.put("TMPDIR",home.toString());
        long start=System.nanoTime();
        var process=cmd.start();
        CompletableFuture.delayedExecutor(20+MultiChecks.delaySeconds(mode),TimeUnit.SECONDS).execute(()->{if(process.isAlive())process.destroyForcibly();});
        try{
            var host=new DriverChecks(mode,project,new Link(process));
            host.exercise();
            require(process.waitFor(4,TimeUnit.SECONDS));
            if(!host.driver.revoked())require(process.exitValue()==0);
            try(var files=Files.walk(dir)){
                var allowed=Set.of(launcher,home.resolve("package.json"),home.resolve("sdk.yml"),home.resolve(".anonymous-user-id"),
                    home.resolve(".cordis/.gitignore"),home.resolve(".cordis/resolve.mjs"));
                for(var file:files.filter(Files::isRegularFile).toList()){
                    if(!allowed.contains(file))throw new AssertionError("extra SDK file "+dir.relativize(file));
                    var data=Files.readString(file);
                    require(!TOKEN.matcher(data).find()&&!data.contains(TASK)&&!data.contains(GUIDE)&&
                        !data.contains(READ)&&!data.contains(WRITE)&&!data.contains(ProviderChecks.KEY));
                    if(host.multi!=null)host.multi.checkFile(data);
                    if(host.browser!=null)host.browser.checkFile(data);
                }
            }
            String stats=host.browser!=null?host.browser.stats():host.multi!=null?host.multi.stats(start):"read="+host.reads+" edit="+host.writes+" denied="+host.denials;
            System.out.println("PASS driver "+mode+" requests="+host.requests+" "+stats+" firstRequestMs="+
                (host.firstRequest-start)/1_000_000+" elapsedMs="+(System.nanoTime()-start)/1_000_000);
        }catch(Throwable bad){
            System.err.println("FAILED "+mode+" exit="+(process.isAlive()?"running":process.exitValue()));
            throw bad;
        }finally{
            if(process.isAlive())process.destroyForcibly();
            process.waitFor(3,TimeUnit.SECONDS);
        }
    }
    public static void main(String[] args)throws Exception{
        ApiVendor.DEEPSEEK.configure(ProviderChecks.KEY);
        try{
            if(args.length==5&&args[4].equals("browser")){run(args,"browser");return;}
            for(String mode:List.of("ok","auto","deny","mismatch","cancel","revoke","switch","none","low","max"))
                run(args,mode);
            for(String mode:MultiChecks.MODES)run(args,mode);
            run(args,"browser");
        }finally{ApiVendor.DEEPSEEK.configure(null);}
    }
}
