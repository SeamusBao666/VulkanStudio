package dev.vklab.lab;

import java.io.IOException;
import java.util.*;
import org.json.*;
import static dev.vklab.lab.Protocol.obj;

/** Feed sample Android property values into the actual platform adapter.
 * No service, Grant, signing identity, project or Android activity is created here. */
public final class FunctionContractChecks {
    private static final JSONObject bindings=new JSONObject();
    private static JSONObject parse(String id,Map<String,Object> args)throws Exception{
        return StudioFunctions.parse(id,args.keySet(),args::get).action();
    }
    private static void reject(String id,Map<String,Object> args)throws Exception{
        try{parse(id,args);throw new AssertionError("accepted "+id);}
        catch(IllegalArgumentException|ArithmeticException|IOException|NoSuchElementException expected){}
    }
    private static Map<String,Object> fields(Object... pairs){
        var args=new TreeMap<String,Object>();
        for(int i=0;i<pairs.length;i+=2){
            Object value=pairs[i+1];
            args.put((String)pairs[i],value instanceof String s?new String[]{s}:new long[]{((Number)value).longValue()});
        }
        return args;
    }
    private static void probe(String id,Object... pairs)throws Exception{
        var args=fields(pairs);
        var command=parse(id,args);
        var op=command.getString("action");
        if(StudioActions.internalOnly(command)||bindings.has(op))throw new AssertionError(op);
        if((op.equals("read")||op.equals("log"))&&command.getInt("limit")!=1800)throw new AssertionError(op);
        if(op.equals("edit")&&(command.has("then")||command.has("capture")))throw new AssertionError(op);
        bindings.put(op,obj("function",id.substring(StudioFunctions.PREFIX.length()),
            "fields",new JSONArray(args.keySet())));
        for(String name:List.of("approval","grant","caller","login","library","then","message")){
            var extra=new TreeMap<>(args);
            extra.put(name,new String[]{"auto"});
            reject(id,extra);
        }
        for(String field:args.keySet()){
            var wrong=new TreeMap<>(args);
            wrong.put(field,args.get(field) instanceof long[]?new String[]{"1"}:new long[]{1});
            reject(id,wrong);
            wrong.put(field,args.get(field) instanceof long[]?new long[]{1,2}:new String[]{"a","b"});
            reject(id,wrong);
        }
    }
    public static void main(String[] ids)throws Exception{
        String prefix=StudioFunctions.PREFIX;
        for(String id:ids){
            if(!id.startsWith(prefix))throw new AssertionError("foreign function");
            switch(id.substring(prefix.length())){
                case "state","status","terminalPwd","terminalSave" -> probe(id);
                case "terminalCd" -> {probe(id,"path","src");parse(id,fields());}
                case "terminalHead","terminalTail" -> probe(id,"path","main.cpp","limit",8,"offset",0);
                case "terminalGrep" -> probe(id,"path","main.cpp","text","return","offset",0);
                case "terminalPipe" -> probe(id,"text","cat main.cpp | wc -l","offset",0);
                case "terminalWc" -> probe(id,"path","main.cpp","target","lines","offset",0);
                case "terminalDiff" -> probe(id,"path","main.cpp","to","a.cpp","offset",0);
                case "terminalSort","terminalUniq","terminalTree" -> probe(id,"path","src","offset",0);
                case "terminalLs" -> {probe(id,"path","src","offset",0);parse(id,fields());}
                case "gitChanges" -> {probe(id,"target","staged","path","main.cpp","offset",0);reject(id,fields("target","all"));}
                case "gitAdd","gitUnstage","gitRestoreFile" -> probe(id,"revision","fixture","path","main.cpp");
                case "gitCommit" -> probe(id,"revision","fixture","subject","test");
                case "gitRestore" -> probe(id,"revision","fixture","commit","a".repeat(40));
                case "gitCreateBranch","gitSwitch" -> probe(id,"revision","fixture","name","feature");
                case "gitDiff" -> probe(id,"path","main.cpp","offset",0);
                case "gitBranches","gitLog","gitStatus" -> {probe(id,"offset",0);parse(id,fields());}
                case "gitInit","openGit" -> {
                    probe(id);
                    for(String name:List.of("url","token","branch","force","push","project","path"))
                        reject(id,fields(name,"unexpected"));
                }
                case "build","run" -> {
                    probe(id,"rebuild",1);
                    parse(id,fields());
                    reject(id,fields("rebuild",2));
                    for(String key:List.of("capture","keep","waitMs","stdin","input","x","library","manual","force"))
                        reject(id,fields(key,1));
                }
                case "listFiles","listSkills","diagnostics" -> probe(id,"offset",1);
                case "samples" -> {
                    parse(id,fields());
                    parse(id,fields("sample","openxr"));
                    probe(id,"sample","spatial_xr","path","main.cpp","offset",0,"limit",123);
                    reject(id,fields("path","main.cpp"));
                    reject(id,fields("sample","hello","path","../main.cpp"));
                    reject(id,fields("sample","hello","name","private"));
                }
                case "readFile" -> probe(id,"path","main.cpp","offset",0);
                case "readSkill" -> probe(id,"name","fixture","path","ref.md","offset",10);
                case "edit" -> probe(id,"path","main.cpp","old","return 0","text","return 7");
                case "tap" -> probe(id,"x",5,"y",10,"x2",95,"y2",85,"endX",20,"endY",35,
                    "endX2",90,"endY2",50,"durationMs",500);
                case "ui" -> {
                    parse(id,fields("action","ui_list"));
                    probe(id,"action","ui_list","offset",80);
                    for(String click:List.of("ui_click","ui_long"))probe(id,"action",click,"target","t");
                    probe(id,"action","ui_input","target","t","text","sample");
                    probe(id,"action","ui_scroll","target","t","value",-1);
                    for(String forbidden:List.of("operate","run","approve","login","edit","handoff","shell"))
                        reject(id,fields("action",forbidden));
                    for(long invalid:new long[]{0,2,Long.MAX_VALUE})
                        reject(id,fields("action","ui_scroll","target","t","value",invalid));
                }
                default -> throw new AssertionError("untested function");
            }
        }
        reject(prefix+"readFile",fields("path","../private"));
        reject(prefix+"edit",fields("path","main.cpp","old","x".repeat(1201),"text",""));
        reject(prefix+"edit",fields("path","main.cpp","old","x","text","","offset",1));
        reject(prefix+"approve",fields());
        reject("example#state",fields());
        System.out.println(bindings);
    }
}
