package dev.vklab.lab;

import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import dev.vklab.lab.ModelProvider.Model;
import dev.vklab.lab.ModelProvider.Selection;

/** Optional, user-supplied API accounts. No API key in preferences, saved state or an Intent. */
enum ApiVendor {
    OPENAI("OpenAI","api.openai.com","gpt-5.4-mini","gpt-5.4"),
    CLAUDE("Claude","api.anthropic.com","claude-sonnet-5-6","claude-haiku-5-5"),
    GEMINI("Gemini","generativelanguage.googleapis.com",new AgentDriver.Model.Media(true,true),
        "gemini-3.1-flash-lite","gemini-3.5-flash-lite"),
    DEEPSEEK("DeepSeek","api.deepseek.com","deepseek-flash","deepseek-v4-pro"),
    GLM("GLM","open.bigmodel.cn","glm-4.7-flash","glm-4.6v-flash");

    final String title,host;
    final List<String> ids;
    // Only formats implemented by the selected API codec. A catalog cannot extend this set.
    private final AgentDriver.Model.Media inline;
    AgentDriver.Model.Media media(boolean video,boolean pdf){
        return new AgentDriver.Model.Media(inline.video()&&video,inline.pdf()&&pdf);
    }
    private volatile String key;
    private volatile String profile="";
    private volatile long generation;
    private volatile ApiCatalog catalog;
    // Same process lifetime and vendor/key scope as the model picker. Never persist private IDs.
    private final Map<String,Set<String>> manual=new HashMap<>();
    // Only the UI thread can select an account. Null preserves the original ChatGPT path.
    static volatile ApiVendor selected;
    ApiVendor(String title,String host,String... ids){
        this(title,host,AgentDriver.Model.Media.NONE,ids);
    }
    ApiVendor(String title,String host,AgentDriver.Model.Media inline,String... ids){
        this.title=title;this.host=host;this.inline=inline;this.ids=List.of(ids);
    }
    String usagePage(){
        return switch(this){
            case OPENAI -> "https://platform.openai.com/analytics/usage";
            case CLAUDE -> "https://platform.claude.com/usage";
            case GEMINI -> "https://aistudio.google.com/usage";
            case DEEPSEEK -> "https://platform.deepseek.com/usage";
            case GLM -> "https://open.bigmodel.cn/finance/expensebill/list?active=detail";
        };
    }
    String keyPage(){
        return switch(this){
            case OPENAI -> "https://platform.openai.com/api-keys";
            case CLAUDE -> "https://platform.claude.com/settings/keys";
            case GEMINI -> "https://aistudio.google.com/api-keys";
            case DEEPSEEK -> "https://platform.deepseek.com/api_keys";
            case GLM -> "https://bigmodel.cn/usercenter/proj-mgmt/apikeys";
        };
    }
    boolean ready(){return key!=null;}
    String profile(){return profile;}
    long generation(){return generation;}
    String credential()throws IOException{
        String value=key;
        if(value==null)throw new IOException("请在 "+title+" 设置中输入 API Key");
        return value;
    }
    synchronized void configure(String value)throws IOException{
        if(value==null){
            // Removing a still-locked key must also drop its unbound picker drafts.
            manual.remove("");
            ++generation;key=null;profile="";catalog=null;return;
        }
        validate(value);
        // Each successful add or unlock starts a new directory session, even for the same account.
        ++generation;catalog=null;
        profile=Protocol.hash(name()+"\n"+value);
        var pending=manual.remove("");
        if(pending!=null)manual.computeIfAbsent(profile,k->new LinkedHashSet<>()).addAll(pending);
        key=value;
    }
    static void validate(String value)throws IOException{
        if(!value.matches("[!-~]{12,512}"))throw new IOException("请输入完整的 API Key，不含空格或换行");
        try{ChatGptAuth.protectProcess();}
        catch(LinkageError|IOException e){throw new IOException("本机无法保护密钥，未启用");}
    }
    synchronized void install(String owner,ApiCatalog next)throws IOException{
        if(!ready()||!profile.equals(owner))throw new IOException("账号已切换，请重新查询模型");
        if(this==GLM)throw new IOException("GLM 无在线模型目录");
        catalog=next;
    }
    ApiCatalog directorySnapshot(){return catalog;}
    private long queriedGeneration=-1;
    synchronized boolean attempted(){return generation==queriedGeneration;}
    synchronized void markAttempt(long token){if(token==generation)queriedGeneration=token;}
    synchronized List<Model> directory(){
        if(this==GLM)return models(false,false);
        if(!ready())return List.of();
        var items=new LinkedHashMap<String,Model>();
        if(catalog!=null)for(var item:catalog.advertised()){
            var model=item.model();
            if(!model.slug().equals(key))items.put(model.slug(),model);
        }
        for(String id:manual.getOrDefault(profile,Set.of())){
            var item=custom(id);
            if(item!=null)items.putIfAbsent(id,item.model());
        }
        return List.copyOf(items.values());
    }
    boolean cached(){return catalog!=null;}
    synchronized String initial(boolean image){
        if(this==GLM)return ready()?ids.get(0):"";
        return !ready()||catalog==null||catalog.initial().equals(key)?"":catalog.initial();
    }
    synchronized boolean listed(String id){
        return ready()&&!id.equals(key)&&(this==GLM?ids.contains(id):catalog!=null&&catalog.advertised(id)!=null);
    }
    synchronized boolean manualOnly(String id){
        return ready()&&!listed(id)&&manual.getOrDefault(profile,Set.of()).contains(id);
    }
    synchronized void directoryFailed(long token){
        if(generation==token)catalog=null;
    }
    synchronized String codexEffort(String id,String effort){
        if(!effort.isEmpty())return effort;
        var descriptor=entry(id);
        if(descriptor==null)return "";
        var model=descriptor.model();
        return model.efforts().contains(model.defaultEffort())?model.defaultEffort():"";
    }
    boolean codexSupported(String id,String effort){return codexAllowed(id,effort,false);}
    synchronized boolean codexTrial(String id){
        // Preset metadata covers the two published Responses routes. GLM presets describe Chat only.
        return (this==GLM||preset(id)==null)&&(catalog==null||!catalog.confirmsResponses(id));
    }
    synchronized boolean codexAllowed(String id,String effort,boolean custom){
        if(!AgentDriver.Engine.CODEX.supports(name()))return false;
        if(id.isEmpty())id=initial(false);
        if(!ApiCatalog.validId(this,id)||id.equals(key))return false;
        if(catalog!=null){
            if(catalog.rejectsResponses(id))return false;
            boolean codeMode=BuildConfig.CLI_RUNTIME&&CodexResponses.codeModeProfile(name(),id);
            if(codeMode?catalog.rejectsCodeMode(id):catalog.requiresCodeMode(id))return false;
        }
        var descriptor=custom?custom(id):entry(id);
        if(descriptor==null||!descriptor.usable(false,true))return false;
        // The isolated legacy server has no generic third-party catalog profile.
        if(!BuildConfig.CLI_RUNTIME&&codexTrial(id))return false;
        return effort.isEmpty()||descriptor.model().efforts().contains(effort);
    }
    synchronized boolean rejectsChat(String id,boolean tools){
        return catalog!=null&&(tools?catalog.rejectsChatTools(id):catalog.rejectsChat(id));
    }
    // Keep the original order and explicit negative rows visible in every picker.
    List<Model> codexCandidates(){return directory();}
    String codexUrl()throws IOException{
        return switch(this){
            case OPENAI -> "https://api.openai.com/v1/responses";
            case DEEPSEEK -> "https://api.deepseek.com/responses";
            // Standard API Key only. Never infer or switch to a subscription.
            case GLM -> "https://open.bigmodel.cn/api/v1/responses";
            default -> throw new IOException("该连接不支持 Codex Responses");
        };
    }
    ApiCatalog.Entry preset(String id){
        if(!ids.contains(id))return null;
        List<String> levels=switch(this){
            case OPENAI -> List.of("none","low","medium","high","xhigh");
            case DEEPSEEK -> List.of("none","low","high","max");
            case GEMINI -> ApiCatalog.geminiLevels(id);
            case CLAUDE,GLM -> List.of();
        };
        var model=new Model(id,id,levels,this==DEEPSEEK?"high":this==OPENAI?"none":"");
        if(this==GLM){
            boolean vision=id.equals("glm-4.6v-flash");
            return new ApiCatalog.Entry(model,vision,true,vision?128000:200000,vision?32000:128000,false,false);
        }
        // Only the published presets below have been checked for inline video and PDF.
        boolean files=this==GEMINI&&(id.equals("gemini-3.1-flash-lite")||id.equals("gemini-3.5-flash-lite"));
        return new ApiCatalog.Entry(model,!id.equals("deepseek-v4-pro"),true,0,0,files,files);
    }
    synchronized ApiCatalog.Entry custom(String id){
        // Only the Gemini resource form may have a prefix. Validate the remaining single segment.
        if(this==GEMINI&&id!=null&&id.startsWith("models/"))id=id.substring("models/".length());
        if(!ApiCatalog.validId(this,id)||id.equals(key))return null;
        var live=catalog;
        if(live!=null){
            if(live.excludes(id))return null;
            var advertised=live.advertised(id);
            if(advertised!=null)return advertised;
        }
        var known=preset(id);
        if(known!=null)return known;
        var model=new Model(id,this==GLM?id:ModelProvider.toolTitle(id,null),List.of(),"");
        return new ApiCatalog.Entry(model,null,null,0,0,false,false);
    }
    synchronized boolean rememberCustom(String id){
        var entry=custom(id);
        if(entry==null)return false;
        manual.computeIfAbsent(profile,k->new LinkedHashSet<>()).add(entry.model().slug());
        return true;
    }
    synchronized ApiCatalog.Entry entry(String id){
        if(manual.getOrDefault(profile,Set.of()).contains(id))return custom(id);
        return catalog==null?preset(id):catalog.get(id);
    }
    synchronized List<Model> models(boolean image,boolean agent){
        if(!ready())return List.of();
        var available=new LinkedHashMap<String,Model>();
        if(catalog!=null){
            for(var model:catalog.list(image,agent))if(!model.slug().equals(key))available.put(model.slug(),model);
        }else if(this==GLM)for(var id:ids){
            var e=preset(id);
            if(e.usable(image,agent))available.put(id,e.model());
        }
        for(var id:manual.getOrDefault(profile,Set.of())){
            var e=custom(id);
            if(e!=null&&!rejectsChat(id,agent)&&e.usable(image,agent))available.putIfAbsent(id,e.model());
        }
        return List.copyOf(available.values());
    }
    String resolve(Selection selection)throws IOException{return resolve(selection,false);}
    synchronized String resolve(Selection selection,boolean image)throws IOException{
        String id=selection.slug().isEmpty()?initial(image):selection.slug();
        if(id.isEmpty())throw new IOException("请等待目录更新或手动选择 "+title+" 模型");
        var entry=entry(id);
        if(entry==null)throw new IOException("当前目录没有该模型，请重新选择 "+title+" 模型");
        if(!selection.effort().isEmpty()&&!entry.model().efforts().contains(selection.effort()))
            throw new IOException("思考强度已不可用，请重新选择模型和强度");
        return id;
    }
    // Published capacities for the presets only. Unknown catalog models do not
    // inherit a guessed window. Compression is not a request or spending limit.
    AgentDriver.Model agentSpec(String id,String effort){
        long context=0,output=0;
        if(this==OPENAI&&ids.contains(id)){
            context=id.equals("gpt-5.4-mini")?400000:1050000;
            output=128000;
        }else if(this==CLAUDE&&ids.contains(id)){
            context=1000000;
            output=128000;
        }else if(this==GEMINI&&ids.contains(id)){
            context=1048576;
            output=65536;
        }else if(this==DEEPSEEK&&ids.contains(id)){
            context=1000000;
            output=384*1024;
        }
        var descriptor=entry(id);
        if(descriptor!=null){
            if(descriptor.context()>0)context=descriptor.context();
            if(descriptor.output()>0)output=descriptor.output();
        }
        boolean vision=descriptor!=null&&Boolean.TRUE.equals(descriptor.image());
        return new AgentDriver.Model(name(),id,effort,context,output,vision,
            vision?media(descriptor.video(),descriptor.pdf()):AgentDriver.Model.Media.NONE);
    }
    // Inline limits on our actual first-party API endpoints. Never upload large
    // files separately or forward them to a different provider as a workaround.
    int imageLimit(String model){
        return switch(this){
            case DEEPSEEK -> 600;
            case GLM -> 50;
            case OPENAI -> 1500;
            case CLAUDE -> agentSpec(model,"").contextTokens()==200000?100:600;
            case GEMINI -> 3600;
        };
    }
    long bodyLimit(){
        return switch(this){
            case DEEPSEEK -> 48L<<20;
            case OPENAI -> 512_000_000L;
            case CLAUDE -> 128_000_000L;
            case GEMINI,GLM -> 20_000_000L;
        };
    }
    String url(String model){
        return "https://"+host+switch(this){
            case OPENAI -> "/v1/chat/completions";
            case CLAUDE -> "/v1/messages";
            case GEMINI -> "/v1beta/models/"+model+":streamGenerateContent?alt=sse";
            case DEEPSEEK -> "/chat/completions";
            case GLM -> "/api/paas/v4/chat/completions";
        };
    }
}
