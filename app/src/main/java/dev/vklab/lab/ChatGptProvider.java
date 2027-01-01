package dev.vklab.lab;

import java.util.List;
import java.util.Set;

/** One SIWC connection for both Chat and Agent Responses calls. */
final class ChatGptProvider implements AgentProvider {
    private final ChatGptAuth auth;
    private final ChatGptResponses connection;
    private final Observer observer;
    private final long session;
    private volatile AgentDriver.Model pinned;
    // Only immutable directory data lives for this SIWC login. No token, task, Activity or transport is retained.
    record Directory(long session,org.json.JSONObject raw,List<Model> text,List<Model> image,String initial){}
    private static volatile Directory shared;
    private static volatile long attempted=-1;
    static boolean queried(long session){return session>=0&&attempted==session;}
    static Directory directory(long session){
        var snapshot=shared;
        return session>=0&&snapshot!=null&&snapshot.session()==session?snapshot:null;
    }
    private boolean catalogImages;
    List<Model> imageModels(){return sessionActive()?connection.imageModels():List.of();}
    String initialModel(){return sessionActive()?connection.initialModel():"";}
    String defaultId(boolean agent){
        return sessionActive()?connection.catalogDefault(catalogImages,agent):"";
    }
    private CodexResponses codex;
    private volatile boolean closed;
    ChatGptProvider(ChatGptAuth auth,Observer observer){
        this.auth=auth;this.observer=observer;
        session=auth.planSession();
        connection=new ChatGptResponses(observer,this::sessionActive);
    }
    private Failure translate(ChatGptResponses.Failure e){
        Reason reason=Reason.OTHER;
        String message=e.userMessage();
        if(e.quota()){
            reason=Reason.QUOTA;
            if("subscription_sharing_usage_limit_exceeded".equals(e.code))
                message="已触及套餐或本应用的用量限制，请在「管理用量」查看详情。";
        }else if("no_vision".equals(e.code))reason=Reason.NO_VISION;
        else if(e.httpStatus==0||Set.of("interrupted","timeout","empty").contains(e.code))reason=Reason.INTERRUPTED;
        return new Failure(message,reason);
    }
    @Override public List<Model> models(boolean image)throws Exception{
        try{
            synchronized(ChatGptProvider.class){
                checkSession();
                attempted=session;
                shared=null;
            }
            var models=connection.models(authorize(),false);
            var next=new Directory(session,connection.directory(),models,imageModels(),initialModel());
            synchronized(ChatGptProvider.class){
                checkSession();
                shared=next;
            }
            catalogImages=image;
            return image?next.image():models;
        }
        catch(ChatGptResponses.Failure e){throw translate(e);}
    }
    @Override public String complete(Request request)throws Exception{
        try{
            String answer=connection.generate(forModel(),request.instructions(),request.input(),request.images(),request.choice());
            checkSession();
            return answer;
        }catch(ChatGptResponses.Failure e){throw translate(e);}
    }
    @Override public boolean sessionActive(){return !closed&&session>=0&&session==auth.planSession();}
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
    private String forModel()throws Failure{
        var token=authorize();
        var snapshot=directory(session);
        if(snapshot==null)throw new Failure("请刷新当前 ChatGPT 登录的模型目录",Reason.OTHER);
        connection.attachDirectory(snapshot.raw());
        return token;
    }
    @Override public AgentDriver.Model agentSpec(Selection choice,boolean image)throws Exception{
        try{
            pinned=connection.agentModel(forModel(),choice,image);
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
            connection.stream(forModel(),pinned,body,sink,(chars,image)->{
                admission.before(chars,image);
                checkSession();
            });
            checkSession();
        }catch(ChatGptResponses.Failure e){throw translate(e);}
    }
    void resumeMessages(java.util.Set<String> digests){
        if(!BuildConfig.CLI_RUNTIME||codex!=null)throw new IllegalStateException();
        codex=new CodexResponses(true,true,digests);
    }
    @Override public void streamCodex(Selection choice,String body,java.util.function.Consumer<String> sink,
                                      Admission admission)throws Exception{
        checkSession();
        if(pinned==null||!pinned.effort().equals(choice.effort())||
                !choice.slug().isEmpty()&&!pinned.id().equals(choice.slug()))
            throw new Failure("请重新选择 ChatGPT 模型",Reason.OTHER);
        if(codex==null)codex=new CodexResponses(BuildConfig.CLI_RUNTIME,BuildConfig.CLI_RUNTIME);
        var request=codex.prepare(pinned,body,1500);
        try{
            String token=forModel();
            admission.before(request.characters(),request.image());
            checkSession();
            connection.streamCodex(token,pinned,request.body(),request.image(),new ChatGptResponses.CodexStream(){
                public String version(){return BuildConfig.VERSION_NAME;}
                public void read(java.io.InputStream source,String type)throws Exception{
                    codex.forward(source,type,observer,ChatGptProvider.this::checkSession,sink);
                }
            });
            checkSession();
        }catch(ChatGptResponses.Failure e){throw translate(e);}
    }
    @Override public String modelName(){
        // A successful directory lookup may precede a rejected first POST.
        // Keep the selected slug in the receipt even when no model replied.
        var model=pinned;
        String name=connection.modelName();
        return name.isBlank()&&model!=null?model.id():name;
    }
    @Override public void close(){closed=true;connection.close();}
}
