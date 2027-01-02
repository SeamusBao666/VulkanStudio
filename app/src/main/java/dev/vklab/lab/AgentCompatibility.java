package dev.vklab.lab;

import android.content.Context;
import java.util.*;
import static dev.vklab.lab.AgentDriver.Engine;
import static dev.vklab.lab.ModelProvider.*;

/** UI-thread only. One authenticated directory crossed with the installed engines.
 * These rows inform the picker; they never grant access or replace send-time checks. */
final class AgentCompatibility {
    record Route(int issue,boolean trial,Boolean image){}
    private final EnumMap<Engine,Map<String,Route>> rows=new EnumMap<>(Engine.class);
    private ApiVendor source;
    private long session;
    private Object catalog;
    private List<Model> directory=List.of();
    private boolean installed,flash,local;

    static List<Engine> engines(){
        if(!BuildConfig.CLI_RUNTIME)return Engine.editorAccounts();
        var engines=new ArrayList<>(Engine.editorAccounts());
        engines.add(Engine.DSH);
        return engines;
    }
    void update(Context app,ApiVendor vendor,List<Model> models){
        long login=vendor==null?new ChatGptAuth(app).sessionRevision():vendor.generation();
        var plan=vendor==null?ChatGptProvider.directory(login):null;
        Object current=vendor==null?plan:vendor.directorySnapshot();
        boolean available=BuildConfig.CLI_RUNTIME&&RuntimePeer.available(app);
        boolean withFlash=available&&RuntimePeer.supportsFlash(app);
        boolean offline=LocalProfile.active();
        if(!rows.isEmpty()&&source==vendor&&session==login&&catalog==current&&installed==available&&
                flash==withFlash&&local==offline&&directory.equals(models))return;
        source=vendor;session=login;catalog=current;installed=available;flash=withFlash;local=offline;
        directory=List.copyOf(models);
        rows.clear();
        for(var engine:engines()){
            var table=new LinkedHashMap<String,Route>();
            for(var model:directory){
                String id=model.slug();
                if(id.isEmpty())continue;
                var entry=vendor==null?null:vendor.entry(id);
                int why=CodexDriver.unavailable(engine,vendor,new Selection(id,""),vendor!=null&&entry==null);
                if(engine==Engine.CODEX&&BuildConfig.CLI_RUNTIME)
                    why=CodexDriver.runtimeIssue(vendor,id,why,available,withFlash);
                Boolean tools=plan!=null?ChatGptResponses.tools(plan.raw(),id):entry==null?null:entry.tools();
                if(why==0&&Boolean.FALSE.equals(tools))why=R.string.ui_custom_model_tools;
                boolean unknown=tools==null||vendor!=null&&engine==Engine.CODEX&&vendor.codexTrial(id)||
                    engine==Engine.DSH&&vendor!=null&&vendor!=ApiVendor.DEEPSEEK;
                Boolean image=entry==null?null:entry.image();
                if(plan!=null)image=plan.image().stream().anyMatch(m->m.slug().equals(id));
                if(engine==Engine.DSH)image=false;
                table.put(id,new Route(why,why==0&&unknown,image));
            }
            rows.put(engine,table);
        }
    }
    boolean matches(ApiVendor vendor,long login){
        return !rows.isEmpty()&&source==vendor&&session==login&&local==LocalProfile.active()&&
            catalog==(vendor==null?ChatGptProvider.directory(login):vendor.directorySnapshot());
    }
    Route get(Engine engine,String slug){
        var table=engine==null?null:rows.get(engine);
        return table==null?null:table.get(slug);
    }
}
