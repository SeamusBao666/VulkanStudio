package dev.vklab.lab;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;
import static java.util.concurrent.TimeUnit.SECONDS;

/** Run the published ADK with a synthetic Responses transport. No Android or HTTP access. */
public final class AdkChecks implements AgentDriver.Host, AgentDriver.Actions {
    private static final AgentDriver.Model MODEL=new AgentDriver.Model("CHATGPT","test","",128,32,false);
    private static final String SCHEMA="""
        {"type":"object","properties":{"offset":{"type":"integer"}},"required":["offset"]}
        """;
    private static final int PAGES=505;
    private final CountDownLatch reads=new CountDownLatch(2),entered=new CountDownLatch(1);
    private final List<Integer> order=new CopyOnWriteArrayList<>();
    private enum Case { PAGES,STOP,FAILURE }
    private final Case scenario;
    private int rounds,summaries,failures;

    AdkChecks(Case scenario){this.scenario=scenario;}
    private static void check(boolean ok){if(!ok)throw new AssertionError();}
    @Override public AgentDriver.Actions actions(){return this;}
    @Override public List<AgentDriver.Definition> definitions(){
        return List.of(new AgentDriver.Definition("read","Read",SCHEMA,2),
            new AgentDriver.Definition("edit","Edit",SCHEMA,1));
    }
    @Override public AgentDriver.Result call(String name,String args)throws IOException{
        int offset=new JSONObject(args).getInt("offset");
        order.add(offset);
        try{
            if(scenario!=Case.PAGES){
                check(name.equals("read"));
                if(scenario==Case.FAILURE)throw new IOException("Unavailable");
                entered.countDown();
                new CountDownLatch(1).await(10,SECONDS);
                throw new AssertionError("Cancellation did not interrupt the read");
            }
            if(offset<2){
                reads.countDown();
                check(reads.await(5,SECONDS));
            }else{
                check(name.equals(offset==2?"edit":"read")&&order.size()==offset+1);
            }
        }catch(InterruptedException stopped){throw new IOException(stopped);}
        return new AgentDriver.Result("page "+offset,false);
    }
    @Override public void tool(String id,String name,AgentDriver.Phase phase){
        check(id.startsWith("adk-id-"));
        if(phase==AgentDriver.Phase.FAILED)failures++;
    }
    @Override public AgentDriver.Turn update(){return null;}
    @Override public void text(String delta){throw new AssertionError("Internal summary leaked");}

    private static JSONObject call(int page,String tool){
        return obj("type","function_call","namespace","studio","call_id","adk-id-"+page,
            "name",tool,"arguments",obj("offset",page).toString());
    }
    private static JSONObject textItem(String text){
        return obj("type","message","role","assistant","content",
            new JSONArray().put(obj("type","output_text","text",text)));
    }
    @Override public void post(String json,Consumer<String> event){
        var body=new JSONObject(json);
        var input=body.getJSONArray("input");
        var output=new JSONArray();
        if(!body.has("tools")){
            check(scenario==Case.PAGES&&input.toString().contains("conversation history"));
            check(!input.toString().contains("opaque-"));
            output.put(textItem("memory-"+(++summaries)));
        }else{
            var pending=new HashSet<String>();
            for(int i=0;i<input.length();i++){
                var item=input.getJSONObject(i);
                switch(item.getString("type")){
                    case "function_call" -> check(pending.add(item.getString("call_id")));
                    case "function_call_output" -> check(pending.remove(item.getString("call_id")));
                }
            }
            check(pending.isEmpty());
            if(summaries>0)check(input.toString().contains("memory-"+summaries));
            if(rounds>0){
                check(input.toString().contains("opaque-"+rounds));
                check(input.toString().contains("page "+(order.size()-1)));
            }
            if(order.size()==PAGES)output.put(textItem("done"));
            else{
                check(order.size()<PAGES&&(scenario==Case.PAGES||rounds==0));
                rounds++;
                output.put(obj("type","reasoning","id","rs-"+rounds,"encrypted_content","opaque-"+rounds));
                if(scenario!=Case.PAGES)output.put(call(0,"read")).put(call(1,"edit"));
                else if(rounds==1)output.put(call(0,"read")).put(call(1,"read"));
                else if(rounds==2)output.put(call(2,"edit")).put(call(3,"read"));
                else output.put(call(order.size(),"read"));
            }
        }
        event.accept(obj("status","completed","output",output,"usage",obj("input_tokens",100,
            "output_tokens",2,"total_tokens",102)).toString());
    }

    private void verify()throws Exception{
        try(var driver=AgentDriver.open(AgentDriver.Engine.ADK)){
            check(driver.engine()==AgentDriver.Engine.ADK);
            check("done".equals(driver.run(this,MODEL,"Test","Page through the draft.",List.of())));
            check(order.size()==PAGES&&rounds>500&&summaries>1&&failures==0);
            System.out.println("PASS ADK "+rounds+" tool rounds, "+summaries+" upstream summaries, concurrent reads, ordered edit/read");
        }
    }
    private void stop()throws Exception{
        var io=Executors.newSingleThreadExecutor();
        try(var driver=AgentDriver.open(AgentDriver.Engine.ADK)){
            var run=io.submit(()->driver.run(this,MODEL,"Test","Stop before editing.",List.of()));
            check(entered.await(5,SECONDS));
            driver.close();
            try{run.get(5,SECONDS);throw new AssertionError("Expected cancellation");}
            catch(ExecutionException stopped){
                check(stopped.getCause() instanceof CancellationException||stopped.getCause() instanceof IOException);
            }
            check(rounds==1&&order.equals(List.of(0))&&failures==0);
            System.out.println("PASS ADK cancellation blocked queued edit");
        }finally{io.shutdownNow();}
    }
    private void failure()throws Exception{
        try(var driver=AgentDriver.open(AgentDriver.Engine.ADK)){
            try{
                driver.run(this,MODEL,"Test","Fail before editing.",List.of());
                throw new AssertionError("Expected failure");
            }catch(IOException expected){check(failures==1&&order.equals(List.of(0))&&rounds==1);}
            System.out.println("PASS ADK tool exception stopped queued edit and reported one failure");
        }
    }
    public static void main(String[] args)throws Exception{
        new AdkChecks(Case.PAGES).verify();
        new AdkChecks(Case.STOP).stop();
        new AdkChecks(Case.FAILURE).failure();
    }
}
