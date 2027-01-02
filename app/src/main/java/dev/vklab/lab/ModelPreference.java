package dev.vklab.lab;

import android.content.Context;
import java.io.IOException;
import java.util.List;
import dev.vklab.lab.ModelProvider.Model;
import dev.vklab.lab.ModelProvider.Selection;

/** Reconcile a remembered selection against this login's directory. No key, account,
 * custom ID, display name or provider response is stored, and no entry grants model access. */
final class ModelPreference {
    private ModelPreference(){}
    private static final String STORE="agent_model_v1";
    record Saved(Selection choice,boolean automatic){}

    // The UI calls only inside the current account/generation check. Temporary logins use
    // the panel's in-memory choice. A locked, missing or unidentified account has no slot.
    private static String slot(Context c,ApiVendor vendor,ChatGptAuth auth){
        if(ApiVendor.selected!=vendor||LocalProfile.active())return null;
        if(vendor!=null){
            if(!vendor.ready()||vendor.profile().isEmpty()||!ApiKeyStorage.saved(c,vendor))return null;
            return Protocol.hash(STORE+"/"+vendor.name()+"/"+vendor.profile());
        }
        if(auth==null||auth.planSession()<0||!auth.kept())return null;
        try{
            String owner=auth.historyOwner();
            return owner.isEmpty()?null:Protocol.hash(STORE+"/CHATGPT/"+owner);
        }catch(IOException unknown){return null;}
    }
    static Saved read(Context c,ApiVendor vendor,ChatGptAuth auth,List<Model> available){
        String slot=slot(c,vendor,auth);
        if(slot==null)return null;
        String value=c.getSharedPreferences(STORE,Context.MODE_PRIVATE).getString(slot,null);
        return value==null?null:match(slot,value,available);
    }
    static void write(Context c,ApiVendor vendor,ChatGptAuth auth,Selection choice,boolean automatic){
        String slot=slot(c,vendor,auth);
        if(slot==null)return;
        var edit=c.getSharedPreferences(STORE,Context.MODE_PRIVATE).edit();
        if(choice.slug().isEmpty()){
            if(automatic)edit.remove(slot).apply();
        }else edit.putString(slot,encode(slot,choice,automatic)).apply();
    }
    static String encode(String slot,Selection choice,boolean automatic){
        String model=Protocol.hash(slot+"\n"+choice.slug());
        return (automatic?"A":"E")+model+Protocol.hash(model+"\n"+choice.effort());
    }
    static Saved match(String slot,String value,List<Model> available){
        boolean automatic=value.startsWith("A");
        if((automatic||value.startsWith("E"))&&value.length()==129){
            for(var item:available){
                String model=Protocol.hash(slot+"\n"+item.slug());
                if(!value.startsWith(model,1))continue;
                if(value.endsWith(Protocol.hash(model+"\n")))return new Saved(new Selection(item.slug(),""),automatic);
                for(String effort:item.efforts())if(value.endsWith(Protocol.hash(model+"\n"+effort)))
                    return new Saved(new Selection(item.slug(),effort),automatic);
            }
        }
        // Distinct from "no preference". A missing model or effort never resets the price tier.
        return new Saved(Selection.AUTO,automatic);
    }
}
