package dev.vklab.lab;

import java.io.IOException;
import java.util.List;
import org.json.JSONObject;

/** One cancellable provider per task. No token or vendor wire type crosses this interface. */
interface ModelProvider extends AutoCloseable {
    static String toolTitle(String title,Boolean tools){
        return title+(tools==null?" · tools unknown":tools?"":" · chat only");
    }
    interface Factory { ModelProvider open(Observer observer); }
    /** Typed Chat input has no action definitions or approval settings. */
    record Request(String instructions,String input,List<String> images,Selection choice){
        public Request{images=List.copyOf(images);}
    }
    static long requestBudget(){return Runtime.getRuntime().maxMemory()/16;}
    static void checkSize(long bytes,long limit)throws Failure{
        if(bytes>Math.min(limit,requestBudget()))throw new Failure(
            "请求超过设备或接口容量，请减少图片、日志或附件，也可改用分享 ZIP。未发送。",Reason.OTHER);
    }
    /** Fail before opening a connection, without clipping an instruction or an image. */
    static byte[] utf8(String body,long endpointBytes)throws Failure{
        checkSize(body.length(),endpointBytes);
        byte[] bytes=body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        checkSize(bytes.length,endpointBytes);
        return bytes;
    }
    String complete(Request request)throws Exception;
    String modelName();
    // Zero means the catalog did not report a window. Never infer a tokenizer from a model id.
    default long contextTokens(Selection choice,boolean image)throws IOException{return 0;}
    default List<Model> models(boolean image)throws Exception{return List.of();}
    @Override void close();

    enum Reason { QUOTA, RATE_LIMIT, OVERLOADED, NO_VISION, INTERRUPTED, OTHER }
    final class Failure extends IOException {
        final Reason reason;
        private final int hint;
        Failure(String message,Reason reason){this(message,reason,0);}
        Failure(String message,Reason reason,int hint){super(message);this.reason=reason;this.hint=hint;}
        String display(java.util.function.IntFunction<String> strings){
            return hint==0?getMessage():getMessage()+" · "+strings.apply(hint);
        }
    }
    // Keep the original order for ties. A root recommendation can name an item
    // on a later page. Never derive a preference from the model name or price.
    static final class Recommendation {
        private String candidate="";
        private long best=Long.MAX_VALUE;
        private boolean seen;
        private final java.util.Set<String> order=new java.util.LinkedHashSet<>();
        private final java.util.Set<String> defaults=new java.util.HashSet<>(),suggestions=new java.util.HashSet<>();
        private static void add(java.util.Set<String> ids,Object value){
            if(value instanceof String id&&!id.isEmpty())ids.add(id.startsWith("models/")?id.substring(7):id);
        }
        void page(JSONObject root){
            add(defaults,root.opt("default_model"));add(defaults,root.opt("default"));
            add(suggestions,root.opt("recommended_model"));add(suggestions,root.opt("recommended"));
        }
        void accept(JSONObject row,String id){
            order.add(id);
            if(Boolean.TRUE.equals(row.opt("default"))||Boolean.TRUE.equals(row.opt("is_default"))||
                Boolean.TRUE.equals(row.opt("isDefault")))defaults.add(id);
            if(Boolean.TRUE.equals(row.opt("recommended"))||Boolean.TRUE.equals(row.opt("is_recommended"))||
                Boolean.TRUE.equals(row.opt("isRecommended")))suggestions.add(id);
            var rank=row.opt("rank");
            long score=rank instanceof Number n&&Double.isFinite(n.doubleValue())&&
                n.doubleValue()==n.longValue()&&n.longValue()>=0?n.longValue():Long.MAX_VALUE;
            if(!seen||score<best){candidate=id;best=score;}
            seen=true;
        }
        String id(){
            // A named choice can point back to an earlier page or be unavailable to this login.
            // Only fall back to rank or the first row when the directory names no choice.
            var named=defaults.isEmpty()?suggestions:defaults;
            if(named.isEmpty())return candidate;
            for(String id:order)if(named.contains(id))return id;
            return "";
        }
    }
    record Model(String slug,String title,List<String> efforts,String defaultEffort) {}
    record Selection(String slug,String effort) {
        static final Selection AUTO=new Selection("","");
    }
    enum Stage { PREPARING, OFFLINE, AUTH, MODELS, UPLOAD, WAITING, HEADERS, CREATED, QUEUED, WORKING, THINKING, OUTPUT, CHECKING, SAVING, LOCAL_LOAD, LOCAL_PREFILL, LOCAL_DECODE }
    // Deltas are for display only. Commands must use the validated, completed response.
    interface Observer {
        default void stage(Stage stage){}
        default void uploaded(int sent,int size){}
        default void received(int bytes){}
        default void output(int chars){}
        default void delta(String part){}
        default void beforePost()throws IOException{}
        default void usage(long input,long cached,long output){}
    }
}
