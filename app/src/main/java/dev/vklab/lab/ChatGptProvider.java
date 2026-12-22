package dev.vklab.lab;

import java.util.List;
import java.util.Set;

/** Responses uses strict JSON text for tools. Keep catalog, OAuth, SSE and API errors here. */
final class ChatGptProvider implements ModelProvider {
    private final ChatGptAuth auth;
    private final ChatGptResponses connection;
    private final Observer observer;
    ChatGptProvider(ChatGptAuth auth,Observer observer){
        this.auth=auth;this.observer=observer;
        connection=new ChatGptResponses(observer);
    }
    private Failure translate(ChatGptResponses.Failure e){
        Reason reason=Reason.OTHER;
        String message=e.getMessage();
        if(e.httpStatus==429||Set.of("subscription_sharing_usage_limit_exceeded","insufficient_quota","rate_limit_exceeded").contains(e.code)){
            reason=Reason.QUOTA;
            if("subscription_sharing_usage_limit_exceeded".equals(e.code))
                message="已触及套餐或本应用的用量限制，请在「管理用量」查看详情。";
        }else if("no_vision".equals(e.code))reason=Reason.NO_VISION;
        else if(e.httpStatus==0||Set.of("interrupted","timeout","empty").contains(e.code))reason=Reason.INTERRUPTED;
        return new Failure(message,reason);
    }
    @Override public List<Model> models(boolean image)throws Exception{
        try{return connection.models(auth.accessToken(),image);}
        catch(ChatGptResponses.Failure e){throw translate(e);}
    }
    @Override public String complete(Request request)throws Exception{
        try{
            observer.stage(Stage.AUTH);
            String token=auth.accessToken();
            connection.reuseCatalogFor(Protocol.hash(token));
            return connection.generate(token,request.instructions(),request.input(),request.image(),request.choice());
        }catch(ChatGptResponses.Failure e){throw translate(e);}
    }
    @Override public String modelName(){return connection.modelName();}
    @Override public void close(){connection.close();}
}
