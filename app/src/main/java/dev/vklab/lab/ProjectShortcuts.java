package dev.vklab.lab;

import android.content.*;
import android.content.pm.*;
import android.graphics.*;
import android.graphics.drawable.Icon;
import java.util.*;

/** The exported Activity accepts only opaque IDs issued for this installation's named saves. */
final class ProjectShortcuts {
    static final String OPEN="dev.vklab.lab.OPEN_PROJECT";
    private static SharedPreferences ids(Context c){return c.getSharedPreferences("project-shortcuts",0);}

    static ShortcutInfo build(StudioActivity a,Project project){
        String key=project.key(),id=ids(a).getString(key,null);
        if(id==null){
            id="project-"+UUID.randomUUID();
            ids(a).edit().putString(key,id).apply();
        }
        var intent=new Intent(a,StudioActivity.class).setAction(OPEN).putExtra("id",id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TOP);
        var image=Bitmap.createBitmap(192,192,Bitmap.Config.ARGB_8888);
        var canvas=new Canvas(image);
        canvas.drawColor(Color.HSVToColor(new float[]{Math.floorMod(key.hashCode(),360),.62f,.46f}));
        var paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setTextAlign(Paint.Align.CENTER);paint.setColor(Color.WHITE);
        paint.setTypeface(Typeface.DEFAULT_BOLD);paint.setTextSize(78);
        String letter=project.name.substring(0,project.name.offsetByCodePoints(0,1));
        canvas.drawText(letter,96,96-(paint.ascent()+paint.descent())/2,paint);
        return new ShortcutInfo.Builder(a,id).setShortLabel(project.name).setLongLabel(project.name)
            .setIcon(Icon.createWithAdaptiveBitmap(image)).setIntent(intent).build();
    }
    static void pin(StudioActivity a,String key){
        var manager=a.getSystemService(ShortcutManager.class);
        try{
            if(manager==null||!manager.isRequestPinShortcutSupported()){
                a.hint(a.getString(R.string.pin_unsupported));return;
            }
            Project project=Project.load(a,key);
            if(project==null||!project.key().equals(key)){a.hint(a.getString(R.string.pin_missing));return;}
            var info=build(a,project);
            // Both launcher queries are @WorkerThread. A save may be deleted while we wait.
            new Thread(()->{
                int message;
                try{message=requestPin(a,key,manager,info);}
                catch(RuntimeException e){message=R.string.pin_failed;}
                int result=message;
                if(result!=0)a.runOnUiThread(()->{
                    if(a.foreground()&&info.getId().equals(ids(a).getString(key,null)))
                        a.hint(a.getString(result));
                });
            },"Studio-pin-project").start();
        }catch(RuntimeException e){a.hint(a.getString(R.string.pin_failed));}
    }
    private static int requestPin(StudioActivity a,String key,ShortcutManager manager,ShortcutInfo info){
        for(var pinned:manager.getPinnedShortcuts())
            if(info.getId().equals(pinned.getId())&&pinned.isEnabled())return R.string.pin_exists;
        if(!a.foreground()||!info.getId().equals(ids(a).getString(key,null)))return 0;
        // Acceptance belongs to the launcher. A true return value only means request dispatched.
        return manager.requestPinShortcut(info,null)?0:R.string.pin_unsupported;
    }
    static Project resolve(Context context,Intent intent){
        if(!OPEN.equals(intent.getAction()))return null;
        String id=intent.getStringExtra("id");
        if(id==null||!id.startsWith("project-"))return null;
        for(var entry:ids(context).getAll().entrySet()){
            String key=entry.getKey();
            if(id.equals(entry.getValue())&&key.matches("saved-[a-f0-9]{64}\\.json")){
                Project project=Project.load(context,key);
                if(project!=null&&key.equals(project.key()))return project;
            }
        }
        return null;
    }
    static void rename(StudioActivity a,String old,Project target)throws java.io.IOException{
        String id=ids(a).getString(old,null);
        if(id==null)return;
        if(!ids(a).edit().remove(old).putString(target.key(),id).commit())
            throw new java.io.IOException(a.getString(R.string.rename_recovery));
        try{a.getSystemService(ShortcutManager.class).updateShortcuts(List.of(build(a,target)));}
        catch(RuntimeException ignored){/* Local id resolution survives a launcher refresh failure. */}
    }
    static void forget(StudioActivity a,String key){
        String id=ids(a).getString(key,null);
        if(id==null)return;
        ids(a).edit().remove(key).apply();
        try{
            a.getSystemService(ShortcutManager.class).disableShortcuts(List.of(id),a.getString(R.string.pin_missing));
        }catch(RuntimeException ignored){/* The local lookup was already invalidated. */}
    }
}
