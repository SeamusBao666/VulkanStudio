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
    }
    private final Map<String,Entry> entries;
    private final Set<String> incompatible;
    private final String initial;
    String initial(){return entries.containsKey(initial)?initial:"";}

    private final ApiVendor vendor;
    // Explicit protocol exclusions apply only to Codex. They must not hide working ADK models.
    private final Set<String> noResponses;
    private ApiCatalog(ApiVendor vendor,Map<String,Entry> source,Set<String> incompatible,Set<String> noResponses,String initial){
        this.initial=initial;
        this.vendor=vendor;
        this.noResponses=Set.copyOf(noResponses);
        entries=Collections.unmodifiableMap(new LinkedHashMap<>(source));
        this.incompatible=Set.copyOf(incompatible);
    }
    boolean rejectsResponses(String id){return noResponses.contains(id)||excludes(id);}
    Collection<Entry> advertised(){return entries.values();}
    boolean excludes(String id){return incompatible.contains(id);}
    static boolean validId(ApiVendor vendor,String id){
        if(id==null||id.contains("..")||!id.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,191}"))return false;
        // Gemini inserts the ID into a URL path. Only OpenAI fine-tune IDs need colons.
        return !id.contains(":")||vendor==ApiVendor.OPENAI&&id.startsWith("ft:")&&id.length()>3;
    }
    // Keep metadata even for new model families which automatic discovery does not list yet.
    Entry advertised(String id){return entries.get(id);}
    Entry get(String id){return entries.containsKey(id)&&chat(vendor,id)?entries.get(id):null;}
    List<Model> list(boolean image,boolean agent){
        return entries.values().stream().filter(e->chat(vendor,e.model().slug())&&e.usable(image,agent)).map(Entry::model).toList();
    }
    interface Page { JSONObject read(String path)throws Exception; }
    static ApiCatalog fetch(ApiVendor vendor,Page page)throws Exception{
        var first=new ModelProvider.Recommendation();
        var all=new LinkedHashMap<String,Entry>();
        var incompatible=new HashSet<String>();
        var noResponses=new HashSet<String>();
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
            boolean gemini=vendor==ApiVendor.GEMINI;
            JSONArray models=root.getJSONArray(gemini?"models":"data");
            for(int i=0;i<models.length();i++){
                var row=models.getJSONObject(i);
                String raw=row.opt(gemini?"name":"id") instanceof String value?value:"";
                first.accept(root,row,gemini&&raw.startsWith("models/")?raw.substring(7):raw);
                if(raw.isEmpty())continue;
                String id=raw;
                if(gemini){
                    if(!id.startsWith("models/"))continue;
                    id=id.substring(7);
                    if(!contains(row.optJSONArray("supportedGenerationMethods"),"generateContent")){
                        if(validId(vendor,id))incompatible.add(id);
                        continue;
                    }
                }
                // Never treat a returned identifier as a URL, query, path or instruction.
                if(!validId(vendor,id))continue;
                if(vendor==ApiVendor.OPENAI||vendor==ApiVendor.DEEPSEEK){
                    var caps=row.optJSONObject("capabilities");
                    // Per-protocol flags never cross over from Anthropic Messages or Chat Completions.
                    var apis=row.optJSONObject("api_capabilities");
                    var responses=apis==null?null:apis.optJSONObject("responses");
                    if(Boolean.FALSE.equals(supported(apis,"responses",null))||
                        Boolean.FALSE.equals(supported(responses,"tool_use",null))||
                        Boolean.FALSE.equals(supported(responses,"function_calling",null))||
                        Boolean.FALSE.equals(supported(caps,"responses",null))||
                        Boolean.FALSE.equals(supported(row,"supports_responses",null))||
                        Boolean.FALSE.equals(supported(row,"supports_function_calling",null))||
                        Boolean.FALSE.equals(supported(row,"supports_tools",null))||
                        Boolean.FALSE.equals(supported(caps,"function_calling",null))||
                        Boolean.FALSE.equals(supported(caps,"tool_use",null))||
                        (("code_mode_only".equals(row.opt("tool_mode"))||responses!=null&&
                          "code_mode_only".equals(responses.opt("tool_mode")))&&!"deepseek-flash".equals(id))||
                        ("deepseek-flash".equals(id)&&(Boolean.FALSE.equals(supported(caps,"code_mode",null))||
                          Boolean.FALSE.equals(supported(responses,"code_mode",null)))))
                        noResponses.add(id);
                }
                var entry=entry(vendor,id,row);
                if(entry==null)incompatible.add(id);
                else all.putIfAbsent(id,entry);
            }
            if(gemini)cursor=root.optString("nextPageToken","");
            else if(root.optBoolean("has_more")){
                cursor=root.getString("last_id");
                if(cursor.isEmpty()||vendor==ApiVendor.DEEPSEEK)throw new IOException();
            }else cursor="";
            if(cursor.isEmpty()){
                incompatible.forEach(all::remove);
                return new ApiCatalog(vendor,all,incompatible,noResponses,first.id());
            }
            if(cursor.length()>4096||!cursors.add(cursor))throw new IOException();
        }
        throw new IOException();
    }
    // A custom ID is a payload field on the selected first-party endpoint, never a URL or an instruction.
    static boolean codexText(ApiVendor vendor,String id,boolean advertised){
        if(!validId(vendor,id))return false;
        String s=id.toLowerCase(Locale.ROOT);
        if(s.startsWith("sk-")||s.startsWith("aiza")||s.startsWith("claude-")||s.startsWith("gemini-")||
            s.startsWith("glm-")||s.startsWith("deepseek-")&&vendor!=ApiVendor.DEEPSEEK||
            vendor==ApiVendor.DEEPSEEK&&!s.startsWith("deepseek-")&&!advertised)return false;
        if(vendor==ApiVendor.OPENAI&&!advertised&&!s.startsWith("codex")&&!s.startsWith("gpt-")
            &&!s.startsWith("chatgpt-")&&!s.startsWith("ft:")&&!s.matches("o[0-9].*"))return false;
        return textFamily(s);
    }
    private static boolean chat(ApiVendor vendor,String id){
        String s=id.toLowerCase(Locale.ROOT);
        if(vendor==ApiVendor.CLAUDE)return s.startsWith("claude-");
        if(vendor==ApiVendor.OPENAI&&!(s.startsWith("gpt-")||s.startsWith("chatgpt-")||
                s.startsWith("ft:")||s.matches("o[0-9].*")))return false;
        return !s.contains("codex")&&textFamily(s);
    }
    private static boolean textFamily(String s){
        for(String skip:List.of("embedding","moderation","realtime","audio","speech","transcribe","-tts",
                "image","imagen","vision-preview","video","robotics","computer-use","deep-research"))
            if(s.contains(skip))return false;
        return true;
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
        JSONArray inputs=row.optJSONArray("input_modalities"),outputs=row.optJSONArray("output_modalities");
        if(inputs==null)inputs=row.optJSONArray("inputModalities");
        if(outputs==null)outputs=row.optJSONArray("outputModalities");
        boolean video=preset!=null&&preset.video(),pdf=preset!=null&&preset.pdf();
        if(inputs!=null){
            if(!contains(inputs,"text"))return null;
            image=contains(inputs,"image");
            video=contains(inputs,"video")||contains(inputs,"video/mp4");
            pdf=contains(inputs,"pdf")||contains(inputs,"application/pdf");
        }
        // An explicit exclusion in either representation wins, even when the directory disagrees.
        video=vendor==ApiVendor.GEMINI&&(inputs==null||video)&&supported(caps,"video_input",video);
        pdf=vendor==ApiVendor.GEMINI&&(inputs==null||pdf)&&supported(caps,"pdf_input",pdf);
        if(outputs!=null&&!contains(outputs,"text"))return null;
        if(inputs==null||Boolean.TRUE.equals(image))image=supported(caps,"image_input",image);
        tools=supported(caps,"tool_use",supported(caps,"function_calling",supported(row,"supports_tools",tools)));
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
        long output=row.optLong("max_output_tokens",row.optLong("outputTokenLimit",0));
        return new Entry(new Model(id,ModelProvider.toolTitle(id,tools),List.copyOf(levels),defaultEffort),image,tools,
            Math.max(0,context),Math.max(0,output),video,pdf);
    }
}
