package dev.vklab.lab;

import java.io.IOException;
import java.util.List;
import java.util.ArrayList;
import org.json.JSONArray;
import org.json.JSONObject;
import static dev.vklab.lab.Protocol.obj;

/** Account-free directory fixtures for the Android picker and the offline JDK test. */
final class CatalogChecks {
    private static void check(boolean ok,String what){if(!ok)throw new AssertionError(what);}
    private static JSONArray list(Object... items){return new JSONArray(List.of(items));}
    static void run()throws Exception{
        var calls=new ArrayList<String>();
        var open=ApiCatalog.fetch(ApiVendor.OPENAI,path->{
            calls.add(path);
            return calls.size()==1?obj("data",list(obj("id","first-image-experiment")),
                "recommended_model","novel","last_id","next:page","has_more",true):
                obj("data",list(obj("id","novel"),obj("id","x","output_modalities",list("audio"))));
        });
        check(calls.equals(List.of("/v1/models","/v1/models?after=next%3Apage"))&&
            open.initial().equals("novel")&&open.list(false,true).stream().map(ModelProvider.Model::slug)
            .toList().equals(List.of("first-image-experiment","novel"))&&open.advertised("x")!=null&&open.excludes("x"),
            "API page order, recommendation or accidental ID filtering");
        var ds=ApiCatalog.fetch(ApiVendor.DEEPSEEK,path->obj("data",list(
            obj("id","unknown","api_capabilities",obj("anthropic_messages",obj("supported",false))),
            obj("id","chat","api_capabilities",obj("responses",obj("supported",false))),
            obj("id","trial","api_capabilities",obj("responses",true,"chat_completions",obj("tool_use",false))),
            obj("id","only","api_capabilities",obj("responses",obj("tool_mode","code_mode_only"))),
            obj("id","conflict","supports_responses",true,"capabilities",obj("responses",false)),
            obj("id","no-code","capabilities",obj("code_mode",false)))));
        check(ds.initial().equals("unknown")&&!ds.rejectsResponses("unknown")&&!ds.confirmsResponses("unknown")&&
            !ds.rejectsChatTools("unknown")&&ds.rejectsResponses("chat")&&!ds.rejectsChat("chat")&&
            ds.confirmsResponses("trial")&&ds.rejectsChatTools("trial")&&!ds.rejectsChat("trial")&&
            ds.requiresCodeMode("only")&&ds.rejectsCodeMode("no-code")&&ds.rejectsResponses("conflict"),
            "cross-protocol leak or undeclared capability");
        calls.clear();
        var google=ApiCatalog.fetch(ApiVendor.GEMINI,path->{
            calls.add(path);
            return calls.size()==1?obj("models",list(obj("name","models/unknown")),
                "nextPageToken","p +q"):obj("models",list(
                obj("name","models/embed","supportedGenerationMethods",list("embedContent")),
                obj("name","models/novel","supportedGenerationMethods",list("generateContent"),
                    "inputTokenLimit",4000,"outputTokenLimit",96),
                obj("name","models/bad?key=leak")));
        });
        check(calls.size()==2&&calls.get(1).endsWith("&pageToken=p+%2Bq")&&google.initial().equals("unknown")&&
            google.get("unknown")!=null&&google.get("unknown").tools()==null&&google.excludes("embed")&&
            google.advertised().size()==3&&google.get("novel").context()==4000&&google.get("novel").output()==96,
            "Gemini capabilities, missing metadata, pagination or unsafe path");
        calls.clear();
        var claude=ApiCatalog.fetch(ApiVendor.CLAUDE,path->{
            calls.add(path);
            return calls.size()==1?obj("data",list(obj("id","future","capabilities",obj(
                "image_input",obj("supported",true),"server_tools",obj("supported",false),
                "effort",obj("supported",true,"high",obj("supported",true))),"max_input_tokens",512,"max_tokens",64)),
                "has_more",true,"last_id","future"):obj("data",list(obj("id","old","lifecycle","retired")));
        });
        var info=claude.get("future");
        check(calls.size()==2&&calls.get(1).endsWith("&after_id=future")&&info.image()&&info.tools()==null&&
            info.model().efforts().equals(List.of("high"))&&info.context()==512&&info.output()==64&&claude.excludes("old"),
            "Claude lifecycle, token limits, client/server tools or pagination");
        try{
            ApiCatalog.fetch(ApiVendor.CLAUDE,path->obj("data",list(),"has_more",true,"last_id","again"));
            throw new AssertionError("looping cursor accepted");
        }catch(IOException expected){}
        var bad=ApiCatalog.fetch(ApiVendor.OPENAI,path->obj("data",list(obj("id","bad/route"),obj("id","paid"))));
        check(bad.initial().isEmpty()&&bad.get("paid")!=null,"silently stepped over invalid default");
        staleLogin(false);
        staleLogin(true);
    }

    // Deterministically finish an old GET after a later login has installed its own rows.
    private static void staleLogin(boolean sameKey)throws Exception{
        var vendor=ApiVendor.OPENAI;
        check(!vendor.ready(),"requires an empty synthetic account");
        String key="catalog-fixture-"+java.util.UUID.randomUUID();
        var latest=ApiCatalog.fetch(vendor,path->obj("data",list(obj("id","current"))));
        vendor.configure(key);
        try(var stale=new ApiProvider(vendor,new ModelProvider.Observer(){},url->
            new ProviderContract.Mock(url,obj("data",list(obj("id","stale"))).toString(),false){
                @Override public int getResponseCode(){
                    check("GET".equals(getRequestMethod())&&sent.size()==0,"unexpected inference");
                    try{
                        vendor.configure(null);
                        vendor.configure(sameKey?key:key+"-other");
                        vendor.install(vendor.profile(),latest);
                    }catch(IOException e){throw new AssertionError(e);}
                    return 200;
                }
            })){
            try{stale.models(false);throw new AssertionError("old account response accepted");}
            catch(IOException expected){check(vendor.directorySnapshot()==latest&&!stale.sessionActive(),"old catalog replaced login");}
        }finally{vendor.configure(null);}
    }
    public static void main(String[] args)throws Exception{
        run();
        System.out.println("PASS offline catalog metadata, pagination, protocol isolation and stale account responses");
    }
}
