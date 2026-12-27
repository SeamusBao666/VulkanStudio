package dev.vklab.lab;

import java.util.List;
import java.util.Set;

/** One SIWC connection for both Chat and Agent Responses calls. */
final class ChatGptProvider implements AgentProvider {
    private final ChatGptAuth auth;
    private final ChatGptResponses connection;
    private final Observer observer;
    private final long session;
    private AgentDriver.Model pinned;
    ChatGptProvider(ChatGptAuth auth,Observer observer){
        this.auth=auth;this.observer=observer;
        session=auth.planSession();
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
            String answer=connection.generate(authorize(),request.instructions(),request.input(),request.images(),request.choice());
            checkSession();
            return answer;
        }catch(ChatGptResponses.Failure e){throw translate(e);}
    }
    @Override public boolean sessionActive(){return session>=0&&session==auth.planSession();}
    private void checkSession()throws Failure{
        if(!sessionActive())
            throw new Failure("ChatGPT 登录或用量授权已变化，请重新发起任务",Reason.OTHER);
    }
    private String authorize()throws Failure{
        checkSession();
        observer.stage(Stage.AUTH);
        String token;
        try{token=auth.accessToken();}
        catch(Exception unavailable){throw new Failure("请检查 ChatGPT 登录和用量授权",Reason.OTHER);}
        checkSession();
        connection.reuseCatalogFor(Protocol.hash(token));
        return token;
    }
    @Override public AgentDriver.Model agentSpec(Selection choice,boolean image)throws Exception{
        try{
            pinned=connection.agentModel(authorize(),choice,image);
            checkSession();
            return pinned;
        }catch(ChatGptResponses.Failure e){throw translate(e);}
    }
    @Override public void stream(Selection choice,String body,java.util.function.Consumer<String> sink,
                                 Admission admission)throws Exception{
        if(pinned==null||!pinned.effort().equals(choice.effort())||
                !choice.slug().isEmpty()&&!pinned.id().equals(choice.slug()))
            throw new Failure("请重新选择 ChatGPT 模型",Reason.OTHER);
        try{
            connection.stream(authorize(),pinned,body,sink,(chars,image)->{
                admission.before(chars,image);
                checkSession();
            });
            checkSession();
        }catch(ChatGptResponses.Failure e){throw translate(e);}
    }
    @Override public String modelName(){return connection.modelName();}
    @Override public void close(){connection.close();}
}
