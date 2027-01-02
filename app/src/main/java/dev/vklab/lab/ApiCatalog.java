package dev.vklab.lab;

import java.io.IOException;
import java.net.URLEncoder;
import java.util.*;
import org.json.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static dev.vklab.lab.ModelProvider.Model;

/** One complete, immutable catalog. Null means a capability was not advertised. */
final class ApiCatalog {
    record Entry(Model model,Boolean image,Boolean tools,long context,long output,boolean video,boolean pdf) {
        boolean usable(boolean withImage,boolean agent){
            return !(withImage&&!Boolean.TRUE.equals(image)||agent&&Boolean.FALSE.equals(tools));
        }
        // Adjacent pages can overlap. Do not let an earlier row override a later denial.
        private Entry merge(Entry other){
            if(equals(other))return this;
            var allowed=combine(tools,other.tools);
            var efforts=model.efforts().stream().filter(other.model.efforts()::contains).toList();
            String level=model.defaultEffort().equals(other.model.defaultEffort())?model.defaultEffort():"";
            String id=model.slug();
            return new Entry(new Model(id,ModelProvider.toolTitle(id,allowed),efforts,level),
                combine(image,other.image),allowed,limit(context,other.context),limit(output,other.output),
                video&&other.video,pdf&&other.pdf);
        }
        private static long limit(long a,long b){return a==0||b==0?Math.max(a,b):Math.min(a,b);}
    }
    private final Map<String,Entry> entries;
    // Each protocol has its own capability claims. A provider may advertise one and
    // be silent on another. Keep even unusable rows so the UI can explain the reason.
    private record Protocols(boolean excluded,boolean noChat,boolean noChatTools,
                             Boolean responses,boolean needsCodeMode,boolean noCodeMode,boolean noDsh){
        Protocols merge(Protocols other){
            return new Protocols(excluded||other.excluded,noChat||other.noChat,noChatTools||other.noChatTools,
                combine(responses,other.responses),needsCodeMode||other.needsCodeMode,noCodeMode||other.noCodeMode,
                noDsh||other.noDsh);
        }
    }
    private final Map<String,Protocols> protocols;
    private final String initial;
    String initial(){return entries.containsKey(initial)?initial:"";}
    private ApiCatalog(Map<String,Entry> source,Map<String,Protocols> protocols,String initial){
        this.initial=initial;
        this.protocols=Map.copyOf(protocols);
        entries=Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }
    boolean excludes(String id){var p=protocols.get(id);return p!=null&&p.excluded();}
    // Evaluate the protocol DSH actually sends. Chat and Responses claims are independent.
    boolean allowsDsh(String id){
        var p=id==null?null:protocols.get(id);
        return p!=null&&!p.excluded()&&!p.noDsh();
    }
    boolean rejectsResponses(String id){
        var p=protocols.get(id);
        return p!=null&&(p.excluded()||Boolean.FALSE.equals(p.responses()));
    }
    boolean confirmsResponses(String id){
        var p=protocols.get(id);
        return p!=null&&!p.excluded()&&Boolean.TRUE.equals(p.responses());
    }
    boolean rejectsChat(String id){var p=protocols.get(id);return p!=null&&(p.excluded()||p.noChat());}
    boolean rejectsChatTools(String id){var p=protocols.get(id);return rejectsChat(id)||p!=null&&p.noChatTools();}
    boolean requiresCodeMode(String id){var p=protocols.get(id);return p!=null&&p.needsCodeMode();}
    boolean rejectsCodeMode(String id){var p=protocols.get(id);return p!=null&&p.noCodeMode();}
    Collection<Entry> advertised(){return entries.values();}
    static boolean validId(ApiVendor vendor,String id){
        if(id==null||id.regionMatches(true,0,"sk-",0,3)||id.regionMatches(true,0,"AIza",0,4)||id.contains("..")||!id.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,191}"))return false;
        // Gemini inserts the ID into a URL path. Only OpenAI fine-tune IDs need colons.
        return !id.contains(":")||vendor==ApiVendor.OPENAI&&id.startsWith("ft:")&&id.length()>3;
    }
    Entry advertised(String id){return entries.get(id);}
    Entry get(String id){return excludes(id)?null:entries.get(id);}
    List<Model> list(boolean image,boolean agent){
        return entries.values().stream().filter(e->e.usable(image,agent)&&
            !(agent?rejectsChatTools(e.model().slug()):rejectsChat(e.model().slug()))).map(Entry::model).toList();
    }
    interface Page { JSONObject read(String path)throws Exception; }
    static ApiCatalog fetch(ApiVendor vendor,Page page)throws Exception{
        var first=new ModelProvider.Recommendation();
        var all=new LinkedHashMap<String,Entry>();
        var protocols=new HashMap<String,Protocols>();
        var cursors=new HashSet<String>();
        String cursor="";
        for(int n=0;n<12;n++){
            String encoded=URLEncoder.encode(cursor,UTF_8);
            String path=switch(vendor){
                case OPENAI -> "/v1/models"+(n==0?"":"?after="+encoded);
                case CLAUDE -> "/v1/models?limit=100"+(n==0?"":"&after_id="+encoded);
                case GEMINI -> "/v1beta/models?pageSize=1000"+(n==0?"":"&pageToken="+encoded);
                case DEEPSEEK -> "/models";
                case GLM -> throw new IOException("GLM 无在线模型目录");
            };
            JSONObject root=page.read(path);
            first.page(root);
            boolean gemini=vendor==ApiVendor.GEMINI;
            JSONArray models=root.getJSONArray(gemini?"models":"data");
            for(int i=0;i<models.length();i++){
                var row=models.getJSONObject(i);
                String raw=row.opt(gemini?"name":"id") instanceof String value?value:"";
                String id=gemini&&raw.startsWith("models/")?raw.substring(7):raw;
                // Rank the original rows before filtering. Never step over a malformed
                // recommendation and accidentally offer a different price tier as default.
                first.accept(row,id);
                if(gemini&&!raw.startsWith("models/")||!validId(vendor,id))continue;
                var item=entry(vendor,id,row);
                all.merge(id,item,Entry::merge);
                protocols.merge(id,protocols(vendor,row,item),Protocols::merge);
            }
            if(gemini)cursor=root.optString("nextPageToken","");
            else if(root.optBoolean("has_more")){
                cursor=root.getString("last_id");
                if(cursor.isEmpty()||vendor==ApiVendor.DEEPSEEK)throw new IOException();
            }else cursor="";
            if(cursor.isEmpty()){
                return new ApiCatalog(all,protocols,first.id());
            }
            if(cursor.length()>4096||!cursors.add(cursor))throw new IOException();
        }
        throw new IOException();
    }
    // A negative claim wins conflicting metadata. A missing field stays unknown.
    private static Boolean combine(Boolean... flags){
        Boolean known=null;
        for(Boolean flag:flags){
            if(Boolean.FALSE.equals(flag))return false;
            if(Boolean.TRUE.equals(flag))known=true;
        }
        return known;
    }
    private static boolean noTools(JSONObject api){
        return Boolean.FALSE.equals(combine(supported(api,"tool_use",null),supported(api,"function_calling",null)));
    }
    private static boolean deniesDsh(JSONObject source,String protocol){
        if(source==null||!source.has(protocol))return false;
        Object value=source.opt(protocol);
        // Unknown claim formats carry no permission or compatibility verdict.
        // Keep explicit negative claims, including an overlapping page's denial.
        if(!(value instanceof JSONObject api))return Boolean.FALSE.equals(value);
        return noTools(api)||Boolean.FALSE.equals(combine(supported(api,"supported",null),
            supported(api,"tools",null),supported(api,"streaming",null),supported(api,"supports_tools",null)));
    }
    private static Protocols protocols(ApiVendor vendor,JSONObject row,Entry item){
        var inputs=row.optJSONArray("input_modalities");
        var outputs=row.optJSONArray("output_modalities");
        if(inputs==null)inputs=row.optJSONArray("inputModalities");
        if(outputs==null)outputs=row.optJSONArray("outputModalities");
        var methods=row.optJSONArray("supportedGenerationMethods");
        boolean excluded=inputs!=null&&!contains(inputs,"text")||outputs!=null&&!contains(outputs,"text")||
            vendor==ApiVendor.CLAUDE&&"retired".equals(row.opt("lifecycle"))||
            vendor==ApiVendor.GEMINI&&methods!=null&&!contains(methods,"generateContent")&&!contains(methods,"streamGenerateContent");
        var caps=row.optJSONObject("capabilities");
        var apis=row.optJSONObject("api_capabilities");
        String chatApi=switch(vendor){
            case CLAUDE -> "anthropic_messages";
            case GEMINI -> "generateContent";
            default -> "chat_completions";
        };
        var chat=apis==null?null:apis.optJSONObject(chatApi);
        var responses=apis==null?null:apis.optJSONObject("responses");
        boolean noTools=Boolean.FALSE.equals(item.tools());
        Boolean support=combine(supported(apis,"responses",null),supported(caps,"responses",null),
            supported(row,"supports_responses",null));
        if(noTools||noTools(responses))support=false;
        boolean codeOnly="code_mode_only".equals(row.opt("tool_mode"))||
            responses!=null&&"code_mode_only".equals(responses.opt("tool_mode"));
        boolean codeDenied=Boolean.FALSE.equals(combine(supported(caps,"code_mode",null),supported(responses,"code_mode",null)));
        String dshApi=switch(vendor){
            case DEEPSEEK,CLAUDE -> "anthropic_messages";
            case OPENAI -> "responses";
            case GEMINI -> "generateContent";
            case GLM -> "chat_completions";
        };
        boolean noDsh=noTools||deniesDsh(apis,dshApi)||deniesDsh(caps,dshApi)||
            Boolean.FALSE.equals(combine(
                supported(caps,"tools",null),supported(row,"supports_"+dshApi,null)));
        return new Protocols(excluded,Boolean.FALSE.equals(supported(apis,chatApi,null)),noTools||noTools(chat),
            support,codeOnly,codeDenied,noDsh);
    }
    private static boolean contains(JSONArray array,String value){
        if(array!=null)for(int i=0;i<array.length();i++)if(value.equalsIgnoreCase(array.optString(i)))return true;
        return false;
    }
    private static Boolean supported(JSONObject object,String field,Boolean fallback){
        Object value=object==null?null:object.opt(field);
        if(value instanceof JSONObject detail)value=detail.opt("supported");
        return value instanceof Boolean result?result:fallback;
    }
    // The Gemini catalog can indicate thinking support but does not enumerate valid REST levels.
    // Use the published table only for exact known IDs. New models still work with service defaults.
    static List<String> geminiLevels(String id){
        return switch(id){
            case "gemini-3.1-flash-lite","gemini-3.5-flash-lite","gemini-3.6-flash","gemini-3-flash-preview"
                -> List.of("minimal","low","medium","high");
            case "gemini-3.1-pro-preview","gemini-3.8-flash","gemini-4-carbon" -> List.of("low","medium","high");
            case "gemini-3-pro-preview" -> List.of("low","high");
            case "gemini-4-neon","gemini-4-hydrogen" -> List.of("low","medium","high","xhigh");
            case "gemini-helium" -> List.of("minimal","low","medium","high","xhigh");
            default -> List.of();
        };
    }
    private static Entry entry(ApiVendor vendor,String id,JSONObject row){
        Entry preset=vendor.preset(id);
        Boolean image=preset==null?null:preset.image(),tools=preset==null?null:preset.tools();
        var caps=row.optJSONObject("capabilities");
        JSONArray inputs=row.optJSONArray("input_modalities");
        if(inputs==null)inputs=row.optJSONArray("inputModalities");
        boolean video=preset!=null&&preset.video(),pdf=preset!=null&&preset.pdf();
        if(inputs!=null){
            image=contains(inputs,"image");
            video=contains(inputs,"video")||contains(inputs,"video/mp4");
            pdf=contains(inputs,"pdf")||contains(inputs,"application/pdf");
        }
        // An explicit exclusion in either representation wins, even when the directory disagrees.
        if(inputs==null||Boolean.TRUE.equals(image))image=supported(caps,"image_input",image);
        var media=vendor.media((inputs==null||video)&&supported(caps,"video_input",video),
            (inputs==null||pdf)&&supported(caps,"pdf_input",pdf));
        var declared=combine(supported(caps,"tool_use",null),supported(caps,"function_calling",null),
            supported(row,"supports_tools",null),supported(row,"supports_function_calling",null));
        if(declared!=null)tools=declared;
        var levels=new ArrayList<String>();
        String defaultEffort="";
        if(preset!=null){levels.addAll(preset.model().efforts());defaultEffort=preset.model().defaultEffort();}
        if(vendor==ApiVendor.GEMINI){
            levels.clear();
            if(!Boolean.FALSE.equals(row.opt("thinking")))levels.addAll(geminiLevels(id));
        }
        if(vendor==ApiVendor.CLAUDE&&caps!=null&&caps.has("effort")){
            var effort=caps.optJSONObject("effort");
            levels.clear();
            if(Boolean.TRUE.equals(supported(caps,"effort",false)))
                for(String level:List.of("low","medium","high","xhigh","max"))
                    if(Boolean.TRUE.equals(supported(effort,level,false)))levels.add(level);
        }
        if(vendor==ApiVendor.DEEPSEEK||vendor==ApiVendor.OPENAI){
            JSONObject effort=row.optJSONObject("effort");
            JSONArray advertised=effort==null?row.optJSONArray("supported_reasoning_efforts"):effort.optJSONArray("supported_levels");
            if(advertised!=null){
                levels.clear();
                if(vendor==ApiVendor.DEEPSEEK)levels.add("none");
                for(String level:List.of("none","minimal","low","medium","high","xhigh","max"))
                    if(contains(advertised,level)&&!levels.contains(level))levels.add(level);
                defaultEffort=effort==null?"":effort.optString("default_level","");
            }
        }
        long context=row.optLong("context_window",row.optLong("max_input_tokens",row.optLong("inputTokenLimit",0)));
        long output=row.optLong("max_output_tokens",row.optLong("max_tokens",row.optLong("outputTokenLimit",0)));
        return new Entry(new Model(id,ModelProvider.toolTitle(id,tools),List.copyOf(levels),defaultEffort),image,tools,
            Math.max(0,context),Math.max(0,output),media.video(),media.pdf());
    }
}
