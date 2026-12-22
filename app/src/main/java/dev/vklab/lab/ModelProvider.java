package dev.vklab.lab;

import java.io.IOException;
import java.util.List;

/** One cancellable provider per task. No token or vendor wire type crosses this interface. */
interface ModelProvider extends AutoCloseable {
    interface Factory { ModelProvider open(Observer observer); }
    /** tools is null for preview. Native tool calls must be normalized into ONE
     * complete Studio action JSON string. Partial deltas are never executable. */
    // Only declare modes with equivalent semantics for this model and endpoint.
    // A native hint never grants permission to execute anything in Studio.
    default java.util.Set<Approval> supportedApprovals(Selection choice){return java.util.Set.of();}
    record Request(String instructions,String input,String image,Selection choice,String tools,Approval nativeApproval){
        static Request preview(String instructions,String input,String image,Selection choice){
            return new Request(instructions,input,image,choice,null,null);
        }
    }
    default Request agentRequest(String instructions,String input,String image,Selection choice,String tools,Approval requested){
        Approval nativeMode=supportedApprovals(choice).contains(requested)?requested:null;
        return new Request(instructions,input,image,choice,tools,nativeMode);
    }
    String complete(Request request)throws Exception;
    String modelName();
    default List<Model> models(boolean image)throws Exception{return List.of();}
    @Override void close();

    enum Reason { QUOTA, NO_VISION, INTERRUPTED, OTHER }
    final class Failure extends IOException {
        final Reason reason;
        Failure(String message,Reason reason){super(message);this.reason=reason;}
    }
    record Model(String slug,String title,List<String> efforts,String defaultEffort) {}
    record Selection(String slug,String effort) {
        static final Selection AUTO=new Selection("","");
    }
    enum Stage { PREPARING, OFFLINE, AUTH, MODELS, UPLOAD, WAITING, HEADERS, CREATED, QUEUED, WORKING, THINKING, OUTPUT, CHECKING, SAVING }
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
