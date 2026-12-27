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
    /** Always use the application class loader, never a task-supplied class name or context loader. */
    static AgentDriver open(){
        var drivers=java.util.ServiceLoader.load(AgentDriver.class,AgentDriver.class.getClassLoader()).iterator();
        var driver=drivers.next();
        if(drivers.hasNext()){
            driver.close();
            throw new IllegalStateException("Multiple Agent drivers");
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
    }
    interface Transport {
        void post(String json,Consumer<String> event)throws Exception;
        void text(String delta);
    }
    interface Host extends Transport {
        Actions actions();
        void tool(String id,String name,Phase phase);
        /** Drain user additions before acting on a reply or submitting a batch of results. */
        Turn update()throws IOException;
    }

    record Model(String provider,String id,String effort,long contextTokens,long outputTokens,boolean vision,
                 boolean video,boolean pdf){
        public Model(String provider,String id,String effort,long contextTokens,long outputTokens,boolean vision){
            this(provider,id,effort,contextTokens,outputTokens,vision,false,false);
        }
        /** Both the selected model and this connection must implement the input type. */
        public boolean accepts(String mime){
            return vision&&"GEMINI".equals(provider)&&
                (video&&"video/mp4".equals(mime)||pdf&&"application/pdf".equals(mime));
        }
    }
    /** One tool-free Chat prompt. Has no access to Host or Actions. */
    String chat(Transport transport,Model model,String guide,String task,List<String> images)throws Exception;
    String run(Host host,Model model,String guide,String task,List<String> images)throws Exception;
    @Override void close();
}
