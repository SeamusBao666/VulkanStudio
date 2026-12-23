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
    private String profile="";
    // Only the UI thread can select an account. Null preserves the original GPT path.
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
    void configure(String value)throws IOException{
        if(value==null){key=null;profile="";return;}
        if(!value.matches("[!-~]{12,512}"))throw new IOException("请输入完整的 API Key，不含空格或换行");
        try{ChatGptAuth.protectProcess();}
        catch(LinkageError|IOException e){throw new IOException("本机无法保护密钥，未启用");}
        profile=Protocol.hash(name()+"\n"+value);
        key=value;
    }
    boolean vision(String id){return !id.equals("deepseek-v4-pro");}
    List<Model> models(boolean image){
        if(this==OPENAI)return ids.stream().map(id->new Model(id,id,
            List.of("none","low","medium","high","xhigh"),"none")).toList();
        return ids.stream().filter(id->!image||vision(id)).map(id->new Model(id,id+(vision(id)?"":" · 仅文字"),
            this==DEEPSEEK?List.of("none","low","high","max"):List.of(),this==DEEPSEEK?"high":"")).toList();
    }
    String resolve(Selection selection)throws IOException{
        String id=selection.slug().isEmpty()?ids.get(0):selection.slug();
        if(!ids.contains(id))throw new IOException("请重新选择 "+title+" 模型");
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
