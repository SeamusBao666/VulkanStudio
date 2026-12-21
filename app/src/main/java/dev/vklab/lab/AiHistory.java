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

/** Local conversations. Only the text of completed turns is included in later prompts. */
final class AiHistory {
    private static final String ALIAS="dev.vklab.lab.ai.history.v1";
    private static final String REPLY="pending";
    private final File dir;
    private final ChatGptAuth auth;
    private final SharedPreferences prefs;

    AiHistory(Context context){
        auth=new ChatGptAuth(context);
        dir=new File(context.getNoBackupFilesDir(),"ai-history");
        prefs=context.getSharedPreferences("ai-conversations",Context.MODE_PRIVATE);
    }

    boolean enabled(){return prefs.getBoolean("remember",true);}
    void enabled(boolean on){prefs.edit().putBoolean("remember",on).apply();}
    String selected(String scope){return prefs.getString(scope,"");}
    void select(String scope,String id){prefs.edit().putString(scope,id).apply();}
    String begin(String scope){
        if(!enabled())return "";
        String id=selected(scope);
        if(id.isEmpty()){
            id=UUID.randomUUID().toString();
            select(scope,id);
        }
        return id;
    }

    private static SecretKey key(boolean create)throws Exception{
        KeyStore store=KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey existing=(SecretKey)store.getKey(ALIAS,null);
        if(existing!=null)return existing;
        if(!create)throw new IOException();
        var generator=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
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

    JSONArray turns(String id)throws Exception{
        if(id.isEmpty()||!file(id).getBaseFile().exists())return new JSONArray();
        JSONObject data=read(id);
        if(!auth.historyOwner().equals(data.getString("owner")))throw new IOException();
        return data.getJSONArray("turns");
    }
    void append(String id,String prompt,String answer)throws Exception{
        JSONArray rows=turns(id);
        rows.put(obj("user",prompt,"assistant",answer));
        write(id,obj("owner",auth.historyOwner(),"turns",rows));
    }

    // Keep complete recent pairs, in their original order. Never truncate local history here.
    static JSONArray recent(JSONArray rows,int budget)throws JSONException{
        int first=rows.length();
        while(first>0){
            int cost=rows.getJSONObject(first-1).toString().length()+1;
            if(cost>budget)break;
            budget-=cost;
            first--;
        }
        JSONArray result=new JSONArray();
        if(first==rows.length()&&first>0){
            // Even an unusually long answer should not erase the latest question.
            JSONObject latest=rows.getJSONObject(first-1);
            String answer=latest.getString("assistant");
            int end=Math.min(answer.length(),Math.max(0,budget/2));
            while(end>0){
                if(Character.isHighSurrogate(answer.charAt(end-1)))end--;
                JSONObject pair=obj("user",latest.getString("user"),"assistant",answer.substring(0,end)+"…（已截短）");
                if(pair.toString().length()<=budget){result.put(pair);break;}
                end/=2;
            }
        }
        for(int i=first;i<rows.length();i++)result.put(rows.getJSONObject(i));
        return result;
    }

    record Entry(String id,String title,int count,long time){}
    List<Entry> list()throws Exception{
        var items=new ArrayList<Entry>();
        File[] files=dir.listFiles();
        if(files!=null)for(File f:files){
            String id=f.getName();
            if(!id.matches("[a-f0-9-]{36}"))continue;
            try{
                JSONArray rows=turns(id);
                String title=rows.getJSONObject(0).getString("user").replaceAll("\\s+"," ");
                items.add(new Entry(id,title.substring(0,Math.min(title.length(),36)),rows.length(),f.lastModified()));
            }catch(Exception unreadable){
                items.add(new Entry(id,"无法读取的记录",0,f.lastModified()));
            }
        }
        items.sort(Comparator.comparingLong(Entry::time).reversed());
        return items;
    }

    // The same encrypted slot holds the latest transfer status, then the complete unread reply.
    boolean hasReply(){return file(REPLY).getBaseFile().isFile();}
    void saveReply(JSONObject reply)throws Exception{write(REPLY,reply.put("owner",auth.historyOwner()));}
    JSONObject loadReply()throws Exception{
        JSONObject data=read(REPLY);
        if(!auth.historyOwner().equals(data.getString("owner")))throw new IOException();
        return data;
    }
    void forgetReply(){file(REPLY).delete();}

    void delete(String id)throws IOException{
        file(id).delete();
        if(file(id).getBaseFile().exists())throw new IOException();
        var edit=prefs.edit();
        prefs.getAll().forEach((k,v)->{if(id.equals(v))edit.remove(k);});
        edit.apply();
    }
    void clear()throws Exception{
        prefs.edit().clear().putBoolean("remember",enabled()).apply();
        KeyStore store=KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        store.deleteEntry(ALIAS);
        File[] files=dir.listFiles();
        boolean failed=files==null&&dir.exists();
        if(files!=null)for(File f:files)if(!f.delete()&&f.exists())failed=true;
        if(failed)throw new IOException();
    }
}
