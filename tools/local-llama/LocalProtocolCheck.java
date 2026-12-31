import dev.vklab.lab.AgentDriver;
import java.util.*;
import java.util.function.Consumer;

/** Host protocol check only. Fixture responses never count as model quality or Android evidence. */
public final class LocalProtocolCheck implements AgentDriver.Host,AgentDriver.Actions {
    static final AgentDriver.Model M=new AgentDriver.Model("LOCAL","Qwen3.5-4B-Q4_K_M","",4096,768,false);
    int turn,calls;
    List<String> status=new ArrayList<>();
    public List<AgentDriver.Definition> definitions(){
        return List.of(new AgentDriver.Definition("read","read source",
                "{\"type\":\"object\",\"properties\":{\"path\":{\"type\":\"string\"}},\"required\":[\"path\"]}",1));
    }
    public AgentDriver.Result call(String name,String args){
        require(name.equals("read")&&args.contains("main.cpp"));
        calls++;
        return new AgentDriver.Result("{\"source\":\"int main(){return 73;}\"}",false);
    }
    public AgentDriver.Actions actions(){return this;}
    public void text(String text){}
    public AgentDriver.Turn update(){return null;}
    public void tool(String id,String name,AgentDriver.Phase phase){
        require(id.equals("call-73")&&name.equals("read"));
        status.add(phase.name());
    }
    static void require(boolean ok){if(!ok)throw new AssertionError();}
    public void post(String body,Consumer<String> sink){
        require(++turn<=2);
        require(body.contains("\"tools\"")&&body.contains("\"read\""));
        if(turn==2)require(body.contains("call-73")&&body.contains("return 73;"));
        boolean action=turn==1;
        String delta=action?
            "{\"role\":\"assistant\",\"tool_calls\":[{\"index\":0,\"id\":\"call-73\",\"type\":\"function\",\"function\":{\"name\":\"read\",\"arguments\":\"{\\\"path\\\":\\\"main.cpp\\\"}\"}}]}":
            "{\"role\":\"assistant\",\"content\":\"verified-73\"}";
        String chunk="{\"id\":\"reply-"+turn+"\",\"model\":\""+M.id()+"\",\"object\":\"chat.completion.chunk\",\"created\":1,\"choices\":[{\"index\":0,\"delta\":"+delta+",\"finish_reason\":\""+(action?"tool_calls":"stop")+"\"}],\"usage\":{\"prompt_tokens\":73,\"completion_tokens\":17,\"total_tokens\":90}}";
        sink.accept(chunk);
        sink.accept("[DONE]");
    }
    public static void main(String[] args)throws Exception{
        require(AgentDriver.Engine.ADK.supports("LOCAL")&&!AgentDriver.Engine.CODEX.supports("LOCAL"));
        require(!AgentDriver.Engine.KOOG.supports("LOCAL"));
        // Same codec as Android Chat. It must not make tools available.
        try(var codec=AgentDriver.open()){
            var chat=new AgentDriver.Transport(){
                public void post(String body,Consumer<String> sink){
                    require(body.contains("7 * 13")&&!body.contains("\"tools\""));
                    sink.accept("{\"id\":\"chat-1\",\"model\":\""+M.id()+"\",\"object\":\"chat.completion.chunk\",\"created\":1,\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"{\\\"action\\\":\\\"answer\\\",\\\"message\\\":\\\"91\\\"}\"},\"finish_reason\":\"stop\"}]}");
                    sink.accept("[DONE]");
                }
                public void text(String delta){}
            };
            require(codec.chat(chat,M,"JSON","7 * 13",List.of()).equals("{\"action\":\"answer\",\"message\":\"91\"}"));
        }
        System.out.println("PASS synthetic LOCAL Chat: no tools, JSON preserved");
        var sample=new LocalProtocolCheck();
        try(var driver=AgentDriver.open(AgentDriver.Engine.ADK)){
            require(driver.run(sample,M,"Read tools.","Check the return code.",List.of()).equals("verified-73"));
        }
        require(sample.turn==2&&sample.calls==1&&sample.status.equals(List.of("STARTED","COMPLETED")));
        System.out.println("PASS synthetic ADK LOCAL: two requests, one read, matching call-73, completion");
    }
}
