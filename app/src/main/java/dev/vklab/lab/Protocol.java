package dev.vklab.lab;

import org.json.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

final class Protocol {
    static final int LIMIT = 16 * 1024 * 1024;

    static JSONObject obj(Object... pairs) {
        JSONObject o = new JSONObject();
        try {
            for (int i = 0; i < pairs.length; i += 2) o.put((String)pairs[i], pairs[i+1]);
        } catch (JSONException e) { throw new IllegalArgumentException(e); }
        return o;
    }

    static String hash(String source) {
        try {
            byte[] data = source.getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    static JSONObject decode(String text) {
        try { return new JSONObject(text); }
        catch (Exception e) { return obj("error", "无效的数据"); }
    }

    static boolean same(Object a,Object b)throws JSONException{
        if(a instanceof JSONObject x&&b instanceof JSONObject y){
            if(x.length()!=y.length())return false;
            for(var it=x.keys();it.hasNext();){
                String key=it.next();
                if(!y.has(key)||!same(x.get(key),y.get(key)))return false;
            }
            return true;
        }
        if(a instanceof JSONArray x&&b instanceof JSONArray y){
            if(x.length()!=y.length())return false;
            for(int i=0;i<x.length();i++)if(!same(x.get(i),y.get(i)))return false;
            return true;
        }
        return java.util.Objects.equals(a,b);
    }
}
