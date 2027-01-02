package dev.vklab.lab;

import java.util.*;
import org.json.JSONArray;
import static dev.vklab.lab.AgentDriver.Engine.DSH;
import static dev.vklab.lab.ApiVendor.DEEPSEEK;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.ProviderChecks.*;

/** Real picker and dispatch predicates, with a synthetic catalog. No Activity or permission grant. */
public final class SelectionChecks {
    public static void main(String[] args)throws Exception{
        DEEPSEEK.configure(KEY);
        try{
            check(AgentCompatibility.engines().contains(DSH));
            check(DshRoute.bundled(1,DEEPSEEK)&&DshRoute.bundled(2,DEEPSEEK));
            check(!DshRoute.bundled(2,null)&&!DshRoute.bundled(1,null));
            for(var account:ApiVendor.values()){
                check(!DshRoute.bundled(0,account)&&!DshRoute.bundled(3,account));
            }
            check(AiMenus.engineNote(DSH,0)==(BuildConfig.DSH_STANDALONE?R.string.dsh_standalone_entry:R.string.dsh_entry));
            check(CodexDriver.unavailable(DSH,null,PRO)==R.string.dsh_plan);
            for(var account:ApiVendor.values())if(account!=DEEPSEEK){
                account.configure(KEY);
                try{
                    var id=account==ApiVendor.GLM?"glm-4.7-flash":"future-text-model";
                    var pick=new ModelProvider.Selection(id,"");
                    check(DSH.supports(account.name()));
                    check(CodexDriver.resolveDefault(null,DSH,account,pick).equals(pick));
                    check(!DshRoute.bundled(1,account)&&DshRoute.bundled(2,account));
                    if(account!=ApiVendor.GLM){
                        check(CodexDriver.unavailable(DSH,account,pick)!=0);
                        String method=switch(account){case OPENAI->"responses";case CLAUDE->"anthropic_messages";default->"generateContent";};
                        var row=obj("id",id,"name","models/"+id,"supportedGenerationMethods",new JSONArray().put("generateContent"));
                        var list=obj("data",new JSONArray().put(row),"models",new JSONArray().put(row));
                        account.install(account.profile(),ApiCatalog.fetch(account,path->list));
                        check(CodexDriver.unavailable(DSH,account,pick)==0);
                        check(CodexDriver.unavailable(DSH,account,new ModelProvider.Selection(id,"unknown"))!=0);
                        for(Object unknown:List.of("unspecified",obj(method,"preview"))){
                            row.put("api_capabilities",unknown);
                            account.install(account.profile(),ApiCatalog.fetch(account,path->list));
                            check(CodexDriver.unavailable(DSH,account,pick)==0);
                        }
                        row.put("api_capabilities",obj(method,obj("streaming",false)));
                        account.install(account.profile(),ApiCatalog.fetch(account,path->list));
                        check(CodexDriver.unavailable(DSH,account,pick)!=0);
                        row.put("api_capabilities",obj(method,false));
                        account.install(account.profile(),ApiCatalog.fetch(account,path->list));
                        check(CodexDriver.unavailable(DSH,account,pick)!=0);
                    }else{
                        check(CodexDriver.unavailable(DSH,account,pick)==0);
                        var custom=new ModelProvider.Selection("glm-future-model","");
                        check(CodexDriver.unavailable(DSH,account,custom,true)==0);
                        check(CodexDriver.unavailable(DSH,account,custom)!=0);
                        check(account.rememberCustom(custom.slug()));
                        check(CodexDriver.unavailable(DSH,account,custom)==0);
                    }
                }finally{account.configure(null);}
            }
            for(var v:ApiVendor.values())if(v!=DEEPSEEK)check(CodexDriver.unavailable(DSH,v,PRO)!=0);
            check(CodexDriver.unavailable(DSH,DEEPSEEK,PRO)!=0);
            var rows=catalog(listed().put("effort",obj("default_level","low",
                "supported_levels",new JSONArray(List.of("low","high")))),
                obj("id","unsupported","api_capabilities",obj("anthropic_messages",false)));
            DEEPSEEK.install(DEEPSEEK.profile(),rows);
            check(CodexDriver.unavailable(DSH,DEEPSEEK,PRO)==0);
            check(CodexDriver.unavailable(DSH,DEEPSEEK,PRO,true)!=0);
            check(CodexDriver.unavailable(DSH,DEEPSEEK,new ModelProvider.Selection("unsupported",""))!=0);
            check(CodexDriver.unavailable(DSH,DEEPSEEK,new ModelProvider.Selection("unlisted",""))!=0);
            check(CodexDriver.unavailable(DSH,DEEPSEEK,new ModelProvider.Selection(ID,"xhigh"))!=0);
            check(CodexDriver.resolveDefault(null,DSH,DEEPSEEK,PRO).equals(PRO));
            check(CodexDriver.resolveDefault(null,DSH,DEEPSEEK,new ModelProvider.Selection(ID,"")).effort().equals("low"));
            check(CodexDriver.resolveDefault(null,DSH,DEEPSEEK,ModelProvider.Selection.AUTO).slug().isEmpty());
            DEEPSEEK.configure(UUID.randomUUID().toString());
            check(CodexDriver.unavailable(DSH,DEEPSEEK,PRO)!=0);
            System.out.println("DSH selection PASS "+checks);
        }finally{DEEPSEEK.configure(null);}
    }
}
