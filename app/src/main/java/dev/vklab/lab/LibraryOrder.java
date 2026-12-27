package dev.vklab.lab;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.File;
import java.util.*;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;

/** Stable catalog IDs only. Never rename a project or touch its modification time to move it. */
final class LibraryOrder {
    static final String TAGS="tags", EXAMPLES="examples", PROJECTS="projects";
    private final SharedPreferences prefs;
    private final String group;

    LibraryOrder(Context context,String group){
        prefs=context.getSharedPreferences("library-order",0);
        this.group=group;
    }

    private List<String> saved(){
        var keys=new ArrayList<String>();
        try{
            var array=new JSONArray(prefs.getString(group,"[]"));
            for(int i=0;i<array.length();i++)keys.add(array.getString(i));
        }catch(JSONException ignored){keys.clear();}
        return keys;
    }
    private void save(List<String> keys){
        prefs.edit().putString(group,new JSONArray(keys).toString()).apply();
    }
    void reset(){prefs.edit().remove(group).apply();}

    List<String> arrange(Collection<String> defaults){
        var extra=new LinkedHashSet<>(defaults);
        var known=new ArrayList<String>();
        for(String key:saved())if(extra.remove(key))known.add(key);
        // A new save is easy to find; new tags and bundled examples follow the existing list.
        if(group.equals(PROJECTS)){
            var result=new ArrayList<>(extra);
            result.addAll(known);
            return result;
        }
        known.addAll(extra);
        return known;
    }
    void forget(String key){
        var keys=saved();
        if(keys.remove(key))save(keys);
    }
    void rename(List<String> all,String old,String next){
        var keys=new ArrayList<>(all);
        int index=keys.indexOf(old);
        if(index>=0){keys.set(index,next);save(keys);}
    }

    // Only permute the visible slots. Clearing a filter leaves all other rows where they were.
    void move(List<String> all,List<String> visible,String from,String to){
        int at=visible.indexOf(to);
        if(at<0||from.equals(to))return;
        var moved=new ArrayList<>(visible);
        if(!moved.remove(from))return;
        moved.add(at,from);
        var slots=new HashSet<>(visible);
        var result=new ArrayList<>(all);
        var next=moved.iterator();
        result.replaceAll(key->slots.contains(key)?next.next():key);
        save(result);
    }

    private static final Pattern SAVE=Pattern.compile("saved-[a-f0-9]{64}\\.json");
    private record Save(String name,long modified){}
    static String searchKey(String name,String labels){return (name+" "+labels).toLowerCase(Locale.ROOT);}
    static String query(String text){return text.strip().toLowerCase(Locale.ROOT);}
    static List<String> projectFiles(Context context){
        File[] files=context.getFilesDir().listFiles(f->SAVE.matcher(f.getName()).matches());
        if(files==null)return List.of();
        // Read each timestamp once. Comparisons should not touch disk or change during a save.
        var saves=new ArrayList<Save>(files.length);
        for(File file:files)saves.add(new Save(file.getName(),file.lastModified()));
        saves.sort(Comparator.comparingLong(Save::modified).reversed().thenComparing(Save::name));
        var names=new ArrayList<String>(saves.size());
        for(Save save:saves)names.add(save.name());
        return names;
    }
}
