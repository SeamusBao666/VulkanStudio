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
    private volatile ApiCatalog catalog;
    // Only the UI thread can select an account. Null preserves the original ChatGPT path.
    static ApiVendor selected;
    ApiVendor(String title,String host,String... ids){
        this.title=title;this.host=host;this.ids=List.of(ids);
    }
    boolean ready(){return key!=null;}
    String profile(){return profile;}
    String credential()throws IOException{
        String value=key;
        if(value==null)throw new IOException("请在 "+title+" 设置中输入 API Key");
        return value;
    }
    synchronized void configure(String value)throws IOException{
        if(value==null){key=null;profile="";catalog=null;return;}
        if(!value.matches("[!-~]{12,512}"))throw new IOException("请输入完整的 API Key，不含空格或换行");
        try{ChatGptAuth.protectProcess();}
        catch(LinkageError|IOException e){throw new IOException("本机无法保护密钥，未启用");}
        if(!value.equals(key))catalog=null;
        profile=Protocol.hash(name()+"\n"+value);
        key=value;
    }
    synchronized void install(String owner,ApiCatalog next)throws IOException{
        if(!ready()||!profile.equals(owner))throw new IOException("账号已切换，请重新查询模型");
        catalog=next;
    }
    boolean cached(){return catalog!=null;}
    ApiCatalog.Entry preset(String id){
        if(!ids.contains(id))return null;
        List<String> levels=switch(this){
            case OPENAI -> List.of("none","low","medium","high","xhigh");
            case DEEPSEEK -> List.of("none","low","high","max");
            case GEMINI -> ApiCatalog.geminiLevels(id);
            case CLAUDE -> List.of();
        };
        var model=new Model(id,id,levels,this==DEEPSEEK?"high":this==OPENAI?"none":"");
        return new ApiCatalog.Entry(model,!id.equals("deepseek-v4-pro"),true);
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
    String url(String model){
        return "https://"+host+switch(this){
            case OPENAI -> "/v1/chat/completions";
            case CLAUDE -> "/v1/messages";
            case GEMINI -> "/v1beta/models/"+model+":streamGenerateContent?alt=sse";
            case DEEPSEEK -> "/chat/completions";
        };
    }
}
