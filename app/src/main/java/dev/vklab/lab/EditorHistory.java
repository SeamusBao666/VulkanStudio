package dev.vklab.lab;

import java.util.*;

/** Main-thread history of editor drafts. Saving a named project changes its
 * comparison base, never the history. A loaded draft must match the cursor
 * exactly before a previous workspace's history can be used again. */
final class EditorHistory {
    record State(Project project,String tab,int start,int end,String input,int fps){}
    record Change(State from,State to){
        boolean inputChanged(){return !from.input.equals(to.input);}
        boolean rateChanged(){return from.fps!=to.fps;}
        boolean matches(Project project,String input,int fps){
            return from.project.name.equals(project.name)&&from.project.sameContents(project)
                &&(!inputChanged()||from.input.equals(input))&&(!rateChanged()||from.fps==fps);
        }
        Change reverse(){return new Change(to,from);}
    }
    private static final class Step {
        Change change;
        long bytes;
        Step(Change change){
            this.change=change;
            Project a=change.from.project,b=change.to.project;
            // Project.copy clones the maps, but shares immutable source text
            // and asset references. Charge the maps and changed strings.
            bytes=512L+112L*(a.files.size()+a.folders.size()+b.files.size()+b.folders.size());
            for(var e:a.files.entrySet())if(e.getValue()!=b.files.get(e.getKey()))
                bytes+=2L*(e.getKey().length()+e.getValue().length());
            for(var e:b.files.entrySet())if(e.getValue()!=a.files.get(e.getKey()))
                bytes+=2L*(e.getKey().length()+e.getValue().length());
            if(change.inputChanged())bytes+=2L*(change.from.input.length()+change.to.input.length());
        }
    }
    private static final class Track {
        final ArrayDeque<Step> undo=new ArrayDeque<>(),redo=new ArrayDeque<>();
        long bytes;
        State current(){
            if(!undo.isEmpty())return undo.getLast().change.to;
            return redo.isEmpty()?null:redo.getLast().change.from;
        }
        void clear(){undo.clear();redo.clear();bytes=0;}
    }
    private final Map<String,Track> tracks=new LinkedHashMap<>(8,.75f,true);
    private final long budget=Runtime.getRuntime().maxMemory()/16;
    private Track active=new Track();
    private Step typing;
    private int caret;
    private long lastKey;

    void boundary(){typing=null;}
    void open(Project p){
        boundary();
        active=tracks.computeIfAbsent(p.name,k->new Track());
        State cursor=active.current();
        if(cursor!=null&&!cursor.project.sameContents(p))active.clear();
        trim();
    }
    void forget(String name){
        Track track=tracks.remove(name);
        if(track==active){boundary();active.clear();tracks.put(name,active);}
    }
    void forgetKey(String key){
        for(String name:List.copyOf(tracks.keySet()))if(Project.key(name).equals(key))forget(name);
    }
    private void trim(){
        long total=0;
        for(Track t:tracks.values())total+=t.bytes;
        for(var it=tracks.values().iterator();it.hasNext()&&(tracks.size()>8||total>budget);){
            Track t=it.next();
            if(t!=active){total-=t.bytes;it.remove();}
        }
        // Keep at least the immediate inverse, even for a single large edit.
        while(active.undo.size()>1&&(active.undo.size()>128||active.bytes>budget))
            active.bytes-=active.undo.removeFirst().bytes;
    }
    boolean available(boolean forward,String input,int rate){
        var change=peek(forward);
        return change!=null&&(!change.inputChanged()||change.from.input.equals(input))&&
            (!change.rateChanged()||change.from.fps==rate);
    }
    private Change peek(boolean forward){
        if((forward?active.redo:active.undo).isEmpty())return null;
        return forward?active.redo.getLast().change:active.undo.getLast().change.reverse();
    }
    Change next(boolean forward){
        boundary();
        return peek(forward);
    }
    void moved(boolean forward){
        (forward?active.undo:active.redo).addLast((forward?active.redo:active.undo).removeLast());
    }
    void record(State from,State to){
        boundary();
        if(!from.project.name.equals(to.project.name)){open(to.project);return;}
        var change=new Change(from,to);
        if(change.matches(to.project,to.input,to.fps))return;
        State cursor=active.current();
        if(cursor!=null&&!cursor.project.sameContents(from.project))active.clear();
        while(!active.redo.isEmpty())active.bytes-=active.redo.removeLast().bytes;
        var step=new Step(change);
        active.undo.addLast(step);
        active.bytes+=step.bytes;
        trim();
    }
    // Consecutive adjacent key strokes share an entry. Pasting, replacing a
    // selection, changing files, saving and non-text actions are boundaries.
    void typed(Project p,String path,String text,int start,int removed,int added,
               int selectionStart,int selectionEnd,String input,int fps,long now){
        String previous=p.files.get(path);
        if(text.equals(previous))return;
        boolean key=added+removed==1;
        if(key&&typing!=null&&now-lastKey<=900&&typing.change.to.tab.equals(path)&&
            (start==caret||removed==1&&start+1==caret)){
            var change=typing.change;
            long delta=2L*(text.length()-previous.length());
            p.files.put(path,text);
            Project updated=change.to.project;
            updated.files.put(path,text);
            typing.change=new Change(change.from,new State(updated,path,start+added,start+added,input,fps));
            active.bytes+=delta;
            typing.bytes+=delta;
            if(change.from.project.files.get(path).equals(text)){
                active.bytes-=active.undo.removeLast().bytes;
                boundary();
            }
            trim();
        }else{
            var before=new State(p.copy(),path,selectionStart,selectionEnd,input,fps);
            p.files.put(path,text);
            record(before,new State(p.copy(),path,start+added,start+added,input,fps));
            if(key)typing=active.undo.getLast();
        }
        caret=start+added;
        lastKey=now;
    }
}
