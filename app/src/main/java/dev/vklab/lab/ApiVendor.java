package dev.vklab.lab;

import java.io.IOException;
import java.util.List;
import dev.vklab.lab.ModelProvider.Model;
import dev.vklab.lab.ModelProvider.Selection;

/** Optional, user-supplied API accounts. No API key in preferences, saved state or an Intent. */
enum ApiVendor {
    OPENAI("OpenAI","api.openai.com","gpt-5.4-mini","gpt-5.4"),
    CLAUDE("Claude","api.anthropic.com","claude-sonnet-5-6","claude-haiku-5-5"),
    GEMINI("Gemini","generativelanguage.googleapis.com","gemini-3.1-flash-lite","gemini-3.5-flash-lite"),
    DEEPSEEK("DeepSeek","api.deepseek.com","deepseek-flash","deepseek-v4-pro");

    final String title,host;
    final List<String> ids;
    private volatile String key;
    private volatile String profile="";
    private volatile long generation;
    private volatile ApiCatalog catalog;
    // Only the UI thread can select an account. Null preserves the original ChatGPT path.
    static ApiVendor selected;
    ApiVendor(String title,String host,String... ids){
        this.title=title;this.host=host;this.ids=List.of(ids);
    }
    String keyPage(){
        return switch(this){
            case OPENAI -> "https://platform.openai.com/api-keys";
            case CLAUDE -> "https://platform.claude.com/settings/keys";
            case GEMINI -> "https://aistudio.google.com/apikey";
            case DEEPSEEK -> "https://platform.deepseek.com/api_keys";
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
        if(value==null){++generation;key=null;profile="";catalog=null;return;}
        validate(value);
        if(!value.equals(key)){++generation;catalog=null;}
        profile=Protocol.hash(name()+"\n"+value);
        key=value;
    }
    static void validate(String value)throws IOException{
        if(!value.matches("[!-~]{12,512}"))throw new IOException("请输入完整的 API Key，不含空格或换行");
        try{ChatGptAuth.protectProcess();}
        catch(LinkageError|IOException e){throw new IOException("本机无法保护密钥，未启用");}
    }
    synchronized void install(String owner,ApiCatalog next)throws IOException{
        if(!ready()||!profile.equals(owner))throw new IOException("账号已切换，请重新查询模型");
        catalog=next;
    }
    boolean cached(){return catalog!=null;}
    String codexEffort(String effort){return effort.isEmpty()?(this==DEEPSEEK?"high":"none"):effort;}
    boolean codexSupported(String id,String effort){
        if(this!=OPENAI&&this!=DEEPSEEK)return false;
        if(id.isEmpty())id=ids.get(0);
        var entry=entry(id);
        String level=codexEffort(effort);
        return ids.contains(id)&&entry!=null&&entry.usable(false,true)
            &&preset(id).model().efforts().contains(level)&&entry.model().efforts().contains(level);
    }
    String codexUrl()throws IOException{
        return switch(this){
            case OPENAI -> "https://api.openai.com/v1/responses";
            case DEEPSEEK -> "https://api.deepseek.com/responses";
            default -> throw new IOException("该连接不支持 Codex Responses");
        };
    }
    ApiCatalog.Entry preset(String id){
        if(!ids.contains(id))return null;
        List<String> levels=switch(this){
            case OPENAI -> List.of("none","low","medium","high","xhigh");
            case DEEPSEEK -> List.of("none","low","high","max");
            case GEMINI -> ApiCatalog.geminiLevels(id);
            case CLAUDE -> List.of();
        };
        var model=new Model(id,id,levels,this==DEEPSEEK?"high":this==OPENAI?"none":"");
        // Only the published presets below have been checked for inline video and PDF.
        boolean files=this==GEMINI&&(id.equals("gemini-3.1-flash-lite")||id.equals("gemini-3.5-flash-lite"));
        return new ApiCatalog.Entry(model,!id.equals("deepseek-v4-pro"),true,0,0,files,files);
    }
    ApiCatalog.Entry entry(String id){
        var live=catalog;
        return live==null?preset(id):live.get(id);
    }
    List<Model> models(boolean image,boolean agent){
        var live=catalog;
        if(live!=null)return live.list(image,agent);
        return ids.stream().map(this::preset).filter(e->e.usable(image,agent)).map(ApiCatalog.Entry::model).toList();
    }
    String resolve(Selection selection)throws IOException{
        String id=selection.slug().isEmpty()?ids.get(0):selection.slug();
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
        return new AgentDriver.Model(name(),id,effort,context,output,descriptor!=null&&Boolean.TRUE.equals(descriptor.image()),
            descriptor!=null&&descriptor.video(),descriptor!=null&&descriptor.pdf());
    }
    // Inline limits on our actual first-party API endpoints. Never upload large
    // files separately or forward them to a different provider as a workaround.
    int imageLimit(String model){
        return switch(this){
            case DEEPSEEK -> 600;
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
            case GEMINI -> 20_000_000L;
        };
    }
    String url(String model){
        return "https://"+host+switch(this){
            case OPENAI -> "/v1/chat/completions";
            case CLAUDE -> "/v1/messages";
            case GEMINI -> "/v1beta/models/"+model+":streamGenerateContent?alt=sse";
            case DEEPSEEK -> "/chat/completions";
        };
    }
}
