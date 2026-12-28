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
    private ApiCatalog(Map<String,Entry> source){entries=Collections.unmodifiableMap(new LinkedHashMap<>(source));}
    Entry get(String id){return entries.get(id);}
    List<Model> list(boolean image,boolean agent){
        return entries.values().stream().filter(e->e.usable(image,agent)).map(Entry::model).toList();
    }
    interface Page { JSONObject read(String path)throws Exception; }
    static ApiCatalog fetch(ApiVendor vendor,Page page)throws Exception{
        var all=new LinkedHashMap<String,Entry>();
        var cursors=new HashSet<String>();
        String cursor="";
        for(int n=0;n<12;n++){
            String encoded=URLEncoder.encode(cursor,UTF_8);
            String path=switch(vendor){
                case OPENAI -> "/v1/models"+(n==0?"":"?after="+encoded);
                case CLAUDE -> "/v1/models?limit=100"+(n==0?"":"&after_id="+encoded);
                case GEMINI -> "/v1beta/models?pageSize=1000"+(n==0?"":"&pageToken="+encoded);
                case DEEPSEEK -> "/models";
            };
            JSONObject root=page.read(path);
            boolean gemini=vendor==ApiVendor.GEMINI;
            JSONArray models=root.getJSONArray(gemini?"models":"data");
            for(int i=0;i<models.length();i++){
                var row=models.getJSONObject(i);
                if(!(row.opt(gemini?"name":"id") instanceof String id))continue;
                if(gemini){
                    if(!id.startsWith("models/")||id.contains(":")||!contains(row.optJSONArray("supportedGenerationMethods"),"generateContent"))continue;
                    id=id.substring(7);
                }
                // Never treat a returned identifier as a URL, query, path or instruction.
                if(!id.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,191}")||!chat(vendor,id))continue;
                var entry=entry(vendor,id,row);
                if(entry!=null)all.putIfAbsent(id,entry);
            }
            if(gemini)cursor=root.optString("nextPageToken","");
            else if(root.optBoolean("has_more")){
                cursor=root.getString("last_id");
                if(cursor.isEmpty()||vendor==ApiVendor.DEEPSEEK)throw new IOException();
            }else cursor="";
            if(cursor.isEmpty()){
                return new ApiCatalog(all);
            }
            if(cursor.length()>4096||!cursors.add(cursor))throw new IOException();
        }
        throw new IOException();
    }
    private static boolean chat(ApiVendor vendor,String id){
        String s=id.toLowerCase(Locale.ROOT);
        if(vendor==ApiVendor.CLAUDE)return s.startsWith("claude-");
        if(vendor==ApiVendor.OPENAI&&!(s.startsWith("gpt-")||s.startsWith("chatgpt-")||
                s.startsWith("ft:")||s.matches("o[0-9].*")))return false;
        for(String skip:List.of("embedding","moderation","realtime","audio","speech","transcribe","-tts",
                "image","imagen","vision-preview","video","robotics","computer-use","codex","deep-research"))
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
