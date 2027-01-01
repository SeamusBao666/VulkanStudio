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
        for(var engine:Engine.values()){
            var table=new LinkedHashMap<String,Route>();
            for(var model:directory){
                String id=model.slug();
                if(id.isEmpty())continue;
                var entry=vendor==null?null:vendor.entry(id);
                int why=CodexDriver.unavailable(engine,vendor,new Selection(id,""),vendor!=null&&entry==null);
                if(engine==Engine.CODEX&&BuildConfig.CLI_RUNTIME&&why==0){
                    if(!available)why=R.string.runtime_missing;
                    else if(!withFlash&&vendor==ApiVendor.DEEPSEEK&&RuntimeWire.Catalog.FLASH.slug.equals(id))
                        why=R.string.engine_codex_flash_catalog;
                }
                if(why==0&&entry!=null&&Boolean.FALSE.equals(entry.tools()))why=R.string.ui_custom_model_tools;
                boolean unknown=vendor!=null&&(entry==null||entry.tools()==null||
                    engine==Engine.CODEX&&vendor.codexTrial(id));
                Boolean image=entry==null?null:entry.image();
                if(plan!=null&&plan.image().stream().anyMatch(m->m.slug().equals(id)))image=true;
                table.put(id,new Route(why,why==0&&unknown,image));
            }
            rows.put(engine,table);
        }
    }
    Route get(Engine engine,String slug){
        var table=engine==null?null:rows.get(engine);
        return table==null?null:table.get(slug);
    }
}
