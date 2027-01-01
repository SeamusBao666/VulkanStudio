package dev.vklab.lab;

import java.util.Set;
import org.json.*;

/** Normalize the pinned app-server's developer tool declaration before the
 * editor validates the menu. Only the editor sends public Responses requests.
 * No upstream routes, headers, credential hints or implicit tools are accepted. */
final class CodexWire {
    // 0.180.0 catalog: these subscription models expose only Code Mode. Its
    // fixed resource layout is unavailable in the signed Android component.
    // Choose Studio tools before thread/start. Never switch model or retry a turn.
    private static final Set<String> CODE_ONLY=Set.of(
        "gpt-6.3-astra","gpt-6.2-sol","gpt-6.2-astra","gpt-6.1-sol","gpt-6.1-terra",
        "gpt-6-astra","gpt-6-sol","gpt-6-luna","gpt-5.6-sol","gpt-5.6-terra","gpt-5.6-luna",
        "gpt-daybreak-blue-latest","gpt-daybreak-red-latest","codex-auto-review");
    static boolean editorTools(AgentDriver.Model model){
        return BuildConfig.CLI_STUDIO_PROBE&&"CHATGPT".equals(model.provider())&&CODE_ONLY.contains(model.id());
    }
    private static void require(boolean ok)throws ModelProvider.Failure{
        if(!ok)throw new ModelProvider.Failure("Codex 工具声明不受支持，未发送本轮请求 [CX-REQ-MENU]",
            ModelProvider.Reason.INTERRUPTED);
    }
    private static void only(JSONObject item,Set<String> keys)throws ModelProvider.Failure{
        for(var it=item.keys();it.hasNext();)require(keys.contains(it.next()));
    }
    // The transport must check this before removing private metadata.
    static boolean compact(JSONObject body)throws Exception{
        var metadata=body.optJSONObject("client_metadata");
        String key="x-codex-turn-metadata";
        if(metadata==null||!metadata.has(key))return false;
        require(metadata.opt(key) instanceof String);
        var kind=ApiReply.strict(metadata.getString(key)).opt("request_kind");
        return "compaction".equals(kind);
    }
    static String standard(String provider,JSONObject payload,String raw,boolean summaryAllowed)throws Exception{
        var input=payload.getJSONArray("input");
        JSONObject declaration=null;
        for(int i=0;i<input.length();i++){
            var item=input.getJSONObject(i);
            if("additional_tools".equals(item.opt("type"))){
                require(i==0&&!payload.has("tools"));
                declaration=item;
            }
        }
        final String key="x-codex-turn-metadata";
        var metadata=payload.optJSONObject("client_metadata");
        boolean summary=false;
        if(metadata!=null&&metadata.has(key)){
            require(metadata.opt(key) instanceof String);
            var turn=ApiReply.strict(metadata.getString(key));
            summary="compaction".equals(turn.opt("request_kind"));
            require(summary?summaryAllowed:"turn".equals(turn.opt("request_kind")));
        }
        if(payload.has("tools")){
            // Standard summaries must be tool-free even if a full menu is replayed.
            require(!summary||payload.getJSONArray("tools").length()==0);
            return raw;
        }
        // 0.180.0 Responses Lite emits no top-level tools, including during
        // tool-free compaction. Only an established task may request a summary.
        require("CHATGPT".equals(provider)&&Boolean.FALSE.equals(payload.opt("parallel_tool_calls"))&&
            "auto".equals(payload.opt("tool_choice")));
        // The pinned server can replay the full declaration in a summary.
        // Request metadata may only narrow authority. Never forward it.
        require(metadata!=null&&metadata.has(key));
        if(declaration==null){
            require(summary);
            payload.put("tools",new JSONArray());
        }else{
            only(declaration,Set.of("type","id","role","tools"));
            require("developer".equals(declaration.opt("role"))&&input.length()>1&&
                declaration.opt("id") instanceof String id&&!id.isBlank());
            var groups=declaration.getJSONArray("tools");
            require(groups.length()==1);
            var group=groups.getJSONObject(0);
            only(group,Set.of("type","name","description","tools"));
            require("namespace".equals(group.opt("type"))&&"functions".equals(group.opt("name")));
            var tools=group.getJSONArray("tools");
            require(tools.length()>0);
            for(int n=0;n<tools.length();n++){
                var tool=tools.getJSONObject(n);
                require("function".equals(tool.opt("type"))&&!tool.has("namespace")&&
                    (!tool.has("defer_loading")||Boolean.FALSE.equals(tool.opt("defer_loading"))));
            }
            input.remove(0);
            payload.put("tools",summary?new JSONArray():tools);
        }
        payload.remove("client_metadata");
        return payload.toString();
    }
}
