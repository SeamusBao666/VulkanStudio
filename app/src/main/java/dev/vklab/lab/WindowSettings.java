package dev.vklab.lab;

import android.app.Activity;
import android.content.pm.ActivityInfo;
import android.graphics.Insets;
import android.util.JsonReader;
import android.util.JsonToken;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import java.io.IOException;
import java.util.List;
import org.json.JSONException;
import org.json.JSONObject;

/** Project defaults and per-run requests for the flat Android window only.
 * The indices and wire bits are shared with studio_window.hpp. */
record WindowSettings(int orientation,int display,boolean avoidCutout,boolean keepScreenOn) {
    static final int SYSTEM=0, SENSOR=1, LANDSCAPE=2, PORTRAIT=3, LOCKED=4;
    static final int NORMAL=0, EDGE=1, IMMERSIVE=2;
    static final int ORIENTATION=1, DISPLAY=2, CUTOUT=3, AWAKE=4;
    static final int ALL_CONTROLS=15, STATUS_VISIBLE=2048, NAVIGATION_VISIBLE=4096, INSETS_KNOWN=8192;
    static int capability(int op){return 1<<(op-1);}
    static final WindowSettings DEFAULT=new WindowSettings(SYSTEM,NORMAL,true,true);
    static final String ASSET="studio-window.json";
    private static final List<String> DIRECTIONS=List.of("system","sensor","landscape","portrait","locked");
    private static final List<String> MODES=List.of("normal","edge","immersive");
    private static final List<String> FLAGS=List.of("true","false");
    static final List<String> FIELDS=List.of("orientation","display","avoidCutout","keepScreenOn");
    static List<String> options(String field){
        return switch(field){
            case "orientation" -> DIRECTIONS;
            case "display" -> MODES;
            case "avoidCutout","keepScreenOn" -> FLAGS;
            default -> List.of();
        };
    }
    static final List<String> VALUES=FIELDS.stream().flatMap(k->options(k).stream()).distinct()
        .collect(java.util.stream.Collectors.toUnmodifiableList());
    // Only compare and replace the requested project default. A simultaneous
    // edit to another field survives, and a stale request cannot reset this one.
    WindowSettings replace(String field,String expected,String value)throws IOException{
        if(!options(field).contains(value))throw new IOException("无效的窗口设置");
        var current=json();
        if(!expected.equals(current.optString(field)))
            throw new IOException("窗口设置已变化，请读取最新 state.windowDefaults");
        try{
            if(current.opt(field) instanceof Boolean)current.put(field,Boolean.parseBoolean(value));
            else current.put(field,value);
        }catch(JSONException impossible){throw new AssertionError(impossible);}
        return decode(current);
    }
    private static final int[] ANDROID={ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
        ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR,ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT,ActivityInfo.SCREEN_ORIENTATION_LOCKED};

    JSONObject json(){
        try{return new JSONObject().put("orientation",DIRECTIONS.get(orientation)).put("display",MODES.get(display))
            .put("avoidCutout",avoidCutout).put("keepScreenOn",keepScreenOn);}
        catch(JSONException e){throw new AssertionError(e);}
    }
    JSONObject store(JSONObject project){
        if(!equals(DEFAULT))try{project.put("window",json());}catch(JSONException e){throw new AssertionError(e);}
        return project;
    }
    static WindowSettings from(JSONObject project)throws IOException{
        if(!project.has("window"))return DEFAULT;
        return decode(project.optJSONObject("window"));
    }
    static WindowSettings decode(JSONObject data)throws IOException{
        if(data==null||data.length()!=4||!(data.opt("avoidCutout") instanceof Boolean cutout)
            ||!(data.opt("keepScreenOn") instanceof Boolean awake))throw new IOException("Invalid window settings");
        int dir=DIRECTIONS.indexOf(data.optString("orientation")),mode=MODES.indexOf(data.optString("display"));
        if(dir<0||mode<0)throw new IOException("Invalid window mode");
        return new WindowSettings(dir,mode,cutout,awake);
    }
    static JSONObject read(JsonReader reader)throws IOException,JSONException{
        JSONObject data=new JSONObject();
        reader.beginObject();
        while(reader.hasNext()){
            String key=reader.nextName();
            if(data.has(key)||data.length()>=4)throw new IOException("Invalid window field");
            if(reader.peek()==JsonToken.BOOLEAN)data.put(key,reader.nextBoolean());
            else if(reader.peek()==JsonToken.STRING)data.put(key,reader.nextString());
            else throw new IOException("Invalid window value");
        }
        reader.endObject();
        return data;
    }

    static boolean valid(int op,int value){
        return value>=0&&value<switch(op){
            case ORIENTATION -> DIRECTIONS.size();
            case DISPLAY -> MODES.size();
            case CUTOUT,AWAKE -> 2;
            default -> 0;
        };
    }
    WindowSettings change(int op,int value){
        if(!valid(op,value))return this;
        return new WindowSettings(op==ORIENTATION?value:orientation,op==DISPLAY?value:display,
            op==CUTOUT?value!=0:avoidCutout,op==AWAKE?value!=0:keepScreenOn);
    }
    int state(WindowInsets insets){
        return ALL_CONTROLS | orientation<<4 | display<<7 | (avoidCutout?512:0) | (keepScreenOn?1024:0)
            | (insets!=null&&insets.isVisible(WindowInsets.Type.statusBars())?STATUS_VISIBLE:0)
            | (insets!=null&&insets.isVisible(WindowInsets.Type.navigationBars())?NAVIGATION_VISIBLE:0)
            | (insets!=null?INSETS_KNOWN:0);
    }
    Insets padding(WindowInsets insets){
        int types=WindowInsets.Type.ime();
        if(display==NORMAL)types|=WindowInsets.Type.systemBars();
        if(avoidCutout)types|=WindowInsets.Type.displayCutout();
        return insets.getInsets(types);
    }
    void orient(Activity activity){
        if(activity.getRequestedOrientation()!=ANDROID[orientation])
            activity.setRequestedOrientation(ANDROID[orientation]);
    }
    static void bars(Activity activity,boolean immersive){
        WindowInsetsController c=activity.getWindow().getInsetsController();
        if(c==null)return;
        c.setSystemBarsBehavior(immersive?WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE:
            WindowInsetsController.BEHAVIOR_DEFAULT);
        if(immersive)c.hide(WindowInsets.Type.systemBars());
        else c.show(WindowInsets.Type.systemBars());
    }
}
