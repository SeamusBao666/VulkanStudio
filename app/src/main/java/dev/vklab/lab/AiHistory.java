package dev.vklab.lab;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import java.io.*;
import java.security.KeyStore;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import org.json.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static dev.vklab.lab.Protocol.obj;

/** Local conversations. Only compact user and assistant text is used for automatic follow-ups. */
final class AiHistory {
    private final String alias,profile;
    private static final String DIRECTORY="ai-history",REPLY="pending";
    // Startup collection must protect unread projects before any account is
    // selected. Check only the slot's existence, without opening private history.
    static boolean mayHavePendingReply(Context context){
        File[] dirs=context.getNoBackupFilesDir().listFiles((parent,name)->
            name.equals(DIRECTORY)||name.startsWith(DIRECTORY+"-"));
        if(dirs==null)return true;
        for(File dir:dirs)if(new File(dir,REPLY).isFile())return true;
        return false;
    }
    private final File dir;
    private final ChatGptAuth auth;
    private final AiHistory legacy;
    private final SharedPreferences prefs;

    AiHistory(Context context){this(context,null,false);}
    AiHistory(Context context,ApiVendor vendor){this(context,vendor,vendor==null&&LocalProfile.active());}
    private AiHistory(Context context,ApiVendor vendor,boolean local){
        legacy=null;
        auth=vendor==null&&!local?new ChatGptAuth(context):null;
        profile=local?LocalModel.SHA:vendor==null?"":vendor.profile();
        String suffix=local?"-LOCAL-"+profile:vendor==null?"":"-"+vendor.name()+"-"+profile;
        alias="dev.vklab.lab.ai.history.v1"+suffix;
        dir=new File(context.getNoBackupFilesDir(),DIRECTORY+suffix);
        prefs=context.getSharedPreferences("ai-conversations"+suffix,Context.MODE_PRIVATE);
    }
    // Panels may exist before login. Resolve a plan store at the operation
    // boundary, never pin the signed-out state or use a different user's slot.
    private AiHistory(AiHistory root,String owner){
        legacy=root;
        auth=null;
        profile=owner.matches("[a-f0-9]{64}")?owner:"";
        prefs=root.prefs;
        String suffix="-CHATGPT-"+profile;
        alias=root.alias+suffix;
        dir=new File(root.dir.getParentFile(),DIRECTORY+suffix);
    }
    static AiHistory forSignOut(Context context){
        var root=new AiHistory(context);
        return new AiHistory(root,root.auth.ownerForRemoval());
    }
    boolean identified(){return !profile.isEmpty();}
    String profileId(){return profile;} // Already scoped, opaque account identity. Never opens credentials.
    AiHistory scoped()throws IOException{
        return auth==null?this:new AiHistory(this,auth.historyOwner());
    }
    private String owner()throws IOException{
        if(auth!=null)return auth.historyOwner();
        if(profile.isEmpty())throw new IOException("还没有配置 API Key");
        return profile;
    }

    boolean enabled(){return prefs.getBoolean("remember",true);}
    void enabled(boolean on){prefs.edit().putBoolean("remember",on).apply();}
    // Keep one selected conversation per account across project switches. Migrate only the
    // selected thread of the first workspace, never combine project histories.
    private String selectionKey(String scope){
        try{return "active-conversation/"+owner();}
        catch(IOException unavailable){return scope;}
    }
    String selected(String scope){
        String key=selectionKey(scope);
        if(auth!=null&&key.equals(scope))return "";
        if(!key.equals(scope)&&!prefs.contains(key)){
            String old=prefs.getString(scope,"");
            if(auth!=null&&!old.isEmpty())try{
                var store=scoped();
                if(!old.matches("[a-f0-9-]{36}")||!store.file(old).getBaseFile().isFile()&&!store.ownsLegacy(old))old="";
            }catch(IOException unavailable){return "";}
            prefs.edit().putString(key,old).apply();
        }
        return prefs.getString(key,"");
    }
    void select(String scope,String id){
        String key=selectionKey(scope);
        if(auth==null||!key.equals(scope))prefs.edit().putString(key,id).apply();
    }
    String begin(String scope){
        if(!enabled())return "";
        String id=selected(scope);
        if(id.isEmpty()){
            id=UUID.randomUUID().toString();
            select(scope,id);
        }
        return id;
    }

    private SecretKey key(boolean create)throws Exception{
        KeyStore store=KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey existing=(SecretKey)store.getKey(alias,null);
        if(existing!=null)return existing;
        if(!create)throw new IOException();
        var generator=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build());
        return generator.generateKey();
    }

    private AtomicFile file(String id){
        if(!id.equals(REPLY)&&!id.matches("[a-f0-9-]{36}"))throw new IllegalArgumentException();
        return new AtomicFile(new File(dir,id));
    }

    // Disk and Keystore operations run on the history executor, serially with deletions.
    private void write(String id,JSONObject data)throws Exception{
        var cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE,key(true));
        cipher.updateAAD(id.getBytes(UTF_8));
        byte[] iv=cipher.getIV();
        if(iv.length!=12)throw new IOException();
        byte[] encoded=cipher.doFinal(data.toString().getBytes(UTF_8));
        AtomicFile dst=file(id);
        FileOutputStream out=dst.startWrite();
        try{
            out.write(iv);
            out.write(encoded);
            dst.finishWrite(out);
        }catch(Exception e){
            dst.failWrite(out);
            throw e;
        }
    }
    private JSONObject read(String id)throws Exception{
        byte[] record=file(id).readFully();
        if(record.length<28)throw new IOException();
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,key(false),new GCMParameterSpec(128,record,0,12));
        cipher.updateAAD(id.getBytes(UTF_8));
        return new JSONObject(new String(cipher.doFinal(record,12,record.length-12),UTF_8));
    }

    // Older plan profiles shared a directory and key. Check the encrypted
    // owner before reading, migrating or removing any legacy record.
    private boolean ownsLegacy(String id){
        if(legacy==null||!identified())return false;
        try{
            var old=legacy.file(id).getBaseFile();
            return (old.exists()||new File(old+".bak").exists())&&profile.equals(legacy.read(id).getString("owner"));
        }catch(Exception unknown){return false;}
    }
    private void migrate(String id)throws Exception{
        if(legacy==null||!ownsLegacy(id))return;
        if(!file(id).getBaseFile().exists()){
            var record=legacy.read(id);
            if(!profile.equals(record.getString("owner")))throw new IOException();
            long timestamp=legacy.file(id).getBaseFile().lastModified();
            write(id,record);
            if(timestamp>0)file(id).getBaseFile().setLastModified(timestamp);
        }
        legacy.file(id).delete();
    }
    JSONArray turns(String id)throws Exception{
        if(id.isEmpty())return new JSONArray();
        if(auth!=null)return scoped().turns(id);
        migrate(id);
        if(!file(id).getBaseFile().exists())return new JSONArray();
        JSONObject data=read(id);
        if(!owner().equals(data.getString("owner")))throw new IOException();
        return data.getJSONArray("turns");
    }
    void append(String id,String prompt,String answer)throws Exception{
        append(id,prompt,answer,null);
    }
    void append(String id,String prompt,String answer,JSONArray dialogue)throws Exception{
        append(id,prompt,answer,dialogue,false,"",null);
    }
    void append(String id,String prompt,String answer,JSONArray dialogue,boolean interrupted,String usage,JSONArray changes)throws Exception{
        if(auth!=null){scoped().append(id,prompt,answer,dialogue,interrupted,usage,changes);return;}
        JSONArray rows=turns(id);
        JSONObject row=obj("user",prompt,"assistant",answer);
        if(interrupted)row.put("interrupted",true);
        if(changes!=null&&changes.length()>0)row.put("changes",changes);
        if(!usage.isEmpty())row.put("usage",usage);
        if(dialogue!=null&&dialogue.length()>1)row.put("dialogue",dialogue);
        rows.put(row);
        write(id,obj("owner",owner(),"turns",rows));
    }
    // Preserve in-task questions and replies for display. Older turns have just one pair.
    static void messages(JSONObject row,java.util.function.BiConsumer<Boolean,String> emit){
        JSONArray dialogue=row.optJSONArray("dialogue");
        if(dialogue==null)emit.accept(true,row.optString("user"));
        else for(int i=0;i<dialogue.length();i++){
            JSONObject item=dialogue.optJSONObject(i);
            if(item!=null)emit.accept(item.has("user"),item.optString(item.has("user")?"user":"assistant"));
        }
        emit.accept(false,row.optString("assistant"));
    }
    // Keep the latest instructions and outcome even when one answer contains a whole source file.
    // Explicit recall is paged backwards from newest, within this conversation only.
    static JSONObject context(JSONArray rows,int offset,String query,int budget)throws JSONException{
        JSONArray recent=new JSONArray();
        int index=rows.length()-1-offset;
        List<JSONObject> reverse=new ArrayList<>();
        for(;index>=0;index--){
            JSONObject row=rows.getJSONObject(index);
            String prompt=row.optString("user"),reply=row.optString("assistant");
            if(!query.isEmpty()&&!prompt.contains(query)&&!reply.contains(query))continue;
            int n=reverse.isEmpty()?Math.max(160,budget/2-48):150;
            var shortRow=obj("user",excerpt(prompt,n),"assistant",excerpt(reply,n));
            if(row.optBoolean("interrupted"))shortRow.put("interrupted",true);
            if(reverse.isEmpty()&&row.has("changes")){
                var changes=TaskChanges.from(row.optJSONArray("changes"));
                if(!changes.empty())shortRow.put("changed",StudioActions.clip(changes.summary(),160));
            }
            int size=shortRow.toString().length()+1;
            if(size>budget&&!reverse.isEmpty())break;
            while(size>budget&&n>16){
                n/=2;
                shortRow.put("user",excerpt(prompt,n)).put("assistant",excerpt(reply,n));
                if(n<120)shortRow.remove("changed");
                size=shortRow.toString().length()+1;
            }
            reverse.add(shortRow);
            budget-=size;
        }
        for(int i=reverse.size()-1;i>=0;i--)recent.put(reverse.get(i));
        return obj("history",recent,"next",index<0?null:rows.length()-1-index);
    }
    private static JSONObject pair(JSONObject row){
        return obj("user",row.optString("user"),"assistant",row.optString("assistant"));
    }

    // Keep complete recent pairs, in their original order. Never truncate local history here.
    static JSONArray recent(JSONArray rows,int budget)throws JSONException{
        int first=rows.length();
        while(first>0){
            int cost=pair(rows.getJSONObject(first-1)).toString().length()+1;
            if(cost>budget)break;
            budget-=cost;
            first--;
        }
        JSONArray result=new JSONArray();
        if(first==rows.length()&&first>0){
            // Even an unusually long answer should not erase the latest question.
            JSONObject latest=rows.getJSONObject(first-1);
            String prompt=latest.getString("user"),answer=latest.getString("assistant");
            // Long turns can include several follow-ups. Preserve the initial request
            // and the most recent clarification, even if the request alone is over budget.
            for(int size=budget/2;size>0;size/=2){
                JSONObject pair=obj("user",excerpt(prompt,size),"assistant",excerpt(answer,size));
                if(pair.toString().length()<=budget){result.put(pair);break;}
            }
        }
        for(int i=first;i<rows.length();i++)result.put(pair(rows.getJSONObject(i)));
        return result;
    }
    private static String excerpt(String text,int size){
        if(text.length()<=size)return text;
        int end=size/2,start=text.length()-(size-end);
        if(end>0&&Character.isHighSurrogate(text.charAt(end-1)))end--;
        if(Character.isLowSurrogate(text.charAt(start)))start++;
        return text.substring(0,end)+"…（已截短）…"+text.substring(start);
    }

    record Entry(String id,String title,int count,long time){}
    List<Entry> list()throws Exception{
        if(auth!=null){
            if(!auth.signedIn()||auth.locked())return List.of();
            return scoped().list();
        }
        if(legacy!=null){
            File[] old=legacy.dir.listFiles();
            if(old!=null)for(File f:old)if(f.getName().matches("[a-f0-9-]{36}"))migrate(f.getName());
        }
        var items=new ArrayList<Entry>();
        File[] files=dir.listFiles();
        if(files!=null)for(File f:files){
            String id=f.getName();
            if(!id.matches("[a-f0-9-]{36}"))continue;
            try{
                JSONArray rows=turns(id);
                JSONObject first=rows.getJSONObject(0);
                JSONArray dialogue=first.optJSONArray("dialogue");
                if(dialogue!=null&&dialogue.length()>0)first=dialogue.getJSONObject(0);
                String title=first.getString("user").replaceAll("\\s+"," ");
                if(title.codePointCount(0,title.length())>36)title=title.substring(0,title.offsetByCodePoints(0,36))+"…";
                items.add(new Entry(id,title,rows.length(),f.lastModified()));
            }catch(Exception unreadable){
                items.add(new Entry(id,"无法读取的记录",0,f.lastModified()));
            }
        }
        items.sort(Comparator.comparingLong(Entry::time).reversed());
        return items;
    }

    // The same encrypted slot holds the latest transfer status, then the complete unread reply.
    boolean hasReply(){
        if(auth!=null)try{return scoped().hasReply();}catch(IOException unavailable){return false;}
        return file(REPLY).getBaseFile().isFile()||ownsLegacy(REPLY);
    }
    void saveReply(JSONObject reply)throws Exception{
        if(auth!=null){scoped().saveReply(reply);return;}
        write(REPLY,reply.put("owner",owner()));
        if(ownsLegacy(REPLY))legacy.file(REPLY).delete();
    }
    JSONObject loadReply()throws Exception{
        if(auth!=null)return scoped().loadReply();
        migrate(REPLY);
        JSONObject data=read(REPLY);
        if(!owner().equals(data.getString("owner")))throw new IOException();
        return data;
    }
    void forgetReply(){
        if(auth!=null){
            try{scoped().forgetReply();}catch(IOException unavailable){ /* No account to delete from. */ }
            return;
        }
        file(REPLY).delete();
        if(ownsLegacy(REPLY))legacy.file(REPLY).delete();
    }

    private boolean selection(String key){
        return legacy==null||!key.startsWith("active-conversation/")||key.equals("active-conversation/"+profile);
    }
    void delete(String id)throws IOException{
        if(auth!=null){scoped().delete(id);return;}
        if(ownsLegacy(id))legacy.file(id).delete();
        else if(legacy!=null&&!file(id).getBaseFile().exists())return;
        file(id).delete();
        if(file(id).getBaseFile().exists())throw new IOException();
        var edit=prefs.edit();
        prefs.getAll().forEach((k,v)->{if(id.equals(v)&&selection(k))edit.remove(k);});
        edit.apply();
    }
    void clear()throws Exception{
        if(auth!=null){
            if(auth.signedIn()&&!auth.locked())scoped().clear();
            return;
        }
        if(legacy==null)prefs.edit().clear().putBoolean("remember",enabled()).apply();
        else{
            if(!identified())return;
            var edit=prefs.edit().remove("active-conversation/"+profile);
            File[] old=legacy.dir.listFiles();
            if(old==null&&legacy.dir.exists())throw new IOException();
            if(old!=null)for(File item:old){
                String id=item.getName().replaceFirst("[.](bak|new)$","");
                if(!ownsLegacy(id))continue;
                legacy.file(id).delete();
                if(legacy.file(id).getBaseFile().exists())throw new IOException();
                prefs.getAll().forEach((k,v)->{if(id.equals(v)&&selection(k))edit.remove(k);});
            }
            prefs.getAll().forEach((k,v)->{
                if(selection(k)&&v instanceof String id&&id.matches("[a-f0-9-]{36}")&&file(id).getBaseFile().exists())edit.remove(k);
            });
            if(!edit.commit())throw new IOException();
        }
        KeyStore store=KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        store.deleteEntry(alias);
        File[] files=dir.listFiles();
        boolean failed=files==null&&dir.exists();
        if(files!=null)for(File f:files)if(!f.delete()&&f.exists())failed=true;
        if(failed)throw new IOException();
    }
}
