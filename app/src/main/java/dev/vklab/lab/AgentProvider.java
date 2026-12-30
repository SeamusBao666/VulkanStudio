package dev.vklab.lab;

import java.io.IOException;
import java.util.function.Consumer;

/** Model port for the built-in driver. Each account owns its own wire protocol. */
interface AgentProvider extends ModelProvider {
    interface Admission { void before(long characters,boolean image)throws IOException; }
    /** Recheck at the POST and Studio action boundaries, including resumed approvals. */
    boolean sessionActive();
    AgentDriver.Model agentSpec(Selection choice,boolean image)throws Exception;
    void stream(Selection choice,String body,Consumer<String> event,Admission admission)throws Exception;
    /** Codex's stateless Responses transport. Never translate to another vendor or API. */
    default void streamCodex(Selection choice,String body,Consumer<String> event,Admission admission)throws Exception{
        throw new Failure("该连接不支持 Codex Responses",Reason.OTHER);
    }
}
