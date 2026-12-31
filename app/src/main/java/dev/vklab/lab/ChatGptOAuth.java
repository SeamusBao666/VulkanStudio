package dev.vklab.lab;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;

/** The encrypted registration index never contains OAuth tokens, hints or email addresses. */
final class ChatGptOAuth {
    static final String DYNAMIC="dynamic_agent_client";
    private final JSONArray registrations;
    private String preferredClient;
    final String host;
    boolean changed;

    ChatGptOAuth(JSONObject index,JSONObject previous)throws Exception{
        String saved=index.optString("host",previous.optString("host"));
        host=saved.isEmpty()?"urn:uuid:"+UUID.randomUUID():saved;
        if(previous.has("host")&&!host.equals(previous.getString("host")))throw new IllegalArgumentException();
        registrations=index.has("registrations")?index.getJSONArray("registrations"):new JSONArray();
        changed=!index.has("host");
        preferredClient=index.optString("preferred");
        // Bind old subject-only history only to the previously validated registration.
        if(previous.has("client")&&!previous.has("label")&&find(previous.getString("client"))==null){
            var item=remember(previous.getString("client"),previous.optString("subject"));
            if(previous.has("subject"))item.put("legacyHistory",true);
        }
        // Migrate a live session before sign-out or refresh can discard its credentials.
        if(previous.has("access")&&previous.has("client")&&previous.has("subject"))
            remember(previous.getString("client"),previous.getString("subject"));
    }
    JSONObject index()throws Exception{
        var data=new JSONObject().put("host",host).put("registrations",registrations);
        if(!preferredClient.isEmpty())data.put("preferred",preferredClient);
        return data;
    }
    // An issued client is only a starting point for a new, interactive OAuth
    // exchange. Old signed-out indexes had no preference. Reuse the newest
    // validated registration before any pending registration in that case.
    JSONObject preferred()throws Exception{
        var item=find(preferredClient);
        if(item==null){
            for(int i=registrations.length()-1;i>=0;i--){
                var candidate=registrations.getJSONObject(i);
                if(candidate.has("subject")){item=candidate;break;}
                if(item==null)item=candidate;
            }
        }
        return select(item==null?null:item.getString("label"));
    }
    List<String> labels()throws Exception{
        var names=new ArrayList<String>();
        for(int i=0;i<registrations.length();i++)names.add(registrations.getJSONObject(i).getString("label"));
        return List.copyOf(names);
    }
    JSONObject select(String label)throws Exception{
        JSONObject selected=new JSONObject().put("host",host);
        if(label==null)return selected;
        int at=labels().indexOf(label);
        if(at<0)throw new IllegalArgumentException();
        var item=registrations.getJSONObject(at);
        selected.put("client",item.getString("client"));
        if(item.has("subject"))selected.put("subject",item.getString("subject"));
        return selected;
    }
    boolean forget(String label)throws Exception{
        int at=labels().indexOf(label);
        if(at<0)return false;
        if(preferredClient.equals(registrations.getJSONObject(at).getString("client")))preferredClient="";
        registrations.remove(at);
        changed=true;
        return true;
    }
    private JSONObject find(String client)throws Exception{
        for(int i=0;i<registrations.length();i++){
            var registered=registrations.getJSONObject(i);
            if(client.equals(registered.getString("client")))return registered;
        }
        return null;
    }
    static boolean issued(String client){
        return client!=null&&!DYNAMIC.equals(client)&&client.matches("[A-Za-z0-9._~-]{1,512}");
    }
    // An invalid_grant during initial exchange retains only a pending issued ID, never a login.
    JSONObject remember(String client,String subject)throws Exception{
        if(!issued(client))throw new IllegalArgumentException();
        JSONObject item=find(client);
        if(item==null){
            String label;
            var names=labels();
            do{label="ChatGPT · "+UUID.randomUUID().toString().substring(0,8).toUpperCase(Locale.ROOT);}
            while(names.contains(label));
            item=new JSONObject().put("client",client).put("label",label);
            registrations.put(item);
            changed=true;
        }
        if(!subject.isBlank()){
            if(item.has("subject")&&!subject.equals(item.getString("subject")))throw new IllegalArgumentException();
            if(!item.has("subject")){item.put("subject",subject);changed=true;}
            if(!client.equals(preferredClient)){preferredClient=client;changed=true;}
        }
        return item;
    }
    static String owner(JSONObject account)throws Exception{
        String subject=account.getString("subject");
        if(subject.isBlank())throw new IllegalArgumentException();
        if(!account.has("label")||account.optBoolean("legacyHistory"))return Protocol.hash(subject);
        return Protocol.hash(new JSONArray().put(account.getString("client")).put(subject).toString());
    }
}
