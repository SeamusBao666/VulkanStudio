package dev.vklab.lab;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;
import static dev.vklab.lab.AgentDriver.*;
import static dev.vklab.lab.DriverChecks.*;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.WireChecks.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Synthetic operations over three SDK steps, then a final Messages request.
 * No compiler, viewport, Android lifecycle, credentials or live network in this fixture.
 * Set DSH_TEST_DELAY_SECONDS=26 to replay a longer pause before the final text.
 */
final class MultiChecks implements ModelProvider.Observer {
    static final List<String> MODES=List.of("multi","multi-raw","multi-query-deny","multi-delay",
        "multi-eof","multi-tail","multi-wrong","multi-403","multi-cancel");
    private static final String IMAGE="data:image/png;base64,VkZfTUVESUE=";
    private static final String MEDIA="Error: This DSH session supports text only. The requested media could not be sent.";
    private static final String ANSWER="VF_FINAL_TEST";
    private final List<String> ops;
    private final boolean query;
    private final String mode;
    private final DshDriver driver;
    private final Set<String> started=ConcurrentHashMap.newKeySet(),finished=ConcurrentHashMap.newKeySet();
    private final Set<String> invoked=ConcurrentHashMap.newKeySet();
    private final long[] posted=new long[4];
    private volatile long lastTool,paused,resumed,validated,shown,returned;
    private volatile int usage,bytes;
    private volatile ModelProvider.Stage stage;
    private final CountDownLatch cancelled=new CountDownLatch(1);

    MultiChecks(String mode,DshDriver driver){
        this.mode=mode;
        query=mode.equals("multi-query-deny");
        ops=query?List.of("state","execution_status","log"):List.of("run","execution_status","log","frame");
        this.driver=driver;
        driver.observer=this;
    }
    static int delaySeconds(String mode){
        if(!mode.equals("multi-delay"))return 0;
        int sec=Integer.parseInt(System.getenv().getOrDefault("DSH_TEST_DELAY_SECONDS","1"));
        require(sec>0&&sec<=30);
        return sec;
    }
    String expected(){
        return switch(mode){
            case "multi-403","multi-cancel","multi-tail","multi-wrong" -> "";
            default -> ANSWER;
        };
    }
    public void stage(ModelProvider.Stage next){stage=next;driver.network(next);}
    public void received(int n){bytes+=n;driver.received(n);}
    public void usage(long input,long cache,long output){
        require(input==19&&cache==7&&output==3);
        usage++;
        require(driver.verified()==usage);
        if(usage==4)validated=System.nanoTime();
    }
    void text(){require(shown==0&&validated>0);shown=System.nanoTime();}
    private static String operation(String name,String json)throws IOException{
        try{return DriverChecks.MENU.bind(name,json,null,false,false).getString("action");}
        catch(Exception e){throw new IOException(e);}
    }
    Workspace.Prepared prepare(Draft base,String name,String json)throws IOException{
        String op=operation(name,json);
        require(ops.contains(op));
        return (actions,draft,n,a)->{
            require(draft.equals(base)&&name.equals(n)&&json.equals(a));
            if(query&&op.equals("execution_status"))return new Result("VF_REFUSED",true);
            return actions.call(n,a);
        };
    }
    Result call(String name,String json)throws IOException{
        String op=operation(name,json);
        require(invoked.add(op));
        return switch(op){
            case "state" -> new Result("VF_STATE",false);
            case "run" -> new Result(obj("result",obj("exitCode",0),"run","VF_RUN","imageAttached",false,
                "imageUnavailable","VF_LOCAL_PREVIEW").toString(),false);
            case "execution_status" -> new Result("{\"id\":\"VF_RUN\",\"stage\":\"VF_COMPLETE\"}",false);
            case "log" -> new Result("VF_BUILD_LOG",false);
            // Studio's text-only preview path returns metadata. Also test the driver's
            // independent fallback if a host mistakenly supplies binary media.
            case "frame" -> mode.equals("multi-raw")?new Result("VF_RAW_FRAME",List.of(IMAGE),false):
                new Result(obj("source","VF_VIEWPORT","run","VF_RUN","imageAttached",false,
                    "imageUnavailable","VF_LOCAL_PREVIEW").toString(),false);
            default -> throw new AssertionError(op);
        };
    }
    void tool(String id,String name,Phase phase){
        int index=Integer.parseInt(id.substring(4))-1;
        String op=ops.get(index);
        require(name.equals(DriverChecks.MENU.route(op)));
        if(phase==Phase.STARTED){
            ReceiptChecks.inTool(driver);
            require(started.add(id));
        }
        else{
            require(started.contains(id)&&finished.add(id));
            boolean failed=query&&op.equals("execution_status")||mode.equals("multi-raw")&&op.equals("frame");
            require(phase==(failed?Phase.FAILED:Phase.COMPLETED));
            lastTool=System.nanoTime();
        }
    }
    private String action(int index,int id){
        String op=ops.get(id-1),route=DriverChecks.MENU.route(op);
        return use(index,id,route,op.equals(route)?obj():obj("op",op));
    }
    String response(int request,JSONObject body){
        posted[request-1]=System.nanoTime();
        bytes=0;
        require(usage==request-1&&"high".equals(body.getJSONObject("output_config").get("effort")));
        String json=body.getJSONArray("messages").toString();
        require(!json.contains("VF_RAW_FRAME")&&!json.contains(IMAGE)&&!json.contains("base64"));
        if(request>=2)require(json.contains(query?"VF_STATE":"VF_RUN"));
        if(request>=3)require(json.contains(query?"Error: VF_REFUSED":"VF_COMPLETE"));
        if(request==4){
            require(json.contains("VF_BUILD_LOG"));
            if(!query)require(json.contains(mode.equals("multi-raw")?MEDIA:"VF_VIEWPORT"));
        }
        String selected=request==4&&mode.equals("multi-wrong")?MODEL:FLASH;
        String prefix=start("msg"+request).replace(MODEL,selected)+THINK;
        return prefix+switch(request){
            case 1 -> action(1,1)+end("tool_use");
            case 2 -> action(1,2)+(query?"":action(2,3))+end("tool_use");
            case 3 -> action(1,ops.size())+end("tool_use");
            case 4 -> event("ping",obj())+block(1,WireChecks.text(""),obj("type","text_delta","text",ANSWER))+end("end_turn");
            default -> throw new AssertionError(request);
        };
    }
    void finalStream(ProviderChecks.Mock peer){
        if(mode.equals("multi-403")){peer.status=403;return;}
        // Split the stop marker across reads. A complete marker is a progress hint only.
        // Delay EOF or append an invalid frame that must still reject the answer.
        boolean tail=mode.equals("multi-tail"),stop=tail||mode.equals("multi-eof"),cancel=mode.equals("multi-cancel");
        if(!stop&&!cancel&&!mode.equals("multi-delay"))return;
        String body=new String(peer.response,UTF_8);
        if(stop)body=body.replace("\n","\r\n");
        require(body.length()==body.getBytes(UTF_8).length); // synthetic SSE is ASCII
        int marker=stop?body.indexOf("event: message_stop")+"event: message_".length():-1;
        int split=stop?body.length():body.indexOf("event: content_block_start",body.indexOf("event: ping"));
        if(tail)body+=event("message_stop",obj());
        peer.stream=new ByteArrayInputStream(body.getBytes(UTF_8)){
            public synchronized int read(byte[] b,int off,int len){
                if(pos<marker)return super.read(b,off,Math.min(len,marker-pos));
                if(pos==marker)require(stage==ModelProvider.Stage.HEADERS);
                if(pos<split)return super.read(b,off,Math.min(len,split-pos));
                if(paused==0){
                    paused=System.nanoTime();
                    require(usage==3&&shown==0&&finished.size()==ops.size());
                    require(stage==(stop?ModelProvider.Stage.CHECKING:ModelProvider.Stage.HEADERS));
                    var label=driver.stage(stage);
                    require(bytes==split&&label.contains(bytes+" B")&&label.contains("结束标记")==stop);
                    checkFile(label);
                    if(cancel){
                        // Close from another thread while the host is still reading the final SSE.
                        CompletableFuture.runAsync(()->{
                            try{driver.close();}finally{cancelled.countDown();}
                        });
                    }
                    try{Thread.sleep(cancel?3000:stop?400:delaySeconds(mode)*1000L);}
                    catch(InterruptedException interrupted){Thread.currentThread().interrupt();require(cancel);}
                    resumed=System.nanoTime();
                    require(usage==3&&shown==0);
                }
                return super.read(b,off,len);
            }
        };
    }
    void exercise(DriverChecks host,Model model,String guide,String task)throws Exception{
        try{
            String answer=driver.run(host,model,guide,task,List.of());
            returned=System.nanoTime();
            require(answer.equals(ANSWER)&&!expected().isEmpty()&&!driver.revoked());
            require(usage==4&&shown>=validated&&validated>=posted[3]&&validated>=resumed);
        }catch(ModelProvider.Failure failure){
            returned=System.nanoTime();
            if(!expected().isEmpty())throw failure;
            require(driver.revoked()&&shown==0&&usage==3&&!failure.getMessage().contains(task));
            switch(mode){
                case "multi-403" -> require(failure.getMessage().contains("403"));
                case "multi-cancel" -> require(paused>0&&cancelled.await(2,TimeUnit.SECONDS));
                case "multi-tail" -> require(resumed>paused&&failure.getMessage().equals("DSH 响应分片缺失、乱序或格式错误，已停止。"));
                case "multi-wrong" -> require(failure.getMessage().contains("型号"));
                default -> throw failure;
            }
        }
        require(started.equals(finished)&&finished.size()==ops.size()&&lastTool>0&&posted[3]>=lastTool);
        require(invoked.equals(query?Set.of("state","log"):new HashSet<>(ops)));
        require(driver.verified()==usage);
        ReceiptChecks.counts(driver,ops.size(),posted.length);
        if(mode.equals("multi-delay")||mode.equals("multi-eof"))require(paused>0&&resumed>paused);
    }
    void checkFile(String data){
        for(String marker:List.of("VF_RUN","VF_STATE","VF_VIEWPORT","VF_LOCAL_PREVIEW","VF_COMPLETE","VF_BUILD_LOG","VF_RAW_FRAME","VF_REFUSED",IMAGE,ANSWER))
            require(!data.contains(marker));
    }
    String stats(long start){
        return "tools="+finished.size()+" verified="+usage+" postsMs="+Arrays.toString(Arrays.stream(posted)
            .map(time->(time-start)/1_000_000).toArray())+" lastToolToPostMs="+(posted[3]-lastTool)/1_000_000+
            " pauseMs="+(resumed==0?0:(resumed-paused)/1_000_000)+" finalPostToReturnMs="+(returned-posted[3])/1_000_000+
            (shown==0?" noText":" validatedToTextMs="+(shown-validated)/1_000_000);
    }
}
