package dev.vklab.lab;

import java.io.IOException;
import java.util.List;
import java.util.function.Consumer;

/**
 * One built-in Agent run. The driver receives the selected model and task-scoped
 * Studio actions, never an Activity, account secret, approval switch or filesystem handle.
 * Host operations may suspend at a foreground or user-input boundary.
 */
public interface AgentDriver extends AutoCloseable {
    enum Engine {
        CODEX("Codex"), ADK("ADK"), DSH("DeepSeek Harness"), ANTIGRAVITY("Antigravity");
        // The official ACP runtime owns its account. Never bind it to an editor API credential.
        public static List<Engine> editorAccounts(){return List.of(CODEX,ADK);}
        public final String title;
        Engine(String title){this.title=title;}

        public boolean supports(String provider){
            return switch(this){
                case DSH -> "DEEPSEEK".equals(provider)||"OPENAI".equals(provider)||"CLAUDE".equals(provider)
                    ||"GEMINI".equals(provider)||"GLM".equals(provider);
                case ANTIGRAVITY -> "ANTIGRAVITY".equals(provider);
                case CODEX -> "CHATGPT".equals(provider)||"OPENAI".equals(provider)||"DEEPSEEK".equals(provider)||"GLM".equals(provider);
                case ADK -> "LOCAL".equals(provider)||"CHATGPT".equals(provider)||"OPENAI".equals(provider)||"DEEPSEEK".equals(provider)
                    ||"GEMINI".equals(provider)||"CLAUDE".equals(provider)||"GLM".equals(provider);
            };
        }
    }
    default Engine engine(){return Engine.ADK;}
    interface Adk extends AgentDriver {
        @Override default Engine engine(){return Engine.ADK;}
    }
    /** Chat uses the same provider codec, with no actions or task runner. */
    static AgentDriver open(){return open(Engine.ADK);}
    static AgentDriver open(Engine engine){
        Class<? extends AgentDriver> type=switch(engine){
            case ADK -> Adk.class;
            case DSH -> throw new UnsupportedOperationException("Pair the optional DeepSeek SDK first");
            case ANTIGRAVITY -> throw new UnsupportedOperationException("Connect the official ACP client first");
            case CODEX -> throw new UnsupportedOperationException("Codex requires the signed Android runtime");
        };
        var drivers=java.util.ServiceLoader.load(type,AgentDriver.class.getClassLoader()).iterator();
        var driver=drivers.next();
        if(driver.engine()!=engine||drivers.hasNext()){
            driver.close();
            throw new IllegalStateException("Ambiguous Agent driver");
        }
        return driver;
    }
    enum Phase { STARTED, COMPLETED, FAILED }
    final class IterationLimit extends IOException {
        public IterationLimit(){super("已触发 Agent 循环保护，请核对现有进度后继续");}
    }
    record Definition(String name,String description,String inputSchema,int maxParallel){}
    /** Ordered, local PNG data URLs. Never persist these transient model inputs. */
    record Turn(String text,List<String> images){
        public Turn{images=List.copyOf(images);}
    }
    /** A user-reviewed, bounded attachment. No paths, remote URLs or persistent file handles. */
    record Attachment(String mime,byte[] bytes){
        public static final int LIMIT=1<<20;
        public Attachment{
            if(!("video/mp4".equals(mime)||"application/pdf".equals(mime))||bytes.length==0||bytes.length>LIMIT)
                throw new IllegalArgumentException("Unsupported attachment");
            bytes=bytes.clone();
        }
        @Override public byte[] bytes(){return bytes.clone();}
        public int size(){return bytes.length;}
        @Override public String toString(){return mime+" ("+size()+" bytes)";}
    }
    record Result(String content,List<String> images,boolean error,Attachment attachment){
        public Result{
            images=List.copyOf(images);
            if(attachment!=null&&(error||!images.isEmpty()))throw new IllegalArgumentException();
        }
        public Result(String content,List<String> images,boolean error){this(content,images,error,null);}
        public Result(String content,boolean error){this(content,List.of(),error);}
    }
    interface Actions {
        List<Definition> definitions();
        Result call(String name,String arguments)throws IOException;
        /** Bind a local UI row only. The ID is never added to the command or its result. */
        default Actions forCall(String id){return this;}
    }
    interface Transport {
        void post(String json,Consumer<String> event)throws Exception;
        void text(String delta);
    }
    /** Current user-authorized code only. The editor owns private documents and history. */
    record Draft(String project,String revision,java.util.Map<String,String> files){
        public Draft{files=java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(files));}
    }
    interface Workspace {
        /** Bound to one authenticated native item. Execution still validates the current grant and target. */
        interface Prepared {
            Result invoke(Actions actions,Draft target,String name,String arguments)throws IOException;
        }
        default Prepared prepare(Draft target,String name,String arguments)throws IOException{return null;}
        Draft snapshot() throws IOException;
        default boolean awaitingState(){return false;}
        default Result invoke(Actions actions,Draft target,String name,String arguments)throws IOException{
            return actions.call(name,arguments);
        }
        Draft commit(Draft base,java.util.Map<String,String> files,String receipt) throws IOException;
        String scope();
        /** An isolated browser task has no project, filesystem grant or resumable thread. */
        default boolean browserOnly(){return false;}
        default boolean remember(){return false;}
        boolean automatic();
        boolean confirm(String summary) throws IOException;
        boolean confirmPatch(String summary,java.util.Set<String> paths) throws IOException;
    }
    interface Host extends Transport {
        /** Previously validated history only. Never restores a permission or an action. */
        default void resumeMessages(java.util.Set<String> digests){}
        default Workspace workspace() throws IOException {throw new IOException("Workspace unavailable");}
        Actions actions();
        void tool(String id,String name,Phase phase);
        /** Drain user additions before acting on a reply or submitting a batch of results. */
        Turn update()throws IOException;
    }

    record Model(String provider,String id,String effort,long contextTokens,long outputTokens,boolean vision,
                 Media media){
        /** Effective input types after the adapter intersects model and wire capabilities. */
        record Media(boolean video,boolean pdf){
            static final Media NONE=new Media(false,false);
        }
        public Model(String provider,String id,String effort,long contextTokens,long outputTokens,boolean vision){
            this(provider,id,effort,contextTokens,outputTokens,vision,Media.NONE);
        }
        public boolean accepts(String mime){
            return vision&&(media.video()&&"video/mp4".equals(mime)||media.pdf()&&"application/pdf".equals(mime));
        }
    }
    /** One tool-free Chat prompt. Has no access to Host or Actions. */
    String chat(Transport transport,Model model,String guide,String task,List<String> images)throws Exception;
    String run(Host host,Model model,String guide,String task,List<String> images)throws Exception;
    @Override void close();
}
