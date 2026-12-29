package dev.vklab.lab;

import android.app.AlertDialog;
import android.graphics.Typeface;
import android.text.*;
import android.text.style.ForegroundColorSpan;
import android.view.*;
import android.widget.*;
import java.util.*;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;
import static dev.vklab.lab.StudioActions.clip;
import static dev.vklab.lab.StudioUi.*;

/** Bounded, local line previews. Never use the preview as an editable patch. */
final class TaskChanges {
    private final Map<String,String> originals=new HashMap<>();
    private final LinkedHashMap<String,JSONObject> files=new LinkedHashMap<>();
    private final Set<String> concurrent=new HashSet<>();
    private static final int MAX_PREVIEW=12000;
    void clear(){originals.clear();files.clear();concurrent.clear();}
    void seal(){originals.clear();}
    boolean empty(){return files.isEmpty();}
    boolean has(String path){return files.containsKey(path);}
    void manual(Collection<String> paths){
        for(String path:paths)if(files.containsKey(path)){
            concurrent.add(path);originals.remove(path);
        }
    }
    // This metadata key cannot be a project filename.
    static final String WINDOW="windowDefaults";
    void record(Project before,Project after){
        if(!before.window.equals(after.window))
            record(WINDOW,before.window.json().toString(),after.window.json().toString(),false);
        if(!before.folders.equals(after.folders)){
            var dirs=new LinkedHashSet<>(before.folders);dirs.addAll(after.folders);
            dirs.removeAll(before.documentFolders());dirs.removeAll(after.documentFolders());
            for(String dir:dirs){
                boolean was=before.folders.contains(dir),now=after.folders.contains(dir);
                if(was!=now)record(dir+"/",was?"目录":null,now?"目录":null,false);
            }
        }
        var paths=new LinkedHashSet<>(before.files.keySet());paths.addAll(after.files.keySet());
        for(String path:paths){
            if(Project.document(path))continue;
            String old=before.files.get(path),fresh=after.files.get(path);
            if(Objects.equals(old,fresh))continue;
            record(path,old,fresh,Project.binaryFile(path));
        }
    }
    private void record(String path,String old,String fresh,boolean binary){
        if(!originals.containsKey(path))originals.put(path,old);
        String first=originals.get(path);
        if(Objects.equals(first,fresh))files.remove(path);
        else files.put(path,describe(first,fresh,binary));
    }
    private static String[] lines(String s){
        if(s==null||s.isEmpty())return new String[0];
        return s.split("(?<=\n)");
    }
    private static void append(StringBuilder out,String prefix,String line){
        if(out.length()>=MAX_PREVIEW)return;
        out.append(prefix).append(clip(line.stripTrailing(),500)).append('\n');
    }
    // Resynchronise within 24 lines. This keeps small, distant edits separate without
    // building an N*M line table on a phone. Large rewrites use one replacement block.
    static JSONObject describe(String old,String fresh,boolean binary){
        String kind=old==null?"新增":fresh==null?"删除":"修改";
        if(binary)return obj("label",kind,"preview","二进制资源 · "+kind);
        if((old!=null&&old.length()>512000)||(fresh!=null&&fresh.length()>512000))
            return obj("label",kind,"preview","大文件 · "+kind+"，请在编辑器查看全文");
        String[] a=lines(old),b=lines(fresh);
        int i=0,j=0,added=0,removed=0,tail=0;
        while(tail<Math.min(a.length,b.length)&&a[a.length-1-tail].equals(b[b.length-1-tail]))tail++;
        int left=a.length-tail,right=b.length-tail;
        var out=new StringBuilder();
        while(i<left||j<right){
            if(i<left&&j<right&&a[i].equals(b[j])){i++;j++;continue;}
            int x=i,y=j;
            boolean found=false;
            outer:for(int d=1;d<=24;d++){
                for(int u=0;u<=d;u++){
                    int v=d-u;
                    if(i+u<left&&j+v<right&&a[i+u].equals(b[j+v])){
                        x=i+u;y=j+v;found=true;break outer;
                    }
                }
            }
            if(!found){x=left;y=right;}
            if(out.length()<MAX_PREVIEW){
                out.append("@@ 旧 ").append(i+1).append(" · 新 ").append(j+1).append(" @@\n");
                if(i>0)append(out,"  ",a[i-1]);
                for(int k=i;k<x&&out.length()<MAX_PREVIEW;k++)append(out,"− ",a[k]);
                for(int k=j;k<y&&out.length()<MAX_PREVIEW;k++)append(out,"+ ",b[k]);
                if(y<b.length)append(out,"  ",b[y]);
            }
            removed+=x-i;added+=y-j;i=x;j=y;
        }
        return obj("label","+"+added+" −"+removed,"preview",out.length()==0?kind+"空文件":
            clip(out.toString(),MAX_PREVIEW)+(out.length()>=MAX_PREVIEW?"\n…差异已截短":""));
    }
    String label(String path){return has(path)?files.get(path).optString("label"):"";}
    String summary(){
        var s=new StringBuilder();
        for(String p:files.keySet()){
            if(s.length()>460){s.append("…共 ").append(files.size()).append(" 文件");break;}
            s.append(p).append(' ').append(label(p)).append(concurrent.contains(p)?" 手动有改动\n":"\n");
        }
        return clip(s.toString().strip(),650);
    }
    JSONObject diff(String path,int offset){
        if(path.isEmpty())return obj("changes",summary());
        if(!has(path))return obj("error","本轮未记录该文件修改");
        String s=files.get(path).optString("preview");
        if(offset>s.length())return obj("error","超出差异范围");
        if(offset<s.length()&&Character.isLowSurrogate(s.charAt(offset)))offset--;
        int end=Math.min(offset+2000,s.length());
        if(end<s.length()&&Character.isLowSurrogate(s.charAt(end)))end++;
        return obj("path",path,"snapshot",true,"manual",concurrent.contains(path),"diff",s.substring(offset,end),"next",end==s.length()?null:end);
    }
    JSONArray archive(){
        var rows=new JSONArray();
        int budget=MAX_PREVIEW;
        for(var e:files.entrySet()){
            if(rows.length()>=64)break;
            String preview=budget>0?clip(e.getValue().optString("preview"),budget):"历史预览已截短";
            rows.put(obj("path",e.getKey(),"label",label(e.getKey()),"preview",preview,"manual",concurrent.contains(e.getKey())));
            budget-=preview.length();
        }
        return rows;
    }
    static TaskChanges from(JSONArray rows){
        TaskChanges result=new TaskChanges();
        if(rows!=null)for(int i=0;i<rows.length();i++){
            var item=rows.optJSONObject(i);
            if(item==null)continue;
            String path=item.optString("path");result.files.put(path,item);
            if(item.optBoolean("manual"))result.concurrent.add(path);
        }
        return result;
    }
    void show(StudioActivity a,StudioUi ui,String path){
        if(path.isEmpty()){
            String[] names=files.keySet().toArray(new String[0]);
            String[] labels=new String[names.length];
            for(int i=0;i<names.length;i++)labels[i]=(names[i].equals(WINDOW)?a.getString(R.string.window_title):names[i])+"   "+label(names[i]);
            StudioControls.dialog(a,StudioControls.NORMAL).setTitle(a.getString(R.string.ui_ai_edits)+names.length)
                .setItems(labels,(d,n)->show(a,ui,names[n])).setNegativeButton(a.getString(R.string.ui_close),null).show();
            return;
        }
        if(!has(path))return;
        var content=ui.box(true,PANEL);ui.pad(content,16,12,16,8);
        var note=ui.label(concurrent.contains(path)?a.getString(R.string.ui_manual_edits_detected_showing_the_latest):a.getString(R.string.ui_ai_snapshot_source_may_have_changed),12,MUTED,false);
        note.setSingleLine(false);content.addView(note);
        var lines=new SpannableStringBuilder();
        for(String line:files.get(path).optString("preview").split("\n")){
            int at=lines.length();lines.append(line).append("\n");
            int color=line.startsWith("+ ")?MINT:line.startsWith("− ")?RED:line.startsWith("@@")?LILAC:MUTED;
            lines.setSpan(new ForegroundColorSpan(color),at,lines.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        var code=ui.label("",13,INK,false);
        code.setTypeface(Typeface.MONOSPACE);code.setSingleLine(false);code.setTextIsSelectable(true);
        code.setText(lines);ui.pad(code,0,10,0,6);content.addView(code);
        var scroll=new ScrollView(a);scroll.addView(content);
        var dialog=StudioControls.dialog(a,StudioControls.NORMAL).setTitle(path+"   "+label(path)).setView(scroll).setNegativeButton(a.getString(R.string.ui_close),null);
        if(files.size()>1)dialog.setNeutralButton(a.getString(R.string.ui_file_list),(d,i)->show(a,ui,""));
        dialog.show();
    }
}
