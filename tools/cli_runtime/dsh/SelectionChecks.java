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
            check(AiMenus.engineNote(DSH,0)==R.string.dsh_entry);
            check(CodexDriver.unavailable(DSH,null,PRO)!=0);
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
