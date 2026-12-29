package dev.vklab.lab;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import dev.vklab.lab.web.BrowserTransport;
import dev.vklab.lab.web.PublicAddress;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** The persistent bookmark store contains no WebView, bitmap, history or site credentials.
 * Use the same validated public destinations for local and Agent operations. */
final class WebBookmarks {
    record Item(int id,String name,String url,boolean desktop){
        String site(){return Uri.parse(url).getHost();}
        JSONObject summary(){return Protocol.obj("bookmark",id,"name",name,"site",site(),"layout",desktop?"desktop":"mobile");}
    }
    private final SharedPreferences prefs;
    WebBookmarks(Context context){prefs=context.getSharedPreferences("browser-bookmarks",Context.MODE_PRIVATE);}
    static String address(String raw){
        if(raw==null||PersonalWindow.origin(raw)==null||BrowserPolicy.sensitive(raw))return null;
        String normal=PublicAddress.normalize(raw);
        if(normal!=null)return normal;
        return BrowserTransport.bookmarkResult(raw);
    }
    private static String label(String name,String url){
        String host=Uri.parse(url).getHost();
        if(name==null||name.isBlank()||name.contains("://")||name.contains("@")||
           name.matches("(?is).*(?:\\d{7}|sk-[a-z0-9]{8}|token|secret|password|密码|验证码|密钥).*"))return host;
        String text=name.replaceAll("[\\p{Cc}\\p{Cf}]"," ").strip();
        return text.isEmpty()?host:text.substring(0,text.offsetByCodePoints(0,Math.min(64,text.codePointCount(0,text.length()))));
    }
    List<Item> all()throws IOException{
        var items=new ArrayList<Item>();
        try{
            var data=new JSONArray(prefs.getString("items","[]"));
            for(int i=0;i<data.length();i++){
                var obj=data.getJSONObject(i);
                String link=address(obj.getString("url"));
                if(link==null)throw new IOException("书签地址已不可用");
                items.add(new Item(obj.getInt("id"),label(obj.optString("name"),link),link,obj.getBoolean("desktop")));
            }
        }catch(org.json.JSONException invalid){throw new IOException("书签读取失败");}
        return items;
    }
    Item byId(int id)throws IOException{
        return all().stream().filter(i->i.id()==id).findFirst().orElseThrow(()->new IOException("书签已变化，请重新查看"));
    }
    private void save(List<Item> items,int next){
        var values=new JSONArray();
        for(var i:items)values.put(Protocol.obj("id",i.id(),"url",i.url(),"name",i.name(),"desktop",i.desktop()));
        prefs.edit().putString("items",values.toString()).putInt("next",next).apply();
    }
    Item add(PersonalWindow tab)throws IOException{
        if(tab==null||tab.sensitive||tab.view.getProgress()!=100)throw new IOException("请等待可收藏的网页加载完成");
        String url=address(tab.view.getUrl());
        if(url==null)throw new IOException("不支持收藏空白页或含私密参数的地址");
        var items=all();
        for(var old:items)if(old.url().equals(url)&&old.desktop()==tab.desktop())return old;
        int id=prefs.getInt("next",1);
        var item=new Item(id,label(tab.view.getTitle(),url),url,tab.desktop());
        items.add(0,item);save(items,id+1);return item;
    }
    void remove(int id)throws IOException{
        var items=all();
        if(!items.removeIf(i->i.id()==id))throw new IOException("书签已变化");
        save(items,prefs.getInt("next",1));
    }
    JSONObject list(int offset)throws IOException{
        var items=all();
        int start=Math.min(items.size(),offset),end=Math.min(items.size(),start+32);
        var page=new JSONArray();
        for(var item:items.subList(start,end))page.put(item.summary());
        return Protocol.obj("bookmarks",page,"total",items.size(),"next",end<items.size()?end:null);
    }
}
