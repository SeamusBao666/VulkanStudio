package dev.vklab.lab;

import org.json.*;
import java.io.IOException;
import java.util.*;
import static dev.vklab.lab.Protocol.obj;

/** A presentation of an already scoped catalog. Only original actions reach the executor. */
final class ToolMenu {
    private final boolean external;
    private static final Map<String,String> GROUPS=Map.of(
        "git","本地 Git。先 git_status 核对 revision，再查看差异、选文件或提交",
        "terminal","工程终端。terminal_command 用 text 传工程命令，terminal_grep 用 text 搜索。无系统 shell",
        "workspace","工程、排序、文件、示例、资源、Skill、源码库、SDK 和导出核验",
        "editor","编辑器、选区、撤销、语言、任务限额和窗口。ui_list 查可操作控件，ui_click 点击、ui_long 长按、ui_input 输入、ui_scroll 滚动",
        "runtime","运行状态、程序输入、画面、产物和停止运行",
        "browser","内置浏览器。只显示窗口用 browser_open，不传 url 或 target，不读取页面。访问网址时用 url 新建，layout=desktop 看电脑版、mobile 看手机版，browser_reload 刷新当前网页，browser_view 只查看已打开的标签，browser_window 管工具栏、全屏小窗、收起移动、历史、声音、清数据，browser_tabs 管标签，browser_bookmarks 管书签。优先按 controls 的 ref 点击或填写输入框",
        "device","已授权应用的私有屏。先 device_view 查看，操作后重新查看");
    private final Map<String,AgentDriver.Definition> actions=new TreeMap<>();
    private final Map<String,String> routes=new TreeMap<>();
    private final Set<String> groups=new TreeSet<>();
    final List<AgentDriver.Definition> definitions;

    ToolMenu(List<AgentDriver.Definition> catalog){this(catalog,false);}
    private ToolMenu(List<AgentDriver.Definition> catalog,boolean external){
        this.external=external;
        var list=new ArrayList<AgentDriver.Definition>();
        boolean focused=!external&&!hasTools(catalog);
        for(var action:catalog){
            String name=action.name();
            if(GROUPS.containsKey(name)||actions.put(name,action)!=null)throw new IllegalArgumentException(name);
            // Focused tasks already have a small fixed menu, with no discovery tool.
            var family=StudioActionSchema.group(name);
            if(focused||family==StudioActionSchema.Group.DIRECT||(!external&&name.equals("tools"))){
                routes.put(name,name);
                list.add(action);
            }else{
                String group=family.name().toLowerCase(Locale.ROOT);
                if(!GROUPS.containsKey(group))throw new IllegalStateException("缺少工具组说明 "+group);
                routes.put(name,group);
                groups.add(group);
            }
        }
        try{
            for(String group:groups)list.add(groupTool(group,external));
        }catch(JSONException bad){throw new IllegalStateException(bad);}
        definitions=List.copyOf(list);
    }
    private static boolean hasTools(List<AgentDriver.Definition> catalog){
        return catalog.stream().anyMatch(d->d.name().equals("tools"));
    }
    private AgentDriver.Definition groupTool(String group,boolean external)throws JSONException{
        var members=new JSONArray();
        var fields=new TreeMap<String,String>();
        for(var action:actions.values())if(group.equals(route(action.name()))){
            members.put(action.name());
            var schema=new JSONObject(action.inputSchema()).getJSONObject("properties");
            for(var it=schema.keys();it.hasNext();){
                String key=it.next(),type=schema.getJSONObject(key).getString("type");
                String old=fields.put(key,type);
                if(key.equals("op")||key.equals("action")||old!=null&&!old.equals(type))
                    throw new IllegalStateException("工具参数冲突 "+key);
            }
        }
        // Studio accepts flat scalars. Required fields and bounds depend on op, so validate
        // against the chosen original schema after binding, never against this union.
        var properties=obj("op",obj("type","string","enum",members));
        for(var field:fields.entrySet())properties.put(field.getKey(),obj("type",field.getValue()));
        var schema=obj("type","object","properties",properties,"required",new JSONArray().put("op"),"additionalProperties",false);
        String lookup=external?"inspect(topic=schema,action=操作名)":"tools(name=操作名)";
        return new AgentDriver.Definition(group,GROUPS.get(group)+"。用 op 选操作，参数同级。用 "+lookup+" 查参数。",schema.toString(),1);
    }
    static ToolMenu external(){
        var catalog=new ArrayList<AgentDriver.Definition>();
        try{
            for(String name:StudioActionSchema.names(true)){
                var tool=StudioActionSchema.tool(name,true);
                catalog.add(new AgentDriver.Definition(name,tool.getString("description"),
                    tool.getJSONObject("inputSchema").toString(),tool.getJSONObject("_meta").getInt("dev.vklab.lab/maxParallel")));
            }
        }catch(JSONException bad){throw new IllegalStateException(bad);}
        return new ToolMenu(catalog,true);
    }
    boolean group(String name){return groups.contains(name);}
    String route(String action){return routes.get(action);}
    boolean advertised(String name){return name!=null&&(group(name)||name.equals(route(name)));}
    String label(String name){return group(name)?GROUPS.get(name).split("。")[0]:StudioActionSchema.label(name);}

    // Consume the discriminator before the original strict parser checks the arguments.
    String resolve(String tool,JSONObject args)throws IOException{
        if(!advertised(tool))throw new IOException("此工具不在本次任务范围内");
        if(!group(tool))return tool;
        if(!(args.remove("op") instanceof String op)||!tool.equals(route(op)))
            throw new IOException("请从 "+tool+" 的 op 枚举中选择操作");
        return op;
    }
    // Binding only identifies and validates an operation. It never grants permission.
    JSONObject bind(String name,String arguments,List<String> slots,boolean hasViewport,boolean canResume)throws Exception{
        if(name==null||arguments==null)throw new IOException("无效工具参数");
        var args=StudioActionSchema.arguments(arguments,name);
        String action=resolve(name,args);
        String op=StudioActionSchema.canonical(action);
        boolean page=StudioActionSchema.browsing(action);
        boolean resume=action.equals("browser_view")&&!hasViewport&&canResume;
        if(!resume&&StudioActionSchema.device(op)&&!hasViewport)
            throw new IOException(page?"请先使用 browser_open 打开一个公开网页":"设备授权已失效");
        var valid=StudioActionSchema.validate(args.put("action",op),page?StudioActionSchema.WEB_SLOT:slots);
        if(external&&StudioActionSchema.internalOnly(valid))throw new IOException("外部工具不支持此参数");
        // Validate the original view arguments before requesting access to the selected tab.
        return resume?obj("action","browser_open","target","current"):valid;
    }
    // A discovery topic, never a new tool or permission. Derive all routes from
    // the current task's actual menu, including grouped operations.
    private static boolean online(String atom){
        return atom.equals("web_search")||atom.equals("web_fetch")||atom.equals("library_import")||atom.equals("library_list")
            ||StudioActionSchema.browsing(atom);
    }
    JSONObject describe(String name)throws JSONException{
        var action=actions.get(name);
        if(action!=null){
            String tool=route(name);
            return obj("tool",tool,"op",tool.equals(name)?null:name,"description",action.description(),
                "inputSchema",new JSONObject(action.inputSchema()));
        }
        boolean network=name.equals("network")&&actions.containsKey("tools")&&actions.containsKey("web_search");
        if(!network&&!name.isEmpty()&&!group(name))return obj("error","本任务没有该工具或操作，请用 tools() 查索引");
        var index=new JSONObject();
        for(var item:actions.values()){
            String tool=route(item.name());
            if(network ? !online(item.name()) : !name.isEmpty()&&!tool.equals(name))continue;
            if(!index.has(tool))index.put(tool,new JSONObject());
            index.getJSONObject(tool).put(item.name(),StudioActionSchema.signature(new JSONObject(item.inputSchema())));
        }
        String usage="工具名和操作名相同则直调，否则 op 填操作名。? 表示可选。用 tools(name=操作名) 查详情。";
        if(network)usage+=" Web Search 即 web_search，由 Exa 搜索。web_fetch 读取获准正文或预览资料。"
            +(index.has("browser")?"用 browser 操作真实标签。":"本任务无内置浏览器工具。")
            +(actions.containsKey("library_import")?"源码库用 library_import，传预设名或固定来源清单。":"");
        else if(name.isEmpty()&&actions.containsKey("web_search"))usage+=" 联网能力见 tools(name=network)。";
        return obj("usage",usage,"actions",index);
    }
}
